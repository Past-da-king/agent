import SwiftUI
import WidgetKit

/// CI screenshots of the widget suite: `--ui-fixture --preview-widgets-<page>` draws the real widget views at their real
/// sizes (iPhone 6.1" points) over the app. Debug builds only; release builds draw nothing.
struct WidgetGalleryOverlay: View {
    var body: some View {
        #if DEBUG
        if let page = ProcessInfo.processInfo.arguments.first(where: { $0.hasPrefix("--preview-widgets-") })?
            .dropFirst("--preview-widgets-".count) {
            WidgetGallery(page: String(page))
        }
        #endif
    }
}

#if DEBUG
struct WidgetGallery: View {
    let page: String
    @Environment(\.colorScheme) private var scheme
    private var dark: Bool { scheme == .dark }
    private let now = Date()

    private let small = CGSize(width: 170, height: 170)
    private let medium = CGSize(width: 364, height: 170)
    private let large = CGSize(width: 364, height: 382)

    private var base: SuiteEntry { .preview(at: now) }
    private var meetingSoon: SuiteEntry { var e = base; e.home.needs = []; return e }
    private var idle: SuiteEntry {
        var e = base
        e.home.needs = []
        e.home.meetings = [.init(id: "m2", title: "Ben check-in", start: now.addingTimeInterval(4 * 3600),
                                 end: now.addingTimeInterval(4.5 * 3600), place: "Teams", join: nil)]
        e.home.todos = e.home.todos.map { var t = $0; t.due = nil; return t }
        e.pulse.helpers = []
        return e
    }
    private var todoDue: SuiteEntry { var e = idle; e.home.todos[0].due = now.addingTimeInterval(2 * 3600); return e }
    private var walking: SuiteEntry {
        var e = idle
        e.home.walking = .init(place: e.home.places[0], started: now.addingTimeInterval(-300))
        return e
    }

    var body: some View {
        ZStack {
            (dark ? Color(white: 0.06) : Color(red: 0.93, green: 0.92, blue: 0.95)).ignoresSafeArea()
            ScrollView {
                VStack(spacing: 18) {
                    Text("Widgets · \(page)").font(.caption.weight(.bold)).foregroundStyle(.secondary)
                    content
                }
                .padding(.top, 60).padding(.bottom, 40)
                .frame(maxWidth: .infinity)
            }
        }
    }

    @ViewBuilder private var content: some View {
        switch page {
        case "now":
            row { tile(small) { HinaNowView(entry: meetingSoon, family: .systemSmall, dark: dark) }
                  tile(small) { HinaNowView(entry: todoDue, family: .systemSmall, dark: dark) } }
            tile(medium) { HinaNowView(entry: base, family: .systemMedium, dark: dark) }
            tile(large) { HinaNowView(entry: idle, family: .systemLarge, dark: dark) }
        case "now2":
            tile(medium) { HinaNowView(entry: meetingSoon, family: .systemMedium, dark: dark) }
            tile(medium) { HinaNowView(entry: walking, family: .systemMedium, dark: dark) }
            tile(large) { HinaNowView(entry: meetingSoon, family: .systemLarge, dark: dark) }
        case "talk":
            row { tile(small) { TalkView(entry: base, family: .systemSmall, dark: dark) }
                  tile(small) { NeedsView(entry: base, family: .systemSmall, dark: dark) } }
            tile(medium) { TalkView(entry: base, family: .systemMedium, dark: dark) }
            tile(medium) { AgentsView(entry: base, family: .systemMedium, dark: dark) }
            tile(medium) { NeedsView(entry: base, family: .systemMedium, dark: dark) }
        case "agents":
            tile(large) { AgentsView(entry: base, family: .systemLarge, dark: dark) }
            tile(large) { NeedsView(entry: base, family: .systemLarge, dark: dark) }
        case "today":
            tile(large) { TodayView(entry: base, family: .systemLarge, dark: dark) }
            tile(medium) { TodayView(entry: base, family: .systemMedium, dark: dark) }
            row { tile(small) { AgentsView(entry: base, family: .systemSmall, dark: dark) }
                  tile(small) { QuickView(entry: base, family: .systemSmall, dark: dark) } }
        default:
            row { tile(small) { WalkView(entry: base, family: .systemSmall, dark: dark) }
                  tile(small) { CodesView(entry: base, family: .systemSmall, dark: dark) } }
            tile(medium) { WalkView(entry: base, family: .systemMedium, dark: dark) }
            tile(medium) { CodesView(entry: base, family: .systemMedium, dark: dark) }
            tile(medium) { QuickView(entry: base, family: .systemMedium, dark: dark) }
        }
    }

    private func row<C: View>(@ViewBuilder _ items: () -> C) -> some View {
        HStack(spacing: 24) { items() }
    }

    private func tile<C: View>(_ size: CGSize, @ViewBuilder _ view: () -> C) -> some View {
        view()
            .frame(width: size.width, height: size.height)
            .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
            .shadow(color: .black.opacity(dark ? 0.4 : 0.12), radius: 10, y: 4)
    }
}
#endif
