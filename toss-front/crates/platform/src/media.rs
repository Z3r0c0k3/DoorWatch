use enigo::{Direction, Enigo, Key, Keyboard, Settings};

fn media_key(action: &str) -> Result<Key, String> {
    match action {
        "play_pause" => Ok(Key::MediaPlayPause),
        "previous" => Ok(Key::MediaPrevTrack),
        "next" => Ok(Key::MediaNextTrack),
        "volume_up" => Ok(Key::VolumeUp),
        "volume_down" => Ok(Key::VolumeDown),
        "mute" => Ok(Key::VolumeMute),
        _ => Err("지원하지 않는 미디어 명령이에요.".into()),
    }
}

/// Dispatch one of six hardware media keys. Never interpret input as keyboard text.
pub fn media_action(action: &str) -> Result<(), String> {
    let key = media_key(action)?;
    super::native_scope(|| {
        let mut keyboard = Enigo::new(&Settings {
            open_prompt_to_get_permissions: false,
            ..Settings::default()
        }).map_err(|error| match error {
            #[cfg(target_os = "macos")]
            enigo::NewConError::NoPermission => "Mac의 시스템 설정 > 개인정보 보호 및 보안 > 손쉬운 사용에서 Front PORTAL을 허용해 주세요.",
            _ => "미디어 제어를 시작할 수 없어요.",
        })?;
        keyboard
            .key(key, Direction::Click)
            .map_err(|_| "미디어 키를 전달할 수 없어요.".into())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_six_media_keys_are_selectable() {
        for (action, expected) in [
            ("play_pause", Key::MediaPlayPause),
            ("previous", Key::MediaPrevTrack),
            ("next", Key::MediaNextTrack),
            ("volume_up", Key::VolumeUp),
            ("volume_down", Key::VolumeDown),
            ("mute", Key::VolumeMute),
        ] {
            assert_eq!(media_key(action), Ok(expected));
        }
        for action in ["", "next\n", "return", "play_pause; command"] {
            assert!(media_key(action).is_err());
        }
    }
}
