import Foundation

public indirect enum OpenValue {
    case text(String), array([OpenValue]), object([String: OpenValue]), call(String, [OpenValue]), reference(String)
    public var string: String { if case let .text(value) = self { return value }; return "" }
    public var items: [OpenValue] { if case let .array(value) = self { return value }; return [] }
    public subscript(_ key: String) -> OpenValue {
        if case let .object(value) = self { return value[key] ?? .text("") }
        return .text("")
    }
}

public enum OpenUI {
    public enum Section { case text(String), card(OpenValue) }

    public static func sections(_ message: String) -> [Section] {
        guard let re = try? NSRegularExpression(pattern: "```openui[^\\n]*\\n([\\s\\S]*?)(?:```|$)") else { return [.text(message)] }
        let source = message as NSString
        var position = 0
        var sections: [Section] = []
        for match in re.matches(in: message, range: NSRange(location: 0, length: source.length)) {
            let prefix = source.substring(with: NSRange(location: position, length: match.range.location - position))
            if !prefix.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { sections.append(.text(prefix.trimmingCharacters(in: .newlines))) }
            let program = source.substring(with: match.range(at: 1))
            sections.append(parse(program).map(Section.card) ?? .text(program))
            position = NSMaxRange(match.range)
        }
        if position < source.length {
            let suffix = source.substring(from: position).trimmingCharacters(in: .newlines)
            if !suffix.isEmpty { sections.append(.text(suffix)) }
        }
        return sections
    }

    public static func parse(_ program: String) -> OpenValue? {
        guard program.utf8.count <= 64_000 else { return nil }
        var values: [String: OpenValue] = [:]
        for line in program.split(separator: "\n") {
            let parts = line.split(separator: "=", maxSplits: 1)
            guard parts.count == 2, !line.trimmingCharacters(in: .whitespaces).hasPrefix("//") else { continue }
            var parser = Parser(input: parts[1][...])
            values[parts[0].trimmingCharacters(in: .whitespaces)] = parser.expression()
        }
        guard let root = values["root"] else { return nil }
        var budget = 2_000
        func resolve(_ value: OpenValue, trail: Set<String> = [], depth: Int = 0) -> OpenValue {
            budget -= 1
            guard budget > 0, depth < 32 else { return .text("") }
            switch value {
            case let .reference(key):
                guard let target = values[key], !trail.contains(key) else { return .text("") }
                return resolve(target, trail: trail.union([key]), depth: depth + 1)
            case let .array(items): return .array(items.map { resolve($0, trail: trail, depth: depth + 1) })
            case let .object(fields): return .object(fields.mapValues { resolve($0, trail: trail, depth: depth + 1) })
            case let .call(name, args): return .call(name, args.map { resolve($0, trail: trail, depth: depth + 1) })
            case .text: return value
            }
        }
        return resolve(root)
    }
}

private struct Parser {
    var input: Substring

    mutating func take(_ char: Character) -> Bool {
        input = input.drop(while: \.isWhitespace)
        guard input.first == char else { return false }
        input.removeFirst()
        return true
    }

    mutating func quoted() -> String? {
        guard take("\"") else { return nil }
        var encoded = "\""
        var escaped = false
        while let char = input.popFirst() {
            encoded.append(char)
            if char == "\"" && !escaped {
                return try? JSONDecoder().decode(String.self, from: Data(encoded.utf8))
            }
            escaped = char == "\\" && !escaped
        }
        return nil
    }

    mutating func token() -> String {
        input = input.drop(while: \.isWhitespace)
        let value = input.prefix { !$0.isWhitespace && !",:()[]{}".contains($0) }
        input = input.dropFirst(value.count)
        return String(value)
    }

    mutating func list(end: Character, depth: Int) -> [OpenValue]? {
        if take(end) { return [] }
        var result: [OpenValue] = []
        repeat {
            guard let value = expression(depth: depth + 1) else { return nil }
            result.append(value)
        } while take(",")
        return take(end) ? result : nil
    }

    mutating func expression(depth: Int = 0) -> OpenValue? {
        guard depth < 24 else { return nil }
        input = input.drop(while: \.isWhitespace)
        if input.first == "\"" { return quoted().map(OpenValue.text) }
        if take("[") { return list(end: "]", depth: depth).map(OpenValue.array) }
        if take("{") {
            if take("}") { return .object([:]) }
            var fields: [String: OpenValue] = [:]
            repeat {
                let key = quoted() ?? token()
                guard !key.isEmpty, take(":"), let value = expression(depth: depth + 1) else { return nil }
                fields[key] = value
            } while take(",")
            return take("}") ? .object(fields) : nil
        }
        let name = token()
        guard !name.isEmpty else { return nil }
        if take("(") { return list(end: ")", depth: depth).map { .call(name, $0) } }
        if name == "null" { return .text("") }
        if Double(name) != nil || ["true", "false"].contains(name) { return .text(name) }
        return .reference(name)
    }
}
