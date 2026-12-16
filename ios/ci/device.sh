#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
ruby -ryaml -e '
  spec = YAML.load_file("project.yml")
  targets = spec.fetch("targets")
  targets.select! { |name,_| name == "Agent" || name == "AgentShare" }
  app = targets.fetch("Agent")
  app.delete("entitlements")
  app.fetch("dependencies").select! { |item| item.key?("package") || item["target"] == "AgentShare" }
  props = app.fetch("info").fetch("properties")
  props.delete("NSSupportsLiveActivities")
  props["UIBackgroundModes"] = ["audio", "fetch"]
  props["AgentAPNsEnabled"] = false
  app.fetch("settings").fetch("base")["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "SIDELOAD"
  share = targets.fetch("AgentShare")
  share.delete("entitlements")
  share.fetch("settings").fetch("base")["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "SIDELOAD"
  spec["schemes"] = { "Agent" => { "build" => { "targets" => { "Agent" => "all" } } } }
  File.write("device.yml",spec.to_yaml)
'
node ci/alternate-icons.mjs
xcodegen generate --spec device.yml
xcodebuild -project Agent.xcodeproj -scheme Agent -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' -derivedDataPath DeviceBuild ARCHS=arm64 \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_ENTITLEMENTS= build
mkdir -p artifacts/Payload
app=artifacts/Payload/Agent.app
ditto DeviceBuild/Build/Products/Release-iphoneos/Agent.app "$app"
test "$(plutil -extract DTPlatformName raw "$app/Info.plist")" = iphoneos
expected_build=$(ruby -ryaml -e 'puts YAML.load_file("project.yml").dig("targets","Agent","settings","base","CURRENT_PROJECT_VERSION")')
test -n "$expected_build"
test "$(plutil -extract CFBundleVersion raw "$app/Info.plist")" = "$expected_build"
test "$(plutil -extract CFBundleDisplayName raw "$app/Info.plist")" = Agent
test "$(plutil -extract NSAppTransportSecurity.NSAllowsArbitraryLoads raw "$app/Info.plist")" = true
! plutil -extract NSAppTransportSecurity.NSAllowsLocalNetworking raw "$app/Info.plist" >/dev/null 2>&1
test "$(lipo -archs "$app/Agent")" = arm64
share="$app/PlugIns/AgentShare.appex"
test -d "$share"
test "$(plutil -extract CFBundleVersion raw "$share/Info.plist")" = "$expected_build"
test "$(plutil -extract NSExtension.NSExtensionPointIdentifier raw "$share/Info.plist")" = com.apple.share-services
test "$(lipo -archs "$share/AgentShare")" = arm64
test ! -e "$app/PlugIns/AgentWidget.appex"
test ! -e "$app/embedded.mobileprovision"
test ! -e "$app/_CodeSignature"
test ! -e "$share/embedded.mobileprovision"
test ! -e "$share/_CodeSignature"
cd artifacts
zip -qry Agent.ipa Payload
unzip -tq Agent.ipa
shasum -a 256 Agent.ipa | tee Agent.ipa.sha256
