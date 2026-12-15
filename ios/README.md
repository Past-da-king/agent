# Agent for iPhone

Native SwiftUI client for iOS 17 and later. The Android and iPhone clients share a repository and use the same Agent node protocol. The Swift package contains the wire types and OpenUI parser. XcodeGen creates the simulator project from `project.yml`.

## Local development

On a Mac with Xcode 26 or newer, install XcodeGen and run `ci/simulator.sh` from this folder. It runs the Swift package tests, builds the unsigned app, and runs an offline XCTest flow in light and dark. The flow captures pairing, the first message event and the completed OpenUI card. Launch a generated project with `xcodegen generate` and `open Agent.xcodeproj`.

Fixtures use an example host and a synthetic certificate fingerprint. Launching the app normally uses the real node and Keychain.

## Node contract

- `agent://pair?v=1&u=…&fp=…&c=…` and a host with an eight-character code both use `POST /v1/pair` with `device` and `wantRoles: ["screen"]`. For a code-only offer the client first reads the certificate during an unauthenticated health probe and asks the user to confirm its fingerprint. Each authenticated request pins the SHA-256 digest of the server leaf certificate. Redirects are rejected. The device pass is stored in this iPhone's Keychain.
- The paired address uses `wss://…/v1/rpc`, bearer authentication, a `hello` frame, then ID-correlated call/result frames. Chat uses `data.list` (phone snapshot v2, including open approvals), `chat.state`, `chat.sendOnce` and `agent:evt:data.changed`. Current nodes publish persisted reply segments over the socket. They do not expose token deltas on that RPC surface.
- Approval cards use the persisted row metadata and send the requested approve or decline decision through `chat.decide`.
- A voice note is AAC in an M4A container. The client uploads it with `files.savePasted(name, mime, {"$b64": …})` and passes the returned attachment to `chat.sendOnce`.
- Sources checked are Android's `remote/Pairing.kt`, `remote/Net.kt`, `remote/RemoteSession.kt` and `remote/RemoteRows.kt`, and the shipping node's pair, RPC, chat and file handlers. The app uses the paired address. Multi-brain failover, token-delta streaming, and live push integration remain open. Pairing QR URLs can be pasted or opened through the operating system.

## What runs where

- Chat uses the main thread. Questions and approvals call `chat.answer` and `chat.decide`. Library lists the node's devices and profiles. Profile editing and Android's local brain are outside the current client.
- Voice notes stay in Application Support after detaching or sending. Attachments are limited to 20 MB by the node. Library plays and exports local clips. Remote voice notes load on tap. Live calls use CallKit, echo cancellation, a one-use `voice.liveToken`, Gemini Live audio, `voice.callHandoff` and `voice.callSave` for transcripts. The microphone and Agent audio are kept as separate local CAF tracks. No incoming-call provider exists, so PushKit is absent.
- Files accepts attachments up to 20 MB. The Share extension saves a file to the App Group. Open Library to attach it. The paired node sends ordered `receive_file` chunks, verified before publication to Files. The node must allow file delivery to the paired device.
- Face ID gates inserting a Vault reference. The client never asks for plaintext secrets. The current node's protected field challenge is Android-specific and requires both screen and brain roles.
- A widget links to `agent://compose`. Ask Agent in Siri or Shortcuts prepares a message to review. Assign the shortcut to the Action button in iOS Settings. Live Activities show elapsed work time. Use Shortcuts, sharing and node tasks for cross-app work. There is no hidden display, replacement Siri service or general accessibility driver.
- On a connected phone the wake snapshot schedules local notifications and the conversation offers acknowledge and snooze. A disconnected phone may have stale schedules. The iPhone uses time-sensitive alerts for urgent alarms. Critical Alerts require Apple's separate approval and are excluded.

## Push integration

The node adapter is in `Node/push.mjs`. Install it on the node's authenticated device RPC host, using sqliteBindings(db) on a private persistent store with exclusive token binding, token lookup and conditional retirement. Supply a resolver that checks live device membership, screen role, revocation and each event's audience. On revocation remove the binding. Call the returned notifier once per eligible event. Use separate production and development stores and APNs endpoints. The APNs signing key belongs on the node only. The payload contains a random event ID and a generic notification. Reconnect to load the actual data. The shipping node does not yet register this adapter. Run `node --test Node/*.test.mjs` for offline tests.

## CI and distribution

Only pushes to the public repository's ios branch touching iOS sources or its workflow run Simulator CI. It uses standard macOS runners and keeps artifacts for seven days. Simulator fixtures never establish a live connection. Verify microphone, Face ID, APNs, signed extensions, real calls and paired node behavior on hardware before release.

After Apple Developer enrollment, register com.past9.agent.ios and its .widget and .share extensions. Register group.com.past9.agent.ios for the host and Share extension. Enable Push Notifications and Time Sensitive Notifications on the host. Create the App Store Connect app and prepare distribution signing on the Mac. Use a separate App Store Connect API key with the required signing and upload permissions. Supply APPLE_TEAM_ID, ASC_KEY_ID, ASC_ISSUER_ID and ASC_KEY_PATH (absolute path outside the repo) through protected settings. With a clean ios checkout, Xcode 26 and XcodeGen, run `bundle install` and `bundle exec fastlane ios beta` in ios. The lane requests automatic provisioning and uploads to TestFlight. No upload is triggered by CI.
