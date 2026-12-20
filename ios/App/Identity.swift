import SwiftUI
import AgentProtocol
import WidgetKit
import UIKit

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
    @Environment(\.colorScheme) private var scheme
    @EnvironmentObject private var call: LiveCall
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @AppStorage("mascot", store: Look.store) private var mascot = "scout"
    @State private var picker: Choice?
    @State private var switching = false
    @State private var alternate = UIApplication.shared.alternateIconName
    private var iconTitle: String {
        switch alternate {
        case "ForestGhost": return "Forest Ghost"
        case "VioletGhost": return "Violet Ghost"
        default: return "Original"
        }
    }

    private func iconButton(_ name: String?, _ title: String) -> some View {
        Button {
            picker = nil
            guard alternate != name else { return }
            UIApplication.shared.setAlternateIconName(name) { error in
                Task { @MainActor in
                    alternate = UIApplication.shared.alternateIconName
                    if let error { status = error.localizedDescription }
                }
            }
        } label: {
            HStack { Text(title); Spacer(); if name == alternate { Image(systemName: "checkmark") } }
        }
    }

    enum Choice: String, Identifiable {
        case colour = "Accent colour", mascot = "Mascot", theme = "Theme", icon = "Home Screen icon"
        var id: String { rawValue }
    }
    private var palette: Palette { Palette(dark: scheme == .dark, colors: Accent.named(accent)) }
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
                        Text(model.nodeStatus).foregroundStyle(.secondary)
                    }
                }.padding(.vertical, 8)
                Button("Switch to server", systemImage: "server.rack") { model.error = nil; switching = true }
                    .disabled(model.busy || model.recording || call.active)
            }
            Section("Appearance") {
                choice(.colour, accent.capitalized)
                choice(.mascot, mascot.capitalized)
                choice(.theme, appearance)
                if UIApplication.shared.supportsAlternateIcons { choice(.icon, iconTitle) }
            }
            Section {
                NavigationLink { QuickLaunchGuideView(model: model, screenShare: model.screenShare) } label: {
                    Label("Quick launch & Screen sharing", systemImage: "hand.tap.fill")
                }
                .accessibilityIdentifier("settings-quick-launch")
                NavigationLink { Hub(area:.devices,chat:.constant(false)) } label: { Label("Linked devices", systemImage: "laptopcomputer.and.iphone") }
                NavigationLink { Hub(area:.profiles,chat:.constant(false)) } label: { Label("Profiles", systemImage: "person.crop.circle") }
            }
            Section("Conversation") {
                Toggle("Message times", isOn: $showTimes)
                Toggle("Haptics", isOn: $feedback)
                Toggle("Show Agent background messages", isOn: $model.showBackground)
                    .accessibilityIdentifier("settings-show-background")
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
            Section("Assistant") { ForEach([Area.profile,.voice,.notifications,.models,.automation,.wakes,.connections]) { target in NavigationLink(value:target){ Label(target.rawValue,systemImage:target.icon) } } }
        }.navigationTitle("Settings")
        .sheet(isPresented: $switching) {
            NavigationStack {
                PairView(model: model, palette: palette, switching: true)
                    .toolbar { Button("Cancel") { switching = false } }
            }
        }
        #if DEBUG
        .onAppear {
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-colours") { picker = .colour }
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-mascots") { picker = .mascot }
        }
        #endif
        .sheet(item: $picker) { target in
            NavigationStack {
                Group {
                    if target == .icon {
                        List {
                            iconButton(nil, "Original")
                            iconButton("ForestGhost", "Forest Ghost")
                            iconButton("VioletGhost", "Violet Ghost")
                        }
                    } else if target == .theme {
                        List(["System","Light","Dark"], id: \.self) { value in
                            Button { appearance = value; picker = nil } label: {
                                HStack { Text(value); Spacer(); if appearance == value { Image(systemName: "checkmark") } }
                            }
                        }
                    } else {
                        ScrollView {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 94))], spacing: 18) {
                                if target == .colour {
                                    ForEach(Accent.all) { item in
                                        tile(item.id, selected: accent == item.id, action: { accent = item.id }) {
                                            Circle().fill(item.color(scheme == .dark)).frame(width: 44, height: 44)
                                        }
                                    }
                                } else {
                                    ForEach(Mascot.all) { item in
                                        tile(item.id, selected: mascot == item.id, action: { mascot = item.id }) {
                                            Mark(size: 54, choice: item.id)
                                        }
                                    }
                                }
                            }.padding()
                        }
                    }
                }
                .navigationTitle(target.rawValue).navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Done") { picker = nil } }
                .background(palette.canvas)
            }.presentationDetents(target == .theme || target == .icon ? [.medium,.large] : [.large])
                .presentationDragIndicator(.visible)
        }
        .onChange(of: accent + mascot) { _,_ in
            #if !SIDELOAD
            WidgetCenter.shared.reloadAllTimelines()
            #endif
        }
    }

    private func choice(_ item: Choice, _ value: String) -> some View {
        Button { picker = item } label: {
            HStack {
                Text(item.rawValue)
                Spacer()
                if item == .colour { Circle().fill(palette.accent).frame(width: 22,height: 22) }
                if item == .mascot { Mark(size: 32) }
                Text(value).foregroundStyle(.secondary)
                Image(systemName:"chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
            }.frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func tile<Icon: View>(_ id: String, selected: Bool, action: @escaping () -> Void,
                                  @ViewBuilder icon: () -> Icon) -> some View {
        Button(action: action) {
            VStack {
                icon().frame(width: 60,height: 60)
                    .overlay { if selected { Circle().stroke(palette.accent, lineWidth: 2) } }
                HStack(spacing: 3) {
                    if selected { Image(systemName: "checkmark") }
                    Text(id.capitalized)
                }.font(.subheadline)
            }.contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : [])
    }
}
