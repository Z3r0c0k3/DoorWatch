## 처음 설치

| 사용 환경 | 내려받을 파일 |
| --- | --- |
| Windows x64 | `DoorWatch-windows-x64.zip` |
| Apple Silicon Mac | `DoorWatch-macos-arm64.zip` |
| Intel Mac | `DoorWatch-macos-x64.zip` |

압축을 풀고 쓰기 가능한 위치에 앱을 옮기세요. Windows는 **DoorWatch 폴더 전체**를 옮긴 뒤 `DoorWatch.exe`를 실행합니다. macOS는 `DoorWatch.app`을 사용자 응용 프로그램 폴더에 옮깁니다. 카메라 설정과 연결 코드는 앱 안에 넣지 마세요.

**PC 연결**에서 기존 `agent.toml`을 불러오거나 **로컬 서버**에서 설정 파일을 만드세요. **업데이트**에서 GitHub CLI 로그인 또는 해당 비공개 저장소의 읽기 권한을 가진 토큰을 사용해 새 버전을 받을 수 있습니다. 자동 업데이트는 선택 사항입니다.

`update.json`과 `update.json.sig`는 앱이 업데이트 검증에 사용하는 파일입니다. 플랫폼별 코드 서명 인증서 및 Apple 공증은 포함되어 있지 않습니다.
