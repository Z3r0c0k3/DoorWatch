//! Interactive smoke test for a disposable emulator only. Forward ports 8443 and
//! 8444 to localhost. Supply fingerprint and two successive one-time codes on stdin.
//! These clients exchange synthetic bytes and acknowledge actions without pressing keys.
use front_console_sync::{ClipFile, CommandAck, ControlClient, SyncError, pair};
use std::io::{self, Write};
use uuid::Uuid;

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

fn input(prompt: &str) -> TestResult<String> {
    println!("{prompt}");
    io::stdout().flush()?;
    let mut line = String::new();
    io::stdin().read_line(&mut line)?;
    Ok(line.trim().into())
}

async fn client(pin: &str) -> TestResult<ControlClient> {
    let id = Uuid::new_v4().to_string();
    let code = input("next_code")?;
    let token = pair("127.0.0.1", pin, &id, &code).await?;
    Ok(ControlClient::connect("127.0.0.1", pin, &id, &token).await?)
}

fn file(name: &str, bytes: Vec<u8>) -> ClipFile {
    ClipFile { name: name.into(), bytes }
}

async fn roundtrip(
    sender: &ControlClient,
    receiver: &ControlClient,
    kind: &str,
    files: Vec<ClipFile>,
    mac_receives: bool,
) -> TestResult<()> {
    let (os, name) = if mac_receives { ("macos", "MacBook") } else { ("windows", "Desktop") };
    sender.upload(kind, &files).await?;
    let info = receiver.poll(os, name, true, None).await?.clip.ok_or("missing clip")?;
    assert_eq!(info.kind, kind);
    assert_eq!(info.sender, if mac_receives { "Desktop" } else { "MacBook" });
    let received = receiver.download(&info).await?;
    assert_eq!(files.len(), received.len());
    for (expected, actual) in files.iter().zip(&received) {
        assert!(expected.name == actual.name && expected.bytes == actual.bytes);
    }
    receiver.clear(&info.id).await?;
    assert!(matches!(receiver.download(&info).await, Err(SyncError::Expired)));
    println!("{kind}_ok");
    Ok(())
}

#[tokio::main]
async fn main() -> TestResult<()> {
    let pin = input("fingerprint")?;
    let win = client(&pin).await?;
    let mac = client(&pin).await?;
    win.poll("windows", "Desktop", true, None).await?;
    mac.poll("macos", "MacBook", true, None).await?;
    let invalid = ControlClient::connect("127.0.0.1", &pin, "unknown", "invalid").await?;
    assert!(matches!(invalid.poll("windows", "Unknown", true, None).await, Err(SyncError::Unpaired)));
    roundtrip(&win, &mac, "text", vec![file("text.txt", "한글 🎵\n".as_bytes().into())], true).await?;
    let png = include_bytes!("../../../apps/desktop/src-tauri/icons/icon.png");
    roundtrip(&mac, &win, "image", vec![file("image.png", png.to_vec())], false).await?;
    roundtrip(&win, &mac, "files", vec![
        file("악보.txt", b"music".into()),
        file("empty", vec![]),
        file("chunk.bin", vec![255; 1_048_723]),
    ], true).await?;
    win.poll("windows", "Desktop", true, None).await?;
    mac.poll("macos", "MacBook", true, None).await?;
    if input("select_mac_and_tap_play")? == "skip" { return Ok(()); }
    let cmd = mac.poll("macos", "MacBook", true, None).await?.command.ok_or("no command")?;
    assert_eq!(cmd.action, "play_pause");
    assert!(win.poll("windows", "Desktop", true, None).await?.command.is_none());
    let retry = mac.poll("macos", "MacBook", true, None).await?.command.ok_or("no retry")?;
    assert_eq!(cmd.id, retry.id);
    let ack = CommandAck { id: cmd.id, ok: true };
    assert!(mac.poll("macos", "MacBook", true, Some(&ack)).await?.command.is_none());
    println!("media_ack_ok");
    Ok(())
}
