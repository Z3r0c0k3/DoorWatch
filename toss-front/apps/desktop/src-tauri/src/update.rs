//! GitHub is the transport. Only the pinned signing key and fixed platform asset
//! names can authorize an installer. The webview never receives a URL or a file path.
use super::{AppState, installer};
use ed25519_dalek::{Signature, VerifyingKey};
use github::Github;
use semver::Version;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{fs, io::Write, path::Path, time::Duration};
use tauri::{AppHandle, Manager, State, async_runtime::spawn_blocking};
use tokio::sync::{Mutex, MutexGuard};

mod github;
#[cfg(test)]
mod tests;

const KEY: &str = "87233f7810e32913f84c16a2befe7ee88a101eecb9129281891433a1f812c41c";
const WINDOWS: &str = "Front-PORTAL-Windows-x64-setup.exe";
const MAC: &str = "Front-PORTAL-macOS-arm64.zip";
const VERSION: &str = env!("CARGO_PKG_VERSION");
const MAX_PACKAGE: usize = 128 * 1024 * 1024;
const INVALID: &str = "업데이트 파일이나 서명이 올바르지 않아요. 설치를 중단했어요.";
const UNSUPPORTED: &str = "Windows x64 또는 Apple Silicon용 Mac 앱에서 업데이트할 수 있어요.";
const CHANGED: &str = "설치할 릴리스가 바뀌었어요. 새 버전을 다시 확인해 주세요.";
const STORAGE: &str = "업데이트를 저장할 수 없어요. 디스크 공간과 폴더 권한을 확인해 주세요.";

fn current_build() -> u32 {
    option_env!("GITHUB_RUN_NUMBER").and_then(|n| n.parse().ok()).unwrap_or(0)
}

fn platform() -> Result<&'static str, String> {
    match (std::env::consts::OS, std::env::consts::ARCH) {
        ("windows", "x86_64") => Ok(WINDOWS),
        ("macos", "aarch64") => Ok(MAC),
        _ => Err(UNSUPPORTED.into()),
    }
}

#[derive(Deserialize, PartialEq, Eq, Debug)]
struct Asset {
    name: String,
    id: u64,
    size: usize,
}

#[derive(Deserialize)]
struct Release {
    tag_name: String,
    draft: bool,
    prerelease: bool,
    assets: Vec<Asset>,
}

impl Release {
    fn asset(&self, name: &str, cap: usize) -> Result<&Asset, String> {
        let mut matches = self.assets.iter().filter(|a| a.name == name);
        let first = matches.next().ok_or(INVALID)?;
        if matches.next().is_some() || first.id == 0 || !(1..=cap).contains(&first.size) {
            return Err(INVALID.into());
        }
        Ok(first)
    }
}

#[derive(Deserialize)]
struct Manifest {
    schema: u32,
    build: u32,
    windows: Package,
    macos: Package,
}

#[derive(Deserialize)]
struct Package {
    version: String,
    asset: String,
    size: usize,
    sha256: String,
}

#[derive(PartialEq, Eq, Debug)]
struct Offer {
    build: u32,
    version: Version,
    asset: Asset,
    digest: [u8; 32],
}

impl Offer {
    fn verify(release: &Release, target: &str, data: &[u8], sig: &[u8], key: &VerifyingKey) -> Result<Self, String> {
        let signature = Signature::from_slice(sig).map_err(|_| INVALID)?;
        key.verify_strict(data, &signature).map_err(|_| INVALID)?;
        let manifest: Manifest = serde_json::from_slice(data).map_err(|_| INVALID)?;
        if release.draft || release.prerelease || manifest.schema != 1 || manifest.build == 0
            || release.tag_name != format!("build-{}", manifest.build) {
            return Err(INVALID.into());
        }
        let package = match target {
            WINDOWS => manifest.windows,
            MAC => manifest.macos,
            _ => return Err(UNSUPPORTED.into()),
        };
        let asset = release.asset(target, MAX_PACKAGE)?;
        let version = Version::parse(&package.version).map_err(|_| INVALID)?;
        if package.asset != target || package.size != asset.size || !version.pre.is_empty() {
            return Err(INVALID.into());
        }
        let mut digest = [0; 32];
        hex::decode_to_slice(package.sha256, &mut digest).map_err(|_| INVALID)?;
        Ok(Self {
            build: manifest.build, version, digest,
            asset: Asset { id: asset.id, name: target.into(), size: asset.size },
        })
    }

    fn newer(&self, build: u32, version: &Version) -> bool {
        // Local builds have no trusted Actions build sequence.
        if build == 0 { self.version > *version }
        else { self.build > build && self.version >= *version }
    }

    fn check_bytes(&self, bytes: &[u8]) -> Result<(), String> {
        if bytes.len() != self.asset.size || Sha256::digest(bytes)[..] != self.digest {
            return Err(INVALID.into());
        }
        Ok(())
    }
}

async fn find_release(github: &Github) -> Result<Offer, String> {
    let target = platform()?;
    let release = github.latest().await?;
    let data = github.download(release.asset("update.json", 64 * 1024)?).await?;
    let sig = github.download(release.asset("update.sig", 64)?).await?;
    let mut bytes = [0; 32];
    hex::decode_to_slice(KEY, &mut bytes).map_err(|_| INVALID)?;
    let key = VerifyingKey::from_bytes(&bytes).map_err(|_| INVALID)?;
    Offer::verify(&release, target, &data, &sig, &key)
}

#[derive(Default)]
pub(super) struct Updater(Mutex<Option<Offer>>);

impl Updater {
    fn begin(&self) -> Result<MutexGuard<'_, Option<Offer>>, String> {
        self.0.try_lock().map_err(|_| "이미 업데이트 작업을 진행하고 있어요.".into())
    }
}

#[derive(Serialize)]
pub(super) struct UpdateStatus {
    version: &'static str,
    build: u32,
    auth: &'static str,
    supported: bool,
}

#[derive(Serialize)]
pub(super) struct UpdateCheck {
    version: String,
    build: u32,
    available: bool,
    size: usize,
}

#[tauri::command]
pub(super) async fn update_status() -> Result<UpdateStatus, String> {
    let auth = match Github::load()? {
        Github::Token(..) => "token",
        Github::Cli(_) => "gh",
        Github::None => "none",
    };
    Ok(UpdateStatus { version: VERSION, build: current_build(), auth, supported: platform().is_ok() })
}

#[tauri::command]
pub(super) async fn set_update_token(updater: State<'_, Updater>, token: String) -> Result<UpdateStatus, String> {
    let mut pending = updater.begin()?;
    let github = Github::token(token)?;
    github.latest().await?;
    github.save()?;
    *pending = None;
    update_status().await
}

#[tauri::command]
pub(super) async fn clear_update_token(updater: State<'_, Updater>) -> Result<UpdateStatus, String> {
    let mut pending = updater.begin()?;
    Github::clear()?;
    *pending = None;
    update_status().await
}

#[tauri::command]
pub(super) async fn check_update(updater: State<'_, Updater>) -> Result<UpdateCheck, String> {
    let mut pending = updater.begin()?;
    *pending = None;
    let offer = find_release(&Github::load()?).await?;
    let available = offer.newer(current_build(), &Version::parse(VERSION).map_err(|_| INVALID)?);
    let result = UpdateCheck {
        version: offer.version.to_string(), build: offer.build, available, size: offer.asset.size,
    };
    *pending = available.then_some(offer);
    Ok(result)
}

#[tauri::command]
pub(super) async fn install_update(
    app: AppHandle, updater: State<'_, Updater>, state: State<'_, AppState>, build: u32,
) -> Result<(), String> {
    let pending = updater.begin()?;
    let approved = pending.as_ref().filter(|o| o.build == build).ok_or(CHANGED)?;
    let widget_gate = state.widget_editor.begin_install()?;
    let github = Github::load()?;
    let fresh = find_release(&github).await?;
    if fresh != *approved { return Err(CHANGED.into()); }
    let bytes = github.download(&fresh.asset).await?;
    fresh.check_bytes(&bytes)?;
    // Do not interrupt an ongoing clipboard transfer or pairing.
    let _guard = state.begin_operation()?;
    spawn_blocking(move || {
        let dir = app.path().app_cache_dir().map_err(|_| STORAGE)?.join("updates");
        fs::create_dir_all(&dir).map_err(|_| STORAGE)?;
        prune_old_downloads(&dir, &fresh.asset.name);
        let stage = tempfile::Builder::new().prefix("portal-").tempdir_in(dir).map_err(|_| STORAGE)?;
        let path = stage.path().join(fresh.asset.name);
        let mut file = fs::File::create_new(&path).map_err(|_| STORAGE)?;
        file.write_all(&bytes).and_then(|_| file.sync_all()).map_err(|_| STORAGE)?;
        drop(file);
        installer::install(&app, &path)?;
        let _ = stage.keep();
        Ok::<_, String>(())
    }).await.map_err(|_| STORAGE)??;
    widget_gate.finish();
    Ok(())
}

// Keep the running installer alive. Only remove an exact known file from a prior
// stage after a day, and never recurse into an unexpected directory.
fn prune_old_downloads(root: &Path, name: &str) {
    let Ok(dirs) = fs::read_dir(root) else { return };
    for entry in dirs.flatten() {
        if !entry.file_type().is_ok_and(|t| t.is_dir()) ||
            !entry.file_name().to_string_lossy().starts_with("portal-") { continue; }
        let file = entry.path().join(name);
        let Ok(info) = file.symlink_metadata() else { continue };
        if info.is_file() && info.modified().ok().and_then(|t| t.elapsed().ok())
            .is_some_and(|age| age > Duration::from_secs(86400)) {
            let _ = fs::remove_file(file);
            let _ = fs::remove_dir(entry.path());
        }
    }
}
