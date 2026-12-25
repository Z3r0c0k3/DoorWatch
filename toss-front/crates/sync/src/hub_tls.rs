//! The hub identifies itself with one persistent, self-signed certificate.
//! Only this LAN client uses this trust model. GitHub keeps the OS trust store.
use crate::SyncError;
use reqwest::{Client, redirect::Policy};
use rustls::{
    CertificateError, ClientConfig, DigitallySignedStruct, Error, SignatureScheme,
    client::{
        Resumption, verify_server_name,
        danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier},
    },
    crypto::{CryptoProvider, WebPkiSupportedAlgorithms, ring, verify_tls12_signature, verify_tls13_signature},
    pki_types::{CertificateDer, ServerName, UnixTime},
    server::ParsedCertificate,
};
use sha2::{Digest, Sha256};
use std::{net::SocketAddr, sync::Arc, time::Duration};
use x509_parser::parse_x509_certificate;

const HUB_NAME: &str = "front-console.local";
pub(super) const HUB_ORIGIN: &str = "https://front-console.local:8443";
const MAX_PEM_BYTES: usize = 16 * 1024;

pub async fn pinned_client(address: &str, fingerprint: &str) -> Result<Client, SyncError> {
    let mut addr: SocketAddr = format!("{address}:8444").parse().map_err(|_| SyncError::Address)?;
    let pem = fetch_certificate(addr).await?;
    addr.set_port(8443);
    pinned_https_client(addr, pem.contents(), fingerprint)
}

async fn fetch_certificate(addr: SocketAddr) -> Result<pem::Pem, SyncError> {
    // The bootstrap response is public and untrusted. Never send credentials here.
    let mut response = Client::builder()
        .redirect(Policy::none())
        .no_proxy()
        .timeout(Duration::from_secs(6))
        .build()?
        .get(format!("http://{addr}/certificate"))
        .send().await?
        .error_for_status()?;
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        if chunk.len() > MAX_PEM_BYTES - bytes.len() {
            return Err(SyncError::Certificate);
        }
        bytes.extend_from_slice(&chunk);
    }
    let pem = pem::parse(bytes).map_err(|_| SyncError::Certificate)?;
    if pem.tag() != "CERTIFICATE" {
        return Err(SyncError::Certificate);
    }
    Ok(pem)
}

// Select the provider per client, without changing any process-wide TLS defaults.
#[expect(deprecated, reason = "ring supports the hub's current P-256 TLS profile and Windows GNU builds")]
fn hub_provider() -> Arc<CryptoProvider> {
    Arc::new(ring::default_provider())
}

fn pinned_https_client(
    addr: SocketAddr,
    certificate_der: &[u8],
    fingerprint: &str,
) -> Result<Client, SyncError> {
    let pin: String = fingerprint.chars().filter(char::is_ascii_hexdigit).collect();
    if !hex::encode(Sha256::digest(certificate_der)).eq_ignore_ascii_case(&pin) {
        return Err(SyncError::Fingerprint);
    }

    let provider = hub_provider();
    let verifier = HubVerifier {
        leaf: CertificateDer::from(certificate_der.to_vec()),
        algorithms: provider.signature_verification_algorithms,
    };
    let mut config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|_| SyncError::Certificate)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(verifier))
        .with_no_client_auth();
    // Recheck the pin and validity period on each new control connection.
    config.resumption = Resumption::disabled();

    Ok(Client::builder()
        .use_preconfigured_tls(config)
        // The IP may change. Use the hub's DNS SAN for TLS without asking DNS/mDNS.
        .resolve(HUB_NAME, addr)
        .https_only(true)
        .no_proxy()
        .redirect(Policy::none())
        .timeout(Duration::from_secs(10))
        .build()?)
}

#[derive(Debug)]
struct HubVerifier {
    leaf: CertificateDer<'static>,
    algorithms: WebPkiSupportedAlgorithms,
}

impl ServerCertVerifier for HubVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        _ocsp: &[u8],
        now: UnixTime,
    ) -> Result<ServerCertVerified, Error> {
        // This is an exact leaf pin, not a CA authorized to issue other certificates.
        if end_entity != &self.leaf || !intermediates.is_empty() {
            return Err(CertificateError::ApplicationVerificationFailure.into());
        }
        verify_server_name(&ParsedCertificate::try_from(end_entity)?, server_name)?;
        let (rest, cert) = parse_x509_certificate(end_entity)
            .map_err(|_| CertificateError::BadEncoding)?;
        if !rest.is_empty() || cert.issuer() != cert.subject() {
            return Err(CertificateError::BadEncoding.into());
        }
        let timestamp = i64::try_from(now.as_secs()).map_err(|_| Error::FailedToGetCurrentTime)?;
        if timestamp < cert.validity().not_before.timestamp() {
            return Err(CertificateError::NotValidYet.into());
        }
        if timestamp > cert.validity().not_after.timestamp() {
            return Err(CertificateError::Expired.into());
        }
        let ku = cert.key_usage().map_err(|_| CertificateError::BadEncoding)?;
        let eku = cert.extended_key_usage().map_err(|_| CertificateError::BadEncoding)?;
        if cert.is_ca()
            || ku.is_some_and(|usage| !usage.value.digital_signature())
            || eku.is_some_and(|usage| !usage.value.server_auth)
        {
            return Err(CertificateError::InvalidPurpose.into());
        }
        cert.verify_signature(None).map_err(|_| CertificateError::BadSignature)?;
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls12_signature(message, cert, dss, &self.algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls13_signature(message, cert, dss, &self.algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algorithms.supported_schemes()
    }
}

#[cfg(test)]
mod tests;
