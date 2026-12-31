//! Whole transfers between real nodes, through a network that misbehaves on request.

use daddyfiles_core::wire::{CHUNK, ChunkHead, FileMeta, Msg, VERSION, compare_code};
use daddyfiles_core::{Config, Node, Pick, State, Target, Transfer};
use std::collections::BTreeMap;
use std::fs;
use std::io::{Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tempfile::TempDir;

struct Device {
    dir: TempDir,
    node: Option<Arc<Node>>,
    codes: Arc<Mutex<Vec<String>>>,
    name: String,
    silence: Duration,
}

impl Device {
    fn new(name: &str) -> Self {
        Self::patient(name, Duration::from_millis(1500))
    }

    fn patient(name: &str, silence: Duration) -> Self {
        let mut d = Device { dir: tempfile::tempdir().unwrap(), node: None, codes: Default::default(), name: name.into(), silence };
        d.start(true);
        d
    }

    /// `yes`: a person who agrees to everything sits in front of it.
    fn start(&mut self, yes: bool) {
        let mut c = Config::new(self.dir.path().join("private"), self.inbox(), &self.name);
        (c.port, c.discover, c.silence, c.give_up) = (0, false, self.silence, Duration::from_secs(20));
        let node = Arc::new(Node::start(c).unwrap());
        if yes {
            let (weak, codes) = (Arc::downgrade(&node), self.codes.clone());
            thread::spawn(move || {
                while let Some(n) = weak.upgrade() {
                    for t in n.board().all() {
                        let v = t.view();
                        if matches!(v.state, State::Asking | State::Compare) {
                            codes.lock().unwrap().extend(v.code);
                            let _ = t.answer(true);
                        }
                    }
                    drop(n);
                    thread::sleep(Duration::from_millis(20));
                }
            });
        }
        self.node = Some(node);
    }

    fn crash(&mut self) {
        self.node.take().unwrap().stop();
        thread::sleep(Duration::from_millis(200));
    }

    fn node(&self) -> &Node {
        self.node.as_ref().unwrap()
    }
    fn inbox(&self) -> PathBuf {
        self.dir.path().join("inbox")
    }
    fn at(&self) -> Target {
        self.through(SocketAddr::from(([127, 0, 0, 1], self.node().port())))
    }
    fn through(&self, address: SocketAddr) -> Target {
        Target { name: self.name.clone(), address, id: None, scanned: false, cable: false, stay: false }
    }
}

/// A network between two devices: it can be slow, and it can break.
struct Net {
    address: SocketAddr,
    to: Arc<Mutex<SocketAddr>>,
    live: Arc<Mutex<Vec<TcpStream>>>,
    carried: Arc<AtomicU64>,
    down: Arc<AtomicBool>,
}

impl Net {
    fn new(to: &Device, bytes_a_second: u64) -> Self {
        let door = TcpListener::bind("127.0.0.1:0").unwrap();
        let net = Net { address: door.local_addr().unwrap(), to: Arc::new(Mutex::new(to.at().address)), live: Default::default(), carried: Default::default(), down: Default::default() };
        let (to, live, carried, down) = (net.to.clone(), net.live.clone(), net.carried.clone(), net.down.clone());
        let free_at = Arc::new(Mutex::new(Instant::now()));
        thread::spawn(move || {
            for a in door.incoming() {
                let a = a.unwrap();
                if down.load(SeqCst) {
                    continue;
                }
                let Ok(b) = TcpStream::connect(*to.lock().unwrap()) else { continue };
                live.lock().unwrap().extend([a.try_clone().unwrap(), b.try_clone().unwrap()]);
                for (mut from, mut to, counted) in [(a.try_clone().unwrap(), b.try_clone().unwrap(), true), (b, a, false)] {
                    let (carried, free_at) = (carried.clone(), free_at.clone());
                    thread::spawn(move || {
                        let mut buf = vec![0; 64 * 1024];
                        while let Ok(n @ 1..) = from.read(&mut buf) {
                            if counted {
                                carried.fetch_add(n as u64, SeqCst);
                                let due = {
                                    let mut free_at = free_at.lock().unwrap();
                                    *free_at = (*free_at).max(Instant::now()) + Duration::from_secs_f64(n as f64 / bytes_a_second as f64);
                                    *free_at
                                };
                                thread::sleep(due.saturating_duration_since(Instant::now()));
                            }
                            if to.write_all(&buf[..n]).is_err() {
                                break;
                            }
                        }
                        let _ = to.shutdown(Shutdown::Both);
                        let _ = from.shutdown(Shutdown::Both);
                    });
                }
            }
        });
        net
    }
    fn cut(&self) {
        self.live.lock().unwrap().drain(..).for_each(|s| drop(s.shutdown(Shutdown::Both)));
    }
}

const FAST: u64 = 1 << 40;
const MB: usize = 1 << 20;

fn bytes(len: usize, seed: u64) -> Vec<u8> {
    let mut out = vec![0; len];
    blake3::Hasher::new().update(&seed.to_le_bytes()).finalize_xof().fill(&mut out);
    out
}

fn folder(files: &[(&str, usize)]) -> TempDir {
    let dir = tempfile::tempdir().unwrap();
    for (i, (name, len)) in files.iter().enumerate() {
        let path = dir.path().join("trip").join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, bytes(*len, i as u64)).unwrap();
    }
    dir
}

/// Every file with its hash. Unfinished work is not counted.
fn tree(root: &Path) -> BTreeMap<String, String> {
    fn walk(at: &Path, root: &Path, out: &mut BTreeMap<String, String>) {
        for e in fs::read_dir(at).unwrap().flatten().filter(|e| e.file_name() != ".daddyfiles") {
            let name = e.path().strip_prefix(root).unwrap().to_string_lossy().replace('\\', "/");
            if e.path().is_dir() {
                out.insert(name + "/", String::new());
                walk(&e.path(), root, out);
            } else {
                out.insert(name, blake3::hash(&fs::read(e.path()).unwrap()).to_string());
            }
        }
    }
    let mut out = BTreeMap::new();
    if root.exists() {
        walk(root, root, &mut out);
    }
    out
}

fn until(what: &str, seconds: u64, mut f: impl FnMut() -> bool) {
    let start = Instant::now();
    while !f() {
        assert!(start.elapsed() < Duration::from_secs(seconds), "still not: {what}");
        thread::sleep(Duration::from_millis(5));
    }
}

fn finished(t: &Transfer) {
    until("done", 40, || match t.view().state {
        State::Done => true,
        State::Stopped { why, .. } => panic!("stopped: {why}"),
        _ => false,
    });
    let v = t.view();
    assert_eq!((v.done, v.files_done, v.failed.len()), (v.total, v.files, 0));
}

fn send(from: &Device, dir: &TempDir, to: Vec<Target>) -> Vec<Arc<Transfer>> {
    let (t, left_out) = from.node().send(&[Pick::from(dir.path().join("trip"))], to).unwrap();
    assert!(left_out.is_empty());
    t
}

#[test]
fn three_devices_at_once_get_identical_files() {
    let mut files: Vec<(String, usize)> = (0..600).map(|i| (format!("small/{}/{i}.txt", i % 7), i * 13)).collect();
    files.extend([("film.mp4".into(), 23 * MB + 77), ("ছবি/সূর্য.jpg".into(), 2 * MB), ("empty".into(), 0)]);
    let dir = folder(&files.iter().map(|f| (&f.0[..], f.1)).collect::<Vec<_>>());
    fs::create_dir(dir.path().join("trip/nothing in here")).unwrap();
    let me = Device::new("me");
    let others = ["a", "b", "c"].map(Device::new);
    let sent = send(&me, &dir, others.iter().map(Device::at).collect());
    sent.iter().for_each(|t| finished(t));
    for o in &others {
        assert_eq!(tree(&o.inbox()), tree(dir.path()));
        until("both saw a number", 2, || !o.codes.lock().unwrap().is_empty());
        assert!(me.codes.lock().unwrap().contains(&o.codes.lock().unwrap()[0]));
        assert!(!fs::read_dir(o.inbox().join(".daddyfiles")).unwrap().flatten().any(|e| e.path().join("journal").exists()));
    }
    let time = |p: PathBuf| fs::metadata(p).unwrap().modified().unwrap();
    assert_eq!(time(others[0].inbox().join("trip/film.mp4")), time(dir.path().join("trip/film.mp4")));
    assert!(fs::read_dir(me.dir.path().join("private/jobs")).unwrap().next().is_none());
    // The port that someone called from is not one where it can be called.
    let remembered = others[0].node().peers().get(&me.node().id()).unwrap().address.unwrap();
    assert_eq!(remembered.port(), daddyfiles_core::node::PORT);
}

#[test]
fn a_line_that_breaks_again_and_again_loses_nothing() {
    let dir = folder(&[("a.bin", 40 * MB + 3), ("b.bin", 9 * MB), ("c.txt", 100)]);
    let (me, you) = (Device::new("me"), Device::new("you"));
    let net = Net::new(&you, 30 * MB as u64);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    for i in 1..=5 {
        until("some progress", 20, || t.view().done > i * 7 * MB as u64);
        net.cut();
    }
    finished(t);
    assert_eq!(tree(&you.inbox()), tree(dir.path()));
    // Only what was on its way may be sent twice, not everything from the start.
    let (carried, total) = (net.carried.load(SeqCst), t.view().total);
    assert!(carried < total + 5 * 14 * MB as u64, "{carried} for {total}");
}

#[test]
fn a_broken_device_does_not_disturb_the_others() {
    let dir = folder(&[("a.bin", 30 * MB)]);
    let (me, good, bad) = (Device::new("me"), Device::new("good"), Device::new("bad"));
    let (fast, slow) = (Net::new(&good, 60 * MB as u64), Net::new(&bad, 10 * MB as u64));
    let t = send(&me, &dir, vec![bad.through(slow.address), good.through(fast.address)]);
    until("some progress", 10, || t[0].view().done > 0);
    slow.down.store(true, SeqCst);
    slow.cut();
    finished(&t[1]);
    assert_eq!(tree(&good.inbox()), tree(dir.path()));
    assert_eq!(t[0].view().state, State::Reconnecting);
    assert!(tree(&bad.inbox()).keys().all(|k| k.ends_with('/')), "no half file under its real name");
    slow.down.store(false, SeqCst);
    finished(&t[0]);
    assert_eq!(tree(&bad.inbox()), tree(dir.path()));
}

#[test]
fn both_apps_may_be_closed_in_the_middle() {
    let dir = folder(&[("a.bin", 30 * MB), ("b.bin", 5 * MB)]);
    let (mut me, mut you) = (Device::new("me"), Device::new("you"));
    let net = Net::new(&you, 25 * MB as u64);
    let t = send(&me, &dir, vec![you.through(net.address)]).remove(0);
    until("some progress", 10, || t.view().done > 8 * MB as u64);
    you.crash();
    until("noticed", 10, || t.view().state == State::Reconnecting);
    // Nobody presses anything: what was accepted before needs no second yes.
    you.start(false);
    *net.to.lock().unwrap() = you.at().address;
    let before = t.view().done;
    until("more progress", 15, || t.view().done > before + 6 * MB as u64);
    me.crash();
    let (key, had) = (t.view().key, net.carried.load(SeqCst));
    drop(t);
    me.start(false);
    let t = me.node().board().get(&key).expect("the job is still known");
    assert!(matches!(t.view().state, State::Stopped { can_continue: true, .. }));
    me.node().carry_on(&key).unwrap();
    finished(&t);
    assert_eq!(tree(&you.inbox()), tree(dir.path()));
    assert!(net.carried.load(SeqCst) - had < 26 * MB as u64, "it started from the beginning");
}

#[test]
fn a_change_of_network_costs_only_a_moment() {
    let dir = folder(&[("a.bin", 30 * MB)]);
    let silence = Duration::from_secs(12);
    let (me, you) = (Device::patient("me", silence), Device::patient("you", silence));
    let net = Net::new(&you, 20 * MB as u64);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    for (i, node) in [me.node(), you.node()].iter().enumerate() {
        until("some progress", 10, || t.view().done > (4 + i as u64 * 8) * MB as u64);
        node.network_changed();
        let (start, had) = (Instant::now(), t.view().done);
        until("going on", 10, || t.view().state == State::Moving && t.view().done > had + 2 * MB as u64);
        // Much less than the silence after which a line counts as dead.
        assert!(start.elapsed() < silence / 3, "{:?}", start.elapsed());
    }
    finished(t);
    assert_eq!(tree(&you.inbox()), tree(dir.path()));
}

/// Who sends chooses the way, and the other one must not look for another.
#[test]
fn the_chosen_network_is_known_to_both() {
    let (a, b, c) = (Device::new("a"), Device::new("b"), Device::new("c"));
    let dir = folder(&[("x", 3 * MB)]);
    let sent = send(&a, &dir, vec![Target { stay: true, ..b.at() }, c.at()]);
    sent.iter().for_each(|t| finished(t));
    let stays = |t: &Transfer| t.view().stay;
    assert_eq!((stays(&sent[0]), stays(&sent[1])), (true, false));
    assert_eq!((stays(&b.node().board().all()[0]), stays(&c.node().board().all()[0])), (true, false));
}

#[test]
fn only_known_devices_can_offer_their_network() {
    let you = Device::new("you");
    let offer = |link: &daddyfiles_core::link::Link| {
        link.say(&Msg::Direct { network: "DIRECT-xy".into(), password: "12345678".into() }).unwrap();
        link.hear().unwrap();
    };
    let (link, secure, me) = by_hand(&you);
    offer(&link);
    assert!(you.node().direct_offers().is_empty(), "a stranger was believed");
    you.node().peers().put(me.id, daddyfiles_core::Peer { name: "phone".into(), auto_accept: false, address: None }).unwrap();
    let link = secure.connect(you.at().address, Duration::from_secs(3)).unwrap();
    link.say(&Msg::Hello { version: VERSION, name: "by hand".into() }).unwrap();
    link.hear().unwrap();
    compare_code(&link, &me.id, true).unwrap();
    offer(&link);
    assert_eq!(you.node().direct_offers()[0].1.network, "DIRECT-xy");
}

#[test]
fn a_silent_line_is_noticed() {
    let dir = folder(&[("a.bin", 20 * MB)]);
    let (me, you) = (Device::new("me"), Device::new("you"));
    // Slower than one byte: after a while everything hangs, without any connection being closed.
    let net = Net::new(&you, 15 * MB as u64);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    until("some progress", 10, || t.view().done > 3 * MB as u64);
    let hung = TcpListener::bind("127.0.0.1:0").unwrap();
    *net.to.lock().unwrap() = hung.local_addr().unwrap();
    net.cut();
    thread::sleep(Duration::from_secs(4));
    assert_eq!(t.view().state, State::Reconnecting);
    *net.to.lock().unwrap() = you.at().address;
    net.cut();
    finished(t);
    assert_eq!(tree(&you.inbox()), tree(dir.path()));
}

#[test]
fn a_file_that_changes_meanwhile_is_reported_and_the_rest_arrives() {
    let dir = folder(&[("a.bin", 6 * MB), ("log.bin", 30 * MB), ("z.txt", 50)]);
    let (me, you) = (Device::new("me"), Device::new("you"));
    let net = Net::new(&you, 20 * MB as u64);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    until("in the second file", 10, || t.view().done > 12 * MB as u64);
    fs::OpenOptions::new().append(true).open(dir.path().join("trip/log.bin")).unwrap().write_all(b"one more line").unwrap();
    until("done", 20, || t.view().state == State::Done);
    let failed = t.view().failed;
    assert_eq!(failed.len(), 1);
    assert!(failed[0].0 == "trip/log.bin" && failed[0].1.contains("changed"), "{failed:?}");
    let got = tree(&you.inbox());
    assert_eq!(got.keys().collect::<Vec<_>>(), ["trip/", "trip/a.bin", "trip/z.txt"]);
    assert_eq!(got["trip/a.bin"], tree(dir.path())["trip/a.bin"]);
}

#[test]
fn pause_holds_and_cancel_cleans_up() {
    let dir = folder(&[("a.bin", 40 * MB)]);
    let (me, you) = (Device::new("me"), Device::new("you"));
    let net = Net::new(&you, 20 * MB as u64);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    until("some progress", 10, || t.view().done > 2 * MB as u64);
    t.pause(true).unwrap();
    until("paused", 2, || t.view().state == State::Paused);
    thread::sleep(Duration::from_millis(1200));
    let held = t.view().done;
    // Longer than the silence that counts as a dead line.
    thread::sleep(Duration::from_millis(2000));
    assert_eq!((t.view().done, t.view().state), (held, State::Paused));
    let theirs = &you.node().board().all()[0];
    assert_eq!(theirs.view().state, State::Paused);
    theirs.pause(false).unwrap();
    until("moving again", 5, || t.view().done > held);
    t.cancel().unwrap();
    until("both know", 5, || matches!(theirs.view().state, State::Stopped { .. }) && matches!(t.view().state, State::Stopped { .. }));
    assert!(!fs::read_dir(you.inbox().join(".daddyfiles")).unwrap().flatten().any(|e| e.path().join("journal").exists()));
    assert!(tree(&you.inbox()).keys().all(|k| k.ends_with('/')));
}

#[test]
fn nothing_moves_without_a_yes() {
    let dir = folder(&[("a.bin", MB)]);
    let (me, mut you) = (Device::new("me"), Device::new("you"));
    you.crash();
    you.start(false);
    let t = &send(&me, &dir, vec![you.at()])[0];
    until("asked", 5, || you.node().board().all().iter().any(|t| t.view().state == State::Asking));
    let theirs = &you.node().board().all()[0];
    let asked = theirs.view();
    assert_eq!((asked.total, asked.files, asked.name.as_str()), (MB as u64, 1, "me"));
    thread::sleep(Duration::from_secs(2));
    assert_eq!((t.view().done, tree(&you.inbox()).len()), (0, 0));
    theirs.answer(false).unwrap();
    until("told", 5, || matches!(t.view().state, State::Stopped { refusal: Some(_), .. }));
    assert!(tree(&you.inbox()).is_empty());
}

#[test]
fn a_slow_answer_does_not_use_up_the_patience() {
    let dir = folder(&[("a.bin", MB)]);
    let mut me = Device::new("me");
    me.crash();
    // Gives up after two seconds, much less than the person needs.
    let mut c = Config::new(me.dir.path().join("private"), me.inbox(), "me");
    (c.port, c.discover, c.silence, c.give_up) = (0, false, Duration::from_millis(800), Duration::from_secs(2));
    me.node = Some(Arc::new(Node::start(c).unwrap()));
    let mut you = Device::new("you");
    you.crash();
    you.start(false);
    let net = Net::new(&you, FAST);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    until("compare", 5, || t.view().state == State::Compare);
    t.answer(true).unwrap();
    thread::sleep(Duration::from_secs(3));
    net.cut();
    until("done after asking again", 10, || {
        assert!(!matches!(t.view().state, State::Stopped { .. }), "it gave up at once");
        // Both people answer whatever they are asked.
        for t in you.node().board().all().iter().chain([t]).filter(|t| matches!(t.view().state, State::Asking | State::Compare)) {
            let _ = t.answer(true);
        }
        t.view().state == State::Done
    });
    finished(t);
}

#[test]
fn an_unconfirmed_sender_sends_nothing() {
    let dir = folder(&[("secret.bin", MB)]);
    let (mut me, you) = (Device::new("me"), Device::new("you"));
    me.crash();
    me.start(false);
    let net = Net::new(&you, FAST);
    let t = &send(&me, &dir, vec![you.through(net.address)])[0];
    until("compare", 5, || t.view().state == State::Compare && t.view().code.is_some());
    // The other side has said yes long ago. Without our own yes not a byte of the file may leave.
    thread::sleep(Duration::from_millis(1000));
    assert!(net.carried.load(SeqCst) < 20_000);
    t.answer(true).unwrap();
    finished(t);
}

/// A sender made by hand, to do what the real one never does.
fn by_hand(you: &Device) -> (Arc<daddyfiles_core::link::Link>, daddyfiles_core::link::Secure, daddyfiles_core::identity::Identity) {
    let me = daddyfiles_core::identity::Identity::create().unwrap();
    let secure = daddyfiles_core::link::Secure::new(&me).unwrap();
    let link = Arc::new(secure.connect(you.at().address, Duration::from_secs(3)).unwrap());
    link.say(&Msg::Hello { version: VERSION, name: "by hand".into() }).unwrap();
    link.hear().unwrap();
    compare_code(&link, &me.id, true).unwrap();
    (link, secure, me)
}

fn next(link: &daddyfiles_core::link::Link) -> Msg {
    loop {
        match link.hear().unwrap() {
            Msg::Ping | Msg::Progress { .. } => link.say(&Msg::Ping).unwrap(),
            m => return m,
        }
    }
}

#[test]
fn a_damaged_chunk_is_asked_for_again_and_a_lost_goodbye_costs_nothing() {
    let you = Device::new("you");
    let data = bytes(2 * MB, 9);
    let files = vec![FileMeta { path: "x.bin".into(), size: data.len() as u64, changed: 1, folder: false }];
    let (link, secure, me) = by_hand(&you);
    link.say(&Msg::Offer { id: [3; 16], files: files.clone() }).unwrap();
    let Msg::Accept { token, .. } = next(&link) else { panic!() };
    let line = secure.connect(you.at().address, Duration::from_secs(3)).unwrap();
    line.say(&Msg::Data { token }).unwrap();
    let put = |chunk: u32, broken: bool| {
        let mut body = data[chunk as usize * CHUNK as usize..][..CHUNK as usize].to_vec();
        let mut head = Vec::new();
        ChunkHead { file: 0, chunk, len: body.len() as u32, hash: *blake3::hash(&body).as_bytes() }.write(&mut head);
        if broken {
            body[70_000] ^= 1;
        }
        line.send(&[&head, &body]).unwrap();
    };
    put(1, false);
    put(0, true);
    assert_eq!(next(&link), Msg::Again { file: 0, chunk: 0 });
    assert!(tree(&you.inbox()).is_empty());
    put(0, false);
    // We leave before hearing the last message, come back, and must not have to send anything.
    until("saved", 5, || !tree(&you.inbox()).is_empty());
    link.close();
    line.close();
    let link = secure.connect(you.at().address, Duration::from_secs(3)).unwrap();
    link.say(&Msg::Hello { version: VERSION, name: "by hand".into() }).unwrap();
    link.hear().unwrap();
    compare_code(&link, &me.id, true).unwrap();
    link.say(&Msg::Offer { id: [3; 16], files }).unwrap();
    assert_eq!(next(&link), Msg::Complete { failed: vec![] });
    assert_eq!(fs::read(you.inbox().join("x.bin")).unwrap(), data);
    assert_eq!(tree(&you.inbox()).len(), 1);
}

#[test]
fn a_hostile_sender_gets_nowhere() {
    let you = Device::new("you");
    for path in ["../../evil", "/", "a/../../b"] {
        let (link, ..) = by_hand(&you);
        link.say(&Msg::Offer { id: [4; 16], files: vec![FileMeta { path: path.into(), size: 1, changed: 1, folder: false }] }).unwrap();
        assert!(link.hear().is_err(), "{path}");
    }
    // Knowing neither the key nor the token of an accepted transfer.
    let (_, secure, _) = by_hand(&you);
    let line = secure.connect(you.at().address, Duration::from_secs(3)).unwrap();
    line.say(&Msg::Data { token: [0; 32] }).unwrap();
    assert!(line.receive(&mut [0; 1]).is_err());
    // Not even speaking our language.
    let mut raw = TcpStream::connect(you.at().address).unwrap();
    raw.write_all(b"GET / HTTP/1.1\r\n\r\n").unwrap();
    let _ = raw.read(&mut [0; 100]);
    // And it still works for others.
    let dir = folder(&[("a", 10)]);
    let me = Device::new("me");
    finished(&send(&me, &dir, vec![you.at()])[0]);
}
