//! Mac display selection. Coordinates are global Quartz points, including on Retina.

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct Display {
    /// Ephemeral CoreGraphics ID for this configuration.
    pub id: u32,
    /// ColorSync UUID. Persist this locally instead of the numeric ID.
    pub key: String,
    pub builtin: bool,
    pub main: bool,
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
}

#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "macos")]
pub use macos::{active, set_main};

#[cfg(not(target_os = "macos"))]
pub fn active() -> Result<Vec<Display>, String> {
    Err("주 디스플레이 전환은 Mac에서만 지원해요.".into())
}

#[cfg(not(target_os = "macos"))]
pub fn set_main(_: &str) -> Result<(), String> {
    Err("주 디스플레이 전환은 Mac에서만 지원해요.".into())
}

#[cfg(any(target_os = "macos", test))]
const UNSTABLE: &str = "디스플레이 배치를 확인할 수 없어요. 연결과 미러링 설정을 확인해 주세요.";

#[cfg(any(target_os = "macos", test))]
fn validate(displays: &[Display]) -> Result<(), String> {
    if displays.iter().filter(|d| d.main).count() != 1 {
        return Err(UNSTABLE.into());
    }
    for (i, d) in displays.iter().enumerate() {
        if d.id == 0
            || d.key.is_empty()
            || d.width == 0
            || d.height == 0
            || d.main != (d.x == 0 && d.y == 0)
            || displays[..i].iter().any(|other| {
                d.id == other.id || d.key == other.key || (d.x, d.y) == (other.x, other.y)
            })
        {
            return Err(UNSTABLE.into());
        }
    }
    Ok(())
}

/// Quartz designates the screen at (0, 0) as primary. Translate every origin by
/// the same vector, keeping the middle monitor and vertical offsets intact.
#[cfg(any(target_os = "macos", test))]
fn origins(displays: &[Display], key: &str) -> Result<Vec<(u32, i32, i32)>, String> {
    let target = displays
        .iter()
        .find(|d| d.key == key)
        .ok_or("선택한 디스플레이가 연결되어 있지 않아요.")?;
    if target.main {
        return Ok(Vec::new());
    }
    displays
        .iter()
        .map(|d| {
            Ok((
                d.id,
                d.x.checked_sub(target.x).ok_or(UNSTABLE)?,
                d.y.checked_sub(target.y).ok_or(UNSTABLE)?,
            ))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn desk() -> Vec<Display> {
        // Deliberately different from physical left-to-right order.
        [
            (18, "right", 0, 0, 2560),
            (7, "mac", -3432, 440, 1512),
            (12, "middle", -1920, 200, 1920),
        ]
        .into_iter()
        .map(|(id, key, x, y, width)| Display {
            id,
            key: key.into(),
            main: key == "right",
            builtin: key == "mac",
            x,
            y,
            width,
            height: 1080,
        })
        .collect()
    }

    #[test]
    fn switching_back_restores_the_exact_three_screen_layout() {
        let mut displays = desk();
        validate(&displays).unwrap();
        let shifted = origins(&displays, "mac").unwrap();
        assert_eq!(shifted, [(18, 3432, -440), (7, 0, 0), (12, 1512, -240)]);
        for (d, (_, x, y)) in displays.iter_mut().zip(shifted) {
            d.x = x;
            d.y = y;
            d.main = d.builtin;
        }
        validate(&displays).unwrap();
        assert_eq!(
            origins(&displays, "right").unwrap(),
            [(18, 0, 0), (7, -3432, 440), (12, -1920, 200)]
        );
    }

    #[test]
    fn current_target_is_a_noop_and_a_reused_id_does_not_replace_a_missing_monitor() {
        let mut displays = desk();
        assert!(origins(&displays, "right").unwrap().is_empty());
        displays[0].key = "replacement".into();
        assert!(origins(&displays, "right").is_err());
    }

    #[test]
    fn reject_ambiguous_and_changing_configurations() {
        assert!(validate(&[]).is_err());
        for mutate in [
            (|d: &mut Display| d.id = 18) as fn(&mut Display),
            |d| d.key = "right".into(),
            |d| (d.x, d.y) = (0, 0),
            |d| d.main = true,
            |d| d.width = 0,
        ] {
            let mut displays = desk();
            mutate(&mut displays[1]);
            assert!(validate(&displays).is_err());
        }
        let mut displays = desk();
        displays[1].x = i32::MIN;
        assert!(origins(&displays, "mac").is_err());
    }
}
