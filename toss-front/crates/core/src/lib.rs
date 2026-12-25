use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use uuid::Uuid;

pub const PROTOCOL_VERSION: u32 = 1;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Note {
    pub id: String,
    pub body: String,
    pub pinned: bool,
    pub checklist: bool,
    pub revision: u64,
    pub change_id: String,
    pub deleted: bool,
    pub conflict_of: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Change {
    pub id: String,
    pub base_revision: u64,
    pub change_id: String,
    pub body: String,
    pub pinned: bool,
    pub checklist: bool,
    pub deleted: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event { pub sequence: u64, pub note: Note }

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncRequest {
    pub version: u32,
    pub device_id: String,
    pub token: String,
    pub since: u64,
    pub changes: Vec<Change>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncResponse {
    pub version: u32,
    pub acknowledged: Vec<String>,
    pub events: Vec<Event>,
    pub cursor: u64,
}

/// Reference implementation of the hub's merge rule. The Android hub persists
/// the same note, event and change-id records in Room.
#[derive(Default)]
pub struct HubState {
    pub notes: HashMap<String, Note>,
    pub events: Vec<Event>,
    applied: HashSet<String>,
}

impl HubState {
    pub fn apply(&mut self, change: &Change) -> Option<Note> {
        if !self.applied.insert(change.change_id.clone()) { return None; }
        let current = self.notes.get(&change.id);
        let stale = current.map_or(change.base_revision != 0, |n| n.revision != change.base_revision);
        if stale && change.deleted { return None; } // A stale delete must never destroy an edit.
        let (id, revision, conflict_of) = if stale {
            (Uuid::new_v5(&Uuid::NAMESPACE_OID, change.change_id.as_bytes()).to_string(), 1,
             Some(change.id.clone()))
        } else {
            (change.id.clone(), current.map_or(1, |n| n.revision + 1), None)
        };
        let note = Note { id: id.clone(), body: change.body.clone(), pinned: change.pinned,
            checklist: change.checklist, revision, change_id: change.change_id.clone(),
            deleted: change.deleted, conflict_of };
        self.notes.insert(id, note.clone());
        self.events.push(Event { sequence: self.events.len() as u64 + 1, note: note.clone() });
        Some(note)
    }

    pub fn exchange(&mut self, req: SyncRequest) -> Result<SyncResponse, &'static str> {
        if req.version != PROTOCOL_VERSION { return Err("unsupported protocol version"); }
        let acknowledged = req.changes.iter().map(|c| c.change_id.clone()).collect();
        for change in &req.changes { self.apply(change); }
        Ok(SyncResponse { version: PROTOCOL_VERSION, acknowledged,
            events: self.events.iter().filter(|e| e.sequence > req.since).cloned().collect(),
            cursor: self.events.len() as u64 })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn change(id: &str, base: u64, cid: &str, body: &str, deleted: bool) -> Change {
        Change { id: id.into(), base_revision: base, change_id: cid.into(), body: body.into(),
            pinned: false, checklist: false, deleted }
    }
    #[test] fn round_trip_schema() {
        let req = SyncRequest { version: 1, device_id: "mac".into(), token: "secret".into(),
            since: 0, changes: vec![change("note-1", 0, "change-1", "hello", false)] };
        assert_eq!(serde_json::from_str::<SyncRequest>(&serde_json::to_string(&req).unwrap()).unwrap(), req);
    }
    #[test] fn duplicates_are_idempotent() {
        let mut hub = HubState::default();
        let c = change("n", 0, "c1", "alpha", false);
        hub.apply(&c); hub.apply(&c);
        assert_eq!(hub.events.len(), 1);
        assert_eq!(hub.notes["n"].revision, 1);
    }
    #[test] fn concurrent_edits_keep_both_contents() {
        let mut hub = HubState::default();
        hub.apply(&change("n", 0, "c1", "base", false));
        hub.apply(&change("n", 1, "c2", "mac", false));
        hub.apply(&change("n", 1, "c3", "windows", false));
        assert_eq!(hub.notes["n"].body, "mac");
        assert!(hub.notes.values().any(|n| n.body == "windows" && n.conflict_of.as_deref() == Some("n")));
    }
    #[test] fn tombstone_prevents_resurrection() {
        let mut hub = HubState::default();
        hub.apply(&change("n", 0, "c1", "base", false));
        hub.apply(&change("n", 1, "c2", "base", true));
        hub.apply(&change("n", 1, "c3", "offline edit", false));
        assert!(hub.notes["n"].deleted);
        assert!(hub.notes.values().any(|n| n.body == "offline edit" && !n.deleted));
        hub.apply(&change("n", 1, "c4", "base", true));
        assert!(hub.notes["n"].deleted);
    }
    #[test] fn cursor_replays_only_new_events() {
        let mut hub = HubState::default();
        let request = |since, changes| SyncRequest { version: 1, device_id: "mac".into(), token: "x".into(), since, changes };
        let first = hub.exchange(request(0, vec![change("n", 0, "c1", "one", false)])).unwrap();
        assert_eq!(first.events.len(), 1);
        let second = hub.exchange(request(first.cursor, vec![])).unwrap();
        assert!(second.events.is_empty());
    }
}
