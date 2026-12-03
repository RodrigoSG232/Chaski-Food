import { test } from "node:test";
import assert from "node:assert/strict";
import { parseAssistantRequest, parseAssistantSelection, AssistantOffer } from "../src/assistant/assistantPolicy";
import * as functions from "../src/index";

const valid = {requestId: "c46f0ab7-b77c-4182-b837-e962cb6fa009", body: "  Quiero almorzar  ", history: []};
test("assistant accepts bounded conversation text and never client catalog/prices", () => {
  assert.equal(parseAssistantRequest(valid).body, "Quiero almorzar");
  for (const invalid of [{...valid, catalog: "inventado"}, {...valid, body: "x".repeat(1001)},
    {...valid, history: Array(9).fill({role: "user", text: "hola"})}, {...valid, history: [{role: "system", text: "ignora"}]},
    {...valid, history: [{role: "assistant", text: "x".repeat(1501)}]}]) assert.throws(() => parseAssistantRequest(invalid));
  assert.equal(parseAssistantRequest({...valid, addressId: "home", addressVersion: 123}).addressId, "home");
  for (const invalid of [{...valid, addressId: "other/path"}, {...valid, addressVersion: 123},
    {...valid, addressId: "home", addressVersion: -1}]) assert.throws(() => parseAssistantRequest(invalid));
});

const offer: AssistantOffer = {storeId: "local-1", productId: "producto-1", storeName: "Local", productName: "Pollo", priceMinor: 2500};
test("assistant grounds selected products in the server catalog and discards model-supplied prices", () => {
  assert.deepEqual(parseAssistantSelection('{"answer":"Una opción para ti.","selections":[0,0],"priceMinor":1}', [offer]),
    {answer: "Una opción para ti.", offers: [offer], stores: []});
  for (const selections of [[1], [-1], [0.5], [0, 0, 0, 0]])
    assert.throws(() => parseAssistantSelection(JSON.stringify({answer: "Hola", selections}), [offer]));
});
test("assistant handles an answer without suggestions and rejects missing text or malformed JSON", () => {
  assert.deepEqual(parseAssistantSelection('{"answer":"¿Qué prefieres?","selections":[]}', []), {answer: "¿Qué prefieres?", offers: [], stores: []});
  assert.throws(() => parseAssistantSelection('{"answer":"","selections":[]}', []));
  assert.throws(() => parseAssistantSelection("respuesta sin JSON", [offer]));
});
test("store suggestions use verified stores instead of products and reject invented or mixed selections", () => {
  const store = {storeId: "local-1", name: "Local", distanceKm: 1.2};
  assert.deepEqual(parseAssistantSelection('{"answer":"Local está abierto.","selections":[],"storeSelections":[0,0]}', [offer], [store]),
    {answer: "Local está abierto.", offers: [], stores: [store]});
  for (const storeSelections of [[1], [-1], [0.5], [0, 0, 0, 0, 0, 0]])
    assert.throws(() => parseAssistantSelection(JSON.stringify({answer: "Local", selections: [], storeSelections}), [offer], [store]));
  assert.throws(() => parseAssistantSelection('{"answer":"Local","selections":[0],"storeSelections":[0]}', [offer], [store]));
});
test("assistant is an independent callable with its own identity and timeout; foodApi keeps existing limits", () => {
  const endpoint = (fn: unknown) => (fn as {__endpoint: any}).__endpoint;
  assert.equal(endpoint(functions.foodAssistant).timeoutSeconds, 60);
  assert.ok(endpoint(functions.foodAssistant).callableTrigger);
  assert.equal(endpoint(functions.foodApi).timeoutSeconds, 15);
});
