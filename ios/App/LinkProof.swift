import AgentProtocol
import Foundation

/// The connection check in CI (`ci/link-proof.mjs`) starts the real app against its own little server. The Keychain
/// does not work in an unsigned Simulator build, so the paired computer comes from the environment there.
/// Debug builds for the Simulator only: nothing of this is in the app on a phone.
enum LinkProof {
    #if DEBUG && targetEnvironment(simulator)
    static let nodes: [Link]? = ProcessInfo.processInfo.environment["LINK_PROOF"].flatMap { PairedNode.restore(Data($0.utf8)) }
    static let text = ProcessInfo.processInfo.environment["LINK_PROOF_TEXT"] ?? ""
    #else
    static let nodes: [Link]? = nil
    static let text = ""
    #endif
    static var on: Bool { nodes != nil }
}
