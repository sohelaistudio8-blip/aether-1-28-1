"""Token authentication + local-first / HTTPS-for-remote rule."""
from __future__ import annotations

import hmac
import ipaddress
import os
from typing import Optional

from fastapi import HTTPException, Request, WebSocket

from .config import Settings

LOCAL_HOSTS = {"127.0.0.1", "::1", "localhost", "testclient"}


def token_ok(expected: str, given: Optional[str]) -> bool:
    if not expected or not given:
        return False
    return hmac.compare_digest(expected.encode("utf-8"), given.strip().encode("utf-8"))


def bearer_from_header(value: Optional[str]) -> Optional[str]:
    if not value:
        return None
    value = value.strip()
    if not value.lower().startswith("bearer "):
        return None
    token = value[7:].strip()
    return token or None


def _trusted_proxy(host: Optional[str]) -> bool:
    """Only trust forwarded-proto from an explicitly trusted reverse proxy.

    Defaults include loopback for a local reverse proxy. Remote/container proxy IPs must be
    configured in OMNIDESK_TRUSTED_PROXY_IPS (comma-separated IPs/CIDRs); never trust every peer.
    """
    if not host:
        return False
    configured = os.environ.get("OMNIDESK_TRUSTED_PROXY_IPS", "127.0.0.1,::1").split(",")
    try:
        peer = ipaddress.ip_address(host.strip())
    except ValueError:
        return False
    for item in configured:
        item = item.strip()
        if not item:
            continue
        try:
            if peer in ipaddress.ip_network(item, strict=False):
                return True
        except ValueError:
            continue
    return False


def is_local_client(host: Optional[str]) -> bool:
    """Recognize loopback and RFC1918/ULA peers for an explicitly local-first deployment.

    Private-network HTTP is convenient for a phone talking to a home PC, but it is not safe on
    untrusted Wi-Fi. Use HTTPS or a trusted VPN when the LAN itself is not trusted.
    """
    if not host:
        return False
    value = host.strip().lower()
    if value in LOCAL_HOSTS:
        return True
    try:
        peer = ipaddress.ip_address(value)
    except ValueError:
        return False
    if peer.is_loopback:
        return True
    private_v4 = (
        ipaddress.ip_network("10.0.0.0/8"),
        ipaddress.ip_network("172.16.0.0/12"),
        ipaddress.ip_network("192.168.0.0/16"),
    )
    private_v6 = ipaddress.ip_network("fc00::/7")
    return any(peer in network for network in private_v4) or peer in private_v6


def is_secure_request(request: Request) -> bool:
    if request.url.scheme == "https":
        return True
    peer = request.client.host if request.client else None
    proto = (request.headers.get("x-forwarded-proto") or "").split(",")[0].strip().lower()
    return proto == "https" and _trusted_proxy(peer)


def check_transport(settings: Settings, host: Optional[str], secure: bool) -> None:
    """Local requests may use plain HTTP. Remote requests need HTTPS unless explicitly allowed."""
    if not settings.require_https_remote:
        return
    if is_local_client(host):
        return
    if secure:
        return
    if settings.allow_insecure_remote:
        return
    raise HTTPException(
        status_code=403,
        detail="HTTPS is required for remote OMNIDESK connections. Put the backend behind HTTPS (reverse proxy / TLS) or set OMNIDESK_ALLOW_INSECURE_REMOTE=1 only for a trusted private network.",
    )


def require_token(request: Request, settings: Settings) -> str:
    """FastAPI dependency factory result: returns the actor name ('owner')."""
    given = bearer_from_header(request.headers.get("authorization"))
    if not token_ok(settings.token, given):
        raise HTTPException(status_code=401, detail="Missing or wrong OMNIDESK token")
    return "owner"


def check_request_sync(request: Request, settings: Settings) -> str:
    host = request.client.host if request.client else None
    check_transport(settings, host, is_secure_request(request))
    given = bearer_from_header(request.headers.get("authorization"))
    if not token_ok(settings.token, given):
        raise HTTPException(status_code=401, detail="Missing or wrong OMNIDESK token")
    return "owner"


async def check_websocket(ws: WebSocket, settings: Settings) -> bool:
    """Authenticates a WebSocket using its Authorization header and enforces HTTPS."""
    host = ws.client.host if ws.client else None
    proto = (ws.headers.get("x-forwarded-proto") or "").split(",")[0].strip().lower()
    peer = ws.client.host if ws.client else None
    secure = ws.url.scheme == "wss" or (proto == "https" and _trusted_proxy(peer))
    try:
        check_transport(settings, host, secure)
    except HTTPException:
        await ws.close(code=4403)
        return False
    # Query strings are commonly logged by reverse proxies and browser history; credentials
    # must stay in the Authorization header only.
    given = bearer_from_header(ws.headers.get("authorization"))
    if not token_ok(settings.token, given):
        await ws.close(code=4401)
        return False
    return True
