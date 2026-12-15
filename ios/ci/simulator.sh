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
xcodegen generate
sdk="$(xcrun --sdk iphonesimulator --show-sdk-version)"
echo "Selecting an iPhone for the Xcode iOS $sdk simulator SDK"
simulator="$(xcrun simctl list devices "iOS $sdk" available -j | python3 -c '
import json, sys
devices = [device for runtime, entries in json.load(sys.stdin)["devices"].items()
           if ".iOS-" in runtime for device in entries]
for name in ("iPhone 16e", "iPhone 17e", "iPhone 16", "iPhone 17", "iPhone 16 Pro"):
    for device in devices:
        if device["name"] == name:
            print(device["udid"])
            sys.exit(0)
sys.exit("No supported iPhone simulator is installed for the selected Xcode SDK")
')"
echo "$simulator" > DerivedDataDevice.txt
else
  simulator="$(cat DerivedDataDevice.txt)"
fi
run_tests() {
  local appearance="$1"
  shift
  xcodebuild -project Agent.xcodeproj -scheme Agent \
    -destination "platform=iOS Simulator,id=$simulator" \
    -derivedDataPath DerivedData -resultBundlePath "artifacts/$appearance.xcresult" \
    -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
    CODE_SIGNING_ALLOWED=NO "$@"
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
for theme in light dark; do
  xcrun simctl ui "$simulator" appearance "$theme"
  xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture
  sleep 4
  xcrun simctl io "$simulator" screenshot "artifacts/$theme-pair.png"
  xcrun simctl launch --terminate-running-process "$simulator" com.past9.agent.ios --ui-fixture --preview-chat
  sleep 5
  xcrun simctl io "$simulator" screenshot "artifacts/$theme-chat.png"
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
