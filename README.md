# DoorWatch

문이 조금 움직이거나 문틈에 변화가 보이면 Windows는 일반 창을 최소화하고 Mac은 지정한 데스크탑으로 이동한다. 두 PC에 알림을 보내고 홈 허브는 빨간 경보 화면을 표시한다. 경보가 끝나도 PC 화면은 자동 복귀하지 않는다.

## PC 에이전트 설치

[최신 릴리스](https://github.com/Z3r0c0k3/DoorWatch/releases/latest)에서 운영체제에 맞는 파일을 내려받는다. 비공개 저장소에 접근할 수 있는 GitHub 계정이 필요하다. Windows와 macOS 앱은 경계 제어, PC 연결, 업데이트를 담당한다. 방문 영상 처리와 토스 프론트 연결은 [Proxmox LXC용 Docker 서버](docs/DOCKER.md) 또는 별도로 실행한 Python 서버가 담당한다.

| 환경 | 설치 파일 |
| --- | --- |
| Windows x64 | [DoorWatch-Setup-x64.exe](https://github.com/Z3r0c0k3/DoorWatch/releases/latest/download/DoorWatch-Setup-x64.exe) |
| Apple Silicon Mac | [DoorWatch-macos-arm64.zip](https://github.com/Z3r0c0k3/DoorWatch/releases/latest/download/DoorWatch-macos-arm64.zip) |
| Intel Mac | [DoorWatch-macos-x64.zip](https://github.com/Z3r0c0k3/DoorWatch/releases/latest/download/DoorWatch-macos-x64.zip) |

1. **Windows**에서 설치 프로그램을 실행한다. 현재 사용자 계정의 `%LOCALAPPDATA%\Programs\DoorWatch`에 설치되며 시작 메뉴에 **DoorWatch Agent**가 추가된다. 원하면 바탕 화면 바로 가기도 선택한다. 제거할 때는 Windows 설정의 **앱 → 설치된 앱**을 사용한다. 기존 ZIP 사용자도 설치형으로 전환하려면 이전 프로그램을 종료하고 EXE를 한 번 실행한다. 릴리스의 `DoorWatch-windows-x64.zip`은 앱 내 업데이트 및 기존 배포본과의 호환에 사용한다.
2. **macOS**에서는 ZIP을 풀고 `DoorWatch.app`을 쓰기 가능한 `~/Applications`로 옮겨 실행한다. 자동 교체를 위해 앱 이름과 폴더 구조를 유지한다. Windows Authenticode 인증서와 Apple Developer ID 공증은 적용하지 않았다. macOS 앱은 임시 서명 후 무결성을 검사한다.
3. **PC 연결 → agent.toml 불러오기 → 저장하고 연결**을 누른다. 서버에서 만든 파일을 쓰고 주소의 호스트는 실제 서버의 LAN IP로 지정한다. **경계 제어**에서 모드를 선택하고, 방문 감지 시 실제 전환을 원하면 **이 PC에서 화면 전환과 시스템 알림 사용**을 체크한다.

기존 v0.2.2에서 PC 앱의 서버를 사용했다면 먼저 [서버 이전 절차](docs/DOCKER.md)를 확인한다. PC 에이전트는 서버를 시작하지 않는다. Windows의 `%LOCALAPPDATA%\DoorWatch`와 macOS의 `~/Library/Application Support/DoorWatch`에 있는 기존 설정은 자동으로 지우지 않는다. 카메라 계정과 프론트 키는 서버에만 보관한다.

### 서버 배포

- **Proxmox LXC** · [Compose 파일](compose.yaml)과 [설치·이전 안내](docs/DOCKER.md)를 사용한다. 기본 이미지는 `ghcr.io/z3r0c0k3/doorwatch:latest`이며 Linux amd64 CPU에서 실행한다. 설치 또는 업데이트 후 `docker compose ps`로 상태를 확인한다.
- **Python** · 아래 실제 설치 절차에 따라 서버에만 `vision` 의존성을 설치한다. 토스 프론트 연결 코드는 서버에서 발급한다.

### 앱 업데이트

**업데이트** 탭에서 **업데이트 확인 → 설치하고 다시 시작**을 누른다. **앱 시작 시와 4시간마다 자동으로 확인하고 설치**를 켜면 즉시 한 번 확인한 뒤 정기적으로 확인한다. 설치 중에는 해당 PC에서 잠시 알림을 받을 수 없다. 독립적으로 실행되는 서버와 다른 PC는 계속 동작한다.

- 이미 `gh auth login`을 완료했다면 그 계정을 이용할 수 있다. GitHub CLI가 없다면 [세분화된 토큰 생성 화면](https://github.com/settings/personal-access-tokens/new)에서 이 저장소만 선택하고 **Contents → Read-only** 권한을 부여한다. 앱에서 **토큰 저장**을 누르면 Windows 자격 증명 관리자 또는 macOS 키체인에 보관한다. [GitHub 릴리스 파일 읽기 권한 안내](https://docs.github.com/en/rest/releases/assets#get-a-release-asset)를 참고한다.
- 앱은 내장된 공개 키로 `update.json.sig`를 확인하고, 서명된 `update.json`의 버전·플랫폼·크기·SHA-256을 대조한다. 새 버전만 별도 폴더에서 준비한 뒤 기존 앱을 교체한다. 새 프로세스가 8초 안에 종료되면 이전 앱으로 복구를 시도한다. 복구한 실행에서는 자동 설치를 건너뛴다. 문제가 생기면 설정 폴더의 `update.log`를 확인한다.

### 빌드와 릴리스

[DoorWatch desktop 워크플로](https://github.com/Z3r0c0k3/DoorWatch/actions/workflows/desktop.yml)는 PC 앱 관련 코드가 `main`에 푸시되거나 `main`에서 수동 실행될 때마다 각 플랫폼에서 테스트와 패키징을 진행한다. 압축을 풀고 실제 실행 파일의 `--self-test`까지 통과해야 릴리스를 만든다. 버전 앞 두 자리는 `pyproject.toml`에서, 마지막 자리는 워크플로 실행 번호에서 가져온다. PR은 빌드만 수행한다.

배포 작업에서만 저장소 시크릿 `DOORWATCH_RELEASE_KEY`를 사용한다. 검증 키는 `doorwatch/release_key.py`에 있다. 개인 키를 교체하면 구버전 앱이 새 서명을 확인할 수 없으므로 키 전환 절차를 별도로 준비한다. Android 빌드와 배포는 [Front PORTAL](https://github.com/Z3r0c0k3/front-portal/pull/1)에서 관리한다.

Intel Mac에서 직접 빌드할 때는 Python이 포함한 OpenSSL과 충돌하지 않도록 [cryptography의 정적 링크 안내](https://cryptography.io/en/latest/installation/#building-cryptography-on-macos)를 따른다. Homebrew의 `openssl@3`과 Rust를 설치한 후 첫 동기화 전에 `export OPENSSL_DIR="$(brew --prefix openssl@3)" OPENSSL_STATIC=1`을 실행한다. 이전에 동적 링크로 빌드했다면 `uv cache clean cryptography` 후 `uv sync --reinstall-package cryptography --extra desktop --extra build --frozen`으로 다시 빌드한다.

```sh
uv sync --extra desktop --extra build --frozen
uv run --no-sync python desktop_entry.py
uv run --no-sync python packaging/build.py
```

## 소스 구성과 경계 모드

이 저장소의 `doorwatch/`는 서버와 PC 수신기다. `toss-front/`에는 [Front PORTAL의 fb6cfb7](https://github.com/Z3r0c0k3/front-portal/commit/fb6cfb70f881dac77a47ac9d5b1541c8dc00725a) 전체 소스를 포함했다. 서브모듈을 추가로 내려받을 필요가 없다. 서버용 [NanoDet](https://huggingface.co/opencv/object_detection_nanodet)은 `models/person.onnx`와 [배포 라이선스](models/LICENSE-NanoDet.txt)에 포함되어 있다. Android용 두 모델은 최초 빌드 중 지정된 버전을 내려받아 SHA-256을 확인하고 APK에 넣는다.

<p align="center">
  <img src="docs/front-active.png" width="29%" alt="프론트 경계 활성화 알림">
  <img src="docs/front-away.png" width="29%" alt="프론트 경계 해제 알림">
  <img src="docs/front-alert.png" width="29%" alt="프론트 방문 긴급 알림">
</p>

위 화면은 Android 에뮬레이터에서 테스트 이름과 모의 상태로 확인한 인프라 제어 탭이다.

**PC 경계 제어**는 실사용 서버의 [로컬 화면](http://127.0.0.1:8765/)에서 제공한다. 기본 주소를 바꿨다면 설정한 서버 주소로 접속한다. `agent.toml`의 `token`을 입력하고 **경계**, **해제**, **얼굴 자동**을 선택한다. 실사용과 분리된 8766 데모에서는 바꿀 수 없다. 한 PC에서 선택한 설정은 같은 서버에 연결된 모든 기기에 적용된다.

| 선택 | 동작 |
| --- | --- |
| 경계 | 토스 프론트의 얼굴 인식과 관계없이 방문 경보를 보낸다. 처음 설치했을 때의 기본값이다. |
| 해제 | 활성 경보를 끝내고 화면 전환과 방문 알림을 중지한다. 문짝 추적과 연결 이상 표시는 계속된다. |
| 얼굴 자동 | 등록한 얼굴 한 명이 연속 확인되면 경계를 켜고, 5초 동안 계속 미인식되면 해제한다. 프론트 미연결, 미등록, 카메라 오류, 권한 거부 상태라면 기존 경계 상태를 유지한다. |

수동 선택은 다시 **얼굴 자동**을 고를 때까지 유지한다. 선택한 모드만 `.doorwatch/mode`에 저장한다. 자동 모드로 서버를 재시작하면 새 판정이 들어올 때까지 경계를 켜 둔다. 자동 모드로 직접 전환할 때는 첫 판정까지 직전 경계 상태를 유지한다. 같은 제어를 터미널에서도 할 수 있다.

```sh
uv run --all-extras python -m doorwatch mode status
uv run --all-extras python -m doorwatch mode armed
uv run --all-extras python -m doorwatch mode disarmed
uv run --all-extras python -m doorwatch mode auto
```

## 방문 카메라 감지

**C200E 문틈 구도**는 아래 세 가지 신호를 사용한다.

- **문 움직임** · 왼쪽 아래와 하단 중앙의 노란 선을 따라 문짝의 위치를 측정한다. 문틀과 하단 받침의 여러 경계를 함께 비교해 카메라 흔들림과 반사광의 영향을 줄인다. 1280×720 환산 기준으로 문짝이 여러 지점에서 문틀에 대해 약 2픽셀 이상 일관되게 이동하면 즉시 전환한다. 기준 장면을 유지해 천천히 여는 경우도 누적 이동을 감지한다.
- **문틈 변화** · 머리 일부가 보이는 아래쪽 긴 틈의 가운데부터 오른쪽까지 하늘색 영역 안에서만 물체를 찾는다. 왼쪽 세로 틈과 먼 쪽 출입문은 이 검사에서 제외한다. 주변의 완만한 밝기 변화를 보정한 뒤 이어진 변화 면적이 기준을 넘으면 즉시 전환한다. 머리 모양이나 신원을 식별하지 않으며, 해당 영역을 직접 가로지르는 선명한 그림자나 반사에는 반응할 수 있다.
- **사람 감지** · 별도로 NanoDet이 사람을 연속 2회 확인하면 전환한다. 문 움직임과 문틈 변화는 이 확인을 기다리지 않는다.

모든 전환은 한 경보당 한 번이다. 문 움직임에 이어 사람이 보여도 원래 화면으로 되돌아가지 않는다. 처음 연결할 때와 재연결, 해상도 변경, 감지된 주야간 모드 전환 직후에는 첫 프레임을 새 기준으로 삼는다. 그때부터 이미 보이던 물체가 정지해 있거나 어두워서 배경과 구분되지 않으면 문틈 변화가 잡히지 않을 수 있다.

**문짝 검출과 문틈 자동 조정** · 현재 카메라에서 보이는 문짝을 매 프레임 찾는다. OpenCV로 밝기 경계를 추출하고 RANSAC으로 문짝의 왼쪽과 아래쪽 곡선을 찾아 두 곡선이 만나는 모서리와 문짝 면을 추정한다. 이 구도에 맞춘 형상 검출 방식이다. 사람을 찾는 NanoDet은 별도로 동작한다.

- **민트색**은 문짝으로 추정한 면이다. 문의 위와 오른쪽이 화면 밖으로 이어지며 아래쪽에 고정된 받침이 보이는 구도를 전제로 한다.
- **노란색**은 문짝 외곽선을 따라 만든 움직임 비교 기준선이다. 사진에서 실제 경첩 축은 보이지 않는다. 이전 기준으로 움직임을 판정한 뒤 새 문 위치에 맞춘다. 문을 매번 같은 위치에 닫을 필요가 없고, 1픽셀씩 움직여도 누적 이동을 감지한다.
- **하늘색**은 문짝 모서리부터 화면 오른쪽까지 거리의 26~87% 구간에서 문짝 하단과 받침 사이에 여유를 두고 계산한다. 옆방이 보이는 왼쪽 세로 틈은 검사하지 않는다. 물체만 나타난 경우에는 기준선을 옮기지 않는다.

데모의 픽셀 값은 문짝 아래쪽 가로 구간의 약 56% 지점에서 측정한 틈 높이 추정치다. 1280×720 환산값이며 실제 거리나 닫힘 여부를 나타내지 않는다. 문이 많이 열리거나 틈이 너무 좁거나 경계가 가려지면 **문틈 확인 필요**가 표시될 수 있다. 이때 문짝 기준선과 문틈에 의존하는 감지는 중단되며 경계가 다시 잡히면 자동 재개된다. 사람 감지는 계속된다.

## 카메라 없이 바로 시험하기

[uv](https://docs.astral.sh/uv/getting-started/installation/)가 설치된 컴퓨터에서 이 폴더를 열고 실행한다. Python 3.12를 사용한다.

```sh
uv run python -m doorwatch demo
```

같은 PC에서 [데모 허브](http://127.0.0.1:8766/)를 연다. 별도 터미널에서 다음 명령을 실행한 뒤 작은 문 움직임, 문틈 변화, 사람 감지 중 하나를 골라 **감지 테스트**를 누른다. 데모는 경보 전달을 시험하는 기능이다.

```sh
uv run --extra desktop python -m doorwatch agent --demo
```

허브가 약 4초 동안 빨간색으로 바뀌고 터미널에 전환 및 알림 예정 동작이 한 번 표시된다. 실제 전환을 시험할 때는 미리보기 수신기를 Ctrl+C로 종료하고 아래 명령으로 교체한다. 진행 중인 작업을 먼저 저장하고 Mac은 하단의 단축키를 설정한다.

```sh
uv run --extra desktop python -m doorwatch agent --demo --apply
```

데모는 이 컴퓨터에서만 열린다. 실제 카메라 서버와 포트가 다르며, 실사용 모드에서는 테스트 신호를 받지 않는다. 서버와 수신기는 각각 터미널에서 Ctrl+C로 종료한다.

## 데모에서 실제 카메라로 감지 시험하기

아래 설치 1단계의 `init`과 `model`을 마치고 `server.toml`에 C200E의 RTSP 내부 주소(`source`), 아이디(`rtsp_username`), 비밀번호(`rtsp_password`)를 저장한다. 이 테스트에서는 기본 `host`와 포트를 바꿀 필요가 없다. 이미 다른 데모가 실행 중이면 중지한 후 영상 처리 기능을 포함해 실행한다.

```sh
uv run --extra vision python -m doorwatch demo
```

1. 문을 평소 위치에 두고 [로컬 데모](http://127.0.0.1:8766/)에서 **실제 카메라 테스트**를 누른다. 첫 장면이 기준이 된다. 시작할 때마다 설정을 다시 읽으며, 한 번에 한 탭만 연결된다.
2. **실제 영상** 표시와 새 영상이 보이는지 확인한다. `door_gap`에서는 문을 서로 조금씩 다른 위치에 멈춰 본다. 노란 선이 문짝 가장자리를 따라가고 하늘색 영역이 아래 틈 안에서 넓어지거나 좁아지는지 확인한다. 미리보기는 초당 최대 4장이다. 문 움직임은 원본 영상의 매 프레임에서 검사한다.
3. 내 방문을 그대로 둔 채 옆방 문을 열고 닫아 경보가 없는지 확인한다. 이어서 내 방문을 살짝 움직여 **문 움직임** 경보를 확인한다. 경보가 끝난 뒤에는 문을 움직이지 않고 하늘색 영역에 손을 잠깐 보여 **문틈 변화**를 시험한다. 일반 모드와 야간 모드에서 각각 확인한다.
4. **테스트 중지**를 누르거나 탭을 닫으면 카메라 연결을 종료한다. **카메라 끊김**이 계속되면 중지 후 주소, 계정, 경로를 수정하고 다시 시작한다. 데모 서버는 재시작할 필요가 없다.

이 기능은 로컬 탭에만 영상을 표시한다. PC 화면 전환, 시스템 알림, 다른 탭과 홈 허브에는 영향을 주지 않는다. `agent --demo --apply`로 실행한 수신기에도 실제 영상의 감지 신호는 전달하지 않는다. **감지 테스트** 버튼은 기존처럼 모의 경보를 모든 데모 수신기로 보낸다. 실제 카메라로 PC를 전환하려면 아래의 `serve`와 실사용 수신기를 사용한다.

## 실제 설치

### 1. 켜져 있을 컴퓨터 한 대를 서버로 설정

Windows 데스크톱에서 영상 분석과 PC 수신기를 함께 실행해도 된다. 서버가 절전 모드에 들어가면 모든 기기에서 감지가 중단된다. 새로 내려받은 폴더라면 아래 두 명령을 처음 한 번 실행한다. 설정과 모델이 이미 있는 경우 건너뛴다.

```sh
uv run python -m doorwatch init
uv run --extra vision python -m doorwatch model
```

`init`은 같은 무작위 연결 코드를 가진 `server.toml`과 `agent.toml`을 생성한다. 기존 설정은 유지된다. `model`은 [OpenCV Zoo NanoDet](https://huggingface.co/opencv/object_detection_nanodet) 가중치만 내려받아 크기와 SHA-256을 확인한다. 이후 추론에는 인터넷이 필요 없다. 기존 `door_gap` 설정에서 업그레이드할 때는 발 모델이 필요 없으며 `foot_threshold`는 무시된다. 서버와 각 PC의 수신기를 모두 업데이트하고 재시작한다.

[ipTIME의 C200E 안내](https://iptime.com/support/qna/858191)에 따라 ipTIME CAM 앱 또는 PC의 CAM 검색기로 관리자 페이지에 접속해 **카메라 정보 → RTSP 내부 주소**를 확인한다. [카메라 관리 → RTSP 설정](https://iptime.com/support/faq/7419)에서도 포트와 경로를 확인할 수 있다. 펌웨어 교체는 필요 없다.

`server.toml`에서 다음 항목을 수정한다. `source`에는 아이디와 비밀번호를 제외한 카메라 주소를 넣고 실제 포트와 경로를 그대로 사용한다. 카메라 계정은 아래처럼 별도 항목에 입력한다.

```toml
source = 'rtsp://192.168.0.50:554/PATH_FROM_CAMERA'
rtsp_username = '카메라 아이디'
rtsp_password = '카메라 비밀번호'
host = "192.168.0.20"
port = 8765
```

- 아이디와 비밀번호에 있는 `@`, `#`, `/`, `%` 등은 그대로 입력한다. 프로그램이 연결할 때 자동으로 URL 인코딩한다. 값에 작은따옴표가 있으면 TOML 큰따옴표 문자열을 사용한다. 인증이 필요 없거나 기존 주소에 이미 계정이 포함돼 있으면 두 항목을 모두 비워 둔다.
- 카메라 비밀번호는 `server.toml`에 평문으로 저장되므로 이 파일은 서버에만 둔다. `token`은 PC와 허브 연결용으로 유지한다.
- `192.168.0.50`은 카메라, `192.168.0.20`은 서버 컴퓨터의 예시 주소다. 공유기에서 주소 예약을 권장한다. 같은 PC에서만 쓸 때는 기본 `127.0.0.1`을 유지한다.
- Mac과 허브에서도 쓰려면 서버의 실제 LAN IPv4를 `host`로 지정한다. 같은 컴퓨터의 수신기를 포함한 **모든** 수신기의 `url`에도 이 서버 주소를 쓴다. 방화벽에서 필요한 기기에만 서버 TCP 8765를 허용한다.
- HTTP와 WS에서는 연결 코드와 상태가 평문이다. 신뢰할 수 있는 집 내부망에서만 사용하고 외부 포트포워딩을 열지 않는다. [ipTIME 안내](https://iptime.com/support/faq/23335)에 따라 기존 UPnP 자동 포트 등록도 확인한다. HTTPS 설정은 아래 참조.
- 테스트할 때는 `source`에 로컬 영상 파일 경로를 넣을 수도 있다. 영상 끝에서 연결 끊김을 알리고 1초 뒤 다시 재생한다.

### 2. C200E 구도 확인 후 서버 실행

```sh
uv run --extra vision python -m doorwatch region
uv run --extra vision python -m doorwatch serve
```

`region`은 한 장면만 읽고 카메라 연결을 닫는다. **노란 실선**은 해당 장면에서 측정한 문짝의 위치, **하늘색 점선**은 계산된 아래쪽 틈의 물체 감지 범위다. 카메라가 움직이거나 확대·회전되면 원래 구도로 맞춘다. **초록색 실선**은 AI 사람 감지 영역이다. 필요할 때만 드래그한 뒤 **저장**한다. 취소는 Esc다. 사람 영역의 변경은 문틈 자동 조정에 영향을 주지 않는다. 설정 변경 후 서버를 재시작한다.

**경보 없이 확인하기** · `check`에 같은 구도의 사진 여러 장을 시간순으로 넣으면 첫 사진을 기준으로 이동량과 문틈 변화 면적, 각 사진의 사람 점수를 출력한다. 사진이 한 장이면 이동량을 측정할 수 없다. 파일명을 생략하면 현재 카메라의 첫 장면만 읽는다. 사진을 지정하면 RTSP 설정 전에도 사용할 수 있다. 사진은 변경하지 않는다.

```sh
uv run --extra vision python -m doorwatch region --image "day.png"
uv run --extra vision python -m doorwatch check "closed.png" "slightly-open.png"
```

문을 평소 위치에 두고 시작한 뒤, 실제로 조금씩 열거나 사람이 문틈에 접근할 때 수신기 미리보기에서 원인을 확인한다. 문짝에 가해진 진동, 새로 켠 조명, 외부 그림자에서도 확인한다. 카메라가 단단히 고정되어 있어야 한다. 너무 예민하면 해당 기준을 올리고 반응이 느리면 낮춘다. 픽셀 이동량에 해당하는 실제 거리는 카메라와 문 사이의 거리, 각도에 따라 달라진다.

| 설정 | 기본값 | 의미 |
| --- | --- | --- |
| `layout` | `"door_gap"` | C200E 문틈 구도. `"standard"` 또는 키가 없는 기존 설정에서는 사람만 감지한다 |
| `roi` | `[0.05, 0.075, 1.0, 1.0]` | 사람 감지 범위의 왼쪽, 위, 오른쪽, 아래 비율. 상단 시각 표시를 제외한다 |
| `threshold` | `0.35` | 사람으로 판단하는 최소 점수. 오탐이 많으면 조금씩 높인다 |
| `motion_pixels` | `2.0` | 문짝 상대 이동 기준(1~25px). 1280×720 환산값이며 1로 낮추면 작은 진동에도 민감해진다 |
| `gap_area` | `50` | 문틈에서 밝기가 달라진 연결 영역의 최소 면적(10~10000px²). 낮출수록 작은 물체에 민감해진다 |
| `fps` | `10` | 초당 AI 사람 분석 목표 횟수. 문과 문틈은 디코딩된 매 프레임에서 먼저 확인한다 |
| `hits` | `2` | AI 사람 감지에만 적용하는 연속 횟수 |
| `clear_seconds` | `4` | 마지막 감지 후 추가 신호 없이 이 시간이 지나면 다음 경보를 받을 수 있다 |

### 3. PC마다 수신기 실행

다른 PC에는 소스 배포본을 풀고 서버에서 생성한 **agent.toml만** 별도로 안전하게 옮긴다. 수신기용 PC에서 `init`을 다시 실행하면 다른 연결 코드가 생긴다. `agent.toml`에서 `token`은 원래 값으로 두고 다음 두 항목만 환경에 맞춘다.

```toml
url = "ws://192.168.0.20:8765/ws"
space = 1
```

- **Windows** · 로그인한 일반 사용자 세션에서 실행한다. [Shell.MinimizeAll](https://learn.microsoft.com/en-us/windows/win32/shell/shell-minimizeall)로 일반 창을 최소화한다. 최소화를 거부하는 앱이나 독점 전체 화면은 남을 수 있다. 바탕화면의 파일명과 위젯도 확인한다.
- **Mac** · [Mission Control에서 데스크탑을 두 개 이상 만들고](https://support.apple.com/ko-kr/guide/mac-help/mh14112/mac) 지정한 번호에 보여 줄 화면을 준비한다. 시스템 설정 → 키보드 → 키보드 단축키 → Mission Control에서 ‘데스크탑 1로 전환’을 Control+1로 켠다. `space`가 2이면 Control+2를 쓴다. 최근 사용 순서로 Spaces를 재정렬하는 옵션을 끈다. 수동 단축키가 작동하는지 먼저 확인하고 실행 앱에 요청되는 [손쉬운 사용 및 자동화 권한](https://support.apple.com/ko-kr/guide/mac-help/mchl211c911f/mac)과 알림을 허용한다.

각 컴퓨터에서 아래 명령으로 미리보기 수신기를 실행한다. 문을 살짝 열거나 문틈에 접근해 `door`(문 움직임), `gap`(문틈 변화), `person`(사람) 이후 `clear`가 보이는지 확인한다.

```sh
uv run --extra desktop python -m doorwatch agent
```

Ctrl+C로 미리보기를 종료하고 아래 명령을 계속 실행해 두면 실제 화면 전환과 로컬 배너 알림이 켜진다. PC 한 대당 수신기 하나만 실행한다.

```sh
uv run --extra desktop python -m doorwatch agent --apply
```

**집중 모드, 배너 권한, 게임 전체 화면, 외부 모니터와 여러 Spaces에서 반드시 따로 시험한다.** 화면 전환은 OS 잠금 기능을 제공하지 않는다. 테스트용 창을 열고 방문과 모니터를 동시에 찍어 빠르게 다가올 때도 전환이 먼저 끝나는지 확인한다.

### 4. 토스 프론트 2 얼굴 자동 전환

1. 서버의 `server.toml`에 `owner_name = "사용자"`를 추가하고 따옴표 안을 알림에 사용할 이름으로 바꾼다. 기존 파일에 항목이 있으면 값만 고친다. 이 값은 인증된 기기에만 전달한다.
2. 서버에서 다음 명령으로 전용 연결 코드를 만들고 서버를 시작한다. 이미 켜진 서버는 처음 발급했거나 IP가 바뀌었을 때 재시작한다.

   ```sh
   uv run --all-extras python -m doorwatch front-pair
   uv run --all-extras python -m doorwatch serve
   ```

   카메라와 같은 네트워크에 있는 PC의 사설 IPv4를 자동 선택한다. 선택할 수 없으면 `front-pair --host 192.168.0.20`처럼 실제 서버 주소를 지정한다. 프론트에서 서버 TCP 8767로 접속할 수 있어야 한다. PC 제어용 `host`는 별도다. 같은 주소에서는 다시 실행해도 기존 코드를 표시한다. 주소를 바꾸기 전에 기존 코드로 앱에서 얼굴 정보를 삭제하고 연결을 해제한다.
3. [Front PORTAL 앱과 연결 안내](toss-front/apps/android/DOORWATCH.md)를 따라 **인프라 제어 → DoorWatch**에서 발급한 코드 전체를 붙여 넣고 **연결 → 얼굴 등록**을 선택한다. 카메라 권한을 허용하고 혼자 정면을 바라본다. 이후 변경이나 삭제에는 기존 연결 코드가 필요하다. 이 코드는 인증서 지문과 전용 토큰을 포함하므로 URL로 열거나 메시지로 공유하지 않는다.
4. PC에서 **얼굴 자동**을 선택하고 프론트에서 런처를 화면에 띄워 둔다. 다른 탭에서도 동작한다. PC는 `agent --apply`가 실행 중이어야 시스템 알림이 뜬다. 자동으로 경계가 켜지면 프론트에는 주황색으로 `[경계 활성화] 사용자님 환영합니다.`가 뜬다. PC의 알림 위치와 표시는 Windows 및 macOS의 기본 배너 설정을 따른다. 자동 변경 알림 자체로는 창이 바뀌지 않는다.

얼굴 확인은 기기 안에서 실행한다. 등록 시 일관된 5회 측정값으로 만든 특징 벡터 한 개를 Android Keystore 키로 암호화해 기기 내 백업 제외 영역에 저장한다. 사진, 카메라 영상, 특징 벡터는 전송하지 않는다. 기기가 약 0.9초 간격으로 보내는 등록 여부와 일치 여부만 사용한다. 0.5초 이상 연속 일치해야 경계를 켜며, 3.5초 이상 보고가 없으면 확인을 처음부터 다시 한다. **여러 명, 멀리 있는 얼굴, 가려진 얼굴도 미인식으로 처리해 5초 후 해제될 수 있다.** 사진이나 녹화물로 속이는 것을 막는 생체 진위 판별 기능은 없다. 화면 노출 방지가 특히 중요할 때는 수동 경계를 사용한다.

전용 HTTPS 인증서, 개인 키와 프론트 토큰은 서버의 `.doorwatch/`에만 둔다. 유효 기간은 3년이다. 교체할 때는 기존 코드로 프론트에서 연결을 해제하고 서버를 종료한 뒤 `front.json`, `front.pem`을 안전한 곳으로 옮기고 코드를 새로 발급한다. 프론트 전용 연결에서는 `POST /api/front`만 사용할 수 있다. PC 제어용 코드를 프론트에 넣지 않는다.

### 5. 선택 사항 · 일반 웹 허브

웹 화면은 경계를 바꿀 권한이 있는 신뢰하는 기기에서만 사용한다. 서버 주소가 예시와 같다면 `http://192.168.0.20:8765/`를 열고 `agent.toml`의 `token` 값을 따옴표 없이 입력한다. 코드는 브라우저 탭 세션에 보관한다. **연결 해제**를 누르면 지워진다.

정상은 초록색, 세 종류의 경보는 빨간색, 카메라 또는 서버 연결 이상은 주황색으로 표시한다. 웹 화면을 닫거나 기기가 잠들면 경보를 볼 수 없다. 다른 앱 위에 경보를 띄우거나 기기를 깨우는 동작은 이 버전에 들어 있지 않다.

## 운영과 문제 해결

- **카메라 끊김** · 주소, 인증, RTSP 설정과 TCP 접속을 확인한다. 스트림 오류 시 다시 연결한다. 분석 결과가 6초 이상 멈춰도 끊김으로 표시한다. 영상 처리 자체가 중단됐다는 로그가 뜨면 설정과 모델을 확인한 후 서버를 재시작한다.
- **서버 연결 끊김** · 서버가 켜져 있는지, `host`와 수신기 URL, 방화벽, 게스트 Wi-Fi 격리를 확인한다. 클라이언트가 연결을 재시도한다. 잘못된 연결 코드로 거부되면 파일을 고쳐 수신기를 다시 실행한다.
- **연결 이상** 때 PC에는 연결 이상 알림만 보낸다. 화면이 그대로 남을 수 있다. 서버는 현재 상태만 메모리에 보관한다. 연결이 끊긴 동안 이미 끝난 방문은 재전송하지 않는다.
- **로그와 영상** · 프로그램은 영상, 사진, 음성 파일을 기록하지 않는다. 실사용 허브와 PC에는 상태만 보낸다. 로컬 데모에서 실제 카메라 테스트를 시작한 탭에만 축소된 영상을 전송한다. 서버와 수신기 터미널에 상태 변화 시각이 남고 OS 알림 기록이 남을 수 있다. 카메라 자체 SD 카드 녹화와 외부 서비스 설정은 별도다. 공용 공간은 촬영을 최소화하고 함께 사는 사람과 범위를 정한다.
- **HTTPS/WSS** · 서버 주소가 인증서에 포함되어 있어야 한다. `server.toml`에 `cert_file`과 `key_file`을 함께 지정하고, PC는 `wss://서버주소:8765/ws`, 허브는 `https://서버주소:8765/`로 연결한다. 사설 CA라면 수신기 설정의 `ca_file`에 공개 CA 인증서 파일을 지정하고 허브도 해당 CA를 신뢰하도록 구성한다. TLS 적용 범위는 서버에서 수신기와 허브까지다. 카메라의 일반 RTSP 구간은 별도로 보호해야 한다.

## 직접 만든 허브 앱과 연결하기

실사용 PC API는 `POST /api/mode`에 `Authorization: Bearer <PC 연결 코드>`와 JSON 본문을 보낸다. 조회는 `{}`, 변경은 `{"mode":"armed"}`, `{"mode":"disarmed"}`, `{"mode":"auto"}` 중 하나를 쓴다. 응답과 실사용 WebSocket에는 선택한 `mode`, 실제 경계 여부 `armed`, 프론트의 `front_online`, `registered`, `presence`, 알림 이름 `owner_name`도 포함된다. `mode_event_id`는 실제 경계 상태가 바뀔 때 갱신된다. 첫 연결 시 기존 ID는 기억만 하고 그 이후 새 ID의 `mode_source`가 `auto`일 때 자동 전환 배너를 표시한다.

WebSocket `/ws`에 연결해 5초 안에 `{"token":"연결 코드"}`를 첫 메시지로 보낸다. 인증 실패 종료 코드는 4401이다. 브라우저는 같은 출처에서 접근한다. 서버는 연결 직후와 상태가 바뀔 때, 그리고 약 2초마다 현재 상태를 보낸다.

```json
{"type":"state","status":"person","reason":"door","event_id":"예시ID","last_person_at":1798100000000,"demo":false}
```

`status`는 `starting`, `clear`, `person`, `offline` 중 하나다. 이전 버전과의 호환을 위해 `person`은 모든 활성 경보를 나타낸다. `reason`은 첫 경보의 원인으로 `door`, `gap`, `person`이며 다른 상태에서는 null이다. 같은 `event_id`는 한 번만 처리한다. `last_person_at`은 최근 경보를 시작한 시각(Unix 밀리초)이며 첫 감지 전에는 null이다. 7초 동안 메시지가 없으면 연결 이상으로 표시하고 재접속한다.

## 테스트

```sh
uv run --all-extras python -m unittest discover -v
```

화면 전환과 배너 호출은 모의 객체로 검사한다. 모델이 설치되어 있으면 임시 영상으로 디코딩과 실제 추론도 검사한다.
