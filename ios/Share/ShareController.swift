import UIKit
import SwiftUI
import UniformTypeIdentifiers

final class ShareController: UIViewController {
    private var started = false
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !started else { return }
        started = true
        guard let item = extensionContext?.inputItems.first as? NSExtensionItem,
              let source = item.attachments?.first, let root = SharedInbox.directory else {
            complete(false); return
        }
        let folder = root.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let type = source.registeredTypeIdentifiers.first ?? UTType.data.identifier
        source.loadFileRepresentation(forTypeIdentifier: type) { url, _ in
            var saved = false
            if let url {
                do {
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                    try FileManager.default.copyItem(at: url, to: folder.appendingPathComponent(url.lastPathComponent))
                    saved = true
                } catch { saved = false }
            }
            let success = saved
            DispatchQueue.main.async { self.complete(success) }
        }
    }
    private func complete(_ saved: Bool) {
        view.backgroundColor = .systemBackground
        var config = UIButton.Configuration.filled()
        let dark = traitCollection.userInterfaceStyle == .dark
        config.baseBackgroundColor = UIColor(Look.accent.color(dark))
        config.baseForegroundColor = UIColor(Look.accent.color(dark, 1))
        let button = UIButton(configuration: config, primaryAction: UIAction(title: saved ? "Saved to Agent · Done" : "Could not save · Close") { [weak self] _ in
            self?.extensionContext?.completeRequest(returningItems: nil)
        })
        button.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(button)
        NSLayoutConstraint.activate([button.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            button.centerYAnchor.constraint(equalTo: view.centerYAnchor)])
    }
}
