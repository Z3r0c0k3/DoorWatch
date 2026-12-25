//! Two-way, opt-in clipboard mirroring. All persistent state is the user's
//! preference. Session state contains only revisions, opaque IDs and UI status.
use super::{
    AppState, ClipInfo, ClipboardItem, ControlClient, Notify, SyncError, platform, spawn_blocking,
};
use std::{
    collections::VecDeque,
    sync::Arc,
    time::{Duration, Instant},
};

#[cfg(test)]
mod tests;

#[derive(Clone, Default)]
pub(super) struct Mirror {
    local: Option<u64>,
    seen: Option<String>,
    // A poll issued before the commit may arrive after it. Also remember recent
    // uploads separately from the most recent remote ID.
    own: VecDeque<String>,
    retry: Option<(u64, Option<String>, u8)>,
    busy: Option<BusyUpload>,
    pub(super) message: Option<String>,
    pub(super) error: Option<String>,
}

// The hub releases incomplete transfers after 90 seconds of inactivity.
// Poll only the native revision between retries, never cache clipboard bytes.
#[derive(Clone)]
struct BusyUpload {
    revision: u64,
    remote: Option<String>,
    next: Instant,
    deadline: Instant,
    delay: Duration,
}

pub(super) struct Endpoint<'a> {
    pub(super) state: &'a AppState,
    pub(super) client: &'a ControlClient,
    pub(super) interrupt: &'a Arc<Notify>,
}

pub(super) trait ClipboardIo {
    fn now(&self) -> Instant {
        Instant::now()
    }
    async fn revision(&self) -> Result<u64, String>;
    async fn read(&self, revision: u64) -> Result<Option<ClipboardItem>, String>;
    async fn send(&self, item: ClipboardItem) -> Result<String, SyncError>;
    async fn fetch(&self, clip: &ClipInfo) -> Result<ClipboardItem, SyncError>;
    async fn write(
        &self,
        item: ClipboardItem,
        id: &str,
        revision: u64,
    ) -> Result<Option<u64>, String>;
}

impl ClipboardIo for Endpoint<'_> {
    async fn revision(&self) -> Result<u64, String> {
        spawn_blocking(platform::clipboard_revision)
            .await
            .map_err(|e| e.to_string())?
    }

    async fn read(&self, revision: u64) -> Result<Option<ClipboardItem>, String> {
        spawn_blocking(move || platform::read_clipboard_auto(revision))
            .await
            .map_err(|e| e.to_string())?
    }

    async fn send(&self, item: ClipboardItem) -> Result<String, SyncError> {
        self.state
            .portal
            .lock()
            .map_err(|_| SyncError::InvalidResponse)?
            .begin_auto_upload(self.interrupt)?;
        tokio::select! {
            biased;
            _ = self.interrupt.notified() => Err(SyncError::Expired),
            result = super::upload(self.client, item) => result,
        }
    }

    async fn fetch(&self, clip: &ClipInfo) -> Result<ClipboardItem, SyncError> {
        tokio::select! {
            biased;
            _ = self.interrupt.notified() => Err(SyncError::Expired),
            result = super::download(self.client, clip) => result,
        }
    }

    async fn write(
        &self,
        item: ClipboardItem,
        id: &str,
        revision: u64,
    ) -> Result<Option<u64>, String> {
        {
            let session = self.state.portal.lock().map_err(|e| e.to_string())?;
            if !Arc::ptr_eq(&session.interrupt, self.interrupt)
                || session.clip.as_ref().is_none_or(|c| c.id != id)
            {
                return Ok(None);
            }
        }
        let root = self.state.clipboard_dir.clone();
        spawn_blocking(move || platform::write_clipboard_auto(item, &root, revision))
            .await
            .map_err(|e| e.to_string())?
    }
}

impl Mirror {
    fn mark(&mut self, revision: Option<u64>, remote: Option<String>, message: &str) {
        self.local = revision;
        self.seen = remote;
        self.message = Some(message.into());
        self.error = None;
        self.retry = None;
        self.busy = None;
    }

    pub(super) fn sent(&mut self, revision: Option<u64>, previous: Option<String>, id: String) {
        self.mark(revision, previous, "이 PC에서 보냈어요.");
        if self.own.len() == 16 {
            self.own.pop_front();
        }
        self.own.push_back(id);
    }

    pub(super) fn received(&mut self, revision: Option<u64>, id: String) {
        self.mark(revision, Some(id), "이 PC의 클립보드에 가져왔어요.");
    }

    fn failed(&mut self, revision: u64, remote: Option<String>, error: String) {
        let attempts = self
            .retry
            .as_ref()
            .filter(|(v, id, _)| *v == revision && id == &remote)
            .map_or(1, |(_, _, n)| n + 1);
        if attempts >= 3 {
            // A malformed or oversized image should not be decoded indefinitely.
            self.local = Some(revision);
            self.seen = remote;
            self.retry = None;
            self.busy = None;
        } else {
            self.retry = Some((revision, remote, attempts));
        }
        self.error = Some(error);
    }

    fn defer_upload(&mut self, revision: u64, remote: Option<String>, now: Instant) {
        let busy = self.busy.get_or_insert_with(|| BusyUpload {
            revision,
            remote,
            next: now,
            deadline: now + Duration::from_secs(105),
            delay: Duration::from_secs(2),
        });
        busy.next = now + busy.delay;
        busy.delay = (busy.delay * 2).min(Duration::from_secs(16));
        self.retry = None;
        self.error = None;
        self.message = Some("다른 PC가 보내고 있어요. 잠시 후 자동으로 다시 시도할게요.".into());
    }

    pub(super) async fn step(&mut self, io: &impl ClipboardIo, clip: Option<&ClipInfo>) {
        let revision = match io.revision().await {
            Ok(v) => v,
            Err(e) => {
                self.error = Some(e);
                return;
            }
        };
        let remote = clip.map(|c| c.id.clone());
        let Some(previous) = self.local else {
            // Initial connection and reconnection are baselines, never transfers.
            // Keep a lost commit warning visible until a new copy or manual action.
            self.local = Some(revision);
            self.seen = remote;
            self.message = Some("새로 복사하는 항목부터 공유해요.".into());
            return;
        };

        if self.busy.as_ref().is_some_and(|b| b.revision != revision) {
            self.busy = None;
        }
        let queued_remote = self.busy.as_ref().map(|b| &b.remote).or_else(|| {
            self.retry.as_ref().filter(|(v, _, _)| *v == revision).map(|(_, id, _)| id)
        });
        let superseded = previous != revision
            && queued_remote.is_some_and(|id| id != &remote)
            && clip.is_some_and(|c| !self.own.contains(&c.id));
        if superseded {
            // A more recent offer supersedes a queued upload, including an
            // incomplete first attempt. Never re-send the old local copy.
            self.mark(Some(revision), None, "더 최근에 공유된 항목을 가져올게요.");
        } else if let Some(busy) = &self.busy {
            let now = io.now();
            if now >= busy.deadline {
                self.mark(Some(revision), remote, "자동 전송을 중단했어요.");
                self.error = Some("다른 PC의 전송이 길어지고 있어요. 다시 복사해 주세요.".into());
                return;
            } else if now < busy.next {
                return;
            }
        }

        if previous != revision && !superseded {
            // A local change wins over a simultaneous remote offer. Protected,
            // unsupported or superseded snapshots also consume the old offer.
            let item = match io.read(revision).await {
                Ok(Some(item)) => item,
                Ok(None) => {
                    self.mark(
                        Some(revision),
                        remote,
                        "이 항목은 자동 공유에서 제외했어요.",
                    );
                    return;
                }
                Err(e) => return self.failed(revision, remote, e),
            };
            match io.send(item).await {
                Ok(id) => self.sent(Some(revision), remote, id),
                Err(SyncError::UploadBusy) => self.defer_upload(revision, remote, io.now()),
                Err(SyncError::Network(_) | SyncError::InvalidResponse | SyncError::Expired) => {
                    // The hub may have committed even if the response was lost.
                    // Do not replay the same copy or fetch our own uncertain commit.
                    self.mark(None, remote, "자동 전송을 중단했어요.");
                    self.error = Some("전송 결과를 확인하지 못했어요. 다시 복사해 주세요.".into());
                }
                Err(e) => self.failed(revision, remote, super::user_error(e)),
            }
            return;
        }
        let Some(clip) = clip else {
            self.seen = None;
            return;
        };
        if remote == self.seen || self.own.contains(&clip.id) {
            self.seen = remote;
            return;
        }
        let item = match io.fetch(clip).await {
            Ok(item) => item,
            Err(SyncError::Expired) => {
                self.seen = remote;
                return;
            }
            Err(e) => return self.failed(revision, remote, super::user_error(e)),
        };
        match io.write(item, &clip.id, revision).await {
            Ok(Some(new_revision)) => self.received(Some(new_revision), clip.id.clone()),
            Ok(None) => {
                // A newer local copy appeared while downloading. Leave the old
                // revision in place so the next poll sends that new copy.
                self.seen = remote;
            }
            Err(e) => self.failed(revision, remote, e),
        }
    }
}
