import XCTest

@MainActor
final class SampleFlowUITests: XCTestCase {
    func testBrowseRefreshAndGoBack() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()

        let everyday = app.buttons["account-acc-1"]
        XCTAssertTrue(everyday.waitForExistence(timeout: 20))
        everyday.tap()

        XCTAssertTrue(app.staticTexts["1250.50 EUR"].waitForExistence(timeout: 10))
        app.buttons["Refresh"].tap()
        XCTAssertTrue(app.staticTexts["1250.51 EUR"].waitForExistence(timeout: 10))

        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(everyday.waitForExistence(timeout: 10))
        XCTAssertFalse(app.activityIndicators["loading"].exists)

        app.buttons["account-acc-error"].tap()
        XCTAssertTrue(app.staticTexts["error"].waitForExistence(timeout: 10))
    }
}
