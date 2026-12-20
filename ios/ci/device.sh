#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
ruby -ryaml -e '
  spec = YAML.load_file("project.yml")
  targets = spec.fetch("targets")
  keep = %w[Agent AgentShare AgentWidget AgentBroadcast AgentNotify]
  targets.select! { |name,_| keep.include?(name) }
  app = targets.fetch("Agent")
  app.delete("entitlements")
  app.fetch("dependencies").select! { |item| item.key?("package") || keep.include?(item["target"]) }
  props = app.fetch("info").fetch("properties")
  # NSSupportsLiveActivities stays: AlarmKit wake-ups show their Live Activity.
  props["UIBackgroundModes"] = ["audio", "fetch", "location"]
  props["AgentAPNsEnabled"] = false
  app.fetch("settings").fetch("base")["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "SIDELOAD"
  %w[AgentShare AgentWidget AgentBroadcast AgentNotify].each do |ext_name|
    ext = targets.fetch(ext_name)
    ext.delete("entitlements")
    ext.fetch("settings").fetch("base")["SWIFT_ACTIVE_COMPILATION_CONDITIONS"] = "SIDELOAD"
  end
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
test ! -e "$app/embedded.mobileprovision"
test ! -e "$app/_CodeSignature"

check_ext() {
  local name="$1"
  local point="$2"
  local ext="$app/PlugIns/${name}.appex"
  test -d "$ext"
  test "$(plutil -extract CFBundleVersion raw "$ext/Info.plist")" = "$expected_build"
  test "$(plutil -extract NSExtension.NSExtensionPointIdentifier raw "$ext/Info.plist")" = "$point"
  test "$(lipo -archs "$ext/$name")" = arm64
  test ! -e "$ext/embedded.mobileprovision"
  test ! -e "$ext/_CodeSignature"
}

check_ext AgentShare com.apple.share-services
check_ext AgentWidget com.apple.widgetkit-extension
check_ext AgentBroadcast com.apple.broadcast-services-upload
check_ext AgentNotify com.apple.usernotifications.service

cd artifacts
zip -qry Agent.ipa Payload
unzip -tq Agent.ipa
shasum -a 256 Agent.ipa | tee Agent.ipa.sha256
