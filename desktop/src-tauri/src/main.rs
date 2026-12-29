//! The Windows app: a window around the web part, with the core inside this same program.
#![windows_subsystem = "windows"]

mod near;
mod report;
mod thumb;
mod update;

use serde_json::{Map, Value, json};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

/// `DADDYFILES_HOME` and `DADDYFILES_LOCAL_PORT` are for tests, which must not touch the real settings or the network.
fn home() -> PathBuf {
    std::env::var_os("DADDYFILES_HOME").or_else(|| std::env::var_os("LOCALAPPDATA").map(|l| Path::new(&l).join("DaddyFiles").into())).map_or_else(std::env::temp_dir, PathBuf::from)
}

/// Settings and history: two small files.
struct Notes {
    home: PathBuf,
    settings: Mutex<Map<String, Value>>,
    history: Mutex<Vec<Value>>,
}

impl Notes {
    fn open(home: PathBuf) -> Self {
        let read = |name: &str| fs::read(home.join(name)).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok());
        let settings = read("settings.json").and_then(|v| v.as_object().cloned()).unwrap_or_default();
        let history = read("history.json").and_then(|v| v.as_array().cloned()).unwrap_or_default();
        Notes { home, settings: Mutex::new(settings), history: Mutex::new(history) }
    }

    /// In one step, so that a crash cannot leave half a file.
    fn write(&self, name: &str, value: &impl serde::Serialize) {
        let next = self.home.join(format!("{name}.new"));
        let _ = serde_json::to_vec(value).map_err(std::io::Error::other).and_then(|b| fs::write(&next, b)).and_then(|_| fs::rename(&next, self.home.join(name)));
    }

    fn text(&self, key: &str) -> Option<String> {
        self.settings.lock().unwrap().get(key)?.as_str().filter(|s| !s.is_empty()).map(String::from)
    }

    fn remember(&self, done: Vec<Value>) {
        let mut history = self.history.lock().unwrap();
        history.splice(0..0, done);
        history.truncate(500);
        self.write("history.json", &*history);
    }
}

/// The PC in the network that a phone makes itself.
struct Direct {
    view: Mutex<Value>,
    joined: Mutex<Option<wlan::Joined>>,
    busy: AtomicBool,
    stop: AtomicBool,
}

impl Direct {
    fn show(&self, v: Value) {
        *self.view.lock().unwrap() = v;
    }

    /// Back to the old Wi-Fi. That takes Windows a few seconds, and the addresses are new again.
    fn leave(&self, view: Value) {
        self.stop.store(true, SeqCst);
        if self.joined.lock().unwrap().take().is_none() {
            return;
        }
        self.show(view);
        std::thread::spawn(|| {
            // Once for each new address, and not again while it stays: every time breaks what is running.
            let addresses = || api::ask(json!({ "do": "state" })).map_or(Value::Null, |s| s["addresses"].clone());
            let mut last = addresses();
            for _ in 0..60 {
                std::thread::sleep(Duration::from_millis(250));
                let now = addresses();
                if now != last && now.as_array().is_some_and(|a| !a.is_empty()) {
                    let _ = api::ask(json!({ "do": "network_changed" }));
                }
                last = now;
            }
        });
    }
}

/// Answers how it ended. The window hears it from `watch` as well, but a moment too late to decide anything by it.
#[tauri::command(async)]
fn direct_join(direct: tauri::State<Direct>, name: String, network: String, password: String) -> Value {
    let view = || direct.view.lock().unwrap().clone();
    if direct.joined.lock().unwrap().is_some() || direct.busy.swap(true, SeqCst) {
        return view();
    }
    direct.stop.store(false, SeqCst);
    direct.show(json!({ "is": "joining", "name": name, "network": network }));
    // With files rushing through it the radio finds no time to look for another network. So they rest until it is in.
    let moving: Vec<Value> = api::ask(json!({ "do": "state" })).ok().and_then(|s| s["transfers"].as_array().cloned()).unwrap_or_default().into_iter().filter(|t| t["state"]["is"] == "moving").map(|t| t["key"].clone()).collect();
    let rest = |on: bool| moving.iter().for_each(|key| drop(api::ask(json!({ "do": "pause", "key": key, "on": on }))));
    rest(true);
    let joined = wlan::join(&network, &password, Duration::from_secs(30), || direct.stop.load(SeqCst));
    rest(false);
    match joined {
        Ok(j) => {
            let megabits = j.speed().map_or(0, |s| s.receive.min(s.send));
            direct.show(json!({ "is": "on", "name": name, "network": network, "megabits": megabits }));
            *direct.joined.lock().unwrap() = Some(j);
            let _ = api::ask(json!({ "do": "network_changed" }));
        }
        Err(_) if direct.stop.load(SeqCst) => direct.show(json!({ "is": "off" })),
        Err(why) => direct.show(json!({ "is": "failed", "why": why })),
    }
    direct.busy.store(false, SeqCst);
    view()
}

#[tauri::command(async)]
fn direct_leave(direct: tauri::State<Direct>) {
    direct.leave(json!({ "is": "off" }));
}

/// Passes a question to the core. On a thread of its own, so the window never waits.
#[tauri::command(async)]
fn ask(request: Value) -> Result<Value, String> {
    api::ask(request)
}

#[tauri::command]
fn settings(notes: tauri::State<Notes>) -> Value {
    Value::Object(notes.settings.lock().unwrap().clone())
}

#[tauri::command(async)]
fn set(notes: tauri::State<Notes>, key: String, value: Value) -> Result<(), String> {
    match (&key[..], value.as_str()) {
        ("name", Some(name)) => drop(api::ask(json!({ "do": "name", "name": name }))?),
        ("target", Some(folder)) => drop(api::ask(json!({ "do": "target", "folder": folder }))?),
        _ => {}
    }
    let mut settings = notes.settings.lock().unwrap();
    settings.insert(key, value);
    notes.write("settings.json", &*settings);
    Ok(())
}

#[tauri::command]
fn history(notes: tauri::State<Notes>) -> Vec<Value> {
    notes.history.lock().unwrap().clone()
}

#[tauri::command]
fn clear_history(notes: tauri::State<Notes>) {
    notes.history.lock().unwrap().clear();
    notes.write("history.json", &Vec::<Value>::new());
}

#[tauri::command(async)]
fn open_target() -> Result<(), String> {
    let state = api::ask(json!({ "do": "state" }))?;
    let folder = state["target"].as_str().unwrap_or_default().to_string();
    fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
    tauri_plugin_opener::open_path(folder, None::<&str>).map_err(|e| e.to_string())
}

/// The window may read what the user chose, and nothing else on this PC.
#[tauri::command(async)]
fn allow(app: AppHandle, paths: Vec<PathBuf>) {
    let scope = app.asset_protocol_scope();
    for p in paths {
        let _ = if p.is_dir() { scope.allow_directory(&p, false) } else { scope.allow_file(&p) };
    }
}

fn chosen(app: &AppHandle, path: &Path) -> Result<(), String> {
    if !path.exists() {
        return Err(format!("{} is not there any more", path.display()));
    }
    app.asset_protocol_scope().is_allowed(path).then_some(()).ok_or_else(|| "this file was not chosen".into())
}

/// With the app that Windows uses for this kind of file.
#[tauri::command(async)]
fn open_file(app: AppHandle, path: PathBuf) -> Result<(), String> {
    chosen(&app, &path)?;
    tauri_plugin_opener::open_path(path, None::<&str>).map_err(|e| e.to_string())
}

#[tauri::command(async)]
fn show_file(app: AppHandle, path: PathBuf) -> Result<(), String> {
    chosen(&app, &path)?;
    tauri_plugin_opener::reveal_item_in_dir(path).map_err(|e| e.to_string())
}

/// `http://thumb.localhost/<path>?<size>`, with an `i` behind the size for the sign instead of the picture.
fn thumbnail(ctx: tauri::UriSchemeContext<'_, tauri::Wry>, request: tauri::http::Request<Vec<u8>>, responder: tauri::UriSchemeResponder) {
    let path = PathBuf::from(percent_encoding::percent_decode_str(request.uri().path().trim_start_matches('/')).decode_utf8_lossy().into_owned());
    let query = request.uri().query().unwrap_or_default();
    let size = query.trim_end_matches('i').parse().unwrap_or(256);
    let answer = move |file: Option<Vec<u8>>| {
        let status = if file.is_some() { 200 } else { 404 };
        let answer = tauri::http::Response::builder().status(status).header("Content-Type", "image/bmp").header("Cache-Control", "private, max-age=300").body(file.unwrap_or_default());
        responder.respond(answer.expect("a plain answer"));
    };
    if chosen(ctx.app_handle(), &path).is_err() { answer(None) } else { thumb::ask(path, size, query.ends_with('i'), answer) }
}

/// What the user can send when something went wrong.
#[tauri::command(async)]
fn report_text(notes: tauri::State<Notes>) -> String {
    report::text(&notes.home)
}

fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

fn start_core(notes: &Notes) -> Result<(), String> {
    let target = match notes.text("target") {
        Some(t) => PathBuf::from(t),
        None => Path::new(api::ask(json!({ "do": "downloads" }))?["folder"].as_str().ok_or("there is no download folder")?).join("DaddyFiles"),
    };
    let name = notes.text("name").or_else(|| std::env::var("COMPUTERNAME").ok()).unwrap_or_else(|| "My PC".into());
    let port = std::env::var("DADDYFILES_LOCAL_PORT").ok().and_then(|p| p.parse::<u16>().ok());
    api::ask(json!({ "do": "start", "folder": notes.home.join("core"), "target": target, "name": name, "kind": "pc", "local_port": port })).map(drop)
}

/// Tells the window what changed, and only when something changed.
fn watch(app: AppHandle) {
    let mut last = Value::Null;
    // Small files begin and end between two looks, so it counts only whether a transfer is in the history already.
    let mut noted = std::collections::HashSet::new();
    let (mut looked, mut lost) = (Instant::now(), 0);
    let mut tried: Option<Instant> = None;
    let heard = near::Heard::default();
    let mut ear = None;
    let mut said = (String::new(), None);
    let mut called: Option<Instant> = None;
    loop {
        let mut state = api::ask(json!({ "do": "state" })).unwrap_or_else(|e| json!({ "failure": e }));
        let direct = app.state::<Direct>();
        if looked.elapsed() > Duration::from_secs(1) {
            looked = Instant::now();
            let speed = direct.joined.lock().unwrap().as_ref().map(|j| j.speed());
            match speed {
                Some(Some(s)) => {
                    lost = 0;
                    direct.view.lock().unwrap()["megabits"] = json!(s.receive.min(s.send));
                }
                // The phone stopped it, or was carried away.
                Some(None) if lost < 1 => lost += 1,
                Some(None) => direct.leave(json!({ "is": "failed", "why": "The direct link ended. This PC goes back to its own Wi-Fi." })),
                None => lost = 0,
            }
        }
        let (id, name) = (state["id"].as_str().unwrap_or_default().to_string(), state["name"].as_str().unwrap_or_default().to_string());
        // Said again with every new name, and when Bluetooth was off at first.
        if !id.is_empty() && (said.0 != name || said.1.is_none()) && called.is_none_or(|t| t.elapsed() > Duration::from_secs(5)) {
            called = Some(Instant::now());
            said = (name.clone(), near::call(&id, &name));
        }
        state["near"] = heard.list(&id, Instant::now());
        state["direct"] = direct.view.lock().unwrap().clone();
        let transfers = |s: &Value| s["transfers"].as_array().cloned().unwrap_or_default();
        let before = transfers(&last);
        let now = transfers(&state);
        let at = |t: &Value| t["state"]["is"].as_str().unwrap_or_default().to_string();
        let done: Vec<Value> = now.iter().filter(|t| at(t) == "done" && noted.insert(t["key"].to_string())).map(entry).collect();
        if !done.is_empty() {
            app.state::<Notes>().remember(done);
            let _ = app.emit("history", ());
        }
        if now.iter().any(|t| at(t) == "asking" && !before.iter().any(|b| b["key"] == t["key"] && at(b) == "asking")) {
            // Someone waits for an answer: blink in the task bar.
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.request_user_attention(Some(tauri::UserAttentionType::Informational));
            }
        }
        let busy = now.iter().any(|t| !matches!(&at(t)[..], "done" | "stopped"));
        // For the radar. Not while files are moving: Bluetooth and Wi-Fi share one antenna.
        let seen = app.get_webview_window("main").is_some_and(|w| w.is_visible().unwrap_or(false) && !w.is_minimized().unwrap_or(false));
        if !seen || busy {
            ear = None;
        } else if ear.is_none() && tried.is_none_or(|t: Instant| t.elapsed() > Duration::from_secs(5)) {
            // Bluetooth may be switched on later.
            tried = Some(Instant::now());
            ear = near::listen(&heard);
        }
        if state != last {
            let _ = app.emit("state", &state);
            last = state;
        }
        std::thread::sleep(Duration::from_millis(if busy { 120 } else { 400 }));
    }
}

fn entry(t: &Value) -> Value {
    let seconds = t["seconds"].as_f64().unwrap_or(0.0);
    let speed = if seconds > 0.3 { (t["done"].as_f64().unwrap_or(0.0) / seconds) as u64 } else { 0 };
    let time = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64);
    json!({ "sending": t["sending"], "name": t["name"], "files": t["files"], "total": t["total"], "speed": speed, "time": time, "failed": t["failed"].as_array().map_or(0, Vec::len) })
}

fn main() {
    update::tidy();
    let home = home();
    let _ = fs::create_dir_all(&home);
    report::watch(&home);
    let testing = std::env::var_os("DADDYFILES_HOME").is_some();
    let mut app = tauri::Builder::default();
    if !testing {
        // A second start only brings the first window forward.
        app = app.plugin(tauri_plugin_single_instance::init(|app, _, _| show(app)));
    }
    let done = app
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .invoke_handler(tauri::generate_handler![ask, settings, set, history, clear_history, open_target, allow, open_file, show_file, direct_join, direct_leave, report_text, update::update_look, update::update_take])
        .register_asynchronous_uri_scheme_protocol("thumb", thumbnail)
        .setup(move |app| {
            let notes = Notes::open(home.clone());
            let failure = start_core(&notes).err();
            app.manage(notes);
            app.manage(Direct { view: Mutex::new(json!({ "is": "off" })), joined: Mutex::default(), busy: AtomicBool::new(false), stop: AtomicBool::new(false) });
            WebviewWindowBuilder::new(app, "main", WebviewUrl::default())
                .title("DaddyFiles")
                .inner_size(1180.0, 800.0)
                .min_inner_size(780.0, 560.0)
                .decorations(false)
                // Shown by the web part once it is drawn, so there is no white flash.
                .visible(false)
                .data_directory(home.join("web"))
                .center()
                .build()?;
            let app = app.handle().clone();
            std::thread::spawn(move || match failure {
                Some(why) => loop {
                    let _ = app.emit("state", json!({ "failure": why }));
                    std::thread::sleep(Duration::from_secs(1));
                },
                None => watch(app),
            });
            Ok(())
        })
        .build(tauri::generate_context!());
    match done {
        Ok(app) => app.run(|app, event| {
            // Whoever closes the app wants their own Wi-Fi back.
            if let tauri::RunEvent::Exit = event {
                app.state::<Direct>().joined.lock().unwrap().take();
            }
        }),
        Err(e) => eprintln!("{e}"),
    }
}
