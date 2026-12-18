#if canImport(AlarmKit)
import ActivityKit
import AlarmKit
import AppIntents
import SwiftUI
import WidgetKit

/// The wake-up's Live Activity: what AlarmKit shows on the Lock Screen and in the Dynamic Island around the alarm,
/// in the severity colour, with the title, exactly what to do, and I'm on it / Open.
@available(iOS 26.0, *)
struct WakeAlarmWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: AlarmAttributes<WakeAlarmMetadata>.self) { context in
            WakeAlarmLockView(meta: context.attributes.metadata, tint: context.attributes.tintColor)
                .activityBackgroundTint(context.attributes.tintColor)
                .activitySystemActionForegroundColor(.white)
                .widgetURL(URL(string: "agent://wake"))
        } dynamicIsland: { context in
            let meta = context.attributes.metadata
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Image(systemName: WakeAlarmLook.symbol(meta?.severity))
                        .font(.title2.weight(.semibold))
                        .foregroundStyle(context.attributes.tintColor)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(meta?.title ?? "Wake-up").font(.headline).lineLimit(1)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 8) {
                        if let what = meta?.whatToDo, !what.isEmpty {
                            Text(what).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
                        }
                        WakeAlarmButtons(meta: meta, tint: context.attributes.tintColor, onDark: true)
                    }
                }
            } compactLeading: {
                Image(systemName: WakeAlarmLook.symbol(meta?.severity)).foregroundStyle(context.attributes.tintColor)
            } compactTrailing: {
                Text(WakeAlarmLook.label(meta?.severity)).font(.caption2.weight(.semibold)).foregroundStyle(context.attributes.tintColor)
            } minimal: {
                Image(systemName: WakeAlarmLook.symbol(meta?.severity)).foregroundStyle(context.attributes.tintColor)
            }
            .widgetURL(URL(string: "agent://wake"))
            .keylineTint(context.attributes.tintColor)
        }
    }
}

@available(iOS 26.0, *)
private struct WakeAlarmLockView: View {
    let meta: WakeAlarmMetadata?
    let tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 6) {
                Image(systemName: WakeAlarmLook.symbol(meta?.severity))
                Text(WakeAlarmLook.label(meta?.severity).uppercased()).tracking(0.6)
            }
            .font(.caption.weight(.bold))
            .foregroundStyle(.white.opacity(0.85))
            Text(meta?.title ?? "Wake-up")
                .font(.title3.weight(.semibold))
                .foregroundStyle(.white)
                .lineLimit(2)
            if let what = meta?.whatToDo, !what.isEmpty {
                Text(what).font(.subheadline).foregroundStyle(.white.opacity(0.88)).lineLimit(3)
            }
            WakeAlarmButtons(meta: meta, tint: tint, onDark: false)
        }
        .padding(16)
    }
}

@available(iOS 26.0, *)
private struct WakeAlarmButtons: View {
    let meta: WakeAlarmMetadata?
    let tint: Color
    let onDark: Bool

    private func secondLabel(_ text: String, _ symbol: String) -> some View {
        Label(text, systemImage: symbol)
            .font(.subheadline.weight(.semibold))
            .frame(maxWidth: .infinity, minHeight: 36)
    }

    var body: some View {
        if let meta {
            HStack(spacing: 8) {
                Button(intent: WakeAnswerIntent(wakeID: meta.wakeID, answer: "ack")) {
                    Label("I'm on it", systemImage: "checkmark")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity, minHeight: 36)
                }
                .tint(onDark ? tint : Color.white)
                .foregroundStyle(onDark ? Color.white : tint)
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                if meta.hasLink {
                    Button(intent: WakeOpenIntent(wakeID: meta.wakeID)) { secondLabel("Open", "arrow.up.forward.app") }
                        .tint(Color.white.opacity(0.22)).foregroundStyle(Color.white)
                        .buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
                } else {
                    Button(intent: WakeAnswerIntent(wakeID: meta.wakeID, answer: "snooze")) { secondLabel("Snooze", "zzz") }
                        .tint(Color.white.opacity(0.22)).foregroundStyle(Color.white)
                        .buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
                }
            }
        }
    }
}

enum WakeAlarmLook {
    static func symbol(_ severity: String?) -> String {
        switch severity { case "critical": "exclamationmark.triangle.fill"; case "heads_up": "bell.fill"; default: "alarm.fill" }
    }
    static func label(_ severity: String?) -> String {
        switch severity { case "critical": "Critical"; case "heads_up": "Heads-up"; default: "Urgent" }
    }
}
#endif
