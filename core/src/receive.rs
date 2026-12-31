//! The receiving side of a transfer.

use crate::board::{Input, State, Transfer};
use crate::identity::{DeviceId, Peer, random};
use crate::link::Link;
use crate::node::{DirectOffer, Inner, watch};
use crate::store::{Store, Wrote, accepted_before, check_list, receipt};
use crate::wire::{CHUNK, ChunkHead, Msg, Refusal, Token, TransferId, VERSION, compare_code};
use crate::{Error, Result};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// An accepted transfer that data connections can join.
pub(crate) struct Session {
    peer: DeviceId,
    store: Store,
    inbox: Sender<Input>,
    links: Mutex<Vec<Arc<Link>>>,
    finished: Mutex<Vec<u32>>,
}

/// How a session ended, when it was not by an error on the line.
enum End {
    Complete,
    Quiet,
}

pub(crate) fn control(node: &Arc<Inner>, link: Arc<Link>, name: String) -> Result<()> {
    link.say(&Msg::Hello { version: VERSION, name: node.name() })?;
    let code = compare_code(&link, &node.me.id, false)?;
    let (id, files) = match link.hear()? {
        Msg::Offer { id, files } => (id, files),
        Msg::Direct { network, password } => {
            // Only from a device whose number was compared: this can take us into another network.
            if node.peers.get(&link.peer).is_some() {
                let mut offers = node.offers.lock().unwrap();
                if network.is_empty() { offers.remove(&link.peer) } else { offers.insert(link.peer, DirectOffer { name, network, password }) };
            }
            return link.say(&Msg::Ping);
        }
        _ => return Err(Error::Protocol("expected a list of files".into())),
    };
    let total = check_list(&files)?;
    let target = node.target();
    let (tx, rx) = channel();
    let turn = take_turn(node, (link.peer, id), &tx)?;
    let _turn = Turn { node, who: (link.peer, id), turn };
    // Only now: an earlier connection may have been completing this very transfer until a moment ago.
    if let Some(failed) = receipt(&target, &link.peer, &id, &files) {
        link.say(&Msg::Complete { failed })?;
        let _ = link.set_patience(Some(Duration::from_secs(5)));
        while link.hear().is_ok() {}
        return Ok(());
    }

    let key = format!("in-{}-{}", &link.peer.to_string()[..16], id.iter().map(|b| format!("{b:02x}")).collect::<String>());
    let transfer = node.board.get(&key).unwrap_or_else(|| {
        let t = Transfer::new(key, false, name.clone());
        node.board.add(t.clone());
        t
    });
    let known = node.peers.get(&link.peer);
    let cable = crate::cable::over(link.address.ip());
    transfer.connect_buttons(Some(tx.clone()));
    transfer.list(files.iter().map(|f| (f.path.clone(), f.size, f.folder)));
    transfer.edit(|v| (v.peer, v.name, v.address, v.cable, v.code) = (Some(link.peer), name.clone(), Some(link.address), cable, known.is_none().then_some(code)));
    let _watch = watch(&link, &tx, node.config.silence);

    let ended = (|| {
        if !(accepted_before(&target, &link.peer, &id, &files) || known.as_ref().is_some_and(|p| p.auto_accept)) {
            transfer.set(State::Asking);
            if !ask(&rx, &transfer)? {
                let _ = link.say(&Msg::Refuse(Refusal::Declined));
                transfer.stop("You declined", false);
                return Ok(End::Quiet);
            }
        }
        // It called from a port that is of no use for calling back. A better address from before is kept.
        let address = known.as_ref().and_then(|p| p.address).filter(|a| a.ip() == link.address.ip()).unwrap_or_else(|| (link.address.ip(), crate::node::PORT).into());
        // Every cable has other addresses, so that one is worth nothing tomorrow.
        let address = if cable { known.as_ref().and_then(|p| p.address) } else { Some(address) };
        node.peers.put(link.peer, Peer { name, address, auto_accept: known.is_some_and(|p| p.auto_accept) })?;
        transfer.edit(|v| v.code = None);
        transfer.set(State::Checking);
        std::fs::create_dir_all(&target)?;
        let store = match Store::open(&target, &link.peer, &id, files) {
            Ok(s) => s,
            Err(Error::Io(e)) => return broken(&link, &transfer, &e),
            Err(e) => return Err(e),
        };
        let (needed, free) = (total - store.bytes_done().min(total), fs4::available_space(&target).unwrap_or(u64::MAX));
        // Some room must stay for the journal and for the rest of the system.
        if needed > 0 && needed.saturating_add(32 * CHUNK) > free {
            if store.bytes_done() == 0 {
                store.discard();
            }
            let refusal = Refusal::NoSpace { needed, free };
            link.say(&Msg::Refuse(refusal.clone()))?;
            transfer.set(State::Stopped { why: "There is not enough space here".into(), can_continue: false, refusal: Some((&refusal).into()) });
            return Ok(End::Quiet);
        }
        run(node, &link, &transfer, &rx, tx, store)
    })();
    transfer.connect_buttons(None);
    match &ended {
        Ok(End::Complete) => {
            // Leaving at once could take our last message with it.
            let deadline = Instant::now() + Duration::from_secs(5);
            while let Some(left) = deadline.checked_duration_since(Instant::now()) {
                if !matches!(rx.recv_timeout(left), Ok(Input::Said(_))) {
                    break;
                }
            }
        }
        Ok(End::Quiet) => std::thread::sleep(Duration::from_millis(300)),
        Err(_) if transfer.view().state == State::Asking => transfer.stop("The other device has gone", false),
        Err(_) => transfer.set(State::Reconnecting),
    }
    ended.map(|_| ())
}

fn broken(link: &Link, transfer: &Transfer, e: &std::io::Error) -> Result<End> {
    let why = if crate::store::out_of_space(e) { "the storage is full".to_string() } else { format!("saving failed: {e}") };
    let _ = link.say(&Msg::Broken(why.clone()));
    transfer.stop(format!("Stopped: {why}"), false);
    Ok(End::Quiet)
}

fn ask(rx: &Receiver<Input>, transfer: &Transfer) -> Result<bool> {
    loop {
        match rx.recv().map_err(|_| Error::Closed)? {
            Input::Answer(yes) => return Ok(yes),
            Input::Cancel => return Ok(false),
            Input::Said(Msg::Cancel) | Input::Replaced => return Err(Error::Closed),
            Input::Lost(e) => return Err(e),
            Input::Said(Msg::Stay) => transfer.edit(|v| v.stay = true),
            _ => {}
        }
    }
}

fn run(node: &Arc<Inner>, link: &Arc<Link>, transfer: &Arc<Transfer>, rx: &Receiver<Input>, tx: Sender<Input>, store: Store) -> Result<End> {
    let token: Token = random();
    let (have, finished) = store.have();
    transfer.finish_files(finished.iter().copied());
    transfer.progress(store.bytes_done());
    let session = Arc::new(Session { peer: link.peer, store, inbox: tx, links: Mutex::default(), finished: Mutex::default() });
    node.sessions.lock().unwrap().insert(token, session.clone());
    let result = (|| {
        link.say(&Msg::Accept { token, have, finished })?;
        transfer.set(State::Moving);
        serve(link, transfer, rx, &session)
    })();
    node.sessions.lock().unwrap().remove(&token);
    session.links.lock().unwrap().drain(..).for_each(|l| l.close());
    result
}

fn serve(link: &Link, transfer: &Transfer, rx: &Receiver<Input>, s: &Session) -> Result<End> {
    let (mut said, mut last) = (u64::MAX, Instant::now());
    loop {
        if s.store.complete() {
            let failed = s.store.result().unwrap_or_default();
            s.store.close()?;
            report(link, transfer, s, &mut said)?;
            transfer.failures(&failed);
            transfer.saved_as(s.store.other_names());
            transfer.set(State::Done);
            let _ = link.say(&Msg::Complete { failed });
            return Ok(End::Complete);
        }
        if last.elapsed() >= Duration::from_millis(150) {
            report(link, transfer, s, &mut said)?;
            last = Instant::now();
        }
        match rx.recv_timeout(Duration::from_millis(150)) {
            Ok(Input::Damaged(file, chunk)) => link.say(&Msg::Again { file, chunk })?,
            Ok(Input::Said(Msg::Skip { file, why })) => s.store.give_up(file, why),
            Ok(Input::Said(Msg::Pause(on))) => transfer.set(if on { State::Paused } else { State::Moving }),
            Ok(Input::Said(Msg::Stay)) => transfer.edit(|v| v.stay = true),
            Ok(Input::Pause(on)) => link.say(&Msg::Pause(on))?,
            Ok(Input::Said(Msg::Cancel)) => {
                s.store.discard();
                transfer.stop("The other device stopped it", false);
                return Ok(End::Quiet);
            }
            Ok(Input::Cancel) => {
                let _ = link.say(&Msg::Cancel);
                s.store.discard();
                transfer.stop("You stopped it", false);
                return Ok(End::Quiet);
            }
            Ok(Input::Lost(Error::Io(e))) => return broken(link, transfer, &e),
            Ok(Input::Lost(e)) => return Err(e),
            Ok(Input::Replaced) => return Err(Error::Closed),
            Ok(_) | Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return Err(Error::Closed),
        }
    }
}

fn report(link: &Link, transfer: &Transfer, s: &Session, said: &mut u64) -> Result<()> {
    let (bytes, finished) = (s.store.bytes_done(), std::mem::take(&mut *s.finished.lock().unwrap()));
    if bytes != *said || !finished.is_empty() {
        transfer.finish_files(finished.iter().copied());
        transfer.progress(bytes);
        link.say(&Msg::Progress { bytes, finished })?;
        *said = bytes;
    }
    Ok(())
}

/// One data connection. Errors on the line end it silently: the control connection decides what happens next.
pub(crate) fn data(node: &Arc<Inner>, link: Arc<Link>, token: Token) -> Result<()> {
    let session = node.sessions.lock().unwrap().get(&token).cloned().filter(|s| s.peer == link.peer).ok_or_else(|| Error::Protocol("no such transfer".into()))?;
    session.links.lock().unwrap().push(link.clone());
    link.set_patience(None)?;
    let (mut head, mut buf) = ([0; ChunkHead::SIZE], vec![0; CHUNK as usize]);
    loop {
        link.receive(&mut head)?;
        let h = ChunkHead::read(&head);
        let body = buf.get_mut(..h.len as usize).ok_or_else(|| Error::Protocol("chunk too long".into()))?;
        link.receive(body)?;
        let _ = session.inbox.send(if *blake3::hash(body).as_bytes() != h.hash {
            Input::Damaged(h.file, h.chunk)
        } else {
            match session.store.write(h.file, h.chunk, body, h.hash) {
                Ok(Wrote::File) => {
                    session.finished.lock().unwrap().push(h.file);
                    if !session.store.complete() {
                        continue;
                    }
                    Input::Arrived
                }
                Ok(_) => continue,
                Err(e) => Input::Lost(e),
            }
        });
    }
}

type Who = (DeviceId, TransferId);

/// Ends an older connection of the same transfer, and waits until it has let go of the files.
fn take_turn(node: &Inner, who: Who, tx: &Sender<Input>) -> Result<u64> {
    let deadline = Instant::now() + Duration::from_secs(8);
    loop {
        {
            let mut active = node.active.lock().unwrap();
            match active.get(&who) {
                None => {
                    let turn = u64::from_le_bytes(random());
                    active.insert(who, (turn, tx.clone()));
                    return Ok(turn);
                }
                Some((_, old)) => {
                    let _ = old.send(Input::Replaced);
                }
            }
        }
        if Instant::now() > deadline {
            return Err(Error::Silent);
        }
        std::thread::sleep(Duration::from_millis(30));
    }
}

struct Turn<'a> {
    node: &'a Inner,
    who: Who,
    turn: u64,
}

impl Drop for Turn<'_> {
    fn drop(&mut self) {
        let mut active = self.node.active.lock().unwrap();
        if active.get(&self.who).is_some_and(|a| a.0 == self.turn) {
            active.remove(&self.who);
        }
    }
}
