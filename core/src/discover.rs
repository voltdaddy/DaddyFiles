//! Finding devices on the same network. Nothing here is trusted: it only says where to knock.

use crate::cable::{self, Cable};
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
    /// Those at the other end of a USB cable. Kept apart: that way is only taken when the user chooses it.
    cabled: Mutex<HashMap<DeviceId, (Found, Instant)>>,
    moved: Box<dyn Fn(DeviceId, IpAddr) + Send + Sync>,
    stop: AtomicBool,
}

pub struct Discovery(Arc<Shared>);

impl Discovery {
    /// `moved` is told when a device can be reached only at another address than before, and `gone` when a cable was taken out.
    pub fn start(me: DeviceId, name: String, kind: String, port: u16, moved: impl Fn(DeviceId, IpAddr) + Send + Sync + 'static, gone: impl Fn(Cable) + Send + 'static) -> io::Result<Self> {
        let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
        socket.set_reuse_address(true)?;
        socket.set_broadcast(true)?;
        socket.set_read_timeout(Some(Duration::from_millis(500)))?;
        socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, PORT)).into())?;
        let s = Arc::new(Shared { socket: socket.into(), me, name: Mutex::new(name), kind, port, found: Mutex::default(), cabled: Mutex::default(), moved: Box::new(moved), stop: AtomicBool::new(false) });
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
            let mut before = Vec::new();
            while !call.stop.load(SeqCst) {
                let now = cable::cables();
                // Whoever comes by a new cable is to answer at once.
                call.shout(first || now.iter().any(|c| !before.contains(c)));
                first = false;
                std::mem::replace(&mut before, now.clone()).into_iter().filter(|c| !now.contains(c)).for_each(&gone);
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

    /// Those at the other end of a cable that is still there.
    pub fn cabled(&self) -> Vec<Found> {
        let mut cabled = self.0.cabled.lock().unwrap();
        cabled.retain(|_, (f, seen)| seen.elapsed() < GONE && cable::over(f.address.ip()));
        let mut list: Vec<_> = cabled.values().map(|(f, _)| f.clone()).collect();
        list.sort_by_key(|f| (f.name.to_lowercase(), f.id));
        list
    }

    /// The network is another one now, so every address is doubtful. Those who are here answer at once.
    pub fn again(&self) {
        self.0.found.lock().unwrap().clear();
        self.0.shout(true);
    }

    /// Everybody answers at once, in all networks. What is known already stays.
    pub fn ask(&self) {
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

    fn by_cable(&self, ip: IpAddr) -> bool {
        // An address never heard before may belong to a cable that was put in a moment ago.
        let new = || !self.found.lock().unwrap().values().any(|(f, _)| f.address.ip() == ip);
        cable::over(ip) || new() && { cable::forget(); cable::over(ip) }
    }

    fn heard(&self, packet: &[u8], from: SocketAddr) {
        let Some(call) = packet.strip_prefix(MAGIC).and_then(|p| postcard::from_bytes::<Call>(p).ok()) else { return };
        if call.id == self.me {
            return;
        }
        let device = Found { id: call.id, name: clean_name(&call.name), kind: if call.kind == "phone" { "phone" } else { "pc" }.into(), address: SocketAddr::new(from.ip(), call.port) };
        if self.by_cable(from.ip()) {
            let mut cabled = self.cabled.lock().unwrap();
            if cabled.len() < 20 || cabled.contains_key(&call.id) {
                cabled.insert(call.id, (device, Instant::now()));
            }
            drop(cabled);
            if call.ask {
                let _ = self.socket.send_to(&self.packet(false), from);
            }
            return;
        }
        let moved = {
            let mut found = self.found.lock().unwrap();
            let before = found.get(&call.id).filter(|(f, _)| f.address.ip() != from.ip()).map(|(f, seen)| (f.address.ip(), seen.elapsed()));
            if before.is_some_and(|(old, quiet)| stays(old, quiet, from.ip(), call.ask)) {
                return;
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

/// Whether an address is in the network that one phone makes for others. Android always uses this one for Wi-Fi Direct.
pub(crate) fn direct(ip: IpAddr) -> bool {
    matches!(ip, IpAddr::V4(a) if a.octets()[..3] == [192, 168, 49])
}

/// A device that is in two networks at the same time is heard in both. The direct one is the faster, so it wins.
/// Otherwise the first one stays, or running transfers would jump to and fro. Whoever has just changed the network
/// asks, and then the new one counts.
fn stays(old: IpAddr, quiet: Duration, new: IpAddr, asks: bool) -> bool {
    quiet < EVERY * 2 && if direct(old) == direct(new) { !asks } else { direct(old) }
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_direct_way_wins_until_it_falls_silent() {
        let (router, other, link) = (IpAddr::from([192, 168, 0, 7]), IpAddr::from([10, 0, 0, 7]), IpAddr::from([192, 168, 49, 1]));
        let (now, long_ago) = (Duration::from_millis(500), EVERY * 2);
        assert!(!stays(router, now, link, false), "over to the direct link without being asked");
        assert!(stays(link, now, router, false) && stays(link, now, router, true), "and not back while it lives");
        assert!(!stays(link, long_ago, router, false), "back when it has fallen silent");
        assert!(stays(router, now, other, false) && !stays(router, now, other, true), "between others only on asking");
    }
}
