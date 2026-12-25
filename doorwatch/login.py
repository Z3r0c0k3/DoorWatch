"""Use the same HTTPS endpoint as the browser and the home display."""

import hashlib
import ipaddress
import re
import ssl
from urllib.parse import urlsplit

import aiohttp


def endpoint(value):
    value = value.strip()
    try:
        url = urlsplit(value if "://" in value else f"https://{value}")
        ip = ipaddress.IPv4Address(url.hostname)
        if (
            url.scheme in ("https", "http", "ws", "wss")
            and url.path in ("", "/", "/ws")
            and url.port in (None, 8765, 8767)
            and url.username is None
            and not url.netloc.endswith(":")
            and not any(c.isspace() for c in value)
            and not url.query
            and not url.fragment
            and any(
                ip in ipaddress.ip_network(net)
                for net in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
            )
        ):
            return str(ip)
    except (ValueError, TypeError):
        pass
    raise ValueError("서버의 사설 IPv4 주소를 입력하세요.")


def fingerprint(pem):
    return hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest()


def inspect_server(ip):
    ip = endpoint(ip)
    try:
        # No credential is supplied until the operator approves this leaf.
        return ssl.get_server_certificate((ip, 8767), timeout=5)
    except OSError:
        raise ValueError("서버의 HTTPS 포트 8767에 연결할 수 없습니다.") from None


async def login(ip, pem, password):
    ip = endpoint(ip)
    try:
        context = ssl.create_default_context(cadata=pem)
        async with (
            aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as session,
            session.post(
                f"https://{ip}:8767/api/login",
                ssl=context,
                allow_redirects=False,
                json={"password": password, "client": "pc"},
            ) as response,
        ):
            if response.status == 429:
                raise ValueError("잠시 후 다시 로그인하세요.")
            if response.status == 401:
                raise ValueError("공통 비밀번호를 확인하세요.")
            if response.status != 200:
                raise ValueError(
                    "서버 업데이트 후 password 명령으로 비밀번호를 설정하세요."
                )
            try:
                data = await response.json()
            except (ValueError, aiohttp.ContentTypeError):
                raise ValueError("서버 로그인 응답을 확인하세요.") from None
            token = data.get("token") if isinstance(data, dict) else None
            if not isinstance(token, str) or not re.fullmatch(
                r"[a-zA-Z0-9_-]{20,128}", token
            ):
                raise ValueError("서버 로그인 응답을 확인하세요.")
            return token
    except (OSError, aiohttp.ClientError):
        raise ValueError("서버 인증서와 IP, 기기 시간을 확인하세요.") from None
