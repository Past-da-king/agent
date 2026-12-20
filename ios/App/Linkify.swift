import SwiftUI

/// Chat text with tappable links: markdown [text](url) and bare URLs both become links in the accent colour.
/// Long-press on a link gives the system menu (Open, Copy). Tap opens it in Safari.
enum Linkify {
    static func attributed(_ raw: String, markdown: Bool = true, linkColor: Color, underline: Bool = true) -> AttributedString {
        var out: AttributedString
        if markdown,
           let parsed = try? AttributedString(markdown: raw, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)) {
            out = parsed
        } else {
            out = AttributedString(raw)
        }
        let plain = String(out.characters)
        if let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) {
            let whole = NSRange(plain.startIndex..., in: plain)
            for match in detector.matches(in: plain, range: whole) {
                guard let url = match.url, ["http", "https"].contains(url.scheme?.lowercased() ?? ""),
                      let r = Range(match.range, in: plain),
                      let lower = AttributedString.Index(r.lowerBound, within: out),
                      let upper = AttributedString.Index(r.upperBound, within: out) else { continue }
                if out[lower..<upper].runs.contains(where: { $0.link != nil }) { continue }
                out[lower..<upper].link = url
            }
        }
        for run in out.runs where run.link != nil {
            out[run.range].foregroundColor = linkColor
            if underline { out[run.range].underlineStyle = .single }
        }
        return out
    }

    static func hasLink(_ text: AttributedString) -> Bool { text.runs.contains { $0.link != nil } }
}
