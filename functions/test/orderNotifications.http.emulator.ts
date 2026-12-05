// Suite HTTP: device registration through foodApi deployed in the Functions emulator (127.0.0.1:5001) and Firestore rules.
// No event is written here, so the real newOrderNotifier has nothing to compete for.
import { before,after,test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { digest } from "../src/access/commercialAccessPolicy";
import { notificationHarness } from "./orderNotifications.fixture";
const h=notificationHarness("hu16-notifications-http-tests");
const {project,db,fixture,revoke,admin}=h;
type Actor=Awaited<ReturnType<typeof h.actor>>;
before(h.setUp);after(h.tearDown);

test("device HTTP uses authenticated UID only, refuses body UID and denies direct private registry reads",async()=>{
  const f=await fixture(),a=f.manager,b=f.buyer,id=randomUUID(),token=`fictional-${randomUUID()}`;
  const url=`http://127.0.0.1:5001/${project}/southamerica-west1/foodApi/api/v1/devices/${id}`;
  const put=(body:unknown,bearer?:string)=>fetch(url,{method:"PUT",headers:{"Content-Type":"application/json",...(bearer?{Authorization:`Bearer ${bearer}`}:{})},body:JSON.stringify(body)});
  assert.equal((await put({token,bindingVersion:1,platform:"ANDROID"})).status,401);
  assert.equal((await put({token,bindingVersion:1,platform:"ANDROID",uid:b.uid},a.token)).status,400);
  const response=await put({token,bindingVersion:1,platform:"ANDROID"},a.token);assert.equal(response.status,204);assert.equal(await response.text(),"");
  const denied=await fetch(`http://127.0.0.1:8089/v1/projects/${project}/databases/(default)/documents/notification_devices/${digest(token)}`,{headers:{Authorization:`Bearer ${b.token}`}});
  assert.equal(denied.status,403);
  assert.equal((await fetch(url+"?bindingVersion=2",{method:"DELETE",headers:{Authorization:`Bearer ${b.token}`}})).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(token)}`).get()).data()?.uid,a.uid);
  assert.equal((await fetch(url+"?bindingVersion=2",{method:"DELETE",headers:{Authorization:`Bearer ${a.token}`}})).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(token)}`).get()).data()?.enabled,false);
});
test("device registration accepts authenticated buyers and managers, including former managers",async()=>{
  const f=await fixture(),pending=await fixture(false),suspended=await fixture();
  const put=(a:Actor,id=randomUUID())=>fetch(`http://127.0.0.1:5001/${project}/southamerica-west1/foodApi/api/v1/devices/${id}`,{method:"PUT",
    headers:{"Content-Type":"application/json",Authorization:`Bearer ${a.token}`},body:JSON.stringify({token:`fictional-${randomUUID()}`,bindingVersion:1,platform:"ANDROID"})});
  for(const account of [f.owner,f.buyer,admin(),pending.manager]){
    const response=await put(account);assert.equal(response.status,204);
  }
  assert.equal((await db.collection("notification_devices").where("uid","in",[f.owner.uid,f.buyer.uid,pending.manager.uid]).get()).size,3);
  await db.doc(`business_requests/${suspended.owner.uid}`).update({status:"SUSPENDED"});
  assert.equal((await put(suspended.manager)).status,204);
  assert.equal((await put(f.manager)).status,204);
  await revoke(f);const id=randomUUID();assert.equal((await put(f.manager,id)).status,204);
  assert.equal((await fetch(`http://127.0.0.1:5001/${project}/southamerica-west1/foodApi/api/v1/devices/${id}?bindingVersion=2`,
    {method:"DELETE",headers:{Authorization:`Bearer ${f.manager.token}`}})).status,204);
});
