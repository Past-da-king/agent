import AgentProtocol
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// One saved login as `vault.login.list` returns it: names only, never a password.
struct LoginEntry: Identifiable, Equatable {
    let id: String
    let name: String
    let host: String
    let username: String
    let hasPassword: Bool
    let hasCode: Bool
    let locked: Bool

    init?(_ row: [String: Any]) {
        guard let id = row["id"] as? String, !id.isEmpty, let name = row["name"] as? String else { return nil }
        self.id = id
        self.name = name
        host = row["host"] as? String ?? ""
        username = row["username"] as? String ?? ""
        hasPassword = row["hasPassword"] as? Bool ?? true
        hasCode = row["hasTotp"] as? Bool ?? false
        locked = row["locked"] as? Bool ?? false
    }

    init(id: String, name: String, host: String, username: String, hasPassword: Bool = true, hasCode: Bool = false, locked: Bool = false) {
        self.id = id; self.name = name; self.host = host; self.username = username
        self.hasPassword = hasPassword; self.hasCode = hasCode; self.locked = locked
    }

    var title: String { name.isEmpty ? (host.isEmpty ? "Login" : host) : name }
    var slug: String {
        let bare = host.replacingOccurrences(of: "www.", with: "")
        return bare.split(separator: ".").first.map(String.init) ?? ""
    }
    var subtitle: String { [username, host].filter { !$0.isEmpty }.joined(separator: " · ") }

    func matches(_ term: String) -> Bool {
        [name, host, username].contains { $0.localizedCaseInsensitiveContains(term) }
    }
}

/// The Passwords list, kept for the session so the tab opens instantly the second time.
@MainActor
final class LoginsStore: ObservableObject {
    static let shared = LoginsStore()
    enum Status: Equatable { case idle, loading, ready, offline, outdated }

    @Published private(set) var logins: [LoginEntry] = []
    @Published private(set) var status: Status = .idle
    /// Passwords shown on screen, by login id. Cleared after 30 seconds and when the screen closes.
    @Published var shown: [String: String] = [:]

    func refresh(_ model: ChatModel) async {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--ui-fixture") {
            logins = ProcessInfo.processInfo.arguments.contains("--preview-passwords-empty") ? [] : Self.samples
            status = .ready
            if ProcessInfo.processInfo.arguments.contains("--preview-login-shown") { shown = ["demo-github": "c0rrect-Horse-battery"] }
            return
        }
        #endif
        guard model.online else { if logins.isEmpty { status = .offline }; return }
        if logins.isEmpty { status = .loading }
        do {
            let reply = try await AuthenticatorClient(model: model).logins()
            logins = ((reply as? [[String: Any]]) ?? []).compactMap(LoginEntry.init)
            status = .ready
        } catch let error as WireError {
            if case .rejected(let text) = error, text.localizedCaseInsensitiveContains("unknown") || text.localizedCaseInsensitiveContains("not available") {
                status = .outdated
            } else if logins.isEmpty { status = .offline }
        } catch {
            if logins.isEmpty { status = .offline }
        }
    }

    func password(for login: LoginEntry, model: ChatModel) async throws -> String {
        if let value = shown[login.id] { return value }
        let value = try await AuthenticatorClient(model: model).revealPassword(login)
        return value
    }

    func forget() { shown = [:] }

    #if DEBUG
    static let samples: [LoginEntry] = [
        LoginEntry(id: "demo-github", name: "GitHub", host: "github.com", username: "ayanda@past9.dev", hasCode: true),
        LoginEntry(id: "demo-hetzner", name: "Hetzner Cloud", host: "console.hetzner.cloud", username: "billing@past9.dev"),
        LoginEntry(id: "demo-capitec", name: "Capitec", host: "capitecbank.co.za", username: "ayanda", locked: true),
        LoginEntry(id: "demo-vercel", name: "Vercel", host: "vercel.com", username: "team@example.com"),
        LoginEntry(id: "demo-wix", name: "Wix", host: "wix.com", username: "owner@example.com"),
        LoginEntry(id: "demo-zernio", name: "Zernio", host: "zernio.com", username: "studio"),
    ]
    #endif
}

enum SecretClipboard {
    /// Local only (no Handoff), and gone from the clipboard after 30 seconds.
    static func copy(_ text: String) {
        UIPasteboard.general.setItems([[UTType.plainText.identifier: text]], options: [
            .localOnly: true, .expirationDate: Date().addingTimeInterval(30)
        ])
    }
}

// MARK: - List

struct PasswordsList: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var store: LoginsStore
    let palette: Palette
    let term: String
    let open: (LoginEntry) -> Void
    let copyPassword: (LoginEntry) -> Void
    let busy: String?
    @Environment(\.accessibilityReduceMotion) private var quiet

    var body: some View {
        let shown = term.isEmpty ? store.logins : store.logins.filter { $0.matches(term) }
        VStack(spacing: 10) {
            switch store.status {
            case .outdated:
                AuthNote(text: "Update your node to see your saved passwords here.", symbol: "arrow.up.circle.fill",
                         tone: palette.colorForReview, palette: palette)
            case .offline where !store.logins.isEmpty:
                AuthNote(text: "You're offline. Showing the list from earlier.", symbol: "wifi.slash", tone: palette.muted, palette: palette)
            default: EmptyView()
            }
            if store.logins.isEmpty {
                switch store.status {
                case .idle, .loading: loading
                case .offline: PasswordsEmpty(palette: palette, offline: true) { Task { await store.refresh(model) } }
                case .outdated: EmptyView()
                case .ready: PasswordsEmpty(palette: palette, offline: false) { Task { await store.refresh(model) } }
                }
            } else if shown.isEmpty {
                ContentUnavailableView.search(text: term).padding(.top, 40)
            } else {
                Text(store.logins.count == 1 ? "1 login · \(DeviceUnlock.name) to show" : "\(store.logins.count) logins · \(DeviceUnlock.name) to show")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(palette.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 6)
                    .padding(.bottom, 2)
                ForEach(shown) { login in
                    LoginRowCard(login: login, palette: palette, busy: busy == login.id,
                                 open: { open(login) }, copy: { copyPassword(login) })
                }
            }
        }
        .animation(quiet ? nil : .spring(duration: 0.45, bounce: 0.2), value: shown.map(\.id))
    }

    private var loading: some View {
        VStack(spacing: 10) {
            ForEach(0..<4, id: \.self) { index in
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .fill(palette.inset)
                    .frame(height: 76)
                    .opacity(1 - Double(index) * 0.2)
            }
            Text("Getting your logins").font(.subheadline).foregroundStyle(palette.muted)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct LoginRowCard: View {
    let login: LoginEntry
    let palette: Palette
    let busy: Bool
    let open: () -> Void
    let copy: () -> Void

    var body: some View {
        HStack(spacing: 14) {
            Button(action: open) {
                HStack(spacing: 14) {
                    BrandIcon(appName: login.title, slug: login.slug, size: 44)
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(login.title).font(.headline).foregroundStyle(palette.ink).lineLimit(1)
                            if login.locked {
                                Image(systemName: "lock.fill").font(.caption).foregroundStyle(palette.muted)
                                    .accessibilityLabel("Locked")
                            }
                            if login.hasCode {
                                Image(systemName: "number.square").font(.caption).foregroundStyle(palette.muted)
                                    .accessibilityLabel("Has a 2FA code")
                            }
                        }
                        if !login.subtitle.isEmpty {
                            Text(login.subtitle).font(.subheadline).foregroundStyle(palette.muted).lineLimit(1).truncationMode(.middle)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("login-" + login.id)
            if login.hasPassword {
                Button(action: copy) {
                    ZStack {
                        Circle().fill(palette.accentSurface)
                        if busy { ProgressView().tint(palette.onContainer).controlSize(.small) }
                        else { Image(systemName: "key.fill").font(.system(size: 17, weight: .semibold)).foregroundStyle(palette.onContainer) }
                    }
                    .frame(width: 46, height: 46)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Copy password for \(login.title)")
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 12)
        .padding(.vertical, 12)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(palette.line.opacity(0.35), lineWidth: 0.5))
    }
}

private struct PasswordsEmpty: View {
    let palette: Palette
    let offline: Bool
    let retry: () -> Void
    @Environment(\.accessibilityReduceMotion) private var quiet
    @State private var shown = false

    var body: some View {
        VStack(spacing: 18) {
            ZStack {
                Cookie().fill(palette.accentSurface)
                    .rotationEffect(.degrees(shown || quiet ? 0 : -60))
                Image(systemName: offline ? "wifi.slash" : "key.horizontal.fill")
                    .font(.system(size: 46, weight: .medium))
                    .foregroundStyle(palette.onContainer)
            }
            .frame(width: 132, height: 132)
            .scaleEffect(shown || quiet ? 1 : 0.5)
            .accessibilityHidden(true)
            VStack(spacing: 8) {
                Text(offline ? "Can't reach your Vault" : "No passwords yet").font(.title2.bold()).foregroundStyle(palette.ink)
                Text(offline ? "Your saved logins show here when your computer is online."
                             : "Logins you or your agents save in the Vault show up here, ready to copy.")
                    .foregroundStyle(palette.muted).multilineTextAlignment(.center)
            }
            Button(action: retry) { Label("Refresh", systemImage: "arrow.clockwise") }
                .buttonStyle(AuthPillStyle(fill: palette.accentSurface, ink: palette.onContainer))
                .frame(maxWidth: 220)
        }
        .padding(.horizontal, 24)
        .padding(.top, 48)
        .onAppear { withAnimation(quiet ? nil : .spring(duration: 0.8, bounce: 0.45)) { shown = true } }
    }
}

// MARK: - Sheet

struct LoginSheet: View {
    let login: LoginEntry
    @ObservedObject var model: ChatModel
    @ObservedObject var store: LoginsStore
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @State private var working = false
    @State private var copied: String?
    @State private var problem: String?
    @State private var copies = 0

    private var password: String? { store.shown[login.id] }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    VStack(spacing: 10) {
                        BrandIcon(appName: login.title, slug: login.slug, size: 64)
                        Text(login.title).font(.title2.bold()).foregroundStyle(palette.ink).multilineTextAlignment(.center)
                        if !login.host.isEmpty { Text(login.host).font(.subheadline).foregroundStyle(palette.muted) }
                    }
                    .padding(.top, 8)

                    VStack(spacing: 0) {
                        field(symbol: "person.fill", label: "Username",
                              value: login.username.isEmpty ? "No username saved" : login.username, mono: false, dim: login.username.isEmpty) {
                            if !login.username.isEmpty { copyButton("user", label: "Copy username") { SecretClipboard.copy(login.username); flash("user") } }
                        }
                        Divider().overlay(palette.line.opacity(0.4)).padding(.leading, 56)
                        field(symbol: "key.fill", label: "Password",
                              value: !login.hasPassword ? "No password saved" : (password ?? "••••••••••"), mono: password != nil, dim: !login.hasPassword) {
                            if login.hasPassword {
                                Button { if password == nil { reveal(then: nil) } else { store.shown[login.id] = nil } } label: {
                                    Image(systemName: password == nil ? "eye" : "eye.slash")
                                        .font(.system(size: 17, weight: .semibold))
                                        .foregroundStyle(palette.muted)
                                        .frame(width: 44, height: 44)
                                }
                                .accessibilityLabel(password == nil ? "Show password" : "Hide password")
                                .disabled(working)
                                copyButton("pass", label: "Copy password") { reveal(then: "copy") }
                            }
                        }
                    }
                    .background(palette.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))

                    if let problem {
                        AuthNote(text: problem, symbol: "exclamationmark.circle.fill", tone: palette.danger, palette: palette)
                    }

                    Label(login.locked ? "Locked in your Vault: confirm on your card phone."
                                       : "\(DeviceUnlock.name) every time. Hides and leaves the clipboard after 30 seconds.",
                          systemImage: login.locked ? "lock.fill" : DeviceUnlock.symbol)
                        .font(.footnote)
                        .foregroundStyle(palette.muted)
                        .multilineTextAlignment(.center)
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 24)
            }
            .background(palette.canvas.ignoresSafeArea())
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }.fontWeight(.semibold)
                }
            }
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .presentationCornerRadius(32)
        .presentationBackground(palette.canvas)
        .sensoryFeedback(.success, trigger: copies)
        .task(id: password) {
            guard password != nil else { return }
            try? await Task.sleep(for: .seconds(30))
            store.shown[login.id] = nil
        }
    }

    private func field<Trailing: View>(symbol: String, label: String, value: String, mono: Bool, dim: Bool,
                                       @ViewBuilder trailing: () -> Trailing) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).font(.system(size: 16, weight: .semibold)).foregroundStyle(palette.accent)
                .frame(width: 30)
            VStack(alignment: .leading, spacing: 2) {
                Text(label).font(.caption.weight(.semibold)).foregroundStyle(palette.muted)
                Text(value)
                    .font(mono ? .body.monospaced() : .body)
                    .foregroundStyle(dim ? palette.muted : palette.ink)
                    .lineLimit(2)
                    .textSelection(.disabled)
                    .privacySensitive()
            }
            Spacer(minLength: 0)
            trailing()
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .padding(.vertical, 10)
        .frame(minHeight: 64)
    }

    private func copyButton(_ which: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            ZStack {
                Circle().fill(copied == which ? palette.accent : palette.accentSurface)
                Image(systemName: copied == which ? "checkmark" : "doc.on.doc")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(copied == which ? palette.onAccent : palette.onContainer)
            }
            .frame(width: 44, height: 44)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .disabled(working)
    }

    private func flash(_ which: String) {
        copies += 1
        withAnimation(.snappy) { copied = which }
        let token = copies
        Task {
            try? await Task.sleep(for: .seconds(1.8))
            if copies == token { withAnimation(.snappy) { copied = nil } }
        }
    }

    private func reveal(then action: String?) {
        guard !working else { return }
        if let password, action == "copy" { SecretClipboard.copy(password); flash("pass"); return }
        working = true
        problem = nil
        Task {
            defer { working = false }
            do {
                let value = try await store.password(for: login, model: model)
                if action == "copy" { SecretClipboard.copy(value); flash("pass") }
                else { withAnimation(.snappy) { store.shown[login.id] = value } }
            } catch is CancellationError {
            } catch {
                problem = AuthFeedback.message(error, fallback: "Couldn't get the \(login.title) password. Try again.")
            }
        }
    }
}
