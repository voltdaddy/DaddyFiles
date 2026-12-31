//! What the two sides say to each other.

use crate::link::Link;
use crate::{Error, Result};
use serde::{Deserialize, Serialize};

/// What this version speaks. It goes up when something is said in another way than before, and then two rules hold:
/// whoever speaks the newer language uses the older one with an older device, and new kinds of messages are only added at
/// the end of [`Msg`]. So an app that nobody has updated for years still works with a new one.
pub const VERSION: u16 = 1;
/// The oldest language that this version still speaks.
pub const OLDEST: u16 = 1;

/// The language that both speak.
pub fn agree(theirs: u16) -> Result<u16> {
    if theirs < OLDEST { Err(Error::TooOld("The other device has a very old DaddyFiles. Update it there, in the settings.".into())) } else { Ok(theirs.min(VERSION)) }
}

/// Where the last of our kinds of messages stands.
const LAST: u32 = 16;
/// Every file is cut into pieces of this size. Only the last piece of a file is shorter.
pub const CHUNK: u64 = 1024 * 1024;
/// Before anyone has been trusted, this is the most memory that a stranger can make us use.
const MAX_MESSAGE: usize = 48 * 1024 * 1024;
pub const MAX_FILES: usize = 400_000;

pub type TransferId = [u8; 16];
pub type Token = [u8; 32];

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileMeta {
    /// With `/` between folders, never starting with one.
    pub path: String,
    pub size: u64,
    /// Nanoseconds since 1970. Together with the size it tells whether a file is still the same.
    pub changed: i64,
    pub folder: bool,
}

impl FileMeta {
    pub fn chunks(&self) -> u32 {
        if self.folder { 0 } else { self.size.div_ceil(CHUNK) as u32 }
    }
    pub fn chunk_len(&self, chunk: u32) -> usize {
        (self.size - chunk as u64 * CHUNK).min(CHUNK) as usize
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub enum Refusal {
    Declined,
    NoSpace { needed: u64, free: u64 },
    TooMany,
    Other(String),
}

/// What the receiver already has of one file.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Have {
    pub file: u32,
    /// Runs of checked chunks: first, count.
    pub runs: Vec<(u32, u32)>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub enum Msg {
    Hello { version: u16, name: String },
    /// Opens a data connection that belongs to an accepted transfer.
    Data { token: Token },
    Commit([u8; 32]),
    Nonce([u8; 32]),
    Offer { id: TransferId, files: Vec<FileMeta> },
    Accept { token: Token, have: Vec<Have>, finished: Vec<u32> },
    Refuse(Refusal),
    /// From the receiver: checked bytes of the whole transfer, and files finished since the last time.
    Progress { bytes: u64, finished: Vec<u32> },
    /// From the receiver: this chunk arrived damaged.
    Again { file: u32, chunk: u32 },
    /// From the sender: this file cannot be sent.
    Skip { file: u32, why: String },
    /// From the receiver: everything else is on its disk.
    Complete { failed: Vec<(u32, String)> },
    Pause(bool),
    Cancel,
    /// This side cannot go on now. What was checked is kept.
    Broken(String),
    Ping,
    /// In place of an offer: this device makes a Wi-Fi network of its own, and this is the way in.
    /// Empty when it has stopped.
    Direct { network: String, password: String },
    /// Behind an offer: the sender chose the network that both are in. Nobody makes or takes another way.
    Stay,
}

impl Link {
    pub fn say(&self, msg: &Msg) -> Result<()> {
        let body = postcard::to_stdvec(msg).map_err(|e| Error::Protocol(e.to_string()))?;
        if body.len() > MAX_MESSAGE {
            return Err(Error::Protocol("the list of files is too long".into()));
        }
        self.send(&[&(body.len() as u32).to_le_bytes(), &body])
    }

    pub fn hear(&self) -> Result<Msg> {
        loop {
            // Something new that a newer version says beside the rest. Whatever matters it would only say after `agree`.
            if let Some(m) = self.hear_one()? {
                return Ok(m);
            }
        }
    }

    fn hear_one(&self) -> Result<Option<Msg>> {
        let mut len = [0; 4];
        self.receive(&mut len)?;
        let len = u32::from_le_bytes(len) as usize;
        if len > MAX_MESSAGE {
            return Err(Error::Protocol("message too long".into()));
        }
        // Grows as data arrives, so a false length alone costs nothing.
        let mut body = Vec::new();
        while body.len() < len {
            let from = body.len();
            body.resize((from + 256 * 1024).min(len), 0);
            self.receive(&mut body[from..])?;
        }
        match postcard::from_bytes(&body) {
            Ok(m) => Ok(Some(m)),
            Err(_) if postcard::take_from_bytes::<u32>(&body).is_ok_and(|(kind, _)| kind > LAST) => Ok(None),
            Err(e) => Err(Error::Protocol(e.to_string())),
        }
    }
}

/// In front of every chunk on a data connection.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ChunkHead {
    pub file: u32,
    pub chunk: u32,
    pub len: u32,
    pub hash: [u8; 32],
}

impl ChunkHead {
    pub const SIZE: usize = 44;

    pub fn write(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.file.to_le_bytes());
        out.extend_from_slice(&self.chunk.to_le_bytes());
        out.extend_from_slice(&self.len.to_le_bytes());
        out.extend_from_slice(&self.hash);
    }

    pub fn read(b: &[u8; Self::SIZE]) -> Self {
        let n = |i: usize| u32::from_le_bytes(b[i..i + 4].try_into().unwrap());
        ChunkHead { file: n(0), chunk: n(4), len: n(8), hash: b[12..].try_into().unwrap() }
    }
}

/// The six digits on both screens. The connecting side commits to its number before it sees the other one,
/// so someone in the middle cannot search for numbers that give the same digits on both connections.
pub fn compare_code(link: &Link, me: &crate::DeviceId, connecting: bool) -> Result<String> {
    let mine: [u8; 32] = crate::identity::random();
    let unexpected = || Error::Protocol("unexpected answer while comparing".into());
    let (first, second, a, b) = if connecting {
        link.say(&Msg::Commit(*blake3::hash(&mine).as_bytes()))?;
        let Msg::Nonce(theirs) = link.hear()? else { return Err(unexpected()) };
        link.say(&Msg::Nonce(mine))?;
        (mine, theirs, *me, link.peer)
    } else {
        let Msg::Commit(promise) = link.hear()? else { return Err(unexpected()) };
        link.say(&Msg::Nonce(mine))?;
        let Msg::Nonce(theirs) = link.hear()? else { return Err(unexpected()) };
        if *blake3::hash(&theirs).as_bytes() != promise {
            return Err(Error::Crypto("the other device broke its promise".into()));
        }
        (theirs, mine, link.peer, *me)
    };
    let mut h = blake3::Hasher::new_derive_key("daddyfiles 2026 compare digits");
    [&first, &second, &a.0, &b.0].iter().for_each(|p| {
        h.update(&p[..]);
    });
    let n = u64::from_le_bytes(h.finalize().as_bytes()[..8].try_into().unwrap()) % 1_000_000;
    Ok(format!("{n:06}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::link::tests::pair;
    use std::thread;

    #[test]
    fn both_screens_show_the_same_digits() {
        let (a, b, ia, ib) = pair();
        let other = thread::spawn(move || compare_code(&b, &ib, false).unwrap());
        let mine = compare_code(&a, &ia, true).unwrap();
        assert_eq!(mine, other.join().unwrap());
        assert_eq!(mine.len(), 6);
    }

    #[test]
    fn a_newer_device_is_understood() {
        assert_eq!(postcard::to_stdvec(&Msg::Stay).unwrap()[0] as u32, LAST, "count again when a message is added");
        assert_eq!((agree(VERSION).unwrap(), agree(VERSION + 7).unwrap()), (VERSION, VERSION));
        assert!(OLDEST == 0 || agree(OLDEST - 1).is_err());
        let (a, b, ..) = pair();
        let raw = |body: &[u8]| a.send(&[&(body.len() as u32).to_le_bytes(), body]).unwrap();
        // A greeting with something more at its end, then a kind of message that does not exist yet.
        raw(&[&postcard::to_stdvec(&Msg::Hello { version: 9, name: "new".into() }).unwrap()[..], &[1, 2, 3]].concat());
        raw(&[LAST as u8 + 1, 4, 5, 6]);
        a.say(&Msg::Ping).unwrap();
        assert_eq!(b.hear().unwrap(), Msg::Hello { version: 9, name: "new".into() });
        assert_eq!(b.hear().unwrap(), Msg::Ping);
        // Nonsense within a kind that we know is still an error.
        raw(&[4, 1]);
        assert!(b.hear().is_err());
    }

    #[test]
    fn a_changed_number_is_refused() {
        let (a, b, _, ib) = pair();
        let other = thread::spawn(move || compare_code(&b, &ib, false));
        a.say(&Msg::Commit([1; 32])).unwrap();
        a.hear().unwrap();
        a.say(&Msg::Nonce([2; 32])).unwrap();
        assert!(other.join().unwrap().is_err());
    }

    #[test]
    fn chunk_sizes_add_up() {
        for size in [0, 1, CHUNK - 1, CHUNK, CHUNK + 1, 5 * CHUNK + 17] {
            let f = FileMeta { path: "a".into(), size, changed: 0, folder: false };
            assert_eq!((0..f.chunks()).map(|c| f.chunk_len(c) as u64).sum::<u64>(), size);
        }
    }

    #[test]
    fn heads_survive_the_trip() {
        let head = ChunkHead { file: 7, chunk: 90_001, len: 1234, hash: [9; 32] };
        let mut b = Vec::new();
        head.write(&mut b);
        assert_eq!(ChunkHead::read(b[..].try_into().unwrap()), head);
    }
}
