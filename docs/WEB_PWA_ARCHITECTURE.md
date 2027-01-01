# AETHER Web / PWA Architecture Specification

**Status:** Specification only. The v1.27 archive does not contain a complete web app; no PWA build is claimed.

## Recommended implementation
- TypeScript + React with a Vite build and a standards-based PWA service worker.
- Responsive design for desktop, Android browsers and iOS Safari.
- Shared API contracts and task/approval models with the Android/iOS clients; do not share native device code.
- Server-mediated provider access. Never embed Gemini, ElevenLabs or other provider secrets in browser JavaScript.
- Use the existing Cloudflare Worker only after adding an explicit device/user pairing and session-isolation design; current Worker tests are not proof of production deployment.

## Initial feature slices
1. Pairing/login and session revocation.
2. Chat history and streaming conversation.
3. User approval inbox for outbound actions.
4. Task list, task activity and agent status.
5. Memory review/export/delete.
6. File upload using user-selected files.
7. Virtual Computer panel for authenticated remote sessions.
8. Responsive settings and provider health.

## Browser capability detection
At runtime probe and record support for:
- `getUserMedia` and audio codec support.
- MediaRecorder and audio playback behavior.
- Service Worker, Push API and Notification permission.
- IndexedDB and quota availability.
- File picker / drag-and-drop support.
- Clipboard read/write permission.
- WebSocket or streaming fetch availability.

Always provide a text-chat fallback when microphone, background audio, notifications or storage APIs are unavailable. iOS Safari background execution is especially restricted; do not promise persistent microphone or agent execution in a closed tab.

## Security requirements
- HTTPS only.
- Short-lived, revocable device/session tokens; avoid long-lived bearer tokens in query strings.
- Server-side authorization on every conversation, memory, file and Virtual Computer request.
- Strict upload size/type limits, malware scanning where infrastructure permits, path isolation and expiring object URLs.
- CSRF protection for cookie sessions, CSP, strict CORS allowlists and dependency scanning.
- External messages, publishing, purchases and irreversible actions require an approval record and one-time action token.
- Do not log message bodies, file contents, provider keys or authentication headers.

## Cross-device continuity
A signed-in or paired identity owns conversations, memories, tasks and agent state. Each device has its own capabilities and permissions. Device capabilities must never be inferred from another device's profile. Keep local-first caching with explicit sync conflict rules.

## Validation required before release
- Unit and integration tests for API auth, conversation continuity, approval replay prevention and session isolation.
- Playwright tests for Chromium, Firefox and WebKit; responsive viewport tests.
- Manual Safari on iOS, Chrome on Android and desktop browser checks.
- Offline/poor-network tests, reconnect, cancellation and duplicate-submit tests.
- Accessibility checks for keyboard navigation, screen readers, contrast and reduced motion.
- PWA install/update/uninstall and stale service-worker cache tests.

## Delivery gate
No Web/PWA capability may be labeled SUPPORTED until an actual web app exists, builds, passes browser tests and uses production-grade authentication. The source archive currently has no complete web app.
