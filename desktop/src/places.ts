// Where the devices stand on the radar, and how their names are written.

/** What a device takes, with its name, and what this PC takes in the middle. */
export const BOX = { w: 118, h: 98, middle: 104 };

/** At most two lines of 17 letters. Breaks at a space where there is a good one, and says so when something is missing. */
/**
 * Known from before and not here now. Not one with the name of somebody who is here: an app that was installed anew has a new
 * identity, and the old one would stand beside it for ever, as if it were a second device.
 */
export function absent<D extends { name: string; near: boolean; heard: boolean }>(devices: D[]): D[] {
  const here = (d: D) => d.near || d.heard;
  return devices.filter((d) => !here(d) && !devices.some((o) => here(o) && o.name === d.name));
}

export function nameLines(name: string, wide = 17): string[] {
  const all = [...name.trim()];
  const text = (from: number, to?: number) => all.slice(from, to).join("").trim();
  if (all.length <= wide) return [text(0)];
  const space = all.lastIndexOf(" ", wide);
  const cut = space >= wide / 2 ? space : wide;
  const rest = [...text(cut)];
  return [text(0, cut), rest.length <= wide ? rest.join("") : rest.slice(0, wide - 3).join("").trim() + "..."];
}

/** A place for each: the nearer, the nearer to the middle, and never one upon the other. In pixels from the middle. */
export function places(keys: string[], far: number[], width: number, height: number): [number, number][] {
  const rx = (width - BOX.w) / 2, ry = (height - BOX.h) / 2;
  const at = keys.map((k, i): [number, number] => {
    // The direction means nothing, but it stays the same for the same device.
    let h = 17;
    for (let j = 0; j < k.length; j++) h = (Math.imul(h, 31) + k.charCodeAt(j)) | 0;
    const angle = ((h & 0xffff) / 65536) * 2 * Math.PI, r = 0.45 + 0.55 * far[i];
    return [Math.cos(angle) * rx * r, Math.sin(angle) * ry * r];
  });
  const within = (v: number, most: number) => Math.min(most, Math.max(-most, v));
  for (let turn = 0; turn < 120; turn++) for (let i = 0; i < at.length; i++) {
    for (let j = -1; j < i; j++) {
      // -1 is this PC, in the middle. It does not move.
      const other = j < 0 ? [0, 0] : at[j];
      const dx = at[i][0] - other[0], dy = at[i][1] - other[1];
      const needX = (j < 0 ? (BOX.w + BOX.middle) / 2 : BOX.w) - Math.abs(dx), needY = (j < 0 ? (BOX.h + BOX.middle) / 2 : BOX.h) - Math.abs(dy);
      if (needX <= 0 || needY <= 0) continue;
      // The shorter way out, now and then the other one, or three in a corner would block each other.
      const axis = needX < needY === (turn % 5 !== 4) ? 0 : 1;
      const push = (axis ? needY : needX) * (j < 0 ? 1 : 0.5) * ((axis ? dy : dx) < 0 ? -1 : 1);
      at[i][axis] += push;
      if (j >= 0) {
        at[j][axis] -= push;
        at[j] = [within(at[j][0], rx), within(at[j][1], ry)];
      }
    }
    at[i] = [within(at[i][0], rx), within(at[i][1], ry)];
  }
  return crowded(at) ? rows(at, rx, ry) : at;
}

/** So much may lie upon each other: there is some room around every picture. */
const LAP = 11;
const laps = (a: [number, number], b: [number, number], w: number, h: number) => w - Math.abs(a[0] - b[0]) > LAP && h - Math.abs(a[1] - b[1]) > LAP;
const onMiddle = (a: [number, number]) => laps(a, [0, 0], (BOX.w + BOX.middle) / 2, (BOX.h + BOX.middle) / 2);
const crowded = (at: [number, number][]) => at.some((a, i) => onMiddle(a) || at.slice(0, i).some((b) => laps(a, b, BOX.w, BOX.h)));

/** When pushing does not make room for all: everybody goes to the nearest free place of a tidy pattern. */
function rows(at: [number, number][], rx: number, ry: number): [number, number][] {
  const along = (r: number, box: number) => { const n = Math.floor((2 * r) / (0.9 * box)) + 1; return n < 2 ? [0] : Array.from({ length: n }, (_, i) => -r + (2 * r * i) / (n - 1)); };
  const free = along(ry, BOX.h).flatMap((y) => along(rx, BOX.w).map((x): [number, number] => [x, y])).filter((p) => !onMiddle(p));
  if (free.length < at.length) return at;
  return at.map((a) => {
    let best = 0;
    free.forEach((p, i) => { if (Math.hypot(p[0] - a[0], p[1] - a[1]) < Math.hypot(free[best][0] - a[0], free[best][1] - a[1])) best = i; });
    return free.splice(best, 1)[0];
  });
}
