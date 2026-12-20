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
                    VaultMeta(id: "v_fixture2", ref: "openai-key", name: "OpenAI API key", kind: "api_key", hasValue: true),
                    VaultMeta(id: "v_fixture3", ref: "ls-preview-key", name: "LS preview proof intake key (REMOVED from Vault, kept only in the private archive repo)", kind: "api_key", hasValue: true)]
        }
        #endif
        guard let model, let rows = try? await model.request("vault.list", []) as? [[String: Any]] else { return cache }
        cache = rows.compactMap(VaultMeta.init(raw:))
        fetchedAt = Date()
        return cache
    }
}

/// Marks an item that continues the previous one with no space between (punctuation after a chip, a chip after "(").
struct GlueBefore: LayoutValueKey { static let defaultValue = false }

/// Lays chips and words out left to right, wrapping like a paragraph. Every item is measured and placed with a
/// width never larger than the available width, so nothing can run past the bubble: a long chip truncates instead.
struct FlowLayout: Layout {
    var spacing: CGFloat = 4.5
    var lineSpacing: CGFloat = 4

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        let placed = arrange(width, subviews)
        return CGSize(width: min(placed.size.width, width), height: placed.size.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let placed = arrange(bounds.width, subviews)
        for (index, frame) in placed.frames.enumerated() {
            subviews[index].place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY),
                                  anchor: .topLeading,
                                  proposal: ProposedViewSize(width: frame.width, height: frame.height))
        }
    }

    private func arrange(_ width: CGFloat, _ subviews: Subviews) -> (size: CGSize, frames: [CGRect]) {
        let limit: CGFloat = width.isFinite ? max(width, 1) : .infinity
        struct Item { var size: CGSize; var glue: Bool; var index: Int }
        var rows: [[Item]] = [[]]
        var rowWidths: [CGFloat] = [0]
        for (index, view) in subviews.enumerated() {
            var size = view.sizeThatFits(ProposedViewSize(width: limit.isFinite ? limit : nil, height: nil))
            if size.width > limit { size.width = limit }
            let glue = view[GlueBefore.self] && !(rows.last?.isEmpty ?? true)
            let gap = (rows.last?.isEmpty ?? true) ? 0 : (glue ? 0 : spacing)
            if !(rows.last?.isEmpty ?? true), rowWidths[rows.count - 1] + gap + size.width > limit {
                rows.append([]); rowWidths.append(0)
                rows[rows.count - 1].append(Item(size: size, glue: false, index: index))
                rowWidths[rows.count - 1] = size.width
            } else {
                rows[rows.count - 1].append(Item(size: size, glue: glue, index: index))
                rowWidths[rows.count - 1] += gap + size.width
            }
        }
        var frames = [CGRect](repeating: .zero, count: subviews.count)
        var y: CGFloat = 0, widest: CGFloat = 0
        for row in rows where !row.isEmpty {
            let height = row.map(\.size.height).max() ?? 0
            var x: CGFloat = 0
            for (n, item) in row.enumerated() {
                if n > 0, !item.glue { x += spacing }
                frames[item.index] = CGRect(x: x, y: y + (height - item.size.height) / 2, width: item.size.width, height: item.size.height)
                x += item.size.width
            }
            widest = max(widest, x)
            y += height + lineSpacing
        }
        return (CGSize(width: widest, height: max(0, y - lineSpacing)), frames)
    }
}

/// Splits styled text into words, keeping every run's styling (bold, links, code) on the words it covers.
enum WordSplit {
    static func words(_ text: AttributedString) -> [AttributedString] {
        var out: [AttributedString] = []
        let chars = text.characters
        var start: AttributedString.Index?
        var index = chars.startIndex
        while index < chars.endIndex {
            if chars[index].isWhitespace {
                if let from = start { out.append(AttributedString(text[from..<index])); start = nil }
            } else if start == nil { start = index }
            index = chars.index(after: index)
        }
        if let from = start { out.append(AttributedString(text[from..<chars.endIndex])) }
        return out
    }
}

/// A message line with its Vault references drawn as tappable chips; the words around them flow and wrap like a paragraph.
struct VaultLine: View {
    let text: String
    let palette: Palette
    let plain: (String) -> AttributedString

    private struct Piece: Identifiable {
        let id: Int
        let word: AttributedString?
        let ref: VaultRef?
        let glue: Bool
    }

    private var pieces: [Piece] {
        var out: [Piece] = []
        var prevWasChip = false
        var prevEndsGlued = false   // the previous plain run ended without whitespace
        for run in VaultRef.split(text) {
            switch run {
            case .plain(let value):
                let leading = value.first.map { !$0.isWhitespace } ?? false
                for (n, word) in WordSplit.words(plain(value)).enumerated() {
                    out.append(Piece(id: out.count, word: word, ref: nil, glue: n == 0 && leading && prevWasChip))
                }
                prevEndsGlued = value.last.map { !$0.isWhitespace } ?? false
                prevWasChip = false
            case .key(let ref):
                out.append(Piece(id: out.count, word: nil, ref: ref, glue: prevEndsGlued && !prevWasChip && !out.isEmpty))
                prevWasChip = true
                prevEndsGlued = false
            }
        }
        return out
    }

    var body: some View {
        FlowLayout {
            ForEach(pieces) { piece in
                if let word = piece.word {
                    Text(word).layoutValue(key: GlueBefore.self, value: piece.glue)
                } else if let ref = piece.ref {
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
                Text(ref.label(item)).font(.subheadline.weight(.semibold)).lineLimit(1).truncationMode(.tail)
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
