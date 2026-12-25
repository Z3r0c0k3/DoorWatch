"""One local detector, one current state, multiple independent subscribers."""

import asyncio
import json
import logging
import os
import secrets
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path

from aiohttp import WSMsgType, web

from .access import COOKIE, Access
from .config import MODEL, ServerConfig
from .guard import MODES, Guard
from .pairing import FRONT_PORT, Pairing

log = logging.getLogger(__name__)
STALE_SECONDS = 6


class Door:
    """Mutated only on the event loop. Each visit has one ID across reconnects."""

    def __init__(
        self, config: ServerConfig, demo=False, runtime=None, *, preview=False
    ):
        self.config = config
        self.demo = demo
        self.preview = preview
        self.guard = Guard(runtime)
        self.access = (
            Access(runtime) if runtime and (runtime / "access.json").is_file() else None
        )
        self.status = "clear" if demo else "starting"
        self.reason = None
        self.event_id = None
        self.last_person_at = None
        self.gap_px: int | None = None
        self.hits = 0
        self.last_frame = time.monotonic()
        self.last_hit = 0.0
        self.last_motion = None
        self.listeners: dict[web.WebSocketResponse, asyncio.Queue] = {}

    @property
    def code(self):
        # Keep the existing camera status vocabulary for older receivers.
        # Only Red is an active visit. Yellow never has an event ID.
        if self.status in ("starting", "offline"):
            return "black"
        if not self.guard.armed:
            return "idle"
        if self.status == "person":
            return "red"
        return "yellow" if self.reason == "door" else "green"

    def snapshot(self):
        return {
            "type": "state",
            "status": self.status,
            "code": self.code,
            "reason": self.reason,
            "demo": self.demo,
            "event_id": self.event_id,
            "last_person_at": self.last_person_at,
            **(
                {}
                if self.demo or self.preview
                else dict(self.guard.snapshot(), owner_name=self.config.owner_name)
            ),
        }

    def guard_changed(self, before):
        if not self.guard.armed:
            self.hits = 0
            self.last_motion = None
            if self.reason is not None:
                self.transition("clear")
                return
        if before != self.guard.snapshot():
            self.broadcast()

    def transition(self, status: str, reason: str | None = None):
        # A gap event followed by a confirmed person is still the same visit.
        if status == self.status and (status == "person" or reason == self.reason):
            return
        self.status = status
        self.reason = reason
        self.event_id = secrets.token_hex(12) if status == "person" else None
        if status == "person":
            self.last_person_at = time.time_ns() // 1_000_000
        log.info("상태 변경 · %s · %s", self.code, reason or status)
        self.broadcast()

    def broadcast(self):
        # Keep a hit even if a disconnect follows it in the very same event-loop tick.
        state = self.snapshot()
        for pending in self.listeners.values():
            if pending.full():
                pending.get_nowait()
            pending.put_nowait(state)

    def observe(self, present: bool | str | None):
        now = time.monotonic()
        if present is None:
            self.hits = 0
            self.last_motion = None
            self.gap_px = None
            self.transition("offline")
            return
        self.last_frame = now
        if not self.guard.armed:
            self.hits = 0
            self.last_motion = None
            self.transition("clear")
            return

        if present == "gap":
            self.last_hit = now
            self.transition("person", "gap")
        elif present is True:
            self.last_hit = now
            self.hits += 1
            if self.demo or self.hits >= self.config.hits:
                self.transition("person", "person")
        else:
            # The door detector runs between inference samples. Wind must not
            # break a run of person hits or extend the hold time for a Red.
            if present == "door":
                self.last_motion = now
            elif present is False:
                self.hits = 0
            else:
                return
            hold = self.config.clear_seconds
            if self.status == "person" and now - self.last_hit < hold:
                return
            recent = self.last_motion is not None and now - self.last_motion < hold
            self.transition("clear", "door" if recent else None)

    async def send_states(self, ws, pending, *, preview=False, authorized=None):
        # A slow hub cannot hold up an alert for either computer.
        while not ws.closed:
            try:
                async with asyncio.timeout(2):
                    state = await pending.get()
            except TimeoutError:
                state = self.snapshot()
            # Check after the wait, before sending even a queued event. The
            # periodic snapshot also closes idle sessions within two seconds.
            if authorized is not None and not authorized():
                await ws.close(code=4401, message=b"Session expired")
                return
            if preview:
                state = dict(state, layout=self.config.layout, gap_px=self.gap_px)
            try:
                async with asyncio.timeout(3):
                    await ws.send_json(state)
            except (TimeoutError, ConnectionError):
                await ws.close()
                return

    async def subscribe(self, request):
        origin = request.headers.get("Origin")
        if origin is not None and origin != f"{request.scheme}://{request.host}":
            raise web.HTTPForbidden()
        if self.demo and request.host.split(":")[0].lower() not in {
            "127.0.0.1",
            "localhost",
        }:
            raise web.HTTPForbidden()
        ws = web.WebSocketResponse(max_msg_size=1024, heartbeat=10, compress=False)
        await ws.prepare(request)

        def session_valid():
            return self.access is not None and self.access.authorized(
                request, token, "pc"
            )

        try:
            first = await ws.receive(timeout=5)
            auth = first.json() if first.type == WSMsgType.TEXT else None
            token = auth.get("token") if isinstance(auth, dict) else None
            legacy = (
                isinstance(token, str)
                and token.isascii()
                and secrets.compare_digest(token, self.config.token)
            )
            valid = legacy or session_valid()
        except (ValueError, TimeoutError):
            valid = False
        if not valid:
            await ws.close(code=4401, message=b"Invalid code")
            return ws

        pending = self.listeners[ws] = asyncio.Queue(maxsize=4)
        pending.put_nowait(self.snapshot())
        sender = asyncio.create_task(
            self.send_states(ws, pending, authorized=None if legacy else session_valid)
        )
        try:
            async for msg in ws:
                if msg.type != WSMsgType.TEXT or not self.demo:
                    break
                try:
                    command = json.loads(msg.data)
                except ValueError:
                    break
                if not isinstance(command, dict) or command.get("type") != "simulate":
                    break
                reason = command.get("reason", "person")
                if reason not in ("person", "door", "gap") or command.keys() - {
                    "type",
                    "reason",
                }:
                    break
                if self.status == "clear":
                    self.observe(True if reason == "person" else reason)
        finally:
            self.listeners.pop(ws, None)
            sender.cancel()
            await asyncio.gather(sender, return_exceptions=True)
        return ws

    async def watch(self):
        while True:
            await asyncio.sleep(0.25)
            if self.demo:
                self.observe(False)
            elif time.monotonic() - self.last_frame > STALE_SECONDS:
                self.observe(None)

    @asynccontextmanager
    async def monitoring(self, monitor, frames=None):
        """Share the live detector lifecycle, but never share preview listeners."""
        loop = asyncio.get_running_loop()
        stop = threading.Event()
        config = self.config

        def emit(value):
            if not stop.is_set():
                loop.call_soon_threadsafe(self.observe, value)

        def latest(jpeg):
            if frames.full():
                frames.get_nowait()
            frames.put_nowait(jpeg)

        def preview(jpeg):
            if jpeg and not stop.is_set():
                loop.call_soon_threadsafe(latest, jpeg)

        def gap_info(pixels: int | None):
            if not stop.is_set():
                loop.call_soon_threadsafe(setattr, self, "gap_px", pixels)

        preview_options = (
            {"preview": preview, "gap_info": gap_info} if frames is not None else {}
        )

        def run():
            try:
                monitor(
                    config.source,
                    MODEL,
                    tuple(config.roi),
                    config.threshold,
                    config.fps,
                    emit,
                    stop,
                    motion_pixels=config.motion_pixels
                    if config.layout == "door_gap"
                    else None,
                    gap_area=config.gap_area,
                    **preview_options,
                )
            except Exception as exc:  # noqa: BLE001 - decoder errors may contain credentials
                log.error(
                    "영상 처리 중단 (%s). 모델과 설정을 확인하세요.", type(exc).__name__
                )
                emit(None)
                if frames is not None:
                    loop.call_soon_threadsafe(latest, None)

        worker = None
        if not self.demo:
            worker = threading.Thread(target=run, daemon=True, name="door-camera")
            worker.start()
        watch = asyncio.create_task(self.watch())
        try:
            yield
        finally:
            stop.set()
            watch.cancel()
            await asyncio.gather(watch, return_exceptions=True)
            if worker:
                await asyncio.to_thread(worker.join, 6)


async def _send_frames(ws, frames):
    while not ws.closed:
        jpeg = await frames.get()
        if jpeg is None:
            await ws.send_json(
                {
                    "type": "error",
                    "message": "영상 처리 중단 · 모델과 설정을 확인하세요.",
                }
            )
            await ws.close()
            return
        try:
            async with asyncio.timeout(3):
                await ws.send_bytes(jpeg)
        except (TimeoutError, ConnectionError):
            await ws.close()
            return


async def _preview(ws, monitor):
    # Read on each explicit start, including after a user fixes server.toml.
    try:
        config = ServerConfig.load()
        if not config.source.lower().startswith(("rtsp://", "rtsps://")):
            raise ValueError(
                "실제 카메라 테스트에는 server.toml의 RTSP 내부 주소가 필요합니다."
            )
        if monitor is None:
            from .vision import monitor

            if not MODEL.is_file():
                raise ValueError(
                    "먼저 uv run --extra vision python -m doorwatch model 을 실행하세요."
                )
    except (ValueError, ImportError, OSError) as exc:
        if isinstance(exc, ImportError):
            message = (
                "uv run --extra vision python -m doorwatch demo 로 다시 시작하세요."
            )
        elif isinstance(exc, OSError):
            message = "server.toml을 읽을 수 없습니다. 설정 파일과 권한을 확인하세요."
        else:
            message = str(exc)
        await ws.send_json({"type": "error", "message": message})
        return

    # This isolated Door has no /ws route. Even an --apply demo agent
    # cannot receive a camera alert, nor can it request a JPEG.
    camera = Door(config, preview=True)
    pending = camera.listeners[ws] = asyncio.Queue(maxsize=4)
    pending.put_nowait(camera.snapshot())
    frames = asyncio.Queue(maxsize=1)
    async with camera.monitoring(monitor, frames):
        states = asyncio.create_task(camera.send_states(ws, pending, preview=True))
        images = asyncio.create_task(_send_frames(ws, frames))
        try:
            await ws.receive()  # No commands after start. A close ends capture.
        finally:
            states.cancel()
            images.cancel()
            await asyncio.gather(states, images, return_exceptions=True)


async def _payload(request, token, access=None, *roles):
    origin = request.headers.get("Origin")
    if origin is not None and origin != f"{request.scheme}://{request.host}":
        raise web.HTTPForbidden()
    auth = request.headers.get("Authorization", "")
    legacy = (
        token and auth.isascii() and secrets.compare_digest(auth, f"Bearer {token}")
    )
    if not legacy and not (
        access
        and auth.startswith("Bearer ")
        and access.authorized(request, auth[7:], *roles)
    ):
        raise web.HTTPUnauthorized()
    if request.content_type != "application/json":
        raise web.HTTPUnsupportedMediaType()
    try:
        payload = await request.json()
    except (ValueError, LookupError, RecursionError):
        raise web.HTTPBadRequest() from None
    if type(payload) is not dict:
        raise web.HTTPBadRequest()
    return payload


def _reply(door):
    return web.json_response(door.snapshot(), headers={"Cache-Control": "no-store"})


async def hub(request):
    return web.Response(
        body=Path(__file__).with_name("hub.html").read_bytes(),
        content_type="text/html",
        charset="utf-8",
        headers={
            "Cache-Control": "no-store",
            "X-Frame-Options": "DENY",
            "Content-Security-Policy": (
                "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                "connect-src 'self' ws: wss:; img-src 'self' data: blob:; base-uri 'none'; form-action 'none'"
            ),
        },
    )


async def _mode(door, request, token, *roles):
    body = await _payload(request, token, door.access, *roles)
    if body:
        if set(body) != {"mode"} or body["mode"] not in MODES:
            raise web.HTTPBadRequest()
        before = door.guard.snapshot()
        try:
            door.guard.select(body["mode"])
        except OSError:
            raise web.HTTPServiceUnavailable() from None
        door.guard_changed(before)
    return _reply(door)


def front_app(door, token):
    """HTTPS login, mode control and the isolated Front reporting endpoint."""

    async def report(request):
        body = await _payload(request, token, door.access, "front")
        if (
            set(body) != {"registered", "present"}
            or type(body["registered"]) is not bool
        ):
            raise web.HTTPBadRequest()
        present = body["present"]
        if present is not None and (
            type(present) is not bool or not body["registered"]
        ):
            raise web.HTTPBadRequest()
        before = door.guard.snapshot()
        door.guard.report(body["registered"], present)
        door.guard_changed(before)
        return _reply(door)

    app = web.Application(client_max_size=1024)

    async def mode(request):
        return await _mode(door, request, token, "pc", "front")

    async def info(request):
        return web.json_response({"demo": False}, headers={"Cache-Control": "no-store"})

    async def access_info(request):
        return web.json_response(
            {
                "enabled": True,
                "signed_in": door.access.valid(request.cookies.get(COOKIE), "web"),
            },
            headers={"Cache-Control": "no-store"},
        )

    app.router.add_post("/api/front", report)
    app.router.add_post("/api/mode", mode)
    if door.access:
        app.router.add_get("/", hub)
        app.router.add_get("/info", info)
        app.router.add_get("/api/access", access_info)
        app.router.add_post("/api/login", door.access.login)
        app.router.add_post("/api/logout", door.access.logout)
        app.router.add_get("/ws", door.subscribe)
    return app


async def _front_service(door, runtime):
    runner = None
    try:
        pairing = Pairing.load(runtime)
        if pairing:
            runner = web.AppRunner(front_app(door, pairing.token), access_log=None)
            await runner.setup()
            # The certificate names the LAN address used by the Front. In a
            # bridged container this address belongs to the host, not the service.
            bind = os.environ.get("DOORWATCH_FRONT_BIND") or pairing.host
            await web.TCPSite(
                runner, bind, FRONT_PORT, ssl_context=pairing.tls()
            ).start()
            log.info("DoorWatch HTTPS 연결 대기 · 포트 %d", FRONT_PORT)
    except (OSError, ValueError):
        log.error(
            "Front 연결을 시작하지 못했습니다. front-pair 설정과 PC의 사설 주소를 확인하세요."
        )
    try:
        yield
    finally:
        if runner:
            await runner.cleanup()


def create_app(config: ServerConfig, *, demo=False, monitor=None, runtime=None):
    door = Door(config, demo, None if demo else runtime)
    app = web.Application(client_max_size=1024)
    previews = set()
    busy = asyncio.Lock()

    async def info(request):
        return web.json_response({"demo": demo}, headers={"Cache-Control": "no-store"})

    async def access_info(request):
        if door.access:
            pair = Pairing.load(runtime)
            if pair:
                return web.json_response(
                    {"enabled": True, "url": f"https://{pair.host}:{FRONT_PORT}"},
                    headers={"Cache-Control": "no-store"},
                )
        return web.json_response(
            {"enabled": False}, headers={"Cache-Control": "no-store"}
        )

    async def mode(request):
        return await _mode(door, request, config.token, "pc")

    async def lifecycle(app):
        async with door.monitoring(monitor):
            yield

    async def camera_test(request):
        if (
            request.remote != "127.0.0.1"
            or request.host.split(":")[0].lower() not in {"127.0.0.1", "localhost"}
            or request.headers.get("Origin") != f"{request.scheme}://{request.host}"
        ):
            raise web.HTTPForbidden()
        ws = web.WebSocketResponse(max_msg_size=256, heartbeat=10, compress=False)
        await ws.prepare(request)
        previews.add(ws)
        try:
            try:
                msg = await ws.receive(timeout=5)
                if msg.type != WSMsgType.TEXT or msg.json() != {"type": "start"}:
                    return ws
            except (ValueError, TimeoutError):
                return ws
            if busy.locked():
                await ws.send_json(
                    {
                        "type": "error",
                        "message": "이미 카메라를 테스트 중입니다. 기존 테스트를 종료한 후 다시 시도하세요.",
                    }
                )
            else:
                async with busy:
                    await _preview(ws, monitor)
        finally:
            previews.discard(ws)
            await ws.close()
        return ws

    async def shutdown(app):
        await asyncio.gather(
            *(ws.close(code=1001) for ws in previews.union(door.listeners))
        )

    app.router.add_get("/", hub)
    app.router.add_get("/info", info)
    app.router.add_get("/ws", door.subscribe)
    if demo:
        app.router.add_get("/camera", camera_test)
    else:
        app.router.add_post("/api/mode", mode)
        app.router.add_get("/api/access", access_info)
        if runtime:
            app.cleanup_ctx.append(lambda app: _front_service(door, runtime))
    app.cleanup_ctx.append(lifecycle)
    app.on_shutdown.append(shutdown)
    return app
