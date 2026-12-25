"""Control the guard and react locally to authenticated status events."""

import asyncio
import logging
import ssl
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from urllib.parse import urlsplit

import aiohttp

from . import desktop
from .agent_config import AgentConfig

log = logging.getLogger(__name__)
MODES = {"armed": "수동 경계", "disarmed": "수동 해제", "auto": "자동"}


def _tls(config: AgentConfig):
    return ssl.create_default_context(cafile=config.ca_file) if config.ca_file else True


async def request_mode(config: AgentConfig, mode: str) -> str:
    """Use the agent's server and trust settings. Never pass a token on the CLI."""
    if mode != "status" and mode not in MODES:
        raise ValueError("경계 모드를 확인하세요.")
    ws = urlsplit(config.url)
    url = ws._replace(
        scheme="https" if ws.scheme == "wss" else "http", path="/api/mode"
    ).geturl()
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as session:
        try:
            async with session.post(
                url,
                json={} if mode == "status" else {"mode": mode},
                headers={"Authorization": f"Bearer {config.token}"},
                ssl=_tls(config),
                allow_redirects=False,
            ) as response:
                if response.status in (401, 403):
                    raise ValueError("agent.toml의 연결 코드를 확인하세요.")
                if response.status != 200:
                    raise ValueError(f"경계 모드 요청 실패 (HTTP {response.status}).")
                try:
                    data = await response.json()
                except (aiohttp.ContentTypeError, ValueError):
                    raise ValueError("경계 모드 응답을 확인하세요.") from None
        except (aiohttp.ClientError, TimeoutError) as exc:
            raise ValueError(f"경계 서버 연결 실패 ({type(exc).__name__}).") from None
    if (
        not isinstance(data, dict)
        or not isinstance(data.get("mode"), str)
        or data["mode"] not in MODES
        or type(data.get("armed")) is not bool
    ):
        raise ValueError("경계 모드 응답을 확인하세요.")
    status = "경계 활성화" if data["armed"] else "경계 해제"
    front = "연결됨" if data.get("front_online") else "연결 안 됨"
    return f"{MODES[data['mode']]} · {status} · 토스 프론트 {front}"


@dataclass
class Receiver:
    demo: bool
    previous: str | None = None
    last_visit: str | None = None
    last_mode_event: str | None = None
    mode_ready: bool = False

    def mode_update(self, data: dict) -> str | None:
        """Use the first snapshot of each connection as the mode baseline."""
        event = data.get("mode_event_id")
        changed = self.mode_ready and event != self.last_mode_event
        self.mode_ready = True
        self.last_mode_event = event
        if (
            not self.demo
            and changed
            and isinstance(event, str)
            and event
            and data.get("mode_source") == "auto"
            and type(data.get("armed")) is bool
        ):
            return "armed" if data["armed"] else "disarmed"
        return None

    def update(self, data) -> str | None:
        if (
            not isinstance(data, dict)
            or data.get("type") != "state"
            or data.get("demo") is not self.demo
        ):
            raise ValueError("데모/실사용 모드 또는 서버 응답을 확인하세요.")
        status = data.get("status")
        if status not in ("clear", "person", "starting", "offline"):
            raise ValueError("알 수 없는 감지 상태입니다.")
        action = None
        if status == "person":
            visit = data.get("event_id")
            if not isinstance(visit, str) or not visit:
                raise ValueError("감지 ID가 없습니다.")
            reason = data.get("reason", "person")  # Older servers omit this field.
            if reason not in ("person", "door", "gap"):
                raise ValueError("알 수 없는 경보 원인입니다.")
            if (
                reason != "door"
                and data.get("code", "red") == "red"
                and visit != self.last_visit
                and data.get("armed", True) is True
            ):
                self.last_visit = visit
                action = reason
        elif status == "offline" and self.previous != status:
            action = "offline"
        if self.previous != status:
            log.info("수신 · %s", action or status)
        self.previous = status
        return action

    def disconnected(self):
        self.mode_ready = False
        notify = self.previous != "offline"
        self.previous = "offline"
        return "offline" if notify else None


async def run_agent(
    config: AgentConfig,
    *,
    demo=False,
    apply=False,
    on_state=None,
    on_action: Callable[[str, str | None], Awaitable[None]] | None = None,
):
    """Send validated states to on_state, including None on connection loss.

    A UI can handle each distinct action using its current local settings.
    This overrides CLI apply/preview without reconnecting or replaying alerts.
    """
    receiver = Receiver(demo)
    tls = _tls(config)

    async def handle(action, owner_name=None):
        if not action:
            return
        if on_action is not None:
            try:
                await on_action(action, owner_name)
            except Exception as exc:  # noqa: BLE001 - keep monitoring after OS failures
                log.error("PC 동작 실행 실패 (%s)", type(exc).__name__)
        elif action in ("armed", "disarmed"):
            if apply:
                await asyncio.to_thread(desktop.react, action, owner_name=owner_name)
            else:
                log.info(
                    "[미리보기] 자동 경계 %s 알림",
                    "활성화" if action == "armed" else "해제",
                )
        elif apply:
            await asyncio.to_thread(desktop.react, action, config.space)
        else:
            log.info(
                "[미리보기] %s",
                "연결 이상 알림" if action == "offline" else "화면 전환 + 알림",
            )

    timeout = aiohttp.ClientTimeout(total=8, sock_connect=5)
    retry = 1
    async with aiohttp.ClientSession(timeout=timeout) as session:
        while True:
            try:
                async with session.ws_connect(
                    config.url, ssl=tls, max_msg_size=4096
                ) as ws:
                    await ws.send_json({"token": config.token})
                    while True:
                        msg = await ws.receive(timeout=7)
                        if msg.type != aiohttp.WSMsgType.TEXT:
                            if ws.close_code == 4401:
                                raise ValueError(
                                    "연결 코드가 거부됐습니다. agent.toml과 모드를 확인하세요."
                                )
                            break
                        data = msg.json()
                        action = receiver.update(data)
                        if on_state:
                            on_state(data)
                        await handle(action)
                        change = receiver.mode_update(data)
                        if change:
                            name = data.get("owner_name")
                            await handle(
                                change, name if isinstance(name, str) else None
                            )
                        retry = 1
            except (aiohttp.ClientError, OSError, TimeoutError) as exc:
                log.warning("서버에 다시 연결합니다 (%s).", type(exc).__name__)
            if on_state:
                on_state(None)
            await handle(receiver.disconnected())
            await asyncio.sleep(retry)
            retry = min(retry * 2, 8)
