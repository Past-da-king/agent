import AgentProtocol
import SwiftUI
import VisionKit
import UniformTypeIdentifiers

@main
struct AgentApp: App {
    @UIApplicationDelegateAdaptor(Alerts.self) var alerts
    @Environment(\.scenePhase) var phase
    @StateObject private var model = ChatModel()

    var body: some Scene {
        WindowGroup {
            RootView(model: model)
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
    var canvas: Color { color(0xFAF8F4, 0x131218) }
    var surface: Color { color(0xFEFDFB, 0x1F1E25) }
    var quiet: Color { color(0xF5F3EE, 0x1A1920) }
    var ink: Color { color(0x1B1A1F, 0xE9E7EE) }
    var muted: Color { color(0x4A4852, 0xBDBAC8) }
    var accent: Color { color(0x4A3FD1, 0xC3BBFF) }
    var onAccent: Color { color(0xFBFAFF, 0x241A7A) }
    var accentSurface: Color { color(0xE4E0FF, 0x3A2FB0) }
    var line: Color { color(0xCAC6D2, 0x47454F) }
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
            .background(palette.accent, in: RoundedRectangle(cornerRadius: 16))
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

struct RootView: View {
    @ObservedObject var model: ChatModel
    @Environment(\.colorScheme) private var scheme
    private var palette: Palette { Palette(dark: scheme == .dark) }

    var body: some View {
        Group {
            if let link = model.link {
                ChatView(model: model, link: link, palette: palette)
            } else {
                PairView(model: model, palette: palette)
            }
        }
        .background(palette.canvas.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
    }
}

private struct PairView: View {
    @ObservedObject var model: ChatModel
    let palette: Palette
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
                Image(systemName: "circle.hexagongrid.fill")
                    .font(.system(size: 33))
                    .foregroundStyle(palette.accent)
                    .frame(width: 62, height: 62)
                    .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 19))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 8) {
                    Text("Link your Agent").font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                    Text("Open Devices on your Agent node and create a pairing offer.")
                        .foregroundStyle(palette.muted)
                }
                VStack(alignment: .leading, spacing: 14) {
                    if useCode {
                        field("Node address", prompt: "node.example.net:7787", value: $host)
                            .keyboardType(.URL).accessibilityIdentifier("pair-address")
                        field("Pairing code", prompt: "ABCD-EFGH", value: $code)
                            .textInputAutocapitalization(.characters).accessibilityIdentifier("pair-code")
                    } else {
                        field("Pairing link", prompt: "agent://pair…", value: $link)
                            .keyboardType(.URL).accessibilityIdentifier("pair-link")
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
                    if DataScannerViewController.isSupported && !useCode {
                        Button("Scan pairing code", systemImage: "qrcode.viewfinder") { scanning = true }
                            .frame(minHeight: 44).disabled(model.busy || checking)
                    }
                    Button(useCode ? "Use a pairing link" : "Use a short code") {
                        useCode.toggle()
                        model.error = nil
                    }
                    .frame(minHeight: 44)
                }
            }
            .frame(maxWidth: 490)
            .padding(.horizontal, 24)
            .padding(.vertical, 40)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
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
                Text(verification.pin).font(.callout.monospaced()).textSelection(.enabled)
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
                verification = Verification(offer: offer, pin: pin)
            } else {
                await model.pair(try PairOffer(link: link), checkedFingerprint: nil)
            }
        } catch { model.error = error.localizedDescription }
    }
}

private struct ChatView: View {
    @ObservedObject var model: ChatModel
    let link: Link
    let palette: Palette
    @StateObject private var call = LiveCall()
    @State private var showLibrary = false
    @State private var importing = false
    @FocusState private var writing: Bool
    @State private var review: ChatRow?

    var body: some View {
        VStack(spacing: 0) {
            header
            if !model.wakes.isEmpty { WakeStrip(model: model) }
            Divider()
            ScrollViewReader { reader in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        if model.rows.isEmpty {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("What can I help with?").font(.title2.bold())
                                Text("Send a message or record a voice note.").foregroundStyle(palette.muted)
                            }.padding(.vertical, 24)
                        }
                        ForEach(model.rows) { row in
                            message(row)
                        }
                        if model.thinking {
                            HStack(spacing: 8) {
                                ProgressView()
                                Text("Agent is working").foregroundStyle(palette.muted)
                            }
                            .font(.footnote)
                        }
                        Color.clear.frame(height: 1).id("end").accessibilityHidden(true)
                    }
                    .frame(maxWidth: 640)
                    .padding(18)
                    .frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
                .defaultScrollAnchor(.bottom)
                .onChange(of: model.rows.last?.id) { _, _ in reader.scrollTo("end", anchor: .bottom) }
                .onChange(of: model.rows.last?.text) { _, _ in reader.scrollTo("end", anchor: .bottom) }
            }
            composer
        }
        .onOpenURL { url in
            if url.scheme == "agent", url.host == "compose" { writing = true }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            do { model.file = try result.get() } catch { model.error = error.localizedDescription }
        }
        .sheet(isPresented: $showLibrary) { LibraryView(model: model, audio: model.library) }
        .sensoryFeedback(.selection, trigger: model.recording)
        .sheet(item: $review) { row in
            let current = model.rows.first { $0.id == row.id }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Review approval").font(.title2.bold())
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
                        }.frame(minHeight: 44)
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
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text("Agent").font(.title3.bold()).accessibilityAddTraits(.isHeader)
                Label(link.name + (model.online ? " · Connected" : " · Disconnected"),
                      systemImage: model.online ? "link" : "link.badge.plus")
                    .font(.caption).foregroundStyle(palette.muted)
            }
            Spacer()
            if call.active {
                Button(call.status + " · End", systemImage: "phone.down.fill", role: .destructive) {
                    Task { await call.end() }
                }.frame(minHeight: 44)
            } else {
                Button("Call Agent", systemImage: "phone") { Task { await call.begin(model) } }
                    .labelStyle(.iconOnly).frame(width: 44, height: 44).disabled(!model.online || model.recording)
            }
            Button("Library", systemImage: "tray") { showLibrary = true }
                .labelStyle(.iconOnly).frame(width: 44, height: 44).disabled(model.recording || call.active)
            if !model.online {
                Button("Reconnect") { Task { await model.connect() } }.frame(minHeight: 44)
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 9)
    }

    @ViewBuilder private func message(_ row: ChatRow) -> some View {
        if row.kind == "user" {
            Text(row.text)
                .textSelection(.enabled)
                .padding(12)
                .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 16))
                .frame(maxWidth: .infinity, alignment: .trailing)
        } else if row.kind == "media" {
            MediaCard(model: model, row: row)
        } else if row.kind == "question" {
            Question(model: model, row: row)
        } else if row.kind == "voice_note" {
            Button("Play or stop voice note", systemImage: "waveform") { Task { await model.playNote(row) } }
                .frame(minHeight: 44).disabled(model.recording || !model.online || call.active)
            DisclosureGroup("Transcript") { Text(row.text).textSelection(.enabled) }
        } else if row.kind == "approval" {
            VStack(alignment: .leading, spacing: 8) {
                Label("Approval", systemImage: "checkmark.shield").font(.subheadline.weight(.semibold))
                Text(row.metadata["summary"] as? String ?? row.text)
                if row.isPendingApproval {
                    Button("Review request") { model.error = nil; review = row }.frame(minHeight: 44)
                } else {
                    Text(row.metadata["decision"] as? String == "approve" ? "Approved" : "Declined")
                        .foregroundStyle(palette.muted).font(.footnote)
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.quiet, in: RoundedRectangle(cornerRadius: 16))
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
            if model.audio != nil && !call.active {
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
                Button {
                    Task { await model.toggleRecording() }
                } label: {
                    Image(systemName: model.recording ? "stop.circle.fill" : "mic")
                        .font(.title3).frame(width: 44, height: 44)
                }
                .accessibilityLabel(model.recording ? "Stop recording" : "Record voice note")
                .disabled(call.active || model.busy || (model.audio != nil && !model.recording))
                TextField("Message", text: $model.draft, prompt: Text("Message").foregroundStyle(palette.muted), axis: .vertical)
                    .lineLimit(1...5)
                    .padding(11).frame(minHeight: 44)
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 15))
                    .focused($writing).accessibilityIdentifier("chat-input")
                    .disabled(model.busy)
                    .onChange(of: model.draft) { _, _ in model.draftChanged() }
                Button {
                    writing = false
                    Task { await model.send() }
                } label: {
                    Image(systemName: "arrow.up").font(.body.weight(.bold)).frame(width: 44, height: 44)
                        .foregroundStyle(palette.onAccent).background(palette.accent, in: Circle())
                }
                .accessibilityLabel("Send message")
                .disabled(!model.canSend)
                .opacity(model.canSend ? 1 : 0.42)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .frame(maxWidth: 660)
        .frame(maxWidth: .infinity)

        .modifier(GlassComposer())
    }
}

private struct GlassComposer: ViewModifier {
    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26, *) { content.glassEffect(.regular, in: .rect(cornerRadius: 26)) }
        else { content.background(.bar) }
        #else
        content.background(.bar)
        #endif
    }
}
