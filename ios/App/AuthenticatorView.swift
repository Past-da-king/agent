import AgentProtocol
import LocalAuthentication
import SwiftUI
import UniformTypeIdentifiers
import VisionKit

struct AuthenticatorView: View {
    @ObservedObject var model: ChatModel
    @Environment(\.scenePhase) private var phase
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State private var codes: [AuthenticatorCode] = []
    @State private var session: String?
    @State private var query = ""
    @State private var problem: String?
    @State private var setupCode: String?
    @State private var copied: String?
    @State private var route: Route?
    @State private var working: Task<Void, Never>?
    @State private var lockedCodes: [String: AuthenticatorCode] = [:]
    @State private var rename = ""
    @State private var sheetError: String?
    @State private var refreshing = UUID()

    private enum Route: Identifiable {
        case add, scan, manage(AuthenticatorCode), rename(AuthenticatorCode), remove(AuthenticatorCode)
        var id: String {
            switch self {
            case .add: "add"
            case .scan: "scan"
            case .manage: "manage"
            case .rename: "rename"
            case .remove: "remove"
            }
        }
    }

    private var client: AuthenticatorClient { AuthenticatorClient(model: model) }
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    private var filtered: [AuthenticatorCode] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty ? codes : codes.filter {
            [$0.name, $0.account, $0.issuer].contains { $0.localizedCaseInsensitiveContains(term) }
        }
    }

    var body: some View {
        List {
            if let problem {
                Label(problem, systemImage: "exclamationmark.circle").foregroundStyle(.secondary)
            }
            if session == nil {
                if let setupCode {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(setupCode).font(.title2.monospaced().weight(.semibold))
                        Text("Match this setup code on your paired node, then approve this iPhone.")
                            .foregroundStyle(.secondary)
                        ProgressView("Waiting for approval")
                    }
                    .padding(.vertical, 8)
                } else if working != nil {
                    ProgressView("Unlocking Authenticator…")
                } else {
                    Button("Unlock Authenticator", systemImage: "faceid", action: unlock)
                        .disabled(!model.online && !model.fixture)
                        .frame(minHeight: 44)
                }
            } else if codes.isEmpty {
                ContentUnavailableView(
                    "No accounts yet", systemImage: "lock.shield",
                    description: Text("Microsoft Authenticator can't export. For each site, set up the authenticator again in its security settings and scan the QR here.")
                )
                .listRowBackground(Color.clear)
                Button("Add account", systemImage: "plus") { route = .add }
            } else if filtered.isEmpty {
                ContentUnavailableView.search(text: query)
                    .listRowBackground(Color.clear)
            }
            ForEach(filtered) { item in
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    row(item, now: context.date)
                }
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    Button("Manage", systemImage: "ellipsis") { route = .manage(item) }
                        .tint(palette.accent)
                }
                .contextMenu {
                    Button("Manage account", systemImage: "ellipsis.circle") { route = .manage(item) }
                }
            }
        }
        .navigationTitle("Authenticator")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: "Search accounts")
        .toolbar {
            Button("Add account", systemImage: "plus") { route = .add }
                .disabled(session == nil || working != nil)
        }
        .sheet(item: $route, onDismiss: { sheetError = nil }) { sheet in
            NavigationStack { sheetBody(sheet) }
                .presentationDetents(sheet.id == "scan" ? [.large] : [.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .task {
            if model.online || model.fixture { unlock() }
        }
        .task(id: refreshing) {
            guard let token = session, !model.fixture else { return }
            while !Task.isCancelled {
                let nextExpiry = codes.filter { !$0.code.isEmpty }.map(\.expiry).min()
                let delay = nextExpiry.map { max(1, min(30, $0.timeIntervalSinceNow + 0.1)) } ?? 30
                do {
                    try await Task.sleep(for: .seconds(delay))
                    try await refresh(token)
                } catch is CancellationError {
                    return
                } catch {
                    if session == token { lock(); problem = "Couldn't refresh codes. Unlock to try again." }
                    return
                }
            }
        }
        .onChange(of: model.online) { _, online in
            if !online { lock(); problem = "Connect to your paired node to show codes." }
        }
        .onChange(of: phase) { _, phase in
            if phase == .background { lock() }
        }
        .onDisappear(perform: lock)
        .privacySensitive()
    }

    private func row(_ item: AuthenticatorCode, now: Date) -> some View {
        let value = lockedCodes[item.id] ?? item
        let remaining = max(0, value.expiry.timeIntervalSince(now))
        let visible = phase == .active && !value.code.isEmpty && remaining > 0
        return Button {
            if visible, value.expiry > .now, session != nil {
                UIPasteboard.general.setItems([[UTType.plainText.identifier: value.code]], options: [
                    .localOnly: true, .expirationDate: value.expiry
                ])
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                copied = item.id
                Task {
                    try? await Task.sleep(for: .seconds(2))
                    if copied == item.id { copied = nil }
                }
            } else if item.code.isEmpty { reveal(item) }
        } label: {
            HStack(alignment: .top, spacing: 12) {
                Text(String((item.issuer.isEmpty ? item.name : item.issuer).prefix(1)).uppercased())
                    .font(.headline)
                    .frame(width: 40, height: 40)
                    .foregroundStyle(palette.accent)
                    .background(palette.accent.opacity(0.13), in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(item.name).font(.headline).foregroundStyle(palette.ink)
                    if !item.account.isEmpty && item.account != item.name {
                        Text(item.account).font(.subheadline).foregroundStyle(palette.muted).lineLimit(2)
                    }
                    if visible {
                        let split = value.code.count / 2
                        Text(String(value.code.prefix(split)) + " " + String(value.code.dropFirst(split)))
                            .font(.title2.monospaced().weight(.semibold))
                            .foregroundStyle(palette.ink)
                            .contentTransition(.identity)
                            .privacySensitive()
                    } else {
                        Label(item.code.isEmpty ? "Unlock code" : "Refreshing code", systemImage: item.code.isEmpty ? "faceid" : "clock")
                            .font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
                if visible {
                    VStack(spacing: 4) {
                        ZStack {
                            Circle().strokeBorder(palette.line, lineWidth: 2)
                            Circle()
                                .trim(from: 0, to: min(1, remaining / Double(value.period)))
                                .stroke(palette.accent, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                            Text("\(Int(ceil(remaining)))").font(.caption2.monospacedDigit())
                        }
                        .frame(width: 32, height: 32)
                        .accessibilityLabel("\(Int(ceil(remaining))) seconds remaining")
                        if copied == item.id {
                            Text("Copied").font(.caption2).foregroundStyle(palette.muted)
                        }
                    }
                }
            }
            .padding(.vertical, 7)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint(visible ? "Copies the current code" : "")
        .accessibilityIdentifier("authenticator-account-" + item.id)
    }

    private func sheetBody(_ sheet: Route) -> some View {
        Group {
            switch sheet {
            case .scan:
                if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
                    PairScanner(found: importLink, failure: { sheetError = $0 },
                                validate: Self.accepts, invalidMessage: "Scan an Authenticator setup or export QR code.",
                                unavailableMessage: "Camera unavailable. Paste a setup link instead.")
                        .overlay(alignment: .bottom) {
                            if let sheetError { Text(sheetError).padding().background(.regularMaterial) }
                        }
                } else {
                    ContentUnavailableView("Camera unavailable", systemImage: "camera",
                                           description: Text("Paste a setup link instead."))
                }
            default:
                List {
                    if let sheetError { Text(sheetError).foregroundStyle(.secondary) }
                    switch sheet {
                    case .add:
                        Button("Scan QR", systemImage: "qrcode.viewfinder") { route = .scan }
                        PasteButton(payloadType: String.self) { links in
                            if let link = links.first { importLink(link) }
                        }.accessibilityLabel("Paste link")
                    case .manage(let item):
                        Text(item.name).font(.headline)
                        Button("Rename", systemImage: "pencil") { rename = item.name; route = .rename(item) }
                        Button("Remove", systemImage: "trash", role: .destructive) { route = .remove(item) }
                    case .rename(let item):
                        TextField("Account name", text: $rename)
                        Button("Save name") { change(item, name: rename.trimmingCharacters(in: .whitespacesAndNewlines)) }
                            .disabled(rename.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    case .remove(let item):
                        Text("Remove the code for \(item.name)?")
                        Button("Remove code", role: .destructive) { change(item, name: nil) }
                    case .scan: EmptyView()
                    }
                    if working != nil { ProgressView() }
                }
                .disabled(working != nil)
            }
        }
        .navigationTitle(sheet.id == "scan" ? "Scan QR" : sheet.id == "add" ? "Add account" : "Account")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Button(sheet.id == "scan" ? "Back" : "Done") {
                route = sheet.id == "scan" ? .add : nil
                sheetError = nil
            }
            .disabled(working != nil)
        }
        .interactiveDismissDisabled(working != nil)
    }

    private static func accepts(_ value: String) -> Bool {
        guard let link = URLComponents(string: value) else { return false }
        return (link.scheme?.lowercased() == "otpauth" && link.host?.lowercased() == "totp")
            || (link.scheme?.lowercased() == "otpauth-migration" && link.host?.lowercased() == "offline")
    }

    private func unlock() {
        run("Couldn't unlock Authenticator. Try Face ID again.") {
            #if DEBUG
            if model.fixture {
                codes = [
                    AuthenticatorCode(["ref": "example-github", "id": "fixture-vault-item", "name": "GitHub", "issuer": "GitHub",
                                       "account": "demo@example.com", "code": "024891", "digits": 6,
                                       "period": 30, "remaining_s": 24], received: .now)!
                ]
                session = "fixture"
                return
            }
            #endif
            var reply = try await client.list()
            if (reply as? [String: Any])?["needsEnrolment"] as? Bool == true {
                defer { setupCode = nil }
                try await client.enrol { setupCode = $0 }
                reply = try await client.list()
            }
            try Task.checkCancellation()
            let args = try await client.authorize(reply, action: "authenticator-list")
            try Task.checkCancellation()
            let requested = Date()
            let result = try await client.list(args)
            try Task.checkCancellation()
            guard let rows = result as? [[String: Any]], let nonce = args["nonce"] else { throw WireError.invalidResponse }
            codes = rows.compactMap { AuthenticatorCode($0, received: requested) }
            session = nonce
            refreshing = UUID()
        }
    }

    private func reveal(_ item: AuthenticatorCode) {
        run("Couldn't unlock this code. Try Face ID again.") {
            let challenge = try await client.list(["ref": item.id])
            try Task.checkCancellation()
            var args = try await client.authorize(challenge, action: "authenticator-list", item: item)
            try Task.checkCancellation()
            args["ref"] = item.id
            let requested = Date()
            let result = try await client.list(args)
            try Task.checkCancellation()
            guard let rows = result as? [[String: Any]], rows.count == 1,
                  let row = rows.first.flatMap({ AuthenticatorCode($0, received: requested) }), row.id == item.id else {
                throw WireError.invalidResponse
            }
            lockedCodes[item.id] = row
        }
    }

    private func refresh(_ token: String) async throws {
        let requested = Date()
        let response = try await client.list(["session": token])
        try Task.checkCancellation()
        guard session == token else { return }
        guard let rows = response as? [[String: Any]] else {
            lock()
            problem = "Unlock again to refresh your codes."
            return
        }
        codes = rows.compactMap { AuthenticatorCode($0, received: requested) }
        lockedCodes = lockedCodes.filter { $0.value.expiry > .now }
    }

    private func importLink(_ text: String) {
        let uri = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.accepts(uri) else { sheetError = "Use an Authenticator setup or export link."; return }
        guard let session else { return }
        run("Couldn't add the account. Check the setup link and try again.") {
            let result = try await model.request("vault.totp.add", [["uri": uri, "session": session]])
            guard (result as? [String: Any])?["ref"] is String || result is [[String: Any]] else { throw WireError.invalidResponse }
            try await refresh(session)
            route = nil
        }
    }

    private func change(_ item: AuthenticatorCode, name: String?) {
        guard let session else { return }
        run("Couldn't save this change. Try again.") {
            let verb = name == nil ? "remove" : "rename"
            let method = "vault.totp." + verb
            var args = ["ref": item.id]
            args["name"] = name
            let challenge = try await model.request(method, [args])
            try Task.checkCancellation()
            args.merge(try await client.authorize(challenge, action: "authenticator-" + verb, item: item, newName: name)) { _, proof in proof }
            try Task.checkCancellation()
            let result = try await model.request(method, [args])
            guard (result as? [String: Any])?["ref"] as? String == item.id else { throw WireError.invalidResponse }
            lockedCodes[item.id] = nil
            try await refresh(session)
            route = nil
        }
    }

    private func run(_ message: String, operation: @escaping @MainActor () async throws -> Void) {
        guard working == nil else { return }
        problem = nil
        sheetError = nil
        working = Task {
            defer { if !Task.isCancelled { working = nil } }
            do { try await operation() }
            catch {
                guard !Task.isCancelled else { return }
                let reason = error as NSError
                let feedback = reason.domain == LAError.errorDomain && reason.code == LAError.userCancel.rawValue
                    ? "Face ID cancelled. Unlock to try again." : message
                if route == nil { problem = feedback } else { sheetError = feedback }
            }
        }
    }

    private func lock() {
        working?.cancel()
        working = nil
        session = nil
        setupCode = nil
        codes = []
        lockedCodes = [:]
        copied = nil
        route = nil
        rename = ""
        refreshing = UUID()
    }
}
