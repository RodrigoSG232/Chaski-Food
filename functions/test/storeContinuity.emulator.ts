import { before,after,test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp,deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore,Timestamp } from "firebase-admin/firestore";
import { CommercialAccessService } from "../src/access/commercialAccessService";
import { CommercialIdentity } from "../src/auth/verifyBuyerToken";

// D-C10: an ordinary revocation never leaves orders that need the store without a VERIFIED manager able to act.
process.env.FIRESTORE_EMULATOR_HOST="127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST="127.0.0.1:9099";
const app=initializeApp({projectId:"demo-chaski-hu15"},"dc10-continuity-tests"),db=getFirestore(app),auth=getAuth(app);
const access=new CommercialAccessService(db,auth);
const prefix=`dc10-${Date.now()}`;let sequence=0;let admin:CommercialIdentity;
async function actor(isAdmin=false,verified=true):Promise<CommercialIdentity> {
  const uid=`${prefix}-${++sequence}`,email=`${uid}@example.test`;
  await auth.createUser({uid,email,password:"emulator-password",emailVerified:verified});
  if(isAdmin)await auth.setCustomUserClaims(uid,{admin:true});
  return {uid,email,emailVerified:verified,admin:isAdmin};
}
const prepare=(who:CommercialIdentity)=>access.execute(admin,{action:"PREPARE",operationId:`prepare-${++sequence}`,email:who.email,expectedRevision:0});
const assign=(owner:CommercialIdentity,manager:CommercialIdentity,revision:number,storeIds:string[])=>access.execute(owner,{action:"ASSIGN",
  operationId:`assign-${++sequence}`,businessId:owner.uid,email:manager.email,expectedRevision:revision,storeIds,fullName:"Responsable",phone:"000"});
const revoke=(owner:CommercialIdentity,manager:CommercialIdentity,revision:number)=>access.execute(owner,{action:"REVOKE",
  operationId:`revoke-${++sequence}`,businessId:owner.uid,email:manager.email,expectedRevision:revision});
async function order(owner:CommercialIdentity,storeId:string,status:string) {
  const id=`${prefix}-order-${++sequence}`;
  await db.doc(`food_orders/${id}`).set({schemaVersion:1,orderId:id,businessId:owner.uid,storeId,status,createdAt:Timestamp.now()});
  return id;
}
async function business() {
  const owner=await actor();const a=`${owner.uid}-a`,b=`${owner.uid}-b`;
  await db.doc(`business_requests/${owner.uid}`).set({ownerUid:owner.uid,status:"APPROVED",businessName:"Ficticio"});
  await db.doc(`stores/${a}`).set({businessId:owner.uid,name:"Local A"});
  await db.doc(`stores/${b}`).set({businessId:owner.uid,name:"Local B"});
  await prepare(owner);
  return {owner,a,b};
}
const blocked=async(promise:Promise<unknown>)=>assert.rejects(promise,(e:{code?:string;status?:number})=>e.code==="STORE_ORDERS_NEED_MANAGER"&&e.status===409);
before(async()=>{admin=await actor(true);await prepare(admin);});
after(async()=>{await db.terminate();await deleteApp(app);});

test("last VERIFIED manager with orders needing the store cannot be revoked; another VERIFIED manager unblocks it",async()=>{
  const {owner,a}=await business();const one=await actor(),two=await actor();await prepare(one);await prepare(two);
  const assigned=await assign(owner,one,1,[a]);
  for(const status of ["PENDING_CONFIRMATION","PREPARING","READY_FOR_PICKUP"]){
    const id=await order(owner,a,status);
    await blocked(revoke(owner,one,assigned.revision));
    await db.doc(`food_orders/${id}`).update({status:"COMPLETED"});
  }
  const active=await order(owner,a,"PREPARING");
  const second=await assign(owner,two,1,[a]);assert.ok(second.revision>1);
  const done=await revoke(owner,one,assigned.revision);assert.equal(done.action,"REVOKE"); // two keeps the store covered
  assert.equal((await db.doc(`food_orders/${active}`).get()).get("status"),"PREPARING"); // orders are never modified
});

test("no orders needing the store, or only IN_DELIVERY/terminal ones: revocation is allowed",async()=>{
  const {owner,a}=await business();const one=await actor();await prepare(one);
  const assigned=await assign(owner,one,1,[a]);
  await order(owner,a,"IN_DELIVERY");await order(owner,a,"COMPLETED");await order(owner,a,"CANCELLED");
  assert.equal((await revoke(owner,one,assigned.revision)).action,"REVOKE");
});

test("editing stores applies the same rule only to the stores being removed",async()=>{
  const {owner,a,b}=await business();const one=await actor();await prepare(one);
  const assigned=await assign(owner,one,1,[a,b]);
  await order(owner,b,"READY_FOR_PICKUP");
  const keepB=await assign(owner,one,assigned.revision,[b]); // removing A (no orders) is fine
  await blocked(assign(owner,one,keepB.revision,[a]));       // removing B (order waiting for pickup) is blocked
});

test("a PENDING invitation never blocks: it could not operate orders anyway",async()=>{
  const {owner,a}=await business();const invited=await actor(false,false);await prepare(invited);
  const assigned=await assign(owner,invited,1,[a]);
  await order(owner,a,"PENDING_CONFIRMATION");
  assert.equal((await revoke(owner,invited,assigned.revision)).action,"REVOKE");
});

test("concurrent revocation of the only two VERIFIED managers cannot both succeed while orders need the store",async()=>{
  const {owner,a}=await business();const one=await actor(),two=await actor();await prepare(one);await prepare(two);
  const r1=await assign(owner,one,1,[a]),r2=await assign(owner,two,1,[a]);
  await order(owner,a,"PREPARING");
  const results=await Promise.allSettled([revoke(owner,one,r1.revision),revoke(owner,two,r2.revision)]);
  assert.equal(results.filter(r=>r.status==="fulfilled").length,1,JSON.stringify(results.map(r=>r.status==="rejected"?String(r.reason):"ok")));
});

// ---------- D-C10 urgent (security) revocation ----------
const urgent=(owner:CommercialIdentity,manager:CommercialIdentity,revision:number,operationId=`urgent-${++sequence}`,reason="Acceso comprometido del responsable")=>
  access.execute(owner,{action:"REVOKE",urgent:true,reason,operationId,businessId:owner.uid,email:manager.email,expectedRevision:revision});

test("urgent revocation is never blocked by pending orders, reports them and keeps every order untouched",async()=>{
  const {owner,a}=await business();const one=await actor();await prepare(one);
  const assigned=await assign(owner,one,1,[a]);
  const orders=[await order(owner,a,"PENDING_CONFIRMATION"),await order(owner,a,"READY_FOR_PICKUP"),await order(owner,a,"IN_DELIVERY")];
  await blocked(revoke(owner,one,assigned.revision)); // the ordinary path still protects continuity
  const op=`urgent-${++sequence}`;
  const done=await urgent(owner,one,assigned.revision,op) as {action:string;urgent?:boolean;ordersNeedingAttention?:number;revision:number};
  assert.deepEqual([done.action,done.urgent,done.ordersNeedingAttention],["REVOKE",true,2]); // IN_DELIVERY continues with Rider
  assert.deepEqual(await urgent(owner,one,assigned.revision,op),done); // retry of the same operation replays the receipt
  for(const id of orders)assert.notEqual((await db.doc(`food_orders/${id}`).get()).exists,false);
  const row=(await db.doc(`store_managers/${owner.uid}_${one.email}`).get()).data()!;
  assert.deepEqual([row.bindingState,row.assignedStoreIds],["REVOKED",[]]); // access withdrawn, row kept
  const audit=(await db.collection("audit_logs").where("action","==","ACCESS_REVOKE_URGENT").where("targetBusinessId","==",owner.uid).get()).docs;
  assert.equal(audit.length,1);assert.equal(audit[0].get("details"),"Acceso comprometido del responsable");
});

test("urgent revocation keeps identity, ownership and version checks",async()=>{
  const {owner,a}=await business();const other=(await business()).owner;const one=await actor();await prepare(one);
  const assigned=await assign(owner,one,1,[a]);
  // Another business owner and the manager itself cannot revoke inside this business, even urgently.
  for(const intruder of [other,one])await assert.rejects(access.execute(intruder,{action:"REVOKE",urgent:true,reason:"Intento no autorizado",
    operationId:`intruder-${++sequence}`,businessId:owner.uid,email:one.email,expectedRevision:assigned.revision}),(e:{status?:number})=>e.status===403);
  await assert.rejects(urgent(owner,one,assigned.revision-1),(e:{code?:string})=>e.code==="STALE_REVISION"); // stale version
  const {parseCommercialCommand}=await import("../src/access/commercialAccessPolicy");
  const base={action:"REVOKE",operationId:"op-12345678",expectedRevision:1,businessId:owner.uid,email:one.email};
  for(const bad of [{...base,urgent:true},{...base,urgent:true,reason:"corto"},{...base,urgent:true,reason:"x".repeat(301)},
    {...base,reason:"Motivo suficientemente largo"},{...base,urgent:false,reason:"Motivo suficientemente largo"},
    {...base,action:"ASSIGN",storeIds:[a],fullName:"x",phone:"0",urgent:true,reason:"Motivo suficientemente largo"}])
    assert.throws(()=>parseCommercialCommand(bad),(e:{status?:number})=>e.status===400);
  assert.equal(parseCommercialCommand({...base,urgent:true,reason:"  Motivo suficientemente largo  "}).reason,"Motivo suficientemente largo");
});

test("after an urgent revocation a new valid assignment restores continuity for the waiting orders",async()=>{
  const {owner,a}=await business();const one=await actor(),two=await actor();await prepare(one);await prepare(two);
  const assigned=await assign(owner,one,1,[a]);await order(owner,a,"PREPARING");
  await urgent(owner,one,assigned.revision);
  const replacement=await assign(owner,two,1,[a]);assert.equal(replacement.action,"ASSIGN");
  const rows=(await db.collection("store_managers").where("businessId","==",owner.uid).get()).docs.map(d=>d.data());
  assert.ok(rows.some(r=>r.bindingState==="VERIFIED"&&r.assignedStoreIds.includes(a)));
  await blocked(revoke(owner,two,replacement.revision)); // the new manager is now the protected one
});
