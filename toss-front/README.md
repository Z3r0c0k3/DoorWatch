# Front PORTAL

토스 프론트2를 홈 런처 겸 동기화 허브로 사용해 MacBook과 Windows 데스크톱을 연결하고 Proxmox VE와 OPNsense를 관리하는 개인 프로젝트입니다. Android 앱은 Kotlin/Compose, PC 동반 앱은 Rust/Tauri/TypeScript로 작성했습니다.

**Mac에서 이어서 작업할 때는 [macOS 작업 지시서](docs/MAC_HANDOFF.md)를 먼저 열어 주세요.** 2절에 새 Codex 세션에 붙여 넣을 요청문이 있습니다. Windows와 macOS는 `apps/desktop`과 `crates`를 공유하며, Mac 앱 빌드에는 Android SDK나 개인 API 키가 필요 없습니다.

**[최신 릴리스 다운로드](https://github.com/Z3r0c0k3/front-portal/releases/latest)** · [프론트2 기존 설치본 업데이트 및 자동 배포 안내](docs/RELEASES.md)

`main`의 세 플랫폼 빌드가 모두 성공하면 설치 파일과 서명된 업데이트 정보를 [Releases](https://github.com/Z3r0c0k3/front-portal/releases)에 함께 게시합니다. 프론트2 0.8.4부터 상단 허브 왼쪽 다운로드 버튼에서, Windows·Mac 0.8.1부터 **연결 설정 → 앱 업데이트**에서 새 빌드를 설치할 수 있습니다. [비공개 저장소 연결과 Mac 실행 안내](docs/RELEASES.md)를 확인하세요.

저장소에는 앱 실행에 필요한 가공된 모델과 음성이 포함됩니다. 원본 모델·녹음, 인증 정보, 기기 백업 및 로컬 빌드 결과물은 제외했습니다.

## 프론트2 화면 사용법

Android 0.8.4는 처음 실행할 때 시스템 테마를 따릅니다. 화면 위쪽 허브와 연필 사이의 아이콘을 누르면 **라이트**, **다크**, **시스템 설정** 중 하나를 고를 수 있습니다. 선택은 즉시 적용되며 앱을 다시 열어도 유지됩니다.

잠금 해제 후 Front PORTAL이 표시되는 동안 화면을 켜 둡니다. **화면 테마 → 런처 화면 켜짐 유지**에서 바꿀 수 있습니다. 전원 버튼으로 잠글 수 있고 다른 앱을 열면 해당 앱과 시스템의 화면 꺼짐 설정을 따릅니다.

| 라이트 | 다크 |
| --- | --- |
| ![라이트 홈](docs/screenshots/ellen-light.png) | ![다크 홈](docs/screenshots/ellen-home.png) |

[테마 선택 화면](docs/screenshots/theme-picker.png) · [가로 화면](docs/screenshots/home-landscape.png)

| 동작 | 방법 |
| --- | --- |
| 페이지 전환 | 좌우로 쓸거나 아래 탭 또는 위치 점을 누릅니다. |
| 기본 페이지와 순서 변경 | 왼쪽 위 페이지 이름을 누릅니다. |
| 3D 피규어 교체 | 엘렌 조 또는 내 모델은 카드 오른쪽 위 **⋯ → 피규어 설정**에서 바꿉니다. 우주곰과 아기 여우는 카드를 눌러 바로 설정을 엽니다. |
| 위젯 편집 | 위젯을 길게 누르거나 연필을 누릅니다. 이동·크기 변경·추가 시 겹치면 주변 위젯이 빈자리로 밀립니다. 배치할 수 없으면 기존 위치가 유지됩니다. |
| 위젯 추가 | 종류와 크기를 고른 뒤 4×5 미리보기에서 원하는 자리를 누릅니다. 도구 탭에서는 설치한 앱의 1×1 바로가기도 추가할 수 있습니다. |
| PC 연결 확인 | 홈의 PC 연결 카드를 누르면 동기화 허브가 열립니다. |
| 메모 고정 | 고정 메모가 비어 있을 때 카드를 누르면 고정 옵션이 켜진 새 메모가 열립니다. |

## 날씨와 일정, 앱 바로가기

| 사용 위치 | 동작 |
| --- | --- |
| [홈 시계](docs/screenshots/clock-weather.png) | 기상청 예보로 기온, 하늘 상태와 오늘 남은 시간의 날씨를 요약합니다. [시계를 눌러](docs/screenshots/weather-region.png) 지역을 선택하거나 국내 지명을 검색하고 최저·최고 기온과 강수 확률을 확인합니다. |
| [일정 → 캘린더](docs/screenshots/schedule-connect.png) | 기기에 동기화된 일정만 보거나 Google 계정을 두 개까지 연결합니다. Google 직접 연결에는 [최초 OAuth 설정](docs/GOOGLE_OAUTH.md)이 필요합니다. |
| [일정 → 월간 달력](docs/screenshots/schedule-local.png) | 날짜를 누르면 해당 날짜의 일정이 보입니다. 일정 카드에서 이번 달과 다음 달을 오갈 수 있습니다. 홈의 다음 일정 카드를 누르면 해당 날짜로 이동합니다. |
| [일정 → 할 일](docs/screenshots/schedule-tab.png) | Google Tasks에서 미완료 항목을 읽습니다. 기존 메모 체크리스트의 내용은 최근 메모와 고정 메모에 남아 있고 Google로 전송하지 않습니다. |
| [도구 → 설치 앱](docs/screenshots/tools-shortcut.png) | **도구에 앱 바로가기 추가**를 누르고 앱을 선택합니다. **편집 → 위젯 추가 → 앱 바로가기**에서도 1×1 크기로 등록합니다. 바로가기를 삭제해도 설치된 앱은 유지됩니다. |

기상청으로 전환하면 첫 지역은 **경기도 용인시청**(처인구 삼가동, 격자 X 63 · Y 120)입니다. ‘용인’, ‘용인시’, ‘용인시청’과 구·읍·면·동 이름을 기기에서 검색합니다. 이후에는 직접 고른 지역을 유지합니다. GPS 권한은 필요 없습니다.

- 기본값은 [기상청 날씨누리](https://www.weather.go.kr/w/index.do)입니다. 공개 화면의 현재 기온과 시간별 예보를 조회하며, 화면의 데이터 형식이 바뀌면 업데이트가 필요할 수 있습니다.
- 정식 OpenAPI는 [공공데이터포털 기상청 단기예보 조회서비스](https://www.data.go.kr/data/15084084/openapi.do)에서 **활용신청** 후 발급받은 일반 인증키를 사용합니다. 프론트2에서 **홈 시계 → OpenAPI 인증키 등록 → 확인 후 저장**을 누릅니다. 인코딩된 키와 디코딩된 키를 모두 허용합니다. 실제 기상청 조회에 성공한 키만 기기에 암호화해 보관합니다.
- 키가 등록되면 초단기실황과 단기예보를 우선 조회합니다. API 장애 시 날씨누리로 전환합니다. 연결되지 않으면 오늘 조회한 6시간 이내 예보만 저장된 값이라고 표시합니다. 런처를 보는 동안 30분마다 갱신합니다.
- 지역 자료는 기상청 단기예보 조회서비스의 2610 격자·경위도 자료(공공누리 제1유형)를 앱에서 검색할 수 있도록 변환했습니다. 날씨누리에는 선택한 지점의 행정구역 코드와 좌표를, OpenAPI에는 해당 격자 좌표와 인증키를 보냅니다. 검색어는 전송하지 않습니다.

## 디지털 피규어

홈에서 엘렌 조나 **내 모델**을 짧게 누르면 대사와 동작이 무작위로 바뀝니다. 엘렌 조는 인사, 궁금해하기, 깜짝 놀라기, 응원 네 가지 동작과 대사 12개가 있습니다. 바로 앞 동작은 건너뛰고 3.2초 뒤에 시간대별 동작으로 돌아옵니다.

카드 오른쪽 위 **⋯**로 전용 화면을 엽니다. 기본 탭 목록에는 표시되지 않습니다. 뒤로 가면 원래 페이지로 돌아옵니다.

[프론트2 화면](docs/screenshots/studio-front2.png) · [터치 반응](docs/screenshots/studio-reply.png) · [가로 화면](docs/screenshots/studio-landscape.png)

| 동작 | 방법 |
| --- | --- |
| 둘러보기 | 한 손가락으로 좌우 360도, 위아래 각각 90도까지 돌립니다. 아래로 끌면 위에서, 위로 끌면 아래에서 봅니다. 대각선으로 돌릴 수 있고 화면 오른쪽 위에 기울인 각도가 표시됩니다. |
| 확대·축소 | 두 손가락으로 벌리거나 오므립니다. 돋보기 버튼으로도 확대할 수 있습니다. |
| 자동 회전 | 버튼으로 회전을 시작하고 멈춥니다. 직접 드래그하면 자동 회전이 멈춥니다. |
| 정면 | 회전을 멈추고 가로·세로 각도와 크기를 초기화합니다. |
| 말 걸기 | 피규어 또는 말 걸기 버튼을 누릅니다. |

직접 넣은 GLB의 애니메이션 이름이 `hello`, `curious`, `surprise`, `cheer`라면 해당 동작을 우선 재생합니다. 다른 이름의 동작은 시간대 기본 동작과 구분해 배정합니다. 정적 모델도 전체가 기울거나 가볍게 튀면서 반응합니다.

### 엘렌 보이스

엘렌을 가볍게 누르거나 디지털 피규어 화면에서 **말 걸기**를 누르면 표시된 대사를 읽습니다. 연속으로 누르면 이전 음성이 멈춥니다. 홈을 열거나, 시간이 바뀌거나, 피규어를 회전하고 확대할 때는 무음입니다. 음량은 기기의 미디어 음량을 따릅니다.

- **홈 → 피규어 카드의 ⋯ → 피규어 설정 → 엘렌 보이스**에서 재생 여부를 바꾸고 **적용하기**를 누릅니다. 기본값은 켜짐입니다.
- **대사별 음성 · 미리 듣기 및 교체**에서 인사, 궁금할 때, 놀랐을 때, 응원 대사를 눌러 개별 음성을 확인합니다. [기본 음성 12개 이어 듣기](docs/audio/figure-ko-preview.wav)
- **교체**를 누르면 음성에 맞춘 자막을 16자까지 입력할 수 있습니다. 비워 두면 원래 자막을 사용합니다. **음성 선택**으로 기기에서 재생할 수 있는 음성 파일(예: MP3, M4A, WAV)을 고르세요. 3.2초 이내, 최대 2MiB까지 지원합니다. 유효한 파일을 고르면 앱 전용 공간에 복사한 사본과 자막이 즉시 저장됩니다. **복원**으로 해당 대사만 기본값으로 되돌릴 수 있습니다.

Android 0.8.2의 기본 음성은 제공받은 `Ellen-Joe-KR-v1.mp3`에서 상호작용 대사 12개를 분리해 음량을 맞췄습니다. 음성과 자막 모두 한국어입니다. [대사별 WAV 묶음](docs/audio/ellen-kr-v1-clips.zip)과 [앱에 포함된 Ogg Vorbis 파일](apps/android/app/src/main/assets/voices/ellen)을 확인할 수 있습니다. 인터넷 연결이나 별도 TTS 엔진은 필요 없습니다. 이전에 직접 교체한 음성은 유지되며 **복원**을 누르면 해당 대사에 새 기본 음성이 적용됩니다.

## 기본 피규어와 구도

처음에는 엘렌 조를 상반신 구도로 표시합니다. **피규어 설정**에서 **상반신**과 **전신** 중 하나를 고르고 **적용하기**를 누르세요. 시간대 버튼은 미리보기 전용입니다. 홈에서는 1분마다 현지 시각을 확인해 대사와 자세를 자동으로 바꿉니다.

[새벽 홈](docs/screenshots/ellen-home.png) · [아침 인사](docs/screenshots/ellen-morning.png) · [밤 인사](docs/screenshots/ellen-night.png) · [전신 구도](docs/screenshots/ellen-full.png)

원본 파일은 사용자가 제공한 Someone의 [ellen joe v3 (maid) ZZZ SFM](https://sketchfab.com/3d-models/ellen-joe-v3-maid-zzz-sfm-0ecb3d69e0fe428ba78973ce03a81aef)입니다. 원본 메타데이터에 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)으로 표시되어 있습니다. 앱용 사본에 눈 깜빡임, 관절 애니메이션과 의상 안감을 추가하고 단위, 가림 레이어와 스킨의 관절 목록을 조정했습니다. [변환 스크립트](tools/figures/ellen.py)를 사용하며 원본 GLB는 그대로 보존합니다.

## 내 3D 모델 불러오기

프론트2의 파일 선택기에서 **내 모델**로 GLB 파일을 고르세요. 앱은 적용한 모델 한 개를 내부 저장소에 복사합니다. 다른 파일을 미리 보거나 취소해도 기존 모델은 유지됩니다. 이 설정은 모든 캐릭터 위젯에 공통으로 적용됩니다.

GLB 2.0 단일 파일을 지원합니다. 16MiB 이하, 정점 100만 개 이하로 내보내세요. 텍스처는 파일 안에 PNG 또는 JPEG로 포함하고 각 변 4096픽셀 이하로 맞추세요. Draco와 Meshopt 압축은 꺼 주세요. 정면이 +Z, 위가 +Y인 모델을 권장합니다.

| 기기 현지 시각 | 권장 애니메이션 이름 | 미리보기 |
| --- | --- | --- |
| 00시~06시 | `dawn` | [조금 더 잘까요?](docs/screenshots/figure-dawn.png) |
| 06시~11시 | `morning` | [좋은 아침이에요!](docs/screenshots/figure-morning.png) |
| 11시~14시 | `lunch` | [점심 맛있게 먹어요](docs/screenshots/figure-lunch.png) |
| 14시~17시 | `afternoon` | [쭉 기지개 켜 봐요](docs/screenshots/figure-afternoon.png) |
| 17시~20시 | `evening` | [오늘도 수고했어요](docs/screenshots/figure-evening.png) |
| 20시~24시 | `night` | [편안한 밤 보내세요](docs/screenshots/figure-night.png) |

이름이 일치하는 동작이 없으면 파일 안의 애니메이션 순서대로 배정하고 부족하면 반복합니다. 정적 모델은 시간대마다 몸 전체의 기울기와 움직임이 바뀝니다. 표정과 관절별 동작은 파일에 포함해야 합니다.

## 인프라 제어와 도구

| [인프라 제어](docs/screenshots/portal-connected.png) | 왼쪽 2×2 | 오른쪽 2×2 |
| --- | --- | --- |
| 위 | PC 동기화와 대상 선택 | 클립보드 전송 상태와 공유 삭제 |
| 아래 | 이전 곡, 재생·일시 정지, 다음 곡, 음량 감소, 음소거, 음량 증가 | 홈랩 |

### DoorWatch

**인프라 제어 → DoorWatch**에서 방문 카메라와 경계 상태를 확인하고, 프론트2 카메라에 본인의 얼굴을 등록할 수 있습니다. [서버 연결과 얼굴 등록 안내](apps/android/DOORWATCH.md)를 참고하세요.

### 홈랩

**인프라 제어 → 홈랩 → 연결 설정**에서 프론트2와 각 서버를 직접 연결합니다. PC 동반 앱이 꺼져 있어도 사용할 수 있습니다. [연결 방법과 기능별 권한](docs/HOMELAB.md)을 참고하세요.

- **Proxmox VE**에서 VM·CT 상태를 확인하고 전원과 CPU·메모리를 관리합니다. 콘솔은 기기 브라우저에서 별도로 로그인해 엽니다.
- **OPNsense**에서 WAN과 게이트웨이 상태, 방화벽 로그를 확인하고 Dnsmasq의 IPv4 주소를 예약합니다. Destination NAT 규칙 관리는 CE 26.1 이상에서 지원합니다.

[홈랩 개요](docs/screenshots/lab-overview.png) · [VM·CT](docs/screenshots/lab-guests.png) · [회선 상태](docs/screenshots/lab-wan.png) · [포트포워딩](docs/screenshots/lab-nat.png) · [DHCP](docs/screenshots/lab-reserved.png) · [방화벽 로그](docs/screenshots/lab-logs.png) 화면은 모의 서버 데이터로 촬영했습니다.

### Mac 주 화면 전환

1. Mac 앱 0.8.0의 **인프라 제어 → Mac 주 화면**에서 화면 배치를 확인합니다. 내장 → 20인치 → 32인치 순으로 확장된 경우 **오른쪽 모니터**는 32인치입니다. 바로 옆에 두 대가 연결되어 있어도 macOS의 화면 배치가 실제 책상과 같아야 합니다.
2. Mac과 프론트2를 페어링하고 Mac에서 **프론트2에서 전환 허용**을 켭니다. Mac 앱 안에서는 페어링 없이도 주 화면을 바꿀 수 있습니다.
3. 프론트2의 **인프라 제어 → PC 동기화 → Mac 주 화면**에서 Windows로 게임할 때는 **내장**, Mac으로 작업할 때는 **오른쪽**을 누릅니다. 미디어 제어 대상은 Windows로 유지할 수 있습니다. Mac이 한 대이고 위젯에 공간이 충분하면 카드에서 바로 전환할 수 있습니다.

모니터의 HDMI·DP 입력은 그대로입니다. macOS 주 화면만 현재 로그인 세션에서 변경하며, 가운데 화면을 끄거나 이미 열린 창을 일괄 이동하지 않습니다. 32인치가 자주 끊기는 환경에서는 [오른쪽 버튼 대상을 지정](apps/desktop/README.md)해 두세요.

### PC 미디어 제어와 클립보드 동기화

**PC 동기화**에서 허브를 시작하고 두 컴퓨터를 각각 페어링합니다. PC에서 Front PORTAL을 실행해 두세요. **연결 설정**에서 기기 이름을 정할 수 있습니다. 프론트2에서 제어할 기기를 고르고 미디어 키를 누릅니다. PC에서는 **인프라 제어 → 미디어 및 볼륨 제어**로 수신을 끌 수 있습니다. Mac에서는 시스템 설정의 **개인정보 보호 및 보안 → 손쉬운 사용**에서 앱에 권한을 부여해야 할 수 있습니다.

1. Windows와 Mac에서 동반 앱 0.7.1의 **인프라 제어 → 공유 클립보드 → 자동 동기화**를 각각 한 번 켭니다. 기존 Android 0.7.0 허브를 사용할 수 있습니다.
2. 한쪽에서 텍스트·이미지·일반 파일을 복사하면 상대 PC의 현재 클립보드가 바뀝니다. 다른 쪽에서 붙여 넣습니다. Maccy에서 선택해 현재 클립보드에 올린 항목도 공유할 수 있습니다. Maccy 기록 전체를 조회하지 않습니다.
3. 스위치를 켜면 창을 닫아도 트레이나 메뉴 막대에서 동작합니다. 로그인 후 자동 실행은 **연결 설정 → 로그인 시 실행**에서 선택하세요. 스위치를 끄거나 트레이 메뉴에서 **종료**하면 자동 동기화가 멈춥니다.

첫 연결·재연결 당시의 항목은 자동으로 전송하거나 덮어쓰지 않습니다. 이때는 **내 클립보드 보내기**와 **클립보드 가져오기**를 사용할 수 있습니다. 연결을 해제하거나 새로 페어링하면 자동 동기화가 꺼집니다.

페어링한 모든 PC가 최신 항목을 받을 수 있습니다. 비공개·일시적 항목으로 표시된 데이터는 자동 전송에서 제외합니다. 보호 표시가 없는 비밀번호 등은 공유될 수 있으므로 필요할 때는 스위치를 꺼 두세요.

전송 상한은 16개, 합계 32 MiB입니다. 폴더는 압축한 뒤 파일로 보내세요. 허브는 메모리에서만 전송 데이터를 보관하며 **공유 지우기**, 만료 또는 허브 종료 시 비웁니다. 이미 받은 파일은 붙여넣기와 Maccy 기록 사용을 위해 수신 PC의 앱 데이터 폴더(`dev.frontconsole.companion/Clipboard`)에 남습니다. 현재 클립보드와 기록에서 더 이상 사용하지 않는 파일만 정리하세요.

[도구 탭](docs/screenshots/portal-tools.png)의 [NetHunter](https://store.nethunter.com/packages/com.offsec.nethunter/)와 [NetHunter Terminal](https://store.nethunter.com/packages/com.offsec.nhterm/)은 설치된 앱의 런처 화면을 엽니다. 미설치 시 안내를 표시합니다. NetHunter 아이콘은 [Kali 공식 드래곤](https://www.kali.org/images/kali-dragon-icon.svg)을 Android 벡터 리소스로 옮겼습니다.

## 현재 구현 범위

- Android: 5개 페이지를 좌우 스와이프, 위젯 추가·삭제·이동·크기 변경, Room 메모, DataStore 홈 페이지 설정, 설치 앱 실행, HOME 인텐트 등록.
- 메모 허브: Android 앱이 열린 동안 수동으로 시작하는 LAN 서버. TLS 인증서 지문과 일회용 코드로 PC를 페어링하고, 변경 ID·revision·tombstone·충돌 사본을 교환합니다.
- PC: Tauri 메모 UI, SQLite 오프라인 저장, 30초 재연결 시도, Windows 자격 증명 관리자/macOS 키체인에 토큰 저장, 트레이/메뉴 막대, 로그인 시 실행 설정. Windows 앱은 실제 프론트2와 페어링·양방향 메모 동기화를 확인했습니다. 트레이의 수동 조작과 macOS 빌드는 아직 검증하지 않았습니다.
- Google 일정과 할 일은 Android에서 읽기 전용으로 연결합니다. 일정 연동과 홈랩 관리 화면은 프론트2에서 사용할 수 있습니다.

## Android 빌드

JDK 17, Android SDK Platform 36과 Build Tools 35 이상이 필요합니다. `JAVA_HOME`과 `ANDROID_HOME`을 설정한 뒤:

```powershell
cd apps/android
.\gradlew.bat :app:assembleDebug
```

macOS/Linux에서는 `./gradlew :app:assembleDebug`를 사용합니다. APK는 `apps/android/app/build-output/outputs/apk/debug/app-debug.apk`에 생성됩니다. Front PORTAL은 기존 Android 패키지 ID를 유지합니다. 동일 서명으로 업데이트하면 기존 홈 앱 지정과 데이터가 유지됩니다. **설정 → 앱 → 기본 앱 → 홈 앱**에서 Launcher3로 되돌릴 수 있습니다. [앱 아이콘](docs/screenshots/android-icon.png)은 [토스 브랜드 리소스 센터](https://brand.toss.im/)의 이미지를 사용합니다. 개인용 프로젝트입니다.

## PC 빌드

Rust stable, Node.js, 플랫폼별 [Tauri 선행 도구](https://v2.tauri.app/start/prerequisites/)가 필요합니다. Windows는 WebView2와 Visual C++ Build Tools, macOS는 Xcode Command Line Tools를 사용합니다.

```powershell
cd apps/desktop
npm ci
npm run build
npm run tauri build
```

Rust 코어 테스트는 저장소 루트에서 `cargo test -p front-console-core -p front-console-sync --locked`로 실행합니다. `Cargo.lock`, `apps/desktop/package-lock.json`, Android Gradle 의존성 잠금 파일을 버전 고정에 사용합니다.

Windows의 기본 NSIS 설치 파일은 `target/release/bundle/nsis/`에 생성됩니다. 별도 타깃을 지정하면 `target/<타깃>/release/bundle/nsis/`에 생성됩니다. 기존 Front Console을 종료한 후 설치하세요. 제품명이 바뀌어 기존 설치와 시작 프로그램 항목이 별도로 남을 수 있습니다. 앱 데이터 경로와 자격 증명 이름은 유지하므로 두 버전을 동시에 실행하지 마세요. macOS용 앱은 [Mac 빌드 안내](apps/desktop/README.md)를 참고하세요.

이 Windows 환경에서 재현할 때는 MSYS2 MinGW-w64 GCC와 Rust GNU 타깃을 설치한 뒤 다음 명령을 사용합니다.

```powershell
cd apps/desktop
npm ci
rustup target add x86_64-pc-windows-gnu
$env:PATH = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:PATH"
$env:RUSTUP_TOOLCHAIN = 'stable-x86_64-pc-windows-gnu'
$env:CARGO_BUILD_TARGET = 'x86_64-pc-windows-gnu'
npm run tauri build -- --target x86_64-pc-windows-gnu --bundles nsis
```

실제 프론트2와 Windows 앱 사이에서 TLS 페어링, 양방향 메모 교환, 삭제 동기화와 PC 재시작 후 연결 유지를 확인했습니다. 상세 결과는 [빌드·검증 결과](docs/TEST_RESULTS.md)에 있습니다.

## 연결

1. 프론트2에서 **허브 → 허브 시작**을 누릅니다.
2. PC 앱의 **연결 설정**에 표시 주소, SHA-256 지문, 일회용 코드를 입력합니다.
3. 페어링 후 메모를 작성하고 **지금 동기화**를 누릅니다. 앱이 켜져 있으면 30초마다 재시도합니다.

허브가 꺼져 있으면 PC 수정은 SQLite에 남아 전송 대기 상태로 표시됩니다. PC의 연결 해제는 해당 PC의 저장된 토큰을 삭제하며, 프론트2의 기기 목록에서 해당 기기를 폐기하면 허브에서도 접속을 거절합니다. Android 앱 프로세스가 종료되면 현재 허브도 중단됩니다.

## 문서

- [구조와 데이터 흐름](docs/ARCHITECTURE.md)
- [동기화 프로토콜과 페어링](docs/PROTOCOL.md)
- [Google OAuth 설정과 구현 상태](docs/GOOGLE_OAUTH.md)
- [기능 범위](docs/FEATURE_STATUS.md)
- [빌드·검증 결과](docs/TEST_RESULTS.md)

