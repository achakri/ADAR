import ADARNativeInference
import XCTest

@MainActor
final class SampleFlowUITests: XCTestCase {
    func testSignInBrowsePayAskAndSignOut() {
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
        // The third entry arrives only if the stream keeps delivering.
        XCTAssertTrue(app.staticTexts["Direct debit"].waitForExistence(timeout: 10))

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

        // The assistant: a proposal that loads data, one that navigates, and one it cannot handle.
        let assistant = app.buttons["Assistant"]
        XCTAssertTrue(assistant.waitForExistence(timeout: 10))
        assistant.tap()
        ask(app, "show my transactions")
        XCTAssertTrue(app.staticTexts["Here are your latest transactions"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Coffee  -3.50 EUR"].exists)
        ask(app, "open savings")
        XCTAssertTrue(app.navigationBars["Savings"].waitForExistence(timeout: 10))
        back(app)
        ask(app, "sing a song")
        XCTAssertTrue(app.staticTexts["reply"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["reply"].label.hasPrefix("I could not do that"))
        back(app)

        let signOut = app.buttons["Sign out"]
        XCTAssertTrue(signOut.waitForExistence(timeout: 10))
        signOut.tap()
        XCTAssertTrue(signIn.waitForExistence(timeout: 10))
    }

    /// Runs the real on-device model through the whole stack. The phrase is one it handles reliably.
    func testTheDeviceModelAnswersThroughTheRuntime() throws {
        try XCTSkipUnless(ADARFoundationModel().isAvailable, "No on-device model here")
        let app = XCUIApplication()
        app.launchArguments = ["-signedIn", "YES", "-deviceModel", "YES"]
        app.launch()
        let assistant = app.buttons["Assistant"]
        XCTAssertTrue(assistant.waitForExistence(timeout: 10))
        assistant.tap()
        ask(app, "show my transactions")
        XCTAssertTrue(app.staticTexts["Coffee  -3.50 EUR"].waitForExistence(timeout: 60))
    }

    /// Needs `./gradlew :samples:backend-stub:run` on this Mac; skipped without it.
    func testAQuestionOnlyTheBackendUnderstandsIsAnswered() async throws {
        var probe = URLRequest(url: URL(string: "http://127.0.0.1:8787/inference")!, timeoutInterval: 2)
        probe.httpMethod = "POST"
        let running = (try? await URLSession.shared.data(for: probe)) != nil
        try XCTSkipUnless(running, "Backend stub is not running")
        let app = XCUIApplication()
        app.launchArguments = ["-signedIn", "YES", "-cloudStub", "YES"]
        app.launch()
        let assistant = app.buttons["Assistant"]
        XCTAssertTrue(assistant.waitForExistence(timeout: 10))
        assistant.tap()
        // No keyword rule knows this phrase, so an answer can only have come from the backend.
        ask(app, "where did my money go")
        XCTAssertTrue(app.staticTexts["Coffee  -3.50 EUR"].waitForExistence(timeout: 20))
    }

    func testALiveSourceWrittenInSwiftFeedsTheScreen() {
        let app = XCUIApplication()
        app.launchArguments = ["-signedIn", "YES", "-swiftActivity", "YES"]
        app.launch()
        let account = app.buttons["account-acc-1"]
        XCTAssertTrue(account.waitForExistence(timeout: 10))
        account.tap()
        XCTAssertTrue(app.staticTexts["From Swift 3"].waitForExistence(timeout: 10))
        // Leaving the screen closes the source; coming back opens a new one.
        back(app)
        account.tap()
        XCTAssertTrue(app.staticTexts["From Swift 3"].waitForExistence(timeout: 10))
    }

    private func ask(_ app: XCUIApplication, _ question: String) {
        let field = app.textFields["question"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        let current = field.value as? String ?? ""
        if current != "Ask" {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
        }
        field.typeText(question)
        app.buttons["ask"].tap()
    }

    private func back(_ app: XCUIApplication) {
        app.navigationBars.buttons.element(boundBy: 0).tap()
    }
}
