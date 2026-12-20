import AgentProtocol
import LocalAuthentication
import SwiftUI
import UIKit

/// Lets message views (which have no model of their own) ask the connected node for Vault metadata and values.
@MainActor
enum VaultBridge {
    static weak var model: ChatModel?
    private static var cache: [VaultMeta] = []
    private static var fetchedAt = Date.distantPast

    static func metadata() async -> [VaultMeta] {
        if Date().timeIntervalSince(fetchedAt) < 30, !cache.isEmpty { return cache }
        #if DEBUG
        if model?.fixture == true {
            return [VaultMeta(id: "v_fixture1", ref: "github-main", name: "GitHub Personal", kind: "login", hasValue: true),
                    VaultMeta(id: "v_fixture2", ref: "openai-key", name: "OpenAI API key", kind: "api_key", hasValue: true)]
        }
        #endif
        guard let model, let rows = try? await model.request("vault.list", []) as? [[String: Any]] else { return cache }
        cache = rows.compactMap(VaultMeta.init(raw:))
        fetchedAt = Date()
        return cache
    }
}

/// Lays chips and text runs out left to right, wrapping like a paragraph.
struct FlowLayout: Layout {
    var spacing: CGFloat = 4
    var lineSpacing: CGFloat = 4

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        arrange(proposal.width ?? .infinity, subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let placed = arrange(bounds.width, subviews)
        for (index, origin) in placed.origins.enumerated() {
            subviews[index].place(at: CGPoint(x: bounds.minX + origin.x, y: bounds.minY + origin.y), proposal: .unspecified)
        }
    }

    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> (size: CGSize, origins: [CGPoint]) {
        var origins: [CGPoint] = []
        var x: CGFloat = 0, y: CGFloat = 0, rowHeight: CGFloat = 0, widest: CGFloat = 0
        for view in subviews {
            var size = view.sizeThatFits(ProposedViewSize(width: width.isFinite ? width : nil, height: nil))
            if size.width > width { size.width = width }
            if x > 0, x + size.width > width {
                x = 0; y += rowHeight + lineSpacing; rowHeight = 0
            }
            origins.append(CGPoint(x: x, y: y))
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
            widest = max(widest, x - spacing)
        }
        return (CGSize(width: widest, height: y + rowHeight), origins)
    }
}

/// A message line with its Vault references drawn as tappable chips; everything else stays text.
struct VaultLine: View {
    let text: String
    let palette: Palette
    let plain: (String) -> AttributedString

    var body: some View {
        FlowLayout {
            ForEach(Array(VaultRef.split(text).enumerated()), id: \.offset) { _, run in
                switch run {
                case .plain(let value):
                    if !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(plain(value.trimmingCharacters(in: .whitespaces))).fixedSize(horizontal: false, vertical: true)
                    }
                case .key(let ref):
                    VaultChip(ref: ref, palette: palette)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct VaultChip: View {
    let ref: VaultRef
    let palette: Palette
    @State private var item: VaultMeta?
    @State private var open = false

    var body: some View {
        Button { open = true } label: {
            HStack(spacing: 7) {
                Image(systemName: "key.fill").font(.caption.weight(.semibold))
                Text(ref.label(item)).font(.subheadline.weight(.semibold)).lineLimit(1)
            }
            .padding(.horizontal, 12).frame(minHeight: 36)
            .foregroundStyle(palette.accent)
            .background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(palette.accent.opacity(0.25), lineWidth: 0.8))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Show " + ref.label(item) + " from Vault")
        .accessibilityIdentifier("vault-chip")
        .task { item = ref.find(in: await VaultBridge.metadata()) }
        .sheet(isPresented: $open) {
            VaultRevealSheet(ref: ref, initial: item, palette: palette)
                .presentationDetents([.height(330), .medium])
                .presentationDragIndicator(.visible)
        }
    }
}

/// A slide-up sheet: Face ID first, then the value is fetched, shown for 30 seconds and dropped when the app leaves the screen.
struct VaultRevealSheet: View {
    let ref: VaultRef
    let initial: VaultMeta?
    let palette: Palette
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scene
    @State private var item: VaultMeta?
    @State private var value: String?
    @State private var note = ""
    @State private var copied = false
    @State private var working = true
    @State private var remaining = 30

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                Image(systemName: "key.fill").font(.title3).foregroundStyle(palette.accent)
                    .frame(width: 44, height: 44).background(palette.accentSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text("Vault").font(.caption.weight(.semibold)).foregroundStyle(palette.muted)
                    Text(ref.label(item)).font(.title3.bold()).lineLimit(2)
                }
                Spacer()
            }
            if let value {
                Text(value)
                    .font(.system(.body, design: .monospaced))
                    .textSelection(.enabled)
                    .padding(14).frame(maxWidth: .infinity, alignment: .leading)
                    .background(palette.inset, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .accessibilityLabel("Vault value")
                    .accessibilityIdentifier("vault-value")
                Text("Hides in \(remaining)s").font(.caption).foregroundStyle(palette.muted)
            } else if working {
                HStack(spacing: 10) { ProgressView(); Text("Confirming with Face ID").foregroundStyle(palette.muted) }
            }
            if !note.isEmpty { Text(note).font(.subheadline).foregroundStyle(palette.muted) }
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                Button("Close") { drop(); dismiss() }
                    .buttonStyle(.bordered).controlSize(.large)
                if let value {
                    Button {
                        // Local only and gone after a minute: the value never syncs to other devices.
                        UIPasteboard.general.setItems([[UIPasteboard.typeAutomatic: value]],
                                                      options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(60)])
                        copied = true
                    } label: { Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc") }
                        .buttonStyle(.borderedProminent).controlSize(.large)
                        .accessibilityIdentifier("vault-copy")
                }
            }
        }
        .padding(22)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(palette.canvas.ignoresSafeArea())
        .task { await reveal() }
        .task(id: value != nil) {
            guard value != nil else { return }
            remaining = 30
            while remaining > 0, !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                remaining -= 1
            }
            if !Task.isCancelled { drop(); dismiss() }
        }
        .onChange(of: scene) { _, phase in if phase != .active { drop(); dismiss() } }
        .onDisappear { drop() }
    }

    private func drop() { value = nil; copied = false }

    private func reveal() async {
        working = true
        defer { working = false }
        let all = await VaultBridge.metadata()
        guard let target = initial ?? ref.find(in: all) else {
            note = VaultBridge.model?.online == true ? "Couldn't find this item. Check the Vault on your computer." : "Connect to your node to open the Vault."
            return
        }
        item = target
        if !target.hasValue { note = "No value saved"; return }
        #if DEBUG
        if VaultBridge.model?.fixture == true { value = "ghp_FixtureDemo9xK2mP7q"; return }
        #endif
        do {
            guard let model = VaultBridge.model else { note = "Connect to your node to open the Vault."; return }
            let field = ref.requestField(target)
            let args: [Any] = [target.id, field, "reveal"]
            guard var response = try await model.request("vault.phoneField", args) as? [String: Any] else {
                note = "Connect to your node to open the Vault."
                return
            }
            if response["needsEnrolment"] as? Bool == true {
                note = "This item is locked. Set this iPhone up in Settings > Vault on your computer, then try again."
                return
            }
            if let payload = response["challenge"] as? String {
                // A locked item: the node sends one use to sign. Face ID unlocks the Secure Enclave key for exactly this.
                guard VaultGateKey.exists() else {
                    note = "This item is locked. Set this iPhone up in Settings > Vault on your computer, then try again."
                    return
                }
                guard case .success(let challenge) = VaultGateLogic.parse(payload, now: Date().timeIntervalSince1970 * 1000),
                      VaultGateLogic.matchesReveal(challenge, itemId: target.id, itemName: target.name, action: "reveal", field: field) else {
                    note = "The Vault asked for something other than what you tapped, so nothing was signed."
                    return
                }
                let signature = try await VaultGateKey.sign(payload, reason: "Show " + ref.label(target))
                guard let signed = try await model.request("vault.phoneField", args + [challenge.nonce, signature]) as? [String: Any] else {
                    throw WireError.invalidResponse
                }
                response = signed
            } else {
                // An item with no lock: still behind Face ID on this phone before the value is shown.
                let auth = LAContext()
                var failure: NSError?
                let policy: LAPolicy = auth.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &failure)
                    ? .deviceOwnerAuthenticationWithBiometrics : .deviceOwnerAuthentication
                guard try await auth.evaluatePolicy(policy, localizedReason: "Show " + ref.label(target)) else { return }
            }
            if let secret = response["value"] as? String, !secret.isEmpty { value = secret; return }
            note = (response["error"] as? String) ?? "Can't show this item here. Open the Vault on your computer."
        } catch let error as LAError where error.code == .userCancel || error.code == .appCancel || error.code == .systemCancel {
            note = "Cancelled"
        } catch {
            note = error.localizedDescription.localizedCaseInsensitiveContains("unavailable")
                ? "The node refused. Pair this iPhone again so it holds the screen and brain roles, or open the Vault on your computer."
                : error.localizedDescription
        }
    }
}
