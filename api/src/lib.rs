//! The core for the screens, whatever they are written in: questions and answers in JSON.

pub mod update;

use daddyfiles_core::{cable, search::Index, Config, DeviceId, Node, Peer, Pick, State, Target};
use serde::Deserialize;
use serde_json::{Value, json};
use std::net::{SocketAddr, ToSocketAddrs};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

static NODE: Mutex<Option<Arc<Node>>> = Mutex::new(None);
/// The names of all files, for the search, and whose they are.
static NAMES: Mutex<Option<(PathBuf, Arc<Index>)>> = Mutex::new(None);
/// Held while names are read, so that nobody reads them twice at the same time.
static READING: Mutex<()> = Mutex::new(());

#[derive(Deserialize)]
#[serde(tag = "do", rename_all = "snake_case")]
enum Request {
    Start {
        folder: PathBuf,
        target: PathBuf,
        name: String,
        kind: String,
        /// For tests: reachable only from this computer, on this port.
        #[serde(default)]
        local_port: Option<u16>,
    },
    State,
    Send { picks: Vec<Pick>, targets: Vec<To> },
    Answer { key: String, yes: bool },
    Pause { key: String, on: bool },
    Cancel { key: String },
    CarryOn { key: String },
    Forget { key: String },
    Files { key: String, from: usize, count: usize },
    Name { name: String },
    AutoAccept { id: DeviceId, on: bool },
    ForgetPeer { id: DeviceId },
    /// This device makes a network of its own. Without a name: no longer.
    Direct { network: Option<String>, password: Option<String> },
    /// This device is in another network now.
    NetworkChanged,
    /// This device came into one more network, or left it. The others are asked to answer; nothing is broken off.
    LookAgain,
    /// A code for the camera of another phone, as rows of dark (`#`) and light places.
    Qr { text: String },
    /// Where received files go from now on.
    Target { folder: PathBuf },
    /// The download folder of this user, wherever it was moved to.
    Downloads,
    /// Whether the newest version on GitHub is genuine, and newer than this one.
    /// `have` is the version of the app around this, which is what the system compares when it installs.
    Update { text: String, signature: String, have: String },
    /// Reads the names of all files in a folder again. The search goes on with the old ones meanwhile.
    SearchLook { folder: PathBuf },
    /// What fits these words in the folder and everything below it, the best first.
    Search { folder: PathBuf, words: String, most: usize },
    /// Size and number of files of something that was chosen.
    Weigh { path: PathBuf },
}

#[derive(Deserialize)]
struct To {
    name: String,
    address: String,
    id: Option<DeviceId>,
    /// Over the USB cable, and by no other way.
    #[serde(default)]
    cable: bool,
    /// The id came from a code on its screen.
    #[serde(default)]
    scanned: bool,
    /// Only through the network that both are in.
    #[serde(default)]
    stay: bool,
}

/// A fault inside becomes an error for this one question, never the end of the app.
pub fn ask(request: Value) -> Result<Value, String> {
    std::panic::catch_unwind(|| handle(serde_json::from_value(request).map_err(|e| e.to_string())?).map_err(|e| e.to_string())).unwrap_or_else(|_| Err("something went wrong inside".into()))
}

/// The same for callers that only have text. An error comes back as `{"error": "..."}`.
pub fn answer(request: &str) -> String {
    match serde_json::from_str(request).map_err(|e| e.to_string()).and_then(ask) {
        Ok(v) => v.to_string(),
        Err(why) => json!({ "error": why }).to_string(),
    }
}

/// What a code says that a camera sees. `light` has one byte for each dot, and `wide` bytes from one row to the next.
pub fn scan(light: &[u8], width: usize, height: usize, wide: usize) -> Option<String> {
    if width == 0 || height == 0 || wide < width || light.len() < wide * (height - 1) + width {
        return None;
    }
    let see = || rqrr::PreparedImage::prepare_from_greyscale(width, height, |x, y| light[y * wide + x]).detect_grids().iter().find_map(|g| g.decode().ok()).map(|(_, text)| text);
    std::panic::catch_unwind(see).ok().flatten()
}

fn names_of(folder: &Path, again: bool) -> Arc<Index> {
    let there = || NAMES.lock().unwrap_or_else(|e| e.into_inner()).as_ref().filter(|n| n.0 == folder).map(|n| n.1.clone());
    if !again && let Some(n) = there() {
        return n;
    }
    let _reading = READING.lock().unwrap_or_else(|e| e.into_inner());
    // Somebody else may have read them while this one waited.
    if !again && let Some(n) = there() {
        return n;
    }
    let index = Arc::new(Index::read(folder));
    *NAMES.lock().unwrap_or_else(|e| e.into_inner()) = Some((folder.into(), index.clone()));
    index
}

fn node() -> Result<Arc<Node>, String> {
    NODE.lock().unwrap_or_else(|e| e.into_inner()).clone().ok_or_else(|| "not started".into())
}

fn handle(request: Request) -> Result<Value, Box<dyn std::error::Error>> {
    if let Request::Start { folder, target, name, kind, local_port } = request {
        let mut slot = NODE.lock().unwrap_or_else(|e| e.into_inner());
        if slot.is_none() {
            let mut config = Config::new(folder, target, name);
            config.kind = kind;
            if let Some(port) = local_port {
                (config.local, config.discover, config.port) = (true, false, port);
            }
            *slot = Some(Arc::new(Node::start(config)?));
        }
        return Ok(json!({}));
    }
    match &request {
        Request::Downloads => return Ok(json!({ "folder": dirs::download_dir().or_else(dirs::home_dir) })),
        Request::Weigh { path } => {
            let (found, _) = daddyfiles_core::files::collect(&[Pick::from(path)]);
            return Ok(json!({ "size": found.iter().map(|f| f.size).sum::<u64>(), "files": found.iter().filter(|f| !f.folder).count(), "folder": path.is_dir() }));
        }
        Request::SearchLook { folder } => return Ok(json!({ "names": names_of(folder, true).len() })),
        Request::Search { folder, words, most } => {
            let (hits, count) = names_of(folder, false).find(words, (*most).min(2000));
            return Ok(json!({ "hits": hits, "count": count }));
        }
        Request::Update { text, signature, have } => {
            return Ok(json!({ "have": have, "update": update::check(text, signature, have)? }));
        }
        Request::Qr { text } => {
            let code = qrcode::QrCode::new(text).map_err(|e| e.to_string())?;
            let rows: Vec<String> = code.to_colors().chunks(code.width()).map(|r| r.iter().map(|c| c.select('#', ' ')).collect()).collect();
            return Ok(json!({ "rows": rows }));
        }
        _ => {}
    }
    let node = node()?;
    let transfer = |key: &str| node.board().get(key).ok_or("this transfer is no longer there");
    match request {
        Request::Start { .. } | Request::Downloads | Request::Weigh { .. } | Request::Qr { .. } | Request::Update { .. } | Request::SearchLook { .. } | Request::Search { .. } => {}
        Request::Direct { network, password } => node.offer_direct(network.zip(password)),
        Request::NetworkChanged => node.network_changed(),
        Request::LookAgain => node.look_again(),
        Request::Target { folder } => {
            std::fs::create_dir_all(&folder)?;
            node.set_target(folder);
        }
        Request::State => {
            let peers: Vec<_> = node.peers().all().into_iter().map(|(id, p)| json!({ "id": id, "name": p.name, "auto_accept": p.auto_accept, "address": p.address })).collect();
            let transfers: Vec<_> = node.board().all().iter().map(|t| t.view()).collect();
            if transfers.iter().any(|t| !matches!(t.state, State::Done | State::Stopped { .. } | State::Asking)) {
                stay_awake();
            }
            return Ok(json!({ "id": node.id(), "name": node.name(), "target": node.target(), "addresses": addresses(node.port()), "found": node.found(), "usb": usb(&node), "wired": cable::wired(), "offers": node.direct_offers().into_iter().map(|(id, o)| json!({ "id": id, "name": o.name, "network": o.network, "password": o.password })).collect::<Vec<_>>(), "peers": peers, "transfers": transfers }));
        }
        Request::Send { picks, targets } => {
            let targets = targets.into_iter().map(|t| Ok(Target { address: resolve(&t.address)?, name: t.name, id: t.id, scanned: t.scanned && t.id.is_some(), cable: t.cable, stay: t.stay })).collect::<Result<Vec<_>, String>>()?;
            let (started, left_out) = node.send(&picks, targets)?;
            return Ok(json!({ "keys": started.iter().map(|t| t.view().key).collect::<Vec<_>>(), "left_out": left_out }));
        }
        Request::Answer { key, yes } => transfer(&key)?.answer(yes)?,
        Request::Pause { key, on } => transfer(&key)?.pause(on)?,
        Request::Cancel { key } => transfer(&key)?.cancel()?,
        Request::CarryOn { key } => node.carry_on(&key)?,
        Request::Forget { key } => node.forget(&key),
        Request::Files { key, from, count } => return Ok(json!({ "files": transfer(&key)?.files(from, count.min(500)) })),
        Request::Name { name } => node.set_name(&name),
        Request::AutoAccept { id, on } => {
            let peer = node.peers().get(&id).ok_or("this device is not known")?;
            node.peers().put(id, Peer { auto_accept: on, ..peer })?;
        }
        Request::ForgetPeer { id } => node.peers().forget(&id)?,
    }
    Ok(json!({}))
}

/// Asked for with every look at a running transfer, so it ends by itself. The screen may still go dark.
#[cfg(windows)]
fn stay_awake() {
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn SetThreadExecutionState(flags: u32) -> u32;
    }
    const SYSTEM_REQUIRED: u32 = 1;
    unsafe { SetThreadExecutionState(SYSTEM_REQUIRED) };
}

/// On Android the service holds the locks.
#[cfg(not(windows))]
fn stay_awake() {}

fn resolve(address: &str) -> Result<SocketAddr, String> {
    let address = address.trim();
    let all = address.to_socket_addrs().or_else(|_| (address, daddyfiles_core::node::PORT).to_socket_addrs());
    all.ok().and_then(|mut a| a.find(SocketAddr::is_ipv4)).ok_or_else(|| format!("{address} is not an address"))
}

/// The USB cable: whether it is a network now, how fast Windows says it is, and who is at the other end.
fn usb(node: &Node) -> Value {
    let cables = cable::cables();
    json!({ "on": !cables.is_empty(), "megabits": cables.iter().map(|c| c.megabits).max().unwrap_or(0), "found": node.cabled() })
}

fn addresses(port: u16) -> Vec<String> {
    // Nothing is sent by this. It only asks the system which way it would go.
    let main = std::net::UdpSocket::bind("0.0.0.0:0").and_then(|s| s.connect("192.0.2.1:9").and_then(|_| s.local_addr())).map(|a| a.ip()).ok();
    let mut all: Vec<_> = if_addrs::get_if_addrs().unwrap_or_default().into_iter().filter(|i| !i.is_loopback() && !i.is_link_local() && i.ip().is_ipv4() && !i.name.starts_with("vEthernet") && !cable::over(i.ip())).map(|i| i.ip()).collect();
    all.sort_by_key(|ip| Some(*ip) != main);
    let mut all: Vec<_> = all.iter().map(|ip| ip.to_string()).collect();
    if port != daddyfiles_core::node::PORT {
        all.iter_mut().for_each(|a| *a += &format!(":{port}"));
    }
    all
}

#[cfg(test)]
mod tests {
    use super::*;

    /// As a camera sees it: turned a little, darker on one side, with noise, and rows that are longer than the picture.
    #[test]
    fn reads_a_code_from_a_picture() {
        let text = format!("WIFI:T:WPA;S:DIRECT-DF-AB2C;P:abcdefghjk;DF:{},5180,Rafi\\'s phone;;", "0123456789abcdef".repeat(4));
        let code = qrcode::QrCode::new(&text).unwrap();
        let (n, dots) = (code.width() as f32, code.to_colors());
        let (w, h, wide) = (1280usize, 720usize, 1344usize);
        let mut light = vec![0u8; wide * h];
        for turn in [0.0f32, 0.12, 1.4, 3.0] {
            let (sin, cos, dot) = (turn.sin(), turn.cos(), 460.0 / n);
            for y in 0..h {
                for x in 0..w {
                    let (dx, dy) = (x as f32 - 660.0, y as f32 - 350.0);
                    let (a, b) = ((dx * cos + dy * sin) / dot + n / 2.0, (dy * cos - dx * sin) / dot + n / 2.0);
                    let inside = a >= 0.0 && b >= 0.0 && a < n && b < n;
                    let dark = inside && dots[b as usize * n as usize + a as usize] == qrcode::Color::Dark;
                    let noise = ((x * 7919 + y * 104729) % 23) as f32;
                    light[y * wide + x] = ((if dark { 40.0 } else { 190.0 }) - x as f32 / 30.0 + noise) as u8;
                }
            }
            assert_eq!(scan(&light, w, h, wide).as_deref(), Some(&text[..]), "turned by {turn}");
        }
        assert_eq!(scan(&vec![90; wide * h], w, h, wide), None);
        assert_eq!(scan(&light, w, h + 1, wide), None);
    }

    #[test]
    fn searches_and_reads_the_names_again() {
        let dir = tempfile::tempdir().unwrap();
        let ask = |v: Value| -> Value { serde_json::from_str(&answer(&v.to_string())).unwrap() };
        let find = || ask(json!({ "do": "search", "folder": dir.path(), "words": "tax", "most": 10 }));
        std::fs::create_dir(dir.path().join("deep")).unwrap();
        std::fs::write(dir.path().join("deep/Tax 2026.pdf"), b"123").unwrap();
        let got = find();
        assert_eq!((&got["count"], &got["hits"][0]["name"], &got["hits"][0]["size"]), (&json!(1), &json!("Tax 2026.pdf"), &json!(3)));
        std::fs::write(dir.path().join("tax.txt"), b"1").unwrap();
        assert_eq!(find()["count"], 1);
        assert_eq!(ask(json!({ "do": "search_look", "folder": dir.path() }))["names"], 3);
        assert_eq!(find()["count"], 2);
    }

    #[test]
    fn speaks_json() {
        assert!(answer("{").contains("error"));
        assert!(answer(r#"{"do":"state"}"#).contains("not started"));
        let dir = tempfile::tempdir().unwrap();
        let ask = |v: Value| -> Value { serde_json::from_str(&answer(&v.to_string())).unwrap() };
        assert_eq!(ask(json!({ "do": "start", "folder": dir.path().join("p"), "target": dir.path().join("in"), "name": "Test", "kind": "phone" })), json!({}));
        let state = ask(json!({ "do": "state" }));
        assert_eq!((&state["name"], &state["transfers"]), (&json!("Test"), &json!([])));
        assert!(ask(json!({ "do": "send", "picks": [{ "path": "x" }], "targets": [{ "name": "a", "address": "no address" }] }))["error"].is_string());
        std::fs::create_dir(dir.path().join("two")).unwrap();
        std::fs::write(dir.path().join("two/a"), b"12345").unwrap();
        std::fs::write(dir.path().join("two/b"), b"123").unwrap();
        assert_eq!(ask(json!({ "do": "weigh", "path": dir.path().join("two") })), json!({ "size": 8, "files": 2, "folder": true }));
        let other = dir.path().join("elsewhere");
        ask(json!({ "do": "target", "folder": other }));
        assert_eq!(ask(json!({ "do": "state" }))["target"], json!(other));
        assert!(ask(json!({ "do": "downloads" }))["folder"].is_string());
        assert_eq!(resolve("10.0.2.2").unwrap().port(), 47820);
        assert_eq!(resolve(" 10.0.2.2:5000 ").unwrap().port(), 5000);
    }
}
