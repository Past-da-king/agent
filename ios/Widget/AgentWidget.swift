import WidgetKit
import ActivityKit
import AppIntents
import SwiftUI

struct Entry: TimelineEntry { let date: Date }
struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> Entry { Entry(date: .now) }
    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) { completion(Entry(date: .now)) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        completion(Timeline(entries: [Entry(date: .now)], policy: .never))
    }
}

/// Home Screen + Lock Screen widget to open Ask Hina.
struct Launcher: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AgentLauncher", provider: Provider()) { _ in
            AskHinaWidgetView()
                .widgetURL(URL(string: "agent://compose"))
        }
        .configurationDisplayName("Ask Hina")
        .description("Quickly ask Hina from your Lock Screen or Home Screen.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

private struct AskHinaWidgetView: View {
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                Mark(size: 32).widgetAccentable()
            }
            .containerBackground(.clear, for: .widget)
        case .accessoryRectangular:
            HStack(spacing: 10) {
                Mark(size: 30).widgetAccentable()
                VStack(alignment: .leading, spacing: 2) {
                    Text("Ask Hina").font(.headline).widgetAccentable()
                    Text("Tap to write or speak").font(.caption2).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .containerBackground(.clear, for: .widget)
        case .accessoryInline:
            Label("Ask Hina", systemImage: "bubble.left.fill")
                .containerBackground(.clear, for: .widget)
        default:
            VStack(alignment: .leading) {
                Mark(size: 42).widgetAccentable()
                Spacer()
                Text("Ask Hina").font(.headline)
                Text("Write or record").font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .containerBackground(Color("Canvas"), for: .widget)
        }
    }
}

/// Lock Screen + Home Screen widget to start a live voice call with Hina in one tap.
struct TalkToHinaLauncher: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AgentTalkToHina", provider: Provider()) { _ in
            TalkToHinaWidgetView()
                .widgetURL(URL(string: "agent://call"))
        }
        .configurationDisplayName("Talk to Hina")
        .description("Start a live voice call with Hina from your Lock Screen.")
        .supportedFamilies([.accessoryCircular, .accessoryRectangular, .systemSmall])
    }
}

private struct TalkToHinaWidgetView: View {
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryCircular:
            ZStack {
                AccessoryWidgetBackground()
                Image(systemName: "waveform")
                    .font(.title3.weight(.semibold))
                    .widgetAccentable()
            }
            .containerBackground(.clear, for: .widget)
        case .accessoryRectangular:
            HStack(spacing: 10) {
                Image(systemName: "phone.fill")
                    .font(.title3.weight(.semibold))
                    .widgetAccentable()
                VStack(alignment: .leading, spacing: 2) {
                    Text("Talk to Hina").font(.headline).widgetAccentable()
                    Text("Start a live voice call").font(.caption2).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .containerBackground(.clear, for: .widget)
        default:
            VStack(alignment: .leading) {
                HStack {
                    Mark(size: 38).widgetAccentable()
                    Spacer()
                    Image(systemName: "phone.fill")
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Text("Talk to Hina").font(.headline)
                Text("Live voice call").font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .containerBackground(Color("Canvas"), for: .widget)
        }
    }
}

@available(iOS 18.0, *)
struct TalkToHinaControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "com.past9.agent.ios.control.talk") {
            ControlWidgetButton(action: ControlTalkToHinaIntent()) {
                Label("Talk to Hina", systemImage: "phone.fill")
            }
        }
        .displayName("Talk to Hina")
        .description("Start a live voice call with Hina.")
    }
}

@available(iOS 18.0, *)
struct AskHinaControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "com.past9.agent.ios.control.ask") {
            ControlWidgetButton(action: ControlAskHinaIntent()) {
                Label("Ask Hina", systemImage: "bubble.left.fill")
            }
        }
        .displayName("Ask Hina")
        .description("Message or dictate to Hina.")
    }
}

#if !SIDELOAD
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
struct LiveLocationWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: LiveLocationActivity.self) { context in
            HStack(spacing: 12) {
                Image(systemName: "location.fill").foregroundStyle(Color.blue)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Sharing live location").font(.headline)
                    Text(context.attributes.reason.isEmpty ? "Your agent can see where you are" : context.attributes.reason)
                        .font(.caption.weight(.medium)).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer()
                Text(timerInterval: Date()...max(context.state.ends, Date()), countsDown: true)
                    .font(.subheadline.monospacedDigit().weight(.semibold)).frame(width: 56)
            }
            .padding()
            .widgetURL(URL(string: "agent://location"))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { Label("Live location", systemImage: "location.fill").font(.headline) }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(timerInterval: Date()...max(context.state.ends, Date()), countsDown: true)
                        .font(.subheadline.monospacedDigit()).frame(width: 56)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Text(context.state.speedKmh.map { String(format: "%.1f km/h", $0) } ?? "Open Agent to stop sharing")
                        .font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                }
            } compactLeading: {
                Image(systemName: "location.fill").foregroundStyle(Color.blue)
            } compactTrailing: {
                Text(timerInterval: Date()...max(context.state.ends, Date()), countsDown: true)
                    .font(.caption2.monospacedDigit()).frame(width: 40)
            } minimal: {
                Image(systemName: "location.fill").foregroundStyle(Color.blue)
            }
            .widgetURL(URL(string: "agent://location"))
        }
    }
}
#endif

@main struct AgentWidgets: WidgetBundle {
    var body: some Widget {
        HinaLive()
        Launcher()
        TalkToHinaLauncher()
        #if !SIDELOAD
        HelperRunLiveActivity()
        Working()
        LiveCallWidget()
        LiveLocationWidget()
        #endif
        if #available(iOSApplicationExtension 18.0, *) {
            TalkToHinaControl()
            AskHinaControl()
        }
        #if canImport(AlarmKit)
        if #available(iOSApplicationExtension 26.0, *) {
            WakeAlarmWidget()
        }
        #endif
    }
}
