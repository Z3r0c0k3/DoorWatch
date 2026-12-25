"""Read desktop connection settings without importing camera/server code."""

import tomllib
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit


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
