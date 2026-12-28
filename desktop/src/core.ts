// What the Rust side knows, kept up to date here, and the questions it answers.
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { batch, createSignal } from "solid-js";
import { createStore, produce, reconcile } from "solid-js/store";

export type Step = "connecting" | "compare" | "waiting" | "asking" | "checking" | "moving" | "paused" | "reconnecting" | "done" | "stopped";
export type Transfer = {
  key: string; sending: boolean; peer: string | null; name: string; code: string | null;
  state: { is: Step; why?: string; can_continue?: boolean; refusal?: { is: string; needed?: number; free?: number } | null };
  total: number; done: number; files: number; files_done: number; speed: number; seconds: number; failed: [string, string][];
};
export type Device = { key: string; id: string | null; name: string; phone: boolean; address: string; near: boolean; known: boolean; /** 0 is beside this PC, 1 the other end of the house. */ far?: number };
export type Peer = { key: string; id: string; name: string; auto_accept: boolean; address: string | null };
export type Past = { sending: boolean; name: string; files: number; total: number; speed: number; time: number; failed: number };
export type Pick = { path: string; name: string; folder: boolean; size: number | null; files: number };
export type Way = { id?: string; name: string; network: string; password: string };
export type Direct = { is: "off" | "joining" | "on" | "failed"; name?: string; network?: string; megabits?: number; why?: string };
export type FileState = { name: string; size: number; finished: boolean };

type Now = { ready: boolean; failure: string; id: string; name: string; target: string; addresses: string[]; devices: Device[]; peers: Peer[]; transfers: Transfer[]; direct: Direct; offers: Way[]; directs: Way[] };
export const [now, setNow] = createStore<Now>({ ready: false, failure: "", id: "", name: "", target: "", addresses: [], devices: [], peers: [], transfers: [], direct: { is: "off" }, offers: [], directs: [] });
export const [typed, setTyped] = createSignal<Device[]>([]);
export const [picked, setPicked] = createSignal<ReadonlySet<string>>(new Set());
export const [picks, setPicks] = createStore<Pick[]>([]);
/** How the chosen files are arranged. */
export type Sort = "Added" | "Name" | "Size" | "Type";
export type View = { mode: "Grid" | "List" | "Compact"; columns: number; by: Sort; down: boolean };
const [view, setView] = createSignal<View>({ mode: "Grid", columns: 5, by: "Added", down: false });
export const picksView = view;
export function setPicksView(v: Partial<View>) {
  setView({ ...view(), ...v });
  set("picks_view", view());
}
export const [past, setPast] = createStore<Past[]>([]);
export const [note, setNote] = createSignal("");
export const [theme, setThemeSignal] = createSignal<"system" | "light" | "dark">("system");

export const devices = () => [...now.devices, ...typed()];
export const targets = () => devices().filter((d) => picked().has(d.key));
export const ended = (t: Transfer) => t.state.is === "done" || t.state.is === "stopped";
export const asking = () => now.transfers.filter((t) => t.state.is === "asking");
export const comparing = () => now.transfers.filter((t) => t.state.is === "compare");
export const listed = () => now.transfers.filter((t) => t.state.is !== "asking" && t.state.is !== "compare");
export const active = () => now.transfers.filter((t) => t.state.is !== "asking" && !ended(t));

/** Totals of everything that is moving. The graph and the big number read this at every frame. */
export const flow = { speed: 0, at: 0 };

let noteTimer = 0;
export function say(text: unknown) {
  clearTimeout(noteTimer);
  setNote(String(text));
  noteTimer = window.setTimeout(() => setNote(""), 3500 + String(text).length * 40);
}

export const ask = <T = Record<string, unknown>>(what: string, args: object = {}) => invoke<T>("ask", { request: { do: what, ...args } });
/** For buttons: a failure is shown, not thrown. */
export const run = (what: string, args: object = {}) => ask(what, args).then(() => true, (e) => (say(e), false));

type Raw = {
  failure?: string; id: string; name: string; distances?: Record<string, number>; target: string; addresses: string[]; transfers: Transfer[];
  peers: { id: string; name: string; auto_accept: boolean; address: string | null }[];
  found: { id: string; name: string; kind: string; address: string }[];
  offers: Way[]; direct?: Direct; directs?: Way[];
};

function take(s: Raw) {
  if (s.failure) return setNow("failure", s.failure);
  const known = new Set(s.peers.map((p) => p.id));
  const seen = new Set(s.found.map((f) => f.id));
  const all: Device[] = [
    ...s.found.map((f) => ({ key: f.id, id: f.id, name: f.name, phone: f.kind === "phone", address: f.address, near: true, known: known.has(f.id), far: s.distances?.[f.id.slice(0, 16)] })),
    ...s.peers.filter((p) => p.address && !seen.has(p.id)).map((p) => ({ key: p.id, id: p.id, name: p.name, phone: true, address: p.address!, near: false, known: true })),
  ];
  // A typed address that turned out to be a known device is shown once, under its name.
  const addresses = new Set(all.map((d) => d.address));
  batch(() => {
    const twice = typed().filter((t) => addresses.has(full(t.address)));
    if (twice.length) {
      const next = new Set(picked());
      for (const t of twice) if (next.delete(t.key)) next.add(all.find((d) => d.address === full(t.address))!.key);
      setPicked(next);
      setTyped(typed().filter((t) => !twice.includes(t)));
    }
    // Only what is different reaches the screen.
    setNow(reconcile({ ready: true, failure: "", id: s.id, name: s.name, target: s.target, addresses: s.addresses, devices: all, peers: s.peers.map((p) => ({ ...p, key: p.id })), transfers: s.transfers, offers: s.offers, direct: s.direct ?? { is: "off" }, directs: s.directs ?? [] }, { key: "key" }));
  });
  flow.speed = s.transfers.reduce((n, t) => (ended(t) ? n : n + t.speed), 0);
  flow.at = performance.now();
}

const full = (a: string) => (a.includes(":") ? a : a + ":47820");

export async function start() {
  const settings = await invoke<Record<string, unknown>>("settings");
  if (settings.theme === "light" || settings.theme === "dark") setThemeSignal(settings.theme);
  if (settings.picks_view) setView({ ...view(), ...(settings.picks_view as View) });
  const readPast = async () => setPast(reconcile(await invoke<Past[]>("history")));
  await listen<Raw>("state", (e) => take(e.payload));
  await listen("history", readPast);
  await readPast();
  // The first look does not wait for a change.
  await ask<Raw>("state").then(take, (e) => setNow("failure", String(e)));
}

// ---- What the buttons do -------------------------------------------------

export const set = (key: string, value: unknown) => invoke("set", { key, value }).catch(say);
export function setTheme(t: "system" | "light" | "dark") {
  setThemeSignal(t);
  set("theme", t);
}

export function toggle(key: string) {
  const next = new Set(picked());
  if (!next.delete(key)) next.add(key);
  setPicked(next);
}

export function addAddress(text: string) {
  const address = text.trim();
  if (!address) return;
  const there = devices().find((d) => d.address === address || d.address === full(address));
  if (!there) setTyped([...typed(), { key: address, id: null, name: address, phone: true, address, near: true, known: false }]);
  setPicked(new Set(picked()).add(there?.key ?? address));
}

export async function addPicks(paths: string[]) {
  // Only what the user chose may be looked at by the window.
  await invoke("allow", { paths }).catch(say);
  const there = new Set(picks.map((p) => p.path));
  const fresh = paths.filter((p) => !there.has(p) && there.add(p));
  setPicks(produce((all) => fresh.forEach((path) => all.push({ path, name: path.split(/[\\/]/).filter(Boolean).pop() ?? path, folder: false, size: null, files: 0 }))));
  for (const path of fresh) {
    // A folder can hold a great many files. Rust counts them meanwhile.
    ask<{ size: number; files: number; folder: boolean }>("weigh", { path }).then((w) => setPicks((p) => p.path === path, w), say);
  }
}
export const clearPicks = () => setPicks([]);
export const openFile = (path: string) => invoke("open_file", { path }).catch(say);
export const showFile = (path: string) => invoke("show_file", { path }).catch(say);
export const dropPick = (path: string) => setPicks(picks.filter((p) => p.path !== path));

export async function send() {
  const to = targets();
  if (!picks.length || !to.length) return;
  try {
    const answer = await ask<{ left_out: string[] }>("send", { picks: picks.map((p) => ({ path: p.path })), targets: to.map((d) => ({ name: d.name, address: d.address, id: d.id })) });
    setPicks([]);
    if (answer.left_out.length) say(`Left out: ${answer.left_out[0]}${answer.left_out.length > 1 ? `, and ${answer.left_out.length - 1} more` : ""}`);
  } catch (e) {
    say(e);
  }
}

export async function accept(t: Transfer, always: boolean) {
  if (!(await run("answer", { key: t.key, yes: true })) || !always || !t.peer) return;
  // The device becomes known a moment after the answer.
  for (let i = 0; i < 20; i++) {
    await new Promise((r) => setTimeout(r, 60));
    if (await ask("auto_accept", { id: t.peer, on: true }).then(() => true, () => false)) return;
  }
}

export const joinDirect = (w: Way) => invoke("direct_join", w).catch(say);
/** Only for the files that are on their way. Afterwards this PC goes back to its own Wi-Fi by itself. */
export async function switchForNow(w: Way) {
  await joinDirect({ name: w.name, network: w.network, password: w.password });
  let idle = 0;
  const watch = setInterval(() => {
    if (now.direct.is !== "on") { if (now.direct.is !== "joining") clearInterval(watch); return; }
    idle = active().length || asking().length || comparing().length ? 0 : idle + 1;
    if (idle < 12) return;
    clearInterval(watch);
    leaveDirect();
    say("The files are over. This PC goes back to its own Wi-Fi.");
  }, 1000);
}
export const leaveDirect = () => invoke("direct_leave").catch(say);
export const openTarget = () => invoke("open_target").catch(say);
export const clearPast = () => invoke("clear_history").then(() => setPast([]), say);
export const filesOf = (key: string) => ask<{ files: FileState[] }>("files", { key, from: 0, count: 300 }).then((a) => a.files, () => []);
