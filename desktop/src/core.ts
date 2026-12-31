// What the Rust side knows, kept up to date here, and the questions it answers.
import { invoke } from "@tauri-apps/api/core";
import { getVersion } from "@tauri-apps/api/app";
import { listen } from "@tauri-apps/api/event";
import { batch, createEffect, createSignal } from "solid-js";
import { createStore, produce, reconcile } from "solid-js/store";
import { type Method, METHODS, obstacle, WORTH } from "./method";

export type Step = "connecting" | "compare" | "waiting" | "asking" | "checking" | "moving" | "paused" | "reconnecting" | "done" | "stopped";
export type Transfer = {
  key: string; sending: boolean; peer: string | null; name: string; code: string | null; cable: boolean; address: string | null; /** The sender chose the network that both are in. */ stay: boolean;
  state: { is: Step; why?: string; can_continue?: boolean; refusal?: { is: string; needed?: number; free?: number } | null };
  total: number; done: number; files: number; files_done: number; speed: number; seconds: number; failed: [string, string][]; started: number;
};
export type Device = { key: string; id: string | null; name: string; phone: boolean; address: string; near: boolean; known: boolean; /** 0 is beside this PC, 1 the other end of the house. */ far?: number; /** Close by, over Bluetooth, perhaps in no common network yet. */ heard: boolean; door?: Door | null };
/** The way into a phone's own network. `calls`: it is meant for this PC. */
export type Door = { network: string; password: string; calls: boolean };
export type Peer = { key: string; id: string; name: string; auto_accept: boolean; address: string | null };
export type Past = { sending: boolean; name: string; files: number; total: number; speed: number; time: number; failed: number };
export type Pick = { path: string; name: string; folder: boolean; size: number | null; files: number };
export type Way = { id?: string; name: string; network: string; password: string };
export type Direct = { is: "off" | "joining" | "on" | "failed"; name?: string; network?: string; megabits?: number; why?: string };
export type FileState = { name: string; size: number; finished: boolean };

type Now = { ready: boolean; failure: string; id: string; name: string; target: string; addresses: string[]; devices: Device[]; peers: Peer[]; transfers: Transfer[]; direct: Direct; offers: Way[]; usb: Usb; /** Also connected by an ordinary network cable. */ wired: boolean };
/** A phone with USB tethering switched on. Those at the other end are not among the devices: that way is only taken by choice. */
export type Usb = { on: boolean; megabits: number; devices: Device[] };
export const [now, setNow] = createStore<Now>({ ready: false, failure: "", id: "", name: "", target: "", addresses: [], devices: [], peers: [], transfers: [], direct: { is: "off" }, offers: [], usb: { on: false, megabits: 0, devices: [] }, wired: false });
/** The page "Send via USB" is open. */
export const [cable, setCable] = createSignal(false);
const [cabled, setCabled] = createSignal("");
export const pickCabled = setCabled;
/** Usually there is just one phone on a cable, and then nothing has to be chosen. */
export const onCable = () => now.usb.devices.find((d) => d.key === cabled()) ?? now.usb.devices[0];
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
export const targets = () => (cable() ? [onCable()].filter((d) => d) : devices().filter((d) => picked().has(d.key)));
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
  failure?: string; id: string; name: string; near?: { short: string; name: string; phone: boolean; far: number; door: Door | null }[]; target: string; addresses: string[]; transfers: Transfer[];
  peers: { id: string; name: string; auto_accept: boolean; address: string | null }[];
  found: { id: string; name: string; kind: string; address: string }[];
  offers: Way[]; direct?: Direct; wired: boolean;
  usb: { on: boolean; megabits: number; found: { id: string; name: string; kind: string; address: string }[] };
};

/** Known devices whose address was typed in. Then it is tried, even if nobody has heard them. */
const byHand = new Map<string, string>();

function take(s: Raw) {
  if (s.failure) return setNow("failure", s.failure);
  const known = new Set(s.peers.map((p) => p.id));
  const seen = new Set(s.found.map((f) => f.id));
  const air = (id: string) => { const h = s.near?.find((h) => h.short === short(id)); return h ? { heard: true, far: h.far, door: h.door, phone: h.phone } : { heard: false }; };
  const all: Device[] = [
    ...s.found.map((f) => ({ ...air(f.id), key: short(f.id), id: f.id, name: f.name, phone: f.kind === "phone", address: f.address, near: true, known: known.has(f.id) })),
    ...s.peers.filter((p) => p.address && !seen.has(p.id)).map((p) => ({ phone: true, ...air(p.id), key: short(p.id), id: p.id, name: p.name, address: byHand.get(short(p.id)) ?? p.address!, near: byHand.has(short(p.id)), known: true })),
  ];
  const usb = { on: s.usb.on, megabits: s.usb.megabits, devices: s.usb.found.map((f) => ({ key: short(f.id), id: f.id, name: f.name, phone: f.kind === "phone", address: f.address, near: true, known: known.has(f.id), heard: false })) };
  // Those who are close by, but in no common network yet.
  const there = new Set(all.map((d) => d.key));
  for (const h of s.near ?? []) if (h.name && !there.has(h.short)) all.push({ key: h.short, id: null, name: h.name, phone: h.phone, address: "", near: false, known: false, heard: true, far: h.far, door: h.door });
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
    setNow(reconcile({ ready: true, failure: "", id: s.id, name: s.name, target: s.target, addresses: s.addresses, devices: all, peers: s.peers.map((p) => ({ ...p, key: p.id })), transfers: s.transfers, offers: s.offers, direct: s.direct ?? { is: "off" }, usb, wired: s.wired }, { key: "key" }));
  });
  flow.speed = s.transfers.reduce((n, t) => (ended(t) ? n : n + t.speed), 0);
  flow.at = performance.now();
  s.transfers.forEach(measure);
}

// ---- How the files go ---------------------------------------------------------

/** Kept, and always written above the button for sending. */
const [method, setMethodSignal] = createSignal<Method>("Auto");
export { method };
export function setMethod(m: Method) {
  setMethodSignal(m);
  set("method", m);
}
/** Bytes a second, as measured the last time over the direct link or over the router. */
export const [paces, setPaces] = createStore<{ direct: number; router: number }>({ direct: 0, router: 0 });
/** Which ways each transfer has taken. One that changed on the way says nothing about either. */
const ways = new Map<string, Set<"direct" | "router">>();
function measure(t: Transfer) {
  if (t.cable || !t.address) return;
  if (t.state.is === "moving" && t.speed > 0) ways.set(t.key, (ways.get(t.key) ?? new Set()).add(now.direct.is === "on" ? "direct" : "router"));
  const took = ways.get(t.key);
  if (t.state.is !== "done" || !took) return;
  ways.delete(t.key);
  if (took.size !== 1 || t.total < 100e6 || t.seconds < 0.3) return;
  const [way] = took, speed = t.done / t.seconds;
  // A single bad day does not count for everything.
  setPaces(way, Math.round(paces[way] ? (paces[way] + speed) / 2 : speed));
  set("paces", { ...paces });
}

/** Devices are known by the first half of their id, which is also what Bluetooth carries. */
export const short = (id: string) => id.slice(0, 16);
const full = (a: string) => (a.includes(":") ? a : a + ":47820");

export async function start() {
  getVersion().then(setVersion);
  const settings = await invoke<Record<string, unknown>>("settings");
  if (settings.theme === "light" || settings.theme === "dark") setThemeSignal(settings.theme);
  if (METHODS.includes(settings.method as Method)) setMethodSignal(settings.method as Method);
  if (settings.paces) setPaces(settings.paces as { direct: number; router: number });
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
  if (!there) setTyped([...typed(), { key: address, id: null, name: address, phone: true, address, near: true, known: false, heard: false }]);
  else if (!there.near) { byHand.set(there.key, there.address); ask<Raw>("state").then(take, say); }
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

// ---- The way to another device ----------------------------------------------
// A phone makes the network and this PC goes in, by itself. On the same Wi-Fi the files start at once and change over later.

/** What the page shows while the way is being made. */
export const [step, setStep] = createSignal<{ name: string; hint?: string; failed?: string } | null>(null);
let turn = 0;
export const cancelStep = () => { turn++; setStep(null); if (now.direct.is === "joining" || !active().length) leaveDirect(); };

const wait = (ms: number) => new Promise((r) => setTimeout(r, ms));
async function until(ready: () => unknown, seconds: number, mine: () => boolean) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end && mine(); await wait(120)) if (ready()) return true;
  return !!ready() && mine();
}

const DIRECT = /^192\.168\.49\./;

/** Goes to one device that is not in our network, or has a faster way. `null`: given up, or it did not work. `only`: the user wants the direct link and nothing else. */
async function way(d: Device, mine: () => boolean, only: boolean): Promise<string | null> {
  const it = () => devices().find((x) => x.key === d.key);
  setStep({ name: d.name });
  if (!it()?.door) {
    setTimeout(() => mine() && !it()?.door && step() && !step()!.failed && setStep({ name: d.name, hint: `On ${d.name}, press Receive.` }), 2500);
    if (!(await until(() => it()?.door || (!only && it()?.near), 90, mine))) { if (mine()) setStep({ name: d.name, failed: `${d.name} did not answer. Press Receive there, then try again.` }); return null; }
    if (!it()?.door) return it()!.address;
  }
  const door = it()!.door!;
  setStep({ name: d.name });
  await switchForNow({ name: d.name, network: door.network, password: door.password });
  if (!mine()) return null;
  if (now.direct.is !== "on") {
    // On the same Wi-Fi there is still the slower way.
    if (it()?.near && !only) return it()!.address;
    setStep({ name: d.name, failed: now.direct.why ?? "The connection did not work. Bring the devices closer and try again." });
    return null;
  }
  await until(() => DIRECT.test(it()?.address ?? "") && it()?.near, 4, mine);
  return mine() ? "192.168.49.1:47820" : null;
}

export async function send() {
  let to = targets();
  const mine = ((n) => () => n === turn)(++turn), how = cable() ? "Auto" : method();
  if (!picks.length || !to.length) return;
  const bytes = picks.reduce((n, f) => n + (f.size ?? 0), 0);
  const why = obstacle(how, to);
  if (why) return void setStep({ name: to[0].name, failed: `${why} Choose Auto.` });
  if (how === "Router" && now.direct.is === "on") {
    // Still in the network of a phone, from the files before.
    setStep({ name: to[0].name, hint: "Going back to the Wi-Fi of this PC." });
    leaveDirect();
    const back = () => to.map((d) => devices().find((x) => x.key === d.key)).filter((d) => d?.near && !DIRECT.test(d.address)) as Device[];
    if (!(await until(() => now.direct.is !== "on" && back().length === to.length, 30, mine))) return void (mine() && setStep({ name: to[0].name, failed: `${to[0].name} is not on the same Wi-Fi. Choose Auto.` }));
    to = back();
  }
  const addresses = new Map(to.map((d) => [d.key, d.address]));
  const far = to.filter((d) => !d.near), byCable = cable();
  if (far.length > 1 || (far.length && to.length > 1)) return say("Not all of them are on this Wi-Fi. Send to one phone at a time, or put them on the same Wi-Fi.");
  const one = !byCable && to.length === 1 && how !== "Router" && (how === "Direct" || far.length || (to[0].door && bytes > WORTH)) ? to[0] : null;
  if (one && !one.phone) return say(`${one.name} is not on the same network as this PC.`);
  if (one) {
    const address = await way(one, mine, how === "Direct");
    if (!address || !mine()) return;
    addresses.set(one.key, address);
  }
  try {
    const answer = await ask<{ left_out: string[] }>("send", { picks: picks.map((p) => ({ path: p.path })), targets: to.map((d) => ({ name: d.name, address: addresses.get(d.key), id: d.id, cable: byCable, stay: how === "Router" })) });
    setPicks([]);
    if (answer.left_out.length) say(`Left out: ${answer.left_out[0]}${answer.left_out.length > 1 ? `, and ${answer.left_out.length - 1} more` : ""}`);
  } catch (e) {
    say(e);
  }
  if (mine()) setStep(null);
}

const answered = new Set<string>();
const [answeredTurn, bump] = createSignal(0);
/** A phone without a common network wants to send something here, and nobody has compared a number with it yet. */
export const calling = () => (answeredTurn(), now.direct.is === "on" || now.direct.is === "joining") ? undefined : devices().find((d) => d.door?.calls && !d.known && !answered.has(d.door.password));
export const answerCall = (d: Device, yes: boolean) => { const door = { ...d.door! }; answered.add(door.password); bump(answeredTurn() + 1); if (yes) switchForNow({ name: d.name, ...door }); };

/** Known devices need no click: whoever calls this PC in, or has made a faster way for files that are moving. */
export function follow() {
  createEffect(() => {
    answeredTurn();
    if (now.direct.is === "on" || now.direct.is === "joining" || step()) return;
    const caller = devices().find((d) => d.known && d.door?.calls && !answered.has(d.door.password));
    const offer = now.offers.find((o) => !answered.has(o.password) && now.transfers.some((t) => t.peer === o.id && !t.cable && !t.stay && !ended(t) && t.state.is !== "asking"));
    const door = caller ? { name: caller.name, network: caller.door!.network, password: caller.door!.password } : offer && { name: offer.name, network: offer.network, password: offer.password };
    if (!door) return;
    // Once is enough for one that does not let us in.
    answered.add(door.password);
    if (!now.wired) say(`${door.name} connects directly. This PC has no internet until the files are done.`);
    switchForNow(door);
  });
}

export async function accept(t: Transfer, always: boolean) {
  if (!(await run("answer", { key: t.key, yes: true })) || !always || !t.peer) return;
  // The device becomes known a moment after the answer.
  for (let i = 0; i < 20; i++) {
    await new Promise((r) => setTimeout(r, 60));
    if (await ask("auto_accept", { id: t.peer, on: true }).then(() => true, () => false)) return;
  }
}

export const joinDirect = (w: Way) => invoke<Direct>("direct_join", w).then((d) => setNow("direct", reconcile(d)), say);
/** Only for the files that are on their way. Afterwards this PC goes back to its own Wi-Fi by itself. */
export async function switchForNow(w: Way) {
  await joinDirect({ name: w.name, network: w.network, password: w.password });
  let idle = 0;
  const watch = setInterval(() => {
    if (now.direct.is !== "on") { if (now.direct.is !== "joining") clearInterval(watch); return; }
    idle = active().length || asking().length || comparing().length || step() ? 0 : idle + 1;
    if (idle < 20) return;
    clearInterval(watch);
    leaveDirect();
    say("The files are over. This PC goes back to its own Wi-Fi.");
  }, 1000);
}
export const leaveDirect = () => invoke("direct_leave").catch(say);
// ---- A newer version --------------------------------------------------------------

export type Update = { version: string; notes: string[]; windows: { size: number } };
type Renewal = { is: "idle" | "looking" | "newest" | "coming" | "restarting" } | { is: "found"; update: Update } | { is: "failed"; why: string };
export const [version, setVersion] = createSignal("");
export const [renewal, setRenewal] = createSignal<Renewal>({ is: "idle" });
export const [arrived, setArrived] = createSignal(0);
listen<number>("update", (e) => setArrived(e.payload));
export async function lookForUpdate() {
  setRenewal({ is: "looking" });
  await invoke<{ update: Update | null }>("update_look").then(({ update }) => setRenewal(update ? { is: "found", update } : { is: "newest" }), (e) => setRenewal({ is: "failed", why: String(e) }));
}
export async function takeUpdate() {
  setArrived(0);
  setRenewal({ is: "coming" });
  // When it works, this window closes and the new one opens.
  await invoke("update_take").then(() => setRenewal({ is: "restarting" }), (e) => setRenewal({ is: "failed", why: String(e) }));
}
export const copyReport = () => invoke<string>("report_text").then((t) => navigator.clipboard.writeText(t)).then(() => say("The report is copied. Paste it into an email or a message."), say);

export const openTarget = () => invoke("open_target").catch(say);
export const clearPast = () => invoke("clear_history").then(() => setPast([]), say);
export const filesOf = (key: string) => ask<{ files: FileState[] }>("files", { key, from: 0, count: 300 }).then((a) => a.files, () => []);
