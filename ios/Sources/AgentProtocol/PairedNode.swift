import Foundation

/// A pass is only usable on routes from the same pinned pairing offer.
public struct PairedNode: Codable {
    public let address: URL
    public let fingerprint: String
    public let pass: String
    public let name: String
    public let deviceID: String?
    public let alternatives: [URL]?

    public init(address: URL, fingerprint: String, pass: String, name: String,
                deviceID: String? = nil, alternatives: [URL]? = nil) {
        self.address = address
        self.fingerprint = fingerprint
        self.pass = pass
        self.name = name
        self.deviceID = deviceID
        self.alternatives = alternatives
    }

    public var isImpetix: Bool {
        ServerHint.display(fingerprint) == ServerHint.words && addresses.contains { $0.absoluteString == ServerHint.address }
    }
    public var displayName: String { isImpetix ? "impetix" : name }
    private var addresses: [URL] { [address] + (alternatives ?? []) }

    public var routes: [PairedNode] {
        let ordered = isImpetix ? addresses.filter { $0.absoluteString == ServerHint.address }
            + addresses.filter { $0.absoluteString != ServerHint.address } : addresses
        return ordered.map { url in
            PairedNode(address: url, fingerprint: fingerprint, pass: pass, name: name,
                       deviceID: deviceID, alternatives: ordered.filter { $0 != url })
        }
    }

    public func preferred(over saved: [PairedNode]) -> [PairedNode] {
        [self] + saved.filter { $0.fingerprint != fingerprint && $0.address != address }
    }

    public static func restore(_ data: Data) -> [PairedNode]? {
        let decoder = JSONDecoder()
        if let links = try? decoder.decode([PairedNode].self, from: data) { return links }
        // Build 4 stored one Link, with no alternate addresses.
        return (try? decoder.decode(PairedNode.self, from: data)).map { [$0] }
    }
}
