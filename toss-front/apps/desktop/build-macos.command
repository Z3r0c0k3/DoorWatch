#!/bin/bash
# Build and verify a locally signed macOS bundle.
set -eu
cd "$(dirname "$0")"
if ! xcrun --find clang >/dev/null 2>&1 || ! command -v cargo >/dev/null || ! command -v npm >/dev/null; then
    echo "Xcode 명령줄 도구, Rust stable, Node.js 22와 npm이 필요합니다."
    exit 1
fi
npm ci
npm run tauri build -- --bundles app
target_dir="$(cargo metadata --no-deps --locked --format-version 1 | node -pe 'JSON.parse(require("fs").readFileSync(0, "utf8")).target_directory')"
app="$target_dir/${CARGO_BUILD_TARGET:+$CARGO_BUILD_TARGET/}release/bundle/macos/Front PORTAL.app"
if [ ! -d "$app/Contents/MacOS" ]; then
    echo "앱 번들을 찾지 못했습니다. 빌드 로그와 출력 경로를 확인하세요. $app" >&2
    exit 1
fi
if [[ -z "${APPLE_SIGNING_IDENTITY:-}" ]]; then
    codesign --force --sign - --timestamp=none "$app"
fi
codesign --verify --deep --strict --verbose=2 "$app"
echo "Front PORTAL.app 빌드와 코드 서명 검증을 마쳤습니다. $app"
open -R "$app"
