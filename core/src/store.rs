//! Where received data goes, and how a transfer finds its way back after anything went wrong.
//!
//! Everything unfinished is in `.daddyfiles/<transfer>/` inside the target folder: the list of files, one part file
//! for each, and a journal of the chunks that were checked and written. Only complete files leave it.

use crate::files::{read_at, safe_path, time_of, write_at};
use crate::identity::{DeviceId, save_json};
use crate::wire::{CHUNK, FileMeta, Have, MAX_FILES, TransferId};
use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::fs::{self, File, OpenOptions};
use std::io::{ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

pub const HIDDEN: &str = ".daddyfiles";
/// The largest file that is believed. It keeps the arithmetic with sizes from the other side safe.
const MAX_SIZE: u64 = 1 << 50;

#[derive(Serialize, Deserialize, Debug, PartialEq)]
enum Entry {
    Chunk { file: u32, chunk: u32, hash: [u8; 32] },
    /// Written before the file gets its real name, so that a crash in between can be finished.
    Naming { file: u32, name: PathBuf },
}

struct Slot {
    got: Vec<bool>,
    left: u32,
    open: Option<Arc<File>>,
    end: End,
}

#[derive(PartialEq, Clone, Debug)]
enum End {
    Open,
    Finished,
    Failed(String),
}

#[derive(Debug, PartialEq)]
pub enum Wrote {
    /// It was here already.
    Known,
    Chunk,
    /// With this chunk the file is complete and has its real name.
    File,
}

pub struct Store {
    target: PathBuf,
    work: PathBuf,
    receipt: PathBuf,
    pub files: Vec<FileMeta>,
    names: Vec<PathBuf>,
    slots: Vec<Mutex<Slot>>,
    journal: Mutex<File>,
    done: AtomicU64,
    /// Files that are neither finished nor given up.
    open: AtomicU64,
    /// Whether this storage can give one file two names.
    links: AtomicBool,
    naming: Mutex<()>,
    /// Files that got another name than planned, because theirs was taken.
    renamed: Mutex<Vec<(u32, PathBuf)>>,
}

fn key(peer: &DeviceId, id: &TransferId) -> String {
    let mut h = blake3::Hasher::new();
    h.update(&peer.0).update(id);
    h.finalize().to_hex()[..32].to_string()
}

fn print(files: &[FileMeta]) -> String {
    let mut h = blake3::Hasher::new();
    for f in files {
        h.update(&(f.path.len() as u64).to_le_bytes()).update(f.path.as_bytes()).update(&f.size.to_le_bytes()).update(&f.changed.to_le_bytes()).update(&[f.folder as u8]);
    }
    h.finalize().to_hex().to_string()
}

/// Refuses lists that no honest sender makes.
pub fn check_list(files: &[FileMeta]) -> Result<u64> {
    if files.is_empty() || files.len() > MAX_FILES {
        return Err(Error::Protocol("wrong number of files".into()));
    }
    let mut total = 0u64;
    for f in files {
        safe_path(&f.path)?;
        if f.size > MAX_SIZE || (f.folder && f.size != 0) {
            return Err(Error::Protocol("impossible size".into()));
        }
        total += f.size;
        if total > MAX_SIZE {
            return Err(Error::Protocol("impossible size".into()));
        }
    }
    Ok(total)
}

#[derive(Serialize, Deserialize)]
struct Receipt {
    print: String,
    failed: Vec<(u32, String)>,
}

/// Is this transfer already complete? Then the sender only missed our last message.
pub fn receipt(target: &Path, peer: &DeviceId, id: &TransferId, files: &[FileMeta]) -> Option<Vec<(u32, String)>> {
    let r: Receipt = serde_json::from_slice(&fs::read(target.join(HIDDEN).join("receipts").join(key(peer, id))).ok()?).ok()?;
    (r.print == print(files)).then_some(r.failed)
}

/// Has the user said yes to exactly these names before, with no more data than now?
pub fn accepted_before(target: &Path, peer: &DeviceId, id: &TransferId, files: &[FileMeta]) -> bool {
    let Some(old) = manifest(&target.join(HIDDEN).join(key(peer, id))) else { return false };
    let total = |l: &[FileMeta]| l.iter().map(|f| f.size).sum::<u64>();
    old.len() == files.len() && old.iter().zip(files).all(|(a, b)| a.path == b.path && a.folder == b.folder) && total(files) <= total(&old).saturating_add(64 * CHUNK)
}

fn manifest(work: &Path) -> Option<Vec<FileMeta>> {
    serde_json::from_slice(&fs::read(work.join("files.json")).ok()?).ok()
}

/// Removes what was left by transfers that nobody continued.
pub fn clean(target: &Path, older_than: Duration) {
    let old = |p: &Path| fs::metadata(p).and_then(|m| m.modified()).ok().and_then(|t| SystemTime::now().duration_since(t).ok()).is_some_and(|age| age > older_than);
    let hidden = target.join(HIDDEN);
    for entry in fs::read_dir(&hidden).into_iter().flatten().flatten() {
        // The journal changes with every chunk; the folder itself does not.
        if entry.file_name() != "receipts" && old(&entry.path().join("journal")) {
            let _ = fs::remove_dir_all(entry.path());
        }
    }
    for entry in fs::read_dir(hidden.join("receipts")).into_iter().flatten().flatten() {
        if old(&entry.path()) {
            let _ = fs::remove_file(entry.path());
        }
    }
}

impl Store {
    /// Starts a transfer, or continues it with everything that is still good.
    pub fn open(target: &Path, peer: &DeviceId, id: &TransferId, files: Vec<FileMeta>) -> Result<Store> {
        check_list(&files)?;
        let names = files.iter().map(|f| safe_path(&f.path)).collect::<Result<Vec<_>>>()?;
        let work = target.join(HIDDEN).join(key(peer, id));
        let old = manifest(&work).filter(|o| o.len() == files.len() && o.iter().zip(&files).all(|(a, b)| a.path == b.path && a.folder == b.folder));
        if old.is_none() && work.exists() {
            fs::remove_dir_all(&work)?;
        }
        fs::create_dir_all(&work)?;
        // Hides the folder from the gallery on Android.
        let _ = File::create_new(target.join(HIDDEN).join(".nomedia"));
        let entries = if old.is_some() { read_journal(&work.join("journal")) } else { Vec::new() };
        let slots = files.iter().map(|f| Mutex::new(Slot { got: vec![false; f.chunks() as usize], left: f.chunks(), open: None, end: End::Open })).collect();
        // A new journal, holding only what is found to be true below.
        File::create(work.join("journal.new"))?;
        let journal = OpenOptions::new().append(true).open(work.join("journal.new"))?;
        let receipt = target.join(HIDDEN).join("receipts").join(key(peer, id));
        let store = Store { target: target.into(), work, receipt, files, names, slots, journal: Mutex::new(journal), done: AtomicU64::new(0), open: AtomicU64::new(0), links: AtomicBool::new(true), naming: Mutex::new(()), renamed: Mutex::default() };
        if let Some(old) = old {
            store.recover(&old, entries)?;
        }
        save_json(&store.work.join("files.json"), &store.files)?;
        store.journal.lock().unwrap().sync_data()?;
        fs::rename(store.work.join("journal.new"), store.work.join("journal"))?;
        // Folders and empty files need no data.
        for (i, f) in store.files.iter().enumerate() {
            if f.folder {
                let made = fs::create_dir_all(store.target.join(&store.names[i]));
                store.slots[i].lock().unwrap().end = made.map_or_else(|e| End::Failed(e.to_string()), |_| End::Finished);
            } else if f.size == 0 && store.slots[i].lock().unwrap().end == End::Open {
                File::create(store.part(i as u32))?;
                store.finish(i as u32, &mut store.slots[i].lock().unwrap())?;
            }
        }
        store.open.store(store.slots.iter().filter(|s| s.lock().unwrap().end == End::Open).count() as u64, Relaxed);
        Ok(store)
    }

    fn part(&self, file: u32) -> PathBuf {
        self.work.join(format!("{file}.part"))
    }

    fn recover(&self, old: &[FileMeta], entries: Vec<Entry>) -> Result<()> {
        let same: Vec<bool> = old.iter().zip(&self.files).map(|(a, b)| a == b).collect();
        for (i, same) in same.iter().enumerate() {
            if !same {
                let _ = fs::remove_file(self.part(i as u32));
            }
        }
        let mut claims = Vec::new();
        let mut naming = Vec::new();
        for entry in entries {
            match entry {
                Entry::Chunk { file, chunk, hash } if same.get(file as usize) == Some(&true) && chunk < self.files[file as usize].chunks() => claims.push((file, chunk, hash)),
                Entry::Naming { file, name } if same.get(file as usize) == Some(&true) => naming.push((file, name)),
                _ => {}
            }
        }
        for (file, name) in naming {
            let (size, there) = (self.files[file as usize].size, self.target.join(&name));
            if size > 0 && same_data(&self.part(file), &there) {
                // Stopped between giving the second name and taking the first one away.
                let _ = fs::remove_file(self.part(file));
            }
            if !self.part(file).exists() && fs::metadata(&there).is_ok_and(|m| m.is_file() && m.len() == size) {
                let mut slot = self.slots[file as usize].lock().unwrap();
                if slot.end == End::Finished {
                    continue;
                }
                (slot.end, slot.left) = (End::Finished, 0);
                self.done.fetch_add(size, Relaxed);
                self.named(file, &name);
                self.write_down(&Entry::Naming { file, name })?;
            } else if size > 0 && self.part(file).exists() && fs::metadata(&there).is_ok_and(|m| m.is_file() && m.len() == 0) {
                // Our own empty place holder, from a crash just before the last step.
                let _ = fs::remove_file(&there);
            }
        }
        claims.retain(|c| self.slots[c.0 as usize].lock().unwrap().end == End::Open);
        claims.sort_unstable();
        claims.dedup_by_key(|c| (c.0, c.1));
        // The journal is only a claim: the power may have gone before the data was on the disk. So it is read again.
        let threads = std::thread::available_parallelism().map_or(2, |n| n.get().min(4));
        std::thread::scope(|s| {
            let work: Vec<_> = claims.chunks(claims.len().div_ceil(threads).max(1)).map(|part| s.spawn(|| self.check_claims(part))).collect();
            work.into_iter().try_for_each(|w| w.join().unwrap())
        })?;
        for i in 0..self.files.len() {
            let mut slot = self.slots[i].lock().unwrap();
            if slot.end == End::Open && slot.left == 0 && self.files[i].chunks() > 0 {
                self.finish(i as u32, &mut slot)?;
            }
        }
        Ok(())
    }

    fn check_claims(&self, claims: &[(u32, u32, [u8; 32])]) -> Result<()> {
        let mut buf = vec![0; CHUNK as usize];
        let mut open: Option<(u32, File)> = None;
        for &(file, chunk, hash) in claims {
            if open.as_ref().is_none_or(|o| o.0 != file) {
                open = OpenOptions::new().read(true).write(true).open(self.part(file)).ok().map(|f| (file, f));
            }
            let Some((_, f)) = &open else { continue };
            let meta = &self.files[file as usize];
            let buf = &mut buf[..meta.chunk_len(chunk)];
            if read_at(f, buf, chunk as u64 * CHUNK).is_ok() && *blake3::hash(buf).as_bytes() == hash {
                self.mark(file, chunk);
                self.write_down(&Entry::Chunk { file, chunk, hash })?;
            }
        }
        Ok(())
    }

    fn mark(&self, file: u32, chunk: u32) -> bool {
        let mut slot = self.slots[file as usize].lock().unwrap();
        if slot.got[chunk as usize] {
            return false;
        }
        slot.got[chunk as usize] = true;
        slot.left -= 1;
        self.done.fetch_add(self.files[file as usize].chunk_len(chunk) as u64, Relaxed);
        true
    }

    fn write_down(&self, entry: &Entry) -> Result<()> {
        let body = postcard::to_stdvec(entry).map_err(|e| Error::Protocol(e.to_string()))?;
        let mut line = Vec::with_capacity(body.len() + 8);
        line.extend_from_slice(&(body.len() as u32).to_le_bytes());
        line.extend_from_slice(&blake3::hash(&body).as_bytes()[..4]);
        line.extend_from_slice(&body);
        // One write each, straight to the system: closing the app cannot lose it.
        Ok(self.journal.lock().unwrap().write_all(&line)?)
    }

    pub fn bytes_done(&self) -> u64 {
        self.done.load(Relaxed)
    }

    pub fn total(&self) -> u64 {
        self.files.iter().map(|f| f.size).sum()
    }

    /// What is here, for the sender: chunks of unfinished files, and files that need nothing more.
    pub fn have(&self) -> (Vec<Have>, Vec<u32>) {
        let (mut have, mut finished) = (Vec::new(), Vec::new());
        for (i, slot) in self.slots.iter().enumerate() {
            let slot = slot.lock().unwrap();
            if slot.end != End::Open {
                finished.push(i as u32);
                continue;
            }
            let mut runs: Vec<(u32, u32)> = Vec::new();
            for (c, _) in slot.got.iter().enumerate().filter(|(_, g)| **g) {
                match runs.last_mut() {
                    Some((from, n)) if *from + *n == c as u32 => *n += 1,
                    _ => runs.push((c as u32, 1)),
                }
            }
            if !runs.is_empty() {
                have.push(Have { file: i as u32, runs });
            }
        }
        (have, finished)
    }

    /// The caller has compared `hash` with the data.
    pub fn write(&self, file: u32, chunk: u32, data: &[u8], hash: [u8; 32]) -> Result<Wrote> {
        let wrong = || Error::Protocol("a chunk that does not exist".into());
        let meta = self.files.get(file as usize).ok_or_else(wrong)?;
        if chunk >= meta.chunks() || data.len() != meta.chunk_len(chunk) {
            return Err(wrong());
        }
        let handle = {
            let mut slot = self.slots[file as usize].lock().unwrap();
            if slot.end != End::Open || slot.got[chunk as usize] {
                return Ok(Wrote::Known);
            }
            if slot.open.is_none() {
                let f = OpenOptions::new().read(true).write(true).create(true).truncate(false).open(self.part(file))?;
                f.set_len(meta.size)?;
                slot.open = Some(Arc::new(f));
            }
            slot.open.clone().unwrap()
        };
        write_at(&handle, data, chunk as u64 * CHUNK)?;
        drop(handle);
        self.write_down(&Entry::Chunk { file, chunk, hash })?;
        if !self.mark(file, chunk) {
            return Ok(Wrote::Known);
        }
        let mut slot = self.slots[file as usize].lock().unwrap();
        if slot.left == 0 && slot.end == End::Open {
            self.finish(file, &mut slot)?;
            self.open.fetch_sub(1, Relaxed);
            return Ok(Wrote::File);
        }
        Ok(Wrote::Chunk)
    }

    /// Everything of this file is here: onto the disk with it, then its real name.
    fn finish(&self, file: u32, slot: &mut Slot) -> Result<()> {
        let meta = &self.files[file as usize];
        let part = self.part(file);
        let handle = match slot.open.take() {
            Some(h) => h,
            None => Arc::new(OpenOptions::new().read(true).write(true).open(&part)?),
        };
        if let Some(t) = time_of(meta.changed) {
            let _ = handle.set_modified(t);
        }
        // Flushing thousands of small files one by one would take longer than sending them.
        if meta.chunks() > 1 {
            handle.sync_all()?;
        }
        drop(handle);
        match self.give_name(file, &part) {
            Ok(name) => {
                self.named(file, &name);
                slot.end = End::Finished;
            }
            Err(Error::Io(e)) if !out_of_space(&e) => slot.end = End::Failed(format!("cannot be saved: {e}")),
            Err(e) => return Err(e),
        }
        Ok(())
    }

    fn named(&self, file: u32, name: &Path) {
        if name != self.names[file as usize] {
            self.renamed.lock().unwrap().push((file, name.into()));
        }
    }

    /// Files that are not called here what the sender calls them: the number, and the name inside the target folder.
    pub fn other_names(&self) -> Vec<(u32, String)> {
        let renamed: std::collections::HashMap<u32, PathBuf> = self.renamed.lock().unwrap().iter().cloned().collect();
        let name = |i: usize| renamed.get(&(i as u32)).unwrap_or(&self.names[i]);
        (0..self.files.len()).filter(|&i| name(i) != Path::new(&self.files[i].path)).map(|i| (i as u32, name(i).to_string_lossy().replace('\\', "/"))).collect()
    }

    /// Gives back the name that it got.
    fn give_name(&self, file: u32, part: &Path) -> Result<PathBuf> {
        let wanted = &self.names[file as usize];
        if let Some(folder) = self.target.join(wanted).parent() {
            fs::create_dir_all(folder)?;
        }
        let stem = wanted.file_stem().unwrap_or_default().to_string_lossy().into_owned();
        let ending = wanted.extension().map(|e| format!(".{}", e.to_string_lossy())).unwrap_or_default();
        for n in 0..10_000 {
            let name = if n == 0 { wanted.clone() } else { wanted.with_file_name(format!("{stem} ({n}){ending}")) };
            let to = self.target.join(&name);
            // Neither way can ever overwrite something of the user's. A second name for the same data is much the
            // quicker one, but the storage of phones and memory cards does not have it.
            if self.links.load(Relaxed) {
                if fs::symlink_metadata(&to).is_ok() {
                    continue;
                }
                self.write_down(&Entry::Naming { file, name: name.clone() })?;
                match fs::hard_link(part, &to) {
                    Ok(()) => {
                        fs::remove_file(part)?;
                        return Ok(name);
                    }
                    Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
                    Err(_) => self.links.store(false, Relaxed),
                }
            }
            // One at a time: Windows gets very slow when several threads do this in one folder.
            let _one = self.naming.lock().unwrap();
            match File::create_new(&to) {
                Ok(_) => {}
                Err(e) if e.kind() == ErrorKind::AlreadyExists || to.is_dir() => continue,
                Err(e) => return Err(e.into()),
            }
            self.write_down(&Entry::Naming { file, name: name.clone() })?;
            return fs::rename(part, &to).map(|()| name).map_err(|e| {
                let _ = fs::remove_file(&to);
                e.into()
            });
        }
        Err(Error::Io(ErrorKind::AlreadyExists.into()))
    }

    /// The sender cannot send this file.
    pub fn give_up(&self, file: u32, why: String) {
        if let Some(slot) = self.slots.get(file as usize) {
            let mut slot = slot.lock().unwrap();
            if slot.end == End::Open {
                (slot.end, slot.open) = (End::Failed(why), None);
                let _ = fs::remove_file(self.part(file));
                self.open.fetch_sub(1, Relaxed);
            }
        }
    }

    pub fn complete(&self) -> bool {
        self.open.load(Relaxed) == 0
    }

    /// `None` while something is missing, else the files that failed.
    pub fn result(&self) -> Option<Vec<(u32, String)>> {
        let mut failed = Vec::new();
        for (i, slot) in self.slots.iter().enumerate() {
            match &slot.lock().unwrap().end {
                End::Open => return None,
                End::Finished => {}
                End::Failed(why) => failed.push((i as u32, why.clone())),
            }
        }
        Some(failed)
    }

    /// Leaves a receipt and removes the working folder.
    pub fn close(&self) -> Result<()> {
        let failed = self.result().ok_or_else(|| Error::Protocol("not complete".into()))?;
        save_json(&self.receipt, &Receipt { print: print(&self.files), failed })?;
        self.discard();
        Ok(())
    }

    /// Forgets the unfinished part of the transfer. Finished files stay.
    pub fn discard(&self) {
        self.slots.iter().for_each(|s| s.lock().unwrap().open = None);
        let _ = fs::remove_dir_all(&self.work);
    }
}

fn same_data(a: &Path, b: &Path) -> bool {
    let (Ok(a), Ok(b)) = (File::open(a), File::open(b)) else { return false };
    let len = |f: &File| f.metadata().map_or(0, |m| m.len());
    let size = len(&a);
    if size != len(&b) {
        return false;
    }
    let (mut x, mut y) = (vec![0; CHUNK as usize], vec![0; CHUNK as usize]);
    (0..size.div_ceil(CHUNK)).all(|c| {
        let n = (size - c * CHUNK).min(CHUNK) as usize;
        read_at(&a, &mut x[..n], c * CHUNK).is_ok() && read_at(&b, &mut y[..n], c * CHUNK).is_ok() && x[..n] == y[..n]
    })
}

pub fn out_of_space(e: &std::io::Error) -> bool {
    matches!(e.kind(), ErrorKind::StorageFull | ErrorKind::QuotaExceeded)
}

/// Stops at the first entry that is not whole: that is where the writing was cut off.
fn read_journal(path: &Path) -> Vec<Entry> {
    let all = fs::read(path).unwrap_or_default();
    let (mut rest, mut out) = (&all[..], Vec::new());
    while let Some((head, tail)) = rest.split_at_checked(8) {
        let len = u32::from_le_bytes(head[..4].try_into().unwrap()) as usize;
        let Some((body, next)) = tail.split_at_checked(len) else { break };
        if blake3::hash(body).as_bytes()[..4] != head[4..] {
            break;
        }
        let Ok(entry) = postcard::from_bytes(body) else { break };
        out.push(entry);
        rest = next;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const ME: DeviceId = DeviceId([1; 32]);
    const ID: TransferId = [2; 16];

    fn meta(path: &str, size: u64) -> FileMeta {
        FileMeta { path: path.into(), size, changed: 1_700_000_000_000_000_000, folder: false }
    }
    fn data(size: u64, seed: u8) -> Vec<u8> {
        (0..size).map(|i| (i as u8).wrapping_mul(31) ^ (i >> 11) as u8 ^ seed).collect()
    }
    fn put(s: &Store, file: u32, all: &[u8], chunks: impl IntoIterator<Item = u32>) -> Wrote {
        let mut last = Wrote::Known;
        for c in chunks {
            let d = &all[(c as u64 * CHUNK) as usize..][..s.files[file as usize].chunk_len(c)];
            last = s.write(file, c, d, *blake3::hash(d).as_bytes()).unwrap();
        }
        last
    }

    #[test]
    fn a_file_appears_only_when_complete_and_never_overwrites() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("film.mp4"), b"mine").unwrap();
        let all = data(3 * CHUNK + 5, 1);
        let s = Store::open(dir.path(), &ME, &ID, vec![meta("film.mp4", all.len() as u64), meta("empty.txt", 0)]).unwrap();
        assert_eq!(put(&s, 0, &all, [3, 0, 2]), Wrote::Chunk);
        assert!(!dir.path().join("film (1).mp4").exists() && s.result().is_none());
        assert_eq!(put(&s, 0, &all, [2]), Wrote::Known);
        assert_eq!(put(&s, 0, &all, [1]), Wrote::File);
        assert_eq!(fs::read(dir.path().join("film (1).mp4")).unwrap(), all);
        assert_eq!(fs::read(dir.path().join("film.mp4")).unwrap(), b"mine");
        assert_eq!(fs::metadata(dir.path().join("empty.txt")).unwrap().len(), 0);
        assert_eq!(s.result(), Some(vec![]));
        s.close().unwrap();
        assert!(receipt(dir.path(), &ME, &ID, &s.files).is_some());
        assert!(receipt(dir.path(), &ME, &ID, &s.files[..1]).is_none());
        assert_eq!(fs::read_dir(dir.path().join(HIDDEN)).unwrap().count(), 2);
    }

    #[test]
    fn continues_with_good_chunks_only() {
        let dir = tempfile::tempdir().unwrap();
        let all = data(6 * CHUNK, 2);
        let files = vec![meta("a", all.len() as u64), meta("b", 10)];
        let s = Store::open(dir.path(), &ME, &ID, files.clone()).unwrap();
        put(&s, 0, &all, [0, 1, 2, 4]);
        put(&s, 1, &[5; 10], [0]);
        let part = s.part(0);
        drop(s);
        // Chunk 1 never really reached the disk, and the journal was cut in the middle of its last line.
        write_at(&OpenOptions::new().write(true).open(&part).unwrap(), &[0; 100], CHUNK + 50).unwrap();
        OpenOptions::new().append(true).open(part.with_file_name("journal")).unwrap().write_all(&[40, 0, 0, 0, 1, 2]).unwrap();
        assert!(accepted_before(dir.path(), &ME, &ID, &files));
        for _ in 0..2 {
            let s = Store::open(dir.path(), &ME, &ID, files.clone()).unwrap();
            assert_eq!(s.have(), (vec![Have { file: 0, runs: vec![(0, 1), (2, 1), (4, 1)] }], vec![1]));
            assert_eq!(s.bytes_done(), 3 * CHUNK + 10);
        }
        let s = Store::open(dir.path(), &ME, &ID, files).unwrap();
        assert_eq!(put(&s, 0, &all, [1, 3, 5]), Wrote::File);
        assert_eq!(fs::read(dir.path().join("a")).unwrap(), all);
        assert!(!dir.path().join("b (1)").exists());
    }

    #[test]
    fn a_changed_source_starts_again() {
        let dir = tempfile::tempdir().unwrap();
        let (old, new) = (data(3 * CHUNK, 3), data(3 * CHUNK, 4));
        let s = Store::open(dir.path(), &ME, &ID, vec![meta("a", 3 * CHUNK)]).unwrap();
        put(&s, 0, &old, [0, 1]);
        drop(s);
        let s = Store::open(dir.path(), &ME, &ID, vec![FileMeta { changed: 5, ..meta("a", 3 * CHUNK) }]).unwrap();
        assert_eq!(s.have(), (vec![], vec![]));
        put(&s, 0, &new, 0..3);
        assert_eq!(fs::read(dir.path().join("a")).unwrap(), new);
    }

    #[test]
    fn says_what_a_file_is_called_here() {
        let dir = tempfile::tempdir().unwrap();
        fs::create_dir(dir.path().join("sub")).unwrap();
        fs::write(dir.path().join("sub/a.bin"), b"the user's own").unwrap();
        let all = vec![7; 10];
        let s = Store::open(dir.path(), &ME, &ID, vec![meta("sub/a.bin", 10), meta("b.bin", 10)]).unwrap();
        put(&s, 0, &all, [0]);
        put(&s, 1, &all, [0]);
        assert_eq!(s.other_names(), [(0, "sub/a (1).bin".to_string())]);
        assert_eq!(fs::read(dir.path().join("sub/a (1).bin")).unwrap(), all);
    }

    #[test]
    fn a_crash_while_naming_is_finished_later() {
        let dir = tempfile::tempdir().unwrap();
        let all = data(2 * CHUNK, 5);
        let files = vec![meta("sub/a.bin", 2 * CHUNK)];
        let s = Store::open(dir.path(), &ME, &ID, files.clone()).unwrap();
        put(&s, 0, &all, [0, 1]);
        // As if the last step had not happened: the part file is back, and only the empty place holder has the name.
        fs::rename(dir.path().join("sub/a.bin"), s.part(0)).unwrap();
        File::create(dir.path().join("sub/a.bin")).unwrap();
        drop(s);
        let s = Store::open(dir.path(), &ME, &ID, files).unwrap();
        assert_eq!(s.result(), Some(vec![]));
        assert_eq!(fs::read(dir.path().join("sub/a.bin")).unwrap(), all);
        assert!(!dir.path().join("sub/a (1).bin").exists());
    }

    #[test]
    fn a_crash_between_two_names_leaves_one_file() {
        let dir = tempfile::tempdir().unwrap();
        let all = data(2 * CHUNK + 9, 6);
        let files = vec![meta("a.bin", all.len() as u64)];
        let s = Store::open(dir.path(), &ME, &ID, files.clone()).unwrap();
        put(&s, 0, &all, 0..3);
        fs::hard_link(dir.path().join("a.bin"), s.part(0)).unwrap();
        drop(s);
        let s = Store::open(dir.path(), &ME, &ID, files).unwrap();
        assert_eq!((s.result(), s.bytes_done()), (Some(vec![]), all.len() as u64));
        assert_eq!(fs::read(dir.path().join("a.bin")).unwrap(), all);
        assert!(!dir.path().join("a (1).bin").exists());
    }

    #[test]
    fn a_name_written_down_twice_counts_once() {
        let dir = tempfile::tempdir().unwrap();
        let files = vec![meta("a", 10), meta("b", 10)];
        let s = Store::open(dir.path(), &ME, &ID, files.clone()).unwrap();
        put(&s, 0, &[5; 10], [0]);
        // What storage without links does: first one way, then the other.
        s.write_down(&Entry::Naming { file: 0, name: "a".into() }).unwrap();
        drop(s);
        assert_eq!(Store::open(dir.path(), &ME, &ID, files).unwrap().bytes_done(), 10);
    }

    #[test]
    fn storage_without_links_works_the_same() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("a.bin"), b"mine").unwrap();
        let all = data(CHUNK, 7);
        let s = Store::open(dir.path(), &ME, &ID, vec![meta("a.bin", CHUNK)]).unwrap();
        s.links.store(false, Relaxed);
        assert_eq!(put(&s, 0, &all, [0]), Wrote::File);
        assert_eq!(fs::read(dir.path().join("a.bin")).unwrap(), b"mine");
        assert_eq!(fs::read(dir.path().join("a (1).bin")).unwrap(), all);
    }

    #[test]
    fn nonsense_from_the_other_side_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        for bad in [vec![], vec![meta("../x", 1)], vec![meta("x", u64::MAX)], vec![meta("x", 1 << 50), meta("y", 1 << 50)]] {
            assert!(Store::open(dir.path(), &ME, &ID, bad).is_err());
        }
        let s = Store::open(dir.path(), &ME, &ID, vec![meta("x", 10)]).unwrap();
        for (f, c, n) in [(1, 0, 10), (0, 1, 10), (0, 0, 9), (0, 0, 11)] {
            assert!(s.write(f, c, &vec![0; n], [0; 32]).is_err());
        }
    }
}
