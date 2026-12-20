import AppIntents
import SwiftUI
import WidgetKit

// The Hina widget suite: Talk to Hina, Agents at work, Needs you, Today, Walk home, Codes, Quick actions and Hina Now.
// Compiled into the widget extension and, for the gallery the CI screenshots, into the app. Every view takes its family
// and colour scheme as values so the gallery can draw each size without WidgetKit.

struct SuiteEntry: TimelineEntry {
    let date: Date
    var home: HomeSnapshot
    var pulse: PulseSnapshot
    /// nil while the iPhone is locked: codes cannot be read then, so they cannot be shown.
    var codes: [CodeItem]? = nil
    var place: HomeSnapshot.Place? = nil
    var fix: HomeSnapshot.Fix? = nil
    var relevance: TimelineEntryRelevance? = nil
}

// MARK: - Tokens

struct SuiteTone {
    let dark: Bool
    var accent: Color { Look.currentAccent.color(dark) }
    var onAccent: Color { Look.currentAccent.color(dark, 1) }
    var container: Color { Look.currentAccent.color(dark, 2) }
    var onContainer: Color { Look.currentAccent.color(dark, 3) }
    var surface: Color { hex(0xFEFDFB, 0x1F1E25) }
    var quiet: Color { hex(0xF3F0EA, 0x2A2932) }
    var ink: Color { hex(0x1B1A1F, 0xECEAF2) }
    var muted: Color { hex(0x5E5B67, 0xA9A6B6) }
    var faint: Color { hex(0x8C8996, 0x77748A) }
    var line: Color { hex(0xE9E5EE, 0x34323C) }
    var amber: Color { hex(0x8A5100, 0xFFB86B) }
    var amberFill: Color { hex(0xFFE9CC, 0x3A2810) }
    var amberSoft: Color { hex(0xFFD7A8, 0x4A2A12) }
    var amberDot: Color { hex(0xF29A2E, 0xFFB86B) }
    var green: Color { hex(0x1F7A4D, 0x7FDCA8) }
    var greenFill: Color { hex(0xD7F2E3, 0x11301F) }
    var map: Color { hex(0xF1EEE6, 0x1A1922) }
    func project(_ name: String) -> Color { name.isEmpty ? accent : Accent.named(name).color(dark) }

    /// The deep accent gradient of the Talk widgets: Hina's own colour, lit from the top left.
    var talk: LinearGradient {
        let a = Look.currentAccent
        let colors = dark ? [a.color(true, 2), a.color(true, 1), a.color(true, 1).opacity(0.92)]
                          : [a.color(false, 0).opacity(0.86), a.color(false, 0), a.color(true, 2)]
        return LinearGradient(colors: colors, startPoint: .topLeading, endPoint: .bottomTrailing)
    }
    var amberWash: LinearGradient {
        LinearGradient(colors: [hex(0xFFE4BD, 0x4A3212), hex(0xFFF3E2, 0x2A1C0B)], startPoint: .topLeading, endPoint: .bottomTrailing)
    }
    func hex(_ light: Int, _ darkValue: Int) -> Color {
        let v = dark ? darkValue : light
        return Color(red: Double(v >> 16 & 255) / 255, green: Double(v >> 8 & 255) / 255, blue: Double(v & 255) / 255)
    }
}

extension View {
    /// The widget's own background. The suite turns off the system margins, so each view pads itself.
    /// In the app's gallery (CI screenshots) there is no widget container, so the background is drawn behind instead.
    @ViewBuilder func suiteCard<B: View>(@ViewBuilder _ fill: () -> B) -> some View {
        if Look.isExtension {
            containerBackground(for: .widget, content: fill)
        } else {
            background(fill())
        }
    }
    func suiteGlow(_ tone: SuiteTone) -> some View {
        suiteCard {
            ZStack {
                tone.surface
                RadialGradient(colors: [tone.accent.opacity(tone.dark ? 0.16 : 0.10), .clear],
                               center: UnitPoint(x: 0.2, y: 0.2), startRadius: 0, endRadius: 200)
            }
        }
    }
}

struct SuiteTile: View {
    let text: String
    let color: Color
    var size: CGFloat = 28
    var body: some View {
        Text(text).font(.system(size: size * 0.46, weight: .heavy)).foregroundStyle(color)
            .frame(width: size, height: size)
            .background(color.opacity(0.15), in: RoundedRectangle(cornerRadius: size * 0.32, style: .continuous))
    }
}

struct SuitePill: View {
    let title: String
    var icon: String? = nil
    let fg: Color
    let bg: Color
    var height: CGFloat = 30
    var body: some View {
        HStack(spacing: 5) {
            if let icon { Image(systemName: icon).font(.system(size: 11.5, weight: .bold)) }
            Text(title).lineLimit(1)
        }
        .font(.system(size: 12.5, weight: .bold)).foregroundStyle(fg)
        .padding(.horizontal, 10).frame(maxWidth: .infinity).frame(height: height)
        .background(bg, in: Capsule())
    }
}

struct SuiteRipples: View {
    let base: CGFloat
    let step: CGFloat
    var body: some View {
        ZStack {
            ForEach(0..<3, id: \.self) { i in
                Circle().stroke(Color.white.opacity(0.42 - Double(i) * 0.12), lineWidth: 1.5)
                    .frame(width: base + CGFloat(i) * step, height: base + CGFloat(i) * step)
            }
        }
    }
}

func suiteGreeting(_ date: Date) -> String {
    let hour = Calendar.current.component(.hour, from: date)
    return hour < 12 ? "Good morning" : hour < 18 ? "Good afternoon" : "Good evening"
}

func suiteURL(_ text: String) -> URL { URL(string: text) ?? URL(string: "agent://chat")! }

// MARK: - 1. Talk to Hina

struct TalkView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var bodyColor: Color { Look.currentAccent.color(true, 7) }
    private var eyeColor: Color { Look.currentAccent.color(true, 5) }

    var body: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                HinaFace(mood: .busy, look: CGSize(width: 0, height: -0.4), body_: .white, eye: .black.opacity(0.85), listening: true)
                    .widgetAccentable().padding(14)
            }
            .widgetURL(suiteURL("agent://call")).suiteCard { Color.clear }
        case .accessoryRectangular:
            HStack(spacing: 9) {
                HinaFace(mood: .busy, body_: .white, eye: .black.opacity(0.85), listening: true).widgetAccentable().frame(width: 32, height: 32)
                VStack(alignment: .leading, spacing: 1) {
                    Text("Talk to \(entry.home.agentName)").font(.headline).widgetAccentable().lineLimit(1)
                    Text("Tap and just talk").font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .widgetURL(suiteURL("agent://call")).suiteCard { Color.clear }
        case .systemMedium:
            HStack(spacing: 0) {
                ZStack {
                    SuiteRipples(base: 112, step: 36)
                    HinaFace(mood: .busy, look: CGSize(width: 0.3, height: -0.4), body_: bodyColor, eye: eyeColor, listening: true)
                        .frame(width: 92, height: 92)
                }
                .frame(width: 168)
                VStack(alignment: .leading, spacing: 3) {
                    Text(suiteGreeting(entry.date)).font(.system(size: 12, weight: .semibold)).opacity(0.75)
                    Text("What can I take off your plate?").font(.system(size: 18, weight: .bold)).lineLimit(2)
                        .minimumScaleFactor(0.85)
                    Spacer(minLength: 0)
                    HStack(spacing: 7) {
                        SwiftUI.Link(destination: suiteURL("agent://call")) { SuitePill(title: "Talk", icon: "mic.fill", fg: eyeColor, bg: .white) }
                        SwiftUI.Link(destination: suiteURL("agent://compose")) { SuitePill(title: "Type", icon: "pencil", fg: .white, bg: .white.opacity(0.16)) }
                        SwiftUI.Link(destination: suiteURL("agent://photo")) {
                            Image(systemName: "photo").font(.system(size: 13, weight: .bold)).foregroundStyle(.white)
                                .frame(width: 36, height: 30).background(.white.opacity(0.16), in: Capsule())
                        }
                    }
                }
                .foregroundStyle(.white).padding(.vertical, 18).padding(.trailing, 16)
            }
            .widgetURL(suiteURL("agent://call")).suiteCard { tone.talk }
        default:
            ZStack(alignment: .bottom) {
                ZStack {
                    SuiteRipples(base: 104, step: 34)
                    HinaFace(mood: .busy, look: CGSize(width: 0, height: -0.4), body_: bodyColor, eye: eyeColor, listening: true)
                        .frame(width: 84, height: 84)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).padding(.top, 26)
                HStack(alignment: .bottom) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Talk to \(entry.home.agentName)").font(.system(size: 15.5, weight: .bold)).lineLimit(1)
                        Text("Tap and just talk").font(.system(size: 11.5)).opacity(0.75)
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "mic.fill").font(.system(size: 15, weight: .bold)).foregroundStyle(eyeColor)
                        .frame(width: 34, height: 34).background(.white, in: Circle())
                }
                .foregroundStyle(.white).padding(14)
            }
            .widgetURL(suiteURL("agent://call")).suiteCard { tone.talk }
        }
    }
}

// MARK: - 2. Agents at work

struct AgentsView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var running: [PulseSnapshot.Helper] { entry.pulse.running }
    private var heading: String { running.isEmpty ? "All quiet" : running.count == 1 ? "1 helper on it" : "\(running.count) helpers on it" }

    var body: some View {
        switch family {
        case .accessoryRectangular:
            HStack(spacing: 8) {
                HinaFace(mood: running.isEmpty ? .sleep : .busy, look: CGSize(width: 0.8, height: -0.3), body_: .white, eye: .black.opacity(0.85))
                    .widgetAccentable().frame(width: 30, height: 30)
                VStack(alignment: .leading, spacing: 1) {
                    Text(running.isEmpty ? "All quiet" : "\(running.count) on it").font(.headline).widgetAccentable()
                    Text(entry.pulse.longest?.title ?? "Nothing running").font(.caption).lineLimit(1)
                    if let started = entry.pulse.longest?.started {
                        RunClock(started: started).font(.caption2).monospacedDigit().foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
            }
            .widgetURL(suiteURL("agent://helpers")).suiteCard { Color.clear }
        case .systemLarge: large.suiteGlow(tone)
        case .systemMedium: medium.suiteGlow(tone)
        default: small.suiteGlow(tone)
        }
    }

    private var empty: some View {
        VStack(spacing: 6) {
            HinaFace(mood: entry.pulse.mood(at: entry.date) == .happy ? .happy : .sleep, body_: tone.accent, eye: tone.onAccent)
                .widgetAccentable().frame(width: 54, height: 54)
            Text(entry.pulse.lastDone.map { "Done: \($0)" } ?? "Nothing running").font(.caption).foregroundStyle(tone.muted).lineLimit(1)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var small: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 6) {
                HinaFace(mood: running.isEmpty ? .sleep : .busy, look: CGSize(width: 0.9, height: -0.3), body_: tone.accent, eye: tone.onAccent)
                    .widgetAccentable().frame(width: 26, height: 26)
                Text("\(running.count)").font(.system(size: 24, weight: .heavy)).foregroundStyle(tone.ink)
                Text("on it").font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted).padding(.top, 4)
                Spacer(minLength: 0)
                if let started = entry.pulse.longest?.started {
                    RunClock(started: started).font(.system(size: 11, weight: .bold)).monospacedDigit().foregroundStyle(tone.muted)
                        .multilineTextAlignment(.trailing).frame(width: 52, alignment: .trailing)
                }
            }
            Spacer(minLength: 0)
            if let lead = entry.pulse.longest {
                ZStack(alignment: .bottom) {
                    if running.count > 2 {
                        RoundedRectangle(cornerRadius: 14, style: .continuous).fill(tone.quiet.opacity(0.5))
                            .frame(height: 60).padding(.horizontal, 14).offset(y: -16)
                    }
                    if running.count > 1 {
                        RoundedRectangle(cornerRadius: 14, style: .continuous).fill(tone.quiet.opacity(0.8))
                            .frame(height: 60).padding(.horizontal, 7).offset(y: -8)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(lead.title).font(.system(size: 13, weight: .bold)).foregroundStyle(tone.ink).lineLimit(1)
                        Text(lead.line).font(.system(size: 11.5)).foregroundStyle(tone.muted).lineLimit(2)
                    }
                    .padding(.leading, 13).padding(.trailing, 10).padding(.vertical, 9)
                    .frame(maxWidth: .infinity, minHeight: 66, alignment: .topLeading)
                    .background(tone.quiet, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
                    .overlay(alignment: .leading) {
                        Capsule().fill(tone.project(lead.color)).frame(width: 3).padding(.vertical, 12)
                    }
                }
            } else {
                empty
            }
        }
        .padding(14)
        .widgetURL(suiteURL(entry.pulse.longest.map { "agent://helper?id=\($0.id)" } ?? "agent://helpers"))
    }

    private var medium: some View {
        VStack(alignment: .leading, spacing: 11) {
            HStack(spacing: 8) {
                HinaFace(mood: running.isEmpty ? .sleep : .busy, look: CGSize(width: 0.9, height: -0.3), body_: tone.accent, eye: tone.onAccent)
                    .widgetAccentable().frame(width: 24, height: 24)
                Text(heading).font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                Spacer(minLength: 0)
                HStack(spacing: 4) {
                    ForEach(Array(running.prefix(5).enumerated()), id: \.offset) { _, helper in
                        Circle().fill(tone.project(helper.color)).frame(width: 7, height: 7)
                    }
                }
            }
            if running.isEmpty { empty } else {
                ForEach(running.prefix(2)) { AgentRow(helper: $0, tone: tone) }
                Spacer(minLength: 0)
            }
        }
        .padding(16)
        .widgetURL(suiteURL("agent://helpers"))
    }

    private var large: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                HinaFace(mood: running.isEmpty ? .sleep : .busy, look: CGSize(width: 0.9, height: -0.3), body_: tone.accent, eye: tone.onAccent)
                    .widgetAccentable().frame(width: 38, height: 38)
                VStack(alignment: .leading, spacing: 1) {
                    Text(heading).font(.system(size: 17, weight: .bold)).foregroundStyle(tone.ink)
                    Text("Updated \(entry.pulse.updated == .distantPast ? "never" : entry.pulse.updated.formatted(date: .omitted, time: .shortened))")
                        .font(.caption).foregroundStyle(tone.muted)
                }
                Spacer(minLength: 0)
            }
            if running.isEmpty { empty } else {
                ForEach(running.prefix(5)) { AgentRow(helper: $0, tone: tone) }
                if running.count > 5 {
                    Text("+\(running.count - 5) more working").font(.caption.weight(.medium)).foregroundStyle(tone.muted)
                }
                Spacer(minLength: 0)
            }
            SwiftUI.Link(destination: suiteURL("agent://helpers")) {
                SuitePill(title: "Open the desk", icon: "chevron.right", fg: tone.onContainer, bg: tone.container)
            }
        }
        .padding(16)
    }
}

struct AgentRow: View {
    let helper: PulseSnapshot.Helper
    let tone: SuiteTone
    var body: some View {
        SwiftUI.Link(destination: suiteURL("agent://helper?id=\(helper.id)")) {
            HStack(spacing: 10) {
                SuiteTile(text: String((helper.project.isEmpty ? helper.title : helper.project).prefix(1)).uppercased(),
                          color: tone.project(helper.color))
                VStack(alignment: .leading, spacing: 1) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(helper.title).font(.system(size: 13.5, weight: .semibold)).foregroundStyle(tone.ink).lineLimit(1)
                        Spacer(minLength: 4)
                        if let started = helper.started {
                            RunClock(started: started).font(.system(size: 11.5, weight: .semibold)).monospacedDigit()
                                .foregroundStyle(tone.muted).multilineTextAlignment(.trailing).frame(width: 70, alignment: .trailing)
                        }
                    }
                    Text(helper.line).font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1)
                }
            }
        }
    }
}

// MARK: - 3. Needs you

struct NeedsView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var needs: [HomeSnapshot.Need] { entry.home.needs }

    var body: some View {
        switch family {
        case .accessoryCircular:
            Gauge(value: Double(min(needs.count, 5)), in: 0...5) {
                Text("Hina")
            } currentValueLabel: {
                VStack(spacing: 0) {
                    Text("\(needs.count)").font(.system(size: 20, weight: .heavy))
                    Text("FOR YOU").font(.system(size: 6.5, weight: .heavy))
                }
            }
            .gaugeStyle(.accessoryCircularCapacity).widgetAccentable()
            .widgetURL(suiteURL("agent://approvals")).suiteCard { Color.clear }
        case .accessoryRectangular:
            HStack(spacing: 8) {
                HinaFace(mood: needs.isEmpty ? .happy : .alert, body_: .white, eye: .black.opacity(0.85)).widgetAccentable().frame(width: 28, height: 28)
                VStack(alignment: .leading, spacing: 1) {
                    Text(needs.isEmpty ? "Nothing for you" : needs.count == 1 ? "1 needs you" : "\(needs.count) need you")
                        .font(.headline).widgetAccentable()
                    Text(needs.first?.title ?? "All handled").font(.caption).lineLimit(2)
                }
                Spacer(minLength: 0)
            }
            .widgetURL(suiteURL("agent://approvals")).suiteCard { Color.clear }
        case .systemLarge: large
        case .systemMedium: medium
        default: small
        }
    }

    private var emptyView: some View {
        VStack(spacing: 6) {
            HinaFace(mood: .happy, body_: tone.accent, eye: tone.onAccent).widgetAccentable().frame(width: 56, height: 56)
            Text("Nothing needs you").font(.system(size: 14, weight: .bold)).foregroundStyle(tone.ink)
            Text("Hina asks here first").font(.caption).foregroundStyle(tone.muted)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .suiteGlow(tone)
        .widgetURL(suiteURL("agent://approvals"))
    }

    @ViewBuilder private var small: some View {
        if let first = needs.first {
            NeedSmall(need: first, count: needs.count, tone: tone)
        } else { emptyView }
    }

    @ViewBuilder private var medium: some View {
        if let first = needs.first {
            NeedMedium(need: first, count: needs.count, tone: tone)
        } else { emptyView }
    }

    @ViewBuilder private var large: some View {
        if let first = needs.first {
            VStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 10) {
                        HinaFace(mood: .alert, look: CGSize(width: 0.2, height: -0.3), body_: tone.amber, eye: tone.amberFill).frame(width: 34, height: 34)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(needs.count == 1 ? "1 needs you" : "\(needs.count) need you").font(.system(size: 17, weight: .bold))
                            if let at = needs.compactMap(\.at).min() {
                                Text("Oldest waiting \(Text(at, style: .relative))").font(.system(size: 11.5)).opacity(0.85)
                            }
                        }
                    }
                    .foregroundStyle(tone.amber)
                    Text(first.title).font(.system(size: 14.5, weight: .bold)).foregroundStyle(tone.ink).lineLimit(2).padding(.top, 12)
                    Text(NeedAnswers.subtitle(first)).font(.system(size: 12)).foregroundStyle(tone.amber).lineLimit(1).padding(.top, 2).padding(.bottom, 9)
                    NeedAnswers(need: first, tone: tone, height: 30)
                }
                .padding(16)
                .background(tone.amberWash)
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(needs.dropFirst().prefix(2)) { need in
                        SwiftUI.Link(destination: suiteURL("agent://approvals")) {
                            HStack(spacing: 10) {
                                SuiteTile(text: need.kind == "question" ? "?" : "!", color: need.kind == "question" ? tone.accent : tone.amberDot, size: 30)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(need.title).font(.system(size: 13.5, weight: .semibold)).foregroundStyle(tone.ink).lineLimit(1)
                                    Text(NeedAnswers.subtitle(need)).font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: "chevron.right").font(.system(size: 11, weight: .bold)).foregroundStyle(tone.faint)
                            }
                        }
                    }
                    Spacer(minLength: 0)
                    Text("Sends, money and deletes always open Agent.").font(.system(size: 11.5)).foregroundStyle(tone.muted)
                }
                .padding(16)
            }
            .suiteCard { tone.surface }
            .widgetURL(suiteURL("agent://approvals"))
        } else { emptyView }
    }
}

struct NeedSmall: View {
    let need: HomeSnapshot.Need
    let count: Int
    let tone: SuiteTone
    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            HinaFace(mood: .alert, look: CGSize(width: -0.8, height: -0.6), body_: tone.accent, eye: tone.onAccent)
                .widgetAccentable().frame(width: 96, height: 96).offset(x: 18, y: 26)
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("\(count)").font(.system(size: 40, weight: .heavy))
                    Text(count == 1 ? "needs you" : "need you").font(.system(size: 14, weight: .bold))
                }
                .foregroundStyle(tone.amber)
                Text(need.title).font(.system(size: 12.5, weight: .semibold)).foregroundStyle(tone.ink)
                    .lineLimit(3).frame(width: 96, alignment: .leading).padding(.top, 8)
                if !need.by.isEmpty {
                    Text(need.by).font(.system(size: 11)).foregroundStyle(tone.amber.opacity(0.85)).lineLimit(1)
                        .frame(width: 92, alignment: .leading).padding(.top, 3)
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(15)
        }
        .suiteCard { tone.amberWash }
        .widgetURL(suiteURL("agent://approvals"))
    }
}

struct NeedMedium: View {
    let need: HomeSnapshot.Need
    let count: Int
    let tone: SuiteTone
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 7) {
                HinaFace(mood: .alert, look: CGSize(width: 0, height: -0.3), body_: tone.amber, eye: tone.amberFill).frame(width: 22, height: 22)
                Text(count > 1 ? "NEEDS YOU · 1 OF \(count)" : "NEEDS YOU").font(.system(size: 10, weight: .heavy)).tracking(0.8)
                Spacer(minLength: 0)
            }
            .foregroundStyle(tone.amber)
            Text(need.title).font(.system(size: 16, weight: .bold)).foregroundStyle(tone.ink).lineLimit(2).padding(.top, 9)
            Text(NeedAnswers.subtitle(need)).font(.system(size: 12)).foregroundStyle(tone.amber.opacity(0.9)).lineLimit(1).padding(.top, 2)
            Spacer(minLength: 6)
            NeedAnswers(need: need, tone: tone, height: 32)
        }
        .padding(15)
        .suiteCard { tone.amberWash }
        .widgetURL(suiteURL("agent://approvals"))
    }
}

/// Approve and Decline right here when it is safe; a sends-as-you or money approval opens Agent instead.
struct NeedAnswers: View {
    let need: HomeSnapshot.Need
    let tone: SuiteTone
    let height: CGFloat

    static func subtitle(_ need: HomeSnapshot.Need) -> String {
        if need.kind == "approval" && !need.safe { return "Sends as you or costs money · review in Agent" }
        let by = need.by.isEmpty ? (need.kind == "question" ? "A question" : "Approval") : need.by
        return need.detail.isEmpty ? by : by + " · " + need.detail
    }

    var body: some View {
        if need.kind == "approval" && need.safe {
            HStack(spacing: 7) {
                Button(intent: DecideIntent(rowID: need.id, approve: false)) {
                    SuitePill(title: "Decline", icon: "xmark", fg: tone.amber, bg: tone.amberSoft, height: height)
                }.buttonStyle(.plain)
                Button(intent: DecideIntent(rowID: need.id, approve: true)) {
                    SuitePill(title: "Approve", icon: "checkmark", fg: tone.amberFill, bg: tone.amber, height: height)
                }.buttonStyle(.plain).layoutPriority(1)
            }
        } else if need.kind == "question" && !need.options.isEmpty && need.options.count <= 3 && need.options.allSatisfy({ $0.count <= 18 }) {
            HStack(spacing: 6) {
                ForEach(need.options, id: \.self) { option in
                    Button(intent: AnswerIntent(rowID: need.id, option: option)) {
                        SuitePill(title: option, fg: tone.onContainer, bg: tone.container, height: height)
                    }.buttonStyle(.plain)
                }
            }
        } else {
            SwiftUI.Link(destination: suiteURL("agent://approvals")) {
                SuitePill(title: need.kind == "question" ? "Answer in Agent" : "Review in Agent", icon: "lock.fill",
                          fg: tone.amberFill, bg: tone.amber, height: height)
            }
        }
    }
}

// MARK: - 4. Today

struct TodayView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var home: HomeSnapshot { entry.home }
    private var meeting: HomeSnapshot.Meeting? { home.meetings.filter { $0.end > entry.date }.min { $0.start < $1.start } }
    private var open: [HomeSnapshot.Todo] { home.todos.filter { !$0.done } }
    private var list: [HomeSnapshot.Todo] { open + home.todos.filter(\.done) }

    var body: some View {
        switch family {
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 1) {
                if let meeting {
                    Label(SuiteTime.when(meeting.start, now: entry.date).uppercased(), systemImage: "video.fill")
                        .font(.system(size: 11.5, weight: .heavy)).widgetAccentable()
                    Text(meeting.title).font(.headline).lineLimit(1)
                    Text(open.first.map { "Then: \($0.title)" } ?? meeting.place).font(.caption).lineLimit(1)
                } else {
                    Text("TODAY").font(.system(size: 11.5, weight: .heavy)).widgetAccentable()
                    Text(open.first?.title ?? "Nothing on your list").font(.headline).lineLimit(2)
                    if open.count > 1 { Text("+\(open.count - 1) more").font(.caption) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .widgetURL(suiteURL("agent://today")).suiteCard { Color.clear }
        case .systemLarge: large.suiteCard { tone.surface }
        default: medium.suiteCard { tone.surface }
        }
    }

    private var medium: some View {
        HStack(spacing: 12) {
            MeetingBlock(meeting: meeting, calendar: home.calendar, now: entry.date, tone: tone, compact: true)
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("Today").font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                    Spacer()
                    if home.doneToday + home.todosOpen > 0 {
                        Text("\(home.doneToday) of \(home.doneToday + home.todosOpen)").font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted)
                    }
                }
                if list.isEmpty {
                    Text("Nothing on your list").font(.caption).foregroundStyle(tone.muted)
                } else {
                    ForEach(list.prefix(3)) { TodoRow(todo: $0, now: entry.date, tone: tone) }
                }
                Spacer(minLength: 0)
            }
        }
        .padding(15)
        .widgetURL(suiteURL("agent://today"))
    }

    private var large: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(entry.date.formatted(.dateTime.weekday(.wide)).uppercased()).font(.system(size: 10, weight: .heavy)).tracking(0.8).foregroundStyle(tone.accent)
                    Text(entry.date.formatted(.dateTime.day().month(.abbreviated))).font(.system(size: 30, weight: .heavy)).foregroundStyle(tone.ink)
                }
                Spacer()
                HinaFace(mood: open.isEmpty ? .happy : .busy, look: CGSize(width: -0.6, height: 0.2), body_: tone.accent, eye: tone.onAccent)
                    .widgetAccentable().frame(width: 40, height: 40)
            }
            MeetingBlock(meeting: meeting, calendar: home.calendar, now: entry.date, tone: tone, compact: false).padding(.top, 12)
            if let after = home.meetings.filter({ $0.start > (meeting?.start ?? entry.date) && $0.id != meeting?.id }).min(by: { $0.start < $1.start }) {
                HStack(spacing: 7) {
                    Circle().fill(tone.faint).frame(width: 6, height: 6)
                    Text("Then: \(after.title) · \(SuiteTime.when(after.start, now: entry.date))").font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1)
                }
                .padding(.leading, 17).padding(.top, 9)
            }
            HStack(alignment: .firstTextBaseline) {
                Text("Your list").font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                Spacer()
                Text("\(home.doneToday) of \(home.doneToday + home.todosOpen) done").font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted)
            }
            .padding(.top, 13)
            ProgressView(value: Double(home.doneToday), total: Double(max(1, home.doneToday + home.todosOpen)))
                .progressViewStyle(.linear).tint(tone.accent).padding(.top, 7).padding(.bottom, 12)
            VStack(alignment: .leading, spacing: 11) {
                if list.isEmpty { Text("Nothing on your list").font(.caption).foregroundStyle(tone.muted) }
                ForEach(list.prefix(4)) { TodoRow(todo: $0, now: entry.date, tone: tone) }
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .widgetURL(suiteURL("agent://today"))
    }
}

enum SuiteTime {
    static func when(_ start: Date, now: Date) -> String {
        let minutes = Int(start.timeIntervalSince(now) / 60)
        if minutes <= 0 { return "Now" }
        if minutes < 60 { return "In \(minutes) min" }
        if Calendar.current.isDate(start, inSameDayAs: now) { return "At " + start.formatted(date: .omitted, time: .shortened) }
        if Calendar.current.isDateInTomorrow(start) { return "Tomorrow " + start.formatted(date: .omitted, time: .shortened) }
        return start.formatted(.dateTime.weekday(.abbreviated).hour().minute())
    }
    static func span(_ m: HomeSnapshot.Meeting) -> String {
        m.start.formatted(date: .omitted, time: .shortened) + " – " + m.end.formatted(date: .omitted, time: .shortened)
    }
}

struct MeetingBlock: View {
    let meeting: HomeSnapshot.Meeting?
    let calendar: Bool
    let now: Date
    let tone: SuiteTone
    let compact: Bool

    var body: some View {
        if let meeting {
            let link = meeting.join.flatMap(URL.init(string:))
            if compact {
                VStack(alignment: .leading, spacing: 0) {
                    Text(SuiteTime.when(meeting.start, now: now).uppercased()).font(.system(size: 10, weight: .heavy)).tracking(0.8).opacity(0.75)
                    Text(meeting.title).font(.system(size: 14.5, weight: .bold)).lineLimit(3).padding(.top, 4)
                    Text(SuiteTime.span(meeting)).font(.system(size: 11.5)).opacity(0.78).lineLimit(1).padding(.top, 3)
                    Spacer(minLength: 4)
                    if let link {
                        SwiftUI.Link(destination: link) { SuitePill(title: "Join", icon: "video.fill", fg: tone.onAccent, bg: tone.accent, height: 28) }
                    }
                }
                .foregroundStyle(tone.onContainer).padding(12).frame(width: 136).frame(maxHeight: .infinity, alignment: .topLeading)
                .background(tone.container, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            } else {
                HStack(spacing: 12) {
                    Capsule().fill(tone.accent).frame(width: 4)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("NEXT · \(SuiteTime.when(meeting.start, now: now).uppercased())").font(.system(size: 10, weight: .heavy)).tracking(0.8).opacity(0.75)
                        Text(meeting.title).font(.system(size: 15, weight: .bold)).lineLimit(1)
                        Text(SuiteTime.span(meeting) + (meeting.place.isEmpty ? "" : " · " + meeting.place)).font(.system(size: 11.5)).opacity(0.78).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    if let link {
                        SwiftUI.Link(destination: link) { SuitePill(title: "Join", icon: "video.fill", fg: tone.onAccent, bg: tone.accent, height: 30) }.frame(width: 76)
                    }
                }
                .foregroundStyle(tone.onContainer).padding(12).frame(height: 68)
                .background(tone.container, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
            }
        } else {
            let allow = !calendar
            SwiftUI.Link(destination: suiteURL(allow ? "agent://calendar" : "agent://today")) {
                VStack(alignment: .leading, spacing: 4) {
                    Image(systemName: allow ? "calendar.badge.plus" : "sun.max.fill").font(.system(size: 18, weight: .semibold))
                    Text(allow ? "Show my meetings" : "No meetings").font(.system(size: 13.5, weight: .bold))
                    Text(allow ? "Allow Calendar once" : "The rest of today is yours").font(.system(size: 11.5)).opacity(0.75)
                }
                .foregroundStyle(tone.onContainer).padding(12)
                .frame(maxWidth: compact ? 136 : .infinity, maxHeight: compact ? .infinity : 68, alignment: .leading)
                .background(tone.container, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            }
        }
    }
}

struct TodoRow: View {
    let todo: HomeSnapshot.Todo
    let now: Date
    let tone: SuiteTone

    private var due: (String, Bool)? {
        guard let due = todo.due else { return nil }
        let cal = Calendar.current
        if due < now { return ("Overdue", true) }
        if cal.isDateInToday(due) { return ("Due " + due.formatted(date: .omitted, time: .shortened), true) }
        if cal.isDateInTomorrow(due) { return ("Tomorrow", false) }
        return (due.formatted(.dateTime.weekday(.wide)), false)
    }

    var body: some View {
        HStack(spacing: 9) {
            Button(intent: ToggleTodoIntent(taskID: todo.id)) {
                ZStack {
                    RoundedRectangle(cornerRadius: 7, style: .continuous).fill(todo.done ? tone.accent : Color.clear)
                    RoundedRectangle(cornerRadius: 7, style: .continuous).strokeBorder(todo.done ? tone.accent : tone.faint, lineWidth: 2)
                    if todo.done { Image(systemName: "checkmark").font(.system(size: 11, weight: .heavy)).foregroundStyle(tone.onAccent) }
                }
                .frame(width: 22, height: 22)
            }
            .buttonStyle(.plain).disabled(todo.done).accessibilityLabel("Mark \(todo.title) done")
            VStack(alignment: .leading, spacing: 0) {
                Text(todo.title).font(.system(size: 13, weight: .semibold)).lineLimit(1)
                    .foregroundStyle(todo.done ? tone.faint : tone.ink).strikethrough(todo.done, color: tone.faint)
                if !todo.done, let due {
                    Text(due.0).font(.system(size: 11, weight: due.1 ? .semibold : .regular)).foregroundStyle(due.1 ? tone.amber : tone.muted)
                }
            }
            Spacer(minLength: 0)
        }
    }
}

// MARK: - 5. Walk home

struct WalkView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var metres: Double? {
        guard let place = entry.place, let fix = entry.fix else { return nil }
        return WalkEstimate.metres(from: fix, to: place)
    }
    private var minutes: Int? { metres.map(WalkEstimate.minutes) }
    private var walkURL: URL { suiteURL("agent://walk?id=\(entry.place?.id ?? "")") }
    private var line: String {
        guard let minutes, let metres else { return "Tap to walk with Hina" }
        return "\(minutes) min · \(WalkEstimate.distance(metres))"
    }

    var body: some View {
        if let place = entry.place {
            switch family {
            case .accessoryCircular:
                ZStack {
                    AccessoryWidgetBackground()
                    VStack(spacing: 1) {
                        Image(systemName: "figure.walk").font(.system(size: 16, weight: .bold))
                        Text(minutes.map { "\($0)m" } ?? "Go").font(.system(size: 15, weight: .heavy)).minimumScaleFactor(0.7)
                    }
                    .widgetAccentable()
                }
                .widgetURL(walkURL).suiteCard { Color.clear }
            case .accessoryRectangular:
                HStack(spacing: 9) {
                    Image(systemName: "figure.walk").font(.system(size: 15, weight: .bold)).frame(width: 30, height: 30)
                        .background(Circle().fill(.white.opacity(0.18))).widgetAccentable()
                    VStack(alignment: .leading, spacing: 1) {
                        Text(place.name).font(.headline).lineLimit(1).widgetAccentable()
                        Text(line).font(.caption).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .widgetURL(walkURL).suiteCard { Color.clear }
            case .systemMedium: medium(place).suiteCard { tone.surface }
            default: small(place).suiteCard { tone.surface }
            }
        } else {
            noPlace
        }
    }

    @ViewBuilder private var noPlace: some View {
        switch family {
        case .accessoryCircular, .accessoryRectangular, .accessoryInline:
            Label("Save a place", systemImage: "house.fill").widgetURL(suiteURL("agent://place-here")).suiteCard { Color.clear }
        default:
            SwiftUI.Link(destination: suiteURL("agent://place-here")) {
                VStack(alignment: .leading, spacing: 4) {
                    Image(systemName: "house.fill").font(.system(size: 20, weight: .bold)).foregroundStyle(tone.accent)
                    Spacer(minLength: 0)
                    Text("Save this spot").font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                    Text("Name it once, then walk back here with one tap").font(.system(size: 11.5)).foregroundStyle(tone.muted).lineLimit(3)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading).padding(15)
            }
            .suiteCard { tone.surface }
        }
    }

    private func small(_ place: HomeSnapshot.Place) -> some View {
        ZStack(alignment: .bottom) {
            WalkMap(tone: tone, size: CGSize(width: 170, height: 112), from: CGPoint(x: 34, y: 88), to: CGPoint(x: 132, y: 38), bend: 18)
                .frame(maxHeight: .infinity, alignment: .top)
            LinearGradient(colors: [tone.surface.opacity(0), tone.surface], startPoint: .top, endPoint: UnitPoint(x: 0.5, y: 0.34))
                .frame(height: 82)
            HStack(alignment: .bottom) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(place.name).font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted).lineLimit(1)
                    if let minutes, let metres {
                        HStack(alignment: .firstTextBaseline, spacing: 3) {
                            Text("\(minutes)").font(.system(size: 27, weight: .heavy)).foregroundStyle(tone.ink)
                            Text("min").font(.system(size: 13, weight: .bold)).foregroundStyle(tone.ink)
                            Text(WalkEstimate.distance(metres)).font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1).fixedSize()
                        }
                    } else {
                        Text("Walk back").font(.system(size: 17, weight: .bold)).foregroundStyle(tone.ink)
                    }
                }
                Spacer(minLength: 4)
                Image(systemName: "figure.walk").font(.system(size: 17, weight: .bold)).foregroundStyle(tone.onAccent)
                    .frame(width: 36, height: 36).background(Circle().fill(tone.accent))
            }
            .padding(14)
        }
        .widgetURL(walkURL)
    }

    private func medium(_ place: HomeSnapshot.Place) -> some View {
        HStack(spacing: 0) {
            WalkMap(tone: tone, size: CGSize(width: 170, height: 170), from: CGPoint(x: 36, y: 128), to: CGPoint(x: 130, y: 46), bend: 26)
            VStack(alignment: .leading, spacing: 0) {
                Label("WALK HOME", systemImage: "house.fill").font(.system(size: 10, weight: .heavy)).foregroundStyle(tone.accent)
                Text(place.name).font(.system(size: 16, weight: .bold)).foregroundStyle(tone.ink).lineLimit(1).padding(.top, 4)
                if let minutes, let metres {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Text("\(minutes)").font(.system(size: 30, weight: .heavy))
                        Text("min").font(.system(size: 14, weight: .bold))
                    }
                    .foregroundStyle(tone.ink).padding(.top, 2)
                    Text("\(WalkEstimate.distance(metres)) · arrive \(entry.date.addingTimeInterval(Double(minutes) * 60).formatted(date: .omitted, time: .shortened))")
                        .font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1)
                } else {
                    Text("Hina finds you and walks you there").font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(2).padding(.top, 6)
                }
                Spacer(minLength: 4)
                HStack(spacing: 7) {
                    SwiftUI.Link(destination: walkURL) { SuitePill(title: "Walk", icon: "figure.walk", fg: tone.onAccent, bg: tone.accent) }
                    SwiftUI.Link(destination: suiteURL("agent://maps?id=\(place.id)")) { SuitePill(title: "Maps", fg: tone.onContainer, bg: tone.container) }.frame(width: 64)
                }
            }
            .padding(16)
        }
    }
}

/// A drawn map: soft contours, two roads, the dotted route, Hina where he is and a house pin where he is going.
struct WalkMap: View {
    let tone: SuiteTone
    let size: CGSize
    let from: CGPoint
    let to: CGPoint
    let bend: CGFloat

    var body: some View {
        ZStack(alignment: .topLeading) {
            Canvas { context, bounds in
                let w = bounds.width, h = bounds.height
                let contour = tone.ink.opacity(tone.dark ? 0.06 : 0.05), road = tone.ink.opacity(tone.dark ? 0.10 : 0.08)
                for i in 0..<7 {
                    let y = CGFloat(i)
                    var p = Path()
                    p.move(to: CGPoint(x: -20, y: h * (0.15 + y * 0.14)))
                    p.addCurve(to: CGPoint(x: w + 20, y: h * (0.12 + y * 0.15)),
                               control1: CGPoint(x: w * 0.3, y: h * (0.05 + y * 0.16)), control2: CGPoint(x: w * 0.6, y: h * (0.3 + y * 0.12)))
                    context.stroke(p, with: .color(contour), lineWidth: 1.4)
                }
                var r1 = Path()
                r1.move(to: CGPoint(x: -10, y: h * 0.55))
                r1.addCurve(to: CGPoint(x: w + 10, y: h * 0.62), control1: CGPoint(x: w * 0.35, y: h * 0.45), control2: CGPoint(x: w * 0.55, y: h * 0.75))
                context.stroke(r1, with: .color(road), style: StrokeStyle(lineWidth: 7, lineCap: .round))
                var r2 = Path()
                r2.move(to: CGPoint(x: w * 0.62, y: -10))
                r2.addCurve(to: CGPoint(x: w * 0.58, y: h + 10), control1: CGPoint(x: w * 0.55, y: h * 0.4), control2: CGPoint(x: w * 0.7, y: h * 0.6))
                context.stroke(r2, with: .color(road), lineWidth: 5)
                var route = Path()
                route.move(to: from)
                route.addQuadCurve(to: to, control: CGPoint(x: (from.x + to.x) / 2 + bend, y: (from.y + to.y) / 2 + bend * 0.6))
                context.stroke(route, with: .color(tone.accent.opacity(0.22)), style: StrokeStyle(lineWidth: 9, lineCap: .round))
                context.stroke(route, with: .color(tone.accent), style: StrokeStyle(lineWidth: 3.4, lineCap: .round, dash: [1, 7]))
            }
            HinaFace(mood: .busy, look: CGSize(width: 0.8, height: -0.6), body_: tone.accent, eye: tone.onAccent)
                .frame(width: 30, height: 30).offset(x: from.x - 15, y: from.y - 17)
            Image(systemName: "house.fill").font(.system(size: 13, weight: .bold)).foregroundStyle(tone.onAccent)
                .frame(width: 28, height: 28).background(Circle().fill(tone.accent)).shadow(color: .black.opacity(0.2), radius: 4, y: 3)
                .offset(x: to.x - 14, y: to.y - 30)
        }
        .frame(width: size.width, height: size.height)
        .background(tone.map)
        .clipped()
    }
}

// MARK: - 6. Codes

struct CodesView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }

    var body: some View {
        switch family {
        case .accessoryRectangular, .accessoryCircular, .accessoryInline:
            // The Lock Screen never shows a code.
            HStack(spacing: 9) {
                Image(systemName: "lock.fill").font(.system(size: 13, weight: .bold)).frame(width: 30, height: 30)
                    .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.18))).widgetAccentable()
                VStack(alignment: .leading, spacing: 1) {
                    Text("Codes").font(.headline).widgetAccentable()
                    Text("Unlock to see").font(.caption)
                }
                Spacer(minLength: 0)
            }
            .widgetURL(suiteURL("agent://codes")).suiteCard { Color.clear }
        default:
            if let codes = entry.codes {
                if codes.isEmpty { none } else if family == .systemSmall { small(codes[0]) } else { medium(Array(codes.prefix(3))) }
            } else {
                locked
            }
        }
    }

    private var none: some View {
        SwiftUI.Link(destination: suiteURL("agent://codes")) {
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: "key.fill").font(.system(size: 18, weight: .bold)).foregroundStyle(tone.accent)
                Spacer(minLength: 0)
                Text("No codes yet").font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                Text("Add one in Authenticator").font(.system(size: 11.5)).foregroundStyle(tone.muted)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading).padding(15)
        }
        .suiteCard { tone.surface }
    }

    private var locked: some View {
        VStack(spacing: 7) {
            Image(systemName: "lock.fill").font(.system(size: 19, weight: .bold)).foregroundStyle(tone.onContainer)
                .frame(width: 44, height: 44).background(tone.container, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
            Text("Codes are hidden").font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
            Text("Unlock your iPhone to see them").font(.system(size: 12)).foregroundStyle(tone.muted).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity).padding(12)
        .widgetURL(suiteURL("agent://codes"))
        .suiteCard { tone.surface }
    }

    private func spaced(_ code: String) -> String {
        guard code.count == 6 || code.count == 8 else { return code }
        let half = code.count / 2
        return String(code.prefix(half)) + " " + String(code.suffix(half))
    }

    private func ring(ends: Date, period: Int, size: CGFloat) -> some View {
        ProgressView(timerInterval: ends.addingTimeInterval(-Double(period))...ends, countsDown: true) { EmptyView() } currentValueLabel: { EmptyView() }
            .progressViewStyle(.circular).tint(tone.accent).frame(width: size, height: size)
    }

    private func copiedRecently(_ item: CodeItem) -> Bool {
        entry.home.copied == item.id && (entry.home.copiedAt.map { entry.date.timeIntervalSince($0) < 30 } ?? false)
    }

    private func small(_ item: CodeItem) -> some View {
        let live = item.live(at: entry.date)
        return Button(intent: CopyCodeIntent(codeID: item.id)) {
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    SuiteTile(text: String(item.brand.prefix(1)).uppercased(), color: tone.ink, size: 30)
                    Spacer()
                    if let live { ring(ends: live.ends, period: live.period, size: 26) }
                }
                Spacer(minLength: 0)
                Text(item.title).font(.system(size: 12.5, weight: .semibold)).foregroundStyle(tone.muted).lineLimit(1)
                Text(live.map { spaced($0.code) } ?? "Open to refresh")
                    .font(.system(size: 29, weight: .bold, design: .monospaced)).foregroundStyle(tone.ink)
                    .minimumScaleFactor(0.6).lineLimit(1).privacySensitive()
                Label(copiedRecently(item) ? "Copied" : "Tap to copy", systemImage: copiedRecently(item) ? "checkmark" : "doc.on.doc")
                    .font(.system(size: 11, weight: .semibold)).foregroundStyle(tone.accent).padding(.top, 3)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(15)
        }
        .buttonStyle(.plain)
        .suiteCard { tone.surface }
    }

    private func medium(_ items: [CodeItem]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                let live = item.live(at: entry.date)
                if index > 0 { Rectangle().fill(tone.line).frame(height: 1).padding(.leading, 40) }
                Button(intent: CopyCodeIntent(codeID: item.id)) {
                    HStack(spacing: 10) {
                        SuiteTile(text: String(item.brand.prefix(1)).uppercased(), color: tone.ink, size: 30)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(copiedRecently(item) ? "Copied" : item.title).font(.system(size: 11.5, weight: .semibold))
                                .foregroundStyle(copiedRecently(item) ? tone.accent : tone.muted).lineLimit(1)
                            Text(live.map { spaced($0.code) } ?? "Open to refresh")
                                .font(.system(size: 20, weight: .bold, design: .monospaced)).foregroundStyle(tone.ink).lineLimit(1).privacySensitive()
                        }
                        Spacer(minLength: 0)
                        if let live { ring(ends: live.ends, period: live.period, size: 24) }
                    }
                }
                .buttonStyle(.plain)
            }
            Spacer(minLength: 0)
        }
        .padding(15)
        .suiteCard { tone.surface }
    }
}

// MARK: - 7. Quick actions

struct QuickView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var stay: Bool { entry.home.stayConnected }

    var body: some View {
        if family == .systemMedium {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 8) {
                    HinaFace(mood: .busy, look: CGSize(width: 0.6, height: -0.2), body_: tone.accent, eye: tone.onAccent).frame(width: 24, height: 24)
                    Text(entry.home.agentName).font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink)
                    Spacer()
                    Circle().fill(entry.home.online ? tone.green : tone.faint).frame(width: 7, height: 7)
                    Text(entry.home.online ? (entry.home.nodeName.isEmpty ? "Connected" : "Connected · \(entry.home.nodeName)") : "Offline")
                        .font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(1)
                }
                Spacer(minLength: 8)
                HStack(spacing: 7) {
                    talk("Talk"); note("Note"); photo("Last photo"); stayTile("Stay connected")
                }
                .frame(height: 94)
            }
            .padding(14)
            .suiteGlow(tone)
        } else {
            VStack(spacing: 6) {
                HStack(spacing: 6) { talk("Talk"); note("Note") }
                HStack(spacing: 6) { photo("Last photo"); stayTile("Stay on") }
            }
            .padding(8)
            .suiteCard { tone.surface }
        }
    }

    private func talk(_ label: String) -> some View {
        SwiftUI.Link(destination: suiteURL("agent://call")) {
            tile(fg: tone.onAccent, bg: tone.accent, label: label) {
                HinaFace(mood: .busy, body_: tone.onAccent, eye: tone.accent, listening: true).frame(width: 28, height: 28)
            }
        }
    }
    private func note(_ label: String) -> some View {
        SwiftUI.Link(destination: suiteURL("agent://compose")) {
            tile(fg: tone.onContainer, bg: tone.container, label: label) { Image(systemName: "pencil").font(.system(size: 18, weight: .bold)) }
        }
    }
    private func photo(_ label: String) -> some View {
        SwiftUI.Link(destination: suiteURL("agent://photo")) {
            tile(fg: tone.ink, bg: tone.quiet, label: label) { Image(systemName: "photo").font(.system(size: 18, weight: .bold)) }
        }
    }
    private func stayTile(_ label: String) -> some View {
        Button(intent: StayConnectedIntent(on: !stay)) {
            tile(fg: stay ? tone.green : tone.muted, bg: stay ? tone.greenFill : tone.quiet, label: label) {
                HStack(alignment: .top) {
                    Image(systemName: "antenna.radiowaves.left.and.right").font(.system(size: 17, weight: .bold))
                    Spacer(minLength: 0)
                    Capsule().fill(stay ? tone.green : tone.faint.opacity(0.5)).frame(width: 26, height: 15)
                        .overlay(alignment: stay ? .trailing : .leading) { Circle().fill(.white).frame(width: 11, height: 11).padding(2) }
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(stay ? "Turn Stay connected off" : "Turn Stay connected on")
    }

    private func tile<Icon: View>(fg: Color, bg: Color, label: String, @ViewBuilder icon: () -> Icon) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            icon()
            Spacer(minLength: 0)
            Text(label).font(.system(size: 12, weight: .bold)).lineLimit(2).minimumScaleFactor(0.85)
        }
        .foregroundStyle(fg).padding(10)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(bg, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

// MARK: - 8. Hina Now (the one card that matters right now)

struct HinaNowView: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let dark: Bool
    private var tone: SuiteTone { SuiteTone(dark: dark) }
    private var card: HinaNow.Card { HinaNow.pick(home: entry.home, pulse: entry.pulse, at: entry.date) }

    var body: some View {
        switch card {
        case .need:
            NeedsView(entry: entry, family: family, dark: dark)
        case .walk(let walk):
            WalkView(entry: walking(walk), family: family == .systemLarge ? .systemMedium : family, dark: dark)
        case .helpers:
            AgentsView(entry: entry, family: family, dark: dark)
        case .meeting(let meeting):
            NowMeeting(meeting: meeting, entry: entry, family: family, tone: tone)
        case .todo(let todo):
            NowTodo(todo: todo, entry: entry, family: family, tone: tone)
        case .idle:
            NowIdle(entry: entry, family: family, tone: tone)
        }
    }

    private func walking(_ walk: HomeSnapshot.Walking) -> SuiteEntry {
        var copy = entry
        copy.place = walk.place
        copy.fix = entry.home.fix
        return copy
    }
}

/// The small label at the top of every Hina Now card, so he knows why this card is the one showing.
struct NowLabel: View {
    let text: String
    let icon: String
    let color: Color
    var body: some View {
        Label(text.uppercased(), systemImage: icon).font(.system(size: 10, weight: .heavy)).tracking(0.7)
            .foregroundStyle(color).lineLimit(1)
    }
}

struct NowMeeting: View {
    let meeting: HomeSnapshot.Meeting
    let entry: SuiteEntry
    let family: WidgetFamily
    let tone: SuiteTone
    private var link: URL? { meeting.join.flatMap(URL.init(string:)) }
    private var started: Bool { meeting.start <= entry.date }

    private var countdown: some View {
        Group {
            if started { Text("Started") } else { Text(meeting.start, style: .relative) }
        }
        .monospacedDigit()
    }

    var body: some View {
        switch family {
        case .systemSmall:
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top) {
                    NowLabel(text: started ? "Now" : "Soon", icon: "video.fill", color: tone.onContainer)
                    Spacer(minLength: 0)
                    HinaFace(mood: .alert, look: CGSize(width: -0.6, height: -0.2), body_: tone.accent, eye: tone.onAccent)
                        .widgetAccentable().frame(width: 30, height: 30)
                }
                Spacer(minLength: 0)
                countdown.font(.system(size: 20, weight: .heavy)).foregroundStyle(tone.onContainer).lineLimit(1).minimumScaleFactor(0.7)
                Text(meeting.title).font(.system(size: 13, weight: .bold)).foregroundStyle(tone.onContainer).lineLimit(2).padding(.top, 2)
                if let link {
                    SwiftUI.Link(destination: link) { SuitePill(title: "Join", icon: "video.fill", fg: tone.onAccent, bg: tone.accent, height: 28) }
                        .padding(.top, 8)
                }
            }
            .padding(14)
            .suiteCard { tone.container }
            .widgetURL(link ?? suiteURL("agent://today"))
        case .systemLarge:
            VStack(alignment: .leading, spacing: 0) {
                hero.padding(16).background(tone.container)
                NowComingUp(entry: entry, skip: meeting.id, tone: tone).padding(16)
            }
            .suiteCard { tone.surface }
            .widgetURL(suiteURL("agent://today"))
        default:
            hero.padding(16).suiteCard { tone.container }.widgetURL(link ?? suiteURL("agent://today"))
        }
    }

    private var hero: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 0) {
                NowLabel(text: started ? "Meeting now" : "Meeting soon", icon: "video.fill", color: tone.onContainer)
                HStack(alignment: .firstTextBaseline, spacing: 5) {
                    if !started { Text("In").font(.system(size: 15, weight: .bold)) }
                    countdown.font(.system(size: 22, weight: .heavy))
                }
                .foregroundStyle(tone.onContainer).padding(.top, 5)
                Text(meeting.title).font(.system(size: 15, weight: .bold)).foregroundStyle(tone.onContainer).lineLimit(2).padding(.top, 2)
                Text(SuiteTime.span(meeting) + (meeting.place.isEmpty ? "" : " · " + meeting.place)).font(.system(size: 11.5))
                    .foregroundStyle(tone.onContainer.opacity(0.78)).lineLimit(1).padding(.top, 2)
                Spacer(minLength: 6)
                HStack(spacing: 7) {
                    if let link {
                        SwiftUI.Link(destination: link) { SuitePill(title: "Join", icon: "video.fill", fg: tone.onAccent, bg: tone.accent) }
                    }
                    SwiftUI.Link(destination: suiteURL("agent://today")) {
                        SuitePill(title: "Brief me", icon: "sparkles", fg: tone.onContainer, bg: tone.surface.opacity(0.55))
                    }
                }
            }
            HinaFace(mood: .alert, look: CGSize(width: -0.7, height: -0.2), body_: tone.accent, eye: tone.onAccent)
                .widgetAccentable().frame(width: 54, height: 54)
        }
        .frame(maxHeight: family == .systemLarge ? 170 : .infinity)
    }
}

struct NowTodo: View {
    let todo: HomeSnapshot.Todo
    let entry: SuiteEntry
    let family: WidgetFamily
    let tone: SuiteTone
    private var dueText: String {
        guard let due = todo.due else { return "Today" }
        return due < entry.date ? "Overdue" : "Due " + due.formatted(date: .omitted, time: .shortened)
    }

    var body: some View {
        switch family {
        case .systemSmall:
            VStack(alignment: .leading, spacing: 0) {
                HStack(alignment: .top) {
                    NowLabel(text: dueText, icon: "checklist", color: tone.amber)
                    Spacer(minLength: 0)
                }
                Spacer(minLength: 0)
                Text(todo.title).font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink).lineLimit(3)
                Button(intent: ToggleTodoIntent(taskID: todo.id)) {
                    SuitePill(title: "Done", icon: "checkmark", fg: tone.onAccent, bg: tone.accent, height: 30)
                }
                .buttonStyle(.plain).padding(.top, 10)
            }
            .padding(14)
            .suiteGlow(tone)
            .widgetURL(suiteURL("agent://today"))
        case .systemLarge:
            VStack(alignment: .leading, spacing: 0) {
                hero.padding(16)
                Rectangle().fill(tone.line).frame(height: 1).padding(.horizontal, 16)
                NowComingUp(entry: entry, skip: todo.id, tone: tone).padding(16)
            }
            .suiteGlow(tone)
            .widgetURL(suiteURL("agent://today"))
        default:
            hero.padding(16).suiteGlow(tone).widgetURL(suiteURL("agent://today"))
        }
    }

    private var hero: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 0) {
                NowLabel(text: dueText, icon: "checklist", color: tone.amber)
                Text(todo.title).font(.system(size: 17, weight: .bold)).foregroundStyle(tone.ink).lineLimit(2).padding(.top, 6)
                if entry.home.todosOpen > 1 {
                    Text("\(entry.home.todosOpen - 1) more on your list").font(.system(size: 12)).foregroundStyle(tone.muted).padding(.top, 2)
                }
                Spacer(minLength: 6)
                HStack(spacing: 7) {
                    Button(intent: ToggleTodoIntent(taskID: todo.id)) {
                        SuitePill(title: "Done", icon: "checkmark", fg: tone.onAccent, bg: tone.accent)
                    }
                    .buttonStyle(.plain)
                    SwiftUI.Link(destination: suiteURL("agent://compose")) {
                        SuitePill(title: "Ask Hina", icon: "bubble.left.fill", fg: tone.onContainer, bg: tone.container)
                    }
                }
            }
            HinaFace(mood: .busy, look: CGSize(width: -0.7, height: 0.3), body_: tone.accent, eye: tone.onAccent)
                .widgetAccentable().frame(width: 50, height: 50)
        }
        .frame(maxHeight: family == .systemLarge ? 150 : .infinity)
    }
}

struct NowIdle: View {
    let entry: SuiteEntry
    let family: WidgetFamily
    let tone: SuiteTone
    private var next: String? { HinaNow.nextThing(home: entry.home, at: entry.date) }
    private var mood: PulseSnapshot.Mood { entry.pulse.mood(at: entry.date) == .happy ? .happy : .sleep }
    private var headline: String {
        if mood == .happy, let done = entry.pulse.lastDone { return "Done: \(done)" }
        return entry.home.needs.isEmpty ? "All clear" : "Nothing urgent"
    }

    var body: some View {
        switch family {
        case .systemSmall:
            VStack(alignment: .leading, spacing: 0) {
                HinaFace(mood: mood, body_: tone.accent, eye: tone.onAccent).widgetAccentable().frame(width: 58, height: 58)
                Spacer(minLength: 0)
                Text(suiteGreeting(entry.date)).font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted)
                Text(headline).font(.system(size: 15, weight: .bold)).foregroundStyle(tone.ink).lineLimit(2)
                if let next {
                    Text(next).font(.system(size: 11.5)).foregroundStyle(tone.muted).lineLimit(2).padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .suiteGlow(tone)
            .widgetURL(suiteURL("agent://compose"))
        case .systemLarge:
            VStack(alignment: .leading, spacing: 0) {
                hero.frame(height: 150)
                Rectangle().fill(tone.line).frame(height: 1).padding(.vertical, 12)
                NowComingUp(entry: entry, skip: "", tone: tone)
            }
            .padding(16)
            .suiteGlow(tone)
            .widgetURL(suiteURL("agent://compose"))
        default:
            hero.padding(16).suiteGlow(tone).widgetURL(suiteURL("agent://compose"))
        }
    }

    private var hero: some View {
        HStack(spacing: 14) {
            HinaFace(mood: mood, body_: tone.accent, eye: tone.onAccent).widgetAccentable().frame(width: 76, height: 76)
            VStack(alignment: .leading, spacing: 0) {
                Text(suiteGreeting(entry.date)).font(.system(size: 12, weight: .semibold)).foregroundStyle(tone.muted)
                Text(headline).font(.system(size: 17, weight: .bold)).foregroundStyle(tone.ink).lineLimit(2)
                Text(next ?? "Nothing on your plate. \(entry.home.agentName) is here when you need her.")
                    .font(.system(size: 12)).foregroundStyle(tone.muted).lineLimit(2).padding(.top, 2)
                Spacer(minLength: 6)
                HStack(spacing: 7) {
                    SwiftUI.Link(destination: suiteURL("agent://call")) { SuitePill(title: "Talk", icon: "mic.fill", fg: tone.onAccent, bg: tone.accent) }
                    SwiftUI.Link(destination: suiteURL("agent://compose")) { SuitePill(title: "Type", icon: "pencil", fg: tone.onContainer, bg: tone.container) }
                }
            }
        }
    }
}

/// The rest of his day under a Hina Now hero: meetings and open tasks in time order.
struct NowComingUp: View {
    let entry: SuiteEntry
    let skip: String
    let tone: SuiteTone

    private struct Row: Identifiable {
        let id: String
        let title: String
        let when: String
        let meeting: Bool
        let at: Date
    }

    private var rows: [Row] {
        let meetings = entry.home.meetings.filter { $0.end > entry.date && $0.id != skip }
            .map { Row(id: $0.id, title: $0.title, when: SuiteTime.when($0.start, now: entry.date), meeting: true, at: $0.start) }
        let todos = entry.home.todos.filter { !$0.done && $0.id != skip }
            .map { Row(id: $0.id, title: $0.title, when: $0.due.map { SuiteTime.when($0, now: entry.date) } ?? "Today", meeting: false,
                       at: $0.due ?? .distantFuture) }
        return Array((meetings + todos).sorted { $0.at < $1.at }.prefix(4))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            Text("Coming up").font(.system(size: 14, weight: .bold)).foregroundStyle(tone.ink)
            if rows.isEmpty {
                Text("Nothing else today").font(.system(size: 12)).foregroundStyle(tone.muted)
            }
            ForEach(rows) { row in
                HStack(spacing: 10) {
                    Image(systemName: row.meeting ? "video.fill" : "circle").font(.system(size: 11, weight: .bold))
                        .foregroundStyle(row.meeting ? tone.accent : tone.faint).frame(width: 18)
                    Text(row.title).font(.system(size: 13, weight: .semibold)).foregroundStyle(tone.ink).lineLimit(1)
                    Spacer(minLength: 6)
                    Text(row.when).font(.system(size: 11.5, weight: .semibold)).foregroundStyle(tone.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
    }
}

// MARK: - Preview data (widget gallery, placeholders and the CI screenshots)

extension HomeSnapshot {
    static func preview(at now: Date = Date()) -> HomeSnapshot {
        var snap = HomeSnapshot(updated: now)
        snap.online = true
        snap.nodeName = "impetix"
        snap.needs = [
            .init(id: "n1", kind: "approval", title: "Merge the Lender Selector review fixes", detail: "PR #214", by: "Guavas helper",
                  safe: true, options: [], at: now.addingTimeInterval(-540)),
            .init(id: "n2", kind: "question", title: "Which date for the Wix renewal?", detail: "", by: "Hina",
                  safe: false, options: ["Today", "Monday"], at: now.addingTimeInterval(-1800)),
        ]
        snap.todos = [
            .init(id: "t1", title: "Confirm 0.15.136 on the A35", due: now.addingTimeInterval(3 * 3600), done: false),
            .init(id: "t2", title: "Reply to Adam", due: nil, done: false),
            .init(id: "t3", title: "Wix renewal", due: nil, done: true),
        ]
        snap.todosOpen = 2
        snap.doneToday = 1
        snap.calendar = true
        snap.meetings = [
            .init(id: "m1", title: "Guavas stand-up", start: now.addingTimeInterval(12 * 60), end: now.addingTimeInterval(42 * 60),
                  place: "Teams", join: "https://teams.microsoft.com"),
        ]
        snap.places = [.init(id: "p1", name: "Granny's home", lat: -30.554641, lon: 28.544251)]
        snap.fix = .init(lat: -30.5462, lon: 28.5321, at: now)
        return snap
    }
}

extension PulseSnapshot {
    static func preview(at now: Date = Date()) -> PulseSnapshot {
        PulseSnapshot(updated: now, online: true, agentName: "Hina", helpers: [
            .init(id: "h1", title: "iPhone widget suite", line: "Building the Codes widget", project: "Agent Desktop App", color: "iris",
                  started: now.addingTimeInterval(-1260), waiting: false),
            .init(id: "h2", title: "Lender Selector review", line: "Running the pre-merge checks", project: "Guavas", color: "forest",
                  started: now.addingTimeInterval(-480), waiting: false),
        ], move: nil, movesLeft: 2, lastDone: "SEI weekly cards")
    }
}

extension CodeItem {
    static var preview: [CodeItem] {
        [
            .init(id: "c1", title: "GitHub", brand: "GitHub", otp: nil,
                  windows: [.init(code: "482913", ends: Date().addingTimeInterval(18), period: 30)]),
            .init(id: "c2", title: "Microsoft", brand: "Microsoft", otp: nil,
                  windows: [.init(code: "730551", ends: Date().addingTimeInterval(18), period: 30)]),
            .init(id: "c3", title: "Cloudflare", brand: "Cloudflare", otp: nil,
                  windows: [.init(code: "115208", ends: Date().addingTimeInterval(18), period: 30)]),
        ]
    }
}

extension SuiteEntry {
    static func preview(at now: Date = Date()) -> SuiteEntry {
        let home = HomeSnapshot.preview(at: now)
        return SuiteEntry(date: now, home: home, pulse: .preview(at: now), codes: CodeItem.preview, place: home.places.first, fix: home.fix)
    }
}
