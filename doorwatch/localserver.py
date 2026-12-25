"""Optional camera service in the desktop application, independent of the UI loop."""

import asyncio
import ssl
import threading
from pathlib import Path

from aiohttp import web

from .config import MODEL, ServerConfig, initialize
from .pairing import Pairing, camera_interface, prepare_pairing
from .paths import data_dir
from .server import create_app


class LocalServer:
    def __init__(self):
        self.root = data_dir()
        self.path = self.root / "server.toml"
        self.runtime = self.root / ".doorwatch"
        self._thread = None
        self._stop = threading.Event()
        self._ready = threading.Event()
        self._failed = False

    @property
    def running(self):
        return bool(
            self._thread
            and self._thread.is_alive()
            and self._ready.is_set()
            and not self._failed
        )

    def setup(self) -> Path:
        if not self.path.exists():
            if (self.root / "agent.toml").exists():
                raise ValueError(
                    "기존 PC 설정이 있습니다. 같은 연결 코드의 server.toml을 설정 폴더로 가져오세요."
                )
            try:
                initialize(self.root)
            except OSError:
                raise ValueError("앱 설정 폴더에 파일을 만들 수 없습니다.") from None
        return self.path

    def pair(self) -> str:
        try:
            pairing = Pairing.load(self.runtime)
            if pairing is None:
                target = camera_interface(ServerConfig.load(self.path).source)
                pairing = prepare_pairing(target, self.runtime)
            return pairing.code()
        except OSError:
            raise ValueError(
                "프론트 연결 설정과 server.toml의 카메라 주소를 확인하세요."
            ) from None

    def start(self):
        if self._thread and self._thread.is_alive():
            if self.running:
                return
            raise ValueError("서버가 시작 또는 종료 중입니다.")
        try:
            config = ServerConfig.load(self.path)
        except OSError:
            raise ValueError("설정 폴더에 server.toml을 준비하세요.") from None
        self._stop.clear()
        self._ready.clear()
        self._failed = False

        def worker():
            try:
                asyncio.run(self._run(config))
            except Exception:  # noqa: BLE001 - decoder errors can contain RTSP credentials
                self._failed = True
            finally:
                self._ready.set()

        self._thread = threading.Thread(
            target=worker, daemon=True, name="DoorWatch server"
        )
        self._thread.start()
        if not self._ready.wait(20) or not self.running:
            self._stop.set()
            raise ValueError(
                "서버 시작 실패. 이미 실행 중인 서버, 설정, 모델 파일 및 포트를 확인하세요."
            )

    async def _run(self, config):
        from .vision import _verify, monitor

        _verify(MODEL.read_bytes())
        tls = None
        if config.cert_file:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(
                self.root / config.cert_file, self.root / config.key_file
            )
        runner = web.AppRunner(
            create_app(config, monitor=monitor, runtime=self.runtime),
            access_log=None,
            shutdown_timeout=3,
        )
        await runner.setup()
        try:
            await web.TCPSite(runner, config.host, config.port, ssl_context=tls).start()
            self._ready.set()
            while not self._stop.is_set():
                await asyncio.sleep(0.15)
        finally:
            await runner.cleanup()

    def stop(self):
        self._stop.set()
        if self._thread:
            self._thread.join(10)
            if self._thread.is_alive():
                raise ValueError("서버가 아직 종료 중입니다.")
