"""Token auth, per-client rate limit and small helpers."""
from __future__ import annotations

import hmac
import threading
import time
from collections import deque

from fastapi import HTTPException, Request

from .config import Settings


def _client_id(request: Request) -> str:
    # Do not log the token. Use a short hash of the bearer value, never the value itself.
    auth = request.headers.get("authorization", "")
    token = auth[7:].strip() if auth.lower().startswith("bearer ") else ""
    host = request.client.host if request.client else "unknown"
    if token:
        return "tok:" + _short_hash(token) + "@" + host
    return "ip:" + host


def _short_hash(value: str) -> str:
    import hashlib

    return hashlib.sha256(value.encode("utf-8")).hexdigest()[:12]


class RateLimiter:
    """Sliding window per client. Returns Retry-After seconds or 0 when allowed."""

    def __init__(self, per_min: int):
        self.per_min = per_min
        self._lock = threading.Lock()
        self._hits: dict[str, deque[float]] = {}
        self._last_cleanup = 0.0
        self._max_clients = 4096

    def check(self, client: str) -> int:
        if self.per_min <= 0:
            return 0
        now = time.time()
        with self._lock:
            # Bound memory if insecure-local mode receives many distinct peer addresses.
            if now - self._last_cleanup >= 30.0 or len(self._hits) >= self._max_clients:
                cutoff = now - 60.0
                for key, hits in list(self._hits.items()):
                    while hits and hits[0] <= cutoff:
                        hits.popleft()
                    if not hits:
                        self._hits.pop(key, None)
                while len(self._hits) >= self._max_clients:
                    self._hits.pop(next(iter(self._hits)))
                self._last_cleanup = now
            q = self._hits.setdefault(client, deque())
            while q and q[0] <= now - 60.0:
                q.popleft()
            if len(q) >= self.per_min:
                retry = max(1, int(60.0 - (now - q[0])) + 1)
                return retry
            q.append(now)
            return 0


def require_auth(request: Request, settings: Settings) -> str:
    """Returns the client id for rate limiting. Raises 401 on a missing or wrong token."""
    if settings.allow_insecure and not settings.token:
        return _client_id(request)
    header = request.headers.get("authorization", "")
    given = header[7:].strip() if header.lower().startswith("bearer ") else ""
    expected = settings.token
    ok = bool(given) and bool(expected) and hmac.compare_digest(given.encode("utf-8"), expected.encode("utf-8"))
    if not ok:
        raise HTTPException(
            status_code=401,
            detail="Missing or wrong AETHER voice server token",
            headers={"WWW-Authenticate": "Bearer"},
        )
    return _client_id(request)


def enforce_rate(request: Request, limiter: RateLimiter, settings: Settings) -> str:
    client = require_auth(request, settings)
    retry = limiter.check(client)
    if retry:
        raise HTTPException(
            status_code=429,
            detail="Rate limit reached. Try again later.",
            headers={"Retry-After": str(retry)},
        )
    return client
