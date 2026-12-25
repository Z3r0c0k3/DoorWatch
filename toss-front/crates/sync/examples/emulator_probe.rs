use front_console_core::{Change, PROTOCOL_VERSION, SyncRequest};
use std::env;
use uuid::Uuid;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let address = env::var("FRONT_HUB_ADDRESS")?;
    let fingerprint = env::var("FRONT_CERT_FINGERPRINT")?;
    let code = env::var("FRONT_PAIR_CODE")?;
    let device_id = Uuid::new_v4().to_string();
    let token = front_console_sync::pair(&address, &fingerprint, &device_id, &code).await?;
    let note_id = Uuid::new_v4().to_string();
    let change = Change { id: note_id.clone(), base_revision: 0,
        change_id: Uuid::new_v4().to_string(), body: "DesktopToAndroid".into(),
        pinned: false, checklist: false, deleted: false };
    let request = |since, changes| SyncRequest { version: PROTOCOL_VERSION,
        device_id: device_id.clone(), token: token.clone(), since, changes };
    let response = front_console_sync::exchange(&address, &fingerprint, &request(0, vec![change.clone()])).await?;
    assert!(response.events.iter().any(|event| event.note.id == note_id));
    if let Ok(expected) = env::var("FRONT_EXPECT_ANDROID_BODY") {
        assert!(response.events.iter().any(|event| event.note.body == expected));
    }
    let replay = front_console_sync::exchange(&address, &fingerprint,
        &request(response.cursor, vec![change])).await?;
    assert!(replay.events.is_empty());
    let edit = Change { id: note_id.clone(), base_revision: 1,
        change_id: Uuid::new_v4().to_string(), body: "DesktopEditOne".into(),
        pinned: false, checklist: false, deleted: false };
    let accepted = front_console_sync::exchange(&address, &fingerprint,
        &request(replay.cursor, vec![edit])).await?;
    assert_eq!(accepted.events.last().unwrap().note.revision, 2);
    let concurrent = Change { id: note_id.clone(), base_revision: 1,
        change_id: Uuid::new_v4().to_string(), body: "DesktopConcurrent".into(),
        pinned: false, checklist: false, deleted: false };
    let forked = front_console_sync::exchange(&address, &fingerprint,
        &request(accepted.cursor, vec![concurrent])).await?;
    assert_eq!(forked.events.last().unwrap().note.conflict_of.as_deref(), Some(note_id.as_str()));
    let stale_delete = Change { id: note_id.clone(), base_revision: 1,
        change_id: Uuid::new_v4().to_string(), body: String::new(),
        pinned: false, checklist: false, deleted: true };
    let ignored = front_console_sync::exchange(&address, &fingerprint,
        &request(forked.cursor, vec![stale_delete])).await?;
    assert!(ignored.events.is_empty());
    let delete = Change { id: note_id, base_revision: 2,
        change_id: Uuid::new_v4().to_string(), body: String::new(),
        pinned: false, checklist: false, deleted: true };
    let tombstone = front_console_sync::exchange(&address, &fingerprint,
        &request(ignored.cursor, vec![delete])).await?;
    assert!(tombstone.events.last().unwrap().note.deleted);
    println!("pair_sync_replay_conflict_delete_ok initial_events={}", response.events.len());
    Ok(())
}
