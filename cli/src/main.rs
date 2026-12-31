//! `dfiles`: sends and receives from a terminal, and measures speed.

use daddyfiles_core::{Config, Node, Pick, State, Target, Transfer};
use std::io::Write;
use std::net::{SocketAddr, ToSocketAddrs};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

const HELP: &str = "dfiles receive [--to FOLDER] [--yes]
dfiles find
dfiles join NETWORK/PASSWORD [--seconds 30]
dfiles send FILE... --to ADDRESS|NAME [--to ...] [--yes] [--via NETWORK/PASSWORD]
dfiles unfinished
dfiles bench [--mb 2000] [--small 5000] [--devices 1]

Options for all: --home FOLDER, --name NAME, --port N, --streams N
--local  can be reached only from this computer
--yes  accepts without asking, also numbers that nobody compared. For tests only.";

type Outcome = Result<(), Box<dyn std::error::Error>>;

#[derive(Default)]
struct Args {
    words: Vec<String>,
    to: Vec<String>,
    options: Vec<(String, String)>,
    yes: bool,
    local: bool,
}

impl Args {
    fn read() -> Result<Self, String> {
        let mut a = Args::default();
        let mut it = std::env::args().skip(1);
        while let Some(w) = it.next() {
            match w.strip_prefix("--") {
                Some("yes") => a.yes = true,
                Some("local") => a.local = true,
                Some(name) => {
                    let value = it.next().ok_or(format!("--{name} needs a value"))?;
                    if name == "to" { a.to.push(value) } else { a.options.push((name.into(), value)) }
                }
                None => a.words.push(w),
            }
        }
        Ok(a)
    }
    fn get(&self, name: &str) -> Option<&str> {
        self.options.iter().rev().find(|o| o.0 == name).map(|o| &o.1[..])
    }
    fn number(&self, name: &str, or: usize) -> Result<usize, String> {
        self.get(name).map_or(Ok(or), |v| v.parse().map_err(|_| format!("--{name} needs a number")))
    }
}

/// For whoever makes the releases. See `release.ps1`.
fn updates(what: &str, words: &[String]) -> Outcome {
    use ring::signature::{Ed25519KeyPair, KeyPair};
    let hex = |b: &[u8]| b.iter().map(|b| format!("{b:02x}")).collect::<String>();
    match (what, words) {
        ("update-key", [secret, public]) => {
            if std::path::Path::new(secret).exists() {
                return Err(format!("{secret} is there already. Without it nobody who has the app would get an update any more, so it is left alone.").into());
            }
            let made = Ed25519KeyPair::generate_pkcs8(&ring::rand::SystemRandom::new()).map_err(|_| "no key could be made")?;
            let pair = Ed25519KeyPair::from_pkcs8(made.as_ref()).map_err(|_| "no key could be made")?;
            std::fs::write(secret, made.as_ref())?;
            std::fs::write(public, hex(pair.public_key().as_ref()))?;
        }
        ("update-sign", [secret, text, signature]) => {
            let pair = Ed25519KeyPair::from_pkcs8(&std::fs::read(secret)?).map_err(|_| format!("{secret} is not a key for updates"))?;
            std::fs::write(signature, hex(pair.sign(&std::fs::read(text)?).as_ref()))?;
        }
        // Exactly what the apps will do with it.
        ("update-check", [text, signature, have]) => match api::update::check(&std::fs::read_to_string(text)?, &std::fs::read_to_string(signature)?, have)? {
            Some(u) => println!("{} is a genuine update for {have}", u.version),
            None => return Err(format!("nothing newer than {have}").into()),
        },
        _ => return Err("dfiles update-key SECRET PUBLIC, update-sign SECRET TEXT SIGNATURE, update-check TEXT SIGNATURE VERSION".into()),
    }
    Ok(())
}

fn main() {
    if let Err(e) = run() {
        eprintln!("{e}");
        std::process::exit(1);
    }
}

fn run() -> Outcome {
    let args = Args::read()?;
    let Some(command) = args.words.first() else {
        println!("{HELP}");
        return Ok(());
    };
    match &command[..] {
        "bench" => return bench(&args),
        "update-key" | "update-sign" | "update-check" => return updates(command, &args.words[1..]),
        _ => {}
    }
    let home = args.get("home").map(PathBuf::from).or_else(|| std::env::home_dir().map(|h| h.join(".dfiles"))).ok_or("no home folder; use --home")?;
    let target = if command == "receive" { args.to.first().map(PathBuf::from) } else { None }.unwrap_or_else(|| home.join("received"));
    let name = args.get("name").map(String::from).or_else(|| std::env::var("COMPUTERNAME").ok()).unwrap_or_else(|| "Terminal".into());
    let mut config = Config::new(&home, &target, name);
    config.port = args.number("port", config.port as usize)? as u16;
    config.streams = args.number("streams", config.streams)?;
    if args.local {
        (config.local, config.discover) = (true, false);
    }
    let node = Node::start(config)?;
    match &command[..] {
        "receive" => {
            println!("Receiving on port {} into {}, id {}", node.port(), target.display(), node.id());
            let mut told = std::collections::HashSet::new();
            loop {
                for t in node.board().all() {
                    let v = t.view();
                    decide(&t, args.yes)?;
                    if matches!(v.state, State::Done | State::Stopped { .. }) && told.insert((v.key.clone(), v.started)) {
                        summary(&t);
                        node.board().remove(&v.key);
                    }
                }
                std::thread::sleep(Duration::from_millis(100));
            }
        }
        "find" => {
            std::thread::sleep(Duration::from_secs(3));
            for f in node.found() {
                println!("{}  {}  {}", f.name, f.kind, f.address);
            }
        }
        #[cfg(windows)]
        "join" => {
            let (network, password) = args.words.get(1).and_then(|w| w.split_once('/')).ok_or("join NETWORK/PASSWORD")?;
            let j = wlan::join(network, password, Duration::from_secs(30), || false)?;
            println!("In, own address {}, {:?}", j.address, j.speed());
            std::thread::sleep(Duration::from_secs(args.number("seconds", 30)? as u64));
        }
        "send" => {
            #[cfg(windows)]
            let _direct = match args.get("via").and_then(|v| v.split_once('/')) {
                Some((network, password)) => {
                    let start = Instant::now();
                    let j = wlan::join(network, password, Duration::from_secs(30), || false)?;
                    println!("In the phone's network after {:.1} s, {:?}", start.elapsed().as_secs_f64(), j.speed());
                    Some(j)
                }
                None => None,
            };
            let picks: Vec<Pick> = args.words[1..].iter().map(Pick::from).collect();
            let targets = args.to.iter().map(|t| target_for(&node, t)).collect::<Result<Vec<_>, _>>()?;
            for _ in 1..args.number("repeat", 1)? {
                follow(&node.send(&picks, targets.clone())?.0, args.yes)?;
            }
            let (transfers, left_out) = node.send(&picks, targets)?;
            left_out.iter().for_each(|l| eprintln!("Left out: {l}"));
            let done = follow(&transfers, args.yes);
            #[cfg(windows)]
            if let Some(j) = &_direct {
                println!("At the end: {:?}", j.speed());
            }
            done?;
        }
        "unfinished" => {
            let all = node.board().all();
            for t in &all {
                node.carry_on(&t.view().key)?;
            }
            follow(&all, args.yes)?;
        }
        _ => println!("{HELP}"),
    }
    Ok(())
}

fn target_for(node: &Node, to: &str) -> Result<Target, String> {
    if let Ok(mut a) = to.to_socket_addrs().or_else(|_| (to, daddyfiles_core::node::PORT).to_socket_addrs())
        && let Some(address) = a.find(SocketAddr::is_ipv4)
    {
        return Ok(Target { name: to.into(), address, id: None, scanned: false, cable: false, stay: false });
    }
    let end = Instant::now() + Duration::from_secs(5);
    while Instant::now() < end {
        if let Some(f) = node.found().into_iter().find(|f| f.name.eq_ignore_ascii_case(to)) {
            return Ok(Target { name: f.name, address: f.address, id: Some(f.id), scanned: false, cable: false, stay: false });
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    Err(format!("no device called {to}"))
}

fn decide(t: &Arc<Transfer>, yes: bool) -> Outcome {
    let v = t.view();
    let question = match v.state {
        State::Asking => format!("{} wants to send {} files, {}.{} Accept?", v.name, v.files, size(v.total), v.code.map(|c| format!(" Its number must be {c}.")).unwrap_or_default()),
        State::Compare => format!("Does {} show the number {}?", v.name, v.code.unwrap_or_default()),
        _ => return Ok(()),
    };
    if yes {
        println!("{question} Yes.");
    }
    let yes = yes || {
        print!("{question} [y/N] ");
        std::io::stdout().flush()?;
        let mut line = String::new();
        std::io::stdin().read_line(&mut line)?;
        line.trim().eq_ignore_ascii_case("y")
    };
    let _ = t.answer(yes);
    std::thread::sleep(Duration::from_millis(50));
    Ok(())
}

fn follow(all: &[Arc<Transfer>], yes: bool) -> Outcome {
    let mut last = Instant::now();
    loop {
        let mut open = false;
        for t in all {
            decide(t, yes)?;
            let v = t.view();
            let ended = matches!(v.state, State::Done | State::Stopped { .. });
            open |= !ended;
            if !ended && last.elapsed() > Duration::from_secs(1) {
                println!("{}: {:?} {} of {}, {}/s", v.name, v.state, size(v.done), size(v.total), size(v.speed));
            }
        }
        if last.elapsed() > Duration::from_secs(1) {
            last = Instant::now();
        }
        if !open {
            break;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    all.iter().for_each(|t| summary(t));
    if all.iter().all(|t| t.view().state == State::Done) { Ok(()) } else { Err("Not everything was sent. Use `dfiles unfinished` to go on.".into()) }
}

fn summary(t: &Transfer) {
    let v = t.view();
    let speed = if v.seconds > 0.0 { format!(", {}/s", size((v.done as f64 / v.seconds) as u64)) } else { String::new() };
    println!("{}: {:?}, {} of {}, {} of {} files{speed}", v.name, v.state, size(v.done), size(v.total), v.files_done, v.files);
    v.failed.iter().for_each(|(f, why)| println!("  not sent: {f}: {why}"));
}

fn size(b: u64) -> String {
    match b {
        0..1_000 => format!("{b} B"),
        1_000..1_000_000 => format!("{:.0} KB", b as f64 / 1e3),
        1_000_000..1_000_000_000 => format!("{:.0} MB", b as f64 / 1e6),
        _ => format!("{:.2} GB", b as f64 / 1e9),
    }
}

/// Sends to nodes on this same computer: the most that the app itself can do, without any Wi-Fi.
fn bench(args: &Args) -> Outcome {
    let (mb, small, devices, streams) = (args.number("mb", 2000)?, args.number("small", 5000)?, args.number("devices", 1)?, args.number("streams", 4)?);
    let base = args.get("home").map(PathBuf::from).unwrap_or_else(std::env::temp_dir).join(format!("dfiles-bench-{}", std::process::id()));
    struct Clean(PathBuf);
    impl Drop for Clean {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }
    let _clean = Clean(base.clone());
    let block: Vec<u8> = (0..1_000_000u32).map(|i| (i.wrapping_mul(2_654_435_761) >> 13) as u8).collect();
    std::fs::create_dir_all(base.join("small"))?;
    let mut big = std::fs::File::create(base.join("big.bin"))?;
    (0..mb).try_for_each(|_| big.write_all(&block))?;
    drop(big);
    (0..small).try_for_each(|i| std::fs::write(base.join(format!("small/{i}.bin")), &block[i % 1000..i % 1000 + 10_000]))?;
    let node = |name: String| {
        let mut c = Config::new(base.join(&name), base.join(&name).join("in"), name);
        (c.port, c.discover, c.streams) = (0, false, streams);
        Node::start(c)
    };
    let me = node("sender".into())?;
    let others = (0..devices).map(|i| node(format!("receiver {i}"))).collect::<Result<Vec<_>, _>>()?;
    for (what, pick, bytes) in [("one big file", "big.bin", mb * 1_000_000), ("many small files", "small", small * 10_000)] {
        if bytes == 0 {
            continue;
        }
        let targets = others.iter().map(|o| Target { name: o.name(), address: ([127, 0, 0, 1], o.port()).into(), id: Some(o.id()), scanned: true, cable: false, stay: false }).collect();
        let start = Instant::now();
        let (sent, _) = me.send(&[Pick::from(base.join(pick))], targets)?;
        while !sent.iter().all(|t| t.view().state == State::Done) {
            for t in others.iter().flat_map(|o| o.board().all()) {
                if t.view().state == State::Asking {
                    let _ = t.answer(true);
                }
            }
            if let Some(v) = sent.iter().map(|t| t.view()).find(|v| matches!(v.state, State::Stopped { .. })) {
                return Err(format!("{:?}", v.state).into());
            }
            std::thread::sleep(Duration::from_millis(2));
        }
        let s = start.elapsed().as_secs_f64();
        println!("{what}: {} to {devices} device(s) in {s:.2} s = {}/s for each", size(bytes as u64), size((bytes as f64 / s) as u64));
    }
    Ok(())
}
