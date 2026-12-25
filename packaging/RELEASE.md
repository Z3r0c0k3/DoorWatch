## 경계 상태와 PC 프로토콜

바람에 문짝만 흔들리면 노란 **Code Yellow**로 표시하고 창을 그대로 둡니다. 문틈에 물체가 보이거나 사람이 감지되면 즉시 빨간 **Code Red**로 바뀌며 PC별 프로토콜을 한 번 실행합니다. 초록 **Code Green**은 정상, 검정 **Code Black**은 서버나 카메라의 연결 확인이 필요한 상태입니다. 경계를 해제하면 중립색으로 표시합니다.

1. 보여 줄 창을 열고 **프로토콜 → 이 PC에서 프로토콜 사용**을 켭니다. **화면 유지**, Windows의 **모든 창 최소화** 또는 Mac의 **데스크탑 이동**, **모니터별 창 배치** 중 하나를 고릅니다. **시스템 알림**도 설정할 수 있습니다.
2. **모니터별 창 배치**에서는 **창 새로고침** 후 제목과 프로세스 ID(PID)를 확인해 최대 3대의 모니터에 서로 다른 창을 지정합니다. 같은 브라우저에서 연 창도 따로 고를 수 있습니다. 이전에 앱 이름만 지정했다면 원하는 창을 다시 선택하세요.
3. 모니터별 **전체화면**과 배치 실패 시 대체 동작을 확인합니다. Windows는 화면 크기에 맞춰 창을 배치하므로 F11과 달리 주소 표시줄 등이 보일 수 있습니다. Mac은 앱이 지원하면 기본 전체 화면을 시도합니다. 여러 화면이 Spaces를 공유하거나 앱이 지원하지 않으면 사용 가능한 영역에 맞춰 키웁니다.
4. **테스트**로 이 PC에서 실제 전환을 확인한 후 **설정 저장**을 누릅니다. 창을 다시 열거나 모니터 연결이 바뀌면 대상을 다시 선택하세요. Mac에서는 손쉬운 사용 및 자동화 권한을 확인하세요. 화면 전환은 OS 잠금 기능을 제공하지 않습니다.

## 서버 업데이트와 공통 로그인

[Docker 설치·이전 안내](https://github.com/Z3r0c0k3/DoorWatch/blob/main/docs/DOCKER.md)에 따라 **서버부터 업데이트**하세요. 공개 이미지 `ghcr.io/z3r0c0k3/doorwatch:latest`는 GitHub 로그인 없이 받을 수 있습니다.

```sh
docker compose pull
docker compose up -d
```

기존 토스 프론트 2와 같은 주소와 인증서를 유지하면서 공통 로그인을 처음 설정할 때만 다음 두 명령을 추가로 실행하세요.

```sh
docker compose exec doorwatch password
docker compose restart doorwatch
```

HTTPS를 **처음 설정하는 서버**에서는 다음 명령을 사용하세요. 예시 IP를 실제 서버 사설 IPv4로 바꿉니다.

```sh
docker compose run --rm --no-deps doorwatch password --host 192.168.0.20
docker compose up -d --force-recreate doorwatch
```

PC의 **PC 연결**, 브라우저, 프론트 2가 같은 서버 주소(예시 `https://192.168.0.20:8767`)와 12~128자 공통 비밀번호를 사용합니다. 비밀번호는 HTTPS에서만 전송하세요. 서버에 표시된 SHA-256 인증서 지문을 기기와 대조한 후 로그인하세요. 기기별 세션은 90일간 유효합니다. 공통 비밀번호를 다시 설정하고 서버를 재시작하면 이전 공통 로그인 세션이 만료됩니다. 기존 `agent.toml`과 프론트 연결 코드도 계속 지원합니다.

토스 프론트 2의 위젯, 경계 제어와 저조도·다각도 얼굴 등록은 [Front PORTAL PR #2](https://github.com/Z3r0c0k3/front-portal/pull/2)에서 확인하세요. Android 정식 앱은 해당 저장소에서 병합 후 별도로 배포합니다.

## PC 에이전트 설치와 업데이트

| 사용 환경 | 내려받을 파일 |
| --- | --- |
| Windows x64 | **`DoorWatch-Setup-x64.exe`** |
| Apple Silicon Mac | `DoorWatch-macos-arm64.zip` |

Windows는 설치 프로그램을 실행하고 시작 메뉴에서 **DoorWatch Agent**를 여세요. 기존 ZIP 사용자는 실행 중인 앱을 종료한 후 설치하면 됩니다. `DoorWatch-windows-x64.zip`은 기존 사용자와 앱 내 업데이트용입니다. macOS는 압축을 풀고 `DoorWatch.app`을 사용자 응용 프로그램 폴더에 옮깁니다. PC 앱은 에이전트 전용입니다.

**업데이트** 탭에서 공개 릴리스를 확인하고 자동 설치를 켤 수 있습니다. GitHub 로그인과 별도 토큰은 필요 없습니다. 앱은 `update.json`과 `update.json.sig`로 업데이트 서명과 파일 무결성을 검증합니다. Windows Authenticode 서명과 Apple 공증은 포함되어 있지 않습니다.
