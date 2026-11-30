import { connectedHttp } from "./connectedHandler.fixture";
import { before,after,test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp,deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore,Timestamp } from "firebase-admin/firestore";

// D-C9 (HU07): suspension with store cascade moved to foodApi: admin only, atomic, idempotent, orders untouched.
process.env.FIRESTORE_EMULATOR_HOST="127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST="127.0.0.1:9099";
const app=initializeApp({projectId:"demo-chaski-hu15"},"dc9-suspension-tests"),db=getFirestore(app),auth=getAuth(app);
const http=connectedHttp(app),prefix=`dc9-${Date.now()}`;let sequence=0;
async function token(isAdmin:boolean,verified=true) {
  const uid=`${prefix}-${++sequence}`;
  await auth.createUser({uid,email:`${uid}@example.test`,password:"emulator-password",emailVerified:verified});
  if(isAdmin)await auth.setCustomUserClaims(uid,{admin:true});
  const response=await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key",{
    method:"POST",headers:{"Content-Type":"application/json"},
    body:JSON.stringify({email:`${uid}@example.test`,password:"emulator-password",returnSecureToken:true})});
  return {uid,token:(await response.json() as {idToken:string}).idToken};
}
async function business(activeStores:number) {
  const owner=`${prefix}-owner-${++sequence}`;
  await db.doc(`business_requests/${owner}`).set({ownerUid:owner,status:"APPROVED",businessName:"Ficticio",ruc:"20123456789"});
  for(let i=0;i<activeStores;i++)await db.doc(`stores/${owner}-s${i}`).set({businessId:owner,name:`Local ${i}`,status:"ACTIVE"});
  await db.doc(`stores/${owner}-off`).set({businessId:owner,name:"Local cerrado",status:"INACTIVE"});
  const order=`${owner}-order`;
  await db.doc(`food_orders/${order}`).set({businessId:owner,storeId:`${owner}-s0`,status:"PREPARING",createdAt:Timestamp.now()});
  return {owner,order};
}
const route="/admin/business-suspensions";
let admin:{token:string};
before(async()=>{admin=await token(true);});
after(async()=>{await db.terminate();await deleteApp(app);});

test("admin suspends the business and every ACTIVE store in one step; orders keep their state",async()=>{
  const {owner,order}=await business(12); // above the old client limit of 8 active stores
  const body={operationId:`op-${prefix}-a`,businessId:owner,reason:"Incumplimiento de normas"};
  const first=await http(admin.token,route,body);
  assert.equal(first.status,200,JSON.stringify(first.body));assert.deepEqual(first.body,{outcome:"SUSPENDED",inactivatedStores:12});
  assert.equal((await db.doc(`business_requests/${owner}`).get()).get("status"),"SUSPENDED");
  const stores=await db.collection("stores").where("businessId","==",owner).get();
  assert.ok(stores.docs.every(s=>s.get("status")==="INACTIVE"));
  assert.equal((await db.doc(`food_orders/${order}`).get()).get("status"),"PREPARING");
  assert.equal((await db.collection("audit_logs").where("targetBusinessId","==",owner).get()).size,13); // business + 12 stores
  const replay=await http(admin.token,route,body); // lost response: same operation replays the original result
  assert.equal(replay.status,200);assert.deepEqual(replay.body,first.body);
  assert.equal((await http(admin.token,route,{...body,reason:"Otro motivo"})).body.error,"OPERATION_ID_REUSED");
  assert.equal((await http(admin.token,route,{...body,operationId:`op-${prefix}-b`})).body.error,"BUSINESS_STATE_CHANGED");
});

test("non-admins, unverified admins and invalid bodies change nothing",async()=>{
  const {owner}=await business(2);const user=await token(false),unverified=await token(true,false);
  const body={operationId:`op-${prefix}-c`,businessId:owner,reason:"Motivo"};
  assert.equal((await http(user.token,route,body)).status,403);
  assert.equal((await http(unverified.token,route,body)).status,403);
  assert.equal((await http(undefined,route,body)).status,401);
  for(const bad of [{...body,reason:"  "},{...body,extra:1},{businessId:owner,reason:"x"},{...body,operationId:"../x"}])
    assert.equal((await http(admin.token,route,bad)).status,400);
  assert.equal((await db.doc(`business_requests/${owner}`).get()).get("status"),"APPROVED");
});

test("the limit counts only ACTIVE stores: 200 are suspended atomically, 201 fail without any change",async()=>{
  for(const active of [200,201]){
    const owner=`${prefix}-limit-${active}`;
    await db.doc(`business_requests/${owner}`).set({ownerUid:owner,status:"APPROVED",businessName:"Ficticio",ruc:"20123456789"});
    const batch=db.batch();
    for(let i=0;i<active;i++)batch.set(db.doc(`stores/${owner}-s${i}`),{businessId:owner,name:`Local ${i}`,status:"ACTIVE"});
    for(let i=0;i<5;i++)batch.set(db.doc(`stores/${owner}-off${i}`),{businessId:owner,name:`Cerrado ${i}`,status:"INACTIVE"});
    await batch.commit();
    const r=await http(admin.token,route,{operationId:`op-${prefix}-limit-${active}`,businessId:owner,reason:"Prueba de límite"});
    const stores=(await db.collection("stores").where("businessId","==",owner).where("status","==","ACTIVE").get()).size;
    if(active===200){assert.equal(r.status,200,JSON.stringify(r.body));assert.equal(r.body.inactivatedStores,200);assert.equal(stores,0);}
    else{
      assert.equal(r.status,409);assert.equal(r.body.error,"TOO_MANY_ACTIVE_STORES");assert.equal(stores,201);
      assert.equal((await db.doc(`business_requests/${owner}`).get()).get("status"),"APPROVED"); // nothing partial
    }
  }
});
