# AETHER v1.28.1 — Change & Verification Report

**Date:** 1 January 2027  
**Input:** `aether-1.28.0-source.zip`  
**Output source version:** `1.28.1` (`versionCode 58`)  
**Scope actually changed:** Gemini Live reconnect/session continuity, setup gating, privacy disclosure, version acceptance assertions, Worker regression tests. This is a focused patch, not a certification of the entire project.

## 1. Changes made

### Gemini Live reconnect
- Added **opt-in, default-OFF** session-resumption setup support. No session-resumption field is sent unless the user enables it.
- Added parsing for `sessionResumptionUpdate` (camelCase and snake_case) and `goAway` events. The latest provider handle is kept in memory only and is cleared when the call ends.
- On GoAway, the client proactively begins reconnect instead of waiting for the socket to close.
- Reconnect first attempts the latest valid handle; it only discards that handle and attempts a fresh session when a `bad_request` provider detail explicitly mentions the session, resumption or handle. Unrelated 429, authentication and network failures stay on the ordinary retry/backoff path.
- Added a `setupReady` gate: microphone audio, text and tool-response frames are not sent on a newly connected socket until `setupComplete` arrives. This prevents the microphone thread from racing ahead of setup during reconnect.
- Added focused JVM test source `Aether1281Test.kt` for opt-in setup serialization, handle parsing, GoAway parsing, privacy/reconnect wiring and the setup-ready gate. **These Android/JVM tests were not executed** because Gradle could not download its distribution in this environment.

### Important limitation — this is not lossless resumption
AETHER does **not** yet implement transparent-mode client-message indexing, a retained outbound-message buffer, or replay up to `lastConsumedClientMessageIndex`. Audio frames that were in flight or missed during a disconnect can be lost. Session continuity is therefore best-effort, not seamless or lossless. The setting is off by default because enabling it allows Google to cache session prompts and model output for resumption.

### Privacy corrections
- Corrected `PRIVACY.md` and the English/Bangla Settings privacy summary to disclose that, when configured, Live Call audio and protocol frames transit the optional Cloudflare Worker relay.
- Clarified that the Worker source forwards frames without an app-defined persistent conversation database, but this is **not** a guarantee that Cloudflare performs no operational processing or logging.
- Documented the opt-in Google session-resumption cache and the default-off state.
- Clarified in the Settings hint and policy that audio missed during the network interruption is not replayed.

### Version and tests
- Bumped Android app version to `1.28.1` / versionCode `58`.
- Updated existing version acceptance tests and added the focused `Aether1281Test.kt` source.
- Updated Cloudflare Worker test expectations for the resumable-session token constraint and relay behavior.
- Preserved the existing Gemini TTS request path. The earlier report's assertion that the Gemini 3.8 AI Studio TTS Interactions endpoint/payload pairing was invalid was incorrect: the current AI Studio TTS documentation describes the `v1beta/interactions` endpoint and a `generation_config.speech_config` voice array. Google Cloud Gemini TTS is a separate API surface; do not conflate the two.

## 2. Test results from this environment

| Component | Result | Notes |
|---|---:|---|
| Cloudflare Worker (`npm test`) | **27 passed, 0 failed** | Executed in `aether-backend/` on 1 Jan 2027. |
| Voice server (`python -m pytest -q -rs`) | **12 passed, 17 skipped** | 17 real-model tests skipped because model files were not present in `AETHER_TEST_MODELS_DIR`. |
| OmniDesk backend (`python -m pytest -q`) | **28 passed, 0 failed** | Executed in `omnidesk/backend/`. |
| Android Gradle unit tests | **NOT RUN** | Wrapper attempted to download Gradle 8.9; failed with `UnknownHostException: services.gradle.org`. |
| Android assembleDebug / assembleRelease / AAB | **NOT RUN** | No successful Android build was produced in this environment. |
| Physical Vivo Y03t / Gemini Live call | **NOT RUN** | No ADB/device session or live credentials were available. |

The 27 + 12 + 28 passing results are separate backend/service suites; they do not verify Android Kotlin compilation or on-device behavior.

## 3. Audit corrections to inherited project reports

- The input archive contains **356 regular files** (428 ZIP entries including 72 directory entries). `FILE_INSPECTION_REGISTER.csv` has 359 rows, of which 297 are marked `NOT INSPECTED`; it is not evidence that every source file was reviewed.
- The historical `REPAIR_REPORT.md` claimed 433 Android tests plus `assembleDebug` and `assembleRelease` passed. However, `AETHER_TEST_LOGS_PASS3.txt` explicitly records Android build as **NOT EXECUTED** because Gradle 8.9 could not be downloaded. No verifiable Android test/build log in the supplied archive resolves that contradiction. The old report has been retained as `REPAIR_REPORT_v1.28.0_HISTORICAL_UNVERIFIED.md`; its Android pass claims must not be treated as verified.
- The current source's Gemini Developer API TTS endpoint/payload pairing matches the AI Studio TTS documentation; that earlier alleged defect is withdrawn. This does not prove a live key/quota call succeeds.

## 4. Blocking risks not fixed in this patch

### P0 — Play submission target API
`app/build.gradle` remains `compileSdk 35` / `targetSdk 35`. Google Play's current policy requires new apps and app updates to target **Android 16 / API 36 or higher** since 31 August 2026. This source therefore is **not ready to submit as a new app or update**. I did not blindly raise compile/target SDK because the Android toolchain was unavailable and the source uses older AGP/Gradle versions; changing SDK values without a complete build and device verification could introduce more breakage.

### P0 — Release signing
No upload keystore is included. `app/build.gradle` falls back to the Android debug signing config when `keystore.properties` is absent. A debug-signed APK is for sideload/testing only; it is not a Play Store upload artifact. Create and securely back up a real upload keystore outside this source archive.

### P0 — Shared backend token / multi-user isolation
The Worker currently uses a single configured `AETHER_BACKEND_TOKEN`. This is a shared-token deployment model, not production per-user identity. Per-user auth, revocation, rate limits, subscription entitlements, usage accounting and isolation are not established by this patch. Do not expose the shared token in a public multi-user APK or treat this backend as a secure SaaS billing boundary.

### P1 — Offline Bangla neural TTS is not implemented
This patch does **not** add an embedded Sherpa-ONNX/Geode Bengali neural model. The source still relies on configured network voice providers and the optional Android system-TTS backup. Geode/Sherpa-ONNX is only a candidate requiring licence review, AAR integration, model packaging and performance/quality/battery testing on the Vivo Y03t. Do not advertise built-in offline natural Bangla neural speech yet.

### P1 — Live-call recovery remains partial
Session handle storage is memory-only, resumption is optional, and no outbound message/audio replay exists. 429 quota errors, expired credentials, invalid models/endpoints, provider outages and a permanently lost connection cannot be fixed by resumption. This is not a promise of uninterrupted or unlimited free Live Call.

### P1 — No app-wide zero-defect certification
Only the files listed in `changes.diff` were changed in this pass, and the supplied inspection register shows extensive files not semantically inspected. Other app functions, accessibility actions, virtual computer, payment flows, screen reading, permissions, agent tools and all Android lifecycle paths still require separate targeted tests and device verification.

## 5. External references checked

- Gemini API speech generation (AI Studio TTS): https://ai.google.dev/gemini-api/docs/speech-generation
- Gemini Live API session resumption: https://ai.google.dev/gemini-api/docs/live-session
- Gemini Live API best practices: https://ai.google.dev/gemini-api/docs/live-guide
- Google Play target API level policy: https://support.google.com/googleplay/android-developer/answer/11926878
- Android API levels: https://developer.android.com/guide/topics/manifest/uses-sdk-element

## 6. Release status

**Status: source patch assembled; Android build and device validation unverified; NOT Play Store ready.** The most important next engineering steps are API 36 migration on a working Android build environment, real upload signing setup, per-user backend authentication, and on-device Live Call testing. Do not label this build “zero defect”, “fully tested”, or “production ready”.
