import SwiftUI
import VisionKit
import AgentProtocol

struct PairScanner: UIViewControllerRepresentable {
    let found: (String) -> Void
    let failure: (String) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(owner: self) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced, recognizesMultipleItems: false, isGuidanceEnabled: true, isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        DispatchQueue.main.async {
            do { try scanner.startScanning() }
            catch { failure("Camera unavailable. Paste a pairing link instead.") }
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
                if case let .barcode(code) = item, let text = code.payloadStringValue, (try? PairOffer(link: text)) != nil {
                    complete = true
                    scanner.stopScanning()
                    owner.found(text)
                }
            }
        }
    }
}
