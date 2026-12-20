import SwiftUI

/// Hina's face for widgets, Live Activities and the Dynamic Island: the mascot he chose in Settings (never a fixed one),
/// with eyes that say the state. Asleep, glancing at her work, wide-eyed at something that needs him, smiling when a job
/// lands, and listening (wide eyes looking up, mouth open) on the Talk widgets.
struct HinaFace: View {
    var mood: PulseSnapshot.Mood
    var look: CGSize = .zero
    var body_: Color
    var eye: Color
    var listening = false
    var mascot: String = Look.currentMascot

    var body: some View {
        let item = Mascot.named(mascot)
        let shapeName = mood == .busy && !listening ? item.busy : item.rest
        Canvas { context, bounds in
            context.scaleBy(x: bounds.width / 1000, y: bounds.height / 1000)
            if let path = Mascot.paths[shapeName] { context.fill(path, with: .color(body_)) }
            let centres: [CGFloat] = [375, 625]
            if listening {
                for x in centres {
                    let cx = x + look.width * 34, cy = 490 + look.height * 40
                    context.fill(Path(ellipseIn: CGRect(x: cx - 50, y: cy - 76, width: 100, height: 152)), with: .color(eye))
                    context.fill(Path(ellipseIn: CGRect(x: cx + 1, y: cy - 38, width: 28, height: 28)), with: .color(body_.opacity(0.6)))
                }
                context.fill(Path(ellipseIn: CGRect(x: 466, y: 614, width: 68, height: 52)), with: .color(eye.opacity(0.9)))
                return
            }
            switch mood {
            case .sleep:
                for x in centres {
                    var lid = Path()
                    lid.move(to: CGPoint(x: x - 46, y: 500))
                    lid.addQuadCurve(to: CGPoint(x: x + 46, y: 500), control: CGPoint(x: x, y: 540))
                    context.stroke(lid, with: .color(eye), style: StrokeStyle(lineWidth: 30, lineCap: .round))
                }
            case .happy:
                for x in centres {
                    var arc = Path()
                    arc.move(to: CGPoint(x: x - 44, y: 520))
                    arc.addQuadCurve(to: CGPoint(x: x + 44, y: 520), control: CGPoint(x: x, y: 448))
                    context.stroke(arc, with: .color(eye), style: StrokeStyle(lineWidth: 30, lineCap: .round))
                    context.fill(Path(ellipseIn: CGRect(x: x + (x < 500 ? -86 : -6), y: 588, width: 92, height: 44)),
                                 with: .color(Color(red: 1, green: 0.56, blue: 0.69).opacity(0.38)))
                }
            case .busy, .alert:
                let rx: CGFloat = mood == .alert ? 50 : 43, ry: CGFloat = mood == .alert ? 76 : 64
                for x in centres {
                    let cx = x + look.width * 34, cy = 490 + look.height * 40
                    context.fill(Path(ellipseIn: CGRect(x: cx - rx, y: cy - ry, width: rx * 2, height: ry * 2)), with: .color(eye))
                    if mood == .alert {
                        context.fill(Path(ellipseIn: CGRect(x: cx + 1, y: cy - 33, width: 26, height: 26)), with: .color(body_.opacity(0.55)))
                    }
                }
                if mood == .alert {
                    context.fill(Path(ellipseIn: CGRect(x: 480, y: 628, width: 40, height: 44)), with: .color(eye.opacity(0.85)))
                }
            }
        }
        .accessibilityHidden(true)
    }
}

/// Time on this run: a ticking clock under an hour, "1 hr, 12 min" above it (a 7:30:24 stopwatch reads like a fault).
struct RunClock: View {
    let started: Date
    var body: some View {
        if Date().timeIntervalSince(started) >= 3600 {
            Text(started, style: .relative)
        } else {
            Text(started, style: .timer)
        }
    }
}
