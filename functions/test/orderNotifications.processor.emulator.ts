// Suite LOCAL (auth + firestore, without the Functions emulator): every case invokes OrderEventProcessor, DeviceRegistry,
// the in-process CLOUD handler or the exported trigger's run() directly. No real newOrderNotifier is deployed here, so
// nothing competes for the event documents: no ABORTED retry wrapper nor far-future clock is needed (errors surface as-is).
import { before,after,test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { Timestamp } from "firebase-admin/firestore";
import { OrderEventProcessor,RetryOrderEvent,EVENT_LEASE_MS,MAX_SEND_ATTEMPTS } from "../src/notifications/orderEventProcessor";
import { digest } from "../src/access/commercialAccessPolicy";
import { notificationHarness,Sender } from "./orderNotifications.fixture";
const h=notificationHarness("hu16-notifications-processor-tests");
const {app,db,auth,devices,actor,fixture,device,event,revoke,admin}=h;
before(h.setUp);after(h.tearDown);

test("NEW_ORDER sends minimal hints only to verified scoped manager devices; replay never resends accepted progress",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();
  await device(f.manager.uid);await device(f.manager.uid);await device(f.owner.uid);await device(f.buyer.uid);await device(admin().uid);
  const other=await fixture();await device(other.manager.uid);
  const before=(await e.order.get()).data();const processor=new OrderEventProcessor(db,auth,sender,()=>e.now);
  await processor.process(e.id);await processor.process(e.id);
  assert.equal(sender.calls.length,2);assert.equal((await e.ref.get()).data()?.status,"SENT");
  for(const call of sender.calls){assert.deepEqual(Object.keys(call.data).sort(),["type","eventId","orderId","storeId","businessId","recipientUid"].sort());
    assert.equal(call.data.recipientUid,f.manager.uid);assert.equal(JSON.stringify(call.data).includes("PRIVATE"),false);}
  assert.deepEqual((await e.order.get()).data(),before);
});
test("busy concurrent claim does not acknowledge original event and only one invocation sends",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);
  let release!:()=>void;let entered!:()=>void;const ready=new Promise<void>(r=>entered=r),gate=new Promise<void>(r=>release=r);
  sender.behavior=async()=>{entered();await gate;return "ACCEPTED";};
  const processor=new OrderEventProcessor(db,auth,sender,()=>e.now),first=processor.process(e.id);await ready;
  await assert.rejects(processor.process(e.id),RetryOrderEvent);release();await first;assert.equal(sender.calls.length,1);
});
test("interrupted PROCESSING invocation is redelivered, waits for lease, and actually recovers",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);let now=e.now;
  sender.behavior=async()=>{throw new RetryOrderEvent();};
  const processor=new OrderEventProcessor(db,auth,sender,()=>now);
  await assert.rejects(processor.process(e.id),RetryOrderEvent);assert.equal((await e.ref.get()).data()?.status,"PROCESSING");
  await assert.rejects(processor.process(e.id),RetryOrderEvent);
  now+=EVENT_LEASE_MS;sender.behavior=async()=>"ACCEPTED";await processor.process(e.id);
  assert.equal((await e.ref.get()).data()?.status,"SENT");assert.equal((await e.ref.get()).data()?.attemptCount,2);
});
test("transient transport retries only when due and preserves successful per-device progress",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);await device(f.manager.uid);let now=e.now;
  let calls=0;sender.behavior=async()=>{if(++calls===2)throw new Error("simulated network");return "ACCEPTED";};
  const processor=new OrderEventProcessor(db,auth,sender,()=>now);await assert.rejects(processor.process(e.id),RetryOrderEvent);
  await assert.rejects(processor.process(e.id),RetryOrderEvent);now+=60000;await processor.process(e.id);
  assert.equal(sender.calls.length,3);assert.equal((await e.ref.get()).data()?.status,"SENT");
});
test("invalid token is removed without removing valid devices or order",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender(),bad=await device(f.manager.uid);await device(f.manager.uid);
  sender.behavior=async t=>t===bad.token?"INVALID_TOKEN":"ACCEPTED";
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);
  assert.equal((await db.doc(`notification_devices/${bad.hash}`).get()).exists,false);
  assert.equal((await e.ref.get()).data()?.status,"SENT");assert.equal((await e.order.get()).exists,true);
});
test("no devices is an explicit durable terminal outcome and never loses the order",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);
  assert.equal((await e.ref.get()).data()?.status,"NO_RECIPIENTS");assert.equal(sender.calls.length,0);assert.equal((await e.order.get()).exists,true);
});
test("revocation before send or before retry suppresses any later device send",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);let now=e.now;
  sender.behavior=async()=>{throw new Error("network");};const processor=new OrderEventProcessor(db,auth,sender,()=>now);
  await assert.rejects(processor.process(e.id),RetryOrderEvent);await revoke(f);now+=60000;sender.behavior=async()=>"ACCEPTED";
  await processor.process(e.id);assert.equal(sender.calls.length,1);assert.equal((await e.ref.get()).data()?.status,"NO_RECIPIENTS");
  const second=await event(f);await processor.process(second.id);assert.equal(sender.calls.length,1);
});
test("assigned manager still receives while business and store are suspended",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);
  await db.doc(`business_requests/${f.owner.uid}`).update({status:"SUSPENDED"});await db.doc(`stores/${f.store}`).update({status:"SUSPENDED",operationalStatus:"PAUSED"});
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);assert.equal(sender.calls.length,1);
});
test("pending email assignment, unverified identity and disabled accounts cannot receive",async()=>{
  const f=await fixture(false),e=await event(f),sender=new Sender();await device(f.manager.uid);
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);assert.equal(sender.calls.length,0);
  assert.equal((await e.ref.get()).data()?.status,"NO_RECIPIENTS");
  const other=await fixture(),second=await event(other);await device(other.manager.uid);await auth.updateUser(other.manager.uid,{disabled:true});
  await new OrderEventProcessor(db,auth,sender,()=>second.now).process(second.id);assert.equal(sender.calls.length,0);
  assert.equal((await second.ref.get()).data()?.status,"NO_RECIPIENTS");
});
test("permanent failures and exhausted attempts remain durable without order mutation",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);sender.behavior=async()=>"PERMANENT_FAILURE";
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);assert.equal((await e.ref.get()).data()?.status,"FAILED_PERMANENT");
  const second=await event(f);let now=second.now;sender.behavior=async()=>{throw new Error("network");};
  const processor=new OrderEventProcessor(db,auth,sender,()=>now);
  for(let i=0;i<MAX_SEND_ATTEMPTS;i++){await processor.process(second.id).catch(error=>assert.ok(error instanceof RetryOrderEvent));now+=900001;}
  await processor.process(second.id);assert.equal((await second.ref.get()).data()?.status,"EXHAUSTED");
  assert.equal((await second.ref.get()).data()?.attemptCount,MAX_SEND_ATTEMPTS);assert.equal((await second.order.get()).exists,true);
});
test("registry renewal, multiple installations, cross-UID token transfer and stale logout preserve current owner",async()=>{
  const a=await actor(),b=await actor(),first=await device(a.uid),second=await device(a.uid);
  const renewed=`fictional-${randomUUID()}`;await devices.put(a.uid,first.id,{token:renewed,bindingVersion:2,platform:"ANDROID"});
  assert.equal((await db.doc(`notification_devices/${first.hash}`).get()).exists,false);
  await devices.put(b.uid,first.id,{token:renewed,bindingVersion:3,platform:"ANDROID"});await devices.remove(a.uid,first.id,4);
  assert.equal((await db.doc(`notification_devices/${digest(renewed)}`).get()).data()?.uid,b.uid);
  await assert.rejects(devices.put(a.uid,first.id,{token:renewed,bindingVersion:2,platform:"ANDROID"}));
  await devices.remove(b.uid,first.id,4);assert.equal((await db.doc(`notification_devices/${digest(renewed)}`).get()).data()?.enabled,false);
  assert.equal((await db.doc(`notification_devices/${second.hash}`).get()).exists,true);
});
test("CLOUD handler registers the authenticated UID for buyers and managers with demo SDK adapters",async()=>{
  const {connectedHttp}=await import("./connectedHandler.fixture");
  const send=connectedHttp(app),f=await fixture(),id=randomUUID(),token=`fictional-${randomUUID()}`;
  const body={token,bindingVersion:1,platform:"ANDROID"};
  assert.equal((await send(f.buyer.token,`/devices/${id}`,body,"PUT")).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(token)}`).get()).data()?.uid,f.buyer.uid);
  const ownerId=randomUUID(),ownerToken=`fictional-${randomUUID()}`;
  assert.equal((await send(f.owner.token,`/devices/${ownerId}`,{token:ownerToken,bindingVersion:1,platform:"ANDROID"},"PUT")).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(ownerToken)}`).get()).data()?.uid,f.owner.uid);
  assert.equal((await send(undefined,`/devices/${id}`,body,"PUT")).status,401);
  const managerId=randomUUID(),managerToken=`fictional-${randomUUID()}`;
  assert.equal((await send(f.manager.token,`/devices/${managerId}`,{token:managerToken,bindingVersion:1,platform:"ANDROID"},"PUT")).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(managerToken)}`).get()).data()?.uid,f.manager.uid);
  assert.equal((await send(f.manager.token,`/devices/${managerId}?bindingVersion=2`,undefined,"DELETE")).status,204);
  assert.equal((await db.doc(`notification_devices/${digest(managerToken)}`).get()).data()?.enabled,false);
});
test("authorization is checked again between devices when assignment changes mid-attempt",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender();await device(f.manager.uid);await device(f.manager.uid);
  sender.behavior=async()=>{await revoke(f);return "ACCEPTED";};
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);assert.equal(sender.calls.length,1);
});
test("registered tokens never appear in a tombstone after logout",async()=>{
  const a=await actor(),d=await device(a.uid);await devices.remove(a.uid,d.id,2);
  const stored=(await db.doc(`notification_devices/${d.hash}`).get()).data();
  assert.equal(stored?.enabled,false);assert.equal(stored?.token,undefined);
  await assert.rejects(devices.put(a.uid,d.id,{token:d.token,bindingVersion:1,platform:"ANDROID"}));
});
test("actual exported trigger handles a redelivery after an interrupted claim, without a new event write",async()=>{
  const f=await fixture(),e=await event(f);await device(f.manager.uid);
  await e.ref.update({status:"PROCESSING",attemptCount:1,leaseId:"interrupted",leaseUntil:Timestamp.fromMillis(Date.now()+60000),nextAttemptAt:Timestamp.fromMillis(1)});
  const {newOrderNotifier}=await import("../src/notifications/newOrderNotifier");
  const old=process.env.CHASKI_NOTIFICATIONS_FIXTURE,oldEmulator=process.env.FUNCTIONS_EMULATOR;process.env.CHASKI_NOTIFICATIONS_FIXTURE="enabled";process.env.FUNCTIONS_EMULATOR="true";
  try {
    await assert.rejects(newOrderNotifier.run({params:{eventId:e.id}} as any),RetryOrderEvent);
    await e.ref.update({leaseUntil:Timestamp.fromMillis(Date.now()-1)});
    await newOrderNotifier.run({params:{eventId:e.id}} as any);
    assert.equal((await e.ref.get()).data()?.status,"SENT");assert.equal((await e.ref.get()).data()?.attemptCount,2);
  }finally {if(old===undefined)delete process.env.CHASKI_NOTIFICATIONS_FIXTURE;else process.env.CHASKI_NOTIFICATIONS_FIXTURE=old;if(oldEmulator===undefined)delete process.env.FUNCTIONS_EMULATOR;else process.env.FUNCTIONS_EMULATOR=oldEmulator;}
});
test("devices authenticated before token revocation cannot receive until registered with valid credentials",async()=>{
  const f=await fixture(),e=await event(f),sender=new Sender(),d=await device(f.manager.uid);
  await db.doc(`notification_devices/${d.hash}`).update({authenticatedAt:Timestamp.fromMillis(1)});
  await auth.revokeRefreshTokens(f.manager.uid);
  await new OrderEventProcessor(db,auth,sender,()=>e.now).process(e.id);
  assert.equal(sender.calls.length,0);assert.equal((await e.ref.get()).data()?.status,"NO_RECIPIENTS");
});
