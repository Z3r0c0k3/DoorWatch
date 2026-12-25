//! Per-computer preferences, independent of the paired hub and note database.
use serde::{Deserialize, Serialize};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::{Arc, Mutex, MutexGuard},
    time::{Duration, Instant},
};
use tauri::{LogicalPosition, LogicalSize, Monitor, PhysicalPosition, PhysicalRect, PhysicalSize};

const SAVE_DELAY: Duration = Duration::from_millis(300);
const SAVE_ERROR: &str = "메모 위젯 설정을 저장하지 못했어요.";

#[derive(Clone, Default, Deserialize, Serialize)]
#[serde(default)]
struct Preferences {
    visible: bool,
    on_top: bool,
    bounds: Option<Bounds>,
}

// Keep coordinates relative to the work area in logical units so changing
// the primary display, taskbar placement or DPI won't strand the title bar.
#[derive(Clone, PartialEq, Deserialize, Serialize)]
struct Bounds {
    monitor: Option<String>,
    origin: PhysicalPosition<i32>,
    offset: LogicalPosition<f64>,
    size: LogicalSize<f64>,
}

struct Screen {
    name: Option<String>,
    work: PhysicalRect<i32, u32>,
    scale: f64,
}

impl From<&Monitor> for Screen {
    fn from(monitor: &Monitor) -> Self {
        Self {
            name: monitor.name().cloned(),
            work: *monitor.work_area(),
            scale: monitor.scale_factor(),
        }
    }
}

impl Screen {
    fn capture(&self, position: PhysicalPosition<i32>, size: PhysicalSize<u32>) -> Bounds {
        let origin = self.work.position;
        Bounds {
            monitor: self.name.clone(),
            origin,
            offset: LogicalPosition::new(
                (f64::from(position.x) - f64::from(origin.x)) / self.scale,
                (f64::from(position.y) - f64::from(origin.y)) / self.scale,
            ),
            size: size.to_logical(self.scale),
        }
    }

    fn matches(&self, bounds: &Bounds) -> bool {
        self.name == bounds.monitor && (self.name.is_some() || self.work.position == bounds.origin)
    }

    fn fit(&self, bounds: Option<&Bounds>) -> PhysicalRect<i32, u32> {
        let scale = self.scale;
        let requested = bounds.map_or(LogicalSize::new(354., 394.), |b| b.size);
        let min = LogicalSize::new(290., 245.).to_physical::<u32>(scale);
        let mut size = requested.to_physical::<u32>(scale);
        size.width = size.width.max(min.width).min(self.work.size.width);
        size.height = size.height.max(min.height).min(self.work.size.height);
        let max_x = (self.work.size.width - size.width).min(i32::MAX as u32) as i32;
        let max_y = (self.work.size.height - size.height).min(i32::MAX as u32) as i32;
        let margin = (18. * scale).round() as i32;
        let offset = bounds
            .filter(|b| self.matches(b))
            .map(|b| b.offset.to_physical::<i32>(scale))
            .unwrap_or_else(|| PhysicalPosition::new(max_x.saturating_sub(margin), margin));
        let mut position = self.work.position;
        position.x = position.x.saturating_add(offset.x.clamp(0, max_x));
        position.y = position.y.saturating_add(offset.y.clamp(0, max_y));
        PhysicalRect { position, size }
    }
}

struct State {
    dir: PathBuf,
    prefs: Preferences,
    due: Option<Instant>,
}

impl State {
    fn commit(&mut self, next: Preferences) -> Result<(), String> {
        // Write alongside the final file for atomic replacement on both OSes.
        let file = tempfile::NamedTempFile::new_in(&self.dir).map_err(|_| SAVE_ERROR)?;
        serde_json::to_writer(file.as_file(), &next).map_err(|_| SAVE_ERROR)?;
        file.as_file().sync_all().map_err(|_| SAVE_ERROR)?;
        file.persist(self.dir.join("widget.json")).map_err(|_| SAVE_ERROR)?;
        self.prefs = next;
        self.due = None;
        Ok(())
    }

    fn flush(&mut self) {
        if self.due.take().is_some() {
            if let Err(error) = self.commit(self.prefs.clone()) {
                eprintln!("{error}");
            }
        }
    }
}

pub(crate) struct WidgetLayout(Arc<Mutex<State>>);

impl WidgetLayout {
    pub(crate) fn load(dir: &Path) -> Self {
        let prefs = fs::read(dir.join("widget.json")).ok()
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
            .unwrap_or_default();
        Self(Arc::new(Mutex::new(State { dir: dir.to_owned(), prefs, due: None })))
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.0.lock().unwrap_or_else(|err| err.into_inner())
    }

    pub(crate) fn visible(&self) -> bool {
        self.lock().prefs.visible
    }

    pub(crate) fn on_top(&self) -> bool {
        self.lock().prefs.on_top
    }

    pub(crate) fn set_visible(&self, visible: bool) -> Result<(), String> {
        let mut state = self.lock();
        let next = Preferences { visible, ..state.prefs.clone() };
        state.commit(next)
    }

    pub(crate) fn set_on_top(&self, on_top: bool) -> Result<(), String> {
        let mut state = self.lock();
        let next = Preferences { on_top, ..state.prefs.clone() };
        state.commit(next)
    }

    pub(crate) fn flush(&self) {
        self.lock().flush();
    }

    pub(crate) fn restore(&self, window: &tauri::WebviewWindow) -> tauri::Result<()> {
        let saved = self.lock().prefs.bounds.clone();
        let screens: Vec<_> = window.available_monitors()?.iter().map(Screen::from).collect();
        let target = saved.as_ref().and_then(|bounds| {
            // Identical monitors can report the same model name on macOS.
            screens.iter().filter(|s| s.matches(bounds))
                .min_by_key(|s| s.work.position != bounds.origin)
        });
        let primary = window.primary_monitor()?.as_ref().map(Screen::from);
        let Some(screen) = target.or(primary.as_ref()).or_else(|| screens.first()) else {
            return window.center();
        };
        let rect = screen.fit(saved.as_ref());
        #[cfg(target_os = "macos")]
        {
            // AppKit would convert physical coordinates with the *current*
            // screen's scale, which can differ from the destination's.
            window.set_size(rect.size.to_logical::<f64>(screen.scale))?;
            window.set_position(rect.position.to_logical::<f64>(screen.scale))
        }
        #[cfg(not(target_os = "macos"))]
        {
            window.set_position(rect.position)?;
            window.set_size(rect.size)
        }
    }

    pub(crate) fn track(&self, window: &tauri::Window, event: &tauri::WindowEvent) {
        if !matches!(event, tauri::WindowEvent::Moved(_) | tauri::WindowEvent::Resized(_))
            || !self.visible() || !window.is_visible().unwrap_or(false)
            || window.is_minimized().unwrap_or(true)
        {
            return;
        }
        let (Ok(Some(monitor)), Ok(position), Ok(size)) =
            (window.current_monitor(), window.outer_position(), window.inner_size())
        else { return };
        if size.width > 0 && size.height > 0 {
            self.record(Screen::from(&monitor).capture(position, size));
        }
    }

    fn record(&self, bounds: Bounds) {
        let mut state = self.lock();
        if !state.prefs.visible || state.prefs.bounds.as_ref() == Some(&bounds) {
            return;
        }
        state.prefs.bounds = Some(bounds);
        if state.due.replace(Instant::now() + SAVE_DELAY).is_some() {
            return;
        }
        // One timer per drag, regardless of how many move/resize events arrive.
        let inner = Arc::clone(&self.0);
        tauri::async_runtime::spawn(async move {
            let mut delay = SAVE_DELAY;
            loop {
                tokio::time::sleep(delay).await;
                let mut state = inner.lock().unwrap_or_else(|err| err.into_inner());
                let Some(due) = state.due else { break };
                delay = due.saturating_duration_since(Instant::now());
                if delay.is_zero() {
                    state.flush();
                    break;
                }
            }
        });
    }
}

impl Drop for WidgetLayout {
    fn drop(&mut self) {
        self.flush();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn screen(name: &str, x: i32, y: i32, scale: f64) -> Screen {
        Screen {
            name: Some(name.into()),
            work: PhysicalRect {
                position: (x, y).into(),
                size: (1920, 1040).into(),
            },
            scale,
        }
    }

    #[test]
    fn logical_bounds_survive_monitor_reorder_and_dpi_change() {
        let before = screen("left", -1920, -200, 1.25);
        let saved = before.capture((-1795, -150).into(), (500, 375).into());
        let after = screen("left", 32, 48, 2.);
        let restored = after.fit(Some(&saved));
        assert_eq!(restored.position, PhysicalPosition::new(232, 128));
        assert_eq!(restored.size, PhysicalSize::new(800, 600));
    }

    #[test]
    fn default_and_disconnected_positions_use_top_right_of_work_area() {
        let primary = screen("main", -1920, 36, 1.);
        let default = primary.fit(None);
        assert_eq!(default.position, PhysicalPosition::new(-372, 54));
        assert_eq!(default.size, PhysicalSize::new(354, 394));
        let gone = screen("unplugged", 0, 0, 1.);
        let saved = gone.capture((10, 600).into(), (460, 370).into());
        let fallback = primary.fit(Some(&saved));
        assert_eq!(fallback.position, PhysicalPosition::new(-478, 54));
        assert_eq!(fallback.size, PhysicalSize::new(460, 370));
    }

    #[test]
    fn extreme_geometry_is_clamped_without_cropping_the_widget() {
        let screen = screen("main", 16, -200, 1.);
        let saved = screen.capture((i32::MAX, i32::MIN).into(), (1, 10_000).into());
        let restored = screen.fit(Some(&saved));
        assert_eq!(restored.position, PhysicalPosition::new(1646, -200));
        assert_eq!(restored.size, PhysicalSize::new(290, 1040));
    }

    #[test]
    fn hidden_events_are_ignored_and_hiding_commits_the_last_resize() {
        let dir = tempfile::tempdir().unwrap();
        let widget = WidgetLayout::load(dir.path());
        let screen = screen("test", 0, 0, 1.);
        let initial = screen.capture((0, 0).into(), (360, 400).into());
        let latest = screen.capture((85, 120).into(), (400, 600).into());
        widget.record(initial.clone());
        assert!(!dir.path().join("widget.json").exists());
        widget.set_visible(true).unwrap();
        widget.set_on_top(true).unwrap();
        widget.record(initial.clone());
        widget.record(latest.clone());
        widget.set_visible(false).unwrap();
        widget.record(initial);
        let saved = WidgetLayout::load(dir.path());
        assert!(!saved.visible());
        assert!(saved.on_top());
        assert!(saved.lock().prefs.bounds.as_ref() == Some(&latest));
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 1);
    }

    #[test]
    fn corrupt_settings_default_to_hidden_and_exit_flushes_without_hiding() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("widget.json"), b"{broken").unwrap();
        let widget = WidgetLayout::load(dir.path());
        assert!(!widget.visible() && !widget.on_top());
        widget.set_visible(true).unwrap();
        let bounds = screen("test", 0, 0, 1.).capture((12, 56).into(), (315, 389).into());
        widget.record(bounds.clone());
        drop(widget);
        let saved = WidgetLayout::load(dir.path());
        assert!(saved.visible());
        assert!(saved.lock().prefs.bounds.as_ref() == Some(&bounds));
    }

    #[test]
    fn failed_atomic_replace_leaves_settings_and_destination_intact() {
        let dir = tempfile::tempdir().unwrap();
        let widget = WidgetLayout::load(dir.path());
        let target = dir.path().join("widget.json");
        fs::create_dir(&target).unwrap();
        assert!(widget.set_visible(true).is_err());
        assert!(!widget.visible());
        assert!(target.is_dir());
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 1);
    }
}
