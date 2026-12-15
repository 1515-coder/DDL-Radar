import XCTest

final class Navigation: XCTestCase {
    @MainActor func testLocalNavigation() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        let calendar = app.tabBars.buttons["日历"]
        XCTAssertTrue(calendar.waitForExistence(timeout: 8))
        calendar.tap()
        XCTAssertTrue(app.buttons["今天"].waitForExistence(timeout: 3))
        let calendarShot = XCTAttachment(screenshot: app.screenshot())
        calendarShot.name = "日历"
        calendarShot.lifetime = .keepAlways
        add(calendarShot)
        app.buttons["下个月"].firstMatch.tap()
        app.buttons["今天"].tap()
        app.tabBars.buttons["课程"].tap()
        XCTAssertTrue(app.searchFields.firstMatch.waitForExistence(timeout: 3))
        app.tabBars.buttons["待办"].tap()
        let settings = app.navigationBars.buttons["平台登录与同步"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 3))
        settings.tap()
        XCTAssertTrue(app.staticTexts["新版延河"].waitForExistence(timeout: 3))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "平台登录与同步"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
