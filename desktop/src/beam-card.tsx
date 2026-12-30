import { createEffect, createMemo, createSignal, onCleanup, onMount, Show } from "solid-js";
import { Animal } from "./animals";
import { BeamArt, BeamClock, drawBeam, type Force, forceOf } from "./beam";
import { now, type Transfer } from "./core";
import { nameLines } from "./places";

const still = matchMedia("(prefers-reduced-motion: reduce)");
/** Those that have been shown to the end. They do not come again when the page is opened anew. */
const over = new Set<string>();
const [overs, bump] = createSignal(0);

/** Those whose beam is or was there. One that had stopped long ago gets none before it goes on. */
const begun = new Set<string>();

/** The newest transfer through the cable, from the yes until the smoke has gone. */
export function BeamCard() {
  const key = createMemo(() => {
    overs();
    const mine = now.transfers.filter((t) => t.cable && !over.has(t.key) && t.state.is !== "asking" && t.state.is !== "compare" && (t.state.is !== "stopped" || begun.has(t.key)));
    return mine.reduce<Transfer | undefined>((a, t) => (a && a.started > t.started ? a : t), undefined)?.key;
  });
  return <Show when={key()} keyed>{(key) => <Card of={key} />}</Show>;
}

function Card(p: { of: string }) {
  let last = now.transfers.find((t) => t.key === p.of)!;
  begun.add(p.of);
  const t = (): Transfer => (last = now.transfers.find((t) => t.key === p.of) ?? last);
  const force = createMemo((): Force => forceOf(t().state.is));
  const [gone, setGone] = createSignal(false);
  let canvas!: HTMLCanvasElement;
  onMount(() => {
    const g = canvas.getContext("2d")!, clock = new BeamClock();
    let frame = 0, before = 0, w = 0, h = 0, wide = 0, timer = 0, art: BeamArt | undefined;
    const paint = () => {
      if (!w || !wide) return;
      const dots = w / wide;
      if (art?.wide !== wide || art.dots !== dots) art = new BeamArt(dots, wide);
      // The side the files come from is always drawn on the left, and turned round when it is not.
      g.setTransform(1, 0, 0, 1, 0, 0);
      g.clearRect(0, 0, w, h);
      if (t().sending) g.setTransform(dots, 0, 0, dots, 0, 0); else g.setTransform(-dots, 0, 0, dots, w, 0);
      drawBeam(g, clock, wide, art);
    };
    const step = (at: number) => {
      // Sixty pictures a second are plenty, also on a screen that could show four times as many. The files need the PC more.
      if (before && at - before < 14) return void (frame = requestAnimationFrame(step));
      if (before) clock.step(Math.min(0.05, (at - before) / 1000), force(), t().speed);
      before = at;
      paint();
      frame = clock.still(force()) ? 0 : requestAnimationFrame(step);
      // The card folds away gently, so that nothing below it jumps.
      if (!frame && force() === "done" && !timer) timer = window.setTimeout(() => { setGone(true); timer = window.setTimeout(() => { over.add(p.of); bump(overs() + 1); }, 420); }, 500);
    };
    const sizes = new ResizeObserver(([e]) => {
      const box = e.devicePixelContentBoxSize?.[0];
      w = canvas.width = box ? box.inlineSize : Math.round(e.contentRect.width * devicePixelRatio);
      h = canvas.height = box ? box.blockSize : Math.round(e.contentRect.height * devicePixelRatio);
      wide = e.contentRect.width;
      paint();
    });
    sizes.observe(canvas, { box: "device-pixel-content-box" });
    createEffect(() => {
      const f = force();
      if (still.matches) {
        // Whoever has switched off movement sees where it stands, not how it gets there.
        for (let i = 0; i < 120; i++) clock.step(0.05, f, t().speed);
        step(0);
      } else if (!frame) {
        before = 0;
        frame = requestAnimationFrame(step);
      }
    });
    onCleanup(() => (cancelAnimationFrame(frame), clearTimeout(timer), sizes.disconnect()));
  });
  const Me = () => <><Animal of={now.id} /><b>This PC</b></>;
  const Other = () => <><Animal of={(t().peer ?? t().name).slice(0, 16)} /><b>{nameLines(t().name)[0]}</b></>;
  return (
    <div class="beam-fold" classList={{ gone: gone() }}><section class="card beam rise" classList={{ back: !t().sending }} aria-hidden="true">
      <div class="who">{t().sending ? <Me /> : <Other />}</div>
      <div class="whom">{t().sending ? <Other /> : <Me />}</div>
      <canvas ref={canvas} />
    </section></div>
  );
}
