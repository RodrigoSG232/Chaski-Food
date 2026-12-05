// Suite NOTIFIER: real integration with newOrderNotifier deployed in the Functions emulator (Firestore trigger,
// CHASKI_NOTIFICATIONS_FIXTURE=enabled -> simulated transport). The test never invokes a processor itself: it only
// creates the event and waits for the trigger to reach a terminal state, so there is no competing invocation.
import { before,after,test } from "node:test";
import assert from "node:assert/strict";
import { notificationHarness } from "./orderNotifications.fixture";
const h=notificationHarness("hu16-notifications-notifier-tests");
const {fixture,device,event,revoke}=h;
before(h.setUp);after(h.tearDown);

const TERMINAL=["SENT","NO_RECIPIENTS","FAILED_PERMANENT","EXHAUSTED"];
async function terminal(ref:FirebaseFirestore.DocumentReference,timeoutMs=30000){
  const deadline=Date.now()+timeoutMs;let last:FirebaseFirestore.DocumentData|undefined;
  while(Date.now()<deadline){last=(await ref.get()).data();if(last&&TERMINAL.includes(last.status))return last;await new Promise(r=>setTimeout(r,250));}
  assert.fail(`event did not reach a terminal state: ${JSON.stringify({status:last?.status,attemptCount:last?.attemptCount,lastError:last?.lastError})}`);
}

test("real newOrderNotifier delivers a NEW_ORDER to the scoped manager device and terminalizes the event once",async()=>{
  const f=await fixture();await device(f.manager.uid);const e=await event(f);
  const before=(await e.order.get()).data(),done=await terminal(e.ref);
  assert.equal(done.status,"SENT",JSON.stringify({status:done.status,lastError:done.lastError}));assert.equal(done.attemptCount,1);
  assert.deepEqual((await e.order.get()).data(),before);
});
test("real newOrderNotifier reaches NO_RECIPIENTS after revocation and never loses the order",async()=>{
  const f=await fixture();await device(f.manager.uid);await revoke(f);const e=await event(f);
  const done=await terminal(e.ref);
  assert.equal(done.status,"NO_RECIPIENTS",JSON.stringify({status:done.status,lastError:done.lastError}));
  assert.equal((await e.order.get()).exists,true);
});
