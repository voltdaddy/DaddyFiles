//! How far away other devices are. Wi-Fi cannot tell, so every open app calls out softly over Bluetooth,
//! and the strength in which that arrives gives the distance. An estimate: walls count as distance too.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use windows::Devices::Bluetooth::Advertisement::{BluetoothLEAdvertisementPublisher, BluetoothLEAdvertisementReceivedEventArgs, BluetoothLEAdvertisementWatcher, BluetoothLEManufacturerData, BluetoothLEScanningMode};
use windows::Foundation::TypedEventHandler;
use windows::Storage::Streams::{DataReader, DataWriter};

/// The number that Bluetooth keeps for those who have none of their own.
const COMPANY: u16 = 0xFFFF;
const MAGIC: &[u8] = b"DF\x01";
/// The way into a network that a phone makes: who, for whom, the end of its name, its password, its channel.
const DOOR: &[u8] = b"DF\x02";
/// The same for a hotspot, which Android names in its own way: who, for whom, the four digits of its name, its password.
const SHARED: &[u8] = b"DF\x03";

/// As much of a name as fits, without half a letter at the end.
fn cut(name: &str, most: usize) -> &str {
    &name[..(0..=most.min(name.len())).rev().find(|n| name.is_char_boundary(*n)).unwrap_or(0)]
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|b| format!("{b:02x}")).collect()
}

/// The call ends when this is dropped.
pub struct Call(BluetoothLEAdvertisementPublisher);

/// `None` when this PC has no Bluetooth, or when it is off. Then the phone shows it at no particular distance.
pub fn call(id: &str, name: &str) -> Option<Call> {
    let own: Vec<u8> = (0..8).map(|i| u8::from_str_radix(id.get(i * 2..i * 2 + 2)?, 16).ok()).collect::<Option<_>>()?;
    (|| -> windows::core::Result<Call> {
        let data = DataWriter::new()?;
        data.WriteBytes(MAGIC)?;
        data.WriteBytes(&own)?;
        // Not a phone. Then the name, so that it can be shown before there is any network between the two.
        data.WriteBytes(&[0])?;
        data.WriteBytes(cut(name, 15).as_bytes())?;
        let caller = BluetoothLEAdvertisementPublisher::new()?;
        caller.Advertisement()?.ManufacturerData()?.Append(&BluetoothLEManufacturerData::Create(COMPANY, &data.DetachBuffer()?)?)?;
        caller.Start()?;
        Ok(Call(caller))
    })()
    .ok()
}

impl Drop for Call {
    fn drop(&mut self) {
        let _ = self.0.Stop();
    }
}

/// What was heard lately: the first letters of a device's id, and how strongly.
#[derive(Clone, Default)]
pub struct Heard(Arc<Mutex<Ears>>);

#[derive(Default)]
struct Ears {
    voices: HashMap<String, Voice>,
    /// By the first four bytes of the id, as eight letters.
    doors: HashMap<String, Door>,
}

struct Door {
    network: String,
    password: String,
    /// Empty when it is open for everybody.
    target: String,
    at: Instant,
}

struct Voice {
    strength: f32,
    at: Instant,
    name: String,
    phone: bool,
    /// From 0 (side by side) to 1 (other end of the house). Moves only when it is worth moving something on the screen.
    far: f32,
}

impl Heard {
    fn take(&self, data: &[u8], strength: i16, now: Instant) {
        let mut ears = self.0.lock().unwrap();
        if let Some(d) = data.strip_prefix(DOOR).filter(|d| d.len() == 23) {
            let (whose, target) = (hex(&d[..4]), hex(&d[4..8]));
            let plain = |b: &[u8]| b.iter().all(u8::is_ascii_alphanumeric).then(|| String::from_utf8_lossy(b).into_owned());
            if let (Some(network), Some(password)) = (plain(&d[8..12]), plain(&d[12..22])) {
                let target = if target == "00000000" { String::new() } else { target };
                ears.doors.insert(whose, Door { network: format!("DIRECT-DF-{network}"), password, target, at: now });
            }
            return;
        }
        if let Some(d) = data.strip_prefix(SHARED).filter(|d| d.len() == 24) {
            let (target, digits) = (hex(&d[4..7]), hex(&d[7..9]));
            if d[9..].iter().all(u8::is_ascii_alphanumeric) && digits.bytes().all(|b| b.is_ascii_digit()) {
                let target = if target == "000000" { String::new() } else { target };
                ears.doors.insert(hex(&d[..4]), Door { network: format!("AndroidShare_{digits}"), password: String::from_utf8_lossy(&d[9..]).into_owned(), target, at: now });
            }
            return;
        }
        let Some(rest) = data.strip_prefix(MAGIC) else { return };
        let Some((id, more)) = rest.split_at_checked(8) else { return };
        // 127 means that Windows does not know.
        if !(-120..=20).contains(&strength) {
            return;
        }
        let far = |s: f32| ((-45.0 - s) / 43.0).clamp(0.0, 1.0);
        let strength = strength as f32;
        let voice = ears.voices.entry(hex(id)).or_insert(Voice { strength, at: now, name: String::new(), phone: false, far: far(strength) });
        // Older versions say only who they are.
        if let Some((kind, name)) = more.split_first() {
            voice.phone = kind & 1 == 1;
            voice.name = String::from_utf8_lossy(name).chars().filter(|c| !c.is_control()).collect();
        }
        // One measurement jumps about a lot; many together do not. After a long silence it starts anew.
        voice.strength = if now - voice.at > Duration::from_secs(8) { strength } else { voice.strength + (strength - voice.strength) * 0.18 };
        voice.at = now;
        if (voice.far - far(voice.strength)).abs() > 0.05 {
            voice.far = far(voice.strength);
        }
    }

    /// Everybody who is heard now, for the screen. `me` is the id of this PC: a door that is meant for somebody else is left out.
    pub fn list(&self, me: &str, now: Instant) -> serde_json::Value {
        let mut ears = self.0.lock().unwrap();
        ears.voices.retain(|_, v| now - v.at < Duration::from_secs(9));
        ears.doors.retain(|_, d| now - d.at < Duration::from_secs(4));
        let mut all: Vec<_> = ears.voices.iter().filter(|(id, _)| !me.starts_with(*id)).collect();
        all.sort_by_key(|(id, _)| *id);
        let door = |id: &str| ears.doors.get(id.get(..8)?).filter(|d| d.target.is_empty() || me.starts_with(&d.target)).map(|d| serde_json::json!({ "network": d.network, "password": d.password, "calls": !d.target.is_empty() }));
        // Whole hundredths, so that the same distance is also the same text.
        all.into_iter().map(|(id, v)| serde_json::json!({ "short": id, "name": v.name, "phone": v.phone, "far": (v.far * 100.0).round() / 100.0, "door": door(id) })).collect()
    }
}

/// Listening ends when this is dropped.
pub struct Ear(BluetoothLEAdvertisementWatcher);

pub fn listen(heard: &Heard) -> Option<Ear> {
    let heard = heard.clone();
    (|| -> windows::core::Result<Ear> {
        let watcher = BluetoothLEAdvertisementWatcher::new()?;
        // Only listens, and asks nobody anything: that leaves the air to Wi-Fi.
        watcher.SetScanningMode(BluetoothLEScanningMode::Passive)?;
        watcher.Received(&TypedEventHandler::<BluetoothLEAdvertisementWatcher, BluetoothLEAdvertisementReceivedEventArgs>::new(move |_, said| {
            if let Some(said) = said.as_ref() {
                let ours = said.Advertisement()?.GetManufacturerDataByCompanyId(COMPANY)?;
                for i in 0..ours.Size()? {
                    let buffer = ours.GetAt(i)?.Data()?;
                    let mut data = vec![0; buffer.Length()? as usize];
                    DataReader::FromBuffer(&buffer)?.ReadBytes(&mut data)?;
                    heard.take(&data, said.RawSignalStrengthInDBm()?, Instant::now());
                }
            }
            Ok(())
        }))?;
        watcher.Start()?;
        Ok(Ear(watcher))
    })()
    .ok()
}

impl Drop for Ear {
    fn drop(&mut self) {
        let _ = self.0.Stop();
    }
}

#[cfg(test)]
mod tests {
    use super::{DOOR, Heard, MAGIC, SHARED, cut};
    use std::time::{Duration, Instant};
    use windows::Devices::Bluetooth::Advertisement::BluetoothLEAdvertisementPublisherStatus as Status;

    fn far(heard: &Heard, id: &str, now: Instant) -> f64 {
        heard.list("ff", now).as_array().unwrap().iter().find(|h| h["short"] == id).unwrap()["far"].as_f64().unwrap()
    }

    #[test]
    fn stronger_is_nearer_and_strangers_do_not_count() {
        let (heard, now) = (Heard::default(), Instant::now());
        let from = |n: u8| [MAGIC, &[n; 8]].concat();
        heard.take(&from(1), -45, now);
        heard.take(&from(2), -88, now);
        heard.take(b"XX\x0112345678", -50, now);
        heard.take(&from(3)[..6], -50, now);
        heard.take(&from(4), 127, now);
        assert_eq!(heard.list("ff", now).as_array().unwrap().len(), 2);
        assert_eq!((far(&heard, "0101010101010101", now), far(&heard, "0202020202020202", now)), (0.0, 1.0));
        // A single wrong measurement hardly moves it, a lasting change does.
        let at = |ms| now + Duration::from_millis(ms);
        heard.take(&from(1), -88, at(100));
        assert!(far(&heard, "0101010101010101", at(100)) < 0.25);
        (0..40).for_each(|i| heard.take(&from(1), -88, at(200 + i * 100)));
        assert!(far(&heard, "0101010101010101", at(4100)) > 0.9);
        assert_eq!(heard.list("ff", at(30_000)), serde_json::json!([]), "gone after a silence");
    }

    #[test]
    fn a_phone_says_its_name_and_the_way_in() {
        let (heard, now) = (Heard::default(), Instant::now());
        // As Near.kt writes it.
        let door = |target: [u8; 4]| [DOOR, &[7; 4], &target, b"NQ2R", b"abcdefghjk", &[149]].concat();
        heard.take(&[MAGIC, &[7; 8], &[1], "Rafi ✓".as_bytes()].concat(), -60, now);
        assert_eq!(heard.list("0909090909", now)[0]["door"], serde_json::Value::Null);
        heard.take(&door([0; 4]), -60, now);
        let all = heard.list("0909090909", now);
        assert_eq!((&all[0]["name"], &all[0]["phone"]), (&"Rafi ✓".into(), &true.into()));
        assert_eq!(all[0]["door"], serde_json::json!({ "network": "DIRECT-DF-NQ2R", "password": "abcdefghjk", "calls": false }));
        // One that calls this PC in, and one that is meant for another.
        let shared = [SHARED, &[7; 4], &[9; 3], &[0x47, 0x84], b"abcdefghjkmnpq2"].concat();
        assert!(shared.len() <= 27, "no more fits into one call");
        heard.take(&shared, -60, now);
        assert_eq!(heard.list("0909090909", now)[0]["door"], serde_json::json!({ "network": "AndroidShare_4784", "password": "abcdefghjkmnpq2", "calls": true }));
        assert_eq!(heard.list("0808080808", now)[0]["door"], serde_json::Value::Null);
        heard.take(&door([9; 4]), -60, now);
        assert_eq!(heard.list("0909090909", now)[0]["door"]["calls"], true);
        assert_eq!(heard.list("0808080808", now)[0]["door"], serde_json::Value::Null);
        assert_eq!(heard.list("0909090909", now + Duration::from_secs(5))[0]["door"], serde_json::Value::Null, "a door does not stay open unheard");
        // Not something that could end up in a network's settings.
        heard.take(&[DOOR, &[7; 4], &[0; 4], b"N\"2R", b"abcdefghjk", &[149]].concat(), -60, now + Duration::from_secs(5));
        assert_eq!(heard.list("0909090909", now + Duration::from_secs(5))[0]["door"], serde_json::Value::Null);
        assert_eq!((cut("Nadia ✓✓", 9), cut("PC", 15)), ("Nadia ✓", "PC"));
    }

    #[test]
    #[ignore = "needs a PC with Bluetooth switched on"]
    fn windows_sends_the_call() {
        let call = super::call("0102030405060708", "A PC with a long name").expect("a call");
        let end = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while call.0.Status().unwrap() != Status::Started && std::time::Instant::now() < end {
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        assert_eq!(call.0.Status().unwrap(), Status::Started);
    }
}
