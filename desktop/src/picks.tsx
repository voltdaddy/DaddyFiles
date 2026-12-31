// What will be sent: a bar to search and arrange it, the files as pictures, and a closer look at each of them.
import { convertFileSrc } from "@tauri-apps/api/core";
import { createEffect, createMemo, createSignal, For, type JSX, Match, onCleanup, onMount, Show, Switch } from "solid-js";
import { cable, cancelStep, clearPicks, dropPick, method, now, openFile, paces, type Pick, picks, picksView, send, setMethod, setPicksView, showFile, step, type Sort, targets } from "./core";
import { Icon, type IconName, Round } from "./icons";
import { ABOUT, internetOf, METHODS, obstacle, type Route, routeOf } from "./method";
import { duration, plural, size } from "./words";

// ---- Kinds of files ---------------------------------------------------------

type Kind = "Folder" | "Picture" | "Video" | "Music" | "Document" | "App" | "File";
const ENDINGS: [Kind, string][] = [
  ["Picture", "jpg jpeg png gif webp avif bmp svg ico heic heif tif tiff jfif raw dng cr2 nef arw"], ["Video", "mp4 m4v mov mkv webm avi 3gp ts mts wmv flv mpg mpeg"], ["Music", "mp3 m4a flac wav ogg opus aac wma amr aiff"],
  ["Document", "pdf doc docx odt rtf txt md xls xlsx ods csv ppt pptx odp epub"], ["App", "exe msi apk apks xapk msix appx"],
];
const kinds = new Map(ENDINGS.flatMap(([k, all]) => all.split(" ").map((e): [string, Kind] => [e, k])));
const kind = (f: Pick): Kind => (f.folder ? "Folder" : kinds.get(f.name.slice(f.name.lastIndexOf(".") + 1).toLowerCase()) ?? "File");
const about = (f: Pick) => (f.size === null ? "Counting" : f.folder ? `${plural(f.files, "file")}, ${size(f.size)}` : size(f.size));

/** From Windows: a small picture of the file, or the sign of its kind. */
const thumb = (path: string, dots: number, icon = false) => `http://thumb.localhost/${encodeURIComponent(path)}?${dots}${icon ? "i" : ""}`;

function Thumb(p: { of: Pick; dots: number }) {
  const [stage, setStage] = createSignal(0);
  return (
    <span class="thumb" classList={{ sign: stage() > 0 }}>
      <Show when={stage() < 2} fallback={<Icon of={p.of.folder ? "folder" : "file"} size={30} />}>
        <img src={thumb(p.of.path, p.dots, stage() === 1)} alt="" loading="lazy" decoding="async" draggable={false} onError={() => setStage(stage() + 1)} />
      </Show>
    </span>
  );
}

// ---- The bar ----------------------------------------------------------------

const [word, setWord] = createSignal("");
const names = new Intl.Collator(undefined, { numeric: true, sensitivity: "base" });
const ORDER: Record<Sort, (a: Pick, b: Pick) => number> = {
  Added: () => 0, Name: (a, b) => names.compare(a.name, b.name), Size: (a, b) => (a.size ?? 0) - (b.size ?? 0), Type: (a, b) => kind(a).localeCompare(kind(b)) || names.compare(a.name, b.name),
};
const NOTES: Record<Sort, [string, string]> = { Added: ["First added first", "Last added first"], Name: ["A to Z", "Z to A"], Size: ["Smallest first", "Largest first"], Type: ["A to Z", "Z to A"] };
const MODES: [typeof picksView extends () => infer V ? (V extends { mode: infer M } ? M : never) : never, IconName][] = [["Grid", "grid"], ["List", "list"], ["Compact", "compact"]];

/** A button with a small sheet below it. */
function Menu(p: { name: string; label: JSX.Element; up?: boolean; children: (close: () => void) => JSX.Element }) {
  const [open, setOpen] = createSignal(false);
  let box!: HTMLDivElement;
  const away = (e: Event) => { if (e instanceof KeyboardEvent ? e.key === "Escape" : !box.contains(e.target as Node)) setOpen(false); };
  createEffect(() => {
    if (!open()) return;
    addEventListener("pointerdown", away);
    addEventListener("keydown", away);
    onCleanup(() => (removeEventListener("pointerdown", away), removeEventListener("keydown", away)));
  });
  return (
    <div class="menu" ref={box}>
      <button class="tool" classList={{ lit: open() }} aria-label={p.name} title={p.name} aria-expanded={open()} onClick={() => setOpen(!open())}>{p.label}</button>
      <Show when={open()}><div class="sheet" classList={{ up: p.up }}>{p.children(() => setOpen(false))}</div></Show>
    </div>
  );
}

function Deck(p: { shown: number }) {
  const bytes = () => picks.reduce((n, f) => n + (f.size ?? 0), 0);
  return (
    <div class="deck">
      <label class="find"><Icon of="search" size={18} width={2.1} /><input placeholder="Search" aria-label="Search the chosen files" spellcheck={false} value={word()} onInput={(e) => setWord(e.currentTarget.value)} />
        <Show when={word()}><button aria-label="Clear the search" onClick={() => setWord("")}><Icon of="close" size={15} width={2.4} /></button></Show>
      </label>
      <span class="grow figures">{word() ? `${p.shown} of ${plural(picks.length, "item")}` : `${plural(picks.length, "item")}, ${size(bytes())}`}</span>
      <Menu name={`Sort by ${picksView().by}`} label={<><Icon of={picksView().down ? "down" : "up"} size={17} width={2.3} />{picksView().by}</>}>{(close) => (
        <For each={Object.keys(ORDER) as Sort[]}>{(by) => {
          const on = () => picksView().by === by, down = () => on() && picksView().down;
          return <button class="option" aria-pressed={on()} onClick={() => { setPicksView({ by, down: on() ? !picksView().down : false }); close(); }}><span><b>{by}</b><small>{NOTES[by][down() ? 1 : 0]}</small></span><Show when={on()}><Icon of={down() ? "down" : "up"} size={18} width={2.3} /></Show></button>;
        }}</For>
      )}</Menu>
      <Menu name="View options" label={<Icon of={MODES.find(([m]) => m === picksView().mode)![1]} size={20} width={2} />}>{() => (
        <div class="views">
          <div class="modes"><For each={MODES}>{([m, icon]) => <button aria-pressed={picksView().mode === m} onClick={() => setPicksView({ mode: m })}><Icon of={icon} size={26} />{m}</button>}</For></div>
          <Show when={picksView().mode === "Grid"}>
            <b>Items in a row</b>
            <div class="choose"><For each={[2, 3, 4, 5, 6, 8, 10]}>{(n) => <button aria-pressed={picksView().columns === n} aria-label={`${n} in a row`} onClick={() => setPicksView({ columns: n })}>{n}</button>}</For></div>
          </Show>
        </div>
      )}</Menu>
      <button class="tool" title="Take everything off the list. The files stay where they are." onClick={() => { clearPicks(); setWord(""); }}><Icon of="close" size={16} width={2.4} />Clear all</button>
    </div>
  );
}

/** Above the button for sending: how the files go, how long that takes, and whether this PC has internet meanwhile. */
function How() {
  const bytes = () => picks.reduce((n, f) => n + (f.size ?? 0), 0);
  // From what was measured the last time that way. Without that nothing is promised.
  const time = (r: Route | null) => { const pace = r === "Router" ? paces.router : paces.direct; return r && pace && bytes() > 5e6 ? `about ${duration(bytes() / pace)}` : ""; };
  const route = () => routeOf(method(), targets(), bytes());
  return (
    <div class="how">
      <Menu name="Method" up label={<>Method: <b>{method()}</b><Icon of="up" size={15} width={2.3} /></>}>{(close) => (
        <div class="methods" role="radiogroup" aria-label="How should the files go?">
          <For each={METHODS}>{(m) => {
            const why = () => obstacle(m, targets()), way = () => routeOf(m, targets(), bytes());
            return (
              <button class="option" role="radio" aria-checked={method() === m} aria-pressed={method() === m} disabled={!!why()} onClick={() => { setMethod(m); close(); }}>
                <span><b>{m}<em>{why() ? "" : time(way())}</em></b><small>{why() ?? ABOUT[m]}</small><Show when={!why() && way()}>{(r) => <small>{internetOf(r(), now.wired)}</small>}</Show></span>
                <Show when={method() === m}><Icon of="check" size={18} width={3} /></Show>
              </button>
            );
          }}</For>
        </div>
      )}</Menu>
      <span class="grow" classList={{ mind: !!route() && route() !== "Router" && !now.wired }}>{obstacle(method(), targets()) ?? (route() ? internetOf(route()!, now.wired) : "")}</span>
      <span class="figures">{obstacle(method(), targets()) ? "" : time(route())}</span>
    </div>
  );
}

// ---- The files ----------------------------------------------------------------

/** The list itself. Only the rows that can be seen are there, so ten thousand files move as easily as ten. */
function Files(p: { all: Pick[]; children: (f: Pick) => JSX.Element }) {
  const GAP = 12;
  let field!: HTMLDivElement;
  const [box, setBox] = createSignal([0, 0]);
  const [top, setTop] = createSignal(0);
  onMount(() => {
    const sizes = new ResizeObserver(([e]) => setBox([e.contentRect.width, e.contentRect.height]));
    sizes.observe(field);
    onCleanup(() => sizes.disconnect());
  });
  const mode = () => picksView().mode;
  const columns = () => (mode() === "Grid" ? picksView().columns : 1);
  // A picture is as tall as it is wide, with its name below.
  const row = () => (mode() === "List" ? 66 : mode() === "Compact" ? 40 : Math.floor((box()[0] - GAP * (columns() - 1)) / columns()) + (columns() > 6 ? 27 : 46) + GAP);
  const rows = () => Math.ceil(p.all.length / columns());
  const first = createMemo(() => Math.max(0, Math.min(Math.floor(top() / row()) - 2, rows() - 1)));
  const seen = createMemo(() => (box()[0] ? p.all.slice(first() * columns(), (first() + Math.ceil(box()[1] / row()) + 5) * columns()) : []));
  return (
    <div class={`picks ${mode().toLowerCase()}`} classList={{ many: columns() > 6 }} ref={field} onScroll={(e) => setTop(e.currentTarget.scrollTop)}>
      <ul style={{ "--columns": columns(), "--row": `${row() - (mode() === "Grid" ? GAP : 0)}px`, height: `${rows() * row()}px`, "padding-top": `${first() * row()}px` }}><For each={seen()}>{p.children}</For></ul>
    </div>
  );
}

export function Choice(p: { small: boolean; over: boolean; onFiles: () => void; onFolders: () => void }) {
  const [seen, setSeen] = createSignal<{ path: string; from: DOMRect } | null>(null);
  const shown = createMemo(() => {
    const w = word().trim().toLowerCase(), { by, down } = picksView();
    const all = picks.filter((f) => f.name.toLowerCase().includes(w)).sort(ORDER[by]);
    return down ? all.reverse() : all;
  });
  const view = picksView;
  return (
    <section class="card choice" classList={{ small: p.small && !picks.length, over: p.over }}>
      <Show when={picks.length} fallback={
        <div class="empty">
          <span class="disc big"><Icon of="send" size={40} width={2} /></span>
          <h3>Drop files or folders here</h3>
          <div class="row"><button class="soft" onClick={p.onFiles}>Choose files</button><button class="soft" onClick={p.onFolders}>Choose folders</button></div>
        </div>
      }>
        <Deck shown={shown().length} />
        <Show when={shown().length} fallback={<p class="nothing">Nothing called “{word()}”</p>}>
          <Files all={shown()}>{(f) => (
              <li title={f.name}>
                <button class="see" aria-label={`Preview ${f.name}`} onClick={(e) => setSeen({ path: f.path, from: (e.currentTarget.querySelector(".thumb") ?? e.currentTarget).getBoundingClientRect() })}>
                  <Thumb of={f} dots={view().mode === "Grid" ? (view().columns < 5 ? 512 : 256) : 96} />
                  <Show when={kind(f) === "Video"}><i class="play"><Icon of="play" size={18} width={2.6} /></i></Show>
                  <span class="text"><b>{f.name}</b><small>{about(f)}</small></span>
                </button>
                <Round of="close" name={`Remove ${f.name}`} onClick={() => dropPick(f.path)} />
              </li>
          )}</Files>
        </Show>
        <Show when={step()}>{(s) => (
          <div class="faster rise">{s().failed ? <span class="grow bad">{s().failed}</span> : <><i class="spin" /><span class="grow"><b>Connecting to {s().name}</b>{s().hint ? <> {s().hint}</> : ""}</span></>}<button class="soft" onClick={cancelStep}>{s().failed ? "OK" : "Cancel"}</button></div>
        )}</Show>
        <Show when={!cable()}><How /></Show>
        <div class="row foot">
          <button class="soft" onClick={p.onFiles}>Add files</button><button class="soft" onClick={p.onFolders}>Add folders</button>
          <span class="grow" />
          <button class="strong send" disabled={!targets().length || !!(step() && !step()!.failed)} onClick={send}><Icon of="send" size={20} width={2.3} />{targets().length > 1 ? `Send to ${targets().length} devices` : targets().length ? `Send to ${targets()[0].name}` : cable() ? "No phone on the cable yet" : "Choose a device on the left"}</button>
        </div>
      </Show>
      <Show when={seen()}>{(s) => <Preview all={shown()} first={s().path} from={s().from} onClose={() => setSeen(null)} />}</Show>
    </section>
  );
}

// ---- A closer look --------------------------------------------------------------

/** A card in the middle of the window. It grows out of the file that was clicked. Arrow keys go on to the next. */
function Preview(p: { all: Pick[]; first: string; from: DOMRect; onClose: () => void }) {
  let dialog!: HTMLDialogElement, card!: HTMLDivElement;
  const [path, setPath] = createSignal(p.first);
  const at = () => Math.max(0, p.all.findIndex((f) => f.path === path()));
  const f = () => p.all[at()] as Pick | undefined;
  const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
  let closing = false;
  const small = () => {
    const to = card.getBoundingClientRect();
    return { transform: `translate(${p.from.x + p.from.width / 2 - to.x - to.width / 2}px, ${p.from.y + p.from.height / 2 - to.y - to.height / 2}px) scale(${Math.max(0.08, p.from.width / to.width)})`, opacity: 0 };
  };
  const close = () => {
    if (closing) return;
    closing = true;
    dialog.classList.add("leaving");
    if (calm) return p.onClose();
    card.animate([{ transform: "none", opacity: 1 }, small()], { duration: 210, easing: "cubic-bezier(0.5, 0, 0.8, 0.4)", fill: "forwards" }).finished.then(p.onClose, p.onClose);
  };
  const go = (by: number) => setPath(p.all[(at() + by + p.all.length) % p.all.length].path);
  onMount(() => {
    dialog.showModal();
    card.focus();
    if (!calm) card.animate([{ ...small() }, { opacity: 1, offset: 0.4 }, { transform: "none", opacity: 1 }], { duration: 420, easing: "cubic-bezier(0.2, 1.15, 0.35, 1)" });
  });
  const remove = () => {
    const gone = f()!.path;
    if (p.all.length < 2) close();
    else go(at() === p.all.length - 1 ? -1 : 1);
    dropPick(gone);
  };
  const keys = (e: KeyboardEvent) => {
    // In a video the arrows go forwards and back within it.
    if (e.target instanceof HTMLMediaElement || p.all.length < 2) return;
    if (e.key === "ArrowRight") go(1);
    if (e.key === "ArrowLeft") go(-1);
  };
  return (
    <dialog class="preview" ref={dialog} aria-label="Preview" onKeyDown={keys} onCancel={(e) => { e.preventDefault(); close(); }} onClick={(e) => { if (e.target === dialog) close(); }}>
      <Show when={f()} keyed>{(f) => <img class="glow" src={thumb(f.path, 96)} alt="" onError={(e) => (e.currentTarget.style.display = "none")} />}</Show>
      <div class="look" ref={card} tabindex="-1">
        <Show when={f()} keyed>{(f) => (
          <>
            <Body of={f} />
            <div class="facts">
              <Thumb of={f} dots={96} />
              <div class="grow"><b>{f.name}</b><p>{[about(f), kind(f), f.path.slice(0, Math.max(0, f.path.length - f.name.length - 1))].filter(Boolean).join(" · ")}</p></div>
              <button class="plain" onClick={remove}>Remove</button><button class="plain" onClick={() => showFile(f.path)}>Show in folder</button><button class="black" onClick={() => openFile(f.path)}>Open</button>
            </div>
          </>
        )}</Show>
        <Show when={p.all.length > 1}>
          <span class="count figures">{at() + 1} of {p.all.length}</span>
          <button class="side" aria-label="Previous" onClick={() => go(-1)}><Icon of="next" size={22} width={2.4} /></button><button class="side right" aria-label="Next" onClick={() => go(1)}><Icon of="next" size={22} width={2.4} /></button>
        </Show>
        <button class="shut" aria-label="Close the preview" onClick={close}><Icon of="close" size={18} width={2.3} /></button>
      </div>
    </dialog>
  );
}

function Body(p: { of: Pick }) {
  // Not everything that has a name like a picture or a video can be shown by the browser inside.
  const [failed, setFailed] = createSignal(false);
  const from = convertFileSrc(p.of.path);
  const what = kind(p.of);
  return (
    <div class="stage" classList={{ dark: (what === "Picture" || what === "Video") }}>
      <Switch fallback={<div class="sheetlike"><Thumb of={p.of} dots={512} /></div>}>
        <Match when={what === "Picture"}><img class="whole" src={failed() ? thumb(p.of.path, 1200) : from} alt={p.of.name} draggable={false} onError={() => setFailed(true)} /></Match>
        <Match when={what === "Video" && !failed()}><video class="whole" src={from} controls autoplay onError={() => setFailed(true)} /></Match>
        <Match when={what === "Video" || (what === "Music" && failed())}><img class="whole" src={thumb(p.of.path, 1200)} alt="" onError={(e) => (e.currentTarget.style.display = "none")} /><p class="cannot">This one plays only in another app. Press Open.</p></Match>
        <Match when={what === "Music"}><Song of={p.of} from={from} onFail={() => setFailed(true)} /></Match>
      </Switch>
    </div>
  );
}

/** A record that turns while it plays. */
function Song(p: { of: Pick; from: string; onFail: () => void }) {
  const [on, setOn] = createSignal(false);
  return (
    <div class="song">
      <div class="record" classList={{ on: on() }}><Thumb of={p.of} dots={256} /></div>
      <audio src={p.from} controls autoplay onPlay={() => setOn(true)} onPause={() => setOn(false)} onError={p.onFail} />
    </div>
  );
}
