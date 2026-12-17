import AgentProtocol
import LocalAuthentication
import SwiftUI
import UIKit

struct VaultItemRecord: Identifiable {
    let id: String
    let ref: String
    let name: String
    let kind: String
    let site: String
    let username: String
    let notes: String
    let tags: [String]
    let fields: [String]
    let gated: Bool

    init?(raw: [String: Any]) {
        let id = (raw["id"] as? String) ?? (raw["ref"] as? String) ?? ""
        let ref = (raw["ref"] as? String) ?? id
        let name = (raw["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !id.isEmpty, !name.isEmpty else { return nil }
        self.id = id
        self.ref = ref
        self.name = name
        self.kind = (raw["kind"] as? String) ?? "login"
        let hosts = raw["hosts"] as? [String] ?? []
        self.site = (raw["site"] as? String) ?? hosts.first ?? ""
        self.username = (raw["username"] as? String) ?? ""
        self.notes = (raw["notes"] as? String) ?? ""
        self.tags = raw["tags"] as? [String] ?? []
        let declared = raw["fields"] as? [String] ?? []
        self.fields = declared.isEmpty ? ["password"] : declared
        self.gated = raw["gated"] as? Bool ?? false
    }

    var secretFields: [String] {
        let secretNames = Set(["password", "secret", "token", "key", "apikey", "api_key", "pin", "cvv", "number", "card", "passphrase", "recovery"])
        let filtered = fields.filter { f in
            let lower = f.lowercased()
            return secretNames.contains(lower) || lower.contains("pass") || lower.contains("secret") || lower.contains("token") || lower.contains("key") || lower.contains("pin") || lower.contains("cvv")
        }
        return filtered.isEmpty ? ["password"] : filtered
    }

    var icon: String {
        switch kind.lowercased() {
        case "card", "payment": return "creditcard.fill"
        case "key", "api", "token", "secret": return "key.horizontal.fill"
        case "note", "secure_note": return "doc.text.fill"
        default: return "key.fill"
        }
    }

    #if DEBUG
    static let fixtureItems: [VaultItemRecord] = [
        VaultItemRecord(raw: [
            "id": "v-github", "ref": "github-main", "name": "GitHub Personal", "kind": "login",
            "site": "github.com", "username": "ayanda@impetix.co.za", "notes": "2FA recovery stored in safe.",
            "fields": ["password", "token"], "tags": ["dev", "code"]
        ])!,
        VaultItemRecord(raw: [
            "id": "v-stripe", "ref": "stripe-prod", "name": "Stripe Dashboard", "kind": "login",
            "site": "dashboard.stripe.com", "username": "billing@impetix.co.za",
            "fields": ["password"], "tags": ["finance"]
        ])!,
        VaultItemRecord(raw: [
            "id": "v-openai", "ref": "openai-key", "name": "OpenAI API Key", "kind": "api",
            "site": "platform.openai.com", "username": "impetix-org",
            "fields": ["api_key"], "tags": ["ai"]
        ])!
    ]
    #endif
}

struct VaultView: View {
    @ObservedObject var model: ChatModel
    var onAttach: (() -> Void)? = nil
    var showCloseButton = false
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @Environment(\.dismiss) private var dismiss
    @State private var items: [VaultItemRecord] = []
    @State private var query = ""
    @State private var loading = false
    @State private var problem: String?

    private var filtered: [VaultItemRecord] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return items }
        return items.filter {
            $0.name.localizedCaseInsensitiveContains(q) ||
            $0.site.localizedCaseInsensitiveContains(q) ||
            $0.username.localizedCaseInsensitiveContains(q) ||
            $0.tags.contains { $0.localizedCaseInsensitiveContains(q) }
        }
    }

    var body: some View {
        List {
            if let problem {
                Section {
                    Label(problem, systemImage: "exclamationmark.triangle")
                        .foregroundStyle(.red)
                }
            }
            if !loading && filtered.isEmpty && problem == nil {
                ContentUnavailableView(
                    query.isEmpty ? "No Vault items" : "No matches",
                    systemImage: "key.fill",
                    description: Text(query.isEmpty ? "Items saved in your node Vault appear here." : "Try a different search.")
                )
                .listRowBackground(Color.clear)
            }
            ForEach(filtered) { item in
                NavigationLink {
                    VaultDetailView(item: item, model: model, onAttach: {
                        model.vaultRef = item.ref
                        onAttach?()
                    })
                } label: {
                    HStack(spacing: 12) {
                        if !item.site.isEmpty {
                            BrandIcon(appName: item.name, slug: item.site, size: 36)
                        } else {
                            Image(systemName: item.icon)
                                .font(.body.weight(.semibold))
                                .foregroundStyle(Color.accentColor)
                                .frame(width: 36, height: 36)
                                .background(Color.accentColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 10))
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.name).font(.body.weight(.medium))
                            if !item.username.isEmpty {
                                Text(item.username).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            } else if !item.site.isEmpty {
                                Text(item.site).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }
                    }
                    .padding(.vertical, 3)
                }
                .accessibilityIdentifier("vault-item-" + item.id)
            }
        }
        .navigationTitle("Vault")
        .navigationBarTitleDisplayMode(.inline)
        .tint(Palette(dark: scheme == .dark, colors: Accent.named(accent)).accent)
        .searchable(text: $query, prompt: "Search vault")
        .toolbar {
            if showCloseButton {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Back", systemImage: "chevron.backward") { dismiss() }
                }
            }
        }
        .refreshable { await load() }
        .task { await load() }
    }

    private func load() async {
        #if DEBUG
        if model.fixture {
            items = VaultItemRecord.fixtureItems
            problem = nil
            return
        }
        #endif
        guard model.online else {
            problem = "Connect to your server to view Vault items."
            return
        }
        loading = true
        problem = nil
        defer { loading = false }
        do {
            guard let rows = try await model.request("vault.list", []) as? [[String: Any]] else {
                throw WireError.invalidResponse
            }
            items = rows.compactMap(VaultItemRecord.init)
        } catch {
            problem = error.localizedDescription
        }
    }
}

struct VaultDetailView: View {
    let item: VaultItemRecord
    @ObservedObject var model: ChatModel
    let onAttach: () -> Void
    @State private var revealed: [String: String] = [:]
    @State private var revealing: String?
    @State private var revealError: String?
    @State private var copiedField: String?

    var body: some View {
        List {
            Section {
                HStack(spacing: 14) {
                    if !item.site.isEmpty {
                        BrandIcon(appName: item.name, slug: item.site, size: 46)
                    } else {
                        Image(systemName: item.icon)
                            .font(.title2)
                            .foregroundStyle(Color.accentColor)
                            .frame(width: 46, height: 46)
                            .background(Color.accentColor.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.name).font(.title3.bold())
                        Text(item.kind.capitalized + (item.site.isEmpty ? "" : " · " + item.site))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 4)
            }

            Section("Details") {
                if !item.username.isEmpty {
                    copyRow(label: "Username", value: item.username, key: "username")
                }
                if !item.site.isEmpty {
                    copyRow(label: "Website", value: item.site, key: "site")
                }
                if !item.notes.isEmpty {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Notes").font(.caption).foregroundStyle(.secondary)
                        Text(item.notes).textSelection(.enabled)
                    }
                    .padding(.vertical, 2)
                }
                if !item.tags.isEmpty {
                    LabeledContent("Tags", value: item.tags.joined(separator: ", "))
                }
            }

            Section("Secrets") {
                if let revealError {
                    Text(revealError).font(.footnote).foregroundStyle(.red)
                }
                ForEach(item.secretFields, id: \.self) { field in
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(field.replacingOccurrences(of: "_", with: " ").capitalized)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                if let secret = revealed[field] {
                                    Text(secret)
                                        .font(.body.monospaced())
                                        .textSelection(.enabled)
                                } else {
                                    Text("••••••••••••")
                                        .font(.body.monospaced())
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if let secret = revealed[field] {
                                Button {
                                    copy(secret, key: field)
                                } label: {
                                    Label(copiedField == field ? "Copied" : "Copy",
                                          systemImage: copiedField == field ? "checkmark" : "doc.on.doc")
                                        .font(.subheadline.weight(.medium))
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            } else {
                                Button {
                                    Task { await reveal(field: field) }
                                } label: {
                                    if revealing == field {
                                        ProgressView().controlSize(.small)
                                    } else {
                                        Label("Reveal", systemImage: "faceid")
                                            .font(.subheadline.weight(.medium))
                                    }
                                }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)
                                .disabled(revealing != nil)
                                .accessibilityIdentifier("vault-reveal-" + field)
                            }
                        }
                    }
                    .padding(.vertical, 2)
                }
            }

            Section {
                Button {
                    onAttach()
                } label: {
                    Label("Attach to chat", systemImage: "paperclip")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity, alignment: .center)
                }
                .accessibilityIdentifier("vault-attach-chat")
            } footer: {
                Text("Attaching inserts a safe {{vault:\(item.ref)}} reference into your message without exposing the secret in chat.")
            }
        }
        .navigationTitle(item.name)
        .navigationBarTitleDisplayMode(.inline)
    }

    private func copyRow(label: String, value: String, key: String) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(label).font(.caption).foregroundStyle(.secondary)
                Text(value).textSelection(.enabled)
            }
            Spacer()
            Button {
                copy(value, key: key)
            } label: {
                Image(systemName: copiedField == key ? "checkmark" : "doc.on.doc")
                    .frame(width: 36, height: 36)
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Copy \(label)")
        }
    }

    private func copy(_ value: String, key: String) {
        UIPasteboard.general.string = value
        copiedField = key
        Task {
            try? await Task.sleep(for: .seconds(2))
            if copiedField == key { copiedField = nil }
        }
    }

    private func reveal(field: String) async {
        revealError = nil
        revealing = field
        defer { revealing = nil }

        #if DEBUG
        if model.fixture {
            revealed[field] = "ghp_FixtureDemo9xK2mP7q"
            return
        }
        #endif

        do {
            let auth = LAContext()
            var authError: NSError?
            let policy: LAPolicy = auth.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &authError)
                ? .deviceOwnerAuthenticationWithBiometrics
                : .deviceOwnerAuthentication
            let ok = try await auth.evaluatePolicy(policy, localizedReason: "Reveal \(field) for \(item.name)")
            guard ok else { return }

            guard let response = try await model.request("vault.phoneField", [item.id, field, "reveal"]) as? [String: Any] else {
                throw WireError.invalidResponse
            }
            if let value = response["value"] as? String, !value.isEmpty {
                revealed[field] = value
                return
            }
            let reason = (response["error"] as? String) ?? "This node refused to reveal the field."
            throw WireError.rejected(reason)
        } catch {
            let text = error.localizedDescription
            if text.localizedCaseInsensitiveContains("android") || text.localizedCaseInsensitiveContains("phone only") {
                revealError = "This node version currently limits password reveal to Android. Update agent-node to allow iOS reveal."
            } else {
                revealError = text
            }
        }
    }
}
