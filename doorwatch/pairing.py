"""Private LAN endpoint for the Front. No PC token, RTSP URL or images on it."""

import ipaddress
import json
import os
import secrets
import socket
import ssl
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path
from urllib.parse import urlsplit

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from .config import ServerConfig

FRONT_PORT = 8767
NETWORKS = tuple(
    ipaddress.ip_network(net)
    for net in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
)


def _lan_address(value):
    try:
        ip = ipaddress.IPv4Address(value)
        if any(ip in network for network in NETWORKS):
            return ip
    except ValueError:
        pass
    raise ValueError("front-pair --host 옵션에 이 PC의 사설 IPv4 주소를 지정하세요.")


def camera_interface(source):
    # Route lookup only. Connecting a UDP socket does not send a packet.
    target = _lan_address(urlsplit(source).hostname)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect((str(target), 554))
        return str(_lan_address(sock.getsockname()[0]))


@dataclass(frozen=True, repr=False)
class Pairing:
    host: str
    token: str
    pem: Path

    @classmethod
    def load(cls, runtime: Path):
        path = runtime / "front.json"
        if not path.is_file():
            return None
        try:
            data = json.loads(path.read_text("utf-8"))
            token = data["token"]
            if not isinstance(token, str) or len(token) < 32 or not token.isascii():
                raise ValueError
            return cls(str(_lan_address(data["host"])), token, runtime / "front.pem")
        except (ValueError, TypeError, KeyError):
            raise ValueError("Front 설정을 확인하세요.") from None

    def tls(self):
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(self.pem)
        return context

    def code(self):
        cert = x509.load_pem_x509_certificate(self.pem.read_bytes())
        pin = cert.fingerprint(hashes.SHA256()).hex()
        return f"https://{self.host}:{FRONT_PORT}#{pin}.{self.token}"


def _write_private(path, data):
    temp = path.with_suffix(path.suffix + ".tmp")
    with os.fdopen(
        os.open(temp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb"
    ) as output:
        output.write(data)
    temp.replace(path)


def prepare_pairing(host, runtime=Path(".doorwatch")):
    ip = _lan_address(host)
    current = Pairing.load(runtime)
    if current and current.host == str(ip) and current.pem.exists():
        current.tls()
        return current
    runtime.mkdir(mode=0o700, exist_ok=True)
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "DoorWatch Front")])
    now = datetime.now(UTC)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=365 * 3))
        .add_extension(
            x509.SubjectAlternativeName([x509.IPAddress(ip)]), critical=False
        )
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(
            x509.ExtendedKeyUsage([x509.ExtendedKeyUsageOID.SERVER_AUTH]),
            critical=False,
        )
        .sign(key, hashes.SHA256())
    )
    pairing = Pairing(str(ip), secrets.token_urlsafe(32), runtime / "front.pem")
    pem = serialization.Encoding.PEM
    _write_private(
        pairing.pem,
        cert.public_bytes(pem)
        + key.private_bytes(
            pem, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
        ),
    )
    _write_private(
        runtime / "front.json",
        json.dumps({"host": pairing.host, "token": pairing.token}).encode(),
    )
    return pairing


def pair_front(host):
    if host is None:
        current = Pairing.load(Path(".doorwatch"))
        host = current.host if current else camera_interface(ServerConfig.load().source)
    pairing = prepare_pairing(host)
    print("토스 프론트 2 → 인프라 제어 → DoorWatch 연결 코드 (외부 공유 금지)")
    print(pairing.code())
    print("최초 생성 또는 IP 변경 후에는 서버를 다시 시작하세요.")
