import SwiftUI

/// Renders authentic brand icons for connected apps (YouTube, Gmail, Slack, GitHub, ClickUp, etc.),
/// loading Composio raster logos when available and falling back to unmistakable curated brand badges.
struct BrandIcon: View {
    let appName: String
    var slug: String = ""
    var logoURL: URL? = nil
    var size: CGFloat = 34

    private var key: String {
        let raw = (slug.isEmpty ? appName : slug).lowercased()
        return raw.replacingOccurrences(of: " ", with: "")
            .replacingOccurrences(of: "-", with: "")
            .replacingOccurrences(of: "_", with: "")
    }

    var body: some View {
        Group {
            if let logoURL, !logoURL.pathExtension.lowercased().hasSuffix("svg") {
                AsyncImage(url: logoURL) { phase in
                    switch phase {
                    case .success(let image):
                        image.resizable().scaledToFit()
                            .padding(size * 0.14)
                            .frame(width: size, height: size)
                            .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: size * 0.26))
                    default:
                        curatedBadge
                    }
                }
            } else {
                curatedBadge
            }
        }
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private var curatedBadge: some View {
        let spec = Self.spec(for: key, name: appName)
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.26, style: .continuous)
                .fill(spec.background)
            if spec.custom == .youtube {
                ZStack {
                    RoundedRectangle(cornerRadius: size * 0.16, style: .continuous)
                        .fill(Color(red: 1.0, green: 0.0, blue: 0.0))
                        .frame(width: size * 0.74, height: size * 0.52)
                    Image(systemName: "play.fill")
                        .font(.system(size: size * 0.25, weight: .bold))
                        .foregroundStyle(.white)
                        .offset(x: size * 0.02)
                }
            } else if spec.custom == .gmail {
                ZStack {
                    RoundedRectangle(cornerRadius: size * 0.26, style: .continuous)
                        .fill(.white)
                    Image(systemName: "envelope.fill")
                        .font(.system(size: size * 0.48, weight: .semibold))
                        .foregroundStyle(Color(red: 0.92, green: 0.26, blue: 0.21))
                }
                .overlay(RoundedRectangle(cornerRadius: size * 0.26).strokeBorder(Color.black.opacity(0.08), lineWidth: 0.5))
            } else if spec.custom == .slack {
                Image(systemName: "number")
                    .font(.system(size: size * 0.52, weight: .black))
                    .foregroundStyle(.white)
            } else if spec.custom == .clickup {
                VStack(spacing: size * 0.04) {
                    Image(systemName: "chevron.up")
                        .font(.system(size: size * 0.34, weight: .black))
                        .foregroundStyle(Color(red: 1.0, green: 0.28, blue: 0.52))
                    Capsule()
                        .fill(Color(red: 0.29, green: 0.78, blue: 0.98))
                        .frame(width: size * 0.42, height: size * 0.11)
                }
            } else if spec.custom == .googleCalendar {
                VStack(spacing: 0) {
                    Rectangle().fill(Color(red: 0.26, green: 0.52, blue: 0.96)).frame(height: size * 0.26)
                    Text("31")
                        .font(.system(size: size * 0.36, weight: .bold, design: .rounded))
                        .foregroundStyle(Color(red: 0.20, green: 0.45, blue: 0.90))
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(.white)
                }
                .clipShape(RoundedRectangle(cornerRadius: size * 0.24))
                .overlay(RoundedRectangle(cornerRadius: size * 0.24).strokeBorder(Color.black.opacity(0.08), lineWidth: 0.5))
            } else if let symbol = spec.symbol {
                Image(systemName: symbol)
                    .font(.system(size: size * 0.46, weight: .semibold))
                    .foregroundStyle(spec.foreground)
            } else {
                Text(spec.monogram)
                    .font(.system(size: size * 0.44, weight: .bold, design: .rounded))
                    .foregroundStyle(spec.foreground)
            }
        }
        .frame(width: size, height: size)
    }

    private enum CustomMark { case none, youtube, gmail, slack, clickup, googleCalendar }

    private struct Spec {
        let background: Color
        let foreground: Color
        let symbol: String?
        let monogram: String
        var custom: CustomMark = .none
    }

    private static func spec(for key: String, name: String) -> Spec {
        if key.contains("youtube") {
            return Spec(background: Color(red: 1.0, green: 0.0, blue: 0.0).opacity(0.12), foreground: .white, symbol: nil, monogram: "YT", custom: .youtube)
        }
        if key.contains("gmail") || key == "googlemail" {
            return Spec(background: .white, foreground: .red, symbol: nil, monogram: "M", custom: .gmail)
        }
        if key.contains("googlecalendar") || key == "calendar" || key == "gcal" {
            return Spec(background: .white, foreground: .blue, symbol: nil, monogram: "31", custom: .googleCalendar)
        }
        if key.contains("googledrive") || key == "drive" {
            return Spec(background: Color(red: 0.13, green: 0.62, blue: 0.35), foreground: .white, symbol: "externaldrive.fill", monogram: "GD")
        }
        if key.contains("googledocs") || key == "docs" {
            return Spec(background: Color(red: 0.26, green: 0.52, blue: 0.96), foreground: .white, symbol: "doc.text.fill", monogram: "D")
        }
        if key.contains("googlesheets") || key == "sheets" {
            return Spec(background: Color(red: 0.06, green: 0.62, blue: 0.34), foreground: .white, symbol: "tablecells.fill", monogram: "S")
        }
        if key.contains("googlemeet") || key == "meet" {
            return Spec(background: Color(red: 0.0, green: 0.54, blue: 0.48), foreground: .white, symbol: "video.fill", monogram: "M")
        }
        if key.contains("slack") {
            return Spec(background: Color(red: 0.29, green: 0.08, blue: 0.29), foreground: .white, symbol: nil, monogram: "#", custom: .slack)
        }
        if key.contains("github") {
            return Spec(background: Color(red: 0.11, green: 0.12, blue: 0.15), foreground: .white, symbol: "chevron.left.forwardslash.chevron.right", monogram: "GH")
        }
        if key.contains("clickup") {
            return Spec(background: Color(red: 0.16, green: 0.13, blue: 0.29), foreground: .white, symbol: nil, monogram: "CU", custom: .clickup)
        }
        if key.contains("notion") {
            return Spec(background: Color(red: 0.12, green: 0.12, blue: 0.13), foreground: .white, symbol: nil, monogram: "N")
        }
        if key.contains("whatsapp") {
            return Spec(background: Color(red: 0.15, green: 0.83, blue: 0.40), foreground: .white, symbol: "phone.bubble.left.fill", monogram: "W")
        }
        if key.contains("outlook") || key.contains("microsoft365") || key.contains("office365") {
            return Spec(background: Color(red: 0.0, green: 0.47, blue: 0.84), foreground: .white, symbol: "envelope.open.fill", monogram: "O")
        }
        if key.contains("teams") {
            return Spec(background: Color(red: 0.34, green: 0.36, blue: 0.78), foreground: .white, symbol: "person.3.fill", monogram: "T")
        }
        if key.contains("onedrive") || key.contains("sharepoint") {
            return Spec(background: Color(red: 0.01, green: 0.47, blue: 0.83), foreground: .white, symbol: "cloud.fill", monogram: "OD")
        }
        if key.contains("linear") {
            return Spec(background: Color(red: 0.37, green: 0.42, blue: 0.82), foreground: .white, symbol: "bolt.horizontal.fill", monogram: "L")
        }
        if key.contains("vercel") {
            return Spec(background: .black, foreground: .white, symbol: "triangle.fill", monogram: "V")
        }
        if key.contains("twitter") || key == "x" {
            return Spec(background: .black, foreground: .white, symbol: nil, monogram: "X")
        }
        if key.contains("linkedin") {
            return Spec(background: Color(red: 0.04, green: 0.40, blue: 0.76), foreground: .white, symbol: nil, monogram: "in")
        }
        if key.contains("instagram") {
            return Spec(background: Color(red: 0.88, green: 0.19, blue: 0.42), foreground: .white, symbol: "camera.fill", monogram: "IG")
        }
        if key.contains("tiktok") {
            return Spec(background: .black, foreground: .white, symbol: "music.note", monogram: "TT")
        }
        if key.contains("spotify") {
            return Spec(background: Color(red: 0.11, green: 0.73, blue: 0.33), foreground: .white, symbol: "dot.radiowaves.left.and.right", monogram: "S")
        }
        if key.contains("stripe") {
            return Spec(background: Color(red: 0.39, green: 0.36, blue: 1.0), foreground: .white, symbol: "creditcard.fill", monogram: "S")
        }
        if key.contains("paypal") {
            return Spec(background: Color(red: 0.0, green: 0.29, blue: 0.68), foreground: .white, symbol: "p.circle.fill", monogram: "P")
        }
        if key.contains("figma") {
            return Spec(background: Color(red: 0.64, green: 0.35, blue: 1.0), foreground: .white, symbol: "paintbrush.pointed.fill", monogram: "F")
        }
        if key.contains("discord") {
            return Spec(background: Color(red: 0.35, green: 0.40, blue: 0.95), foreground: .white, symbol: "gamecontroller.fill", monogram: "D")
        }
        if key.contains("jira") {
            return Spec(background: Color(red: 0.0, green: 0.32, blue: 0.80), foreground: .white, symbol: "square.stack.3d.up.fill", monogram: "J")
        }
        if key.contains("hubspot") {
            return Spec(background: Color(red: 1.0, green: 0.48, blue: 0.35), foreground: .white, symbol: "network", monogram: "H")
        }
        if key.contains("dropbox") {
            return Spec(background: Color(red: 0.0, green: 0.38, blue: 1.0), foreground: .white, symbol: "shippingbox.fill", monogram: "D")
        }
        if key.contains("zoom") {
            return Spec(background: Color(red: 0.18, green: 0.55, blue: 1.0), foreground: .white, symbol: "video.fill", monogram: "Z")
        }
        if key.contains("telegram") {
            return Spec(background: Color(red: 0.16, green: 0.67, blue: 0.93), foreground: .white, symbol: "paperplane.fill", monogram: "T")
        }
        if key.contains("supabase") {
            return Spec(background: Color(red: 0.24, green: 0.81, blue: 0.56), foreground: .black, symbol: "bolt.fill", monogram: "S")
        }
        if key.contains("cloudflare") {
            return Spec(background: Color(red: 0.96, green: 0.51, blue: 0.12), foreground: .white, symbol: "cloud.fill", monogram: "CF")
        }
        if key.contains("resend") {
            return Spec(background: .black, foreground: .white, symbol: "paperplane.fill", monogram: "R")
        }
        if key.contains("shopify") {
            return Spec(background: Color(red: 0.58, green: 0.75, blue: 0.28), foreground: .white, symbol: "bag.fill", monogram: "S")
        }

        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let letter = String((clean.first ?? "A")).uppercased()
        // hashValue is seeded per launch; a fixed fold keeps each name's colour the same every time.
        let hash = key.unicodeScalars.reduce(UInt32(5381)) { ($0 &* 33) &+ $1.value }
        let palette: [Color] = [.blue, .indigo, .teal, .green, .orange, .pink, .purple]
        return Spec(background: palette[Int(hash % UInt32(palette.count))], foreground: .white, symbol: nil, monogram: letter)
    }
}
