import XCTest
@testable import AgentProtocol

final class GiveTests: XCTestCase {
    private let alpha = GiveModel(account: "a1", model: "alpha-2", name: "Work account · Alpha 2")
    private let beta = GiveModel(account: "b2", model: "beta-mini", name: "Home account · Beta mini")
    private func row(_ id: String, _ kind: String, _ text: String = "Words", meta: String) -> ChatRow {
        ChatRow(id: id, kind: kind, text: text, createdAt: 5, meta: meta)
    }
    private func wire(_ extra: [String: Any] = [:]) -> [String: Any] {
        ["models": [["account": "b2", "model": "beta-mini", "name": "Home account · Beta mini", "ready": true, "why": ""],
                    ["account": "a1", "model": "alpha-2", "name": "Work account · Alpha 2", "ready": true, "why": ""]],
         "default": NSNull(), "lost": ""].merging(extra) { $1 }
    }

    func testTheListIsHisOwnInTheOrderTheComputerGivesIt() throws {
        let choices = try XCTUnwrap(GiveChoices(wire: wire()))
        XCTAssertEqual(choices.models, [beta, alpha])
        XCTAssertEqual(choices.models[0].title, "Beta mini")
        XCTAssertEqual(choices.models[0].under, "Home account")
        XCTAssertNil(GiveChoices(wire: ["nothing": 1]))
        let single = try XCTUnwrap(GiveChoices(wire: ["models": [["account": "x", "model": "", "name": ""]]]))
        XCTAssertEqual(single.models.map(\.title), ["x"])
    }

    func testNothingIsPreselectedUntilHeSetsADefault() throws {
        XCTAssertNil(Give.direct(try XCTUnwrap(GiveChoices(wire: wire()))))
        let set = try XCTUnwrap(GiveChoices(wire: wire(["default": ["account": "a1", "model": "alpha-2"]])))
        XCTAssertEqual(Give.direct(set), alpha)
    }

    func testADefaultThatIsGoneOrSignedOutOpensTheListAgain() throws {
        let gone = try XCTUnwrap(GiveChoices(wire: wire(["default": ["account": "z", "model": "zeta"]])))
        XCTAssertNil(Give.direct(gone))
        let out = try XCTUnwrap(GiveChoices(wire: wire(["lost": "Work account · Alpha 2"])))
        XCTAssertNil(Give.direct(out))
        XCTAssertEqual(out.lost, "Work account · Alpha 2")
    }

    func testAProjectsOwnModelIsListedButCannotBeTheDefault() throws {
        let main = try XCTUnwrap(GiveChoices(wire: wire(["default": ["account": "a1", "model": "alpha-2"]])))
        let own = GiveModel(account: "p", model: "omega", name: "Project account · Omega")
        let project = GiveChoices(models: [own] + main.models, standard: alpha).beside(main)
        XCTAssertEqual(project.models.map(\.general), [false, true, true])
        XCTAssertEqual(project.models.map(\.title), ["Omega", "Beta mini", "Alpha 2"])
        XCTAssertEqual(Give.direct(project), alpha)
        XCTAssertEqual(Give.notKept(WireError.rejected("That is not one of your helper models.")), "That is not one of your helper models.")
        XCTAssertTrue(Give.notKept(WireError.disconnected).contains("online"))
        XCTAssertTrue(Give.notKept(WireError.rejected("helpers.setDefault is not available on this device")).contains("online"))
    }

    func testADoubleTapStartsOneHelper() {
        var one = Giving(id: "give-1", source: "send-a", name: "Alpha 2", at: 1_000, account: "a1", model: "alpha-2")
        XCTAssertFalse(Give.mayStart([one], source: "send-a", model: beta, now: 900_000))
        one.state = .done
        XCTAssertFalse(Give.mayStart([one], source: "send-a", model: alpha, now: 2_000))
        XCTAssertTrue(Give.mayStart([one], source: "send-a", model: alpha, now: 60_000))
        XCTAssertTrue(Give.mayStart([one], source: "send-a", model: beta, now: 2_000))
        XCTAssertTrue(Give.mayStart([one], source: "send-b", model: alpha, now: 2_000))
    }

    func testARefusedOneIsReplacedAndWhatWaitsIsKept() {
        let refused = Giving(id: "give-1", source: "send-a", name: "A", at: 1, state: .choose)
        let next = Giving(id: "give-2", source: "send-a", name: "B", at: 2)
        XCTAssertEqual(Give.adding(next, to: [refused]).map(\.id), ["give-2"])
        let many = [Giving(id: "give-w", source: "s", name: "N", at: 0)] + (0..<400).map { Giving(id: "give-\($0)", source: "s\($0)", name: "N", at: Int64($0), state: .done) }
        let back = Give.load(Give.save(many))
        XCTAssertEqual(back.count, Give.kept)
        XCTAssertEqual(back.first?.id, "give-w")
        XCTAssertEqual(back.last?.id, "give-399")
        XCTAssertEqual(Give.load(Data("junk".utf8)), [])
    }

    func testAnOldOneHeTapsAgainStartsItsDayAtTheTap() throws {
        let day = Give.goesByItself
        let old = Giving(id: "give-1", source: "send-a", name: "A", at: 1, state: .failed, why: "It waited more than a day for a computer.")
        let other = Giving(id: "give-2", source: "send-b", name: "B", at: 1, state: .failed)
        let next = Give.retrying([old, other], "give-1", now: day * 3)
        XCTAssertEqual(next[0].state, .waiting)
        XCTAssertEqual(next[0].why, "")
        XCTAssertLessThan(day * 3 + 5 - next[0].at, day)
        XCTAssertEqual(next[0].id, "give-1")
        XCTAssertEqual(next[1], other)
    }

    func testAMessageOnThePhoneIsNamedAsTheComputerWillNameIt() {
        XCTAssertEqual(Give.source(waiting: "abc"), "send-abc")
        XCTAssertEqual(Give.source(waiting: "send-abc"), "send-abc")
        XCTAssertNotNil(Give.newGiveID().range(of: "^give-[A-Za-z0-9_-]{8,56}$", options: .regularExpression))
        XCTAssertNotNil(Give.newReplyID().range(of: "^reply-[A-Za-z0-9_-]{8,56}$", options: .regularExpression))
    }

    func testItsAnswerAndHisReplyShowInTheMainChat() {
        let answer = row("n1", "notice", "Routine work is done.", meta: #"{"visibility":"foreground","helperAnswer":{"id":"give-1","name":"Add up","model":"Alpha 2","state":"done"}}"#)
        XCTAssertEqual(Give.answer(answer), HelperAnswer(id: "give-1", name: "Add up", model: "Alpha 2", state: "done"))
        XCTAssertTrue(answer.showsInMainChat)
        let reply = row("n2", "notice", meta: #"{"visibility":"foreground","toHelper":{"id":"give-1","name":"Add up"}}"#)
        XCTAssertEqual(Give.reply(reply)?.id, "give-1")
        XCTAssertTrue(reply.showsInMainChat)
        XCTAssertNil(Give.answer(row("n3", "agent", meta: #"{"helperAnswer":{"id":"give-1"}}"#)))
        XCTAssertFalse(row("n4", "notice", meta: #"{"helperAnswer":{"id":"give-1"},"chat":"pc1"}"#).showsInMainChat)
        // He is told of the answer by that helper's name; his own reply rings nothing.
        let told = BackgroundDelta.extract(rows: [answer, reply], lastSeenAt: 0, notifiedIDs: [], agentName: "Nova")
        XCTAssertEqual(told.map(\.title), ["Add up"])
    }

    func testAHelperStartedOnAnotherDeviceIsKnownHere() {
        let card = row("give-9", "helper", meta: #"{"given":"send-a","modelName":"Work account · Alpha 2"}"#)
        let given = Give.given([card, row("h", "helper", meta: "{}")], source: "send-a")
        XCTAssertEqual(given.map(\.id), ["give-9"])
        XCTAssertEqual(given.first?.model, "Work account · Alpha 2")
        XCTAssertTrue(Give.given([card], source: "send-b").isEmpty)
    }

    /// A computer that keeps what it was given by id, the way the real one does.
    @MainActor private final class Computer {
        var helpers: [String: [String: Any]] = [:]
        var script: [() throws -> [String: Any]] = []
        var loseNextAnswer = false, linked = true, calls = 0
        func call(_ method: String, _ body: [String: Any]) throws -> Any {
            calls += 1
            if !script.isEmpty { return try script.removeFirst()() }
            let id = body["giveId"] as? String ?? body["replyId"] as? String ?? ""
            let known = helpers[id] != nil
            if !known { helpers[id] = body }
            if loseNextAnswer { loseNextAnswer = false; linked = false; throw WireError.disconnected }
            return ["accepted": true, "duplicate": known]
        }
        func deliver(_ one: Giving) async -> (state: Giving.State, why: String, tooOld: Bool) {
            await Give.deliver(one, now: { 7 }, open: { self.linked }, call: { try self.call($0, $1) }, pause: { _ in })
        }
    }
    private let one = Giving(id: "give-12345678", source: "send-a", name: "Alpha 2", at: 1, account: "a1", model: "alpha-2")

    @MainActor func testOnlyTheMessageAndTheModelGoOut() async {
        let node = Computer()
        let out = await node.deliver(one)
        XCTAssertEqual(out.state, .done)
        XCTAssertEqual(node.helpers["give-12345678"].map { Set($0.keys) }, ["giveId", "source", "account", "model", "sentAt", "fresh"])
    }

    @MainActor func testOfflineKilledAndReconnectedItLandsOnce() async {
        let node = Computer()
        node.linked = false
        var out = await node.deliver(one)
        XCTAssertEqual(out.state, .waiting)
        XCTAssertEqual(node.calls, 0)
        // Back online, but the link goes before the answer is in; then the app is stopped.
        node.linked = true
        node.loseNextAnswer = true
        out = await node.deliver(one)
        XCTAssertEqual(out.state, .waiting)
        let kept = Give.load(Give.save([one]))
        XCTAssertEqual(kept, [one])
        node.linked = true
        out = await node.deliver(kept[0])
        XCTAssertEqual(out.state, .done)
        XCTAssertEqual(node.helpers.count, 1)
        XCTAssertEqual(node.calls, 2)
    }

    @MainActor func testWhatTheComputerSaysDecides() async {
        let node = Computer()
        node.script = [{ ["accepted": false, "stale": true] }, { ["accepted": false, "wait": true] }]
        var out = await node.deliver(one)
        XCTAssertEqual(out.state, .done)
        XCTAssertEqual(node.helpers["give-12345678"]?["fresh"] as? Bool, true)
        node.script = [{ ["accepted": false, "choose": true, "message": "Signed out."] }]
        out = await node.deliver(one)
        XCTAssertEqual(out.state, .choose)
        XCTAssertEqual(out.why, "Signed out.")
        node.script = [{ throw WireError.rejected("Only a message you wrote can be given to a helper.") }]
        out = await node.deliver(one)
        XCTAssertEqual(out.state, .failed)
        XCTAssertFalse(out.tooOld)
        node.script = [{ throw WireError.rejected("helpers.give is not available on this device") }]
        out = await node.deliver(one)
        XCTAssertTrue(out.tooOld)
        node.script = Array(repeating: { ["accepted": false, "wait": true] }, count: 99)
        out = await node.deliver(one)
        XCTAssertEqual(out.state, .waiting)
    }

    /// A long recording or a big file takes minutes to land; the link never drops, so nothing else would start it again.
    @MainActor func testAMessageThatTakesMinutesToLandIsStillGivenOnce() async {
        let node = Computer()
        node.script = Array(repeating: { ["accepted": false, "wait": true] }, count: 30)
        var waited = 0
        let out = await Give.deliver(one, now: { 7 }, open: { true }, call: { try node.call($0, $1) }, pause: { waited += $0 })
        XCTAssertEqual(out.state, .done)
        XCTAssertGreaterThan(waited, 5 * 60)
        XCTAssertEqual(node.helpers.count, 1)
    }

    @MainActor func testHisReplyGoesToThatHelperWithHisWords() async {
        let node = Computer()
        let reply = Giving(id: "reply-12345678", source: "give-9", name: "Add up", at: 1, text: "Now March")
        _ = await node.deliver(reply)
        XCTAssertEqual(node.helpers["reply-12345678"]?["helper"] as? String, "give-9")
        XCTAssertEqual(node.helpers["reply-12345678"]?["text"] as? String, "Now March")
        XCTAssertEqual(Give.settled([reply], reply.id, .done).first?.text, "")
        XCTAssertEqual(Give.settled([reply], reply.id, .failed, why: "No").first?.text, "Now March")
    }
}
