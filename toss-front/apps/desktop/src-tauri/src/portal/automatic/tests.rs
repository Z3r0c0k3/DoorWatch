use super::*;
use front_console_platform::ClipFile;
use front_console_sync::FileInfo;
use std::cell::{Cell, RefCell};

// In-memory devices. No test binds to the user's actual clipboard or pairing.
#[derive(Default)]
struct Hub {
    item: RefCell<Option<(ClipInfo, ClipboardItem)>>,
    sends: Cell<u64>,
    busy: Cell<bool>,
}

struct Pc<'a> {
    hub: &'a Hub,
    wire: Option<(ControlClient, &'static str)>,
    local: RefCell<Option<ClipboardItem>>,
    revision: Cell<u64>,
    reads: Cell<usize>,
    writes: Cell<usize>,
    downloads: Cell<usize>,
    race: Cell<bool>,
    time: Cell<Instant>,
    incomplete: Cell<bool>,
    lose_commit_response: Cell<bool>,
}

impl<'a> Pc<'a> {
    fn new(hub: &'a Hub) -> Self {
        Self {
            hub,
            wire: None,
            local: Default::default(),
            revision: Cell::new(1),
            reads: Cell::new(0),
            writes: Cell::new(0),
            downloads: Cell::new(0),
            race: Cell::new(false),
            time: Cell::new(Instant::now()),
            incomplete: Cell::new(false),
            lose_commit_response: Cell::new(false),
        }
    }

    fn copy(&self, item: Option<ClipboardItem>) {
        self.revision.set(self.revision.get() + 1);
        self.local.replace(item);
    }

    fn advance(&self, seconds: u64) {
        self.time.set(self.time.get() + Duration::from_secs(seconds));
    }

    async fn poll(&self, mirror: &mut Mirror) {
        if let Some((client, os)) = &self.wire {
            let offer = client.poll(os, "Test PC", false, None).await.unwrap().clip;
            mirror.step(self, offer.as_ref()).await;
            assert!(mirror.error.is_none(), "transfer failed");
            return;
        }
        let offer = self
            .hub
            .item
            .borrow()
            .as_ref()
            .map(|(clip, _)| clip.clone());
        mirror.step(self, offer.as_ref()).await;
    }
}

impl ClipboardIo for Pc<'_> {
    fn now(&self) -> Instant {
        self.time.get()
    }

    async fn revision(&self) -> Result<u64, String> {
        Ok(self.revision.get())
    }

    async fn read(&self, revision: u64) -> Result<Option<ClipboardItem>, String> {
        assert_eq!(revision, self.revision.get());
        self.reads.set(self.reads.get() + 1);
        Ok(self.local.borrow().clone())
    }

    async fn send(&self, item: ClipboardItem) -> Result<String, SyncError> {
        if let Some((client, _)) = &self.wire {
            return super::super::upload(client, item).await;
        }
        if self.hub.busy.get() {
            return Err(SyncError::UploadBusy);
        }
        if self.incomplete.replace(false) {
            return Err(SyncError::UploadIncomplete);
        }
        self.hub.sends.set(self.hub.sends.get() + 1);
        let id = format!("clip-{}", self.hub.sends.get());
        let clip = ClipInfo {
            id: id.clone(),
            kind: item.kind.clone(),
            sender: "same display name".into(),
            expires_at: 900_000,
            files: item
                .files
                .iter()
                .map(|f| FileInfo {
                    name: f.name.clone(),
                    size: f.bytes.len(),
                })
                .collect(),
        };
        self.hub.item.replace(Some((clip, item)));
        if self.lose_commit_response.replace(false) {
            return Err(SyncError::InvalidResponse);
        }
        Ok(id)
    }

    async fn fetch(&self, clip: &ClipInfo) -> Result<ClipboardItem, SyncError> {
        self.downloads.set(self.downloads.get() + 1);
        if let Some((client, _)) = &self.wire {
            return super::super::download(client, clip).await;
        }
        if self.race.replace(false) {
            self.copy(Some(sample("text", b"newer copy")));
        }
        self.hub
            .item
            .borrow()
            .as_ref()
            .filter(|(c, _)| c.id == clip.id)
            .map(|(_, v)| v.clone())
            .ok_or(SyncError::Expired)
    }

    async fn write(
        &self,
        item: ClipboardItem,
        _: &str,
        revision: u64,
    ) -> Result<Option<u64>, String> {
        if revision != self.revision.get() {
            return Ok(None);
        }
        self.writes.set(self.writes.get() + 1);
        self.copy(Some(item));
        Ok(Some(self.revision.get()))
    }
}

fn sample(kind: &str, bytes: &[u8]) -> ClipboardItem {
    let mut files = vec![ClipFile {
        name: "dummy".into(),
        bytes: bytes.to_vec(),
    }];
    if kind == "files" {
        files.push(ClipFile {
            name: "어제.txt".into(),
            bytes: b"second".to_vec(),
        });
    }
    ClipboardItem {
        kind: kind.into(),
        files,
    }
}

#[tokio::test]
#[ignore = "interactive smoke test for a disposable Android emulator on localhost"]
async fn emulator_mirror() {
    fn prompt(label: &str) -> String {
        use std::io::{self, Write};
        println!("{label}");
        io::stdout().flush().unwrap();
        let mut line = String::new();
        io::stdin().read_line(&mut line).unwrap();
        line.trim().into()
    }
    async fn pair(pin: &str) -> ControlClient {
        let id = uuid::Uuid::new_v4().to_string();
        let code = prompt("next_code");
        let token = front_console_sync::pair("127.0.0.1", pin, &id, &code)
            .await
            .unwrap();
        ControlClient::connect("127.0.0.1", pin, &id, &token)
            .await
            .unwrap()
    }
    let pin = prompt("fingerprint");
    let hub = Hub::default();
    let (mut win, mut mac) = (Pc::new(&hub), Pc::new(&hub));
    win.wire = Some((pair(&pin).await, "windows"));
    mac.wire = Some((pair(&pin).await, "macos"));
    let (mut a, mut b) = (Mirror::default(), Mirror::default());
    win.poll(&mut a).await;
    mac.poll(&mut b).await;
    for i in 0..4 {
        let data = match i {
            0 => sample("text", "동기화 🎵".as_bytes()),
            1 => sample("image", include_bytes!("../../../icons/icon.png")),
            _ => sample("files", &vec![255; 1_048_737]),
        };
        let (sender, receiver, x, y) = if i % 2 == 1 {
            (&mac, &win, &mut b, &mut a)
        } else {
            (&win, &mac, &mut a, &mut b)
        };
        sender.copy(Some(data.clone()));
        for _ in 0..3 {
            sender.poll(x).await;
            receiver.poll(y).await;
        }
        assert!(receiver.local.borrow().as_ref() == Some(&data));
        assert_eq!(win.reads.get() + mac.reads.get(), i + 1);
        assert_eq!(win.downloads.get() + mac.downloads.get(), i + 1);
    }
}

#[tokio::test]
async fn both_directions_forward_once_without_reflecting_back() {
    let hub = Hub::default();
    let (windows, mac) = (Pc::new(&hub), Pc::new(&hub));
    let (mut a, mut b) = (Mirror::default(), Mirror::default());
    windows.poll(&mut a).await;
    mac.poll(&mut b).await;
    for (index, kind) in ["text", "image", "files", "files"].into_iter().enumerate() {
        let data = match kind {
            "image" => sample(kind, include_bytes!("../../../icons/icon.png")),
            "files" => sample(kind, &vec![255; 524_333]),
            _ => sample(kind, "한글 🎵".as_bytes()),
        };
        let (first, second, x, y) = if index % 2 == 0 {
            (&windows, &mac, &mut a, &mut b)
        } else {
            (&mac, &windows, &mut b, &mut a)
        };
        first.copy(Some(data.clone()));
        for _ in 0..5 {
            first.poll(x).await;
            second.poll(y).await;
        }
        assert!(second.local.borrow().as_ref() == Some(&data));
        assert_eq!(hub.sends.get(), index as u64 + 1);
        assert_eq!(windows.writes.get() + mac.writes.get(), index + 1);
    }
    assert_eq!(windows.reads.get() + mac.reads.get(), 4);
}

#[tokio::test]
async fn startup_reconnect_and_existing_manual_share_do_not_touch_either_clipboard() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    for _ in 0..2 {
        pc.copy(Some(sample("text", b"existing")));
        pc.send(sample("text", b"before connection")).await.unwrap();
        let mut mirror = Mirror::default();
        pc.poll(&mut mirror).await;
        pc.poll(&mut mirror).await;
        assert_eq!(pc.reads.get() + pc.writes.get() + pc.downloads.get(), 0);
    }
}

#[tokio::test]
async fn local_copy_during_download_survives_and_is_sent_next() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut state = Mirror::default();
    pc.poll(&mut state).await;
    pc.send(sample("text", b"incoming")).await.unwrap();
    pc.race.set(true);
    pc.poll(&mut state).await;
    pc.poll(&mut state).await;
    assert_eq!(pc.writes.get(), 0);
    assert_eq!(hub.sends.get(), 2);
    assert!(hub.item.borrow().as_ref().unwrap().1 == sample("text", b"newer copy"));
}

#[tokio::test]
async fn suppressed_revision_and_simultaneous_remote_offer_are_consumed() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    pc.send(sample("text", b"other")).await.unwrap();
    pc.copy(None);
    pc.poll(&mut mirror).await;
    pc.poll(&mut mirror).await;
    assert_eq!(pc.reads.get(), 1);
    assert_eq!(hub.sends.get(), 1);
    assert_eq!(pc.writes.get(), 0);
    hub.item.replace(None);
    pc.poll(&mut mirror).await;
    assert_eq!(pc.writes.get(), 0);
}

#[tokio::test]
async fn manual_actions_are_not_automatically_duplicated() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    pc.copy(Some(sample("text", b"manual")));
    let id = pc.send(sample("text", b"manual")).await.unwrap();
    mirror.sent(Some(pc.revision.get()), None, id);
    pc.poll(&mut mirror).await;
    let id = pc.send(sample("text", b"received")).await.unwrap();
    pc.copy(Some(sample("text", b"received")));
    mirror.received(Some(pc.revision.get()), id);
    pc.poll(&mut mirror).await;
    assert_eq!(pc.reads.get() + pc.writes.get() + pc.downloads.get(), 0);
    assert_eq!(hub.sends.get(), 2);
}

#[tokio::test]
async fn busy_retries_are_bounded_and_next_copy_recovers() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    hub.busy.set(true);
    pc.copy(Some(sample("text", b"busy")));
    for _ in 0..120 {
        pc.poll(&mut mirror).await;
        pc.advance(1);
    }
    assert!(pc.reads.get() < 12);
    assert!(mirror.error.is_some());
    hub.busy.set(false);
    pc.poll(&mut mirror).await;
    assert_eq!(hub.sends.get(), 0);
    pc.copy(Some(sample("text", b"again")));
    pc.poll(&mut mirror).await;
    assert!(mirror.error.is_none());
    assert_eq!(hub.sends.get(), 1);
}

#[tokio::test]
async fn mac_file_waits_for_abandoned_upload_without_reading_on_every_poll() {
    let hub = Hub::default();
    let (mac, windows) = (Pc::new(&hub), Pc::new(&hub));
    let (mut source, mut sink) = (Mirror::default(), Mirror::default());
    mac.poll(&mut source).await;
    windows.poll(&mut sink).await;
    let item = sample("files", b"from mac");
    mac.copy(Some(item.clone()));
    for second in 0..110 {
        hub.busy.set(second < 90);
        mac.poll(&mut source).await;
        windows.poll(&mut sink).await;
        mac.advance(1);
    }
    assert_eq!(hub.sends.get(), 1);
    assert!(mac.reads.get() < 12);
    assert!(windows.local.borrow().as_ref() == Some(&item));
    assert!(source.error.is_none());
}

#[tokio::test]
async fn newer_remote_or_local_copy_supersedes_queued_upload() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    hub.busy.set(true);
    pc.copy(Some(sample("files", b"old local")));
    pc.poll(&mut mirror).await;
    hub.busy.set(false);
    let remote = sample("text", b"new remote");
    pc.send(remote.clone()).await.unwrap();
    pc.poll(&mut mirror).await;
    pc.advance(20);
    pc.poll(&mut mirror).await;
    assert!(pc.local.borrow().as_ref() == Some(&remote));
    assert_eq!(hub.sends.get(), 1);

    hub.busy.set(true);
    pc.copy(Some(sample("files", b"old local")));
    pc.poll(&mut mirror).await;
    hub.busy.set(false);
    let newer = sample("files", b"new local");
    pc.copy(Some(newer.clone()));
    pc.poll(&mut mirror).await;
    assert!(hub.item.borrow().as_ref().unwrap().1 == newer);
    assert_eq!(hub.sends.get(), 2);
}

#[tokio::test]
async fn reconnect_drops_queued_upload_and_does_not_read_old_clipboard() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    hub.busy.set(true);
    pc.copy(Some(sample("files", b"interrupted")));
    pc.poll(&mut mirror).await;
    assert!(mirror.busy.is_some());
    mirror = Mirror::default();
    hub.busy.set(false);
    pc.advance(30);
    pc.poll(&mut mirror).await;
    pc.poll(&mut mirror).await;
    assert_eq!(pc.reads.get(), 1);
    assert_eq!(hub.sends.get(), 0);
}

#[tokio::test]
async fn interrupted_precommit_retries_only_if_still_current() {
    for superseded in [false, true] {
        let hub = Hub::default();
        let pc = Pc::new(&hub);
        let mut mirror = Mirror::default();
        pc.poll(&mut mirror).await;
        pc.incomplete.set(true);
        let local = sample("files", b"local");
        pc.copy(Some(local.clone()));
        pc.poll(&mut mirror).await;
        assert_eq!(hub.sends.get(), 0);
        let expected = if superseded {
            let remote = sample("files", b"remote");
            pc.send(remote.clone()).await.unwrap();
            remote
        } else {
            local
        };
        pc.poll(&mut mirror).await;
        pc.poll(&mut mirror).await;
        assert!(pc.local.borrow().as_ref() == Some(&expected));
        assert!(hub.item.borrow().as_ref().unwrap().1 == expected);
        assert_eq!(hub.sends.get(), 1);
        assert!(mirror.error.is_none());
    }
}

#[tokio::test]
async fn lost_commit_is_not_replayed_and_warning_survives_following_polls() {
    let hub = Hub::default();
    let pc = Pc::new(&hub);
    let mut mirror = Mirror::default();
    pc.poll(&mut mirror).await;
    pc.lose_commit_response.set(true);
    pc.copy(Some(sample("files", b"uncertain")));
    for _ in 0..4 {
        pc.poll(&mut mirror).await;
        assert!(mirror.error.is_some());
    }
    assert_eq!(hub.sends.get(), 1);
    assert_eq!(pc.downloads.get(), 0);
    pc.copy(Some(sample("files", b"new")));
    pc.poll(&mut mirror).await;
    assert!(mirror.error.is_none());
    assert_eq!(hub.sends.get(), 2);
}
