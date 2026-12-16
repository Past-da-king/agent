import AgentProtocol
import SwiftUI

extension Palette {
    var onContainer: Color { colors.color(dark, 3) }
    var inset: Color { dark ? Color.white.opacity(0.065) : Color.black.opacity(0.045) }
    var positive: Color { dark ? Color(red:0.54,green:0.86,blue:0.65) : Color(red:0.06,green:0.41,blue:0.24) }
    func signed(_ text: String) -> Color {
        guard text.contains(where: \.isNumber) else { return ink }
        switch text.trimmingCharacters(in:.whitespaces).first {
        case "-", "−": return danger
        case "+": return positive
        default: return ink
        }
    }
    func tone(_ variant: String) -> Color {
        switch variant {
        case "success": return positive
        case "danger","error": return danger
        case "warning": return colorForReview
        case "neutral","": return muted
        default: return accent
        }
    }
}

struct Cookie: Shape {
    func path(in rect: CGRect) -> Path {
        let scale = min(rect.width, rect.height) / 1000
        return Mascot.paths["cookie9"]?.applying(CGAffineTransform(scaleX:scale,y:scale)) ?? Path(ellipseIn:rect)
    }
}

struct CardIcon: View {
    let name: String
    let palette: Palette
    var size: CGFloat = 36
    var variant: String? = nil
    var body: some View {
        let tone = variant.map { palette.tone($0) }
        Image(systemName: name).font(.system(size:size/2,weight:.medium))
            .foregroundStyle(tone ?? palette.onContainer)
            .frame(width:size,height:size)
            .background(tone?.opacity(0.16) ?? palette.accentSurface, in: Cookie())
            .accessibilityHidden(true)
    }
}

struct CardHeading: View {
    let header: OpenValue
    let children: [OpenValue]
    let palette: Palette
    var body: some View {
        let title = header.field(0).string
        let subtitle = header.field(1).string
        HStack(spacing: 14) {
            CardIcon(name: CardStyle.header(header, children: children), palette:palette, size:48)
            VStack(alignment:.leading,spacing:4) {
                if let hero = CardStyle.amount(title) {
                    (Text(hero.0).font(.largeTitle.bold().monospacedDigit())
                     + Text(hero.1.isEmpty ? "" : "  " + hero.1).font(.subheadline).foregroundColor(palette.muted))
                        .minimumScaleFactor(0.75)
                } else { Text(title).font(.title2.weight(.semibold)).tracking(-0.4) }
                if !subtitle.isEmpty { Text(subtitle).font(.subheadline).foregroundStyle(palette.muted) }
            }
        }.accessibilityElement(children:.combine).accessibilityAddTraits(.isHeader)
    }
}

struct ChipFlow: Layout {
    var spacing: CGFloat = 6
    private func frames(_ subviews: Subviews, width: CGFloat) -> [CGRect] {
        var x: CGFloat = 0, y: CGFloat = 0, bottom: CGFloat = 0
        return subviews.map { item in
            let size = item.sizeThatFits(ProposedViewSize(width: width, height:nil))
            if x > 0 && x + size.width > width { x = 0; y = bottom + spacing }
            let frame = CGRect(origin:CGPoint(x:x,y:y),size:size)
            x = frame.maxX + spacing
            bottom = max(bottom, frame.maxY)
            return frame
        }
    }
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rects = frames(subviews,width:proposal.width ?? 1000)
        return CGSize(width: rects.map(\.maxX).max() ?? 0, height: rects.map(\.maxY).max() ?? 0)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (item,frame) in zip(subviews, frames(subviews,width:bounds.width)) {
            item.place(at:CGPoint(x:bounds.minX + frame.minX, y:bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
    }
}

struct CardTag: View {
    let value: OpenValue
    let palette: Palette
    var body: some View {
        let text = value.kind == "Tag" ? value.field(0).string : value.string
        let explicit = value.field(1).iconName
        let oldVariant = ["success","danger","info","warning","neutral","error"].contains(explicit)
        let tone = palette.tone(oldVariant ? explicit : value.field(3).string)
        HStack(spacing:6) {
            if let icon = CardStyle.symbol(explicit) ?? CardStyle.symbol(text) {
                Image(systemName:icon).accessibilityHidden(true)
            }
            Text(text)
        }.font(.caption.weight(.semibold)).padding(.horizontal,12).padding(.vertical,6)
            .foregroundStyle(tone).background(tone.opacity(0.12),in:Capsule())
    }
}

struct CardFacts: View {
    let value: OpenValue
    let palette: Palette
    let hero: String?
    let first: Bool
    private let generic = ["item","items","label","name","detail","details","date","amount","value","field","description","key","property","when"]

    var body: some View {
        let rows = CardStyle.facts(value.field(0).items, hero:hero)
        let head = value.field(2)["left"].string
        let foot = value.field(3)
        VStack(alignment:.leading,spacing:8) {
            if !head.isEmpty && !generic.contains(head.lowercased()) { Text(head).font(.subheadline.bold()).foregroundStyle(palette.muted) }
            if CardStyle.tiles(rows) {
                let money = rows[0]["right"].string.trimmingCharacters(in:CharacterSet(charactersIn:"-+ "))
                let big = first && hero == nil && rows.count <= 4 && CardStyle.amount(money) != nil
                if big { tile(rows[0], big:true) }
                let start = big ? 1 : 0
                ForEach(Array(stride(from:start,to:rows.count,by:2)),id:\.self) { i in
                    HStack(alignment:.top,spacing:8) {
                        tile(rows[i],big:false)
                        if i+1 < rows.count { tile(rows[i+1],big:false) }
                    }
                }
            } else {
                VStack(spacing:0) {
                    ForEach(rows.indices,id:\.self) { i in
                        if i > 0 { Divider().padding(.leading,62) }
                        line(rows[i])
                    }
                }.background(palette.inset,in:RoundedRectangle(cornerRadius:16))
            }
            if !foot["left"].string.isEmpty || !foot["right"].string.isEmpty {
                HStack {
                    Text(foot["left"].string)
                    Spacer()
                    Text(foot["right"].string).monospacedDigit().foregroundStyle(palette.signed(foot["right"].string))
                }.font(.subheadline.bold()).padding(4)
            }
        }
    }
    private func tile(_ row: OpenValue, big: Bool) -> some View {
        let label = row["left"].string
        let amount = row["right"].string
        return VStack(alignment:.leading,spacing:6) {
            HStack(spacing:6) {
                if let symbol = CardStyle.symbol(label) { Image(systemName:symbol).foregroundStyle(palette.accent) }
                Text(label).foregroundStyle(palette.muted)
            }.font(.footnote.weight(.medium))
            Text(amount).font(big ? .title.bold() : .headline).monospacedDigit()
                .minimumScaleFactor(0.8).foregroundStyle(palette.signed(amount))
        }.padding(14).frame(maxWidth:.infinity,alignment:.leading)
            .background(palette.inset,in:RoundedRectangle(cornerRadius:16)).accessibilityElement(children:.combine)
    }
    private func line(_ row: OpenValue) -> some View {
        let label = row["left"].string
        let amount = row["right"].string
        let fallback = amount.hasPrefix("-") ? "arrow.up.right" : amount.hasPrefix("+") ? "arrow.down.left" : nil
        return HStack(alignment: amount.count > 30 ? .top : .center, spacing:12) {
            Group {
                if let symbol = CardStyle.symbol(label) ?? fallback { Image(systemName:symbol) }
                else { Text(String(label.prefix(1)).uppercased()).font(.subheadline.bold()) }
            }.foregroundStyle(palette.muted).frame(width:36,height:36).background(palette.surface,in:Circle())
            if amount.count > 30 {
                VStack(alignment:.leading,spacing:3) {
                    Text(label).font(.caption).foregroundStyle(palette.muted)
                    Text(amount)
                }.frame(maxWidth:.infinity,alignment:.leading)
            } else {
                Text(label)
                Spacer(minLength:0)
                Text(amount).monospacedDigit().multilineTextAlignment(.trailing).foregroundStyle(palette.signed(amount))
            }
        }.font(.subheadline).padding(.horizontal,14).padding(.vertical,12).accessibilityElement(children:.combine)
    }
}

struct CardActionStyle: ButtonStyle {
    let variant: String
    let palette: Palette
    @Environment(\.accessibilityReduceMotion) var quiet
    func makeBody(configuration: Configuration) -> some View {
        let secondary = variant == "secondary"
        let tertiary = variant == "tertiary"
        return configuration.label.font(.subheadline.bold()).padding(.horizontal,12)
            .frame(maxWidth:.infinity,minHeight:52)
            .foregroundStyle(tertiary ? palette.accent : secondary ? palette.onContainer : palette.onAccent)
            .background(tertiary ? Color.clear : secondary ? palette.accentSurface : palette.accent,
                        in: RoundedRectangle(cornerRadius:configuration.isPressed ? 14 : 28))
            .animation(quiet ? nil : .spring(duration:0.22),value:configuration.isPressed)
    }
}
