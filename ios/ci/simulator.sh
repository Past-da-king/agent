#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
mkdir -p artifacts
swift test
xcodegen generate
simulator="$(xcrun simctl list devices available -j | python3 -c '
import json, sys
runtimes = list(json.load(sys.stdin)["devices"].items())
for runtime, devices in reversed(runtimes):
    if not runtime.split(".")[-1].startswith("iOS-"):
        continue
    for name in ("iPhone 16e", "iPhone 17e", "iPhone 16", "iPhone 17", "iPhone 16 Pro"):
        for device in devices:
            if device["name"] == name:
                print(device["udid"])
                sys.exit(0)
sys.exit("No supported iPhone simulator is installed")
')"
xcrun simctl boot "$simulator" || xcrun simctl list devices booted | grep -q "$simulator"
xcrun simctl bootstatus "$simulator" -b
xcrun simctl ui "$simulator" appearance light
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
