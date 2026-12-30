import assert from "node:assert/strict";
import { test } from "node:test";
import { BeamClock, type Force } from "./beam.ts";

const run = (b: BeamClock, f: Force, seconds: number, speed = 40e6) => { for (let i = 0; i < seconds * 60; i++) b.step(1 / 60, f, speed); };

test("gathers, fires, and ends with smoke", () => {
  const b = new BeamClock();
  run(b, "gather", 5);
  assert.ok(b.charge > 0.45 && b.charge < 0.55 && b.shot < 0, "waits for the yes");
  run(b, "fire", 1);
  assert.ok(b.shot > 0 && b.life > 0.99);
  const slow = b.power;
  run(b, "fire", 3, 300e6);
  assert.ok(b.power > slow + 0.3, "stronger when it is faster");
  run(b, "rest", 2);
  assert.ok(b.power < 0.1 && b.life > 0.99, "thin while it rests, but still there");
  run(b, "fire", 2);
  run(b, "done", 1);
  assert.ok(b.end > 0 && b.life === 0 && !b.still("done"), "smoke");
  run(b, "done", 5);
  assert.ok(b.still("done"), "and then nothing moves any more");
});

test("the smallest file is seen to arrive", () => {
  const b = new BeamClock();
  run(b, "done", 1);
  assert.ok(b.shot > 0 && b.end < 0);
  run(b, "done", 1);
  assert.ok(b.end >= 0);
});

test("goes out with the cable, and comes back with it", () => {
  const b = new BeamClock();
  run(b, "fire", 3);
  run(b, "lost", 1);
  assert.ok(b.still("lost") && b.shot < 0);
  run(b, "fire", 1.5);
  assert.ok(b.shot > 0 && b.life > 0.99);
});