# AETHER iOS Architecture Specification

**Status:** Specification only. No Xcode/macOS toolchain or native iOS source was present in the v1.27 environment, so no iOS build is claimed.

## Product boundary
Build a native SwiftUI application for iPhone and iPad. Do not attempt to run the Android APK on iOS or port Android AccessibilityService behavior. iOS integrations must use public Apple APIs and explicit user actions.

## Proposed modules
- `AetherApp`: SwiftUI app lifecycle, navigation and deep-link routing.
- `AetherCore`: platform-neutral API models, conversation state, task state, approval state and error taxonomy. Keep device operations out of this module.
- `AetherAPI`: URLSession client for authenticated backend calls, streaming responses, retries with bounded backoff and cancellation.
- `AetherVoice`: AVAudioSession, AVAudioEngine capture/playback, audio route changes, interruption handling, echo/noise policy and streaming transport.
- `AetherIntents`: App Intents and Siri Shortcuts for explicitly supported tasks.
- `AetherShare`: Share Extension for user-selected text, links, photos and documents.
- `AetherFiles`: PhotosPicker, fileImporter and security-scoped URL access.
- `AetherNotifications`: UNUserNotificationCenter permission and user-approved local/push notifications.
- `AetherSecurity`: Keychain-backed credentials, CryptoKit encrypted local stores and device-pairing tokens.

## Supported integrations
- SwiftUI navigation and accessible controls.
- App Intents / Siri Shortcuts for operations Apple exposes.
- Share Extension for content the user explicitly shares to AETHER.
- PhotosPicker and fileImporter for selected media/documents.
- AVAudioSession/AVAudioEngine for foreground voice conversations and permitted background audio modes.
- UserNotifications for approved notifications and reminders.
- Keychain for API credentials and device-pairing secrets.

## Explicit iOS limitations
- No unrestricted reading of another app's screen or accessibility tree.
- No arbitrary taps, typing or navigation inside other apps.
- No reading of other apps' private files or folders.
- No background microphone always-on wake word unless an Apple-approved capability and user-visible mode permit it; do not promise Android-style continuous wake.
- App Intents/Shortcuts are limited to declared intents and OS approval.
- Background execution is system-controlled and not guaranteed.

## Approval and privacy model
- External messages, publishing, purchases and irreversible actions require an in-app approval sheet immediately before dispatch.
- Share Extension content is sent to a model only after the user confirms the action in the extension/app.
- Keep API keys in Keychain; never put provider keys in WebView, logs or URLs.
- Encrypt local chat/memory databases with CryptoKit-backed key management; design versioned migration and recovery before storing real user data.
- Support explicit export/delete controls and document what the backend stores.

## Validation required in Xcode
1. Build on the minimum supported iOS deployment target and current iOS SDK.
2. Run Swift unit tests for API models, task transitions, approvals, retry/cancellation and encrypted storage.
3. Run UI tests on iPhone and iPad layouts, VoiceOver, Dynamic Type and dark/light appearances.
4. Test AVAudioSession interruptions, route changes, Bluetooth, phone-call interruption and background/foreground transitions.
5. Test PhotosPicker/fileImporter security-scoped access and large HEIC images.
6. Verify App Intents and Share Extension on physical devices.
7. Verify backend pairing, authentication, per-device session isolation and revocation.

## Delivery gate
No iOS feature may be labeled SUPPORTED until it has a working Swift implementation and is tested in Simulator or on a physical iPhone/iPad. The source archive currently contains no iOS implementation.
