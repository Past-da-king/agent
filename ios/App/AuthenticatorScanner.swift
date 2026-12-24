import AVFoundation
import AgentProtocol
import SwiftUI
import UIKit
import VisionKit

/// What the add flow made of a scanned QR code.
enum ScanVerdict {
    /// Saved. The text is the success line, like "GitHub added".
    case added(String)
    /// Saved one part of a multi-QR export; keep the camera running for the next.
    case more(String)
    /// Not usable. The text says why and what to look for instead.
    case rejected(String)
}

/// The Authenticator's camera: a custom viewfinder over VisionKit's live QR recognition.
struct AuthenticatorScanner: View {
    let palette: Palette
    let onCode: (String) -> ScanVerdict
    let enterKey: () -> Void
    let finished: () -> Void

    private enum Camera: Equatable { case checking, live, denied, unsupported }

    @Environment(\.accessibilityReduceMotion) private var quiet
    @Environment(\.openURL) private var openURL
    @State private var camera = Camera.checking
    @State private var look = ScanLook.searching
    @State private var message: String?
    @State private var note: String?
    @State private var success = ""
    @State private var torch = false
    @State private var shakes: CGFloat = 0
    @State private var cleared: Task<Void, Never>?
    @State private var accepted = 0
    @State private var refused = 0

    private var darkTone: Palette { Palette(dark: true, colors: palette.colors) }

    var body: some View {
        ZStack {
            darkTone.canvas.ignoresSafeArea()
            switch camera {
            case .live:
                CodeScanner(active: look != .success, found: handle, unavailable: { camera = .unsupported })
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
                Viewfinder(look: look, palette: palette, shakes: shakes)
                    .ignoresSafeArea()
                controls
            case .checking:
                ProgressView().tint(darkTone.ink)
            case .denied, .unsupported:
                fallback
            }
        }
        .task { await prepare() }
        .onDisappear {
            cleared?.cancel()
            if torch { Torch.set(false) }
        }
        .sensoryFeedback(.success, trigger: accepted)
        .sensoryFeedback(.error, trigger: refused)
    }

    private var controls: some View {
        VStack(spacing: 14) {
            Spacer()
            panel
            HStack(spacing: 12) {
                if Torch.available {
                    Button {
                        torch.toggle()
                        Torch.set(torch)
                    } label: {
                        Image(systemName: torch ? "flashlight.on.fill" : "flashlight.off.fill")
                            .font(.title3.weight(.semibold))
                            .frame(width: 56, height: 56)
                            .foregroundStyle(torch ? darkTone.canvas : darkTone.ink)
                            .background(torch ? AnyShapeStyle(darkTone.ink) : AnyShapeStyle(.ultraThinMaterial), in: Circle())
                            .contentTransition(.symbolEffect(.replace))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(torch ? "Turn off light" : "Turn on light")
                }
                Button(action: enterKey) {
                    Label("Enter key instead", systemImage: "keyboard")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 56)
                        .foregroundStyle(darkTone.ink)
                        .background(.ultraThinMaterial, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("authenticator-scan-manual")
            }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 12)
        .animation(quiet ? nil : .spring(duration: 0.4, bounce: 0.3), value: look)
        .animation(quiet ? nil : .spring(duration: 0.4, bounce: 0.3), value: message)
    }

    @ViewBuilder private var panel: some View {
        let tint = look == .rejected ? palette.colorForReview : look == .success ? palette.accent : darkTone.ink
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: look == .rejected ? "exclamationmark.triangle.fill" : look == .success ? "checkmark.circle.fill" : "qrcode")
                .font(.title3.weight(.semibold))
                .foregroundStyle(tint)
                .contentTransition(.symbolEffect(.replace))
            VStack(alignment: .leading, spacing: 3) {
                Text(headline).font(.headline).foregroundStyle(darkTone.ink)
                Text(detail).font(.subheadline).foregroundStyle(darkTone.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(tint.opacity(look == .searching ? 0.12 : 0.6), lineWidth: 1))
        .accessibilityElement(children: .combine)
        .id(headline + detail)
        .transition(quiet ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    }

    private var headline: String {
        switch look {
        case .success: success
        case .rejected: "Not a sign-in QR code"
        case .searching: note == nil ? "Point at the QR code" : "Ready for the next one"
        }
    }

    private var detail: String {
        switch look {
        case .success: "Your codes are ready."
        case .rejected: message ?? ""
        case .searching: note ?? "Use the one a site shows when you turn on an authenticator app, or a Google Authenticator export."
        }
    }

    private var fallback: some View {
        let denied = camera == .denied
        let dark = Palette(dark: true, colors: palette.colors)
        return VStack(spacing: 18) {
            Spacer()
            ZStack {
                Cookie().fill(dark.accentSurface.opacity(0.22))
                Image(systemName: denied ? "camera.badge.ellipsis" : "camera.fill")
                    .font(.system(size: 40, weight: .medium))
                    .foregroundStyle(dark.accent)
            }
            .frame(width: 112, height: 112)
            .accessibilityHidden(true)
            Text(denied ? "Camera access is off" : "Camera isn't available here")
                .font(.title2.bold()).foregroundStyle(darkTone.ink).multilineTextAlignment(.center)
            Text(denied ? "Allow camera access for Agent in Settings to scan QR codes. You can also type the setup key instead."
                        : "Type the setup key instead. Sites show it next to the QR code, often under \u{201C}Can't scan it?\u{201D}")
                .font(.body).foregroundStyle(darkTone.muted).multilineTextAlignment(.center)
                .padding(.horizontal, 12)
            Spacer()
            VStack(spacing: 10) {
                Button(action: enterKey) { Label("Enter key instead", systemImage: "keyboard") }
                    .buttonStyle(FilledButton(palette: dark))
                    .accessibilityIdentifier("authenticator-scan-manual")
                if denied, let settings = URL(string: UIApplication.openSettingsURLString) {
                    Button("Open Settings") { openURL(settings) }
                        .font(.body.weight(.semibold)).foregroundStyle(darkTone.ink)
                        .frame(maxWidth: .infinity, minHeight: 48)
                }
            }
        }
        .padding(24)
    }

    private func prepare() async {
        #if targetEnvironment(simulator)
        camera = .unsupported
        return
        #else
        guard DataScannerViewController.isSupported else { camera = .unsupported; return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: break
        case .notDetermined:
            guard await AVCaptureDevice.requestAccess(for: .video) else { camera = .denied; return }
        default:
            camera = .denied
            return
        }
        camera = DataScannerViewController.isAvailable ? .live : .unsupported
        #endif
    }

    private func handle(_ text: String) {
        guard look != .success else { return }
        cleared?.cancel()
        switch onCode(text) {
        case .added(let line):
            success = line
            message = nil
            accepted += 1
            if torch { torch = false; Torch.set(false) }
            withAnimation(quiet ? nil : .spring(duration: 0.55, bounce: 0.4)) { look = .success }
            AccessibilityNotification.Announcement(line).post()
            cleared = Task {
                try? await Task.sleep(for: .milliseconds(quiet ? 500 : 1100))
                guard !Task.isCancelled else { return }
                finished()
            }
        case .more(let line):
            note = line
            message = nil
            accepted += 1
            look = .searching
            AccessibilityNotification.Announcement(line).post()
        case .rejected(let reason):
            message = reason
            refused += 1
            look = .rejected
            withAnimation(quiet ? nil : .linear(duration: 0.45)) { shakes += 1 }
            AccessibilityNotification.Announcement(reason).post()
            cleared = Task {
                try? await Task.sleep(for: .seconds(5))
                guard !Task.isCancelled else { return }
                look = .searching
                message = nil
            }
        }
    }
}

fileprivate enum ScanLook: Equatable { case searching, rejected, success }

/// Corner brackets over a dimmed camera, cut out in the app's rounded shape. On success the
/// brackets spring shut into a filled square carrying a check.
private struct Viewfinder: View {
    let look: ScanLook
    let palette: Palette
    let shakes: CGFloat
    @Environment(\.accessibilityReduceMotion) private var quiet
    private var darkTone: Palette { Palette(dark: true, colors: palette.colors) }
    @State private var breathe = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width - 96, 290)
            let radius = side * 0.17
            let success = look == .success
            let tint = look == .rejected ? palette.colorForReview : success ? palette.accent : darkTone.ink
            ZStack {
                Rectangle()
                    .fill(darkTone.canvas.opacity(0.5))
                    .overlay {
                        RoundedRectangle(cornerRadius: radius, style: .continuous)
                            .frame(width: side, height: side)
                            .offset(y: -geo.size.height * 0.08)
                            .blendMode(.destinationOut)
                    }
                    .compositingGroup()
                ZStack {
                    RoundedRectangle(cornerRadius: radius, style: .continuous)
                        .fill(palette.accent.opacity(success ? 0.92 : 0))
                    Brackets(closure: success ? 1 : 0, radius: radius)
                        .stroke(tint, style: StrokeStyle(lineWidth: 6, lineCap: .round, lineJoin: .round))
                    if success {
                        Image(systemName: "checkmark")
                            .font(.system(size: side * 0.28, weight: .bold))
                            .foregroundStyle(palette.onAccent)
                            .transition(quiet ? .opacity : .scale(scale: 0.3).combined(with: .opacity))
                    }
                }
                .frame(width: side, height: side)
                .scaleEffect(success ? 0.86 : (breathe ? 1.03 : 1))
                .modifier(Shake(animatableData: shakes))
                .offset(y: -geo.size.height * 0.08)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .onAppear {
            guard !quiet else { return }
            withAnimation(.easeInOut(duration: 1.5).repeatForever(autoreverses: true)) { breathe = true }
        }
        .accessibilityHidden(true)
    }
}

/// Four rounded corner brackets. `closure` 1 stretches the arms until they meet as one rounded square.
struct Brackets: Shape {
    var closure: CGFloat
    var radius: CGFloat
    var animatableData: CGFloat {
        get { closure }
        set { closure = newValue }
    }

    func path(in rect: CGRect) -> Path {
        let r = min(radius, min(rect.width, rect.height) / 2)
        let reachX = r + (rect.width / 2 - r) * (0.32 + 0.68 * closure)
        let reachY = r + (rect.height / 2 - r) * (0.32 + 0.68 * closure)
        var path = Path()
        let corners: [(CGPoint, CGPoint, CGPoint)] = [
            (CGPoint(x: rect.minX, y: rect.minY + reachY), CGPoint(x: rect.minX, y: rect.minY), CGPoint(x: rect.minX + reachX, y: rect.minY)),
            (CGPoint(x: rect.maxX - reachX, y: rect.minY), CGPoint(x: rect.maxX, y: rect.minY), CGPoint(x: rect.maxX, y: rect.minY + reachY)),
            (CGPoint(x: rect.maxX, y: rect.maxY - reachY), CGPoint(x: rect.maxX, y: rect.maxY), CGPoint(x: rect.maxX - reachX, y: rect.maxY)),
            (CGPoint(x: rect.minX + reachX, y: rect.maxY), CGPoint(x: rect.minX, y: rect.maxY), CGPoint(x: rect.minX, y: rect.maxY - reachY)),
        ]
        for (start, corner, end) in corners {
            path.move(to: start)
            path.addArc(tangent1End: corner, tangent2End: end, radius: r)
            path.addLine(to: end)
        }
        return path
    }
}

/// A short side-to-side shake; each whole step of `animatableData` is one shake.
struct Shake: GeometryEffect {
    var travel: CGFloat = 9
    var animatableData: CGFloat

    init(animatableData: CGFloat) { self.animatableData = animatableData }

    func effectValue(size: CGSize) -> ProjectionTransform {
        ProjectionTransform(CGAffineTransform(translationX: travel * sin(animatableData * .pi * 4), y: 0))
    }
}

enum Torch {
    static var available: Bool { AVCaptureDevice.default(for: .video)?.hasTorch == true }

    static func set(_ on: Bool) {
        guard let device = AVCaptureDevice.default(for: .video), device.hasTorch else { return }
        do {
            try device.lockForConfiguration()
            device.torchMode = on ? .on : .off
            device.unlockForConfiguration()
        } catch {}
    }
}

/// VisionKit QR recognition that keeps running after a code it does not want, unlike the pairing
/// scanner, and ignores the same code repeating while it stays in frame.
struct CodeScanner: UIViewControllerRepresentable {
    var active: Bool
    let found: (String) -> Void
    let unavailable: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(found: found, unavailable: unavailable) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                                qualityLevel: .balanced, recognizesMultipleItems: false,
                                                isHighFrameRateTrackingEnabled: false, isPinchToZoomEnabled: true,
                                                isGuidanceEnabled: false, isHighlightingEnabled: false)
        scanner.delegate = context.coordinator
        return scanner
    }

    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {
        context.coordinator.found = found
        context.coordinator.unavailable = unavailable
        let coordinator = context.coordinator
        if active && !scanner.isScanning && !coordinator.starting {
            coordinator.starting = true
            Task { @MainActor in
                defer { coordinator.starting = false }
                do { try scanner.startScanning() } catch { coordinator.unavailable() }
            }
        } else if !active && scanner.isScanning {
            scanner.stopScanning()
        }
    }

    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        scanner.stopScanning()
    }

    @MainActor final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        var found: (String) -> Void
        var unavailable: () -> Void
        var starting = false
        private var last = ""
        private var seen = Date.distantPast

        init(found: @escaping (String) -> Void, unavailable: @escaping () -> Void) {
            self.found = found
            self.unavailable = unavailable
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for item in addedItems {
                guard case let .barcode(code) = item, let text = code.payloadStringValue else { continue }
                if text == last && Date().timeIntervalSince(seen) < 3 { continue }
                last = text
                seen = Date()
                found(text)
                return
            }
        }

        func dataScanner(_ dataScanner: DataScannerViewController,
                         becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
            unavailable()
        }
    }
}
