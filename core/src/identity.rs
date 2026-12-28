//! Who this device is, and which other devices the user has confirmed.

use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fmt;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use std::sync::Mutex;

/// The hash of a device's certificate. Nobody can claim it without that device's private key.
#[derive(Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct DeviceId(pub [u8; 32]);

impl DeviceId {
    pub fn of_certificate(der: &[u8]) -> Self {
        DeviceId(*blake3::hash(der).as_bytes())
    }
}

impl fmt::Display for DeviceId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        self.0.iter().try_for_each(|b| write!(f, "{b:02x}"))
    }
}

impl fmt::Debug for DeviceId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", &self.to_string()[..8])
    }
}

impl FromStr for DeviceId {
    type Err = Error;
    fn from_str(s: &str) -> Result<Self> {
        let bad = || Error::Protocol("not a device id".into());
        if s.len() != 64 || !s.is_ascii() {
            return Err(bad());
        }
        let mut out = [0; 32];
        for (i, b) in out.iter_mut().enumerate() {
            *b = u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).map_err(|_| bad())?;
        }
        Ok(DeviceId(out))
    }
}

impl Serialize for DeviceId {
    fn serialize<S: serde::Serializer>(&self, s: S) -> std::result::Result<S::Ok, S::Error> {
        s.collect_str(self)
    }
}

impl<'de> Deserialize<'de> for DeviceId {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> std::result::Result<Self, D::Error> {
        String::deserialize(d)?.parse().map_err(serde::de::Error::custom)
    }
}

/// This device's certificate and private key, both as DER.
#[derive(Clone)]
pub struct Identity {
    pub certificate: Vec<u8>,
    pub key: Vec<u8>,
    pub id: DeviceId,
}

#[derive(Serialize, Deserialize)]
struct Stored {
    certificate: Vec<u8>,
    key: Vec<u8>,
}

impl Identity {
    pub fn create() -> Result<Self> {
        let made = rcgen::generate_simple_self_signed(vec!["daddyfiles".to_string()]).map_err(|e| Error::Crypto(e.to_string()))?;
        let certificate = made.cert.der().to_vec();
        Ok(Identity { id: DeviceId::of_certificate(&certificate), certificate, key: made.signing_key.serialize_der() })
    }

    /// Reads the identity in `folder`, or makes one the first time.
    pub fn open(folder: &Path) -> Result<Self> {
        let path = folder.join("identity.json");
        match fs::read(&path) {
            Ok(bytes) => {
                let s: Stored = serde_json::from_slice(&bytes).map_err(|e| Error::Crypto(format!("identity.json: {e}")))?;
                Ok(Identity { id: DeviceId::of_certificate(&s.certificate), certificate: s.certificate, key: s.key })
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let me = Self::create()?;
                save_json(&path, &Stored { certificate: me.certificate.clone(), key: me.key.clone() })?;
                Ok(me)
            }
            Err(e) => Err(e.into()),
        }
    }
}

/// Replaces a file in one step, so that a crash leaves the old one or the new one, never half of one.
pub(crate) fn save_json<T: Serialize>(path: &Path, value: &T) -> Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let next = path.with_extension("new");
    let mut file = fs::File::create(&next)?;
    file.write_all(&serde_json::to_vec(value).map_err(|e| Error::Protocol(e.to_string()))?)?;
    file.sync_all()?;
    drop(file);
    fs::rename(&next, path)?;
    Ok(())
}

/// A device whose number the user has compared.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct Peer {
    pub name: String,
    /// Take files from it without asking.
    #[serde(default)]
    pub auto_accept: bool,
    /// Where it was last reached.
    #[serde(default)]
    pub address: Option<std::net::SocketAddr>,
}

pub struct Peers {
    path: PathBuf,
    list: Mutex<BTreeMap<DeviceId, Peer>>,
}

impl Peers {
    pub fn open(folder: &Path) -> Self {
        let path = folder.join("peers.json");
        // A damaged list means that devices are confirmed again. That is safe; trusting a guess is not.
        let list = fs::read(&path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        Peers { path, list: Mutex::new(list) }
    }

    pub fn get(&self, id: &DeviceId) -> Option<Peer> {
        self.list.lock().unwrap().get(id).cloned()
    }

    pub fn all(&self) -> Vec<(DeviceId, Peer)> {
        self.list.lock().unwrap().iter().map(|(k, v)| (*k, v.clone())).collect()
    }

    pub fn put(&self, id: DeviceId, peer: Peer) -> Result<()> {
        let mut list = self.list.lock().unwrap();
        if list.get(&id) == Some(&peer) {
            return Ok(());
        }
        list.insert(id, peer);
        save_json(&self.path, &*list)
    }

    pub fn forget(&self, id: &DeviceId) -> Result<()> {
        let mut list = self.list.lock().unwrap();
        list.remove(id);
        save_json(&self.path, &*list)
    }
}

pub(crate) fn random<const N: usize>() -> [u8; N] {
    let mut out = [0; N];
    getrandom::fill(&mut out).expect("the system has no random numbers");
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_stays_the_same_after_reopening() {
        let dir = tempfile::tempdir().unwrap();
        let first = Identity::open(dir.path()).unwrap();
        assert_eq!(first.id, Identity::open(dir.path()).unwrap().id);
        assert_ne!(first.id, Identity::create().unwrap().id);
        assert_eq!(first.id, first.id.to_string().parse().unwrap());
    }

    #[test]
    fn a_damaged_peer_list_trusts_nobody() {
        let dir = tempfile::tempdir().unwrap();
        let id = DeviceId([7; 32]);
        Peers::open(dir.path()).put(id, Peer { name: "PC".into(), auto_accept: true, address: None }).unwrap();
        assert!(Peers::open(dir.path()).get(&id).unwrap().auto_accept);
        fs::write(dir.path().join("peers.json"), b"{\"broken").unwrap();
        assert!(Peers::open(dir.path()).get(&id).is_none());
    }
}
