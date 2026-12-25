use super::{AppState, ConnectionConfig, default_name, display};
use front_console_platform::{self as platform, ClipboardItem};
use front_console_sync::{self as sync, ClipInfo, CommandAck, ControlClient, ControlResponse, ControlCommand, SyncError};
use serde::Serialize;
use std::{sync::Arc, time::{Duration, Instant}};
use tokio::sync::{MutexGuard, Notify};
use tauri::{AppHandle, Manager, State, async_runtime::spawn_blocking};

mod automatic;

#[derive(Default)]
pub(super) struct Session {
    client: Option<ControlClient>,
    clip: Option<ClipInfo>,
    error: Option<String>,
    media_error: Option<String>,
    pub(super) display_error: Option<String>,
    ack: Option<CommandAck>,
    automatic: automatic::Mirror,
    uploading: bool,
    interrupt: Arc<Notify>,
    last_poll: Option<Instant>,
}

impl Session {
    fn begin_auto_upload(&mut self, interrupt: &Arc<Notify>) -> Result<(), SyncError> {
        if !Arc::ptr_eq(interrupt, &self.interrupt) {
            return Err(SyncError::Expired);
        }
        self.uploading = true;
        Ok(())
    }

    fn disconnect_clipboard(&mut self) {
        self.interrupt.notify_one();
        self.interrupt = Arc::default();
        self.last_poll = None;
        let warning = if self.uploading {
            Some("전송 중에 연결이 끊겼어요. 공유 항목을 확인하고 파일이 없으면 다시 보내 주세요.".into())
        } else {
            self.automatic.error.take()
        };
        self.uploading = false;
        self.automatic = automatic::Mirror::default();
        self.automatic.error = warning;
    }
}

#[derive(Serialize)]
pub(super) struct PortalStatus {
    name: String,
    platform: &'static str,
    media_enabled: bool,
    display: Option<display::DisplayView>,
    clipboard_sync: bool,
    clipboard_uploading: bool,
    clipboard_message: Option<String>,
    clipboard_error: Option<String>,
    online: bool,
    error: Option<String>,
    media_error: Option<String>,
    clip: Option<ClipSummary>,
}

#[derive(Serialize)]
struct ClipSummary {
    id: String,
    kind: String,
    sender: String,
    count: usize,
    size: usize,
    expires_at: u64,
}

#[tauri::command]
pub(super) async fn portal_status(state: State<'_, AppState>) -> Result<PortalStatus, String> {
    let config = state.connection()?;
    let mut display = display::view(&config).await;
    let session = state.portal.lock().map_err(|e| e.to_string())?;
    if let Some(view) = &mut display {
        view.error = view.error.take().or_else(|| session.display_error.clone());
    }
    let clip = session.clip.as_ref().map(|clip| ClipSummary {
        id: clip.id.clone(), kind: clip.kind.clone(), sender: clip.sender.clone(),
        count: clip.files.len(), size: clip.files.iter().map(|f| f.size).sum(), expires_at: clip.expires_at,
    });
    Ok(PortalStatus {
        name: config.name, platform: std::env::consts::OS, media_enabled: config.media_enabled,
        clipboard_sync: config.clipboard_sync, clipboard_uploading: session.uploading, display,
        clipboard_message: session.automatic.message.clone(),
        clipboard_error: session.automatic.error.clone(),
        online: session.client.is_some(), clip, error: session.error.clone(),
        media_error: session.media_error.clone(),
    })
}

// Stop waiting on transfers before disabling or unlinking. An OS write that
// already started must finish before reporting that the switch is off.
pub(super) async fn stop_transfers(state: &AppState) -> Result<MutexGuard<'_, ()>, String> {
    state.portal.lock().map_err(|e| e.to_string())?.interrupt.notify_one();
    Ok(state.operation.lock().await)
}

#[tauri::command]
pub(super) async fn set_clipboard_sync(state: State<'_, AppState>, enabled: bool) -> Result<(), String> {
    let _guard = if enabled { state.begin_operation()? } else { stop_transfers(&state).await? };
    let mut config = state.connection()?;
    if enabled && (config.address.is_empty() || config.device_id.is_empty()) {
        return Err("프론트2와 먼저 페어링해 주세요.".into());
    }
    config.clipboard_sync = enabled;
    state.update(config)
}

#[tauri::command]
pub(super) fn set_controls(state: State<'_, AppState>, name: String, enabled: bool) -> Result<(), String> {
    let _guard = state.begin_operation()?;
    let mut config = state.connection()?;
    let name = name.trim();
    if name.encode_utf16().count() > 48 || name.chars().any(|c| {
        c.is_control() || matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
    }) {
        return Err("기기 이름은 한 줄로 48자까지 입력할 수 있어요.".into());
    }
    config.name = if name.is_empty() { default_name() } else { name.into() };
    config.media_enabled = enabled;
    state.update(config)
}

#[tauri::command]
pub(super) fn retry_control(state: State<'_, AppState>) {
    state.wake.notify_one();
}

fn user_error(error: SyncError) -> String {
    match error {
        SyncError::Network(_) => "프론트2에 연결할 수 없어요. 같은 네트워크인지 확인해 주세요.".into(),
        SyncError::Certificate | SyncError::Fingerprint => "인증서 지문이 일치하지 않아 연결을 중단했어요.".into(),
        _ => error.to_string(),
    }
}

async fn poll(state: &AppState, config: &ConnectionConfig) -> Result<(ControlClient, ControlResponse), String> {
    let (client, ack) = {
        let session = state.portal.lock().map_err(|e| e.to_string())?;
        (session.client.clone(), session.ack.clone())
    };
    let client = match client {
        Some(client) => client,
        None => ControlClient::connect(
            &config.address, &config.fingerprint, &config.device_id, &config.token()?
        ).await.map_err(user_error)?,
    };
    let display = display::report(config).await;
    let result = client.poll_with_display(std::env::consts::OS, &config.name, config.media_enabled, display, ack.as_ref())
        .await.map_err(user_error)?;
    Ok((client, result))
}

fn allowed(action: &str) -> bool {
    matches!(action, "play_pause" | "previous" | "next" | "volume_up" | "volume_down" | "mute")
}

async fn dispatch(state: &AppState, generation: u64, command: ControlCommand) -> Result<(), String> {
    let config = state.connection()?;
    if generation != config.generation { return Ok(()); }
    let id = command.id;
    let display_target = display::Target::from_action(&command.action);
    let prior = state.store.lock().map_err(|e| e.to_string())?.reserve_control(&id)
        .map_err(|e| e.to_string())?;
    let result = match (prior, display_target) {
        (Some(true), _) => Ok(()),
        (Some(false), _) => Err("이 명령은 이미 처리됐어요.".into()),
        (None, Some(target)) => display::switch(state, target, Some(generation)).await,
        (None, None) if !config.media_enabled || !allowed(&command.action) => Err("허용되지 않은 제어 요청이에요.".into()),
        (None, None) => spawn_blocking(move || platform::media_action(&command.action))
            .await.map_err(|e| e.to_string())?,
    };
    if prior.is_none() && result.is_ok() {
        state.store.lock().map_err(|e| e.to_string())?.confirm_control(&id).map_err(|e| e.to_string())?;
    }
    let current = state.config.lock().map_err(|e| e.to_string())?;
    if current.generation == generation {
        let mut session = state.portal.lock().map_err(|e| e.to_string())?;
        session.ack = Some(CommandAck { id, ok: result.is_ok() });
        if display_target.is_some() {
            session.display_error = result.err();
        } else {
            session.media_error = result.err();
        }
    }
    Ok(())
}

async fn tick(state: &AppState, config: ConnectionConfig) -> Result<bool, String> {
    let response = poll(state, &config).await;
    let command = {
        let current = state.config.lock().map_err(|e| e.to_string())?;
        if current.generation != config.generation { return Ok(false); }
        let mut session = state.portal.lock().map_err(|e| e.to_string())?;
        match response {
            Ok((client, result)) => {
                if session.last_poll.is_some_and(|t| t.elapsed() >= Duration::from_secs(10)) {
                    session.disconnect_clipboard();
                }
                session.last_poll = Some(Instant::now());
                session.client = Some(client);
                session.clip = result.clip;
                session.error = None;
                session.ack = None;
                if current.clipboard_sync { state.clipboard_wake.notify_one(); }
                result.command
            }
            Err(error) => {
                session.disconnect_clipboard();
                session.client = None;
                session.clip = None;
                session.error = Some(error.clone());
                return Err(error);
            }
        }
    };
    if let Some(command) = command {
        dispatch(state, config.generation, command).await?;
        return Ok(true);
    }
    Ok(false)
}

pub(super) async fn run(app: AppHandle) {
    let state = app.state::<AppState>();
    let mut retry_ms = 1500;
    while let Ok(config) = state.connection() {
        if config.address.is_empty() {
            state.wake.notified().await;
            continue;
        }
        let interval = if config.clipboard_sync { 750 } else { 1200 };
        let delay = match tick(&state, config).await {
            Ok(handled_command) => {
                retry_ms = 1500;
                // Acknowledge promptly and let the hub deliver the next queued control.
                if handled_command { 100 } else { interval }
            }
            Err(_) => {
                retry_ms = (retry_ms * 2).min(15_000);
                retry_ms
            }
        };
        tokio::select! {
            _ = state.wake.notified() => (),
            _ = tokio::time::sleep(Duration::from_millis(delay)) => (),
        }
    }
}

// The network poller keeps serving media controls during multi-chunk file
// transfers. Coalescing notifications process the most recent clipboard only.
pub(super) async fn run_clipboard(app: AppHandle) {
    let state = app.state::<AppState>();
    loop {
        state.clipboard_wake.notified().await;
        let Ok(_guard) = state.operation.try_lock() else { continue };
        if !state.connection().is_ok_and(|c| c.clipboard_sync && !c.address.is_empty()) {
            continue;
        }
        let (mut mirror, client, clip, interrupt) = {
            let Ok(session) = state.portal.lock() else { return };
            let Some(client) = session.client.clone() else { continue };
            (session.automatic.clone(), client, session.clip.clone(), session.interrupt.clone())
        };
        let io = automatic::Endpoint { state: &state, client: &client, interrupt: &interrupt };
        mirror.step(&io, clip.as_ref()).await;
        let Ok(mut session) = state.portal.lock() else { return };
        if Arc::ptr_eq(&session.interrupt, &interrupt) {
            session.uploading = false;
            session.automatic = mirror;
        }
    }
}

fn active_client(session: &Session) -> Result<ControlClient, String> {
    session.client.clone().ok_or_else(|| "프론트2에 연결한 뒤 다시 시도해 주세요.".into())
}

fn current_clip(state: &AppState, id: &str) -> Result<(ControlClient, ClipInfo), String> {
    let session = state.portal.lock().map_err(|e| e.to_string())?;
    let client = active_client(&session)?;
    let clip = session.clip.as_ref().filter(|c| c.id == id).ok_or_else(|| SyncError::Expired.to_string())?;
    Ok((client, clip.clone()))
}

async fn upload(client: &ControlClient, item: ClipboardItem) -> Result<String, SyncError> {
    let files: Vec<_> = item.files.into_iter().map(|file| sync::ClipFile {
        name: file.name, bytes: file.bytes,
    }).collect();
    client.upload(&item.kind, &files).await
}

async fn download(client: &ControlClient, clip: &ClipInfo) -> Result<ClipboardItem, SyncError> {
    let files = client.download(clip).await?.into_iter().map(|file| platform::ClipFile {
        name: file.name, bytes: file.bytes,
    }).collect();
    Ok(ClipboardItem { kind: clip.kind.clone(), files })
}

#[tauri::command]
pub(super) async fn send_clipboard(state: State<'_, AppState>) -> Result<(), String> {
    let _guard = state.begin_operation()?;
    let client = {
        let session = state.portal.lock().map_err(|e| e.to_string())?;
        active_client(&session)?
    };
    let automatic = state.connection()?.clipboard_sync;
    let (item, revision) = spawn_blocking(move || {
        let revision = automatic.then(platform::clipboard_revision).and_then(Result::ok);
        platform::read_clipboard().map(|item| (item, revision))
    }).await.map_err(|e| e.to_string())??;
    let result = upload(&client, item).await;
    state.wake.notify_one();
    let id = result.map_err(user_error)?;
    if automatic {
        let mut session = state.portal.lock().map_err(|e| e.to_string())?;
        let current = session.clip.as_ref().map(|clip| clip.id.clone());
        session.automatic.sent(revision, current, id);
    }
    Ok(())
}

#[tauri::command]
pub(super) async fn receive_clipboard(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let _guard = state.begin_operation()?;
    let (client, clip) = current_clip(&state, &id)?;
    let result = download(&client, &clip).await;
    state.wake.notify_one();
    let item = result.map_err(user_error)?;
    let root = state.clipboard_dir.clone();
    let automatic = state.connection()?.clipboard_sync;
    let revision = spawn_blocking(move || {
        platform::write_clipboard(item, &root)?;
        Ok::<_, String>(automatic.then(platform::clipboard_revision).and_then(Result::ok))
    }).await.map_err(|e| e.to_string())??;
    if automatic {
        state.portal.lock().map_err(|e| e.to_string())?.automatic.received(revision, id);
    }
    Ok(())
}

#[tauri::command]
pub(super) async fn clear_clipboard_share(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let _guard = state.begin_operation()?;
    let (client, _) = current_clip(&state, &id)?;
    let result = client.clear(&id).await;
    state.wake.notify_one();
    result.map_err(user_error)
}

#[cfg(test)]
mod tests {
    #[test]
    fn interrupted_upload_remains_visible_and_old_session_cannot_send() {
        let mut session = super::Session::default();
        let old = session.interrupt.clone();
        session.begin_auto_upload(&old).unwrap();
        assert!(session.uploading);
        session.disconnect_clipboard();
        session.disconnect_clipboard();
        assert!(session.automatic.error.is_some());
        assert!(session.begin_auto_upload(&old).is_err());
        assert!(!session.uploading);
    }

    #[test]
    fn only_known_controls_are_dispatched() {
        for action in ["play_pause", "previous", "next", "volume_up", "volume_down", "mute"] {
            assert!(super::allowed(action));
        }
        assert!(!super::allowed("open_app"));
        assert!(!super::allowed("volume_up --more"));
    }
}
