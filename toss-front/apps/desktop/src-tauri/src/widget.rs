use crate::{AppState, Note, show_main, widget_layout::WidgetLayout};
use serde::Serialize;
use std::sync::{Mutex, MutexGuard};
use std::sync::atomic::{AtomicU8, Ordering};
use tauri::{AppHandle, Emitter, Manager, State, WebviewWindow, Window, WindowEvent};

pub(crate) const LABEL: &str = "notes-widget";

pub(crate) fn permitted(label: &str, command: &str) -> bool {
    (label == "main" && command != "widget_editing") || (label == LABEL && matches!(command,
        "widget_notes" | "widget_on_top" | "hide_widget" | "open_notes"
        | "save_note" | "sync_now" | "widget_editing" | "window_ready"))
}

// The two pages can finish in either order, even inside the native build
// loop on Windows. Only the main window can be recovered independently.
const NATIVE: u8 = 1;
const MAIN: u8 = 2;
const WIDGET: u8 = 4;
const READY: u8 = NATIVE | MAIN | WIDGET;
const FAILED: u8 = 8;
const TIMED_OUT: u8 = 16;

#[derive(Clone, Copy, Debug, PartialEq)]
enum Availability { Waiting, MainOnly, Both }

fn availability(flags: u8) -> Availability {
    if flags & READY == READY {
        Availability::Both
    } else if flags & NATIVE != 0 && (flags & TIMED_OUT != 0 || flags & (MAIN | FAILED) == (MAIN | FAILED)) {
        Availability::MainOnly
    } else {
        Availability::Waiting
    }
}

#[derive(Default)]
pub(crate) struct Startup(AtomicU8);

impl Startup {
    fn mark(&self, part: u8) -> Option<Availability> {
        let previous = self.0.fetch_or(part, Ordering::AcqRel);
        let next = availability(previous | part);
        (availability(previous) != next).then_some(next)
    }

    fn complete(&self) -> bool {
        self.availability() == Availability::Both
    }

    fn availability(&self) -> Availability {
        availability(self.0.load(Ordering::Acquire))
    }
}

pub(crate) fn main_available(app: &AppHandle) -> bool {
    app.try_state::<AppState>().is_some_and(|s| s.startup.availability() != Availability::Waiting)
}

pub(crate) fn ready(app: &AppHandle) -> bool {
    app.try_state::<AppState>().is_some_and(|s| s.startup.complete())
}

fn mark_ready(app: &AppHandle, part: u8) {
    let Some(next) = app.state::<AppState>().startup.mark(part) else { return };
    let both = next == Availability::Both;
    let _ = app.emit_to("main", "widget-available", both);
    if app.get_webview_window("main").is_some_and(|w| !w.is_visible().unwrap_or(false)) {
        show_main(app);
    }
    if both && app.state::<WidgetLayout>().visible() && show(app, false).is_err() {
        let _ = app.emit_to("main", "widget-restore-failed", ());
    }
}

pub(crate) fn widget_failed(app: &AppHandle) {
    mark_ready(app, FAILED);
}

pub(crate) fn native_ready(app: &AppHandle) {
    mark_ready(app, NATIVE);
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(5)).await;
        let app = handle.clone();
        let _ = handle.run_on_main_thread(move || mark_ready(&app, TIMED_OUT));
    });
}

#[tauri::command]
pub(crate) fn window_ready(window: WebviewWindow, ok: bool) {
    let part = match (window.label(), ok) {
        ("main", true) => MAIN,
        (LABEL, true) => WIDGET,
        ("main" | LABEL, false) => FAILED,
        _ => return,
    };
    mark_ready(window.app_handle(), part);
}

fn require_ready(app: &AppHandle) -> Result<(), String> {
    if ready(app) { Ok(()) } else { Err("창을 준비하고 있어요.".into()) }
}

// No mutex is held across an IPC call or a download. Each transition has a
// single decision point, including the gap before the OS actually exits.
#[derive(Default, PartialEq)]
enum Mode {
    #[default]
    Idle,
    Editing,
    Installing,
    Exiting,
}

#[derive(Default)]
struct EditorState {
    mode: Mode,
    revision: u64,
}

#[derive(Default)]
pub(crate) struct Editor(Mutex<EditorState>);

pub(crate) struct Installation<'a>(&'a Editor);

impl Installation<'_> {
    pub(crate) fn finish(self) {
        self.0.lock().mode = Mode::Exiting;
    }
}

impl Drop for Installation<'_> {
    fn drop(&mut self) {
        let mut state = self.0.lock();
        if state.mode == Mode::Installing {
            state.mode = Mode::Idle;
        }
    }
}

impl Editor {
    fn lock(&self) -> MutexGuard<'_, EditorState> {
        self.0.lock().unwrap_or_else(|err| err.into_inner())
    }

    // A retry sets a desired state. A timed-out message delivered late
    // must never release a newer edit or resurrect a cancelled one.
    fn set(&self, editing: bool, revision: u64) -> Result<bool, String> {
        let mut state = self.lock();
        if revision <= state.revision {
            return Err("이미 처리된 편집 요청입니다.".into());
        }
        state.revision = revision;
        if matches!(state.mode, Mode::Idle | Mode::Editing) {
            state.mode = if editing { Mode::Editing } else { Mode::Idle };
        }
        Ok(state.mode == Mode::Editing)
    }

    pub(crate) fn begin_install(&self) -> Result<Installation<'_>, String> {
        let mut state = self.lock();
        if state.mode != Mode::Idle {
            return Err("메모 위젯에서 편집 중인 내용을 저장하거나 취소한 뒤 다시 시도하세요.".into());
        }
        state.mode = Mode::Installing;
        Ok(Installation(self))
    }

    fn begin_exit(&self) -> bool {
        let mut state = self.lock();
        if state.mode == Mode::Editing {
            return false;
        }
        state.mode = Mode::Exiting;
        true
    }

    fn on_exit(&self, prevent: impl FnOnce(), reveal: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
        if self.begin_exit() { return Ok(()); }
        // Preserving an in-memory draft cannot depend on window or disk I/O.
        prevent();
        reveal()
    }
}

pub(crate) fn request_exit(app: &AppHandle, api: tauri::ExitRequestApi) {
    let Some(state) = app.try_state::<AppState>() else { return };
    let result = state.widget_editor.on_exit(|| api.prevent_exit(), || {
        show(app, true)?;
        let _ = app.emit_to(LABEL, "widget-before-exit", ());
        Ok(())
    });
    if result.is_err() {
        show_main(app);
        let _ = app.emit_to("main", "widget-show-failed", ());
    }
}

#[tauri::command]
pub(crate) fn widget_editing(state: State<'_, AppState>, editing: bool, revision: u64) -> Result<bool, String> {
    state.widget_editor.set(editing, revision)
}

fn window(app: &AppHandle) -> Result<WebviewWindow, String> {
    app.get_webview_window(LABEL).ok_or_else(|| "메모 위젯 창을 찾지 못했어요.".into())
}

fn changed(app: &AppHandle) {
    let _ = app.emit("widget-changed", app.state::<WidgetLayout>().visible());
}

pub(crate) fn show(app: &AppHandle, focus: bool) -> Result<(), String> {
    require_ready(app)?;
    let layout = app.state::<WidgetLayout>();
    let widget = window(app)?;
    if !widget.is_visible().map_err(|e| e.to_string())? {
        layout.restore(&widget).map_err(|e| e.to_string())?;
        widget.set_always_on_top(layout.on_top()).map_err(|e| e.to_string())?;
        widget.show().map_err(|e| e.to_string())?;
    }
    if focus {
        let _ = widget.unminimize();
        let _ = widget.set_focus();
    }
    if !layout.visible() {
        if let Err(error) = layout.set_visible(true) {
            let _ = widget.hide();
            return Err(error);
        }
    }
    changed(app);
    Ok(())
}

#[tauri::command]
pub(crate) fn show_widget(app: AppHandle) -> Result<(), String> {
    show(&app, true)
}

#[tauri::command]
pub(crate) fn hide_widget(app: AppHandle) -> Result<(), String> {
    require_ready(&app)?;
    let widget = window(&app)?;
    widget.hide().map_err(|e| e.to_string())?;
    if let Err(error) = app.state::<WidgetLayout>().set_visible(false) {
        let _ = widget.show();
        return Err(error);
    }
    changed(&app);
    Ok(())
}

#[tauri::command]
pub(crate) fn widget_on_top(app: AppHandle, enabled: bool) -> Result<(), String> {
    let widget = window(&app)?;
    widget.set_always_on_top(enabled).map_err(|e| e.to_string())?;
    let layout = app.state::<WidgetLayout>();
    if let Err(error) = layout.set_on_top(enabled) {
        let _ = widget.set_always_on_top(layout.on_top());
        return Err(error);
    }
    changed(&app);
    Ok(())
}

#[tauri::command]
pub(crate) fn open_notes(app: AppHandle) -> Result<(), String> {
    require_ready(&app)?;
    show_main(&app);
    app.emit_to("main", "open-notes", ()).map_err(|e| e.to_string())
}

#[derive(Serialize)]
pub(crate) struct WidgetNotes {
    edit_revision: u64,
    visible: bool,
    on_top: bool,
    connected: bool,
    pending: usize,
    notes: Vec<Note>,
}

#[tauri::command]
pub(crate) fn widget_notes(
    state: State<'_, AppState>, layout: State<'_, WidgetLayout>,
) -> Result<WidgetNotes, String> {
    let connected = !state.config.lock().map_err(|e| e.to_string())?.address.is_empty();
    let store = state.store.lock().map_err(|e| e.to_string())?;
    Ok(WidgetNotes {
        edit_revision: state.widget_editor.lock().revision,
        visible: layout.visible(), on_top: layout.on_top(), connected,
        pending: store.pending().map_err(|e| e.to_string())?.len(),
        notes: store.notes().map_err(|e| e.to_string())?,
    })
}

pub(crate) fn handle(window: &Window, event: &WindowEvent) {
    let Some(layout) = window.try_state::<WidgetLayout>() else { return };
    if window.label() == LABEL {
        if let WindowEvent::CloseRequested { api, .. } = event {
            api.prevent_close();
            let _ = hide_widget(window.app_handle().clone());
        } else if layout.visible() {
            layout.track(window, event);
        }
        return;
    }
    if window.label() == "main" {
        if let WindowEvent::CloseRequested { api, .. } = event {
            let background = window.try_state::<AppState>()
                .and_then(|state| state.connection().ok())
                .is_some_and(|config| config.clipboard_sync ||
                    (cfg!(target_os = "macos") && config.display_enabled));
            api.prevent_close();
            if background || (ready(window.app_handle()) && layout.visible()) {
                let _ = window.hide();
            } else {
                // An idle hidden widget must not keep an otherwise closed app alive.
                window.app_handle().exit(0);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn windows_are_revealed_once_after_both_pages_and_native_setup() {
        for [first, second, last] in [
            [NATIVE, MAIN, WIDGET], [NATIVE, WIDGET, MAIN],
            [MAIN, WIDGET, NATIVE], [MAIN, NATIVE, WIDGET],
            [WIDGET, MAIN, NATIVE], [WIDGET, NATIVE, MAIN],
        ] {
            let startup = Startup::default();
            assert_eq!(startup.mark(first), None);
            assert_eq!(startup.mark(second), None);
            assert_eq!(startup.mark(first), None);
            assert!(!startup.complete());
            assert_eq!(startup.mark(last), Some(Availability::Both));
            assert!(startup.complete());
            assert_eq!(startup.mark(last), None);
            assert_eq!(startup.mark(TIMED_OUT), None);
        }
    }

    #[test]
    fn missing_or_failed_page_only_reveals_main_and_late_ack_can_recover() {
        for partial in [0, MAIN, WIDGET] {
            let startup = Startup::default();
            assert_eq!(startup.mark(NATIVE | partial), None);
            assert_eq!(startup.mark(TIMED_OUT), Some(Availability::MainOnly));
            assert!(!startup.complete());
            assert_eq!(startup.mark(READY), Some(Availability::Both));
        }
        let startup = Startup::default();
        assert_eq!(startup.mark(FAILED), None);
        assert_eq!(startup.mark(NATIVE), None);
        assert_eq!(startup.mark(MAIN), Some(Availability::MainOnly));
        assert_eq!(startup.mark(TIMED_OUT), None);
        assert_eq!(startup.mark(WIDGET), Some(Availability::Both));
    }

    #[test]
    fn widget_has_only_note_and_window_commands() {
        for command in ["widget_notes", "save_note", "open_notes", "sync_now", "hide_widget", "widget_on_top", "widget_editing"] {
            assert!(permitted(LABEL, command));
        }
        for command in ["pair_device", "delete_note", "send_clipboard", "switch_display", "install_update", "set_update_token"] {
            assert!(!permitted(LABEL, command));
            assert!(permitted("main", command));
        }
        assert!(!permitted("unknown", "save_note"));
        assert!(!permitted("main", "widget_editing"));
    }

    #[test]
    fn retries_converge_and_late_requests_cannot_change_a_newer_edit() {
        let editor = Editor::default();
        assert!(editor.set(true, 1).unwrap());
        assert!(editor.set(true, 2).unwrap());
        assert!(editor.begin_install().is_err());
        assert!(!editor.set(false, 4).unwrap());
        assert!(!editor.set(false, 5).unwrap());
        assert!(editor.set(true, 3).is_err());
        drop(editor.begin_install().unwrap());
        assert!(editor.set(true, 7).unwrap());
        assert!(editor.set(false, 6).is_err());
        assert!(!editor.begin_exit());
        assert!(editor.begin_install().is_err());
    }

    #[test]
    fn widget_editing_and_update_installation_are_mutually_exclusive() {
        let editor = Editor::default();
        assert!(editor.set(true, 1).unwrap());
        assert!(!editor.begin_exit());
        assert!(editor.begin_install().is_err());
        assert!(!editor.set(false, 2).unwrap());
        let installing = editor.begin_install().unwrap();
        assert!(!editor.set(true, 3).unwrap());
        drop(installing);
        assert!(editor.set(true, 4).unwrap());
        assert!(!editor.set(false, 5).unwrap());
        editor.begin_install().unwrap().finish();
        assert!(!editor.set(true, 6).unwrap());
        assert!(editor.begin_exit());
    }

    #[test]
    fn failed_reveal_still_prevents_exit_and_protects_draft() {
        let editor = Editor::default();
        let prevented = std::cell::Cell::new(false);
        assert!(editor.set(true, 1).unwrap());
        let result = editor.on_exit(|| prevented.set(true), || {
            assert!(prevented.get());
            Err("window unavailable".into())
        });
        assert!(result.is_err() && prevented.get());
        assert!(editor.begin_install().is_err());
        assert!(!editor.begin_exit());
        assert!(!editor.set(false, 2).unwrap());
        drop(editor.begin_install().unwrap());
        editor.on_exit(|| panic!("unexpected veto"), || panic!("unexpected reveal")).unwrap();
        assert!(!editor.set(true, 3).unwrap());
    }

    #[test]
    fn simultaneous_install_and_edit_have_one_winner() {
        use std::{sync::Barrier, thread};
        for _ in 0..32 {
            let editor = Editor::default();
            let barrier = Barrier::new(2);
            thread::scope(|scope| {
                let edit = scope.spawn(|| {
                    barrier.wait();
                    editor.set(true, 1).unwrap()
                });
                barrier.wait();
                let installation = editor.begin_install();
                let editing = edit.join().unwrap();
                assert_ne!(editing, installation.is_ok());
                assert_ne!(editing, editor.begin_exit());
                drop(installation);
                if editing { assert!(!editor.set(false, 2).unwrap()); }
                assert!(editor.begin_exit());
                assert!(!editor.set(true, 3).unwrap());
            });
        }
    }
}
