use super::{BUSY, ClipFile, MAX_BYTES, MAX_FILES, OVERSIZE, TOO_MANY};
use std::{
    fs::{self, File},
    io::{Read, Write},
    path::{Path, PathBuf},
};
use tempfile::TempDir;

const INVALID_NAME: &str = "Windows와 Mac에서 모두 사용할 수 있는 파일명으로 변경해 주세요.";
pub(super) const UNSUPPORTED_FILE: &str = "폴더와 링크를 제외한 로컬 파일만 전송할 수 있어요.";
const READ_ERROR: &str = "복사된 파일을 읽지 못했어요.";
const WRITE_ERROR: &str = "전송받은 파일을 저장하지 못했어요.";

fn read_error(error: std::io::Error) -> &'static str {
    match error.kind() {
        #[cfg(target_os = "macos")]
        std::io::ErrorKind::PermissionDenied =>
            "파일을 읽을 권한이 없어요. Mac의 시스템 설정 → 개인정보 보호 및 보안 → 파일 및 폴더에서 Front PORTAL의 접근을 확인한 뒤 다시 복사해 주세요.",
        std::io::ErrorKind::NotFound =>
            "원본 파일을 찾을 수 없어요. 파일을 이 컴퓨터에 내려받은 뒤 다시 복사해 주세요.",
        _ => READ_ERROR,
    }
}

/// Accept only a portable basename, including when a Mac stages a Windows upload.
pub(super) fn check_name(name: &str) -> Result<(), String> {
    if name.chars().count() > 200 || name.encode_utf16().count() > 255 {
        return Err("파일명이 너무 길어요. 이름을 줄여 주세요.".into());
    }
    if name.is_empty()
        || name.ends_with(['.', ' '])
        || name.contains(['/', '\\', ':', '<', '>', '"', '|', '?', '*'])
        || name.chars().any(char::is_control)
    {
        return Err(INVALID_NAME.into());
    }
    let stem = name
        .split('.')
        .next()
        .unwrap_or_default()
        .trim_end()
        .to_ascii_uppercase();
    let numbered_device = stem
        .strip_prefix("COM")
        .or_else(|| stem.strip_prefix("LPT"))
        .is_some_and(|suffix| {
            matches!(
                suffix,
                "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9" | "¹" | "²" | "³"
            )
        });
    if numbered_device
        || matches!(
            stem.as_str(),
            "CON" | "AUX" | "NUL" | "PRN" | "CONIN$" | "CONOUT$"
        )
    {
        return Err(INVALID_NAME.into());
    }
    Ok(())
}

fn check_path(path: &Path) -> Result<(), String> {
    if !path.is_absolute()
        || path
            .components()
            .any(|part| part == std::path::Component::ParentDir)
    {
        return Err(UNSUPPORTED_FILE.into());
    }
    #[cfg(windows)]
    {
        use std::path::{Component, Prefix};
        // Avoid opening device paths and remote UNC shares from the clipboard.
        if !matches!(path.components().next(), Some(Component::Prefix(prefix))
            if matches!(prefix.kind(), Prefix::Disk(_) | Prefix::VerbatimDisk(_)))
        {
            return Err(UNSUPPORTED_FILE.into());
        }
    }
    Ok(())
}

pub(super) fn read(paths: &[PathBuf]) -> Result<Vec<ClipFile>, String> {
    if !(1..=MAX_FILES).contains(&paths.len()) {
        return Err(TOO_MANY.into());
    }
    let mut remaining = MAX_BYTES;
    let mut files = Vec::with_capacity(paths.len());
    for path in paths {
        check_path(path)?;
        let name = path
            .file_name()
            .and_then(|s| s.to_str())
            .ok_or(INVALID_NAME)?;
        check_name(name)?;
        let meta = fs::symlink_metadata(path).map_err(read_error)?;
        if !meta.is_file() {
            return Err(UNSUPPORTED_FILE.into());
        }
        if meta.len() > remaining as u64 {
            return Err(OVERSIZE.into());
        }
        // The file may have grown since the metadata check.
        let mut bytes = Vec::new();
        File::open(path)
            .map_err(read_error)?
            .take(remaining as u64 + 1)
            .read_to_end(&mut bytes)
            .map_err(read_error)?;
        remaining = remaining.checked_sub(bytes.len()).ok_or(OVERSIZE)?;
        files.push(ClipFile {
            name: name.into(),
            bytes,
        });
    }
    Ok(files)
}

/// A TempDir rolls back partial transfers until the native pasteboard accepts the list.
pub(super) fn stage(
    root: &Path,
    files: impl Iterator<Item = ClipFile>,
) -> Result<(TempDir, Vec<PathBuf>), String> {
    fs::create_dir_all(root).map_err(|_| WRITE_ERROR)?;
    if !fs::symlink_metadata(root).is_ok_and(|meta| meta.is_dir()) {
        return Err(WRITE_ERROR.into());
    }
    let mut builder = tempfile::Builder::new();
    builder.prefix("clip-").rand_bytes(22);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        builder.permissions(fs::Permissions::from_mode(0o700));
    }
    let folder = builder.tempdir_in(root).map_err(|_| WRITE_ERROR)?;
    let mut paths = Vec::new();
    for (i, file) in files.enumerate() {
        check_name(&file.name)?;
        // Filesystems may normalize distinct Unicode spellings to the same name.
        let directory = folder.path().join(i.to_string());
        fs::create_dir(&directory).map_err(|_| WRITE_ERROR)?;
        let path = directory.join(file.name);
        let mut handle = File::create_new(&path).map_err(|_| WRITE_ERROR)?;
        handle.write_all(&file.bytes).map_err(|_| WRITE_ERROR)?;
        paths.push(path);
    }
    Ok((folder, paths))
}

#[cfg(target_os = "macos")]
pub(super) fn publish(
    clipboard: &mut arboard::Clipboard,
    paths: &[PathBuf],
    expected: Option<u64>,
) -> Result<bool, String> {
    let setter = clipboard.set();
    if !super::current(expected)? {
        return Ok(false);
    }
    setter.file_list(paths).map_err(|_| BUSY)?;
    Ok(true)
}

#[cfg(windows)]
pub(super) fn publish(
    _: &mut arboard::Clipboard,
    paths: &[PathBuf],
    expected: Option<u64>,
) -> Result<bool, String> {
    // Replace all formats while holding one Windows clipboard lock. arboard 3.7
    // adds CF_HDROP without emptying stale text, thumbnails or cut flags first.
    let paths: Vec<&str> = paths
        .iter()
        .map(|p| p.to_str().ok_or(INVALID_NAME))
        .collect::<Result<_, _>>()?;
    let _guard = clipboard_win::Clipboard::new_attempts(10).map_err(|_| BUSY)?;
    if !super::current(expected)? {
        return Ok(false);
    }
    clipboard_win::raw::set_file_list_with(&paths, clipboard_win::options::DoClear)
        .map_err(|_| BUSY)?;
    Ok(true)
}
