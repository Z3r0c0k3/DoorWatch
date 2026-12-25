"""Configuration files stay on the machine that uses them."""

import ipaddress
import math
import os
import secrets
import sys
import tomllib
from dataclasses import dataclass, replace
from pathlib import Path
from urllib.parse import quote, urlsplit

MODEL = (
    Path(sys._MEIPASS) if getattr(sys, "frozen", False) else Path(".")
) / "models/person.onnx"
DEMO_PORT = 8766


def initialize(directory: Path = Path(".")) -> None:
    server, agent = directory / "server.toml", directory / "agent.toml"
    if server.exists() or agent.exists():
        raise ValueError(
            "server.toml 또는 agent.toml이 존재합니다. 기존 설정을 유지합니다."
        )
    token = secrets.token_urlsafe(24)
    contents = {
        server: f"""# C200E 카메라 정보 → RTSP 내부 주소 (아이디와 비밀번호 제외)
# 예시 형식은 rtsp://192.168.0.50:554/카메라에_표시된_경로
source = ''
# 카메라 계정은 URL 인코딩 없이 입력하세요. 이 파일은 서버에만 보관하세요.
rtsp_username = ''
rtsp_password = ''

# Doorwatch 서버와 PC·허브 연결 설정
host = "127.0.0.1"
port = 8765
token = "{token}"
owner_name = "사용자"  # 자동 전환 알림에 사용할 이름

# 1280×720 기준. 문과 문틈 변화는 사람 감지 횟수와 관계없이 즉시 알립니다.
layout = "door_gap"
motion_pixels = 2.0
gap_area = 50
roi = [0.05, 0.075, 1.0, 1.0]
threshold = 0.35
fps = 10
hits = 2
clear_seconds = 4

# HTTPS/WSS를 쓸 때 두 파일을 함께 설정합니다.
# cert_file = "server.crt"
# key_file = "server.key"
""",
        agent: f"""# PC마다 이 파일만 별도로 설정하세요. 카메라 주소는 필요 없습니다.
url = "ws://127.0.0.1:8765/ws"
token = "{token}"
space = 1  # macOS의 안전한 데스크탑 번호 (1~9)
# ca_file = "home-ca.crt"
""",
    }
    for path, text in contents.items():
        with os.fdopen(
            os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600),
            "w",
            encoding="utf-8",
        ) as output:
            output.write(text)


def _read(path: Path) -> dict:
    try:
        data = tomllib.loads(path.read_text(encoding="utf-8-sig"))
    except (tomllib.TOMLDecodeError, UnicodeError):
        raise ValueError(
            f"{path.name}의 TOML 문법과 UTF-8 인코딩을 확인하세요."
        ) from None
    token = data.get("token")
    if (
        not isinstance(token, str)
        or not token.isascii()
        or not 20 <= len(token) <= 128
        or not token.isprintable()
        or " " in token
    ):
        raise ValueError(
            "token은 영문, 숫자, 기호로 구성된 20~128자의 연결 코드여야 합니다."
        )
    return data


def _number(value, low, high):
    return type(value) in (int, float) and low <= value <= high and math.isfinite(value)


def _rtsp_url(source, username, password):
    try:
        url = urlsplit(source)
        if (
            url.scheme not in ("rtsp", "rtsps")
            or not url.hostname
            or url.port == 0
            or "#" in source
            or "\\" in source
            or any(c.isspace() or not c.isprintable() for c in source)
        ):
            raise ValueError
    except ValueError:
        raise ValueError("RTSP 내부 주소와 특수문자 인코딩을 확인하세요.") from None
    if not username:
        return source
    if url.username is not None:
        raise ValueError(
            "rtsp_username과 rtsp_password를 사용하면 source에서 계정 정보를 빼세요."
        )
    # Only encode the two userinfo fields. The camera's path/query is already a URL.
    auth = quote(username, safe="") + ":" + quote(password, safe="")
    return url._replace(netloc=auth + "@" + url.netloc).geturl()


@dataclass(frozen=True, repr=False)
class ServerConfig:
    source: str
    token: str
    host: str = "127.0.0.1"
    port: int = 8765
    roi: tuple[float, float, float, float] = (0.0, 0.0, 1.0, 1.0)
    threshold: float = 0.35
    fps: float = 10
    hits: int = 1
    clear_seconds: float = 4
    cert_file: str | None = None
    key_file: str | None = None
    layout: str = "standard"  # Configs created before the C200E preset.
    motion_pixels: float = 2.0
    gap_area: int = 50
    owner_name: str = "사용자"

    @classmethod
    def load(cls, path=Path("server.toml")):
        config = cls.settings(path)
        if not config.source.strip():
            raise ValueError(
                "server.toml의 source에 카메라 RTSP 내부 주소를 입력하세요."
            )
        return config

    @classmethod
    def settings(cls, path=Path("server.toml")):
        """Validate settings for still-image checks, even before camera setup."""
        try:
            settings = _read(path)
            settings.pop(
                "foot_threshold", None
            )  # Obsolete key in earlier door_gap presets.
            username = settings.pop("rtsp_username", "")
            password = settings.pop("rtsp_password", "")
            config = cls(**settings)
        except TypeError:
            raise ValueError("server.toml의 설정 항목을 확인하세요.") from None
        try:
            if not isinstance(config.host, str) or not isinstance(config.source, str):
                raise TypeError
            ipaddress.IPv4Address(config.host)
        except (TypeError, ValueError):
            raise ValueError(
                "서버 IPv4 주소(host)와 영상 주소(source)를 문자열로 입력하세요."
            ) from None
        if type(config.port) is not int or not 1 <= config.port <= 65535:
            raise ValueError("port는 1~65535 범위의 정수여야 합니다.")
        if bool(config.cert_file) != bool(config.key_file) or any(
            p is not None and not isinstance(p, str)
            for p in (config.cert_file, config.key_file)
        ):
            raise ValueError("cert_file과 key_file은 함께 설정하세요.")
        if config.layout not in ("door_gap", "standard"):
            raise ValueError('layout은 "door_gap" 또는 "standard"로 설정하세요.')
        name = config.owner_name
        if (
            not isinstance(name, str)
            or not name.strip()
            or len(name) > 40
            or not name.isprintable()
        ):
            raise ValueError("owner_name은 1~40자의 표시 이름이어야 합니다.")
        if not _number(config.motion_pixels, 1, 25):
            raise ValueError("motion_pixels는 1~25 범위의 픽셀 수입니다.")
        if type(config.gap_area) is not int or not 10 <= config.gap_area <= 10000:
            raise ValueError("gap_area는 10~10000 범위의 정수입니다.")
        if (
            not isinstance(username, str)
            or not isinstance(password, str)
            or bool(username) != bool(password)
        ):
            raise ValueError(
                "rtsp_username과 rtsp_password를 각각 따옴표로 감싸서 함께 입력하세요."
            )
        if config.source.lower().startswith(("rtsp://", "rtsps://")):
            config = replace(
                config, source=_rtsp_url(config.source, username, password)
            )
        elif config.source and (
            "://" in config.source or not Path(config.source).is_file()
        ):
            raise ValueError("source에는 RTSP 주소 또는 로컬 영상 파일을 지정하세요.")
        r = config.roi
        if not (
            isinstance(r, (list, tuple))
            and len(r) == 4
            and all(_number(x, 0, 1) for x in r)
            and r[0] < r[2]
            and r[1] < r[3]
        ):
            raise ValueError("roi는 0~1 범위의 [왼쪽, 위, 오른쪽, 아래]입니다.")
        if not _number(config.threshold, 0.01, 1) or not _number(config.fps, 1, 60):
            raise ValueError("threshold는 0.01~1, fps는 1~60으로 설정하세요.")
        if (
            type(config.hits) is not int
            or not 1 <= config.hits <= 10
            or not _number(config.clear_seconds, 1, 120)
        ):
            raise ValueError("hits는 1~10의 정수, clear_seconds는 1~120초입니다.")
        return config


@dataclass(frozen=True, repr=False)
class AgentConfig:
    url: str
    token: str
    space: int = 1
    ca_file: str | None = None

    @classmethod
    def load(cls, path=Path("agent.toml")):
        try:
            config = cls(**_read(path))
            url = urlsplit(config.url)
            if (
                url.scheme not in ("ws", "wss")
                or not url.hostname
                or url.port == 0
                or url.username is not None
                or url.query
                or url.fragment
                or url.path != "/ws"
            ):
                raise ValueError
        except (TypeError, AttributeError, ValueError):
            raise ValueError(
                "agent.toml의 연결 코드와 ws(s)://호스트:포트/ws 주소를 확인하세요."
            ) from None
        if config.ca_file is not None and not isinstance(config.ca_file, str):
            raise ValueError("ca_file에 인증서 파일 경로를 입력하세요.")
        if type(config.space) is not int or not 1 <= config.space <= 9:
            raise ValueError("space는 1~9의 정수여야 합니다.")
        return config
