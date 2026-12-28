// The animal of a device, so that people find theirs at a glance. The same drawings and the same choice as on the phone
// (Animals.kt), so a device has the same face everywhere unless two would look alike.

// ---- A small pen on a square of 100 by 100, writing SVG --------------------

let out = "", path = "";
const INK = "#2a2420";
const n = (v: number) => String(Math.round(v * 100) / 100);
const dot = (c: string, x: number, y: number, r: number) => { out += `<circle fill="${c}" cx="${n(x)}" cy="${n(y)}" r="${n(r)}"/>`; };
const oval = (c: string, x: number, y: number, w: number, h: number, turn = 0) => { out += `<ellipse fill="${c}" cx="${n(x)}" cy="${n(y)}" rx="${n(w / 2)}" ry="${n(h / 2)}"${turn ? ` transform="rotate(${turn} ${n(x)} ${n(y)})"` : ""}/>`; };
const moveTo = (x: number, y: number) => { path += `M${n(x)} ${n(y)}`; };
const lineTo = (x: number, y: number) => { path += `L${n(x)} ${n(y)}`; };
const quadraticTo = (a: number, b: number, x: number, y: number) => { path += `Q${n(a)} ${n(b)} ${n(x)} ${n(y)}`; };
const close = () => { path += "Z"; };
const shape = (c: string, build: () => void) => { path = ""; build(); out += `<path fill="${c}" d="${path}"/>`; };
const line = (c: string, w: number, build: () => void) => { path = ""; build(); out += `<path fill="none" stroke="${c}" stroke-width="${w}" stroke-linecap="round" d="${path}"/>`; };
/** Something on the left and the same on the right. */
const both = (draw: () => void) => { draw(); out += '<g transform="matrix(-1 0 0 1 100 0)">'; draw(); out += "</g>"; };
const eyes = (y = 55, x = 37, r = 4.6) => both(() => { dot(INK, x, y, r); dot("#ffffff", x + r * 0.3, y - r * 0.35, r * 0.34); });
const cheeks = (c = "#f2706f55", y = 66) => both(() => oval(c, 28, y, 11, 7));
const smile = (y = 69, w = 7) => both(() => line(INK, 2.4, () => { moveTo(50, y); quadraticTo(50 - w / 2, y + 5.5, 50 - w, y + 1); }));
const ear = (c: string, inner: string, x = 26) => both(() => {
  shape(c, () => { moveTo(x - 7, 52); lineTo(x - 3, 17); quadraticTo(x - 1, 14, x + 3, 17); lineTo(x + 24, 34); close(); });
  shape(inner, () => { moveTo(x, 42); lineTo(x + 1.5, 24); lineTo(x + 13, 34); close(); });
});

const grounds = ["#bfe6cf", "#ffe08a", "#bfddf5", "#f9c6cf", "#d9ccf5", "#ffcfa3", "#b9e5e3", "#e3e8a8"];
const faces: (() => void)[] = [
  () => { // Cat
    ear("#8d99a6", "#f3b7bd"); oval("#9fabb8", 50, 58, 66, 56)
    oval("#f4f6f8", 50, 70, 30, 20); eyes(); cheeks()
    shape("#e88c93", () => { moveTo(46, 63); lineTo(54, 63); lineTo(50, 67.5); close() }); smile(67.5)
    both(() => { line("#6e7a87", 1.6, () => { moveTo(24, 66); lineTo(11, 63); moveTo(24, 70); lineTo(11, 72) }) })
  },
  () => { // Fox
    ear("#e8792e", "#5b3423"); oval("#f08a3c", 50, 57, 66, 54)
    both(() => { shape("#fff6ea", () => { moveTo(50, 64); quadraticTo(34, 54, 18, 60); quadraticTo(24, 84, 50, 84); close() }) })
    eyes(56, 36); oval(INK, 50, 68, 10, 7.5); smile(72, 6)
  },
  () => { // Bear
    both(() => { dot("#8a5a3b", 26, 32, 13); dot("#e0b48f", 26, 32, 7) })
    oval("#9c6946", 50, 57, 66, 58); oval("#f0d3b5", 50, 69, 32, 24); eyes(53, 36); oval(INK, 50, 63, 11, 8); smile(68, 6); cheeks("#f2706f55", 65)
  },
  () => { // Panda
    both(() => { dot("#2f3036", 26, 30, 13) }); oval("#ffffff", 50, 57, 68, 58)
    both(() => { oval("#2f3036", 35, 54, 17, 21, 28); dot("#ffffff", 37, 53, 5.2); dot(INK, 37.5, 53.5, 3.4) })
    oval(INK, 50, 66, 9, 6.5); smile(70, 6); cheeks("#f48a9266", 70)
  },
  () => { // Rabbit
    both(() => { oval("#ffffff", 36, 26, 17, 46, -8); oval("#f7b9c4", 36, 27, 8, 33, -8) })
    oval("#ffffff", 50, 63, 60, 50); eyes(60, 37); cheeks("#f7a5b288", 69)
    shape("#ef8395", () => { moveTo(46, 67); lineTo(54, 67); lineTo(50, 71); close() }); smile(71, 6)
  },
  () => { // Koala
    both(() => { dot("#8e99a8", 20, 42, 17); dot("#f0c6d0", 20, 42, 10) })
    oval("#a6b1bf", 50, 57, 60, 56); eyes(53, 35); oval("#3b3f48", 50, 61, 14, 21); oval("#ffffff55", 47.5, 55, 4, 7); smile(74, 6); cheeks()
  },
  () => { // Frog
    both(() => { dot("#5db75a", 31, 35, 14.5); dot("#ffffff", 31, 34, 9.5); dot(INK, 32, 35, 5.4); dot("#ffffff", 30.5, 33, 1.9) })
    oval("#6bc767", 50, 62, 72, 48); oval("#c8efa8", 50, 75, 44, 18)
    line(INK, 2.6, () => { moveTo(31, 65); quadraticTo(50, 79, 69, 65) }); cheeks("#f58e8e77", 63)
  },
  () => { // Penguin
    oval("#3a4a63", 50, 56, 68, 64)
    both(() => { oval("#ffffff", 39, 58, 28, 36) }); oval("#ffffff", 50, 69, 44, 28); eyes(56, 38); cheeks("#f7a5b288", 67)
    shape("#f6a32b", () => { moveTo(42, 63); quadraticTo(50, 58, 58, 63); quadraticTo(50, 74, 42, 63); close() })
  },
  () => { // Chick
    line("#f2b51d", 4.5, () => { moveTo(50, 28); quadraticTo(46, 18, 39, 18); moveTo(50, 28); quadraticTo(52, 17, 59, 15) })
    oval("#ffd447", 50, 58, 66, 60); eyes(54, 35, 5); cheeks("#f58e5e88", 65)
    shape("#f08a2b", () => { moveTo(42, 61); quadraticTo(50, 55, 58, 61); quadraticTo(50, 72, 42, 61); close() })
  },
  () => { // Pig
    ear("#f08fa4", "#f7bac6", 25); oval("#f9a9ba", 50, 58, 66, 58); eyes(52, 34)
    oval("#f07f98", 50, 66, 27, 19); both(() => { oval("#b9485f", 45, 66, 5, 8) }); smile(79, 5); cheeks("#ee5f7d66", 64)
  },
  () => { // Owl
    both(() => { shape("#7a5438", () => { moveTo(20, 50); lineTo(20, 20); lineTo(46, 34); close() }) })
    oval("#93694a", 50, 58, 64, 60); oval("#e9cfae", 50, 78, 36, 18)
    both(() => { dot("#fff7e8", 36, 52, 15); dot(INK, 38, 52, 8); dot("#ffffff", 35.5, 49, 2.8) })
    shape("#f6a32b", () => { moveTo(45, 60); lineTo(55, 60); lineTo(50, 71); close() })
  },
  () => { // Lion
    for (let i = 0; i < 12; i++) { const a = (i * Math.PI) / 6; dot("#c96a24", 50 + 30 * Math.cos(a), 53 + 29 * Math.sin(a), 11.5); }
    oval("#f6be62", 50, 56, 54, 50); oval("#fde8c4", 50, 68, 28, 19); eyes(53, 38); oval("#7a4326", 50, 62, 10, 7); smile(66, 6); cheeks("#f2706f55", 63)
  },
  () => { // Mouse
    both(() => { dot("#a9adb8", 23, 33, 18); dot("#f7bfcb", 23, 33, 11) })
    oval("#bfc3cd", 50, 60, 56, 50); eyes(57, 38); dot("#ee7c92", 50, 67, 4.6); smile(71, 5); cheeks("#f58ea077", 67)
  },
  () => { // Tiger
    both(() => { dot("#e98a2d", 27, 32, 12); dot("#ffe6c9", 27, 32, 6.5) })
    oval("#f59b3a", 50, 57, 66, 58)
    line("#43291b", 4, () => { moveTo(50, 30); lineTo(50, 41); moveTo(41, 32); lineTo(43, 40); moveTo(59, 32); lineTo(57, 40) })
    both(() => { line("#43291b", 4, () => { moveTo(18.5, 53); lineTo(26, 55); moveTo(19, 63); lineTo(26, 63) }) })
    oval("#fff3e2", 50, 70, 34, 23); eyes(54, 37); shape("#e0717a", () => { moveTo(45, 63); lineTo(55, 63); lineTo(50, 68); close() }); smile(68, 6)
  },
  () => { // Elephant
    both(() => { oval("#7f9bb8", 20, 51, 32, 42); oval("#f0c2cf", 21, 52, 19, 28) })
    oval("#97b1cb", 50, 52, 50, 50); eyes(50, 38); cheeks("#f58ea066", 60)
    line("#97b1cb", 14, () => { moveTo(50, 58); quadraticTo(49, 80, 60, 82) })
    line("#7f9bb8", 1.8, () => { moveTo(45, 66); lineTo(54, 66); moveTo(46, 72); lineTo(55, 71) })
  },
  () => { // Dog
    oval("#e9b978", 50, 57, 62, 58); both(() => { oval("#8c5a34", 21, 52, 18, 40, 12) })
    oval("#8c5a34", 63, 51, 18, 21); oval("#fff1de", 50, 70, 32, 25); eyes(53, 37); oval(INK, 50, 64, 12, 8.5)
    oval("#f07f8e", 50, 79, 9, 11); smile(70, 8)
  },
];
const drawn = faces.map((draw) => { out = ""; draw(); return out; });

// ---- Which animal belongs to which device ----------------------------------

const given: Record<string, number> = (() => { try { return JSON.parse(localStorage.getItem("animals") ?? "{}"); } catch { return {}; } })();

/** A number that looks like chance, but is the same for the same device everywhere. */
function chance(key: string): number {
  let h = -0x7ee3623b;
  for (let i = 0; i < key.length; i++) h = Math.imul(h ^ key.charCodeAt(i), 0x01000193);
  h = Math.imul(h ^ (h >>> 15), -0x7a143589);
  h = Math.imul(h ^ (h >>> 13), -0x3d4d51cb);
  return (h ^ (h >>> 16)) & 0x7fffffff;
}

/** An animal that another device has already is not given again, as long as there are others. */
function zoo(key: string): [string, string] {
  const c = chance(key);
  if (!(given[key] < drawn.length)) {
    const first = c % drawn.length, taken = new Set(Object.values(given));
    const free = drawn.map((_, i) => (first + i) % drawn.length).find((i) => !taken.has(i));
    given[key] = free ?? first;
    localStorage.setItem("animals", JSON.stringify(given));
  }
  return [drawn[given[key]], grounds[Math.floor(c / 251) % grounds.length]];
}

export function Animal(props: { of: string }) {
  const it = () => zoo(props.of);
  return <svg class="animal" viewBox="0 0 100 100" style={{ background: it()[1] }} innerHTML={it()[0]} aria-hidden="true" />;
}
