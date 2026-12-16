import AgentProtocol
import XCTest

final class AddendaTests: XCTestCase {
    func testAuthenticatedSocketAndFailover() {
        var state = ConnectionStatus.connecting
        XCTAssertEqual(state.label("impetix"), "impetix · Connecting")
        state.receivedReply(current: true)
        XCTAssertEqual(state.label("impetix"), "impetix · Online")
        state.closed(current: false, tryingNext: false)
        XCTAssertEqual(state, .online)
        state.closed(current: true, tryingNext: true)
        XCTAssertEqual(state, .connecting)
        state.receivedReply(current: true)
        XCTAssertEqual(state.label("PC"), "PC · Online")
        state.closed(current: true, tryingNext: false)
        state.receivedReply(current: false)
        XCTAssertEqual(state.label("PC"), "PC · Offline")
    }

    private func row(_ kind: String, _ meta: String) -> ChatRow {
        ChatRow(id: "chat_1", kind: kind, text: "", createdAt: 1, meta: meta)
    }

    func testUploadAndHistory() throws {
        let bytes = Data([0,1,2,255])
        let args = try ChatAttachment.upload(name:"Shot.png", mime:"image/png", bytes:bytes)
        XCTAssertEqual(args[0] as? String,"Shot.png")
        XCTAssertEqual(args[1] as? String,"image/png")
        XCTAssertEqual((args[2] as? [String:String])?["$b64"],bytes.base64EncodedString())
        XCTAssertThrowsError(try ChatAttachment.upload(name:"empty",mime:"image/png",bytes:Data()))
        let history = row("user", #"{"images":["a","b"],"attachments":[{"path":"a","name":"Photo.png","mime":"image/png"},{"path":"C:\\work\\Agenda.pdf","mime":"application/pdf","size":325}]}"#)
        XCTAssertEqual(history.attachments.map(\.name),["Photo.png","Agenda.pdf","b"])
        XCTAssertEqual(history.attachments.map(\.image),[true,false,true])
        XCTAssertEqual(history.attachments[1].size,325)
        let note = row("user", #"{"voice":{"file":"take-a.wav"},"attachments":[{"path":"take-a.wav","mime":"audio/wav"},{"path":"a","mime":"image/jpeg"}]}"#)
        XCTAssertEqual(note.attachments.map(\.name),["a"])
    }

    func testPendingAndClosedCards() {
        XCTAssertTrue(row("question", #"{"answer":"","options":["Yes","No"]}"#).isPendingQuestion)
        XCTAssertTrue(row("approval", #"{"decision":""}"#).isPendingApproval)
        XCTAssertFalse(row("question", #"{"answer":"Friday"}"#).isPendingQuestion)
        XCTAssertFalse(row("approval", #"{"closedAt":4321}"#).isPendingApproval)
        XCTAssertFalse(row("question", #"{"closedAt":1234}"#).isPendingQuestion)
        XCTAssertFalse(row("approval", #"{"decision":"decline"}"#).isPendingApproval)
    }

    func testProjectsAndHelperClusters() throws {
        let project: [String:Any] = ["id":"p","name":"Studio","chats":["pc1"],"icon":["glyph":"palette","color":"violet"]]
        let cards: [[String:Any]] = [
            ["id":"pa-pc1","state":"working","projectChat":"pc1","line":"Checking photos"],
            ["id":"sub","state":"working","steps":[["text":"First"],["text":"Latest"]],"parentHelper":"pa-pc1"],
            ["id":"m","state":"working","waiting":true],
            ["id":"q","state":"working","endedAt":1234,"owner":["kind":"project","id":"p"]],
            ["id":"t","state":"done","owner":["kind":"project","name":"Travel","icon":["glyph":"✈️","color":"teal"]]]
        ]
        let groups = HelperGroup.groups(cards,projects:[project])
        XCTAssertEqual(groups.map(\.name),["Main chat","Studio","Travel"])
        XCTAssertEqual(groups.map(\.running),[0,2,0])
        let studio = groups[1]
        XCTAssertEqual(ProjectBadge(studio.owner).symbol,"paintpalette.fill")
        XCTAssertEqual(ProjectBadge(studio.owner).color,"violet")
        XCTAssertEqual(ProjectBadge(groups[2].owner).glyph,"✈️")
        XCTAssertTrue(studio.members[1].child)
        XCTAssertEqual(studio.members[0].info.stopMethod,"chat.stop")
        XCTAssertEqual(studio.members[0].info.stopID,"pc1")
        XCTAssertEqual(studio.members[1].info.stopMethod,"helpers.stop")
        XCTAssertEqual(studio.members[1].info.latest,"Latest")
    }

    func testCardRules() throws {
        let hero = try XCTUnwrap(CardStyle.amount("R7,200 a month"))
        XCTAssertEqual(hero.0,"R7,200")
        XCTAssertEqual(hero.1,"a month")
        XCTAssertEqual(CardStyle.amount("£12000.25 paid")?.0,"£12000.25")
        XCTAssertEqual(CardStyle.symbol("map-pin"),"mappin.and.ellipse")
        XCTAssertEqual(CardStyle.symbol("Bedrooms"),"bed.double")
        XCTAssertEqual(CardStyle.action("Open listing"),"arrow.up.right")
        let root = try XCTUnwrap(OpenUI.parse("""
        root = Card([title, tags, facts])
        title = CardHeader("Your plan",null,Icon("calendar-days"))
        tags = TagBlock([Tag("Done",Icon("circle-check"),"sm","success")])
        facts = EntityList([{left:"Price",right:"R7,200"},{left:"Parking",right:"1"},{left:"Rooms",right:"2"}])
        """))
        let children = root.field(0).items
        XCTAssertEqual(CardStyle.header(children[0], children:children),"calendar")
        XCTAssertEqual(children[1].field(0).items.first?.field(1).iconName,"circle-check")
        let facts = CardStyle.facts(children[2].field(0).items,hero:hero.0)
        XCTAssertEqual(facts.count,2)
        XCTAssertTrue(CardStyle.tiles(facts))
        XCTAssertFalse(CardStyle.tiles([facts[0]]))
        XCTAssertEqual(CardStyle.header(.call("CardHeader",[.text("Overview")]), children:[.call("PieChart",[])]),"chart.pie")
    }
}
