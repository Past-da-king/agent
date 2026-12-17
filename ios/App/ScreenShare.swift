import AgentProtocol
import Foundation
import Network
import ReplayKit
import SwiftUI
import UIKit

/// Receives low-fps shared screen frames from the ReplayKit Broadcast Upload Extension (`AgentBroadcast`)
/// over loopback TCP (works on free sideloads) and/or App Group files (paid builds), and exposes read-only
/// `screen_look` and `screen_status` tools to the connected node + Live Call video stream.
@MainActor
final class ScreenShareManager: ObservableObject {
    @Published private(set) var isSharing = false
    @Published private(set) var frameCount = 0
    @Published private(set) var lastFrameAt: Date?

    private(set) var latestFrame: Data?
    var onFrame: ((Data) -> Void)?

    private let listenerQueue = DispatchQueue(label: "com.past9.agent.ios.screenshare.listener")
    private var listener: NWListener?
    private var activeConnections: [ObjectIdentifier: NWConnection] = [:]
    private var staleCheckTask: Task<Void, Never>?
    private var darwinRegistered = false

    static var toolManifest: [[String: Any]] { ScreenShareWire.toolManifest }

    init() {
        startListener()
        registerDarwinObservers()
    }

    func startListener() {
        guard listener == nil else { return }
        guard let port = NWEndpoint.Port(rawValue: ScreenShareWire.loopbackPort) else { return }
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        params.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: port)
        guard let nwListener = try? NWListener(using: params) else { return }

        nwListener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor [weak self] in
                self?.accept(connection)
            }
        }
        nwListener.stateUpdateHandler = { [weak self] state in
            if case .failed = state {
                Task { @MainActor [weak self] in
                    self?.listener?.cancel()
                    self?.listener = nil
                }
            }
        }
        listener = nwListener
        nwListener.start(queue: listenerQueue)
    }

    private func accept(_ connection: NWConnection) {
        let key = ObjectIdentifier(connection)
        activeConnections[key] = connection
        var parser = ScreenSharePacketParser()

        connection.stateUpdateHandler = { [weak self] state in
            if case .failed = state {
                Task { @MainActor [weak self] in
                    self?.activeConnections.removeValue(forKey: key)
                }
            } else if case .cancelled = state {
                Task { @MainActor [weak self] in
                    self?.activeConnections.removeValue(forKey: key)
                }
            }
        }
        connection.start(queue: listenerQueue)

        func readLoop() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 262_144) { [weak self] data, _, isComplete, error in
                if let data, !data.isEmpty {
                    let packets = parser.append(data)
                    if !packets.isEmpty {
                        Task { @MainActor [weak self] in
                            for packet in packets {
                                switch packet {
                                case .frame(let jpeg):
                                    self?.receiveFrame(jpeg)
                                case .stop:
                                    self?.receiveStop()
                                }
                            }
                        }
                    }
                }
                if isComplete || error != nil {
                    connection.cancel()
                    Task { @MainActor [weak self] in
                        self?.activeConnections.removeValue(forKey: key)
                    }
                    return
                }
                readLoop()
            }
        }
        readLoop()
    }

    private func registerDarwinObservers() {
        #if !SIDELOAD
        guard !darwinRegistered else { return }
        darwinRegistered = true
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        let observer = Unmanaged.passUnretained(self).toOpaque()
        CFNotificationCenterAddObserver(
            center,
            observer,
            { _, observer, _, _, _ in
                guard let observer else { return }
                let manager = Unmanaged<ScreenShareManager>.fromOpaque(observer).takeUnretainedValue()
                Task { @MainActor in manager.loadAppGroupFrame() }
            },
            ScreenShareWire.darwinFrameNotification as CFString,
            nil,
            .deliverImmediately
        )
        CFNotificationCenterAddObserver(
            center,
            observer,
            { _, observer, _, _, _ in
                guard let observer else { return }
                let manager = Unmanaged<ScreenShareManager>.fromOpaque(observer).takeUnretainedValue()
                Task { @MainActor in manager.receiveStop() }
            },
            ScreenShareWire.darwinStopNotification as CFString,
            nil,
            .deliverImmediately
        )
        #endif
    }

    private func loadAppGroupFrame() {
        #if !SIDELOAD
        guard let dir = FileManager.default
            .containerURL(forSecurityApplicationGroupIdentifier: "group.com.past9.agent.ios")?
            .appending(path: "ScreenShare", directoryHint: .isDirectory) else { return }
        let file = dir.appendingPathComponent("latest.jpg")
        if let data = try? Data(contentsOf: file), !data.isEmpty {
            receiveFrame(data)
        }
        #endif
    }

    func receiveFrame(_ jpeg: Data) {
        guard !jpeg.isEmpty else { return }
        latestFrame = jpeg
        lastFrameAt = Date()
        frameCount += 1
        isSharing = true
        scheduleStaleCheck()
        onFrame?(jpeg)
    }

    func receiveStop() {
        isSharing = false
        staleCheckTask?.cancel()
        staleCheckTask = nil
    }

    private func scheduleStaleCheck() {
        staleCheckTask?.cancel()
        staleCheckTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard !Task.isCancelled, let self else { return }
            if let last = self.lastFrameAt, Date().timeIntervalSince(last) >= 11 {
                self.isSharing = false
            }
        }
    }

    /// Returns a fresh JPEG frame (<= 15 seconds old) when screen sharing is active.
    func freshFrame(maxAgeSeconds: TimeInterval = 15) -> (data: Data, ageSeconds: Int)? {
        guard let data = latestFrame, let at = lastFrameAt else { return nil }
        let age = Date().timeIntervalSince(at)
        guard isSharing || age <= maxAgeSeconds else { return nil }
        return (data, max(0, Int(age.rounded())))
    }

    /// Executes lent node tools (`screen_look`, `screen_status`), matching Android `screen_look` / `browser_look`.
    func execute(tool: String, args: [String: Any], model: ChatModel) async throws -> Any {
        switch tool {
        case "screen_status":
            if let fresh = freshFrame() {
                return [
                    "ok": true,
                    "sharing": true,
                    "readOnly": true,
                    "frames": frameCount,
                    "lastFrameAgeSeconds": fresh.ageSeconds,
                    "note": "iPhone ReplayKit screen sharing is active (read-only)."
                ] as [String: Any]
            }
            return [
                "ok": true,
                "sharing": false,
                "readOnly": true,
                "frames": frameCount,
                "note": "Screen sharing is off. Start 'Share screen with Hina' in Agent or Control Center Screen Recording."
            ] as [String: Any]

        case "screen_look":
            guard let fresh = freshFrame() else {
                return "iPhone screen sharing is not active right now. Ask the user to tap 'Share screen' in Agent (or long-press Screen Recording in Control Center and pick 'Share screen with Hina'). Note: iOS screen sharing is read-only."
            }
            let uploadArgs = try ChatAttachment.upload(name: "iphone-screen.jpg", mime: "image/jpeg", bytes: fresh.data)
            if let saved = try await model.request("files.savePasted", uploadArgs) as? [String: Any],
               let path = saved["path"] as? String, !path.isEmpty {
                return "Here is the iPhone screen (read-only broadcast, \(fresh.ageSeconds)s ago):\n[[image:\(path)]]\nNote: iOS does not allow tapping other apps."
            }
            return [
                "ok": true,
                "readOnly": true,
                "ageSeconds": fresh.ageSeconds,
                "bytes": fresh.data.count
            ] as [String: Any]

        default:
            throw WireError.rejected("Unsupported screen tool: \(tool)")
        }
    }
}

/// Native `RPSystemBroadcastPickerView` wrapper pre-targeted to `Share screen with Hina`.
struct ScreenBroadcastPicker: UIViewRepresentable {
    var tintColor: UIColor = .label

    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 44, height: 44))
        picker.preferredExtension = ScreenShareWire.broadcastExtensionBundleID
        picker.showsMicrophoneButton = false
        picker.tintColor = tintColor
        for subview in picker.subviews {
            if let button = subview as? UIButton {
                button.imageView?.tintColor = tintColor
                button.accessibilityLabel = "Share screen with Hina"
                button.accessibilityIdentifier = "broadcast-picker-button"
            }
        }
        return picker
    }

    func updateUIView(_ uiView: RPSystemBroadcastPickerView, context: Context) {
        uiView.tintColor = tintColor
        for subview in uiView.subviews {
            if let button = subview as? UIButton {
                button.imageView?.tintColor = tintColor
            }
        }
    }
}

/// Clean button pill that triggers the system ReplayKit broadcast picker cleanly in SwiftUI.
struct ShareScreenButton: View {
    @ObservedObject var screenShare: ScreenShareManager
    let palette: Palette
    var compact: Bool = false

    var body: some View {
        ZStack {
            HStack(spacing: compact ? 6 : 8) {
                Circle()
                    .fill(screenShare.isSharing ? Color.green : palette.accent)
                    .frame(width: 8, height: 8)
                Image(systemName: screenShare.isSharing ? "record.circle.fill" : "rectangle.inset.filled.and.person.filled")
                    .font(compact ? .subheadline.weight(.semibold) : .body.weight(.semibold))
                Text(screenShare.isSharing ? "Sharing screen" : "Share screen")
                    .font(compact ? .subheadline.weight(.semibold) : .body.weight(.semibold))
            }
            .foregroundStyle(screenShare.isSharing ? Color.white : palette.ink)
            .padding(.horizontal, compact ? 14 : 18)
            .frame(minHeight: compact ? 40 : 48)
            .background(screenShare.isSharing ? Color.green : palette.surface, in: Capsule())
            .overlay(Capsule().strokeBorder(screenShare.isSharing ? Color.clear : palette.line.opacity(0.6), lineWidth: 0.7))
            .allowsHitTesting(false)

            // Transparent hit-target over the styled pill so tapping opens Apple's ReplayKit broadcast sheet directly.
            ScreenBroadcastPicker(tintColor: .clear)
                .frame(minWidth: compact ? 140 : 180, minHeight: compact ? 40 : 48)
                .opacity(0.02)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(screenShare.isSharing ? "Screen sharing active" : "Share screen with Hina")
        .accessibilityIdentifier("share-screen-button")
    }
}
