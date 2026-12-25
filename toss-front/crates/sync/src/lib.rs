use front_console_core::{Change, Event, Note, PROTOCOL_VERSION, SyncRequest, SyncResponse};
use rusqlite::{Connection, OptionalExtension, params};
use std::path::Path;
use thiserror::Error;
use uuid::Uuid;

mod control;
mod hub_tls;
use hub_tls::HUB_ORIGIN;
pub use hub_tls::pinned_client;
pub use control::{ClipFile, ClipInfo, CommandAck, ControlClient, ControlCommand, ControlResponse, DisplayStatus, FileInfo, MainDisplay};

#[derive(Debug, Error)]
pub enum SyncError {
    #[error("database: {0}")] Database(#[from] rusqlite::Error),
    #[error("network: {0}")] Network(#[from] reqwest::Error),
    #[error("invalid address") ] Address,
    #[error("certificate fingerprint does not match") ] Fingerprint,
    #[error("invalid certificate") ] Certificate,
    #[error("protocol version mismatch") ] Version,
    #[error("일회용 코드가 만료되었거나 일치하지 않습니다. 프론트2에서 새 코드를 발급해 다시 시도하세요")]
    PairingCode,
    #[error("프론트2 연결이 해제됐어요. 새 코드를 발급해 다시 연결해 주세요.")]
    Unpaired,
    #[error("프론트2에서 이 기능을 사용할 수 없어요. 앱을 업데이트해 주세요.")]
    Unsupported,
    #[error("공유 항목이 만료됐거나 다른 항목으로 바뀌었어요.")]
    Expired,
    #[error("다른 기기에서 클립보드를 보내고 있어요. 잠시 후 다시 시도해 주세요.")]
    UploadBusy,
    #[error("공유를 마치기 전에 전송이 끊겼어요. 연결을 확인하고 다시 보내 주세요.")]
    UploadIncomplete,
    #[error("클립보드 형식이나 파일 이름을 확인해 주세요. 파일은 최대 16개, 총 32 MiB까지 보낼 수 있어요.")]
    InvalidClip,
    #[error("프론트2 응답을 확인할 수 없어 전송을 중단했어요.")]
    InvalidResponse,
}

pub struct Store { db: Connection }

impl Store {
    pub fn open(path: impl AsRef<Path>) -> Result<Self, SyncError> {
        let db = Connection::open(path)?;
        db.execute_batch("PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS notes (
                id TEXT PRIMARY KEY, body TEXT NOT NULL, pinned INTEGER NOT NULL,
                checklist INTEGER NOT NULL, revision INTEGER NOT NULL, base_revision INTEGER NOT NULL,
                change_id TEXT NOT NULL, deleted INTEGER NOT NULL, dirty INTEGER NOT NULL,
                conflict_of TEXT
            );
            CREATE TABLE IF NOT EXISTS metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS media_receipts (id TEXT PRIMARY KEY, ok INTEGER NOT NULL);")?;
        Ok(Self { db })
    }

    // Claim an id before invoking the OS. An interrupted poll or another process must
    // never execute a command twice. Keep the v1 media_receipts table across upgrades.
    pub fn reserve_control(&mut self, id: &str) -> Result<Option<bool>, SyncError> {
        let tx = self.db.transaction()?;
        let inserted = tx.execute("INSERT OR IGNORE INTO media_receipts (id,ok) VALUES (?1,0)", [id])?;
        let prior = if inserted == 0 {
            Some(tx.query_row("SELECT ok FROM media_receipts WHERE id=?1", [id], |row| row.get(0))?)
        } else {
            tx.execute("DELETE FROM media_receipts WHERE rowid NOT IN
                (SELECT rowid FROM media_receipts ORDER BY rowid DESC LIMIT 64)", [])?;
            None
        };
        tx.commit()?;
        Ok(prior)
    }

    pub fn confirm_control(&self, id: &str) -> Result<(), SyncError> {
        self.db.execute("UPDATE media_receipts SET ok=1 WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn notes(&self) -> Result<Vec<Note>, SyncError> {
        let mut stmt = self.db.prepare("SELECT id, body, pinned, checklist, revision, change_id, deleted, conflict_of
            FROM notes WHERE deleted=0 ORDER BY pinned DESC, rowid DESC")?;
        Ok(stmt.query_map([], |r| Ok(Note { id: r.get(0)?, body: r.get(1)?, pinned: r.get(2)?,
            checklist: r.get(3)?, revision: r.get(4)?, change_id: r.get(5)?,
            deleted: r.get(6)?, conflict_of: r.get(7)? }))?.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn save(&mut self, id: Option<&str>, body: &str, pinned: bool, checklist: bool) -> Result<String, SyncError> {
        let id = id.map(str::to_owned).unwrap_or_else(|| Uuid::new_v4().to_string());
        let prior = self.db.query_row("SELECT revision, base_revision, dirty FROM notes WHERE id=?1", [&id],
            |r| Ok((r.get::<_, u64>(0)?, r.get::<_, u64>(1)?, r.get::<_, bool>(2)?))).optional()?;
        let base = prior.map_or(0, |(rev, old_base, dirty)| if dirty { old_base } else { rev });
        let revision = prior.map_or(0, |(rev, _, _)| rev);
        let change_id = Uuid::new_v4().to_string();
        self.db.execute("INSERT INTO notes(id,body,pinned,checklist,revision,base_revision,change_id,deleted,dirty,conflict_of)
            VALUES(?1,?2,?3,?4,?5,?6,?7,0,1,NULL)
            ON CONFLICT(id) DO UPDATE SET body=excluded.body,pinned=excluded.pinned,checklist=excluded.checklist,
            base_revision=excluded.base_revision,change_id=excluded.change_id,deleted=0,dirty=1",
            params![id, body, pinned, checklist, revision, base, change_id])?;
        Ok(id)
    }

    pub fn delete(&mut self, id: &str) -> Result<(), SyncError> {
        let prior = self.db.query_row("SELECT revision, base_revision, dirty FROM notes WHERE id=?1", [id],
            |r| Ok((r.get::<_, u64>(0)?, r.get::<_, u64>(1)?, r.get::<_, bool>(2)?))).optional()?;
        if let Some((rev, old_base, dirty)) = prior {
            let base = if dirty { old_base } else { rev };
            self.db.execute("UPDATE notes SET deleted=1,dirty=1,base_revision=?2,change_id=?3 WHERE id=?1",
                params![id, base, Uuid::new_v4().to_string()])?;
        }
        Ok(())
    }

    pub fn pending(&self) -> Result<Vec<Change>, SyncError> {
        let mut stmt = self.db.prepare("SELECT id,base_revision,change_id,body,pinned,checklist,deleted FROM notes WHERE dirty=1")?;
        Ok(stmt.query_map([], |r| Ok(Change { id: r.get(0)?, base_revision: r.get(1)?,
            change_id: r.get(2)?, body: r.get(3)?, pinned: r.get(4)?, checklist: r.get(5)?,
            deleted: r.get(6)? }))?.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn cursor(&self) -> Result<u64, SyncError> {
        Ok(self.db.query_row("SELECT value FROM metadata WHERE key='cursor'", [], |r| r.get::<_, String>(0))
            .optional()?.and_then(|v| v.parse().ok()).unwrap_or(0))
    }

    pub fn apply(&mut self, response: &SyncResponse) -> Result<(), SyncError> {
        if response.version != PROTOCOL_VERSION { return Err(SyncError::Version); }
        let tx = self.db.transaction()?;
        for change_id in &response.acknowledged {
            tx.execute("UPDATE notes SET dirty=0 WHERE change_id=?1", [change_id])?;
        }
        let mut first_skipped = None::<u64>;
        for Event { sequence, note } in &response.events {
            let dirty: bool = tx.query_row("SELECT dirty FROM notes WHERE id=?1", [&note.id], |r| r.get(0)).optional()?.unwrap_or(false);
            if dirty {
                first_skipped = Some(first_skipped.map_or(*sequence, |first| first.min(*sequence)));
                continue;
            }
            tx.execute("INSERT INTO notes(id,body,pinned,checklist,revision,base_revision,change_id,deleted,dirty,conflict_of)
                VALUES(?1,?2,?3,?4,?5,?5,?6,?7,0,?8)
                ON CONFLICT(id) DO UPDATE SET body=excluded.body,pinned=excluded.pinned,checklist=excluded.checklist,
                revision=excluded.revision,base_revision=excluded.base_revision,change_id=excluded.change_id,
                deleted=excluded.deleted,dirty=0,conflict_of=excluded.conflict_of",
                params![note.id, note.body, note.pinned, note.checklist, note.revision,
                    note.change_id, note.deleted, note.conflict_of])?;
        }
        // A newer local edit may have arrived while the request was in flight. Replay the
        // skipped event after that edit is acknowledged, rather than advancing past it.
        let cursor = first_skipped.map_or(response.cursor, |first| response.cursor.min(first.saturating_sub(1)));
        tx.execute("INSERT INTO metadata(key,value) VALUES('cursor',?1) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
            [cursor.to_string()])?;
        tx.commit()?;
        Ok(())
    }
}

pub async fn pair(address: &str, fingerprint: &str, device_id: &str, code: &str) -> Result<String, SyncError> {
    let client = pinned_client(address, fingerprint).await?;
    let response = client.post(format!("{HUB_ORIGIN}/pair"))
        .json(&serde_json::json!({ "device_id": device_id, "code": code }))
        .send().await?;
    if response.status() == reqwest::StatusCode::FORBIDDEN { return Err(SyncError::PairingCode); }
    let response = response.error_for_status()?;
    let value: serde_json::Value = response.json().await?;
    value["token"].as_str().map(str::to_owned).ok_or(SyncError::Certificate)
}

pub async fn exchange(address: &str, fingerprint: &str, request: &SyncRequest) -> Result<SyncResponse, SyncError> {
    let client = pinned_client(address, fingerprint).await?;
    let response = client.post(format!("{HUB_ORIGIN}/sync"))
        .json(request).send().await?.error_for_status()?;
    let body: SyncResponse = response.json().await?;
    if body.version != PROTOCOL_VERSION { return Err(SyncError::Version); }
    Ok(body)
}

#[cfg(test)]
mod tests {
    use super::*;
    use front_console_core::HubState;
    #[test] fn control_retries_only_replay_the_ack() {
        let mut store = Store::open(":memory:").unwrap();
        assert_eq!(store.reserve_control("A").unwrap(), None);
        assert_eq!(store.reserve_control("A").unwrap(), Some(false));
        store.confirm_control("A").unwrap();
        assert_eq!(store.reserve_control("A").unwrap(), Some(true));
        assert_eq!(store.reserve_control("B").unwrap(), None);
    }
    #[test] fn offline_edit_survives_until_acknowledged() {
        let mut store = Store::open(":memory:").unwrap();
        let id = store.save(None, "first", false, false).unwrap();
        store.save(Some(&id), "offline", true, false).unwrap();
        assert_eq!(store.pending().unwrap().len(), 1);
        assert_eq!(store.pending().unwrap()[0].body, "offline");
        let cid = store.pending().unwrap()[0].change_id.clone();
        store.apply(&SyncResponse { version: 1, acknowledged: vec![cid.clone()],
            events: vec![Event { sequence: 1, note: Note { id: id.clone(), body: "offline".into(),
                pinned: true, checklist: false, revision: 1, change_id: cid, deleted: false, conflict_of: None } }], cursor: 1 }).unwrap();
        assert!(store.pending().unwrap().is_empty());
        assert_eq!(store.notes().unwrap()[0].revision, 1);
    }
    #[test] fn duplicate_response_is_safe() {
        let mut store = Store::open(":memory:").unwrap();
        let note = Note { id: "n".into(), body: "hello".into(), pinned: false, checklist: false,
            revision: 1, change_id: "c".into(), deleted: false, conflict_of: None };
        let response = SyncResponse { version: 1, acknowledged: vec![], events: vec![Event { sequence: 1, note }], cursor: 1 };
        store.apply(&response).unwrap(); store.apply(&response).unwrap();
        assert_eq!(store.notes().unwrap().len(), 1);
    }
    #[test] fn edit_during_request_replays_skipped_event() {
        let mut store = Store::open(":memory:").unwrap();
        let id = store.save(None, "first", false, false).unwrap();
        let first_id = store.pending().unwrap()[0].change_id.clone();
        let initial = Event { sequence: 1, note: Note { id: id.clone(), body: "first".into(),
            pinned: false, checklist: false, revision: 1, change_id: first_id.clone(),
            deleted: false, conflict_of: None } };
        store.apply(&SyncResponse { version: 1, acknowledged: vec![first_id],
            events: vec![initial], cursor: 1 }).unwrap();

        store.save(Some(&id), "in flight", false, false).unwrap();
        let in_flight_id = store.pending().unwrap()[0].change_id.clone();
        store.save(Some(&id), "newer local edit", false, false).unwrap();
        let newer_id = store.pending().unwrap()[0].change_id.clone();
        let in_flight = Event { sequence: 2, note: Note { id: id.clone(), body: "in flight".into(),
            pinned: false, checklist: false, revision: 2, change_id: in_flight_id.clone(),
            deleted: false, conflict_of: None } };
        store.apply(&SyncResponse { version: 1, acknowledged: vec![in_flight_id],
            events: vec![in_flight.clone()], cursor: 2 }).unwrap();
        assert_eq!(store.cursor().unwrap(), 1);
        assert_eq!(store.pending().unwrap()[0].body, "newer local edit");

        let conflict = Event { sequence: 3, note: Note { id: "conflict".into(),
            body: "newer local edit".into(), pinned: false, checklist: false, revision: 1,
            change_id: newer_id.clone(), deleted: false, conflict_of: Some(id) } };
        store.apply(&SyncResponse { version: 1, acknowledged: vec![newer_id],
            events: vec![in_flight, conflict], cursor: 3 }).unwrap();
        assert_eq!(store.cursor().unwrap(), 3);
        let notes = store.notes().unwrap();
        assert!(notes.iter().any(|note| note.body == "in flight"));
        assert!(notes.iter().any(|note| note.body == "newer local edit"));
    }
    #[test] fn mac_to_hub_to_windows_and_reconnect_conflict() {
        let mut hub = HubState::default();
        let mut mac = Store::open(":memory:").unwrap();
        let mut windows = Store::open(":memory:").unwrap();
        let id = mac.save(None, "mac first", false, false).unwrap();
        let request = |device: &str, since: u64, changes: Vec<Change>| SyncRequest {
            version: 1, device_id: device.into(), token: "test".into(), since, changes
        };
        let mac_response = hub.exchange(request("mac", 0, mac.pending().unwrap())).unwrap();
        mac.apply(&mac_response).unwrap();
        let win_response = hub.exchange(request("windows", 0, vec![])).unwrap();
        windows.apply(&win_response).unwrap();
        assert_eq!(windows.notes().unwrap()[0].body, "mac first");

        windows.save(Some(&id), "windows offline", false, false).unwrap();
        mac.save(Some(&id), "mac second", false, false).unwrap();
        let mac_response = hub.exchange(request("mac", mac.cursor().unwrap(), mac.pending().unwrap())).unwrap();
        mac.apply(&mac_response).unwrap();
        let win_response = hub.exchange(request("windows", windows.cursor().unwrap(), windows.pending().unwrap())).unwrap();
        windows.apply(&win_response).unwrap();
        assert_eq!(windows.notes().unwrap().len(), 2);
        assert!(windows.notes().unwrap().iter().any(|n| n.body == "windows offline" && n.conflict_of.as_deref() == Some(id.as_str())));
        let mac_response = hub.exchange(request("mac", mac.cursor().unwrap(), vec![])).unwrap();
        mac.apply(&mac_response).unwrap();
        assert_eq!(mac.notes().unwrap().len(), 2);
    }
}
