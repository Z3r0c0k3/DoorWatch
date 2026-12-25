"""PyInstaller recipe for native DoorWatch desktop distributions."""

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


# Never glob the project root. Live camera credentials, certificates and the
# separate Front worktree share this directory with the entry point.
analysis = Analysis(
    [str(root / "desktop_entry.py")],
    pathex=[str(root)],
    datas=[
        (str(root / "doorwatch/hub.html"), "doorwatch"),
        (str(assets / "doorwatch.png"), "doorwatch"),
        (str(root / "models/person.onnx"), "models"),
        (str(root / "models/LICENSE-NanoDet.txt"), "models"),
    ],
    hiddenimports=[
        "keyring.backends.Windows" if windows else "keyring.backends.macOS",
    ],
)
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
            "NSLocalNetworkUsageDescription": "집 안의 방문 카메라와 DoorWatch 서버에 연결합니다.",
        },
    )
