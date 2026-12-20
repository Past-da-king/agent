import AgentProtocol
import SwiftUI
import UIKit

struct MessageContent: View {
    let message: String
    let palette: Palette
    let send: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(OpenUI.sections(message).enumerated()), id: \.offset) { _, section in
                switch section {
                case .text(let text): MarkdownText(text: text, palette: palette)
                case .card(let value): Component(value: value, palette: palette, send: send)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct MarkdownText: View {
    let text: String
    let palette: Palette
    @Environment(\.accessibilityReduceMotion) var reduceMotion

    var body: some View {
        let blocks = MarkdownBlocks.parse(text)
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                switch block {
                case .heading(let level, let heading):
                    InlineMarkdownText(text: heading, palette: palette)
                        .font(headingFont(for: level))
                        .foregroundStyle(palette.ink)
                        .padding(.top, level == 1 ? 4 : 2)
                case .paragraph(let body):
                    InlineMarkdownText(text: body, palette: palette)
                        .lineSpacing(4)
                case .codeBlock(let language, let code):
                    CodeBlockCard(language: language, code: code, palette: palette)
                case .bulletList(let items):
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Text("•")
                                    .font(.body.bold())
                                    .foregroundStyle(palette.accent)
                                InlineMarkdownText(text: item, palette: palette)
                                    .lineSpacing(3)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                case .numberedList(let items):
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Text(item.number)
                                    .font(.body.weight(.semibold).monospacedDigit())
                                    .foregroundStyle(palette.accent)
                                    .frame(minWidth: 22, alignment: .trailing)
                                InlineMarkdownText(text: item.text, palette: palette)
                                    .lineSpacing(3)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                case .quote(let body):
                    HStack(alignment: .top, spacing: 10) {
                        RoundedRectangle(cornerRadius: 2)
                            .fill(palette.accent.opacity(0.6))
                            .frame(width: 3)
                        InlineMarkdownText(text: body, palette: palette)
                            .foregroundStyle(palette.muted)
                            .lineSpacing(3)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.vertical, 2)
                case .table(let data):
                    MarkdownTableView(table: data, palette: palette)
                case .divider:
                    Divider().opacity(0.6).padding(.vertical, 2)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentTransition(.opacity)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.16), value: text)
    }

    private func headingFont(for level: Int) -> Font {
        switch level {
        case 1: return .title3.bold()
        case 2: return .headline
        default: return .subheadline.bold()
        }
    }
}

private struct InlineMarkdownText: View {
    let text: String
    let palette: Palette

    var body: some View {
        let attributed = styled(text)
        if VaultRef.contains(text) {
            VaultLine(text: text, palette: palette) { styled($0) }
        } else if Linkify.hasLink(attributed) {
            // Selection mode swallows taps on links, so text with a link stays tappable instead.
            Text(attributed).fixedSize(horizontal: false, vertical: true)
        } else {
            Text(attributed).textSelection(.enabled)
        }
    }

    private func styled(_ raw: String) -> AttributedString {
        var attributed = Linkify.attributed(raw, linkColor: palette.accent)
        for run in attributed.runs {
            if let intent = run.inlinePresentationIntent, intent.contains(.code) {
                attributed[run.range].font = .system(.callout, design: .monospaced)
                attributed[run.range].backgroundColor = palette.inset
            }
        }
        return attributed
    }
}

private struct CodeBlockCard: View {
    let language: String
    let code: String
    let palette: Palette
    @State private var copied = false

    private var label: String {
        let trimmed = language.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Code" : trimmed
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Text(label)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(palette.muted)
                    .lineLimit(1)
                Spacer()
                Button {
                    UIPasteboard.general.string = code
                    copied = true
                    Task {
                        try? await Task.sleep(for: .seconds(2))
                        copied = false
                    }
                } label: {
                    Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(copied ? palette.positive : palette.accent)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(palette.surface.opacity(0.8), in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("copy-code-block")
                .accessibilityLabel(copied ? "Copied code" : "Copy code")
                .sensoryFeedback(.success, trigger: copied)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)

            Divider().opacity(0.45)

            ScrollView(.horizontal, showsIndicators: true) {
                Group {
                    if VaultRef.contains(code) {
                        // A Vault reference inside code is a chip, line by line, so the rest keeps its monospace.
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(code.components(separatedBy: "\n").enumerated()), id: \.offset) { _, line in
                                if VaultRef.contains(line) {
                                    VaultLine(text: line, palette: palette) {
                                        var mono = AttributedString($0)
                                        mono.font = .system(.footnote, design: .monospaced)
                                        return mono
                                    }
                                } else {
                                    Text(line.isEmpty ? " " : line)
                                }
                            }
                        }
                    } else {
                        Text(code).textSelection(.enabled)
                    }
                }
                .font(.system(.footnote, design: .monospaced))
                .foregroundStyle(palette.ink)
                .lineSpacing(4)
                .fixedSize(horizontal: true, vertical: false)
                .padding(14)
                .frame(minWidth: 220, alignment: .leading)
            }
        }
        .background(palette.inset, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .strokeBorder(palette.line.opacity(0.45), lineWidth: 1)
                .allowsHitTesting(false)
        }
    }
}

private struct MarkdownTableView: View {
    let table: MarkdownTableData
    let palette: Palette

    var body: some View {
        ScrollView(.horizontal, showsIndicators: true) {
            Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                GridRow {
                    ForEach(table.headers.indices, id: \.self) { i in
                        InlineMarkdownText(text: table.headers[i], palette: palette)
                            .font(.subheadline.bold())
                            .foregroundStyle(palette.muted)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 10)
                    }
                }
                Divider()
                ForEach(table.rows.indices, id: \.self) { rowIdx in
                    if rowIdx > 0 { Divider().opacity(0.45) }
                    GridRow {
                        ForEach(table.rows[rowIdx].indices, id: \.self) { colIdx in
                            InlineMarkdownText(text: table.rows[rowIdx][colIdx], palette: palette)
                                .font(.subheadline)
                                .foregroundStyle(palette.ink)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 9)
                        }
                    }
                }
            }
            .fixedSize(horizontal: true, vertical: false)
        }
        .background(palette.inset, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .strokeBorder(palette.line.opacity(0.4), lineWidth: 1)
                .allowsHitTesting(false)
        }
    }
}

private struct Component: View {
    let value: OpenValue
    let palette: Palette
    let send: (String) -> Void
    @Environment(\.openURL) private var openURL
    @State private var copied = false

    @ViewBuilder var body: some View {
        if case let .call(name, arguments) = value {
            switch name {
            case "Stack":
                if argument(arguments, 1).string == "row" {
                    ScrollView(.horizontal) {
                        HStack(alignment: .top, spacing: 12) {
                            ForEach(Array(argument(arguments, 0).items.enumerated()), id: \.offset) { _, item in
                                Component(value: item, palette: palette, send: send)
                                    .containerRelativeFrame(.horizontal) { width, _ in min(width * 0.9, 440) }
                            }
                        }
                    }
                } else {
                    children(argument(arguments, 0).items)
                }
            case "Card":
                card(value)
            case "CardHeader":
                CardHeading(header:value, children:[], palette:palette)
            case "InlineHeader":
                VStack(alignment:.leading,spacing:4) {
                    Text(value.field(0).string).font(.headline).accessibilityAddTraits(.isHeader)
                    secondary(value.field(1).string)
                }
            case "TextContent":
                let size = argument(arguments, 1).string
                MarkdownText(text: argument(arguments, 0).string, palette: palette)
                    .font(size.hasPrefix("small") ? .footnote : size.hasPrefix("large") ? .title3 : .body)
                    .fontWeight(size.hasSuffix("heavy") ? .semibold : nil)
            case "MarkDownRenderer":
                let text = argument(arguments, 0).string
                VStack(alignment: .leading, spacing: 8) {
                    MarkdownText(text: text, palette: palette)
                    Button {
                        UIPasteboard.general.string = text
                        copied = true
                    } label: {
                        Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(copied ? palette.positive : palette.accent)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(palette.inset, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .frame(minHeight: 40)
                    .accessibilityIdentifier("copy-draft-card")
                    .sensoryFeedback(.success, trigger: copied)
                }
                .padding(argument(arguments, 1).string == "clear" ? 0 : 10)
            case "Callout", "TextCallout":
                callout(value)
            case "EntityList":
                CardFacts(value:value,palette:palette,hero:nil,first:true)
            case "Steps", "ListBlock":
                list(value)
            case "BarChart", "LineChart", "PieChart":
                ChartCard(kind: name, arguments: arguments, palette:palette)
            case "Video", "Audio":
                InlineMedia(source: argument(arguments, 0).string, caption: argument(arguments, 1).string, kind: name.lowercased())
            case "ImageBlock", "Image":
                picture(argument(arguments, name == "Image" ? 1 : 0).string,
                        alt: argument(arguments, name == "Image" ? 0 : 1).string)
            case "Product":
                product(arguments)
            case "Icon":
                CardIcon(name: CardStyle.symbol(value.iconName) ?? "chart.bar.xaxis", palette:palette)
            case "TagBlock":
                ChipFlow {
                    ForEach(Array(value.field(0).items.enumerated()), id: \.offset) { _, tag in
                        CardTag(value:tag,palette:palette)
                    }
                }
            case "Tag":
                CardTag(value:value,palette:palette)
            case "FollowUpBlock":
                children(value.field(0).items)
            case "FollowUpItem":
                Button { send(value.field(0).string) } label: {
                    HStack {
                        Text(value.field(0).string)
                        Image(systemName:"arrow.right")
                    }.font(.subheadline.weight(.medium)).padding(.horizontal,16).frame(minHeight:44)
                        .background(palette.inset,in:Capsule()).foregroundStyle(palette.accent)
                }.buttonStyle(.plain)
            case "Table":
                table(argument(arguments, 0).items)
            case "Buttons":
                let buttons = value.field(0).items
                if buttons.count == 2 && buttons.allSatisfy({ $0.field(0).string.count <= 10 }) && value.field(1).string != "column" {
                    HStack(spacing:10) { actionButton(buttons[0]); actionButton(buttons[1]) }
                } else { children(buttons) }
            case "Button":
                actionButton(value)
            case "Separator":
                Divider()
            default:
                Text("This card contains a component this version cannot display.")
                    .foregroundStyle(palette.muted).font(.footnote)
            }
        }
    }

    private func argument(_ arguments: [OpenValue], _ index: Int) -> OpenValue {
        arguments.indices.contains(index) ? arguments[index] : .text("")
    }

    private func children(_ values: [OpenValue]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(Array(values.enumerated()), id: \.offset) { _, value in
                Component(value: value, palette: palette, send: send)
            }
        }
    }

    @ViewBuilder private func secondary(_ text: String) -> some View {
        if !text.isEmpty { MarkdownText(text: text, palette: palette).font(.subheadline).foregroundStyle(palette.muted) }
    }

    private func card(_ card: OpenValue) -> some View {
        let kids = card.field(0).items
        let header = kids.first { $0.kind == "CardHeader" }
        let hero = CardStyle.amount(header?.field(0).string ?? "")?.0
        let lead = kids.first.map { ["Image","ImageBlock"].contains($0.kind) } ?? false
        let hasMarkdownCopy = kids.contains { $0.kind == "MarkDownRenderer" }
        let draftCopyText: String? = {
            guard !hasMarkdownCopy else { return nil }
            let blocks = kids.compactMap { child -> String? in
                guard child.kind == "TextContent" else { return nil }
                let body = child.field(0).string.trimmingCharacters(in: .whitespacesAndNewlines)
                return body.isEmpty ? nil : body
            }
            guard !blocks.isEmpty else { return nil }
            let combined = blocks.joined(separator: "\n\n")
            return combined.count >= 40 ? combined : nil
        }()
        return VStack(alignment:.leading,spacing:0) {
            if lead, let image = kids.first {
                Component(value:image,palette:palette,send:send)
            }
            VStack(alignment:.leading,spacing:16) {
                ForEach(kids.indices,id:\.self) { i in
                    let child = kids[i]
                    if child.kind == "CardHeader" {
                        CardHeading(header:child,children:kids,palette:palette)
                    } else if child.kind == "EntityList" {
                        CardFacts(value:child,palette:palette,hero:hero,first:kids.firstIndex { $0.kind == "EntityList" } == i)
                    } else if !lead || i != 0 {
                        Component(value:child,palette:palette,send:send)
                    }
                }
                if let draftCopyText {
                    Button {
                        UIPasteboard.general.string = draftCopyText
                        copied = true
                    } label: {
                        Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(copied ? palette.positive : palette.accent)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(palette.inset, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .frame(minHeight: 40)
                    .accessibilityIdentifier("copy-draft-card")
                    .sensoryFeedback(.success, trigger: copied)
                }
                sources(card.field(1).items)
            }.padding(18).frame(maxWidth:.infinity,alignment:.leading)
        }.background(palette.surface).clipShape(RoundedRectangle(cornerRadius:24))
    }

    private func callout(_ node: OpenValue) -> some View {
        let variant = node.field(0).string
        let symbols = ["warning":"exclamationmark.triangle","error":"exclamationmark.circle","danger":"exclamationmark.circle","success":"checkmark.circle"]
        return HStack(alignment:.top,spacing:12) {
            CardIcon(name:symbols[variant] ?? "info.circle",palette:palette,variant:variant)
            VStack(alignment:.leading,spacing:2) {
                if !node.field(1).string.isEmpty { Text(node.field(1).string).font(.subheadline.bold()) }
                secondary(node.field(2).string)
            }
        }.padding(14).frame(maxWidth:.infinity,alignment:.leading)
            .background(palette.inset,in:RoundedRectangle(cornerRadius:16))
    }

    private func list(_ node: OpenValue) -> some View {
        let items = node.field(0).items
        let steps = node.kind == "Steps"
        return VStack(alignment:.leading,spacing: steps ? 0 : 2) {
            ForEach(items.indices,id:\.self) { index in
                let item = items[index]
                let connect = steps && index+1 < items.count
                let image = item.field(2)
                let address = image["src"].string.isEmpty ? (image.kind == "Image" ? image.field(1).string : image.string) : image["src"].string
                let label = item.field(3).string
                let action = item.field(4)
                HStack(alignment:.top,spacing:14) {
                    if !address.isEmpty {
                        picture(address,alt:item.field(0).string).frame(width:56,height:56).clipShape(RoundedRectangle(cornerRadius:12))
                    } else if steps || node.field(1).string != "image" {
                        Text(String(index+1)).font(.subheadline.bold()).frame(width:36,height:36)
                            .foregroundStyle(palette.onContainer).background(palette.accentSurface,in:Cookie())
                    } else if let icon = CardStyle.symbol(item.field(0).string) {
                        CardIcon(name:icon,palette:palette)
                    }
                    VStack(alignment:.leading,spacing:3) {
                        Text(item.field(0).string).font(.subheadline.bold())
                        secondary(item.field(1).string)
                    }.frame(maxWidth:.infinity,alignment:.leading).padding(.bottom,connect ? 12 : 0)
                    if canAct(action) {
                        Button(label.isEmpty ? "Open" : label) { act(action) }
                            .font(.subheadline.weight(.semibold)).frame(minHeight:44).buttonStyle(.borderless)
                    } else if !label.isEmpty { Text(label).font(.footnote.bold()).foregroundStyle(palette.muted) }
                }.padding(.vertical,6)
                    .background(alignment:.leading) {
                        if connect {
                            Rectangle().fill(palette.line.opacity(0.65)).frame(width:2).padding(.leading,17).padding(.top,44)
                        }
                    }
            }
        }
    }

    private func actionButton(_ value: OpenValue) -> some View {
        let title = value.field(0).string
        let action = value.field(1)
        let icon = CardStyle.action(title)
        let variant = value.field(2).string
        let style = variant.isEmpty && icon == "arrow.up.right" ? "secondary" : variant
        return Button {
            if canAct(action) { act(action) } else { send(title) }
        } label: {
            HStack(spacing:8) {
                if let icon { Image(systemName:icon).accessibilityHidden(true) }
                Text(title)
            }
        }.buttonStyle(CardActionStyle(variant:style,palette:palette))
            .disabled(!canAct(action) && !isEmpty(action))
    }

    @ViewBuilder private func sources(_ items: [OpenValue]) -> some View {
        if !items.isEmpty {
            ChipFlow {
                ForEach(items.indices,id:\.self) { i in
                    let item = items[i]
                    if let url = webURL(item["url"].string) {
                        let source = item["sourceName"].string
                        let title = item["title"].string
                        let name = source.isEmpty ? (title.isEmpty ? url.host ?? "Source" : title) : source
                        Button { openURL(url) } label: {
                            HStack(spacing:6) {
                                Text(String(i+1)).fontWeight(.bold).foregroundStyle(palette.accent)
                                Text(name).lineLimit(1)
                                Image(systemName:"arrow.up.right").font(.caption2)
                            }.font(.caption.weight(.medium)).padding(.horizontal,10).padding(.vertical,6)
                                .background(palette.inset,in:Capsule()).frame(minHeight:44).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityLabel("Source \(i+1), " + name)
                    }
                }
            }
        }
    }

    @ViewBuilder private func picture(_ address: String, alt: String) -> some View {
        if address == "fixture://mark" && ProcessInfo.processInfo.arguments.contains("--ui-fixture") {
            Image("AgentMark").resizable().scaledToFit().accessibilityLabel(alt)
        } else if address.hasPrefix("agent-media://") {
            InlineMedia(source: address, caption: alt, kind: "image")
        } else if let url = webURL(address) {
            AsyncImage(url: url) { phase in
                switch phase {
                case let .success(image): image.resizable().scaledToFit().accessibilityLabel(alt)
                case .failure: Label(alt, systemImage: "photo")
                default: ProgressView().frame(maxWidth: .infinity, minHeight: 100)
                }
            }.frame(maxHeight: 320).clipShape(RoundedRectangle(cornerRadius: 16))
        } else if !alt.isEmpty { Text(alt) }
    }

    private func product(_ fields: [OpenValue]) -> some View {
        let name = argument(fields, 1).string
        return VStack(alignment: .leading, spacing: 8) {
            picture(argument(fields, 0).string, alt: name)
            secondary(argument(fields, 7).string)
            secondary(argument(fields, 5).string)
            Text(name).font(.headline)
            if !argument(fields, 3).string.isEmpty {
                Label(argument(fields, 3).string + " (" + argument(fields, 4).string + ")", systemImage: "star.fill").font(.caption)
            }
            Text(argument(fields, 2).string).font(.title2.bold()).monospacedDigit()
            Text(argument(fields, 6).string).strikethrough().foregroundStyle(.secondary)
            if fields.count > 8 {
                Component(value: fields[8], palette: palette) { send($0 + " · " + name) }
            }
        }
    }

    private func table(_ values: [OpenValue]) -> some View {
        let columns = values.compactMap { value -> [OpenValue]? in
            if case let .call("Col", args) = value { return args }
            return nil
        }
        let count = min(columns.map { argument($0, 1).items.count }.max() ?? 0, 100)
        return ScrollView(.horizontal) {
            Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                GridRow {
                    ForEach(columns.indices, id: \.self) { i in
                        Text(argument(columns[i], 0).string).font(.subheadline.bold()).foregroundStyle(palette.muted)
                            .padding(.horizontal,14).padding(.vertical,12).accessibilityAddTraits(.isHeader)
                            .gridColumnAlignment(numeric(columns[i]) ? .trailing : .leading)
                    }
                }
                Divider()
                ForEach(0..<count, id: \.self) { row in
                    if row > 0 { Divider().opacity(0.5) }
                    GridRow {
                        ForEach(columns.indices, id: \.self) { column in
                            let text = tableCell(columns[column], row: row, column: column)
                            Text(text).font(.subheadline).monospacedDigit().foregroundStyle(palette.signed(text))
                                .padding(.horizontal,14).padding(.vertical,11)
                        }
                    }
                }
            }
            .fixedSize(horizontal: true, vertical: false)
        }.background(palette.inset,in:RoundedRectangle(cornerRadius:16))
    }

    private func numeric(_ column: [OpenValue]) -> Bool {
        argument(column,1).items.allSatisfy { Double($0.string) != nil }
    }

    private func tableCell(_ arguments: [OpenValue], row: Int, column: Int) -> String {
        let cell = argument(argument(arguments, 1).items, row)
        let values = cell["values"].items
        return values.isEmpty ? cell.string : argument(values, column).string
    }

    private func isEmpty(_ value: OpenValue) -> Bool {
        if case .text("") = value { return true }
        return false
    }

    private func webURL(_ text: String) -> URL? {
        guard let url = URL(string: text), url.host != nil, url.scheme?.lowercased() == "https",
              url.user == nil, url.password == nil else { return nil }
        return url
    }

    private func canAct(_ value: OpenValue) -> Bool {
        guard case let .call(name, args) = value else { return false }
        let text = argument(args, 0).string
        switch name {
        case "@OpenUrl": return webURL(text) != nil
        case "@ToAssistant": return !text.isEmpty && args.count == 1
        case "Action":
            let steps = argument(args, 0).items
            return steps.count == 1 && canAct(steps[0])
        default: return false
        }
    }

    private func act(_ value: OpenValue) {
        guard canAct(value), case let .call(name, args) = value else { return }
        let text = argument(args, 0).string
        switch name {
        case "@OpenUrl":
            if let url = webURL(text) { openURL(url) }
        case "@ToAssistant": send(text)
        case "Action": act(argument(args, 0).items[0])
        default: break
        }
    }
}
