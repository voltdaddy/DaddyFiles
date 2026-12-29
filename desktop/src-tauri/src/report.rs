//! What a user can send when something went wrong. Nothing is ever sent by itself.

use std::path::Path;
use std::{env, fs, panic};

/// A fault leaves a few lines behind, for the next start.
pub fn watch(home: &Path) {
    let to = home.join("fault.txt");
    let usual = panic::take_hook();
    panic::set_hook(Box::new(move |fault| {
        let _ = fs::write(&to, plain(&fault.to_string()));
        usual(fault);
    }));
}

/// Without names of files and folders: those are nobody's business.
fn plain(text: &str) -> String {
    let path = |w: &str| w.contains(":\\") || w.contains("\\\\") || (w.contains('\\') && w.len() > 3);
    text.lines().map(|l| l.split(' ').map(|w| if path(w) && !w.contains(".rs:") { "(a path)" } else { w }).collect::<Vec<_>>().join(" ")).collect::<Vec<_>>().join("\n")
}

pub fn text(home: &Path) -> String {
    let windows = std::process::Command::new("cmd").args(["/c", "ver"]).output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default();
    let fault = fs::read_to_string(home.join("fault.txt")).unwrap_or_else(|_| "none".into());
    format!("DaddyFiles {} for PC, {}\n{windows}\n\nLast fault of the program:\n{fault}\n\nWhat happened:\n", env!("CARGO_PKG_VERSION"), env::consts::ARCH)
}

#[cfg(test)]
mod tests {
    #[test]
    fn says_nothing_about_files() {
        let t = super::plain("panicked at core\\src\\store.rs:12:5:\ncannot open C:\\Users\\me\\tax.pdf now");
        assert_eq!(t, "panicked at core\\src\\store.rs:12:5:\ncannot open (a path) now");
    }
}
