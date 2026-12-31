import AgentProtocol
import SwiftUI
import VisionKit
import UniformTypeIdentifiers

@main
struct AgentApp: App {
    @UIApplicationDelegateAdaptor(Alerts.self) var alerts
    @Environment(\.scenePhase) var phase
    @StateObject private var model = ChatModel()
    @StateObject private var call = LiveCall()

    @State private var showAuthenticator = false
    @State private var placeName = ""
    @AppStorage("appearance") private var appearance = "System"

    var body: some Scene {
        WindowGroup {
            RootView(model: model).environmentObject(model).environmentObject(call)
                .overlay { WidgetGalleryOverlay() }
                .task {
                    await model.start()
                    openAuthenticatorShortcut()
                    openWidgetShortcut()
                    if UserDefaults.standard.bool(forKey: "shortcutStartCall") {
                        UserDefaults.standard.removeObject(forKey: "shortcutStartCall")
                        await call.begin(model)
                    } else if UserDefaults.standard.bool(forKey: "shortcutOpenCompose") {
                        UserDefaults.standard.removeObject(forKey: "shortcutOpenCompose")
                        model.openComposer = true
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("showAuthenticatorIntent"))) { _ in
                    openAuthenticatorShortcut()
                }
                .sheet(isPresented: $showAuthenticator) {
                    NavigationStack {
                        AuthenticatorView(model: model)
                            .toolbar {
                                ToolbarItem(placement: .topBarLeading) {
                                    Button("Done") { showAuthenticator = false }
                                }
                            }
                    }
                    // A sheet from the shortcut sits outside the Workspace, so it takes the app's appearance here too:
                    // without it the bar kept the system style and drew dark controls on a dark screen.
                    .preferredColorScheme(appearance == "System" ? nil : (appearance == "Dark" ? .dark : .light))
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("composeIntent"))) { _ in
                    UserDefaults.standard.removeObject(forKey: "shortcutOpenCompose")
                    model.consumeDraft()
                    model.openComposer = true
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("startLiveCallIntent"))) { _ in
                    UserDefaults.standard.removeObject(forKey: "shortcutStartCall")
                    if call.active {
                        call.presented = true
                    } else {
                        Task { await call.begin(model) }
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("openAgentURL"))) { _ in openWidgetShortcut() }
                .alert("Save this place", isPresented: $model.placePrompt) {
                    TextField("Name, like Home", text: $placeName)
                    Button("Save") {
                        let name = placeName
                        placeName = ""
                        Task { _ = await HomeWriter.shared.saveHere(named: name.isEmpty ? "Home" : name) }
                    }
                    Button("Cancel", role: .cancel) { placeName = "" }
                } message: {
                    Text("The Walk home widget will walk you back here. Agent uses where you are right now.")
                }
                #if !SIDELOAD
                .task(id: model.thinking) { await WorkingActivity.update(model.thinking) }
                .task { await WorkingActivity.endStale() }
                #endif
                .onChange(of: phase) { _, value in
                    if value == .background {
                        model.enteredBackground()
                    } else if value == .active {
                        model.consumeDraft()
                        model.consumeShared()
                        Task { await model.resume(forceCatchUp: true) }
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("openUpdate"))) { _ in
                    Task { await model.resume(forceCatchUp: true) }
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("archiveError"))) { _ in model.error = "Unable to keep call audio. Check free space." }
                .onReceive(NotificationCenter.default.publisher(for: .init("pushReady"))) { _ in Task { await model.registerPush() } }
                .onReceive(NotificationCenter.default.publisher(for: .init("pushError"))) { model.error = $0.object as? String }
        }
    }
    /// A Control Center button (Last photo, Walk home) opened the app with somewhere to go.
    private func openWidgetShortcut() {
        guard let text = UserDefaults.standard.string(forKey: "shortcutOpenURL"), let url = URL(string: text) else { return }
        UserDefaults.standard.removeObject(forKey: "shortcutOpenURL")
        model.handleIncomingURL(url)
    }

    private func openAuthenticatorShortcut() {
        guard UserDefaults.standard.bool(forKey: "shortcutShowAuthenticator") else { return }
        UserDefaults.standard.removeObject(forKey: "shortcutShowAuthenticator")
        showAuthenticator = true
    }

}

struct Palette {
    let dark: Bool
    var colors = Look.accent
    var canvas: Color { color(0xFAF8F4, 0x131218) }
    var surface: Color { color(0xFEFDFB, 0x1F1E25) }
    var quiet: Color { color(0xF5F3EE, 0x1A1920) }
    var ink: Color { color(0x1B1A1F, 0xE9E7EE) }
    var muted: Color { color(0x4A4852, 0xBDBAC8) }
    var accent: Color { colors.color(dark) }
    var onAccent: Color { colors.color(dark, 1) }
    var accentSurface: Color { colors.color(dark, 2) }
    var line: Color { color(0xCAC6D2, 0x47454F) }
    var colorForReview: Color { color(0x8A5100, 0xFFB86B) }
    var danger: Color { color(0xB3261E, 0xF2B8B5) }

    private func color(_ light: Int, _ dark: Int) -> Color {
        let value = self.dark ? dark : light
        return Color(red: Double(value >> 16) / 255, green: Double((value >> 8) & 255) / 255,
                     blue: Double(value & 255) / 255)
    }
}

struct FilledButton: ButtonStyle {
    let palette: Palette
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .frame(minHeight: 48)
            .frame(maxWidth: .infinity)
            .foregroundStyle(palette.onAccent)
            .background(palette.accent, in: Capsule())
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

struct RootView: View {
    @ObservedObject var model: ChatModel
    @ObservedObject private var browser: AgentBrowser
    @EnvironmentObject private var call: LiveCall
    @ObservedObject private var wakes = WakeCenter.shared
    @ObservedObject private var gate = VaultGate.shared
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }

    init(model: ChatModel) {
        self.model = model
        self._browser = ObservedObject(wrappedValue: model.browser)
    }

    var body: some View {
        ZStack {
            AgentBrowserHost(browser: browser)
                .frame(width: 1, height: 1)
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            LivePiPHostView(controller: call.pip)
                .frame(width: 44, height: 44)
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            Group {
                if let link = model.link {
                    Workspace(model: model, link: link, palette: palette).id(link.fingerprint + link.address.absoluteString)
                } else {
                    PairView(model: model, palette: palette)
                }
            }
        }
        .background(palette.canvas.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .accentColor(palette.accent)
        .tint(palette.accent)
        .onOpenURL { model.handleIncomingURL($0) }
        .sheet(isPresented: $browser.presented, onDismiss: { browser.closeSheet() }) {
            AgentBrowserSheet(browser: browser, palette: palette)
        }
        .fullScreenCover(isPresented: $call.presented) {
            LiveCallSheet(call: call, model: model, palette: palette)
        }
        .fullScreenCover(isPresented: Binding(get: { (model.link != nil || model.fixture) && !wakes.ringing.isEmpty }, set: { _ in })) {
            WakeRingScreen(center: wakes)
        }
        .sheet(item: $gate.pending, onDismiss: { gate.dismissed() }) { item in
            VaultGateSheet(item: item, palette: palette)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $wakes.explainer) {
            WakeExplainerSheet(center: wakes, palette: palette)
        }
        .onAppear { wakes.model = model }
        #if DEBUG
        .task {
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-call-b6") {
                try? await Task.sleep(for: .milliseconds(300))
                await call.begin(model)
            }
        }
        #endif
    }
}

struct PairView: View {
    @ObservedObject var model: ChatModel
    let palette: Palette
    var switching = false
    @Environment(\.dismiss) private var dismiss
    @State private var link = ProcessInfo.processInfo.environment["FIXTURE_LINK"] ?? ""
    @State private var host = ""
    @State private var code = ""
    @State private var useCode = false
    @State private var checking = false
    @State private var scanning = false
    @State private var verification: Verification?

    private struct Verification: Identifiable {
        let id = UUID()
        let offer: PairOffer
        let pin: String
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                introduction
                VStack(spacing: 14) {
                    if DataScannerViewController.isSupported || ProcessInfo.processInfo.arguments.contains("--ui-fixture") {
                        Button("Scan pairing code", systemImage: "qrcode.viewfinder") { scanning = true }
                            .buttonStyle(FilledButton(palette: palette)).disabled(model.busy || checking)
                    }
                    Picker("Connection method", selection: $useCode) {
                        Text("Pairing link").tag(false)
                        Text("Short code").tag(true)
                    }.pickerStyle(.segmented).padding(.top, 6)
                    if useCode {
                        field("Node address", prompt: "node.example.net:7787", value: $host, id: "pair-address")
                            .keyboardType(.URL)
                        field("Pairing code", prompt: "ABCD-EFGH", value: $code, id: "pair-code")
                            .textInputAutocapitalization(.characters)
                    } else {
                        HStack(alignment: .bottom) {
                            field("Pairing link", prompt: "agent://pair…", value: $link, id: "pair-link")
                                .keyboardType(.URL)
                            PasteButton(payloadType: String.self) { values in
                                link = values.first ?? ""
                                model.error = nil
                            }.labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 52)
                        }
                    }
                    if let status = model.pairingStatus { Text(status).font(.footnote).foregroundStyle(palette.muted) }
                    if let error = model.error { Text(error).font(.footnote).foregroundStyle(palette.danger) }
                    Button {
                        Task { await submit() }
                    } label: {
                        if checking || model.busy { ProgressView().tint(palette.onAccent) }
                        else { Text("Link device") }
                    }
                    .buttonStyle(FilledButton(palette: palette))
                    .disabled(checking || model.busy || (useCode ? host.isEmpty || code.isEmpty : link.isEmpty))
                    .opacity((useCode ? host.isEmpty || code.isEmpty : link.isEmpty) ? 0.55 : 1)
                    answerOrder
                    Label("Pairing links your server and paired computers automatically.", systemImage: "server.rack")
                        .foregroundStyle(.secondary).font(.footnote)
                }
            }
            .frame(maxWidth: 490)
            .padding(.horizontal, 24)
            .padding(.vertical, switching ? 12 : 40)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .onAppear {
            if let incoming = model.pendingPairLink {
                useCode = false
                link = incoming
                model.pendingPairLink = nil
            } else if host.isEmpty && !model.fixture {
                host = ServerHint.address
            }
        }
        .onChange(of: model.pendingPairLink) { _, incoming in
            guard let incoming else { return }
            useCode = false
            link = incoming
            model.pendingPairLink = nil
        }
        .onChange(of: model.link?.fingerprint) { _, _ in if switching { dismiss() } }
        .sheet(isPresented: $scanning) {
            NavigationStack {
                PairScanner(found: { result in
                    useCode = false
                    link = result
                    scanning = false
                    Task { await submit() }
                }, failure: { message in
                    model.error = message
                    scanning = false
                })
                .navigationTitle("Scan pairing code")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Cancel") { scanning = false } }
            }
        }
        .sheet(item: $verification) { verification in
            VStack(alignment: .leading, spacing: 16) {
                Text("Verify the node").font(.title2.bold())
                Text("Compare this fingerprint with the one shown on the node before linking.")
                Text(ServerHint.display(verification.pin)).font(.title3.monospaced().bold()).textSelection(.enabled)
                Text(verification.pin).font(.footnote.monospaced()).textSelection(.enabled)
                Button("Fingerprint matches") {
                    self.verification = nil
                    Task { await model.pair(verification.offer, checkedFingerprint: verification.pin) }
                }
                .buttonStyle(FilledButton(palette: palette))
                Button("Cancel") { self.verification = nil }.frame(minHeight: 44)
            }
            .padding(24)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .presentationBackground(palette.canvas)
        }
    }

    @ViewBuilder private var introduction: some View {
        if switching {
            VStack(alignment: .leading, spacing: 12) {
                Text("Switch to server").font(.title.bold())
                Text("Link an always-on server to try it first. Your computer stays available as a fallback.")
                    .foregroundStyle(palette.muted)
                if model.link?.name == "DESKTOP-MSHPVRG" || model.link?.displayName == "impetix" || model.fixture {
                    Button {
                        useCode = true
                        host = ServerHint.address
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("impetix", systemImage: "server.rack").font(.headline)
                            Text(ServerHint.address)
                            Text(ServerHint.words).font(.footnote.monospaced())
                        }.frame(maxWidth: .infinity, alignment: .leading).padding()
                            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
                    }.buttonStyle(.plain).accessibilityHint("Fill the server address")
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                Welcome(title: "Meet Agent", subtitle: "Link the impetix server or a paired computer. Open Devices and choose Add a device.")
                if !model.fixture {
                    Button {
                        useCode = true
                        host = ServerHint.address
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("impetix server (default)", systemImage: "server.rack").font(.headline)
                            Text(ServerHint.address)
                            Text(ServerHint.words).font(.footnote.monospaced())
                        }.frame(maxWidth: .infinity, alignment: .leading).padding()
                            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
                    }.buttonStyle(.plain).accessibilityHint("Fill the server address")
                }
            }
        }
    }

    @ViewBuilder private var answerOrder: some View {
        if switching && !model.answerOrder.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Text("Answer order").font(.headline)
                Text("Tap a paired node to try it first.").font(.footnote).foregroundStyle(palette.muted)
                ForEach(Array(model.answerOrder.enumerated()), id: \.element.fingerprint) { index, saved in
                    Button {
                        Task {
                            do { try await model.prefer(saved); dismiss() }
                            catch { model.error = error.localizedDescription }
                        }
                    } label: {
                        HStack {
                            Text("\(index + 1).  " + saved.displayName)
                            Spacer()
                            if saved.fingerprint == model.link?.fingerprint {
                                Text(model.connection.rawValue).foregroundStyle(palette.muted)
                            }
                        }.frame(minHeight: 44)
                    }.disabled(model.busy || model.recording)
                }
            }
        }
    }

    private func field(_ label: String, prompt: String, value: Binding<String>, id: String) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(label).font(.subheadline.weight(.semibold)).accessibilityHidden(true)
            TextField(label, text: value, prompt: Text(prompt).foregroundStyle(palette.muted))
                .accessibilityIdentifier(id)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(14).frame(minHeight: 52)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(palette.line).allowsHitTesting(false) }
        }
    }

    private func submit() async {
        model.error = nil
        checking = true
        defer { checking = false }
        do {
            if useCode {
                let offer = try PairOffer(address: host, code: code)
                let address = offer.addresses[0]
                if let known = model.answerOrder.first(where: { $0.matchesAddress(address) }),
                   !known.fingerprint.isEmpty,
                   ServerHint.matches(address, pin: known.fingerprint) {
                    await model.pair(offer, checkedFingerprint: known.fingerprint)
                    return
                }
                model.pairingStatus = "Checking " + address.absoluteString + "…"
                defer { model.pairingStatus = nil }
                let pin: String
                do { pin = try await NodeClient.inspect(address) }
                catch {
                    let ns = error as NSError
                    let failure = RouteFailure(
                        index: 0,
                        address: address,
                        message: ns.localizedDescription,
                        code: ns.code,
                        isTimeout: ns.domain == NSURLErrorDomain && ns.code == NSURLErrorTimedOut
                    )
                    throw WireError.rejected(RouteFailure.summary([failure]))
                }
                guard ServerHint.matches(address, pin: pin) else {
                    throw WireError.rejected("The fingerprint does not match impetix. Check the address and server certificate.")
                }
                verification = Verification(offer: offer, pin: pin)
            } else {
                await model.pair(try PairOffer(link: link), checkedFingerprint: nil)
            }
        } catch { model.error = error.localizedDescription }
    }
}

struct ChatView: View {
    @ObservedObject var model: ChatModel
    let link: Link
    let palette: Palette
    var onClose: (() -> Void)? = nil
    @EnvironmentObject var call: LiveCall
    @EnvironmentObject var data: WorkspaceData
    @State private var showLibrary = false
    @State private var showHelpers = false
    @State private var switching = false
    @State private var importing = false
    @State private var writing = false
    @State private var sending: SendSource?
    @AppStorage("showTimes") private var showTimes = true
    @AppStorage("feedback") private var feedback = true
    @Environment(\.accessibilityReduceMotion) private var quiet

    private var useCleanHeader: Bool {
        onClose != nil || ProcessInfo.processInfo.arguments.contains("--build6")
    }

    var body: some View {
        VStack(spacing: 0) {
            if model.connection == .offline && !model.fixture {
                Button {
                    Task { await model.connect() }
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "wifi.exclamationmark")
                        Text("Offline · Tap to reconnect")
                        Spacer()
                        Image(systemName: "arrow.clockwise")
                    }
                    .font(.caption.weight(.medium))
                    .foregroundStyle(palette.muted)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(palette.surface)
                }
                .buttonStyle(.plain)
            }
            if model.rows.isEmpty && model.visibleOutbox.isEmpty && !model.thinking {
                ScrollView {
                    VStack(spacing: 12) {
                        Welcome(title: model.agentName, subtitle: model.online ? "What would you like to do?" : "Reconnect to continue the conversation.")
                        if model.online {
                            ForEach(["Plan my day", "Catch me up", "Help me write"], id: \.self) { prompt in
                                Button { model.draft = prompt; writing = true } label: {
                                    HStack { Text(prompt); Spacer(); Image(systemName: "arrow.up.left") }
                                        .padding(.horizontal, 20).frame(minHeight: 50)
                                        .background(palette.surface, in: Capsule())
                                }
                            }.padding(.horizontal, 32)
                        }
                    }.padding(.top, 14)
                }
            } else {
                ScrollViewReader { reader in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 16) {
                            let chipRow = SendToChat.chipRow(model.rows, working: model.thinking)
                            ForEach(model.threadRows) { row in
                                turn(row, newest: row.id == chipRow)
                                    .opacity(row.isFoldedBackground ? 0.72 : 1)
                                    .transition(.opacity.combined(with: .offset(y: quiet ? 0 : 7)))
                            }
                            ForEach(model.visibleOutbox) { item in
                                OutgoingBubbleView(
                                    item: item,
                                    palette: palette,
                                    onRetry: { model.retryOutgoing(item.id) },
                                    onDelete: { model.dismissOutgoing(item.id) },
                                    model: model,
                                    onSendTo: { sending = $0 }
                                )
                                .transition(.opacity.combined(with: .offset(y: quiet ? 0 : 7)))
                            }
                            if model.thinking {
                                if let step = model.liveStep {
                                    ActivityFold(rows: [step], palette: palette)
                                }
                                HStack(spacing: 8) {
                                    Mark(size: 28, busy: true)
                                    Text(model.agentName + " is working").foregroundStyle(palette.muted)
                                }
                                .font(.footnote)
                            }
                            Color.clear.frame(height: 1).id("end").accessibilityHidden(true)
                        }
                        .frame(maxWidth: 640)
                        .padding(18)
                        .frame(maxWidth: .infinity)
                    }
                    .animation(quiet ? nil : .easeOut(duration: 0.2), value: model.rows.last?.id)
                    .scrollDismissesKeyboard(.interactively)
                    .defaultScrollAnchor(.bottom)
                    .onChange(of: model.rows.last?.id) { _, _ in reader.scrollTo("end", anchor: .bottom) }
                    .onChange(of: model.rows.last?.text) { _, _ in reader.scrollTo("end", anchor: .bottom) }
                    .onChange(of: model.visibleOutbox.count) { _, _ in reader.scrollTo("end", anchor: .bottom) }
                }
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                RunningTray(model: model, data: data, palette: palette)
                composer
            }
            .background(palette.canvas)
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                if let onClose {
                    Button {
                        onClose()
                    } label: {
                        Label("Back", systemImage: "chevron.backward")
                    }
                    .disabled(model.recording)
                    .accessibilityLabel("Back to Home")
                } else {
                    Button("Library", systemImage: "square.grid.2x2") { showLibrary = true }
                        .disabled(model.recording || call.active)
                }
            }
            ToolbarItem(placement: .principal) {
                if useCleanHeader {
                    Button {
                        showHelpers = true
                    } label: {
                        cleanHeader
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("chat-header-badge")
                    .accessibilityLabel("\(model.agentName), \(model.runningCount) helpers running")
                } else {
                    Button { model.error = nil; switching = true } label: { legacyHeader }.buttonStyle(.plain)
                        .accessibilityIdentifier("switch-node")
                        .accessibilityHint("Connect to a different server")
                        .disabled(model.busy || model.recording || call.active)
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                if call.active {
                    Button {
                        call.presented = true
                    } label: {
                        Label("Live", systemImage: "waveform")
                            .font(.caption.bold())
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .foregroundStyle(.white)
                            .background(.green, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Return to live call")
                } else {
                    Button("Call", systemImage: "phone.fill") { Task { await call.begin(model) } }
                        .disabled(!model.online || model.recording)
                        .opacity(model.online && !model.recording ? 1 : 0.4)
                }
            }
        }
        .onChange(of: model.openComposer) { _, open in
            if open {
                writing = true
                model.openComposer = false
            }
        }
        .sheet(isPresented: $importing) { AttachmentMenu(model: model) }
        .sheet(item: $sending) { SendSheet(model: model, source: $0, palette: palette) { sending = $0 } }
        .sheet(isPresented: $showHelpers) {
            NavigationStack {
                Hub(area: .helpers, chat: Binding(get: { false }, set: { if $0 { showHelpers = false } }))
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Button("Close") { showHelpers = false }
                        }
                    }
            }
            .environmentObject(model)
            .environmentObject(data)
            .environmentObject(call)
        }
        #if DEBUG
        .onAppear {
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-switch") { switching = true }
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-attach-menu") { importing = true }
        }
        #endif
        .sheet(isPresented: $switching) {
            NavigationStack {
                PairView(model: model, palette: palette, switching: true)
                    .background(palette.canvas)
                    .toolbar { Button("Cancel") { switching = false } }
                    .onChange(of: model.link?.fingerprint) { _, _ in switching = false }
            }
        }
        .sheet(isPresented: $showLibrary) {
            LibraryView(model: model, audio: model.library)
                .environmentObject(data)
        }
        .sensoryFeedback(.selection, trigger: model.recording) { _, _ in feedback }
        .sensoryFeedback(.impact(weight: .light), trigger: model.rows.last?.id) { _, _ in feedback && model.rows.last?.kind == "user" }
    }

    private var cleanHeader: some View {
        HStack(spacing: 8) {
            Mark(size: 26, busy: model.thinking)
            Text(model.agentName)
                .font(.headline)
                .lineLimit(1)
            if model.connection == .connecting {
                ProgressView()
                    .controlSize(.mini)
                    .accessibilityLabel("Connecting")
            } else if model.runningCount > 0 {
                HStack(spacing: 4) {
                    Circle().fill(palette.onAccent).frame(width: 6, height: 6)
                    Text("\(model.runningCount)")
                        .font(.caption2.bold().monospacedDigit())
                }
                .foregroundStyle(palette.onAccent)
                .padding(.horizontal, 7)
                .padding(.vertical, 3)
                .background(palette.accent, in: Capsule())
            } else {
                Circle()
                    .fill(model.online ? Color.green : Color.red)
                    .frame(width: 8, height: 8)
            }
        }
    }

    private var legacyHeader: some View {
        VStack(spacing: 1) {
            Text(model.agentName).font(.headline).lineLimit(1)
            HStack(spacing: 4) {
                Text(call.active ? call.status : model.nodeStatus)
                    .lineLimit(1).truncationMode(.middle)
                Image(systemName: "chevron.down").font(.caption2.bold())
            }.font(.caption).foregroundStyle(palette.muted)
        }
    }

    private func turn(_ row: ChatRow, newest: Bool) -> some View {
        let thread = model.threadRows
        let i = thread.firstIndex { $0.id == row.id } ?? 0
        let previous = i > 0 ? thread[i - 1] : nil
        let date = Date(timeIntervalSince1970: Double(row.createdAt) / 1000)
        let breakTime = previous.map { Double(row.createdAt) - Double($0.createdAt) > 300000 } ?? true
        return VStack(alignment: .leading, spacing: 10) {
            if breakTime && showTimes && row.createdAt > 10000 {
                Text(date.formatted(date: Calendar.current.isDateInToday(date) ? .omitted : .abbreviated, time: .shortened))
                    .font(.caption.weight(.medium)).foregroundStyle(palette.muted).frame(maxWidth: .infinity)
            }
            if row.kind == "agent" && (previous?.kind != row.kind || breakTime) {
                HStack { Mark(size: 27); Text(model.agentName).font(.subheadline.bold()) }
            }
            message(row)
                .modifier(SwipeToReply(enabled: (row.kind == "user" || row.kind == "agent") && !row.text.isEmpty, palette: palette) {
                    model.draft = "> " + row.text.replacingOccurrences(of: "\n", with: "\n> ") + "\n\n" + model.draft
                    writing = true
                })
                .contextMenu {
                    if !row.text.isEmpty {
                        Button("Copy", systemImage: "doc.on.doc") { UIPasteboard.general.string = row.text }
                        Button("Reply", systemImage: "arrowshape.turn.up.left") {
                            model.draft = "> " + row.text.replacingOccurrences(of: "\n", with: "\n> ") + "\n\n" + model.draft
                            writing = true
                        }
                        ShareLink(item: row.text)
                    }
                    if row.kind == "user" {
                        SendToMenuItems(model: model, source: SendSource(kind: .row(row), chat: "main")) { sending = $0 }
                    }
                }
            if row.kind == "user" {
                SendToFooter(model: model, source: SendSource(kind: .row(row), chat: "main"), palette: palette, newest: newest) { sending = $0 }
            }
        }
    }

    @ViewBuilder private func message(_ row: ChatRow) -> some View {
        ForEach(row.attachments) { item in AttachmentBubble(item: item, sent: row.kind == "user") }
        if row.voiceSource != nil || row.kind == "voice_note" {
            VoiceBubble(model: model, audio: model.library, row: row, palette: palette)
        } else if row.kind == "user" && !row.attachments.isEmpty && (row.text.isEmpty || row.text == "Review the attached file.") {
            EmptyView()
        } else if row.kind == "user" {
            userText(row.text)
                .padding(.vertical, 11).padding(.horizontal, 17)
                .foregroundStyle(palette.onAccent)
                .background(palette.accent, in: UnevenRoundedRectangle(topLeadingRadius: 23, bottomLeadingRadius: 23, bottomTrailingRadius: 7, topTrailingRadius: 23))
                .padding(.leading, 38)
                .frame(maxWidth: .infinity, alignment: .trailing)
        } else if row.kind == "activity" {
            ActivityFold(rows: model.activityRun(from: row.id), palette: palette)
        } else if row.kind == "report" {
            ReportCardView(model: model, row: row, palette: palette)
        } else if row.kind == "call" {
            CallLogRowView(row: row, agentName: model.agentName, palette: palette)
        } else if row.kind == "helper" {
            HelperChatRow(model: model, row: row, palette: palette)
        } else if row.kind == "card" {
            CardChatRowView(model: model, row: row, palette: palette)
        } else if row.kind == "notice", MentionSentRow.notice(row) != nil {
            MentionSentRow(model: model, row: row, palette: palette)
        } else if Give.answer(row) != nil {
            HelperAnswerRow(model: model, row: row, palette: palette)
        } else if Give.reply(row) != nil {
            ToHelperRow(model: model, row: row, palette: palette)
        } else if row.kind == "notice", MentionReplyRow.answer(row) != nil {
            MentionReplyRow(model: model, row: row, palette: palette)
        } else if row.kind == "notice" {
            NoticeLine(row: row, palette: palette)
        } else if row.kind == "media" {
            MediaCard(model: model, row: row)
        } else if row.kind == "question" && row.text.hasPrefix("CONNECT|") {
            ConnectAppCard(model: model, row: row, palette: palette)
        } else if row.kind == "question" || row.kind == "approval" {
            RequestCard(model: model, row: row)
        } else {
            MessageContent(message: row.text, palette: palette) { text in
                Task { await model.send(text) }
            }
        }
    }

    @ViewBuilder private func userText(_ raw: String) -> some View {
        let attributed = Linkify.attributed(raw, markdown: false, linkColor: palette.onAccent)
        if VaultRef.contains(raw) {
            VaultLine(text: raw, palette: palette) { Linkify.attributed($0, markdown: false, linkColor: palette.onAccent) }
        } else if Linkify.hasLink(attributed) {
            Text(attributed).fixedSize(horizontal: false, vertical: true)
        } else {
            Text(raw).textSelection(.enabled)
        }
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let error = model.error { Text(error).foregroundStyle(palette.danger).font(.footnote) }
            if let ref = model.vaultRef {
                Button(ref, systemImage: "key.fill") { model.vaultRef = nil }
                    .buttonStyle(.bordered).accessibilityHint("Remove this Vault reference")
            }
            if !model.files.isEmpty { PendingAttachments(model: model) }
            if model.audio != nil && !call.active && !model.recording {
                HStack {
                    Label("Voice note ready", systemImage: "waveform")
                    Spacer()
                    if let clip = model.audio { PlayClip(audio: model.library, url: clip) { model.error = $0 } }
                    Button("Detach") { model.discardAudio() }.disabled(model.busy).frame(minHeight: 44)
                }.font(.subheadline)
            }
            HStack(alignment: .bottom, spacing: 8) {
                if model.recording {
                    Button(role: .destructive) {
                        model.cancelRecording()
                    } label: {
                        Image(systemName: "trash").frame(width: 44, height: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain).foregroundStyle(palette.danger).accessibilityLabel("Discard recording")
                    SoundMeter(model: model)
                    Button {
                        Task { await model.toggleRecording() }
                    } label: {
                        Image(systemName: "stop.circle.fill").font(.title3).frame(width: 40, height: 44)
                    }.buttonStyle(.plain).accessibilityLabel("Stop recording")
                    Button {
                        Task { await model.sendRecordingNow() }
                    } label: {
                        Image(systemName: "arrow.up").font(.body.weight(.bold)).frame(width: 44, height: 44)
                            .foregroundStyle(palette.onAccent).background(palette.accent, in: Circle())
                    }.buttonStyle(.plain).accessibilityLabel("Send voice note")
                } else {
                    Button { writing = false; importing = true } label: {
                        Image(systemName: "plus").frame(width: 44, height: 44).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel("Attach file")
                    if model.audio != nil {
                        Text("Voice note ready to send")
                            .foregroundStyle(palette.muted).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    } else {
                        ComposerText(text: $model.draft, focused: $writing, enabled: true, pasted: model.attach)
                            .overlay(alignment: .leading) {
                                if model.draft.isEmpty {
                                    Text("Message " + model.agentName).foregroundStyle(palette.muted).padding(.leading, 11)
                                        .lineLimit(1).allowsHitTesting(false)
                                }
                            }
                            .onChange(of: model.draft) { _, _ in model.draftChanged() }
                    }
                    if model.draft.isEmpty && model.audio == nil && model.vaultRef == nil {
                        Button {
                            Task { await model.toggleRecording() }
                        } label: {
                            Image(systemName: "mic.fill").font(.title3).frame(width: 44, height: 44)
                        }
                        .accessibilityLabel("Record voice note")
                        .disabled(call.active)
                    }
                    if !model.draft.isEmpty || model.audio != nil || !model.files.isEmpty {
                        Button {
                            if model.audio != nil { writing = false }
                            Task { await model.send() }
                        } label: {
                            Image(systemName: "arrow.up").font(.body.weight(.bold)).frame(width: 44, height: 44)
                                .foregroundStyle(palette.onAccent).background(palette.accent, in: Circle())
                        }
                        .accessibilityLabel("Send message")
                        .disabled(!model.canSend)
                        .opacity(model.canSend ? 1 : 0.45)
                    }
                }
            }
        }
        .padding(8)
        .frame(maxWidth: 660)
        .modifier(GlassComposer())
        .padding(.horizontal, 14).padding(.bottom, 6)
        .animation(quiet ? nil : .snappy, value: model.recording)
    }
}

private struct GlassComposer: ViewModifier {
    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26, *) { content.glassEffect(.regular, in: .rect(cornerRadius: 31)) }
        else { content.background(.regularMaterial, in: RoundedRectangle(cornerRadius: 31)) }
        #else
        content.background(.regularMaterial, in: RoundedRectangle(cornerRadius: 31))
        #endif
    }
}
