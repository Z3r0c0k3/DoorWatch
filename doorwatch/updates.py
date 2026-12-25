"""Public GitHub releases. Verify the signed manifest before trusting any asset."""

import hashlib
import http.client
import io
import json
import platform
import re
import ssl
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit

import certifi
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

from .release_key import PUBLIC_KEY
from .version import VERSION

REPOSITORY = "Z3r0c0k3/DoorWatch"
API = f"https://api.github.com/repos/{REPOSITORY}/releases"
MAX_ZIP = 512 * 1024 * 1024


def platform_id():
    if sys.platform == "win32" and platform.machine().lower() in {"amd64", "x86_64"}:
        return "windows-x64"
    if sys.platform == "darwin" and platform.machine().lower() == "arm64":
        return "macos-arm64"
    raise ValueError("이 프로세서용 DoorWatch 업데이트가 없습니다.")


def _get(url, output, limit, *, binary=False):
    """Stream bounded data. Public asset requests do not use credentials."""
    headers = {
        "User-Agent": f"DoorWatch/{VERSION}",
        "Accept": "application/octet-stream"
        if binary
        else "application/vnd.github+json",
    }
    context = ssl.create_default_context(cafile=certifi.where())
    for hop in range(4):
        target = urlsplit(url)
        host = target.hostname or ""
        if (
            target.scheme != "https"
            or target.port not in {443, None}
            or target.username is not None
            or target.fragment
            or not (
                host == "api.github.com"
                or (binary and hop and host.endswith(".githubusercontent.com"))
            )
        ):
            raise ValueError("허용되지 않은 업데이트 주소입니다.")
        conn = http.client.HTTPSConnection(host, timeout=30, context=context)
        try:
            conn.request(
                "GET",
                target.path + ("?" + target.query if target.query else ""),
                headers=headers,
            )
            response = conn.getresponse()
            if response.status in (301, 302, 303, 307, 308):
                url = response.getheader("Location", "")
                continue
            if response.status in (401, 403, 404):
                raise ValueError(
                    "공개 릴리스에 접근할 수 없습니다. 잠시 후 다시 확인하세요."
                )
            if response.status != 200:
                raise ValueError(f"업데이트 서버 오류 (HTTP {response.status})")
            size = 0
            while chunk := response.read(256 * 1024):
                size += len(chunk)
                if size > limit:
                    raise ValueError("업데이트 파일이 예상 크기를 초과했습니다.")
                output.write(chunk)
            return size
        except (OSError, http.client.HTTPException):
            raise RuntimeError(
                "업데이트를 내려받지 못했습니다. 인터넷 연결을 확인하세요."
            ) from None
        finally:
            conn.close()
    raise ValueError("업데이트 요청이 너무 많이 이동했습니다.")


def _read(url, limit, binary=True):
    out = io.BytesIO()
    _get(url, out, limit, binary=binary)
    return out.getvalue()


def _number(version):
    if not isinstance(version, str) or not re.fullmatch(
        r"[0-9]{1,8}\.[0-9]{1,8}\.[0-9]{1,8}", version
    ):
        raise ValueError("버전 정보를 확인할 수 없습니다.")
    return tuple(map(int, version.split(".")))


@dataclass(frozen=True)
class Release:
    version: str
    asset_id: int
    size: int
    sha256: str


def _manifest(raw, signature, tag, assets, target):
    try:
        Ed25519PublicKey.from_public_bytes(PUBLIC_KEY).verify(signature, raw)
        data = json.loads(raw)
        version = data["version"]
        if (
            data["format"] != 1
            or data["repository"] != REPOSITORY
            or tag != "v" + version
        ):
            raise ValueError
        if _number(version) <= _number(VERSION):
            return None
        package = data["targets"][target]
        name = f"DoorWatch-{target}.zip"
        asset = assets[name]
        size = package["size"]
        sha = package["sha256"]
        if (
            package["name"] != name
            or not re.fullmatch("[0-9a-f]{64}", sha)
            or type(size) is not int
            or not 0 < size <= MAX_ZIP
            or asset["size"] != size
            or type(asset["id"]) is not int
            or asset["id"] <= 0
        ):
            raise ValueError
        return Release(version, asset["id"], size, sha)
    except (InvalidSignature, ValueError, TypeError, KeyError):
        raise ValueError(
            "업데이트 서명 또는 패키지 정보를 검증할 수 없습니다."
        ) from None


def check_update() -> Release | None:
    target = platform_id()
    raw = _read(API + "/latest", 1024 * 1024, False)
    try:
        release = json.loads(raw)
        if release["draft"] or release["prerelease"]:
            return None
        tag = release["tag_name"]
        assets = {a["name"]: a for a in release["assets"]}

        def file_url(name):
            asset_id = assets[name]["id"]
            if type(asset_id) is not int or asset_id <= 0:
                raise ValueError
            return f"{API}/assets/{asset_id}"

        manifest_url = file_url("update.json")
        signature_url = file_url("update.json.sig")
    except (ValueError, TypeError, KeyError):
        raise ValueError("릴리스 구성 파일을 확인할 수 없습니다.") from None
    manifest = _read(manifest_url, 16 * 1024)
    signature = _read(signature_url, 64)
    return _manifest(manifest, signature, tag, assets, target)


def install_update(release: Release):
    from .replacement import prepare_install

    if not getattr(sys, "frozen", False):
        raise ValueError(
            "소스 실행 중에는 자동 설치할 수 없습니다. 릴리스 앱을 사용하세요."
        )
    if _number(release.version) <= _number(VERSION):
        raise ValueError("현재 버전보다 새로운 버전만 설치할 수 있습니다.")
    try:
        with tempfile.TemporaryDirectory(prefix="DoorWatch-") as tmp:
            archive = Path(tmp) / "update.zip"
            with archive.open("wb") as file:
                count = _get(
                    f"{API}/assets/{release.asset_id}",
                    file,
                    release.size,
                    binary=True,
                )
            with archive.open("rb") as file:
                sha = hashlib.file_digest(file, "sha256").hexdigest()
            if count != release.size or sha != release.sha256:
                raise ValueError("업데이트 파일이 손상되었습니다. 설치를 중단했습니다.")
            prepare_install(archive)
    except OSError:
        raise RuntimeError(
            "업데이트를 준비할 수 없습니다. 디스크 공간과 설치 폴더 권한을 확인하세요."
        ) from None
