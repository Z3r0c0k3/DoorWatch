# Proxmox LXC에서 DoorWatch 서버 실행

[compose.yaml](../compose.yaml)은 CPU에서 C200E 영상을 분석하는 서버 하나를 실행한다. PC 에이전트와 프론트 앱은 이 서버에 연결한다. GPU, 그래픽 장치 전달, Docker 소켓 마운트는 필요 없다.

## 1. LXC와 배포 폴더 준비

비특권 LXC를 사용한다면 Proxmox에서 해당 CT의 **Options → Features**에 있는 **Nesting**과 **keyctl**을 확인한다. Docker 실행에 필요한 경우 이 두 기능을 켜고 CT를 재시작한다. [Proxmox CT 설정 문서](https://pve.proxmox.com/pve-docs/chapter-pct.html#pct_options)와 [Proxmox 지원 포럼의 Docker 안내](https://forum.proxmox.com/threads/running-docker-containers-in-proxmox-containers.81660/)를 참고한다. 이 구성에는 특권 CT나 `privileged: true`가 필요 없다.

아래 명령은 **LXC 내부**에서 Docker Engine과 Compose 플러그인을 설치한 뒤 root 권한의 Bash로 실행한다. 먼저 [compose.yaml](../compose.yaml)만 LXC의 `/opt/doorwatch/compose.yaml`로 복사한다. 저장소 전체나 Windows 빌드 결과는 옮길 필요가 없다.

```bash
cd /opt/doorwatch
docker info >/dev/null
docker compose version
umask 077
install -d -m 700 -o 10001 -g 10001 ./data
ip -4 -brief addr
```

`/opt/doorwatch/.env`에 다음 줄을 넣는다. 예시 IP는 PC와 프론트가 직접 접속할 **LXC의 사설 IPv4**로 바꾼다. 해당 주소를 공유기에서 예약해 두면 프론트의 재등록을 줄일 수 있다.

```dotenv
DOORWATCH_LAN_IP=192.168.0.20
```

이 값을 생략하면 [Docker 포트 게시 범위](https://docs.docker.com/engine/network/port-publishing/)가 LXC의 `127.0.0.1`로 제한된다. PC는 TCP 8765, 토스 프론트 2는 TCP 8767을 사용한다. 홈랩 방화벽에서 필요한 기기에만 허용한다. 서버에서 카메라의 RTSP 주소로 나갈 수 있어야 한다. 카메라 포트를 외부에 개방할 필요는 없다.

## 2. 비공개 이미지 받기

패키지 읽기 권한이 있는 GitHub 계정과 `read:packages` 범위의 [개인용 액세스 토큰(classic)](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry#authenticating-with-a-personal-access-token-classic)을 사용한다. 아래 입력은 터미널에 표시되지 않는다. 토큰을 Compose 파일이나 `.env`에 넣지 않는다.

```bash
read -rp 'GitHub 사용자명: ' gh_user
read -rsp 'GitHub 패키지 읽기 토큰: ' gh_token; echo
printf '%s' "$gh_token" | docker login ghcr.io -u "$gh_user" --password-stdin
unset gh_token gh_user
docker compose config --quiet
docker compose pull
```

## 3. 서버 설정

**새 설치**라면 다음 명령을 한 번 실행한다.

```bash
docker compose run --rm --no-deps doorwatch init
```

`./data/server.toml`에서 아래 항목을 편집한다. 생성된 `token`과 감지 설정은 그대로 유지한다. `source`의 포트와 경로는 카메라 관리 화면의 RTSP 내부 주소에 맞춘다.

```toml
source = 'rtsp://192.168.0.50:554/PATH_FROM_CAMERA'
rtsp_username = '카메라 아이디'
rtsp_password = '카메라 비밀번호'
host = "0.0.0.0"
port = 8765
owner_name = "알림에 표시할 이름"
```

**기존 Windows 서버를 옮긴다면** `init`을 생략한다. 아래 파일을 신뢰하는 경로로 복사하고 `server.toml`의 `host`를 `"0.0.0.0"`으로 변경한다. 기존 서버와 새 서버를 동시에 운영하지 않는다.

| 기존 파일 | LXC 배포 폴더에서의 위치 |
| --- | --- |
| `server.toml`, `agent.toml` | `./data/` |
| `.doorwatch/mode`, `.doorwatch/front.json`, `.doorwatch/front.pem` 중 존재하는 파일 | `./data/.doorwatch/` |
| HTTPS용 인증서와 개인 키를 따로 설정한 경우 | `./data/` 아래로 복사하고 설정의 파일 경로를 조정 |

프론트가 이미 연결되어 있고 서버 IP가 바뀐다면 **새 코드를 만들기 전에** 이전 연결 코드로 앱 관리 잠금을 풀고 얼굴 정보를 삭제한 다음 연결을 해제한다. 기기에서 기존 설정을 관리하려면 이전 코드가 필요하다.

**공통 설정**으로 `./data/agent.toml`의 `url`을 `ws://192.168.0.20:8765/ws`처럼 LXC 주소로 변경한다. WS 연결에서는 인증 코드가 평문으로 전송되므로 신뢰하는 내부망에서만 사용한다. TLS를 사용하려면 서버에 `cert_file`과 `key_file`을 함께 지정하고 PC에서 인증서가 유효한 `wss://` 주소와 필요 시 공개 CA 파일을 사용한다.

편집이나 복사 후 컨테이너 계정이 파일을 읽고 모드 변경 내용을 저장할 수 있도록 권한을 맞춘다. 아래 명령은 DoorWatch 전용 `./data` 폴더에만 적용한다.

```bash
chown -R 10001:10001 ./data
chmod -R u=rwX,go= ./data
```

## 4. 시작하고 기기 연결

토스 프론트 2를 사용한다면 서버 시작 전에 다음 명령으로 연결 코드를 발급한다. `--host`에는 `.env`에 적은 실제 LXC 사설 IP를 넣는다. 이 주소가 인증서에 들어간다. Compose의 `DOORWATCH_FRONT_BIND=0.0.0.0`은 컨테이너 내부의 수신 주소다.

```bash
docker compose run --rm --no-deps doorwatch front-pair --host 192.168.0.20
```

출력은 비밀 연결 코드다. **인프라 제어 → DoorWatch → 연결 코드**에만 입력한다. 홈 허브를 사용하지 않으면 이 단계를 생략한다.

```bash
docker compose up -d
docker compose ps
docker compose logs --tail=50 doorwatch
```

- PC의 **PC 연결 → agent.toml 불러오기**에서 안전하게 옮긴 `agent.toml`을 선택한 뒤 저장한다. PC로 `server.toml`이나 개인 키를 옮기지 않는다.
- `docker compose ps`의 `healthy`는 서버가 HTTP 또는 HTTPS 요청에 응답한다는 뜻이다. PC에서 방문 카메라 연결 상태도 확인한다. 처음에는 실제 화면 전환을 끄고 방문을 움직여 경보가 전달되는지 확인한다.
- 프론트의 **얼굴 등록**을 마치면 PC에서 **얼굴 자동**을 선택한다. 서버 가동 후 처음 코드를 만들었다면 `docker compose restart doorwatch`로 다시 시작한다.

## 5. 운영

- `docker stats --no-stream`으로 CPU 사용량을 확인한다. 부하가 높으면 `server.toml`의 `fps`를 낮춰 사람 인식 빈도를 줄인다. 문짝과 문틈은 별도로 매 프레임 검사한다. OpenCV 스레드 수는 기본 2이며 `.env`에서 `DOORWATCH_CV_THREADS=1`처럼 조정할 수 있다.
- `server.toml`을 편집했으면 `docker compose restart doorwatch`를 실행한다. `.env`나 Compose 설정 변경은 `docker compose up -d`로 반영한다.
- 이미지를 업데이트하려면 `docker compose pull` 후 `docker compose up -d`를 실행한다. 특정 이미지에 고정하려면 `.env`의 `DOORWATCH_IMAGE`에 `ghcr.io/z3r0c0k3/doorwatch@sha256:실제다이제스트`를 지정한다.
- `./data`에는 카메라 계정, 인증 코드, 개인 키와 선택한 경계 모드가 있다. 백업은 접근을 제한하고 이 폴더를 저장소나 이미지에 넣지 않는다.
