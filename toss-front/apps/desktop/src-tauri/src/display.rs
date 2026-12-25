//! Resolve logical display buttons locally. The hub can never supply a screen ID.
use super::{AppState, ConnectionConfig};
use front_console_platform::display::{self as native, Display};
use front_console_sync::{DisplayStatus, MainDisplay};
use serde::{Deserialize, Serialize};
use tauri::{State, async_runtime::spawn_blocking};

#[derive(Deserialize, Debug, Clone, Copy, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub(super) enum Target {
    Builtin,
    Right,
}

impl Target {
    pub(super) fn from_action(action: &str) -> Option<Self> {
        match action {
            "display_builtin" => Some(Self::Builtin),
            "display_right" => Some(Self::Right),
            _ => None,
        }
    }
}

#[derive(Serialize)]
struct Screen {
    key: String,
    builtin: bool,
    main: bool,
    x: i32,
    y: i32,
    width: u32,
    height: u32,
}

#[derive(Serialize)]
pub(super) struct DisplayView {
    #[serde(flatten)]
    pub status: DisplayStatus,
    options: Vec<Screen>,
    preferred: Option<String>,
    right_key: Option<String>,
    pub error: Option<String>,
}

impl DisplayView {
    fn resolve(result: Result<Vec<Display>, String>, preferred: Option<String>, enabled: bool) -> Self {
        let (mut displays, error) = match result {
            Ok(displays) => (displays, None),
            Err(message) => (Vec::new(), Some(message)),
        };
        displays.sort_by_key(|d| (d.x, d.y));
        let builtin = displays.iter().find(|d| d.builtin);
        let mut external = displays.iter().rev().filter(|d| !d.builtin);
        let right = match &preferred {
            // Never silently fall through to the 20-inch monitor on disconnect.
            Some(key) => external.find(|d| &d.key == key),
            None => match (external.next(), external.next()) {
                (Some(last), Some(next)) if last.x > next.x => Some(last),
                _ => None,
            },
        };
        let main = if builtin.is_some_and(|d| d.main) {
            MainDisplay::Builtin
        } else if right.is_some_and(|d| d.main) {
            MainDisplay::Right
        } else {
            MainDisplay::Other
        };
        Self {
            status: DisplayStatus { enabled, main, builtin: builtin.is_some(), right: right.is_some() },
            right_key: right.map(|d| d.key.clone()),
            preferred,
            error,
            options: displays.into_iter().map(|d| Screen {
                key: d.key, builtin: d.builtin, main: d.main, x: d.x, y: d.y,
                width: d.width, height: d.height,
            }).collect(),
        }
    }

    fn key(&self, target: Target) -> Result<&str, String> {
        if let Some(error) = &self.error {
            return Err(error.clone());
        }
        match target {
            Target::Builtin => self.options.iter().find(|d| d.builtin).map(|d| d.key.as_str())
                .ok_or_else(|| "MacBook을 열고 내장 화면이 켜져 있는지 확인해 주세요.".into()),
            Target::Right => self.right_key.as_deref().ok_or_else(||
                "오른쪽 화면을 연결하거나 Mac에서 ‘오른쪽 버튼 대상’을 선택해 주세요.".into()),
        }
    }
}

pub(super) async fn view(config: &ConnectionConfig) -> Option<DisplayView> {
    if !cfg!(target_os = "macos") { return None; }
    let screens = spawn_blocking(native::active).await
        .unwrap_or_else(|_| Err("화면 정보를 읽지 못했어요.".into()));
    Some(DisplayView::resolve(screens, config.right_display.clone(), config.display_enabled))
}

pub(super) async fn report(config: &ConnectionConfig) -> Option<DisplayStatus> {
    if !cfg!(target_os = "macos") { return None; }
    if !config.display_enabled { return Some(DisplayStatus::default()); }
    view(config).await.map(|v| v.status)
}

fn require_mac() -> Result<(), String> {
    if cfg!(target_os = "macos") { Ok(()) } else { Err("Mac에서만 사용할 수 있어요.".into()) }
}

#[tauri::command]
pub(super) fn set_display_enabled(state: State<'_, AppState>, enabled: bool) -> Result<(), String> {
    require_mac()?;
    let _guard = state.begin_operation()?;
    let mut config = state.connection()?;
    if enabled && (config.address.is_empty() || config.device_id.is_empty()) {
        return Err("먼저 프론트2와 페어링해 주세요.".into());
    }
    config.display_enabled = enabled;
    state.update(config)
}

#[tauri::command]
pub(super) async fn set_display_target(state: State<'_, AppState>, key: Option<String>) -> Result<(), String> {
    require_mac()?;
    if let Some(key) = &key {
        let screens = spawn_blocking(native::active).await.map_err(|e| e.to_string())??;
        if !screens.iter().any(|d| !d.builtin && &d.key == key) {
            return Err("연결된 외장 화면을 선택해 주세요.".into());
        }
    }
    let _guard = state.begin_operation()?;
    let mut config = state.connection()?;
    config.right_display = key;
    state.update(config)
}

fn check_remote(config: &ConnectionConfig, generation: u64) -> Result<(), String> {
    if config.generation != generation || !config.display_enabled ||
        config.address.is_empty() || config.device_id.is_empty() {
        return Err("Mac에서 프론트2의 주 화면 전환을 허용해 주세요.".into());
    }
    Ok(())
}

pub(super) async fn switch(state: &AppState, target: Target, remote_generation: Option<u64>) -> Result<(), String> {
    require_mac()?;
    let config = state.config.clone();
    spawn_blocking(move || {
        // Serialize with unpair, permission revocation and preference changes.
        // Clipboard transfers use a separate lock and need not finish first.
        let current = config.lock().map_err(|e| e.to_string())?;
        if let Some(generation) = remote_generation {
            check_remote(&current, generation)?;
        }
        let view = DisplayView::resolve(native::active(), current.right_display.clone(), current.display_enabled);
        native::set_main(view.key(target)?)
    }).await.map_err(|e| e.to_string())?
}

#[tauri::command]
pub(super) async fn switch_display(state: State<'_, AppState>, target: Target) -> Result<(), String> {
    let result = switch(&state, target, None).await;
    state.portal.lock().map_err(|e| e.to_string())?.display_error = None;
    state.wake.notify_one();
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn desk() -> Vec<Display> {
        // IDs and enumeration order have no relationship to physical position.
        [(3, "middle", -1600, 1600), (1, "right", 0, 2560), (2, "laptop", -3112, 1512)]
            .into_iter().map(|(id, key, x, width)| Display {
                id, key: key.into(), builtin: key == "laptop", main: key == "right",
                x, y: 0, width, height: 1000,
            }).collect()
    }

    #[test]
    fn automatic_target_survives_primary_change_and_unordered_screen_ids() {
        let mut screens = desk();
        let right = DisplayView::resolve(Ok(screens.clone()), None, true);
        assert_eq!(right.status.main, MainDisplay::Right);
        assert_eq!(right.key(Target::Builtin).unwrap(), "laptop");
        for d in &mut screens {
            d.x += 3112;
            d.main = d.builtin;
        }
        screens.reverse();
        let laptop = DisplayView::resolve(Ok(screens), None, true);
        assert_eq!(laptop.status.main, MainDisplay::Builtin);
        assert_eq!(laptop.key(Target::Right).unwrap(), "right");
    }

    #[test]
    fn no_silent_fallback_to_the_middle_display() {
        let mut screens = desk();
        screens.retain(|d| d.key != "right");
        for d in &mut screens {
            d.main = d.builtin;
            d.x += 3112;
        }
        for preferred in [None, Some("right".into())] {
            let view = DisplayView::resolve(Ok(screens.clone()), preferred, true);
            assert!(view.key(Target::Right).is_err());
            assert!(!view.status.right);
            assert!(view.status.builtin);
        }
        let pinned = DisplayView::resolve(Ok(screens), Some("middle".into()), false);
        assert_eq!(pinned.key(Target::Right).unwrap(), "middle");
        let absent = DisplayView::resolve(Ok(desk()), Some("offline".into()), true);
        assert_eq!(absent.status.main, MainDisplay::Other);
        assert!(!absent.status.right);
    }

    #[test]
    fn clamshell_stacked_displays_and_failed_reads_disable_unavailable_actions() {
        let mut screens = desk();
        screens.retain(|d| !d.builtin);
        screens[0].x = 0;
        screens[0].y = 1000;
        let view = DisplayView::resolve(Ok(screens), None, true);
        assert!(!view.status.builtin && !view.status.right);
        assert_eq!(view.status.main, MainDisplay::Other);
        let failed = DisplayView::resolve(Err("mirrored".into()), None, true);
        assert_eq!(failed.key(Target::Builtin).unwrap_err(), "mirrored");
        assert_eq!(failed.key(Target::Right).unwrap_err(), "mirrored");
    }

    #[test]
    fn allowlist_and_remote_permission_are_independent_of_media() {
        assert_eq!(Target::from_action("display_builtin"), Some(Target::Builtin));
        assert_eq!(Target::from_action("display_right"), Some(Target::Right));
        for input in ["right", "display_toggle", "display_right 3", "display_", "mute"] {
            assert_eq!(Target::from_action(input), None);
        }
        let mut c = ConnectionConfig { address: "host".into(), device_id: "mac".into(),
            generation: 5, ..Default::default() };
        assert!(check_remote(&c, 5).is_err());
        c.display_enabled = true;
        c.media_enabled = false;
        assert!(check_remote(&c, 5).is_ok());
        assert!(check_remote(&c, 4).is_err());
        c.address.clear();
        assert!(check_remote(&c, 5).is_err());
    }
}
