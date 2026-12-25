# Front PORTAL 설치 파일

비공개 저장소에 로그인한 뒤 [최신 릴리스](https://github.com/Z3r0c0k3/front-portal/releases/latest)에서 받으세요. Mac 앱은 Apple Silicon용이며, 배포용 Developer ID 서명과 공증이 없습니다. 직접 빌드하려면 [Mac 작업 지시서](MAC_HANDOFF.md)를 사용하세요.

| 파일 | 용도 |
| --- | --- |
| `Front-PORTAL-Windows-x64-setup.exe` | Windows x64 설치 프로그램 |
| `Front-PORTAL-macOS-arm64.zip` | 압축을 풀면 나오는 Front PORTAL.app |
| `Front-PORTAL-Android.apk` | 릴리스 전용 키로 서명한 프론트2 앱 |
| `update.json`, `update.sig` | 플랫폼별 빌드 번호·버전·파일 크기·SHA-256과 Ed25519 서명 |
| `SHA256SUMS` | 설치 파일 세 개와 업데이트 정보 두 파일의 SHA-256 해시 |

## 앱에서 업데이트하기

프론트2는 0.8.4부터, Windows x64와 Mac Apple Silicon은 0.8.1부터 지원합니다. 앱이 열려 있을 때 약 6시간마다 확인합니다. 빌드 번호가 더 크면 같은 버전도 업데이트할 수 있습니다. 직접 빌드한 앱은 빌드 번호가 없으므로 버전으로 비교합니다. 사용자가 버튼을 누른 뒤에만 설치합니다.

1. 비공개 저장소에 접근할 계정으로 [GitHub 세분화 토큰](https://github.com/settings/personal-access-tokens/new)에서 **Only select repositories → Z3r0c0k3/front-portal**을 선택합니다. **Repository permissions → Contents → Read-only**만 지정하세요. 만료된 토큰은 교체해야 합니다. 토큰을 채팅이나 공유 클립보드에 넣지 마세요.
2. 프론트2에서 **상단 허브 왼쪽 다운로드 아이콘 → 앱 업데이트**를 열고 토큰을 한 번 입력해 저장합니다. 새 빌드가 생기면 아이콘에 점이 생깁니다. **지금 업데이트**를 누른 뒤 Android에서 요청하는 경우 **이 출처 허용**을 켜고 돌아와 설치를 확인하세요. 허브가 꺼지면 **인프라 제어 → PC 동기화 → 허브 시작**을 누르세요. 이후에는 USB나 PC 실행이 필요 없습니다.
3. PC에서는 **연결 설정 → 앱 업데이트**를 엽니다. GitHub CLI가 표준 위치에 설치돼 있고 `gh auth login`으로 로그인한 상태라면 토큰을 입력하지 않아도 됩니다. 그 외에는 위와 같은 토큰을 등록합니다. 작업을 저장한 후 **지금 설치**를 선택하세요. Windows는 NSIS 설치 프로그램을, Mac은 검증한 앱 번들을 사용합니다.

토큰은 Android Keystore로 암호화하거나 Windows 자격 증명 관리자·macOS 키체인에 저장합니다. 앱에 내장한 공개 키로 업데이트 정보의 서명을 확인하고, 승인한 파일의 크기와 해시를 확인합니다. 프론트2는 패키지 이름·버전·서명 인증서도 확인합니다. GitHub 읽기 권한은 프론트2의 PC 동기화 페어링과 별개입니다.

## Mac에서 손상 경고가 나올 때

0.8.0까지의 ZIP에는 앱 전체의 리소스 서명이 누락될 수 있습니다. 기존 파일을 실행하지 말고 최신 ZIP을 다시 받아 압축을 풀고 검사합니다. ZIP과 해시 목록이 같은 폴더에 있을 때의 예입니다.

```sh
grep '  Front-PORTAL-macOS-arm64.zip$' SHA256SUMS | shasum -a 256 -c -
ditto -x -k Front-PORTAL-macOS-arm64.zip ./portal-check
codesign --verify --deep --strict --verbose=2 "./portal-check/Front PORTAL.app"
```

검증에 실패하면 실행을 중단하세요. 0.8.1부터 CI가 압축 해제 후 번들 전체를 확인합니다. Apple Developer ID 자격 증명이 없으면 임시 서명을 적용하므로 [macOS가 실행을 제한](https://support.apple.com/ko-kr/102445)할 수 있습니다. 이 경우 보안 설정을 끄지 말고 [Mac에서 소스로 직접 빌드](MAC_HANDOFF.md)합니다. 빌드한 앱은 쓰기 가능한 응용 프로그램 폴더에 복사하고 기존 앱을 종료한 뒤 여세요.

배포용 서명과 공증을 사용하려면 관리자가 GitHub Actions secrets에 `APPLE_SIGNING_IDENTITY`(Developer ID Application), `APPLE_CERTIFICATE_BASE64`(개인 키 포함 P12), `APPLE_CERTIFICATE_PASSWORD`, `APPLE_API_KEY_BASE64`(App Store Connect의 p8), `APPLE_API_KEY_ID`, `APPLE_API_ISSUER`를 모두 설정해야 합니다. 일부만 설정하면 게시를 중단합니다.

## 이미 개발용 APK를 설치한 프론트2

이미 릴리스 키로 전환한 기기는 앱 안에서 바로 업데이트할 수 있습니다. 전환용 APK는 기존 개발 키와 릴리스 키로 만든 Android 서명 교체 증명을 포함합니다. Android 13 이상에서 이 파일을 한 번 덮어 설치하면 다음부터 릴리스 키를 사용합니다. 개발 키로만 서명된 예전 앱으로 돌아갈 수 없습니다. Google 직접 연결을 사용한다면 새 인증서의 SHA-1도 [Android OAuth 클라이언트](GOOGLE_OAUTH.md)에 등록하세요.

아래 스크립트는 개발용 키를 계속 사용하는 기기용입니다. 키 교체 없이 이 PC에서 업데이트를 수행합니다.

Android는 기존 앱과 서명이 다른 APK로 덮어쓸 수 없습니다. **기존 앱을 삭제하면 로컬 데이터와 페어링 정보도 사라질 수 있습니다.** 최초 설치에 사용한 Windows PC와 키를 그대로 사용하세요. USB로 프론트2를 연결한 뒤 PowerShell 7에서 저장소 루트를 열고 다음 명령을 실행하세요.

```powershell
pwsh -File tools/release/install-front2.ps1 -VerifyOnly
pwsh -File tools/release/install-front2.ps1
```

첫 명령은 설치 없이 확인만 합니다. 두 번째 명령은 최신 릴리스 APK와 해시 목록을 받아 검증하고, 필요하면 PC의 기존 Android 개발 키로 사본을 다시 서명해 `adb install -r`로 업데이트합니다. 기존 키는 PC 밖으로 전송하지 않습니다. 특정 버전은 `-Tag build-3`처럼 지정할 수 있습니다. 기존 앱의 버전이 더 높거나 서명이 맞지 않으면 중단합니다. 업데이트 후 **인프라 제어 → PC 동기화 → 허브 시작**으로 동기화를 다시 시작하세요.

릴리스 전용 키로 처음 설치한 기기는 이후에도 릴리스 APK를 직접 사용할 수 있습니다. Google 연동에 사용하는 Android OAuth 클라이언트에는 해당 설치본의 서명 지문이 등록되어 있어야 합니다. [OAuth 설정](GOOGLE_OAUTH.md)을 참고하세요.

## 자동 게시와 복구

[Build](../.github/workflows/build.yml)의 `main` 푸시 또는 수동 실행이 성공하면 [Release](../.github/workflows/release.yml)가 같은 실행의 세 결과물을 가져옵니다. 다른 브랜치와 PR은 게시하지 않습니다. 릴리스 태그는 `build-실행번호`이고 해당 빌드 커밋을 가리킵니다. Android와 동반 앱의 버전은 다를 수 있어 릴리스 설명에 각각 표시합니다. APK는 배포 단계에서 서명합니다. Actions 빌드의 서명 전 APK는 설치용이 아닙니다.

게시 전 초안에 여섯 파일을 업로드하고 GitHub에 저장된 각 파일의 SHA-256을 확인합니다. 실패한 경우 원인을 해결하고 원래 Build 실행 ID를 지정해 다시 게시할 수 있습니다. 이미 게시한 같은 태그는 덮어쓰지 않습니다. 업데이트 정보의 전용 서명 키는 `FRONT_PORTAL_UPDATE_SIGNING_KEY`(Ed25519 PKCS#8 DER의 Base64)이며 Android APK 서명 키와 다릅니다.

```sh
gh run list --workflow build.yml --branch main --json databaseId,number,headSha,conclusion
gh workflow run release.yml --ref main -f run_id=여기에_성공한_Build의_databaseId
```

서명 키는 저장소 Actions secrets의 `FRONT_PORTAL_ANDROID_KEYSTORE`(PKCS#12의 Base64, 별칭 `front-portal`)와 `FRONT_PORTAL_ANDROID_PASSWORD`로 관리합니다. 원본 백업과 암호는 별도로 안전하게 보관하세요. 기존 키를 바꾸면 이미 설치된 앱을 같은 방식으로 업데이트하기 어렵습니다.
