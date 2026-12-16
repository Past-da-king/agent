import CryptoKit
import Foundation
import Security

/// Strict SHA-256 leaf-certificate pinner for self-hosted Agent nodes.
/// When `expected` is nil (trust-on-first-use during `/v1/health` inspect), captures the leaf digest
/// so the caller can display it for user confirmation before pairing.
/// When `expected` is non-nil, only accepts the connection if the leaf SHA-256 base64url digest matches exactly.
public final class PinnedTrust: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    private let expected: String?
    private let host: String
    private let lock = NSLock()
    private var observed: String?

    public init(address: URL, fingerprint: String?) {
        self.host = Self.normalizeHost(address.host ?? "")
        self.expected = fingerprint
    }

    public var fingerprint: String? { lock.withLock { observed } }

    public static func normalizeHost(_ raw: String) -> String {
        raw.trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
    }

    public static func leafFingerprint(of certificate: SecCertificate) -> String {
        let der = SecCertificateCopyData(certificate) as Data
        return Data(SHA256.hash(data: der)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func answer(_ challenge: URLAuthenticationChallenge,
                        _ completion: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              Self.normalizeHost(challenge.protectionSpace.host) == host,
              let trust = challenge.protectionSpace.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let leaf = chain.first else {
            completion(.cancelAuthenticationChallenge, nil)
            return
        }
        let hash = Self.leafFingerprint(of: leaf)
        if let expected {
            guard !expected.isEmpty, hash == expected else {
                completion(.cancelAuthenticationChallenge, nil)
                return
            }
        }
        lock.withLock { observed = hash }
        completion(.useCredential, URLCredential(trust: trust))
    }

    public func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                           completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        answer(challenge, completionHandler)
    }

    public func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                           completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        answer(challenge, completionHandler)
    }

    public func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                           newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
