"""Run from the project directory using python -m doorwatch."""

import argparse
import asyncio
import logging
import ssl
import sys
from pathlib import Path

from aiohttp import web

from .config import DEMO_PORT, MODEL, AgentConfig, ServerConfig, initialize
from .guard import MODES
from .server import create_app

log = logging.getLogger(__name__)


def main():
    parser = argparse.ArgumentParser(
        prog="doorwatch", description="방문 감지와 로컬 알림"
    )
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("init", help="서버와 PC 연결 설정 생성")
    commands.add_parser("model", help="사람 감지 모델 설치 및 검증")
    check = commands.add_parser(
        "check", help="사진을 순서대로 비교하거나 카메라 한 장면 확인"
    )
    check.add_argument(
        "images",
        type=Path,
        nargs="*",
        help="로컬 사진 파일. 생략하면 카메라 첫 장면 사용",
    )
    region = commands.add_parser("region", help="로컬 창에서 문 앞의 감지 범위 선택")
    region.add_argument("--image", type=Path, help="카메라 대신 구도를 확인할 사진")
    commands.add_parser("serve", help="카메라 감지 및 허브 서버 실행")
    commands.add_parser("healthcheck", help="HTTP 또는 HTTPS 서버 응답 확인")
    commands.add_parser("demo", help="이 PC에서 모의 경보와 실제 카메라 테스트 실행")
    mode = commands.add_parser("mode", help="PC에서 경계 모드 설정 또는 조회")
    mode.add_argument(
        "mode",
        choices=(*MODES, "status"),
        default="status",
        nargs="?",
        help="수동 경계(armed), 수동 해제(disarmed), 자동(auto), 현재 상태(status)",
    )
    front = commands.add_parser("front-pair", help="토스 프론트 연결 설정")
    front.add_argument("--host", help="토스 프론트에서 접속할 서버 주소")
    password = commands.add_parser(
        "password", help="PC·브라우저·프론트 공통 비밀번호 설정"
    )
    password.add_argument("--host", help="최초 설정 시 사용할 서버의 사설 IPv4")
    agent = commands.add_parser("agent", help="PC 알림 수신 · 기본값은 미리보기")
    agent.add_argument("--demo", action="store_true", help="로컬 데모 서버에 연결")
    agent.add_argument(
        "--apply", action="store_true", help="실제 창 전환과 시스템 알림 켜기"
    )
    args = parser.parse_args()
    logging.basicConfig(
        level=logging.INFO, format="%(asctime)s  %(message)s", datefmt="%H:%M:%S"
    )

    if args.command == "init":
        initialize()
        print(
            "server.toml과 agent.toml을 생성했습니다. server.toml에 RTSP 내부 주소를 넣으세요."
        )
        return
    if args.command == "password":
        from .access import set_password

        set_password(args.host)
        return
    if args.command == "front-pair":
        from .pairing import pair_front

        pair_front(args.host)
        return
    if args.command == "mode":
        from .agent import request_mode

        print(asyncio.run(request_mode(AgentConfig.load(), args.mode)))
        return
    if args.command == "healthcheck":
        from .health import probe

        if not asyncio.run(probe(ServerConfig.load())):
            raise SystemExit(1)
        return
    demo = args.command == "demo"
    if args.command == "agent":
        from .agent import run_agent

        if args.demo:
            space = AgentConfig.load().space if Path("agent.toml").is_file() else 1
            config = AgentConfig(f"ws://127.0.0.1:{DEMO_PORT}/ws", "", space)
        else:
            config = AgentConfig.load()
        if args.apply:
            if sys.platform == "win32":
                import pythoncom  # noqa: F401
                import win32com.client  # noqa: F401
                import windows_toasts  # noqa: F401
            elif sys.platform != "darwin":
                raise ValueError("실제 화면 전환은 Windows 또는 macOS에서 실행하세요.")
            log.info("화면 전환 및 알림 사용 중")
        else:
            log.info("미리보기 · 실제 창과 OS 알림은 변경하지 않습니다.")
        asyncio.run(run_agent(config, demo=args.demo, apply=args.apply))
        return

    if demo:
        server = ServerConfig(source="", token="", port=DEMO_PORT)
        monitor = None
    else:
        from .vision import download_model, monitor

        if args.command == "model":
            download_model(MODEL)
            print("NanoDet 모델 확인 완료")
            return
        server = (
            ServerConfig.settings()
            if (args.command == "check" and args.images)
            or (args.command == "region" and args.image)
            else ServerConfig.load()
        )
        if args.command == "region":
            from .region import select_region

            select_region(server, args.image)
            return
        if not MODEL.is_file():
            raise ValueError(
                "먼저 uv run --extra vision python -m doorwatch model 을 실행하세요."
            )
        if args.command == "check":
            from .vision import check_frames

            check_frames(server, args.images)
            return
        download_model(MODEL)  # Existing weights are verified locally before binding.
        if server.layout == "door_gap":
            log.info(
                "Code Yellow · 문 이동 %gpx / Code Red · 문틈 변화 %dpx²",
                server.motion_pixels,
                server.gap_area,
            )
        log.info("사람 감지 · 연속 %d회", server.hits)

    tls = None
    if server.cert_file:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(server.cert_file, server.key_file)
    elif server.host != "127.0.0.1":
        log.warning(
            "HTTP/WS에서는 연결 코드가 암호화되지 않습니다. 신뢰할 수 있는 LAN에서만 사용하세요."
        )
    if demo:
        log.info(
            "로컬 데모 · 감지 테스트는 모의 경보, 실제 카메라 테스트는 해당 탭에서만 동작합니다."
        )
    web.run_app(
        create_app(
            server,
            demo=demo,
            monitor=monitor,
            runtime=None if demo else Path(".doorwatch"),
        ),
        host=server.host,
        port=server.port,
        ssl_context=tls,
        access_log=None,
    )


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except ImportError as exc:
        sys.exit(
            f"실행 모듈({exc.name})을 불러오지 못했습니다. uv sync --all-extras 를 확인하세요."
        )
    except ValueError as exc:
        sys.exit(str(exc))
    except OSError as exc:
        sys.exit(
            f"실행 실패 ({type(exc).__name__}). 설정 파일, 네트워크, 포트를 확인하세요."
        )
