import UniformTypeIdentifiers
import SwiftUI
import AgentProtocol
import QuickLook

enum Area: String, CaseIterable, Identifiable {
    case home = "Home", chats = "Chats", task = "Tasks", connections = "Connections", more = "More"
    case project = "Projects", goal = "Goals", helpers = "Helpers", approvals = "Approvals", recordings = "Recordings", files = "Files", memory = "Memory", people = "People", devices = "Devices", settings = "Settings", profiles = "Profiles", accounts = "Accounts", learned = "Learned apps", trigger = "Routines", workers = "Workers", wakes = "Wake-ups", live = "Live", miniapp = "Mini-apps", vault = "Vault", authenticator = "Authenticator", browser = "Browser", search = "Search", connect = "Add an app", profile = "My profile", voice = "Voice", notifications = "Notifications", automation = "Shortcuts", models = "Models", history = "Chat history"
    var id: String { rawValue }
    var key: String {
        switch self {
        case .people: return "memory"
        case .models, .profile: return "settings"
        default: return String(describing: self)
        }
    }
    var keys: [String] {
        switch self {
        case .home: return ["settings", "task", "helpers", "project"]
        case .chats, .helpers: return ["project", "helpers"]
        case .task: return ["task", "goal"]
        case .connections: return ["profiles", "accounts", "learned", "devices"]
        case .search: return ["task", "project", "memory", "goal", "trigger", "profiles"]
        case .accounts, .profiles: return ["accounts", "profiles"]
        case .goal, .project, .memory, .people, .devices, .learned, .trigger, .miniapp, .profile, .models, .browser: return [key]
        default: return []
        }
    }
    var icon: String {
        switch self {
        case .home: "house"
        case .chats: "bubble.left.and.bubble.right"
        case .task: "checkmark.circle"
        case .connections: "link"
        case .more: "ellipsis.circle"
        case .project: "folder"
        case .goal: "target"
        case .helpers: "person.2"
        case .approvals: "checkmark.shield"
        case .recordings: "waveform"
        case .files: "doc"
        case .memory: "brain"
        case .people: "person.2.crop.square.stack"
        case .devices: "laptopcomputer.and.iphone"
        case .settings: "gearshape"
        case .profiles: "person.2.circle"
        case .accounts: "at"
        case .learned: "graduationcap"
        case .trigger: "repeat"
        case .workers: "gearshape.2"
        case .wakes: "alarm"
        case .live: "phone"
        case .miniapp: "square.grid.2x2"
        case .vault: "key"
        case .authenticator: "lock.shield"
        case .browser: "globe"
        case .search: "magnifyingglass"
        case .connect: "plus.circle"
        case .profile: "person.crop.circle"
        case .voice: "mic"
        case .notifications: "bell"
        case .automation: "command"
        case .models: "cpu"
        case .history: "clock"
        }
    }
}

struct Workspace: View {
    @ObservedObject var model: ChatModel
    let link: Link
    let palette: Palette
    @StateObject private var data = WorkspaceData()
    @State private var tab = Area.home
    @State private var chat = false
    @State private var pairIncoming = false
    @AppStorage("appearance") var appearance = "System"

    private var preview: Area? {
        #if DEBUG
        if model.fixture, let option = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix("--area-") }) {
            return Area.allCases.first { String(describing: $0) == String(option.dropFirst(7)) }
        }
        #endif
        return nil
    }

    private var openStandaloneChat: Bool {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if model.fixture && preview == nil && !args.contains("--workspace") && !args.contains("--preview-home-b6") && !args.contains("--preview-connections-b6") && !args.contains("--preview-vault-b6") {
            return true
        }
        #endif
        return false
    }

    var body: some View {
        Group {
            if openStandaloneChat {
                NavigationStack {
                    ChatView(
                        model: model,
                        link: link,
                        palette: palette,
                        onClose: ProcessInfo.processInfo.arguments.contains("--preview-chat-b6") ? { } : nil
                    )
                    .background(palette.canvas)
                }
            } else {
                TabView(selection: $tab) {
                    ForEach([Area.home, .chats, .task, .connections, .more]) { section in
                        NavigationStack {
                            Hub(area: section == .home ? (preview ?? section) : section, chat: $chat)
                                .navigationDestination(for: Area.self) { target in Hub(area: target, chat: $chat) }
                        }.tabItem { Label(section.rawValue, systemImage: section.icon) }.tag(section)
                    }
                }
                .fullScreenCover(isPresented: $chat) {
                    NavigationStack {
                        ChatView(model: model, link: link, palette: palette, onClose: { chat = false })
                            .background(palette.canvas)
                    }
                }
                .sheet(isPresented: $pairIncoming) {
                    NavigationStack {
                        PairView(model: model, palette: palette, switching: true)
                            .background(palette.canvas)
                            .toolbar { Button("Cancel") { pairIncoming = false } }
                    }
                }
                .onChange(of: model.pendingPairLink) { _, incoming in if incoming != nil { pairIncoming = true } }
                .onChange(of: model.vaultRef) { _, ref in if ref != nil { chat = true } }
                .onChange(of: model.openComposer, initial: true) { _, open in if open { chat = true; model.openComposer = false } }
            }
        }
        .environmentObject(data)
        .onReceive(model.$helperSnapshot) { data.receiveHelpers($0) }
        .preferredColorScheme(appearance == "System" ? nil : (appearance == "Dark" ? .dark : .light))
    }
}

struct Hub: View {
    let area: Area
    @Binding var chat: Bool
    @EnvironmentObject var model: ChatModel
    @EnvironmentObject var data: WorkspaceData
    @EnvironmentObject var call: LiveCall
    @Environment(\.colorScheme) var scheme
    @State var query = ""
    @State var edit: Area?
    @State var pair = false
    @State var newChat = false
    @State var selected: URL?
    @State var importing = false
    @State var showDone = false

    // Collapsible sections on Connections & Profiles (collapsed by default).
    @State private var openProfilesSection = false
    @State private var openAccountsSection = false
    @State private var openToolsSection = false
    @State private var expandedProfiles: Set<String> = []

    @AppStorage("accent", store: Look.store) private var accent = "iris"
    var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    var pending: [ChatRow] { model.rows.filter { $0.isPendingApproval || $0.isPendingQuestion } }
    var active: [Entry] {
        guard model.online || model.fixture else { return [] }
        let source = !model.liveHelpers.isEmpty ? model.liveHelpers.map(Entry.init) : data["helpers"]
        let projects = !model.liveProjects.isEmpty ? model.liveProjects : data["project"].map(\.raw)
        return source.filter { HelperInfo($0.raw, projects: projects).running }
    }
    var activeCount: Int { max(model.runningCount, active.count) }
    var today: [Entry] { data["task"].filter { $0["status"] != "done" && ($0.due.map { Calendar.current.isDateInToday($0) } ?? false) } }

    var body: some View {
        content
            .navigationTitle(area.rawValue)
            .navigationBarTitleDisplayMode(area == .home ? .inline : .automatic)
            .background(palette.canvas)
            .task(id: "\(area.id)-\(model.online)-\(model.revision)") {
                if model.revision > 0 { try? await Task.sleep(for: .milliseconds(300)) }
                await data.load(area.keys, model)
            }
            #if DEBUG
            .onAppear {
                if model.fixture && area == .connections && ProcessInfo.processInfo.arguments.contains("--preview-connections-expanded") {
                    openProfilesSection = true
                    openAccountsSection = true
                    expandedProfiles.insert("guavas")
                }
            }
            #endif
            .sheet(item: $edit) { target in EntryEditor(area: target, entry: nil) }
            .sheet(isPresented: $pair) {
                NavigationStack {
                    PairView(model: model, palette: palette, switching: true)
                        .toolbar { Button("Cancel") { pair = false } }
                }
            }
            .sheet(isPresented: $newChat) {
                NavigationStack {
                    VStack(alignment: .leading, spacing: 18) {
                        Text("Start a new chat?").font(.title2.bold())
                        Text("Your current conversation will be saved to memory.")
                        Button("Start new chat") {
                            Task {
                                do {
                                    _ = try await model.request("memory.newChat", [["chat": "main", "from": "main"]])
                                    await model.resume()
                                    newChat = false; chat = true
                                } catch { newChat = false; data.issue = error.localizedDescription }
                            }
                        }.buttonStyle(FilledButton(palette: palette)).disabled(!model.online || model.busy || model.thinking)
                    }.padding().toolbar { Button("Cancel") { newChat = false } }
                }.presentationDetents([.medium])
            }
            .quickLookPreview($selected)
            .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
                do { model.attach(try result.get()); chat = true } catch { data.issue = error.localizedDescription }
            }
    }

    @ViewBuilder var content: some View {
        switch area {
        case .settings: AgentSettings(model: model)
        case .automation: QuickLaunchGuideView(model: model, screenShare: model.screenShare)
        case .authenticator: AuthenticatorView(model: model)
        case .vault: VaultView(model: model, onAttach: { chat = true })
        case .connect: ConnectApp()
        case .recordings: Recordings(audio: model.library)
        case .history: HistorySearch()
        default:
            if [.search, .task, .memory, .people, .project, .chats, .accounts, .helpers, .files, .profiles, .learned, .miniapp].contains(area) {
                base.searchable(text: $query, prompt: "Search \(area.rawValue.lowercased())")
            } else { base }
        }
    }

    var base: some View {
        List {
            if !model.online && model.connection == .offline {
                Button { Task { await model.resume() } } label: {
                    Label(model.error ?? "Offline · Tap to reconnect", systemImage: "wifi.exclamationmark")
                }
            }
            if let issue = data.issue {
                Button { data.issue = nil } label: { Label(issue, systemImage: "xmark.circle") }.foregroundStyle(palette.danger)
            }
            ForEach(area.keys, id: \.self) { key in
                if let failure = data.failures[key], model.online {
                    Button { Task { await data.fetch(key, model) } } label: {
                        Label("\(key.capitalized) · \(failure) Retry", systemImage: "arrow.clockwise")
                    }
                }
            }
            sections
        }.scrollContentBackground(.hidden).background(palette.canvas)
        .refreshable { await model.resume(); await data.load(area.keys, model) }
        .toolbar {
            if area == .home {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink { Hub(area: .search, chat: $chat) } label: {
                        Label("Search", systemImage: "magnifyingglass")
                    }
                }
                ToolbarItem(placement: .topBarLeading) {
                    Button { pair = true } label: {
                        HStack(spacing: 5) {
                            Circle()
                                .fill(model.online ? Color.green : model.connection == .connecting ? Color.orange : Color.red)
                                .frame(width: 8, height: 8)
                            Text(model.online ? "Ready" : model.connection == .connecting ? "Connecting" : "Offline")
                                .font(.subheadline.weight(.medium))
                                .lineLimit(1)
                        }
                    }
                    .accessibilityLabel(model.nodeStatus)
                    .accessibilityIdentifier("node-status")
                    .disabled(model.busy || model.recording || call.active)
                }
            }
            if [.task, .goal, .project, .memory, .people, .trigger].contains(area) {
                ToolbarItem(placement: .topBarTrailing) { Button("Add", systemImage: "plus") { edit = area } }
            }
        }
    }
}

extension Hub {
    @ViewBuilder var sections: some View {
        switch area {
        case .home: dashboard
        case .more:
            Section("Activity") { links([.approvals, .helpers, .project, .trigger, .workers, .wakes]) }
            Section("Library") { links([.files, .recordings, .memory, .people, .miniapp, .vault, .authenticator]) }
            Section("Assistant") { links([.live, .voice, .devices, .browser, .profile, .settings]) }
        case .connections:
            connectionsView
        case .profiles:
            profilesListView
        case .chats:
            Section {
                Button { chat = true } label: { Label(model.agentName, systemImage: "bubble.left.fill") }
                Button("New chat", systemImage: "square.and.pencil") { newChat = true }
                links([.history, .helpers, .approvals])
            }
            Section("Projects") { entries(.project); Button("New project", systemImage: "plus") { edit = .project } }
        case .task:
            Section { route(.goal); Toggle("Show completed", isOn: $showDone) }
            Section("My tasks") { entries(.task, filtered(.task).filter { $0["owner"] != "agent" }) }
            Section("Agent tasks") { entries(.task, filtered(.task).filter { $0["owner"] == "agent" }) }
        case .helpers:
            if model.online || model.fixture {
                let rawHelpers = !model.liveHelpers.isEmpty ? model.liveHelpers : filtered(.helpers).map(\.raw)
                let rawProjects = !model.liveProjects.isEmpty ? model.liveProjects : data["project"].map(\.raw)
                let filteredRaw = query.isEmpty ? rawHelpers : rawHelpers.filter { matches(Entry(raw: $0).title + " " + Entry(raw: $0).subtitle) }
                let groups = HelperGroup.groups(filteredRaw, projects: rawProjects)
                if groups.isEmpty && (data.pages["helpers"] != nil || !model.liveHelpers.isEmpty) { empty("No helpers", .helpers) }
                ForEach(groups) { group in
                    HelperSection(group: group, chat: $chat, pin: model.link?.fingerprint ?? "")
                }
            }
        case .approvals:
            if pending.isEmpty { empty("All caught up", .approvals) }
            ForEach(pending) { row in RequestCard(model: model, row: row) }
            Section("Decisions") {
                ForEach(model.rows.filter { ($0.kind == "approval" || $0.kind == "question") && !$0.isPendingApproval && !$0.isPendingQuestion }) { row in
                    RequestCard(model: model, row: row)
                }
            }
        case .search:
            route(.history)
            ForEach([Area.task, .project, .memory, .goal, .trigger, .profiles]) { section in
                if !filtered(section).isEmpty { Section(section.rawValue) { entries(section, Array(filtered(section).prefix(10))) } }
            }
        case .files:
            Button("Attach from Files", systemImage: "plus") { importing = true }
            Section("Received") {
                if model.received.isEmpty { empty("No files received", .files) }
                ForEach(model.received.filter { matches($0.lastPathComponent) }, id: \.self) { url in
                    HStack { Button(url.lastPathComponent, systemImage: "doc") { selected = url }; Spacer(); ShareLink(item: url).labelStyle(.iconOnly) }.buttonStyle(.borderless)
                }
            }
        case .live:
            VStack(spacing: 18) {
                Mark(size: 112, busy: call.active)
                Text(model.agentName).font(.largeTitle.bold())
                Text(call.status.isEmpty ? "Speak with your assistant" : call.status).foregroundStyle(.secondary)
                Button(call.active ? "Open live call" : "Start call", systemImage: call.active ? "waveform" : "phone.fill") {
                    Task { await call.begin(model) }
                }.buttonStyle(.borderedProminent).controlSize(.large).buttonBorderShape(.capsule).disabled((!model.online && !model.fixture) || model.recording)
            }.frame(maxWidth: .infinity).padding(.vertical, 40).listRowBackground(Color.clear)
            route(.recordings)
        case .wakes:
            WakeSettingsSection(center: WakeCenter.shared, model: model)
            Section("Upcoming") {
                if model.wakes.isEmpty { empty("No upcoming alarms", .wakes) }
                ForEach(model.wakes) { wake in
                    HStack(alignment: .top, spacing: 12) {
                        Image(systemName: WakeLook.symbol(wake.severity))
                            .font(.body.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 34, height: 34)
                            .background(WakeLook.colour(wake.severity), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .accessibilityLabel(WakeRules.label(wake.severity))
                        VStack(alignment: .leading, spacing: 4) {
                            Text(wake.title).font(.headline)
                            Text(wake.at.formatted(date: .abbreviated, time: .shortened)).font(.subheadline).foregroundStyle(.secondary)
                            if !wake.action.isEmpty { Text(wake.action).font(.subheadline) }
                            if wake.at <= Date() {
                                HStack {
                                    Button("I'm on it") { Task { await model.respond(wake, snooze: false) } }
                                        .buttonStyle(.borderedProminent)
                                    Button("Snooze") { Task { await model.respond(wake, snooze: true) } }
                                        .buttonStyle(.bordered)
                                }
                                .controlSize(.small)
                                .padding(.top, 4)
                            }
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
            route(.notifications)
        case .devices:
            Button("Switch to server", systemImage: "qrcode.viewfinder") { pair = true }.disabled(model.busy || model.recording || call.active)
            entries(.devices)
        case .workers:
            Section("On the connected node") {
                Text("The phone connection supports worker requests through chat. Review the request before sending.")
                draftButton("List workers", "List my background workers, their state and latest errors.")
                draftButton("Recent events", "Show recent worker events and failures.")
            }
        case .automation:
            Text("In Shortcuts, choose Talk to Hina or Ask Hina. Assign either shortcut to your Action button or run it with Siri.")
            SwiftUI.Link("Open Shortcuts", destination: URL(string: "shortcuts://")!)
            route(.trigger)
        case .notifications:
            Button("Allow notifications") { Task { do { try await Alerts.enable(); await model.registerPush() } catch { data.issue = error.localizedDescription } } }
            SwiftUI.Link("iPhone settings", destination: URL(string: UIApplication.openSettingsURLString)!)
            StayConnectedSection()
            route(.wakes)
        case .voice:
            Button("Record voice note", systemImage: "mic") { chat = true; Task { if !model.recording { await model.toggleRecording() } } }
            links([.live, .recordings, .automation])
        case .profile:
            entries(.profile); links([.profiles, .connections, .devices, .settings])
        case .models:
            entries(.models); Text("Your connected node manages model routing, subscriptions and API keys.").font(.footnote)
        case .browser:
            Section("On this iPhone") {
                Button {
                    model.browser.openForUser()
                } label: {
                    Label("Open iPhone browser", systemImage: "safari.fill")
                        .font(.body.weight(.semibold))
                }
                .accessibilityIdentifier("open-iphone-browser")
                Text("Hina can open websites, read pages, click, type, and hand over to you here.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            Section("Node browser profiles") {
                entries(.browser)
                route(.learned)
            }
        default:
            if area == .accounts { route(.connect) }
            entries(area)
        }
    }

    // MARK: - Redesigned Home Dashboard

    var dashboard: some View {
        Group {
            VStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .center, spacing: 14) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(greeting)
                            .font(.title2.bold())
                            .foregroundStyle(palette.ink)
                        Text(homeSubtitle)
                            .font(.subheadline)
                            .foregroundStyle(palette.muted)
                    }
                    Spacer(minLength: 8)
                    NavigationLink { Hub(area: .profile, chat: $chat) } label: {
                        Mark(size: 56, busy: model.thinking)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(model.agentName) profile")
                }

                HStack(spacing: 10) {
                    Button { chat = true } label: {
                        Label("Ask \(model.agentName)", systemImage: "bubble.left.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(FilledButton(palette: palette))
                    .accessibilityIdentifier("home-ask-agent")

                    Button {
                        chat = true
                        Task { if !model.recording { await model.toggleRecording() } }
                    } label: {
                        Image(systemName: "mic.fill")
                            .font(.body.weight(.semibold))
                            .frame(width: 48, height: 48)
                            .foregroundStyle(palette.ink)
                            .background(palette.quiet, in: Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Voice note")

                    Button {
                        Task { await call.begin(model) }
                    } label: {
                        Image(systemName: call.active ? "waveform" : "phone.fill")
                            .font(.body.weight(.semibold))
                            .frame(width: 48, height: 48)
                            .foregroundStyle(call.active ? .white : palette.ink)
                            .background(call.active ? Color.green : palette.quiet, in: Circle())
                    }
                    .buttonStyle(.plain)
                    .disabled((!model.online && !model.fixture) || model.recording)
                    .accessibilityLabel("Call \(model.agentName)")
                }
            }
            .padding(18)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 8, trailing: 16))

            Section {
                NavigationLink { Hub(area: .approvals, chat: $chat) } label: {
                    Label("Approvals", systemImage: Area.approvals.icon)
                }
                .badge(pending.count)
                .accessibilityIdentifier("home-approvals")

                NavigationLink { Hub(area: .helpers, chat: $chat) } label: {
                    Label("Running helpers", systemImage: Area.helpers.icon)
                }
                .badge(activeCount)
                .accessibilityIdentifier("home-helpers")

                ForEach(active.prefix(2)) { item in entryLink(item, .helpers) }
            }

            Section("Today") {
                if today.isEmpty && data.pages["task"] != nil {
                    Text("No tasks due today").foregroundStyle(.secondary)
                }
                ForEach(today.prefix(5)) { item in entryLink(item, .task) }
                Button("Add a task", systemImage: "plus") { edit = .task }
            }

            Section("Quick access") {
                links([.authenticator, .project, .memory, .vault, .browser, .automation, .files, .settings])
            }
        }
    }

    private var homeSubtitle: String {
        if activeCount > 0 {
            return activeCount == 1 ? "1 helper working in the background" : "\(activeCount) helpers working in the background"
        }
        if !pending.isEmpty {
            return pending.count == 1 ? "1 item waiting for your decision" : "\(pending.count) items waiting for your decision"
        }
        return model.online ? "Ready" : "Tap the status above to reconnect"
    }

    // MARK: - Collapsible Connections & Profiles with Brand Icons

    @ViewBuilder private var connectionsView: some View {
        let profiles = data["profiles"]
        let accounts = data["accounts"]

        Section {
            collapsibleHeader(
                title: "Profiles",
                icon: Area.profiles.icon,
                count: profiles.count,
                expanded: $openProfilesSection,
                id: "connections-section-profiles"
            )
            if openProfilesSection {
                if profiles.isEmpty {
                    Text("No profiles yet").foregroundStyle(.secondary)
                }
                ForEach(profiles) { profile in
                    collapsibleProfileRow(profile, allAccounts: accounts)
                }
                route(.profiles)
            }
        }

        Section {
            collapsibleHeader(
                title: "Connected accounts",
                icon: Area.accounts.icon,
                count: accounts.count,
                expanded: $openAccountsSection,
                id: "connections-section-accounts"
            )
            if openAccountsSection {
                route(.connect)
                if accounts.isEmpty {
                    Text("No connected accounts yet").foregroundStyle(.secondary)
                }
                ForEach(accounts) { account in
                    entryLink(account, .accounts)
                }
                route(.accounts)
            }
        }

        Section {
            collapsibleHeader(
                title: "Tools & devices",
                icon: "square.grid.2x2",
                count: 5,
                expanded: $openToolsSection,
                id: "connections-section-tools"
            )
            if openToolsSection {
                links([.learned, .devices, .browser, .miniapp, .vault, .authenticator])
            }
        }
    }

    @ViewBuilder private var profilesListView: some View {
        let profiles = filtered(.profiles)
        let accounts = data["accounts"]
        if profiles.isEmpty && data.pages["profiles"] != nil {
            Text(query.isEmpty ? "No profiles yet" : "No matches").foregroundStyle(.secondary)
        }
        ForEach(profiles) { profile in
            Section {
                collapsibleProfileRow(profile, allAccounts: accounts)
            }
        }
    }

    private func collapsibleHeader(title: String, icon: String, count: Int, expanded: Binding<Bool>, id: String) -> some View {
        Button {
            withAnimation(.snappy(duration: 0.22)) { expanded.wrappedValue.toggle() }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: icon)
                    .foregroundStyle(palette.accent)
                    .frame(width: 24)
                Text(title).font(.headline).foregroundStyle(palette.ink)
                Spacer()
                Text("\(count)")
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundStyle(palette.muted)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(palette.quiet, in: Capsule())
                Image(systemName: expanded.wrappedValue ? "chevron.up" : "chevron.down")
                    .font(.caption.bold())
                    .foregroundStyle(palette.muted)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
        .accessibilityValue(expanded.wrappedValue ? "Expanded" : "Collapsed")
    }

    @ViewBuilder
    private func collapsibleProfileRow(_ profile: Entry, allAccounts: [Entry]) -> some View {
        let ids = (profile.raw["accounts"] as? [Fields] ?? []).compactMap { $0["id"] as? String }
        let linked = allAccounts.filter {
            ids.contains($0.id) || $0["profile"] == profile.id || $0["profileId"] == profile.id
        }
        let isOpen = expandedProfiles.contains(profile.id)

        Button {
            withAnimation(.snappy(duration: 0.2)) {
                if isOpen { expandedProfiles.remove(profile.id) }
                else { expandedProfiles.insert(profile.id) }
            }
        } label: {
            HStack(spacing: 12) {
                Text(String(profile.title.prefix(1)).uppercased())
                    .font(.subheadline.bold())
                    .foregroundStyle(profile.tint)
                    .frame(width: 34, height: 34)
                    .background(profile.tint.opacity(0.14), in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(profile.title).font(.body.weight(.medium)).foregroundStyle(palette.ink)
                    Text("\(max(linked.count, ids.count)) accounts")
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                }
                Spacer()
                Image(systemName: isOpen ? "chevron.up" : "chevron.down")
                    .font(.caption.bold())
                    .foregroundStyle(palette.muted)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("profile-toggle-" + profile.id)

        if isOpen {
            if linked.isEmpty {
                Text("No connected accounts in this profile")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .padding(.leading, 12)
            } else {
                ForEach(linked) { account in
                    entryLink(account, .accounts).padding(.leading, 12)
                }
            }
            NavigationLink { EntryDetail(area: .profiles, item: profile, chat: $chat) } label: {
                Label("Manage \(profile.title)", systemImage: "slider.horizontal.3")
                    .font(.subheadline)
            }
            .padding(.leading, 12)
        }
    }

    var greeting: String {
        let hour = model.fixture ? 9 : Calendar.current.component(.hour, from: Date())
        let prefix = hour < 12 ? "Good morning" : hour < 18 ? "Good afternoon" : "Good evening"
        return data.user.isEmpty ? prefix : "\(prefix), \(data.user.split(separator: " ").first.map(String.init) ?? data.user)"
    }

    func matches(_ text: String) -> Bool { query.isEmpty || text.localizedCaseInsensitiveContains(query) }

    func filtered(_ target: Area) -> [Entry] {
        data[target.key].filter { item in
            if target == .people && item["kind"] != "person" { return false }
            if target == .task && !showDone && area != .search && item["status"] == "done" { return false }
            let owner = (item.raw["owner"] as? Fields)?["name"] as? String ?? ""
            return matches([item.title, item.subtitle, item["body"], owner].joined(separator: " "))
        }
    }

    func draftButton(_ title: String, _ text: String) -> some View {
        Button(title) { model.draft += (model.draft.isEmpty ? "" : "\n") + text; chat = true }
    }

    func links(_ areas: [Area]) -> some View { ForEach(areas) { target in route(target) } }

    func route(_ target: Area) -> some View {
        NavigationLink { Hub(area: target, chat: $chat) } label: {
            Label(target.rawValue, systemImage: target.icon)
        }
    }

    func empty(_ title: String, _ target: Area) -> some View {
        ContentUnavailableView(title, systemImage: target.icon).listRowBackground(Color.clear)
    }

    @ViewBuilder func entries(_ target: Area, _ items: [Entry]? = nil) -> some View {
        let values = items ?? filtered(target)
        if values.isEmpty && data.pages[target.key] != nil && data.failures[target.key] == nil {
            Text(query.isEmpty ? "No \(target.rawValue.lowercased()) yet" : "No matches").foregroundStyle(.secondary)
        }
        ForEach(values) { item in entryLink(item, target) }
    }

    func entryLink(_ item: Entry, _ target: Area) -> some View {
        NavigationLink { EntryDetail(area: target, item: item, chat: $chat) } label: {
            HStack(spacing: 14) {
                if target == .project {
                    ProjectTile(project: item.raw)
                } else if target == .helpers, let owner = item.raw["owner"] as? Fields, owner["kind"] as? String == "project" {
                    ProjectTile(project: owner)
                } else if target == .accounts {
                    BrandIcon(
                        appName: item["appName"].isEmpty ? item.title : item["appName"],
                        slug: item["slug"].isEmpty ? item["app"] : item["slug"],
                        logoURL: data.logoURL(for: item),
                        size: 36
                    )
                } else if target == .profiles {
                    Text(String(item.title.prefix(1))).font(.headline).foregroundStyle(item.tint).frame(width: 38, height: 38).background(item.tint.opacity(0.14), in: Circle())
                } else {
                    Image(systemName: item["status"] == "done" ? "checkmark.circle.fill" : target.icon).foregroundStyle(palette.accent).frame(width: 24)
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(item.title).font(.body.weight(.medium))
                    if !item.subtitle.isEmpty { Text(item.subtitle).lineLimit(2).font(.subheadline).foregroundStyle(.secondary) }
                    if let due = item.due { Text(due.formatted(date: .abbreviated, time: .omitted)).font(.caption).foregroundStyle(.secondary) }
                }.padding(.vertical, 4)
            }
        }
    }
}
