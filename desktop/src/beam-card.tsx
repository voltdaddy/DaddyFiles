import { createEffect, createMemo, createSignal, For, onCleanup, onMount, Show } from "solid-js";
import { Animal } from "./animals";
import { BeamArt, BeamClock, drawBeam, type Force, forceOf } from "./beam";
import { now, type Transfer } from "./core";
import { nameLines } from "./places";
import { WavePainter } from "./wave";
import { WaveClock } from "./wave-clock";

const still = matchMedia("(prefers-reduced-motion: reduce)");
const nightly = matchMedia("(prefers-color-scheme: dark)");
const night = () => { const t = document.documentElement.dataset.theme; return t ? t === "dark" : nightly.matches; };
/** Those that have been shown to the end. They do not come again when the page is opened anew. */
const over = new Set<string>();
const [overs, bump] = createSignal(0);

/** Those whose beam is or was there. One that had stopped long ago gets none before it goes on. */
const begun = new Set<string>();

/** Several at once would only be a muddle. So over Wi-Fi it is for one device alone, and those that ever ran beside another get none. */
const [shared, share] = createSignal<ReadonlySet<string>>(new Set());

/** The newest transfer, from the yes until the smoke has gone: through the cable a beam, over Wi-Fi a wave. */
export function BeamCard() {
  createEffect(() => {
    const live = now.transfers.filter((t) => t.state.is !== "done" && t.state.is !== "stopped" && t.state.is !== "asking").map((t) => t.key);
    if (live.length > 1) share((old) => (live.every((k) => old.has(k)) ? old : new Set([...old, ...live])));
  });
  const key = createMemo(() => {
    overs();
    const mine = now.transfers.filter((t) => !over.has(t.key) && t.state.is !== "asking" && t.state.is !== "compare" && (begun.has(t.key) || (t.state.is !== "stopped" && (t.cable || !shared().has(t.key)))));
    const newest = (all: Transfer[]) => all.reduce<Transfer | undefined>((a, t) => (a && a.started > t.started ? a : t), undefined)?.key;
    return newest(mine.filter((t) => t.cable)) ?? newest(mine);
  });
  return <Show when={key()} keyed>{(key) => <Card of={key} />}</Show>;
}

/** What a card needs of either of them. */
interface Player {
  still: (f: Force) => boolean;
  step: (dt: number, f: Force, speed: number) => void;
  paint: (w: number, h: number, wide: number, tall: number, back: boolean) => void;
  close?: () => void;
}

function beamPlayer([canvas]: HTMLCanvasElement[]): Player {
  const g = canvas.getContext("2d")!, clock = new BeamClock();
  let art: BeamArt | undefined;
  return {
    still: (f) => clock.still(f),
    step: (dt, f, speed) => clock.step(dt, f, speed),
    paint(w, h, wide, _tall, back) {
      const dots = w / wide;
      if (canvas.width !== w || canvas.height !== h) [canvas.width, canvas.height] = [w, h];
      if (art?.wide !== wide || art.dots !== dots) art = new BeamArt(dots, wide);
      // The side the files come from is always drawn on the left, and turned round when it is not.
      g.setTransform(1, 0, 0, 1, 0, 0);
      g.clearRect(0, 0, w, h);
      if (back) g.setTransform(-dots, 0, 0, dots, w, 0); else g.setTransform(dots, 0, 0, dots, 0, 0);
      drawBeam(g, clock, wide, art);
    },
  };
}

function wavePlayer(layers: HTMLCanvasElement[]): Player {
  const painter = new WavePainter(layers), clock = new WaveClock();
  return {
    still: (f) => clock.still(f),
    step: (dt, f, speed) => { painter.took(dt); clock.step(dt, f, speed); },
    paint: (w, h, wide, tall, back) => painter.paint(clock, w, h, wide, tall, back, night()),
    close: () => painter.close(),
  };
}

function Card(p: { of: string }) {
  let last = now.transfers.find((t) => t.key === p.of)!;
  begun.add(p.of);
  const t = (): Transfer => (last = now.transfers.find((t) => t.key === p.of) ?? last);
  const wave = !last.cable;
  // After the yes the other one may still be comparing the numbers. Nothing comes before that is done, so nothing is fired: it goes off with the first data.
  let flowed = false;
  const force = createMemo((): Force => {
    const is = t().state.is;
    if (is === "moving") flowed ||= t().speed > 0;
    else if (is !== "paused" && is !== "done") flowed = false;
    return is === "moving" && !flowed ? "gather" : forceOf(is);
  });
  const [gone, setGone] = createSignal(false);
  // It folds away when another one joins in.
  const away = createMemo(() => gone() || (wave && shared().has(p.of)));
  const layers: HTMLCanvasElement[] = [];
  onMount(() => {
    const player = wave ? wavePlayer(layers) : beamPlayer(layers);
    let frame = 0, before = 0, w = 0, h = 0, wide = 0, tall = 0, timer = 0;
    const paint = () => { if (w && wide && tall > 100) player.paint(w, h, wide, tall, !t().sending); };
    const step = (at: number) => {
      // Sixty pictures a second are plenty, also on a screen that could show four times as many. The files need the PC more.
      if (before && at - before < 14) return void (frame = requestAnimationFrame(step));
      if (before) player.step(Math.min(0.05, (at - before) / 1000), force(), t().speed);
      before = at;
      paint();
      frame = player.still(force()) ? 0 : requestAnimationFrame(step);
      // The card folds away gently, so that nothing below it jumps.
      if (!frame && force() === "done" && !timer) timer = window.setTimeout(() => { setGone(true); timer = window.setTimeout(() => { over.add(p.of); bump(overs() + 1); }, 420); }, 500);
    };
    const sizes = new ResizeObserver(([e]) => {
      const box = e.devicePixelContentBoxSize?.[0];
      w = box ? box.inlineSize : Math.round(e.contentRect.width * devicePixelRatio);
      h = box ? box.blockSize : Math.round(e.contentRect.height * devicePixelRatio);
      [wide, tall] = [e.contentRect.width, e.contentRect.height];
      paint();
    });
    sizes.observe(layers[0], { box: "device-pixel-content-box" });
    createEffect(() => {
      const f = force();
      if (still.matches) {
        // Whoever has switched off movement sees where it stands, not how it gets there.
        for (let i = 0; i < 120; i++) player.step(1 / 60, f, t().speed);
        step(0);
      } else if (away() && !gone()) {
        // Nobody sees it now, so nothing is drawn.
        cancelAnimationFrame(frame);
        frame = 0;
      } else if (!frame) {
        before = 0;
        frame = requestAnimationFrame(step);
      }
    });
    onCleanup(() => (cancelAnimationFrame(frame), clearTimeout(timer), sizes.disconnect(), player.close?.()));
  });
  const Me = () => <><Animal of={now.id} /><b>This PC</b></>;
  const Other = () => <><Animal of={(t().peer ?? t().name).slice(0, 16)} /><b>{nameLines(t().name)[0]}</b></>;
  return (
    <div class="beam-fold" classList={{ gone: away() }}><section class="card beam rise" classList={{ back: !t().sending, wave }} aria-hidden="true">
      <div class="who">{t().sending ? <Me /> : <Other />}</div>
      <div class="whom">{t().sending ? <Other /> : <Me />}</div>
      <For each={wave ? [0, 1, 2] : [0]}>{(i) => <canvas ref={(c) => (layers[i] = c)} />}</For>
    </section></div>
  );
}
