//! Read-only check against a running Front2. Use the fingerprint shown on the device.
#[tokio::test]
#[ignore = "requires FRONT_HUB_IP and FRONT_HUB_FINGERPRINT from the Front2"]
async fn live_hub_tls() {
    let ip = std::env::var("FRONT_HUB_IP").expect("FRONT_HUB_IP");
    let pin = std::env::var("FRONT_HUB_FINGERPRINT").expect("FRONT_HUB_FINGERPRINT");
    let client = front_console_sync::pinned_client(&ip, &pin).await.unwrap();
    // The TLS endpoint accepts only POST. GET confirms a completed handshake
    // without sending a code, consuming a token or touching any sync data.
    let response = client.get("https://front-console.local:8443/").send().await.unwrap();
    assert_eq!(response.status(), reqwest::StatusCode::METHOD_NOT_ALLOWED);
}
