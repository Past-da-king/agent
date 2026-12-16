import WidgetKit
import ActivityKit
import SwiftUI

struct Entry: TimelineEntry { let date: Date }
struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> Entry { Entry(date: .now) }
    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) { completion(Entry(date: .now)) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        completion(Timeline(entries: [Entry(date: .now)], policy: .never))
    }
}

struct Launcher: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AgentLauncher", provider: Provider()) { _ in
            VStack(alignment: .leading) {
                Mark(size: 42).widgetAccentable()
                Spacer()
                Text("Ask Hina").font(.headline)
                Text("Write or record").font(.caption).foregroundStyle(.secondary)
            }.frame(maxWidth: .infinity, alignment: .leading)
                .containerBackground(Color("Canvas"), for: .widget).widgetURL(URL(string: "agent://compose"))
        }.configurationDisplayName("Ask Hina").description("Open your conversation.").supportedFamilies([.systemSmall])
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

struct LiveCallWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: LiveCallActivity.self) { context in
            HStack(spacing: 12) {
                Mark(size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(context.attributes.agentName).font(.headline)
                    Text(context.state.muted ? "Muted" : context.state.status)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Image(systemName: context.state.muted ? "mic.slash.fill" : (context.state.speaking ? "waveform" : "mic.fill"))
                    .foregroundStyle(context.state.muted ? Color.secondary : Color.green)
                Text(context.state.started, style: .timer)
                    .font(.subheadline.monospacedDigit().weight(.semibold))
                    .fixedSize()
            }
            .padding()
            .widgetURL(URL(string: "agent://call"))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HStack(spacing: 8) {
                        Mark(size: 24)
                        Text(context.attributes.agentName).font(.headline)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(context.state.started, style: .timer)
                        .font(.subheadline.monospacedDigit().weight(.semibold))
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(spacing: 6) {
                        Image(systemName: context.state.muted ? "mic.slash.fill" : (context.state.speaking ? "waveform" : "mic.fill"))
                        Text(context.state.muted ? "Muted" : context.state.status)
                    }
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(context.state.muted ? Color.secondary : Color.green)
                }
            } compactLeading: {
                Mark(size: 20)
            } compactTrailing: {
                HStack(spacing: 3) {
                    Image(systemName: context.state.muted ? "mic.slash.fill" : "waveform")
                        .font(.caption2)
                        .foregroundStyle(context.state.muted ? Color.secondary : Color.green)
                    Text(context.state.started, style: .timer)
                        .font(.caption2.monospacedDigit())
                        .frame(width: 40)
                }
            } minimal: {
                Mark(size: 20)
            }
            .widgetURL(URL(string: "agent://call"))
        }
    }
}

@main struct AgentWidgets: WidgetBundle {
    var body: some Widget { Launcher(); Working(); LiveCallWidget() }
}
