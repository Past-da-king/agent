import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const here = dirname(fileURLToPath(import.meta.url));
const liveCallSwift = readFileSync(join(here, "../App/LiveCall.swift"), "utf8");
const liveProtocolSwift = readFileSync(join(here, "../Sources/AgentProtocol/LiveCallProtocol.swift"), "utf8");

test("LiveCall configures AVAudioSession for earphones and recovers on route/engine config changes", () => {
  assert.match(liveCallSwift, /\.playAndRecord/);
  assert.match(liveCallSwift, /\.allowBluetooth/);
  assert.match(liveCallSwift, /\.allowBluetoothA2DP/);
  assert.match(liveCallSwift, /\.defaultToSpeaker/);
  assert.match(liveCallSwift, /AVAudioSession\.routeChangeNotification/);
  assert.match(liveCallSwift, /AVAudioEngineConfigurationChange/);
  assert.match(liveCallSwift, /installTap\(onBus:\s*0,\s*bufferSize:\s*1600,\s*format:\s*nil\)/);
  assert.match(liveCallSwift, /LiveAudioRoute\.shouldForceSpeaker/);
});

test("LiveCall exposes Connecting, Listening, and speaking status text", () => {
  assert.match(liveProtocolSwift, /return "Connecting"/);
  assert.match(liveProtocolSwift, /return "Listening"/);
  assert.match(liveProtocolSwift, /return "\\\(agentName\) speaking"/);
  assert.match(liveProtocolSwift, /realtimeInputConfig/);
  assert.match(liveProtocolSwift, /audioStreamEnd/);
});

test("MessageContent renders Apple-style monospaced code blocks with Copy buttons", () => {
  const msgSwift = readFileSync(join(here, "../App/MessageContent.swift"), "utf8");
  assert.match(msgSwift, /design:\s*\.monospaced/);
  assert.match(msgSwift, /ScrollView\(\.horizontal/);
  assert.match(msgSwift, /copy-code-block/);
  assert.match(msgSwift, /copy-draft-card/);
});

test("BackgroundRefresh, APNs gate, and zero-lag voice send are wired for Build 10", () => {
  const bgSwift = readFileSync(join(here, "../App/BackgroundRefresh.swift"), "utf8");
  const alertsSwift = readFileSync(join(here, "../App/Alerts.swift"), "utf8");
  const projectYml = readFileSync(join(here, "../project.yml"), "utf8");
  const deviceSh = readFileSync(join(here, "../ci/device.sh"), "utf8");
  assert.match(bgSwift, /BGAppRefreshTask/);
  assert.match(bgSwift, /com\.past9\.agent\.ios\.refresh/);
  assert.match(alertsSwift, /PushCapabilityGate\.isEnabled/);
  assert.match(alertsSwift, /didReceiveRemoteNotification/);
  assert.match(projectYml, /BGTaskSchedulerPermittedIdentifiers/);
  assert.match(projectYml, /AgentAPNsEnabled:\s*true/);
  assert.match(deviceSh, /"UIBackgroundModes"\]\s*=\s*\["audio",\s*"fetch",\s*"location"\]/);
  assert.match(deviceSh, /"AgentAPNsEnabled"\]\s*=\s*false/);
});

test("Voice processing AEC, Dynamic Island LiveCallActivity, and Talk/Ask Hina intents are wired", () => {
  const shortcutsSwift = readFileSync(join(here, "../App/Shortcuts.swift"), "utf8");
  const activitySwift = readFileSync(join(here, "../Shared/Activity.swift"), "utf8");
  const widgetSwift = readFileSync(join(here, "../Widget/AgentWidget.swift"), "utf8");
  assert.match(liveCallSwift, /setVoiceProcessingEnabled\(/);
  assert.match(activitySwift, /struct LiveCallActivity:\s*ActivityAttributes/);
  assert.match(widgetSwift, /struct LiveCallWidget:\s*Widget/);
  assert.match(shortcutsSwift, /struct TalkToHinaIntent:\s*AppIntent/);
  assert.match(shortcutsSwift, /struct AskHinaIntent:\s*AppIntent/);
  assert.match(shortcutsSwift, /"Talk to Hina"/);
  assert.match(shortcutsSwift, /"Ask Hina"/);
});

test("Build 11 wires compact 1:1 PiP chip, Ask Hina overlay drawer, ReplayKit broadcast, and Control Center widgets", () => {
  const pipSwift = readFileSync(join(here, "../App/LivePiP.swift"), "utf8");
  const screenSwift = readFileSync(join(here, "../App/ScreenShare.swift"), "utf8");
  const broadcastSwift = readFileSync(join(here, "../Broadcast/ScreenBroadcastHandler.swift"), "utf8");
  const shortcutsSwift = readFileSync(join(here, "../App/Shortcuts.swift"), "utf8");
  const widgetSwift = readFileSync(join(here, "../Widget/AgentWidget.swift"), "utf8");
  const guideSwift = readFileSync(join(here, "../App/QuickLaunchGuide.swift"), "utf8");
  const projectYml = readFileSync(join(here, "../project.yml"), "utf8");
  const deviceSh = readFileSync(join(here, "../ci/device.sh"), "utf8");

  assert.match(pipSwift, /AVPictureInPictureController/);
  assert.match(pipSwift, /AVSampleBufferDisplayLayer/);
  assert.match(pipSwift, /requiresLinearPlayback = true/);
  assert.match(pipSwift, /canStartPictureInPictureAutomaticallyFromInline/);
  assert.match(shortcutsSwift, /openAppWhenRun:\s*Bool\s*=\s*false/);
  assert.match(shortcutsSwift, /ShowsSnippetView/);
  assert.match(shortcutsSwift, /ProvidesDialog/);
  assert.match(widgetSwift, /ControlWidget/);
  assert.match(widgetSwift, /accessoryCircular/);
  assert.match(broadcastSwift, /RPBroadcastSampleHandler/);
  assert.match(screenSwift, /screen_look/);
  assert.match(guideSwift, /Back Tap/);
  assert.match(projectYml, /com\.past9\.agent\.ios\.broadcast/);
  const versions = [...projectYml.matchAll(/CURRENT_PROJECT_VERSION:\s*"(\d+)"/g)].map(([, version]) => Number(version));
  assert.equal(versions.length, 5);
  assert.ok(versions[0] >= 11);
  assert.ok(versions.every((version) => version === versions[0]));
  assert.match(deviceSh, /check_ext AgentWidget/);
  assert.match(deviceSh, /check_ext AgentBroadcast/);
});
