## 처음 설치

| 사용 환경 | 내려받을 파일 |
| --- | --- |
| Windows x64 | **`DoorWatch-Setup-x64.exe`** |
| Apple Silicon Mac | `DoorWatch-macos-arm64.zip` |
| Intel Mac | `DoorWatch-macos-x64.zip` |

Windows는 **설치 프로그램**을 실행하고 시작 메뉴에서 **DoorWatch Agent**를 여세요. 기존 ZIP 사용자는 실행 중인 앱을 종료한 후 설치하면 됩니다. `DoorWatch-windows-x64.zip`은 기존 사용자와 앱 내 업데이트용입니다. macOS는 압축을 풀고 `DoorWatch.app`을 사용자 응용 프로그램 폴더에 옮깁니다.

PC 앱은 **에이전트 전용**입니다. 이전 버전에서 로컬 서버를 사용했다면 [Docker 서버 배포 및 이전 안내](https://github.com/Z3r0c0k3/DoorWatch/blob/main/docs/DOCKER.md)를 먼저 확인하세요. **PC 연결**에서 서버가 발급한 `agent.toml`을 불러옵니다. **업데이트** 탭에서 자동 설치를 켤 수 있습니다. GitHub CLI 로그인 또는 해당 저장소를 읽을 수 있는 토큰이 필요합니다.

`update.json`과 `update.json.sig`는 앱이 업데이트 검증에 사용하는 파일입니다. 플랫폼별 코드 서명 인증서 및 Apple 공증은 포함되어 있지 않습니다.
