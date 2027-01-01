# AETHER v1.27 — Requirements-to-Implementation Gap Register

This register is derived from `AETHER_USER_REQUIREMENTS.md` and the actual source tree. It separates source presence from real operational verification.

## P0 — Must be resolved before claiming a dependable release

| Gap | Evidence | Required work | Status |
|---|---|---|---|
| Android Gradle build and full unit test suite unavailable in this execution environment | Gradle 8.9 distribution DNS failure; Android SDK/ADB absent | Re-run `testDebugUnitTest`, `assembleDebug`, `assembleRelease`, lint and instrumentation tests in a working Android toolchain | BLOCKED |
| Real voice experience not verified on Vivo Y03t | No device, live provider credentials or real model bundle | Test microphone capture, multi-turn conversation, barge-in, speaker playback, quota/network failover, lifecycle and permission changes | BLOCKED |
| Conversation and memory databases are not encrypted at rest | `HistoryDb` and `MemoryDb` use ordinary `Room.databaseBuilder` with no SQLCipher/open-helper encryption | Select a supported SQLCipher integration, design a non-destructive plaintext-to-encrypted migration, test rollback and backup/restore before enabling | CONFIRMED SECURITY GAP; migration BLOCKED pending build/dependency validation |
| Native iOS is absent | No Swift/SwiftUI project; Xcode unavailable | Create native SwiftUI app with shared authenticated API contracts and Apple-approved capabilities; validate in Xcode | NOT IMPLEMENTED / BLOCKED |
| Complete Web/PWA is absent | No full web application project | Build responsive PWA and browser capability matrix without embedding provider secrets | NOT IMPLEMENTED |
| Virtual Computer is not a proven deployed cloud computer | OmniDesk code/config exists; no Docker runtime or deployed session was tested | Deploy isolated environment with auth, quotas, network/file restrictions, audit and real Chromium/Playwright verification | UNVERIFIED / BLOCKED |

## P1 — User-requested capability gaps

| Gap | Current behavior | Next implementation boundary |
|---|---|---|
| Google Drive | App can be opened and visible screen text can be read; Drive aliases added in this pass | Add SAF/document-provider workflows and/or a properly authenticated Google Drive API connector only with explicit user consent; do not claim full Drive search now |
| Photo editing | This pass adds user-initiated image-to-image edit via Gemini 3.1 Flash Image and saves a new copy; warning shown before Send | Current model's official API pricing page lists no free tier; verify billing, response schema, quota/auth failure, large/HEIC photos, Android 8–15 and output save on device |
| All-app screen reading | Accessibility nodes + OCR; screenshot vision is opt-in | Test app-specific accessibility trees and clearly report secure/protected/password surfaces as unreadable |
| Agent-specific Virtual Computers | One computer with per-agent workspaces/browser contexts | If independent OS-level isolation is required, deploy one container/VM per agent with strict quotas; do not describe directory isolation as separate computers |
| Agent autonomy | Four role profiles and sequential plan orchestration | Add durable task ownership, cancellation, conflict control, result validation and approvals before any autonomous external action |
| OEM compatibility | Device/OEM detection and generic fallback paths | Physical test matrix for Funtouch/OriginOS, One UI, HyperOS, ColorOS/OxygenOS, HiOS/XOS and stock Android |

## P2 — Quality improvements
- Verify API model IDs and provider endpoints against current official documentation before changing defaults.
- Measure voice time-to-first-audio and response latency on Vivo Y03t; do not optimize from guesses.
- Run dependency vulnerability scans and inspect Android exported components / deep links with a merged-manifest report.
- Test backup/restore across old AETHER versions, including the newly added photo-edit artifacts (the source image is not copied into app memory or backups).
- Add UI/instrumentation tests for Drive navigation and photo-edit selection/cancellation/save flows.

## Explicit non-goals / platform boundaries
- No ordinary Android app can bypass secure windows, password masking, app sandboxing, or all OEM background restrictions.
- No ordinary iOS app can gain unrestricted control over other apps or system UI. Use Siri/App Intents, Shortcuts, Share Extensions and supported APIs.
- Android APK compatibility does not create a native iOS app.
- A local Docker Compose file does not prove a cloud computer is deployed or reachable.
