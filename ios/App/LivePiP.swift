import AgentProtocol
import AVFoundation
import AVKit
import CoreGraphics
import CoreMedia
import CoreVideo
import SwiftUI
import UIKit

/// Renders Hina's compact 1:1 Picture-in-Picture chip into reusable BGRA `CVPixelBuffer` frames.
/// Mascot face ONLY in the user's accent colour with a subtle listening/speaking pulse — zero captions or text.
final class LiveChipRenderer {
    let side: Int = 240
    private var pool: CVPixelBufferPool?
    private let colorSpace = CGColorSpaceCreateDeviceRGB()

    init() {
        let poolAttrs: [String: Any] = [
            kCVPixelBufferPoolMinimumBufferCountKey as String: 3
        ]
        let pixelAttrs: [String: Any] = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: side,
            kCVPixelBufferHeightKey as String: side,
            kCVPixelBufferCGImageCompatibilityKey as String: true,
            kCVPixelBufferCGBitmapContextCompatibilityKey as String: true,
            kCVPixelBufferIOSurfacePropertiesKey as String: [:] as [String: Any]
        ]
        CVPixelBufferPoolCreate(kCFAllocatorDefault, poolAttrs as CFDictionary, pixelAttrs as CFDictionary, &pool)
    }

    func makeSampleBuffer(
        phase: LiveCallPhase,
        muted: Bool,
        outputLevel: Double,
        screenSharing: Bool,
        dark: Bool,
        accent: Accent,
        mascotID: String,
        time: Double,
        reduceMotion: Bool
    ) -> CMSampleBuffer? {
        guard let pool else { return nil }
        var maybeBuffer: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &maybeBuffer) == kCVReturnSuccess,
              let pixelBuffer = maybeBuffer else { return nil }

        CVPixelBufferLockBaseAddress(pixelBuffer, [])
        defer { CVPixelBufferUnlockBaseAddress(pixelBuffer, []) }

        guard let base = CVPixelBufferGetBaseAddress(pixelBuffer) else { return nil }
        let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        guard let ctx = CGContext(
            data: base,
            width: side,
            height: side,
            bitsPerComponent: 8,
            bytesPerRow: bytesPerRow,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else { return nil }

        // Flip to top-left origin so Mascot coordinates (0..1000 top-down) draw upright.
        ctx.translateBy(x: 0, y: CGFloat(side))
        ctx.scaleBy(x: 1, y: -1)

        let w = CGFloat(side)
        let center = CGPoint(x: w * 0.5, y: w * 0.5)
        let metrics = LivePiPVisualMetrics.compute(
            phase: phase,
            muted: muted,
            outputLevel: outputLevel,
            time: time,
            screenSharing: screenSharing,
            reduceMotion: reduceMotion
        )

        let primary = accent.rgb(dark, 0)
        let onPrimary = accent.rgb(dark, 1)
        let primaryColor = CGColor(colorSpace: colorSpace, components: [primary.r, primary.g, primary.b, 1.0])!
        let onPrimaryColor = CGColor(colorSpace: colorSpace, components: [onPrimary.r, onPrimary.g, onPrimary.b, 1.0])!

        // 1. Clean canvas background matching dark/light app theme.
        let backgroundChannels: [UInt8] = dark ? [0x13, 0x12, 0x18] : [0xFA, 0xF8, 0xF4]
        let backgroundComponents = backgroundChannels.map { CGFloat($0) / 255 } + [1]
        ctx.setFillColor(CGColor(colorSpace: colorSpace, components: backgroundComponents)!)
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: w))

        // 2. Subtle ambient radial glow behind the mascot in the user's accent colour.
        let glowAlpha = CGFloat(muted ? 0.08 : (phase == .speaking ? 0.28 : 0.18))
        let glowColors = [
            CGColor(colorSpace: colorSpace, components: [primary.r, primary.g, primary.b, glowAlpha])!,
            CGColor(colorSpace: colorSpace, components: [primary.r, primary.g, primary.b, 0.0])!
        ] as CFArray
        if let gradient = CGGradient(colorsSpace: colorSpace, colors: glowColors, locations: [0.0, 1.0]) {
            ctx.drawRadialGradient(
                gradient,
                startCenter: center,
                startRadius: 8,
                endCenter: center,
                endRadius: w * 0.48,
                options: [.drawsBeforeStartLocation]
            )
        }

        // 3. Subtle listening / speaking pulse rings.
        if metrics.outerRingAlpha > 0.01 {
            let outerR = w * 0.41 * CGFloat(metrics.ringScale)
            ctx.setStrokeColor(CGColor(colorSpace: colorSpace, components: [primary.r, primary.g, primary.b, CGFloat(metrics.outerRingAlpha)])!)
            ctx.setLineWidth(2.0)
            ctx.strokeEllipse(in: CGRect(x: center.x - outerR, y: center.y - outerR, width: outerR * 2, height: outerR * 2))
        }
        let innerR = w * 0.34 * CGFloat(metrics.ringScale)
        ctx.setStrokeColor(CGColor(colorSpace: colorSpace, components: [primary.r, primary.g, primary.b, CGFloat(metrics.ringAlpha)])!)
        ctx.setLineWidth(phase == .speaking ? 3.5 : 2.2)
        ctx.strokeEllipse(in: CGRect(x: center.x - innerR, y: center.y - innerR, width: innerR * 2, height: innerR * 2))

        // 4. Hina's mascot face centered in the 1:1 chip.
        let mascot = Mascot.named(mascotID)
        let shapeKey = (phase == .speaking && !reduceMotion) ? mascot.busy : mascot.rest
        let mascotBox = w * 0.56 * CGFloat(metrics.mascotScale)
        let origin = CGPoint(x: center.x - mascotBox * 0.5, y: center.y - mascotBox * 0.5)

        ctx.saveGState()
        ctx.setAlpha(CGFloat(metrics.mascotAlpha))
        ctx.translateBy(x: origin.x, y: origin.y)
        ctx.scaleBy(x: mascotBox / 1000.0, y: mascotBox / 1000.0)

        if let path = Mascot.cgPaths[shapeKey] {
            ctx.addPath(path)
            ctx.setFillColor(primaryColor)
            ctx.fillPath()
        }

        // Mascot eyes (same proportions as Shared/Look.swift Mark).
        ctx.setFillColor(onPrimaryColor)
        for eyeX in [332.0, 582.0] {
            ctx.fillEllipse(in: CGRect(x: eyeX, y: 426.0, width: 86.0, height: 128.0))
        }

        // Animated speaking mouth pill matching Android LiveFace.
        if metrics.mouthOpen > 0.01 {
            let mouthW: CGFloat = 210.0
            let mouthH: CGFloat = 34.0 + 146.0 * CGFloat(metrics.mouthOpen)
            let mouthRect = CGRect(x: 500.0 - mouthW * 0.5, y: 650.0 - mouthH * 0.5, width: mouthW, height: mouthH)
            let mouthPath = CGPath(roundedRect: mouthRect, cornerWidth: mouthH * 0.5, cornerHeight: mouthH * 0.5, transform: nil)
            ctx.addPath(mouthPath)
            ctx.setFillColor(onPrimaryColor)
            ctx.fillPath()
        }
        ctx.restoreGState()

        // 5. Minimal status dots (no text): muted slash badge or active screen-share dot.
        if metrics.showMutedBadge {
            let badgeR: CGFloat = 15
            let bx = w - 26
            let by = w - 26
            ctx.setFillColor(CGColor(colorSpace: colorSpace, components: [0.85, 0.22, 0.20, 0.95])!)
            ctx.fillEllipse(in: CGRect(x: bx - badgeR, y: by - badgeR, width: badgeR * 2, height: badgeR * 2))
            ctx.setStrokeColor(CGColor(colorSpace: colorSpace, components: [1, 1, 1, 1])!)
            ctx.setLineWidth(3.0)
            ctx.setLineCap(.round)
            ctx.move(to: CGPoint(x: bx - 6, y: by - 6))
            ctx.addLine(to: CGPoint(x: bx + 6, y: by + 6))
            ctx.strokePath()
        }
        if metrics.showScreenDot {
            let dotR: CGFloat = 9
            let dx = w - 24
            let dy: CGFloat = 24
            ctx.setFillColor(CGColor(colorSpace: colorSpace, components: [0.18, 0.80, 0.44, 1.0])!)
            ctx.fillEllipse(in: CGRect(x: dx - dotR, y: dy - dotR, width: dotR * 2, height: dotR * 2))
        }

        var formatDesc: CMVideoFormatDescription?
        guard CMVideoFormatDescriptionCreateForImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescriptionOut: &formatDesc
        ) == noErr, let desc = formatDesc else { return nil }

        let pts = CMTime(seconds: time, preferredTimescale: 600)
        var timing = CMSampleTimingInfo(duration: CMTime(value: 50, timescale: 600), presentationTimeStamp: pts, decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        guard CMSampleBufferCreateReadyWithImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescription: desc,
            sampleTiming: &timing,
            sampleBufferOut: &sample
        ) == noErr, let out = sample else { return nil }

        if let attachments = CMSampleBufferGetSampleAttachmentsArray(out, createIfNecessary: true) {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(
                dict,
                Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
            )
        }
        return out
    }
}

/// Host UIView whose backing layer IS `AVSampleBufferDisplayLayer`.
final class SampleBufferHostView: UIView {
    override class var layerClass: AnyClass { AVSampleBufferDisplayLayer.self }
    var displayLayer: AVSampleBufferDisplayLayer { layer as! AVSampleBufferDisplayLayer }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isUserInteractionEnabled = false
        displayLayer.videoGravity = .resizeAspectFill
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
}

/// Manages the compact 1:1 Hina Picture-in-Picture chip during a live call.
/// Works on free sideloaded builds (uses only `UIBackgroundModes: [audio]`, no restricted Apple entitlements).
@MainActor
final class LivePiPController: NSObject, ObservableObject {
    @Published private(set) var isSupported = AVPictureInPictureController.isPictureInPictureSupported()
    @Published private(set) var isActive = false
    @Published private(set) var isPossible = false

    let hostView = SampleBufferHostView(frame: CGRect(x: 0, y: 0, width: 44, height: 44))

    private var pipController: AVPictureInPictureController?
    private var possibleObservation: NSKeyValueObservation?
    private let renderer = LiveChipRenderer()
    private var pumpTask: Task<Void, Never>?
    private var callActive = false
    private var stateProvider: (() -> ChipState)?
    private var onRestoreUI: (() -> Void)?

    struct ChipState {
        var active: Bool
        var phase: LiveCallPhase
        var muted: Bool
        var outputLevel: Double
        var screenSharing: Bool
    }

    override init() {
        super.init()
        configureController()
    }

    private func configureController() {
        guard AVPictureInPictureController.isPictureInPictureSupported() else {
            isSupported = false
            return
        }
        let source = AVPictureInPictureController.ContentSource(
            sampleBufferDisplayLayer: hostView.displayLayer,
            playbackDelegate: self
        )
        let controller = AVPictureInPictureController(contentSource: source)
        controller.delegate = self
        controller.requiresLinearPlayback = true
        controller.canStartPictureInPictureAutomaticallyFromInline = false
        possibleObservation = controller.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { [weak self] ctrl, _ in
            let possible = ctrl.isPictureInPicturePossible
            Task { @MainActor [weak self] in
                self?.isPossible = possible
            }
        }
        pipController = controller
        isSupported = true
    }

    func bind(stateProvider: @escaping () -> ChipState, onRestoreUI: @escaping () -> Void) {
        self.stateProvider = stateProvider
        self.onRestoreUI = onRestoreUI
    }

    func setCallActive(_ active: Bool) {
        callActive = active
        pipController?.canStartPictureInPictureAutomaticallyFromInline = active
        if active {
            primeFrames()
            startPump()
            pipController?.invalidatePlaybackState()
        } else {
            stopPiP()
            stopPump()
            hostView.displayLayer.flushAndRemoveImage()
        }
    }

    func togglePiP() {
        guard let pipController else { return }
        if pipController.isPictureInPictureActive {
            pipController.stopPictureInPicture()
        } else if callActive {
            primeFrames()
            pipController.invalidatePlaybackState()
            if pipController.isPictureInPicturePossible {
                pipController.startPictureInPicture()
            }
        }
    }

    func stopPiP() {
        if pipController?.isPictureInPictureActive == true {
            pipController?.stopPictureInPicture()
        }
    }

    private func primeFrames() {
        enqueueCurrentFrame()
        enqueueCurrentFrame()
    }

    private func startPump() {
        guard pumpTask == nil else { return }
        pumpTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.callActive else { break }
                self.enqueueCurrentFrame()
                try? await Task.sleep(for: .milliseconds(83))
            }
        }
    }

    private func stopPump() {
        pumpTask?.cancel()
        pumpTask = nil
    }

    private func enqueueCurrentFrame() {
        let layer = hostView.displayLayer
        if layer.status == .failed {
            layer.flush()
        }
        let state = stateProvider?() ?? ChipState(active: callActive, phase: .listening, muted: false, outputLevel: 0, screenSharing: false)
        let dark = hostView.traitCollection.userInterfaceStyle == .dark
        let accent = Look.accent
        let mascotID = Look.mascotID
        let reduceMotion = UIAccessibility.isReduceMotionEnabled
        let now = CACurrentMediaTime()

        guard let sample = renderer.makeSampleBuffer(
            phase: state.phase,
            muted: state.muted,
            outputLevel: state.outputLevel,
            screenSharing: state.screenSharing,
            dark: dark,
            accent: accent,
            mascotID: mascotID,
            time: now,
            reduceMotion: reduceMotion
        ) else { return }

        layer.enqueue(sample)
    }
}

extension LivePiPController: AVPictureInPictureControllerDelegate {
    nonisolated func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in self.isActive = true }
    }

    nonisolated func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        Task { @MainActor in self.isActive = false }
    }

    nonisolated func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        Task { @MainActor in self.isActive = false }
    }

    nonisolated func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        Task { @MainActor in
            self.onRestoreUI?()
            completionHandler(true)
        }
    }
}

extension LivePiPController: AVPictureInPictureSampleBufferPlaybackDelegate {
    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, setPlaying playing: Bool) {
        // Keep the live Hina chip active; tapping restore opens the call sheet.
        Task { @MainActor in
            pictureInPictureController.invalidatePlaybackState()
        }
    }

    nonisolated func pictureInPictureControllerTimeRangeForPlayback(_ pictureInPictureController: AVPictureInPictureController) -> CMTimeRange {
        CMTimeRange(start: .zero, duration: .positiveInfinity)
    }

    nonisolated func pictureInPictureControllerIsPlaybackPaused(_ pictureInPictureController: AVPictureInPictureController) -> Bool {
        false
    }

    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {
        // 1:1 buffer scales cleanly to any PiP size iOS chooses.
    }

    nonisolated func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, skipByInterval skipInterval: CMTime, completion: @escaping () -> Void) {
        completion()
    }

    nonisolated func pictureInPictureControllerShouldProhibitBackgroundAudioPlayback(_ pictureInPictureController: AVPictureInPictureController) -> Bool {
        false
    }
}

/// Mounts the PiP `AVSampleBufferDisplayLayer` unobtrusively inside `RootView` so PiP stays attached across sheets.
struct LivePiPHostView: UIViewRepresentable {
    let controller: LivePiPController

    func makeUIView(context: Context) -> UIView {
        let container = UIView(frame: CGRect(x: 0, y: 0, width: 44, height: 44))
        container.backgroundColor = .clear
        container.isUserInteractionEnabled = false
        container.alpha = 0.02
        let host = controller.hostView
        host.frame = container.bounds
        host.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        container.addSubview(host)
        return container
    }

    func updateUIView(_ uiView: UIView, context: Context) {}
}
