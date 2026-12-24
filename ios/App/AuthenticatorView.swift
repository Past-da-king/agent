import AgentProtocol
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The Authenticator: opens straight to live codes from this iPhone and the Vault, refreshes
/// behind the scenes, and only asks for Face ID when the user turned the lock on.
struct AuthenticatorView: View {
    @ObservedObject var model: ChatModel
    @ObservedObject private var store = AuthenticatorStore.shared
    @Environment(\.scenePhase) private var phase
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var quiet
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @AppStorage(AuthenticatorStore.lockKey, store: Look.store) private var requireUnlock = false
    @State private var query = ""
    @State private var sheet: AuthSheet?
    @State private var copied: Copied?
    @State private var copies = 0
    @State private var locked: Bool
    @State private var unlocking = false
    @State private var cameBack = false
    @State private var problem: String?
    @State private var revealing: String?
    @State private var job: Task<Void, Never>?
    @ObservedObject private var logins = LoginsStore.shared
    @State private var tab: AuthTab = .codes
    @State private var copyingLogin: String?

    enum AuthTab: String, CaseIterable, Identifiable {
        case codes = "Codes", passwords = "Passwords"
        var id: String { rawValue }
        var symbol: String { self == .codes ? "number.square.fill" : "key.horizontal.fill" }
    }

    private struct Copied: Equatable {
        let id: String
        let title: String
        let seconds: Int
        var line: String? = nil
    }

    private enum AuthSheet: Identifiable {
        case add(AddStep), manage(String), settings, login(String)
        var id: String {
            switch self {
            case .login(let id): "login-" + id
            case .add(let step): "add-\(step)"
            case .manage(let entry): "manage-" + entry
            case .settings: "settings"
            }
        }
    }

    #if DEBUG
    private static let previewLock = ProcessInfo.processInfo.arguments.contains("--preview-auth-locked")
    #else
    private static let previewLock = false
    #endif

    init(model: ChatModel) {
        _model = ObservedObject(wrappedValue: model)
        _locked = State(initialValue: Look.store.bool(forKey: AuthenticatorStore.lockKey) || Self.previewLock)
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if args.contains(where: { $0.hasPrefix("--preview-passwords") || $0.hasPrefix("--preview-login") }) { _tab = State(initialValue: .passwords) }
        #endif
    }

    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
    private var lockOn: Bool { requireUnlock || Self.previewLock }
    private var shielded: Bool { lockOn && locked }
    private var loopKey: String {
        "\(phase == .active)-\(shielded)-\(model.online)-\(model.link?.fingerprint ?? "")"
    }

    var body: some View {
        let entries = store.entries
        let term = query.trimmed
        let shown = term.isEmpty ? entries : entries.filter { $0.matches(term) }
        ZStack(alignment: .bottom) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(spacing: 12) {
                      if tab == .passwords {
                        if let problem {
                            AuthNote(text: problem, symbol: "exclamationmark.circle.fill", tone: palette.danger, palette: palette,
                                     actionTitle: "Dismiss") { self.problem = nil }
                        }
                        PasswordsList(model: model, store: logins, palette: palette, term: term,
                                      open: { sheet = .login($0.id) }, copyPassword: copyPassword, busy: copyingLogin)
                      } else {
                        notes
                        if entries.isEmpty {
                            if store.status == .loading { loading } else {
                                AuthEmptyState(palette: palette, scan: { sheet = .add(.scan) }, manual: { sheet = .add(.manual) })
                            }
                        } else if shown.isEmpty {
                            AuthSearchEmpty(palette: palette, term: term)
                        }
                        ForEach(shown) { entry in card(entry) }
                      }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 120)
                    .animation(quiet ? nil : .spring(duration: 0.5, bounce: 0.25), value: shown.map(\.id))
                    .animation(quiet ? nil : .snappy, value: problem)
                }
                .scrollDismissesKeyboard(.immediately)
                .safeAreaInset(edge: .top, spacing: 0) { switcher }
                .refreshable { if tab == .codes { await store.refresh(model) } else { await logins.refresh(model) } }
                .onChange(of: store.fresh) { old, now in
                    guard let added = now.subtracting(old).first else { return }
                    withAnimation(quiet ? nil : .spring(duration: 0.6)) { proxy.scrollTo(added, anchor: .center) }
                }
            }
            if let copied {
                toast(copied)
            } else if tab == .codes && !entries.isEmpty && !shielded {
                fab
            }
            if let code = store.setupCode, sheet == nil {
                AuthSetupCode(code: code, palette: palette)
                    .shadow(color: .black.opacity(0.12), radius: 18, y: 6)
                    .padding(16)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(quiet ? nil : .spring(duration: 0.45, bounce: 0.3), value: copied)
        .background(palette.canvas.ignoresSafeArea())
        .overlay {
            if shielded { lockCover }
        }
        .navigationTitle("Authenticator")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, prompt: tab == .codes ? "Search codes" : "Search passwords")
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { sheet = .settings } label: { Image(systemName: "gearshape").foregroundStyle(palette.ink) }
                    .accessibilityLabel("Authenticator settings")
                    .accessibilityIdentifier("authenticator-settings")
                Button { sheet = .add(.choose) } label: { Image(systemName: "plus").foregroundStyle(palette.ink) }
                    .accessibilityLabel("Add account")
                    .accessibilityIdentifier("authenticator-add")
            }
        }

        .disabled(unlocking)
        .sheet(item: $sheet) { item in
            switch item {
            case .add(let step): AuthenticatorAddFlow(store: store, model: model, start: step)
            case .manage(let entry): AuthenticatorManageSheet(store: store, model: model, entryID: entry)
            case .settings: AuthenticatorSettingsSheet(store: store, model: model)
            case .login(let id):
                if let login = logins.logins.first(where: { $0.id == id }) {
                    LoginSheet(login: login, model: model, store: logins, palette: palette)
                }
            }
        }
        .sensoryFeedback(.success, trigger: copies)
        .task { await opened() }
        .task(id: loopKey) { await refreshLoop() }
        .task(id: "\(tab)-\(model.online)-\(shielded)") { if tab == .passwords && !shielded { await logins.refresh(model) } }
        .tint(palette.accent)
        .onChange(of: phase) { _, now in phaseChanged(now) }
        .onDisappear {
            job?.cancel()
            store.forgetRevealed()
            logins.forget()
        }
    }

    // MARK: Pieces

    @ViewBuilder private var notes: some View {
        if let problem {
            AuthNote(text: problem, symbol: "exclamationmark.circle.fill", tone: palette.danger, palette: palette,
                     actionTitle: "Dismiss") { self.problem = nil }
                .transition(.move(edge: .top).combined(with: .opacity))
        }
        if !store.vault.isEmpty || store.pending > 0 {
            switch store.status {
            case .offline:
                AuthNote(text: "You're offline. Codes saved on this iPhone still work.", symbol: "wifi.slash",
                         tone: palette.muted, palette: palette)
            case .outdated:
                AuthNote(text: "Update your node to see Vault codes here.", symbol: "arrow.up.circle.fill",
                         tone: palette.colorForReview, palette: palette)
            case .failed:
                AuthNote(text: "Couldn't reach your Vault. Trying again shortly.", symbol: "arrow.clockwise.circle.fill",
                         tone: palette.colorForReview, palette: palette)
            default:
                EmptyView()
            }
        }
    }

    private var loading: some View {
        VStack(spacing: 12) {
            ForEach(0..<3, id: \.self) { index in
                RoundedRectangle(cornerRadius: 28, style: .continuous)
                    .fill(palette.inset)
                    .frame(height: 132)
                    .opacity(1 - Double(index) * 0.25)
            }
            Text("Getting your codes").font(.subheadline).foregroundStyle(palette.muted)
        }
        .accessibilityElement(children: .combine)
    }

    private func card(_ entry: AuthEntry) -> some View {
        AuthCodeCard(entry: entry, revealed: store.revealed[entry.id], palette: palette,
                     hidden: phase != .active || shielded, copied: copied?.id == entry.id,
                     fresh: store.fresh.contains(entry.id), revealing: revealing == entry.id, waiting: waiting,
                     copy: { copy(entry, $0) }, reveal: { reveal(entry) }, manage: { sheet = .manage(entry.id) })
            .contextMenu {
                Button("Manage account", systemImage: "slider.horizontal.3") { sheet = .manage(entry.id) }
            }
            .transition(quiet ? .opacity : .scale(scale: 0.9).combined(with: .opacity))
    }

    private var switcher: some View {
        Picker("Show", selection: $tab.animation(quiet ? nil : .snappy)) {
            ForEach(AuthTab.allCases) { item in
                Label(item.rawValue, systemImage: item.symbol).tag(item)
            }
        }
        .pickerStyle(.segmented)
        .controlSize(.large)
        .accessibilityIdentifier("authenticator-tabs")
        .padding(.horizontal, 16)
        .padding(.top, 4)
        .padding(.bottom, 8)
        .background(palette.canvas)
        .disabled(shielded)
    }

    private func copyPassword(_ login: LoginEntry) {
        guard copyingLogin == nil else { return }
        copyingLogin = login.id
        problem = nil
        job = Task {
            defer { copyingLogin = nil }
            do {
                let value = try await logins.password(for: login, model: model)
                SecretClipboard.copy(value)
                copied = Copied(id: login.id, title: login.title, seconds: 30, line: "\(login.title) password, clears in 30 seconds")
                copies += 1
                AccessibilityNotification.Announcement("Copied").post()
                let token = copies
                try? await Task.sleep(for: .seconds(2.4))
                if copies == token { copied = nil }
            } catch is CancellationError {
            } catch {
                problem = AuthFeedback.message(error, fallback: "Couldn't get the \(login.title) password. Try again.")
            }
        }
    }

    private var waiting: String {
        switch store.status {
        case .offline: "Reconnect to your node to show this code"
        case .outdated: "Update your node to show this code"
        case .failed: "Couldn't reach your Vault"
        default: "Refreshing"
        }
    }

    private var fab: some View {
        Button { sheet = .add(.choose) } label: {
            Image(systemName: "plus").font(.system(size: 26, weight: .semibold))
        }
        .buttonStyle(FloatingAddStyle(palette: palette))
        .accessibilityLabel("Add account")
        .accessibilityIdentifier("authenticator-add-floating")
        .frame(maxWidth: .infinity, alignment: .trailing)
        .padding(.trailing, 20)
        .padding(.bottom, 20)
        .transition(quiet ? .opacity : .scale(scale: 0.5).combined(with: .opacity))
    }

    private func toast(_ copied: Copied) -> some View {
        let unit = copied.seconds == 1 ? "second" : "seconds"
        return HStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill").font(.title2).foregroundStyle(palette.accent)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text("Copied").font(.headline).foregroundStyle(palette.ink)
                Text(copied.line ?? "\(copied.title) code, good for \(copied.seconds) more \(unit)")
                    .font(.footnote).foregroundStyle(palette.muted)
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 22)
        .padding(.vertical, 12)
        .background(.regularMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(palette.line.opacity(0.4), lineWidth: 0.6))
        .shadow(color: .black.opacity(0.14), radius: 18, y: 6)
        .padding(.horizontal, 20)
        .padding(.bottom, 24)
        .transition(quiet ? .opacity : .move(edge: .bottom).combined(with: .scale(scale: 0.8)).combined(with: .opacity))
    }

    private var lockCover: some View {
        VStack(spacing: 18) {
            ZStack {
                Cookie().fill(palette.accentSurface)
                    .rotationEffect(.degrees(unlocking && !quiet ? 40 : 0))
                    .animation(quiet ? nil : .spring(duration: 0.9, bounce: 0.4), value: unlocking)
                Image(systemName: DeviceUnlock.symbol)
                    .font(.system(size: 46, weight: .medium))
                    .foregroundStyle(palette.onContainer)
            }
            .frame(width: 120, height: 120)
            .accessibilityHidden(true)
            Text("Authenticator is locked").font(.title2.bold()).foregroundStyle(palette.ink)
            Text("Unlock with \(DeviceUnlock.name) to see your codes.")
                .foregroundStyle(palette.muted).multilineTextAlignment(.center)
            Button { Task { await unlock() } } label: {
                Label("Unlock", systemImage: DeviceUnlock.symbol)
            }
            .buttonStyle(AuthPillStyle(fill: palette.accent, ink: palette.onAccent))
            .frame(maxWidth: 260)
            .disabled(unlocking)
            .accessibilityIdentifier("authenticator-unlock")
            .padding(.top, 6)
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(palette.canvas.ignoresSafeArea())
        .transition(.opacity)
    }

    // MARK: Behaviour

    private func opened() async {
        store.attach(model)
        #if DEBUG
        if model.fixture {
            await logins.refresh(model)
            previewSheet()
            return
        }
        #endif
        if shielded { await unlock() }
    }

    private func refreshLoop() async {
        guard phase == .active, !shielded else { return }
        while !Task.isCancelled {
            await store.refresh(model)
            let wait = min(max(store.nextRefresh.timeIntervalSinceNow, 2), 60)
            try? await Task.sleep(for: .seconds(wait))
        }
    }

    private func phaseChanged(_ now: ScenePhase) {
        switch now {
        case .background:
            store.forgetRevealed()
            copied = nil
            cameBack = true
            if lockOn {
                locked = true
                sheet = nil
            }
        case .active:
            // Only re-prompt after a real trip to the background, so cancelling Face ID doesn't loop.
            if cameBack && shielded { Task { await unlock() } }
            cameBack = false
        default:
            break
        }
    }

    private func unlock() async {
        guard !unlocking else { return }
        unlocking = true
        let ok = await DeviceUnlock.verify("Unlock Authenticator")
        unlocking = false
        if ok { withAnimation(quiet ? nil : .spring(duration: 0.5, bounce: 0.2)) { locked = false } }
    }

    private func copy(_ entry: AuthEntry, _ live: LiveCode) {
        // Local-only, and gone from the clipboard soon after the code stops working.
        UIPasteboard.general.setItems([[UTType.plainText.identifier: live.code]], options: [
            .localOnly: true, .expirationDate: max(live.ends, Date().addingTimeInterval(10))
        ])
        let seconds = max(1, Int(live.ends.timeIntervalSinceNow.rounded(.down)))
        copied = Copied(id: entry.id, title: entry.title, seconds: seconds)
        copies += 1
        AccessibilityNotification.Announcement("Copied").post()
        let token = copies
        Task {
            try? await Task.sleep(for: .seconds(2.4))
            if copies == token { copied = nil }
        }
    }

    private func reveal(_ entry: AuthEntry) {
        guard revealing == nil else { return }
        revealing = entry.id
        problem = nil
        job = Task {
            defer { revealing = nil }
            do { try await store.reveal(entry, model: model) }
            catch is CancellationError {}
            catch { problem = AuthFeedback.message(error, fallback: "Couldn't show the \(entry.title) code. Try again.") }
        }
    }

    #if DEBUG
    /// Screenshot hooks for CI: `--ui-fixture --area-authenticator --preview-auth-<state>`.
    private func previewSheet() {
        let args = ProcessInfo.processInfo.arguments
        if args.contains("--preview-auth-add") { sheet = .add(.choose) }
        else if args.contains("--preview-auth-scan") { sheet = .add(.scan) }
        else if args.contains("--preview-auth-manual") { sheet = .add(.manual) }
        else if args.contains("--preview-auth-manage") { sheet = .manage("example-github") }
        else if args.contains("--preview-auth-settings") { sheet = .settings }
        else if args.contains("--preview-login-sheet") || args.contains("--preview-login-shown") { sheet = .login("demo-github") }
    }
    #endif
}

// MARK: - Card

private struct AuthCodeCard: View {
    let entry: AuthEntry
    let revealed: AuthenticatorCode?
    let palette: Palette
    let hidden: Bool
    let copied: Bool
    let fresh: Bool
    let revealing: Bool
    let waiting: String
    let copy: (LiveCode) -> Void
    let reveal: () -> Void
    let manage: () -> Void
    @ScaledMetric(relativeTo: .largeTitle) private var digits: CGFloat = 40
    @Environment(\.accessibilityReduceMotion) private var quiet

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            face(context.date)
        }
    }

    private func face(_ now: Date) -> some View {
        let live = hidden ? nil : entry.live(at: now, revealed: revealed)
        let left = live.map { max(0, $0.ends.timeIntervalSince(now)) } ?? 0
        let urgent = live != nil && left <= 5.5
        return Button {
            if let live { copy(live) } else if entry.needsProof && !revealing && !hidden { reveal() }
        } label: {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 12) {
                    BrandIcon(appName: entry.brand, size: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(entry.title).font(.headline).foregroundStyle(palette.ink).lineLimit(1)
                        if !entry.subtitle.isEmpty {
                            Text(entry.subtitle).font(.subheadline).foregroundStyle(palette.muted).lineLimit(1)
                        }
                    }
                    Spacer(minLength: 56)
                }
                HStack(alignment: .center, spacing: 12) {
                    code(live)
                    Spacer(minLength: 0)
                    trailing(live, left: left, urgent: urgent)
                }
            }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                RoundedRectangle(cornerRadius: 28, style: .continuous)
                    .fill(copied ? palette.accentSurface : palette.surface)
                    .overlay {
                        RoundedRectangle(cornerRadius: 28, style: .continuous)
                            .strokeBorder(fresh ? palette.accent : palette.line.opacity(0.45), lineWidth: fresh ? 2 : 0.6)
                    }
            }
            .contentShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        }
        .buttonStyle(ShapeShiftStyle(radius: 28))
        .accessibilityLabel(spoken(live, left: left))
        .accessibilityHint(live != nil ? "Copies the code" : entry.needsProof ? "Shows the code after \(DeviceUnlock.name)" : "")
        .accessibilityIdentifier("authenticator-account-" + entry.id)
        .overlay(alignment: .topTrailing) {
            Button(action: manage) {
                Image(systemName: "ellipsis")
                    .font(.body.weight(.bold))
                    .foregroundStyle(palette.muted)
                    .frame(width: 44, height: 44)
                    .background(palette.inset, in: Circle())
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .padding(12)
            .accessibilityLabel("Manage \(entry.title)")
            .accessibilityIdentifier("authenticator-manage-" + entry.id)
        }
        .animation(quiet ? nil : .spring(duration: 0.4, bounce: 0.35), value: copied)
        .animation(quiet ? nil : .easeInOut(duration: 0.6), value: fresh)
    }

    @ViewBuilder private func code(_ live: LiveCode?) -> some View {
        if let live {
            let cut = (live.code.count + 1) / 2
            HStack(spacing: digits * 0.32) {
                Text(String(live.code.prefix(cut)))
                Text(String(live.code.dropFirst(cut)))
            }
            .font(.system(size: digits, weight: .bold, design: .rounded).monospacedDigit())
            .tracking(digits * 0.03)
            .foregroundStyle(copied ? palette.onContainer : palette.ink)
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .contentTransition(quiet ? .identity : .numericText())
            .animation(quiet ? nil : .snappy(duration: 0.45), value: live.code)
            .privacySensitive()
        } else if entry.needsProof && !hidden {
            HStack(spacing: 12) {
                Text("••• •••")
                    .font(.system(size: digits * 0.8, weight: .bold, design: .rounded))
                    .foregroundStyle(palette.muted.opacity(0.45))
                HStack(spacing: 6) {
                    if revealing { ProgressView().tint(palette.onAccent).controlSize(.small) }
                    else { Image(systemName: DeviceUnlock.symbol) }
                    Text(revealing ? "Unlocking" : "Show code")
                }
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 14)
                .frame(minHeight: 36)
                .foregroundStyle(palette.onAccent)
                .background(palette.accent, in: Capsule())
            }
        } else {
            VStack(alignment: .leading, spacing: 2) {
                Text("––– –––")
                    .font(.system(size: digits, weight: .bold, design: .rounded))
                    .foregroundStyle(palette.muted.opacity(0.3))
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                if !hidden {
                    Text(waiting).font(.footnote).foregroundStyle(palette.muted)
                }
            }
        }
    }

    @ViewBuilder private func trailing(_ live: LiveCode?, left: Double, urgent: Bool) -> some View {
        if copied {
            Image(systemName: "checkmark")
                .font(.title3.weight(.bold))
                .foregroundStyle(palette.onAccent)
                .frame(width: 48, height: 48)
                .background(palette.accent, in: Circle())
                .transition(quiet ? .opacity : .scale(scale: 0.4).combined(with: .opacity))
                .accessibilityHidden(true)
        } else if let live {
            CountdownRing(left: left, period: live.period,
                          tint: urgent ? palette.colorForReview : palette.accent, track: palette.line.opacity(0.5))
                .transition(.opacity)
        }
    }

    private func spoken(_ live: LiveCode?, left: Double) -> String {
        var parts = [entry.title]
        if !entry.subtitle.isEmpty { parts.append(entry.subtitle) }
        if let live {
            parts.append("Code " + live.code.map(String.init).joined(separator: " "))
            parts.append("\(Int(left.rounded(.up))) seconds left")
        } else if entry.needsProof {
            parts.append("Code locked")
        } else if !hidden {
            parts.append(waiting)
        }
        return parts.joined(separator: ", ")
    }
}

/// Seconds left, as a ring that drains smoothly and turns amber for the last five.
private struct CountdownRing: View {
    let left: Double
    let period: Int
    let tint: Color
    let track: Color
    @Environment(\.accessibilityReduceMotion) private var quiet

    var body: some View {
        let length = Double(max(1, period))
        // Aim for where the ring will be at the next tick, then glide there over that second.
        let target = max(0, left - 1) / length
        let restarted = left > length - 1
        ZStack {
            Circle().stroke(track, lineWidth: 4)
            Circle()
                .trim(from: 0, to: target)
                .stroke(tint, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(restarted || quiet ? nil : .linear(duration: 1), value: target)
            Text(String(Int(left.rounded(.up))))
                .font(.system(.footnote, design: .rounded).weight(.bold).monospacedDigit())
                .foregroundStyle(tint)
                .contentTransition(quiet ? .identity : .numericText(countsDown: true))
        }
        .frame(width: 48, height: 48)
        .animation(quiet ? nil : .easeInOut(duration: 0.35), value: tint)
        .accessibilityHidden(true)
    }
}

/// The floating add button: a soft square that rounds into a circle under the finger.
private struct FloatingAddStyle: ButtonStyle {
    let palette: Palette
    @Environment(\.accessibilityReduceMotion) private var quiet

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(palette.onAccent)
            .frame(width: 64, height: 64)
            .background(palette.accent, in: RoundedRectangle(cornerRadius: configuration.isPressed ? 32 : 22, style: .continuous))
            .shadow(color: palette.accent.opacity(0.35), radius: 14, y: 6)
            .scaleEffect(configuration.isPressed && !quiet ? 0.94 : 1)
            .animation(quiet ? nil : .spring(duration: 0.3, bounce: 0.5), value: configuration.isPressed)
    }
}

private struct AuthEmptyState: View {
    let palette: Palette
    let scan: () -> Void
    let manual: () -> Void
    @Environment(\.accessibilityReduceMotion) private var quiet
    @State private var shown = false

    var body: some View {
        VStack(spacing: 18) {
            ZStack {
                Cookie().fill(palette.accentSurface)
                    .rotationEffect(.degrees(shown || quiet ? 0 : -60))
                Image(systemName: "qrcode.viewfinder")
                    .font(.system(size: 50, weight: .medium))
                    .foregroundStyle(palette.onContainer)
            }
            .frame(width: 132, height: 132)
            .scaleEffect(shown || quiet ? 1 : 0.5)
            .accessibilityHidden(true)
            VStack(spacing: 8) {
                Text("Add your first account")
                    .font(.title2.bold()).foregroundStyle(palette.ink)
                Text("When a site asks you to set up an authenticator app, scan its QR code here. Your codes show on this screen and work offline.")
                    .foregroundStyle(palette.muted)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            VStack(spacing: 10) {
                Button(action: scan) { Label("Scan QR code", systemImage: "qrcode.viewfinder") }
                    .buttonStyle(AuthPillStyle(fill: palette.accent, ink: palette.onAccent))
                    .accessibilityIdentifier("authenticator-empty-scan")
                Button(action: manual) { Label("Enter a setup key", systemImage: "keyboard") }
                    .buttonStyle(AuthPillStyle(fill: palette.accentSurface, ink: palette.onContainer))
                    .accessibilityIdentifier("authenticator-empty-manual")
            }
            .padding(.top, 6)
            Text("Moving from Google Authenticator? Export your accounts there, then scan the export QR code here.")
                .font(.footnote)
                .foregroundStyle(palette.muted)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.horizontal, 12)
        .padding(.top, 40)
        .onAppear {
            withAnimation(quiet ? nil : .spring(duration: 0.8, bounce: 0.45)) { shown = true }
        }
    }
}

struct AuthSearchEmpty: View {
    let palette: Palette
    let term: String
    var body: some View {
        VStack(spacing: 12) {
            ZStack {
                Circle().fill(palette.quiet)
                Image(systemName: "magnifyingglass").font(.title2.weight(.semibold)).foregroundStyle(palette.muted)
            }
            .frame(width: 56, height: 56)
            .accessibilityHidden(true)
            Text(term.trimmed.isEmpty ? "No accounts yet" : "No matches for “\(term.trimmed)”")
                .font(.headline).foregroundStyle(palette.ink).multilineTextAlignment(.center)
            Text(term.trimmed.isEmpty ? "Add an account to see its codes here." : "Try the account name or issuer.")
                .font(.subheadline).foregroundStyle(palette.muted).multilineTextAlignment(.center)
        }
        .padding(.horizontal, 28).padding(.top, 48)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("auth-search-empty")
    }
}
