# 프론트2에서 Google 일정과 할 일 연결하기

**일정 → 캘린더 → 연결 설정**에서 연결 방법을 고릅니다. 계정 동의 전에는 자동으로 Google 일정이나 할 일을 가져오지 않습니다.

## 기기에 이미 동기화된 일정 보기

**기기에 동기화된 일정 보기**를 누르고 캘린더 읽기를 허용합니다. Android [Calendar Provider](https://developer.android.com/identity/providers/calendar-provider)에 보이는 캘린더를 표시합니다. 계정과 앱의 동기화 설정에 따라 기기의 캘린더 앱에서 먼저 동기화해야 할 수 있습니다. 이 방법은 Google Cloud 등록 없이 쓸 수 있습니다. Google 할 일은 아래 직접 연결을 사용합니다.

## Google Calendar와 Google Tasks 직접 연결

이 APK에 대해 등록된 Android OAuth 클라이언트가 있다면 **Google 계정 연결**을 누르고 읽기 권한을 승인합니다. 두 번째 계정은 **Google 계정 추가**에서 선택합니다. 기기 캘린더를 쓰다가 Google 계정을 연결하면 앱은 해당 계정에서 직접 읽어 옵니다.

### Google Cloud 최초 설정

프로젝트 소유자가 한 번 설정합니다. 이 앱은 Android용 Google Play 서비스 [AuthorizationClient](https://developer.android.com/identity/authorization)를 사용합니다. 브라우저 리디렉션 URL이나 클라이언트 비밀을 APK에 넣을 필요가 없습니다.

1. [Google Cloud 콘솔](https://console.cloud.google.com/)에서 사용할 프로젝트를 선택합니다. 같은 프로젝트에서 [Google Calendar API](https://console.cloud.google.com/apis/library/calendar-json.googleapis.com)와 [Google Tasks API](https://console.cloud.google.com/apis/library/tasks.googleapis.com)를 사용 설정합니다.
2. [Google Auth Platform](https://console.cloud.google.com/auth/overview)에서 앱 이름과 문의 이메일을 등록합니다. 개인 Gmail은 외부 사용자 유형을 선택하고 테스트 상태이면 사용할 Google 계정들을 [테스트 사용자](https://console.cloud.google.com/auth/audience)에 추가합니다.
3. [데이터 액세스](https://console.cloud.google.com/auth/scopes)에 [Calendar 읽기](https://developers.google.com/workspace/calendar/api/auth) 범위 `https://www.googleapis.com/auth/calendar.readonly`와 [Tasks 읽기](https://developers.google.com/workspace/tasks/auth) 범위 `https://www.googleapis.com/auth/tasks.readonly`를 추가합니다.
4. [클라이언트](https://console.cloud.google.com/auth/clients)에서 유형 **Android**로 생성합니다. APK를 빌드할 컴퓨터의 서명 정보를 사용합니다.

| 등록 항목 | 값 |
| --- | --- |
| 패키지 이름 | `dev.frontconsole.launcher` |
| 인증서 SHA-1 | `apps/android`에서 `./gradlew :app:signingReport`로 출력한 해당 빌드의 SHA-1 |

다른 PC나 배포 키로 빌드하면 `apps/android`에서 `.\gradlew.bat :app:signingReport`로 해당 인증서를 확인해 별도 Android 클라이언트를 등록합니다. 기존 서명과 다른 APK는 덮어 설치할 수 없습니다. 등록 후 기기에서 **Google 계정 연결**을 다시 누릅니다. 이 과정에 PC 메모 허브는 필요 없습니다.

## 표시와 저장 범위

- 이번 달과 다음 달의 일정을 시간순으로 보여 줍니다. 월간 달력에서 날짜를 누르면 일정이 바뀌고 일정 카드를 누르면 시간, 캘린더와 계정을 확인할 수 있습니다. 연결 설정에서 캘린더를 개별 또는 계정별로 표시하거나 숨길 수 있습니다.
- **일정 → 할 일**에 계정의 모든 할 일 목록에서 가져온 미완료 항목을 기한순으로 표시합니다. 기한이 없는 항목도 표시합니다. 완료와 수정은 Google에서 합니다. 새로고침하면 목록에 반영됩니다.
- 앱이 열려 있을 때 약 15분마다 갱신합니다. 새로고침 버튼과 최근 시각은 일정, 할 일과 연결 설정에 있습니다. 네트워크 오류 시 마지막으로 받은 데이터를 표시합니다.
- 직접 연결한 계정 이름, 캘린더, 일정과 할 일은 Android 앱 전용 백업 제외 영역에 저장합니다. 기기 캘린더 방식은 표시 설정만 저장합니다. 토큰은 Google Play 서비스에서 받아 메모리에서만 쓰고 메모 허브에는 보내지 않습니다.
- **이 기기에서 연결 해제**를 누르면 해당 계정의 앱 내 저장 내용을 지웁니다. Google 쪽 권한도 취소하려면 [Google 계정 연결 관리](https://myaccount.google.com/connections)를 이용합니다.
- 연결 오류가 나면 Play 서비스 사용 가능 여부, 앱 서명과 패키지, API 두 개의 사용 설정, 테스트 계정 등록과 읽기 동의를 확인합니다. 기기 권한을 거부했다면 Android 설정의 앱 권한에서 다시 허용할 수 있습니다.

실제 Google 계정에 대한 OAuth 승인과 두 계정의 실시간 통합 조회는 검증이 남아 있습니다. Windows 및 macOS 동반 앱의 캘린더 연동은 이번 Android 변경에 포함되지 않습니다.

