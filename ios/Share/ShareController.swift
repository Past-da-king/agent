import AgentProtocol
import ImageIO
import SwiftUI
import UIKit
import UniformTypeIdentifiers

private struct StagedShareFile: Identifiable {
    let id = UUID()
    let name: String
    let mime: String
    let data: Data
    let thumbnail: UIImage?
    var isImage: Bool { mime.hasPrefix("image/") }
}

private struct ExtractedShare {
    var texts: [String] = []
    var urls: [String] = []
    var files: [StagedShareFile] = []

    var combinedText: String? {
        let joined = texts.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: "\n")
        return joined.isEmpty ? nil : joined
    }

    var primaryURL: String? { urls.first }
    var isEmpty: Bool { combinedText == nil && primaryURL == nil && files.isEmpty }
}

final class ShareController: UIViewController {
    private let state = ShareSheetState()
    private var loaded = false

    override func viewDidLoad() {
        super.viewDidLoad()
        let host = UIHostingController(rootView: ShareSheetView(
            state: state,
            onCancel: { [weak self] in self?.finish(cancelled: true) },
            onSend: { [weak self] in self?.handoff() },
            onDone: { [weak self] in self?.finish(cancelled: false) }
        ))
        addChild(host)
        host.view.translatesAutoresizingMaskIntoConstraints = false
        host.view.backgroundColor = .clear
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
        ])
        host.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !loaded else { return }
        loaded = true
        let items = (extensionContext?.inputItems as? [NSExtensionItem]) ?? []
        Task { @MainActor in
            let extracted = await ShareExtractor.extract(items)
            state.extracted = extracted
            state.loading = false
            if extracted.isEmpty {
                state.error = "Nothing supported was found in this share."
            }
        }
    }

    private func handoff() {
        guard !state.sending, !state.extracted.isEmpty else { return }
        state.sending = true
        state.error = nil
        let note = state.note.trimmingCharacters(in: .whitespacesAndNewlines)
        let extracted = state.extracted

        if let root = SharedInbox.directory {
            do {
                let id = UUID().uuidString.lowercased()
                let folder = root.appending(path: "incoming", directoryHint: .isDirectory)
                    .appending(path: id, directoryHint: .isDirectory)
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                var manifestFiles: [SharedManifest.FileItem] = []
                var usedNames = Set<String>()
                for file in extracted.files {
                    var candidate = SharePayload.safeFilename(file.name)
                    var suffix = 2
                    while !usedNames.insert(candidate).inserted {
                        let base = (candidate as NSString).deletingPathExtension
                        let ext = (candidate as NSString).pathExtension
                        candidate = ext.isEmpty ? "\(base)-\(suffix)" : "\(base)-\(suffix).\(ext)"
                        suffix += 1
                    }
                    try file.data.write(to: folder.appendingPathComponent(candidate), options: [.atomic, .completeFileProtection])
                    manifestFiles.append(SharedManifest.FileItem(filename: candidate, mime: file.mime))
                }
                let manifest = SharedManifest(
                    text: extracted.combinedText,
                    url: extracted.primaryURL,
                    note: note.isEmpty ? nil : note,
                    files: manifestFiles
                )
                try JSONEncoder().encode(manifest).write(
                    to: folder.appendingPathComponent("manifest.json"),
                    options: [.atomic, .completeFileProtection]
                )
                guard let url = SharePayload(id: id).shareURL else {
                    state.sending = false
                    state.error = "Could not build the Agent handoff link."
                    return
                }
                openHostApp(url) { [weak self] opened in
                    Task { @MainActor in
                        guard let self else { return }
                        self.state.sending = false
                        if opened {
                            self.finish(cancelled: false)
                        } else {
                            self.state.fallbackMessage = "Saved for Agent. Switch to Agent to send it."
                        }
                    }
                }
            } catch {
                state.sending = false
                state.error = error.localizedDescription
            }
            return
        }

        // Free Apple ID sideload path (no App Group): forward ALL selected files via inline URL payload (<=192 KB total)
        // or multi-item UIPasteboard when larger.
        var payload: SharePayload
        if !extracted.files.isEmpty {
            var deduped: [StagedShareFile] = []
            var usedNames = Set<String>()
            for file in extracted.files {
                var candidate = SharePayload.safeFilename(file.name)
                var suffix = 2
                while !usedNames.insert(candidate).inserted {
                    let base = (candidate as NSString).deletingPathExtension
                    let ext = (candidate as NSString).pathExtension
                    candidate = ext.isEmpty ? "\(base)-\(suffix)" : "\(base)-\(suffix).\(ext)"
                    suffix += 1
                }
                deduped.append(StagedShareFile(name: candidate, mime: file.mime, data: file.data, thumbnail: file.thumbnail))
            }
            let totalBytes = deduped.reduce(0) { $0 + $1.data.count }
            if totalBytes <= SharePayload.inlineLimit {
                payload = SharePayload(
                    text: extracted.combinedText,
                    url: extracted.primaryURL,
                    note: note.isEmpty ? nil : note,
                    inlineFiles: deduped.map { SharePayload.InlineFile(name: $0.name, mime: $0.mime, data: $0.data) }
                )
            } else {
                stageAllOnPasteboard(deduped)
                payload = SharePayload(
                    text: extracted.combinedText,
                    url: extracted.primaryURL,
                    note: note.isEmpty ? nil : note,
                    pasteFiles: deduped.map { SharePayload.PasteFile(name: $0.name, mime: $0.mime) }
                )
            }
        } else {
            payload = SharePayload(
                text: extracted.combinedText,
                url: extracted.primaryURL,
                note: note.isEmpty ? nil : note
            )
        }

        guard let url = payload.shareURL else {
            state.sending = false
            state.error = "Could not prepare this share for Agent."
            return
        }
        openHostApp(url) { [weak self] opened in
            Task { @MainActor in
                guard let self else { return }
                self.state.sending = false
                if opened {
                    self.finish(cancelled: false)
                } else {
                    let text = payload.combinedText
                    if extracted.files.isEmpty, !text.isEmpty {
                        UIPasteboard.general.string = text
                    }
                    self.state.fallbackMessage = "Ready on your clipboard. Open Agent and paste to send."
                }
            }
        }
    }

    private func stageAllOnPasteboard(_ files: [StagedShareFile]) {
        if files.count == 1, let first = files.first {
            if first.isImage, let image = UIImage(data: first.data) {
                UIPasteboard.general.image = image
                return
            }
            let typeID = UTType(mimeType: first.mime)?.identifier ?? UTType.data.identifier
            UIPasteboard.general.setData(first.data, forPasteboardType: typeID)
            return
        }
        var items: [[String: Any]] = []
        for file in files {
            let typeID = UTType(mimeType: file.mime)?.identifier ?? UTType.data.identifier
            var entry: [String: Any] = [typeID: file.data]
            if typeID != UTType.data.identifier {
                entry[UTType.data.identifier] = file.data
            }
            items.append(entry)
        }
        UIPasteboard.general.items = items
    }

    private func openHostApp(_ url: URL, completion: @escaping (Bool) -> Void) {
        let selector = NSSelectorFromString("openURL:options:completionHandler:")
        var responder: UIResponder? = self
        while let current = responder {
            if let appClass = NSClassFromString("UIApplication"), current.isKind(of: appClass), current.responds(to: selector) {
                typealias OpenCompletion = @convention(block) (Bool) -> Void
                typealias OpenFn = @convention(c) (AnyObject, Selector, NSURL, NSDictionary, OpenCompletion) -> Void
                let imp = current.method(for: selector)
                let fn = unsafeBitCast(imp, to: OpenFn.self)
                let block: OpenCompletion = { opened in completion(opened) }
                fn(current, selector, url as NSURL, [:], block)
                return
            }
            responder = current.next
        }
        if let context = extensionContext {
            context.open(url, completionHandler: completion)
        } else {
            completion(false)
        }
    }

    private func finish(cancelled: Bool) {
        if cancelled {
            extensionContext?.cancelRequest(withError: NSError(domain: "com.past9.agent.ios.share", code: 1))
        } else {
            extensionContext?.completeRequest(returningItems: nil)
        }
    }
}

@MainActor
private final class ShareSheetState: ObservableObject {
    @Published var loading = true
    @Published var sending = false
    @Published var extracted = ExtractedShare()
    @Published var note = ""
    @Published var error: String?
    @Published var fallbackMessage: String?
}

private struct ShareSheetView: View {
    @ObservedObject var state: ShareSheetState
    let onCancel: () -> Void
    let onSend: () -> Void
    let onDone: () -> Void
    @Environment(\.colorScheme) private var scheme

    private var accent: Color { Look.accent.color(scheme == .dark) }
    private var onAccent: Color { Look.accent.color(scheme == .dark, 1) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if state.loading {
                        HStack(spacing: 12) {
                            ProgressView()
                            Text("Preparing shared item…").foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .center)
                        .padding(.vertical, 32)
                    } else if let fallback = state.fallbackMessage {
                        VStack(spacing: 14) {
                            Image(systemName: "checkmark.circle.fill")
                                .font(.system(size: 40))
                                .foregroundStyle(accent)
                            Text(fallback)
                                .font(.body)
                                .multilineTextAlignment(.center)
                            Button(action: onDone) {
                                Text("Done")
                                    .font(.body.weight(.semibold))
                                    .frame(maxWidth: .infinity, minHeight: 48)
                                    .foregroundStyle(onAccent)
                                    .background(accent, in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(.vertical, 16)
                    } else {
                        previewCard
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Note for Agent").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                            TextField("Add a note (optional)", text: $state.note, axis: .vertical)
                                .lineLimit(1...4)
                                .padding(12)
                                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
                        }
                        if let error = state.error {
                            Text(error).font(.footnote).foregroundStyle(.red)
                        }
                        Button(action: onSend) {
                            HStack(spacing: 8) {
                                if state.sending { ProgressView().tint(onAccent) }
                                else { Image(systemName: "paperplane.fill") }
                                Text(state.sending ? "Opening Agent…" : "Send to Agent")
                            }
                            .font(.body.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 50)
                            .foregroundStyle(onAccent)
                            .background(accent, in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .disabled(state.sending || state.extracted.isEmpty)
                        .opacity(state.extracted.isEmpty ? 0.45 : 1)
                    }
                }
                .padding(20)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel", action: onCancel).disabled(state.sending)
                }
                ToolbarItem(placement: .principal) {
                    HStack(spacing: 8) {
                        Mark(size: 26)
                        Text("Agent").font(.headline)
                    }
                }
            }
        }
        .tint(accent)
    }

    @ViewBuilder private var previewCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !state.extracted.files.isEmpty {
                let images = state.extracted.files.filter(\.isImage)
                let docs = state.extracted.files.filter { !$0.isImage }
                if !images.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 10) {
                            ForEach(images) { item in
                                if let thumb = item.thumbnail {
                                    Image(uiImage: thumb)
                                        .resizable()
                                        .scaledToFill()
                                        .frame(width: 112, height: 112)
                                        .clipShape(RoundedRectangle(cornerRadius: 14))
                                }
                            }
                        }
                    }
                }
                ForEach(docs) { item in
                    HStack(spacing: 12) {
                        Image(systemName: item.mime == "application/pdf" ? "doc.richtext.fill" : "doc.fill")
                            .font(.title2)
                            .foregroundStyle(accent)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.name).font(.subheadline.weight(.semibold)).lineLimit(2)
                            Text(ByteCountFormatter.string(fromByteCount: Int64(item.data.count), countStyle: .file))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                    }
                    .padding(12)
                    .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
                }
            }
            if let link = state.extracted.primaryURL {
                HStack(spacing: 10) {
                    Image(systemName: "link").foregroundStyle(accent)
                    Text(link).font(.subheadline).lineLimit(2).foregroundStyle(.primary)
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
            }
            if let text = state.extracted.combinedText, text != state.extracted.primaryURL {
                Text(text)
                    .font(.body)
                    .lineLimit(6)
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
            }
        }
    }
}

private enum ShareExtractor {
    static let maxBytes = 20_000_000

    static func extract(_ items: [NSExtensionItem]) async -> ExtractedShare {
        var result = ExtractedShare()
        for item in items {
            if let note = item.attributedContentText?.string.trimmingCharacters(in: .whitespacesAndNewlines),
               !note.isEmpty, !result.texts.contains(note) {
                result.texts.append(note)
            }
            for provider in item.attachments ?? [] {
                await extractProvider(provider, into: &result)
            }
        }
        return result
    }

    private static func extractProvider(_ provider: NSItemProvider, into result: inout ExtractedShare) async {
        if provider.hasItemConformingToTypeIdentifier(UTType.pdf.identifier) {
            if let file = await loadFile(provider, type: .pdf, fallbackName: "Document.pdf", fallbackMime: "application/pdf") {
                result.files.append(file)
                return
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
            if let imageFile = await loadImage(provider) {
                result.files.append(imageFile)
                return
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier) {
            if let file = await loadFile(provider, type: .movie, fallbackName: "Video.mov", fallbackMime: "video/quicktime") {
                result.files.append(file)
                return
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            if let file = await loadFile(provider, type: .fileURL, fallbackName: "SharedFile", fallbackMime: "application/octet-stream") {
                result.files.append(file)
                return
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
            if let url = await loadURL(provider) {
                if url.isFileURL {
                    if let file = readLocalFile(url) { result.files.append(file) }
                } else {
                    let s = url.absoluteString
                    if !result.urls.contains(s) { result.urls.append(s) }
                }
                return
            }
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) ||
            provider.hasItemConformingToTypeIdentifier(UTType.text.identifier) {
            let type = provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) ? UTType.plainText : UTType.text
            if let text = await loadText(provider, type: type), !text.isEmpty, !result.texts.contains(text) {
                result.texts.append(text)
                return
            }
        }
        if let firstType = provider.registeredTypeIdentifiers.first,
           let ut = UTType(firstType),
           let file = await loadFile(provider, type: ut, fallbackName: "SharedFile", fallbackMime: ut.preferredMIMEType ?? "application/octet-stream") {
            result.files.append(file)
        }
    }

    private static func loadURL(_ provider: NSItemProvider) async -> URL? {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) { item, _ in
                if let url = item as? URL { continuation.resume(returning: url) }
                else if let data = item as? Data, let url = URL(dataRepresentation: data, relativeTo: nil) { continuation.resume(returning: url) }
                else if let string = item as? String, let url = URL(string: string) { continuation.resume(returning: url) }
                else { continuation.resume(returning: nil) }
            }
        }
    }

    private static func loadText(_ provider: NSItemProvider, type: UTType) async -> String? {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: type.identifier, options: nil) { item, _ in
                if let text = item as? String { continuation.resume(returning: text.trimmingCharacters(in: .whitespacesAndNewlines)) }
                else if let attributed = item as? NSAttributedString { continuation.resume(returning: attributed.string.trimmingCharacters(in: .whitespacesAndNewlines)) }
                else if let data = item as? Data, let text = String(data: data, encoding: .utf8) { continuation.resume(returning: text.trimmingCharacters(in: .whitespacesAndNewlines)) }
                else { continuation.resume(returning: nil) }
            }
        }
    }

    private static func loadImage(_ provider: NSItemProvider) async -> StagedShareFile? {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: UTType.image.identifier, options: nil) { item, _ in
                let rawData: Data?
                var name = provider.suggestedName.map { SharePayload.safeFilename($0) } ?? "Photo.jpg"
                if !name.lowercased().hasSuffix(".jpg") && !name.lowercased().hasSuffix(".jpeg") && !name.lowercased().hasSuffix(".png") {
                    name += ".jpg"
                }
                if let url = item as? URL {
                    rawData = try? Data(contentsOf: url)
                    if !url.lastPathComponent.isEmpty { name = SharePayload.safeFilename(url.lastPathComponent) }
                } else if let image = item as? UIImage {
                    rawData = image.jpegData(compressionQuality: 0.9)
                } else if let data = item as? Data {
                    rawData = data
                } else {
                    rawData = nil
                }
                guard let rawData, !rawData.isEmpty else { continuation.resume(returning: nil); return }
                let normalized = normalizePhoto(rawData)
                guard let jpeg = normalized.data, jpeg.count <= maxBytes else { continuation.resume(returning: nil); return }
                let stem = (name as NSString).deletingPathExtension
                let finalName = stem.isEmpty ? "Photo.jpg" : stem + ".jpg"
                continuation.resume(returning: StagedShareFile(name: SharePayload.safeFilename(finalName, fallback: "Photo.jpg"),
                                                               mime: "image/jpeg", data: jpeg, thumbnail: normalized.thumb))
            }
        }
    }

    private static func normalizePhoto(_ bytes: Data) -> (data: Data?, thumb: UIImage?) {
        guard let source = CGImageSourceCreateWithData(bytes as CFData, nil) else {
            let img = UIImage(data: bytes)
            return (img?.jpegData(compressionQuality: 0.85), img)
        }
        let mainOpts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 1568
        ]
        let thumbOpts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 280
        ]
        let full = CGImageSourceCreateThumbnailAtIndex(source, 0, mainOpts as CFDictionary).map(UIImage.init(cgImage:))
        let thumb = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOpts as CFDictionary).map(UIImage.init(cgImage:))
        return (full?.jpegData(compressionQuality: 0.88), thumb ?? full)
    }

    private static func loadFile(_ provider: NSItemProvider, type: UTType, fallbackName: String, fallbackMime: String) async -> StagedShareFile? {
        await withCheckedContinuation { continuation in
            provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, _ in
                guard let url, let staged = readLocalFile(url, fallbackName: provider.suggestedName ?? fallbackName, fallbackMime: fallbackMime) else {
                    continuation.resume(returning: nil)
                    return
                }
                continuation.resume(returning: staged)
            }
        }
    }

    private static func readLocalFile(_ url: URL, fallbackName: String = "SharedFile", fallbackMime: String = "application/octet-stream") -> StagedShareFile? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize), size > 0, size <= maxBytes,
              let data = try? Data(contentsOf: url), !data.isEmpty else { return nil }
        let name = SharePayload.safeFilename(url.lastPathComponent.isEmpty ? fallbackName : url.lastPathComponent, fallback: fallbackName)
        let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? fallbackMime
        let thumb: UIImage? = mime.hasPrefix("image/") ? normalizePhoto(data).thumb : nil
        return StagedShareFile(name: name, mime: mime, data: data, thumbnail: thumb)
    }
}
