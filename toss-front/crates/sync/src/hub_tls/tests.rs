use super::{hub_provider, pinned_https_client};
use crate::SyncError;
use rcgen::{CertificateParams, DnType, ExtendedKeyUsagePurpose, KeyPair, PKCS_ECDSA_P256_SHA256};
use rustls::{
    ServerConfig, SupportedProtocolVersion,
    pki_types::{CertificateDer, PrivatePkcs8KeyDer},
    version::{TLS12, TLS13},
};
use sha2::{Digest, Sha256};
use std::sync::Arc;
use time::{Duration, OffsetDateTime};
use tokio::{
    io::{AsyncBufReadExt, AsyncWriteExt, BufReader},
    net::TcpListener,
};
use tokio_rustls::TlsAcceptor;

const HUB: &str = "front-console.local";

// Match HubIdentity.kt, including the 60-second backdate and the DNS-only SAN.
fn parameters(san: &str, age_days: i64) -> CertificateParams {
    let issued = OffsetDateTime::now_utc() - Duration::days(age_days);
    let mut params = CertificateParams::new(vec![san.to_owned()]).unwrap();
    params.distinguished_name.push(DnType::CommonName, HUB);
    params.not_before = issued - Duration::minutes(1);
    params.not_after = issued + Duration::days(3650);
    params
}

fn certificate(key: &KeyPair, san: &str, age_days: i64) -> Vec<u8> {
    parameters(san, age_days).self_signed(key).unwrap().der().to_vec()
}

async fn probe(
    bootstrap: &[u8],
    presented: &[u8],
    key: &KeyPair,
    version: &'static SupportedProtocolVersion,
) -> reqwest::Result<reqwest::Response> {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let pin = hex::encode(Sha256::digest(bootstrap));
    let client = pinned_https_client(addr, bootstrap, &pin).unwrap();
    let request = client
        .get(format!("https://{HUB}:{}/probe", addr.port()))
        .send();

    let config = ServerConfig::builder_with_provider(hub_provider())
        .with_protocol_versions(&[version])
        .unwrap()
        .with_no_client_auth()
        .with_single_cert(
            vec![CertificateDer::from(presented.to_vec())],
            PrivatePkcs8KeyDer::from(key.serialize_der()).into(),
        )
        .unwrap();
    let server = async {
        let (socket, _) = listener.accept().await.unwrap();
        let acceptor = TlsAcceptor::from(Arc::new(config));
        let Ok(mut stream) = acceptor.accept(socket).await else {
            return false;
        };
        let mut headers = BufReader::new(&mut stream).lines();
        assert_eq!(
            headers.next_line().await.unwrap().as_deref(),
            Some("GET /probe HTTP/1.1")
        );
        while !headers.next_line().await.unwrap().unwrap().is_empty() {}
        stream
            .write_all(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
            .await
            .unwrap();
        stream.shutdown().await.unwrap();
        true
    };
    let (response, received_request) =
        tokio::time::timeout(std::time::Duration::from_secs(5), async {
            tokio::join!(request, server)
        })
        .await
        .expect("loopback TLS probe timed out");
    assert_eq!(response.is_ok(), received_request, "{response:?}");
    response
}

#[tokio::test]
async fn accepts_pinned_ten_year_android_certificate() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    let cert = certificate(&key, HUB, 0);
    for version in [&TLS12, &TLS13] {
        let response = probe(&cert, &cert, &key, version).await.unwrap();
        assert_eq!(response.status(), reqwest::StatusCode::NO_CONTENT);
    }
}

#[test]
fn rejects_incorrect_bootstrap_fingerprint() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    let cert = certificate(&key, HUB, 0);
    let addr = "127.0.0.1:8443".parse().unwrap();
    assert!(matches!(
        pinned_https_client(addr, &cert, &"00".repeat(32)),
        Err(SyncError::Fingerprint)
    ));
}

#[tokio::test]
async fn pin_does_not_override_dates_or_dns_name() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    for (san, age) in [(HUB, 3651), (HUB, -1), ("other.local", 0)] {
        let cert = certificate(&key, san, age);
        let error = probe(&cert, &cert, &key, &TLS13).await.unwrap_err();
        assert!(error.is_connect(), "san={san}, age={age}: {error:?}");
    }
}

#[tokio::test]
async fn rejects_certificate_substitution_even_with_same_key_and_name() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    let cert = certificate(&key, HUB, 1);
    let replacement = certificate(&key, HUB, 0);
    let error = probe(&cert, &replacement, &key, &TLS13).await.unwrap_err();
    assert!(error.is_connect(), "{error:?}");
}

#[tokio::test]
async fn rejects_pinned_client_auth_only_certificate() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    let mut params = parameters(HUB, 0);
    params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ClientAuth];
    let cert = params.self_signed(&key).unwrap();
    let error = probe(cert.der(), cert.der(), &key, &TLS13).await.unwrap_err();
    assert!(error.is_connect(), "{error:?}");
}

#[tokio::test]
async fn rejects_corrupted_self_signature_even_when_pin_matches() {
    let key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256).unwrap();
    let mut cert = certificate(&key, HUB, 0);
    // Only the final signature bit changes. The server still owns the matching key.
    *cert.last_mut().unwrap() ^= 1;
    let error = probe(&cert, &cert, &key, &TLS13).await.unwrap_err();
    assert!(error.is_connect(), "{error:?}");
}
