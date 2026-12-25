#requires -Version 7.0
# Run on the Windows PC that originally installed the Android debug build.
param(
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._+-]*$')][string]$Tag,
    [string]$Serial,
    [switch]$VerifyOnly
)

$ErrorActionPreference = 'Stop'
$package = 'dev.frontconsole.launcher'
$asset = 'Front-PORTAL-Android.apk'
$key = Join-Path $HOME '.android/debug.keystore'
if (!(Test-Path -LiteralPath $key -PathType Leaf)) { throw '처음 설치할 때 사용한 .android/debug.keystore가 필요합니다.' }

$sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA/Android/Sdk") |
    Where-Object { $_ -and (Test-Path -LiteralPath "$_/platform-tools/adb.exe") } | Select-Object -First 1
if (!$sdk) { throw 'Android SDK와 platform-tools를 설치하고 ANDROID_HOME을 확인하세요.' }
$adb = "$sdk/platform-tools/adb.exe"
$build = Get-ChildItem -LiteralPath "$sdk/build-tools" -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and (Test-Path "$_/lib/apksigner.jar") -and (Test-Path "$_/aapt.exe") } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (!$build) { throw 'Android SDK Build Tools가 필요합니다.' }
$jdk = @($env:JAVA_HOME) + @(Get-ChildItem "$env:LOCALAPPDATA/FrontConsoleTools/jdk17" -Directory -ErrorAction SilentlyContinue)
$jdk = $jdk | Where-Object { $_ -and (Test-Path "$_/bin/java.exe") -and (Test-Path "$_/bin/keytool.exe") } | Select-Object -First 1
if (!$jdk) { throw 'JDK 17 이상을 설치하고 JAVA_HOME을 확인하세요.' }
$signer = @('-jar', "$build/lib/apksigner.jar")

function Invoke-PortalTool([string]$Tool, [string[]]$Arguments) {
    $output = & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($Tool)) 실행 실패 ($LASTEXITCODE)" }
    $output
}

function Read-PortalApk([string]$Path) {
    $certs = Invoke-PortalTool "$jdk/bin/java.exe" ($signer + @('verify', '--print-certs', $Path))
    $digest = @($certs | Select-String '^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$')
    if ($digest.Count -ne 1) { throw 'APK 서명 인증서를 확인할 수 없습니다.' }
    $manifest = Invoke-PortalTool "$build/aapt.exe" @('dump', 'badging', $Path)
    $line = @($manifest -match '^package:')
    if ($line.Count -ne 1 -or $line[0] -cnotmatch "^package: name='dev\.frontconsole\.launcher' versionCode='(\d+)'") {
        throw 'Front PORTAL 패키지가 아닙니다.'
    }
    @{ Version = [long]$Matches[1]; Signer = $digest[0].Matches[0].Groups[1].Value }
}

$dir = (New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) "front-portal-$([guid]::NewGuid())")).FullName
$apk = Join-Path $dir $asset
$sums = Join-Path $dir 'SHA256SUMS'
$localApk = Join-Path $dir 'local.apk'
$installedApk = Join-Path $dir 'installed.apk'
$cert = Join-Path $dir 'local.der'
try {
    $download = @('release', 'download', '--repo', 'Z3r0c0k3/front-portal', '--dir', $dir, '--pattern', $asset, '--pattern', 'SHA256SUMS')
    if ($Tag) { $download += $Tag }
    Invoke-PortalTool 'gh' $download
    $checksum = @(Select-String -LiteralPath $sums -Pattern '^([0-9a-f]{64})\s+\*?Front-PORTAL-Android\.apk\s*$')
    if ($checksum.Count -ne 1 -or (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -ne $checksum[0].Matches[0].Groups[1].Value) {
        throw '릴리스 APK의 SHA-256이 일치하지 않습니다.'
    }
    $release = Read-PortalApk $apk
    $existing = $null
    $devices = @(Invoke-PortalTool $adb @('devices') | ForEach-Object {
        if ($_ -match '^(\S+)\s+device$' -and (!$Serial -or $Serial -ceq $Matches[1])) { $Matches[1] }
    })
    if ($devices.Count -eq 1) {
        $target = $devices[0]
        if ($target -like 'emulator-*') { throw '프론트2 실기기를 지정하세요.' }
        $paths = @(Invoke-PortalTool $adb @('-s', $target, 'shell', 'pm', 'path', $package))
        if ($paths.Count -ne 1 -or $paths[0] -notmatch '^package:(/[^\r\n]+/base\.apk)$') {
            throw '기존 Front PORTAL 단일 APK 설치본을 확인할 수 없습니다.'
        }
        Invoke-PortalTool $adb @('-s', $target, 'pull', $Matches[1], $installedApk) | Out-Null
        $existing = Read-PortalApk $installedApk
        if ($existing.Version -gt $release.Version) { throw '기기에 더 최신 버전이 설치되어 있습니다.' }
    } elseif (!$VerifyOnly -or $Serial -or $devices.Count -gt 1) {
        throw 'USB 디버깅이 승인된 프론트2 한 대만 연결하거나 -Serial로 지정하세요.'
    }

    $candidate = $apk
    if (!$existing -or $existing.Signer -ne $release.Signer) {
        # Only the public certificate leaves the existing debug keystore. All signing stays local.
        Invoke-PortalTool "$jdk/bin/keytool.exe" @('-J-Duser.language=en', '-exportcert', '-keystore', $key, '-alias', 'androiddebugkey',
            '-storepass', 'android', '-file', $cert) | Out-Null
        $localSigner = (Get-FileHash -LiteralPath $cert -Algorithm SHA256).Hash
        if ($existing -and $existing.Signer -ne $localSigner) { throw '설치된 앱과 이 PC의 기존 서명 키가 다릅니다. 업데이트를 중단합니다.' }
        if ($release.Signer -ne $localSigner) {
            Invoke-PortalTool "$jdk/bin/java.exe" ($signer + @('sign', '--ks', $key, '--ks-key-alias', 'androiddebugkey',
                '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--v4-signing-enabled', 'false', '--out', $localApk, $apk))
            $signed = Read-PortalApk $localApk
            if ($signed.Signer -ne $localSigner -or $signed.Version -ne $release.Version) { throw '로컬 재서명 검증에 실패했습니다.' }
            $candidate = $localApk
        }
    }
    Write-Host "Front PORTAL APK 검증 완료 (versionCode $($release.Version))"
    if ($VerifyOnly) {
        if (!$existing) { Write-Host '연결된 기기가 없어 기존 앱과의 호환성 검사는 생략했습니다.' }
        Write-Host '검증 전용 모드이므로 기기에 설치하지 않았습니다.'
        return
    }
    $result = Invoke-PortalTool $adb @('-s', $target, 'install', '-r', $candidate)
    if (!($result -match '^Success$')) { throw '업데이트 성공 여부를 확인하지 못했습니다.' }
    Write-Host '업데이트 완료. 프론트2에서 Front PORTAL을 열고 인프라 제어 → PC 동기화 → 허브 시작을 눌러 주세요.'
} finally {
    Remove-Item -LiteralPath $apk, $sums, $cert, $installedApk, $localApk -Force -ErrorAction SilentlyContinue
    if (!(Get-ChildItem -LiteralPath $dir -Force)) { Remove-Item -LiteralPath $dir }
}
