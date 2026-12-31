// Files on their way over Wi-Fi to one device: two hands, and a wave of plasma from their palms. The phone has the same (Wave.kt).
// Here is what moves. wave.ts draws it.
import type { Force } from "./beam.ts";

export const FLIGHT = 0.34;
const STEAM = 2.9;
/** Where the hands and the other device are, in pixels of the page. */
export const SIZE = 0.147, PALM: [number, number] = [(864 - 236) * SIZE, 668 * SIZE], LEFT = -15, HEIGHT = 130, MOUTH = PALM[0] + LEFT, OTHER = 52;

/** The clockwork, without anything to draw with. All times in seconds. */
export class WaveClock {
  /** What is gathered, up to 1. */
  charge = 0;
  /** Since it was fired. Below 0: not yet. */
  shot = -1;
  /** How far the end of the wave has run after its head, when it was cut off. */
  cut = 0;
  /** Since it was over. */
  end = -1;
  /** How much of it there is, and how strong it is. */
  life = 1;
  power = 0.5;
  clock = 0;
  /** How far the hands are thrown forward, and how fast they move. */
  push = 0;
  private pace = 0;
  /** What lies between the palms, how much lightning there is around it, and how much it draws in. */
  ball = 0;
  arcs = 0;
  pull = 0;
  flash = 9;
  /** From 0 to 1, how fast the files go, and how far the current has run. A slow one creeps, a fast one shoots. */
  rush = 0.3;
  flow = 0;

  /** Nothing moves any more, until something new happens. */
  still(f: Force) {
    return (f === "done" && this.end > STEAM) || (f === "lost" && this.shot < 0 && this.ball < 0.1);
  }
  get half() {
    return 14 + 13 * this.power;
  }

  step(dt: number, f: Force, speed: number) {
    const ease = (from: number, to: number, rate: number) => from + (to - from) * (1 - Math.exp(-dt * rate));
    this.clock += dt;
    this.flash += dt;
    const fast = Math.min(1, speed / 90e6);
    this.power = ease(this.power, 0.35 + 0.65 * fast, 4);
    this.rush = ease(this.rush, fast, 4);
    this.flow += dt * (0.3 + 2.5 * this.rush ** 1.25);
    const flying = this.shot >= 0;
    if (flying) this.shot += dt;
    if (f === "gather") {
      this.charge = ease(this.charge, 0.72, 1.7);
      [this.shot, this.end, this.life, this.cut] = [-1, -1, 1, 0];
    } else if (f === "lost") {
      this.life *= Math.exp(-dt * 6);
      if (this.life < 0.02) [this.shot, this.charge, this.cut] = [-1, 0, 0];
    } else if (f === "rest") {
      this.life = ease(this.life, 1, 9);
      // What is on its way still arrives. After that all the strength stays between the palms.
      if (flying && this.shot > FLIGHT) {
        this.cut += dt / 0.3;
        if (this.cut >= 1) [this.shot, this.cut] = [-1, 0];
      }
      if (this.shot < 0) this.charge = ease(this.charge, 1, 5);
    } else if (this.end < 0) {
      this.life = ease(this.life, 1, 9);
      if (this.shot < 0) {
        this.charge = Math.min(1, this.charge + dt / 0.6);
        if (this.charge >= 1) {
          [this.shot, this.cut, this.flash] = [0, 0, 0];
          this.pace += 230;
        }
      } else if (this.cut > 0) this.cut = Math.max(0, this.cut - dt / 0.2);
      // Even the smallest file is seen to arrive.
      if (f === "done" && this.shot > FLIGHT + 0.6) this.end = 0;
    } else {
      this.end += dt;
      this.charge = ease(this.charge, 0, 7);
      if (this.shot >= 0) {
        this.cut += dt / 0.32;
        if (this.cut >= 1) [this.shot, this.cut] = [-1, 0];
      }
    }
    const fired = this.shot >= 0 && this.cut === 0, over = this.end >= 0;
    this.ball = ease(this.ball, (over ? 0 : fired ? this.half * 1.16 : f === "rest" ? 27 : 5 + 17 * this.charge) * this.life, f === "rest" ? 9 : 16);
    if (f === "lost" && this.shot < 0) this.ball = ease(this.ball, 0, 14);
    this.arcs = ease(this.arcs, f === "rest" ? 1 : over || f === "lost" ? 0 : fired ? 0.34 : 0.65 * this.charge, 7);
    this.pull = ease(this.pull, f === "gather" ? 1 : f === "rest" ? 0.4 : 0, 6);
    // The hands are drawn back while they gather, and thrown forward by the shot. A spring does the rest.
    const to = this.shot >= 0 ? 5 : over ? 0 : f === "rest" ? -8 : -13 * this.charge;
    this.pace += ((to - this.push) * 210 - this.pace * 19) * dt;
    this.push = Math.min(13, this.push + this.pace * dt);
  }

  /** Where the ball is now, and how the hands tremble: hardly at all when the files crawl, and with all their might when they shoot. */
  middle() {
    const live = Math.min(1, this.ball / 20), T = this.clock, much = live * (this.shot >= 0 ? 0.25 + 4.6 * this.rush ** 1.5 : 0.7);
    const shake = much * (0.62 * Math.sin(T * 61) + 0.38 * Math.sin(T * 97 + 1)), jolt = much * (0.55 * Math.sin(T * 73 + 2) + 0.45 * Math.sin(T * 41)) * 0.55;
    return { x: MOUTH + this.push + jolt, y: HEIGHT + shake * 0.6, shake, jolt, live };
  }

  /** From where to where the wave reaches. It ends at the picture of the other device. */
  reach(wide: number) {
    const from = this.middle().x, end = wide - OTHER - 36 + 1.2 * Math.sin(this.clock * 27);
    const gone = 1 - (1 - Math.min(1, Math.max(0, this.shot) / FLIGHT)) ** 1.6;
    return { tip: from + (end - from) * gone, tail: this.cut > 0 ? from + (end - from) * this.cut : -999 };
  }
}
