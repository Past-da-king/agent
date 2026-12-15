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
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Demo node")).firstMatch.waitForExistence(timeout: 5))

        app.buttons["Send message"].tap()
        XCTAssertTrue(app.staticTexts["Check the link"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "The node is reachable.")).firstMatch.waitForExistence(timeout: 5))
        screenshot("02-chat-reply")
        XCTAssertTrue(app.staticTexts["Link check"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Transport"].exists)
        screenshot("03-openui-card")
        app.buttons["Library"].tap()
        XCTAssertTrue(app.navigationBars["Library"].waitForExistence(timeout: 8))
        screenshot("04-library")
        app.buttons["Done"].tap()
        XCTAssertTrue(app.buttons["Send message"].waitForExistence(timeout: 5))
    }

    private func screenshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
