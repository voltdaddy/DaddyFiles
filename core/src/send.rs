//! The sending side: one job, any number of devices, each on its own.

use crate::board::{Input, State, Transfer};
use crate::files::{Source, read_at};
use crate::identity::{DeviceId, Peer, save_json};
use crate::link::Link;
use crate::node::{Inner, watch};
use crate::wire::{CHUNK, ChunkHead, Msg, Token, TransferId, VERSION, agree, compare_code};
use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet, VecDeque};
use std::fs::File;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

/// A device to send to.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Target {
    pub name: String,
    pub address: SocketAddr,
    /// Who must answer there. Without it, whoever answers is shown to the user.
    pub id: Option<DeviceId>,
    /// The id came from a code that was scanned from its screen, so there is nothing left to compare.
    #[serde(default)]
    pub scanned: bool,
    /// The user chose the USB cable. No other way is taken without being asked.
    #[serde(default)]
    pub cable: bool,
    /// The user chose the network that both are in, so that nobody loses the internet. No faster way is looked for.
    #[serde(default)]
    pub stay: bool,
}

/// Kept on disk until every device has everything.
#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Job {
    pub id: TransferId,
    pub sources: Vec<Source>,
    pub targets: Vec<Target>,
    pub ended: Vec<bool>,
}

impl Job {
    pub fn key(&self, target: usize) -> String {
        format!("out-{}-{target}", self.id.iter().map(|b| format!("{b:02x}")).collect::<String>())
    }
}

pub(crate) struct JobFile {
    pub path: PathBuf,
    pub job: Mutex<Job>,
}

impl JobFile {
    pub fn save(&self) -> Result<()> {
        save_json(&self.path, &*self.job.lock().unwrap())
    }

    fn end(&self, target: usize) {
        let all = {
            let mut job = self.job.lock().unwrap();
            job.ended[target] = true;
            job.ended.iter().all(|e| *e)
        };
        let _ = if all { std::fs::remove_file(&self.path).map_err(Error::from) } else { self.save() };
    }
}

enum Ended {
    Done,
    /// Nothing more will happen until the user wants it. The state is already on the board.
    Waits,
    Cancelled,
}

/// Runs one device of a job until it is done, given up or cancelled. Never disturbs the others.
pub(crate) fn run(node: Arc<Inner>, file: Arc<JobFile>, index: usize, transfer: Arc<Transfer>) {
    let (tx, rx) = channel();
    transfer.connect_buttons(Some(tx.clone()));
    let (mut news, mut before, mut wait, mut met) = (Instant::now(), 0, Duration::from_millis(300), false);
    loop {
        let began = Instant::now();
        let error = match session(&node, &file, index, &transfer, &tx, &rx, &mut met) {
            Ok(end) => {
                if !matches!(end, Ended::Waits) {
                    file.end(index);
                }
                break;
            }
            Err(e) => e,
        };
        // The app is closing. The job stays on the disk for the next time.
        if node.stop.load(std::sync::atomic::Ordering::SeqCst) {
            transfer.stop("Not finished yet", true);
            break;
        }
        if !matches!(error, Error::Closed | Error::Silent | Error::Io(_)) {
            transfer.stop(error.to_string(), true);
            break;
        }
        let pulled = {
            let job = file.job.lock().unwrap();
            crate::cable::forget();
            job.targets[index].cable && !crate::cable::over(job.targets[index].address.ip())
        };
        if pulled {
            transfer.stop("The USB cable was taken out", true);
            break;
        }
        let done = transfer.view().done;
        if done > before {
            (news, before, wait) = (Instant::now(), done, Duration::from_millis(300));
        }
        // The connection was good for a while: someone took time to answer, or it was paused. Only from now on is it lost.
        if began.elapsed() > node.config.silence {
            news = Instant::now();
        }
        if news.elapsed() > if met { node.config.give_up } else { node.config.give_up.min(Duration::from_secs(20)) } {
            transfer.stop(if met { "The connection was lost" } else { "This device cannot be reached" }, true);
            break;
        }
        transfer.set(if met { State::Reconnecting } else { State::Connecting });
        if cancelled_during(&rx, wait) {
            transfer.stop("You stopped it", false);
            file.end(index);
            break;
        }
        wait = (wait * 2).min(Duration::from_secs(3));
    }
    transfer.connect_buttons(None);
}

fn cancelled_during(rx: &Receiver<Input>, wait: Duration) -> bool {
    let until = Instant::now() + wait;
    while let Some(left) = until.checked_duration_since(Instant::now()) {
        match rx.recv_timeout(left) {
            Ok(Input::Cancel) => return true,
            Ok(_) => {}
            Err(_) => break,
        }
    }
    false
}

fn session(node: &Arc<Inner>, file: &JobFile, index: usize, transfer: &Arc<Transfer>, tx: &Sender<Input>, rx: &Receiver<Input>, met: &mut bool) -> Result<Ended> {
    let (id, target, sources) = {
        let mut job = file.job.lock().unwrap();
        let target = job.targets[index].clone();
        // Other devices of this job may be reading with the old list; they notice a changed file by themselves.
        job.sources.iter_mut().for_each(Source::refresh);
        (job.id, target, Arc::new(job.sources.clone()))
    };
    // The device may have a new address since the last time.
    // After a change of the network it is heard again within a moment; the old address would only cost time.
    let heard = |id| {
        let until = Instant::now() + Duration::from_secs(if *met && node.finds() { 3 } else { 0 });
        loop {
            match node.locate(&id) {
                None if Instant::now() < until => thread::sleep(Duration::from_millis(100)),
                found => return found,
            }
        }
    };
    let there = if target.cable { target.id.and_then(|id| node.on_cable(&id)) } else { target.id.and_then(heard) };
    // A direct link may still be there from the last time.
    let address = there.filter(|a| !target.stay || !crate::discover::direct(a.ip())).unwrap_or(target.address);
    let link = Arc::new(node.secure.connect(address, Duration::from_secs(5))?);
    node.track(&link);
    if target.id.is_some_and(|id| id != link.peer) {
        return Err(Error::Crypto("a different device answered at this address".into()));
    }
    link.set_patience(Some(node.config.silence))?;
    link.say(&Msg::Hello { version: VERSION, name: node.name() })?;
    let name = match link.hear()? {
        Msg::Hello { version, name } => {
            agree(version)?;
            name
        }
        Msg::Broken(why) => return Err(Error::TooOld(why)),
        _ => return Err(Error::Protocol("no greeting".into())),
    };
    let code = compare_code(&link, &node.me.id, true)?;
    link.say(&Msg::Offer { id, files: sources.iter().map(Source::meta).collect() })?;
    if target.stay {
        link.say(&Msg::Stay)?;
    }
    // Whatever an earlier connection still had to say is of no use now.
    let buttons: Vec<Input> = rx.try_iter().filter(|i| matches!(i, Input::Answer(_) | Input::Cancel | Input::Pause(_))).collect();
    buttons.into_iter().for_each(|b| drop(tx.send(b)));
    let _watch = watch(&link, tx, node.config.silence);

    let known = node.peers.get(&link.peer);
    let mut confirmed = known.is_some() || target.scanned;
    transfer.list(sources.iter().map(|s| (s.path.clone(), s.size, s.folder)));
    transfer.edit(|v| (v.peer, v.name, v.address, v.cable, v.stay, v.code) = (Some(link.peer), name.clone(), Some(address), target.cable, target.stay, known.is_none().then_some(code)));
    transfer.set(if confirmed { State::Waiting } else { State::Compare });

    let (mut paused, mut accepted) = (false, None);
    let (token, have, finished) = loop {
        if confirmed && let Some(a) = accepted.take() {
            break a;
        }
        match rx.recv().map_err(|_| Error::Closed)? {
            Input::Said(Msg::Accept { token, have, finished }) => accepted = Some((token, have, finished)),
            Input::Answer(true) => {
                confirmed = true;
                transfer.set(State::Waiting);
            }
            Input::Answer(false) | Input::Cancel => {
                let _ = link.say(&Msg::Cancel);
                transfer.stop("You stopped it", false);
                return Ok(Ended::Cancelled);
            }
            Input::Pause(on) => paused = on,
            Input::Lost(e) => return Err(e),
            Input::Said(m) => {
                if let Some(end) = last_words(m, transfer)? {
                    return Ok(end);
                }
            }
            _ => {}
        }
    };
    *met = true;
    // Every cable has other addresses, so that one is worth nothing tomorrow.
    let lasting = if target.cable { known.as_ref().and_then(|p| p.address) } else { Some(address) };
    node.peers.put(link.peer, Peer { name, address: lasting, auto_accept: known.is_some_and(|p| p.auto_accept) })?;
    {
        let mut job = file.job.lock().unwrap();
        (job.targets[index].id, job.targets[index].address) = (Some(link.peer), address);
    }
    file.save()?;
    transfer.edit(|v| v.code = None);
    transfer.finish_files(finished.iter().copied());

    let skip: HashSet<u32> = finished.into_iter().collect();
    let have: HashMap<u32, Vec<(u32, u32)>> = have.into_iter().map(|h| (h.file, h.runs)).collect();
    let mut queue = VecDeque::new();
    for (i, s) in sources.iter().enumerate().filter(|(i, _)| !skip.contains(&(*i as u32))) {
        let (i, chunks) = (i as u32, s.meta().chunks());
        let mut next = 0;
        for &(from, n) in have.get(&i).map_or(&[][..], |r| r) {
            queue.extend((next..from.min(chunks)).map(|c| (i, c)));
            next = next.max(from.saturating_add(n));
        }
        queue.extend((next..chunks).map(|c| (i, c)));
    }
    let plan = Arc::new(Plan { state: Mutex::new(PlanState { queue, skip: HashSet::new(), paused, stop: false }), changed: Condvar::new() });
    let links = Arc::new(Mutex::new(Vec::new()));
    let workers: Vec<_> = (0..node.config.streams.clamp(1, 16))
        .map(|_| {
            let (node, plan, sources, links, tx, peer) = (node.clone(), plan.clone(), sources.clone(), links.clone(), tx.clone(), link.peer);
            thread::spawn(move || {
                if let Err(e) = work(&node, address, peer, token, &plan, &sources, &links, &tx) {
                    let _ = tx.send(Input::Lost(e));
                }
            })
        })
        .collect();
    transfer.set(if paused { State::Paused } else { State::Moving });
    let result = steer(&link, transfer, rx, &plan, paused);
    plan.stop();
    links.lock().unwrap().iter().for_each(|l: &Arc<Link>| l.close());
    workers.into_iter().for_each(|w| drop(w.join()));
    result
}

/// Tells one known device how to get into our own network.
pub(crate) fn tell_direct(node: &Inner, address: SocketAddr, id: DeviceId, network: &str, password: &str) -> Result<()> {
    let link = node.secure.connect(address, Duration::from_secs(3))?;
    if link.peer != id {
        return Err(Error::Crypto("a different device answered".into()));
    }
    link.set_patience(Some(Duration::from_secs(5)))?;
    link.say(&Msg::Hello { version: VERSION, name: node.name() })?;
    let Msg::Hello { version, .. } = link.hear()? else { return Err(Error::Protocol("no greeting".into())) };
    agree(version)?;
    compare_code(&link, &node.me.id, true)?;
    link.say(&Msg::Direct { network: network.into(), password: password.into() })?;
    link.hear().map(drop)
}

/// Messages that end a transfer at any time.
fn last_words(m: Msg, transfer: &Transfer) -> Result<Option<Ended>> {
    Ok(Some(match m {
        Msg::Complete { failed } => {
            let all = transfer.view();
            transfer.failures(&failed);
            let failed: HashSet<u32> = failed.into_iter().map(|f| f.0).collect();
            transfer.finish_all_but(&failed);
            if failed.is_empty() && all.done < all.total {
                transfer.progress(all.total);
            }
            transfer.set(State::Done);
            Ended::Done
        }
        Msg::Cancel => {
            transfer.stop("The other device stopped it", false);
            Ended::Cancelled
        }
        Msg::Refuse(r) => {
            let why = match &r {
                crate::wire::Refusal::Declined => "The other device declined".to_string(),
                crate::wire::Refusal::NoSpace { .. } => "The other device does not have enough space".into(),
                crate::wire::Refusal::TooMany => "These are too many files for one transfer".into(),
                crate::wire::Refusal::Other(why) => why.clone(),
            };
            transfer.set(State::Stopped { why, can_continue: true, refusal: Some((&r).into()) });
            Ended::Waits
        }
        Msg::Broken(why) => {
            transfer.stop(format!("The other device cannot go on: {why}"), true);
            Ended::Waits
        }
        _ => return Ok(None),
    }))
}

fn steer(link: &Link, transfer: &Transfer, rx: &Receiver<Input>, plan: &Plan, mut mine: bool) -> Result<Ended> {
    let (mut theirs, mut again) = (false, HashMap::<(u32, u32), u32>::new());
    if mine {
        link.say(&Msg::Pause(true))?;
    }
    loop {
        let input = match rx.recv_timeout(Duration::from_secs(1)) {
            Ok(i) => i,
            Err(RecvTimeoutError::Timeout) => continue,
            Err(RecvTimeoutError::Disconnected) => return Err(Error::Closed),
        };
        match input {
            Input::Said(Msg::Progress { bytes, finished }) => {
                transfer.finish_files(finished);
                transfer.progress(bytes);
            }
            Input::Said(Msg::Again { file, chunk }) => {
                let times = again.entry((file, chunk)).or_default();
                *times += 1;
                if *times > 5 {
                    plan.drop_file(file);
                    link.say(&Msg::Skip { file, why: "kept arriving damaged".into() })?;
                } else {
                    plan.first(file, chunk);
                }
            }
            Input::Unreadable(file, why) => {
                plan.drop_file(file);
                link.say(&Msg::Skip { file, why })?;
            }
            Input::Pause(on) | Input::Said(Msg::Pause(on)) => {
                *(if matches!(input, Input::Pause(_)) { &mut mine } else { &mut theirs }) = on;
                // Either person can go on; otherwise two people could wait for each other.
                if !on {
                    (mine, theirs) = (false, false);
                }
                let paused = mine || theirs;
                plan.pause(paused);
                transfer.set(if paused { State::Paused } else { State::Moving });
                link.say(&Msg::Pause(paused))?;
            }
            Input::Cancel => {
                let _ = link.say(&Msg::Cancel);
                transfer.stop("You stopped it", false);
                // Closing at once could overtake the message.
                thread::sleep(Duration::from_millis(200));
                return Ok(Ended::Cancelled);
            }
            Input::Lost(e) => return Err(e),
            Input::Said(m) => {
                if let Some(end) = last_words(m, transfer)? {
                    return Ok(end);
                }
            }
            _ => {}
        }
    }
}

struct Plan {
    state: Mutex<PlanState>,
    changed: Condvar,
}

struct PlanState {
    queue: VecDeque<(u32, u32)>,
    skip: HashSet<u32>,
    paused: bool,
    stop: bool,
}

impl Plan {
    /// The next chunks for one write: one large one, or many small files together.
    fn next(&self, sources: &[Source], out: &mut Vec<(u32, u32, usize)>) -> bool {
        out.clear();
        let mut s = self.state.lock().unwrap();
        loop {
            if s.stop {
                return false;
            }
            let mut bytes = 0;
            while !s.paused && bytes < CHUNK as usize && out.len() < 256 {
                let Some((file, chunk)) = s.queue.pop_front() else { break };
                if s.skip.contains(&file) {
                    continue;
                }
                let len = (sources[file as usize].size - chunk as u64 * CHUNK).min(CHUNK) as usize;
                if bytes > 0 && bytes + len > CHUNK as usize {
                    s.queue.push_front((file, chunk));
                    break;
                }
                bytes += len;
                out.push((file, chunk, len));
            }
            if !out.is_empty() {
                return true;
            }
            s = self.changed.wait(s).unwrap();
        }
    }
    fn change(&self, f: impl FnOnce(&mut PlanState)) {
        f(&mut self.state.lock().unwrap());
        self.changed.notify_all();
    }
    fn stop(&self) {
        self.change(|s| s.stop = true);
    }
    fn pause(&self, on: bool) {
        self.change(|s| s.paused = on);
    }
    fn first(&self, file: u32, chunk: u32) {
        self.change(|s| s.queue.push_front((file, chunk)));
    }
    fn drop_file(&self, file: u32) {
        self.change(|s| {
            s.skip.insert(file);
        });
    }
}

/// One data connection: read, hash, encrypt, send.
#[allow(clippy::too_many_arguments)]
fn work(node: &Inner, address: SocketAddr, peer: DeviceId, token: Token, plan: &Plan, sources: &[Source], links: &Mutex<Vec<Arc<Link>>>, tx: &Sender<Input>) -> Result<()> {
    let link = Arc::new(node.secure.connect(address, Duration::from_secs(5))?);
    if link.peer != peer {
        return Err(Error::Crypto("a different device answered".into()));
    }
    links.lock().unwrap().push(link.clone());
    node.track(&link);
    link.say(&Msg::Data { token })?;
    let (mut chunks, mut out) = (Vec::new(), Vec::with_capacity(CHUNK as usize + 64 * 1024));
    let mut open: Option<(u32, File)> = None;
    while plan.next(sources, &mut chunks) {
        out.clear();
        for &(file, chunk, len) in &chunks {
            let source = &sources[file as usize];
            let from = out.len();
            let read = (|| {
                if open.as_ref().is_none_or(|o| o.0 != file) {
                    open = Some((file, source.open()?));
                }
                let handle = &open.as_ref().unwrap().1;
                out.resize(from + ChunkHead::SIZE + len, 0);
                read_at(handle, &mut out[from + ChunkHead::SIZE..], chunk as u64 * CHUNK).map_err(|e| format!("cannot be read: {e}"))?;
                // Asked after reading: what was read then belongs to the file that was offered.
                source.same(handle)
            })();
            if let Err(why) = read {
                open = None;
                out.truncate(from);
                plan.drop_file(file);
                let _ = tx.send(Input::Unreadable(file, why));
                continue;
            }
            let hash = *blake3::hash(&out[from + ChunkHead::SIZE..]).as_bytes();
            let mut head = Vec::with_capacity(ChunkHead::SIZE);
            ChunkHead { file, chunk, len: len as u32, hash }.write(&mut head);
            out[from..from + ChunkHead::SIZE].copy_from_slice(&head);
        }
        if !out.is_empty() {
            link.send(&[&out])?;
        }
    }
    Ok(())
}
