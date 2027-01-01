# AETHER — User Requirements Recovered from Project Memory

**Scope source:** the user's remembered AETHER vision and constraints from earlier conversations, checked against the v1.27 source archive. This is the product requirement baseline for subsequent engineering passes.

## Product direction
AETHER is first a personal AI companion that lives on the user's Android phone, primarily communicates in Bangla (with English support), and can later grow into an AI business operating system. It must behave like a dependable assistant, not a chat screen that merely claims to have acted.

## Required capabilities and current evidence

| Requirement | User's intended behavior | v1.27 source evidence | Current status |
|---|---|---|---|
| Natural companion conversation | Warm, human, context-aware Bangla/English conversation | Compose chat, persona instructions, mood/persona handling, provider routing | IMPLEMENTED; quality and latency NOT TESTED on device |
| Natural voice | Female companion-like voice; selectable persistent male and female identities | Gemini Live, streaming TTS, ElevenLabs voice IDs, Voice A/B settings, optional phone TTS emergency fallback | IMPLEMENTED; live API and audible device test UNVERIFIED |
| Reliable live call | Hear speech, answer for multiple turns, stop when interrupted, recover from network/provider failure | `LiveCallEngine`, `VoiceState`, `VoiceRecorder`, `PcmStreamPlayer`, fallback manager | IMPLEMENTED in source; full end-to-end device verification BLOCKED |
| AI provider orchestration | Multiple brains, multiple keys, health-aware fallback, free/low-cost priority, no silent paid fallback | Gemini, Groq, Z.ai, OpenRouter, key rotation, health/cooldown, model panel | IMPLEMENTED in source; live provider contracts/quotas NOT TESTED |
| Phone control | Open apps, read visible screen, tap, type, scroll, navigate settings, use device functions | `AssistantAccessibilityService`, `ToolExecutor`, `UniversalAutomator`, `DeviceControl` | PARTIAL; public APIs/permissions/OEM UI limit control |
| Read any app screen | Read available accessibility text; use OCR/vision where permitted; never invent unseen text | `read_screen`, `ScreenText`, accessibility node traversal, OCR, opt-in screenshot `screen_watch` | PARTIAL; secure/password/protected surfaces and apps may hide content |
| Recognize installed/visible apps | Identify apps on home screen/app drawer and inspect installed apps | `screen_apps`, `AppIconIndex`, `DeviceScanner`, `app_list` | IMPLEMENTED in source; OEM/device accuracy NOT TESTED |
| Google Drive and local files | Open Drive, navigate folders, identify visible files, inspect selected documents | `open_app`, screen reading/navigation, `DocReader`; Google Drive was in device profile | PARTIAL; this pass added explicit Drive/Photos/Files aliases; no direct Google Drive API or full recursive Drive search |
| Gallery photo understanding | Select a photo and ask AETHER to describe/read it | Chat `OpenDocument` image picker and `analyzeImage` | IMPLEMENTED |
| Gallery photo editing | Select an existing photo, describe the edit, create a new edited copy without overwriting original | This pass adds Attach → Edit a photo, Gemini 3.1 Flash Image image-to-image request, bounded input/output, save-as-new and a pre-send paid-tier warning | SOURCE IMPLEMENTED; Android build and live Gemini image edit NOT TESTED; current model API has no free tier |
| Video analysis and editing help | Read frames/audio, produce summaries/cut points/captions and guide CapCut | `VideoAnalyzer`, video attach/share, `capcut_edit` | PARTIAL; CapCut automation is experimental and app-version dependent |
| Messaging and social tasks | WhatsApp, imo, Messenger, Telegram, Instagram, TikTok, X, LinkedIn, SMS and related app actions | `UniversalAutomator`, `social_action`, `social_upload`, `social_inbox`, `universal_message` | PARTIAL; UI automation varies by app version; every outbound action must be user-approved |
| User approval | Supervised autonomy; every external/client message needs explicit approval; purchases/publishing/irreversible actions require approval | `confirmLater`, `ActionGuard`, approval cards, draft-only background reply path | IMPLEMENTED in main paths; requires Android regression testing |
| Multi-agent team | JARVIS, MANAGER, MUNSHI, EDITOR; delegation, activity, shared context, bounded plans | `AgentCore`, `AgentPlanner`, `AgentVerifier`, `AgentActivityStore`, Agents UI | PARTIAL; role orchestration exists; not four independent autonomous model instances |
| Creator/business operations | Client CRM, follow-ups, invoices, payment details, social content and task progress | `ClientStore`, `save_client`, `make_invoice`, social tools, Agents tab | PARTIAL; local business workflows exist; external integrations still need per-action verification |
| Persistent memory | Remember user-approved facts, retrieve them, preserve chat/history locally | Room memory/history, `MemoryRepo`, backup/restore | IMPLEMENTED; encryption at rest is a gap (see below) |
| Privacy and secrets | No unnecessary account/server dependency; user-owned API keys; local protected data; never expose keys in logs | EncryptedSharedPreferences for settings/keys, screenshot consent, app-private data | PARTIAL; Room chat/memory DB files are not encrypted at rest in current source |
| Virtual Computer | Genuine remote Ubuntu/Linux desktop, Chromium, Playwright, terminal, files, screenshots, agent workspaces | OmniDesk FastAPI/Docker/XFCE/noVNC/Playwright, per-agent folders and browser contexts | PARTIAL; source/config exists, deployment not verified; all agents share one computer/container, not separate VMs |
| Agent-specific computers | Each agent should have an isolated environment | Per-agent workspace directories and browser contexts | PARTIAL; directory/context isolation only, not a separate VM/container per agent |
| Reliability and evidence | Reproduce bugs, root-cause fixes, tests, rollback, honest VERIFIED/UNVERIFIED/BLOCKED reporting | Engineering registers, backend tests, regression tests, action logs | REQUIRED; full file-by-file audit and Android build still incomplete |
| Android OEM compatibility | Vivo Y03t Android 14 first; then broad Android versions and Funtouch/OriginOS, One UI, HyperOS, ColorOS, etc. | minSdk 26, targetSdk 35, device scanner/OEM hints, capability checks | DECLARED/PARTIAL; only source compatibility, not universal device verification |
| iOS | Native iPhone/iPad companion with Apple-supported integrations | No Swift/SwiftUI app in archive | NOT IMPLEMENTED |
| Web/PWA | Responsive browser companion and cross-device continuity | No complete Web/PWA app in archive | NOT IMPLEMENTED |

## Hard operating constraints
1. Autonomy is **supervised**, not unrestricted.
2. Every client/outbound message requires the user's approval, including messages prepared by agents.
3. Do not publish, purchase, book, delete, or perform irreversible external actions without approval.
4. Do not claim success unless the actual target app/service provides action-specific evidence.
5. Do not invent API capabilities, free quotas, model IDs, app state, file contents, or remote-computer execution.
6. Preserve existing working features and user data; prefer small reversible changes.
7. Prioritize free/low-cost providers and low latency, but never silently substitute a paid model or degrade task requirements.
8. Keep API keys out of source, URLs, logs and reports. The current encrypted settings store is not proof that the Room databases are encrypted.
9. AETHER must work as an Android personal assistant first; cross-platform foundations must not destabilize Android.
10. Respect platform permission boundaries. “Full phone control” cannot mean bypassing Android/iOS security, secure surfaces, app sandboxing or OEM restrictions.

## Hardware and performance target
Initial reference device: Vivo Y03t, Android 14, 4 GB RAM, 64 GB storage, 720×1497 display. Keep image/audio buffers, queues, background services and concurrency bounded. Verify additional Android/OEM combinations separately; a minimum SDK declaration is not device certification.
