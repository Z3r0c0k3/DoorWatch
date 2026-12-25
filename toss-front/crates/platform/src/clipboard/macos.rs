//! Read Finder and clipboard-manager file lists as a unit. A generic URL
//! conversion can silently drop an item or report the file's preview instead.
use super::{BUSY, MAX_FILES, TOO_MANY, files::UNSUPPORTED_FILE};
use objc2_app_kit::{NSPasteboard, NSPasteboardTypeFileURL};
use objc2_foundation::{NSArray, NSString, NSURL};
use std::path::PathBuf;

const BAD_LIST: &str = "복사한 파일 목록을 모두 읽을 수 없어요. Finder에서 파일을 다시 복사해 주세요.";

fn local_path(path: String) -> Result<PathBuf, &'static str> {
    if !path.starts_with('/') || path.starts_with("//") || path.contains('\0') {
        return Err(BAD_LIST);
    }
    Ok(PathBuf::from(path))
}

fn file_path(value: &NSString) -> Result<PathBuf, &'static str> {
    // NSURL may repair malformed percent escapes on newer macOS releases.
    let raw = value.to_string();
    let bytes = raw.as_bytes();
    if !raw.get(..6).is_some_and(|s| s.eq_ignore_ascii_case("file:/"))
        || raw.chars().any(char::is_control)
        || bytes.iter().enumerate().any(|(i, b)| {
            *b == b'%' && !bytes.get(i + 1..i + 3)
                .is_some_and(|s| s.iter().all(u8::is_ascii_hexdigit))
        })
    {
        return Err(BAD_LIST);
    }
    let url = NSURL::URLWithString(value).ok_or(BAD_LIST)?;
    if !url.isFileURL()
        || url.host().is_some_and(|host| {
            !host.is_empty() && !host.to_string().eq_ignore_ascii_case("localhost")
        })
        || url.user().is_some()
        || url.password().is_some()
        || url.port().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(UNSUPPORTED_FILE);
    }
    let url = if url.isFileReferenceURL() {
        url.filePathURL().ok_or(BAD_LIST)?
    } else {
        url
    };
    local_path(url.path().ok_or(BAD_LIST)?.to_string())
}

pub(super) fn file_paths(board: &NSPasteboard) -> Result<Option<Vec<PathBuf>>, String> {
    let types = board.types().ok_or(BUSY)?;
    // SAFETY: AppKit provides these as process-lifetime immutable constants.
    let file_url = unsafe { NSPasteboardTypeFileURL };
    if types.containsObject(file_url) {
        let items = board.pasteboardItems().ok_or(BAD_LIST)?;
        if !(1..=MAX_FILES).contains(&items.count()) {
            return Err(TOO_MANY.into());
        }
        let mut paths = Vec::with_capacity(items.count());
        for index in 0..items.count() {
            let item = items.objectAtIndex(index);
            if !item.types().containsObject(file_url) {
                return Err(BAD_LIST.into());
            }
            let value = item.stringForType(file_url).ok_or(BAD_LIST)?;
            paths.push(file_path(&value)?);
        }
        return Ok(Some(paths));
    }

    // Legacy producers can put several paths in one typed property list.
    // Never infer file access from plain text, public.url, or an image preview.
    #[allow(deprecated)]
    let filenames = unsafe { objc2_app_kit::NSFilenamesPboardType };
    if !types.containsObject(filenames) {
        return Ok(None);
    }
    let list = board
        .propertyListForType(filenames)
        .ok_or(BAD_LIST)?
        .downcast::<NSArray>()
        .map_err(|_| BAD_LIST)?;
    if !(1..=MAX_FILES).contains(&list.count()) {
        return Err(TOO_MANY.into());
    }
    let mut paths = Vec::with_capacity(list.count());
    for index in 0..list.count() {
        let path = list.objectAtIndex(index)
            .downcast::<NSString>()
            .map_err(|_| BAD_LIST)?;
        paths.push(local_path(path.to_string())?);
    }
    Ok(Some(paths))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clipboard::files;
    use objc2::{rc::Retained, runtime::ProtocolObject};
    use objc2_app_kit::{
        NSPasteboardItem, NSPasteboardTypePNG, NSPasteboardTypeString, NSPasteboardWriting,
    };
    use objc2_foundation::NSData;

    // Never touch the user's general pasteboard, even during local test runs.
    fn read_items(items: Vec<Retained<NSPasteboardItem>>) -> Result<Option<Vec<PathBuf>>, String> {
        let board = NSPasteboard::pasteboardWithUniqueName();
        let writers: Vec<Retained<ProtocolObject<dyn NSPasteboardWriting>>> =
            items.into_iter().map(ProtocolObject::from_retained).collect();
        assert!(board.writeObjects(&NSArray::from_retained_slice(&writers)));
        let result = file_paths(&board);
        board.clearContents();
        result
    }

    fn entry(url: Option<&NSString>) -> Retained<NSPasteboardItem> {
        let item = NSPasteboardItem::new();
        // SAFETY: AppKit's immutable pasteboard type constants live for the process.
        unsafe {
            assert!(item.setString_forType(&NSString::from_str("file:///tmp/text-only"), NSPasteboardTypeString));
            if let Some(url) = url {
                assert!(item.setString_forType(url, NSPasteboardTypeFileURL));
                assert!(item.setData_forType(&NSData::with_bytes(b"thumbnail"), NSPasteboardTypePNG));
            }
        }
        item
    }

    #[test]
    fn finder_urls_win_over_text_and_images_and_preserve_all_files() {
        crate::native_scope(|| {
            let dir = tempfile::tempdir().unwrap();
            let mut items = Vec::new();
            for (i, name) in ["맥북 # 1%.txt", "two.png"].iter().enumerate() {
                let path = dir.path().join(name);
                std::fs::write(&path, [i as u8, 255]).unwrap();
                let url = NSURL::fileURLWithPath(&NSString::from_str(path.to_str().unwrap()));
                let url = if i == 1 { url.fileReferenceURL().unwrap() } else { url };
                items.push(entry(Some(&url.absoluteString().unwrap())));
            }
            let paths = read_items(items).unwrap().unwrap();
            let files = files::read(&paths).unwrap();
            assert_eq!(files.len(), 2);
            assert_eq!(files[0].bytes, [0, 255]);
            assert_eq!(files[1].bytes, [1, 255]);
            assert_eq!(files[1].name, "two.png");
        });
    }

    #[test]
    fn rejects_incomplete_or_remote_file_lists_without_opening_text_paths() {
        crate::native_scope(|| {
            assert!(read_items(vec![entry(None)]).unwrap().is_none());
            let valid = NSString::from_str("file:///tmp/first");
            for invalid in [
                "file://other.invalid/a", "file:///tmp/%gg", "file:relative", "https://example.org/a",
            ] {
                let invalid = NSString::from_str(invalid);
                assert!(read_items(vec![entry(Some(&valid)), entry(Some(&invalid))]).is_err());
            }
            assert!(read_items(vec![entry(Some(&valid)), entry(None)]).is_err());
        });
    }

    #[test]
    fn folders_and_symlinks_are_not_shared() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("target");
        let link = dir.path().join("link");
        std::fs::write(&path, b"local").unwrap();
        std::os::unix::fs::symlink(path, &link).unwrap();
        for unsupported in [link, dir.path().to_owned()] {
            assert_eq!(files::read(&[unsupported]).err().as_deref(), Some(UNSUPPORTED_FILE));
        }
    }
}
