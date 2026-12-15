#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
ruby -ryaml -e '
  spec = YAML.load_file("project.yml")
  targets = spec.fetch("targets")
  targets.select! { |name,_| name == "Agent" }
  app = targets.fetch("Agent")
  app.delete("entitlements")
  app.fetch("dependencies").select! { |item| item.key?("package") }
  app.fetch("info").fetch("properties").delete("NSSupportsLiveActivities")
  app.fetch("settings").fetch("base")["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "SIDELOAD"
  spec["schemes"] = { "Agent" => { "build" => { "targets" => { "Agent" => "all" } } } }
  File.write("device.yml",spec.to_yaml)
'
xcodegen generate --spec device.yml
xcodebuild -project Agent.xcodeproj -scheme Agent -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' -derivedDataPath DeviceBuild ARCHS=arm64 \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_ENTITLEMENTS= build
mkdir -p artifacts/Payload
app=artifacts/Payload/Agent.app
ditto DeviceBuild/Build/Products/Release-iphoneos/Agent.app "$app"
test "$(plutil -extract DTPlatformName raw "$app/Info.plist")" = iphoneos
test "$(lipo -archs "$app/Agent")" = arm64
test ! -e "$app/PlugIns"
test ! -e "$app/embedded.mobileprovision"
test ! -e "$app/_CodeSignature"
cd artifacts
zip -qry Agent.ipa Payload
unzip -tq Agent.ipa
shasum -a 256 Agent.ipa | tee Agent.ipa.sha256
