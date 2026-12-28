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

/// The call ends when this is dropped.
pub struct Call(BluetoothLEAdvertisementPublisher);

/// `None` when this PC has no Bluetooth, or when it is off. Then the phone shows it at no particular distance.
pub fn call(id: &str) -> Option<Call> {
    let own: Vec<u8> = (0..8).map(|i| u8::from_str_radix(id.get(i * 2..i * 2 + 2)?, 16).ok()).collect::<Option<_>>()?;
    (|| -> windows::core::Result<Call> {
        let data = DataWriter::new()?;
        data.WriteBytes(MAGIC)?;
        data.WriteBytes(&own)?;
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
pub struct Heard(Arc<Mutex<HashMap<String, Voice>>>);

struct Voice {
    strength: f32,
    at: Instant,
    /// From 0 (side by side) to 1 (other end of the house). Moves only when it is worth moving something on the screen.
    far: f32,
}

impl Heard {
    fn take(&self, data: &[u8], strength: i16, now: Instant) {
        let Some(id) = data.strip_prefix(MAGIC).and_then(|d| d.get(..8)) else { return };
        // 127 means that Windows does not know.
        if !(-120..=20).contains(&strength) {
            return;
        }
        let id: String = id.iter().map(|b| format!("{b:02x}")).collect();
        let far = |s: f32| ((-45.0 - s) / 43.0).clamp(0.0, 1.0);
        let strength = strength as f32;
        let mut all = self.0.lock().unwrap();
        let voice = all.entry(id).or_insert(Voice { strength, at: now, far: far(strength) });
        // One measurement jumps about a lot; many together do not. After a long silence it starts anew.
        voice.strength = if now - voice.at > Duration::from_secs(8) { strength } else { voice.strength + (strength - voice.strength) * 0.18 };
        voice.at = now;
        if (voice.far - far(voice.strength)).abs() > 0.05 {
            voice.far = far(voice.strength);
        }
    }

    /// By the first letters of the id, as whole hundredths, so that the same distance is also the same text.
    pub fn distances(&self) -> serde_json::Value {
        self.0.lock().unwrap().iter().map(|(id, v)| (id.clone(), serde_json::json!((v.far * 100.0).round() / 100.0))).collect::<serde_json::Map<_, _>>().into()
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
    use super::{Heard, MAGIC};
    use std::time::{Duration, Instant};
    use windows::Devices::Bluetooth::Advertisement::BluetoothLEAdvertisementPublisherStatus as Status;

    #[test]
    fn stronger_is_nearer_and_strangers_do_not_count() {
        let (heard, now) = (Heard::default(), Instant::now());
        let from = |n: u8| [MAGIC, &[n; 8]].concat();
        heard.take(&from(1), -45, now);
        heard.take(&from(2), -88, now);
        heard.take(b"XX\x0112345678", -50, now);
        heard.take(&from(3)[..6], -50, now);
        heard.take(&from(4), 127, now);
        assert_eq!(heard.distances(), serde_json::json!({ "0101010101010101": 0.0, "0202020202020202": 1.0 }));
        // A single wrong measurement hardly moves it, a lasting change does.
        heard.take(&from(1), -88, now + Duration::from_millis(100));
        assert!(heard.distances()["0101010101010101"].as_f64().unwrap() < 0.25);
        for i in 0..40 {
            heard.take(&from(1), -88, now + Duration::from_millis(200 + i * 100));
        }
        assert!(heard.distances()["0101010101010101"].as_f64().unwrap() > 0.9);
    }

    #[test]
    #[ignore = "needs a PC with Bluetooth switched on"]
    fn windows_sends_the_call() {
        let call = super::call("0102030405060708").expect("a call");
        let end = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while call.0.Status().unwrap() != Status::Started && std::time::Instant::now() < end {
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        assert_eq!(call.0.Status().unwrap(), Status::Started);
    }
}
