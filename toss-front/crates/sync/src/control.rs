//! Authenticated local controls. Clipboard bytes never go through the webview.
use super::{HUB_ORIGIN, PROTOCOL_VERSION, SyncError, pinned_client};
use base64::{Engine, engine::general_purpose::STANDARD};
use reqwest::StatusCode;
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::collections::HashSet;

const MAX_FILES: usize = 16;
const MAX_BYTES: usize = 32 * 1024 * 1024;
const CHUNK: usize = 512 * 1024;

#[derive(Clone)]
pub struct ControlClient {
    client: reqwest::Client,
    device_id: String,
    token: String,
}

#[derive(Serialize, Deserialize, Clone, PartialEq, Eq)]
pub struct FileInfo {
    pub name: String,
    pub size: usize,
}

pub struct ClipFile {
    pub name: String,
    pub bytes: Vec<u8>,
}

#[derive(Serialize, Deserialize, Clone, PartialEq, Eq)]
pub struct ClipInfo {
    pub id: String,
    pub sender: String,
    pub kind: String,
    pub files: Vec<FileInfo>,
    pub expires_at: u64,
}

#[derive(Deserialize)]
pub struct ControlCommand {
    pub id: String,
    pub action: String,
}

// Only logical slots are sent to the hub. The local display list, UUIDs,
// dimensions and arrangement stay on the Mac.
#[derive(Debug, Clone, Copy, Default, Serialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum MainDisplay {
    Builtin,
    Right,
    #[default]
    Other,
}

#[derive(Debug, Clone, Copy, Default, Serialize, PartialEq, Eq)]
pub struct DisplayStatus {
    pub enabled: bool,
    pub main: MainDisplay,
    pub builtin: bool,
    pub right: bool,
}

#[derive(Clone)]
pub struct CommandAck {
    pub id: String,
    pub ok: bool,
}

#[derive(Deserialize)]
pub struct ControlResponse {
    pub command: Option<ControlCommand>,
    pub clip: Option<ClipInfo>,
}

fn valid_name(name: &str) -> bool {
    if name.is_empty()
        || name.chars().count() > 200
        || name.ends_with(['.', ' '])
        || name.contains(['/', '\\', ':', '*', '?', '"', '<', '>', '|'])
        || name.chars().any(|c| c.is_control() || matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'))
    {
        return false;
    }
    let stem = name.split('.').next().unwrap_or("").trim_end().to_ascii_uppercase();
    !matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$")
        && !matches!(stem.as_bytes(), [b'C', b'O', b'M', b'1'..=b'9'] | [b'L', b'P', b'T', b'1'..=b'9'])
}

fn clip_size(kind: &str, files: &[FileInfo]) -> Result<usize, SyncError> {
    match kind {
        "text" | "image" if files.len() == 1 => (),
        "files" if (1..=MAX_FILES).contains(&files.len()) => (),
        _ => return Err(SyncError::InvalidClip),
    }
    let mut names = HashSet::new();
    let mut size = 0;
    for file in files {
        if !valid_name(&file.name)
            || !names.insert(file.name.to_lowercase())
            || file.size > MAX_BYTES - size
        {
            return Err(SyncError::InvalidClip);
        }
        size += file.size;
    }
    if size == 0 {
        return Err(SyncError::InvalidClip);
    }
    Ok(size)
}

impl ControlClient {
    pub async fn connect(
        address: &str,
        fingerprint: &str,
        device_id: &str,
        token: &str,
    ) -> Result<Self, SyncError> {
        Ok(Self {
            client: pinned_client(address, fingerprint).await?,
            device_id: device_id.into(),
            token: token.into(),
        })
    }

    async fn post<T: DeserializeOwned>(&self, path: &str, mut body: Value) -> Result<T, SyncError> {
        body["version"] = json!(PROTOCOL_VERSION);
        body["device_id"] = json!(self.device_id);
        body["token"] = json!(self.token);
        let mut response = self.client.post(format!("{HUB_ORIGIN}{path}")).json(&body).send().await?;
        match response.status() {
            StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN => return Err(SyncError::Unpaired),
            StatusCode::NOT_FOUND if path == "/control/poll" => return Err(SyncError::Unsupported),
            StatusCode::CONFLICT if path == "/control/poll" => return Err(SyncError::Version),
            StatusCode::CONFLICT if path == "/clip/begin" => return Err(SyncError::UploadBusy),
            StatusCode::NOT_FOUND | StatusCode::GONE | StatusCode::CONFLICT => return Err(SyncError::Expired),
            status if status.is_client_error() && path.starts_with("/clip/") => return Err(SyncError::InvalidClip),
            status if !status.is_success() => return Err(SyncError::InvalidResponse),
            _ => (),
        }
        // Android may escape every '/' in a base64 string, including in arbitrary binary data.
        let limit = if path == "/clip/get" { CHUNK.div_ceil(3) * 8 + 1024 } else { 64 * 1024 };
        let mut bytes = Vec::new();
        while let Some(chunk) = response.chunk().await? {
            if chunk.len() > limit - bytes.len() {
                return Err(SyncError::InvalidResponse);
            }
            bytes.extend_from_slice(&chunk);
        }
        serde_json::from_slice(&bytes).map_err(|_| SyncError::InvalidResponse)
    }

    pub async fn poll(
        &self,
        platform: &str,
        name: &str,
        media_enabled: bool,
        ack: Option<&CommandAck>,
    ) -> Result<ControlResponse, SyncError> {
        self.poll_with_display(platform, name, media_enabled, None, ack).await
    }

    pub async fn poll_with_display(
        &self,
        platform: &str,
        name: &str,
        media_enabled: bool,
        display: Option<DisplayStatus>,
        ack: Option<&CommandAck>,
    ) -> Result<ControlResponse, SyncError> {
        let body = poll_body(platform, name, media_enabled, display, ack);
        let result: ControlResponse = self.post("/control/poll", body).await?;
        if let Some(clip) = &result.clip {
            clip_size(&clip.kind, &clip.files)?;
        }
        Ok(result)
    }

    // The server-generated ID lets each client recognize its own update even
    // when multiple paired computers have identical display names.
    pub async fn upload(&self, kind: &str, files: &[ClipFile]) -> Result<String, SyncError> {
        let entries: Vec<_> = files.iter().map(|file| FileInfo {
            name: file.name.clone(),
            size: file.bytes.len(),
        }).collect();
        clip_size(kind, &entries)?;
        #[derive(Deserialize)]
        struct Started { id: String }
        #[derive(Deserialize)]
        struct Progress { offset: usize }
        // Only /commit publishes an item. Before that, the same device can
        // safely restart /begin even if a response was lost after a write.
        let Started { id } = self.post("/clip/begin", json!({"kind": kind, "files": entries}))
            .await.map_err(before_commit)?;
        let mut offset = 0;
        for file in files {
            for chunk in file.bytes.chunks(CHUNK) {
                let result: Progress = self.post("/clip/put", json!({
                    "id": id, "offset": offset, "data": STANDARD.encode(chunk),
                })).await.map_err(before_commit)?;
                offset += chunk.len();
                if result.offset != offset {
                    return Err(SyncError::UploadIncomplete);
                }
            }
        }
        self.confirm("/clip/commit", &id).await?;
        Ok(id)
    }

    pub async fn download(&self, info: &ClipInfo) -> Result<Vec<ClipFile>, SyncError> {
        #[derive(Deserialize)]
        struct Chunk { data: String }
        let total = clip_size(&info.kind, &info.files)?;
        let mut data = Vec::with_capacity(total);
        while data.len() < total {
            let result: Chunk = self.post("/clip/get", json!({"id": info.id, "offset": data.len()})).await?;
            let chunk = STANDARD.decode(result.data).map_err(|_| SyncError::InvalidResponse)?;
            if chunk.is_empty() || chunk.len() > CHUNK.min(total - data.len()) {
                return Err(SyncError::InvalidResponse);
            }
            data.extend_from_slice(&chunk);
        }
        Ok(split_files(&info.files, data))
    }

    pub async fn clear(&self, id: &str) -> Result<(), SyncError> {
        self.confirm("/clip/clear", id).await
    }

    async fn confirm(&self, path: &str, id: &str) -> Result<(), SyncError> {
        #[derive(Deserialize)]
        struct ResultBody { ok: bool }
        let result: ResultBody = self.post(path, json!({"id": id})).await?;
        if !result.ok {
            return Err(SyncError::InvalidResponse);
        }
        Ok(())
    }
}

fn before_commit(error: SyncError) -> SyncError {
    match error {
        SyncError::Network(_) | SyncError::InvalidResponse | SyncError::Expired => SyncError::UploadIncomplete,
        other => other,
    }
}

fn poll_body(platform: &str, name: &str, media_enabled: bool, display: Option<DisplayStatus>, ack: Option<&CommandAck>) -> Value {
    let mut body = json!({"platform": platform, "name": name, "media_enabled": media_enabled});
    if let Some(status) = display.filter(|_| platform == "macos") {
        body["display"] = json!(if status.enabled { status } else { DisplayStatus::default() });
    }
    if let Some(ack) = ack {
        body["ack_id"] = json!(ack.id);
        body["ack_ok"] = json!(ack.ok);
    }
    body
}

// Chunks can straddle file boundaries. A single file reuses the original allocation.
fn split_files(entries: &[FileInfo], mut data: Vec<u8>) -> Vec<ClipFile> {
    let mut files = Vec::with_capacity(entries.len());
    for entry in entries.iter().rev() {
        files.push(ClipFile {
            name: entry.name.clone(),
            bytes: data.split_off(data.len() - entry.size),
        });
    }
    files.reverse();
    files
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_unfinished_uploads_can_retry_without_risking_a_duplicate() {
        assert!(matches!(before_commit(SyncError::InvalidResponse), SyncError::UploadIncomplete));
        assert!(matches!(before_commit(SyncError::Expired), SyncError::UploadIncomplete));
        assert!(matches!(before_commit(SyncError::UploadBusy), SyncError::UploadBusy));
        assert!(matches!(before_commit(SyncError::Unpaired), SyncError::Unpaired));
        assert!(matches!(before_commit(SyncError::InvalidClip), SyncError::InvalidClip));
    }

    #[test]
    fn display_poll_preserves_ack_and_omits_local_details() {
        let display = DisplayStatus { enabled: true, main: MainDisplay::Right, builtin: true, right: true };
        let ack = CommandAck { id: "123".into(), ok: true };
        let body = poll_body("macos", "Mac", false, Some(display), Some(&ack));
        assert_eq!(body, json!({
            "platform":"macos", "name":"Mac", "media_enabled":false, "ack_id":"123", "ack_ok":true,
            "display":{"enabled":true, "main":"right", "builtin":true, "right":true}
        }));
        let disabled = DisplayStatus {enabled: false, ..display};
        assert_eq!(poll_body("macos", "Mac", true, Some(disabled), None)["display"],
            json!({"enabled":false, "main":"other", "builtin":false, "right":false}));
        assert!(poll_body("windows", "PC", true, Some(display), None).get("display").is_none());
        assert!(poll_body("macos", "Mac", true, None, None).get("display").is_none());
    }

    fn file(name: &str, size: usize) -> FileInfo {
        FileInfo { name: name.to_string(), size }
    }

    #[test]
    fn rejects_nonportable_paths_and_duplicates() {
        for name in ["../a", "a\\b", "/root", "C:\\file", "a:secret", "NUL", "COM1.txt", "..", "a.", "a\0b"] {
            assert!(clip_size("files", &[file(name, 1)]).is_err());
        }
        assert!(clip_size("files", &[file("A.TXT", 3), file("a.txt", 5)]).is_err());
    }

    #[test]
    fn validates_limits_before_allocation() {
        assert!(clip_size("text", &[]).is_err());
        assert!(clip_size("files", &[file("a", 0)]).is_err());
        assert!(clip_size("files", &[file("a", 1), file("b", usize::MAX)]).is_err());
        assert!(clip_size("image", &[file("a", 1), file("b", 2)]).is_err());
        assert!(clip_size("image", &[file("image.png", MAX_BYTES)]).is_ok());
        assert!(clip_size("files", &(0..17).map(|i| file(&i.to_string(), 1)).collect::<Vec<_>>()).is_err());
    }

    #[test]
    fn preserves_file_order_and_empty_files() {
        let entries = [file("하나", 3), file("둘", 0), file("셋", 2)];
        let files = split_files(&entries, b"abcde".to_vec());
        assert_eq!(files[0].bytes, b"abc");
        assert_eq!(files[1].bytes.len(), 0);
        assert_eq!(files[2].name, "셋");
        assert_eq!(files[2].bytes, b"de");
    }
}
