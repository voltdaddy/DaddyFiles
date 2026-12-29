//! This device: it listens, finds others, sends and receives.

use crate::board::{Board, Input, State, Transfer};
use crate::cable::{self, Cable};
use crate::discover::{Discovery, Found};
use crate::files::{Pick, collect};
use crate::identity::{DeviceId, Identity, Peers, random};
use crate::link::{Link, Secure};
use crate::receive::{self, Session};
use crate::send::{self, Job, JobFile, Target};
use crate::wire::{MAX_FILES, Msg, Token, TransferId, agree};
use crate::{Error, Result};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering::SeqCst};
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

#[derive(Clone, Debug)]
pub struct Config {
    /// Private to the app: keys, known devices, unfinished jobs.
    pub folder: PathBuf,
    /// Where received files go.
    pub target: PathBuf,
    pub name: String,
    /// `phone` or `pc`, for the picture beside the name.
    pub kind: String,
    /// 0 takes any free port.
    pub port: u16,
    /// Data connections for each device.
    pub streams: usize,
    /// A connection on which nothing was heard for so long is dead.
    pub silence: Duration,
    /// So long it tries to reconnect by itself.
    pub give_up: Duration,
    pub discover: bool,
    /// Can be reached only from this same computer. For tests.
    pub local: bool,
}

pub const PORT: u16 = 47820;

impl Config {
    pub fn new(folder: impl Into<PathBuf>, target: impl Into<PathBuf>, name: impl Into<String>) -> Self {
        Config { folder: folder.into(), target: target.into(), name: name.into(), kind: "pc".into(), port: PORT, streams: 4, silence: Duration::from_secs(10), give_up: Duration::from_secs(120), discover: true, local: false }
    }
}

type Links = Arc<Mutex<Vec<std::sync::Weak<Link>>>>;

pub(crate) struct Inner {
    pub config: Config,
    pub me: Identity,
    pub secure: Secure,
    pub peers: Peers,
    pub board: Board,
    pub sessions: Mutex<HashMap<Token, Arc<Session>>>,
    pub active: Mutex<HashMap<(DeviceId, TransferId), (u64, Sender<Input>)>>,
    jobs: Mutex<HashMap<String, (Arc<JobFile>, usize)>>,
    changeable: Mutex<(String, PathBuf)>,
    discovery: Option<Discovery>,
    pub stop: AtomicBool,
    strangers: AtomicUsize,
    links: Links,
    /// The network that this device makes itself: name, password, and who has been told.
    direct: Mutex<Option<(String, String, HashSet<DeviceId>)>>,
    pub offers: Mutex<HashMap<DeviceId, DirectOffer>>,
}

/// A phone that this device knows makes a network of its own.
#[derive(Clone, Debug, PartialEq, serde::Serialize)]
pub struct DirectOffer {
    pub name: String,
    pub network: String,
    pub password: String,
}

impl Inner {
    pub fn name(&self) -> String {
        self.changeable.lock().unwrap().0.clone()
    }
    pub fn target(&self) -> PathBuf {
        self.changeable.lock().unwrap().1.clone()
    }
    /// So that it can be closed from outside.
    pub fn track(&self, link: &Arc<Link>) {
        let mut links = self.links.lock().unwrap();
        links.retain(|l| l.strong_count() > 0);
        links.push(Arc::downgrade(link));
    }
    pub fn finds(&self) -> bool {
        self.discovery.is_some()
    }
    pub fn on_cable(&self, id: &DeviceId) -> Option<SocketAddr> {
        self.discovery.as_ref()?.cabled().into_iter().find(|f| f.id == *id).map(|f| f.address)
    }
    pub fn locate(&self, id: &DeviceId) -> Option<SocketAddr> {
        self.discovery.as_ref()?.found().into_iter().find(|f| f.id == *id).map(|f| f.address)
    }
}

pub struct Node {
    inner: Arc<Inner>,
    address: SocketAddr,
}

impl Node {
    pub fn start(config: Config) -> Result<Node> {
        let me = Identity::open(&config.folder)?;
        let on = if config.local { "127.0.0.1" } else { "0.0.0.0" };
        let door = TcpListener::bind((on, config.port)).or_else(|_| TcpListener::bind((on, 0)))?;
        let address = door.local_addr()?;
        let links: Links = Arc::default();
        let theirs = links.clone();
        // A device that went into another network does not hear us any more at the old address.
        let moved = move |id: DeviceId, now: IpAddr| {
            let old: Vec<_> = theirs.lock().unwrap().iter().filter_map(|l| l.upgrade()).filter(|l| l.peer == id && l.address.ip() != now && !cable::over(l.address.ip())).collect();
            old.iter().for_each(|l| l.close());
        };
        let theirs = links.clone();
        // Otherwise it would take ten seconds to notice.
        let gone = move |c: Cable| {
            let old: Vec<_> = theirs.lock().unwrap().iter().filter_map(|l| l.upgrade()).filter(|l| c.reaches(l.address.ip())).collect();
            old.iter().for_each(|l| l.close());
        };
        let discovery = if config.discover { Discovery::start(me.id, config.name.clone(), config.kind.clone(), address.port(), moved, gone).ok() } else { None };
        let inner = Arc::new(Inner {
            secure: Secure::new(&me)?,
            peers: Peers::open(&config.folder),
            board: Board::default(),
            sessions: Mutex::default(),
            active: Mutex::default(),
            jobs: Mutex::default(),
            changeable: Mutex::new((config.name.clone(), config.target.clone())),
            discovery,
            stop: AtomicBool::new(false),
            strangers: AtomicUsize::new(0),
            links,
            direct: Mutex::default(),
            offers: Mutex::default(),
            me,
            config,
        });
        let node = Node { inner: inner.clone(), address };
        node.unfinished();
        thread::spawn(move || {
            crate::store::clean(&inner.target(), Duration::from_secs(14 * 24 * 3600));
            for socket in door.incoming() {
                if inner.stop.load(SeqCst) {
                    return;
                }
                let Ok(socket) = socket else {
                    thread::sleep(Duration::from_millis(50));
                    continue;
                };
                // Someone who only opens connections must not use up our memory.
                if inner.strangers.load(SeqCst) >= 128 {
                    continue;
                }
                inner.strangers.fetch_add(1, SeqCst);
                let node = inner.clone();
                thread::spawn(move || drop(greet(&node, socket)));
            }
        });
        Ok(node)
    }

    pub fn id(&self) -> DeviceId {
        self.inner.me.id
    }
    pub fn port(&self) -> u16 {
        self.address.port()
    }
    pub fn board(&self) -> &Board {
        &self.inner.board
    }
    pub fn peers(&self) -> &Peers {
        &self.inner.peers
    }
    pub fn name(&self) -> String {
        self.inner.name()
    }
    pub fn target(&self) -> PathBuf {
        self.inner.target()
    }
    pub fn set_name(&self, name: &str) {
        self.inner.changeable.lock().unwrap().0 = name.into();
        if let Some(d) = &self.inner.discovery {
            d.set_name(name);
        }
    }
    pub fn set_target(&self, target: PathBuf) {
        self.inner.changeable.lock().unwrap().1 = target;
    }
    /// Devices that can be seen now.
    pub fn found(&self) -> Vec<Found> {
        self.inner.discovery.as_ref().map(|d| d.found()).unwrap_or_default()
    }

    /// Devices at the other end of a USB cable.
    pub fn cabled(&self) -> Vec<Found> {
        self.inner.discovery.as_ref().map(|d| d.cabled()).unwrap_or_default()
    }

    /// Sends the picks to all targets at the same time. Also returns what had to be left out.
    pub fn send(&self, picks: &[Pick], targets: Vec<Target>) -> Result<(Vec<Arc<Transfer>>, Vec<String>)> {
        let (sources, left_out) = collect(picks);
        if sources.is_empty() || targets.is_empty() {
            return Err(Error::Protocol("there is nothing to send".into()));
        }
        if sources.len() > MAX_FILES {
            return Err(Error::Protocol(format!("{} files are too many for one transfer", sources.len())));
        }
        let id: TransferId = random();
        let job = Job { id, sources, ended: vec![false; targets.len()], targets };
        let name = id.iter().map(|b| format!("{b:02x}")).collect::<String>();
        let file = Arc::new(JobFile { path: self.inner.config.folder.join("jobs").join(name + ".json"), job: Mutex::new(job) });
        file.save()?;
        let count = file.job.lock().unwrap().targets.len();
        let started = (0..count).map(|i| self.add(&file, i)).collect::<Vec<_>>();
        started.iter().enumerate().for_each(|(i, t)| self.run(&file, i, t));
        Ok((started, left_out))
    }

    fn add(&self, file: &Arc<JobFile>, index: usize) -> Arc<Transfer> {
        let job = file.job.lock().unwrap();
        let (key, target) = (job.key(index), &job.targets[index]);
        let transfer = Transfer::new(key.clone(), true, target.name.clone());
        transfer.edit(|v| (v.peer, v.address, v.cable) = (target.id, Some(target.address), target.cable));
        transfer.list(job.sources.iter().map(|s| (s.path.clone(), s.size, s.folder)));
        self.inner.board.add(transfer.clone());
        self.inner.jobs.lock().unwrap().insert(key, (file.clone(), index));
        transfer
    }

    fn run(&self, file: &Arc<JobFile>, index: usize, transfer: &Arc<Transfer>) {
        let (node, file, transfer) = (self.inner.clone(), file.clone(), transfer.clone());
        transfer.set(State::Connecting);
        thread::spawn(move || send::run(node, file, index, transfer));
    }

    /// Goes on with a transfer that had stopped, from where it was.
    pub fn carry_on(&self, key: &str) -> Result<()> {
        let transfer = self.inner.board.get(key).ok_or(Error::Closed)?;
        let (file, index) = self.inner.jobs.lock().unwrap().get(key).cloned().ok_or(Error::Closed)?;
        if !matches!(transfer.view().state, State::Stopped { can_continue: true, .. }) {
            return Err(Error::Protocol("this transfer cannot be continued".into()));
        }
        {
            // By the cable if it is there again, else by whatever way there is.
            let mut job = file.job.lock().unwrap();
            let t = &mut job.targets[index];
            cable::forget();
            if t.cable && t.id.and_then(|id| self.inner.on_cable(&id)).is_none() && !cable::over(t.address.ip()) {
                t.cable = false;
                t.address = t.id.and_then(|id| self.inner.peers.get(&id)?.address).unwrap_or(t.address);
                transfer.edit(|v| (v.address, v.cable) = (Some(t.address), false));
            }
        }
        self.run(&file, index, &transfer);
        Ok(())
    }

    /// Takes a transfer off the list. An unfinished one is given up.
    pub fn forget(&self, key: &str) {
        if let Some(t) = self.inner.board.get(key) {
            let _ = t.cancel();
        }
        self.inner.board.remove(key);
        if let Some((file, index)) = self.inner.jobs.lock().unwrap().remove(key) {
            let mut job = file.job.lock().unwrap();
            job.ended[index] = true;
            if job.ended.iter().all(|e| *e) {
                let _ = std::fs::remove_file(&file.path);
            }
        }
    }

    /// This device is in another network now. Every running transfer connects again at once, by the new way,
    /// instead of waiting until the old one is found to be dead.
    pub fn network_changed(&self) {
        // Said in another network. Whoever still offers one can be asked again.
        self.inner.offers.lock().unwrap().clear();
        if let Some(d) = &self.inner.discovery {
            d.again();
        }
        // A cable does not care which Wi-Fi this device is in.
        let links: Vec<_> = self.inner.links.lock().unwrap().iter().filter_map(|l| l.upgrade()).filter(|l| !cable::over(l.address.ip())).collect();
        links.iter().for_each(|l| l.close());
    }

    /// This device is in one more network, or in one less.
    pub fn look_again(&self) {
        if let Some(d) = &self.inner.discovery {
            d.ask();
        }
    }

    /// Tells every known device nearby that this one makes a network of its own, also those that appear later.
    /// `None` ends it. Strangers are never told.
    pub fn offer_direct(&self, network: Option<(String, String)>) {
        let before = {
            let mut direct = self.inner.direct.lock().unwrap();
            let same = matches!((&*direct, &network), (Some(a), Some(b)) if a.0 == b.0 && a.1 == b.1);
            if same {
                return;
            }
            std::mem::replace(&mut *direct, network.map(|(n, p)| (n, p, HashSet::new())))
        };
        let node = self.inner.clone();
        thread::spawn(move || {
            if let Some((_, _, told)) = before {
                for id in told {
                    let _ = node.locate(&id).map(|a| send::tell_direct(&node, a, id, "", ""));
                }
            }
            while !node.stop.load(SeqCst) {
                let Some((network, password, told)) = node.direct.lock().unwrap().clone() else { return };
                for f in node.discovery.iter().flat_map(|d| d.found()).filter(|f| !told.contains(&f.id) && node.peers.get(&f.id).is_some()) {
                    if send::tell_direct(&node, f.address, f.id, &network, &password).is_ok()
                        && let Some(d) = &mut *node.direct.lock().unwrap()
                    {
                        d.2.insert(f.id);
                    }
                }
                thread::sleep(Duration::from_secs(1));
            }
        });
    }

    /// Networks that known phones make now.
    pub fn direct_offers(&self) -> Vec<(DeviceId, DirectOffer)> {
        self.inner.offers.lock().unwrap().iter().map(|(id, o)| (*id, o.clone())).collect()
    }

    /// Puts jobs from before a restart on the board.
    fn unfinished(&self) {
        for entry in std::fs::read_dir(self.inner.config.folder.join("jobs")).into_iter().flatten().flatten() {
            let path = entry.path();
            let Some(job) = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice::<Job>(&b).ok()) else { continue };
            let open: Vec<usize> = (0..job.targets.len()).filter(|i| !job.ended.get(*i).copied().unwrap_or(true)).collect();
            let file = Arc::new(JobFile { path, job: Mutex::new(job) });
            for i in open {
                self.add(&file, i).stop("Not finished yet", true);
            }
        }
    }

    /// Breaks every connection and stops listening. Unfinished transfers can be continued later.
    pub fn stop(&self) {
        if self.inner.stop.swap(true, SeqCst) {
            return;
        }
        if let Some(d) = &self.inner.discovery {
            d.stop();
        }
        let _ = TcpStream::connect_timeout(&SocketAddr::from(([127, 0, 0, 1], self.port())), Duration::from_millis(300));
        for t in self.inner.board.all() {
            t.connect_buttons(None);
        }
        self.inner.links.lock().unwrap().drain(..).filter_map(|l| l.upgrade()).for_each(|l| l.close());
    }
}

impl Drop for Node {
    fn drop(&mut self) {
        self.stop();
    }
}

fn greet(node: &Arc<Inner>, socket: TcpStream) -> Result<()> {
    let link = node.secure.accept(socket, Duration::from_secs(10)).and_then(|l| l.set_patience(Some(node.config.silence)).map(|_| Arc::new(l)));
    let first = link.and_then(|l| l.hear().map(|m| (l, m)));
    node.strangers.fetch_sub(1, SeqCst);
    let (link, first) = first?;
    node.track(&link);
    if node.stop.load(SeqCst) {
        return Ok(());
    }
    let result = match first {
        Msg::Hello { version, name } if agree(version).is_ok() => receive::control(node, link.clone(), clean_name(&name)),
        // Shown there as it is.
        Msg::Hello { .. } => link.say(&Msg::Broken("This DaddyFiles is too old for the other device. Update it in the settings.".into())),
        Msg::Data { token } => receive::data(node, link.clone(), token),
        _ => Ok(()),
    };
    link.close();
    result
}

/// Names of devices are shown on the screen, so they are kept short and on one line.
pub(crate) fn clean_name(name: &str) -> String {
    let s: String = name.chars().filter(|c| !c.is_control()).take(40).collect();
    if s.trim().is_empty() { "Unknown device".into() } else { s.trim().into() }
}

/// Listens to a control connection and keeps it alive, until it is dropped or the connection ends.
pub(crate) struct Watch(Arc<Link>, #[allow(dead_code)] Sender<()>);

pub(crate) fn watch(link: &Arc<Link>, to: &Sender<Input>, silence: Duration) -> Watch {
    let (alive, ended) = channel();
    let (l, to) = (link.clone(), to.clone());
    let _ = link.set_patience(Some(silence));
    thread::spawn(move || {
        loop {
            match l.hear() {
                Ok(Msg::Ping) => {}
                Ok(m) => {
                    if to.send(Input::Said(m)).is_err() {
                        break;
                    }
                }
                Err(e) => {
                    // Wakes whoever is stuck in sending to a device that is no longer there.
                    l.close();
                    // An error of the line is not an error of our disk.
                    let _ = to.send(Input::Lost(if matches!(e, Error::Silent) { e } else { Error::Closed }));
                    break;
                }
            }
        }
    });
    let l = link.clone();
    thread::spawn(move || {
        while ended.recv_timeout(silence / 4) == Err(std::sync::mpsc::RecvTimeoutError::Timeout) {
            if l.say(&Msg::Ping).is_err() {
                break;
            }
        }
    });
    Watch(link.clone(), alive)
}

impl Drop for Watch {
    fn drop(&mut self) {
        self.0.close();
    }
}
