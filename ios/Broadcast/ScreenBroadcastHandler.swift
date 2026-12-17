import AgentProtocol
import CoreImage
import CoreMedia
import Foundation
import ImageIO
import Network
import ReplayKit

/// ReplayKit Broadcast Upload Extension ("Share screen with Hina").
/// Streams low-fps downscaled JPEG frames (~1 fps, max 720px longest edge) while staying well under iOS's 50 MB
/// Broadcast Extension memory limit. Uses loopback TCP (127.0.0.1:47789) so it works on free sideloaded builds
/// without App Groups, and ALSO writes to the App Group container when available on paid builds.
final class ScreenBroadcastHandler: RPBroadcastSampleHandler, @unchecked Sendable {
    private let workQueue = DispatchQueue(label: "com.past9.agent.ios.broadcast.work", qos: .userInitiated)
    private let ciContext = CIContext(options: [
        .useSoftwareRenderer: false,
        .cacheIntermediates: false
    ])
    private let colorSpace = CGColorSpaceCreateDeviceRGB()

    private var throttle = ScreenShareThrottle(minInterval: 1.0)
    private var connection: NWConnection?
    private var connectionReady = false
    private var connecting = false
    private var sendInFlight = false
    private var stopped = false

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        workQueue.async { [weak self] in
            guard let self else { return }
            self.stopped = false
            self.throttle.reset()
            self.connectLoopbackIfNeeded()
        }
    }

    override func broadcastPaused() {
        // Keep connection ready for resume.
    }

    override func broadcastResumed() {
        workQueue.async { [weak self] in
            self?.throttle.reset()
            self?.connectLoopbackIfNeeded()
        }
    }

    override func broadcastFinished() {
        workQueue.sync {
            stopped = true
            let stopPacket = ScreenShareWire.encodeStop()
            if let conn = connection, connectionReady {
                let sem = DispatchSemaphore(value: 0)
                conn.send(content: stopPacket, completion: .contentProcessed { _ in
                    sem.signal()
                })
                _ = sem.wait(timeout: .now() + .milliseconds(250))
            }
            connection?.cancel()
            connection = nil
            connectionReady = false
            connecting = false
            writeAppGroupStop()
        }
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video else { return }
        let now = CFAbsoluteTimeGetCurrent()

        // Fast drop off the ReplayKit capture callback without copying pixel buffers.
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }

        workQueue.sync {
            guard !stopped, !sendInFlight else { return }
            guard throttle.shouldAccept(at: now) else { return }

            autoreleasepool {
                guard let jpeg = encodeJPEG(from: pixelBuffer) else { return }
                writeAppGroupFrame(jpeg)
                sendLoopbackFrame(jpeg)
            }
        }
    }

    private func encodeJPEG(from pixelBuffer: CVPixelBuffer) -> Data? {
        let width = CVPixelBufferGetWidth(pixelBuffer)
        let height = CVPixelBufferGetHeight(pixelBuffer)
        guard width > 0, height > 0 else { return nil }

        let target = ScreenShareScaler.scaledSize(width: width, height: height, maxLongestEdge: 720)
        var image = CIImage(cvPixelBuffer: pixelBuffer)
        if target.width != width || target.height != height {
            let sx = CGFloat(target.width) / CGFloat(width)
            let sy = CGFloat(target.height) / CGFloat(height)
            image = image.transformed(by: CGAffineTransform(scaleX: sx, y: sy))
        }

        let options: [CIImageRepresentationOption: Any] = [
            kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: 0.55
        ]
        return ciContext.jpegRepresentation(of: image, colorSpace: colorSpace, options: options)
    }

    private func connectLoopbackIfNeeded() {
        guard !stopped, !connectionReady, !connecting else { return }
        guard let port = NWEndpoint.Port(rawValue: ScreenShareWire.loopbackPort) else { return }
        connecting = true
        connection?.cancel()

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        let conn = NWConnection(host: .ipv4(.loopback), port: port, using: params)
        conn.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.connecting = false
                self.connectionReady = true
            case .failed, .cancelled:
                self.connecting = false
                self.connectionReady = false
                if self.connection === conn {
                    self.connection = nil
                }
            default:
                break
            }
        }
        connection = conn
        conn.start(queue: workQueue)
    }

    private func sendLoopbackFrame(_ jpeg: Data) {
        guard let packet = ScreenShareWire.encodeFrame(jpeg) else { return }
        if !connectionReady {
            connectLoopbackIfNeeded()
            return
        }
        guard let conn = connection else { return }
        sendInFlight = true
        conn.send(content: packet, completion: .contentProcessed { [weak self] error in
            guard let self else { return }
            self.sendInFlight = false
            if error != nil {
                self.connectionReady = false
                self.connection?.cancel()
                self.connection = nil
            }
        })
    }

    // MARK: - App Group transport (Paid Apple Developer builds)

    private func appGroupDirectory() -> URL? {
        #if SIDELOAD
        return nil
        #else
        return FileManager.default
            .containerURL(forSecurityApplicationGroupIdentifier: "group.com.past9.agent.ios")?
            .appending(path: "ScreenShare", directoryHint: .isDirectory)
        #endif
    }

    private func writeAppGroupFrame(_ jpeg: Data) {
        guard let dir = appGroupDirectory() else { return }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let target = dir.appendingPathComponent("latest.jpg")
        try? jpeg.write(to: target, options: .atomic)
        postDarwinNotification(ScreenShareWire.darwinFrameNotification)
    }

    private func writeAppGroupStop() {
        guard let dir = appGroupDirectory() else { return }
        try? FileManager.default.removeItem(at: dir.appendingPathComponent("latest.jpg"))
        postDarwinNotification(ScreenShareWire.darwinStopNotification)
    }

    private func postDarwinNotification(_ name: String) {
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        CFNotificationCenterPostNotification(center, CFNotificationName(name as CFString), nil, nil, true)
    }
}
