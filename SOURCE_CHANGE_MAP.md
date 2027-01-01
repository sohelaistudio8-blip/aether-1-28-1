# AETHER v1.27 — Source Change Map (Cumulative Passes 1–3)

This map identifies where cumulative changes were applied relative to the uploaded source archive. It describes actual file edits, not a promise that every possible edge case is fixed.

## Android: user approval, action correctness and truthful results
- `app/src/main/java/com/yasin/assistant/tools/UniversalAutomator.kt` — final user confirmation before activating an in-app call button; confirmation before phone-call/dialer fallback; no automatic send from background reply path; safer URL and automation behavior.
- `app/src/main/java/com/yasin/assistant/tools/ToolExecutor.kt` — call route uses `confirmLater` instead of auto-approval; outbound actions and success statements constrained by evidence; safer URL/identifier handling.
- `app/src/main/java/com/yasin/assistant/tools/OfflineExecutor.kt` — call confirmation ownership separated to prevent app-call duplicate prompts. Numeric calls request approval before execution.
- `app/src/main/java/com/yasin/assistant/service/PlaybookWorker.kt` — scheduled call flow delegates its single approval to `callInApp`.
- `app/src/main/java/com/yasin/assistant/net/AutoReplyHandler.kt` — asynchronous reply agent prepares an unsent draft and never taps Send.
- `app/src/main/java/com/yasin/assistant/core/Claims.kt`, `AppViewModel.kt` — success claims require action-specific evidence; call/send claims are not inferred from a generic tool response.

## Android: voice transport and playback
- `app/src/main/java/com/yasin/assistant/voice/GeminiLiveClient.kt`, `WsFrame.kt` — bounded WebSocket handshake/frame parsing, TLS/SNI/hostname validation, protocol validation and timeout handling.
- `GeminiLiveProtocol.kt`, `LiveTokenBroker.kt` — Live model/protocol routing and token relay transport validation.
- `LiveCallEngine.kt` — session lifecycle, stop/cancel and playback completion synchronization, stale callback/drain epochs.
- `PcmStreamPlayer.kt`, `PlaybackHeadClock.kt` — bounded PCM queue, generation-safe barge-in, partial non-blocking writes, write/drain deadlines, release protection and 32-bit playback-head wrap handling.
- `VoicePlayer.kt`, `StreamingTts.kt`, `VoiceProviderManager.kt` — playback completion/audio focus and fallback lifecycle.

## Android: data and app compatibility
- `data/Backup.kt`, `BackupTables.kt` — validation, bounded/atomic backup restore and rollback protections.
- `data/history/HistoryDb.kt` — transactional chat plus message creation.
- `data/ReminderLog.kt`, new `data/ReminderIds.kt` — atomic reminder persistence and collision-resistant reminder IDs.
- `data/automation/TikTokManager.kt` — coroutine-friendly waits rather than blocking delays.
- `AndroidManifest.xml` — optional hardware features so absent camera/microphone/telephony does not hide installation from otherwise compatible devices.
- `network_security_config.xml` and `net/OmniDesk.kt` — local-only cleartext boundaries and authenticated remote URL handling.

## Cloudflare backend
- `aether-backend/src/index.js` — server-side auth/model allowlist, bounded request validation, header-only credentials, WebSocket setup and sanitized failures.
- `aether-backend/wrangler.toml`, `test/worker.test.js`, `README.md` — allowed models and test/documentation updates.

## Voice FastAPI service
- `aether-voice-server/app/engines.py` — hold concurrency slot until actual background thread completion after timeout; bound waiting for capacity; avoid immediate fallback concurrency after timed-out native inference.
- `app/main.py`, `app/config.py` — persisted + in-memory queue bounds, request limits, sanitized errors and fallback cache identity correctness.
- `app/store.py`, `app/cache.py` — symlink/path checks, safe cache-key validation, bounded audit/pending history and atomic writes.
- `app/security.py` — bounded rate-limiter client state.
- New `tests/test_unit_reliability.py` — model-independent regression/security tests.

## OmniDesk
- `omnidesk/backend/app/auth.py`, `main.py` — WebSocket authorization header only, HTTPS and explicit trusted-proxy validation before accepting connections.
- `omnidesk/backend/app/files.py` — agent workspace path and symlink boundary checks.
- `omnidesk/docker-compose.yml`, `omnidesk/docker/entrypoint.sh`, `computer.py` — noVNC restricted to loopback and proxy trust narrowed.

## New files
- `app/src/main/java/com/yasin/assistant/data/ReminderIds.kt`
- `app/src/main/java/com/yasin/assistant/voice/PlaybackHeadClock.kt`
- `app/src/test/java/com/yasin/assistant/util/ReminderIdsTest.kt`
- `aether-voice-server/tests/test_unit_reliability.py`
- Engineering records: `ENGINEERING_STATUS.md`, `FILE_INSPECTION_REGISTER.md`, `FILE_INSPECTION_REGISTER.csv`, `BUG_REGISTER.md`, `CHANGELOG_ENGINEERING.md`, `TEST_RESULTS.md`, `CROSS_PLATFORM_COMPATIBILITY.md`, `REPAIR_REPORT.md`, `SOURCE_CHANGE_MAP.md`, `AETHER_TEST_LOGS_PASS3.txt`.

## Change counts
Compared with the extracted 339-file baseline after Pass 3: **71 modified, 20 added, 0 deleted** (91 changed paths total). No project source files were deleted. The earlier Pass 2 count (66 modified, 13 added) is retained as historical context.

## Pass 3 — memory-driven user requirements and new capabilities
- `AETHER_USER_REQUIREMENTS.md` — consolidated the user's remembered product vision, hard constraints and device targets.
- `AETHER_CAPABILITY_GAPS.md` — maps each requested capability to actual implementation and evidence gaps.
- `app/src/main/java/com/yasin/assistant/tools/UniversalAutomator.kt` — added readable aliases for Google Drive, Google Photos and Photos to package resolution.
- `app/src/main/java/com/yasin/assistant/tools/ToolExecutor.kt` — added Drive, Photos and Files app aliases for `open_app`.
- `app/src/main/java/com/yasin/assistant/data/DeviceProfile.kt` — inventory now includes Google Photos, Files and Gallery.
- `app/src/main/java/com/yasin/assistant/tools/Tools.kt` — `open_app` schema description now lists Drive, Photos and Files.
- `app/src/main/java/com/yasin/assistant/ui/ChatScreen.kt` — added separate user-visible Edit a photo picker entry; image analysis and video analysis remain separate paths.
- `app/src/main/java/com/yasin/assistant/AppViewModel.kt` — selected-photo lifecycle, pre-send paid-model warning, prompt submission, Gemini edit, new-file save, original preservation, explicit cancel, coroutine cancellation and Stop cleanup; `saveGeneratedImage` now checks compression/output stream and deletes incomplete MediaStore rows.
- `app/src/main/java/com/yasin/assistant/net/ImageGen.kt` — free-only Pollinations text-to-image (no silent paid fallback), explicit Gemini 3.1 Flash Image image-to-image request, API key header instead of query string, bounded HTTP response and bitmap decode, request cancellation hook.
- `app/src/main/java/com/yasin/assistant/util/PhotoEditPolicy.kt` — new pure validation policy for image edit inputs.
- `app/src/test/java/com/yasin/assistant/util/PhotoEditPolicyTest.kt` — four regression tests authored; Gradle JUnit execution is blocked.
- `app/src/main/java/com/yasin/assistant/data/Prefs.kt` — corrected stale comments so Voice A's documented default is Subhajit, not the retired Sawyer voice.
- `app/src/main/java/com/yasin/assistant/ui/ChatScreen.kt` — Stop control now remains available during image/video/photo-edit processing.

### Important scope boundary
Google Drive is now addressable by app name and can be navigated through visible UI/accessibility; no direct Google Drive API, recursive cloud search, or background Drive indexing was added. Photo edit source code is present but not build/live-API verified in this environment. The Gemini 3.1 Flash Image API currently lists no free tier; the app warns before the user submits an edit. Text-to-image generation no longer silently falls back to paid Gemini.

- `docs/IOS_ARCHITECTURE.md` — native SwiftUI module boundaries, Apple-approved capabilities, privacy/approval requirements and Xcode validation gates.
- `docs/WEB_PWA_ARCHITECTURE.md` — responsive PWA architecture, browser capability detection, API security, session isolation and Playwright validation gates.
