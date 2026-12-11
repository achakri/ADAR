import XCTest

/// Frame hitches while scrolling a changing list. Meaningful only on a phone, in a release build:
/// run the ADARScroll scheme. Skipped everywhere else.
@MainActor
final class ScrollPerformanceTests: XCTestCase {
    func testScrollingThroughADAR() throws {
        try measureScrolling("adar")
    }

    func testScrollingThroughADARConverted() throws {
        try measureScrolling("converted")
    }

    func testScrollingThroughADARIndexed() throws {
        try measureScrolling("indexed")
    }

    func testScrollingThroughADARDetached() throws {
        try measureScrolling("detached")
    }

    func testScrollingInPlainSwiftUI() throws {
        try measureScrolling("plain")
    }

    private func measureScrolling(_ mode: String) throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["ADAR_SCROLL"] == "1", "Run the ADARScroll scheme")
        let app = XCUIApplication()
        app.launchArguments = ["-scrollBenchmark", mode]
        app.launch()
        let list = app.collectionViews.firstMatch
        XCTAssertTrue(list.waitForExistence(timeout: 20))
        let options = XCTMeasureOptions()
        options.iterationCount = 10
        options.invocationOptions = [.manuallyStop]
        measure(metrics: [XCTOSSignpostMetric.scrollingAndDecelerationMetric], options: options) {
            for _ in 0..<3 { list.swipeUp(velocity: .fast) }
            stopMeasuring()
            for _ in 0..<3 { list.swipeDown(velocity: .fast) }
        }
    }
}
