import assert from "node:assert/strict";
import { test } from "node:test";
import { absent, BOX, nameLines, places } from "./places.ts";
import { day, duration, plural, size } from "./words.ts";

test("names take at most two lines", () => {
  assert.deepEqual(nameLines("ALIF"), ["ALIF"]);
  assert.deepEqual(nameLines("Living room computer"), ["Living room", "computer"]);
  const long = nameLines("A very long name of a device that nobody can read");
  assert.equal(long.length, 2);
  assert.ok(long.every((l) => l.length <= 17) && long[1].endsWith("..."));
});

test("an app that was installed anew is not a second device", () => {
  const d = (name: string, near: boolean, heard = false) => ({ name, near, heard });
  assert.deepEqual(absent([d("S25", true), d("S25", false), d("Tablet", false)]), [d("Tablet", false)]);
  assert.deepEqual(absent([d("S25", false, true), d("S25", false)]), []);
  assert.deepEqual(absent([d("S25", false)]), [d("S25", false)]);
});

test("nobody stands upon another, or outside", () => {
  for (let round = 0; round < 300; round++) for (let n = 1; n <= 7; n++) {
    const keys = Array.from({ length: n }, (_, i) => ((i * 7919 + n) * (round * 104729 + 1)).toString(16).padStart(16, "0"));
    const [w, h] = [340, n > 4 ? 460 : 380];
    const at = places(keys, keys.map((_, i) => i / n), w, h);
    at.forEach(([x, y], i) => {
      assert.ok(Math.abs(x) <= (w - BOX.w) / 2 + 0.5 && Math.abs(y) <= (h - BOX.h) / 2 + 0.5, `${n}: ${i} is outside`);
      at.slice(0, i).forEach(([a, b], j) => assert.ok(Math.abs(x - a) > BOX.w - 12 || Math.abs(y - b) > BOX.h - 12, `${n}: ${i} upon ${j}`));
    });
    assert.deepEqual(places(keys, keys.map((_, i) => i / n), w, h), at, "always the same place");
  }
});

test("words for people", () => {
  assert.deepEqual([size(999), size(12_345), size(5_600_000), size(1_260_000_000)], ["999 B", "12 KB", "6 MB", "1.26 GB"]);
  assert.deepEqual([duration(0.2), duration(89), duration(120), duration(7200)], ["1 s", "89 s", "2 min", "2.0 h"]);
  assert.deepEqual([plural(1, "file"), plural(1200, "file")], ["1 file", "1,200 files"]);
  assert.deepEqual([day(Date.now()), day(Date.now() - 864e5)], ["today", "yesterday"]);
});
