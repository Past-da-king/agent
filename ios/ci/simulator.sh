#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
mkdir -p artifacts
stage="${1:-all}"
if [[ "$stage" == build || "$stage" == all ]]; then
swift test
node --test Node/*.test.mjs
ruby -c fastlane/Fastfile
ruby ci/release-check.rb
node ci/distribution.mjs --self-test
node ci/alternate-icons.mjs
xcodegen generate
sdk="$(xcrun --sdk iphonesimulator --show-sdk-version)"
echo "Selecting an iPhone for the Xcode iOS $sdk simulator SDK"
runtime="com.apple.CoreSimulator.SimRuntime.iOS-${sdk//./-}"
simulator="$(xcrun simctl create "Agent iPhone ${PHONE:-15}" "com.apple.CoreSimulator.SimDeviceType.iPhone-${PHONE:-15}" "$runtime")"
echo "$simulator" > DerivedDataDevice.txt
else
  simulator="$(cat DerivedDataDevice.txt)"
fi
run_tests() {
  local appearance="$1"
  shift
  # The tests are built once. Running them from their own run file skips opening the project and resolving its packages
  # again, which took nearly two minutes of each pass.
  local from=(-project Agent.xcodeproj -scheme Agent CODE_SIGNING_ALLOWED=NO)
  if [[ "$1" == test-without-building ]]; then
    from=(-xctestrun "$(ls DerivedData/Build/Products/*.xctestrun)")
  fi
  xcodebuild "${from[@]}" \
    -destination "platform=iOS Simulator,id=$simulator" \
    -derivedDataPath DerivedData -resultBundlePath "artifacts/$appearance.xcresult" \
    -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
    "$@"
}
if [[ "$stage" == build || "$stage" == all ]]; then
  # On a standard runner the first boot migrates system apps. Do not compete with the compiler.
  run_tests build build-for-testing
fi
if [[ "$stage" == boot || "$stage" == all ]]; then
  xcrun simctl bootstatus "$simulator" -b
fi
if [[ "$stage" == screens ]]; then
app=DerivedData/Build/Products/Debug-iphonesimulator/Agent.app
xcrun simctl install "$simulator" "$app"
xcrun simctl status_bar "$simulator" override --time 09:41 --batteryState charged --batteryLevel 100
for theme in light dark; do
  xcrun simctl ui "$simulator" appearance "$theme"
  xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture
  sleep 9
  xcrun simctl io "$simulator" screenshot "artifacts/$theme-pair.png"
  xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture --preview-chat
  sleep 7
  xcrun simctl io "$simulator" screenshot "artifacts/$theme-chat.png"
  for view in review chart empty media bg-none bg-two bg-open links; do
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture "--preview-$view"
    sleep 4
    xcrun simctl io "$simulator" screenshot "artifacts/$theme-$view.png"
  done
  for proof in settings colours mascots node switch playing offline attach-menu attachments share projects helpers openui-money openui-steps openui-chart openui-table openui-list openui-pie; do
    args=(--ui-fixture --build5 "--preview-$proof")
    case "$proof" in
      settings|colours|mascots) args+=(--area-settings) ;;
      node) args+=(--area-home) ;;
      offline) args+=(--area-home --offline) ;;
      projects) args+=(--area-project) ;;
      helpers) args+=(--area-helpers) ;;
    esac
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios "${args[@]}"
    sleep 4
    capture="build5-iPhone${PHONE:-15}-$theme-$proof.png"
    xcrun simctl io "$simulator" screenshot "artifacts/$capture"
    test -s "artifacts/$capture"
  done
  for b6 in home chat connections-collapsed connections-expanded vault browser call share-multi; do
    args=(--ui-fixture --build6)
    case "$b6" in
      home) args+=(--preview-home-b6 --area-home) ;;
      chat) args+=(--preview-chat-b6) ;;
      connections-collapsed) args+=(--preview-connections-b6 --area-connections) ;;
      connections-expanded) args+=(--preview-connections-b6 --area-connections --preview-connections-expanded) ;;
      vault) args+=(--preview-vault-b6 --area-vault) ;;
      browser) args+=(--preview-home-b6 --area-home --preview-browser-b6) ;;
      call) args+=(--preview-home-b6 --area-home --preview-call-b6) ;;
      share-multi) args+=(--preview-chat-b6 --preview-share-multi) ;;
    esac
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios "${args[@]}"
    sleep 4
    capture="build6-iPhone${PHONE:-15}-$theme-$b6.png"
    xcrun simctl io "$simulator" screenshot "artifacts/$capture"
    test -s "artifacts/$capture"
  done
  for auth in list empty add scan manual manage settings locked passwords passwords-empty login-sheet login-shown; do
    args=(--ui-fixture --preview-review --area-authenticator)
    case "$auth" in
      list) ;;
      passwords|passwords-empty|login-sheet|login-shown) args+=("--preview-$auth") ;;
      *) args+=("--preview-auth-$auth") ;;
    esac
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios "${args[@]}"
    sleep 4
    capture="build13-iPhone${PHONE:-15}-$theme-authenticator-$auth.png"
    xcrun simctl io "$simulator" screenshot "artifacts/$capture"
    test -s "artifacts/$capture"
  done
  for wake in ring ring-critical explainer; do
    args=(--ui-fixture --preview-review --area-home)
    case "$wake" in
      ring) args+=(--preview-wake-ring) ;;
      ring-critical) args+=(--preview-wake-ring --wake-critical) ;;
      explainer) args+=(--preview-wake-explainer) ;;
    esac
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios "${args[@]}"
    sleep 5
    capture="build15-iPhone${PHONE:-15}-$theme-wake-$wake.png"
    xcrun simctl io "$simulator" screenshot "artifacts/$capture"
    test -s "artifacts/$capture"
  done
  for page in now now2 talk agents today walk; do
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture "--preview-widgets-$page"
    sleep 4
    xcrun simctl io "$simulator" screenshot "artifacts/$theme-widgets-$page.png"
    test -s "artifacts/$theme-widgets-$page.png"
  done
  for area in home chats task connections more approvals helpers project goal memory people devices profiles accounts learned trigger workers wakes live miniapp files recordings settings search profile voice notifications automation models history browser connect vault authenticator; do
    xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture --preview-review "--area-$area"
    sleep 3
    xcrun simctl io "$simulator" screenshot "artifacts/$theme-area-$area.png"
  done
done
fi
for appearance in light dark; do
  if [[ "$stage" == "$appearance" || "$stage" == all ]]; then
    xcrun simctl ui "$simulator" appearance "$appearance"
    result=0
    run_tests "$appearance" test-without-building || result=$?
    xcrun xcresulttool export attachments --path "artifacts/$appearance.xcresult" --output-path "artifacts/$appearance-screenshots"
    if [[ $result != 0 ]]; then exit "$result"; fi
  fi
done
