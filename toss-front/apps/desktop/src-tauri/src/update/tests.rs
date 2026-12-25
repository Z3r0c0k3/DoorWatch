use super::*;
use ed25519_dalek::{Signer, SigningKey};
use serde_json::{Value, json};

fn release() -> Release {
    serde_json::from_value(json!({
        "tag_name": "build-12", "draft": false, "prerelease": false,
        "assets": [
            {"id": 1, "name": WINDOWS, "size": 3},
            {"id": 2, "name": MAC, "size": 3}
        ]
    })).unwrap()
}

fn manifest() -> Value {
    let digest = hex::encode(Sha256::digest(b"exe"));
    json!({
        "schema":1, "build":12,
        "windows":{"version":"0.8.1", "asset":WINDOWS, "size":3, "sha256":digest},
        "macos":{"version":"0.8.1", "asset":MAC, "size":3, "sha256":hex::encode(Sha256::digest(b"zip"))},
        "android":{"version":"0.8.4","versionCode":14}
    })
}

fn signed(release: &Release, value: Value, target: &str) -> Result<Offer, String> {
    let key = SigningKey::from_bytes(&[1; 32]);
    let data = serde_json::to_vec(&value).unwrap();
    let sig = key.sign(&data);
    Offer::verify(release, target, &data, &sig.to_bytes(), &key.verifying_key())
}

#[test]
fn matching_hash_size_and_platform_are_required() {
    let win = signed(&release(), manifest(), WINDOWS).unwrap();
    assert_eq!(win.asset.id, 1);
    assert!(win.check_bytes(b"exe").is_ok());
    assert!(win.check_bytes(b"zip").is_err());
    assert!(win.check_bytes(b"exe!").is_err());
    let mac = signed(&release(), manifest(), MAC).unwrap();
    assert_eq!(mac.asset.id, 2);
    assert!(mac.check_bytes(b"zip").is_ok());
    assert!(mac.check_bytes(b"exe").is_err());
    assert!(signed(&release(), manifest(), "linux").is_err());
}

#[test]
fn raw_bytes_and_pinned_key_authenticate_the_manifest() {
    let key = SigningKey::from_bytes(&[1; 32]);
    let mut data = serde_json::to_vec(&manifest()).unwrap();
    let sig = key.sign(&data).to_bytes();
    let pinned = VerifyingKey::from_bytes(&hex::decode(KEY).unwrap().try_into().unwrap()).unwrap();
    assert!(Offer::verify(&release(), WINDOWS, &data, &sig, &pinned).is_err());
    assert!(Offer::verify(&release(), WINDOWS, &data, &sig[..63], &key.verifying_key()).is_err());
    data.push(b'\n');
    assert!(Offer::verify(&release(), WINDOWS, &data, &sig, &key.verifying_key()).is_err());
}

#[test]
fn only_newer_builds_are_installable() {
    let offer = signed(&release(), manifest(), WINDOWS).unwrap();
    let same = Version::new(0, 8, 1);
    assert!(offer.newer(11, &same));
    assert!(!offer.newer(12, &same));
    assert!(!offer.newer(13, &same));
    assert!(!offer.newer(0, &same));
    assert!(offer.newer(0, &Version::new(0, 8, 0)));
    assert!(!offer.newer(10, &Version::new(0, 9, 0)));
}

#[test]
fn reject_stale_releases_duplicates_and_mismatched_assets() {
    let mut data = manifest();
    data["windows"]["asset"] = json!("../../other.exe");
    assert!(signed(&release(), data, WINDOWS).is_err());
    let mut r = release();
    r.tag_name = "build-13".into();
    assert!(signed(&r, manifest(), WINDOWS).is_err());
    r = release();
    r.assets[0].size += 1;
    assert!(signed(&r, manifest(), WINDOWS).is_err());
    assert!(r.asset(WINDOWS, 3).is_err());
    r.assets.push(Asset { id: 3, name: MAC.into(), size: 3 });
    assert!(r.asset(MAC, MAX_PACKAGE).is_err());
    r = release();
    r.prerelease = true;
    assert!(signed(&r, manifest(), WINDOWS).is_err());
}

#[test]
fn work_is_serialized_and_the_consent_is_bound_to_the_asset() {
    let updater = Updater::default();
    let _operation = updater.begin().unwrap();
    assert!(updater.begin().is_err());
    let before = signed(&release(), manifest(), WINDOWS).unwrap();
    let mut replacement = release();
    replacement.assets[0].id = 11;
    assert_ne!(before, signed(&replacement, manifest(), WINDOWS).unwrap());
    let mut data = manifest();
    data["windows"]["sha256"] = json!(hex::encode(Sha256::digest(b"new")));
    assert_ne!(before, signed(&release(), data, WINDOWS).unwrap());
}

// Opt-in end-to-end verification against the private repository. No installation or keychain writes.
#[tokio::test]
#[ignore = "requires an authenticated gh CLI and a published signed update"]
async fn live_release_download() {
    let gh = Github::Cli(github::cli().expect("GitHub CLI"));
    let offer = find_release(&gh).await.unwrap();
    let bytes = gh.download(&offer.asset).await.unwrap();
    offer.check_bytes(&bytes).unwrap();
}
