"""Model-independent regression tests for voice-server security and reliability fixes."""
from __future__ import annotations

import asyncio
import threading
from pathlib import Path
from types import SimpleNamespace

import pytest

from app.cache import AudioCache
from app.engines import EngineManager, SynthesisError, SynthesisResult
from app.security import RateLimiter
from app.store import QueueCapacityExceeded, Store


def test_workspace_symlink_and_symlink_file_are_rejected(tmp_path: Path):
    store = Store(tmp_path / "data")
    try:
        ws_b = store.workspace_path("workspace_b")
        ws_b.mkdir()
        (ws_b / "secret.txt").write_text("private", encoding="utf-8")

        ws_a = store.workspaces_dir / "workspace_a"
        ws_a.symlink_to(ws_b, target_is_directory=True)
        with pytest.raises(ValueError, match="real directory"):
            store.workspace_path("workspace_a")

        outside = tmp_path / "outside.txt"
        outside.write_text("outside", encoding="utf-8")
        (ws_b / "linked.txt").symlink_to(outside)
        with pytest.raises(ValueError, match="symlinks"):
            store.workspace_file("workspace_b", "linked.txt")
    finally:
        store.close()


def test_workspace_atomic_write_and_readback(tmp_path: Path):
    store = Store(tmp_path / "data")
    try:
        info = store.write_file("research", "notes.txt", b"aether-safe-write")
        assert info["bytes"] == len(b"aether-safe-write")
        assert store.workspace_file("research", "notes.txt").read_bytes() == b"aether-safe-write"
        assert list((store.workspace_path("research")).glob("*.tmp")) == []
    finally:
        store.close()


def test_pending_job_limit_is_enforced_inside_store_transaction(tmp_path: Path):
    store = Store(tmp_path / "data")
    args = dict(kind="tts", text="hello", language="en", profile="companion_female",
                voice="af_heart", engine="kokoro_en", speed=1.0)
    try:
        first = store.create_job(**args, max_pending=1)
        assert first["status"] == "queued"
        with pytest.raises(QueueCapacityExceeded):
            store.create_job(**args, max_pending=1)
        store.update_job(first["id"], status="failed")
        second = store.create_job(**args, max_pending=1)
        assert second["status"] == "queued"
    finally:
        store.close()


def test_cache_round_trip_and_safe_filename(tmp_path: Path):
    cache = AudioCache(tmp_path / "data", 2)
    key = cache.make_key("p", "e", "v", "en", 1.0, "hello")
    try:
        cache.put(key, b"wav-data", "fake", "voice", 24000)
        hit = cache.get(key)
        assert hit is not None
        assert hit["wav"] == b"wav-data"
        assert hit["sample_rate"] == 24000
        with pytest.raises(ValueError, match="SHA-256"):
            cache.put("../unsafe", b"x", "fake", "voice", 24000)
    finally:
        cache.close()


def test_fallback_result_is_not_cached_as_preferred_engine_audio(monkeypatch):
    from app import main

    class FakeCache:
        def __init__(self):
            self.writes = []
        def make_key(self, *args):
            return "a" * 64
        def get(self, _key):
            return None
        def put(self, *args):
            self.writes.append(args)

    class FakeStore:
        def audit(self, *args, **kwargs):
            pass

    class FakeEngines:
        async def synthesize(self, **kwargs):
            return SynthesisResult(b"\x00\x00", 24000, "fallback_engine", "female", "bn", 0.01)

    monkeypatch.setattr(main, "settings", SimpleNamespace(max_text_chars=2000), raising=False)
    monkeypatch.setattr(main, "cache", FakeCache(), raising=False)
    monkeypatch.setattr(main, "store", FakeStore(), raising=False)
    monkeypatch.setattr(main, "engines", FakeEngines(), raising=False)
    req = main.TTSRequest(text="হ্যালো", language="bn", profile="companion_female", engine="indic_bn")

    async def run():
        wav, headers = await main._synthesize_wav(req, "test-client")
        assert wav.startswith(b"RIFF")
        assert headers["X-Aether-Engine"] == "fallback_engine"
        assert main.cache.writes == []

    asyncio.run(run())


def test_rate_limiter_bounds_distinct_client_memory():
    limiter = RateLimiter(10)
    limiter._max_clients = 2
    assert limiter.check("one") == 0
    assert limiter.check("two") == 0
    assert limiter.check("three") == 0
    assert len(limiter._hits) <= 2


def test_timed_out_model_thread_keeps_concurrency_slot_until_really_finished():
    started = threading.Event()
    release = threading.Event()
    spec = SimpleNamespace(languages=("bn",))
    fake_engine = SimpleNamespace(spec=spec, available=lambda: True)
    manager = EngineManager.__new__(EngineManager)
    manager.settings = SimpleNamespace(max_concurrency=1)
    manager._engines = {"fake": fake_engine}
    manager._candidates = lambda _language, _preferred: ["fake"]
    manager._sem = asyncio.Semaphore(1)
    manager.last_errors = []

    def slow_engine(_engine, _text, _voice, _speed):
        started.set()
        release.wait(2.0)
        return SynthesisResult(b"\x00\x00", 24000, "fake", "female", "bn", 0.0)

    manager._run_engine = slow_engine

    async def run():
        task = asyncio.create_task(
            manager.synthesize("হ্যালো", "bn", preferred_engine="fake", timeout_s=0.05)
        )
        assert await asyncio.to_thread(started.wait, 1.0)
        with pytest.raises(SynthesisError) as exc:
            await task
        assert exc.value.code == "engine_timeout"
        assert manager._sem.locked(), "underlying model thread still owns the concurrency slot"
        release.set()
        for _ in range(100):
            if not manager._sem.locked():
                break
            await asyncio.sleep(0.01)
        assert not manager._sem.locked(), "completion callback releases the slot"

    asyncio.run(run())


class _FakeWebSocket:
    def __init__(self, headers=None, query=None, message="not-json"):
        self.headers = headers or {}
        self.query_params = query or {}
        self.client = SimpleNamespace(host="127.0.0.1")
        self.message = message
        self.accepted = False
        self.close_codes = []
        self.sent = []

    async def close(self, code=1000):
        self.close_codes.append(code)

    async def accept(self):
        self.accepted = True

    async def receive_text(self):
        return self.message

    async def send_json(self, item):
        self.sent.append(item)

    async def send_bytes(self, item):
        self.sent.append(item)


def test_voice_websocket_rejects_query_string_bearer(monkeypatch):
    from app import main

    monkeypatch.setattr(main, "settings", SimpleNamespace(token="secret-token", allow_insecure=False), raising=False)
    ws = _FakeWebSocket(headers={}, query={"token": "secret-token"})
    asyncio.run(main.ws_tts(ws))
    assert not ws.accepted
    assert ws.close_codes == [4401]


def test_voice_websocket_malformed_payload_returns_generic_error(monkeypatch):
    from app import main

    monkeypatch.setattr(main, "settings", SimpleNamespace(token="secret-token", allow_insecure=False), raising=False)
    ws = _FakeWebSocket(headers={"authorization": "Bearer secret-token"}, message="{bad json")
    asyncio.run(main.ws_tts(ws))
    assert ws.accepted
    assert ws.sent == [{"type": "error", "detail": "bad_request"}]
    assert 4400 in ws.close_codes


def test_engine_capacity_wait_is_bounded_and_reported_as_timeout():
    spec = SimpleNamespace(languages=("bn",))
    fake_engine = SimpleNamespace(spec=spec, available=lambda: True)
    manager = EngineManager.__new__(EngineManager)
    manager.settings = SimpleNamespace(max_concurrency=1)
    manager._engines = {"fake": fake_engine}
    manager._candidates = lambda _language, _preferred: ["fake"]
    manager._sem = asyncio.Semaphore(1)
    manager.last_errors = []

    async def run():
        # Simulate a timed-out native/model thread still occupying the only worker slot.
        await manager._sem.acquire()
        try:
            with pytest.raises(SynthesisError) as exc:
                await manager.synthesize("hello", "bn", preferred_engine="fake", timeout_s=0.02)
            assert exc.value.code == "engine_timeout"
            assert "capacity timeout" in str(exc.value)
        finally:
            manager._sem.release()

    asyncio.run(run())


def test_workspace_listing_does_not_count_symlinked_files(tmp_path: Path):
    store = Store(tmp_path / "data")
    try:
        external = tmp_path / "external.txt"
        external.write_text("outside-secret", encoding="utf-8")
        ws = store.workspace_path("listing")
        ws.mkdir()
        (ws / "regular.txt").write_text("inside", encoding="utf-8")
        (ws / "linked.txt").symlink_to(external)
        listing = store.list_workspaces()
        row = next(x for x in listing if x["workspace"] == "listing")
        assert row["files"] == 1
        assert row["bytes"] == len("inside")
    finally:
        store.close()


def test_create_job_does_not_leave_orphan_when_bounded_queue_is_full(monkeypatch):
    from app import main
    from fastapi import HTTPException

    class FakeStore:
        def __init__(self):
            self.updated = []
        def create_job(self, **kwargs):
            return {"id": "newjob", "status": "queued", **kwargs}
        def update_job(self, job_id, **kwargs):
            self.updated.append((job_id, kwargs))
        def audit(self, *args, **kwargs):
            pass

    class FakeRequest:
        headers = {"authorization": "Bearer test-token-123"}
        client = SimpleNamespace(host="127.0.0.1")

    store = FakeStore()
    queue = asyncio.Queue(maxsize=1)
    queue.put_nowait("tombstone-from-cancelled-job")
    monkeypatch.setattr(main, "settings", SimpleNamespace(
        token="test-token-123", allow_insecure=False, max_text_chars=2000,
        max_pending_jobs=1,
    ), raising=False)
    monkeypatch.setattr(main, "store", store, raising=False)
    monkeypatch.setattr(main, "limiter", RateLimiter(60), raising=False)
    monkeypatch.setattr(main, "job_queue", queue, raising=False)

    async def run():
        with pytest.raises(HTTPException) as exc:
            await main.create_job(main.TTSRequest(text="hello", language="en"), FakeRequest())
        assert exc.value.status_code == 429
        assert store.updated[0][0] == "newjob"
        assert store.updated[0][1]["status"] == "failed"
        assert queue.qsize() == 1

    asyncio.run(run())
