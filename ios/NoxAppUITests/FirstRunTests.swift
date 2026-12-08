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

    @MainActor
    private func type(_ text: String, into identifier: String) {
        let field = app.descendants(matching: .any)[identifier].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10), "\(identifier) not found")
        field.tap()
        field.typeText(text)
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

        let composer = app.descendants(matching: .any)["composer"].firstMatch
        XCTAssertTrue(composer.waitForExistence(timeout: 20))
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
        XCTAssertTrue(bubble.isHittable)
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
