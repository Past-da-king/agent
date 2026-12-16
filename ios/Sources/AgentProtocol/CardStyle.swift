import Foundation

extension OpenValue {
    public var kind: String { if case let .call(name, _) = self { return name }; return "" }
    public var fields: [OpenValue] { if case let .call(_, args) = self { return args }; return [] }
    public func field(_ index: Int) -> OpenValue { fields.indices.contains(index) ? fields[index] : .text("") }
    public var iconName: String { kind == "Icon" ? field(0).string : string }
}

public enum CardStyle {
    // Word priority and prefix rules from Android OpenUiIcons.kt, mapped to SF Symbols.
    private static let words: [([String], String)] = [
        (["rent", "price", "cost", "amount", "fee", "total", "pay", "paid", "salary", "income", "money", "dollar", "banknote", "wallet", "bill", "invoice", "receipt", "fare"], "banknote"),
        (["flight", "airline", "plane", "gate", "boarding", "airport", "takeoff"], "airplane"),
        (["ref", "reference", "confirmation", "ticket", "pnr", "code", "pass"], "ticket"),
        (["seat"], "chair.lounge"),
        (["balance", "bank", "account", "transfer", "statement"], "building.columns"),
        (["deposit", "saving", "budget"], "banknote"),
        (["card", "credit", "debit"], "creditcard"),
        (["bedroom", "bed", "sleep", "room"], "bed.double"),
        (["size", "area", "m2", "sqm", "floor", "ruler"], "ruler"),
        (["home", "house", "flat", "apartment", "property", "listing", "building"], "house"),
        (["available", "date", "when", "day", "event", "calendar", "meeting", "appointment", "booking", "viewing", "due", "deadline", "schedule"], "calendar"),
        (["time", "depart", "arrive", "duration", "hour", "clock", "late", "wait", "pending", "timer"], "clock"),
        (["luggage", "bag", "baggage", "suitcase", "trip", "travel"], "suitcase"),
        (["hotel", "stay", "night", "lodging"], "bed.double"),
        (["car", "drive", "ride", "taxi", "uber", "bolt ride", "parking", "fuel", "petrol"], "car"),
        (["train", "bus", "transit", "commute"], "bus"),
        (["location", "address", "where", "map", "pin", "place", "suburb", "city", "street", "near", "distance", "gps"], "mappin.and.ellipse"),
        (["wifi", "internet", "network", "fibre", "fiber"], "wifi"),
        (["phone", "call", "mobile", "tel", "number"], "phone"),
        (["mail", "email", "inbox", "message", "reply", "to", "from", "subject", "cc", "recipient", "body"], "envelope"),
        (["attachment", "attached", "attach"], "paperclip"),
        (["send", "share", "forward"], "paperplane"),
        (["person", "user", "name", "contact", "agent", "landlord", "owner", "host", "guest", "who", "lerato", "people"], "person"),
        (["team", "group", "family", "friends", "attendee", "helper", "helpers"], "person.3"),
        (["food", "restaurant", "dinner", "lunch", "eat", "menu", "meal", "grocer", "spar", "shop", "store", "cart", "buy", "order"], "cart"),
        (["coffee", "cafe", "café", "tea", "drink"], "cup.and.saucer"),
        (["star", "rating", "review", "score", "favourite", "favorite"], "star"),
        (["lock", "secure", "security", "password", "private", "safe"], "lock"),
        (["alert", "warning", "risk", "caution", "overdue", "expir"], "exclamationmark.triangle"),
        (["error", "fail", "declin", "reject", "cancel", "danger", "problem"], "exclamationmark.circle"),
        (["check", "done", "success", "approve", "confirm", "ok", "complete", "yes"], "checkmark.circle"),
        (["info", "note", "about", "detail", "status"], "info.circle"),
        (["doc", "document", "file", "pdf", "report", "contract", "lease", "text", "page"], "doc.text"),
        (["search", "find", "look"], "magnifyingglass"),
        (["link", "url", "website", "web", "open"], "link"),
        (["work", "job", "career", "briefcase", "office", "company"], "briefcase"),
        (["trend", "growth", "increase", "up", "profit"], "chart.line.uptrend.xyaxis"),
        (["decrease", "down", "loss", "drop"], "chart.line.downtrend.xyaxis"),
        (["task", "todo", "to-do", "list", "step", "checklist"], "checklist"),
        (["sun", "weather", "forecast", "temperature", "clear"], "sun.max"),
        (["cloud", "rain", "storm"], "cloud"),
        (["bolt", "fast", "power", "electric", "energy", "load"], "bolt"),
        (["tag", "label", "category", "sale", "deal", "discount"], "tag"),
        (["photo", "image", "picture", "camera"], "photo"),
        (["music", "song", "play", "audio", "track"], "music.note"),
        (["health", "doctor", "heart", "medical"], "heart"),
        (["book", "read", "study", "learn", "school", "course"], "book"),
    ]
    private static let lucide = [
        "chart-column":"chart.bar", "bar-chart":"chart.bar", "bar-chart-3":"chart.bar",
        "chart-pie":"chart.pie", "pie-chart":"chart.pie", "chart-line":"chart.xyaxis.line",
        "line-chart":"chart.xyaxis.line", "calendar-days":"calendar", "map-pin":"mappin.and.ellipse",
        "circle-check":"checkmark.circle", "check-circle":"checkmark.circle", "shield-check":"checkmark.shield",
        "circle-alert":"exclamationmark.circle", "triangle-alert":"exclamationmark.triangle",
        "alert-triangle":"exclamationmark.triangle", "external-link":"arrow.up.right.square",
        "trending-up":"chart.line.uptrend.xyaxis", "trending-down":"chart.line.downtrend.xyaxis",
        "wallet":"wallet.pass", "dollar-sign":"dollarsign.circle", "shopping-bag":"bag",
        "credit-card":"creditcard", "badge-check":"checkmark.seal", "users":"person.2",
        "file-text":"doc.text", "clipboard-list":"list.clipboard", "list-checks":"checklist",
        "zap":"bolt", "plane":"airplane", "bell":"bell", "circle-x":"xmark.circle",
        "sparkles":"sparkles", "package":"shippingbox", "truck":"truck.box", "building-2":"building.2",
        "download":"arrow.down.circle", "camera":"camera", "globe":"globe", "folder":"folder",
        "activity":"waveform.path.ecg", "settings":"gearshape", "target":"target", "flag":"flag"
    ]

    public static func symbol(_ input: String) -> String? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !text.isEmpty else { return nil }
        if let name = lucide[text] { return name }
        let parts = text.split { !$0.isLetter && !$0.isNumber }
        for (keys, symbol) in words {
            if keys.contains(where: { key in parts.contains { $0 == key || (key.count >= 4 && $0.hasPrefix(key)) } }) { return symbol }
        }
        return words.first { pair in pair.0.contains { $0.count >= 5 && text.contains($0) } }?.1
    }

    public static func action(_ label: String) -> String? {
        let rules = [
            ("approve|confirm|accept|yes|done|allow", "checkmark"), ("decline|reject|cancel|deny|dismiss|skip|^no$", "xmark"),
            ("book|schedule|reserve|appointment","calendar"), ("open|view|see|visit|read|details|listing|link","arrow.up.right"),
            ("call|phone|ring","phone"), ("boarding|ticket|pass","ticket"), ("cart|basket|bag","cart.badge.plus"),
            ("pay|buy|order|checkout|tip","banknote"), ("send|reply|message|email|forward|share","paperplane"),
            ("remind|snooze|later","alarm"), ("search|find|compare|check","magnifyingglass")
        ]
        return rules.first { label.range(of:$0.0, options:[.regularExpression,.caseInsensitive]) != nil }?.1
    }

    public static func amount(_ title: String) -> (String,String)? {
        let text = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let range = text.range(of: #"^[R$€£]\s?(?:\d{1,3}(?:[ ,]\d{3})+|\d+)(?:[.,]\d{1,2})?"#, options:.regularExpression) else { return nil }
        return (String(text[range]), text[range.upperBound...].trimmingCharacters(in:.whitespaces))
    }

    public static func header(_ header: OpenValue, children: [OpenValue]) -> String {
        if let explicit = symbol(header.field(2).iconName) { return explicit }
        let title = header.field(0).string
        if let named = symbol(title + " " + header.field(1).string) { return named }
        if amount(title) != nil { return "banknote" }
        for child in children {
            switch child.kind {
            case "LineChart": return "chart.xyaxis.line"
            case "BarChart": return "chart.bar"
            case "PieChart": return "chart.pie"
            case "Steps": return "list.number"
            case "Table": return "tablecells"
            case "ImageBlock","Image": return "photo"
            case "EntityList","Buttons","ListBlock":
                for row in child.field(0).items {
                    if let named = symbol(row["left"].string + " " + row.field(0).string) { return named }
                }
            default: break
            }
        }
        return "chart.bar.xaxis"
    }

    public static func facts(_ rows: [OpenValue], hero: String?) -> [OpenValue] {
        guard let hero else { return rows }
        return rows.filter { $0["right"].string.filter(\.isNumber) != hero.filter(\.isNumber) }
    }
    public static func tiles(_ rows: [OpenValue]) -> Bool {
        (2...8).contains(rows.count) && rows.allSatisfy { $0["left"].string.count <= 20 && $0["right"].string.count <= 22 }
    }
}
