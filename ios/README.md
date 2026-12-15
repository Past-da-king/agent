# Agent for iPhone

Native SwiftUI client for iOS 17 and later. The Android and iPhone clients share a repository and use the same Agent node protocol. The Swift package contains the wire types and OpenUI parser. XcodeGen creates the simulator project from `project.yml`.

## Local development

On a Mac with Xcode 16 or newer, install XcodeGen and run `ci/simulator.sh` from this folder. It runs the Swift package tests, builds the unsigned app, and runs an offline XCTest flow in light and dark. The flow captures pairing, the first message event and the completed OpenUI card. Launch a generated project with `xcodegen generate` and `open Agent.xcodeproj`.

Fixtures use an example host and a synthetic certificate fingerprint. Launching the app normally uses the real node and Keychain.

## Node contract

- `agent://pair?v=1&u=…&fp=…&c=…` and a host with an eight-character code both use `POST /v1/pair` with `device` and `wantRoles: ["screen"]`. For a code-only offer the client first reads the certificate during an unauthenticated health probe and asks the user to confirm its fingerprint. Each authenticated request pins the SHA-256 digest of the server leaf certificate. Redirects are rejected. The device pass is stored in this iPhone's Keychain.
- The paired address uses `wss://…/v1/rpc`, bearer authentication, a `hello` frame, then ID-correlated call/result frames. Chat uses `data.list` (phone snapshot v2, including open approvals), `chat.state`, `chat.sendOnce` and `agent:evt:data.changed`. Current nodes publish persisted reply segments over the socket. They do not expose token deltas on that RPC surface.
- Approval cards use the persisted row metadata and send the requested approve or decline decision through `chat.decide`.
- A voice note is AAC in an M4A container. The client uploads it with `files.savePasted(name, mime, {"$b64": …})` and passes the returned attachment to `chat.sendOnce`.
- Sources checked are Android's `remote/Pairing.kt`, `remote/Net.kt`, `remote/RemoteSession.kt` and `remote/RemoteRows.kt`, and the shipping node's pair, RPC, chat and file handlers. Phase 1 uses the paired address. Multi-brain failover, incoming file transfers, token-delta streaming, camera QR scanning, and push delivery are future work. Pairing QR URLs can be pasted or opened through the operating system.

## CI and distribution

The public GitHub repository runs standard macOS workers only on pushes to the `ios` branch that change iOS files or the workflow. The job skips private forks and has a ten-minute timeout. A lightweight package with no remote dependencies keeps setup short. At 22 relevant pushes a month, budget up to 220 runner minutes at $0 in the public repo. Artifacts expire after seven days.

For the first TestFlight build, activate Apple Developer Program membership, choose the Apple team and register `com.past9.agent.ios` (or an available bundle ID) and an App Store Connect app record. Apple-managed signing through Xcode Cloud is an option after the repo is linked. A GitHub/Fastlane upload would need an App Store Connect API key with upload access plus Apple Distribution signing and provisioning material or an approved managed-signing setup. Put any credentials in the selected provider's encrypted secret store. Add Ayanda as an internal TestFlight tester, then accept the invitation in TestFlight on the iPhone. The simulator workflow uses no signing credentials.
