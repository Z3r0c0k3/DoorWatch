# Front PORTAL 메모 위젯 업데이트 준비

**대상은 Windows x64와 Apple Silicon Mac의 동반 앱 0.8.4입니다.** 기존 데스크톱 0.8.3 사용자는 배포 후 앱 안에서 업데이트할 수 있습니다. 프론트2는 기존 Android 0.8.4(코드 14)를 그대로 사용할 수 있습니다.

## 운영체제별 구현

Windows 11 [위젯 보드](https://learn.microsoft.com/en-us/windows/apps/design/widgets/)에 Win32 공급자를 등록하려면 [패키지 매니페스트](https://learn.microsoft.com/en-us/windows/apps/develop/widgets/widget-provider-manifest)가 필요합니다. Mac은 [WidgetKit 확장](https://developer.apple.com/documentation/widgetkit/creating-a-widget-extension)을 추가하고 [App Groups](https://developer.apple.com/documentation/xcode/configuring-app-groups)로 본체와 데이터를 공유할 수 있습니다.

이번 버전은 두 OS에서 바로 입력하고 창 위치를 조절할 수 있도록 별도의 [Tauri 웹뷰 창](https://docs.rs/tauri/latest/tauri/webview/struct.WebviewWindowBuilder.html)을 사용합니다. Windows 위젯 보드와 macOS 위젯 갤러리에 등록되지 않으며 동반 앱 실행이 필요합니다. [사용법](../apps/desktop/README.md)을 참고하세요.

## 시작과 종료 검증

- Vite는 추적된 `index.html`과 `widget.html`을 모두 빌드합니다. 깨끗한 체크아웃에서 두 파일과 빌드 출력의 JS·CSS 연결을 확인합니다.
- Tauri 창 두 개의 자동 생성을 끄고 데이터베이스, 위젯 설정, 업데이트 상태를 등록합니다. 숨긴 위젯을 먼저 생성한 뒤 메인 창을 엽니다. 위젯 초기화가 지연돼도 메인 창이 열린 직후 **위젯 열기**가 동작해야 합니다. 첫 실행과 표시·숨김 상태에서 재실행할 때 두 창의 첫 명령에 상태 오류가 없어야 합니다.
- 두 창은 네이티브 초기화와 두 페이지의 준비 신호가 도착한 뒤 표시합니다. 메인과 위젯 각각에 생성·신호 지연을 넣어 준비 전 양방향 열기 요청이 거부되는지 확인합니다. 위젯이 열린 상태를 저장한 뒤 메인만, 위젯만, 양쪽 모두 신호를 생략해 봅니다. 네이티브 초기화 후 5초가 지나면 메인 창에 안내가 표시되고 메모를 편집할 수 있어야 합니다.
- 위젯 생성 또는 첫 조회에 실패하면 메인 창을 복구합니다. 위젯은 초기 조회와 준비 신호 외의 명령이 차단되며, 마지막 표시 설정은 유지합니다. 늦은 신호가 도착하거나 다시 정상 실행하면 경고가 사라지고 위젯이 복원돼야 합니다.
- 편집기 등록과 설치 진입은 같은 잠금 안에서 결정합니다. 등록이 성공해야 입력을 허용합니다. 종료 요청을 먼저 차단한 뒤 위젯을 표시하며, 실패하면 메인 창에 안내합니다. 저장 또는 취소 전에는 설치도 계속 차단합니다.
- 실제 창 검증은 별도 앱 ID, 임시 SQLite·설정 경로와 독립 웹뷰 프로필로 실행합니다. 기존 프로필을 복사하지 않습니다. 페어링, 로그인 시 실행 조회와 실제 업데이트 작업은 생략하고 설치 진입 조건만 모의 호출합니다.
- 표시 실패를 재현하려면 **격리된 임시 프로필**에서만 편집 중 위젯을 숨기고 설정 저장을 실패시킵니다. 종료 보류와 메인 창 안내를 확인하고 저장 경로를 복구한 뒤 초안과 고정 표시를 대조합니다. 저장 후 모의 설치 진입과 종료, 재실행 후 내용 복원을 확인합니다.

### 편집 상태 통신 실패 회귀 검사

격리 빌드의 위젯에서만 `widget_editing` 호출을 감쌉니다. 요청을 전달하지 않은 경우, 실제 처리 후 응답을 버린 경우, 4초 안에 응답이 없는 경우를 각각 확인합니다. 같은 조건을 편집 시작, 취소, 저장 성공 후 닫기에 적용합니다.

| 경우 | 확인할 동작 |
| --- | --- |
| 시작 확인 실패 | 본문·고정·체크리스트·단축키 저장을 잠그고 재시도와 취소를 제공합니다. 보호가 확인된 뒤에만 수정할 수 있습니다. |
| 취소 확인 실패 | 본문과 옵션을 유지하고 다시 보호를 요청합니다. 취소 재시도는 메모를 쓰지 않습니다. |
| 저장 후 닫기 확인 실패 | 메모는 한 번만 씁니다. 재시도는 편집 상태만 해제합니다. |
| 쓰기 요청 자체가 전달되지 않음 | 편집 보호와 초안을 유지합니다. 다음 저장 시 쓰기를 재시도합니다. |
| 이전 요청의 지연 도착 | 더 높은 순번으로 처리한 취소나 새 편집 상태가 그대로 유지됩니다. |

## 배포 경계

- 비공개 저장소 [Z3r0c0k3/front-portal](https://github.com/Z3r0c0k3/front-portal)의 대상 브랜치는 `origin/main`입니다. **지금은 로컬 확인까지만 진행합니다.**
- [Build](../.github/workflows/build.yml)는 푸시, PR, 수동 실행으로 시작됩니다. 이 저장소의 `main` 푸시 또는 `main`에서 수동으로 시작한 Build가 성공하면 [Release](../.github/workflows/release.yml)가 자동으로 게시합니다. 검증 단계에서 푸시, 태그 생성, 워크플로 실행, 앱 설치를 하지 마세요.
- 릴리스 태그는 `build-<Build 실행 번호>`입니다. 기준 릴리스는 `build-8`이며 다음 Build 번호가 9일 때만 `build-9`입니다. 다른 브랜치와 PR 빌드도 번호를 사용합니다. 실제 태그는 Release가 Build 커밋에 생성합니다.

## 기존 도구만으로 로컬 검증

별도 테스트 계정이나 격리된 환경에서 저장소 루트를 기준으로 실행합니다. 기존 설치본의 메모, 페어링, 자격 증명은 사용하지 않습니다. 아래 절차는 앱을 실행하거나 설치하지 않습니다. `GITHUB_RUN_NUMBER`를 임의로 설정하지 마세요.

컴파일러, 플랫폼 SDK, Rust 타깃·의존성, Node.js와 `apps/desktop/node_modules`가 준비된 환경에서 외부 다운로드를 차단하고 진행합니다. 도구가 없으면 해당 단계를 미검증으로 기록합니다. `npm ci`, `rustup target add`, 의존성을 다시 설치하는 `build-macos.command`는 사용하지 않습니다.

### Windows x64

이 PC의 GNU 툴체인 기준입니다. NSIS 번들 생성에는 Tauri가 요구하는 버전의 NSIS와 플러그인도 로컬 캐시에 있어야 합니다. Cargo와 npm의 오프라인 설정은 Tauri의 별도 다운로드까지 차단하지 않으므로 외부 네트워크가 차단된 환경에서만 번들 명령을 실행합니다.

```powershell
$ErrorActionPreference = 'Stop'
$env:PATH = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:PATH"
$env:RUSTUP_TOOLCHAIN = 'stable-x86_64-pc-windows-gnu'
$env:CARGO_BUILD_TARGET = 'x86_64-pc-windows-gnu'
$env:CARGO_NET_OFFLINE = 'true'
$env:npm_config_offline = 'true'
$env:RUSTUP_AUTO_INSTALL = '0'
$env:TAURI_CLI_NO_VERSION_CHECK = 'true'
$env:HTTP_PROXY = 'http://127.0.0.1:1'
$env:HTTPS_PROXY = $env:HTTP_PROXY
$env:ALL_PROXY = $env:HTTP_PROXY
$env:NO_PROXY = 'localhost,127.0.0.1'
npm.cmd --prefix apps/desktop run build
if ($LASTEXITCODE) { throw '프런트엔드 빌드 실패' }
cargo test --workspace --locked --offline
if ($LASTEXITCODE) { throw '테스트 실패' }
npm.cmd --prefix apps/desktop run tauri build -- --target x86_64-pc-windows-gnu --bundles nsis -- --locked --offline
if ($LASTEXITCODE) { throw 'NSIS 빌드 실패' }
$exe = 'target/x86_64-pc-windows-gnu/release/bundle/nsis/Front PORTAL_0.8.4_x64-setup.exe'
Get-Item -LiteralPath $exe | Select-Object Name,Length
Get-FileHash -Algorithm SHA256 -LiteralPath $exe
```

### macOS arm64

Apple Silicon Mac에서 Xcode 명령줄 도구와 기본 Rust 타깃 `aarch64-apple-darwin`이 이미 준비된 경우의 절차입니다. 전용 인증서가 없는 개인 테스트용 앱은 로컬에서 임시 서명합니다. Windows에서 수행하는 교차 컴파일 형식 검사만으로 Mac용 앱 생성·실행과 번들 서명 검증을 완료할 수 없습니다.

```bash
set -eu
export CARGO_NET_OFFLINE=true npm_config_offline=true
test "$(uname -m)" = arm64
rustc -vV | grep -qx 'host: aarch64-apple-darwin'
npm --prefix apps/desktop run build
cargo test --workspace --locked --offline
npm --prefix apps/desktop run tauri build -- --target aarch64-apple-darwin --bundles app
app='target/aarch64-apple-darwin/release/bundle/macos/Front PORTAL.app'
test "$(plutil -extract CFBundleShortVersionString raw "$app/Contents/Info.plist")" = 0.8.4
lipo "$app/Contents/MacOS/front-console-desktop" -verify_arch arm64
codesign --force --sign - --timestamp=none "$app"
codesign --verify --deep --strict --verbose=2 "$app"
check="$(mktemp -d)"
ditto -c -k --keepParent "$app" "$check/Front-PORTAL-macOS-arm64.zip"
ditto -x -k "$check/Front-PORTAL-macOS-arm64.zip" "$check/unpacked"
codesign --verify --deep --strict --verbose=2 "$check/unpacked/Front PORTAL.app"
shasum -a 256 "$check/Front-PORTAL-macOS-arm64.zip"
```

## 승인 후 배포 방법

1. 변경 파일과 테스트 결과를 검토합니다. 배포 승인이 나면 승인된 로컬 `main`을 `git push origin main`으로 반영합니다. 이 작업은 자동 게시를 시작합니다. 별도 버전 태그를 만들지 않습니다. 기존 CI는 Windows 설치 파일명에서 두 데스크톱의 버전을 함께 추출하므로 Mac 번들의 `CFBundleShortVersionString`도 0.8.4인지 확인합니다.
2. CI는 Mac 앱 번들을 서명하고 ZIP을 다시 풀어 검사합니다. Apple 서명 설정이 없으면 임시 서명을 사용하며, Developer ID와 공증을 위한 설정은 [배포 안내](RELEASES.md)를 따릅니다. Release는 Android APK를 기존 배포 키로 서명합니다.
3. Release가 `Front-PORTAL-Windows-x64-setup.exe`, `Front-PORTAL-macOS-arm64.zip`, `Front-PORTAL-Android.apk`와 `update.json`, `update.sig`, `SHA256SUMS`를 한 번에 게시합니다. 앱은 Ed25519 서명으로 업데이트 정보의 진위를 확인하고 파일의 이름·크기·SHA-256을 대조합니다. 배포 전 로컬 파일을 앱 내 업데이트로 제공하지 않습니다.
4. 게시 후에는 두 PC의 **연결 설정 → 앱 업데이트 → 새 버전 확인**에서 0.8.4와 대상 플랫폼을 확인합니다. Android 앱은 코드 14가 같아도 기존 CI 설치본보다 빌드 번호가 커지면 업데이트를 표시할 수 있습니다. 메모 위젯에 Android 업데이트는 필수가 아닙니다. 직접 빌드한 데스크톱 앱은 빌드 번호가 0이므로 설치 버전보다 높은 버전만 제안합니다.
