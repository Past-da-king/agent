# Agent — instructions for coding agents

An autonomous Android agent (Kotlin, Jetpack Compose, Room, WorkManager): its own
agent loop and browser on the phone, optionally driven through a paired desktop.
This file carries only what lookups cannot tell you — unwritten conventions,
reasons, and gotchas. Commands and product facts live in their source of truth;
follow the pointer instead of a restatement here.

## Pointers

- **Build, install, tests, translations:** `README.md` — "Build from source",
  "Fix a translation". Run exactly the commands given there.
- **Modules:** `settings.gradle.kts` (`:app`, `:wear`, `:wearproto`, watch faces).
- **Agent loop and providers:** `agent/Providers.kt`, `agent/ModelCatalog.kt`,
  `agent/AgentRuntime.kt` (`providerFor`), `agent/ModelRouting.kt` (per-turn-kind
  routes, issue #64).
- **Settings and secrets:** `data/Settings.kt` (`Provider`, `PowerMode`, `SubKind`,
  `SettingsStore`), `data/ModelRoutes.kt`.
- **Subscription runtimes:** `runtime/SubscriptionRuntime.kt` (`SubSpecs`,
  `RuntimePacks`) plus `app/src/main/assets/runtime/bridge-*.mjs`. Packs are
  downloaded, not shipped; `tools/build-runtime-pack.sh` builds them locally.
- **Onboarding and wiring:** `ui/screens/Onboarding.kt` (`keySteps`,
  `OnboardingActions.testKey`/`listModels`), `MainActivity.kt` (`testKey`).

## Work loop

1. **Trace.** Find the definition and every call site of what you will touch
   (`Provider`, `SubKind`, a string resource — all locales when it is user-visible).
   Done when every exhaustive `when` over that enum is on your list.
2. **Patch small.** Smallest diff that closes the issue, in the surrounding style,
   with tests beside the existing ones in `app/src/test/...`. Done when the diff
   touches only the traced sites plus their tests.
3. **Verify.** Run `./gradlew testDebugUnitTest` (unit tests, Robolectric,
   Roborazzi light/dark screenshots). Done when it is green — or when you state
   plainly that it did not run (no SDK/toolchain) and nothing claims otherwise.
4. **Secrets.** Keys and tokens live only in `EncryptedSharedPreferences`
   (`SettingsStore` secrets, Android Keystore). Keep them out of commits, tests,
   fixtures, and logs. Done when the gitleaks scan (`.gitleaks.toml`,
   `tools/hooks/pre-commit`) would pass.

## Live model lists

A picker shows what the signed-in account can run *today*, fetched live — never
a catalogue snapshot, and never gated on one flagship model.

- **API key:** `ModelCatalog.forKey` asks the provider's own `/models`;
  models.dev only enriches names, vision flags, and release dates. `testKey`
  tries the listed models in order (401/403 = bad key, 429 = no credit) instead
  of pinning the check to `Provider.defaultModel` — a key without `gpt-5`
  access is still a good key.
- **Claude subscription:** `ModelCatalog.claudeLive` reads the OAuth token
  Claude Code saved under `runtime/home/.claude/.credentials.json`.
- **Codex subscription:** read Codex CLI's own cache first,
  `runtime/home/.codex/models_cache.json` (`models[]`: `slug`/`model`,
  `display_name`, `hidden`, `visibility`), excluding hidden and non-chat
  models. Fall back to the models.dev `gpt-5*` list plus "Codex default" only
  before Codex has run once and written the cache.

Done when a plan able to run newer models (e.g. `gpt-6.x`) actually lists them.

## Adding a provider or a subscription

One branch, one checklist — done when every row compiles and is reachable from
the UI:

- **Provider (`data/Settings.kt`):** enum entry (`label`, `defaultModel`,
  `helperModel`, `baseUrl`); `devIds` entry in `ModelCatalog`; a branch (or the
  compat default) in `AgentRuntime.providerFor`; onboarding `keySteps`
  (platform URL + steps) and English strings in `res/values/`; a `voiceKey`
  mapping in `SettingsStore` when the provider also speaks.
- **Subscription (`SubKind`):** `SubSpecs` entry (bridge script, native bins,
  token env, sign-in help); runtime pack id in `runtime/RuntimePacks.kt`; a
  `bridge-*.mjs` in assets; sign-in in `SubscriptionRuntime.login` (Claude and
  Antigravity paste a code, Codex returns via localhost, OpenCode is a key);
  a live model list in `ModelCatalog.forSubscription` (above).

## Guardrails

- The API-key path works with no runtime pack downloaded; subscription packs
  are an addition, never a prerequisite for it.
- HTTPS everywhere by default; plain HTTP only for loopback or the explicit
  per-server opt-in (`agent/HttpPolicy.kt`, `allowHttp`).
- Strings: English source in `res/values/`; the other locales are machine
  translated. Touching translations means running
  `python3 scripts/check-translations.py` (see README, "Fix a translation").

## Pull requests

- Branch `fix/<slug>` or `feat/<slug>`; commit subject states the why
  (see `git log` for the house style).
- Without write access: fork, branch there, PR into `Past-da-king/agent:main`.
- The only CI is the secret scan (`.github/workflows/secret-scan.yml`).
  Green there says nothing about building — state in the PR what you actually
  ran (tests, build, device) and what remains unverified.
