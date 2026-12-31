import assert from "node:assert/strict";
import { test } from "node:test";
import type { Force } from "./beam.ts";
import { WaveClock } from "./wave-clock.ts";

const run = (b: WaveClock, f: Force, seconds: number, speed = 70e6) => { for (let i = 0; i < seconds * 60; i++) b.step(1 / 60, f, speed); };

test("gathers, fires, and ends with steam", () => {
  const b = new WaveClock();
  run(b, "gather", 5);
  assert.ok(b.shot < 0 && b.ball > 12 && b.push < -5, "waits for the yes, hands drawn back");
  run(b, "fire", 2);
  assert.ok(b.shot > 0 && b.cut === 0 && b.push > 0);
  assert.ok(Math.abs(b.reach(360).tip - (360 - 88)) < 2, "reaches the other device");
  run(b, "done", 2);
  assert.ok(b.end > 0 && b.shot < 0 && !b.still("done"));
  run(b, "done", 3);
  assert.ok(b.still("done") && b.ball < 0.1);
});

test("while it rests nothing flies, and the strength stays in the hands", () => {
  const b = new WaveClock();
  run(b, "fire", 3);
  run(b, "rest", 0.6);
  assert.ok(b.shot < 0 && b.ball > 25 && b.arcs > 0.9);
  run(b, "rest", 60);
  assert.ok(b.shot < 0 && b.ball > 25 && !b.still("rest"));
  run(b, "fire", 0.2);
  assert.ok(b.shot >= 0, "goes on at once");
});

test("a fast one runs faster and shakes more", () => {
  const [slow, fast] = [5e6, 90e6].map((speed) => {
    const b = new WaveClock();
    run(b, "fire", 3, speed);
    const from = b.flow;
    let shake = 0;
    for (let i = 0; i < 60; i++) { b.step(1 / 60, "fire", speed); shake = Math.max(shake, Math.abs(b.middle().shake)); }
    return { run: b.flow - from, shake };
  });
  assert.ok(fast.run > slow.run * 6 && fast.shake > slow.shake * 8 && slow.shake < 0.6, JSON.stringify([slow, fast]));
});

test("the smallest file is seen to arrive, and a broken connection puts it out", () => {
  const b = new WaveClock();
  run(b, "done", 1);
  assert.ok(b.shot > 0 && b.end < 0);
  run(b, "done", 1);
  assert.ok(b.end >= 0);
  const c = new WaveClock();
  run(c, "fire", 3);
  run(c, "lost", 1.5);
  assert.ok(c.still("lost") && c.shot < 0);
  run(c, "fire", 2);
  assert.ok(c.shot > 0 && c.life > 0.99);
});
