Unicode true
RequestExecutionLevel user
Name "DoorWatch Agent"
OutFile "${Output}"
InstallDir "$LOCALAPPDATA\Programs\DoorWatch"
SetCompressor /SOLID lzma
Icon "doorwatch.ico"
UninstallIcon "doorwatch.ico"
VIProductVersion "${Version}.0"
VIAddVersionKey "ProductName" "DoorWatch Agent"
VIAddVersionKey "CompanyName" "DoorWatch"
VIAddVersionKey "LegalCopyright" "DoorWatch"
VIAddVersionKey "FileDescription" "DoorWatch Agent Setup"
VIAddVersionKey "FileVersion" "${Version}"
VIAddVersionKey "ProductVersion" "${Version}"

!include "MUI2.nsh"
!include "x64.nsh"
!define UninstallKey "Software\Microsoft\Windows\CurrentVersion\Uninstall\DoorWatchAgent"

!ifdef RemovalScript
; Build-time only. Keep the removal list inside the agent's signed update payload.
SilentInstall silent
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Korean"
Section
  WriteUninstaller "${Payload}\_internal\Uninstall.exe"
SectionEnd

Function un.onInit
  SetShellVarContext current
  SetRegView 64
  ReadRegStr $0 HKCU "${UninstallKey}" "InstallLocation"
  StrCmp $0 "$LOCALAPPDATA\Programs\DoorWatch" 0 invalid
  StrCmp $INSTDIR "$0\_internal" 0 invalid
  StrCpy $INSTDIR $0
  Return
invalid:
  MessageBox MB_ICONSTOP|MB_OK "설치된 DoorWatch 에이전트를 찾지 못했습니다." /SD IDOK
  SetErrorLevel 2
  Abort
FunctionEnd

Section "Uninstall"
  SetOutPath "$TEMP"
  ClearErrors
  Delete "$INSTDIR\DoorWatch.exe"
  IfErrors busy
  !include "${RemovalScript}"
  Delete "$SMPROGRAMS\DoorWatch Agent.lnk"
  Delete "$DESKTOP\DoorWatch Agent.lnk"
  DeleteRegKey HKCU "${UninstallKey}"
  RMDir "$INSTDIR"
  Goto done
busy:
  MessageBox MB_ICONSTOP|MB_OK "DoorWatch를 종료하고 다시 시도하세요." /SD IDOK
  SetErrorLevel 3
  Abort
done:
SectionEnd

!else
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "DoorWatch 에이전트 설치"
!define MUI_WELCOMEPAGE_TEXT "이 PC에서 방문 경보를 받고 경계 모드를 제어합니다.$\r$\n$\r$\n설치 후 서버 주소와 연결 코드를 입력하거나 agent.toml을 불러오세요."
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\DoorWatch.exe"
!define MUI_FINISHPAGE_RUN_TEXT "DoorWatch 실행"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_LANGUAGE "Korean"

Function .onInit
  SetShellVarContext current
  SetRegView 64
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP|MB_OK "64비트 Windows가 필요합니다." /SD IDOK
    SetErrorLevel 2
    Abort
  ${EndIf}
  StrCpy $INSTDIR "$LOCALAPPDATA\Programs\DoorWatch"
  IfFileExists "$INSTDIR\*.*" 0 empty
    MessageBox MB_ICONSTOP|MB_OK "설치 폴더가 이미 있습니다. 설치된 앱의 업데이트 탭을 사용하거나 기존 설치를 제거한 후 다시 시도하세요.$\r$\n$INSTDIR" /SD IDOK
    SetErrorLevel 3
    Abort
empty:
FunctionEnd

Section "DoorWatch 에이전트" Core
  SectionIn RO
  SetOutPath "$INSTDIR"
  File /r "${Payload}\*"
  CreateShortcut "$SMPROGRAMS\DoorWatch Agent.lnk" "$INSTDIR\DoorWatch.exe"
  WriteRegStr HKCU "${UninstallKey}" "DisplayName" "DoorWatch Agent"
  WriteRegStr HKCU "${UninstallKey}" "Publisher" "DoorWatch"
  WriteRegStr HKCU "${UninstallKey}" "DisplayVersion" "${Version}"
  WriteRegStr HKCU "${UninstallKey}" "DisplayIcon" "$INSTDIR\DoorWatch.exe"
  WriteRegStr HKCU "${UninstallKey}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UninstallKey}" "UninstallString" '"$INSTDIR\_internal\Uninstall.exe"'
  WriteRegStr HKCU "${UninstallKey}" "QuietUninstallString" '"$INSTDIR\_internal\Uninstall.exe" /S'
  WriteRegDWORD HKCU "${UninstallKey}" "NoModify" 1
  WriteRegDWORD HKCU "${UninstallKey}" "NoRepair" 1
SectionEnd

Section /o "바탕 화면 바로 가기" Shortcut
  CreateShortcut "$DESKTOP\DoorWatch Agent.lnk" "$INSTDIR\DoorWatch.exe"
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${Core} "현재 사용자 계정에 PC 에이전트를 설치하고 시작 메뉴에 추가합니다."
  !insertmacro MUI_DESCRIPTION_TEXT ${Shortcut} "바탕 화면에 DoorWatch 실행 아이콘을 추가합니다."
!insertmacro MUI_FUNCTION_DESCRIPTION_END
!endif
