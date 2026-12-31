//! Networks that are a USB cable. A phone with USB tethering switched on is a network card for the PC, and everything
//! else works as over Wi-Fi: finding, encryption, going on after a break.

use std::net::{IpAddr, Ipv4Addr};
use std::sync::Mutex;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Cable {
    /// Our own address in it.
    pub address: Ipv4Addr,
    pub bits: u8,
    /// What Windows says of its speed. 0 where nobody knows.
    pub megabits: u64,
}

impl Cable {
    pub fn reaches(&self, ip: IpAddr) -> bool {
        let mask = u32::MAX.checked_shl(32 - self.bits.min(32) as u32).unwrap_or(0);
        matches!(ip, IpAddr::V4(a) if u32::from(a) & mask == u32::from(self.address) & mask)
    }
}

/// Asked for with every packet, but the system only now and then.
static LAST: Mutex<Option<(Instant, Vec<Cable>)>> = Mutex::new(None);
static WIRED: Mutex<Option<(Instant, bool)>> = Mutex::new(None);
const FRESH: Duration = Duration::from_millis(700);

/// For tests: these are the cables, whatever the system says.
#[doc(hidden)]
pub static PRETEND: Mutex<Option<Vec<Cable>>> = Mutex::new(None);

pub fn cables() -> Vec<Cable> {
    let mut last = LAST.lock().unwrap();
    match &*last {
        Some((at, all)) if at.elapsed() < FRESH => all.clone(),
        _ => {
            let all = PRETEND.lock().unwrap().clone().unwrap_or_else(system);
            *last = Some((Instant::now(), all.clone()));
            all
        }
    }
}

/// The next question goes to the system again.
pub fn forget() {
    *LAST.lock().unwrap() = None;
}

/// Whether this address is at the other end of a cable.
pub fn over(ip: IpAddr) -> bool {
    cables().iter().any(|c| c.reaches(ip))
}

/// Whether this computer is also connected by an ordinary network cable. Then it keeps its internet while its Wi-Fi is elsewhere.
pub fn wired() -> bool {
    let mut last = WIRED.lock().unwrap();
    match *last {
        Some((at, yes)) if at.elapsed() < Duration::from_secs(3) => yes,
        _ => {
            let yes = plugged();
            *last = Some((Instant::now(), yes));
            yes
        }
    }
}

#[cfg(not(windows))]
fn plugged() -> bool {
    false
}

/// A real network card with a way out. Those of virtual machines and VPNs only look like one.
#[cfg(windows)]
fn plugged() -> bool {
    let mut yes = false;
    adapters(|a, what| yes |= a.IfType == 6 && !a.FirstGatewayAddress.is_null() && !["ndis", "ncm", "virtual", "hyper-v", "vpn", "tap", "bluetooth"].iter().any(|n| what.contains(n)));
    yes
}

#[cfg(not(windows))]
fn system() -> Vec<Cable> {
    let named = |n: &str| ["rndis", "ncm", "usb"].iter().any(|p| n.starts_with(p));
    let all = if_addrs::get_if_addrs().unwrap_or_default();
    all.into_iter()
        .filter(|i| named(&i.name) && !i.is_link_local())
        .filter_map(|i| match i.addr {
            if_addrs::IfAddr::V4(a) => Some(Cable { address: a.ip, bits: u32::from(a.netmask).count_ones() as u8, megabits: 0 }),
            _ => None,
        })
        .collect()
}

/// Every network card that is in use, with what its driver calls itself, in small letters.
#[cfg(windows)]
fn adapters(mut look: impl FnMut(&windows_sys::Win32::NetworkManagement::IpHelper::IP_ADAPTER_ADDRESSES_LH, &str)) {
    use windows_sys::Win32::NetworkManagement::IpHelper::{GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, GetAdaptersAddresses, IP_ADAPTER_ADDRESSES_LH};
    use windows_sys::Win32::Networking::WinSock::AF_INET;
    let flags = GAA_FLAG_INCLUDE_GATEWAYS | GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
    let mut size = 32 * 1024u32;
    // Whole u64s, because the structures inside must begin at such places.
    let mut room: Vec<u64> = Vec::new();
    for _ in 0..3 {
        room.resize(size as usize / 8 + 1, 0);
        size = room.len() as u32 * 8;
        // SAFETY: `room` has `size` bytes, and Windows writes no more than that.
        match unsafe { GetAdaptersAddresses(AF_INET as u32, flags, std::ptr::null(), room.as_mut_ptr().cast(), &mut size) } {
            0 => break,
            // It has written into `size` how much it needs.
            111 => continue,
            _ => return,
        }
    }
    let mut at = room.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
    // SAFETY: the list that Windows made in `room`, which lives until the end. It ends with null everywhere.
    unsafe {
        while let Some(a) = at.as_ref() {
            at = a.Next;
            if a.OperStatus != 1 || a.Description.is_null() {
                continue;
            }
            let length = (0..256).take_while(|&i| *a.Description.add(i) != 0).count();
            let what = String::from_utf16_lossy(std::slice::from_raw_parts(a.Description, length)).to_lowercase();
            look(a, &what);
        }
    }
}

/// By what the driver calls itself: the names of network cards on Windows say nothing.
#[cfg(windows)]
fn system() -> Vec<Cable> {
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};
    let mut all = Vec::new();
    adapters(|a, what| {
        if !what.contains("remote ndis") && !what.contains("ncm") {
            return;
        }
        let mut one = a.FirstUnicastAddress;
        // SAFETY: the list belongs to `a`, which lives as long as this look at it, and ends with null.
        unsafe {
            while let Some(u) = one.as_ref() {
                one = u.Next;
                let s = u.Address.lpSockaddr.cast::<SOCKADDR_IN>();
                if s.is_null() || (*s).sin_family != AF_INET {
                    continue;
                }
                let address = Ipv4Addr::from(u32::from_be((*s).sin_addr.S_un.S_addr));
                if !address.is_link_local() {
                    all.push(Cable { address, bits: u.OnLinkPrefixLength, megabits: a.TransmitLinkSpeed / 1_000_000 });
                }
            }
        }
    });
    all
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn knows_who_is_at_the_other_end() {
        let c = Cable { address: [10, 55, 110, 205].into(), bits: 24, megabits: 426 };
        assert!(c.reaches([10, 55, 110, 164].into()));
        assert!(!c.reaches([10, 55, 111, 164].into()) && !c.reaches([192, 168, 0, 178].into()));
        assert!(!c.reaches("::1".parse().unwrap()));
        assert!(Cable { bits: 0, ..c }.reaches([1, 1, 1, 1].into()) && !Cable { bits: 32, ..c }.reaches([10, 55, 110, 164].into()));
        // Whatever this computer has, asking for it must not fail.
        system().iter().for_each(|c| assert!(c.bits <= 32));
        assert_eq!(wired(), wired());
    }
}
