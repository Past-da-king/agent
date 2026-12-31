# First TestFlight build

## Account holder checklist

1. After activation, open [Apple Developer](https://developer.apple.com/account/) and accept any pending membership agreement. Copy the Team ID from Membership details. The enrollment number is a separate identifier.
2. Open [App Store Connect](https://appstoreconnect.apple.com/) → Users and Access → Integrations → App Store Connect API → Request Access. Tick the agreement and click Submit. Apple reviews the request separately.
3. Once approved, open Team Keys → Generate API Key (or +). Name it Agent iOS Signing, choose Admin for distribution certificate and profile management, then Generate. Copy the Key ID and Issuer ID. Download the private .p8 once to protected local storage. This team key has broad access across the account. Never paste it into a chat or commit it.
4. For notifications, open [Developer Keys](https://developer.apple.com/account/resources/authkeys/list) → + → Apple Push Notifications service (APNs) → Configure. Select production and restrict the topic to the host app when available. Register and download the separate key once. Keep this key and its ID on the node. TestFlight uses production APNs.

## Release operator

Keep the existing iOS prefix com.past9.agent.ios. Android keeps com.past9.phoneaos. The platforms share the com.past9 namespace. Register these explicit IDs under Certificates, Identifiers & Profiles.

| Identifier | Use | Capabilities |
| --- | --- | --- |
| com.past9.agent.ios | Agent | Push Notifications, Time Sensitive Notifications, App Groups |
| com.past9.agent.ios.share | Share extension | App Groups |
| com.past9.agent.ios.widget | Widget and Live Activity | WidgetKit |
| group.com.past9.agent.ios | App Group | Assign to host and Share extension |

In App Store Connect → Apps → + → New App, select iOS, choose the available app name and primary language, the host bundle ID above and a unique SKU such as agent-ios-001. Choose the internal tester in TestFlight → Internal Testing after the build processes. Complete any export compliance review before testing. No external distribution is configured.

## Signing on the trusted machine

Use the approved team key and the matching Team ID. The one-time command creates one Apple Distribution certificate through the API. Check the existing team certificate inventory before issuing. Reuse an existing exportable Apple Distribution identity and its matching certificate ID when possible. Never revoke an existing identity to free a slot.

Set ASC_KEY_PATH to the absolute path of the downloaded team key, plus ASC_KEY_ID, ASC_ISSUER_ID and APPLE_TEAM_ID. Run from ios on a machine with Node 22+ and OpenSSL.

```sh
node ci/distribution.mjs --self-test
# Only for initial issuance when a new distribution identity is needed
node ci/distribution.mjs --issue-once
```

The one-time command writes an encrypted private key, certificate, password and PKCS#12 bundle under ~/.agent-apple-distribution. Back these up securely. An existing directory blocks reissuance, including after an interrupted request. Review the portal and recover the original key before retrying.

## Protected workflow

Create the GitHub environment ios-testflight, restrict deployments to the ios branch and enable required review. Only trusted release owners may change ios. The operator sets these encrypted environment secrets from the trusted machine. The team key is for App Store Connect only.

| Secret | Source |
| --- | --- |
| APPLE_TEAM_ID | Developer Membership details |
| ASC_KEY_ID, ASC_ISSUER_ID | App Store Connect Team Keys |
| ASC_KEY_P8_BASE64 | Single-line Base64 of the team .p8 |
| DIST_CERT_ID | cert-id from the API response |
| DIST_P12_BASE64 | Single-line Base64 of distribution.p12 |
| DIST_P12_PASSWORD | password from the protected signing directory |

Only after setup, enable repository variable IOS_BETA_ENABLED with value true. A push to ios changing ios/** with a commit subject beginning `[testflight] ` runs Simulator checks first. The protected beta job imports the identity into an ephemeral keychain, provisions all three targets with Fastlane, signs, uploads to TestFlight and removes the keychain. Ordinary pushes run unsigned tests only. Never put keys in Simulator artifacts. This branch-only workflow does not use workflow_dispatch because GitHub requires that trigger on the default branch.

The automatic signing job uses repository Actions secrets `ASC_KEY_ID`, `ASC_ISSUER_ID`, and `ASC_KEY_P8` (PEM or Base64), and reads `APPLE_TEAM_ID` from repository variables. The same `[testflight] ` push runs this job after the simulator checks pass.

## APNs

Install Node/push.mjs on the private node using the authorized RPC host, sqliteBindings on a private database and the current audience resolver described in README. Supply apns with the node-only APNs private key, its key ID, Apple Team ID, topic com.past9.agent.ios and sandbox false. Register on each token refresh. A push carries an opaque ID and generic alert. Tapping refreshes data over the pinned connection. Exercise token rotation, revoke, delivery to a locked signed device, notification tap and time-sensitive wake-up. Critical Alerts and incoming VoIP calls are excluded.

[Apple API access](https://developer.apple.com/help/app-store-connect/get-started/app-store-connect-api/) · [Certificate creation](https://developer.apple.com/documentation/appstoreconnectapi/post-v1-certificates) · [Fastlane provisioning](https://docs.fastlane.tools/actions/sigh/) · [GitHub triggers](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)

## Encrypted push previews (20 Dec 2026)
The node seals the lock-screen words with AES-256-GCM under a key the phone makes (App Group keychain, sent in `push.register`); the `AgentNotify` extension (`com.past9.agent.ios.notify`) opens `enc` and replaces "New message". Apple only sees the sealed blob. The beta_auto lane archives unsigned, applies ad hoc entitlements and uses Apple cloud signing only at export. Never revoke certificates based on their display name. Check issuance records and ownership first.

## Internal TestFlight candidate (24 Dec 2026)

Source commit `47d493164d72b7e71d285497a6af5e1975e6cb8a`. This documentation entry triggers the existing internal TestFlight workflow.

## Internal TestFlight candidate (31 Dec 2026)

Source commit `3d02085bc12a51993561b6d83c43cf24b9294307` (send one of his messages to another chat). Checks: run 52948795354. This documentation entry triggers the existing internal TestFlight workflow.

## Internal TestFlight candidate (31 Dec 2026, second)

Source commit `076a5683a79e9d1d776a0d3ef9a6d6e10f882edc` (give one of his messages to a helper). Checks: run 52974949996. This documentation entry triggers the existing internal TestFlight workflow.

## Internal TestFlight candidate (31 Dec 2026, third)

Source commit `7fe82a2bd105133b8562fc366d2bcad74830c8a5` (one connection attempt at a time, each with an end, and a fresh one on opening the app). Checks: run 53012030541 on `74056848b7ba99d759dffbff61325e9202b513b1`, the same app code; the source commit adds only checks. This documentation entry triggers the existing internal TestFlight workflow.
