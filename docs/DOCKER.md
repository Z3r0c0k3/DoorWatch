# Proxmox LXC에서 DoorWatch 서버 실행

[compose.yaml](../compose.yaml)은 Linux amd64 CPU에서 C200E 영상을 분석하는 서버 하나를 실행한다. PC 에이전트와 프론트 앱은 이 서버에 연결한다. GPU, 그래픽 장치 전달, Docker 소켓 마운트는 필요 없다.

## 기존 Docker 서버 업데이트

기존 `compose.yaml` 폴더에서 실행한다. 먼저 `./data`를 접근이 제한된 곳에 백업한다. **기존 `server.toml`이 있으면 `init`을 다시 실행하지 않는다.** 이미 공통 로그인을 쓰는 서버는 다음 두 명령으로 업데이트를 마친다.

```bash
docker compose pull
docker compose up -d
```

**프론트 2를 연결했지만 공통 비밀번호가 아직 없는 경우** 아래 명령을 실행한다. 설정에 성공하면 서버를 자동으로 재시작한다. 현재 주소, 인증서, 기존 연결 코드와 얼굴 등록을 유지한다. 비밀번호는 12~128자로 정하고 터미널에 두 번 입력한다. 서버가 출력한 주소와 SHA-256 인증서 지문을 기기에서 대조한다.

```bash
docker compose exec doorwatch python -m doorwatch password && docker compose restart doorwatch
```

`exec`는 실행할 프로그램을 직접 지정해야 한다. `executable file not found in $PATH`가 떴다면 위 명령에서 `python -m doorwatch`를 빠뜨리지 않았는지 확인한다. 이미지와 카메라 설정을 다시 설치할 필요는 없다.

`./data/.doorwatch/front.json`이 없는 서버는 아래 **4. HTTPS와 공통 로그인 설정**으로 진행한다. 기존에 쓰던 IP가 바뀌면 **주소 이전과 인증서 교체**를 먼저 확인한다.

## 1. LXC와 배포 폴더 준비

비특권 LXC를 사용한다면 Proxmox에서 해당 CT의 **Options → Features**에 있는 **Nesting**과 **keyctl**을 확인한다. Docker 실행에 필요한 경우 이 두 기능을 켜고 CT를 재시작한다. [Proxmox CT 설정 문서](https://pve.proxmox.com/pve-docs/chapter-pct.html#pct_options)와 [Proxmox 지원 포럼의 Docker 안내](https://forum.proxmox.com/threads/running-docker-containers-in-proxmox-containers.81660/)를 참고한다. 이 구성에는 특권 CT나 `privileged: true`가 필요 없다.

아래 명령은 **LXC 내부**에서 Docker Engine과 Compose 플러그인을 설치한 뒤 root 권한의 Bash로 실행한다. LXC에 `/opt/doorwatch` 폴더를 만들고 [compose.yaml](../compose.yaml)을 복사한다. 이미 `~/DoorWatch`에서 작업 중이라면 아래 경로 대신 그 폴더를 쓴다. 저장소 전체나 Windows 빌드 결과는 옮길 필요가 없다.

```bash
cd /opt/doorwatch
docker info >/dev/null
docker compose version
umask 077
install -d -m 700 -o 10001 -g 10001 ./data
ip -4 -brief addr
```

`bind source path does not exist` 오류는 `compose.yaml` 옆에 `data` 폴더가 없을 때 발생한다. 위 `install -d` 명령으로 폴더를 먼저 만든다. 같은 위치의 `.env`에 다음 줄을 넣는다. 예시 IP는 PC와 프론트가 직접 접속할 **LXC의 사설 IPv4**로 바꾼다. 해당 주소를 공유기에서 예약해 두면 프론트의 재등록을 줄일 수 있다.

```dotenv
DOORWATCH_LAN_IP=192.168.0.20
```

이 값을 생략하면 [Docker 포트 게시 범위](https://docs.docker.com/engine/network/port-publishing/)가 LXC의 `127.0.0.1`로 제한된다. 홈랩 방화벽에서 PC, 브라우저와 프론트 2에 **TCP 8767**을 허용한다. TCP 8765는 기존 토큰 방식이 필요한 기기에만 허용한다. 서버가 카메라의 RTSP 주소로 접속할 수 있어야 한다. 서버 및 카메라 포트는 인터넷에 개방하지 않는다.

## 2. 공개 이미지 받기

기본 이미지는 `ghcr.io/z3r0c0k3/doorwatch:latest`이다. GitHub 계정이나 패키지 토큰 없이 받을 수 있다.

```bash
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

**기존 Windows 또는 Python 서버를 옮긴다면** 아래 **주소 이전과 인증서 교체**를 확인하고 `init`을 생략한다. `server.toml`의 `host`는 컨테이너 내부에서 수신하는 `"0.0.0.0"`으로 지정한다. 이 주소를 PC, 브라우저, 프론트 2의 서버 주소로 쓰지 않는다.

편집이나 복사 후 컨테이너 계정이 파일을 읽고 모드 변경 내용을 저장할 수 있도록 권한을 맞춘다. 아래 명령은 DoorWatch 전용 `./data` 폴더에만 적용한다.

```bash
chown -R 10001:10001 ./data
chmod -R u=rwX,go= ./data
```

## 4. HTTPS와 공통 로그인 설정

처음 설정할 때 `--host`에는 `.env`에 적은 실제 LXC 사설 IP를 넣는다. 이 주소가 자체 서명 인증서에 포함된다. Compose의 `DOORWATCH_FRONT_BIND=0.0.0.0`은 컨테이너 내부의 수신 주소다.

```bash
docker compose run --rm --no-deps doorwatch password --host 192.168.0.20
docker compose up -d --force-recreate doorwatch
```

터미널에 12~128자 비밀번호를 두 번 입력한다. 명령행 인수나 `.env`에 적지 않는다. 서버가 출력한 로그인 주소와 SHA-256 인증서 지문을 확인한다. 비밀번호와 토큰은 별개이므로 `server.toml`의 `token`을 비밀번호로 바꾸지 않는다.

## 5. 연결 확인과 기기 설정

```bash
docker compose ps
docker compose logs --tail=50 doorwatch
openssl x509 -in ./data/.doorwatch/front.pem -noout -fingerprint -sha256
curl --cacert ./data/.doorwatch/front.pem https://192.168.0.20:8767/api/access
```

`healthy`는 8765의 `/info` 응답만 확인한다. HTTPS는 로그의 `DoorWatch HTTPS 연결 대기 · 포트 8767`과 `/api/access`의 `"enabled": true`로 확인한다. 쿠키 없는 위 요청은 `"signed_in": false`가 정상이다. `openssl`이 출력한 지문은 대소문자와 구분 기호를 제외한 64자리 전체를 기기에서 대조한다. `front.pem`에는 서버 개인 키가 들어 있으므로 외부로 복사하지 않는다.

모든 기기는 `https://192.168.0.20:8767`의 **같은 비밀번호**를 사용한다. 지문이 일치하지 않으면 전송을 중단한다.

- **Windows x64와 Apple Silicon Mac**에서 **PC 연결**에 서버 IP와 비밀번호를 입력하고 **로그인**을 누른다. 지문을 확인한 후에만 전송을 승인한다.
- **브라우저**에서 위 HTTPS 주소를 직접 열고 인증서 정보를 확인한 뒤 비밀번호를 입력한다. HTTP 8765에는 공통 비밀번호를 입력하지 않는다.
- **토스 프론트 2**에서 **인프라 제어 → DoorWatch → 서버 확인**으로 지문을 대조한 후 **지문 확인 후 로그인**을 누른다. [프론트 2 안내](../toss-front/apps/android/DOORWATCH.md)에 따라 얼굴을 등록하고 **얼굴 자동**을 선택한다. Android 앱은 [Front PORTAL 릴리스](https://github.com/Z3r0c0k3/front-portal/releases/latest)에서 받는다. 이미 얼굴 자동 모드를 쓰는 서버에는 프론트 0.10.1의 자동 해제와 관리 인증을 위해 재설정할 항목이 없다.

실제 카메라를 켜고 **경계**를 선택한다. 정상은 초록 Green, 문짝만 움직이면 노랑 Yellow다. Yellow에서 창이 바뀌지 않는지 확인한다. 문틈에 손을 잠깐 보이거나 사람이 감지되면 빨강 Red가 된다. [PC 프로토콜](../README.md#프로토콜)을 켠 기기에서만 설정한 동작을 실행한다. 검정 Black이 계속되면 서버와 카메라의 연결을 점검한다.

## 주소 이전과 인증서 교체

- **같은 IP와 인증서를 유지하는 이전**에서는 기존 서버를 중지하고 `server.toml`을 `./data/`로, 기존 `.doorwatch/`를 `./data/.doorwatch/`로 안전하게 옮긴다. 이 폴더에는 `mode`, `front.json`, `front.pem`과 공통 로그인용 `access.json`, `sessions.json`이 있을 수 있다. 기존 명령줄 수신기용 `agent.toml`이 필요하면 함께 옮긴다. 8765에 별도 TLS를 설정했다면 인증서와 개인 키 경로도 컨테이너에 맞춘다. 권한을 3단계대로 맞추고 공통 로그인 설정이 이미 있으면 `docker compose up -d`만 실행한다.
- **IP가 바뀌거나 기존 인증서를 교체할 때**는 먼저 프론트 2에서 기존 연결의 **관리 잠금 해제 → 얼굴 정보 삭제 → 연결 해제**를 진행한다. 서버를 중지한 후 기존 설정을 안전하게 백업한다. 새 위치에는 `server.toml`과 경계 모드 파일 `.doorwatch/mode`를 옮긴다. 같은 폴더를 재사용한다면 `front.json`, `front.pem`, `access.json`, `sessions.json`을 실행 폴더 밖의 보호된 백업 위치로 옮긴다. `.env`와 파일 권한을 확인하고 4단계부터 진행한다. 이전 IP의 설정이 남아 있으면 `password --host`가 주소 변경을 거부한다. 기기마다 새 지문을 대조해 로그인하고 얼굴을 다시 등록한다.
- **공통 로그인 세션은 90일**, 자체 서명 인증서는 발급일부터 약 3년간 유효하다. 비밀번호를 다시 설정하고 서버를 재시작하면 모든 기존 공통 로그인 세션이 만료된다. 종전의 `server.toml` 토큰과 프론트 전용 코드는 비밀번호 변경으로 폐기되지 않는다.
- **기존 토큰 방식**은 서버와 PC의 `token`이 같아야 한다. PC의 `agent.toml`에 `url = "ws://192.168.0.20:8765/ws"`처럼 LXC 주소를 지정한다. WS에서는 연결 코드가 평문으로 전송된다. TLS를 별도 설정한 서버에서는 유효한 `wss://` 주소와 필요 시 공개 CA 인증서를 쓴다.

## 운영

- `docker stats --no-stream`으로 CPU 사용량을 확인한다. 부하가 높으면 `server.toml`의 `fps`를 낮춰 사람 인식 빈도를 줄인다. 문짝과 문틈은 별도로 매 프레임 검사한다. OpenCV 스레드 수는 기본 2이며 `.env`에서 `DOORWATCH_CV_THREADS=1`처럼 조정할 수 있다.
- `server.toml`을 편집했으면 `docker compose restart doorwatch`를 실행한다. `.env`나 Compose 설정 변경은 `docker compose up -d`로 반영한다.
- 특정 이미지에 고정하려면 `.env`의 `DOORWATCH_IMAGE`에 `ghcr.io/z3r0c0k3/doorwatch@sha256:실제다이제스트`를 지정한다.
- `./data`에는 카메라 계정, 인증 코드, 개인 키와 선택한 경계 모드가 있다. 백업은 접근을 제한하고 이 폴더를 저장소나 이미지에 넣지 않는다.
