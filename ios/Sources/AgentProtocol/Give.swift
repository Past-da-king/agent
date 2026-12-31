import Foundation

// "Give to a helper" (31 Dec 2026): a message he wrote starts one normal helper with his exact words and files, and that
// helper answers him in the same chat itself. The phone sends only WHICH message and which model; the computer reads the
// message where it keeps it (desktop runtime/give.ts). Only his tap starts one: no agent tool reaches any of this.
// The same rules as the Android app's remote/Give.kt.

/// One of the helper models in his settings, as the computer lists them (the last one he used first).
public struct GiveModel: Codable, Equatable, Identifiable, Sendable {
    public let account, model, name: String
    public let ready: Bool
    public let why: String
    /// One of his general helper models, so it can be the default; a project's own model cannot.
    public var general = true
    public var id: String { account + " " + model }
    /// "Account · model": the model is what he picks by, the account goes under it.
    public var title: String { name.components(separatedBy: " · ").last ?? name }
    public var under: String { name.components(separatedBy: " · ").dropLast().joined(separator: " · ") }

    public init(account: String, model: String, name: String, ready: Bool = true, why: String = "") {
        self.account = account; self.model = model; self.name = name; self.ready = ready; self.why = why
    }

    init?(_ raw: [String: Any]) {
        guard let account = raw["account"] as? String, !account.isEmpty else { return nil }
        let model = raw["model"] as? String ?? ""
        let name = raw["name"] as? String ?? ""
        self.init(account: account, model: model, name: name.isEmpty ? (model.isEmpty ? account : model) : name,
                  ready: raw["ready"] as? Bool ?? true, why: raw["why"] as? String ?? "")
    }
}

/// `standard` is nil when he set no default, or when the one he set cannot run any more; `lost` is then its name.
public struct GiveChoices: Codable, Equatable, Sendable {
    public let models: [GiveModel]
    public let standard: GiveModel?
    public let lost: String

    public init(models: [GiveModel], standard: GiveModel? = nil, lost: String = "") {
        self.models = models; self.standard = standard; self.lost = lost
    }

    /// A project's list beside the general one: only what is in both can be the default.
    public func beside(_ main: GiveChoices) -> GiveChoices {
        let marked = models.map { one in
            var one = one
            one.general = main.models.contains { $0.id == one.id }
            return one
        }
        return GiveChoices(models: marked, standard: marked.first { $0.id == standard?.id }, lost: lost)
    }

    public init?(wire: Any?) {
        guard let raw = wire as? [String: Any], let list = raw["models"] as? [[String: Any]] else { return nil }
        let models = list.compactMap(GiveModel.init)
        let wanted = raw["default"] as? [String: Any]
        self.init(models: models,
                  standard: models.first { wanted != nil && $0.account == wanted?["account"] as? String && $0.model == wanted?["model"] as? String },
                  lost: raw["lost"] as? String ?? "")
    }
}

/// What he asked for that has to reach a computer: a message given to a helper, or his words back to one.
public struct Giving: Codable, Equatable, Identifiable, Sendable {
    /// `choose`: that model cannot run, so he picks another.
    public enum State: String, Codable, Sendable { case waiting, done, failed, choose }
    /// The id the computer keeps it under (the helper's own row, or his reply's), so it can only ever land once.
    public let id: String
    /// The row of his message on the computer; for a reply, the helper it goes to.
    public let source: String
    /// What the line says: the model's name, or the helper's.
    public let name: String
    public private(set) var at: Int64
    public let account, model: String
    /// His words, for a reply only. A given message's words stay in its own row.
    public var text: String
    public var state: State
    public var why: String
    public var isReply: Bool { id.hasPrefix("reply-") }

    public init(id: String, source: String, name: String, at: Int64, account: String = "", model: String = "", text: String = "", state: State = .waiting, why: String = "") {
        self.id = id; self.source = source; self.name = name; self.at = at; self.account = account; self.model = model
        self.text = text; self.state = state; self.why = why
    }

    fileprivate func again(_ now: Int64) -> Giving {
        var one = self
        one.at = now
        return one
    }
}

/// A helper's own message to him, drawn as a message from that helper.
public struct HelperAnswer: Equatable, Sendable {
    public let id, name, model, state: String
    public init(id: String, name: String, model: String, state: String) {
        self.id = id; self.name = name; self.model = model; self.state = state
    }
}

public enum Give {
    public static let kept = 200
    /// It goes by itself for a day; after that it waits for his tap.
    public static let goesByItself: Int64 = 24 * 60 * 60 * 1000
    /// A second tap this soon after a give is a double tap, not a second wish.
    private static let doubleTap: Int64 = 5_000

    public static func newGiveID() -> String { "give-" + UUID().uuidString.lowercased() }
    public static func newReplyID() -> String { "reply-" + UUID().uuidString.lowercased() }

    /// The computer's id of a message still waiting on this phone.
    public static func source(waiting id: String) -> String { id.hasPrefix("send-") ? id : "send-" + id }

    public static func answer(_ row: ChatRow) -> HelperAnswer? {
        guard row.kind == "notice", let raw = row.metadata["helperAnswer"] as? [String: Any], let id = text(raw["id"]) else { return nil }
        return HelperAnswer(id: id, name: text(raw["name"]) ?? "Helper", model: text(raw["model"]) ?? "", state: text(raw["state"]) ?? "done")
    }

    /// Who his own reply went to.
    public static func reply(_ row: ChatRow) -> (id: String, name: String)? {
        guard row.kind == "notice", let raw = row.metadata["toHelper"] as? [String: Any], let id = text(raw["id"]) else { return nil }
        return (id, text(raw["name"]) ?? "Helper")
    }

    /// The helpers he started from one message, on any device of his: (helper id, the model it runs on).
    public static func given(_ rows: [ChatRow], source: String) -> [(id: String, model: String)] {
        rows.compactMap { row in
            guard row.kind == "helper" else { return nil }
            let meta = row.metadata
            guard text(meta["given"]) == source else { return nil }
            return (row.id, text(meta["modelName"]) ?? text(meta["model"]) ?? "a helper")
        }
    }

    private static func text(_ value: Any?) -> String? {
        guard let value = value as? String, !value.isEmpty else { return nil }
        return value
    }

    /// One tap: straight to his default. Without one that can run, nil: the list opens, never another model in its place.
    public static func direct(_ choices: GiveChoices) -> GiveModel? { choices.standard }

    public static func mayStart(_ all: [Giving], source: String, model: GiveModel, now: Int64) -> Bool {
        !all.contains {
            !$0.isReply && $0.source == source && ($0.state == .waiting
                || ($0.state == .done && $0.account == model.account && $0.model == model.model && now - $0.at < doubleTap))
        }
    }

    /// With this one asked for. One that did not go was refused by the computer: the new one takes its place.
    public static func adding(_ one: Giving, to all: [Giving]) -> [Giving] {
        trim(all.filter { one.isReply || $0.isReply || $0.source != one.source || $0.state == .done } + [one])
    }

    public static func settled(_ all: [Giving], _ id: String, _ state: Giving.State, why: String = "") -> [Giving] {
        all.map { one in
            guard one.id == id else { return one }
            var one = one
            one.state = state
            one.why = why
            if state == .done { one.text = "" }
            return one
        }
    }

    /// He tapped it again: the day it goes by itself starts at this tap, else an old one would expire before it is tried.
    public static func retrying(_ all: [Giving], _ id: String, now: Int64) -> [Giving] {
        settled(all, id, .waiting).map { $0.id == id ? $0.again(now) : $0 }
    }

    /// Everything still to go is kept; the oldest finished ones make room.
    public static func trim(_ all: [Giving]) -> [Giving] {
        var over = all.count - kept
        guard over > 0 else { return all }
        return all.filter { one in
            guard one.state == .done, over > 0 else { return true }
            over -= 1
            return false
        }
    }

    public static func save(_ all: [Giving]) -> Data? { try? JSONEncoder().encode(trim(all)) }
    public static func load(_ data: Data?) -> [Giving] { data.flatMap { try? JSONDecoder().decode([Giving].self, from: $0) } ?? [] }

    /// Why a default was not kept: the computer's own words when it said no.
    public static func notKept(_ error: Error) -> String {
        if case WireError.rejected(let why) = error, !tooOld(error), !why.isEmpty { return why }
        return "That did not save. Try again when your computer is online."
    }

    public static func tooOld(_ error: Error) -> Bool {
        guard case WireError.rejected(let why) = error else { return false }
        return why.localizedCaseInsensitiveContains("not available on this device")
    }

    /// About ten minutes with the link up: his message may still be uploading, or being written down.
    public static let tries = 44

    /// Asks the computer until it has it or says no. `.waiting`: no computer answered, and it goes again with the same id
    /// when one is back, so it lands once. `call` throws `.rejected` for a no and anything else for a lost link.
    @MainActor
    public static func deliver(_ one: Giving, tries: Int = Give.tries, now: () -> Int64, open: () -> Bool,
                               call: (String, [String: Any]) async throws -> Any,
                               pause: (Int) async -> Void) async -> (state: Giving.State, why: String, tooOld: Bool) {
        var fresh = false
        for turn in 0..<tries {
            guard open() else { break }
            var body: [String: Any] = ["sentAt": now(), "fresh": fresh]
            if one.isReply {
                body["replyId"] = one.id; body["helper"] = one.source; body["text"] = one.text
            } else {
                body["giveId"] = one.id; body["source"] = one.source; body["account"] = one.account; body["model"] = one.model
            }
            do {
                let out = try await call(one.isReply ? "helpers.reply" : "helpers.give", body) as? [String: Any] ?? [:]
                let why = out["message"] as? String ?? ""
                if out["accepted"] as? Bool == true { return (.done, "", false) }
                if out["stale"] as? Bool == true, !fresh { fresh = true; continue }
                if out["choose"] as? Bool == true { return (.choose, why, false) }
                // The message itself is still on its way there, or being written down.
                if out["wait"] as? Bool != true { return (.failed, why.isEmpty ? "Your computer did not take it." : why, false) }
            } catch WireError.rejected(let why) {
                let old = tooOld(WireError.rejected(why))
                return (.failed, old ? "Your computer needs an update first." : why, old)
            } catch {
                // The link went or the answer was lost. It may be there already: the same id finds it.
            }
            await pause(min(15, 1 << min(turn, 4)))
        }
        return (.waiting, "", false)
    }
}
