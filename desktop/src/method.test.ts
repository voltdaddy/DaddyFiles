import assert from "node:assert/strict";
import { test } from "node:test";
import { internetOf, obstacle, routeOf } from "./method.ts";

const phone = { name: "S25", phone: true, near: true, door: {} }, pc = { name: "Work PC", phone: false, near: true }, big = 2e9;

test("the way is said before it is taken", () => {
  assert.equal(routeOf("Auto", [], big), null);
  assert.equal(routeOf("Auto", [phone], big), "Direct");
  assert.equal(routeOf("Auto", [phone], 1e6), "Router");
  assert.equal(routeOf("Auto", [{ ...phone, near: false }], 1e6), "Direct");
  assert.equal(routeOf("Auto", [{ ...phone, door: undefined }], big), "Either");
  assert.equal(routeOf("Auto", [pc], big), "Router");
  assert.equal(routeOf("Router", [phone], big), "Router");
  assert.equal(routeOf("Direct", [phone], 1e6), "Direct");
});

test("only the direct link takes the internet, and only without a cable", () => {
  assert.match(internetOf("Direct", false), /^This PC has no internet until/);
  assert.match(internetOf("Direct", true), /keeps/);
  assert.match(internetOf("Router", false), /^Everybody keeps/);
});

test("says why a way is not possible", () => {
  assert.equal(obstacle("Router", [{ ...phone, near: false }]), "S25 is not on the same Wi-Fi.");
  assert.match(obstacle("Direct", [pc])!, /^Two PCs/);
  assert.match(obstacle("Direct", [phone, phone])!, /one phone at a time/);
  assert.equal(obstacle("Direct", [phone]), undefined);
  assert.equal(obstacle("Auto", [pc, phone]), undefined);
});
