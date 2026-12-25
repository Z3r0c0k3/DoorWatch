//! The updater has checked the release signature, exact asset name, size and SHA-256.
//! No command or path from release metadata is used as an installer argument.
use std::path::Path;

pub(super) fn install(app: &tauri::AppHandle, path: &Path) -> Result<(), String> {
    start(path)?;
    app.exit(0);
    Ok(())
}

#[cfg(windows)]
fn start(path: &Path) -> Result<(), String> {
    if !path.is_absolute() || path.extension().and_then(|ext| ext.to_str()) != Some("exe") {
        return Err("Windows 설치 파일을 찾지 못했어요.".into());
    }
    // Tauri NSIS: passive progress, preserve the installation, restart on success.
    std::process::Command::new(path)
        .args(["/P", "/UPDATE", "/R"])
        .spawn()
        .map_err(|_| "설치 프로그램을 시작하지 못했어요. Windows 권한을 확인해 주세요.".to_string())?;
    Ok(())
}

#[cfg(target_os = "macos")]
fn start(path: &Path) -> Result<(), String> {
    mac::start(path)
}

#[cfg(not(any(windows, target_os = "macos")))]
fn start(_: &Path) -> Result<(), String> {
    Err("이 운영체제는 지원하지 않아요.".into())
}

#[cfg(target_os = "macos")]
mod mac {
    use std::path::Path;
    use std::process::{Command, Stdio};

    const LOCATION: &str = "앱을 쓰기 가능한 응용 프로그램 폴더로 옮긴 뒤 다시 열어 주세요.";
    const INVALID: &str = "새 Mac 앱의 번들 또는 코드 서명을 확인할 수 없어요. 기존 앱을 유지했어요.";

    fn verify(bundle: &Path) -> Result<(), String> {
        let plist = bundle.join("Contents/Info.plist");
        let binary = bundle.join("Contents/MacOS/front-console-desktop");
        if !binary.is_file() || binary.is_symlink() || bundle.is_symlink() {
            return Err(INVALID.into());
        }
        for (key, expected) in [
            ("CFBundleIdentifier", "dev.frontconsole.companion"),
            ("CFBundleExecutable", "front-console-desktop"),
        ] {
            let out = Command::new("/usr/bin/plutil")
                .args(["-extract", key, "raw"])
                .arg(&plist)
                .output()
                .map_err(|_| INVALID)?;
            if !out.status.success() || String::from_utf8_lossy(&out.stdout).trim() != expected {
                return Err(INVALID.into());
            }
        }
        let status = Command::new("/usr/bin/codesign")
            .args(["--verify", "--strict", "--deep"])
            .arg(bundle)
            .output()
            .map_err(|_| INVALID)?;
        if !status.status.success() {
            return Err(INVALID.into());
        }
        Ok(())
    }

    pub(super) fn start(zip: &Path) -> Result<(), String> {
        let exe = std::env::current_exe().map_err(|_| LOCATION)?;
        let app = exe.ancestors().nth(3).filter(|p| {
            p.extension().is_some_and(|ext| ext == "app")
                && !p.is_symlink()
                && !p.components().any(|part| part.as_os_str() == "AppTranslocation")
                && exe == p.join("Contents/MacOS/front-console-desktop")
        }).ok_or(LOCATION)?;
        let parent = app.parent().ok_or(LOCATION)?;
        // The staging directory is private and on the same filesystem as the app.
        let stage = tempfile::Builder::new().prefix(".front-portal-")
            .tempdir_in(parent).map_err(|_| LOCATION)?;
        let output = Command::new("/usr/bin/ditto")
            .args(["-x", "-k"]).arg(zip).arg(stage.path())
            .output().map_err(|_| INVALID)?;
        if !output.status.success() {
            return Err(INVALID.into());
        }
        let next = stage.path().join("Front PORTAL.app");
        verify(&next)?;
        // The helper only receives local paths as positional arguments. Wait until
        // Tauri has released its single-instance lock before opening the new app.
        Command::new("/bin/sh")
            .args(["-c", include_str!("finish-update.sh"), "front-portal-update"])
            .arg(std::process::id().to_string())
            .arg(app)
            .arg(stage.path())
            .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null())
            .spawn().map_err(|_| "Mac 업데이트를 시작하지 못했어요.")?;
        let _ = stage.keep();
        Ok(())
    }
}
