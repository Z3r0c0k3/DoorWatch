"""Check only the service. A temporary RTSP outage must not restart it."""

import hashlib
from pathlib import Path

import aiohttp
from cryptography import x509
from cryptography.hazmat.primitives.serialization import Encoding

from .config import ServerConfig


async def probe(config: ServerConfig) -> bool:
    host = "127.0.0.1" if config.host == "0.0.0.0" else config.host
    scheme = "https" if config.cert_file else "http"
    try:
        tls = True
        if config.cert_file:
            leaf = x509.load_pem_x509_certificate(Path(config.cert_file).read_bytes())
            tls = aiohttp.Fingerprint(
                hashlib.sha256(leaf.public_bytes(Encoding.DER)).digest()
            )
        async with (
            aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=4)) as session,
            session.get(
                f"{scheme}://{host}:{config.port}/info",
                allow_redirects=False,
                ssl=tls,
            ) as response,
        ):
            return response.status == 200 and await response.json() == {"demo": False}
    except (OSError, ValueError, aiohttp.ClientError):
        return False
