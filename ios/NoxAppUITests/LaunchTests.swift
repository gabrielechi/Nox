import XCTest

/// The app starts and shows its first screen. The full first run against the real server (handoff, 13.4) comes in
/// step 5.
final class LaunchTests: XCTestCase {
    @MainActor
    func testLaunches() throws {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.staticTexts["NOX"].waitForExistence(timeout: 10))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "00-launch"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
