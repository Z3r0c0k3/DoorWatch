//! Native actions for the paired user, including opt-in clipboard synchronization.

pub mod display;

#[derive(Clone, PartialEq, Eq)]
pub struct ClipFile {
    pub name: String,
    pub bytes: Vec<u8>,
}

/// A single UTF-8 text or PNG image, or a list of files with their actual bytes.
#[derive(Clone, PartialEq, Eq)]
pub struct ClipboardItem {
    pub kind: String,
    pub files: Vec<ClipFile>,
}

#[cfg(any(windows, target_os = "macos"))]
mod clipboard;
#[cfg(any(windows, target_os = "macos"))]
mod media;

#[cfg(any(windows, target_os = "macos"))]
pub use {
    clipboard::{
        clipboard_revision, read_clipboard, read_clipboard_auto, write_clipboard,
        write_clipboard_auto,
    },
    media::media_action,
};

// Tauri worker threads do not have AppKit's main loop to drain autoreleased objects.
#[cfg(any(windows, target_os = "macos"))]
fn native_scope<T>(operation: impl FnOnce() -> T) -> T {
    #[cfg(target_os = "macos")]
    {
        objc2::rc::autoreleasepool(|_| operation())
    }
    #[cfg(windows)]
    {
        operation()
    }
}

#[cfg(not(any(windows, target_os = "macos")))]
mod unsupported {
    use super::ClipboardItem;
    const MESSAGE: &str = "Windows 또는 macOS에서만 지원하는 기능이에요.";

    pub fn read_clipboard() -> Result<ClipboardItem, String> {
        Err(MESSAGE.into())
    }
    pub fn write_clipboard(_: ClipboardItem, _: &std::path::Path) -> Result<(), String> {
        Err(MESSAGE.into())
    }
    pub fn clipboard_revision() -> Result<u64, String> {
        Err(MESSAGE.into())
    }
    pub fn read_clipboard_auto(_: u64) -> Result<Option<ClipboardItem>, String> {
        Err(MESSAGE.into())
    }
    pub fn write_clipboard_auto(
        _: ClipboardItem,
        _: &std::path::Path,
        _: u64,
    ) -> Result<Option<u64>, String> {
        Err(MESSAGE.into())
    }
    pub fn media_action(_: &str) -> Result<(), String> {
        Err(MESSAGE.into())
    }
}
#[cfg(not(any(windows, target_os = "macos")))]
pub use unsupported::*;

/// OS actions are an allowlist. No network input is interpreted as a shell command.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Action {
    Ping,
}

pub trait PlatformAdapter {
    fn execute(&self, action: Action) -> &'static str;
}

pub struct LocalAdapter;
impl PlatformAdapter for LocalAdapter {
    fn execute(&self, action: Action) -> &'static str {
        match action {
            Action::Ping => "pong",
        }
    }
}
