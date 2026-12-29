//! Small pictures of files, from Windows itself. It knows how to look into photos, videos and documents, turns photos
//! the right way up, and remembers what it has made, so even a folder of camera videos is there at once.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock, mpsc};
use windows::Win32::Foundation::SIZE;
use windows::Win32::Graphics::Gdi::{BITMAP, BITMAPINFO, BITMAPINFOHEADER, DIB_RGB_COLORS, DeleteObject, GetDC, GetDIBits, GetObjectW, HBITMAP, ReleaseDC};
use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx};
use windows::Win32::UI::Shell::{IShellItemImageFactory, SHCreateItemFromParsingName, SIIGBF_BIGGERSIZEOK, SIIGBF_ICONONLY, SIIGBF_THUMBNAILONLY};
use windows::core::{Error, HSTRING, Result};

struct Job {
    path: PathBuf,
    size: i32,
    icon: bool,
    answer: Box<dyn FnOnce(Option<Vec<u8>>) + Send>,
}

/// `icon`: the sign of its kind, for files that have no picture. The answer is a BMP file.
pub fn ask(path: PathBuf, size: i32, icon: bool, answer: impl FnOnce(Option<Vec<u8>>) + Send + 'static) {
    static JOBS: OnceLock<mpsc::Sender<Job>> = OnceLock::new();
    let jobs = JOBS.get_or_init(|| {
        let (to, from) = mpsc::channel::<Job>();
        let from = Arc::new(Mutex::new(from));
        for _ in 0..3 {
            let from = from.clone();
            std::thread::spawn(move || {
                // The shell needs this once on every thread that asks it something.
                let _ = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) };
                loop {
                    let next = from.lock().unwrap().recv();
                    let Ok(job) = next else { return };
                    // Windows sometimes says "not yet" to the very first question. A sign exists for every file, so it is asked again.
                    let again = if job.icon { 4 } else { 1 };
                    let found = (0..again).find_map(|n| {
                        std::thread::sleep(std::time::Duration::from_millis(n * 80));
                        picture(&job.path, job.size, job.icon).ok()
                    });
                    (job.answer)(found);
                }
            });
        }
        to
    });
    let _ = jobs.send(Job { path, size: size.clamp(16, 1600), icon, answer: Box::new(answer) });
}

fn picture(path: &Path, size: i32, icon: bool) -> Result<Vec<u8>> {
    unsafe {
        let item: IShellItemImageFactory = SHCreateItemFromParsingName(&HSTRING::from(path.as_os_str()), None)?;
        let bitmap = item.GetImage(SIZE { cx: size, cy: size }, if icon { SIIGBF_ICONONLY } else { SIIGBF_THUMBNAILONLY | SIIGBF_BIGGERSIZEOK })?;
        let file = as_bmp(bitmap);
        let _ = DeleteObject(bitmap.into());
        file.ok_or_else(Error::empty)
    }
}

unsafe fn as_bmp(bitmap: HBITMAP) -> Option<Vec<u8>> {
    let mut about = BITMAP::default();
    if unsafe { GetObjectW(bitmap.into(), size_of::<BITMAP>() as i32, Some((&raw mut about).cast())) } == 0 {
        return None;
    }
    let (w, h) = (about.bmWidth, about.bmHeight.abs());
    if w <= 0 || h <= 0 || w > 8192 || h > 8192 {
        return None;
    }
    let mut dots = vec![0u8; w as usize * h as usize * 4];
    // A negative height means that the first line is the upper one.
    let mut info = BITMAPINFO { bmiHeader: BITMAPINFOHEADER { biSize: size_of::<BITMAPINFOHEADER>() as u32, biWidth: w, biHeight: -h, biPlanes: 1, biBitCount: 32, ..Default::default() }, ..Default::default() };
    let lines = unsafe {
        let screen = GetDC(None);
        let lines = GetDIBits(screen, bitmap, 0, h as u32, Some(dots.as_mut_ptr().cast()), &mut info, DIB_RGB_COLORS);
        ReleaseDC(None, screen);
        lines
    };
    (lines == h).then(|| bmp(w, h, dots))
}

/// Windows gives colours that are already multiplied with how much they cover. Files hold them plain.
fn bmp(w: i32, h: i32, mut dots: Vec<u8>) -> Vec<u8> {
    let covered = dots.chunks_exact(4).any(|d| d[3] != 0);
    for d in dots.chunks_exact_mut(4) {
        match d[3] {
            _ if !covered => d[3] = 255,
            0 | 255 => {}
            a => d[..3].iter_mut().for_each(|c| *c = (*c as u32 * 255 / a as u32).min(255) as u8),
        }
    }
    const HEAD: u32 = 14 + 108;
    let mut out = Vec::with_capacity(HEAD as usize + dots.len());
    out.extend(b"BM");
    for n in [HEAD + dots.len() as u32, 0, HEAD, 108, w as u32, -h as u32, 1 | 32 << 16, 3, dots.len() as u32, 0, 0, 0, 0, 0x00FF0000, 0x0000FF00, 0x000000FF, 0xFF000000, 0x73524742] {
        out.extend(n.to_le_bytes());
    }
    out.resize(HEAD as usize, 0);
    out.extend(dots);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wait(path: &Path, icon: bool) -> Option<Vec<u8>> {
        let (to, from) = mpsc::channel();
        ask(path.into(), 64, icon, move |b| drop(to.send(b)));
        from.recv_timeout(std::time::Duration::from_secs(20)).expect("an answer")
    }

    #[test]
    fn pictures_have_pictures_and_other_files_have_signs() {
        let dir = std::env::temp_dir().join(format!("daddyfiles-thumb-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (red, text) = (dir.join("red.bmp"), dir.join("words.txt"));
        std::fs::write(&red, bmp(80, 40, [0, 0, 255, 255].repeat(80 * 40))).unwrap();
        std::fs::write(&text, "words").unwrap();
        let picture = wait(&red, false).expect("a thumbnail");
        let n = |at: usize| i32::from_le_bytes(picture[at..at + 4].try_into().unwrap());
        // Its shape is kept, and red is still red.
        assert_eq!(n(18), -2 * n(22), "twice as wide as tall");
        let middle = &picture[122 + picture[122..].len() / 8 * 4..][..4];
        assert!(middle[2] > 240 && middle[0] < 15 && middle[3] == 255, "{middle:?}");
        assert!(wait(&text, true).is_some());
        assert!(wait(&dir.join("not there"), false).is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
