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
                case .text(let text): MarkdownText(text: text)
                case .card(let value): Component(value: value, palette: palette, send: send)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct MarkdownText: View {
    let text: String
    @Environment(\.accessibilityReduceMotion) var reduceMotion
    var body: some View {
        let options = AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        Text((try? AttributedString(markdown: text, options: options)) ?? AttributedString(text))
            .textSelection(.enabled).lineSpacing(4)
            .contentTransition(.opacity)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.16), value: text)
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
                VStack(alignment: .leading, spacing: 14) {
                    children(argument(arguments, 0).items)
                    sources(argument(arguments, 1).items)
                }
                .padding(19).frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 25))
                .overlay { RoundedRectangle(cornerRadius: 25).strokeBorder(palette.line.opacity(0.38), lineWidth: 0.6) }
            case "CardHeader", "InlineHeader":
                VStack(alignment: .leading, spacing: 4) {
                    Text(argument(arguments, 0).string).font(.title2.bold()).tracking(-0.4).accessibilityAddTraits(.isHeader)
                    secondary(argument(arguments, 1).string)
                }
            case "TextContent":
                let size = argument(arguments, 1).string
                MarkdownText(text: argument(arguments, 0).string)
                    .font(size.hasPrefix("small") ? .footnote : size.hasPrefix("large") ? .title3 : .body)
                    .fontWeight(size.hasSuffix("heavy") ? .semibold : nil)
            case "MarkDownRenderer":
                let text = argument(arguments, 0).string
                VStack(alignment: .leading, spacing: 5) {
                    MarkdownText(text: text)
                    Button(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc") {
                        UIPasteboard.general.string = text
                        copied = true
                    }.font(.footnote.weight(.semibold)).frame(minHeight: 44).sensoryFeedback(.success, trigger: copied)
                }
                .padding(argument(arguments, 1).string == "clear" ? 0 : 10)
            case "Callout", "TextCallout":
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: icon(for: argument(arguments, 0).string))
                        .foregroundStyle(palette.accent).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(argument(arguments, 1).string).font(.subheadline.weight(.semibold))
                        secondary(argument(arguments, 2).string)
                    }
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.quiet, in: RoundedRectangle(cornerRadius: 12))
            case "EntityList":
                let rows = [argument(arguments, 2)] + argument(arguments, 0).items + [argument(arguments, 3)]
                ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                    let left = row["left"].string
                    let right = row["right"].string
                    if !left.isEmpty || !right.isEmpty {
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            Text(left).foregroundStyle(palette.muted)
                            Spacer(minLength: 0)
                            Text(right).multilineTextAlignment(.trailing).monospacedDigit()
                        }.font(.subheadline).accessibilityElement(children: .combine)
                    }
                }
            case "Steps", "ListBlock":
                ForEach(Array(argument(arguments, 0).items.enumerated()), id: \.offset) { index, item in
                    if case let .call(_, fields) = item {
                        HStack(alignment: .top, spacing: 10) {
                            if name == "Steps" || argument(arguments, 1).string == "number" {
                                Text(String(index + 1)).font(.caption.weight(.bold)).monospacedDigit()
                                    .frame(width: 26, height: 26)
                                    .background(palette.accentSurface, in: Circle())
                            }
                            VStack(alignment: .leading, spacing: 3) {
                                Text(argument(fields, 0).string).font(.subheadline.weight(.semibold))
                                secondary(argument(fields, 1).string)
                                if name == "ListBlock", canAct(argument(fields, 4)) {
                                    let label = argument(fields, 3).string
                                    Button(label.isEmpty ? "Open" : label) { act(argument(fields, 4)) }
                                        .frame(minHeight: 44)
                                }
                            }
                        }
                    }
                }
            case "BarChart", "LineChart", "PieChart":
                ChartCard(kind: name, arguments: arguments)
            case "Video", "Audio":
                InlineMedia(source: argument(arguments, 0).string, caption: argument(arguments, 1).string, kind: name.lowercased())
            case "ImageBlock", "Image":
                picture(argument(arguments, name == "Image" ? 1 : 0).string,
                        alt: argument(arguments, name == "Image" ? 0 : 1).string)
            case "Product":
                product(arguments)
            case "Icon":
                Image(systemName: icon(for: argument(arguments, 0).string)).accessibilityLabel(argument(arguments, 0).string)
            case "TagBlock":
                ScrollView(.horizontal) { HStack { ForEach(Array(argument(arguments, 0).items.enumerated()), id: \.offset) { _, tag in
                    Component(value: tag, palette: palette, send: send)
                } } }
            case "Tag":
                Text(argument(arguments, 0).string).font(.caption.bold()).padding(8).background(palette.accentSurface, in: Capsule())
            case "FollowUpBlock":
                children(argument(arguments, 0).items)
            case "FollowUpItem":
                Button(argument(arguments, 0).string) { send(argument(arguments, 0).string) }
                    .buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.large)
            case "Table":
                table(argument(arguments, 0).items)
            case "Buttons":
                if argument(arguments, 1).string == "column" {
                    children(argument(arguments, 0).items)
                } else {
                    ViewThatFits(in: .horizontal) {
                        HStack { children(argument(arguments, 0).items) }
                        children(argument(arguments, 0).items)
                    }
                }
            case "Button":
                let title = argument(arguments, 0).string
                let action = argument(arguments, 1)
                Button(title) {
                    if canAct(action) { act(action) }
                    else { send(title) }
                }
                .buttonStyle(.bordered).buttonBorderShape(.capsule)
                .frame(minHeight: 44)
                .disabled(arguments.count > 1 && !canAct(action) && !isEmpty(action))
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
        if !text.isEmpty { MarkdownText(text: text).font(.subheadline).foregroundStyle(palette.muted) }
    }

    @ViewBuilder private func sources(_ items: [OpenValue]) -> some View {
        if !items.isEmpty {
            Divider()
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                if let url = webURL(item["url"].string), !item["title"].string.isEmpty {
                    LinkLabel(title: item["title"].string, action: { openURL(url) })
                }
            }
        }
    }

    @ViewBuilder private func picture(_ address: String, alt: String) -> some View {
        if address.hasPrefix("agent-media://") {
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
            Grid(alignment: .leading, horizontalSpacing: 18, verticalSpacing: 10) {
                GridRow {
                    ForEach(columns.indices, id: \.self) { i in
                        Text(argument(columns[i], 0).string).font(.subheadline.bold()).accessibilityAddTraits(.isHeader)
                    }
                }
                Divider()
                ForEach(0..<count, id: \.self) { row in
                    GridRow {
                        ForEach(columns.indices, id: \.self) { column in
                            Text(tableCell(columns[column], row: row, column: column))
                                .font(.subheadline).monospacedDigit()
                        }
                    }
                }
            }
            .fixedSize(horizontal: true, vertical: false)
        }
    }

    private func tableCell(_ arguments: [OpenValue], row: Int, column: Int) -> String {
        let cell = argument(argument(arguments, 1).items, row)
        let values = cell["values"].items
        return values.isEmpty ? cell.string : argument(values, column).string
    }

    private func icon(for variant: String) -> String {
        switch variant {
        case "success": return "checkmark.circle"
        case "warning", "error", "danger": return "exclamationmark.triangle"
        default: return "info.circle"
        }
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

private struct LinkLabel: View {
    let title: String
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Label(title, systemImage: "arrow.up.right")
                .font(.footnote).frame(minHeight: 44)
        }
    }
}
