import SwiftUI
import AgentProtocol

struct Mark: View {
    var size: CGFloat
    var body: some View {
        Image("AgentMark").resizable().scaledToFit().frame(width: size, height: size).accessibilityHidden(true)
    }
}

struct Welcome: View {
    let title: String
    let subtitle: String
    @Environment(\.accessibilityReduceMotion) var quiet
    @State private var entered = false
    var body: some View {
        VStack(spacing: 12) {
            ZStack {
                ForEach(0..<3) { i in
                    Circle().stroke(Color.accentColor.opacity(0.16 - Double(i)*0.035), lineWidth: 1)
                        .frame(width: CGFloat(121 + i * 49))
                }
                Mark(size: 91).rotationEffect(.degrees(entered ? 0 : -14))
                    .scaleEffect(entered ? 1 : 0.8)
            }.frame(height: 228)
            Text(title).font(.largeTitle.bold()).tracking(-0.7)
            Text(subtitle).font(.body).foregroundStyle(.secondary).lineSpacing(3)
                .frame(maxWidth: 310)
        }.multilineTextAlignment(.center).frame(maxWidth: .infinity)
            .onAppear { withAnimation(quiet ? nil : .spring(duration: 0.58)) { entered = true } }
    }
}

struct SoundMeter: View {
    @ObservedObject var model: ChatModel
    @State private var levels = [CGFloat](repeating: 0, count: 40)
    @State private var elapsed = 0
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(.red).frame(width: 9,height: 9)
            Text(String(format: "%d:%02d", elapsed / 60, elapsed % 60)).font(.headline.monospacedDigit())
            Canvas { context, size in
                let pitch = size.width / CGFloat(levels.count)
                for (i, level) in levels.enumerated() {
                    let h = max(3, level * size.height)
                    let bar = CGRect(x: CGFloat(i)*pitch, y: (size.height-h)/2, width: max(1,pitch*0.55), height: h)
                    context.fill(Path(roundedRect: bar, cornerRadius: 2), with: .color(.accentColor))
                }
            }.frame(height: 36)
        }.accessibilityElement(children: .combine).accessibilityLabel("Recording voice note")
        .task {
            while !Task.isCancelled {
                let sample = model.meter()
                levels.removeFirst()
                levels.append(CGFloat(sample.0))
                elapsed = sample.1
                try? await Task.sleep(for: .milliseconds(65))
            }
        }
    }
}

struct AgentSettings: View {
    @ObservedObject var model: ChatModel
    @State private var status: String?
    @AppStorage("appearance") var appearance = "System"
    @AppStorage("showTimes") private var showTimes = true
    @AppStorage("feedback") private var feedback = true
    var body: some View {
        List {
            Section {
                HStack(spacing: 14) {
                    Mark(size: 54)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(model.agentName).font(.title2.bold())
                        Text(model.link?.name ?? "Offline").foregroundStyle(.secondary)
                    }
                }.padding(.vertical, 8)
                NavigationLink { NodeList(model: model, method: "devices.list").navigationTitle("Devices") } label: { Label("Linked devices", systemImage: "laptopcomputer.and.iphone") }
                NavigationLink { NodeList(model: model, method: "profiles.list").navigationTitle("Profiles") } label: { Label("Profiles", systemImage: "person.crop.circle") }
            }
            Section("Conversation") {
                Toggle("Message times", isOn: $showTimes)
                Toggle("Haptics", isOn: $feedback)
                Button("Enable notifications", systemImage: "bell") {
                    Task { do { try await Alerts.enable(); status = "Notifications allowed." } catch { status = error.localizedDescription } }
                }
                if let status { Text(status).font(.footnote).foregroundStyle(.secondary) }
            }
            NavigationLink {
                let info = Bundle.main.infoDictionary
                List {
                    VStack(spacing: 12) {
                        Mark(size: 92)
                        Text("Agent").font(.largeTitle.bold())
                        Text("Your personal assistant").foregroundStyle(.secondary)
                    }.padding(.vertical, 28).frame(maxWidth: .infinity).listRowBackground(Color.clear)
                    LabeledContent("Version", value: info?["CFBundleShortVersionString"] as? String ?? "Unknown")
                    LabeledContent("Build", value: info?["CFBundleVersion"] as? String ?? "Unknown")
                }.navigationTitle("About").navigationBarTitleDisplayMode(.inline)
            } label: { Label("About", systemImage: "info.circle") }
            Section("Appearance") { Picker("Theme",selection:$appearance) { ForEach(["System","Light","Dark"],id:\.self) { Text($0).tag($0) } } }
            Section("Assistant") { ForEach([Area.profile,.voice,.notifications,.models,.automation,.wakes,.connections]) { target in NavigationLink(value:target){ Label(target.rawValue,systemImage:target.icon) } } }
        }.navigationTitle("Settings").tint(.accentColor)
    }
}
