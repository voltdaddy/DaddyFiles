// Draws the wave (wave-clock.ts) in three layers: the hands, the plasma on the graphics chip, and what flies about.
import handsUrl from "../../art/hands.webp";
import litUrl from "../../art/hands-lit.webp";
import plasma from "../../art/plasma.glsl?raw";
import { FLIGHT, HEIGHT, LEFT, OTHER, PALM, SIZE, type WaveClock } from "./wave-clock";

type Lines = CanvasRenderingContext2D;
const picture = (from: string) => { const i = new Image(); i.src = from; return i; };
/** Read when the first files go, and kept. */
let pictures: [HTMLImageElement, HTMLImageElement] | undefined;

/** The hands in just the size in which they are shown. A browser that makes a picture much smaller at once leaves jagged lines. */
class Hands {
  private sheets: HTMLCanvasElement[];
  readonly dots: number;
  constructor(dots: number) {
    this.dots = dots;
    this.sheets = pictures!.map((image) => {
      const w = Math.ceil(864 * SIZE * dots), h = Math.ceil(1152 * SIZE * dots);
      let from: CanvasImageSource = image, [fw, fh] = [image.naturalWidth, image.naturalHeight];
      const smaller = (w: number, h: number) => { const c = document.createElement("canvas"); [c.width, c.height] = [w, h]; const g = c.getContext("2d")!; g.imageSmoothingQuality = "high"; g.drawImage(from, 0, 0, w, h); return c; };
      while (fw / 2 > w) from = smaller((fw = fw >> 1), (fh = fh >> 1));
      return smaller(w, h);
    });
  }
  draw(g: Lines, b: WaveClock) {
    const m = b.middle(), [w, h] = [864 * SIZE, 1152 * SIZE];
    g.save();
    g.translate(LEFT, HEIGHT + 6);
    g.rotate((b.shot >= 0 ? 0.02 : 0.0058 * b.push) + m.shake * 0.003);
    g.translate(b.push + m.jolt, m.shake * 0.5 - PALM[1] - 6);
    g.drawImage(this.sheets[0], 0, 0, w, h);
    // Over them the same hands in the light of what they hold.
    g.globalAlpha = Math.max(0, Math.min(1, m.live * (0.84 + 0.1 * Math.sin(b.clock * 37) + 0.12 * b.arcs * Math.sin(b.clock * 83))));
    g.drawImage(this.sheets[1], 0, 0, w, h);
    g.restore();
  }
}

/** Always the same number for the same question, from 0 to 1. */
const some = (i: number, k: number) => { const s = Math.sin(i * 127.1 + k * 311.7) * 43758.5453; return s - Math.floor(s); };

/** A soft spot of light or steam, without any edge. */
function puff(g: Lines, x: number, y: number, r: number, c: string, a: number) {
  if (r <= 0.2 || a <= 0.01) return;
  const s = g.createRadialGradient(x, y, 0, x, y, r);
  s.addColorStop(0, `rgba(${c},${a})`); s.addColorStop(0.45, `rgba(${c},${a * 0.5})`); s.addColorStop(1, `rgba(${c},0)`);
  g.fillStyle = s;
  g.fillRect(x - r, y - r, 2 * r, 2 * r);
}

function sparks(g: Lines, b: WaveClock, wide: number, night: boolean) {
  const m = b.middle(), tip = wide - OTHER - 36;
  if (b.shot > FLIGHT) for (let i = 0; i < 12; i++) {
    // Thrown off by the head, and left behind along its sides.
    const q = (b.flow / (0.6 + 0.4 * some(i, 6)) + some(i, 7)) % 1, side = i % 2 ? 1 : -1;
    puff(g, tip - 4 - q * (34 + 40 * some(i, 8)), HEIGHT + side * (b.half * (0.5 + 1.15 * Math.sqrt(q)) + 6 * some(i, 9)), 2.3 * (1 - q) + 0.7, night ? "150,220,255" : "40,140,255", 0.95 * (1 - q) * b.life * (1 - b.cut));
  }
  if (b.end < 0) return;
  puff(g, wide - OTHER, HEIGHT, 40 + 75 * Math.min(1, b.end / 0.7), "90,185,255", 0.55 * Math.max(0, 1 - b.end / 0.7) * Math.min(1, b.end * 9));
  // Steam from the palms.
  for (let i = 0; i < 18; i++) {
    const s = b.end - 0.25 - i * 0.055, q = s / 1.6;
    if (s < 0 || q > 1) continue;
    puff(g, m.x - 24 + some(i, 1) * 36 + Math.sin(i * 1.9 + s * 3) * (2 + 8 * q), m.y + (some(i, 2) - 0.5) * 50 - s * 40, 7 + 17 * q, night ? "200,216,208" : "120,134,127", 0.5 * (1 - q) * Math.min(1, s * 6));
  }
  // And some stars where it arrived.
  for (let i = 0; i < 14; i++) {
    const q = b.end - 0.15 - some(i, 3) * 0.6;
    if (q < 0 || q > 1) continue;
    const a = some(i, 4) * 6.283, r = 42 + 30 * q, z = 5.5 * Math.sin(q * Math.PI), x = wide - OTHER + Math.cos(a) * r, y = HEIGHT + Math.sin(a) * r;
    puff(g, x, y, z * 1.8, "70,165,255", 0.5);
    g.fillStyle = night ? "#dff5ff" : "#3d9bff";
    g.beginPath();
    for (let k = 0; k < 8; k++) { const d = k % 2 ? z * 0.24 : z, e = (k * Math.PI) / 4; g.lineTo(x + Math.cos(e) * d, y + Math.sin(e) * d); }
    g.fill();
  }
}

/** The plasma, dot by dot. The text is the same as on the phone. */
class Plasma {
  private g: WebGLRenderingContext;
  private at: (name: string) => WebGLUniformLocation | null;
  constructor(canvas: HTMLCanvasElement) {
    const g = (this.g = canvas.getContext("webgl", { premultipliedAlpha: true, antialias: false })!);
    if (!g) throw new Error("no WebGL");
    const p = g.createProgram()!;
    const add = (kind: number, text: string) => {
      const s = g.createShader(kind)!;
      g.shaderSource(s, text);
      g.compileShader(s);
      if (!g.getShaderParameter(s, g.COMPILE_STATUS)) throw new Error(g.getShaderInfoLog(s) ?? "no shader");
      g.attachShader(p, s);
    };
    add(g.VERTEX_SHADER, "attribute vec2 a; void main() { gl_Position = vec4(a, 0., 1.); }");
    add(g.FRAGMENT_SHADER, `precision highp float;\nuniform float dots;\n${plasma}\nvoid main() { gl_FragColor = plasma(vec2(gl_FragCoord.x / dots, size.y - gl_FragCoord.y / dots)); }`);
    g.bindAttribLocation(p, 0, "a");
    g.linkProgram(p);
    g.useProgram(p);
    g.bindBuffer(g.ARRAY_BUFFER, g.createBuffer());
    g.bufferData(g.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), g.STATIC_DRAW);
    g.enableVertexAttribArray(0);
    g.vertexAttribPointer(0, 2, g.FLOAT, false, 0, 0);
    const known = new Map<string, WebGLUniformLocation | null>();
    this.at = (name) => { if (!known.has(name)) known.set(name, g.getUniformLocation(p, name)); return known.get(name)!; };
  }
  draw(b: WaveClock, wide: number, tall: number, dots: number, back: boolean, night: boolean) {
    const g = this.g, m = b.middle(), { tip, tail } = b.reach(wide);
    g.viewport(0, 0, g.drawingBufferWidth, g.drawingBufferHeight);
    g.uniform2f(this.at("size"), wide, tall);
    g.uniform2f(this.at("at"), m.x, m.y);
    const all = {
      dots, flip: +back, T: b.clock % 600, F: b.flow % 600, tip, tail, half_: b.half, ball: b.ball, fired: +(b.shot >= 0), life: b.life, arcs: b.arcs * Math.min(1, b.ball / 9),
      pull: b.pull * Math.min(1, b.charge * 2), flash: Math.max(0, 1 - b.flash / 0.3), night: +night,
    };
    for (const [name, value] of Object.entries(all)) g.uniform1f(this.at(name), value);
    g.drawArrays(g.TRIANGLES, 0, 3);
  }
  /** The graphics chip has only so many places for things like this. */
  close() {
    this.g.getExtension("WEBGL_lose_context")?.loseContext();
  }
}

/** Without a graphics chip, or with a slow one: the same shapes, plain. */
function plain(g: Lines, b: WaveClock, wide: number) {
  const m = b.middle(), { tip, tail } = b.reach(wide), half = b.half, nose = half * 1.95;
  const smooth = (a: number, z: number, x: number) => { const t = Math.max(0, Math.min(1, (x - a) / (z - a))); return t * t * (3 - 2 * t); };
  if (b.shot >= 0) for (const [part, colour] of [[1.35, "rgba(61,155,255,.16)"], [1.12, "rgba(61,155,255,.3)"], [0.94, "#1f6fe5"], [0.8, "#3d9bff"], [0.6, "#7fd4ff"], [0.38, "#fff"]] as [number, string][]) {
    const from = Math.max(m.x, tail), high = (x: number) => {
      const back = tip - x, h = back < nose ? half * 1.62 * (Math.max(0, back) / nose) ** 0.44 : half * (1.62 - 0.64 * smooth(nose, nose * 3, back));
      return h * part * b.life * (tail > 0 ? smooth(tail, tail + half * 2.6, x) : 1) * (1 + 0.05 * Math.sin(x * 0.07 - b.flow * 9) + 0.04 * Math.sin(x * 0.16 - b.flow * 17));
    };
    g.fillStyle = colour;
    g.beginPath();
    g.moveTo(from, m.y);
    for (let x = from; x < tip; x += 3) g.lineTo(x, m.y - high(x));
    g.lineTo(tip, m.y);
    for (let x = tip; x > from; x -= 3) g.lineTo(x, m.y + high(x));
    g.fill();
  }
  if (b.ball < 0.6) return;
  puff(g, m.x, m.y, b.ball * 2.3, "61,155,255", 0.7);
  const s = g.createRadialGradient(m.x, m.y, 0, m.x, m.y, b.ball);
  s.addColorStop(0, "#fff"); s.addColorStop(0.4, "#d8f5ff"); s.addColorStop(0.7, "#7fd4ff"); s.addColorStop(0.9, "#3d9bff"); s.addColorStop(1, "rgba(31,111,229,0)");
  g.fillStyle = s;
  g.beginPath(); g.arc(m.x, m.y, b.ball, 0, 7); g.fill();
  const now = Math.floor(b.clock * 12);
  g.lineCap = g.lineJoin = "round";
  for (let i = 0; i < 5; i++) {
    if (some(now, i) > b.arcs) continue;
    let a = some(now, i + 9) * 6.283, r = b.ball * 0.9;
    g.beginPath();
    for (let k = 0; k < 6; k++) { g.lineTo(m.x + Math.cos(a) * r, m.y + Math.sin(a) * r); r += 4 + 5 * some(now, i * 7 + k); a += (some(now, i * 5 + k + 20) - 0.5) * 0.7; }
    g.strokeStyle = "#3d9bff"; g.lineWidth = 2.6; g.stroke();
    g.strokeStyle = "#fff"; g.lineWidth = 1.1; g.stroke();
  }
}

/** The plasma is soft anyway, so it needs no more dots than this for each pixel of the page. */
const SOFT = 1.6;
/** Once it was too much for this PC, it stays plain. */
let weak = false;

export class WavePainter {
  private hands?: Hands;
  private plasma?: Plasma;
  private late = 0;
  private layers: HTMLCanvasElement[];
  constructor(layers: HTMLCanvasElement[]) {
    this.layers = layers;
    pictures ??= [picture(handsUrl), picture(litUrl)];
    if (!weak) try { this.plasma = new Plasma(layers[1]); } catch (e) { weak = true; console.warn("plain wave:", e); }
  }
  /** Told how long each picture took. The files come first, so a weak PC gets the plain one. */
  took(seconds: number) {
    this.late = seconds > 0.034 ? this.late + 1 : Math.max(0, this.late - 1);
    if (this.late > 45 && !document.hidden) weak = true;
  }
  paint(b: WaveClock, w: number, h: number, wide: number, tall: number, back: boolean, night: boolean) {
    if (!w || !wide) return;
    const dots = w / wide, soft = Math.min(SOFT, dots);
    this.layers.forEach((c, i) => {
      const [cw, ch] = i === 1 ? [Math.round(wide * soft), Math.round(tall * soft)] : [w, h];
      if (c.width !== cw || c.height !== ch) [c.width, c.height] = [cw, ch];
    });
    const [under, over] = [this.layers[0], this.layers[2]].map((c) => {
      const g = c.getContext("2d")!;
      g.setTransform(1, 0, 0, 1, 0, 0);
      g.clearRect(0, 0, w, h);
      // The side the files come from is always drawn on the left, and turned round when it is not.
      if (back) g.setTransform(-dots, 0, 0, dots, w, 0); else g.setTransform(dots, 0, 0, dots, 0, 0);
      return g;
    });
    if (pictures!.every((p) => p.complete && p.naturalWidth)) {
      if (this.hands?.dots !== dots) this.hands = new Hands(dots);
      this.hands.draw(under, b);
    }
    this.layers[1].hidden = weak;
    if (weak) plain(over, b, wide); else this.plasma?.draw(b, wide, tall, soft, back, night);
    sparks(over, b, wide, night);
  }
  close() {
    this.plasma?.close();
  }
}
