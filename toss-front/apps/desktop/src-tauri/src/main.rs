#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use front_console_core::{Note, PROTOCOL_VERSION, SyncRequest};
use front_console_sync::Store;
use serde::{Deserialize, Serialize};
use std::{fs, path::PathBuf, sync::{Arc, Mutex}};
use tauri::{Emitter, Manager, State, menu::{Menu, MenuItem}, tray::TrayIconBuilder};
use uuid::Uuid;
mod portal;
mod display;
mod installer;
mod update;
mod widget;
mod widget_layout;
use widget_layout::WidgetLayout;

fn default_name() -> String {
    if cfg!(target_os = "macos") { "Mac".into() } else { "Windows".into() }
}

fn default_media() -> bool { true }

#[derive(Clone, Serialize, Deserialize)]
struct ConnectionConfig {
    address: String,
    fingerprint: String,
    device_id: String,
    #[serde(default = "default_name")]
    name: String,
    #[serde(default = "default_media")]
    media_enabled: bool,
    // Opt-in is specific to this PC and pairing, including after an upgrade.
    #[serde(default)]
    clipboard_sync: bool,
    #[serde(default)]
    display_enabled: bool,
    // Local preference, never included in a sync request.
    #[serde(default)]
    right_display: Option<String>,
    #[serde(skip)]
    generation: u64,
}

impl Default for ConnectionConfig {
    fn default() -> Self {
        Self {
            address: String::new(), fingerprint: String::new(), device_id: String::new(),
            name: default_name(), media_enabled: default_media(), clipboard_sync: false,
            display_enabled: false, right_display: None, generation: 0,
        }
    }
}

impl ConnectionConfig {
    fn token(&self) -> Result<String, String> {
        keyring::Entry::new("front-console", &self.device_id).map_err(|e| e.to_string())?
            .get_password().map_err(|_| "저장된 연결 정보가 없습니다. 프론트2에서 새 코드를 발급해 다시 페어링하세요.".into())
    }
}

struct AppState {
    startup: widget::Startup,
    store: Mutex<Store>,
    note_sync: tokio::sync::Mutex<Option<std::time::Instant>>,
    widget_editor: widget::Editor,
    config: Arc<Mutex<ConnectionConfig>>,
    config_path: PathBuf,
    clipboard_dir: PathBuf,
    portal: Mutex<portal::Session>,
    operation: tokio::sync::Mutex<()>,
    wake: tokio::sync::Notify,
    clipboard_wake: tokio::sync::Notify,
}

impl AppState {
    fn connection(&self) -> Result<ConnectionConfig, String> {
        Ok(self.config.lock().map_err(|e| e.to_string())?.clone())
    }

    fn begin_operation(&self) -> Result<tokio::sync::MutexGuard<'_, ()>, String> {
        self.operation.try_lock().map_err(|_| "진행 중인 작업을 마친 뒤 다시 시도해 주세요.".into())
    }

    fn update(&self, mut next: ConnectionConfig) -> Result<(), String> {
        let mut current = self.config.lock().map_err(|e| e.to_string())?;
        let mut portal = self.portal.lock().map_err(|e| e.to_string())?;
        next.generation = current.generation.wrapping_add(1);
        fs::write(&self.config_path, serde_json::to_vec_pretty(&next).map_err(|e| e.to_string())?)
            .map_err(|e| e.to_string())?;
        *current = next;
        *portal = portal::Session::default();
        self.wake.notify_one();
        Ok(())
    }
}

#[derive(Serialize)]
struct Status { connected: bool, pending: usize, cursor: u64, address: String }

#[tauri::command]
fn list_notes(state: State<'_, AppState>) -> Result<Vec<Note>, String> {
    state.store.lock().map_err(|e| e.to_string())?.notes().map_err(|e| e.to_string())
}

// Hold the same store lock for the version check and the write. A stale
// editor must not overwrite edits from the other window or revive a deletion.
fn check_edit(store: &Store, id: &str, expected: Option<&str>) -> Result<(), String> {
    if store.notes().map_err(|e| e.to_string())?.iter()
        .any(|n| n.id == id && Some(n.change_id.as_str()) == expected)
    {
        Ok(())
    } else {
        Err("다른 창이나 기기에서 메모를 변경했어요. 다시 열거나 새 메모로 저장해 주세요.".into())
    }
}

#[tauri::command]
fn save_note(app: tauri::AppHandle, state: State<'_, AppState>, id: Option<String>, expected_change: Option<String>,
             body: String, pinned: bool, checklist: bool) -> Result<String, String> {
    if body.trim().is_empty() { return Err("내용을 입력하세요".into()); }
    let mut store = state.store.lock().map_err(|e| e.to_string())?;
    if let Some(id) = &id { check_edit(&store, id, expected_change.as_deref())?; }
    let saved = store.save(id.as_deref(), body.trim(), pinned, checklist).map_err(|e| e.to_string())?;
    drop(store);
    let _ = app.emit("notes-changed", ());
    Ok(saved)
}

#[tauri::command]
fn delete_note(app: tauri::AppHandle, state: State<'_, AppState>, id: String, expected_change: String) -> Result<(), String> {
    let mut store = state.store.lock().map_err(|e| e.to_string())?;
    check_edit(&store, &id, Some(&expected_change))?;
    store.delete(&id).map_err(|e| e.to_string())?;
    drop(store);
    let _ = app.emit("notes-changed", ());
    Ok(())
}

#[tauri::command]
fn status(state: State<'_, AppState>) -> Result<Status, String> {
    let config = state.connection()?;
    let store = state.store.lock().map_err(|e| e.to_string())?;
    let connected = !config.address.is_empty();
    Ok(Status { connected, pending: store.pending().map_err(|e| e.to_string())?.len(),
        cursor: store.cursor().map_err(|e| e.to_string())?, address: config.address })
}

#[tauri::command]
async fn pair_device(app: tauri::AppHandle, state: State<'_, AppState>, address: String, fingerprint: String, code: String) -> Result<(), String> {
    let _guard = state.begin_operation()?;
    let config = state.connection()?;
    let id = if config.device_id.is_empty() { Uuid::new_v4().to_string() } else { config.device_id.clone() };
    let token = front_console_sync::pair(address.trim(), fingerprint.trim(), &id, code.trim())
        .await.map_err(|e| e.to_string())?;
    keyring::Entry::new("front-console", &id).map_err(|e| e.to_string())?
        .set_password(&token).map_err(|e| e.to_string())?;
    let verified = keyring::Entry::new("front-console", &id).map_err(|e| e.to_string())?
        .get_password().map_err(|e| e.to_string())?;
    if verified != token { return Err("저장된 페어링 자격 증명을 다시 읽을 수 없습니다".into()); }
    state.update(ConnectionConfig {
        address: address.trim().into(), fingerprint: fingerprint.trim().into(), device_id: id,
        clipboard_sync: false, display_enabled: false, ..config
    })?;
    let _ = app.emit("notes-changed", ());
    Ok(())
}

#[tauri::command]
async fn unlink_device(app: tauri::AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    let _guard = portal::stop_transfers(&state).await?;
    let mut config = state.connection()?;
    if !config.device_id.is_empty() {
        let _ = keyring::Entry::new("front-console", &config.device_id)
            .map_err(|e| e.to_string())?.delete_credential();
    }
    config.address.clear(); config.fingerprint.clear();
    config.clipboard_sync = false;
    config.display_enabled = false;
    state.update(config)?;
    let _ = app.emit("notes-changed", ());
    Ok(())
}

#[tauri::command]
async fn sync_now(app: tauri::AppHandle, state: State<'_, AppState>, periodic: Option<bool>) -> Result<bool, String> {
    // Both windows can tick, including when the main webview is throttled.
    let mut last = state.note_sync.lock().await;
    if periodic == Some(true) && last.is_some_and(|at| at.elapsed().as_secs() < 25) {
        return Ok(false);
    }
    let config = state.connection()?;
    if config.address.is_empty() { return Err("프론트2와 페어링하세요".into()); }
    *last = Some(std::time::Instant::now());
    let token = config.token()?;
    let (pending, cursor) = {
        let store = state.store.lock().map_err(|e| e.to_string())?;
        (store.pending().map_err(|e| e.to_string())?, store.cursor().map_err(|e| e.to_string())?)
    };
    let request = SyncRequest { version: PROTOCOL_VERSION, device_id: config.device_id.clone(), token,
        since: cursor, changes: pending };
    let response = front_console_sync::exchange(&config.address, &config.fingerprint, &request)
        .await.map_err(|e| e.to_string())?;
    if config.generation != state.connection()?.generation {
        return Err("연결 설정이 바뀌었어요. 다시 동기화해 주세요.".into());
    }
    state.store.lock().map_err(|e| e.to_string())?.apply(&response).map_err(|e| e.to_string())?;
    let _ = app.emit("notes-changed", ());
    Ok(true)
}

fn show_main(app: &tauri::AppHandle) {
    if !widget::main_available(app) { return; }
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

type Invoke = tauri::ipc::Invoke<tauri::Wry>;

fn restricted(handler: impl Fn(Invoke) -> bool) -> impl Fn(Invoke) -> bool {
    move |invoke| {
        let webview = invoke.message.webview_ref();
        if webview.label() == widget::LABEL
            && !matches!(invoke.message.command(), "window_ready" | "widget_notes")
            && !widget::ready(webview.app_handle())
        {
            invoke.resolver.reject("창을 준비하고 있어요.");
            return true;
        }
        if widget::permitted(invoke.message.webview_ref().label(), invoke.message.command()) {
            handler(invoke)
        } else {
            invoke.resolver.reject("허용되지 않은 창 요청이에요.");
            true
        }
    }
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| show_main(app)))
        .plugin(tauri_plugin_autostart::init(tauri_plugin_autostart::MacosLauncher::LaunchAgent, None))
        .on_window_event(widget::handle)
        .setup(|app| {
            let dir = app.path().app_data_dir()?;
            fs::create_dir_all(&dir)?;
            let config_path = dir.join("connection.json");
            let config = fs::read(&config_path).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default();
            let store = Store::open(dir.join("notes.sqlite"))?;
            app.manage(WidgetLayout::load(&dir));
            app.manage(update::Updater::default());
            app.manage(AppState {
                startup: widget::Startup::default(),
                note_sync: tokio::sync::Mutex::new(None),
                widget_editor: widget::Editor::default(),
                store: Mutex::new(store), config: Arc::new(Mutex::new(config)), config_path,
                clipboard_dir: dir.join("Clipboard"), portal: Mutex::default(),
                operation: tokio::sync::Mutex::new(()), wake: tokio::sync::Notify::new(),
                clipboard_wake: tokio::sync::Notify::new(),
            });
            // Tauri creates automatic windows before setup. Even a hidden
            // webview starts its scripts immediately, so manage every state
            // before allowing either page to make its first IPC call.
            // WebView2 can deliver IPC while the next window is being built.
            // Register the hidden widget before the main page can ask for it.
            for label in [widget::LABEL, "main"] {
                let build = || -> Result<(), Box<dyn std::error::Error>> {
                    let config = app.config().app.windows.iter()
                        .find(|window| window.label == label).ok_or("Missing desktop window config")?;
                    tauri::WebviewWindowBuilder::from_config(app.handle(), config)?.build()?;
                    Ok(())
                };
                if let Err(error) = build() {
                    if label == "main" { return Err(error); }
                    widget::widget_failed(app.handle());
                }
            }
            tauri::async_runtime::spawn(portal::run(app.handle().clone()));
            tauri::async_runtime::spawn(portal::run_clipboard(app.handle().clone()));
            let open = MenuItem::with_id(app, "open", "Front PORTAL 열기", true, None::<&str>)?;
            let notes = MenuItem::with_id(app, "notes-widget", "메모 위젯 열기", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "종료", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&open, &notes, &quit])?;
            TrayIconBuilder::new().tooltip("Front PORTAL").icon(app.default_window_icon().ok_or("missing icon")?.clone())
                .menu(&menu).on_menu_event(|app, event| match event.id().as_ref() {
                    "open" => show_main(app),
                    "notes-widget" => { if widget::show(app, true).is_err() { show_main(app); } },
                    "quit" => app.exit(0),
                    _ => {}
                }).build(app)?;
            widget::native_ready(app.handle());
            Ok(())
        })
        .invoke_handler(restricted(tauri::generate_handler![
            widget::show_widget, widget::hide_widget, widget::widget_notes, widget::widget_on_top, widget::open_notes,
            widget::widget_editing, widget::window_ready,
            list_notes, save_note, delete_note, status, pair_device, unlink_device, sync_now,
            portal::portal_status, portal::set_controls, portal::retry_control, portal::set_clipboard_sync,
            portal::send_clipboard, portal::receive_clipboard, portal::clear_clipboard_share,
            display::switch_display, display::set_display_target, display::set_display_enabled,
            update::update_status, update::set_update_token, update::clear_update_token,
            update::check_update, update::install_update,
        ]))
        .build(tauri::generate_context!())
        .expect("Front PORTAL failed to start")
        .run(|app, event| match event {
            tauri::RunEvent::ExitRequested { api, .. } => widget::request_exit(app, api),
            tauri::RunEvent::Exit => app.state::<WidgetLayout>().flush(),
            #[cfg(target_os = "macos")]
            tauri::RunEvent::Reopen { .. } => show_main(app),
            _ => {}
        });
}

#[cfg(test)]
mod tests {
    #[test]
    fn main_and_widget_are_created_only_after_state_is_ready() {
        let config: serde_json::Value = serde_json::from_str(include_str!("../tauri.conf.json")).unwrap();
        let windows = config["app"]["windows"].as_array().unwrap();
        assert_eq!(windows.len(), 2);
        assert!(windows.iter().all(|w| w["create"] == false && w["visible"] == false && w["focus"] == false));
        assert_eq!(windows[0]["label"], "main");
        assert_eq!(windows[1]["label"], super::widget::LABEL);
        assert_eq!(windows[1]["url"], "widget.html");
        assert_eq!(windows[1]["visible"], false);
        assert!(include_str!("../../widget.html").contains("src/widget.ts"));
    }

    #[test]
    fn simultaneous_editors_cannot_overwrite_or_resurrect_a_note() {
        let mut store = super::Store::open(":memory:").unwrap();
        let id = store.save(None, "초안", false, false).unwrap();
        let before = store.notes().unwrap().remove(0);
        assert!(super::check_edit(&store, &id, Some(&before.change_id)).is_ok());
        store.save(Some(&id), "위젯에서 수정", true, true).unwrap();
        let current = store.notes().unwrap().remove(0);
        assert!(super::check_edit(&store, &id, Some(&before.change_id)).is_err());
        assert!(super::check_edit(&store, &id, None).is_err());
        assert!(current.pinned && current.checklist);
        assert_eq!(store.pending().unwrap().len(), 1);
        store.delete(&id).unwrap();
        assert!(super::check_edit(&store, &id, Some(&current.change_id)).is_err());
    }
    #[test]
    fn old_connections_keep_device_and_pin() {
        let config: super::ConnectionConfig = serde_json::from_str(
            r#"{"address":"192.168.1.2","fingerprint":"existing","device_id":"paired"}"#
        ).unwrap();
        assert_eq!(config.device_id, "paired");
        assert_eq!(config.fingerprint, "existing");
        assert!(config.media_enabled);
        assert!(!config.clipboard_sync);
        assert!(!config.display_enabled);
        assert!(config.right_display.is_none());
        assert!(!config.name.is_empty());
    }

    #[test]
    #[cfg(any(target_os = "windows", target_os = "macos"))]
    fn credential_backend_persists_between_entries() {
        assert!(matches!(
            keyring::default::default_credential_builder().persistence(),
            keyring::credential::CredentialPersistence::UntilDelete
        ));
    }
}
