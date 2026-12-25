# Mac에서 Front PORTAL 동반 앱 이어 만들기

목표는 **이 Mac에서 실행되는 `Front PORTAL.app`을 만들고, 프론트2와 Windows 데스크톱까지 포함한 동기화를 확인하는 것**입니다. [동반 앱](../apps/desktop/README.md)은 Windows와 macOS가 공유하는 Tauri 2 프로젝트입니다. macOS용 코드가 이미 있으며, 실제 Mac에서 권한·키체인·클립보드·메뉴 막대 동작은 별도 검증이 필요합니다. Android SDK와 홈랩 API 키는 Mac 앱 빌드에 필요하지 않습니다.

## 1. 저장소 열기

Mac에서 [GitHub CLI](https://cli.github.com/)로 비공개 저장소에 접근할 수 있는 계정인지 `gh auth status`로 확인하세요. 로그인하지 않았다면 `gh auth login --hostname github.com --web`을 실행합니다. [처음 복제할 때](https://cli.github.com/manual/gh_repo_clone)는 다음 명령을 사용합니다.

```sh
mkdir -p "$HOME/Developer"
cd "$HOME/Developer"
gh repo clone Z3r0c0k3/front-portal
cd front-portal
git status --short --branch
```

이미 복제했다면 해당 폴더에서 변경 사항과 현재 브랜치를 확인하세요. 로컬 변경이 없는 기본 브랜치에서는 `git pull --ff-only`로 갱신할 수 있습니다. Codex에서 **저장소 루트**를 프로젝트로 열어야 상위 Cargo 워크스페이스와 공용 크레이트까지 같은 세션에서 다룰 수 있습니다.

## 2. Mac의 새 Codex 세션에 붙여 넣을 지시서

```text
이 저장소의 docs/MAC_HANDOFF.md, apps/desktop/README.md, docs/PROTOCOL.md를 먼저 읽어줘.
기존 Tauri 2 동반 앱을 이 Mac의 CPU에 맞게 빌드하고 실행해 줘.
현재 브랜치, 미커밋 변경, Mac 아키텍처와 도구 버전을 확인한 뒤 진행해.
빌드나 테스트가 실패하면 원인을 찾아 Windows와 Android 호환성을 유지하면서 수정하고 다시 검증해.
앱 식별자, 키체인 항목, SQLite 메모, 기존 페어링과 프로토콜 v1을 보존해.
공유 크레이트와 데스크톱 테스트를 실행하고 Front PORTAL.app을 만들어 실제로 열어 봐.
메뉴 막대, 창 복귀, 중복 실행과 오프라인 메모를 확인해.
모니터 세 대가 연결되면 4절에 따라 주 화면 전환도 확인하고 원래 설정을 복원해.
실기기가 연결돼 있고 사용자가 허용한 범위에서만 전용 테스트 데이터로
프론트2·Mac·Windows 메모 동기화, 미디어 키, 클립보드와 Maccy를 검사해.
개인 메모, 클립보드 내용, 페어링 코드와 토큰은 출력하거나 커밋하지 마.
기존 앱을 덮어쓰거나 로그인 시 실행·자동 공유 설정을 임의로 바꾸지 마.
마지막에 변경 파일, 테스트 결과, 앱의 절대 경로, 실제 확인한 기능과 미검증 항목을 알려줘.
```

## 3. 로컬 빌드와 실행

다운로드한 이전 앱에 손상 경고가 표시되면 실행을 중단하고 [서명 확인 절차](RELEASES.md)를 따르세요. 새 빌드 스크립트는 앱 전체에 로컬 서명을 적용하고 검증한 후 Finder에 표시합니다.

[Tauri의 macOS 준비 안내](https://v2.tauri.app/start/prerequisites/)에 따라 Xcode 명령줄 도구와 Rust stable을 준비합니다. Xcode 도구가 없으면 `xcode-select --install`을 실행합니다. 저장소의 워크플로는 Node.js 22를 사용하며, Vite 버전에 맞춰 **22.12 이상인 22.x**와 npm을 권장합니다.

```sh
uname -m
xcrun --find clang
rustc -vV
cargo --version
node --version
npm --version
```

일반적인 Apple Silicon 환경에서는 `uname -m`이 `arm64`, Rust의 host가 `aarch64-apple-darwin`입니다. Intel Mac에서는 각각 `x86_64`, `x86_64-apple-darwin`인지 확인합니다. 아래 명령은 저장소 루트에서 실행합니다.

```sh
cargo test --locked -p front-console-core -p front-console-sync -p front-console-platform
bash apps/desktop/build-macos.command
cargo test --locked -p front-console-desktop
```

[빌드 스크립트](../apps/desktop/build-macos.command)는 `npm ci`로 의존성을 설치하고 [Tauri 앱 번들](https://v2.tauri.app/distribute/macos-application-bundle/)을 만든 뒤 Finder에서 결과를 선택합니다. 데스크톱 테스트는 프런트엔드 결과물과 별개로 키체인 백엔드 설정, 이전 설정 호환성, 모의 클립보드 동기화를 확인합니다.

```sh
app="target/release/bundle/macos/Front PORTAL.app"
file "$app/Contents/MacOS/"*
open "$app"
```

기존 버전이 실행 중이면 메뉴 막대의 **종료**로 먼저 닫으세요. 중복 실행 방지 기능이 있어 이전 창이 열릴 수 있습니다. 개인용으로 설치할 때는 Finder에서 완성된 앱을 **응용 프로그램**으로 복사해 해당 위치의 앱을 실행하세요. 기존 버전 교체 전에는 작업 중인 메모를 보존하세요. 이 빌드 과정에는 배포용 Developer ID 서명과 공증이 없습니다.

개발 중에는 `apps/desktop`에서 `npm run tauri dev`를 사용합니다. 개발 빌드도 같은 앱 식별자를 사용하므로 기존 메모나 설정을 초기화하지 마세요.

## 4. Mac에서 확인할 동작

macOS 15 이상에서 프론트2에 처음 연결할 때 로컬 네트워크 접근 요청이 나타날 수 있습니다. 연결을 허용한 뒤 다시 시도하세요. **시스템 설정 → 개인정보 보호 및 보안 → 로컬 네트워크**에서 Front PORTAL의 설정을 확인할 수 있습니다. 재빌드 때마다 권한을 다시 묻는다면 [Apple의 로컬 네트워크 권한 안내](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)에 따라 빌드 간 코드 서명 ID가 유지되는지 살펴보세요.

| 순서 | 확인 방법 및 기대 결과 |
| --- | --- |
| 오프라인 | 허브 없이 임시 메모를 작성하고 재실행해 남아 있는지 확인합니다. 기존 사용자 메모는 수정하지 않습니다. |
| 페어링 | 같은 LAN 또는 VPN에서 프론트2의 **인프라 제어 → PC 동기화 → 허브 시작**을 누릅니다. Mac의 **연결 설정**에 프론트2 화면의 현재 IP, 인증서 지문과 일회용 코드를 직접 입력합니다. 이미 연결돼 있다면 재페어링 없이 재시작 후에도 연결되는지 확인합니다. |
| 주 화면 | 내장·20인치·32인치 확장 모드에서 [Mac 주 화면](../apps/desktop/README.md) 배치도가 일치하는지 봅니다. Mac 앱에서 내장과 오른쪽을 번갈아 누르고 시스템 설정에서 주 화면과 상대 위치를 확인합니다. 프론트2에서 원격 전환을 허용한 경우 Windows를 미디어 대상으로 둔 채 **PC 동기화** 위젯에서 같은 동작을 검증합니다. 32인치를 직접 지정했을 때 연결이 끊겨도 20인치가 대신 선택되지 않아야 합니다. |
| 메모 | Mac에서 만든 시험 메모를 프론트2와 Windows에서 확인합니다. Windows에서 수정하고 Mac에서 **지금 동기화**로 반영을 확인합니다. 시험 메모만 삭제해 세 기기에서 사라지는지 확인합니다. |
| 미디어 | 프론트2에서 Mac을 선택합니다. 허용된 재생 환경에서 이전·재생/일시정지·다음·음량 조절·음소거를 확인하고 원래 재생 상태와 음량을 복원합니다. 권한 오류가 나면 **개인정보 보호 및 보안 → 손쉬운 사용**에서 실행 중인 앱의 권한을 확인합니다. |
| 클립보드 | 민감한 내용이 없는지 확인한 뒤 두 PC에서 동기화를 허용합니다. 연결 후 새로 복사한 테스트 문자열·PNG·작은 파일을 양방향으로 확인합니다. Maccy는 기록에서 항목을 선택해 시스템 클립보드로 올리는 동작을 확인합니다. 같은 항목을 계속 주고받지 않아야 합니다. |
| 백그라운드 | 자동 동기화가 켜진 상태에서 창을 닫아도 동기화가 계속되고 메뉴 막대의 **Front PORTAL 열기**로 돌아와야 합니다. **종료** 후에는 중지돼야 합니다. 로그인 시 실행은 사용자 선택에 따라 별도로 검증합니다. |

**공유 범위에 주의하세요.** 허브의 최근 클립보드 한 건은 페어링된 모든 PC에서 최대 15분 동안 받을 수 있습니다. 받은 파일과 Maccy 기록은 허브에서 공유를 지워도 남습니다. 앱이 비공개로 표시하지 않은 인증 정보도 공유될 수 있습니다. 테스트가 끝나면 바꾼 설정을 원래대로 복원하세요.

## 5. 문제를 찾을 위치

| 증상 | 먼저 볼 곳 |
| --- | --- |
| 10년 인증서 오류 | Mac 앱을 0.8.2 이상으로 업데이트합니다. 프론트2 인증서 재발급이나 키체인 신뢰 설정 변경은 필요 없습니다. 이미 연결했다면 그대로 동기화하고, 첫 페어링에 실패했다면 프론트2에 표시되는 현재 일회용 코드를 사용합니다. |
| 연결 실패 | [프로토콜](PROTOCOL.md)의 TCP 8443·8444 연결 경로, 두 기기의 날짜와 시각, 프론트2 화면의 현재 지문과 코드 만료 여부를 확인합니다. 환경 변수 `FRONT_HUB_IP`와 `FRONT_HUB_FINGERPRINT`에 프론트2 화면의 주소와 지문을 설정하고 `cargo test --locked -p front-console-sync --test live_hub_tls -- --ignored`로 페어링 없이 TLS 연결을 검사할 수 있습니다. |
| 재시작 후 연결 소실 | [Tauri 진입점](../apps/desktop/src-tauri/src/main.rs)에서 키체인 서비스 `front-console`, [번들 설정](../apps/desktop/src-tauri/tauri.conf.json)에서 식별자 `dev.frontconsole.companion`을 확인합니다. `connection.json`, `notes.sqlite`, `Clipboard/`는 앱 데이터 폴더에 있습니다. |
| 미디어·클립보드 | [미디어 키](../crates/platform/src/media.rs), [NSPasteboard 변경 감지](../crates/platform/src/clipboard/watch.rs), [자동 전송](../apps/desktop/src-tauri/src/portal/automatic.rs)과 [실제 화면](../apps/desktop/src/main.ts)을 확인합니다. |
| 주 화면 | [화면 선택과 허용 설정](../apps/desktop/src-tauri/src/display.rs), [Core Graphics 적용](../crates/platform/src/display/macos.rs), [배치도](../apps/desktop/src/display.ts)를 확인합니다. 모니터 자체의 입력 전환은 별도입니다. |
| 번들 없음 | 빌드의 첫 오류와 Rust host를 확인합니다. `CARGO_TARGET_DIR` 또는 `--target`을 사용했다면 기본 출력 경로가 달라질 수 있습니다. |

## 6. GitHub Actions 결과 활용

[빌드 워크플로](../.github/workflows/build.yml)의 `desktop-macos-arm` 작업은 Apple Silicon용 앱을 `Front-PORTAL-macOS.zip`으로 포장합니다. [GitHub CLI의 아티팩트 다운로드](https://cli.github.com/manual/gh_run_download)를 사용할 때는 **해당 커밋의 Mac 작업이 성공했고 아티팩트가 남아 있는지** 먼저 확인하세요.

```sh
gh run list --workflow build.yml --limit 5 --json databaseId,headSha,conclusion
read -r run_id
gh run download "$run_id" --name Front-PORTAL-macOS-arm64 --dir "target/mac-artifact/$run_id"
```

명령을 한 줄씩 실행합니다. `read -r run_id`가 입력을 기다리면 첫 명령에서 확인한 실행의 숫자 `databaseId`를 입력하고 Enter를 누릅니다. 받은 ZIP은 `target/mac-artifact/` 아래 해당 실행 폴더에서 확인합니다. CI 성공과 별개로 실제 Mac의 키체인, 손쉬운 사용 권한, Maccy, 세 기기 연동 결과는 직접 기록합니다.
