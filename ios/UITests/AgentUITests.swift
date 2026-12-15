import XCTest

final class AgentUITests: XCTestCase {
    @MainActor
    func testPairAndRenderStreamedCard() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture"]
        let pin = String(repeating: "A", count: 43)
        app.launchEnvironment["FIXTURE_LINK"] = "agent://pair?v=1&u=https://node.example:7787&c=ABCD2345&fp=" + pin
        app.launchEnvironment["FIXTURE_TEXT"] = "Check the link"
        app.launch()
        XCTAssertTrue(app.staticTexts["Link your Agent"].waitForExistence(timeout: 5))
        screenshot("01-pairing")

        app.buttons["Link device"].tap()
        XCTAssertTrue(app.descendants(matching: .any).containing(NSPredicate(format: "label CONTAINS %@", "Demo node")).firstMatch.waitForExistence(timeout: 5))

        app.buttons["Send message"].tap()
        XCTAssertTrue(app.staticTexts["Check the link"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["The node is reachable."].waitForExistence(timeout: 5))
        screenshot("02-chat-reply")
        XCTAssertTrue(app.staticTexts["Link check"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Transport"].exists)
        screenshot("03-openui-card")
    }

    private func screenshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
