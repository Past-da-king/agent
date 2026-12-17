import SwiftUI
import VisionKit
import AgentProtocol

struct PairScanner: UIViewControllerRepresentable {
    let found: (String) -> Void
    let failure: (String) -> Void
    var validate: (String) -> Bool = { (try? PairOffer(link: $0)) != nil }
    var invalidMessage = "This QR code is not a valid Agent offer. Open Devices and choose Add a device."
    var unavailableMessage = "Camera unavailable. Paste a pairing link instead."

    func makeCoordinator() -> Coordinator { Coordinator(owner: self) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced, recognizesMultipleItems: false, isGuidanceEnabled: true, isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        DispatchQueue.main.async {
            do { try scanner.startScanning() }
            catch { failure(unavailableMessage) }
        }
        return scanner
    }
    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {}
    static func dismantleUIViewController(_ controller: DataScannerViewController, coordinator: Coordinator) {
        controller.stopScanning()
    }
    @MainActor final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let owner: PairScanner
        var complete = false
        init(owner: PairScanner) { self.owner = owner }
        func dataScanner(_ scanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for item in addedItems where !complete {
                if case let .barcode(code) = item {
                    complete = true
                    scanner.stopScanning()
                    guard let text = code.payloadStringValue, owner.validate(text) else {
                        owner.failure(owner.invalidMessage)
                        return
                    }
                    owner.found(text)
                }
            }
        }
    }
}
