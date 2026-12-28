// Movement. News comes about eight times a second; the screen is drawn 60 to 240 times. Everything here fills the
// steps in between, and touches only transforms and one canvas, so the text around it is never drawn again.
import { createEffect, onCleanup, onMount } from "solid-js";
import { flow, theme } from "./core";

const still = matchMedia("(prefers-reduced-motion: reduce)");

/** Calls `draw` with a value that glides to `target`. Runs only while there is something left to glide. */
export function glide(target: () => number, draw: (v: number) => void, softness = 110) {
  let value = NaN, frame = 0, last = 0;
  const step = (t: number) => {
    const to = target();
    value += (to - value) * (1 - Math.exp(-Math.min(t - last, 64) / softness));
    last = t;
    if (Math.abs(to - value) < Math.abs(to) * 0.0005 + 1e-4) value = to;
    draw(value);
    frame = value === to ? 0 : requestAnimationFrame(step);
  };
  createEffect(() => {
    const to = target();
    if (Number.isNaN(value) || still.matches) {
      value = to;
      draw(to);
    } else if (!frame && value !== to) {
      last = performance.now();
      frame = requestAnimationFrame(step);
    }
  });
  onCleanup(() => cancelAnimationFrame(frame));
}

export function Bar(props: { part: number }) {
  let fill!: HTMLElement;
  onMount(() => glide(() => props.part, (v) => (fill.style.transform = `translateX(${(Math.min(1, Math.max(0, v)) - 1) * 100}%)`)));
  return <div class="bar" role="progressbar" aria-valuenow={Math.round(props.part * 100)}><i ref={fill} /></div>;
}

/** The big number. */
export function Speed(props: { value: number }) {
  let text!: HTMLElement, unit!: HTMLElement;
  onMount(() => {
    let shown = "", shownUnit = "";
    glide(() => props.value, (v) => {
      const mega = v >= 1e6 || props.value === 0;
      const n = String(Math.round(mega ? v / 1e6 : v / 1e3)), u = mega ? "MB/s" : "KB/s";
      if (n !== shown) text.textContent = shown = n;
      if (u !== shownUnit) unit.textContent = shownUnit = u;
    }, 160);
  });
  return <p class="speed"><b ref={text} /><span ref={unit} /></p>;
}

const SPAN = 30_000;

/** The speed of the last half minute, moving on with the clock and not with the news. */
export function Graph() {
  let canvas!: HTMLCanvasElement;
  onMount(() => {
    const ctx = canvas.getContext("2d")!;
    const points: { t: number; v: number }[] = [];
    let frame = 0, top = 1, seen = 0, w = 0, h = 0, green = "", soft = "";
    const colours = () => {
      const s = getComputedStyle(canvas);
      green = s.getPropertyValue("--green");
      soft = s.getPropertyValue("--soft");
    };
    createEffect(() => (theme(), queueMicrotask(colours)));
    const sizes = new ResizeObserver(([e]) => {
      // Exactly as many dots as the screen has there. Anything else looks soft.
      const box = e.devicePixelContentBoxSize?.[0];
      w = canvas.width = box ? box.inlineSize : Math.round(e.contentRect.width * devicePixelRatio);
      h = canvas.height = box ? box.blockSize : Math.round(e.contentRect.height * devicePixelRatio);
    });
    sizes.observe(canvas, { box: "device-pixel-content-box" });
    const draw = (t: number) => {
      frame = requestAnimationFrame(draw);
      if (flow.at !== seen) {
        seen = flow.at;
        points.push({ t: seen, v: flow.speed });
        while (points.length > 2 && points[1].t < t - SPAN - 1000) points.shift();
      }
      if (!w || points.length < 2) return;
      const wanted = Math.max(1e5, ...points.map((p) => p.v)) * 1.15;
      top += (wanted - top) * 0.08;
      const line = Math.max(2, Math.round(2.5 * devicePixelRatio));
      // A little behind the clock, so that the newest point is always known already.
      const x = (p: { t: number }) => w - ((t - 250 - p.t) / SPAN) * w;
      const y = (p: { v: number }) => h - line - (p.v / top) * (h - 2 * line);
      ctx.clearRect(0, 0, w, h);
      ctx.beginPath();
      ctx.moveTo(x(points[0]), y(points[0]));
      for (let i = 1; i < points.length; i++) {
        const [a, b] = [points[i - 1], points[i]];
        const mid = (x(a) + x(b)) / 2;
        ctx.bezierCurveTo(mid, y(a), mid, y(b), x(b), y(b));
      }
      ctx.strokeStyle = green;
      ctx.lineWidth = line;
      ctx.lineJoin = "round";
      ctx.stroke();
      ctx.lineTo(x(points[points.length - 1]), h);
      ctx.lineTo(x(points[0]), h);
      ctx.globalCompositeOperation = "destination-over";
      ctx.fillStyle = soft;
      ctx.fill();
      ctx.globalCompositeOperation = "source-over";
    };
    frame = requestAnimationFrame(draw);
    onCleanup(() => (cancelAnimationFrame(frame), sizes.disconnect()));
  });
  return <canvas ref={canvas} class="graph" aria-hidden="true" />;
}
