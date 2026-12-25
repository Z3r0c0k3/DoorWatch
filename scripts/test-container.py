"""Smoke-test the actual CPU image on a Docker runner without a camera or local files."""

import hashlib
import json
import ssl
import subprocess
import sys
import time
from contextlib import ExitStack, closing
from http.client import HTTPConnection, HTTPException

FRONT_IP = "10.23.45.67"  # Test certificate SAN only. All requests use loopback.
LOOPBACK = "127.0.0.1"

# Run inside the image. Return only ephemeral test data to the parent, never CI logs.
FIXTURE = """
import json, os, secrets, tomllib
from pathlib import Path

import cv2
import numpy as np
from cryptography import x509
from cryptography.hazmat.primitives.serialization import Encoding
from doorwatch.access import configure

assert os.getuid() == os.getgid() == 10001
assert cv2.videoio_registry.hasBackend(cv2.CAP_FFMPEG)
writer = cv2.VideoWriter("test.avi", cv2.VideoWriter_fourcc(*"MJPG"), 10, (320, 180))
assert writer.isOpened()
for _ in range(300):
    writer.write(np.zeros((180, 320, 3), dtype=np.uint8))
writer.release()

config = Path("server.toml")
assert tomllib.loads(config.read_text())["host"] == "0.0.0.0"
text = config.read_text().replace("source = ''", "source = 'test.avi'")
config.write_text(text)
token = tomllib.loads(Path("agent.toml").read_text())["token"]
cert = x509.load_pem_x509_certificate(Path(".doorwatch/front.pem").read_bytes())
password = secrets.token_urlsafe(24)
configure(Path(".doorwatch"), password)
print(json.dumps([token, cert.public_bytes(Encoding.PEM).decode("ascii"), password]))
"""


def docker(*args, stdin=None):
    # Never print stdout, which may include an ephemeral pairing code.
    return subprocess.run(
        ["docker", *args],
        input=stdin,
        text=True,
        stdout=subprocess.PIPE,
        check=True,
        timeout=90,
    ).stdout.strip()


def port(container, service):
    address = docker("port", container, f"{service}/tcp")
    host, number = address.rsplit(":", 1)
    assert host == LOOPBACK
    return int(number)


def request(number, path, token=None, body=None, tls=None):
    with closing(HTTPConnection(LOOPBACK, number, timeout=5)) as conn:
        if tls:
            conn.connect()
            conn.sock = tls.wrap_socket(conn.sock, server_hostname=FRONT_IP)
        if body is not None:
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            conn.request("POST", path, json.dumps(body), headers)
        else:
            conn.request("GET", path)
        response = conn.getresponse()
        if response.status != 200:
            raise RuntimeError(f"{path} returned HTTP {response.status}")
        return json.loads(response.read())


def check(container, token, cert, code, password):
    pc = port(container, 8765)
    front = port(container, 8767)
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        try:
            info = request(pc, "/info")
            assert info["demo"] is False
            state = request(pc, "/api/mode", token, {})
            # A blank frame yields clear only after the real decoder and NanoDet run.
            if state["status"] == "clear":
                break
        except (OSError, HTTPException):
            pass  # Docker may publish the ephemeral port before aiohttp is listening.
        time.sleep(0.5)
    else:
        raise RuntimeError("CPU camera pipeline never reached clear")

    url, auth = code.split("#")
    assert url == f"https://{FRONT_IP}:8767"
    pin, front_token = auth.split(".")
    assert pin == hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()
    tls = ssl.create_default_context(cadata=cert)
    state = request(pc, "/api/mode", token, {"mode": "disarmed"})
    assert state["armed"] is False
    report = {"registered": False, "present": None}
    state = request(front, "/api/front", front_token, report, tls)
    assert state["front_online"] and state["mode"] == "disarmed"
    assert request(front, "/api/access", tls=tls)["enabled"]
    login = {"client": "front", "password": password}
    session = request(front, "/api/login", body=login, tls=tls)["token"]
    for mode in ("armed", "disarmed", "auto"):
        state = request(front, "/api/mode", session, {"mode": mode}, tls)
        assert state["mode"] == mode
        assert request(pc, "/api/mode", token, {})["mode"] == mode
        if mode != "auto":
            assert state["code"] == ("green" if mode == "armed" else "idle")
    docker("exec", container, "python", "-m", "doorwatch", "healthcheck")


def main(image):
    with ExitStack() as cleanup:
        volume = docker("volume", "create")
        cleanup.callback(docker, "volume", "rm", volume)
        options = (
            "run",
            "--pull=never",
            "--read-only",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=64m,mode=1777",
            "--mount",
            f"type=volume,src={volume},dst=/data",
        )
        offline = (*options, "--rm", "--network=none")
        docker(*offline, image, "init")
        result = docker(*offline, image, "front-pair", "--host", FRONT_IP)
        code = next(line for line in result.splitlines() if line.startswith("https://"))
        token, cert, password = json.loads(
            docker(
                *offline,
                "--entrypoint=python",
                "-i",
                image,
                "-",
                stdin=FIXTURE,
            )
        )
        container = docker(
            *options,
            "-d",
            "-e",
            "DOORWATCH_FRONT_BIND=0.0.0.0",
            "-p",
            f"{LOOPBACK}::8765",
            "-p",
            f"{LOOPBACK}::8767",
            image,
        )
        # Remove this test container synchronously before deleting its named volume.
        cleanup.callback(docker, "rm", "--force", container)
        check(container, token, cert, code, password)
        docker("stop", "--timeout=15", container)
    print(
        "CPU video, inference, PC control, HTTPS login, Front modes and health check passed"
    )


if __name__ == "__main__":
    main(sys.argv[1])
