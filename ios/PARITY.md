# Agent for iPhone • Android parity

## Gap list, chat rendering (20 Dec 2026, build 19 work)

Ayanda: "tap to reveal" is the Vault chip; the iPhone chat drew none of Android's special rows.

| Android chat draws | iPhone |
| --- | --- |
| Vault chip for [vault:REF] / {{vault:REF}} (tap, biometric, reveal, copy, auto-hide) | **Built in 19**: chip, Face ID, 30 s reveal, Copy (local only, 60 s). Locked items: Secure Enclave key, enrolment and one-use signing built (needs the screen and brain roles: pair again) |
| Activity steps folded to one line, tap for every step | **Built in 19** |
| Report card (long answers kept out of the chat) with reader | **Built in 19** |
| Call log row (duration, last line, tap for words) | **Built in 19** |
| Notice line (centred, red on error) | **Built in 19** |
| Helper tap in the running tray opens live detail (steps, result, Stop) | **Built in 19** |
| OpenUI: Card, CardHeader, ListBlock, Steps, EntityList, Table, charts, Callout, Tag, Buttons, FollowUp, Product, Image, Video, agent-media:// | Already on iOS |
| Approval and question cards, code blocks with Copy, media cards, voice notes, tappable links | Already on iOS |
| Helper rows inside the chat, helper steps inside their card | **Built in round 2**: helper row (tile, status, live step), tap opens the live sheet; shown only while working or until the agent replies |
| Card rows (kind card), mention cards (Sent to project), connect-an-app card | **Built in round 2**: card row opens a slide-up sheet; Sent-to pill and project answer card open the project chat in a sheet, with Reply; connect-an-app card (CONNECT| questions) with Connect and Decline. Needs the node to emit these rows: iOS has no local card store |
| Swipe to reply | **Built in round 2** (right swipe on user and agent rows; quotes into the composer) |
| Double message on send | **Fixed in round 2**: bubble leaves the thread the same frame its echo lands; every row list is deduped by id, send id and repeated agent reply (ThreadDedupe) |
| Voice transcription error posted as his message | **Fixed in round 2**: error text never shows as his words; the note stays with Couldn't transcribe, tap to retry (node retry, then on-device). Node-side Groq then Gemini Hydrogen fallback still has to be done in the node |
| Send to another chat (his message, word for word with its files, by his tap only) | **Built 31 Dec**: long press for the list or the last chat used, one-tap chip under his newest answered message (Settings turns it off or picks the chat), quiet line under the original. The send is the ordinary `chat.sendOnce`; the line is kept on this phone only |
| Swipe right to reply, long-press action sheet | Open (long-press menu with Copy, Reply, Share exists) |
| Vault chips inside headings, tables, code blocks and Live captions | **Built in round 2** (code blocks and Live captions new; headings and tables already went through the chip line) |
| Running server helpers in the strip when the phone is connected to the PC | **Built in round 2**: a short second connection to impetix every 12 s merges its helpers and projects; Stop goes to the right node |
| Live call agent activity feed and tap-an-agent sheet | **Built in round 2** (agent chips and feed under the status line, tap for the live sheet) |
| phone_files, phone_file_get, photos_recent, transfer_serve, phone_logs | **Built in round 2**, limited to what iOS allows: the app's own folders, recent photos after a one-time permission, an in-app log. Other apps' files are impossible |


Android source 8a5de85. Each entry maps a source surface to its iPhone destination. Checked entries cover the named interaction only. Open entries include partial equivalents, node-only features and device checks.

## Build 18 parity audit (19 Dec 2026)

Android source: main plus feat/live-location (f77e82a), fix/android-background-location (cb61513), feat/holiday-polish-132.

| Feature / device tool | iPhone status |
| --- | --- |
| Chat, helpers, projects, approvals, tasks, memory, routines, people | On iOS |
| Authenticator Codes and Passwords | On iOS (builds 12 to 16) |
| Wake-ups | On iOS (AlarmKit alarms, build 15) |
| Voice notes, Live voice call, floating chip | On iOS |
| Files, receive_file, share extension, transfers in | On iOS |
| Browser tools (browser_*) | On iOS |
| Screen sharing to the agent (screen_look) | On iOS (ReplayKit broadcast, read only) |
| Phone control (tap, type, swipe, open app) | On iOS via iCTRL runner (build 17), needs Mac or StikDebug once |
| phone_location with fresh background fix, speed, bearing | **Built in 18** (CoreLocation, Always asked once) |
| location_live_start / location_live_stop, device.location_live events | **Built in 18** (same payload as Android; blue indicator, Live Activity, Shortcuts) |
| nav_status walking directions for this phone | Works through the live stream (node side) |
| notify_user | **Built in 18** (local notification) |
| Shortcuts: share live location, stop, ask, talk, codes | **Built in 18** for location, others earlier |
| phone_files, phone_file_get, photos_recent, transfer_serve | Buildable, not yet (iOS sandbox: app Files and Photos only) |
| phone_logs | Buildable, not yet |
| vault_confirm / vault_enrol (fingerprint on the phone) | Buildable (Face ID), not yet |
| WhatsApp bridge (notification previews to the server) | Impossible: iOS apps cannot read other apps' notifications. Closest: the share sheet (forward a chat or media to Agent) |
| notifications_read, notification_act, notifications_wait_code | Impossible (no notification listener). Closest: Authenticator codes and the Messages one-time-code autofill |
| Background (hidden) screen, screen_* on other apps | Impossible (no virtual display, no accessibility service). Closest: iCTRL phone control on the front screen |
| android_intent, android_apps, macrodroid_run | Impossible. Closest: Shortcuts and App Intents |
| play_media, media_control for other apps | Impossible. Closest: Shortcuts media actions |
| Default assistant, wake word | Impossible to replace Siri. Closest: Action button, Back Tap, Shortcuts, Ask Hina overlay |
| place_whatsapp_call, call voice bridge | Impossible (no call audio routing for third parties) |

## Reading the checklist

A check means a native equivalent is implemented for that control. It does not certify every action on a physical phone. Simulator examples use sample data. Blank boxes identify remaining work, a different platform capability or a component without a separate phone control.

The five tabs are Home, Chats, Tasks, Connections and More. Home includes search, current work, the approval inbox, tasks due today and voice entry. More groups activity, files and assistant settings.

## Platform differences

- iPhone uses Siri Shortcuts and the Action button. Android wake-word services, hidden displays, operating-system notification readers and accessibility control are unavailable here.
- The connected node owns AI provider credentials and model choices. It exposes account and profile lookups and app sign-in. Editing account permissions, creating profiles and managing workers need additional node methods.
- Mini-apps show a catalogue with a request to the connected assistant. Running an embedded mini-app with a native tool bridge is still open.
- Files and recordings are local to the iPhone. The sideloaded build has no app group, push entitlement, widget or share extension.
- The Vault uses biometric access to insert references. A physical phone must authorise it. Live calls require a configured voice provider.

## Navigation
- [x] home → Home
- [ ] profile → Settings / Profile
- [ ] notifications → Settings / Notifications
- [x] recordings?box={box} → More / Recordings
- [x] chat → Chats / Main
- [x] pchat/{chat}?name={name} → Chats / Project
- [ ] report?path={path} → Chats / Cards
- [x] tasks → Tasks
- [x] people → More / People
- [x] person/{id} → People / Details
- [x] memory → More / Memory
- [x] page/{id} → Memory / Page
- [x] routines → More / Routines
- [x] connections → Connections
- [ ] settings → Settings
- [x] linked → Connections / Devices
- [ ] key → Node / API credentials
- [ ] sub → Node / Subscription
- [x] call → Live call
- [x] style → Settings / Appearance
- [ ] miniapps → More / Apps
- [ ] miniapp/{id} → Apps / Details
- [ ] browser → Safari and node browser

## Settings rows
- [ ] Settings.kt 126 • not set → Settings or paired node
- [ ] Settings.kt 127 • agentNameLabel → Settings or paired node
- [ ] Settings.kt 128 • pin home → Settings or paired node
- [x] Settings.kt 129 • style → Settings or paired node
- [ ] Settings.kt 130 • language → Settings or paired node
- [ ] Settings.kt 135 • api key → Settings or paired node
- [ ] Settings.kt 137 • subscription → Settings or paired node
- [ ] Settings.kt 141 • provider → Settings or paired node
- [ ] Settings.kt 142 • model → Settings or paired node
- [ ] Settings.kt 143 • helpers → Settings or paired node
- [ ] Settings.kt 144 • change key → Settings or paired node
- [ ] Settings.kt 156 • runtime → Settings or paired node
- [ ] Settings.kt 157 • model → Settings or paired node
- [ ] Settings.kt 158 • helpers → Settings or paired node
- [ ] Settings.kt 159 • delete runtime → Settings or paired node
- [x] Settings.kt 163 • voice → Settings or paired node
- [ ] Settings.kt 171 • default assistant → Settings or paired node
- [ ] Settings.kt 174 • watch pair title → Settings or paired node
- [ ] Settings.kt 182 • reminders on time → Settings or paired node
- [ ] Settings.kt 185 • handoffs → Settings or paired node
- [x] Settings.kt 188 • wakeups → Settings or paired node
- [ ] Settings.kt 192 • wake word → Settings or paired node
- [ ] Settings.kt 194 • battery → Settings or paired node
- [ ] Settings.kt 198 • automation title → Settings or paired node
- [ ] Settings.kt 204 • macro title → Settings or paired node
- [ ] Settings.kt 209 • media apps → Settings or paired node
- [ ] Settings.kt 217 • bg screen → Settings or paired node
- [ ] Settings.kt 222 • bg screen runs → Settings or paired node
- [ ] Settings.kt 228 • browser sites → Settings or paired node
- [x] Settings.kt 232 • linked → Settings or paired node
- [ ] Settings.kt 238 • show background → Settings or paired node
- [x] Settings.kt 246 • recordings → Settings or paired node
- [ ] Settings.kt 247 • clear chat → Settings or paired node
- [ ] Settings.kt 248 • reset → Settings or paired node
- [ ] Settings.kt 333 • machines address → Settings or paired node
- [ ] Settings.kt 334 • access → Settings or paired node

## Screens, sheets and component index
Includes nested components and inline modal call sites by source line.

### MainActivity.kt → Home
- [x] Root → Home
- [ ] SubSetupFlow → Home
- [ ] Onboarding → Home
Inline presentations • 233 NewProjectSheet, 552 ConfirmSheet, 779 ChoiceSheet, 1009 AddToProfileSheet, 1013 CardSheet, 1026 HelperRosterSheet, 1030 ModelPickerSheet

### assist/AssistActivity.kt → Shortcuts and node automation
- [ ] Sheet → Shortcuts and node automation
- [ ] NotSetUp → Shortcuts and node automation
Inline presentations • 138 Sheet, 396 OverlayPermissionSheet

### assist/AssistContextUi.kt → Shortcuts and node automation
- [ ] ContextStrip → Shortcuts and node automation
- [ ] AskChoiceSheet → Shortcuts and node automation
Inline presentations • 90 ChoiceSheet

### assist/AssistSheet.kt → Shortcuts and node automation
- [ ] caption → Shortcuts and node automation
- [ ] AssistSheetBody → Shortcuts and node automation
- [ ] Heard → Shortcuts and node automation
- [ ] TypeBox → Shortcuts and node automation
- [ ] ListeningBars → Shortcuts and node automation
- [ ] ApprovalInSheet → Shortcuts and node automation
Inline presentations • 176 ApprovalInSheet, 222 AskChoiceSheet, 297 ApprovalSheet

### assist/LiveBubble.kt → System or shared UI
Inline presentations • 106 LiveFeedSheet

### assist/LiveBubbleUi.kt → More / Voice
- [ ] rememberAnimate → More / Voice
- [ ] LiveFace → More / Voice
- [ ] LiveBubbleContent → More / Voice
- [ ] LiveDismissTarget → More / Voice
- [ ] OverlayPermissionSheet → More / Voice
Inline presentations • 154 AppSheet

### assist/LiveFeedSheet.kt → More / Voice
- [ ] LiveFeedSheet → More / Voice
- [ ] FeedLine → More / Voice

### assist/LiveSheet.kt → More / Voice
- [ ] caption → More / Voice
- [ ] LiveSheetBody → More / Voice
- [ ] SeeBar → More / Voice
- [ ] YouSaid → More / Voice
- [ ] LiveBadge → More / Voice
Inline presentations • 141 ApprovalInSheet, 225 AskChoiceSheet

### camera/Camera.kt → Share / Files
- [ ] CameraCard → Share / Files
- [ ] Calm → Share / Files
- [ ] Live → Share / Files
- [ ] Shutter → Share / Files
- [ ] CircleTool → Share / Files
- [ ] MenuRow → Share / Files
- [ ] Review → Share / Files

### handoff/HandoffSheet.kt → Shortcuts and node automation
- [ ] HandoffSheet → Shortcuts and node automation
Inline presentations • 59 AgentSheet

### miniapps/MiniAppScreens.kt → More / Apps
- [ ] AppTile → More / Apps
- [ ] PinnedAppsRow → More / Apps
- [ ] MiniAppCard → More / Apps
- [x] MiniAppsScreen → More / Apps
- [ ] MiniAppFrame → More / Apps

### remote/LinkUi.kt → Connections / Devices
- [x] LinkScreen → Connections / Devices
- [x] QrScanner → Connections / Devices
- [x] RemoteTroubleBar → Connections / Devices
- [x] LinkedDevicesScreen → Connections / Devices
Inline presentations • 403 ConfirmSheet

### remote/LiveCardsUi.kt → Chats
- [ ] rememberAgentsFold → Chats
- [ ] AgentsPill → Chats
- [ ] LiveCardList → Chats
- [ ] LiveSwipeCard → Chats
Inline presentations • 121 Sheet, 212 HelperSheet

### remote/OutboxUi.kt → Chats
- [ ] OutboxMark → Chats

### remote/RunningListUi.kt → Chats
- [ ] rememberRunningFold → Chats
- [ ] Follow → Chats
- [ ] RunningHeader → Chats
- [ ] GroupHead → Chats
- [ ] UnderRow → Chats
- [ ] RunningBlock → Chats
- [ ] card → Chats
- [x] HomeRunning → Chats
Inline presentations • 280 HelperSheet

### share/ShareActivity.kt → Share / Files
- [ ] Sheet → Share / Files
- [ ] Sent → Share / Files
- [ ] Preview → Share / Files
- [ ] LinkCard → Share / Files
- [ ] ImageRow → Share / Files
- [x] VideoCard → Share / Files
- [ ] AudioCard → Share / Files
- [ ] rememberInfinitePhase → Share / Files
- [ ] FileCard → Share / Files
Inline presentations • 115 Sheet

### ui/Adaptive.kt → Home
- [ ] windowWidthDp → Home
- [ ] widthClass → Home
- [ ] sidePad → Home

### ui/AppUi.kt → Home
- [ ] AppDrawer → Home
- [ ] Item → Home
Inline presentations • 26 ModalDrawerSheet

### ui/CardViews.kt → Chats / Cards
- [ ] IconTile → Chats / Cards
- [ ] CardTiles → Chats / Cards
- [ ] CardTile → Chats / Cards
- [ ] CardChatRow → Chats / Cards
- [ ] CardSheet → Chats / Cards
Inline presentations • 179 AgentSheet

### ui/ChatMedia.kt → Chats / Cards
- [x] MediaChatRow → Chats / Cards
- [ ] MediaPlaceholder → Chats / Cards
- [ ] MediaLine → Chats / Cards
- [ ] Caption → Chats / Cards
- [x] PictureCard → Chats / Cards
- [x] VideoCard → Chats / Cards
- [ ] VideoStage → Chats / Cards
- [x] SoundCard → Chats / Cards

### ui/Components.kt → Native controls
- [x] AgentAvatar → Native controls
- [x] SectionHeader → Native controls
- [ ] AppCard → Native controls
- [ ] MorphIconButton → Native controls
- [ ] SubScreen → Native controls
- [x] EmptyState → Native controls
- [ ] StatusPill → Native controls
- [ ] relativeTimeL → Native controls

### ui/ComposerPhotos.kt → Chats
- [ ] ComposerPhotos → Chats

### ui/DictationStatus.kt → Chats
- [ ] DictationStatus → Chats

### ui/Helpers.kt → Chats
- [ ] spanLabelL → Chats
- [ ] lookOf → Chats
- [ ] HelperOrb → Chats
- [ ] ProjectTile → Chats
- [ ] ProjectIconTile → Chats
- [ ] HelperCard → Chats
- [ ] HelperSheet → Chats
- [ ] Section → Chats
- [ ] StepRow → Chats
- [ ] ProfileTag → Chats
Inline presentations • 293 AgentSheet

### ui/Images.kt → Chats / Cards
- [ ] ImageStrip → Chats / Cards
- [x] ChatImageView → Chats / Cards
- [x] FullImage → Chats / Cards
Inline presentations • 85 Dialog

### ui/Markdown.kt → Chats / Cards
- [x] Markdown → Chats / Cards
- [x] MarkdownBody → Chats / Cards
- [ ] InlineText → Chats / Cards
- [ ] BulletRow → Chats / Cards
- [ ] QuoteBlock → Chats / Cards
- [ ] CodeBlock → Chats / Cards
- [ ] Prose → Chats / Cards
- [ ] TableView → Chats / Cards

### ui/MediaViewer.kt → Chats / Cards
- [ ] MediaViewerHost → Chats / Cards

### ui/MessageActions.kt → Chats
- [ ] ReplyBar → Chats
- [ ] SwipeToReply → Chats
- [ ] MessageActionSheet → Chats
- [ ] SelectionBox → Chats
- [ ] SelectionBar → Chats
- [ ] rememberExactCopy → Chats
- [ ] ResetCopied → Chats
- [ ] ChatCopyButton → Chats
Inline presentations • 204 AgentSheet

### ui/NewBelow.kt → Chats
- [ ] NewBelowPill → Chats

### ui/NewProjectSheet.kt → Chats
- [ ] rememberProjectsApi → Chats
- [x] NewProjectSheet → Chats
- [ ] FormLabel → Chats
Inline presentations • 51 NewProjectSheet, 62 AgentSheet, 81 AppSheet

### ui/ProjectSwitcher.kt → Chats
- [ ] ProjectSwitcherSheet → Chats
- [ ] SwitcherRow → Chats
- [ ] ProjectSwitcher → Chats
- [ ] SwitcherTitle → Chats
Inline presentations • 69 AgentSheet, 147 ProjectSwitcherSheet

### ui/Secrets.kt → More / Vault
- [ ] Verbatim → More / Vault

### ui/Sheets.kt → Native controls
- [ ] AppSheet → Native controls
- [ ] SheetHandle → Native controls
- [x] AgentSheet → Native controls
- [ ] SheetHead → Native controls
- [ ] ChoiceSheet → Native controls
- [ ] ChoiceRow → Native controls
- [ ] ConfirmSheet → Native controls
- [ ] AppTextField → Native controls
- [ ] AppNoticeHost → Native controls
- [ ] SheetField → Native controls
- [ ] ChoiceChips → Native controls
- [ ] ChoiceCard → Native controls
Inline presentations • 50 AgentSheet, 91 ModalBottomSheet, 127 AgentSheet, 169 AgentSheet

### ui/VaultChip.kt → More / Vault
- [ ] AgentText → More / Vault
- [ ] VaultLine → More / Vault
- [ ] VaultContent → More / Vault
- [x] VaultChip → More / Vault
- [x] VaultSheet → More / Vault
Inline presentations • 94 VaultSheet, 128 AgentSheet

### ui/VoiceRecordBar.kt → Chats
- [x] VoiceRecordBar → Chats

### ui/openui/AskCard.kt → Approvals
- [x] AskCard → Approvals

### ui/openui/OpenUiView.kt → Chats / Cards
- [x] OpenUiBlock → Chats / Cards
- [ ] Comp → Chats / Cards
- [ ] CardComp → Chats / Cards
- [x] CardHeaderComp → Chats / Cards
- [ ] IconChip → Chats / Cards
- [ ] CalloutComp → Chats / Cards
- [ ] goodColor → Chats / Cards
- [ ] signTint → Chats / Cards
- [ ] EntityRows → Chats / Cards
- [ ] FactTiles → Chats / Cards
- [ ] FactList → Chats / Cards
- [ ] starGold → Chats / Cards
- [ ] Stars → Chats / Cards
- [x] ProductComp → Chats / Cards
- [ ] ButtonsComp → Chats / Cards
- [ ] ActionButton → Chats / Cards
- [x] Picture → Chats / Cards
- [ ] runner → Chats / Cards
- [ ] StackComp → Chats / Cards
- [ ] ListRow → Chats / Cards
- [ ] TagChip → Chats / Cards
- [x] TableComp → Chats / Cards
- [ ] palette → Chats / Cards
- [ ] Legend → Chats / Cards
- [x] Chart → Chats / Cards
- [ ] Pie → Chats / Cards
- [ ] Sources → Chats / Cards

### ui/screens/AnsweredForYou.kt → Approvals
- [ ] AnsweredForYou → Approvals
Inline presentations • 60 AgentSheet

### ui/screens/ApprovalCard.kt → Approvals
- [x] ApprovalCard → Approvals
- [x] ApprovalSheet → Approvals
- [ ] decidedLabel → Approvals
- [ ] shown → Approvals
- [ ] Fact → Approvals
- [x] ApprovalBody → Approvals
- [ ] RequestContext → Approvals
Inline presentations • 147 ApprovalSheet, 159 ApprovalSheet, 173 AgentSheet

### ui/screens/AssistantSheet.kt → Shortcuts and node automation
- [ ] AssistantSheet → Shortcuts and node automation
- [ ] Step → Shortcuts and node automation
- [ ] SwitchRow → Shortcuts and node automation
- [ ] LiveTurnTaking → Shortcuts and node automation
Inline presentations • 49 AppSheet

### ui/screens/Browser.kt → Safari and node browser
- [ ] BrowserScreen → Safari and node browser
Inline presentations • 88 AppSheet

### ui/screens/BrowserSheet.kt → Safari and node browser
- [ ] BrowserSheet → Safari and node browser
- [ ] TestCallingCard → Safari and node browser
Inline presentations • 61 AgentSheet

### ui/screens/Chat.kt → Chats
- [x] ChatScreen → Chats
- [x] ThreadItem → Chats
- [ ] BackgroundRun → Chats
- [ ] BackgroundLine → Chats
- [ ] NewMarker → Chats
- [x] ChatTopBar → Chats
- [x] Welcome → Chats
- [x] VoiceBubble → Chats
- [x] UserBubble → Chats
- [x] VoiceMessageBubble → Chats
- [ ] AgentSenderCard → Chats
- [ ] TakeMarkRow → Chats
- [ ] TakeMarkLine → Chats
- [x] AgentMessage → Chats
- [ ] ReplyQuote → Chats
- [ ] ReportCard → Chats
- [ ] CallRow → Chats
- [ ] StepsRow → Chats
- [ ] ImageActivity → Chats
- [ ] HelperRow → Chats
- [x] QuestionCard → Chats
- [ ] WhyLine → Chats
- [ ] StatusChip → Chats
- [ ] ConnectCard → Chats
- [ ] readableFields → Chats
- [ ] FileCard → Chats
- [ ] HoldToApprove → Chats
- [ ] Notice → Chats
- [ ] MentionSent → Chats
- [ ] MentionReplyCard → Chats
- [ ] MentionChip → Chats
- [ ] MentionList → Chats
- [ ] WorkingRow → Chats
- [x] MessageComposer → Chats
Inline presentations • 438 MessageActionSheet, 1171 HelperSheet, 1546 ChoiceSheet

### ui/screens/Connections.kt → Connections
- [x] ConnectionsScreen → Connections
- [ ] PhoneLine → Connections
- [ ] Initial → Connections
- [ ] AppLogo → Connections
- [ ] InitialBox → Connections
- [x] ConnectedLine → Connections
- [x] ToolkitLine → Connections
- [ ] AppsSummary → Connections
- [ ] LearnedLine → Connections
- [x] LearnedSheet → Connections
- [x] LearnedTile → Connections
- [ ] MiniAppsLine → Connections
- [x] LinkedMachines → Connections
Inline presentations • 141 ProfileSheet, 142 ProfileSheet, 144 AccountSheet, 151 LearnedSheet, 152 MachinesSheet, 153 MachineSheet, 426 AppSheet

### ui/screens/HelperRoster.kt → Settings
- [ ] HelperRosterSheet → Settings
- [ ] KeptRow → Settings
- [ ] RosterRow → Settings
Inline presentations • 98 AgentSheet

### ui/screens/Home.kt → Home
- [ ] nowLine → Home
- [x] HomeScreen → Home
- [x] greeting → Home
- [ ] NeedsYouCard → Home
- [x] TodoLine → Home
- [ ] GoalChipCard → Home
- [ ] comingUp → Home
- [ ] ComingLine → Home
- [ ] HomeBar → Home
Inline presentations • 330 NeedSheet

### ui/screens/HomeNeeds.kt → Home
- [ ] NeedSwipe → Home
- [ ] GoneNeedCard → Home
- [ ] BlockedNeedCard → Home
- [ ] NothingNeedsYou → Home
- [ ] NeedSheet → Home
- [ ] localChoice → Home
Inline presentations • 260 ChoiceSheet

### ui/screens/LiveCallParts.kt → More / Voice
- [ ] HandoffEntry → More / Voice

### ui/screens/Machines.kt → Connections / Devices
- [ ] MachinesLine → Connections / Devices
- [ ] MachinesSheet → Connections / Devices
- [ ] Hint → Connections / Devices
- [ ] MachineTile → Connections / Devices
- [ ] MachineSheet → Connections / Devices
- [ ] PublicKeyCard → Connections / Devices
- [ ] ResultCard → Connections / Devices
Inline presentations • 88 AppSheet, 192 AppSheet, 259 ConfirmSheet

### ui/screens/MacroSheet.kt → Shortcuts and node automation
- [ ] MacroSheet → Shortcuts and node automation
Inline presentations • 63 AgentSheet

### ui/screens/MediaAppsSheet.kt → Shortcuts and node automation
- [ ] MediaAppsSheet → Shortcuts and node automation
Inline presentations • 81 AgentSheet

### ui/screens/Memory.kt → More / Memory
- [ ] kindLabel → More / Memory
- [x] MemoryScreen → More / Memory
- [ ] TransferSection → More / Memory
- [ ] TransferBusy → More / Memory
- [ ] TransferCard → More / Memory
- [x] PageRow → More / Memory
- [x] WikiPageScreen → More / Memory
- [x] PageEditor → More / Memory
- [ ] MemoryTwoPane → More / Memory
Inline presentations • 272 AppSheet

### ui/screens/ModelPicker.kt → Settings
- [ ] ModelPickerSheet → Settings
Inline presentations • 31 AgentSheet

### ui/screens/ModelRoutingSheet.kt → Settings
- [ ] routeName → Settings
- [ ] ModelRoutingSheet → Settings
Inline presentations • 68 AgentSheet

### ui/screens/NoteWaveform.kt → More / Recordings
- [ ] NoteWaveform → More / Recordings
- [x] VoiceNoteControls → More / Recordings

### ui/screens/Notifications.kt → Settings / Notifications
- [ ] NotificationsScreen → Settings / Notifications

### ui/screens/Onboarding.kt → Settings
- [ ] OnboardingScreen → Settings
- [ ] StepPage → Settings
- [ ] BigButton → Settings
- [ ] Floater → Settings
- [ ] Hello → Settings
- [ ] BigField → Settings
- [ ] NameStep → Settings
- [ ] StyleStep → Settings
- [ ] StylePicker → Settings
- [ ] PowerStep → Settings
- [ ] KeyStep → Settings
- [ ] NumberedLine → Settings
- [ ] SubStep → Settings
- [ ] AppsStep → Settings
- [ ] ComposioKeyForm → Settings
- [ ] ReadyStep → Settings
Inline presentations • 540 ModelPickerSheet

### ui/screens/PayPalConnect.kt → Connections
- [ ] PayPalLine → Connections
- [ ] PayPalKeyForm → Connections

### ui/screens/People.kt → More / People
- [x] PeopleScreen → More / People
- [x] PersonLine → More / People
- [x] AddPersonSheet → More / People
Inline presentations • 82 AddPersonSheet, 116 AppSheet

### ui/screens/Person.kt → More / People
- [x] PersonScreen → More / People
- [ ] SectionRow → More / People
- [ ] LogButton → More / People
- [ ] DateLine → More / People
- [ ] GiftLine → More / People
- [ ] LogLine → More / People
- [ ] LogSheet → More / People
- [ ] AddDateSheet → More / People
- [ ] AddGiftSheet → More / People
Inline presentations • 119 LogSheet, 120 AddDateSheet, 121 AddGiftSheet, 122 ConfirmSheet, 197 AppSheet, 219 AppSheet, 252 AppSheet

### ui/screens/Profile.kt → Home
- [ ] ProfileScreen → Home
- [ ] Stat → Home
- [ ] GoalDetail → Home
- [ ] StepLine → Home
Inline presentations • 77 HelperSheet

### ui/screens/ProfileProjects.kt → Chats
- [ ] rememberProfileProjects → Chats
- [x] ProjectsSection → Chats
- [ ] NewChatChoice → Chats
Inline presentations • 75 NewProjectSheet, 145 ChoiceSheet

### ui/screens/Profiles.kt → Connections
- [x] ProfilesSection → Connections
- [x] ProfileLine → Connections
- [ ] profileTones → Connections
- [x] ProfileBadge → Connections
- [ ] ColorSwatches → Connections
- [ ] LogoStack → Connections
- [ ] ProfileSheet → Connections
- [ ] RuleRow → Connections
- [ ] ProfileChips → Connections
- [x] AccountSheet → Connections
- [ ] AccountHeader → Connections
- [ ] AddToProfileSheet → Connections
- [ ] ProfileTags → Connections
Inline presentations • 170 AppSheet, 271 AppSheet, 306 AppSheet

### ui/screens/ProjectChat.kt → Chats
- [x] ProjectChatScreen → Chats
- [ ] RowPictures → Chats
- [ ] ProjectRowView → Chats
Inline presentations • 201 ConfirmSheet

### ui/screens/Recordings.kt → More / Recordings
- [ ] stateLine → More / Recordings
- [x] RecordingsScreen → More / Recordings
- [x] RecordingRow → More / Recordings
- [ ] RecordingSheet → More / Recordings
Inline presentations • 113 RecordingSheet, 144 AgentSheet

### ui/screens/Reliability.kt → Settings
- [ ] ReliabilitySheet → Settings
- [ ] Row → Settings
Inline presentations • 47 AppSheet

### ui/screens/Report.kt → Chats / Cards
- [ ] ReportScreen → Chats / Cards

### ui/screens/Routines.kt → More / Routines
- [ ] whenLabel → More / Routines
- [ ] inLabel → More / Routines
- [x] RoutinesScreen → More / Routines
- [ ] clockLabel → More / Routines
- [ ] NextUp → More / Routines
- [x] RoutineRow → More / Routines
- [x] RoutineEditor → More / Routines
Inline presentations • 187 AppSheet

### ui/screens/ScreenLearnedUi.kt → Shortcuts and node automation
- [ ] learnedToolLine → Shortcuts and node automation
- [ ] ScreenLearnedDetails → Shortcuts and node automation
- [ ] LearnedToolSheet → Shortcuts and node automation
Inline presentations • 65 AppSheet, 69 LearnedToolSheet, 79 AppSheet

### ui/screens/ScreenRunsSheets.kt → Shortcuts and node automation
- [ ] ScreenRunsSheet → Shortcuts and node automation
- [ ] ScreenRunPlayerSheet → Shortcuts and node automation
- [ ] ScreenBlockedSheet → Shortcuts and node automation
- [ ] ScreenSaveSkillSheet → Shortcuts and node automation
- [ ] ScreenTypeSheet → Shortcuts and node automation
- [ ] RunsHost → Shortcuts and node automation
- [ ] BlockedHost → Shortcuts and node automation
- [ ] SaveSkillHost → Shortcuts and node automation
Inline presentations • 56 AgentSheet, 132 AgentSheet, 166 AppSheet, 205 AppSheet, 240 AppSheet, 269 ScreenRunPlayerSheet, 275 ChoiceSheet, 283 ScreenRunsSheet, 297 ChoiceSheet, 300 ScreenBlockedSheet, 315 ScreenSaveSkillSheet

### ui/screens/ScreenSheets.kt → Shortcuts and node automation
- [ ] ScreenPeekSheet → Shortcuts and node automation
- [ ] StepRow → Shortcuts and node automation
- [ ] SwitchRow → Shortcuts and node automation
- [ ] ScreenSetupSheet → Shortcuts and node automation
- [ ] ScreenSheetsHost → Shortcuts and node automation
- [ ] PeekHost → Shortcuts and node automation
- [ ] SetupHost → Shortcuts and node automation
- [ ] ScreenWatchFull → Shortcuts and node automation
- [ ] WatchHost → Shortcuts and node automation
Inline presentations • 75 AgentSheet, 205 AgentSheet, 311 ScreenTypeSheet, 339 ScreenPeekSheet, 370 ScreenSetupSheet

### ui/screens/Settings.kt → Settings
- [ ] SettingsScreen → Settings
- [ ] Line → Settings
- [ ] helpersLine → Settings
- [ ] AutomationSheet → Settings
Inline presentations • 119 VoiceSheet, 172 AssistantSheet, 175 WatchPairSheet, 255 ChoiceSheet, 260 ChoiceSheet, 267 AppSheet, 271 AutomationSheet, 280 MacroSheet, 281 MediaAppsSheet, 282 BrowserSheet, 283 ModelRoutingSheet, 284 ConfirmSheet, 327 AgentSheet

### ui/screens/SubSetup.kt → Settings
- [ ] SubSetupScreen → Settings

### ui/screens/Tasks.kt → Tasks
- [x] TasksScreen → Tasks
- [ ] GoalCard → Tasks
- [x] TaskLine → Tasks
- [x] TaskSheet → Tasks
- [x] AddTaskSheet → Tasks
Inline presentations • 95 TaskSheet, 96 AddTaskSheet, 147 AppSheet, 181 AppSheet

### ui/screens/Voice.kt → More / Voice
- [ ] VoiceSheet → More / Voice
- [ ] routeLabel → More / Voice
- [x] CallScreen → More / Voice
- [ ] CallStatus → More / Voice
- [x] CallControl → More / Voice
- [ ] CallCaptions → More / Voice
- [ ] CallApprovalCard → More / Voice
- [ ] CallLogRow → More / Voice
Inline presentations • 52 AgentSheet

### ui/screens/WakeWordSheet.kt → Shortcuts and node automation
- [ ] WakeWordSheet → Shortcuts and node automation
- [ ] WakeWordSheetContent → Shortcuts and node automation
- [ ] SwitchRow → Shortcuts and node automation
- [ ] FixRow → Shortcuts and node automation
Inline presentations • 194 AppSheet

### ui/screens/WakeupsSheet.kt → Settings / Notifications
- [x] WakeupsSheet → Settings / Notifications
- [ ] CheckRow → Settings / Notifications
Inline presentations • 38 AppSheet

### ui/screens/WatchPair.kt → Shortcuts and node automation
- [ ] WatchPairSheet → Shortcuts and node automation
- [ ] WatchPairSheetView → Shortcuts and node automation
- [ ] ScanWindow → Shortcuts and node automation
- [ ] ScanBrackets → Shortcuts and node automation
- [ ] PairCodeField → Shortcuts and node automation
Inline presentations • 176 AppSheet

### ui/theme/Theme.kt → Settings
- [x] AppTheme → Settings

### vaultgate/VaultGateActivity.kt → More / Vault
- [ ] Sheet → More / Vault
- [ ] Line → More / Vault
Inline presentations • 66 Sheet, 149 AppSheet

## Additional destinations
- [ ] Workers → More / Workers
- [x] Search → Home / Search
- [x] Files → More / Files
- [x] Goals → Tasks / Goals
- [x] Helpers → More / Helpers

## Locked Vault items on iPhone (build 19)

Same protocol as Android: `vault_enrol` (Secure Enclave P-256 key, Face ID, six digit code to compare on the computer) and `vault_confirm` (one-use challenge, signed after Face ID) are advertised tools; the Vault chip signs a locked item's challenge itself. The session needs the screen and brain roles, so pairing now asks for screen, hands and brain. An iPhone paired before build 19 must pair again.
