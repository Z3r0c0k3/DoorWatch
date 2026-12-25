use super::{ClipFile, ClipboardItem};
use arboard::{Clipboard, Error, ImageData};
use image::{
    DynamicImage, ExtendedColorType, ImageDecoder, ImageEncoder, ImageFormat, ImageReader,
};
use std::{io::Cursor, path::Path, sync::Mutex};

mod files;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(test)]
mod tests;
mod watch;

const MAX_BYTES: usize = 32 * 1024 * 1024;
const MAX_FILES: usize = 16;
const OVERSIZE: &str = "클립보드 전송은 한 번에 32 MiB까지 가능해요.";
const TOO_MANY: &str = "파일을 1개에서 16개까지 선택해 주세요.";
const BUSY: &str = "클립보드에 접근할 수 없어요. 잠시 후 다시 시도해 주세요.";
const INVALID_IMAGE: &str = "이미지를 읽을 수 없어요. PNG 형식과 해상도를 확인해 주세요.";
const UNSUPPORTED: &str = "클립보드에 복사된 텍스트, 이미지 또는 파일이 없어요.";
const INVALID_ITEM: &str = "지원하지 않는 클립보드 데이터예요.";
const EMPTY: &str = "보낼 내용이 비어 있어요.";
static CLIPBOARD_LOCK: Mutex<()> = Mutex::new(());

fn with_clipboard<T>(
    operation: impl FnOnce(&mut Clipboard) -> Result<T, String>,
) -> Result<T, String> {
    let _guard = CLIPBOARD_LOCK.lock().map_err(|_| BUSY)?;
    super::native_scope(|| {
        let mut clipboard = Clipboard::new().map_err(|_| BUSY)?;
        operation(&mut clipboard)
    })
}

/// One explicit snapshot. File references take precedence over thumbnails or path text.
pub fn read_clipboard() -> Result<ClipboardItem, String> {
    with_clipboard(|clipboard| snapshot(clipboard, None))
}

/// Poll just the native sequence. Waiting on this never opens or reads clipboard contents.
pub fn clipboard_revision() -> Result<u64, String> {
    super::native_scope(watch::revision)
}

/// Only read a new, non-private revision. A replacement during conversion or file I/O
/// discards that snapshot, including any error about the no-longer-current item.
pub fn read_clipboard_auto(expected: u64) -> Result<Option<ClipboardItem>, String> {
    with_clipboard(|clipboard| {
        watch::snapshot_if_current(expected, watch::revision, watch::shareable, || {
            snapshot(clipboard, Some(expected))
        })
    })
}

fn current(expected: Option<u64>) -> Result<bool, String> {
    match expected {
        Some(revision) => Ok(revision == watch::revision()?),
        None => Ok(true),
    }
}

fn reader(clipboard: &mut Clipboard, expected: Option<u64>) -> Result<arboard::Get<'_>, String> {
    let getter = clipboard.get();
    // Windows obtains the native clipboard lock while creating the getter.
    if !current(expected)? {
        return Err(UNSUPPORTED.into());
    }
    Ok(getter)
}

fn snapshot(clipboard: &mut Clipboard, expected: Option<u64>) -> Result<ClipboardItem, String> {
    #[cfg(windows)]
    let paths = match reader(clipboard, expected)?.file_list() {
        Ok(paths) if !paths.is_empty() => Some(paths),
        Ok(_) | Err(Error::ContentNotAvailable) => None,
        Err(_) => return Err(BUSY.into()),
    };
    #[cfg(target_os = "macos")]
    let paths = macos::file_paths(&objc2_app_kit::NSPasteboard::generalPasteboard())?;
    if let Some(paths) = paths {
        if !current(expected)? {
            return Err(UNSUPPORTED.into());
        }
        let item = ClipboardItem {
            kind: "files".into(),
            files: files::read(&paths)?,
        };
        check_item(&item)?;
        return Ok(item);
    }
    // Some Mac apps place only public.png on the pasteboard. arboard reads TIFF.
    #[cfg(target_os = "macos")]
    {
        use objc2_app_kit::{NSPasteboard, NSPasteboardTypePNG};
        if !current(expected)? {
            return Err(UNSUPPORTED.into());
        }
        // SAFETY: NSPasteboardTypePNG is AppKit's immutable, process-lifetime constant.
        let png = unsafe { NSPasteboardTypePNG };
        if let Some(data) = NSPasteboard::generalPasteboard().dataForType(png) {
            if data.len() > MAX_BYTES {
                return Err(OVERSIZE.into());
            }
            let bytes = data.to_vec();
            decode_png(&bytes)?;
            return single("image", "image.png", bytes);
        }
    }
    match reader(clipboard, expected)?.image() {
        Ok(image) => return single("image", "image.png", encode_png(image)?),
        Err(Error::ContentNotAvailable) => {}
        Err(Error::ClipboardOccupied) => return Err(BUSY.into()),
        Err(_) => return Err(INVALID_IMAGE.into()),
    }
    let text = reader(clipboard, expected)?
        .text()
        .map_err(|error| match error {
            Error::ContentNotAvailable => UNSUPPORTED,
            _ => BUSY,
        })?;
    single("text", "text.txt", text.into_bytes())
}

fn single(kind: &str, name: &str, bytes: Vec<u8>) -> Result<ClipboardItem, String> {
    let item = ClipboardItem {
        kind: kind.into(),
        files: vec![ClipFile {
            name: name.into(),
            bytes,
        }],
    };
    check_item(&item)?;
    Ok(item)
}

/// Publish a single received item. Only file transfers are persisted under the
/// caller's private app-data folder, since native file pastes reference real files.
pub fn write_clipboard(item: ClipboardItem, root: &Path) -> Result<(), String> {
    with_clipboard(|clipboard| publish(clipboard, item, root, None).map(|_| ()))
}

/// Recheck the local revision after staging/decoding and before publication.
/// The caller remembers the resulting sequence to avoid sending the item straight back.
pub fn write_clipboard_auto(
    item: ClipboardItem,
    root: &Path,
    expected: u64,
) -> Result<Option<u64>, String> {
    with_clipboard(|clipboard| {
        if !current(Some(expected))? || !publish(clipboard, item, root, Some(expected))? {
            return Ok(None);
        }
        watch::revision().map(Some)
    })
}

fn publish(
    clipboard: &mut Clipboard,
    item: ClipboardItem,
    root: &Path,
    expected: Option<u64>,
) -> Result<bool, String> {
    check_item(&item)?;
    let mut files = item.files.into_iter();
    match item.kind.as_str() {
        "text" => {
            let text = decode_text(files.next().ok_or(INVALID_ITEM)?.bytes)?;
            let setter = clipboard.set();
            if !current(expected)? {
                return Ok(false);
            }
            setter.text(text).map_err(|_| BUSY)?;
        }
        "image" => {
            let image = decode_png(&files.next().ok_or(INVALID_ITEM)?.bytes)?;
            let setter = clipboard.set();
            if !current(expected)? {
                return Ok(false);
            }
            setter.image(image).map_err(|_| BUSY)?;
        }
        "files" => {
            let (folder, paths) = files::stage(root, files)?;
            if !files::publish(clipboard, &paths, expected)? {
                return Ok(false);
            }
            // Finder, Explorer and Maccy can use these paths long after this call.
            let _ = folder.keep();
        }
        _ => return Err(INVALID_ITEM.into()),
    }
    Ok(true)
}

fn decode_text(bytes: Vec<u8>) -> Result<String, String> {
    let text = String::from_utf8(bytes).map_err(|_| INVALID_ITEM)?;
    if text.contains('\0') {
        return Err(INVALID_ITEM.into());
    }
    Ok(text)
}

fn check_item(item: &ClipboardItem) -> Result<(), String> {
    match item.kind.as_str() {
        "text" | "image" if item.files.len() == 1 => {}
        "files" if !(1..=MAX_FILES).contains(&item.files.len()) => return Err(TOO_MANY.into()),
        "files" => {
            let mut names = std::collections::HashSet::new();
            for file in &item.files {
                files::check_name(&file.name)?;
                if !names.insert(file.name.to_lowercase()) {
                    return Err(
                        "같은 이름의 파일이 있어요. 이름을 바꾸거나 따로 보내 주세요.".into(),
                    );
                }
            }
        }
        _ => return Err(INVALID_ITEM.into()),
    }
    let mut remaining = MAX_BYTES;
    for file in &item.files {
        remaining = remaining.checked_sub(file.bytes.len()).ok_or(OVERSIZE)?;
    }
    if remaining == MAX_BYTES {
        return Err(EMPTY.into());
    }
    Ok(())
}

// A highly compressed PNG below the transfer limit can still expand into gigabytes.
const MAX_PIXELS: usize = 16_777_216;
const MAX_EDGE: usize = 16_384;

fn check_dimensions(width: usize, height: usize) -> Result<(), String> {
    if !(1..=MAX_EDGE).contains(&width)
        || !(1..=MAX_EDGE).contains(&height)
        || width * height > MAX_PIXELS
    {
        return Err("이미지는 1,677만 픽셀 이하, 한 변은 16,384 픽셀 이하로 보내 주세요.".into());
    }
    Ok(())
}

fn encode_png(image: ImageData<'_>) -> Result<Vec<u8>, String> {
    check_dimensions(image.width, image.height)?;
    if image.bytes.len() != image.width * image.height * 4 {
        return Err(INVALID_IMAGE.into());
    }
    let mut bytes = Vec::new();
    image::codecs::png::PngEncoder::new(&mut bytes)
        .write_image(
            &image.bytes,
            image.width as u32,
            image.height as u32,
            ExtendedColorType::Rgba8,
        )
        .map_err(|_| INVALID_IMAGE)?;
    Ok(bytes)
}

fn decode_png(bytes: &[u8]) -> Result<ImageData<'static>, String> {
    let mut reader = ImageReader::with_format(Cursor::new(bytes), ImageFormat::Png);
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(MAX_EDGE as u32);
    limits.max_image_height = Some(MAX_EDGE as u32);
    limits.max_alloc = Some((MAX_PIXELS * 8) as u64);
    reader.limits(limits);
    let decoder = reader.into_decoder().map_err(|_| INVALID_IMAGE)?;
    let (width, height) = decoder.dimensions();
    check_dimensions(width as usize, height as usize)?;
    let rgba = DynamicImage::from_decoder(decoder)
        .map_err(|_| INVALID_IMAGE)?
        .into_rgba8();
    Ok(ImageData {
        width: width as usize,
        height: height as usize,
        bytes: rgba.into_raw().into(),
    })
}
