//! Authenticated, bounded reads. Release metadata never controls an API hostname or path.
use super::{Asset, Release, INVALID};
use reqwest::{Client, StatusCode, Url, header::LOCATION};
use std::{path::Path, process::Stdio, time::Duration};
use tokio::{io::AsyncReadExt, process::Command, time::timeout};
use zeroize::Zeroizing;

const REPO: &str = "Z3r0c0k3/front-portal";
const NETWORK: &str = "GitHub에 연결하지 못했어요. 네트워크와 릴리스 접근 권한을 확인해 주세요.";
const KEYRING: &str = "OS 자격 증명 저장소를 사용할 수 없어요. 잠금 상태를 확인해 주세요.";
const MISSING: &str = "비공개 저장소에 접근할 수 없어요. 이 저장소의 Contents 읽기 권한을 확인해 주세요.";
const CLI_ERROR: &str = "GitHub CLI로 릴리스를 받지 못했어요. gh auth status와 저장소 읽기 권한을 확인해 주세요.";

pub(super) enum Github {
    Token(Client, Zeroizing<String>),
    Cli(&'static Path),
    None,
}

fn entry() -> Result<keyring::Entry, String> {
    keyring::Entry::new("dev.frontconsole.companion.updates", REPO).map_err(|_| KEYRING.into())
}

pub(super) fn cli() -> Option<&'static Path> {
    // Finder omits Homebrew from PATH. Never resolve an executable from the working directory.
    #[cfg(windows)]
    const LOCATIONS: &[&str] = &[r"C:\Program Files\GitHub CLI\gh.exe"];
    #[cfg(target_os = "macos")]
    const LOCATIONS: &[&str] = &["/opt/homebrew/bin/gh", "/usr/local/bin/gh", "/usr/bin/gh"];
    #[cfg(not(any(target_os = "macos", windows)))]
    const LOCATIONS: &[&str] = &[];
    LOCATIONS.iter().map(Path::new).find(|p| p.is_file())
}

impl Github {
    pub(super) fn load() -> Result<Self, String> {
        match entry()?.get_password() {
            Ok(value) => Self::token(value),
            Err(keyring::Error::NoEntry) => Ok(cli().map_or(Self::None, Self::Cli)),
            Err(_) => Err(KEYRING.into()),
        }
    }

    pub(super) fn token(value: String) -> Result<Self, String> {
        let value = Zeroizing::new(value);
        let token = value.trim();
        if !token.starts_with("github_pat_") || !(24..=256).contains(&token.len())
            || !token.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_') {
            return Err("github_pat_로 시작하는 GitHub 세분화 토큰을 입력해 주세요.".into());
        }
        let client = Client::builder()
            .user_agent(concat!("Front-PORTAL/", env!("CARGO_PKG_VERSION")))
            .redirect(reqwest::redirect::Policy::none())
            .https_only(true)
            .connect_timeout(Duration::from_secs(10))
            .build().map_err(|_| NETWORK)?;
        Ok(Self::Token(client, value))
    }

    pub(super) fn save(&self) -> Result<(), String> {
        let Self::Token(_, value) = self else { return Err(KEYRING.into()) };
        entry()?.set_password(value.trim()).map_err(|_| KEYRING.into())
    }

    pub(super) fn clear() -> Result<(), String> {
        match entry()?.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(_) => Err(KEYRING.into()),
        }
    }

    pub(super) async fn latest(&self) -> Result<Release, String> {
        let bytes = self.request(None, 1024 * 1024).await?;
        serde_json::from_slice(&bytes).map_err(|_| INVALID.into())
    }

    pub(super) async fn download(&self, asset: &Asset) -> Result<Vec<u8>, String> {
        let bytes = self.request(Some(asset.id), asset.size).await?;
        if bytes.len() != asset.size { return Err(INVALID.into()); }
        Ok(bytes)
    }

    async fn request(&self, asset: Option<u64>, limit: usize) -> Result<Vec<u8>, String> {
        let (suffix, accept) = match asset {
            Some(id) => (format!("assets/{id}"), "application/octet-stream"),
            None => ("latest".to_string(), "application/vnd.github+json"),
        };
        let endpoint = format!("repos/{REPO}/releases/{suffix}");
        let seconds = if limit > 1024 * 1024 { 180 } else { 30 };
        timeout(Duration::from_secs(seconds), async {
            match self {
                Self::None => Err("GitHub 토큰을 저장하거나 GitHub CLI에 로그인해 주세요.".into()),
                Self::Cli(path) => via_cli(path, &endpoint, accept, limit).await,
                Self::Token(client, token) => {
                    let mut response = client.get(format!("https://api.github.com/{endpoint}"))
                        .header("Accept", accept).bearer_auth(token.trim()).send().await.map_err(|_| NETWORK)?;
                    if response.status().is_redirection() && asset.is_some() {
                        let url = response.headers().get(LOCATION).and_then(|v| v.to_str().ok())
                            .and_then(cdn_url).ok_or(INVALID)?;
                        // The signed CDN request must have no API authorization header.
                        response = client.get(url).send().await.map_err(|_| NETWORK)?;
                    }
                    match response.status() {
                        StatusCode::OK => (),
                        StatusCode::UNAUTHORIZED => return Err("GitHub 토큰이 만료되었거나 올바르지 않아요.".into()),
                        StatusCode::FORBIDDEN | StatusCode::NOT_FOUND => return Err(MISSING.into()),
                        _ => return Err(NETWORK.into()),
                    }
                    if response.content_length().is_some_and(|len| len > limit as u64) {
                        return Err(INVALID.into());
                    }
                    let mut out = Vec::new();
                    while let Some(chunk) = response.chunk().await.map_err(|_| NETWORK)? {
                        if chunk.len() > limit - out.len() { return Err(INVALID.into()); }
                        out.extend_from_slice(&chunk);
                    }
                    Ok(out)
                }
            }
        }).await.map_err(|_| "GitHub 응답 시간이 초과됐어요. 다시 시도해 주세요.")?
    }
}

fn cdn_url(value: &str) -> Option<Url> {
    let url = Url::parse(value).ok()?;
    (url.scheme() == "https" && url.username().is_empty() && url.password().is_none()
        && url.port().is_none() && matches!(url.host_str(),
            Some("release-assets.githubusercontent.com" | "objects.githubusercontent.com" | "github-releases.githubusercontent.com")))
        .then_some(url)
}

async fn via_cli(path: &Path, endpoint: &str, accept: &str, limit: usize) -> Result<Vec<u8>, String> {
    let mut command = Command::new(path);
    #[cfg(windows)]
    command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    let mut child = command
        .args(["api", "--hostname", "github.com", endpoint, "-H", &format!("Accept: {accept}")])
        .env("GH_PROMPT_DISABLED", "1").env("GH_NO_UPDATE_NOTIFIER", "1").env_remove("GH_DEBUG")
        .stdin(Stdio::null()).stderr(Stdio::null()).stdout(Stdio::piped())
        .kill_on_drop(true).spawn().map_err(|_| CLI_ERROR)?;
    let mut out = Vec::new();
    child.stdout.take().ok_or(CLI_ERROR)?.take(limit as u64 + 1)
        .read_to_end(&mut out).await.map_err(|_| CLI_ERROR)?;
    if out.len() > limit { return Err(INVALID.into()); }
    if !child.wait().await.map_err(|_| CLI_ERROR)?.success() { return Err(CLI_ERROR.into()); }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_known_https_asset_hosts_can_follow_redirects() {
        assert!(cdn_url("https://release-assets.githubusercontent.com/path?id=123").is_some());
        for invalid in [
            "http://release-assets.githubusercontent.com/path",
            "https://release-assets.githubusercontent.com.evil.test/path",
            "https://user@objects.githubusercontent.com/path",
            "https://objects.githubusercontent.com:8443/path",
            "https://api.github.com/repos", "file:///tmp/app", "/path",
        ] {
            assert!(cdn_url(invalid).is_none());
        }
    }

    #[test]
    fn invalid_pat_format_is_rejected_without_echoing_input() {
        for invalid in ["", "not_a_token", "github_pat_example\r\nX: invalid-header", "ghp_dummy"] {
            let err = Github::token(invalid.into()).err().unwrap();
            assert!(invalid.is_empty() || !err.contains(invalid));
        }
    }
}
