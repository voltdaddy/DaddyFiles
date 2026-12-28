//! Finding devices on the same network. Nothing here is trusted: it only says where to knock.

use crate::identity::DeviceId;
use crate::node::clean_name;
use serde::{Deserialize, Serialize};
use socket2::{Domain, Protocol, Socket, Type};
use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const PORT: u16 = 47821;
const MAGIC: &[u8; 4] = b"DFL1";
const EVERY: Duration = Duration::from_secs(2);
const GONE: Duration = Duration::from_secs(7);

#[derive(Serialize, Deserialize)]
struct Call {
    id: DeviceId,
    name: String,
    kind: String,
    port: u16,
    /// Please answer at once, instead of at your next turn.
    ask: bool,
}

#[derive(Clone, Debug, Serialize)]
pub struct Found {
    pub id: DeviceId,
    pub name: String,
    pub kind: String,
    pub address: SocketAddr,
}

struct Shared {
    socket: UdpSocket,
    me: DeviceId,
    name: Mutex<String>,
    kind: String,
    port: u16,
    found: Mutex<HashMap<DeviceId, (Found, Instant)>>,
    moved: Box<dyn Fn(DeviceId, IpAddr) + Send + Sync>,
    stop: AtomicBool,
}

pub struct Discovery(Arc<Shared>);

impl Discovery {
    /// `moved` is told when a device can be reached only at another address than before.
    pub fn start(me: DeviceId, name: String, kind: String, port: u16, moved: impl Fn(DeviceId, IpAddr) + Send + Sync + 'static) -> io::Result<Self> {
        let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
        socket.set_reuse_address(true)?;
        socket.set_broadcast(true)?;
        socket.set_read_timeout(Some(Duration::from_millis(500)))?;
        socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, PORT)).into())?;
        let s = Arc::new(Shared { socket: socket.into(), me, name: Mutex::new(name), kind, port, found: Mutex::default(), moved: Box::new(moved), stop: AtomicBool::new(false) });
        let (hear, call) = (s.clone(), s.clone());
        thread::spawn(move || {
            let mut buf = [0; 1500];
            while !hear.stop.load(SeqCst) {
                match hear.socket.recv_from(&mut buf) {
                    Ok((n, from)) => hear.heard(&buf[..n], from),
                    Err(e) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => {}
                    // Windows reports here that an earlier packet found nobody.
                    Err(_) => thread::sleep(Duration::from_millis(20)),
                }
            }
        });
        thread::spawn(move || {
            let mut first = true;
            while !call.stop.load(SeqCst) {
                call.shout(first);
                first = false;
                thread::sleep(EVERY);
            }
        });
        Ok(Discovery(s))
    }

    pub fn found(&self) -> Vec<Found> {
        let mut found = self.0.found.lock().unwrap();
        found.retain(|_, (_, seen)| seen.elapsed() < GONE);
        let mut list: Vec<_> = found.values().map(|(f, _)| f.clone()).collect();
        list.sort_by_key(|f| (f.name.to_lowercase(), f.id));
        list
    }

    /// The network is another one now, so every address is doubtful. Those who are here answer at once.
    pub fn again(&self) {
        self.0.found.lock().unwrap().clear();
        self.0.shout(true);
    }

    pub fn set_name(&self, name: &str) {
        *self.0.name.lock().unwrap() = name.into();
    }

    pub fn stop(&self) {
        self.0.stop.store(true, SeqCst);
    }
}

impl Shared {
    fn packet(&self, ask: bool) -> Vec<u8> {
        let call = Call { id: self.me, name: self.name.lock().unwrap().clone(), kind: self.kind.clone(), port: self.port, ask };
        [&MAGIC[..], &postcard::to_stdvec(&call).unwrap_or_default()].concat()
    }

    fn shout(&self, ask: bool) {
        let packet = self.packet(ask);
        for to in everyone() {
            let _ = self.socket.send_to(&packet, (to, PORT));
        }
    }

    fn heard(&self, packet: &[u8], from: SocketAddr) {
        let Some(call) = packet.strip_prefix(MAGIC).and_then(|p| postcard::from_bytes::<Call>(p).ok()) else { return };
        if call.id == self.me {
            return;
        }
        let device = Found { id: call.id, name: clean_name(&call.name), kind: if call.kind == "phone" { "phone" } else { "pc" }.into(), address: SocketAddr::new(from.ip(), call.port) };
        let moved = {
            let mut found = self.found.lock().unwrap();
            let before = found.get(&call.id).filter(|(f, _)| f.address.ip() != from.ip()).map(|(_, seen)| seen.elapsed());
            match before {
                // It is in two networks at the same time. The first one stays, or running transfers would jump to and fro.
                // Whoever has just changed the network asks, and then the new one counts.
                Some(quiet) if quiet < EVERY * 2 && !call.ask => return,
                _ => {}
            }
            // A flood of invented devices must not fill the memory.
            if found.len() < 200 || found.contains_key(&call.id) {
                found.insert(call.id, (device, Instant::now()));
            }
            before.is_some()
        };
        if moved {
            (self.moved)(call.id, from.ip());
        }
        if call.ask {
            let _ = self.socket.send_to(&self.packet(false), from);
        }
    }
}

/// The broadcast address of every network this device is in. The general one leaves through only one of them.
fn everyone() -> Vec<Ipv4Addr> {
    let mut all: Vec<Ipv4Addr> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !i.is_loopback())
        .filter_map(|i| match (&i.addr, i.ip()) {
            (if_addrs::IfAddr::V4(v4), IpAddr::V4(_)) => v4.broadcast,
            _ => None,
        })
        .collect();
    all.push(Ipv4Addr::BROADCAST);
    all.sort();
    all.dedup();
    all
}
