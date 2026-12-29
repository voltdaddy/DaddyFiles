//! Brings a newer version of this program from GitHub, when the user asks for it. `api::update` decides what is genuine.

use api::update::Update;
use serde_json::{Value, json};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;
use tauri::{AppHandle, Emitter};

/// Always the newest one that is not marked as a trial.
const FROM: &str = "https://github.com/voltdaddy/DaddyFiles/releases/latest/download";
/// What was found last. The window can only ask for this one, never for an address of its own.
static FOUND: Mutex<Option<Update>> = Mutex::new(None);
static BUSY: Mutex<()> = Mutex::new(());

fn from() -> String {
    // For tests, which also have their own settings. What comes from there must be signed just the same.
    std::env::var_os("DADDYFILES_HOME").and_then(|_| std::env::var("DADDYFILES_UPDATES").ok()).unwrap_or_else(|| FROM.into())
}

fn agent(seconds: u64) -> ureq::Agent {
    ureq::Agent::config_builder().https_only(from().starts_with("https:")).timeout_connect(Some(Duration::from_secs(15))).timeout_global(Some(Duration::from_secs(seconds))).build().into()
}

fn no_way(e: ureq::Error) -> String {
    match e {
        ureq::Error::StatusCode(404) => "There is no release on GitHub yet.".into(),
        ureq::Error::StatusCode(code) => format!("GitHub answered with {code}. Try again later."),
        _ => "GitHub cannot be reached. Is this PC on the internet?".into(),
    }
}

fn text(name: &str) -> Result<String, String> {
    agent(30).get(format!("{}/{name}", from())).call().map_err(no_way)?.body_mut().with_config().limit(64 * 1024).read_to_string().map_err(no_way)
}

#[tauri::command(async)]
pub fn update_look() -> Result<Value, String> {
    let answer = api::ask(json!({ "do": "update", "text": text("update.json")?, "signature": text("update.sig")?, "have": env!("CARGO_PKG_VERSION") }))?;
    *FOUND.lock().unwrap() = serde_json::from_value(answer["update"].clone()).unwrap_or_default();
    Ok(answer)
}

#[tauri::command(async)]
pub fn update_take(app: AppHandle) -> Result<(), String> {
    let _one = BUSY.try_lock().map_err(|_| "It is on its way already.")?;
    let u = FOUND.lock().unwrap().clone().ok_or("Look for updates first.")?;
    let running = |s: &Value| s["transfers"].as_array().is_some_and(|t| t.iter().any(|t| !matches!(t["state"]["is"].as_str(), Some("done" | "stopped"))));
    if api::ask(json!({ "do": "state" })).is_ok_and(|s| running(&s)) {
        return Err("Files are on their way. Update when they are over.".into());
    }
    let me = std::env::current_exe().map_err(|e| e.to_string())?;
    let new = me.with_extension("new");
    let got = fetch(&u.windows, &new, |part| drop(app.emit("update", part)));
    if let Err(why) = got.and_then(|_| swap(&me, &new)) {
        let _ = fs::remove_file(&new);
        return Err(why);
    }
    // It waits for this one to end.
    std::process::Command::new(&me).arg("--updated").spawn().map_err(|e| format!("The new version is there, but does not start: {e}"))?;
    app.exit(0);
    Ok(())
}

/// Onto the disk, and only if it is exactly what the signed list says.
fn fetch(file: &api::update::File, to: &Path, told: impl Fn(f64)) -> Result<(), String> {
    let mut answer = agent(1800).get(format!("{}/{}", from(), file.name)).call().map_err(no_way)?;
    let mut body = answer.body_mut().as_reader();
    let disk = |e: std::io::Error| format!("The update cannot be saved beside the program: {e}. Move DaddyFiles.exe into a folder of your own, then try again.");
    let mut out = File::create(to).map_err(disk)?;
    let mut hash = ring::digest::Context::new(&ring::digest::SHA256);
    let (mut buf, mut done, mut said) = (vec![0; 256 * 1024], 0u64, 0u64);
    loop {
        let n = body.read(&mut buf).map_err(|_| "The connection broke. Try again.")?;
        if n == 0 {
            break;
        }
        done += n as u64;
        if done > file.size {
            return Err("The file is not the right one, so it is not installed.".into());
        }
        hash.update(&buf[..n]);
        out.write_all(&buf[..n]).map_err(disk)?;
        if done * 100 / file.size > said {
            said = done * 100 / file.size;
            told(done as f64 / file.size as f64);
        }
    }
    out.sync_all().map_err(disk)?;
    let hash: String = hash.finish().as_ref().iter().map(|b| format!("{b:02x}")).collect();
    if done == file.size && hash.eq_ignore_ascii_case(&file.sha256) { Ok(()) } else { Err("The file did not arrive whole, so it is not installed. Try again.".into()) }
}

/// Windows lets a running program be renamed, but not overwritten.
fn swap(me: &Path, new: &Path) -> Result<(), String> {
    let old = me.with_extension("old");
    let _ = fs::remove_file(&old);
    fs::rename(me, &old).map_err(|e| format!("The program cannot be replaced: {e}"))?;
    fs::rename(new, me).map_err(|e| {
        let _ = fs::rename(&old, me);
        format!("The program cannot be replaced: {e}")
    })
}

/// Before anything else at the start. After an update this waits until the old program has ended.
pub fn tidy() {
    let Ok(old) = std::env::current_exe().map(|me: PathBuf| me.with_extension("old")) else { return };
    let updated = std::env::args().any(|a| a == "--updated");
    for _ in 0..if updated { 150 } else { 1 } {
        if !old.exists() || fs::remove_file(&old).is_ok() {
            return;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_new_one_takes_the_place_of_the_old() {
        let dir = std::env::temp_dir().join(format!("daddyfiles-swap-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let (me, new) = (dir.join("DaddyFiles.exe"), dir.join("DaddyFiles.new"));
        fs::write(&me, "old").unwrap();
        assert!(swap(&me, &new).is_err(), "nothing to put there");
        assert_eq!(fs::read_to_string(&me).unwrap(), "old", "the old one is back in its place");
        fs::write(&new, "new").unwrap();
        swap(&me, &new).unwrap();
        assert_eq!((fs::read_to_string(&me).unwrap(), fs::read_to_string(dir.join("DaddyFiles.old")).unwrap()), ("new".into(), "old".into()));
        fs::remove_dir_all(dir).unwrap();
    }
}
