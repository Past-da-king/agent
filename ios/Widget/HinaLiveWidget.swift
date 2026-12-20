import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

// Hina Live: Hina's face is the widget. Her eyes say the state (asleep, glancing at her work, wide-eyed at something
// that needs him, smiling when a job lands), the helpers orbit her, and the bigger sizes open into the live desk.

struct PulseEntry: TimelineEntry {
    let date: Date
    let snap: PulseSnapshot
}

struct PulseProvider: TimelineProvider {
    func placeholder(in context: Context) -> PulseEntry { PulseEntry(date: .now, snap: .preview) }
    func getSnapshot(in context: Context, completion: @escaping (PulseEntry) -> Void) {
        let snap = PulseStore.read()
        completion(PulseEntry(date: .now, snap: context.isPreview && snap.updated == .distantPast ? .preview : snap))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<PulseEntry>) -> Void) {
        let snap = PulseStore.read(), now = Date()
        var entries = [PulseEntry(date: now, snap: snap)]
        // Hina stops smiling twenty minutes after a job lands.
        if let doneAt = snap.doneAt, doneAt.addingTimeInterval(20 * 60) > now {
            entries.append(PulseEntry(date: doneAt.addingTimeInterval(20 * 60 + 1), snap: snap))
        }
        completion(Timeline(entries: entries, policy: .after(now.addingTimeInterval(15 * 60))))
    }
}

extension PulseSnapshot {
    static let preview = PulseSnapshot(
        updated: .now, online: true, agentName: "Hina",
        helpers: [
            .init(id: "1", title: "Release checklist", line: "Checking the release notes", project: "Product", color: "iris", started: .now.addingTimeInterval(-724), waiting: false),
            .init(id: "2", title: "PR review", line: "Running tests", project: "Engineering", color: "mint", started: .now.addingTimeInterval(-1870), waiting: false),
            .init(id: "3", title: "Mail desk", line: "Checking new replies", project: "Desk", color: "ocean", started: .now.addingTimeInterval(-161), waiting: false),
            .init(id: "4", title: "Review a reply", line: "Waiting for you", project: "", color: "", started: nil, waiting: true),
        ],
        move: .init(id: "t", title: "Review the weekly plan", due: .now.addingTimeInterval(3600)), movesLeft: 3)
}

// MARK: - Tokens

private struct Tone {
    let dark: Bool
    var accent: Color { Look.accent.color(dark) }
    var onAccent: Color { Look.accent.color(dark, 1) }
    var container: Color { Look.accent.color(dark, 2) }
    var onContainer: Color { Look.accent.color(dark, 3) }
    var surface: Color { hex(0xFEFDFB, 0x1F1E25) }
    var ink: Color { hex(0x1B1A1F, 0xECEAF2) }
    var muted: Color { hex(0x5E5B67, 0xA9A6B6) }
    var line: Color { hex(0xE3DFE8, 0x34323C) }
    var amber: Color { hex(0x8A5100, 0xFFB86B) }
    var amberFill: Color { hex(0xFFE3BF, 0x3A2810) }
    var amberDot: Color { hex(0xF29A2E, 0xFFB86B) }
    func project(_ name: String) -> Color { name.isEmpty ? accent : Accent.named(name).color(dark) }
    private func hex(_ light: Int, _ darkValue: Int) -> Color {
        let v = dark ? darkValue : light
        return Color(red: Double(v >> 16 & 255) / 255, green: Double(v >> 8 & 255) / 255, blue: Double(v & 255) / 255)
    }
}

// MARK: - Hina's face

struct HinaFace: View {
    var mood: PulseSnapshot.Mood
    var look: CGSize = .zero
    var body_: Color
    var eye: Color

    var body: some View {
        Canvas { context, bounds in
            context.scaleBy(x: bounds.width / 1000, y: bounds.height / 1000)
            let shape = mood == .busy ? "softBurst" : "cookie9"
            if let path = Mascot.paths[shape] { context.fill(path, with: .color(body_)) }
            let centres: [CGFloat] = [375, 625]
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
                                 with: .color(Color(red: 1, green: 0.56, blue: 0.69).opacity(0.35)))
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
            }
        }
        .accessibilityHidden(true)
    }
}

/// Hina with her helpers orbiting on a dotted ring; the one that needs him is a bigger amber moon.
private struct OrbitFace: View {
    let snap: PulseSnapshot
    let tone: Tone
    var mood: PulseSnapshot.Mood
    var size: CGFloat

    var body: some View {
        ZStack {
            if mood != .sleep && mood != .happy {
                Canvas { context, bounds in drawOrbit(context, in: bounds) }
            }
            HinaFace(mood: mood, look: mood == .alert ? CGSize(width: 0.9, height: 0.6) : CGSize(width: 0.8, height: -0.5),
                     body_: tone.accent, eye: tone.onAccent)
                .widgetAccentable()
                .frame(width: size * 0.72, height: size * 0.72)
        }
        .frame(width: size, height: size)
    }

    private func drawOrbit(_ context: GraphicsContext, in bounds: CGSize) {
        let center = bounds.width / 2
        let horizontalRadius = center * 0.97
        let verticalRadius = horizontalRadius * 0.92
        let ringBounds = CGRect(x: center - horizontalRadius, y: center - verticalRadius,
                                width: horizontalRadius * 2, height: verticalRadius * 2)
        let stroke = StrokeStyle(lineWidth: 1.2, dash: [2, 5])
        context.stroke(Path(ellipseIn: ringBounds), with: .color(tone.accent.opacity(0.24)), style: stroke)

        var moons: [(color: Color, diameter: CGFloat)] = snap.running.prefix(5).map {
            (tone.project($0.color), size * 0.075)
        }
        if !snap.waiting.isEmpty || (snap.move != nil && mood == .alert) {
            moons.append((tone.amberDot, size * 0.11))
        }
        let step: CGFloat = moons.count > 4 ? 46 : 54
        for (index, moon) in moons.enumerated() {
            let angle = (-150 + CGFloat(index) * step) * CGFloat.pi / 180
            let x = center + horizontalRadius * cos(angle)
            let y = center + verticalRadius * sin(angle)
            let dot = CGRect(x: x - moon.diameter / 2, y: y - moon.diameter / 2,
                             width: moon.diameter, height: moon.diameter)
            let glow = dot.insetBy(dx: -3, dy: -3)
            context.fill(Path(ellipseIn: glow), with: .color(moon.color.opacity(0.2)))
            context.fill(Path(ellipseIn: dot), with: .color(moon.color))
        }
    }
}

// MARK: - Copy

private struct Words {
    let snap: PulseSnapshot
    let mood: PulseSnapshot.Mood
    let now: Date

    var stale: Bool { now.timeIntervalSince(snap.updated) > 45 * 60 }
    var headline: String {
        switch mood {
        case .alert: return snap.waiting.isEmpty ? "Your move" : "Needs you"
        case .busy: return "\(snap.running.count) on it"
        case .happy: return "Done"
        case .sleep: return "All quiet"
        }
    }
    var detail: String {
        if snap.updated == .distantPast { return "Open Agent to connect" }
        switch mood {
        case .alert: return snap.waiting.first?.title ?? snap.move?.title ?? ""
        case .busy: return snap.longest?.title ?? ""
        case .happy: return snap.lastDone ?? "Job landed"
        case .sleep: return stale ? "As of \(snap.updated.formatted(date: .omitted, time: .shortened))" : "Nothing running"
        }
    }
    var summary: String {
        let r = snap.running.count, w = snap.waiting.count + (snap.move == nil ? 0 : 1)
        if r == 0 && w == 0 { return "All quiet" }
        if r == 0 { return "\(w) for you" }
        return w == 0 ? "\(r) on it" : "\(r) on it, \(w) for you"
    }
}

// MARK: - Widget

struct HinaLive: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: HinaLiveKind.kind, provider: PulseProvider()) { entry in
            HinaLiveView(entry: entry)
        }
        .configurationDisplayName("Hina Live")
        .description("Hina's face shows what your agents are doing, what needs you, and lets you tick it off.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct HinaLiveView: View {
    let entry: PulseEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    private var tone: Tone { Tone(dark: scheme == .dark) }
    private var snap: PulseSnapshot { entry.snap }
    private var mood: PulseSnapshot.Mood { snap.mood(at: entry.date) }
    private var words: Words { Words(snap: snap, mood: mood, now: entry.date) }

    var body: some View {
        switch family {
        case .accessoryCircular: circular.containerBackground(.clear, for: .widget)
        case .accessoryRectangular: rectangular.containerBackground(.clear, for: .widget)
        case .accessoryInline: inline.containerBackground(.clear, for: .widget)
        case .systemMedium: medium.modifier(Card(tone: tone))
        case .systemLarge: large.modifier(Card(tone: tone))
        default: small.modifier(Card(tone: tone))
        }
    }

    // Small: the face.
    private var small: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top) {
                OrbitFace(snap: snap, tone: tone, mood: mood, size: 92).padding(.leading, -6).padding(.top, -6)
                Spacer(minLength: 0)
                if mood == .busy, let started = snap.longest?.started {
                    Text(started, style: .timer).font(.caption.weight(.semibold)).monospacedDigit()
                        .foregroundStyle(tone.muted).multilineTextAlignment(.trailing).frame(width: 48, alignment: .trailing)
                } else if mood == .alert {
                    Circle().fill(tone.amberDot).frame(width: 9, height: 9)
                        .background(Circle().fill(tone.amberFill).frame(width: 17, height: 17))
                }
            }
            Spacer(minLength: 0)
            Text(words.headline).font(.system(size: 17, weight: .bold)).foregroundStyle(mood == .alert ? tone.amber : tone.ink)
            Text(words.detail).font(.caption).foregroundStyle(tone.muted).lineLimit(1)
        }
        .widgetURL(URL(string: mood == .sleep ? "agent://compose" : "agent://chat"))
    }

    // Medium: the face beside what matters most, with Ask and Talk.
    private var medium: some View {
        HStack(spacing: 14) {
            OrbitFace(snap: snap, tone: tone, mood: mood, size: 112)
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .firstTextBaseline) {
                    Text(words.summary).font(.system(size: 16, weight: .bold)).foregroundStyle(tone.ink).lineLimit(1)
                    Spacer(minLength: 4)
                    if let started = snap.longest?.started {
                        Text(started, style: .timer).font(.caption.weight(.semibold)).monospacedDigit()
                            .foregroundStyle(tone.muted).multilineTextAlignment(.trailing).frame(width: 50, alignment: .trailing)
                    }
                }
                if let need = snap.waiting.first {
                    Link(destination: URL(string: "agent://chat")!) { NeedCard(title: need.title, line: need.project.isEmpty ? "Waiting for you" : need.project, tone: tone) }
                } else if let move = snap.move {
                    MoveCard(move: move, tone: tone, compact: true)
                } else if let lead = snap.longest {
                    HelperRow(helper: lead, tone: tone)
                } else {
                    Text(words.detail).font(.footnote).foregroundStyle(tone.muted).lineLimit(2)
                }
                Spacer(minLength: 0)
                AskTalk(tone: tone, height: 28)
            }
        }
        .widgetURL(URL(string: "agent://chat"))
    }

    // Large: the face as a header, then the desk.
    private var large: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                OrbitFace(snap: snap, tone: tone, mood: mood, size: 60)
                VStack(alignment: .leading, spacing: 1) {
                    Text(words.summary).font(.system(size: 17, weight: .bold)).foregroundStyle(tone.ink)
                    Text("\(snap.agentName) · updated \(snap.updated == .distantPast ? "never" : snap.updated.formatted(date: .omitted, time: .shortened))")
                        .font(.caption).foregroundStyle(tone.muted)
                }
                Spacer(minLength: 0)
            }
            if let move = snap.move { MoveCard(move: move, tone: tone, compact: false) }
            ForEach(snap.waiting.prefix(snap.move == nil ? 2 : 1)) { need in
                Link(destination: URL(string: "agent://chat")!) { NeedCard(title: need.title, line: need.project.isEmpty ? "Waiting for you" : need.project, tone: tone) }
            }
            let room = max(0, 4 - (snap.move == nil ? 0 : 1) - min(snap.waiting.count, snap.move == nil ? 2 : 1))
            if snap.running.isEmpty && snap.move == nil && snap.waiting.isEmpty {
                Spacer(minLength: 0)
                HStack { Spacer(); VStack(spacing: 6) {
                    HinaFace(mood: mood, body_: tone.accent, eye: tone.onAccent).widgetAccentable().frame(width: 70, height: 70)
                    Text(words.headline).font(.headline).foregroundStyle(tone.ink)
                    Text(words.detail).font(.caption).foregroundStyle(tone.muted)
                }; Spacer() }
            } else {
                VStack(alignment: .leading, spacing: 11) {
                    ForEach(snap.running.prefix(room)) { HelperRow(helper: $0, tone: tone) }
                }
                if snap.running.count > room {
                    Text("+\(snap.running.count - room) more working").font(.caption.weight(.medium)).foregroundStyle(tone.muted)
                }
            }
            Spacer(minLength: 0)
            AskTalk(tone: tone, height: 34, filled: true)
        }
        .widgetURL(URL(string: "agent://chat"))
    }

    // Lock Screen.
    private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            Canvas { context, bounds in
                let total = max(snap.helpers.count + (snap.move == nil ? 0 : 1), 1), lit = snap.helpers.count + (snap.move == nil ? 0 : 1)
                let gap = 12.0, per = (300 - gap * Double(total - 1)) / Double(total)
                let center = CGPoint(x: bounds.width / 2, y: bounds.height / 2)
                let radius = bounds.width / 2 - 3
                for i in 0..<min(total, 8) {
                    let a0 = -240 + Double(i) * (per + gap)
                    var arc = Path()
                    arc.addArc(center: center, radius: radius, startAngle: .degrees(a0), endAngle: .degrees(a0 + per), clockwise: false)
                    context.stroke(arc, with: .color(.white.opacity(i < lit ? 1 : 0.3)), style: StrokeStyle(lineWidth: 3.5, lineCap: .round))
                }
            }
            HinaFace(mood: mood, look: CGSize(width: 0, height: 0.6), body_: .white, eye: .black.opacity(0.85))
                .widgetAccentable().padding(13)
        }
        .widgetURL(URL(string: "agent://chat"))
    }

    private var rectangular: some View {
        HStack(spacing: 8) {
            HinaFace(mood: mood, look: CGSize(width: 0.8, height: -0.3), body_: .white, eye: .black.opacity(0.85))
                .widgetAccentable().frame(width: 30, height: 30)
            VStack(alignment: .leading, spacing: 1) {
                Text(words.summary).font(.headline).widgetAccentable().lineLimit(1)
                Text(snap.waiting.first?.title ?? snap.move?.title ?? snap.longest?.title ?? words.detail)
                    .font(.caption).lineLimit(1)
                if let started = snap.longest?.started {
                    Text(started, style: .timer).font(.caption2).monospacedDigit().foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
        }
        .widgetURL(URL(string: "agent://chat"))
    }

    private var inline: some View {
        Label("\(snap.agentName) · \(words.summary)", systemImage: mood == .alert ? "exclamationmark.bubble.fill" : "sparkles")
            .widgetURL(URL(string: "agent://chat"))
    }
}

// MARK: - Pieces

private struct Card: ViewModifier {
    let tone: Tone
    func body(content: Content) -> some View {
        content.containerBackground(for: .widget) {
            ZStack {
                tone.surface
                RadialGradient(colors: [tone.accent.opacity(tone.dark ? 0.16 : 0.10), .clear],
                               center: UnitPoint(x: 0.2, y: 0.25), startRadius: 0, endRadius: 190)
            }
        }
    }
}

private struct HelperRow: View {
    let helper: PulseSnapshot.Helper
    let tone: Tone
    var body: some View {
        let colour = tone.project(helper.color)
        HStack(spacing: 10) {
            Text(String((helper.project.isEmpty ? helper.title : helper.project).prefix(1)).uppercased())
                .font(.system(size: 12, weight: .heavy)).foregroundStyle(colour)
                .frame(width: 26, height: 26).background(colour.opacity(0.14), in: RoundedRectangle(cornerRadius: 8))
            VStack(alignment: .leading, spacing: 1) {
                HStack(alignment: .firstTextBaseline) {
                    Text(helper.title).font(.system(size: 13.5, weight: .semibold)).foregroundStyle(tone.ink).lineLimit(1)
                    Spacer(minLength: 4)
                    if let started = helper.started {
                        Text(started, style: .timer).font(.caption.weight(.medium)).monospacedDigit()
                            .foregroundStyle(tone.muted).multilineTextAlignment(.trailing).frame(width: 48, alignment: .trailing)
                    }
                }
                Text(helper.line.isEmpty ? (helper.project.isEmpty ? "Working" : helper.project) : helper.line)
                    .font(.caption).foregroundStyle(tone.muted).lineLimit(1)
            }
        }
    }
}

private struct NeedCard: View {
    let title: String
    let line: String
    let tone: Tone
    var body: some View {
        HStack(spacing: 9) {
            Circle().fill(tone.amberDot).frame(width: 7, height: 7)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.system(size: 13.5, weight: .semibold)).foregroundStyle(tone.amber).lineLimit(1)
                Text(line).font(.caption).foregroundStyle(tone.amber.opacity(0.8)).lineLimit(1)
            }
            Spacer(minLength: 0)
            Image(systemName: "chevron.right").font(.caption.weight(.bold)).foregroundStyle(tone.amber)
        }
        .padding(.horizontal, 11).padding(.vertical, 9)
        .background(tone.amberFill, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
    }
}

private struct MoveCard: View {
    let move: PulseSnapshot.Move
    let tone: Tone
    var compact: Bool
    var body: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 1) {
                if !compact {
                    Text("YOUR MOVE").font(.system(size: 10, weight: .bold)).tracking(0.8).foregroundStyle(tone.amber.opacity(0.85))
                }
                Text(move.title).font(.system(size: compact ? 13.5 : 14.5, weight: .semibold)).foregroundStyle(tone.amber).lineLimit(1)
                if let due = move.due {
                    Text(dueText(due)).font(.caption).foregroundStyle(tone.amber.opacity(0.8)).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            Button(intent: CompleteMoveIntent(taskID: move.id)) {
                Image(systemName: "checkmark").font(.system(size: compact ? 13 : 15, weight: .heavy))
                    .foregroundStyle(tone.amberFill)
                    .frame(width: compact ? 30 : 38, height: compact ? 30 : 38)
                    .background(tone.amber, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Mark \(move.title) done")
        }
        .padding(.leading, 12).padding(.trailing, 8).padding(.vertical, compact ? 6 : 9)
        .background(tone.amberFill, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
    }

    private func dueText(_ due: Date) -> String {
        let cal = Calendar.current
        let time = due.formatted(date: .omitted, time: .shortened)
        if due < Date() { return "Overdue · \(cal.isDateInToday(due) ? time : due.formatted(.dateTime.day().month()))" }
        if cal.isDateInToday(due) { return "Due today · \(time)" }
        if cal.isDateInTomorrow(due) { return "Due tomorrow" }
        return "Due " + due.formatted(.dateTime.weekday(.wide).day().month())
    }
}

private struct AskTalk: View {
    let tone: Tone
    var height: CGFloat
    var filled = false
    var body: some View {
        HStack(spacing: 8) {
            Link(destination: URL(string: "agent://compose")!) {
                Label(filled ? "Ask Hina" : "Ask", systemImage: "mic.fill").pill(height, fg: filled ? tone.onAccent : tone.onContainer, bg: filled ? tone.accent : tone.container)
            }
            Link(destination: URL(string: "agent://call")!) {
                Label("Talk", systemImage: "phone.fill").pill(height, fg: tone.onContainer, bg: tone.container)
            }
        }
    }
}

private extension View {
    func pill(_ height: CGFloat, fg: Color, bg: Color) -> some View {
        self.font(.system(size: 12.5, weight: .bold)).labelStyle(.titleAndIcon).foregroundStyle(fg)
            .frame(maxWidth: .infinity).frame(height: height).background(bg, in: Capsule())
    }
}

// MARK: - Live Activity

#if !SIDELOAD
struct HelperRunLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: HelperRunActivity.self) { context in
            let tone = Tone(dark: true)
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 11) {
                    HinaFace(mood: context.state.waiting > 0 ? .alert : .busy, look: CGSize(width: 1, height: -0.3), body_: tone.accent, eye: tone.onAccent)
                        .frame(width: 36, height: 36)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(context.state.title.isEmpty ? "Hina" : context.state.title).font(.subheadline.weight(.bold)).foregroundStyle(.white).lineLimit(1)
                        Text(context.state.line.isEmpty ? "Working" : context.state.line).font(.caption).foregroundStyle(.white.opacity(0.72)).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    Text(context.state.started, style: .timer).font(.subheadline.weight(.bold)).monospacedDigit()
                        .foregroundStyle(tone.accent).multilineTextAlignment(.trailing).frame(width: 60, alignment: .trailing)
                }
                Text(counts(context.state)).font(.caption.weight(.semibold))
                    .foregroundStyle(context.state.waiting > 0 ? tone.amber : .white.opacity(0.6))
            }
            .padding(16)
            .activityBackgroundTint(Color(red: 0.11, green: 0.1, blue: 0.16).opacity(0.85))
            .activitySystemActionForegroundColor(tone.accent)
            .widgetURL(URL(string: "agent://chat"))
        } dynamicIsland: { context in
            let tone = Tone(dark: true)
            let mood: PulseSnapshot.Mood = context.state.waiting > 0 ? .alert : .busy
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HinaFace(mood: mood, look: CGSize(width: 1, height: -0.3), body_: tone.accent, eye: tone.onAccent)
                        .frame(width: 38, height: 38).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(context.state.started, style: .timer).font(.subheadline.weight(.bold)).monospacedDigit()
                        .foregroundStyle(tone.accent).multilineTextAlignment(.trailing).frame(width: 64, alignment: .trailing)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(context.state.title).font(.subheadline.weight(.bold)).lineLimit(1)
                        Text(context.state.line).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack {
                        Text(counts(context.state)).font(.caption.weight(.semibold))
                            .foregroundStyle(context.state.waiting > 0 ? tone.amber : .secondary)
                        Spacer()
                        Link(destination: URL(string: "agent://chat")!) {
                            Text("Open").font(.caption.weight(.bold)).foregroundStyle(tone.onAccent)
                                .padding(.horizontal, 14).frame(height: 28).background(tone.accent, in: Capsule())
                        }
                    }.padding(.top, 4)
                }
            } compactLeading: {
                HinaFace(mood: mood, look: CGSize(width: 1, height: -0.3), body_: tone.accent, eye: tone.onAccent).frame(width: 22, height: 22)
            } compactTrailing: {
                Text("\(context.state.running + context.state.waiting)").font(.subheadline.weight(.bold)).monospacedDigit()
                    .foregroundStyle(context.state.waiting > 0 ? tone.amber : tone.accent)
            } minimal: {
                HinaFace(mood: mood, look: CGSize(width: 1, height: -0.3), body_: tone.accent, eye: tone.onAccent).frame(width: 22, height: 22)
            }
            .widgetURL(URL(string: "agent://chat"))
            .keylineTint(tone.accent)
        }
    }

    private func counts(_ state: HelperRunActivity.ContentState) -> String {
        let others = max(0, state.running - 1)
        var parts: [String] = []
        if others > 0 { parts.append("+\(others) more working") }
        if state.waiting > 0 { parts.append("\(state.waiting) waiting for you") }
        return parts.isEmpty ? "Hina is on it" : parts.joined(separator: " · ")
    }
}
#endif
