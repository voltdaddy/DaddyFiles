// Files on their way through the cable: a hand on the side they come from, and a beam from its two fingers to the other.
// As on the phone (Beam.kt). Here is what moves and how it is drawn; beam.tsx puts it on the screen.

/** What the beam is about to do. */
export type Force = "gather" | "fire" | "rest" | "lost" | "done";

export const forceOf = (state: string): Force =>
  state === "moving" ? "fire" : state === "paused" ? "rest" : state === "done" ? "done" : state === "stopped" || state === "reconnecting" ? "lost" : "gather";

const FLIGHT = 0.28, SMOKE = 4.4;

/** The clockwork, without anything to draw with. All times in seconds. */
export class BeamClock {
  /** Strength gathered at the fingertips, up to 1. */
  charge = 0;
  /** Since it was fired. Below 0: not yet. */
  shot = -1;
  /** Since it was over. */
  end = -1;
  /** How much of the beam there is, and how strong it is. */
  life = 1;
  power = 0.5;
  turn = 0;
  clock = 0;

  /** Nothing moves any more, until something new happens. */
  still(f: Force) {
    return (f === "done" && this.end > SMOKE) || (f === "lost" && this.life < 0.01);
  }

  step(dt: number, f: Force, speed: number) {
    this.clock += dt;
    // A slow cable is to be seen as well, so it never gets really thin while something moves.
    const strong = f === "rest" ? 0.05 : 0.45 + 0.55 * Math.min(1, speed / 200e6);
    this.power += (strong - this.power) * (1 - Math.exp(-dt * 4));
    this.turn += dt * (f === "rest" ? 3 : 16 + 34 * this.power);
    if (f === "gather") {
      this.charge += (0.5 - this.charge) * (1 - Math.exp(-dt * 3));
      [this.shot, this.life] = [-1, 1];
    } else if (f === "lost") {
      this.life *= Math.exp(-dt * 9);
      if (this.life < 0.02) [this.shot, this.charge] = [-1, 0];
    } else {
      if (this.end < 0) this.life += (1 - this.life) * (1 - Math.exp(-dt * 9));
      if (this.shot < 0) {
        this.charge += dt / 0.7;
        if (this.charge >= 1) [this.charge, this.shot, this.life] = [1, 0, 1];
      } else this.shot += dt;
      // Even the smallest file is seen to arrive.
      if (f === "done" && this.shot > FLIGHT + 0.5) {
        this.end = this.end < 0 ? 0 : this.end + dt;
        this.life = Math.max(0, 1 - this.end / 0.42);
      }
    }
  }
}

const GOLD = "#ffc21a", CORE = "#fffbe6", COIL = "#8b3fe0", COIL_BACK = "#c9a2f5", SKIN = "#f4c49e", SHADE = "#e3a87d", INK = "#6b3f26", SHINE = "#fbe6d6", SMOKE_GREY = "#8d9891";
const HAND = 0.7, TIP = 133 * HAND;
/** The height at which it flies. */
export const MIDDLE = 92;

const PITCH = 23.8, TALL = 23, HIGH = 26, CONE = 14;
type Lines = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;

/** The spiral, only the half before the beam or the half behind it. */
function thread(g: Lines, front: boolean, from: number, to: number, middle: number, high: number, turn: number, cone: boolean) {
  g.lineCap = g.lineJoin = "round";
  g.strokeStyle = front ? COIL : COIL_BACK;
  g.lineWidth = front ? 3.2 : 2.3;
  g.beginPath();
  let on = false;
  for (let x = from; x <= to; x += 0.8) {
    const p = ((x - from) * 2 * Math.PI) / PITCH - turn;
    if (Math.cos(p) > 0 !== front) { on = false; continue; }
    const y = middle + Math.sin(p) * high * (cone ? Math.min(1, 0.3 + (x - from) / 20) : 1);
    if (on) g.lineTo(x, y); else g.moveTo(x, y);
    on = true;
  }
  g.stroke();
}

/** What never changes is drawn once and then only moved: that is a small part of the work, and the files need the rest. */
export class BeamArt {
  private coils: OffscreenCanvas[];
  private palm: OffscreenCanvas;
  readonly dots: number;
  readonly wide: number;
  constructor(dots: number, wide: number) {
    [this.dots, this.wide] = [dots, wide];
    const picture = (w: number, h: number, draw: (g: OffscreenCanvasRenderingContext2D) => void) => {
      const c = new OffscreenCanvas(Math.ceil(w * dots), Math.ceil(h * dots)), g = c.getContext("2d")!;
      g.scale(dots, dots);
      draw(g);
      return c;
    };
    this.coils = [true, false].map((front) => picture(wide + PITCH, 2 * HIGH, (g) => thread(g, front, 0, wide + PITCH, HIGH, TALL, 0, false)));
    this.palm = picture(168 * HAND, 60 * HAND, (g) => { g.scale(HAND, HAND); g.translate(30, 21); g.lineCap = g.lineJoin = "round"; hand(g); });
  }
  hand(g: CanvasRenderingContext2D, x: number, y: number) {
    g.drawImage(this.palm, x - 30 * HAND, y - 21 * HAND, this.palm.width / this.dots, this.palm.height / this.dots);
  }
  /** The spiral wanders along the beam, which is the same as turning. */
  coil(g: CanvasRenderingContext2D, front: boolean, from: number, to: number, high: number, turn: number) {
    // Where it leaves the fingers it is still narrow. This little piece is drawn anew each time.
    const cone = Math.min(from + CONE, to), long = to - cone;
    thread(g, front, from, cone, MIDDLE, high, turn, true);
    if (long < 1) return;
    const phase = (((cone - from - (turn / (2 * Math.PI)) * PITCH) % PITCH) + PITCH) % PITCH, c = this.coils[front ? 0 : 1], tall = (HIGH * high) / TALL;
    g.drawImage(c, phase * this.dots, 0, Math.min(long * this.dots, c.width - phase * this.dots), c.height, cone, MIDDLE - tall, long, 2 * tall);
  }
}

/** In pixels of the page. The side the files come from is on the left. */
export function drawBeam(g: CanvasRenderingContext2D, b: BeamClock, wide: number, art: BeamArt) {
  const Y = MIDDLE, fired = b.shot >= 0;
  const kick = fired ? 7 * Math.exp(-b.shot * 7) : -3 * b.charge;
  const shake = (fired ? 1.1 * b.power * b.life : 0.9 * b.charge) * Math.sin(b.clock * 59);
  const from = TIP - kick, to = wide - 92;
  const line = (x1: number, y1: number, x2: number, y2: number, w: number, c: string) => { g.strokeStyle = c; g.lineWidth = w; g.beginPath(); g.moveTo(x1, y1); g.lineTo(x2, y2); g.stroke(); };
  const dot = (x: number, y: number, r: number, c: string, a = 1) => { g.globalAlpha = a; g.fillStyle = c; g.beginPath(); g.arc(x, y, Math.max(0, r), 0, 7); g.fill(); g.globalAlpha = 1; };
  g.lineCap = g.lineJoin = "round";
  if (fired && b.life > 0.01) {
    const head = from + (to - from) * Math.min(1, b.shot / FLIGHT), high = (14 + 9 * b.power) * b.life;
    art.coil(g, false, from, head, high, b.turn);
    g.globalAlpha = 0.3;
    line(from, Y, head, Y, (18 + 8 * b.power) * b.life, GOLD);
    g.globalAlpha = 1;
    line(from, Y, head, Y, (11 + 5 * b.power) * b.life, GOLD);
    line(from, Y, head, Y, (5 + 3 * b.power) * b.life, CORE);
    art.coil(g, true, from, head, high, b.turn);
    if (head >= to) for (let i = 0; i < 11; i++) {
      const h = (b.clock / 0.36 + i * 0.37) % 1, angle = 1.7 + ((i * 2.1) % 2.9);
      dot(to + Math.cos(angle) * h * 34, Y + Math.sin(angle) * h * 40 * (i % 2 ? 1 : -1), 2.8 * (1 - h) + 0.8, i % 2 ? GOLD : COIL, (1 - h) * b.life);
    }
    dot(from - 3, Y + shake, (9 + 3 * b.power) * b.life, GOLD, b.life);
    dot(from - 3, Y + shake, (5 + 2 * b.power) * b.life, CORE, b.life);
  }
  art.hand(g, -kick, Y + shake);
  if (!fired && b.charge > 0.02) {
    for (let i = 0; i < 16; i++) {
      const angle = i * 2.4 + b.clock * 6, r = (1 - ((b.clock * 1.6 + i / 16) % 1)) * 44;
      dot(from + Math.cos(angle) * r, Y + Math.sin(angle) * r, 2.2, i % 2 ? GOLD : COIL, 0.85 * Math.min(1, b.charge * 2));
    }
    dot(from, Y, 3 + 9 * b.charge + Math.sin(b.clock * 40), GOLD);
    dot(from, Y, 1.5 + 5.5 * b.charge, CORE);
  }
  if (b.end >= 0) {
    for (let i = 0; i < 20; i++) {
      const s = b.end - 0.25 - i * 0.13, q = s / 1.5, side = i % 2;
      if (s >= 0 && s <= 1.5) dot(from - (side ? 9 : 4) + Math.sin(i * 1.9 + s * 3.2) * (2 + 9 * q), Y + (side ? -3 : 3) - s * 46, 2.2 + 9 * q, SMOKE_GREY, 0.42 * (1 - q) * Math.min(1, s * 8));
    }
    const h = b.end / 0.75;
    if (h < 1) for (const part of [1, 0.6]) {
      g.globalAlpha = 1 - h;
      g.strokeStyle = part === 1 ? GOLD : COIL;
      g.lineWidth = 6 * (1 - h) + 1;
      g.beginPath();
      g.arc(wide - 56, Y, 38 + 64 * h * part, 0, 7);
      g.stroke();
    }
    g.globalAlpha = 1;
  }
}

/** Seen from the side, pointing to the right: forefinger and middle finger out, the others closed. */
function hand(g: Lines) {
  const line = (x1: number, y1: number, x2: number, y2: number, w: number, c: string) => { g.strokeStyle = c; g.lineWidth = w; g.beginPath(); g.moveTo(x1, y1); g.lineTo(x2, y2); g.stroke(); };
  const finger = (x1: number, y1: number, x2: number, y2: number, w: number, c = SKIN) => { line(x1, y1, x2, y2, w + 4.4, INK); line(x1, y1, x2, y2, w, c); };
  const shape = (c: string) => { g.fillStyle = c; g.strokeStyle = INK; g.lineWidth = 2.2; g.fill(); g.stroke(); };
  g.beginPath(); g.moveTo(-30, -13); g.lineTo(44, -13); g.lineTo(44, 21); g.lineTo(-30, 25); g.closePath(); shape(SKIN);
  // The middle finger is the longer one, and lies behind.
  finger(74, 7, 125, 7, 12, SHADE);
  finger(72, -5, 115, -5, 12);
  g.beginPath(); g.moveTo(42, -14); g.quadraticCurveTo(58, -20, 76, -12); g.quadraticCurveTo(84, 4, 80, 24); g.quadraticCurveTo(64, 34, 46, 26); g.quadraticCurveTo(38, 8, 42, -14); g.closePath(); shape(SKIN);
  g.fillStyle = SKIN; g.fillRect(70, -10.9, 13, 11.6);
  finger(74, 27, 82, 27, 8);
  finger(72, 17.5, 86, 17.5, 10);
  finger(54, 3, 76, 13, 11);
  line(112, -8.4, 117, -7.6, 2, SHINE); line(122, 3.6, 127, 4.4, 2, SHINE); line(73, 10.2, 77, 12, 2, SHINE);
  g.beginPath(); g.roundRect(18, -18, 18, 45, 6); shape(COIL);
}
