//! Reading what is sent, and making names from the other side harmless.

use crate::wire::FileMeta;
use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::fs::{self, File, Metadata};
use std::io;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Something the user chose. A folder brings everything in it.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Pick {
    pub path: PathBuf,
    /// The name to arrive under, when it differs from the one on this disk (an app is always `base.apk`). With `/` it arrives in a folder.
    #[serde(default)]
    pub name: Option<String>,
}

impl<P: Into<PathBuf>> From<P> for Pick {
    fn from(path: P) -> Self {
        Pick { path: path.into(), name: None }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Source {
    pub from: PathBuf,
    pub path: String,
    pub size: u64,
    pub changed: i64,
    pub folder: bool,
}

impl Source {
    pub fn meta(&self) -> FileMeta {
        FileMeta { path: self.path.clone(), size: self.size, changed: self.changed, folder: self.folder }
    }

    /// Takes size and time from the disk again. A file that has gone keeps what it had and fails when it is read.
    pub fn refresh(&mut self) {
        if let Ok(m) = fs::metadata(&self.from) {
            (self.size, self.changed) = (if self.folder { 0 } else { m.len() }, changed(&m));
        }
    }

    /// Opens the file, if it is still the one that was offered.
    pub fn open(&self) -> std::result::Result<File, String> {
        let file = File::open(&self.from).map_err(|e| format!("cannot be opened: {e}"))?;
        self.same(&file)?;
        Ok(file)
    }

    pub fn same(&self, file: &File) -> std::result::Result<(), String> {
        let m = file.metadata().map_err(|e| format!("cannot be read: {e}"))?;
        if m.len() == self.size && changed(&m) == self.changed { Ok(()) } else { Err("was changed while it was being sent".into()) }
    }
}

fn changed(m: &Metadata) -> i64 {
    m.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_nanos().min(i64::MAX as u128) as i64)
}

pub fn time_of(changed: i64) -> Option<SystemTime> {
    (changed > 0).then(|| UNIX_EPOCH + Duration::from_nanos(changed as u64))
}

/// Everything under the picks, and in words what had to be left out.
pub fn collect(picks: &[Pick]) -> (Vec<Source>, Vec<String>) {
    let (mut found, mut left_out) = (Vec::new(), Vec::new());
    for pick in picks {
        let name = pick.name.clone().or_else(|| pick.path.file_name().map(|n| n.to_string_lossy().into_owned())).unwrap_or_else(|| "Files".into());
        // What the user pointed at is followed, also when it is a link. Links inside folders are not: they can go in circles.
        match fs::metadata(&pick.path) {
            Ok(m) => add(&pick.path, name, &m, &mut found, &mut left_out),
            Err(e) => left_out.push(format!("{name}: {e}")),
        }
    }
    (found, left_out)
}

fn add(from: &Path, path: String, m: &Metadata, found: &mut Vec<Source>, left_out: &mut Vec<String>) {
    if m.is_file() {
        found.push(Source { from: from.into(), path, size: m.len(), changed: changed(m), folder: false });
    } else if m.is_dir() {
        found.push(Source { from: from.into(), path: path.clone(), size: 0, changed: changed(m), folder: true });
        let mut inside: Vec<_> = match fs::read_dir(from) {
            Ok(list) => list.filter_map(|e| e.map_err(|e| left_out.push(format!("{path}: {e}"))).ok()).collect(),
            Err(e) => return left_out.push(format!("{path}: {e}")),
        };
        inside.sort_by_key(|e| e.file_name());
        for entry in inside {
            let name = entry.file_name().to_string_lossy().replace('/', "_");
            match entry.metadata() {
                Ok(m) => add(&entry.path(), format!("{path}/{name}"), &m, found, left_out),
                Err(e) => left_out.push(format!("{path}/{name}: {e}")),
            }
        }
    } else {
        left_out.push(format!("{path}: links and special files are not sent"));
    }
}

/// Turns a path from the other side into one that stays inside our folder and is allowed on Windows and Android.
pub fn safe_path(path: &str) -> Result<PathBuf> {
    let parts: Vec<String> = path.split(['/', '\\']).filter(|p| !p.is_empty() && *p != ".").map(safe_name).collect();
    if parts.is_empty() || parts.len() > 100 || path.split(['/', '\\']).any(|p| p == "..") {
        return Err(Error::Protocol(format!("not a usable path: {path:?}")));
    }
    Ok(parts.iter().collect())
}

fn safe_name(name: &str) -> String {
    let mut s: String = name.chars().map(|c| if c.is_control() || r#"<>:"|?*"#.contains(c) { '_' } else { c }).collect();
    s.truncate(s.trim_end_matches(['.', ' ']).len());
    let stem = s.split('.').next().unwrap_or("").trim_end().to_ascii_uppercase();
    let numbered = |p: &str| stem.strip_prefix(p).is_some_and(|n| n.len() == 1 && n.as_bytes()[0].is_ascii_digit());
    if s.is_empty() || matches!(&stem[..], "CON" | "PRN" | "AUX" | "NUL") || numbered("COM") || numbered("LPT") {
        s.insert(0, '_');
    }
    // Android allows 255 bytes and Windows 255 characters. Some room stays for " (12)".
    if s.len() > 240 {
        let ending = s.rfind('.').filter(|i| s.len() - i <= 20).map(|i| s[i..].to_string()).unwrap_or_default();
        let mut cut = 240 - ending.len();
        while !s.is_char_boundary(cut) {
            cut -= 1;
        }
        s.truncate(cut);
        s += &ending;
    }
    // Our own hidden folder is not reachable from outside.
    if s.eq_ignore_ascii_case(crate::store::HIDDEN) { format!("_{s}") } else { s }
}

#[cfg(unix)]
pub fn read_at(f: &File, mut buf: &mut [u8], mut at: u64) -> io::Result<()> {
    use std::os::unix::fs::FileExt;
    while !buf.is_empty() {
        match f.read_at(buf, at) {
            Ok(0) => return Err(io::ErrorKind::UnexpectedEof.into()),
            Ok(n) => (buf, at) = (&mut buf[n..], at + n as u64),
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

#[cfg(windows)]
pub fn read_at(f: &File, mut buf: &mut [u8], mut at: u64) -> io::Result<()> {
    use std::os::windows::fs::FileExt;
    while !buf.is_empty() {
        match f.seek_read(buf, at)? {
            0 => return Err(io::ErrorKind::UnexpectedEof.into()),
            n => (buf, at) = (&mut buf[n..], at + n as u64),
        }
    }
    Ok(())
}

#[cfg(unix)]
pub fn write_at(f: &File, buf: &[u8], at: u64) -> io::Result<()> {
    std::os::unix::fs::FileExt::write_all_at(f, buf, at)
}

#[cfg(windows)]
pub fn write_at(f: &File, mut buf: &[u8], mut at: u64) -> io::Result<()> {
    use std::os::windows::fs::FileExt;
    while !buf.is_empty() {
        match f.seek_write(buf, at)? {
            0 => return Err(io::ErrorKind::WriteZero.into()),
            n => (buf, at) = (&buf[n..], at + n as u64),
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dangerous_paths_are_refused_or_cleaned() {
        for bad in ["", "/", "..", "a/../../b", "..\\x", "a\\..\\b", "./."] {
            assert!(safe_path(bad).is_err(), "{bad:?}");
        }
        for (given, wanted) in [
            ("/etc/passwd", "etc/passwd"),
            ("C:\\Windows\\x.dll", "C_/Windows/x.dll"),
            ("a//b/./c", "a/b/c"),
            ("CON", "_CON"),
            ("com1.txt", "_com1.txt"),
            ("why?.txt", "why_.txt"),
            ("dots...", "dots"),
            (".daddyfiles/x", "_.daddyfiles/x"),
            ("ছবি ১.jpg", "ছবি ১.jpg"),
            (".nomedia", ".nomedia"),
        ] {
            assert_eq!(safe_path(given).unwrap(), wanted.split('/').collect::<PathBuf>(), "{given:?}");
        }
    }

    #[test]
    fn long_names_keep_their_ending() {
        let p = safe_path(&format!("{}.mp4", "ছ".repeat(200))).unwrap();
        let s = p.to_str().unwrap();
        assert!(s.len() <= 240 && s.ends_with(".mp4"));
    }

    #[test]
    fn folders_bring_everything_even_empty_folders() {
        let dir = tempfile::tempdir().unwrap();
        fs::create_dir_all(dir.path().join("trip/empty")).unwrap();
        fs::write(dir.path().join("trip/a.txt"), b"hello").unwrap();
        let (found, left_out) = collect(&[dir.path().join("trip").into(), dir.path().join("missing").into()]);
        let names: Vec<_> = found.iter().map(|s| (&s.path[..], s.folder, s.size)).collect();
        assert_eq!(names, [("trip", true, 0), ("trip/a.txt", false, 5), ("trip/empty", true, 0)]);
        assert_eq!(left_out.len(), 1);
    }
}
