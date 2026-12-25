"""Single household password on the pinned HTTPS listener; separate device sessions."""

import asyncio
import getpass
import hashlib
import json
import secrets
import time
from collections import deque
from pathlib import Path

from aiohttp import web

from .pairing import FRONT_PORT, Pairing, _write_private, prepare_pairing

COOKIE = "__Host-doorwatch"
LIFETIME = 90 * 24 * 3600


def _derive(password, salt):
    return hashlib.scrypt(
        password.encode(),
        salt=bytes.fromhex(salt),
        n=32768,
        r=8,
        p=3,
        maxmem=64 * 1024 * 1024,
    ).hex()


def configure(runtime, password):
    if not (12 <= len(password) <= 128 and password.strip() and password.isprintable()):
        raise ValueError(
            "공통 비밀번호는 공백만 제외한 12~128자의 인쇄 가능한 문자로 입력하세요."
        )
    salt = secrets.token_hex(16)
    record = {"salt": salt, "digest": _derive(password, salt)}
    runtime.mkdir(mode=0o700, exist_ok=True)
    _write_private(runtime / "access.json", json.dumps(record).encode())


def set_password(host, runtime=Path(".doorwatch")):
    current = Pairing.load(runtime)
    if not host and not current:
        raise ValueError("최초 설정에는 password --host 서버의_사설_IP를 사용하세요.")
    if current and host and host != current.host:
        raise ValueError("기존 프론트 주소와 다릅니다. IP 이전 절차를 먼저 확인하세요.")
    first = getpass.getpass("공통 비밀번호 (12~128자): ")
    if first != getpass.getpass("한 번 더 입력: "):
        raise ValueError("비밀번호가 일치하지 않습니다.")
    pair = prepare_pairing(host or current.host, runtime)
    configure(runtime, first)
    print(f"로그인 주소  https://{pair.host}:{FRONT_PORT}")
    print("인증서 SHA-256  " + pair.code().split("#")[1].split(".")[0])
    print("서버를 다시 시작하세요. 이전 비밀번호로 발급한 세션은 만료됩니다.")


def _key(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()


class Access:
    def __init__(self, root):
        self.root = root
        self.record = json.loads((root / "access.json").read_text("utf-8"))
        self.sessions = root / "sessions.json"
        self.active = {}
        if self.sessions.is_file():
            data = json.loads(self.sessions.read_text("utf-8"))
            if data.get("salt") == self.record["salt"]:
                self.active = data["active"]
        self.attempts = deque()
        self.lock = asyncio.Lock()

    def _save(self):
        data = {"salt": self.record["salt"], "active": self.active}
        _write_private(self.sessions, json.dumps(data).encode())

    def valid(self, token, *roles):
        if not isinstance(token, str) or not token.isascii():
            return False
        role, expires = self.active.get(_key(token), (None, 0))
        return role in roles and expires > time.time()

    def authorized(self, request, token, *roles):
        if not request.secure:
            return False
        if token == "@browser" and "pc" in roles:
            return self.valid(request.cookies.get(COOKIE), "web")
        return self.valid(token, *roles)

    @staticmethod
    def _check(request):
        if (
            not request.secure
            or request.headers.get("Origin", f"https://{request.host}")
            != f"https://{request.host}"
        ):
            raise web.HTTPForbidden()
        if request.content_type != "application/json":
            raise web.HTTPUnsupportedMediaType()

    async def login(self, request):
        self._check(request)
        try:
            data = await request.json()
        except (ValueError, UnicodeError):
            raise web.HTTPBadRequest() from None
        if not isinstance(data, dict) or data.get("client") not in (
            "pc",
            "web",
            "front",
        ):
            raise web.HTTPBadRequest()
        password = data.get("password")
        if not isinstance(password, str) or not 1 <= len(password) <= 128:
            raise web.HTTPUnauthorized()
        now = time.monotonic()
        while self.attempts and self.attempts[0] < now - 60:
            self.attempts.popleft()
        if len(self.attempts) >= 10 or self.lock.locked():
            raise web.HTTPTooManyRequests(headers={"Retry-After": "60"})
        async with self.lock:
            digest = await asyncio.to_thread(_derive, password, self.record["salt"])
            if not secrets.compare_digest(digest, self.record["digest"]):
                self.attempts.append(now)
                raise web.HTTPUnauthorized()
        role = data["client"]
        if role == "front" and self.valid(data.get("session"), "front"):
            token = data["session"]
        else:
            token = secrets.token_urlsafe(32)
        self.active = {k: v for k, v in self.active.items() if v[1] > time.time()}
        if len(self.active) >= 128:
            del self.active[min(self.active, key=lambda k: self.active[k][1])]
        self.active[_key(token)] = (role, int(time.time()) + LIFETIME)
        self._save()
        reply = web.json_response(
            {"ok": True} if role == "web" else {"token": token},
            headers={"Cache-Control": "no-store"},
        )
        if role == "web":
            reply.set_cookie(
                COOKIE,
                token,
                secure=True,
                httponly=True,
                samesite="Strict",
                max_age=LIFETIME,
                path="/",
            )
        return reply

    async def logout(self, request):
        self._check(request)
        token = request.cookies.get(COOKIE)
        if self.valid(token, "web"):
            self.active.pop(_key(token), None)
            self._save()
        result = web.json_response({"ok": True})
        result.set_cookie(
            COOKIE,
            "",
            secure=True,
            httponly=True,
            samesite="Strict",
            max_age=0,
            path="/",
        )
        return result
