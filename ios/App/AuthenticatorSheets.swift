import AgentProtocol
import LocalAuthentication
import SwiftUI
import WidgetKit

enum AddStep: Hashable { case choose, scan, manual }

// MARK: - Add

/// One sheet for adding accounts. It changes shape as it goes: a half-height chooser,
/// then the full-height camera or key form.
struct AuthenticatorAddFlow: View {
    @ObservedObject var store: AuthenticatorStore
    @ObservedObject var model: ChatModel
    let start: AddStep
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var quiet
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State private var step: AddStep
    @State private var detent: PresentationDetent
    @State private var pasteProblem: String?

    init(store: AuthenticatorStore, model: ChatModel, start: AddStep) {
        _store = ObservedObject(wrappedValue: store)
        _model = ObservedObject(wrappedValue: model)
        self.start = start
        _step = State(initialValue: start)
        _detent = State(initialValue: start == .choose ? .medium : .large)
    }

    private var palette: Palette { Palette(dark: step == .scan || scheme == .dark, colors: Accent.named(accent)) }

    var body: some View {
        NavigationStack {
            ZStack {
                switch step {
                case .choose:
                    chooser.transition(.asymmetric(insertion: .opacity, removal: .opacity))
                case .scan:
                    AuthenticatorScanner(palette: palette, onCode: scanned, enterKey: { go(.manual) }, finished: { dismiss() })
                        .transition(.opacity)
                case .manual:
                    AuthenticatorManualEntry(palette: palette) { account in
                        try store.add([account], model: model)
                        dismiss()
                    }
                    .transition(quiet ? .opacity : .move(edge: .trailing).combined(with: .opacity))
                }
            }
            .navigationTitle(step == .scan ? "Scan QR code" : step == .manual ? "Enter setup key" : "Add account")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if step != .choose {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { go(.choose) } label: { Label("Back", systemImage: "chevron.backward") }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Close") { dismiss() }
                }
            }
            .toolbarBackground(step == .scan ? Visibility.hidden : Visibility.automatic, for: .navigationBar)
        }
        .environment(\.colorScheme, step == .scan ? .dark : scheme)
        .presentationDetents(step == .choose ? [.medium, .large] : [.large], selection: $detent)
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(step == .scan ? Color.black : palette.canvas)
    }

    private func go(_ next: AddStep) {
        pasteProblem = nil
        if next != .choose { detent = .large }
        withAnimation(quiet ? nil : .spring(duration: 0.45, bounce: 0.2)) { step = next }
    }

    private var chooser: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Button { go(.scan) } label: {
                    AddChoice(symbol: "qrcode.viewfinder", title: "Scan QR code",
                              detail: "Point your camera at the code a site shows when you turn on two-factor sign-in.",
                              primary: true, palette: palette)
                }
                .buttonStyle(ShapeShiftStyle(radius: 28))
                .accessibilityIdentifier("authenticator-add-scan")
                Button { go(.manual) } label: {
                    AddChoice(symbol: "keyboard", title: "Enter a setup key",
                              detail: "Type the key shown next to the QR code instead.", primary: false, palette: palette)
                }
                .buttonStyle(ShapeShiftStyle(radius: 28))
                .accessibilityIdentifier("authenticator-add-manual")

                VStack(alignment: .leading, spacing: 10) {
                    Label("Moving from another app?", systemImage: "arrow.down.to.line")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                    Text("In Google Authenticator, choose Transfer accounts, then Export accounts, and scan each QR code it shows. Every account comes across at once.")
                    Text("Microsoft Authenticator can't export. Turn the authenticator off and on again in each site's security settings and scan the new QR code here.")
                    PasteButton(payloadType: String.self) { values in
                        let text = values.first ?? ""
                        Task { @MainActor in pasted(text) }
                    }
                    .buttonBorderShape(.capsule)
                    .tint(palette.accent)
                    .labelStyle(.titleAndIcon)
                    .padding(.top, 2)
                    if let pasteProblem {
                        Label(pasteProblem, systemImage: "exclamationmark.circle")
                            .foregroundStyle(palette.danger)
                            .transition(.opacity)
                    }
                }
                .font(.subheadline)
                .foregroundStyle(palette.muted)
                .padding(18)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
                .padding(.top, 6)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
            .animation(quiet ? nil : .snappy, value: pasteProblem)
        }
    }

    private func pasted(_ text: String) {
        switch scanned(text) {
        case .added, .more: dismiss()
        case .rejected(let reason): pasteProblem = reason
        }
    }

    private func scanned(_ text: String) -> ScanVerdict {
        let result: OTPImport
        do {
            result = try OTPAuthLink.parse(text)
        } catch let error as OTPImportError {
            return .rejected(Self.reason(text, error))
        } catch {
            return .rejected(OTPImportError.notAuthenticator.message)
        }
        do {
            try store.add(result.accounts, model: model)
        } catch {
            return .rejected("Couldn't save to this iPhone's Keychain. Try again.")
        }
        let first = result.accounts[0]
        let name = first.issuer.isEmpty ? first.account : first.issuer
        let line = result.accounts.count == 1 ? name + " added" : "\(result.accounts.count) accounts added"
        if result.batch + 1 < result.batches {
            return .more(line + ". Now scan QR code \(result.batch + 2) of \(result.batches) from Google Authenticator.")
        }
        return .added(line)
    }

    private static func reason(_ text: String, _ error: OTPImportError) -> String {
        guard error == .notAuthenticator else { return error.message }
        let lower = text.lowercased()
        if lower.hasPrefix("agent://") { return "That's an Agent pairing code. Add devices from Devices instead." }
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
            return "That QR code opens a website. Look for the one shown when you turn on an authenticator app."
        }
        return error.message
    }
}

private struct AddChoice: View {
    let symbol: String
    let title: String
    let detail: String
    let primary: Bool
    let palette: Palette

    var body: some View {
        HStack(spacing: 16) {
            Image(systemName: symbol)
                .font(.system(size: 24, weight: .semibold))
                .foregroundStyle(primary ? palette.accent : palette.onAccent)
                .frame(width: 56, height: 56)
                .background(primary ? palette.onAccent : palette.accent, in: Cookie())
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.title3.weight(.bold))
                Text(detail).font(.subheadline)
                    .foregroundStyle(primary ? palette.onAccent.opacity(0.85) : palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
            Image(systemName: "chevron.forward").font(.footnote.weight(.bold)).opacity(0.6)
        }
        .foregroundStyle(primary ? palette.onAccent : palette.onContainer)
        .padding(18)
        .frame(maxWidth: .infinity, minHeight: 92, alignment: .leading)
        .background(primary ? palette.accent : palette.accentSurface, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
        .multilineTextAlignment(.leading)
    }
}

/// Pressing squeezes the corners in and the surface down a touch, then springs back.
struct ShapeShiftStyle: ButtonStyle {
    var radius: CGFloat
    @Environment(\.accessibilityReduceMotion) private var quiet

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .clipShape(RoundedRectangle(cornerRadius: configuration.isPressed ? radius * 0.6 : radius, style: .continuous))
            .scaleEffect(configuration.isPressed && !quiet ? 0.97 : 1)
            .animation(quiet ? nil : .spring(duration: 0.3, bounce: 0.45), value: configuration.isPressed)
    }
}

/// Full-width pill used for decisions inside the Authenticator's sheets.
struct AuthPillStyle: ButtonStyle {
    let fill: Color
    let ink: Color
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceMotion) private var quiet

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .frame(maxWidth: .infinity, minHeight: 52)
            .foregroundStyle(ink)
            .background(fill, in: RoundedRectangle(cornerRadius: configuration.isPressed ? 16 : 26, style: .continuous))
            .opacity(enabled ? 1 : 0.45)
            .animation(quiet ? nil : .spring(duration: 0.25, bounce: 0.4), value: configuration.isPressed)
    }
}

// MARK: - Manual entry

struct AuthenticatorManualEntry: View {
    let palette: Palette
    let save: (OTPAccount) throws -> Void

    private enum Field: Hashable { case issuer, account, key }
    @Environment(\.accessibilityReduceMotion) private var quiet
    @State private var issuer = ""
    @State private var account = ""
    @State private var key = ""
    @State private var advanced = false
    @State private var algorithm = OTPAlgorithm.sha1
    @State private var digits = 6
    @State private var period = 30
    @State private var tried = false
    @State private var problem: String?
    @FocusState private var focus: Field?

    private var secret: Data? { Base32.decode(key) }
    private var keyLength: Int { key.filter { $0.isLetter || $0.isNumber }.count }
    private var named: Bool { !(issuer.trimmed.isEmpty && account.trimmed.isEmpty) }

    private var keyIssue: String? {
        if key.trimmed.isEmpty { return tried ? "Enter the setup key from the site." : nil }
        if secret == nil { return "Setup keys only use the letters A to Z and the numbers 2 to 7." }
        if keyLength < 8 { return "That key is too short. Setup keys are usually 16 or 32 characters." }
        return nil
    }

    private var draft: OTPAccount? {
        guard keyIssue == nil, let secret, OTPAuthLink.periods.contains(period) else { return nil }
        return OTPAccount(issuer: issuer, account: account, secret: secret, algorithm: algorithm, digits: digits, period: period)
    }

    var body: some View {
        Form {
            Section {
                TextField("Service", text: $issuer, prompt: Text("Service, like GitHub"))
                    .textContentType(.organizationName)
                    .focused($focus, equals: .issuer)
                    .submitLabel(.next)
                    .onSubmit { focus = .account }
                TextField("Account", text: $account, prompt: Text("Account, like you@example.com"))
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.emailAddress)
                    .focused($focus, equals: .account)
                    .submitLabel(.next)
                    .onSubmit { focus = .key }
                if tried && !named {
                    issue("Add the service or your account name so you can find it later.")
                }
            } header: {
                Text("Account")
            }
            .listRowBackground(palette.surface)

            Section {
                TextField("Setup key", text: $key, prompt: Text("JBSW Y3DP EHPK 3PXP"), axis: .vertical)
                    .font(.body.monospaced())
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
                    .focused($focus, equals: .key)
                    .accessibilityIdentifier("authenticator-manual-key")
                if let keyIssue {
                    issue(keyIssue)
                } else if let draft {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        let code = draft.code(at: context.date)
                        HStack {
                            Label("Matches the site?", systemImage: "checkmark.seal")
                                .font(.subheadline).foregroundStyle(palette.muted)
                            Spacer()
                            Text(code.grouped)
                                .font(.system(.title3, design: .rounded).weight(.semibold).monospacedDigit())
                                .foregroundStyle(palette.accent)
                                .contentTransition(quiet ? .identity : .numericText())
                                .animation(quiet ? nil : .snappy, value: code)
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
            } header: {
                Text("Setup key")
            } footer: {
                Text("Sites show it next to the QR code, often under \u{201C}Can't scan it?\u{201D} Spaces don't matter.")
            }
            .listRowBackground(palette.surface)

            Section {
                DisclosureGroup("Advanced", isExpanded: $advanced) {
                    LabeledContent("Digits") {
                        Picker("Digits", selection: $digits) {
                            ForEach([6, 7, 8], id: \.self) { Text(String($0)).tag($0) }
                        }
                        .pickerStyle(.segmented).labelsHidden().frame(maxWidth: 180)
                    }
                    LabeledContent("Algorithm") {
                        Picker("Algorithm", selection: $algorithm) {
                            ForEach(OTPAlgorithm.allCases, id: \.self) { Text($0.label).tag($0) }
                        }
                        .pickerStyle(.segmented).labelsHidden().frame(maxWidth: 240)
                    }
                    LabeledContent("Refresh every") {
                        HStack(spacing: 6) {
                            TextField("30", value: $period, format: .number)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                                .frame(width: 64)
                            Text("seconds").foregroundStyle(palette.muted)
                        }
                    }
                    if !OTPAuthLink.periods.contains(period) {
                        issue("Use a number of seconds from 1 to 3600.")
                    }
                }
                .tint(palette.accent)
            } footer: {
                Text("Only change these if the site says to. Most use 6 digits, SHA-1 and 30 seconds.")
            }
            .listRowBackground(palette.surface)

            Section {
                Button("Add account", action: submit)
                    .buttonStyle(AuthPillStyle(fill: palette.accent, ink: palette.onAccent))
                    .accessibilityIdentifier("authenticator-manual-save")
                if let problem { issue(problem) }
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
        }
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .background(palette.canvas)
        .animation(quiet ? nil : .snappy, value: keyIssue)
        .onAppear {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--preview-auth-manual") {
                issuer = "GitHub"
                account = "demo@example.com"
                key = "JBSW Y3DP EHPK 3PXP"
                return
            }
            #endif
            focus = .issuer
        }
    }

    private func issue(_ text: String) -> some View {
        Label(text, systemImage: "exclamationmark.circle")
            .font(.footnote)
            .foregroundStyle(palette.danger)
    }

    private func submit() {
        tried = true
        problem = nil
        guard named, let draft else { return }
        do { try save(draft) } catch { problem = "Couldn't save to this iPhone's Keychain. Try again." }
    }
}

// MARK: - Manage

struct AuthenticatorManageSheet: View {
    @ObservedObject var store: AuthenticatorStore
    @ObservedObject var model: ChatModel
    let entryID: String

    private enum Stage: Hashable { case overview, rename, remove }
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var quiet
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State private var stage = Stage.overview
    @State private var name = ""
    @State private var working: String?
    @State private var problem: String?
    @State private var job: Task<Void, Never>?
    @State private var done = 0
    @FocusState private var naming: Bool

    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    private var entry: AuthEntry? { store.entries.first { $0.id == entryID } }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    if let entry {
                        header(entry)
                        switch stage {
                        case .overview: overview(entry).transition(.opacity)
                        case .rename: renaming(entry).transition(quiet ? .opacity : .move(edge: .trailing).combined(with: .opacity))
                        case .remove: removing(entry).transition(quiet ? .opacity : .scale(scale: 0.94).combined(with: .opacity))
                        }
                    }
                    if let code = store.setupCode { AuthSetupCode(code: code, palette: palette) }
                    if let problem { AuthNote(text: problem, symbol: "exclamationmark.circle.fill", tone: palette.danger, palette: palette) }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                .animation(quiet ? nil : .spring(duration: 0.45, bounce: 0.25), value: stage)
                .animation(quiet ? nil : .snappy, value: problem)
            }
            .background(palette.canvas)
            .navigationTitle(stage == .remove ? "Remove account" : stage == .rename ? "Rename" : "Account")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Close") { dismiss() }.disabled(working != nil)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.canvas)
        .interactiveDismissDisabled(working != nil)
        .sensoryFeedback(.success, trigger: done)
        .onDisappear { job?.cancel() }
    }

    private func header(_ entry: AuthEntry) -> some View {
        VStack(spacing: 10) {
            BrandIcon(appName: entry.brand, size: 64)
            Text(entry.title).font(.title2.bold()).multilineTextAlignment(.center)
            if !entry.subtitle.isEmpty {
                Text(entry.subtitle).font(.subheadline).foregroundStyle(palette.muted)
            }
            HStack(spacing: 6) {
                if entry.local != nil { place("On this iPhone", "iphone") }
                if entry.vault != nil { place("In Vault", "lock.shield") }
                if entry.local != nil && entry.vault == nil { place("Saving to Vault", "arrow.triangle.2.circlepath") }
                if entry.needsProof { place("Locked in Vault", "lock.fill") }
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    private func place(_ text: String, _ symbol: String) -> some View {
        Label(text, systemImage: symbol)
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .foregroundStyle(palette.onContainer)
            .background(palette.accentSurface, in: Capsule())
    }

    private func overview(_ entry: AuthEntry) -> some View {
        VStack(spacing: 0) {
            action("Rename", "pencil", identifier: "authenticator-manage-rename") {
                name = entry.title
                stage = .rename
                naming = true
            }
            if entry.needsProof {
                Divider().padding(.leading, 64)
                action("Show code", DeviceUnlock.symbol, identifier: "authenticator-manage-reveal") {
                    run("Unlocking", failure: "Couldn't show this code. Try again.") {
                        try await store.reveal(entry, model: model)
                        dismiss()
                    }
                }
            }
            Divider().padding(.leading, 64)
            action("Remove account", "trash", danger: true, identifier: "authenticator-manage-remove") { stage = .remove }
        }
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(palette.line.opacity(0.45), lineWidth: 0.6))
        .disabled(working != nil)
    }

    private func action(_ title: String, _ symbol: String, danger: Bool = false, identifier: String,
                        perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            HStack(spacing: 14) {
                CardIcon(name: symbol, palette: palette, size: 36, variant: danger ? "danger" : nil)
                Text(title).font(.body.weight(.semibold)).foregroundStyle(danger ? palette.danger : palette.ink)
                Spacer()
                if working != nil && title == "Show code" { ProgressView() }
                else { Image(systemName: "chevron.forward").font(.footnote.weight(.bold)).foregroundStyle(palette.muted) }
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 60)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
    }

    private func renaming(_ entry: AuthEntry) -> some View {
        let clean = name.trimmed
        return VStack(alignment: .leading, spacing: 12) {
            TextField("Name", text: $name)
                .font(.title3.weight(.semibold))
                .padding(16)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).strokeBorder(palette.accent.opacity(naming ? 0.8 : 0), lineWidth: 2))
                .focused($naming)
                .submitLabel(.done)
                .onSubmit { save(entry, clean) }
                .accessibilityIdentifier("authenticator-rename-field")
            if entry.vault != nil {
                Text("The new name is saved in your Vault too, so you'll confirm with \(DeviceUnlock.name).")
                    .font(.footnote).foregroundStyle(palette.muted)
            }
            HStack(spacing: 10) {
                Button("Cancel") { stage = .overview }
                    .buttonStyle(AuthPillStyle(fill: palette.accentSurface, ink: palette.onContainer))
                Button { save(entry, clean) } label: {
                    if working != nil { ProgressView().tint(palette.onAccent) } else { Text("Save name") }
                }
                .buttonStyle(AuthPillStyle(fill: palette.accent, ink: palette.onAccent))
                .disabled(clean.isEmpty || clean == entry.title)
            }
            .disabled(working != nil)
        }
    }

    private func removing(_ entry: AuthEntry) -> some View {
        VStack(spacing: 14) {
            ZStack {
                Cookie().fill(palette.danger.opacity(0.14))
                Image(systemName: "trash").font(.system(size: 28, weight: .semibold)).foregroundStyle(palette.danger)
            }
            .frame(width: 76, height: 76)
            .accessibilityHidden(true)
            Text("Remove \(entry.title)?").font(.title3.bold()).multilineTextAlignment(.center)
            Text(removal(entry)).font(.subheadline).foregroundStyle(palette.muted).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            VStack(spacing: 10) {
                Button {
                    run("Removing", failure: "Couldn't remove this account. Check your connection and try again.") {
                        try await store.remove(entry, model: model)
                        done += 1
                        dismiss()
                    }
                } label: {
                    if working != nil { ProgressView().tint(palette.dark ? Color.black : Color.white) } else { Text("Remove account") }
                }
                .buttonStyle(AuthPillStyle(fill: palette.danger, ink: palette.dark ? Color.black : Color.white))
                .accessibilityIdentifier("authenticator-remove-confirm")
                Button("Keep it") { stage = .overview }
                    .buttonStyle(AuthPillStyle(fill: palette.accentSurface, ink: palette.onContainer))
            }
            .disabled(working != nil)
            .padding(.top, 4)
        }
        .padding(20)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(palette.danger.opacity(0.35), lineWidth: 1))
    }

    private func removal(_ entry: AuthEntry) -> String {
        let place = entry.local != nil && entry.vault != nil ? "from this iPhone and from your Vault"
            : entry.vault != nil ? "from your Vault on every device" : "from this iPhone"
        var text = "Its codes will be deleted \(place). Make sure you can still sign in to \(entry.brand) another way, or turn off two-factor sign-in there first."
        if entry.vault != nil { text += " You'll confirm with \(DeviceUnlock.name)." }
        return text
    }

    private func save(_ entry: AuthEntry, _ clean: String) {
        guard !clean.isEmpty, clean != entry.title else { return }
        run("Saving", failure: "Couldn't rename this account. Check your connection and try again.") {
            try await store.rename(entry, to: clean, model: model)
            done += 1
            dismiss()
        }
    }

    private func run(_ label: String, failure: String, _ work: @escaping @MainActor () async throws -> Void) {
        guard working == nil else { return }
        working = label
        problem = nil
        job = Task {
            defer { working = nil }
            do { try await work() }
            catch is CancellationError {}
            catch { problem = AuthFeedback.message(error, fallback: failure) }
        }
    }
}

enum AuthFeedback {
    static func message(_ error: Error, fallback: String) -> String {
        let reason = error as NSError
        if reason.domain == LAError.errorDomain,
           [LAError.userCancel.rawValue, LAError.systemCancel.rawValue, LAError.appCancel.rawValue].contains(reason.code) {
            let who = DeviceUnlock.name
            return who.prefix(1).uppercased() + String(who.dropFirst()) + " was cancelled. Try again when you're ready."
        }
        if let wire = error as? WireError {
            switch wire {
            case .rejected(let text): return text
            case .disconnected: return "Connect to your node, then try again."
            default: break
            }
        }
        return fallback
    }
}

// MARK: - Settings

struct AuthenticatorSettingsSheet: View {
    @ObservedObject var store: AuthenticatorStore
    @ObservedObject var model: ChatModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @AppStorage(AuthenticatorStore.lockKey, store: Look.store) private var requireUnlock = false
    @State private var checking = false
    @State private var problem: String?

    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle(isOn: Binding(get: { requireUnlock }, set: { setLock($0) })) {
                        Label("Require \(DeviceUnlock.name)", systemImage: DeviceUnlock.symbol)
                    }
                    .tint(palette.accent)
                    .disabled(checking)
                    .accessibilityIdentifier("authenticator-lock-toggle")
                    if let problem {
                        Label(problem, systemImage: "exclamationmark.circle").font(.footnote).foregroundStyle(palette.danger)
                    }
                } footer: {
                    Text(requireUnlock
                         ? "Authenticator asks for \(DeviceUnlock.name) when you open it and when you come back to it."
                         : "Authenticator opens straight to your codes. Turn this on to ask for \(DeviceUnlock.name) first.")
                }
                .listRowBackground(palette.surface)

                Section {
                    LabeledContent("Vault", value: vaultText)
                    LabeledContent("Saved on this iPhone", value: String(store.saved.count))
                    if store.pending > 0 {
                        LabeledContent("Waiting to save to Vault", value: String(store.pending))
                    }
                    Button {
                        Task { await store.refresh(model) }
                    } label: {
                        HStack {
                            Label("Sync now", systemImage: "arrow.triangle.2.circlepath")
                            Spacer()
                            if store.syncing || store.status == .loading { ProgressView() }
                        }
                    }
                    .disabled(!model.online || store.syncing)
                } header: {
                    Text("Sync")
                } footer: {
                    Text("Accounts you add here are kept in this iPhone's Keychain and copied to your node's Vault, so your other devices can show them too.")
                }
                .listRowBackground(palette.surface)

                Section {
                    Text("Codes use the time-based one-time password standard (TOTP) that every authenticator app uses, so accounts saved on this iPhone keep working offline.")
                    Text("Vault codes come from your paired node and refresh while you're connected. Copied codes stay on this iPhone and clear from the clipboard when they expire.")
                    LabeledContent("Version", value: version)
                } header: {
                    Text("About")
                }
                .font(.subheadline)
                .listRowBackground(palette.surface)
            }
            .scrollContentBackground(.hidden)
            .background(palette.canvas)
            .navigationTitle("Authenticator settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.canvas)
    }

    private var vaultText: String {
        switch store.status {
        case .live: return "Up to date"
        case .loading: return "Checking"
        case .offline: return "Offline"
        case .outdated: return "Update your node"
        case .failed: return "Couldn't reach"
        case .idle: return model.online ? "Checking" : "Offline"
        }
    }

    private var version: String {
        let info = Bundle.main.infoDictionary ?? [:]
        let short = info["CFBundleShortVersionString"] as? String ?? "1.0"
        let build = info["CFBundleVersion"] as? String ?? ""
        return build.isEmpty ? short : short + " (" + build + ")"
    }

    private func setLock(_ on: Bool) {
        problem = nil
        guard on else { requireUnlock = false; return }
        guard DeviceUnlock.available else {
            problem = "Set a passcode on this iPhone first, then turn this on."
            return
        }
        checking = true
        Task {
            let ok = await DeviceUnlock.verify("Turn on the Authenticator lock")
            checking = false
            if ok {
                requireUnlock = true
                CodesStore.clear()
                WidgetCenter.shared.reloadAllTimelines()
            } else { problem = "That didn't confirm, so the lock is still off." }
        }
    }
}

// MARK: - Shared pieces

/// Shown while a first-time Authenticator enrollment waits for approval on another device.
struct AuthSetupCode: View {
    let code: String
    let palette: Palette

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("Approve this iPhone", systemImage: "checkmark.shield.fill")
                .font(.headline).foregroundStyle(palette.onContainer)
            Text(code)
                .font(.system(.largeTitle, design: .rounded).weight(.bold).monospacedDigit())
                .foregroundStyle(palette.accent)
                .accessibilityLabel("Setup code " + code)
            Text("Open Agent on another linked device and approve the request showing this code. This iPhone can't approve itself.")
                .font(.subheadline).foregroundStyle(palette.muted)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 8) {
                ProgressView()
                Text("Waiting for approval").font(.subheadline.weight(.semibold)).foregroundStyle(palette.muted)
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(palette.accentSurface.opacity(0.7), in: RoundedRectangle(cornerRadius: 24, style: .continuous))
    }
}

/// A one-line status or problem, tinted by what it means.
struct AuthNote: View {
    let text: String
    let symbol: String
    let tone: Color
    let palette: Palette
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Image(systemName: symbol).foregroundStyle(tone)
            Text(text).font(.subheadline).foregroundStyle(palette.ink)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(tone)
                    .frame(minHeight: 44)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .background(tone.opacity(0.12), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    /// "024891" → "024 891"; longer codes split in the middle, the longer half first.
    var grouped: String {
        guard count > 4 else { return self }
        let cut = (count + 1) / 2
        return String(prefix(cut)) + " " + String(dropFirst(cut))
    }
}
