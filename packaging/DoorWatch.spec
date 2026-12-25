"""Native desktop agents. RTSP, vision and biometric handling stay off the PC client."""

import runpy
import sys
from pathlib import Path

assets = Path(SPECPATH)
root = assets.parent
version = runpy.run_path(str(root / "doorwatch/version.py"))["VERSION"]
windows = sys.platform == "win32"


def windows_version():
    from PyInstaller.utils.win32 import versioninfo as info

    numbers = (*map(int, version.split(".")), 0)
    fields = {
        "FileDescription": "DoorWatch",
        "ProductName": "DoorWatch",
        "OriginalFilename": "DoorWatch.exe",
        "InternalName": "DoorWatch",
        "FileVersion": version,
        "ProductVersion": version,
    }
    table = info.StringTable(
        "041204B0", [info.StringStruct(k, v) for k, v in fields.items()]
    )
    return info.VSVersionInfo(
        ffi=info.FixedFileInfo(filevers=numbers, prodvers=numbers, fileType=1),
        kids=[
            info.StringFileInfo([table]),
            info.VarFileInfo([info.VarStruct("Translation", [0x0412, 1200])]),
        ],
    )


# The developer environment may also have the server extras installed.
server_modules = (
    "cv2",
    "numpy",
    "doorwatch.__main__",
    "doorwatch.config",
    "doorwatch.guard",
    "doorwatch.layout",
    "doorwatch.localserver",
    "doorwatch.motion",
    "doorwatch.pairing",
    "doorwatch.region",
    "doorwatch.server",
    "doorwatch.vision",
)
server_prefixes = tuple(name + "." for name in server_modules)
analysis = Analysis(
    [str(root / "desktop_entry.py")],
    pathex=[str(root)],
    datas=[(str(assets / "doorwatch.png"), "doorwatch")],
    excludes=list(server_modules),
    hiddenimports=[
        "keyring.backends.Windows" if windows else "keyring.backends.macOS",
    ],
)
for module, *_ in analysis.pure:
    if module in server_modules or module.startswith(server_prefixes):
        raise RuntimeError(f"Server module collected into desktop agent: {module}")
pyz = PYZ(analysis.pure)
exe = EXE(
    pyz,
    analysis.scripts,
    [],
    name="DoorWatch",
    console=False,
    exclude_binaries=True,
    upx=False,
    version=windows_version() if windows else None,
    icon=str(assets / ("doorwatch.ico" if windows else "doorwatch.icns")),
)
collection = COLLECT(
    exe, analysis.binaries, analysis.datas, upx=False, name="DoorWatch"
)
if not windows:
    app = BUNDLE(
        collection,
        name="DoorWatch.app",
        icon=str(assets / "doorwatch.icns"),
        version=version,
        bundle_identifier="dev.doorwatch.desktop",
        info_plist={
            "CFBundleVersion": version,
            "CFBundleDevelopmentRegion": "ko",
            "NSHighResolutionCapable": True,
            "NSAppleEventsUsageDescription": "방문 경보가 발생하면 지정한 데스크탑으로 전환합니다.",
            "NSLocalNetworkUsageDescription": "경계 상태와 알림을 받기 위해 DoorWatch 서버에 연결합니다.",
        },
    )
