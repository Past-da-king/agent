# Agent for iPhone

Native SwiftUI client for iOS 17 and later. The Android and iPhone clients share a repository and use the same Agent node protocol. The Swift package contains the wire types and OpenUI parser. XcodeGen creates the simulator project from `project.yml`.

## Local development

On a Mac with Xcode 26 or newer, install XcodeGen and run `ci/simulator.sh` from this folder. It runs the Swift package tests, builds the unsigned app, and runs an offline XCTest flow in light and dark. The flow captures pairing, the first message event and the completed OpenUI card. Launch a generated project with `xcodegen generate` and `open Agent.xcodeproj`.

Fixtures use an example host and a synthetic certificate fingerprint. Launching the app normally uses the real node and Keychain.

## Node contract

- `agent://pair?v=1&u=…&fp=…&c=…` and a host with an eight-character code both use `POST /v1/pair` with `device` and `wantRoles: ["screen"]`. For a code-only offer the client first reads the certificate during an unauthenticated health probe and asks the user to confirm its fingerprint. Each authenticated request pins the SHA-256 digest of the server leaf certificate. Redirects are rejected. The device pass is stored in this iPhone's Keychain.
- The paired address uses `wss://…/v1/rpc`, bearer authentication, a `hello` frame, then ID-correlated call/result frames. Chat uses `data.list` (phone snapshot v2, including open approvals), `chat.state`, `chat.sendOnce` and `agent:evt:data.changed`. Current nodes publish persisted reply segments over the socket. They do not expose token deltas on that RPC surface.
- Approval cards use the persisted row metadata and send the requested approve or decline decision through `chat.decide`.
- Voice notes use Android’s `TakesApp.kt` and `VoiceMessage.kt` contract. The phone sends mono 16 kHz signed 16-bit PCM through `voice.takeStart`, `voice.takeChunk` and `voice.takeEnd`. The same pinned session sends `chat.sendOnce` with `dictation: {id, pending: true, caption, voice: true}`. On-device speech recognition can provide a fallback caption. The node transcribes the complete recording and updates the row in place.
- Desktop 0.2.195 (`b6019392`) stores a sent note under `user.meta.voice.file` and a reply under `voice_note.meta.file`. Both use `voice.noteAudio`. Build 4 M4A attachments use the authenticated `/v1/file` endpoint when still available.
- Tap the node status or choose **Settings → Switch to server**. Scan or paste a fresh offer, or enter the server address and short code and compare the grouped fingerprint. The newest pairing goes first. Tap a saved node to reorder. Each pairing keeps its own Keychain pass and full certificate pin. On disconnect the app tries saved routes in order. It keeps drafts and uncertain sends on the originating node. A PC-only upgrade needs a fresh server offer.

## Appearance and Simulator proof

Settings uses the Android accent values and the desktop mascot outlines. The default icon stays in place unless the user chooses a Home Screen alternate. Run `node ci/alternate-icons.mjs` to regenerate the two light and dark Ghost icon sets from `Shared/Look.swift`.

The `iOS Simulator` workflow publishes `build5-proof-15` and `build5-proof-17` with light and dark settings, colour and mascot sheets, node status, switching and playback. The same artifacts also cover offline status, the attachment sheet, a photo and PDF, projects, expanded helpers and six OpenUI examples (money, steps, chart, table, list and pie). The light and dark interaction artifacts include the matching stills. All use simulated nodes. The playback still uses synthetic audio and freezes progress at seven seconds. The separate UI test starts and pauses a real player with a synthetic clip. These captures cannot verify live pairing, device audio routes or sideload signing.

## What runs where

- Chat uses the main thread. Questions and approvals call `chat.answer` and `chat.decide`. Library lists the node's devices and profiles. Profile editing and Android's local brain are outside the current client.
- Voice notes stay in Application Support after detaching or sending. Attachments are limited to 20 MB by the node. Library plays and exports local clips. Visible voice notes load from the paired node and use a node-specific audio cache. Live calls use CallKit, echo cancellation, a one-use `voice.liveToken`, Gemini Live audio, `voice.callHandoff` and `voice.callSave` for transcripts. The microphone and Agent audio are kept as separate local CAF tracks. No incoming-call provider exists, so PushKit is absent.
- In chat, tap + for Photos, Camera, Files or Paste image. Pasting an image into the text editor also attaches it. Each file goes through `files.savePasted` before its descriptor is included in `chat.sendOnce`. Tap a bubble to preview the original. The limit is 20 files, each up to 20 MB.
- Question cards accept suggested and typed answers. Approval cards open a review sheet. The node settles competing responses. Helpers group by project and retain expansion choices per node.
- Files accepts attachments up to 20 MB. The Share extension saves a file to the App Group. Open Library to attach it. The paired node sends ordered `receive_file` chunks, verified before publication to Files. The node must allow file delivery to the paired device.
- Face ID gates inserting a Vault reference. The client never asks for plaintext secrets. The current node's protected field challenge is Android-specific and requires both screen and brain roles.
- A widget links to `agent://compose`. Ask Agent in Siri or Shortcuts prepares a message to review. Assign the shortcut to the Action button in iOS Settings. Live Activities show elapsed work time. Use Shortcuts, sharing and node tasks for cross-app work. There is no hidden display, replacement Siri service or general accessibility driver.
- On a connected phone the wake snapshot schedules local notifications and the conversation offers acknowledge and snooze. A disconnected phone may have stale schedules. The iPhone uses time-sensitive alerts for urgent alarms. Critical Alerts require Apple's separate approval and are excluded.

## Push integration

The node adapter is in `Node/push.mjs`. Install it on the node's authenticated device RPC host, using sqliteBindings(db) on a private persistent store with exclusive token binding, token lookup and conditional retirement. Supply a resolver that checks live device membership, screen role, revocation and each event's audience. On revocation remove the binding. Call the returned notifier once per eligible event. Use separate production and development stores and APNs endpoints. The APNs signing key belongs on the node only. The payload contains a random event ID and a generic notification. Reconnect to load the actual data. The shipping node does not yet register this adapter. Run `node --test Node/*.test.mjs` for offline tests.

## CI and distribution

Only pushes to the public repository's ios branch touching iOS sources or its workflow run Simulator CI. It uses standard macOS runners and keeps artifacts for seven days. Simulator fixtures never establish a live connection. Verify microphone, Face ID, APNs, signed extensions, real calls and paired node behavior on hardware before release.

Follow [First TestFlight build](APPLE.md) after activation. Signing and upload run only for an explicitly marked release push to ios after successful Simulator checks and protected environment approval.
