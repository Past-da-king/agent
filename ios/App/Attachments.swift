import ImageIO
import AgentProtocol
import AVFoundation
import CryptoKit
import PhotosUI
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

enum AttachmentStore {
    static func thumbnail(_ source: CGImageSource, maxPixel: Int) -> UIImage? {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixel
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    static func thumbnail(_ url: URL, maxPixel: Int) -> UIImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return thumbnail(source, maxPixel: maxPixel)
    }

    // Match Android's photo bounds and JPEG format, including HEIC camera-roll originals.
    static func photo(_ bytes: Data) throws -> URL {
        guard let source = CGImageSourceCreateWithData(bytes as CFData, nil),
              let image = thumbnail(source, maxPixel: 1568),
              let jpeg = image.jpegData(compressionQuality: 0.9) else {
            throw WireError.rejected("This photo could not be loaded.")
        }
        return try stage(jpeg, name: "Photo.jpg")
    }

    static func stage(_ data: Data, name: String) throws -> URL {
        guard !data.isEmpty, data.count <= 20_000_000 else { throw WireError.rejected("Choose a nonempty file under 20 MB.") }
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent(name)
        try data.write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }

    static func read(_ url: URL) throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > 0, size <= 20_000_000 else {
            throw WireError.rejected("Choose a nonempty file under 20 MB.")
        }
        return try Data(contentsOf: url)
    }

    /// Sent and received files live in Application Support, not Caches: the system may purge Caches, and an image
    /// he sent must still be there after a relaunch.
    static func cache(pin: String, path: String, name: String) throws -> URL {
        let key = SHA256.hash(data: Data((pin + "|" + path).utf8)).map { String(format: "%02x", $0) }.joined()
        let root = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        let directory = root.appending(path: "AgentAttachments").appending(path: key)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let leaf = (name as NSString).lastPathComponent
        let url = directory.appendingPathComponent(["", ".", "..", "/"].contains(leaf) ? "Attachment" : leaf)
        if !FileManager.default.fileExists(atPath: url.path),
           let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            let legacy = caches.appending(path: "attachments").appending(path: key).appendingPathComponent(url.lastPathComponent)
            if FileManager.default.fileExists(atPath: legacy.path) { try? FileManager.default.copyItem(at: legacy, to: url) }
        }
        return url
    }

    /// Pending attachments are copied out of the temporary folder before the bubble joins the send queue,
    /// so a relaunch, a jetsam kill or a purge of tmp cannot lose the picture he is sending.
    static var outboxRoot: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first ?? FileManager.default.temporaryDirectory
        let root = base.appending(path: "PendingAttachments", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    static func keep(_ url: URL, for id: String, as wanted: String? = nil) throws -> URL {
        let leaf = ((wanted ?? url.lastPathComponent) as NSString).lastPathComponent
        let name = ["", ".", "..", "/"].contains(leaf) ? "Attachment" : leaf
        let folder = outboxRoot.appending(path: id, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let target = folder.appendingPathComponent(name)
        if url.standardizedFileURL != target.standardizedFileURL {
            if FileManager.default.fileExists(atPath: target.path) { try FileManager.default.removeItem(at: target) }
            try FileManager.default.copyItem(at: url, to: target)
        }
        return target
    }

    static func forgetOutbox(_ id: String) {
        guard !id.isEmpty, id == (id as NSString).lastPathComponent, id != ".", id != ".." else { return }
        try? FileManager.default.removeItem(at: outboxRoot.appending(path: id, directoryHint: .isDirectory))
    }

    static func pruneOutbox(keeping ids: Set<String>) {
        let fm = FileManager.default
        guard let entries = try? fm.contentsOfDirectory(at: outboxRoot, includingPropertiesForKeys: nil) else { return }
        for entry in entries where !ids.contains(entry.lastPathComponent) { try? fm.removeItem(at: entry) }
    }
}

struct AttachmentMenu: View {
    @ObservedObject var model: ChatModel
    @Environment(\.dismiss) private var dismiss
    @State private var photos: [PhotosPickerItem] = []
    @State private var files = false
    @State private var camera = false
    @State private var captured: UIImage?
    @State private var loading = false
    @State private var problem: String?
    var body: some View {
        NavigationStack {
            List {
                PhotosPicker(selection: $photos, maxSelectionCount: max(1, ChatAttachment.limit - model.files.count),
                             selectionBehavior: .ordered, matching: .images, preferredItemEncoding: .current) {
                    Label("Photos", systemImage: "photo.on.rectangle")
                }
                Button("Camera", systemImage: "camera") {
                    Task {
                        guard UIImagePickerController.isSourceTypeAvailable(.camera),
                              await AVCaptureDevice.requestAccess(for: .video) else {
                            problem = "Camera unavailable. Check camera access in Settings or choose Photos."
                            return
                        }
                        camera = true
                    }
                }
                Button("Files and documents", systemImage: "folder") { files = true }
                Button("Paste image", systemImage: "doc.on.clipboard") {
                    #if DEBUG
                    if model.fixture && ProcessInfo.processInfo.arguments.contains("--clipboard-fixture") {
                        UIPasteboard.general.image = UIImage(named: "AgentMark")
                    }
                    #endif
                    guard let image = UIPasteboard.general.image else { problem = "Copy an image or screenshot first."; return }
                    model.attach(image)
                    dismiss()
                }
                if loading { ProgressView("Preparing attachments…") }
                if let problem { Text(problem).foregroundStyle(.secondary) }
            }
            .disabled(loading)
            .navigationTitle("Add attachments").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Cancel") { dismiss() }.disabled(loading) }
            .fileImporter(isPresented: $files, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
                do {
                    let urls = try result.get()
                    loading = true
                    Task {
                        defer { loading = false }
                        do {
                            for url in urls {
                                let local = try await Task.detached {
                                    try AttachmentStore.stage(AttachmentStore.read(url), name: url.lastPathComponent)
                                }.value
                                model.attach(local)
                            }
                            dismiss()
                        } catch { problem = error.localizedDescription }
                    }
                } catch { problem = error.localizedDescription }
            }
            .fullScreenCover(isPresented: $camera, onDismiss: {
                guard let captured else { return }
                self.captured = nil
                do {
                    guard let jpeg = captured.jpegData(compressionQuality: 0.95) else { throw WireError.invalidResponse }
                    model.attach(try AttachmentStore.photo(jpeg))
                    dismiss()
                } catch { problem = error.localizedDescription }
            }) {
                CameraCapture { image in
                    captured = image
                    camera = false
                }.ignoresSafeArea()
            }
            .onChange(of: photos) { _, selected in
                guard !selected.isEmpty else { return }
                loading = true
                Task {
                    defer { loading = false; photos = [] }
                    do {
                        for photo in selected {
                            guard let bytes = try await photo.loadTransferable(type: Data.self) else {
                                throw WireError.rejected("This photo could not be loaded.")
                            }
                            let url = try await Task.detached { try AttachmentStore.photo(bytes) }.value
                            model.attach(url)
                        }
                        dismiss()
                    } catch { problem = error.localizedDescription }
                }
            }
        }
        .interactiveDismissDisabled(loading).presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }
}

private struct CameraCapture: UIViewControllerRepresentable {
    let finish: (UIImage?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.delegate = context.coordinator
        return picker
    }
    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}
    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let finish: (UIImage?) -> Void
        init(_ finish: @escaping (UIImage?) -> Void) { self.finish = finish }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { finish(nil) }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey:Any]) {
            finish(info[.originalImage] as? UIImage)
        }
    }
}

final class PasteTextView: UITextView {
    var imagePasted: ((UIImage) -> Void)?
    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if action == #selector(paste(_:)), isEditable, UIPasteboard.general.hasImages { return true }
        return super.canPerformAction(action, withSender: sender)
    }
    override func paste(_ sender: Any?) {
        guard isEditable else { return }
        if UIPasteboard.general.hasImages, let image = UIPasteboard.general.image { imagePasted?(image) }
        else { super.paste(sender) }
    }
}

struct ComposerText: UIViewRepresentable {
    @Binding var text: String
    @Binding var focused: Bool
    let enabled: Bool
    let pasted: (UIImage) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIView(context: Context) -> PasteTextView {
        let view = PasteTextView()
        view.backgroundColor = .clear
        view.font = .preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.textContainerInset = UIEdgeInsets(top: 11, left: 6, bottom: 11, right: 6)
        view.accessibilityIdentifier = "chat-input"
        view.accessibilityLabel = "Message"
        view.delegate = context.coordinator
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return view
    }
    func updateUIView(_ view: PasteTextView, context: Context) {
        context.coordinator.owner = self
        view.imagePasted = pasted
        if view.text != text { view.text = text }
        view.isEditable = enabled
        if focused && !view.isFirstResponder && view.window != nil { view.becomeFirstResponder() }
        if !focused && view.isFirstResponder { view.resignFirstResponder() }
    }
    func sizeThatFits(_ proposal: ProposedViewSize, uiView: PasteTextView, context: Context) -> CGSize? {
        guard let width = proposal.width else { return nil }
        let h = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude)).height
        return CGSize(width: width, height: min(max(h, 44), (uiView.font?.lineHeight ?? 20) * 5 + 22))
    }
    final class Coordinator: NSObject, UITextViewDelegate {
        var owner: ComposerText
        init(_ owner: ComposerText) { self.owner = owner }
        func textViewDidChange(_ view: UITextView) { owner.text = view.text }
        func textViewDidBeginEditing(_ view: UITextView) { owner.focused = true }
        func textViewDidEndEditing(_ view: UITextView) { owner.focused = false }
    }
}

struct PendingAttachments: View {
    @ObservedObject var model: ChatModel
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                ForEach(model.files, id: \.self) { url in
                    HStack(spacing: 6) {
                        if let image = AttachmentStore.thumbnail(url, maxPixel: 144) {
                            Image(uiImage: image).resizable().scaledToFill().frame(width: 48, height: 48)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                        } else { Image(systemName: "doc.fill").padding(.leading, 8) }
                        Text(url.lastPathComponent).font(.footnote).lineLimit(1).frame(maxWidth: 140)
                        Button { model.files.removeAll { $0 == url } } label: {
                            Image(systemName: "xmark.circle.fill").frame(width: 44,height: 44)
                        }.accessibilityLabel("Remove " + url.lastPathComponent)
                    }.background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
                }
            }
        }.disabled(model.busy)
    }
}

struct AttachmentBubble: View {
    @EnvironmentObject private var model: ChatModel
    let item: ChatAttachment
    let sent: Bool
    @State private var url: URL?
    @State private var preview: URL?
    @State private var image: UIImage?
    @State private var failed = false
    @State private var loading = false
    var body: some View {
        Button {
            if let url { preview = url } else { Task { await load(open: true) } }
        } label: {
            if let image {
                Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: 300, maxHeight: 340)
                    .clipShape(RoundedRectangle(cornerRadius: 20)).accessibilityLabel(item.name)
            } else {
                HStack(spacing: 12) {
                    if loading { ProgressView() }
                    else { Image(systemName: item.image ? "photo" : "doc.text.fill").font(.title2).foregroundStyle(.tint) }
                    VStack(alignment: .leading) {
                        Text(item.name).font(.headline).lineLimit(2)
                        if failed { Text("Unavailable · Retry").font(.caption) }
                        else if let size = item.size { Text(ByteCountFormatter.string(fromByteCount: Int64(size), countStyle: .file)).font(.caption) }
                    }
                    Image(systemName: url == nil ? "arrow.down.circle" : "arrow.up.right")
                }.padding(14).background(.quaternary, in: RoundedRectangle(cornerRadius: 18))
            }
        }.buttonStyle(.plain).disabled(loading)
            .frame(maxWidth: .infinity, alignment: sent ? .trailing : .leading)
            .accessibilityIdentifier("attachment-" + item.name)
            .accessibilityValue(image != nil ? "Image" : failed ? "Unavailable" : loading ? "Loading" : "File")
            .quickLookPreview($preview)
            .task(id: model.online) { if item.image && url == nil { await load(open: false) } }
    }
    private func load(open: Bool) async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let local = try await model.download(item)
            if item.image { image = AttachmentStore.thumbnail(local, maxPixel: 1024) }
            failed = false
            url = local
            if open { preview = local }
        } catch { failed = true }
    }
}
