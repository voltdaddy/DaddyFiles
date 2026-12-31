//! A cable that is taken out in the middle. In a file of its own, because the pretended cable counts for the whole program.

use daddyfiles_core::cable::{self, Cable, PRETEND};
use daddyfiles_core::{Config, Node, Pick, State, Target, Transfer};
use std::fs;
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

fn plug(in_it: bool) {
    *PRETEND.lock().unwrap() = Some(if in_it { vec![Cable { address: [127, 0, 0, 1].into(), bits: 8, megabits: 426 }] } else { Vec::new() });
    cable::forget();
}

fn until(what: &str, mut f: impl FnMut() -> bool) {
    let start = Instant::now();
    while !f() {
        assert!(start.elapsed() < Duration::from_secs(30), "still not: {what}");
        thread::sleep(Duration::from_millis(2));
    }
}

#[test]
fn stops_without_the_cable_and_goes_on_by_another_way() {
    plug(true);
    let dir = tempfile::tempdir().unwrap();
    let node = |name: &str| {
        let mut c = Config::new(dir.path().join(name), dir.path().join(name).join("inbox"), name);
        (c.port, c.discover, c.local) = (0, false, true);
        Arc::new(Node::start(c).unwrap())
    };
    let (phone, pc) = (node("phone"), node("pc"));
    let mut data = vec![0; 400 << 20];
    blake3::Hasher::new().finalize_xof().fill(&mut data);
    fs::write(dir.path().join("film"), &data).unwrap();
    let to = Target { name: "pc".into(), address: ([127, 0, 0, 1], pc.port()).into(), id: None, scanned: false, cable: true, stay: false };
    let (started, _) = phone.send(&[Pick::from(dir.path().join("film"))], vec![to]).unwrap();
    let t: &Transfer = &started[0];
    let yes = |n: &Node| n.board().all().iter().filter(|t| matches!(t.view().state, State::Asking | State::Compare)).for_each(|t| drop(t.answer(true)));
    until("moving", || {
        yes(&phone);
        yes(&pc);
        t.view().done > 0
    });
    assert!(t.view().cable && pc.board().all()[0].view().cable, "both know that it is a cable");
    assert!(phone.peers().get(&pc.id()).unwrap().address.is_none(), "an address that is gone tomorrow is not kept");
    phone.network_changed();
    thread::sleep(Duration::from_millis(30));
    assert!(matches!(t.view().state, State::Moving), "another Wi-Fi does not matter to a cable");

    plug(false);
    phone.network_changed();
    until("stopped", || matches!(t.view().state, State::Stopped { can_continue: true, .. }));
    assert!(matches!(t.view().state, State::Stopped { why, .. } if why.contains("cable")));
    let safe = t.view().done;
    assert!(safe > 0 && safe < data.len() as u64);

    phone.carry_on(&t.view().key).unwrap();
    until("done", || t.view().state == State::Done);
    assert!(!t.view().cable);
    assert!(fs::read(dir.path().join("pc/inbox/film")).unwrap() == data);
}
