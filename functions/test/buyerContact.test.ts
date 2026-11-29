import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { buyerContactFromProfile } from "../src/orders/buyerContact";
import { parseAcceptedPurchase } from "../src/orders/orderModels";
import { consentHash } from "../src/orders/orderPolicy";

const vectors = JSON.parse(readFileSync(resolve(__dirname, "../../../app/src/test/resources/hu16/confirmation-v1.json"), "utf8"));
const base = () => structuredClone(vectors.validCases.find((v: { name: string }) => v.name === "base").purchase);

test("HU03: valid E.164 profile phone is the contact source", () => {
  assert.deepEqual(buyerContactFromProfile({ displayName: "Cliente", phone: "+51987654321" }),
    { displayName: "Cliente", phone: "+51987654321" });
});
test("HU03: absent, invalid or legacy profile phone becomes null without any Auth fallback", () => {
  for (const phone of [undefined, null, "", "987654321", "+5198765432", "+51187654321", "+519876543210", " +51987654321", 51987654321])
    assert.equal(buyerContactFromProfile({ displayName: "Cliente", phone }).phone, null, String(phone));
  assert.deepEqual(buyerContactFromProfile(undefined), { displayName: null, phone: null });
});
test("HU03: empty or non-text profile name delegates to Authentication name (null)", () => {
  for (const displayName of [undefined, "", "   ", 7]) assert.equal(buyerContactFromProfile({ displayName }).displayName, null);
});
test("HU03: a phone change after review changes consentHash (REVIEW_REQUIRED path)", () => {
  const reviewed = parseAcceptedPurchase({ ...base(), buyerPhone: "+51987654321" });
  const current = parseAcceptedPurchase({ ...base(), buyerPhone: buyerContactFromProfile({ phone: "+51912345678" }).phone });
  const removed = parseAcceptedPurchase({ ...base(), buyerPhone: buyerContactFromProfile({ phone: "987654321" }).phone });
  assert.notEqual(consentHash(reviewed), consentHash(current));
  assert.notEqual(consentHash(reviewed), consentHash(removed));
  assert.equal(consentHash(reviewed), consentHash(parseAcceptedPurchase({ ...base(), buyerPhone: "+51987654321" })));
});
