import "@fontsource-variable/figtree/index.css";
import "./style.css";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { open } from "@tauri-apps/plugin-dialog";
import { createEffect, createResource, createSignal, For, type JSX, Match, onMount, Show, Switch } from "solid-js";
import { render } from "solid-js/web";
import {
  accept, active, addAddress, addPicks, answerCall, arrived, asking, cable, calling, clearPast, comparing, copyReport, type Device, devices, ended, filesOf, follow, leaveDirect, listed, lookForUpdate, note, now, onCable, openTarget, past, pickCabled, picked, renewal, run, say, set, setCable, setTheme, start, step, takeUpdate, theme, toggle, type Transfer, type Update, version,
} from "./core";
import { Animal } from "./animals";
import { BeamCard } from "./beam-card";
import { Icon, Round } from "./icons";
import { Bar, Graph, Speed } from "./motion";
import { Choice } from "./picks";
import { absent } from "./places";
import { Radar } from "./radar";
import { day, duration, plural, size } from "./words";

type Tab = "Transfer" | "History" | "Settings";
const TABS: Tab[] = ["Transfer", "History", "Settings"];
const [tab, setTab] = createSignal<Tab>("Transfer");
const [over, setOver] = createSignal(false);
const [leaving, setLeaving] = createSignal(false);
const win = getCurrentWindow();

const chooseFiles = async () => addPicks((await open({ multiple: true, title: "Choose files" }).catch((e) => (say(e), null))) ?? []);
const chooseFolders = async () => addPicks((await open({ multiple: true, directory: true, title: "Choose folders" }).catch((e) => (say(e), null))) ?? []);

function App() {
  createEffect(() => {
    if (theme() === "system") delete document.documentElement.dataset.theme;
    else document.documentElement.dataset.theme = theme();
  });
  createEffect(() => asking().length && setTab("Transfer"));
  onMount(async () => {
    getCurrentWebview().onDragDropEvent(({ payload: p }) => {
      setOver(p.type === "enter" || p.type === "over");
      if (p.type === "drop") {
        addPicks(p.paths);
        setTab("Transfer");
      }
    });
    win.onCloseRequested((e) => {
      if (!active().length) return;
      e.preventDefault();
      setLeaving(true);
    });
    await start();
    follow();
    await document.fonts.ready;
    await win.show();
  });
  return (
    <>
      <TitleBar />
      <Show when={!now.failure} fallback={<main class="failure"><h1>DaddyFiles could not start</h1><p>{now.failure}</p></main>}>
        <Show when={now.ready}>
          <Switch>
            <Match when={tab() === "Transfer"}><main class="work"><Side /><Work /></main></Match>
            <Match when={tab() === "History"}><History /></Match>
            <Match when={tab() === "Settings"}><Settings /></Match>
          </Switch>
        </Show>
      </Show>
      <Show when={note()}><p class="note" role="status">{note()}</p></Show>
      <Show when={leaving()}><Leave /></Show>
    </>
  );
}

function TitleBar() {
  let mark!: HTMLElement;
  const buttons: HTMLButtonElement[] = [];
  // One white pill that slides under the chosen tab.
  const place = () => {
    const b = buttons[TABS.indexOf(tab())];
    mark.style.transform = `translateX(${b.offsetLeft}px)`;
    mark.style.width = b.offsetWidth + "px";
  };
  onMount(() => {
    createEffect(place);
    document.fonts.ready.then(place);
  });
  return (
    <header data-tauri-drag-region>
      <h1 data-tauri-drag-region>DaddyFiles</h1>
      <nav>
        <i ref={mark} />
        <For each={TABS}>{(t, i) => <button ref={(e) => (buttons[i()] = e)} aria-pressed={tab() === t} onClick={() => setTab(t)}>{t}</button>}</For>
      </nav>
      <div class="window">
        <button aria-label="Minimise" onClick={() => win.minimize()}><Icon of="min" size={17} width={1.6} /></button>
        <button aria-label="Maximise" onClick={() => win.toggleMaximize()}><Icon of="max" size={15} width={1.8} /></button>
        <button aria-label="Close" class="x" onClick={() => win.close()}><Icon of="close" size={17} width={1.6} /></button>
      </div>
    </header>
  );
}

/** Only while this PC is in the network of a phone, or on its way there. */
const DirectLink = () => (
  <Show when={now.direct.is === "on" || (now.direct.is === "joining" && !step())}>
    <section class="card direct rise" classList={{ lit: now.direct.is === "on" }}>
      <Show when={now.direct.is === "on"} fallback={<><b>Connecting to {now.direct.name}</b><i class="going" /></>}>
        <b>Directly connected to {now.direct.name}</b><p>Full speed{now.direct.megabits ? `, ${now.direct.megabits} Mbit/s` : ""}. {now.wired ? "" : "No internet on this PC until the files are done. "}Afterwards it goes back to its own Wi-Fi.</p>
        <button class="white" onClick={leaveDirect}>Back to my Wi-Fi now</button>
      </Show>
    </section>
  </Show>
);

/** For the rare case that the two do not find each other. Closed, because nobody should have to think about it. */
function Trouble() {
  const [open, setOpen] = createSignal(false);
  const [address, setAddress] = createSignal("");
  return (
    <section class="card trouble">
      <button class="fold-head" aria-expanded={open()} onClick={() => setOpen(!open())}>The device is not here?<span classList={{ turned: open() }}><Icon of="more" size={18} width={2.2} /></span></button>
      <div class="fold" classList={{ open: open() }}><div>
        <p>Both need DaddyFiles open, with Wi-Fi and Bluetooth on. On the phone press Receive.</p>
        <form onSubmit={(e) => { e.preventDefault(); addAddress(address()); setAddress(""); }}>
          <label for="address">On the same network an address also works:</label>
          <input id="address" autocomplete="off" spellcheck={false} placeholder="192.168.0.10" value={address()} onInput={(e) => setAddress(e.currentTarget.value)} />
          <button class="soft" disabled={!address().trim()}>Add</button>
        </form>
        <Show when={now.addresses.length}><p>This PC is <b class="address">{now.addresses.join(" or ")}</b></p></Show>
      </div></div>
    </section>
  );
}

function Side() {
  const about = (d: Device) => (active().some((t) => t.peer === d.id && d.id) ? "Connected now" : d.id === null ? "Typed address" : !d.near && !d.heard ? "Not here now" : d.known ? "Nearby, confirmed before" : "Nearby, new");
  const here = () => devices().filter((d) => d.near || d.heard);
  // More than fit around the middle go into a list below.
  const others = () => [...here().slice(7), ...absent(devices())];
  return (
    <Show when={!cable()} fallback={<UsbSide />}>
    <aside>
      <div class="row between head"><h2>Send to</h2><button class="soft" title="Send through a USB cable" onClick={() => setCable(true)}>USB</button></div>
      <Radar devices={here().slice(0, 7)} about={about} badge={(d, on) => <Icon of={on ? "check" : d.phone ? "phone" : "pc"} size={14} width={on ? 3.4 : 2.2} />} />
      <Show when={!here().length}><div class="looking"><b>Looking for devices</b><p>On the phone press Receive, or Send to choose this PC.</p></div></Show>
      <Show when={others().length}>
        <ul class="devices">
          <For each={others()}>{(d) => (
            <li><button aria-pressed={picked().has(d.key)} onClick={() => toggle(d.key)}>
              <Animal of={d.key} />
              <span><b>{d.name}</b><small>{about(d)}</small></span>
              <em><Icon of="check" size={18} width={3} /></em>
            </button></li>
          )}</For>
        </ul>
      </Show>
      <DirectLink />
      <Trouble />
    </aside>
    </Show>
  );
}

/** Slower than this is a cable of the older kind, whatever is printed on the phone. */
const oldCable = () => now.usb.megabits > 0 && now.usb.megabits < 1000;

/** Only the phone at the other end of the cable. The files go this way because the user chose it, and by no other. */
function UsbSide() {
  const phone = onCable;
  return (
    <aside>
      <div class="row head"><Round of="back" name="Back" onClick={() => setCable(false)} /><h2>Send via USB</h2></div>
      <div class="wire" classList={{ live: !!phone() }}>
        <div><Animal of={now.id} /><b>This PC</b></div>
        <i><em /><em /><em /></i>
        <div><Show when={phone()} keyed fallback={<><span class="disc"><Icon of="phone" size={30} /></span><b>Phone</b></>}>{(d) => <><Animal of={d.key} /><b>{d.name}</b></>}</Show></div>
      </div>
      <Show when={now.usb.devices.length > 1}>
        <ul class="devices"><For each={now.usb.devices}>{(d) => <li><button aria-pressed={phone()?.key === d.key} onClick={() => pickCabled(d.key)}><Animal of={d.key} /><span><b>{d.name}</b></span><em><Icon of="check" size={18} width={3} /></em></button></li>}</For></ul>
      </Show>
      <section class="card">
        <Switch>
          <Match when={phone()}><b>USB connected</b><p>{oldCable() ? "This cable is USB 2. A USB 3 cable is several times faster, and Wi-Fi can be faster too." : "The files go through the cable."}</p><p>While tethering is on, this PC also uses the internet of the phone. Switch it off on the phone afterwards.</p></Match>
          <Match when={now.usb.on}><b>Looking for the phone</b><p>Open DaddyFiles on the phone.</p></Match>
          <Match when={true}><b>Connect the phone with a USB cable</b><p>Then on the phone: open DaddyFiles, press Receive, then USB at the top. It shows how to turn on USB tethering.</p></Match>
        </Switch>
      </section>
    </aside>
  );
}

function Work() {
  const busy = () => asking().length + comparing().length + listed().length > 0 || !!calling();
  return (
    <div class="column">
      <Show when={busy()}>
        <div class="flow">
          <Caller />
          <For each={asking()}>{(t) => <Request t={t} />}</For>
          <For each={comparing()}>{(t) => <Question t={t} />}</For>
          <BeamCard />
          <Show when={active().some((t) => t.state.is !== "compare")}><Together /></Show>
          <For each={listed()}>{(t) => <Running t={t} />}</For>
        </div>
      </Show>
      <Choice small={busy()} over={over()} onFiles={chooseFiles} onFolders={chooseFolders} />
    </div>
  );
}

const digits = (code: string | null) => (code ? `${code.slice(0, 3)} ${code.slice(3)}` : "");

function Request(p: { t: Transfer }) {
  const [always, setAlways] = createSignal(false);
  return (
    <section class="request rise">
      <div class="row">
        <div class="grow"><h3>{p.t.name} wants to send {plural(p.t.files, "file")}, {size(p.t.total)}</h3><p>Saves in {now.target}</p></div>
        <Show when={p.t.code}><div class="code"><small>{p.t.name} must show</small><strong>{digits(p.t.code)}</strong></div></Show>
      </div>
      <div class="row">
        <label class="grow tick"><input type="checkbox" checked={always()} onChange={(e) => setAlways(e.currentTarget.checked)} />Always accept from this device</label>
        <button class="line" onClick={() => run("answer", { key: p.t.key, yes: false })}>Decline</button>
        <button class="white" onClick={() => accept(p.t, always())}>Accept</button>
      </div>
    </section>
  );
}

const Question = (p: { t: Transfer }) => (
  <section class="card question rise">
    <div class="grow"><h3>Does {p.t.name} show this number?</h3><p>You only do this the first time. If the numbers differ, someone else has answered.</p></div>
    <strong class="number">{digits(p.t.code)}</strong>
    <button class="soft" onClick={() => run("answer", { key: p.t.key, yes: false })}>No</button>
    <button class="strong" onClick={() => run("answer", { key: p.t.key, yes: true })}>Yes, the same</button>
  </section>
);

/** Which way the files take. The change to the faster one happens by itself, so this only tells. */
const Faster = () => (
  <Switch>
    <Match when={active().length && active().every((t) => t.cable)}><p class="faster"><span class="grow"><b>Through the USB cable.</b>{oldCable() ? " This one is USB 2. A USB 3 cable is several times faster." : ""}</span></p></Match>
    <Match when={now.direct.is === "on"}><p class="faster"><span class="grow"><b>Direct link, full speed.</b> {now.wired ? "" : "No internet on this PC until the files are done. "}Afterwards it goes back to its own Wi-Fi.</span></p></Match>
    <Match when={now.direct.is === "joining"}><div class="faster"><span class="grow"><b>Changing to the direct link.</b> The files go on by themselves.</span><i class="going" /></div></Match>
  </Switch>
);

/** A phone that is in no common network wants to send something here. */
const Caller = () => (
  <Show when={calling()} keyed>{(d) => (
    <section class="request rise">
      <div class="row"><div class="grow"><h3>{d.name} wants to connect to this PC</h3><p>This PC leaves its Wi-Fi until the files are over. Nothing is saved before you accept it.</p></div>
        <button class="line" onClick={() => answerCall(d, false)}>No</button><button class="white" onClick={() => answerCall(d, true)}>Connect</button></div>
    </section>
  )}</Show>
);

/** Everything that moves, as one number and one line. */
function Together() {
  const sum = (f: (t: Transfer) => number) => active().reduce((n, t) => n + f(t), 0);
  const speed = () => sum((t) => t.speed), done = () => sum((t) => t.done), total = () => sum((t) => t.total);
  return (
    <section class="card together rise">
      <div class="top">
        <div><p>{active().length > 1 ? `${active().length} transfers together` : active()[0] && (active()[0].sending ? "To " : "From ") + active()[0].name}</p><Speed value={speed()} /></div>
        <Graph />
      </div>
      <Bar part={total() ? done() / total() : 0} />
      <Faster />
      <div class="row between"><span class="figures">{size(done())} of {size(total())}{speed() > 0 ? `, ${duration((total() - done()) / speed())} left` : ""}</span><small>Encrypted, straight from one device to the other</small></div>
    </section>
  );
}

function told(t: Transfer): string {
  const s = t.state;
  switch (s.is) {
    case "connecting": return "Connecting";
    case "waiting": return `Waiting for a yes on ${t.name}`;
    case "checking": return "Checking what is already here";
    case "reconnecting": return `The connection broke. It goes on from ${size(t.done)} as soon as ${t.name} is back.`;
    case "done": return `${plural(t.files_done, "file")}, ${size(t.done)}${t.seconds > 0.3 ? ` at ${size(t.done / t.seconds)}/s` : ""}. ${t.failed.length ? `${plural(t.failed.length, "file")} not sent.` : "Every file checked."}`;
    case "stopped":
      if (s.refusal?.is === "no_space") return `Not enough space: ${size(s.refusal.needed ?? 0)} needed, ${size(s.refusal.free ?? 0)} free`;
      return s.can_continue && t.done > 0 ? `${s.why}. ${size(t.done)} are safe, it continues from there.` : (s.why ?? "Stopped");
    default:
      if (s.is === "moving" && !t.done && !t.speed) return `Waiting for ${t.name}`;
      return `${size(t.done)} of ${size(t.total)}${s.is === "paused" ? ", paused" : t.speed > 0 ? `, ${size(t.speed)}/s, ${duration((t.total - t.done) / t.speed)} left` : ""}`;
  }
}

function Running(p: { t: Transfer }) {
  const [open, setOpen] = createSignal(false);
  const [files] = createResource(() => open() && ([p.t.key, p.t.files_done] as const), ([key]) => filesOf(key));
  const is = () => p.t.state.is;
  // Files go one after the other, so what is not in finished files belongs to the first unfinished one.
  const at = () => files.latest?.findIndex((f) => !f.finished) ?? -1;
  const part = () => Math.min(99, Math.floor(((p.t.done - (files.latest ?? []).reduce((n, f) => n + (f.finished ? f.size : 0), 0)) / (files.latest?.[at()]?.size || 1)) * 100));
  return (
    <section class="card running rise">
      <div class="row">
        <span class="disc" classList={{ full: is() === "done" }}><Icon of={is() === "done" ? "check" : is() === "stopped" || is() === "reconnecting" ? "lost" : p.t.sending ? "up" : "down"} size={21} width={is() === "done" ? 3 : 2.1} /></span>
        <div class="grow"><b>{p.t.sending ? "To" : "From"} {p.t.name}</b><p class="figures" classList={{ bad: p.t.failed.length > 0 }}>{told(p.t)}</p></div>
        <Show when={is() === "moving" || is() === "paused"}><button class="soft" onClick={() => run("pause", { key: p.t.key, on: is() === "moving" })}>{is() === "paused" ? "Resume" : "Pause"}</button></Show>
        <Show when={p.t.state.can_continue}><button class="strong" onClick={() => run("carry_on", { key: p.t.key })}>Continue</button></Show>
        <Show when={is() === "done" && !p.t.sending}><button class="soft" onClick={openTarget}>Open folder</button></Show>
        <Round of="more" name={open() ? "Hide files" : "Show files"} turned={open()} onClick={() => setOpen(!open())} />
        <Round of="close" name={ended(p.t) ? "Remove from the list" : "Stop"} onClick={() => run(ended(p.t) ? "forget" : "cancel", { key: p.t.key })} />
      </div>
      <Show when={!ended(p.t) || p.t.state.can_continue}><Bar part={p.t.total ? p.t.done / p.t.total : 0} /></Show>
      <For each={p.t.failed.slice(0, 50)}>{([name, why]) => <p class="bad">{name}: {why}</p>}</For>
      <div class="fold" classList={{ open: open() }}><div>
        <ul class="files">
          <For each={files.latest}>{(f, i) => <li><span>{f.name}</span><small>{size(f.size)}</small><small classList={{ ok: f.finished || i() === at() }}>{f.finished ? "Checked" : i() === at() && part() > 0 ? `${part()}%` : "Waiting"}</small></li>}</For>
          <Show when={p.t.files > 300}><li><small>and {plural(p.t.files - 300, "more file")}</small></li></Show>
        </ul>
      </div></div>
    </section>
  );
}

const History = () => (
  <main class="page">
    <Show when={past.length} fallback={<p class="nothing">What you send and receive is listed here.</p>}>
      <ul class="past">
        <For each={past}>{(h) => (
          <li class="card"><span class="disc"><Icon of={h.sending ? "up" : "down"} size={21} width={2.1} /></span><div class="grow"><b>{plural(h.files, "file")}, {size(h.total)}</b><p>{h.sending ? "To" : "From"} {h.name}, {day(h.time)}{h.failed ? `, ${h.failed} not sent` : ""}</p></div><strong>{h.speed ? size(h.speed) + "/s" : "Instant"}</strong></li>
        )}</For>
      </ul>
      <button class="soft" onClick={clearPast}>Clear history</button>
    </Show>
  </main>
);

const Toggle = (p: { on: boolean; name: string; onChange: (on: boolean) => void }) => <input type="checkbox" role="switch" class="switch" aria-label={p.name} checked={p.on} onChange={(e) => p.onChange(e.currentTarget.checked)} />;

function Settings() {
  const [name, setName] = createSignal(now.name);
  const change = async () => {
    const folder = await open({ directory: true, title: "Save received files in", defaultPath: now.target }).catch((e) => (say(e), null));
    if (folder) set("target", folder);
  };
  return (
    <main class="page narrow">
      <form class="card" onSubmit={(e) => { e.preventDefault(); if (name().trim()) set("name", name().trim().slice(0, 40)); }}>
        <label for="name"><b>Name of this PC</b></label><p>Others see it when they look for you</p>
        <div class="row"><input id="name" class="grow" maxlength="40" value={name()} onInput={(e) => setName(e.currentTarget.value)} /><button class="soft" disabled={!name().trim() || name().trim() === now.name}>Save</button></div>
      </form>
      <section class="card">
        <div class="row"><div class="grow"><b>Save received files in</b><p>{now.target}</p></div><button class="soft" onClick={openTarget}>Open</button><button class="soft" onClick={change}>Change</button></div>
        <hr />
        <div class="row"><div class="grow"><b>Colours</b><p>Dark is easier on the eyes at night</p></div>
          <div class="choose" role="group" aria-label="Colours"><For each={["system", "light", "dark"] as const}>{(t) => <button aria-pressed={theme() === t} onClick={() => setTheme(t)}>{{ system: "Like Windows", light: "Light", dark: "Dark" }[t]}</button>}</For></div>
        </div>
      </section>
      <Show when={now.peers.length}>
        <section class="card">
          <b>Confirmed devices</b><p>Switched on: takes files from it without asking</p>
          <For each={now.peers}>{(d) => <div class="row"><span class="grow">{d.name}</span><Round of="close" name={`Forget ${d.name}`} onClick={() => run("forget_peer", { id: d.id })} /><Toggle name={`Always accept from ${d.name}`} on={d.auto_accept} onChange={(on) => run("auto_accept", { id: d.id, on })} /></div>}</For>
        </section>
      </Show>
      <Renew />
      <section class="card free"><h3>Free and open source</h3><p>No ads, no account, no tracking. Your files go straight from one device to the other and never touch a server.</p></section>
    </main>
  );
}

/** The version of this program, and a newer one if there is one. Asks GitHub only when it is clicked. */
function Renew() {
  const s = renewal, busy = () => ["looking", "coming", "restarting"].includes(s().is);
  const found = () => { const r = s(); return r.is === "found" ? (r.update as Update) : undefined; };
  const about = () => {
    const r = s();
    switch (r.is) {
      case "found": return `${size(r.update.windows.size)}, from GitHub. Your settings stay.`;
      case "newest": return "This is the newest version.";
      case "looking": return "Asking GitHub";
      case "coming": return `${Math.round(arrived() * 100)}% is here`;
      case "restarting": return "The new version is starting";
      case "failed": return r.why;
      default: return "Looks on GitHub only when you click.";
    }
  };
  return (
    <section class="card">
      <div class="row"><div class="grow"><b>{found() ? `DaddyFiles ${found()!.version} is here` : `DaddyFiles ${version()}`}</b><p classList={{ bad: s().is === "failed" }}>{about()}</p></div>
        <button class="soft" onClick={copyReport}>Report a problem</button>
        <Show when={found()} fallback={<button class="strong" disabled={busy()} onClick={lookForUpdate}>Check for updates</button>}><button class="strong" onClick={takeUpdate}>Update</button></Show></div>
      <Show when={found()}>{(u) => <ul class="news"><For each={u().notes.slice(0, 8)}>{(n) => <li>{n}</li>}</For></ul>}</Show>
      <Show when={s().is === "coming"}><Bar part={arrived()} /></Show>
    </section>
  );
}

const Leave = (): JSX.Element => (
  <div class="veil">
    <section class="card rise" role="alertdialog" aria-label="Close DaddyFiles">
      <h3>{active().length > 1 ? `${active().length} transfers are running` : "A transfer is running"}</h3>
      <p>If you close now, everything that arrived stays safe. It continues from there the next time both are open.</p>
      <div class="row"><button class="soft grow" onClick={() => win.destroy()}>Close anyway</button><button class="strong grow" onClick={() => setLeaving(false)}>Keep going</button></div>
    </section>
  </div>
);

// The page is an app: no browser menu, no reloading by accident.
addEventListener("contextmenu", (e) => { if (!(e.target instanceof HTMLInputElement)) e.preventDefault(); });
addEventListener("keydown", (e) => { if (e.key === "F5" || (e.ctrlKey && (e.key === "r" || e.key === "p"))) e.preventDefault(); });

render(() => <App />, document.getElementById("root")!);
