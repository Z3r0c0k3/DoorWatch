#!/bin/bash
# Only used on the disposable GitHub macOS runner. Never change a user's login keychain.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_OS:-}" == macOS ]]
app="target/release/bundle/macos/Front PORTAL.app"
zip="Front-PORTAL-macOS.zip"
work=$(mktemp -d "$RUNNER_TEMP/portal.XXXXXXXX")
exe=$(plutil -extract CFBundleExecutable raw "$app/Contents/Info.plist")
[[ "$exe" == front-console-desktop ]]
plutil -extract NSLocalNetworkUsageDescription raw "$app/Contents/Info.plist"
lipo "$app/Contents/MacOS/$exe" -verify_arch arm64

# An ad-hoc executable alone does not seal the resources and Info.plist of its .app.
# Fail closed if only part of the Developer ID configuration has been provisioned.
if [[ -z "${APPLE_SIGNING_IDENTITY:-}${APPLE_CERTIFICATE_BASE64:-}${APPLE_CERTIFICATE_PASSWORD:-}${APPLE_API_KEY_BASE64:-}${APPLE_API_KEY_ID:-}${APPLE_API_ISSUER:-}" ]]; then
  codesign --force --sign - --timestamp=none "$app"
  echo 'Mac bundle is ad-hoc signed for personal testing. No Developer ID or notarization.' >> "$GITHUB_STEP_SUMMARY"
else
  : "${APPLE_CERTIFICATE_BASE64:?}" "${APPLE_CERTIFICATE_PASSWORD:?}" "${APPLE_SIGNING_IDENTITY:?}"
  : "${APPLE_API_KEY_BASE64:?}" "${APPLE_API_KEY_ID:?}" "${APPLE_API_ISSUER:?}"
  [[ "$APPLE_SIGNING_IDENTITY" == "Developer ID Application:"* ]]
  umask 077
  kc="$work/portal.keychain-db"
  password=$(openssl rand -hex 32)
  trap 'security delete-keychain "$kc" >/dev/null 2>&1 || true; rm -f "$work/cert.p12" "$work/key.p8"' EXIT
  printf '%s' "$APPLE_CERTIFICATE_BASE64" | base64 -D > "$work/cert.p12"
  printf '%s' "$APPLE_API_KEY_BASE64" | base64 -D > "$work/key.p8"
  security create-keychain -p "$password" "$kc"
  security unlock-keychain -p "$password" "$kc"
  security import "$work/cert.p12" -k "$kc" -P "$APPLE_CERTIFICATE_PASSWORD" -T /usr/bin/codesign
  security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$password" "$kc" >/dev/null
  codesign --force --options runtime --timestamp --keychain "$kc" --sign "$APPLE_SIGNING_IDENTITY" "$app"
  ditto -c -k --keepParent "$app" "$work/submit.zip"
  xcrun notarytool submit "$work/submit.zip" --key "$work/key.p8" --key-id "$APPLE_API_KEY_ID" --issuer "$APPLE_API_ISSUER" --wait
  xcrun stapler staple "$app"
  xcrun stapler validate "$app"
  spctl --assess --type execute "$app"
  echo 'Mac bundle is Developer ID signed, notarized and stapled.' >> "$GITHUB_STEP_SUMMARY"
fi
codesign --verify --deep --strict --verbose=2 "$app"
ditto -c -k --keepParent "$app" "$zip"
ditto -x -k "$zip" "$work/unpacked"
restored="$work/unpacked/Front PORTAL.app"
test -s "$restored/Contents/_CodeSignature/CodeResources"
test -x "$restored/Contents/MacOS/$exe"
codesign --verify --deep --strict --verbose=2 "$restored"
