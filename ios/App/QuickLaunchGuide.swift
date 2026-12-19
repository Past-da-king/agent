import AgentProtocol
import SwiftUI
import UIKit

/// In-app Quick Launch Setup & Screen Sharing guide tailored for iPhone 15 (no Action button).
struct QuickLaunchGuideView: View {
    @ObservedObject var model: ChatModel
    @ObservedObject var screenShare: ScreenShareManager
    @Environment(\.colorScheme) private var scheme
    @AppStorage("accent", store: Look.store) private var accent = "iris"
    @State private var showSnippetPreview = false

    private var palette: Palette {
        Palette(dark: scheme == .dark, colors: Accent.named(accent))
    }

    var body: some View {
        List {
            // Hero overview: compact PiP chip + Back Tap overlay drawer
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    HStack(spacing: 14) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .fill(palette.quiet)
                                .frame(width: 62, height: 62)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                                        .strokeBorder(palette.accent.opacity(0.4), lineWidth: 1.5)
                                )
                            Mark(size: 38)
                        }
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Quick launch & floating Hina")
                                .font(.headline)
                                .foregroundStyle(palette.ink)
                            Text("Double-tap the back of your iPhone for the overlay drawer, or swipe home during a call to park Hina on the screen edge.")
                                .font(.footnote)
                                .foregroundStyle(palette.muted)
                        }
                    }

                    HStack(spacing: 10) {
                        SwiftUI.Link(destination: URL(string: "shortcuts://")!) {
                            Label("Open Shortcuts", systemImage: "square.stack.3d.up.fill")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 42)
                                .foregroundStyle(palette.onAccent)
                                .background(palette.accent, in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("quick-launch-open-shortcuts")

                        SwiftUI.Link(destination: URL(string: UIApplication.openSettingsURLString)!) {
                            Label("iPhone Settings", systemImage: "gearshape.fill")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 42)
                                .foregroundStyle(palette.ink)
                                .background(palette.quiet, in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("quick-launch-open-settings")
                    }
                }
                .padding(.vertical, 6)
            }

            // 1. Back Tap (Recommended for iPhone 15)
            Section {
                ForEach(QuickLaunchCatalog.backTapSteps) { step in
                    stepRow(step)
                }
                Button {
                    showSnippetPreview = true
                } label: {
                    Label("Preview Ask Hina overlay", systemImage: "rectangle.bottomhalf.inset.filled")
                        .font(.subheadline.weight(.medium))
                }
                .accessibilityIdentifier("quick-launch-preview-snippet")
            } header: {
                Text("Back Tap — Ask Hina Drawer (iPhone 15)")
            } footer: {
                Text("Path: Settings → Accessibility → Touch → Back Tap → Double Tap → Shortcuts → Ask Hina.")
            }

            // 2. Control Center & Lock Screen
            Section("Control Center (iOS 18+)") {
                ForEach(QuickLaunchCatalog.controlCenterSteps) { step in
                    stepRow(step)
                }
            }

            Section("Lock Screen widgets") {
                ForEach(QuickLaunchCatalog.lockScreenSteps) { step in
                    stepRow(step)
                }
            }

            // 3. Hey Siri
            Section("Hey Siri") {
                VStack(alignment: .leading, spacing: 8) {
                    Label("\"Hey Siri, Ask Hina in Agent\"", systemImage: "waveform")
                        .font(.subheadline.weight(.semibold))
                    Label("\"Hey Siri, Talk to Hina in Agent\"", systemImage: "phone.fill")
                        .font(.subheadline.weight(.semibold))
                    Text("Tip: In the Shortcuts app, create a shortcut named \"Ask Hina\" or \"Talk to Hina\" so you can say \"Hey Siri, Ask Hina\" directly.")
                        .font(.footnote)
                        .foregroundStyle(palette.muted)
                }
                .padding(.vertical, 4)
            }

            // 4. Floating PiP chip & Screen sharing
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label(
                            screenShare.isSharing ? "Sharing screen with Hina" : "Screen sharing off",
                            systemImage: screenShare.isSharing ? "record.circle.fill" : "rectangle.inset.filled.and.person.filled"
                        )
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(screenShare.isSharing ? Color.green : palette.ink)
                        Spacer()
                        if screenShare.isSharing {
                            Text("\(screenShare.frameCount) frames")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(palette.muted)
                        }
                    }

                    Text("Tap below or long-press Screen Recording in Control Center and choose Share screen with Hina. Read-only: Hina can see what's on screen during a call or chat, but iOS never allows tapping other apps.")
                        .font(.footnote)
                        .foregroundStyle(palette.muted)

                    ShareScreenButton(screenShare: screenShare, palette: palette)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.vertical, 4)

                VStack(alignment: .leading, spacing: 4) {
                    Label("Floating Hina chip during calls", systemImage: "pip.enter")
                        .font(.subheadline.weight(.semibold))
                    Text("While on a live call, swipe home or tap Float. Hina shrinks to a compact 1:1 chip you can swipe off to the screen edge as a small tab, and tap to come back.")
                        .font(.footnote)
                        .foregroundStyle(palette.muted)
                }
                .padding(.vertical, 4)
            } header: {
                Text("Screen sharing & floating chip")
            }

            LocationSection(service: model.location, palette: palette)

            PhoneControlSection(control: model.phoneControl, palette: palette)

            // 5. Honest iOS hardware limits note
            Section("What iOS blocks") {
                Text(QuickLaunchCatalog.iosHardwareLimitNote)
                    .font(.footnote)
                    .foregroundStyle(palette.muted)
            }
        }
        .scrollContentBackground(.hidden)
        .background(palette.canvas)
        .navigationTitle("Quick launch setup")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showSnippetPreview) {
            NavigationStack {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Overlay drawer preview")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(palette.muted)
                    AssistSnippetView(outcome: AssistOutcome(
                        agentName: model.agentName,
                        prompt: "What's on my plate this morning?",
                        reply: "Two helpers are wrapping up Studio launch, and you have one approval waiting from Ben. Want me to open it?",
                        spoken: "Two helpers are wrapping up Studio launch, and you have one approval waiting from Ben.",
                        status: .answered
                    ))
                    Spacer(minLength: 0)
                }
                .padding(20)
                .background(palette.canvas.ignoresSafeArea())
                .navigationTitle("Ask Hina overlay")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { showSnippetPreview = false }
                    }
                }
            }
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
        }
        #if DEBUG
        .onAppear {
            if model.fixture && ProcessInfo.processInfo.arguments.contains("--preview-snippet-b11") {
                showSnippetPreview = true
            }
        }
        #endif
    }

    private func stepRow(_ step: QuickLaunchStep) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text("\(step.number)")
                .font(.caption.bold().monospacedDigit())
                .foregroundStyle(palette.onAccent)
                .frame(width: 24, height: 24)
                .background(palette.accent, in: Circle())
                .padding(.top, 2)
            VStack(alignment: .leading, spacing: 3) {
                Text(step.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(palette.ink)
                Text(step.detail)
                    .font(.footnote)
                    .foregroundStyle(palette.muted)
            }
        }
        .padding(.vertical, 2)
    }
}
