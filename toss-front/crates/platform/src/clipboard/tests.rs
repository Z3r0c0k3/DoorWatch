//! Use only in-memory fixtures and isolated temporary folders. No native clipboard I/O.
use super::*;
use std::fs;

fn file(name: &str, bytes: &[u8]) -> ClipFile {
    ClipFile {
        name: name.into(),
        bytes: bytes.to_vec(),
    }
}

#[test]
fn unicode_text_roundtrip_rejects_truncation() {
    let text = "맥북 📋\n윈도우";
    let item = single("text", "text.txt", text.as_bytes().to_vec()).unwrap();
    assert!(check_item(&item).is_ok());
    assert_eq!(
        decode_text(item.files.into_iter().next().unwrap().bytes).unwrap(),
        text
    );
    assert!(decode_text(b"ab\0cd".to_vec()).is_err());
    assert!(decode_text(vec![0xff]).is_err());
}

#[test]
fn png_roundtrips_alpha_and_rejects_corruption() {
    let pixels = vec![255, 0, 0, 128, 0, 255, 0, 255];
    let png = encode_png(ImageData {
        width: 2,
        height: 1,
        bytes: pixels.clone().into(),
    })
    .unwrap();
    let decoded = decode_png(&png).unwrap();
    assert_eq!((decoded.width, decoded.height), (2, 1));
    assert_eq!(decoded.bytes.as_ref(), pixels);
    assert!(decode_png(&png[..20]).is_err());
    assert!(decode_png(b"not a png").is_err());
    assert!(check_dimensions(4096, 4096).is_ok());
    assert!(check_dimensions(4096, 4097).is_err());
    assert!(check_dimensions(usize::MAX, usize::MAX).is_err());
}

#[test]
fn filenames_are_safe_for_both_systems() {
    for name in ["a.PNG", "사진 (1).png", ".env", "CONference.md", "COM10"] {
        assert!(files::check_name(name).is_ok());
    }
    for name in [
        "",
        ".",
        "..",
        "/tmp/a",
        r"..\a",
        r"C:\temp\foo",
        "a/b",
        "a:stream",
        "NUL",
        "aux.txt",
        "con .exe",
        "LPT².jpg",
        "COM1",
        "null\0",
        "dot.",
        "space ",
    ] {
        assert!(files::check_name(name).is_err(), "{name:?}");
    }
    assert!(files::check_name(&"a".repeat(201)).is_err());
    assert!(files::check_name(&"📝".repeat(128)).is_err());
}

#[test]
fn distinct_batches_preserve_original_filenames_and_bytes() {
    let root = tempfile::tempdir().unwrap();
    let originals = vec![
        file("사진.png", &[7, 8, 9]),
        file("clip.mp4", &[1]),
        file("empty", &[]),
    ];
    let (first, paths) = files::stage(root.path(), originals.clone().into_iter()).unwrap();
    let (second, _) = files::stage(root.path(), originals.clone().into_iter()).unwrap();
    assert_ne!(first.path(), second.path());
    assert_ne!(paths[0], paths[1]);
    assert!(paths.iter().all(|path| path.starts_with(first.path())));
    assert!(files::read(&paths).unwrap() == originals);
    assert!(files::read(&[first.path().to_owned()]).is_err());
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(
            fs::metadata(first.path()).unwrap().permissions().mode() & 0o077,
            0
        );
    }
    drop(first);
    assert!(paths.iter().all(|path| !path.exists()));
}

#[test]
fn partial_staging_is_rolled_back() {
    let root = tempfile::tempdir().unwrap();
    let originals = [file("notes.txt", b"sample"), file("../escaped", b"invalid")];
    assert!(files::stage(root.path(), originals.into_iter()).is_err());
    assert_eq!(fs::read_dir(root.path()).unwrap().count(), 0);
}

#[test]
fn rejects_case_insensitive_duplicates_and_empty_content_before_transfer() {
    let mut item = ClipboardItem {
        kind: "files".into(),
        files: vec![file("photo.PNG", b"a"), file("PHOTO.png", b"b")],
    };
    assert!(check_item(&item).is_err());
    item.files = vec![file("file.txt", &[])];
    assert!(check_item(&item).is_err());
    assert!(single("text", "text.txt", vec![]).is_err());
}

#[test]
fn rejects_unknown_types_bad_counts_and_oversized_batches() {
    let mut item = ClipboardItem {
        kind: "unknown".into(),
        files: vec![file("ok", b"x")],
    };
    assert!(check_item(&item).is_err());
    item.kind = "files".into();
    item.files.clear();
    assert!(check_item(&item).is_err());
    item.files = (0..MAX_FILES)
        .map(|i| file(&format!("{i}.txt"), b"x"))
        .collect();
    assert!(check_item(&item).is_ok());
    item.files.push(file("extra", b"y"));
    assert!(check_item(&item).is_err());
    item.files.truncate(2);
    item.files[0].bytes = vec![0; MAX_BYTES - 1];
    assert!(check_item(&item).is_ok());
    item.files[1].bytes.push(42);
    assert!(check_item(&item).is_err());
    item.kind = "text".into();
    item.files[0].bytes.clear();
    assert!(check_item(&item).is_err());
}
