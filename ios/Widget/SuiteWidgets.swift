import AppIntents
import SwiftUI
import WidgetKit

// The Hina widget suite's configurations, timelines and Control Center controls. Data comes only from the App Group
// (home.json, pulse.json, codes.json, look.json), written by the app when it syncs; the widget never calls the network.

enum SuiteLoad {
    static func entry(at date: Date, codes: Bool = false) -> SuiteEntry {
        let home = HomeStore.read()
        let pulse = PulseStore.read()
        let card = HinaNow.pick(home: home, pulse: pulse, at: date)
        return SuiteEntry(date: date, home: home, pulse: pulse, codes: codes ? CodesStore.read() : nil,
                          place: home.places.first, fix: home.fix,
                          relevance: TimelineEntryRelevance(score: card.score, duration: 15 * 60))
    }

    /// Entries now and at every moment the picture changes by itself (a meeting inside 30 minutes, a due time, midnight),
    /// for the next six hours. The app reloads every timeline when it syncs, so this only covers the gaps.
    static func timeline(now: Date = Date()) -> Timeline<SuiteEntry> {
        let home = HomeStore.read()
        let times = [now] + Array(HinaNow.switchTimes(home: home, from: now, until: now.addingTimeInterval(6 * 3600)).prefix(30))
        return Timeline(entries: times.map { entry(at: $0) }, policy: .after(now.addingTimeInterval(30 * 60)))
    }

    /// Codes change every period: one entry per boundary for ten minutes. Locked, the file cannot be read, so the
    /// widget shows "Codes are hidden" and looks again shortly after.
    static func codesTimeline(now: Date = Date()) -> Timeline<SuiteEntry> {
        guard let codes = CodesStore.read(), !codes.isEmpty else {
            return Timeline(entries: [entry(at: now, codes: true)], policy: .after(now.addingTimeInterval(120)))
        }
        let period = Double(codes.compactMap { $0.live(at: now)?.period }.min() ?? 30)
        let first = (now.timeIntervalSince1970 / period).rounded(.down) * period
        let dates = [now] + (1...20).map { Date(timeIntervalSince1970: first + Double($0) * period) }
        let entries = dates.map { date -> SuiteEntry in
            var item = entry(at: date)
            item.codes = codes
            return item
        }
        return Timeline(entries: entries, policy: .atEnd)
    }
}

struct SuiteProvider: TimelineProvider {
    var codes = false
    func placeholder(in context: Context) -> SuiteEntry { .preview() }
    func getSnapshot(in context: Context, completion: @escaping (SuiteEntry) -> Void) {
        if context.isPreview && !HomeStore.read().fresh { completion(.preview()); return }
        completion(SuiteLoad.entry(at: Date(), codes: codes))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<SuiteEntry>) -> Void) {
        completion(codes ? SuiteLoad.codesTimeline() : SuiteLoad.timeline())
    }
}

/// Hands each view the family and colour scheme it is drawn in.
struct SuiteHost<Content: View>: View {
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme
    let content: (WidgetFamily, Bool) -> Content
    var body: some View { content(family, scheme == .dark) }
}

// MARK: - Widgets

struct HinaNowWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.now, provider: SuiteProvider()) { entry in
            SuiteHost { HinaNowView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Hina Now")
        .description("The one thing that matters right now: something for you, your next meeting, your walk, or Hina's day.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
        .contentMarginsDisabled()
    }
}

struct TalkWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.talk, provider: SuiteProvider()) { entry in
            SuiteHost { TalkView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Talk to Hina")
        .description("Start a live voice call with Hina in one tap.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct AgentsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.agents, provider: SuiteProvider()) { entry in
            SuiteHost { AgentsView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Agents at work")
        .description("Who is working for you right now, and for how long.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct NeedsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.needs, provider: SuiteProvider()) { entry in
            SuiteHost { NeedsView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Needs you")
        .description("Approvals and questions waiting for you. Safe ones answer right here.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryCircular, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct TodayWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.today, provider: SuiteProvider()) { entry in
            SuiteHost { TodayView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Today")
        .description("Your next meeting and your list. Tick things off from here.")
        .supportedFamilies([.systemMedium, .systemLarge, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct CodesWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.codes, provider: SuiteProvider(codes: true)) { entry in
            SuiteHost { CodesView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Codes")
        .description("Authenticator codes, tap to copy. Hidden while your iPhone is locked.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct QuickWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SuiteKind.quick, provider: SuiteProvider()) { entry in
            SuiteHost { QuickView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Quick actions")
        .description("Talk, a note, your last photo, and Stay connected.")
        .supportedFamilies([.systemSmall, .systemMedium])
        .contentMarginsDisabled()
    }
}

// MARK: - Walk home (he picks the place)

struct PlaceEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Place"
    static var defaultQuery = PlaceQuery()
    let id: String
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct PlaceQuery: EntityQuery {
    private func all() -> [PlaceEntity] { HomeStore.read().places.map { PlaceEntity(id: $0.id, name: $0.name) } }
    func entities(for identifiers: [String]) async throws -> [PlaceEntity] { all().filter { identifiers.contains($0.id) } }
    func suggestedEntities() async throws -> [PlaceEntity] { all() }
    func defaultResult() async -> PlaceEntity? { all().first }
}

struct WalkConfigIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "Walk to"
    static var description = IntentDescription("Choose the place this widget walks you to. Save places from the widget or in Agent.")
    @Parameter(title: "Place") var place: PlaceEntity?
    init() {}
}

struct WalkProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> SuiteEntry { .preview() }
    func snapshot(for configuration: WalkConfigIntent, in context: Context) async -> SuiteEntry {
        if context.isPreview && HomeStore.read().places.isEmpty { return .preview() }
        return entry(configuration, at: Date())
    }
    func timeline(for configuration: WalkConfigIntent, in context: Context) async -> Timeline<SuiteEntry> {
        Timeline(entries: [entry(configuration, at: Date())], policy: .after(Date().addingTimeInterval(20 * 60)))
    }
    private func entry(_ configuration: WalkConfigIntent, at date: Date) -> SuiteEntry {
        var item = SuiteLoad.entry(at: date)
        let places = item.home.places
        item.place = configuration.place.flatMap { chosen in places.first { $0.id == chosen.id } } ?? places.first
        return item
    }
}

struct WalkWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: SuiteKind.walk, intent: WalkConfigIntent.self, provider: WalkProvider()) { entry in
            SuiteHost { WalkView(entry: entry, family: $0, dark: $1) }
        }
        .configurationDisplayName("Walk home")
        .description("How far your place is on foot. Tap Walk and Hina guides you there.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular, .accessoryRectangular])
        .contentMarginsDisabled()
    }
}

struct SuiteWidgets: WidgetBundle {
    var body: some Widget {
        HinaNowWidget()
        TalkWidget()
        AgentsWidget()
        NeedsWidget()
        TodayWidget()
        WalkWidget()
        CodesWidget()
        QuickWidget()
    }
}

// MARK: - Control Center

@available(iOS 18.0, *)
struct StayConnectedValue: ControlValueProvider {
    var previewValue: Bool { false }
    func currentValue() async throws -> Bool { HomeStore.read().stayConnected }
}

@available(iOS 18.0, *)
struct StayConnectedControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: SuiteControlKind.stay, provider: StayConnectedValue()) { on in
            ControlWidgetToggle("Stay connected", isOn: on, action: StayConnectedToggleIntent()) { isOn in
                Label(isOn ? "On" : "Off", systemImage: "antenna.radiowaves.left.and.right")
            }
        }
        .displayName("Stay connected")
        .description("Keep Agent connected to your node in the background.")
    }
}

@available(iOS 18.0, *)
struct SendLastPhotoControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: SuiteControlKind.photo) {
            ControlWidgetButton(action: ControlLastPhotoIntent()) {
                Label("Last photo to Hina", systemImage: "photo.on.rectangle")
            }
        }
        .displayName("Last photo to Hina")
        .description("Open Agent with your newest photo attached.")
    }
}

@available(iOS 18.0, *)
struct WalkHomeControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: SuiteControlKind.walk) {
            ControlWidgetButton(action: ControlWalkHomeIntent()) {
                Label("Walk home", systemImage: "figure.walk")
            }
        }
        .displayName("Walk home with Hina")
        .description("Walking directions to your saved place.")
    }
}
