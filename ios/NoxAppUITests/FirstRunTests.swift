import XCTest

/// The first run against the real NOX server (handoff 13.4): server → new account → chat with oneself → send → the
/// bubble is visible above the keyboard → back to the list → open the conversation again. One screenshot per step.
/// Runs only when the runner has `NOX_SERVER` (xcodebuild passes `TEST_RUNNER_NOX_SERVER=http://127.0.0.1:5080`).
final class FirstRunTests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        guard ProcessInfo.processInfo.environment["NOX_SERVER"] != nil else {
            throw XCTSkip("NOX_SERVER is not set: the first run needs a NOX server.")
        }
    }

    @MainActor
    private func shot(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// The editable element with `identifier`: the identifier of a NOX field is also on its label and icon, so the
    /// text field itself is looked up by type.
    @MainActor
    private func field(_ identifier: String) -> XCUIElement {
        for query in [app.textFields, app.secureTextFields, app.textViews] {
            let element = query[identifier].firstMatch
            if element.exists { return element }
        }
        let any = app.textFields[identifier].firstMatch
        _ = any.waitForExistence(timeout: 10)
        if any.exists { return any }
        let secure = app.secureTextFields[identifier].firstMatch
        if secure.waitForExistence(timeout: 2) { return secure }
        return app.textViews[identifier].firstMatch
    }

    @MainActor
    private func type(_ text: String, into identifier: String) {
        let element = field(identifier)
        XCTAssertTrue(element.waitForExistence(timeout: 10), "\(identifier) not found")
        element.tap()
        element.typeText(text)
    }

    @MainActor
    private func tap(_ identifier: String, timeout: TimeInterval = 15) {
        let element = app.descendants(matching: .any)[identifier].firstMatch
        XCTAssertTrue(element.waitForExistence(timeout: timeout), "\(identifier) not found")
        let enabled = NSPredicate(format: "isEnabled == true")
        expectation(for: enabled, evaluatedWith: element)
        waitForExpectations(timeout: timeout)
        element.tap()
    }

    @MainActor
    func testFirstRun() throws {
        let server = ProcessInfo.processInfo.environment["NOX_SERVER"]!
        let username = "ios" + String(UUID().uuidString.prefix(8)).lowercased()
        let password = "Notte-di-luna-77!"
        app = XCUIApplication()
        app.launchArguments = ["--ui-test-reset"]
        app.launch()
        shot("01-first-launch")

        type(server, into: "server")
        shot("02-server")
        tap("connect")

        type(username, into: "username")
        tap("continue")

        type(password, into: "newPassword")
        type(password, into: "confirmPassword")
        shot("03-register")
        tap("register", timeout: 10)

        // Registration and the first sign-in (Argon2id, keys, prekeys) take a few seconds.
        tap("newChat", timeout: 60)
        shot("04-chat-list")
        tap("yourDevices")

        XCTAssertTrue(app.descendants(matching: .any)["composer"].firstMatch.waitForExistence(timeout: 20))
        let composer = field("composer")
        composer.tap()
        composer.typeText("Prima nota da iPhone: la bolla resta sopra la tastiera")
        tap("send")

        let bubble = app.descendants(matching: .any)["bubble"].firstMatch
        XCTAssertTrue(bubble.waitForExistence(timeout: 20))
        let keyboard = app.keyboards.firstMatch
        if keyboard.waitForExistence(timeout: 3) {
            XCTAssertLessThanOrEqual(bubble.frame.maxY, keyboard.frame.minY,
                                     "the last bubble is hidden by the keyboard")
            XCTAssertLessThanOrEqual(composer.frame.maxY, keyboard.frame.minY + 1,
                                     "the composer is hidden by the keyboard")
        }
        // On screen (isHittable is not used: it is false for a text whose centre is covered by the bubble's time).
        XCTAssertFalse(bubble.frame.isEmpty)
        XCTAssertTrue(app.windows.firstMatch.frame.contains(bubble.frame), "the bubble is off screen")
        shot("05-sent-above-keyboard")

        app.navigationBars.buttons.firstMatch.tap()
        let row = app.descendants(matching: .any)["row-\(username)"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        shot("06-back-to-list")

        row.tap()
        XCTAssertTrue(app.descendants(matching: .any)["bubble"].firstMatch.waitForExistence(timeout: 10))
        shot("07-reopened")
    }
}
