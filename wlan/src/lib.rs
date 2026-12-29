//! Takes this PC to a phone's own Wi-Fi network for a while, and back to where it was.
//!
//! The network is joined with a profile that Windows does not keep, so neither the name nor the password stays behind.
#![cfg(windows)]

use std::net::{IpAddr, Ipv4Addr};
use std::ptr::{null, null_mut};
use std::slice;
use std::thread::sleep;
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::{ERROR_SUCCESS, HANDLE};
use windows_sys::Win32::NetworkManagement::WiFi::*;
use windows_sys::core::GUID;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Speed {
    /// Megabits a second, as both radios agreed.
    pub receive: u32,
    pub send: u32,
    pub signal: u32,
}

/// The way to the Wi-Fi service of Windows.
struct Service {
    handle: HANDLE,
    card: GUID,
}

fn check(code: u32, what: &str) -> Result<(), String> {
    if code == ERROR_SUCCESS { Ok(()) } else { Err(format!("{what}: {}", std::io::Error::from_raw_os_error(code as i32))) }
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain([0]).collect()
}

fn text(s: &[u16]) -> String {
    String::from_utf16_lossy(&s[..s.iter().position(|c| *c == 0).unwrap_or(s.len())])
}

impl Service {
    fn open() -> Result<Self, String> {
        let (mut version, mut handle) = (0, null_mut());
        check(unsafe { WlanOpenHandle(2, null(), &mut version, &mut handle) }, "The Wi-Fi service of Windows does not answer")?;
        let mut s = Service { handle, card: GUID::from_u128(0) };
        let mut list: *mut WLAN_INTERFACE_INFO_LIST = null_mut();
        check(unsafe { WlanEnumInterfaces(s.handle, null(), &mut list) }, "Windows does not list its Wi-Fi cards")?;
        let cards = unsafe { slice::from_raw_parts((*list).InterfaceInfo.as_ptr(), (*list).dwNumberOfItems as usize) };
        let card = cards.iter().find(|c| c.isState == wlan_interface_state_connected).or(cards.first()).map(|c| c.InterfaceGuid);
        unsafe { WlanFreeMemory(list as _) };
        s.card = card.ok_or("This PC has no Wi-Fi")?;
        Ok(s)
    }

    fn connection(&self) -> Option<WLAN_CONNECTION_ATTRIBUTES> {
        let (mut size, mut data) = (0, null_mut());
        let code = unsafe { WlanQueryInterface(self.handle, &self.card, wlan_intf_opcode_current_connection, null(), &mut size, &mut data, null_mut()) };
        (code == ERROR_SUCCESS && !data.is_null()).then(|| unsafe {
            let c = *(data as *const WLAN_CONNECTION_ATTRIBUTES);
            WlanFreeMemory(data);
            c
        })
    }

    /// The name of the network, once the connection stands.
    fn connected_to(&self) -> Option<String> {
        let c = self.connection().filter(|c| c.isState == wlan_interface_state_connected)?;
        let id = c.wlanAssociationAttributes.dot11Ssid;
        Some(String::from_utf8_lossy(&id.ucSSID[..(id.uSSIDLength as usize).min(32)]).into_owned())
    }

    fn sees(&self, network: &str) -> bool {
        let mut list: *mut WLAN_AVAILABLE_NETWORK_LIST = null_mut();
        if unsafe { WlanGetAvailableNetworkList(self.handle, &self.card, 0, null(), &mut list) } != ERROR_SUCCESS {
            return false;
        }
        let all = unsafe { slice::from_raw_parts((*list).Network.as_ptr(), (*list).dwNumberOfItems as usize) };
        let found = all.iter().any(|n| &n.dot11Ssid.ucSSID[..(n.dot11Ssid.uSSIDLength as usize).min(32)] == network.as_bytes());
        unsafe { WlanFreeMemory(list as _) };
        found
    }

    /// Windows leaves the channel now and then to look for other networks, and then nothing moves. Not now.
    /// Both settings end by themselves with this connection to the service.
    fn quiet(&self) {
        for (what, on) in [(wlan_intf_opcode_background_scan_enabled, 0i32), (wlan_intf_opcode_media_streaming_mode, 1)] {
            unsafe { WlanSetInterface(self.handle, &self.card, what, size_of::<i32>() as u32, &on as *const i32 as _, null()) };
        }
    }

    fn connect(&self, mode: WLAN_CONNECTION_MODE, profile: &str) -> Result<(), String> {
        let profile = wide(profile);
        let p = WLAN_CONNECTION_PARAMETERS { wlanConnectionMode: mode, strProfile: profile.as_ptr(), pDot11Ssid: null_mut(), pDesiredBssidList: null_mut(), dot11BssType: dot11_BSS_type_infrastructure, dwFlags: 0 };
        check(unsafe { WlanConnect(self.handle, &self.card, &p, null()) }, "Windows does not connect")
    }
}

impl Drop for Service {
    fn drop(&mut self) {
        unsafe { WlanCloseHandle(self.handle, null()) };
    }
}

// The handle may be used from any thread.
unsafe impl Send for Service {}
unsafe impl Sync for Service {}

/// The PC is in the phone's network until this is dropped. Then it goes back to its old Wi-Fi.
pub struct Joined {
    service: Service,
    network: String,
    before: Option<String>,
    pub address: Ipv4Addr,
}

fn profile(network: &str, password: &str) -> String {
    let safe = |s: &str| s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;");
    let (n, p) = (safe(network), safe(password));
    format!(
        r#"<?xml version="1.0"?><WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1"><name>{n}</name><SSIDConfig><SSID><name>{n}</name></SSID></SSIDConfig><connectionType>ESS</connectionType><connectionMode>manual</connectionMode><MSM><security><authEncryption><authentication>WPA2PSK</authentication><encryption>AES</encryption><useOneX>false</useOneX></authEncryption><sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>{p}</keyMaterial></sharedKey></security></MSM></WLANProfile>"#
    )
}

fn addresses() -> Vec<Ipv4Addr> {
    let all = if_addrs::get_if_addrs().unwrap_or_default();
    all.iter().filter_map(|i| if let IpAddr::V4(a) = i.ip() { Some(a) } else { None }).filter(|a| !a.is_loopback() && !a.is_link_local()).collect()
}

/// Joins the network of a phone. `stop` is asked again and again; `true` gives up.
pub fn join(network: &str, password: &str, patience: Duration, stop: impl Fn() -> bool) -> Result<Joined, String> {
    if network.is_empty() || network.len() > 32 || !(8..=63).contains(&password.len()) || !password.is_ascii() {
        return Err("This network name or password cannot be right".into());
    }
    let service = Service::open()?;
    let before = service.connection().filter(|c| c.isState == wlan_interface_state_connected).map(|c| text(&c.strProfileName)).filter(|p| !p.is_empty() && p != network);
    let (began, until) = (Instant::now(), Instant::now() + patience);
    let tell = |what: &str| eprintln!("join {:.1} s: {what}", began.elapsed().as_secs_f32());
    let had = addresses();
    let own_address = || addresses().into_iter().find(|a| !had.contains(a));
    let wait = |ready: &dyn Fn() -> bool, at_most: Duration| {
        let end = until.min(Instant::now() + at_most);
        loop {
            if ready() {
                return true;
            }
            if Instant::now() > end || stop() {
                return false;
            }
            sleep(Duration::from_millis(100));
        }
    };

    // Windows refuses a network that it has not heard yet. The old connection stays until then.
    let mut asked = None::<Instant>;
    let heard = wait(
        &|| {
            service.sees(network)
        },
        Duration::ZERO,
    ) || {
        let mut found = false;
        while !found && Instant::now() < until && !stop() {
            if asked.is_none_or(|a| a.elapsed() > Duration::from_secs(4)) {
                // Asked for by its name, so it answers at once instead of being overheard some time.
                let mut name = DOT11_SSID { uSSIDLength: network.len() as u32, ucSSID: [0; 32] };
                name.ucSSID[..network.len()].copy_from_slice(network.as_bytes());
                unsafe { WlanScan(service.handle, &service.card, &name, null(), null()) };
                asked = Some(Instant::now());
            }
            found = wait(&|| service.sees(network), Duration::from_millis(500));
        }
        found
    };
    if !heard {
        return Err("The phone's network cannot be seen from here. Bring the phone closer.".into());
    }

    tell("heard");
    let mut joined = Joined { service, network: network.into(), before, address: Ipv4Addr::UNSPECIFIED };
    let xml = profile(network, password);
    for _ in 0..3 {
        joined.service.connect(wlan_connection_mode_temporary_profile, &xml)?;
        let there = || joined.service.connected_to().as_deref() == Some(network);
        if wait(&there, Duration::from_secs(8)) && wait(&|| own_address().is_some(), Duration::from_secs(10)) {
            tell("in");
            joined.address = own_address().unwrap_or(Ipv4Addr::UNSPECIFIED);
            if std::env::var_os("DADDYFILES_SCAN").is_none() {
                joined.service.quiet();
            }
            return Ok(joined);
        }
        tell("not in");
        if Instant::now() > until || stop() {
            break;
        }
    }
    Err("The PC could not get into the phone's network. Check the password.".into())
}

impl Joined {
    pub fn network(&self) -> &str {
        &self.network
    }

    /// `None` when the connection has ended, for example because the phone stopped it.
    pub fn speed(&self) -> Option<Speed> {
        let c = self.service.connection().filter(|_| self.service.connected_to().as_deref() == Some(&self.network))?.wlanAssociationAttributes;
        Some(Speed { receive: c.ulRxRate / 1000, send: c.ulTxRate / 1000, signal: c.wlanSignalQuality })
    }
}

impl Drop for Joined {
    fn drop(&mut self) {
        let done = match &self.before {
            Some(profile) => self.service.connect(wlan_connection_mode_profile, profile),
            // It was in no network before.
            None => check(unsafe { WlanDisconnect(self.service.handle, &self.service.card, null()) }, "Windows does not leave the network"),
        };
        if let Err(e) = done {
            eprintln!("{e}");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn impossible_networks_are_refused_at_once() {
        for (network, password) in [("", "password123"), ("DIRECT-ab", "short"), ("DIRECT-ab", "ends\u{e9}\u{e9}\u{e9}\u{e9}"), (&"DIRECT-".repeat(6)[..], "password123")] {
            assert!(join(network, password, Duration::ZERO, || false).is_err());
        }
    }

    #[test]
    fn names_cannot_break_out_of_the_profile() {
        let xml = profile("DIRECT-<x>&", "a</keyMaterial>b");
        assert!(xml.contains("DIRECT-&lt;x&gt;&amp;") && xml.matches("</keyMaterial>").count() == 1);
    }
}
