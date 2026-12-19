# TestFlight for Agent (iPhone): switch-on steps

State: the CI job `testflight-asc` in `.github/workflows/ios.yml` is built and **skipped while the secrets are missing**, so CI stays green. Nothing here is switched on until Apple activates the Developer Program (Individual, Ayanda Phaketsi, enrollment HB63NHPPYK) and the three secrets exist.

## One-time Apple steps (account holder, after activation)

1. Sign in at [developer.apple.com/account](https://developer.apple.com/account) and accept any pending agreement. Note the Team ID under Membership details (10 characters).
2. **Register the bundle ids** (Certificates, Identifiers & Profiles > Identifiers > +). Automatic signing can create them, but registering first lets the job read the Team ID.
   - `com.past9.agent.ios` (host app): Push Notifications, Time Sensitive Notifications, App Groups
   - `com.past9.agent.ios.share`, `com.past9.agent.ios.widget`, `com.past9.agent.ios.broadcast`: App Groups
   - App group `group.com.past9.agent.ios`, assigned to the host and the extensions
3. **Create the app record**: App Store Connect > Apps > + > New App. Platform iOS, name Agent (or the free name he picks), primary language English, bundle id `com.past9.agent.ios`, SKU `agent-ios-001`.
4. **Create the API key**: App Store Connect > Users and Access > Integrations > App Store Connect API. Press Request Access once if shown. Under Team Keys press + , name it `Agent iOS CI`, role **Admin** (needed so Xcode can create certificates and profiles), Generate. Note the **Key ID** and the **Issuer ID** at the top of the page. Download the `.p8` once (Apple allows one download).
5. **Add him as internal tester**: Users and Access > Users > his Apple ID must be a user (Admin or App Manager is fine). Then TestFlight > Internal Testing > + group, add his Apple ID and tick automatic distribution so each processed build appears on his phone.

## One-time GitHub steps (main agent, with Ayanda's yes)

Repo Past-da-king/agent > Settings > Secrets and variables > Actions. Add these repository secrets (never paste them in chat or commit them):

| Secret | Value |
| --- | --- |
| `ASC_KEY_ID` | Key ID from step 4 |
| `ASC_ISSUER_ID` | Issuer ID from step 4 |
| `ASC_KEY_P8` | The full text of the `.p8` file (the PEM with BEGIN and END lines), or its single-line base64 |

Optional repository variable `APPLE_TEAM_ID` (not a secret). If unset, the job reads the Team ID from the registered bundle id, so step 2 must be done.

## Ship a build

Push a commit to the `ios` branch that changes `ios/**` and whose subject starts with `[testflight] `, for example `[testflight] build 19`. The workflow:

1. runs the Simulator tests (same as every push);
2. `asc-gate` checks the three secrets. If any is missing it ends with a notice "TestFlight upload skipped" and the run stays green;
3. `testflight-asc` writes the key to a temp file, generates the project, archives with automatic signing (`-allowProvisioningUpdates` with the API key), exports for the App Store and uploads with `fastlane ios beta_auto`. The build number is `18.<run number>` so every upload is unique. The key file is deleted at the end.

The build appears in TestFlight after Apple's processing (usually 5 to 20 minutes). Answer the export compliance question once in App Store Connect (the app only uses standard HTTPS and Apple crypto). Then install from the TestFlight app on his iPhone.

## Notes

- Location "Always", Live Activities, AlarmKit and push need nothing beyond the capabilities above. Push uses the production APNs environment in TestFlight, so the node needs its APNs key (see ios/APPLE.md).
- The older manual-signing job `testflight` (needs a distribution certificate, `DIST_*` secrets and the variable `IOS_BETA_ENABLED`) is left as a fallback. It is off. Use `testflight-asc` first.
- Until activation the only install route is the unsigned IPA in `~/out/ios-agent/`, sideloaded.
