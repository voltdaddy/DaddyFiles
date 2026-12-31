//! The state of every transfer, for the screens to look at, and the buttons they press.

use crate::identity::DeviceId;
use crate::wire::{Msg, Refusal};
use crate::{Error, Result};
use serde::Serialize;
use std::collections::{HashMap, VecDeque};
use std::net::SocketAddr;
use std::sync::mpsc::Sender;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "is", rename_all = "snake_case")]
pub enum State {
    Connecting,
    /// Sending to a device that was never confirmed: the person must say whether both numbers are the same.
    Compare,
    /// The other person has not answered yet.
    Waiting,
    /// Receiving: this person has to answer.
    Asking,
    /// Reading again what an earlier attempt left on the disk.
    Checking,
    Moving,
    Paused,
    /// The connection broke. It continues by itself.
    Reconnecting,
    Done,
    Stopped { why: String, can_continue: bool, refusal: Option<RefusalView> },
}

#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "is", rename_all = "snake_case")]
pub enum RefusalView {
    Declined,
    NoSpace { needed: u64, free: u64 },
    Other,
}

impl From<&Refusal> for RefusalView {
    fn from(r: &Refusal) -> Self {
        match r {
            Refusal::Declined => RefusalView::Declined,
            Refusal::NoSpace { needed, free } => RefusalView::NoSpace { needed: *needed, free: *free },
            _ => RefusalView::Other,
        }
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct View {
    pub key: String,
    pub sending: bool,
    pub peer: Option<DeviceId>,
    pub name: String,
    pub address: Option<SocketAddr>,
    /// Over a USB cable. Then it does not look for a better way.
    pub cable: bool,
    /// The sender chose the network that both are in. No other way is looked for.
    pub stay: bool,
    pub state: State,
    /// The six digits, while the devices do not know each other.
    pub code: Option<String>,
    pub total: u64,
    /// Bytes that the receiver has checked.
    pub done: u64,
    pub files: usize,
    pub files_done: usize,
    /// Bytes a second, over the last two seconds.
    pub speed: u64,
    /// Time in which data was moving.
    pub seconds: f64,
    /// Files that did not arrive, and why.
    pub failed: Vec<(String, String)>,
    /// Seconds since 1970.
    pub started: u64,
}

/// What a transfer's thread listens to.
pub(crate) enum Input {
    Said(Msg),
    Lost(Error),
    Answer(bool),
    Pause(bool),
    Cancel,
    /// The same sender came back on a new connection.
    Replaced,
    /// From a data thread of the sender: this file cannot be read.
    Unreadable(u32, String),
    /// From a data thread of the receiver.
    Damaged(u32, u32),
    Arrived,
}

pub struct Transfer {
    inner: Mutex<Inner>,
}

struct Inner {
    view: View,
    /// Name, size, and whether it is a folder.
    names: Vec<(String, u64, bool)>,
    finished: Vec<bool>,
    /// What received files are called here, where that is not their own name.
    saved: HashMap<u32, String>,
    inbox: Option<Sender<Input>>,
    marks: VecDeque<(Instant, u64)>,
    since: Instant,
    /// Time of earlier stretches in which it was moving.
    moved: f64,
}

#[derive(Clone, Debug, Serialize)]
pub struct FileView {
    pub name: String,
    pub size: u64,
    pub finished: bool,
    /// The name it got here, when its own was taken. Known once everything is there.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub saved: Option<String>,
}

impl Transfer {
    pub(crate) fn new(key: String, sending: bool, name: String) -> Arc<Self> {
        let started = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs());
        let view = View { key, sending, peer: None, name, address: None, cable: false, stay: false, state: State::Connecting, code: None, total: 0, done: 0, files: 0, files_done: 0, speed: 0, seconds: 0.0, failed: Vec::new(), started };
        Arc::new(Transfer { inner: Mutex::new(Inner { view, names: Vec::new(), finished: Vec::new(), saved: HashMap::new(), inbox: None, marks: VecDeque::new(), since: Instant::now(), moved: 0.0 }) })
    }

    pub fn view(&self) -> View {
        let mut i = self.inner.lock().unwrap();
        // No news for a while means a speed of nothing, not the last one.
        if i.marks.back().is_none_or(|m| m.0.elapsed() > Duration::from_secs(2)) {
            i.view.speed = 0;
        }
        // A receiver can only wait. After a while it says so.
        if !i.view.sending && i.view.state == State::Reconnecting && i.since.elapsed() > Duration::from_secs(120) {
            i.view.state = State::Stopped { why: "The other device has gone. It can continue from there.".into(), can_continue: false, refusal: None };
        }
        i.view.seconds = i.moved + if i.view.state == State::Moving { i.since.elapsed().as_secs_f64() } else { 0.0 };
        i.view.clone()
    }

    /// Part of the list of files, which can be very long.
    pub fn files(&self, from: usize, count: usize) -> Vec<FileView> {
        let i = self.inner.lock().unwrap();
        let all = i.names.iter().zip(&i.finished).enumerate().filter(|(_, (n, _))| !n.2);
        all.skip(from).take(count).map(|(at, ((name, size, _), finished))| FileView { name: name.clone(), size: *size, finished: *finished, saved: i.saved.get(&(at as u32)).cloned() }).collect()
    }

    pub(crate) fn edit(&self, f: impl FnOnce(&mut View)) {
        f(&mut self.inner.lock().unwrap().view)
    }

    pub(crate) fn set(&self, state: State) {
        let mut i = self.inner.lock().unwrap();
        if i.view.state != state {
            if i.view.state == State::Moving {
                i.moved += i.since.elapsed().as_secs_f64();
            }
            i.view.state = state;
            i.marks.clear();
            i.since = Instant::now();
        }
    }

    pub(crate) fn stop(&self, why: impl Into<String>, can_continue: bool) {
        self.set(State::Stopped { why: why.into(), can_continue, refusal: None });
    }

    pub(crate) fn list(&self, files: impl Iterator<Item = (String, u64, bool)>) {
        let mut i = self.inner.lock().unwrap();
        i.names = files.collect();
        i.finished = vec![false; i.names.len()];
        (i.view.files, i.view.files_done) = (i.names.iter().filter(|n| !n.2).count(), 0);
        i.view.total = i.names.iter().map(|n| n.1).sum();
    }

    pub(crate) fn finish_files(&self, files: impl IntoIterator<Item = u32>) {
        let mut i = self.inner.lock().unwrap();
        for f in files {
            if let Some(flag) = i.finished.get_mut(f as usize)
                && !std::mem::replace(flag, true)
                && !i.names[f as usize].2
            {
                i.view.files_done += 1;
            }
        }
    }

    pub(crate) fn finish_all_but(&self, failed: &std::collections::HashSet<u32>) {
        let all = self.inner.lock().unwrap().names.len() as u32;
        self.finish_files((0..all).filter(|f| !failed.contains(f)));
    }

    pub(crate) fn saved_as(&self, names: Vec<(u32, String)>) {
        self.inner.lock().unwrap().saved = names.into_iter().collect();
    }

    pub(crate) fn failures(&self, failed: &[(u32, String)]) {
        let mut i = self.inner.lock().unwrap();
        i.view.failed = failed.iter().filter_map(|(f, why)| Some((i.names.get(*f as usize)?.0.clone(), why.clone()))).collect();
    }

    pub(crate) fn progress(&self, done: u64) {
        let mut i = self.inner.lock().unwrap();
        let now = Instant::now();
        i.view.done = done;
        i.marks.push_back((now, done));
        while i.marks.len() > 2 && now - i.marks[0].0 > Duration::from_secs(2) {
            i.marks.pop_front();
        }
        let first = i.marks[0];
        let time = (now - first.0).as_secs_f64();
        if time > 0.05 {
            i.view.speed = (done.saturating_sub(first.1) as f64 / time) as u64;
        }
    }

    pub(crate) fn connect_buttons(&self, inbox: Option<Sender<Input>>) {
        self.inner.lock().unwrap().inbox = inbox;
    }

    fn press(&self, input: Input) -> Result<()> {
        let i = self.inner.lock().unwrap();
        i.inbox.as_ref().and_then(|b| b.send(input).ok()).ok_or_else(|| Error::Protocol("this transfer is not running".into()))
    }

    /// "Accept" for a receiver, "the numbers are the same" for a sender.
    pub fn answer(&self, yes: bool) -> Result<()> {
        self.press(Input::Answer(yes))
    }
    pub fn pause(&self, on: bool) -> Result<()> {
        self.press(Input::Pause(on))
    }
    /// Ends the transfer for good. Files that are complete stay.
    pub fn cancel(&self) -> Result<()> {
        self.press(Input::Cancel)
    }
}

#[derive(Default)]
pub struct Board {
    list: Mutex<Vec<Arc<Transfer>>>,
}

impl Board {
    pub(crate) fn add(&self, t: Arc<Transfer>) {
        self.list.lock().unwrap().push(t);
    }
    pub fn all(&self) -> Vec<Arc<Transfer>> {
        self.list.lock().unwrap().clone()
    }
    pub fn get(&self, key: &str) -> Option<Arc<Transfer>> {
        self.all().into_iter().find(|t| t.inner.lock().unwrap().view.key == key)
    }
    /// Takes an ended transfer off the list.
    pub fn remove(&self, key: &str) {
        self.list.lock().unwrap().retain(|t| {
            let i = t.inner.lock().unwrap();
            i.view.key != key || i.inbox.is_some()
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::thread::sleep;

    #[test]
    fn the_time_counts_from_the_first_moment_and_not_while_paused() {
        let t = Transfer::new("k".into(), true, "PC".into());
        t.set(State::Moving);
        sleep(Duration::from_millis(120));
        t.progress(1000);
        assert!(t.view().seconds >= 0.12, "the first piece took time as well");
        t.set(State::Paused);
        let held = t.view().seconds;
        sleep(Duration::from_millis(80));
        assert_eq!(t.view().seconds, held);
        t.set(State::Moving);
        sleep(Duration::from_millis(50));
        t.set(State::Done);
        let all = t.view().seconds;
        assert!(all >= held + 0.05 && all < held + 0.1, "{all} after {held}");
        assert_eq!(t.view().seconds, all);
    }
}
