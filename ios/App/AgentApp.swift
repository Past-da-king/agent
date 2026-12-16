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

    var body: some Scene {
        WindowGroup {
            RootView(model: model).environmentObject(model).environmentObject(call)
                .task { await model.start() }
                .onReceive(NotificationCenter.default.publisher(for: .init("composeIntent"))) { _ in model.consumeDraft() }
                #if !SIDELOAD
                .task(id: model.thinking) { await WorkingActivity.update(model.thinking) }
                #endif
                .onChange(of: phase) { _, value in
                    if value == .active { model.consumeDraft() }
                    if value == .active && !model.busy { Task { await model.resume() } }
                }
                .onReceive(NotificationCenter.default.publisher(for: .init("openUpdate"))) { _ in Task { await model.resume() } }
                .onReceive(NotificationCenter.default.publisher(for: .init("archiveError"))) { _ in model.error = "Unable to keep call audio. Check free space." }
                .onReceive(NotificationCenter.default.publisher(for: .init("pushReady"))) { _ in Task { await model.registerPush() } }
                .onReceive(NotificationCenter.default.publisher(for: .init("pushError"))) { model.error = $0.object as? String }
        }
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
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }

    var body: some View {
        Group {
            if let link = model.link {
                Workspace(model: model, link: link, palette: palette).id(link.fingerprint + link.address.absoluteString)
            } else {
                PairView(model: model, palette: palette)
            }
        }
        .background(palette.canvas.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .accentColor(palette.accent)
        .tint(palette.accent)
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
                        field("Node address", prompt: "node.example.net:7787", value: $host)
                            .keyboardType(.URL).accessibilityIdentifier("pair-address")
                        field("Pairing code", prompt: "ABCD-EFGH", value: $code)
                            .textInputAutocapitalization(.characters).accessibilityIdentifier("pair-code")
                    } else {
                        HStack(alignment: .bottom) {
                            field("Pairing link", prompt: "agent://pair…", value: $link)
                                .keyboardType(.URL).accessibilityIdentifier("pair-link")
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
                    Label("Use the same Wi-Fi for a local address, or connect to your server over HTTPS.", systemImage: "wifi")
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
            if switching && model.link?.name == "DESKTOP-MSHPVRG" {
                host = ServerHint.address
                useCode = true
            }
        }
        .onChange(of: model.link?.deviceID) { _,_ in if switching { dismiss() } }
        .onOpenURL { url in
            guard url.scheme == "agent", url.host == "pair" else { return }
            useCode = false
            link = url.absoluteString
            model.error = nil
            model.pairingStatus = "Pairing link ready. Tap Link device to connect."
        }
        .sheet(isPresented: $scanning) {
            NavigationStack {
                PairScanner { result in
                    useCode = false
                    link = result
                    scanning = false
                    Task { await submit() }
                } failure: { message in
                    model.error = message
                    scanning = false
                }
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
            Welcome(title: "Meet Agent", subtitle: "Link an always-on server or computer. Open Devices and choose Add a device.")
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
                                Text(model.online ? "Online" : "Offline").foregroundStyle(palette.muted)
                            }
                        }.frame(minHeight: 44)
                    }.disabled(model.busy || model.recording)
                }
            }
        }
    }

    private func field(_ label: String, prompt: String, value: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(label).font(.subheadline.weight(.semibold)).accessibilityHidden(true)
            TextField(label, text: value, prompt: Text(prompt).foregroundStyle(palette.muted))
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
                model.pairingStatus = "Checking " + address.absoluteString + "…"
                defer { model.pairingStatus = nil }
                let pin: String
                do { pin = try await NodeClient.inspect(address) }
                catch { throw WireError.rejected("\(address.absoluteString) · \(error.localizedDescription) (\((error as NSError).code)). Allow Local Network and check Wi-Fi.") }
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
    @EnvironmentObject var call: LiveCall
    @State private var showLibrary = false
    @State private var switching = false
    @State private var importing = false
    @FocusState private var writing: Bool
    @State private var review: ChatRow?
    @AppStorage("showTimes") private var showTimes = true
    @AppStorage("feedback") private var feedback = true
    @Environment(\.accessibilityReduceMotion) private var quiet

    var body: some View {
        VStack(spacing: 0) {
            if !model.wakes.isEmpty { WakeStrip(model: model) }
            if model.rows.isEmpty && !model.thinking {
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
                        ForEach(model.rows) { row in
                            turn(row)
                                .transition(.opacity.combined(with: .offset(y: quiet ? 0 : 7)))
                        }
                        if model.thinking {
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
            }
        }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) { composer }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button("Library", systemImage: "square.grid.2x2") { showLibrary = true }.disabled(model.recording || call.active)
            }
            ToolbarItem(placement: .principal) {
                Button { model.error = nil; switching = true } label: { header }.buttonStyle(.plain)
                    .accessibilityIdentifier("switch-node")
                    .accessibilityHint("Connect to a different server")
                    .disabled(model.busy || model.recording || call.active)
            }
            ToolbarItem(placement: .topBarTrailing) {
                if call.active {
                    Button("End call", systemImage: "phone.down.fill", role: .destructive) { Task { await call.end() } }
                } else if model.online {
                    Button("Call", systemImage: "phone.fill") { Task { await call.begin(model) } }.disabled(model.recording)
                } else {
                    Button("Reconnect", systemImage: "arrow.clockwise") { Task { await model.connect() } }
                }
            }
        }
        .onOpenURL { url in
            if url.scheme == "agent", url.host == "compose" { writing = true }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            do { model.file = try result.get() } catch { model.error = error.localizedDescription }
        }
        #if DEBUG
        .onAppear {
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-switch") { switching = true }
        }
        #endif
        .sheet(isPresented: $switching) {
            NavigationStack {
                PairView(model: model, palette: palette, switching: true)
                    .background(palette.canvas)
                    .toolbar { Button("Cancel") { switching = false } }
                    .onChange(of: model.link?.deviceID) { _,_ in switching = false }
            }
        }
        .sheet(isPresented: $showLibrary) { LibraryView(model: model, audio: model.library) }
        .sensoryFeedback(.selection, trigger: model.recording) { _,_ in feedback }
        .sensoryFeedback(.impact(weight: .light), trigger: model.rows.last?.id) { _,_ in feedback && model.rows.last?.kind == "user" }
        .sheet(item: $review) { row in
            let current = model.rows.first { $0.id == row.id }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Image(systemName: "checkmark.shield.fill").font(.largeTitle).foregroundStyle(palette.accent)
                    Text("Review approval").font(.title.bold())
                    Text(row.metadata["summary"] as? String ?? row.text).font(.headline)
                    if let detail = row.metadata["details"] as? String, !detail.isEmpty {
                        Text(detail).textSelection(.enabled)
                    }
                    if let error = model.error { Text(error).foregroundStyle(palette.danger) }
                    if current?.isPendingApproval == true {
                        Button("Approve") { Task { if await model.decide(row, approve: true) { review = nil } } }
                            .buttonStyle(FilledButton(palette: palette))
                        Button("Decline", role: .destructive) {
                            Task { if await model.decide(row, approve: false) { review = nil } }
                        }.frame(maxWidth: .infinity, minHeight: 44)
                    } else {
                        Text("This request is closed.").foregroundStyle(palette.muted)
                    }
                }
                .disabled(model.busy || !model.online)
                .padding(24)
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .presentationBackground(palette.canvas)
        }
    }

    private var header: some View {
        VStack(spacing: 1) {
            Text(model.agentName).font(.headline).lineLimit(1)
            HStack(spacing: 4) {
                Text(call.active ? call.status : model.nodeStatus)
                    .lineLimit(1).truncationMode(.middle)
                Image(systemName: "chevron.down").font(.caption2.bold())
            }.font(.caption).foregroundStyle(palette.muted)
        }
    }

    private func turn(_ row: ChatRow) -> some View {
        let i = model.rows.firstIndex { $0.id == row.id } ?? 0
        let previous = i > 0 ? model.rows[i-1] : nil
        let date = Date(timeIntervalSince1970: Double(row.createdAt)/1000)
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
                .contextMenu {
                    if !row.text.isEmpty {
                        Button("Copy",systemImage:"doc.on.doc"){UIPasteboard.general.string=row.text}
                        Button("Reply",systemImage:"arrowshape.turn.up.left"){
                            model.draft = "> " + row.text.replacingOccurrences(of:"\n",with:"\n> ") + "\n\n" + model.draft
                            writing=true
                        }
                        ShareLink(item:row.text)
                    }
                }
        }
    }

    @ViewBuilder private func message(_ row: ChatRow) -> some View {
        if row.voiceSource != nil || row.kind == "voice_note" {
            VoiceBubble(model: model, audio: model.library, row: row, palette: palette)
        } else if row.kind == "user" {
            Text(row.text)
                .textSelection(.enabled)
                .padding(.vertical, 11).padding(.horizontal, 17)
                .foregroundStyle(palette.onAccent)
                .background(palette.accent, in: UnevenRoundedRectangle(topLeadingRadius: 23, bottomLeadingRadius: 23, bottomTrailingRadius: 7, topTrailingRadius: 23))
                .padding(.leading, 38)
                .frame(maxWidth: .infinity, alignment: .trailing)
        } else if row.kind == "media" {
            MediaCard(model: model, row: row)
        } else if row.kind == "question" {
            Question(model: model, row: row)
        } else if row.kind == "approval" {
            VStack(alignment: .leading, spacing: 8) {
                Label("Approval", systemImage: "checkmark.shield.fill").font(.subheadline.weight(.semibold)).foregroundStyle(palette.colorForReview)
                Text(row.metadata["summary"] as? String ?? row.text)
                if row.isPendingApproval {
                    Button("Review request") { model.error = nil; review = row }.buttonStyle(FilledButton(palette: palette))
                } else {
                    Text(row.metadata["decision"] as? String == "approve" ? "Approved" : "Declined")
                        .foregroundStyle(palette.muted).font(.footnote)
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 26))
        } else {
            MessageContent(message: row.text, palette: palette) { text in
                Task { await model.send(text) }
            }
        }
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let error = model.error { Text(error).foregroundStyle(palette.danger).font(.footnote) }
            if let ref = model.vaultRef {
                Button(ref, systemImage: "key.fill") { model.vaultRef = nil }
                    .buttonStyle(.bordered).accessibilityHint("Remove this Vault reference")
            }
            if let file = model.file {
                HStack {
                    Label(file.lastPathComponent, systemImage: "doc").lineLimit(1)
                    Spacer()
                    Button("Remove") { model.file = nil }.frame(minHeight: 44)
                }.disabled(model.busy)
            }
            if model.audio != nil && !call.active && !model.recording {
                HStack {
                    Label(model.recording ? "Recording…" : "Voice note ready", systemImage: "waveform")
                    Spacer()
                    if !model.recording {
                        if let clip = model.audio { PlayClip(audio: model.library, url: clip) { model.error = $0 } }
                        Button("Detach") { model.discardAudio() }.disabled(model.busy).frame(minHeight: 44)
                    }
                }.font(.subheadline)
            }
            HStack(alignment: .bottom, spacing: 8) {
                Button("Attach file", systemImage: "plus") { importing = true }
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).disabled(model.busy || model.recording)
                if model.recording {
                    SoundMeter(model: model)
                } else if model.audio != nil {
                    Text(model.busy ? "Sending recording…" : "Send recording")
                        .foregroundStyle(palette.muted).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                } else {
                TextField("Message", text: $model.draft, prompt: Text("Message " + model.agentName).foregroundStyle(palette.muted), axis: .vertical)
                    .lineLimit(1...5)
                    .padding(11).frame(minHeight: 44)
                    .focused($writing).accessibilityIdentifier("chat-input")
                    .disabled(model.busy)
                    .onChange(of: model.draft) { _, _ in model.draftChanged() }
                }
                if (model.draft.isEmpty && model.audio == nil && model.vaultRef == nil) || model.recording {
                Button {
                    Task { await model.toggleRecording() }
                } label: {
                    Image(systemName: model.recording ? "stop.circle.fill" : "mic.fill")
                        .font(.title3).frame(width: 44, height: 44)
                }
                .accessibilityLabel(model.recording ? "Stop recording" : "Record voice note")
                .disabled(call.active || model.busy || (model.audio != nil && !model.recording))
                }
                if !model.recording && (!model.draft.isEmpty || model.audio != nil || model.file != nil) {
                Button {
                    writing = false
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
