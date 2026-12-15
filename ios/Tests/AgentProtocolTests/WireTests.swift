import AgentProtocol
import XCTest

final class WireTests: XCTestCase {
    func testPairingLinkWithMultipleAddresses() throws {
        let pin = String(repeating: "A", count: 43)
        let eager = "agent://pair?v=1&u=https%3A%2F%2Fnode.example%3A7787%2Chttps%3A%2F%2Fbackup.example&c=ABCD2345&fp=" + pin
        let offer = try PairOffer(link: eager)
        XCTAssertEqual(offer.addresses.map(\.absoluteString), ["https://node.example:7787", "https://backup.example"])
        XCTAssertEqual(offer.code, "ABCD2345")
        XCTAssertEqual(offer.fingerprint, pin)
    }

    func testShortCodeNormalizesAndRejectsUnsafeAddresses() throws {
        let offer = try PairOffer(address: "node.example", code: "abcd-2345")
        XCTAssertEqual(offer.addresses.first?.port, 7787)
        XCTAssertEqual(offer.code, "ABCD2345")
        XCTAssertNil(offer.fingerprint)
        XCTAssertThrowsError(try PairOffer(address: "http://node.example", code: "ABCD2345"))
        XCTAssertThrowsError(try PairOffer(address: "https://user@node.example", code: "ABCD2345"))
        XCTAssertThrowsError(try PairOffer(address: "node.example", code: "OI0I1111"))
    }

    func testCardResolvesForwardReferencesAndAction() throws {
        let value = OpenUI.parse("""
        root = Stack([block])
        block = Card([title, actions])
        title = CardHeader("Link check", "Demo")
        actions = Buttons([Button("Read", @OpenUrl("https://example.com"))])
        """)
        guard case let .call("Stack", args) = value,
              case let .call("Card", card) = args[0].items.first,
              case let .call("CardHeader", header) = card[0].items.first else {
            return XCTFail("The card lost a forward reference")
        }
        XCTAssertEqual(header[0].string, "Link check")
    }

    func testPartialFenceAndCycles() {
        let input = "Reply\n```openui-lang\nroot = Stack([card])\ncard = Card([a])\na = card"
        let sections = OpenUI.sections(input)
        XCTAssertEqual(sections.count, 2)
        guard case .card = sections.last else { return XCTFail("The partial fence did not render") }
    }

    func testApprovalMetadata() {
        let waiting = ChatRow(id: "one", kind: "approval", text: "Confirm", createdAt: 1)
        let closed = ChatRow(id: "one", kind: "approval", text: "Confirm", createdAt: 1,
                             meta: #"{"decision":"decline","chat":"project"}"#)
        XCTAssertTrue(waiting.isPendingApproval)
        XCTAssertTrue(waiting.belongsToMain)
        XCTAssertFalse(closed.isPendingApproval)
        XCTAssertFalse(closed.belongsToMain)
    }
}

extension WireTests {
    func testChartAndProductReferences() throws {
        let card = try XCTUnwrap(OpenUI.parse("""
        root = Card([trend, product])
        trend = LineChart(["Mon","Tue"], [Series("Visits", [3, 5])])
        product = Product("https://example.com/item.png", "Notebook", "R32", 4, 17)
        """))
        guard case let .call("Card", items) = card,
              case let .call("LineChart", chart) = items[0].items[0],
              case let .call("Series", series) = chart[1].items[0],
              case let .call("Product", product) = items[0].items[1] else { return XCTFail("Missing card data") }
        XCTAssertEqual(series[1].items.map(\.string), ["3", "5"])
        XCTAssertEqual(product[1].string, "Notebook")
    }

    func testQuestionMetadata() throws {
        let question = ChatRow(id: "q", kind: "question", text: "Which date?", createdAt: 1,
                               meta: #"{"options":["Friday","Monday"],"chat":"other"}"#)
        XCTAssertEqual(question.metadata["options"] as? [String], ["Friday", "Monday"])
        XCTAssertFalse(question.isPendingApproval)
        XCTAssertFalse(question.belongsToMain)
    }
}

extension WireTests {
    func testDesktopQRPreservesCaseAndPunctuationAndPrefersLAN() throws {
        let secret = "aBcd-E_FghiJklMnoPqr2w"
        let pin = String(repeating: "A", count: 43)
        let offer = try PairOffer(link: "agent://pair?v=1&mesh=example&node=dev_example&name=Demo&u=https%3A%2F%2F100.64.1.1%3A7787,https%3A%2F%2F192.168.1.9%3A7787&fp=" + pin + "&c=" + secret)
        XCTAssertEqual(offer.code, secret)
        XCTAssertEqual(offer.addresses.first?.host, "192.168.1.9")
        XCTAssertThrowsError(try PairOffer(address: "node.example", code: secret))
    }
}
