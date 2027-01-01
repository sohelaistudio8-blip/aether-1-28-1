# AETHER 1.28.0 — Merged Repair Report

**Date:** 2026-12-31
**Version:** 1.28.0 (versionCode 57), package `com.yasin.assistant`
**Base:** `aether-1.27.0-source.zip` (sha256 `c727af405d89faa399bca97fa96e90476dff53da427579c612a633bfd9b557bc`)
**Inputs:** `aether-v1-27-eyes-hand` (commit `e5bf0a86`, "Eyes+Hand") and `aether-chatgpt-handover` (commit `50dbd33f`, "pass3")

This is the single merged report for 1.28.0. It replaces the separate `REPAIR_REPORT.md`, `BUG_REGISTER.md`, `ENGINEERING_STATUS.md`, `TEST_RESULTS.md`, `CHANGELOG_ENGINEERING.md` and pass files from the two input repositories. Their useful findings are combined below.

---

## 1. MUST-FIX: Live call "Voice Unavailable" — real cause and fix

### Cause
`app/src/main/java/com/yasin/assistant/voice/GeminiTtsApi.kt` built the Gemini TTS Interactions request as:

```json
"generation_config": { "speech_config": { "voice": "Kore" } }
```

Google's current official TTS documentation (`https://ai.google.dev/gemini-api/docs/speech-generation`, checked 2026-12-31) shows that single-speaker `speech_config` is an **array**:

```json
"generation_config": { "speech_config": [ { "voice": "Kore" } ] }
```

The object form makes the API read `voice` as an unknown field of `speech_config`, which returns HTTP 400 `invalid_request`: `Unknown parameter 'voice' at 'generation_config.speech_config'`. Both input repositories contained this same wrong line; neither had fixed it.

During a live call, Gemini Live was tried first. When the call fell back to Gemini TTS, every Gemini TTS request (streaming in `StreamingTts.kt` and unary in `VoiceEngine.geminiInteractionsOnce`) failed with that 400. The fallback chain then tried ElevenLabs, which also failed at that call time (key/quota/plan or voice availability; the exact live HTTP error cannot be reproduced here without the user's keys). With no premium engine left and the phone emergency voice off by default, AETHER correctly showed the text reply and "Voice Unavailable".

### Fix
- `GeminiTtsApi.interactionsBody()` now sends `generation_config.speech_config` as an array of `{"voice": voiceName}` objects.
- This one function is shared by `StreamingTts.speak()` (streaming SSE) and `VoiceEngine.geminiInteractionsOnce()` (unary), so both paths are fixed.
- `TtsCodecTest.gemini38TtsUsesTheDocumentedInteractionsBody` now asserts the array shape.
- Existing voice rules are unchanged: ElevenLabs "Swati S" (`q4yUdydpWxqfmkQH7gK7`) stays first choice, Gemini TTS second, phone TTS is an emergency fallback that is OFF by default, and a full premium failure adds the "Voice Unavailable" notice to the text reply. No new or unverified voice ID was added.

### Relay path and Live models
- The Worker relay carries Gemini Live native audio (BidiGenerateContent), not Gemini TTS, so its separate failure was not caused by the TTS body. The Worker now also validates the first setup frame and rewrites every setup frame to the allowlisted model; it still sanitises close reasons and redacts keys.
- The official Live API documentation checked on 2026-12-31 lists `gemini-live-1` (recommended for turn-based conversation) and `gemini-4-live` (Stable/GA Bidi). `gemini-3.8-live` and `gemini-2.5-flash-native-audio-preview-12-2025` are not listed there. The app and Worker now use `gemini-live-1` first and `gemini-4-live` second.
- The Worker `/v1/live/token` body now includes the documented `bidiGenerateContentSetup` with the server-selected model and `responseModalities: ["AUDIO"]`, so the short-lived token is bound to the allowlisted model.
- The app sends the backend token in the `Authorization` header for the WebSocket relay; the Worker rejects long-lived tokens in query strings. Live relay auth and token flow were tested with unit tests only (no live Google call).

---

## 2. What came from which repository

### From `aether-v1-27-eyes-hand` (Eyes + Hand)
- **Eyes:** `util/ScreenSnapshot.kt` (structured snapshot: text, description, hint, view id, bounds, flags, timestamp), `AssistantAccessibilityService.snapshot()`, and `EyesHandTest.kt`.
- **Hand:** gesture completion verification (`dispatchAndWait` waits for `GestureResultCallback.onCompleted`, main-thread safe fallback) instead of treating `dispatchGesture` acceptance as success.
- Accessibility service instance is published in `onServiceConnected`, not `onCreate`; unbind/destroy clear only their own instance.
- OCR fallback condition corrected: it now checks OCR lines instead of the error string (`ocrRes.second`).
- 12 `svc!!` crash sites in `UniversalAutomator` replaced with a fresh service lookup; contact-name scan deduplicated and raised to 120 entries; `open` control verifies the real foreground package before claiming success.
- `ScreenEye.bestIndex` confidence gate: an ambiguous fuzzy match (margin < 8) returns -1 instead of guess-tapping a chat; exact match still wins.
- `FlowPolicy.POPUP_TEXTS` no longer auto-taps Allow / Accept / OK (and equivalent), so permission or purchase dialogs are not approved automatically; "Skip Ad" / "Not now" style dismissal labels remain.
- `PcmStreamPlayer`: bounded queue, end-marker eviction, partial-write offset fix, restart after a dead thread, cumulative playback head (merged with the handover rewrite).
- `StreamingTts`: checks drain result and playback error instead of reporting success after `waitIdle`.
- `LiveCallEngine`: clears its own mic thread reference so a dead thread cannot block restart; clears mute at call stop.
- `LiveTokenBroker` / `SelfHostedVoice`: bounded error reads without `InputStream.readNBytes` (minSdk 26).
- Backend Worker: fail-closed empty `ALLOWED_MODELS`, redaction before slicing, byte-length body limit, strict JSON body validation, upstream timeout, default model fallback to first allowed model, session-start TTL capped by token TTL, later setup frames rewritten, both sockets closed on send failure.
- Voice server: per-engine voice filter on fallback, empty/odd PCM validation, rate-limiter token+host identity and memory sweep, workspace listing no longer creates directories on GET.

### From `aether-chatgpt-handover` (pass3)
- Approval callbacks for routed, scheduled and offline calls; one approval prompt per call, owned by `callInApp` after the target is resolved.
- Background reply agents changed to **draft-only** (`prepareReplyDraft`); they never tap Send.
- Action-specific claim verification (`Claims.verifiedTags`): a play/like/open result can no longer authorise a "sent" or "call started" claim; added call and alarm claim guards.
- Reminder ID uniqueness (`data/ReminderIds.kt`, test), atomic reminder log (`AtomicFile`), validated/atomic backup restore with rollback (`Backup.kt`, `BackupTables.kt`, transactional `HistoryDb.addChatWithMessages`).
- Gallery photo edit flow: `Attach → Edit a photo`, `util/PhotoEditPolicy.kt` + tests, `ImageGen.edit`, AppViewModel state, new-copy save under Downloads/AETHER; paid Gemini 3.1 Flash Image warning before Send; free text-to-image uses Pollinations only and never silently falls back to paid Gemini.
- Google Drive / Photos / Files / Gallery app aliases in DeviceProfile, ToolExecutor and UniversalAutomator; system instruction updates.
- Manifest: microphone and telephony features marked optional.
- Voice client/protocol hardening: WebSocket upgrade validation (Sec-WebSocket-Accept, Upgrade/Connection), TLS hostname verification, handshake/setup timeouts, frame/fragment/control-frame limits, close-payload UTF-8 validation, secret redaction in diagnostics; `PlaybackHeadClock` for 32-bit playback-head wrap.
- `PcmStreamPlayer` rewrite: generation-based barge-in, bounded chunk queue, `WRITE_NON_BLOCKING` with write timeout, `droppedChunks` tracking, playback-head drain.
- `LiveCallEngine`: synchronized start/stop, playback epoch/drain generation, wait for actual playback drain before LISTENING, reconnect-safe state, mic ownership/release.
- `VoicePlayer`: audio-focus result is checked; `AudioTrack.play()` no longer treated as returning a status.
- `TikTokManager`: coroutine `delay` instead of blocking `runBlocking` / `Thread.sleep`.
- Backend Worker: streaming body reader with strict byte cap, extra-field rejection on token endpoint, model/AUDIO token binding, UTF-8-bounded sanitised close reasons.
- Voice server: pending job cap (persisted and in-memory), semaphore released only when the Python worker thread finishes, unique temp files with fsync and atomic replace, symlink checks, fallback output not cached under preferred-engine key, public error messages, bounded audit and WebSocket input validation.
- OmniDesk: WebSocket auth via `Authorization` header only, HTTPS/loopback checks aligned with the Android network security config, explicit trusted proxy handling, loopback-only noVNC config.
- Docs: `docs/IOS_ARCHITECTURE.md`, `docs/WEB_PWA_ARCHITECTURE.md`.

---

## 3. Conflicts between the two repositories and how they were resolved

Files changed by both inputs (13) were compared against the 1.27.0 baseline one by one:

| File | Conflict | Resolution |
|---|---|---|
| `aether-backend/src/index.js` | Eyes: fail-closed allowlist, redaction, default fallback, later-setup rewrite. Handover: streaming body limit, extra-field rejection, token model binding, sanitised close reasons, query-token rejection, strict first-setup gate. | Kept both hardenings: handover's body/token/close logic plus eyes's fail-closed allowlist, redaction before slice, default-model fallback, TTL cap and later-setup rewrite. Live model list corrected to the documented `gemini-live-1` / `gemini-4-live`. |
| `aether-backend/test/worker.test.js` | Different model names and expected close texts. | Kept handover's newer tests, restored model expectations, added eyes-derived tests for fail-closed allowlist, later-setup rewrite and status default fallback (27 tests). |
| `aether-voice-server/app/cache.py` | Eyes: unique tmp name. Handover: full path/symlink/SHA-256 validation + mkstemp/fsync atomic write. | Handover version is a superset; kept it. |
| `aether-voice-server/app/engines.py` | Eyes: per-engine voice filter + invalid PCM check. Handover: worker-thread semaphore ownership and timeout handling. | Combined both. |
| `aether-voice-server/app/security.py` | Eyes: rate-limit identity includes peer host. Handover: periodic memory cleanup. | Combined both. |
| `aether-voice-server/app/store.py` | Eyes: `list_files` must not create directories on GET. Handover: symlink/path hardening, atomic writes, pending cap. | Handover plus eyes's read-only `list_files` behaviour. |
| `net/OmniDesk.kt` | Eyes: IPv4 octet range fix. Handover: exact cleartext hosts matching `network_security_config.xml`, header-only WS auth. | Handover's exact allowlist is stricter and supersedes the range fix; restored the missing `URLEncoder` import needed by session URL helpers. |
| `net/SelfHostedVoice.kt` | Eyes: bounded error read, octet check. Handover: exact cleartext allowlist. | Handover allowlist plus eyes's bounded read (no `readNBytes`). |
| `tools/UniversalAutomator.kt` | Eyes: null-safe service lookup, name dedup, foreground verification. Handover: approval prompt in `callInApp`, CallFlow indicator. | Combined both; fixed nullable `svc` smart-cast so the file compiles. |
| `voice/LiveCallEngine.kt` | Eyes: mic thread self-clear + mute reset. Handover: large drain/epoch/reconnect hardening. | Handover version plus mute reset in `stopAudio`; mic self-clear was already present. |
| `voice/LiveTokenBroker.kt` | Eyes: bounded error read, octet check. Handover: exact cleartext allowlist. | Handover allowlist plus eyes's bounded read helper. |
| `voice/PcmStreamPlayer.kt` | Eyes: partial write, queue bound, drain total, restart. Handover: full generation rewrite with non-blocking write and `PlaybackHeadClock`. | Handover rewrite (superset) kept. |
| `voice/StreamingTts.kt` | Eyes reported `playback_error`; handover reported drain/overflow codes. | Combined: drain/overflow error first, then explicit playback error when present. |

Other model-name changes in handover tests and `Aether1260Test`/`Aether1270Test` were aligned with the documented Live model list.

---

### 3A. File-by-file decision table (all changed functional files)

This table lists 75 changed code/config/test files (docs and binary image assets excluded). It shows which repository changed the file and which behavior the 1.28.0 tree keeps. "Merged/custom" means both sides were combined or model/test expectations were aligned to the 2026-12-31 docs.

| File | Changed in | Behavior kept in 1.28.0 |
|---|---|---|
| `aether-backend/src/index.js` | Eyes+Handover | Merged/custom |
| `aether-backend/test/worker.test.js` | Eyes+Handover | Merged/custom |
| `aether-backend/wrangler.toml` | Handover | Handover |
| `aether-voice-server/.env.example` | Handover | Handover |
| `aether-voice-server/app/cache.py` | Eyes+Handover | Handover |
| `aether-voice-server/app/config.py` | Handover | Handover |
| `aether-voice-server/app/engines.py` | Eyes+Handover | Merged/custom |
| `aether-voice-server/app/main.py` | Handover | Handover |
| `aether-voice-server/app/security.py` | Eyes+Handover | Merged/custom |
| `aether-voice-server/app/store.py` | Eyes+Handover | Merged/custom |
| `aether-voice-server/tests/test_unit_reliability.py` | Handover | Handover |
| `app/src/main/AndroidManifest.xml` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/AppViewModel.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/core/Claims.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/Agent.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/Backup.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/BackupTables.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/DeviceProfile.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/Prefs.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/ReminderIds.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/ReminderLog.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/automation/TikTokManager.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/data/history/HistoryDb.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/net/AutoReplyHandler.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/net/ImageGen.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/net/OmniDesk.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/net/SelfHostedVoice.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/net/VoicePlayer.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/service/AssistantAccessibilityService.kt` | Eyes | Eyes |
| `app/src/main/java/com/yasin/assistant/service/MessageListenerService.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/service/PlaybookWorker.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/tools/OfflineExecutor.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/tools/ToolExecutor.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/tools/Tools.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/tools/UniversalAutomator.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/ui/AgentsScreen.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/ui/ChatScreen.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/ui/SettingsScreen.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/util/CallFlow.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/util/FlowPolicy.kt` | Eyes | Eyes |
| `app/src/main/java/com/yasin/assistant/util/PhotoEditPolicy.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/util/ScreenEye.kt` | Eyes | Eyes |
| `app/src/main/java/com/yasin/assistant/util/ScreenSnapshot.kt` | Eyes | Eyes |
| `app/src/main/java/com/yasin/assistant/voice/GeminiLiveClient.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/voice/GeminiLiveProtocol.kt` | Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/voice/LiveCallEngine.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/voice/LiveTokenBroker.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/voice/PcmStreamPlayer.kt` | Eyes+Handover | Handover |
| `app/src/main/java/com/yasin/assistant/voice/PlaybackHeadClock.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/voice/StreamingTts.kt` | Eyes+Handover | Merged/custom |
| `app/src/main/java/com/yasin/assistant/voice/VoiceProviderManager.kt` | Handover | Handover |
| `app/src/main/java/com/yasin/assistant/voice/WsFrame.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/data/BackupTablesTest.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/omnidesk/OmniDeskTest.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/Aether1250Test.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/Aether1260Test.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/Aether1270Test.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/util/Aether1271Test.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/Call1240Test.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/EyesHandTest.kt` | Eyes | Eyes |
| `app/src/test/java/com/yasin/assistant/util/FlowPolicyTest.kt` | Handover | Merged/custom |
| `app/src/test/java/com/yasin/assistant/util/MarkdownAndClaimsTest.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/util/PhotoEditPolicyTest.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/util/ReminderIdsTest.kt` | Handover | Handover |
| `app/src/test/java/com/yasin/assistant/util/SelfHostedVoiceTest.kt` | Handover | Handover |
| `omnidesk/.env.example` | Handover | Handover |
| `omnidesk/backend/app/auth.py` | Handover | Handover |
| `omnidesk/backend/app/computer.py` | Handover | Handover |
| `omnidesk/backend/app/config.py` | Handover | Handover |
| `omnidesk/backend/app/files.py` | Handover | Handover |
| `omnidesk/backend/app/main.py` | Handover | Handover |
| `omnidesk/backend/tests/conftest.py` | Handover | Handover |
| `omnidesk/backend/tests/test_api.py` | Handover | Handover |
| `omnidesk/docker-compose.yml` | Handover | Handover |
| `omnidesk/docker/entrypoint.sh` | Handover | Handover |

## 4. Long-standing urgent rules — checked in 1.28.0

1. **Chat complaints/questions are not turned into phone actions.** Existing `ExcuseGuard`/intent routing still checks remarks before actions; `phone_control` action validation remains (unit tests cover guard/claims, not speech intent on device). No change weakened this.
2. **Approval card before messages, once, no double send.** Routed/offline/scheduled call paths no longer double-prompt or bypass approval; `callInApp` owns the single prompt. Reply agents are draft-only and cannot call Send. Verified by source assertions and unit tests.
3. **"Write anything" writes the message; no false "verified".** Send verification requires an actual new bubble marker; `Claims` now requires action-specific proof and rejects unverified send/call/alarm claims. Unit tests cover the claim guards.
4. **No passwords/secrets in screenshots/logs.** Accessibility scans still treat password fields specially; Worker redacts keys and bearer/query secrets; Live client sanitises diagnostics; token broker/self-hosted voice never log tokens. NOT TESTED on a device screen.
5. **Real tool error text, not invented reasons.** Failure results keep the tool's error code/text; the new success strings explicitly state when the result is unverified.
6. **Two chats with the same name stay separate.** Exact chat header/name match is required; fuzzy matching now rejects ambiguous candidates (margin gate). Unit-tested for `ScreenEye.bestIndex`.
7. **YouTube ads: only the real Skip button.** `skipAdsAndPanels` uses `YouTubeAd.isSkipLabel` / `isSkipButtonLabel`, verifies the same button box is still present after a tree refresh, and never taps the ad body. `FlowPolicy` no longer auto-approves Allow/Accept/OK popups. NOT TESTED on a live YouTube ad.
8. **Fast voice player and call response.** Streaming PCM player uses a bounded queue, non-blocking writes, generation reset on barge-in and playback-head drain; Live call waits for real audio drain; audio-focus denial is surfaced. NOT TESTED for latency on the phone.

---

## 5. Tests run in this environment

| Check | Result |
|---|---|
| `./gradlew testDebugUnitTest` | **433 tests, 0 failed** (after aligning stale version/behaviour assertions and adding 1.28.0 checks) |
| `./gradlew assembleDebug` | **PASS** |
| `./gradlew assembleRelease` | **PASS** (signed with the same debug fallback key as earlier sideload releases; no upload keystore was present) |
| Cloudflare Worker `node --test test/worker.test.js` | **27 passed, 0 failed** |
| Voice server `python -m pytest -q` | **12 passed, 17 skipped** (skips need the real Indic Bengali model bundle, not counted as passes) |
| OmniDesk `python -m pytest -q` | **28 passed** |
| Python syntax (`py_compile app/*.py`) | **PASS** |

Official docs checked while fixing: Gemini TTS speech generation (single-speaker `speech_config` array), Live API and ephemeral tokens (`gemini-live-1`, `gemini-4-live`, `bidiGenerateContentSetup`).

## 6. NOT TESTED

- Physical Vivo Y03t (or any device): install, permissions, real screen reading, gestures, chat matching, YouTube ad Skip, notification reply drafting, calls, photo edit picker.
- Live calls to Google Gemini Live / Gemini TTS / ElevenLabs with the user's keys. The API-key fix was verified against documentation and request-shape unit tests only; no key was added or changed.
- ElevenLabs call-time failure could not be reproduced without the user's account/key; its existing failover/error handling is unchanged.
- Cloudflare Worker deployment and live relay (`wrangler deploy` was not run; existing secrets were not touched).
- Voice-server deployment with real models; 17 model-dependent tests skipped.
- Release APK runtime behaviour and obfuscated (R8) behaviour on a device.
- iOS and Web/PWA are architecture documents only, not implementations.
- Room database encryption remains an open gap (no untested SQLCipher migration was added).

## 7. Security / secrets

- No API key, Cloudflare token, Worker secret or keystore was added, printed, committed or changed.
- Backup/document export paths still send keys only when the user explicitly enables "include keys".
- The source archive excludes secrets (`.env`, `.dev.vars`, `keystore.properties`, `*.jks`, `*.keystore`), build output, caches, `.wrangler`, `node_modules`, `.gradle`, SDK/toolchain files and local-only files.

## 8. Risks until real-phone testing

The code builds and unit tests pass, but no real Android device was used. These risks stay open until Yasin tests on his phone:

- **Wrong person gets a call or message (highest risk).** Screen reading and contact matching depend on the exact text shown by the phone UI. A duplicate contact name with two numbers, a renamed chat, or a changed app layout can still make AETHER pick the wrong target. The ambiguity gate rejects unclear name matches and outbound actions show an approval card, but these checks are not proven on a live phone. Approval can also be tapped too fast without reading. Background reply agents now only prepare a draft and never tap Send; a UI change could still place text in the wrong open chat. Do not use auto-send or call flows on important contacts until tested.
- **Live voice may fall back on the old deployed Worker.** Without Worker deployment, only `gemini-live-1` is likely accepted by the old Worker. If its deployed `ALLOWED_MODELS` differs from the repo, or Gemini rejects that model, Live fails and the app falls back to Gemini TTS. The Gemini TTS request shape is fixed and unit-tested, but no live call was made. ElevenLabs key/quota failure can still produce "Voice Unavailable".
- **Audio timing and routing are unverified.** Speakerphone, Bluetooth, echo, barge-in and response delay on the Vivo phone were not measured.
- **YouTube ad Skip is unverified.** The code taps only a matching Skip label after re-checking the same button box. A YouTube layout change can make it miss the Skip button or tap another control with the same label; it was not tested on a live ad.
- **Photo edit and file saving are unverified.** The picker, paid-image warning and saving a copy under Downloads/AETHER were not run on a device.
- **Backup restore is unverified.** Restore now validates and rolls back on error, but a restore can still lose data if the device runs out of space or the app is killed at the wrong moment.
- **Release/R8 and Android 13–15 permission dialogs are unverified.** The release APK was signed and inspected, not installed.
- **Voice server model tests are incomplete.** 17 tests skipped because the Bengali model files are absent; the deployed server was not updated.
