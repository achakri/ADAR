import XCTest

@MainActor
final class SampleFlowUITests: XCTestCase {
    func testSignInBrowsePayAndSignOut() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-signedIn", "NO"]
        app.launch()

        let signIn = app.buttons["Sign in"]
        XCTAssertTrue(signIn.waitForExistence(timeout: 20))
        signIn.tap()

        let everyday = app.buttons["account-acc-1"]
        XCTAssertTrue(everyday.waitForExistence(timeout: 10))
        everyday.tap()
        XCTAssertTrue(app.staticTexts["1250.50 EUR"].waitForExistence(timeout: 10))
        app.buttons["Refresh"].tap()
        XCTAssertTrue(app.staticTexts["1250.51 EUR"].waitForExistence(timeout: 10))

        back(app)
        XCTAssertTrue(everyday.waitForExistence(timeout: 10))
        XCTAssertFalse(app.activityIndicators["loading"].exists)
        app.buttons["account-acc-error"].tap()
        XCTAssertTrue(app.staticTexts["error"].waitForExistence(timeout: 10))
        back(app)

        // Declining the confirmation sends nothing; confirming sends the payment.
        app.buttons["New payment"].tap()
        let amount = app.textFields["amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 10))
        amount.tap()
        amount.typeText("12.50")
        app.buttons["pay"].tap()
        let dialog = app.alerts["Confirm payment"]
        XCTAssertTrue(dialog.waitForExistence(timeout: 10))
        XCTAssertTrue(dialog.staticTexts["Pay 12.50 EUR"].exists)
        dialog.buttons["Cancel"].tap()
        XCTAssertTrue(app.staticTexts["Payment not sent"].waitForExistence(timeout: 10))
        app.buttons["pay"].tap()
        XCTAssertTrue(dialog.waitForExistence(timeout: 10))
        dialog.buttons["Confirm"].tap()
        XCTAssertTrue(app.staticTexts["Payment sent"].waitForExistence(timeout: 10))
        back(app)

        let signOut = app.buttons["Sign out"]
        XCTAssertTrue(signOut.waitForExistence(timeout: 10))
        signOut.tap()
        XCTAssertTrue(signIn.waitForExistence(timeout: 10))
    }

    private func back(_ app: XCUIApplication) {
        app.navigationBars.buttons.element(boundBy: 0).tap()
    }
}
