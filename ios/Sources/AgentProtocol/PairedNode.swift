import Foundation

/// A pass is only usable on routes from the same pinned pairing offer or mesh brain roster.
public struct PairedNode: Codable, Equatable {
    public let id: String?
    public let address: URL
    public let fingerprint: String
    public let pass: String
    public let name: String
    public let deviceID: String?
    public let alternatives: [URL]?
    public let priority: Int?
    public let pairedAt: Int64?

    public init(id: String? = nil, address: URL, fingerprint: String, pass: String, name: String,
                deviceID: String? = nil, alternatives: [URL]? = nil, priority: Int? = nil, pairedAt: Int64? = nil) {
        self.id = id
        self.address = address
        self.fingerprint = fingerprint
        self.pass = pass
        self.name = name
        self.deviceID = deviceID
        self.alternatives = alternatives
        self.priority = priority
        self.pairedAt = pairedAt
    }

    public var isImpetix: Bool {
        ServerHint.display(fingerprint) == ServerHint.words || addresses.contains { $0.absoluteString == ServerHint.address }
    }
    public var displayName: String { isImpetix ? "impetix" : name }
    private var addresses: [URL] { [address] + (alternatives ?? []) }

    public var routes: [PairedNode] {
        let ordered = Self.orderURLs(addresses)
        return ordered.map { url in
            PairedNode(id: id, address: url, fingerprint: fingerprint, pass: pass, name: name,
                       deviceID: deviceID, alternatives: ordered.filter { $0 != url },
                       priority: priority, pairedAt: pairedAt)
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

    /// Parses all mesh brains from POST /v1/pair (matching Android Pairing.parsePaired) so pairing with a PC
    /// automatically links the impetix server in the same mesh with no second pairing.
    public static func fromMeshReply(_ reply: [String: Any], answered: PairedNode) -> [PairedNode] {
        let pass = (reply["pass"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? answered.pass
        let deviceID = reply["deviceId"] as? String ?? answered.deviceID
        let node = reply["node"] as? [String: Any]
        let nodeID = node?["id"] as? String ?? answered.id
        let nodeName = (node?["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedName = (nodeName?.isEmpty == false ? nodeName! : answered.name)
        let primaryAnswered = PairedNode(
            id: nodeID, address: answered.address, fingerprint: answered.fingerprint,
            pass: pass, name: resolvedName, deviceID: deviceID,
            alternatives: answered.alternatives, priority: answered.priority, pairedAt: answered.pairedAt
        )
        guard let rawBrains = reply["brains"] as? [[String: Any]], !rawBrains.isEmpty else {
            return [primaryAnswered]
        }
        var parsed: [PairedNode] = []
        var seenPins = Set<String>()
        for raw in rawBrains {
            guard let brain = parseBrain(raw, pass: pass, deviceID: deviceID, fallbackPin: answered.fingerprint, answeredID: nodeID) else { continue }
            if seenPins.insert(brain.fingerprint).inserted { parsed.append(brain) }
        }
        if !seenPins.contains(primaryAnswered.fingerprint) {
            parsed.append(primaryAnswered)
        }
        return sortedForAnswerOrder(parsed)
    }

    /// Merges non-revoked mesh brains from devices.list into the saved answer order, sharing the mesh pass
    /// while pinning each brain to its own certificate fingerprint and preferring servers (impetix / lower priority).
    public static func mergeMeshDevices(_ devices: [[String: Any]], current: [PairedNode]) -> [PairedNode] {
        guard let anchor = current.first else { return current }
        var byPin = Dictionary(uniqueKeysWithValues: current.map { ($0.fingerprint, $0) })
        for raw in devices {
            let row = (raw["payload"] as? [String: Any]) ?? raw
            if row["revoked"] as? Bool == true { continue }
            let roles = row["roles"] as? [String] ?? []
            guard roles.contains("brain") else { continue }
            guard let brain = parseBrain(row, pass: anchor.pass, deviceID: anchor.deviceID, fallbackPin: nil, answeredID: nil) else { continue }
            byPin[brain.fingerprint] = brain
        }
        return sortedForAnswerOrder(Array(byPin.values))
    }

    public static func sortedForAnswerOrder(_ nodes: [PairedNode]) -> [PairedNode] {
        nodes.sorted { lhs, rhs in
            let lp = lhs.effectiveRank
            let rp = rhs.effectiveRank
            if lp != rp { return lp < rp }
            let lt = lhs.pairedAt ?? Int64.max
            let rt = rhs.pairedAt ?? Int64.max
            if lt != rt { return lt < rt }
            return lhs.displayName.localizedCaseInsensitiveCompare(rhs.displayName) == .orderedAscending
        }
    }

    private var effectiveRank: Int {
        if isImpetix { return -1 }
        return priority ?? 50
    }

    private static func parseBrain(_ row: [String: Any], pass: String, deviceID: String?, fallbackPin: String?, answeredID: String?) -> PairedNode? {
        let id = (row["id"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let rawPin = ((row["fp"] as? String) ?? (row["fingerprint"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let pin = !rawPin.isEmpty ? rawPin : ((id != nil && id == answeredID) ? (fallbackPin ?? "") : "")
        guard pin.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else { return nil }
        let rawURLs = row["urls"] as? [String] ?? []
        let urls = orderURLs(rawURLs.compactMap { cleanHTTPS($0) })
        guard let first = urls.first else { return nil }
        let name = ((row["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 } ?? "Agent node"
        let priority = (row["priority"] as? NSNumber)?.intValue
        let pairedAt = (row["pairedAt"] as? NSNumber)?.int64Value
        let alts = Array(urls.dropFirst())
        return PairedNode(
            id: id, address: first, fingerprint: pin, pass: pass, name: name,
            deviceID: deviceID, alternatives: alts.isEmpty ? nil : alts,
            priority: priority, pairedAt: pairedAt
        )
    }

    private static func cleanHTTPS(_ raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard trimmed.lowercased().hasPrefix("https://"),
              let parts = URLComponents(string: trimmed),
              parts.scheme?.lowercased() == "https",
              let host = parts.host, !host.isEmpty else { return nil }
        return parts.url
    }

    private static func orderURLs(_ urls: [URL]) -> [URL] {
        var unique: [URL] = []
        for u in urls where !unique.contains(u) { unique.append(u) }
        return unique.enumerated().sorted { (urlRank($0.element), $0.offset) < (urlRank($1.element), $1.offset) }.map(\.element)
    }

    private static func urlRank(_ url: URL) -> Int {
        if url.absoluteString == ServerHint.address { return -1 }
        let host = (url.host ?? "").lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if host.hasPrefix("fd7a:115c:") { return 3 }
        if host.hasSuffix(".local") { return 1 }
        let octets = host.split(separator: ".").compactMap { Int($0) }
        if octets.count == 4 {
            if octets[0] == 100 && (64...127).contains(octets[1]) { return 2 }
            if octets[0] == 172 && (16...31).contains(octets[1]) { return 4 } // Docker bridges last
            if octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) { return 1 }
        }
        return 0 // Public IPs / domains first
    }
}
