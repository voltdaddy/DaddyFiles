// The devices around this PC: round waves from the middle, near devices near, far ones far. As on the phone (Radar.kt).
import { createMemo, createSignal, For, onCleanup, onMount } from "solid-js";
import { Animal } from "./animals";
import { type Device, now, picked, theme, toggle } from "./core";

const still = matchMedia("(prefers-reduced-motion: reduce)");
/** Three waves are on their way at a time, so one leaves every third of this. */
const BEAT = 4200;
/** What a device takes, with its name, and what this PC takes in the middle. */
const BOX = { w: 118, h: 98, middle: 104 };
const LEAST = 38;
/** The outer ring lies just inside. */
const most = (w: number, h: number, edge = 2) => Math.min(w, h) / 2 - edge;

/** At most two lines of 17 letters. Breaks at a space where there is a good one, and says so when something is missing. */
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
function places(keys: string[], far: number[], width: number, height: number): [number, number][] {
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
      if (j >= 0) at[j][axis] -= push;
    }
    at[i] = [within(at[i][0], rx), within(at[i][1], ry)];
  }
  return at;
}

/** Rings and waves, drawn with exactly as many dots as the screen has. */
function Waves() {
  let canvas!: HTMLCanvasElement;
  onMount(() => {
    const ctx = canvas.getContext("2d")!;
    let frame = 0, w = 0, h = 0, green = "", soft = "", dressed = "";
    const sizes = new ResizeObserver(([e]) => {
      const box = e.devicePixelContentBoxSize?.[0];
      w = canvas.width = box ? box.inlineSize : Math.round(e.contentRect.width * devicePixelRatio);
      h = canvas.height = box ? box.blockSize : Math.round(e.contentRect.height * devicePixelRatio);
      if (still.matches) draw(0);
    });
    sizes.observe(canvas, { box: "device-pixel-content-box" });
    const dark = matchMedia("(prefers-color-scheme: dark)");
    const draw = (t: number) => {
      if (!still.matches) frame = requestAnimationFrame(draw);
      const dress = theme() + dark.matches;
      if (dress !== dressed) {
        const s = getComputedStyle(canvas);
        [green, soft, dressed] = [s.getPropertyValue("--green"), s.getPropertyValue("--soft"), dress];
      }
      const dot = devicePixelRatio, least = LEAST * dot, far = most(w, h, 2 * dot);
      ctx.clearRect(0, 0, w, h);
      const ring = (r: number) => { ctx.beginPath(); ctx.arc(w / 2, h / 2, r, 0, 2 * Math.PI); };
      ctx.strokeStyle = soft;
      ctx.lineWidth = 1.5 * dot;
      for (let i = 1; i <= 3; i++) { ring(least + ((far - least) * i) / 3); ctx.stroke(); }
      if (still.matches) return;
      ctx.strokeStyle = ctx.fillStyle = green;
      ctx.lineWidth = 2 * dot;
      for (let i = 0; i < 3; i++) {
        const part = (t / BEAT + i / 3) % 1, fade = (1 - part) ** 2;
        ring(least + (far - least) * part);
        ctx.globalAlpha = 0.16 * fade;
        ctx.fill();
        ctx.globalAlpha = 0.65 * fade;
        ctx.stroke();
      }
      ctx.globalAlpha = 1;
    };
    if (!still.matches) frame = requestAnimationFrame(draw);
    onCleanup(() => (cancelAnimationFrame(frame), sizes.disconnect()));
  });
  return <canvas ref={canvas} aria-hidden="true" />;
}

export function Radar(props: { devices: Device[]; badge: (d: Device, on: boolean) => unknown; about: (d: Device) => string }) {
  let field!: HTMLDivElement;
  const [size, setSize] = createSignal([340, 400]);
  onMount(() => {
    const sizes = new ResizeObserver(([e]) => setSize([e.contentRect.width, e.contentRect.height]));
    sizes.observe(field);
    onCleanup(() => sizes.disconnect());
  });
  // By key, so that news about a device moves it and does not make it anew.
  const keys = createMemo(() => props.devices.map((d) => d.key), undefined, { equals: (a, b) => a.join() === b.join() });
  const far = (key: string) => props.devices.find((d) => d.key === key)?.far ?? 0.55;
  const at = createMemo(() => new Map(places(keys(), keys().map(far), size()[0], size()[1]).map((p, i) => [keys()[i], p])));

  const One = (p: { of: string }) => {
    let last = props.devices.find((d) => d.key === p.of)!;
    const d = () => (last = props.devices.find((d) => d.key === p.of) ?? last);
    const on = () => picked().has(p.of);
    // It starts in the middle, and goes to its place with the next frame.
    const [out, setOut] = createSignal(false);
    // On whole dots, or the letters would be soft.
    const place = () => (out() ? at().get(p.of) ?? [0, 0] : [0, 0]).map((v) => Math.round(v * devicePixelRatio) / devicePixelRatio);
    let floats!: HTMLElement, lifts!: HTMLElement;
    onMount(() => {
      requestAnimationFrame(() => requestAnimationFrame(() => setOut(true)));
      if (still.matches) return;
      const soft = "cubic-bezier(0.37, 0, 0.63, 1)";
      // A slow breath, each at its own time. The browser moves all this without this program doing anything.
      floats.animate([{ transform: "translateY(-3px)" }, { transform: "translateY(3px)" }], { duration: BEAT / 2, iterations: Infinity, direction: "alternate", easing: soft, delay: -Math.random() * BEAT });
      // The wave lifts whoever it passes: on the same clock as the drawing, by how long a wave takes to get here.
      const lift = lifts.animate([{ transform: "scale(1)", easing: soft }, { transform: "scale(1.075)", easing: soft }, { transform: "scale(1)" }], { duration: BEAT / 3, iterations: Infinity });
      const time = () => {
        const [x, y] = at().get(p.of) ?? [0, 0], [w, h] = size();
        return ((Math.hypot(x, y) - LEAST) / (most(w, h) - LEAST)) * BEAT - BEAT / 6;
      };
      lift.startTime = time() - BEAT;
    });
    return (
      <button class="one" style={{ transform: `translate(${place()[0]}px, ${place()[1]}px)` }} aria-pressed={on()} aria-label={`${d().name}, ${d().phone ? "phone" : "PC"}`} title={props.about(d())} onClick={() => toggle(p.of)}>
        <span class="pop">
          <span class="face" ref={floats}><span ref={lifts}><span class="size" style={{ scale: String(1.06 - 0.2 * far(p.of)) }}><Animal of={p.of} /><em>{props.badge(d(), on()) as Element}</em></span></span></span>
          <For each={nameLines(d().name)}>{(l) => <b>{l}</b>}</For>
        </span>
      </button>
    );
  };

  return (
    <div class="radar" classList={{ tall: props.devices.length > 4 }} ref={field}>
      <Waves />
      <div class="me"><Animal of={now.id} /><b>This PC</b></div>
      <For each={keys()}>{(k) => <One of={k} />}</For>
    </div>
  );
}
