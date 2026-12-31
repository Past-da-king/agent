import AgentProtocol
import Foundation
import UIKit

/// The connection check in CI (`ci/link-proof.mjs`) starts the real app against its own little server. The Keychain
/// does not work in an unsigned Simulator build, so the paired computer comes from the environment there.
/// Debug builds for the Simulator only: nothing of this is in the app on a phone.
enum LinkProof {
    #if DEBUG && targetEnvironment(simulator)
    static let nodes: [Link]? = ProcessInfo.processInfo.environment["LINK_PROOF"].flatMap { PairedNode.restore(Data($0.utf8)) }
    static let text = ProcessInfo.processInfo.environment["LINK_PROOF_TEXT"] ?? ""

    /// Tells the check when the app itself left the screen and came back: the Simulator's own tools take seconds more.
    @MainActor static func mark() {
        guard let base = ProcessInfo.processInfo.environment["LINK_PROOF_MARK"].flatMap(URL.init(string:)) else { return }
        for (name, event) in [("active", UIApplication.didBecomeActiveNotification), ("background", UIApplication.didEnterBackgroundNotification)] {
            NotificationCenter.default.addObserver(forName: event, object: nil, queue: .main) { _ in
                URLSession.shared.dataTask(with: base.appending(path: name)).resume()
            }
        }
    }
    #else
    static let nodes: [Link]? = nil
    static let text = ""
    @MainActor static func mark() {}
    #endif
    static var on: Bool { nodes != nil }
}
