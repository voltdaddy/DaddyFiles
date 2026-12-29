//! A newer version, as the page of the releases on GitHub tells it.
//!
//! `update.json` says what there is, and `update.sig` that it was written by whoever holds the key for it. Both apps
//! fetch the two by themselves and ask here whether to believe them. So nobody who gets into the GitHub account, or into
//! the line, can bring another program onto anybody's phone or PC: he lacks the key, which is not on GitHub.

use ring::signature::{ED25519, UnparsedPublicKey};
use serde::{Deserialize, Serialize};

/// The other half is in `keys/update.key` on the PC where the releases are made.
const KEY: &str = include_str!("update.pub");

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct File {
    /// Its name on the page of the release.
    pub name: String,
    pub size: u64,
    pub sha256: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Update {
    pub version: String,
    /// What is new, for the user.
    pub notes: Vec<String>,
    pub android: File,
    pub windows: File,
}

fn bytes(hex: &str) -> Option<Vec<u8>> {
    let hex = hex.trim();
    (hex.is_ascii() && hex.len() % 2 == 0).then(|| (0..hex.len() / 2).map(|i| u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16).ok()).collect())?
}

/// `1.10.0` is newer than `1.9.3`.
fn number(version: &str) -> Option<[u32; 3]> {
    let parts: Vec<u32> = version.split('.').map(|p| p.parse().ok()).collect::<Option<_>>()?;
    parts.try_into().ok()
}

/// The update, if it is genuine and newer than `have`. `None`: nothing new.
pub fn check(text: &str, signature: &str, have: &str) -> Result<Option<Update>, String> {
    check_with(KEY, text, signature, have)
}

fn check_with(key: &str, text: &str, signature: &str, have: &str) -> Result<Option<Update>, String> {
    let key = bytes(key).ok_or("this DaddyFiles has no key for updates")?;
    let signature = bytes(signature).ok_or("the update is not signed")?;
    UnparsedPublicKey::new(&ED25519, key).verify(text.as_bytes(), &signature).map_err(|_| "This update was not made by VoltDaddy, so it is not installed.")?;
    let u: Update = serde_json::from_str(text).map_err(|e| format!("the update cannot be read: {e}"))?;
    let new = number(&u.version).ok_or("the update has no proper version")?;
    // They become parts of an address and of a path.
    let plain = |n: &str| !n.is_empty() && !n.starts_with('.') && n.bytes().all(|b| b.is_ascii_alphanumeric() || b".-_".contains(&b));
    if ![&u.android, &u.windows].iter().all(|f| plain(&f.name) && f.size > 0 && f.sha256.len() == 64) {
        return Err("the update cannot be read".into());
    }
    Ok((new > number(have).unwrap_or_default()).then_some(u))
}

#[cfg(test)]
mod tests {
    use super::*;
    use ring::rand::SystemRandom;
    use ring::signature::{Ed25519KeyPair, KeyPair};

    fn hex(b: &[u8]) -> String {
        b.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn only_what_is_signed_and_newer() {
        let pair = Ed25519KeyPair::from_pkcs8(Ed25519KeyPair::generate_pkcs8(&SystemRandom::new()).unwrap().as_ref()).unwrap();
        let key = hex(pair.public_key().as_ref());
        let file = |name: &str| File { name: name.into(), size: 5, sha256: "ab".repeat(32) };
        let update = Update { version: "0.10.0".into(), notes: vec!["Faster".into()], android: file("DaddyFiles-0.10.0.apk"), windows: file("DaddyFiles.exe") };
        let text = serde_json::to_string(&update).unwrap();
        let signature = hex(pair.sign(text.as_bytes()).as_ref());
        assert_eq!(check_with(&key, &text, &signature, "0.9.12"), Ok(Some(update.clone())));
        assert_eq!(check_with(&key, &text, &format!("{signature}\r\n"), "0.10.0"), Ok(None), "the same version is nothing new");
        assert_eq!(check_with(&key, &text, &signature, "1.0.0"), Ok(None), "never back to an older one");

        assert!(check_with(&key, &text.replace("Faster", "Slower"), &signature, "0.9.0").is_err(), "a changed text");
        assert!(check_with(&key, &text, &"00".repeat(64), "0.9.0").is_err() && check_with(&key, &text, "", "0.9.0").is_err() && check_with(&key, &text, "zz\u{e9}", "0.9.0").is_err());
        assert!(check(&text, &signature, "0.9.0").is_err(), "signed by somebody else");

        let bad = serde_json::to_string(&Update { windows: file("../DaddyFiles.exe"), ..update }).unwrap();
        assert!(check_with(&key, &bad, &hex(pair.sign(bad.as_bytes()).as_ref()), "0.9.0").is_err(), "a name that leads elsewhere");
    }

    #[test]
    fn versions_are_numbers() {
        assert!(number("0.10.0") > number("0.9.9") && number("1.0.0") > number("0.99.0"));
        assert!(["", "1", "1.2", "1.2.3.4", "1.2.x", "-1.0.0"].iter().all(|v| number(v).is_none()));
        assert_eq!(bytes(KEY).map(|k| k.len()), Some(32));
    }
}
