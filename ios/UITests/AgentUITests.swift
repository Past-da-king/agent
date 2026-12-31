import Foundation
import XCTest

final class AgentUITests: XCTestCase {
    @MainActor
    func testAuthenticatorSearchCopyAndAddSheet() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-review", "--area-authenticator"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Authenticator"].waitToExist(timeout: 10))
        let account = app.buttons["authenticator-account-example-aws"]
        XCTAssertTrue(account.waitToExist(timeout: 8))
        XCTAssertTrue(app.buttons["authenticator-add-floating"].exists)
        screenshot("build13-authenticator")
        // Use the first fixture card, clear of the floating add button and tab bar.
        XCTAssertTrue(account.isHittable)
        account.tap()
        XCTAssertTrue(app.staticTexts["Copied"].firstMatch.waitToExist(timeout: 6))
        app.navigationBars.buttons["Add account"].tap()
        XCTAssertTrue(app.buttons["authenticator-add-scan"].waitToExist(timeout: 5))
        screenshot("build13-authenticator-add")
        app.buttons["authenticator-add-manual"].tap()
        let key = app.descendants(matching: .any)["authenticator-manual-key"]
        XCTAssertTrue(key.waitToExist(timeout: 5))
        screenshot("build13-authenticator-manual")
        app.buttons["Close"].firstMatch.tap()
        app.buttons["authenticator-manage-example-aws"].tap()
        XCTAssertTrue(app.buttons["authenticator-manage-remove"].waitToExist(timeout: 5))
        app.buttons["authenticator-manage-remove"].tap()
        XCTAssertTrue(app.buttons["authenticator-remove-confirm"].waitToExist(timeout: 5))
        screenshot("build13-authenticator-remove")
        app.buttons["Close"].firstMatch.tap()
        let search = app.searchFields.firstMatch
        // A navigation-bar search field can collapse after the scroll view moves.
        if !search.isHittable {
            app.swipeDown()
        }
        guard search.waitToExist(timeout: 5), search.isHittable else {
            XCTFail("Search codes should be available after returning to the top of Authenticator")
            return
        }
        search.tap()
        search.typeText("Other")
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: account)
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 6), .completed)
    }

    @MainActor
    func testPairAndRenderStreamedCard() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture"]
        let pin = String(repeating: "A", count: 43)
        app.launchEnvironment["FIXTURE_LINK"] = "agent://pair?v=1&u=https://node.example:7787&c=aBcd-E_FghiJklMnoPqr2w&fp=" + pin
        app.launchEnvironment["FIXTURE_TEXT"] = "Check the link"
        app.launch()
        XCTAssertTrue(app.staticTexts["Meet Agent"].waitToExist(timeout: 5))
        screenshot("01-pairing")
        app.segmentedControls.buttons["Short code"].firstMatch.tap()
        screenshot("08-manual")
        app.segmentedControls.buttons["Pairing link"].firstMatch.tap()

        app.buttons["Link device"].tap()
        let statusButton = app.buttons["switch-node"]
        XCTAssertTrue(statusButton.waitToExist(timeout: 5))
        XCTAssertTrue(statusButton.label.contains("Ready"))

        app.buttons["Send message"].tap()
        XCTAssertTrue(app.staticTexts["Check the link"].waitToExist(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "The node is reachable.")).firstMatch.waitToExist(timeout: 5))
        screenshot("02-chat-reply")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Link check")).firstMatch.waitToExist(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Transport")).firstMatch.exists)
        screenshot("03-openui-card")
        app.buttons["switch-node"].tap()
        XCTAssertTrue(app.staticTexts["Switch to server"].waitToExist(timeout: 10))
        screenshot("14-switch")
        app.buttons["Cancel"].firstMatch.tap()
        app.buttons["Library"].tap()
        XCTAssertTrue(app.navigationBars["Library"].waitToExist(timeout: 8))
        screenshot("04-library")
        app.buttons["Settings"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitToExist(timeout: 8))
        screenshot("09-settings")
        app.swipeUp()
        app.buttons["About"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["About"].waitToExist(timeout: 8))
        screenshot("10-about")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        app.navigationBars.buttons.element(boundBy: 0).tap()
        app.buttons["Done"].tap()
        XCTAssertTrue(app.buttons["Record voice note"].waitToExist(timeout: 5))
        app.terminate()
        app.launchArguments = ["--ui-fixture", "--preview-empty"]
        app.launch()
        XCTAssertTrue(app.buttons["Plan my day"].waitToExist(timeout: 10))
        screenshot("11-empty")
    }

    @MainActor
    func testReviewAndChart() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-review"]
        app.launch()
        XCTAssertTrue(app.buttons["Last week"].waitToExist(timeout: 10))
        screenshot("05-questions")
        app.buttons["Last week"].tap()
        XCTAssertFalse(app.buttons["This week"].exists)
        app.buttons["Review request"].tap()
        XCTAssertTrue(app.buttons["Decline"].waitToExist(timeout: 5))
        screenshot("06-review")
        app.buttons["Decline"].tap()
        XCTAssertTrue(app.staticTexts["Declined"].waitToExist(timeout: 5))
        app.terminate()
        app.launchArguments = ["--ui-fixture", "--preview-chart"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Tasks completed")).firstMatch.waitToExist(timeout: 8))
        screenshot("07-chart")
        app.buttons["Copy"].tap()
        XCTAssertTrue(app.buttons["Copied"].waitToExist(timeout: 5))
    }

    @MainActor
    func testMediaAndReceivedFile() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-media"]
        app.launch()
        XCTAssertTrue(app.buttons["Enlarge image"].waitToExist(timeout: 12))
        screenshot("12-image")
        app.buttons["Library"].tap()
        XCTAssertTrue(app.buttons["Agent.png"].firstMatch.waitToExist(timeout: 10))
        screenshot("13-received")
    }

    @MainActor
    func testMediaSurvivesScrollingWithoutAnotherFetch() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-media", "--media-scroll"]
        app.launch()
        XCTAssertTrue(app.buttons["Enlarge image"].waitToExist(timeout: 12))
        let chat = app.scrollViews.firstMatch
        for _ in 0..<6 { chat.swipeDown() }
        for _ in 0..<6 { chat.swipeUp() }
        XCTAssertTrue(app.buttons["Enlarge image"].waitToExist(timeout: 12))
        XCTAssertFalse(app.staticTexts["Unexpected second media fetch"].exists)
    }

    @MainActor
    func testMainTabs() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-review", "--workspace"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitToExist(timeout: 12))
        for title in ["Chats", "Tasks", "Connections", "More", "Home"] {
            let tab = app.tabBars.buttons[title].firstMatch
            XCTAssertTrue(tab.waitToExist(timeout: 8))
            tab.tap()
            XCTAssertTrue(app.navigationBars[title].waitToExist(timeout: 8))
        }
        app.tabBars.buttons["Tasks"].firstMatch.tap()
        let add = app.buttons["Add"].firstMatch
        XCTAssertTrue(add.waitToExist(timeout: 8))
        add.tap()
        XCTAssertTrue(app.textFields["Title"].waitToExist(timeout: 8))
        screenshot("15-create")
        app.buttons["Cancel"].firstMatch.tap()
    }

    @MainActor
    func testVoiceNotes() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build5"]
        app.launch()
        let play = app.buttons["Play voice note"].firstMatch
        XCTAssertTrue(play.waitToExist(timeout: 12))
        play.tap()
        let pause = app.buttons["Pause voice note"].firstMatch
        XCTAssertTrue(pause.waitToExist(timeout: 6))
        screenshot("16-voice-playback")
        pause.tap()
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: pause)], timeout: 5), .completed)
        app.buttons["Transcript"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Can you walk me through the changes?"].waitToExist(timeout: 5))
    }

    @MainActor
    func testNodeStatus() {
        let app = XCUIApplication()
        for offline in [false, true] {
            app.launchArguments = ["--ui-fixture", "--build5", "--area-home"] + (offline ? ["--offline"] : [])
            app.launch()
            let status = offline ? "Offline" : "Ready"
            let badge = app.buttons["node-status"]
            XCTAssertTrue(badge.waitToExist(timeout: 12))
            XCTAssertEqual(badge.label, status)
            app.terminate()
        }
    }

    @MainActor
    func testClipboardAttachment() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build5", "--clipboard-fixture"]
        app.launch()
        let plus = app.buttons["Attach file"]
        XCTAssertTrue(plus.waitToExist(timeout: 12))
        plus.tap()
        for choice in ["Photos", "Camera", "Files and documents", "Paste image"] {
            XCTAssertTrue(app.buttons[choice].firstMatch.waitToExist(timeout: 5))
        }
        app.buttons["Paste image"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Remove Image.png"].waitToExist(timeout: 5))
        app.buttons["Send message"].tap()
        let sent = app.buttons["attachment-Image.png"]
        XCTAssertTrue(sent.waitToExist(timeout: 8))
        let loaded = NSPredicate(format: "value == %@", "Image")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: loaded, object: sent)], timeout: 8), .completed)
    }

    @MainActor
    func testPendingAttachmentSurvivesRelaunch() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-restored-attachment"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["outgoing-attachment-Photo.jpg"].firstMatch.waitToExist(timeout: 12))
        XCTAssertTrue(app.staticTexts["Look at this photo"].waitToExist(timeout: 5))
        screenshot("26-pending-image-relaunch")
    }

    @MainActor
    func testApprove() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-review"]
        app.launch()
        let review = app.buttons["Review request"]
        XCTAssertTrue(review.waitToExist(timeout: 12))
        review.tap()
        XCTAssertTrue(app.buttons["Approve"].waitToExist(timeout: 5))
        app.buttons["Approve"].tap()
        XCTAssertTrue(app.staticTexts["Approved"].waitToExist(timeout: 5))
    }

    @MainActor
    func testHelperGroupAndStop() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build5", "--area-helpers"]
        app.launch()
        let group = app.buttons["helper-group-p"]
        XCTAssertTrue(group.waitToExist(timeout: 12))
        XCTAssertEqual(group.label, "Studio launch, 2 running")
        if group.value as? String == "Expanded" { group.tap() }
        XCTAssertFalse(app.buttons["stop-a"].exists)
        group.tap()
        let stop = app.buttons["stop-a"]
        XCTAssertTrue(stop.waitToExist(timeout: 5))
        stop.tap()
        let confirm = app.buttons["stop-confirm-yes"]
        XCTAssertTrue(confirm.waitToExist(timeout: 5))
        XCTAssertTrue(app.staticTexts["stop-confirm-title"].exists)
        // The real StopHelperSheet as the app shows it when stopping a helper, captured for the review artifacts.
        screenshot("36-stop-confirm-sheet")
        app.buttons["stop-confirm-no"].tap()
        let dismissed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: confirm)
        XCTAssertEqual(XCTWaiter.wait(for: [dismissed], timeout: 5), .completed)
        XCTAssertEqual(group.label, "Studio launch, 2 running")
        stop.tap()
        XCTAssertTrue(confirm.waitToExist(timeout: 5))
        confirm.tap()
        let changed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", "Studio launch, 1 running"), object: group)
        XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed)
        group.tap()
    }

    @MainActor
    func testShareHandoff() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build5", "--preview-share"]
        app.launch()
        XCTAssertTrue(app.buttons["Remove Venue-Brief.pdf"].waitToExist(timeout: 12))
        let input = app.textViews["chat-input"]
        XCTAssertTrue(input.waitToExist(timeout: 5))
        let text = input.value as? String ?? ""
        XCTAssertTrue(text.contains("https://example.com/venue"))
        screenshot("17-share-handoff")
        app.buttons["Send message"].tap()
        XCTAssertTrue(app.buttons["attachment-Venue-Brief.pdf"].waitToExist(timeout: 8))
    }

    @MainActor
    func testBuild6HomeAndApprovals() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-home-b6", "--area-home"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Home"].waitToExist(timeout: 12))
        XCTAssertFalse(app.staticTexts["Updating…"].exists)
        let approvals = app.buttons["home-approvals"].firstMatch
        XCTAssertTrue(approvals.waitToExist(timeout: 8))
        approvals.tap()
        XCTAssertTrue(app.navigationBars["Approvals"].waitToExist(timeout: 8))
        screenshot("18-build6-approvals")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Home"].waitToExist(timeout: 8))
    }

    @MainActor
    func testBuild6ChatHeaderAndRunningBubbles() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6"]
        app.launch()
        let header = app.buttons["chat-header-badge"].firstMatch
        XCTAssertTrue(header.waitToExist(timeout: 12))
        XCTAssertTrue(header.label.contains("3"))
        XCTAssertTrue(app.buttons["Call"].firstMatch.waitToExist(timeout: 6))
        XCTAssertFalse(app.buttons["attachment-Recording example.wav"].exists)
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Duration ")).firstMatch.exists)
        let bubble = app.buttons["running-bubble-p"].firstMatch
        XCTAssertTrue(bubble.waitToExist(timeout: 8))
        bubble.tap()
        XCTAssertTrue(app.staticTexts["Venue research"].waitToExist(timeout: 6))
        screenshot("19-build6-running-tray")
        bubble.tap()
    }

    @MainActor
    func testBuild6ConnectionsCollapsible() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-connections-b6", "--area-connections"]
        app.launch()
        let accountsHeader = app.buttons["connections-section-accounts"].firstMatch
        XCTAssertTrue(accountsHeader.waitToExist(timeout: 12))
        XCTAssertEqual(accountsHeader.value as? String, "Collapsed")
        XCTAssertFalse(app.staticTexts["YouTube Channel"].exists)
        accountsHeader.tap()
        XCTAssertTrue(app.staticTexts["YouTube Channel"].waitToExist(timeout: 6))
        let profilesHeader = app.buttons["connections-section-profiles"].firstMatch
        profilesHeader.tap()
        let guavasToggle = app.buttons["profile-toggle-guavas"].firstMatch
        XCTAssertTrue(guavasToggle.waitToExist(timeout: 6))
        guavasToggle.tap()
        XCTAssertTrue(app.staticTexts["Team Slack"].waitToExist(timeout: 6))
        screenshot("20-build6-connections")
    }

    @MainActor
    func testBuild6VaultOpenRevealAndBack() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-vault-b6", "--area-vault"]
        app.launch()
        let item = app.buttons["vault-item-v-github"].firstMatch
        XCTAssertTrue(item.waitToExist(timeout: 12))
        item.tap()
        XCTAssertTrue(app.buttons["vault-attach-chat"].waitToExist(timeout: 8))
        let reveal = app.buttons["vault-reveal-password"].firstMatch
        XCTAssertTrue(reveal.waitToExist(timeout: 6))
        reveal.tap()
        XCTAssertTrue(app.staticTexts["ghp_FixtureDemo9xK2mP7q"].waitToExist(timeout: 6))
        screenshot("21-build6-vault-detail")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Vault"].waitToExist(timeout: 6))
    }

    @MainActor
    func testBuild6MultiFileShareHandoff() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-share-multi"]
        app.launch()
        XCTAssertTrue(app.buttons["Remove Brief-1.pdf"].waitToExist(timeout: 12))
        XCTAssertTrue(app.buttons["Remove Brief-2.pdf"].waitToExist(timeout: 6))
        screenshot("22-build6-share-multi")
    }

    @MainActor
    func testManualServerInspectTLS() {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.staticTexts["Meet Agent"].waitToExist(timeout: 10))
        app.segmentedControls.buttons["Short code"].firstMatch.tap()
        let codeField = app.textFields["pair-code"].firstMatch
        XCTAssertTrue(codeField.waitToExist(timeout: 6))
        if !codeField.isHittable { app.swipeUp() }
        codeField.tap()
        if !app.keyboards.firstMatch.waitToExist(timeout: 2) {
            codeField.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        }
        codeField.typeText("ABCD-2345")
        app.buttons["Link device"].tap()
        XCTAssertTrue(app.staticTexts["Verify the node"].waitToExist(timeout: 12))
        XCTAssertTrue(app.staticTexts["032D 291D 5B6E 0DF9"].waitToExist(timeout: 5))
        screenshot("23-build7-live-tls-verify")
    }

    @MainActor
    func testBuild9LiveCallStatus() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-home-b6", "--area-home", "--preview-call-b6"]
        app.launch()
        let status = app.staticTexts["call-status"].firstMatch
        XCTAssertTrue(status.waitToExist(timeout: 12))
        XCTAssertTrue(status.label.contains("Listening"))
        screenshot("24-build9-live-call")
    }

    @MainActor
    func testBuild9OptimisticSendAndRetry() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-optimistic-b9"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["outgoing-attachment-Launch-Hero.png"].firstMatch.waitToExist(timeout: 12))
        let retry = app.buttons["retry-outgoing-opt-failed"].firstMatch
        XCTAssertTrue(retry.waitToExist(timeout: 8))
        screenshot("25-build9-optimistic-send")
        retry.tap()
        XCTAssertTrue(app.staticTexts["And send the final notes to Ben."].waitToExist(timeout: 8))
        // Composer stays ready immediately while uploads are still in flight.
        let input = app.textViews["chat-input"]
        XCTAssertTrue(input.waitToExist(timeout: 5))
        input.tap()
        input.typeText("Next message straight away")
        app.buttons["Send message"].tap()
        XCTAssertTrue(app.staticTexts["Next message straight away"].waitToExist(timeout: 8))
    }

    @MainActor
    func testGiveToAHelperAndSendToAnotherChat() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-send-chat"]
        app.launch()
        let chip = app.buttons["give-chip"]
        XCTAssertTrue(chip.waitToExist(timeout: 12))
        XCTAssertEqual(chip.label, "Give to a helper")
        screenshot("40-give-chip")
        // No default: the list of his models, and one tap on one of them gives it.
        chip.tap()
        let alpha = app.buttons["give-Alpha 2"]
        XCTAssertTrue(alpha.waitToExist(timeout: 6))
        XCTAssertFalse(app.buttons["give-Gamma"].isEnabled)
        XCTAssertLessThan(app.buttons["give-Beta mini"].frame.minY, alpha.frame.minY)
        screenshot("41-give-list")
        alpha.tap()
        let answer = app.descendants(matching: .any)["helper-answer"].firstMatch
        XCTAssertTrue(answer.waitToExist(timeout: 6))
        XCTAssertEqual(app.buttons.matching(identifier: "give-line").count, 1)
        XCTAssertFalse(chip.exists)
        screenshot("42-give-answer")
        // Any earlier message of his, from its long-press menu: a helper first, another chat under it.
        let quote = app.staticTexts["Check the totals in this quote."]
        XCTAssertTrue(quote.waitToExist(timeout: 5))
        quote.press(forDuration: 1.1)
        let other = app.buttons["Send to another chat"]
        XCTAssertTrue(other.waitToExist(timeout: 6))
        XCTAssertLessThan(app.buttons["Give to a helper"].firstMatch.frame.minY, other.frame.minY)
        screenshot("43-give-menu")
        other.tap()
        let studio = app.buttons["send-to-Studio launch"]
        XCTAssertTrue(studio.waitToExist(timeout: 6))
        XCTAssertTrue(app.buttons["send-to-Ideas"].label.contains("Beta Mini"))
        XCTAssertLessThan(app.buttons["send-to-Ideas"].frame.minY, studio.frame.minY)
        screenshot("44-send-sheet")
        studio.tap()
        let sent = app.buttons.matching(identifier: "sent-to-line").matching(NSPredicate(format: "label == %@", "Sent to Studio launch")).firstMatch
        XCTAssertTrue(sent.waitToExist(timeout: 6))
        // The light pass is close to its time limit: the rest runs in the dark one.
        guard XCUIDevice.shared.appearance == .dark else { return }
        sent.tap()
        XCTAssertTrue(app.navigationBars["Studio launch"].waitToExist(timeout: 6))
        app.navigationBars["Studio launch"].buttons["Done"].tap()
        // His words back to that helper.
        let reply = app.buttons["helper-reply"].firstMatch
        XCTAssertTrue(reply.waitToExist(timeout: 6))
        reply.tap()
        let box = app.descendants(matching: .any)["helper-reply-box"].firstMatch
        XCTAssertTrue(box.waitToExist(timeout: 6))
        box.tap()
        box.typeText("And over two years")
        app.buttons["helper-reply-send"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["And over two years"].waitToExist(timeout: 6))
        screenshot("45-give-reply")
        app.terminate()

        // With a default, offline, at the largest ordinary reading size: two quick taps give it once, and it waits.
        app.launchArguments += ["--give-default", "--send-offline", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        app.launch()
        XCTAssertTrue(chip.waitToExist(timeout: 12))
        XCTAssertEqual(chip.label, "Give to a helper · Alpha 2")
        screenshot("46-give-default-large-text")
        app.buttons["give-change"].tap()
        XCTAssertTrue(alpha.waitToExist(timeout: 6))
        XCTAssertTrue(app.buttons["default-Alpha 2"].label.contains("is the default"))
        screenshot("47-give-default-list")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.12)).tap()
        XCTAssertTrue(chip.waitToExist(timeout: 6))
        chip.doubleTap()
        let waiting = app.buttons.matching(identifier: "give-line")
        XCTAssertTrue(waiting.matching(NSPredicate(format: "label == %@", "Waiting to give it to Work account · Alpha 2")).firstMatch.waitToExist(timeout: 6))
        XCTAssertEqual(waiting.count, 1)
        screenshot("48-give-offline")
        app.terminate()

        // Settings: the default is picked in a sheet that slides up, and kept.
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-send-chat", "--area-settings"]
        app.launch()
        let setting = app.buttons["settings-give-default"]
        for _ in 0..<6 where !(setting.exists && setting.isHittable) { app.swipeUp() }
        XCTAssertTrue(setting.waitToExist(timeout: 6))
        setting.tap()
        let pick = app.buttons["settle-Alpha 2"]
        XCTAssertTrue(pick.waitToExist(timeout: 6))
        XCTAssertFalse(app.buttons["settle-Gamma"].isEnabled)
        screenshot("49-give-default-sheet")
        pick.tap()
        XCTAssertTrue(setting.waitToExist(timeout: 6))
        XCTAssertTrue(setting.label.contains("Alpha 2"))
    }

    @MainActor
    func testRound2ParityRows() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-parity-r2"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["helper-chat-row"].firstMatch.waitToExist(timeout: 12))
        XCTAssertTrue(app.descendants(matching: .any)["mention-sent"].firstMatch.waitToExist(timeout: 6))
        XCTAssertTrue(app.descendants(matching: .any)["card-chat-row"].firstMatch.waitToExist(timeout: 6))
        screenshot("30-round2-rows")
        XCTAssertTrue(app.descendants(matching: .any)["connect-app-card"].firstMatch.waitToExist(timeout: 6))
        app.swipeUp()
        screenshot("31-round2-connect-vault")
        let helper = app.descendants(matching: .any)["helper-chat-row"].firstMatch
        if !helper.isHittable { app.swipeDown(); app.swipeDown() }
        helper.tap()
        XCTAssertTrue(app.descendants(matching: .any)["helper-detail"].firstMatch.waitToExist(timeout: 6))
        screenshot("32-round2-helper-sheet")
    }

    @MainActor
    func testRound2LiveCallFeed() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-home-b6", "--area-home", "--preview-call-b6"]
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["call-agent-feed"].firstMatch.waitToExist(timeout: 12))
        screenshot("33-round2-call-feed")
        let chip = app.descendants(matching: .any)["call-agent-fa"].firstMatch
        XCTAssertTrue(chip.waitToExist(timeout: 6))
        chip.tap()
        XCTAssertTrue(app.descendants(matching: .any)["helper-detail"].firstMatch.waitToExist(timeout: 6))
        screenshot("34-round2-call-agent-sheet")
    }

    @MainActor
    func testBuild9MarkdownCodeBlocksAndCopy() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-markdown-b9"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Build 9 Ready"].waitToExist(timeout: 12))
        XCTAssertTrue(app.staticTexts["swift"].waitToExist(timeout: 5))
        let copyCode = app.buttons["copy-code-block"].firstMatch
        XCTAssertTrue(copyCode.waitToExist(timeout: 6))
        screenshot("26-build9-markdown-code")
        copyCode.tap()
        XCTAssertTrue(app.buttons["Copied code"].waitToExist(timeout: 5))
        let copyDraft = app.buttons["copy-draft-card"].firstMatch
        XCTAssertTrue(copyDraft.waitToExist(timeout: 5))
        copyDraft.tap()
        XCTAssertTrue(app.buttons["Copied"].waitToExist(timeout: 5))
    }

    @MainActor
    func testBuild11QuickLaunchGuideAndSnippetPreview() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--area-automation"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Quick launch setup"].waitToExist(timeout: 12))
        XCTAssertTrue(app.staticTexts["Open iPhone Settings"].waitToExist(timeout: 6))
        XCTAssertTrue(app.staticTexts["Pick Ask Hina under Shortcuts"].waitToExist(timeout: 6))
        screenshot("27-build11-quick-launch")

        let preview = app.buttons["quick-launch-preview-snippet"].firstMatch
        if !preview.isHittable { app.swipeUp() }
        XCTAssertTrue(preview.waitToExist(timeout: 6))
        preview.tap()
        XCTAssertTrue(app.staticTexts["assist-snippet-reply"].waitToExist(timeout: 8))
        XCTAssertTrue(app.buttons["Reply"].firstMatch.waitToExist(timeout: 5))
        XCTAssertTrue(app.buttons["Open in app"].firstMatch.waitToExist(timeout: 5))
        screenshot("28-build11-assist-snippet")
    }

    @MainActor
    func testBuild11LiveCallFloatAndShareScreen() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-home-b6", "--area-home", "--preview-call-b6"]
        app.launch()
        XCTAssertTrue(app.staticTexts["call-status"].firstMatch.waitToExist(timeout: 12))
        XCTAssertTrue(app.buttons["call-float-pip"].firstMatch.waitToExist(timeout: 6))
        XCTAssertTrue(app.descendants(matching: .any)["share-screen-button"].firstMatch.waitToExist(timeout: 6))
        screenshot("29-build11-live-call-float-share")
    }

    private func screenshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor
    func testBackgroundFoldOnlyWithUpdates() {
        let none = XCUIApplication()
        none.launchArguments = ["--ui-fixture", "--preview-bg-none"]
        none.launch()
        XCTAssertTrue(none.staticTexts["Booked. The venue confirmed the 10am slot."].waitToExist(timeout: 12))
        XCTAssertFalse(none.buttons["background-fold"].exists)
        none.terminate()

        let two = XCUIApplication()
        two.launchArguments = ["--ui-fixture", "--preview-bg-two"]
        two.launch()
        XCTAssertTrue(two.staticTexts["Booked. The venue confirmed the 10am slot."].waitToExist(timeout: 12))
        XCTAssertFalse(two.buttons["background-fold"].exists)
        XCTAssertFalse(two.staticTexts["[Helper #5] Calendar hold placed for 10am."].exists)
        two.terminate()

        let open = XCUIApplication()
        open.launchArguments = ["--ui-fixture", "--preview-bg-open"]
        open.launch()
        XCTAssertTrue(open.staticTexts["[Helper #5] Calendar hold placed for 10am."].waitToExist(timeout: 12))
        XCTAssertFalse(open.buttons["background-fold"].exists)
    }

    @MainActor
    func testChatLinksAreTappableAndWrap() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--preview-links"]
        app.launch()
        XCTAssertTrue(app.links.matching(NSPredicate(format: "label CONTAINS %@", "the release notes")).firstMatch.waitToExist(timeout: 12))
        XCTAssertGreaterThanOrEqual(app.links.matching(NSPredicate(format: "label CONTAINS %@", "testflight.apple.com")).count, 2)
        screenshot("links")
    }

    @MainActor
    func testChatParityVaultReportHidesCompletedActivity() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-parity"]
        app.launch()
        let chip = app.buttons["vault-chip"].firstMatch
        XCTAssertTrue(chip.waitToExist(timeout: 14))
        XCTAssertFalse(app.buttons["activity-fold"].firstMatch.exists)
        XCTAssertTrue(app.buttons["report-card"].firstMatch.exists)
        screenshot("20-parity-chat")
        app.buttons["report-card"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Three tenders qualify for review."].firstMatch.waitToExist(timeout: 5))
        app.buttons["Done"].firstMatch.tap()
        XCTAssertTrue(chip.waitToExist(timeout: 5))
        chip.tap()
        XCTAssertTrue(app.staticTexts["vault-value"].waitToExist(timeout: 8) || app.otherElements["vault-value"].waitToExist(timeout: 2))
        screenshot("22-parity-vault-sheet")
    }

    /// A long paragraph with inline Vault chips must wrap inside the screen: nothing may run past the right edge.
    /// CI runs the suite in light and dark, so this covers both.
    @MainActor
    func testInlineVaultChipsNeverOverflowTheScreen() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6", "--preview-chip-overflow"]
        app.launch()
        let chips = app.buttons.matching(identifier: "vault-chip")
        XCTAssertTrue(chips.firstMatch.waitToExist(timeout: 14))
        XCTAssertGreaterThanOrEqual(chips.count, 2)
        let screen = app.windows.firstMatch.frame
        XCTAssertGreaterThan(screen.width, 300)
        let limit = screen.maxX + 0.5
        // Cells of the table and the code block sit inside their own horizontal scroll views by design.
        let scrolled: Set<String> = ["Item", "State", "Intake key in the private archive repository history", "Removed from the Vault, still in the repo"]
        // One accessibility snapshot answers every frame and label below. Each live XCUIElement query waits for
        // the simulator to idle, and the loop used to make three per element, which took this test ~40 s.
        guard let tree = try? app.snapshot() else {
            XCTFail("the chat screen should answer with an accessibility snapshot")
            return
        }
        func elements(_ node: XCUIElementSnapshot, of kind: XCUIElement.ElementType) -> [XCUIElementSnapshot] {
            var found: [XCUIElementSnapshot] = node.elementType == kind ? [node] : []
            for child in node.children { found += elements(child, of: kind) }
            return found
        }
        var checked = 0
        for kind in [XCUIElement.ElementType.staticText, .button, .link] {
            for element in elements(tree, of: kind) where !element.frame.isEmpty {
                let label = element.label
                if scrolled.contains(label) || label.hasPrefix("export KEY") { continue }
                let frame = element.frame
                if frame.minY < 0 || frame.minY > screen.height { continue }
                // Only elements of the chat column: the tab bar and header are asserted too, so none may pass the edge.
                XCTAssertGreaterThanOrEqual(frame.minX, screen.minX - 0.5, "\(kind) '\(label)' starts left of the screen")
                XCTAssertLessThanOrEqual(frame.maxX, limit, "\(kind) '\(label)' runs past the right edge: \(frame)")
                checked += 1
            }
        }
        XCTAssertGreaterThan(checked, 20, "the paragraph's words should be separate laid out elements")
        let chipNodes = elements(tree, of: .button).filter { $0.identifier == "vault-chip" }
        XCTAssertGreaterThanOrEqual(chipNodes.count, 2)
        let chip = chipNodes[0].frame
        XCTAssertLessThan(chip.height, 60, "a chip stays one line high")
        // The long chip label truncates inside the bubble instead of widening it.
        for node in chipNodes { XCTAssertLessThanOrEqual(node.frame.maxX, limit - 8) }
        // No blank gap: the chip sits within a couple of text lines of the words before it.
        if let before = elements(tree, of: .staticText).first(where: { $0.label == "real" }) {
            XCTAssertLessThan(abs(chip.minY - before.frame.minY), 140, "no big empty gap above the chip")
        }
        screenshot("40-chip-overflow")
    }

    @MainActor
    func testHelperDetailSheetOpensFromTray() {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-fixture", "--build6", "--preview-chat-b6"]
        app.launch()
        let bubble = app.buttons["running-bubble-p"].firstMatch
        XCTAssertTrue(bubble.waitToExist(timeout: 12))
        bubble.tap()
        let name = app.staticTexts["Venue research"]
        XCTAssertTrue(name.waitToExist(timeout: 6))
        name.tap()
        XCTAssertTrue(app.buttons["detail-stop"].waitToExist(timeout: 6))
        screenshot("23-helper-detail")
    }
}

private extension XCUIElement {
    /// Polls `exists` directly. `waitForExistence` runs through XCTNSPredicateExpectation, which checks once a
    /// second: that one-second poll cost a full second per wait on the loaded CI simulator even when the element
    /// was already on screen.
    func waitToExist(timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while !exists {
            if Date() >= deadline { return false }
            Thread.sleep(forTimeInterval: 0.12)
        }
        return true
    }
}
