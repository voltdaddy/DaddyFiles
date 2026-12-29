// The devices around this PC: round waves from the middle, near devices near, far ones far. As on the phone (Radar.kt).
import { createMemo, createSignal, For, onCleanup, onMount } from "solid-js";
import { Animal } from "./animals";
import { type Device, now, picked, theme, toggle } from "./core";
import { nameLines, places } from "./places";

const still = matchMedia("(prefers-reduced-motion: reduce)");
/** Three waves are on their way at a time, so one leaves every third of this. */
const BEAT = 4200;
const LEAST = 38;
/** The outer ring lies just inside. */
const most = (w: number, h: number, edge = 2) => Math.min(w, h) / 2 - edge;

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
