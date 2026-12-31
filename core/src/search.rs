//! Finds files by their names in everything under one folder, while somebody types.
//!
//! The names are read once, by several threads, and kept in memory. After that a search touches the disk only for the
//! size and the date of what it shows.

use serde::Serialize;
use std::cmp::Reverse;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Condvar, Mutex};
use std::time::UNIX_EPOCH;

/// So many are read from the disk at most. Among more than that the shorter names come first.
const LOOKED_AT: usize = 2000;

struct Entry {
    folder: u32,
    name: (u32, u32),
    low: (u32, u32),
    is_folder: bool,
}

/// The names of everything in a folder. Hidden things are left out, as in the lists.
pub struct Index {
    folders: Vec<PathBuf>,
    /// Where each folder lies below the first one, in small letters.
    below: Vec<String>,
    names: String,
    low: String,
    entries: Vec<Entry>,
}

#[derive(Debug, Serialize, PartialEq)]
pub struct Hit {
    pub path: PathBuf,
    pub name: String,
    pub folder: bool,
    pub size: u64,
    /// In milliseconds since 1970.
    pub modified: u64,
    /// How many things are in it, if it is a folder.
    pub inside: usize,
}

fn hidden(name: &str) -> bool {
    name.starts_with('.')
}

impl Index {
    pub fn read(root: &Path) -> Index {
        struct Work {
            waiting: Vec<PathBuf>,
            busy: usize,
        }
        type Found = Vec<(PathBuf, Vec<(String, bool)>)>;
        let (work, news) = (Mutex::new(Work { waiting: vec![root.into()], busy: 0 }), Condvar::new());
        let walk = || {
            let mut found: Found = Vec::new();
            loop {
                let folder = {
                    let mut w = work.lock().unwrap();
                    loop {
                        if let Some(f) = w.waiting.pop() {
                            w.busy += 1;
                            break f;
                        }
                        if w.busy == 0 {
                            news.notify_all();
                            return found;
                        }
                        w = news.wait(w).unwrap();
                    }
                };
                // What may not be read is simply not found. Links are not followed: they can go in circles.
                let inside: Vec<(String, bool)> = fs::read_dir(&folder).into_iter().flatten().flatten().filter_map(|e| Some((e.file_name().into_string().ok().filter(|n| !hidden(n))?, e.file_type().ok()?.is_dir()))).collect();
                let mut w = work.lock().unwrap();
                w.waiting.extend(inside.iter().filter(|i| i.1).map(|i| folder.join(&i.0)));
                w.busy -= 1;
                drop(w);
                news.notify_all();
                found.push((folder, inside));
            }
        };
        let mut all: Found = std::thread::scope(|s| {
            let threads: Vec<_> = (0..8).map(|_| s.spawn(walk)).collect();
            threads.into_iter().flat_map(|t| t.join().unwrap_or_default()).collect()
        });
        all.sort_unstable_by(|a, b| a.0.cmp(&b.0));
        let mut index = Index { folders: Vec::with_capacity(all.len()), below: Vec::with_capacity(all.len()), names: String::new(), low: String::new(), entries: Vec::new() };
        for (folder, inside) in all {
            let at = index.folders.len() as u32;
            index.below.push(folder.strip_prefix(root).map(|p| p.to_string_lossy().to_lowercase()).unwrap_or_default());
            index.folders.push(folder);
            for (name, is_folder) in inside {
                let (n, l) = (index.names.len() as u32, index.low.len() as u32);
                index.names += &name;
                index.low.extend(name.chars().flat_map(char::to_lowercase));
                index.entries.push(Entry { folder: at, name: (n, index.names.len() as u32), low: (l, index.low.len() as u32), is_folder });
            }
        }
        index
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// The best `most` for these words, the best first, and how many there are in all.
    ///
    /// Every word has to be there, in any order. One of them at least is in the name itself, the others may be in the
    /// names of the folders around it. Only when nothing fits, small mistakes in typing are forgiven.
    pub fn find(&self, words: &str, most: usize) -> (Vec<Hit>, usize) {
        let words: Vec<String> = words.to_lowercase().split_whitespace().map(Into::into).collect();
        if words.is_empty() {
            return (Vec::new(), 0);
        }
        let mut found = self.fitting(&words, rank);
        if found.is_empty() {
            found = self.fitting(&words, |name, word| rank(name, word).or_else(|| nearly(name, word).then_some(9)));
        }
        let count = found.len();
        found.sort_unstable_by_key(|&(r, i)| (r, self.entries[i].low.1 - self.entries[i].low.0, i));
        found.truncate(LOOKED_AT.max(most));
        let mut hits: Vec<(u32, Hit)> = found.iter().filter_map(|&(r, i)| Some((r, self.look(i)?))).collect();
        // What has gone since the names were read is not counted.
        let count = count - (found.len() - hits.len());
        hits.sort_by_key(|(r, h)| (*r, !h.folder, Reverse(h.modified)));
        hits.truncate(most);
        let mut hits: Vec<Hit> = hits.into_iter().map(|h| h.1).collect();
        for h in hits.iter_mut().filter(|h| h.folder) {
            h.inside = fs::read_dir(&h.path).into_iter().flatten().flatten().filter(|e| !hidden(&e.file_name().to_string_lossy())).count();
        }
        (hits, count)
    }

    fn fitting(&self, words: &[String], rank: impl Fn(&str, &str) -> Option<u32>) -> Vec<(u32, usize)> {
        // Which folders have which word in their path.
        let around: Vec<Vec<bool>> = if words.len() < 2 { Vec::new() } else { words.iter().map(|w| self.below.iter().map(|b| b.contains(&w[..])).collect()) .collect() };
        let fit = |e: &Entry| {
            let name = &self.low[e.low.0 as usize..e.low.1 as usize];
            let (mut sum, mut own) = (0, false);
            for (i, w) in words.iter().enumerate() {
                match rank(name, w) {
                    Some(r) => (sum, own) = (sum + r, true),
                    None if around.get(i).is_some_and(|a| a[e.folder as usize]) => sum += 6,
                    None => return None,
                }
            }
            own.then_some(sum)
        };
        self.entries.iter().enumerate().filter_map(|(i, e)| Some((fit(e)?, i))).collect()
    }

    fn look(&self, i: usize) -> Option<Hit> {
        let e = &self.entries[i];
        let name = &self.names[e.name.0 as usize..e.name.1 as usize];
        let path = self.folders[e.folder as usize].join(name);
        let m = fs::symlink_metadata(&path).ok()?;
        let modified = m.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_millis() as u64);
        Some(Hit { path, name: name.into(), folder: e.is_folder, size: if e.is_folder { 0 } else { m.len() }, modified, inside: 0 })
    }
}

/// How well a word fits a name, both in small letters. 0 is the name itself, 3 is somewhere in the middle of a word.
fn rank(name: &str, word: &str) -> Option<u32> {
    let first = name.find(word)?;
    if first == 0 {
        let rest = &name[word.len()..];
        return Some(if rest.is_empty() || (rest.starts_with('.') && !rest[1..].contains('.')) { 0 } else { 1 });
    }
    let begins = |at: usize| match (name[..at].chars().next_back(), name[at..].chars().next()) {
        (Some(a), Some(b)) => !a.is_alphanumeric() || a.is_numeric() != b.is_numeric(),
        _ => true,
    };
    Some(if name.match_indices(word).any(|(at, _)| begins(at)) { 2 } else { 3 })
}

/// Whether the word is in the name but for one wrong, missing, additional or exchanged letter, or two in a long word.
fn nearly(name: &str, word: &str) -> bool {
    let word: Vec<char> = word.chars().collect();
    let allowed = match word.len() {
        0..4 => return false,
        4..8 => 1,
        _ => 2,
    };
    // Each line tells for one letter of the name how many mistakes the first letters of the word have, if it ends there.
    // Beginning anywhere costs nothing.
    let first: Vec<usize> = (0..=word.len()).collect();
    let (mut older, mut old, mut now) = (first.clone(), first.clone(), first);
    let mut before = '\0';
    for ch in name.chars() {
        now[0] = 0;
        for i in 1..=word.len() {
            now[i] = (old[i - 1] + usize::from(word[i - 1] != ch)).min(old[i] + 1).min(now[i - 1] + 1);
            if i > 1 && word[i - 1] == before && word[i - 2] == ch {
                now[i] = now[i].min(older[i - 2] + 1);
            }
        }
        if now[word.len()] <= allowed {
            return true;
        }
        before = ch;
        (older, old, now) = (old, now, older);
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant, SystemTime};

    fn made(files: &[&str]) -> (tempfile::TempDir, Index) {
        let dir = tempfile::tempdir().unwrap();
        for (i, f) in files.iter().enumerate() {
            let path = dir.path().join(f);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(&path, f).unwrap();
            // Later in the list is newer.
            fs::File::options().write(true).open(&path).unwrap().set_modified(SystemTime::now() - Duration::from_secs(10_000 - i as u64)).unwrap();
        }
        let index = Index::read(dir.path());
        (dir, index)
    }

    fn names(index: &Index, words: &str) -> Vec<String> {
        index.find(words, 100).0.into_iter().map(|h| h.name).collect()
    }

    #[test]
    fn finds_in_every_folder_and_the_best_first() {
        let (dir, index) = made(&["Download/a report of March.pdf", "Documents/work/Report.pdf", "Documents/unreported.txt", "Music/song.mp3", "Reports/x.txt"]);
        assert_eq!(names(&index, "REPORT"), ["Report.pdf", "Reports", "a report of March.pdf", "unreported.txt"]);
        let (hits, count) = index.find("report", 2);
        assert_eq!((hits.len(), count), (2, 4));
        assert_eq!(hits[0].path, dir.path().join("Documents/work/Report.pdf"));
        assert_eq!((hits[0].size, hits[1].inside), (25, 1));
        assert!(names(&index, "  ").is_empty() && names(&index, "nothing like it").is_empty());
    }

    #[test]
    fn words_may_come_in_any_order_and_from_the_folder() {
        let (_dir, index) = made(&["DCIM/Camera/20261217_1.jpg", "DCIM/Screenshots/20261217_2.jpg", "DCIM/Camera/20250101.jpg", "WhatsApp Images/IMG-20261217.jpg"]);
        assert_eq!(names(&index, "camera 1217"), ["20261217_1.jpg"]);
        assert_eq!(names(&index, "1217 whats"), ["IMG-20261217.jpg"]);
        // The folder alone brings the folder, not everything in it.
        assert_eq!(names(&index, "camera"), ["Camera"]);
        assert_eq!(names(&index, "jpg").len(), 4);
    }

    #[test]
    fn newer_files_come_first_among_equals() {
        let (_dir, index) = made(&["a/IMG_1.jpg", "b/IMG_2.jpg", "c/IMG_3.jpg"]);
        assert_eq!(names(&index, "img"), ["IMG_3.jpg", "IMG_2.jpg", "IMG_1.jpg"]);
    }

    #[test]
    fn small_mistakes_are_forgiven_only_when_nothing_fits() {
        let (_dir, index) = made(&["invoice.pdf", "certificate of birth.pdf", "holiday.mp4"]);
        for wrong in ["invioce", "invoce", "invoicee", "invpice"] {
            assert_eq!(names(&index, wrong), ["invoice.pdf"], "{wrong}");
        }
        assert_eq!(names(&index, "birth certifcate"), ["certificate of birth.pdf"]);
        assert_eq!(names(&index, "cirtifikate"), ["certificate of birth.pdf"]);
        assert!(names(&index, "inx").is_empty());
    }

    #[test]
    fn other_letters_and_hidden_things() {
        let (_dir, index) = made(&["ছবি ১.jpg", "Ünal ÇAY.txt", ".secret/plan.txt", "a/.nomedia"]);
        assert_eq!(names(&index, "ছবি"), ["ছবি ১.jpg"]);
        assert_eq!(names(&index, "çay"), ["Ünal ÇAY.txt"]);
        assert!(names(&index, "plan").is_empty() && names(&index, "nomedia").is_empty());
        assert_eq!(index.len(), 3);
    }

    #[test]
    fn what_has_gone_is_not_shown() {
        let (dir, index) = made(&["one.txt", "one more.txt"]);
        fs::remove_file(dir.path().join("one.txt")).unwrap();
        let (hits, count) = index.find("one", 10);
        assert_eq!((hits.len(), count, &hits[0].name[..]), (1, 1, "one more.txt"));
    }

    /// `cargo test --release -p daddyfiles-core how_fast -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn how_fast() {
        let mut index = Index { folders: vec!["x".into(); 5000], below: (0..5000).map(|i| format!("some/folder {i}/of many")).collect(), names: String::new(), low: String::new(), entries: Vec::new() };
        for i in 0..300_000u32 {
            let name = format!("img-{:08}-wa{:04}.jpg", i.wrapping_mul(2654435761) % 100_000_000, i % 10_000);
            let at = index.low.len() as u32;
            index.low += &name;
            index.names += &name;
            index.entries.push(Entry { folder: i % 5000, name: (at, at + name.len() as u32), low: (at, at + name.len() as u32), is_folder: false });
        }
        for words in ["wa0042", "img", "folder 77 wa", "misstake here"] {
            let start = Instant::now();
            let n = index.fitting(&words.split(' ').map(Into::into).collect::<Vec<_>>(), rank).len();
            println!("{words}: {n} in {:?}", start.elapsed());
        }
        let start = Instant::now();
        println!("mistakes: {} in {:?}", index.entries.iter().filter(|e| nearly(&index.low[e.low.0 as usize..e.low.1 as usize], "misstake")).count(), start.elapsed());
    }
}
