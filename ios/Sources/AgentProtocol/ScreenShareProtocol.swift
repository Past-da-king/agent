import Foundation

/// Wire framing and throttling for iOS ReplayKit Broadcast Upload Extension -> Main App -> Node screen sharing.
/// Binary framing over loopback TCP (127.0.0.1) works on free sideloaded builds without App Groups:
///   [4 bytes magic "AGSF"][1 byte kind: 1=frame, 2=stop][4 bytes UInt32 BE length][payload bytes]
public enum ScreenShareWire {
    public static let magic: [UInt8] = [0x41, 0x47, 0x53, 0x46] // "AGSF"
    public static let headerSize: Int = 9
    public static let maxPayloadBytes: Int = 2 * 1024 * 1024
    public static let loopbackPort: UInt16 = 47_789
    public static let broadcastExtensionBundleID = "com.past9.agent.ios.broadcast"
    public static let darwinFrameNotification = "com.past9.agent.ios.screenFrame"
    public static let darwinStopNotification = "com.past9.agent.ios.screenStop"

    public enum PacketKind: UInt8, Equatable, Sendable {
        case frame = 1
        case stop = 2
    }

    public enum Packet: Equatable, Sendable {
        case frame(Data)
        case stop
    }

    public static func encodeFrame(_ jpeg: Data) -> Data? {
        guard !jpeg.isEmpty, jpeg.count <= maxPayloadBytes else { return nil }
        return encode(kind: .frame, payload: jpeg)
    }

    public static func encodeStop() -> Data {
        encode(kind: .stop, payload: Data())
    }

    private static func encode(kind: PacketKind, payload: Data) -> Data {
        var out = Data(capacity: headerSize + payload.count)
        out.append(contentsOf: magic)
        out.append(kind.rawValue)
        var lengthBE = UInt32(payload.count).bigEndian
        withUnsafeBytes(of: &lengthBE) { out.append(contentsOf: $0) }
        out.append(payload)
        return out
    }

    /// Advertised read-only screen tool schemas matching Android's `screen_look` / `screen_status` contract.
    public static let toolManifest: [[String: Any]] = [
        [
            "name": "screen_look",
            "group": "screen",
            "description": "See the latest frame from the iPhone's shared screen (read-only ReplayKit broadcast). iOS does not allow tapping other apps.",
            "readOnly": true,
            "params": [
                "type": "object",
                "properties": [
                    "mode": [
                        "type": "string",
                        "enum": ["image", "both", "tree"],
                        "description": "Returns the shared screen image (iOS provides pixels only, no cross-app element tree)."
                    ]
                ]
            ]
        ],
        [
            "name": "screen_status",
            "group": "screen",
            "description": "Check whether iPhone screen sharing is currently active and how fresh the last frame is.",
            "readOnly": true,
            "params": ["type": "object", "properties": [String: Any]()]
        ]
    ]
}

/// Incremental parser for `ScreenShareWire` frames over a streaming TCP socket.
public struct ScreenSharePacketParser: Sendable {
    private var buffer = Data()

    public init() {}

    public mutating func append(_ chunk: Data) -> [ScreenShareWire.Packet] {
        guard !chunk.isEmpty else { return [] }
        buffer.append(chunk)
        var packets: [ScreenShareWire.Packet] = []

        while buffer.count >= ScreenShareWire.headerSize {
            // Resync to magic prefix if garbage bytes arrived.
            if !startsWithMagic() {
                if let magicIndex = findMagic() {
                    buffer.removeFirst(magicIndex)
                } else {
                    // Keep up to 3 trailing bytes in case the magic splits across reads.
                    if buffer.count > 3 {
                        buffer.removeFirst(buffer.count - 3)
                    }
                    break
                }
            }

            guard buffer.count >= ScreenShareWire.headerSize else { break }
            let kindByte = buffer[buffer.startIndex + 4]
            guard let kind = ScreenShareWire.PacketKind(rawValue: kindByte) else {
                buffer.removeFirst(1)
                continue
            }

            let b0 = UInt32(buffer[buffer.startIndex + 5])
            let b1 = UInt32(buffer[buffer.startIndex + 6])
            let b2 = UInt32(buffer[buffer.startIndex + 7])
            let b3 = UInt32(buffer[buffer.startIndex + 8])
            let payloadLength = Int((b0 << 24) | (b1 << 16) | (b2 << 8) | b3)

            if payloadLength > ScreenShareWire.maxPayloadBytes {
                buffer.removeFirst(4)
                continue
            }

            let totalNeeded = ScreenShareWire.headerSize + payloadLength
            guard buffer.count >= totalNeeded else { break }

            let payloadStart = buffer.startIndex + ScreenShareWire.headerSize
            let payload = Data(buffer[payloadStart..<(payloadStart + payloadLength)])
            buffer.removeFirst(totalNeeded)

            switch kind {
            case .frame:
                if !payload.isEmpty {
                    packets.append(.frame(payload))
                }
            case .stop:
                packets.append(.stop)
            }
        }

        // Prevent unbounded memory growth on malformed streams.
        if buffer.count > ScreenShareWire.maxPayloadBytes + ScreenShareWire.headerSize {
            buffer.removeAll(keepingCapacity: false)
        }
        return packets
    }

    public mutating func reset() {
        buffer.removeAll(keepingCapacity: false)
    }

    private func startsWithMagic() -> Bool {
        guard buffer.count >= 4 else { return false }
        let s = buffer.startIndex
        return buffer[s] == ScreenShareWire.magic[0]
            && buffer[s + 1] == ScreenShareWire.magic[1]
            && buffer[s + 2] == ScreenShareWire.magic[2]
            && buffer[s + 3] == ScreenShareWire.magic[3]
    }

    private func findMagic() -> Int? {
        guard buffer.count >= 4 else { return nil }
        let bytes = Array(buffer)
        let limit = bytes.count - 4
        if limit < 1 { return nil }
        for idx in 1...limit {
            if bytes[idx] == ScreenShareWire.magic[0]
                && bytes[idx + 1] == ScreenShareWire.magic[1]
                && bytes[idx + 2] == ScreenShareWire.magic[2]
                && bytes[idx + 3] == ScreenShareWire.magic[3] {
                return idx
            }
        }
        return nil
    }
}

/// Enforces low frame-rate capture so ReplayKit stays well below iOS's 50 MB extension cap.
public struct ScreenShareThrottle: Sendable {
    public let minInterval: TimeInterval
    private var lastAccepted: TimeInterval?

    public init(minInterval: TimeInterval = 1.0) {
        self.minInterval = max(0.1, minInterval)
    }

    public mutating func shouldAccept(at timestamp: TimeInterval) -> Bool {
        if let lastAccepted, (timestamp - lastAccepted) < minInterval {
            return false
        }
        lastAccepted = timestamp
        return true
    }

    public mutating func reset() {
        lastAccepted = nil
    }
}

/// Computes target scaled size keeping longest edge <= maxDimension (even pixels for video/JPEG encoders).
public enum ScreenShareScaler {
    public static func scaledSize(width: Int, height: Int, maxLongestEdge: Int = 720) -> (width: Int, height: Int) {
        guard width > 0, height > 0 else { return (360, 640) }
        let longest = max(width, height)
        guard longest > maxLongestEdge else {
            return (max(2, width & ~1), max(2, height & ~1))
        }
        let scale = Double(maxLongestEdge) / Double(longest)
        let w = max(2, Int((Double(width) * scale).rounded()) & ~1)
        let h = max(2, Int((Double(height) * scale).rounded()) & ~1)
        return (w, h)
    }
}
