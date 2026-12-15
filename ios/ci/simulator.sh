#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
mkdir -p artifacts
swift test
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
echo "Booting $simulator"
xcrun simctl boot "$simulator" || xcrun simctl list devices booted | grep -q "$simulator"
# The device can accept theme settings before all system app migrations complete.
for attempt in {1..30}; do
  if xcrun simctl ui "$simulator" appearance light; then
    break
  fi
  if [[ "$attempt" == 30 ]]; then
    echo "The simulator did not accept the appearance setting" >&2
    exit 1
  fi
  sleep 2
done
run_tests() {
  local appearance="$1"
  shift
  xcodebuild -project Agent.xcodeproj -scheme Agent \
    -destination "platform=iOS Simulator,id=$simulator" \
    -derivedDataPath DerivedData -resultBundlePath "artifacts/$appearance.xcresult" \
    -parallel-testing-enabled NO -maximum-concurrent-test-simulator-destinations 1 \
    CODE_SIGNING_ALLOWED=NO "$@"
}
run_tests light test
xcrun simctl ui "$simulator" appearance dark
run_tests dark test-without-building
for appearance in light dark; do
  xcrun xcresulttool export attachments --path "artifacts/$appearance.xcresult" --output-path "artifacts/$appearance-screenshots"
done
