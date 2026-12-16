import WidgetKit
import ActivityKit
import SwiftUI

struct Entry: TimelineEntry { let date: Date }
struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> Entry { Entry(date: .now) }
    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) { completion(placeholder(in: context)) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        completion(Timeline(entries: [placeholder(in: context)], policy: .never))
    }
}

struct Launcher: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AgentLauncher", provider: Provider()) { _ in
            VStack(alignment: .leading) {
                Mark(size: 42).widgetAccentable()
                Spacer()
                Text("Ask Agent").font(.headline)
                Text("Write or record").font(.caption).foregroundStyle(.secondary)
            }.frame(maxWidth: .infinity, alignment: .leading)
                .containerBackground(Color("Canvas"), for: .widget).widgetURL(URL(string: "agent://compose"))
        }.configurationDisplayName("Ask Agent").description("Open your conversation.").supportedFamilies([.systemSmall])
    }
}
struct Working: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: AgentActivity.self) { context in
            HStack {
                Mark(size: 30)
                Text("Agent is working").font(.headline)
                Spacer()
                Text(context.state.started, style: .timer).monospacedDigit().fixedSize()
            }.padding().widgetURL(URL(string: "agent://chat"))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { Text("Agent is working") }
                DynamicIslandExpandedRegion(.trailing) { Text(context.state.started, style: .timer) }
            } compactLeading: { Mark(size: 20) }
              compactTrailing: { Text(context.state.started, style: .timer).frame(width: 48) }
              minimal: { Mark(size: 20) }
              .widgetURL(URL(string: "agent://chat"))
        }
    }
}
@main struct AgentWidgets: WidgetBundle {
    var body: some Widget { Launcher(); Working() }
}
