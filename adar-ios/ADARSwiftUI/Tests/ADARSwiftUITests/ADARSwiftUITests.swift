import XCTest
import SwiftUI
@testable import ADARSwiftUI

private final class Value {
    let number: Int
    init(_ number: Int) { self.number = number }
}

@MainActor
final class ADARSwiftUITests: XCTestCase {
    func testScreenPublishesStateAndStopsWhenReleased() {
        var push: (@MainActor (Value) -> Void)?
        var sent: [Int] = []
        nonisolated(unsafe) var stopped = false
        var screen: ADARScreen<Value, Value>? = ADARScreen(
            initial: Value(0),
            watch: { onState, _ in
                push = onState
                return { stopped = true }
            },
            send: { sent.append($0.number) },
            lifecycle: { _ in }
        )
        push?(Value(1))
        screen?.send(Value(7))
        XCTAssertEqual(screen?.state.number, 1)
        XCTAssertEqual(sent, [7])
        XCTAssertFalse(stopped)
        screen = nil
        XCTAssertTrue(stopped)
    }

    func testAgentProgressIsPublishedAndStopsWhenReleased() {
        var push: (@MainActor (AnyObject?) -> Void)?
        nonisolated(unsafe) var stopped = false
        var screen: ADARScreen<Value, Value>? = ADARScreen(
            initial: Value(0), watch: { _, _ in {} }, send: { _ in }, lifecycle: { _ in }
        )
        XCTAssertNil(screen?.agentActivity)
        screen?.observeAgentActivity { onActivity in
            push = onActivity
            return { stopped = true }
        }
        push?(Value(3))
        XCTAssertEqual((screen?.agentActivity as? Value)?.number, 3)
        push?(nil)
        XCTAssertNil(screen?.agentActivity)
        XCTAssertFalse(stopped)
        screen = nil
        XCTAssertTrue(stopped)
    }

    func testEffectsAreQueuedUntilTakenAndTakenOnce() {
        var emit: (@MainActor (AnyObject) -> Void)?
        let screen = ADARScreen<Value, Value>(
            initial: Value(0),
            watch: { _, onEffect in
                emit = onEffect
                return {}
            },
            send: { _ in },
            lifecycle: { _ in }
        )
        for number in 0..<20 { emit?(Value(number)) }
        XCTAssertEqual(screen.takeEffects().compactMap { ($0 as? Value)?.number }, Array(4..<20))
        XCTAssertTrue(screen.takeEffects().isEmpty)
    }

    private let home = ADAREntry(instanceId: "1", destinationId: "home")
    private let a = ADAREntry(instanceId: "2", destinationId: "a")
    private let b = ADAREntry(instanceId: "3", destinationId: "b")

    private func makeNavigator(popped: @escaping (String) -> Void) -> (ADARNavigator, @MainActor ([ADAREntry]) -> Void) {
        var publish: (@MainActor ([ADAREntry]) -> Void)!
        let navigator = ADARNavigator(
            watch: { onBackStack in
                publish = onBackStack
                return {}
            },
            popTo: popped
        )
        return (navigator, publish)
    }

    func testBackStackSplitsIntoRootAndPath() {
        let (navigator, publish) = makeNavigator { _ in }
        publish([home, a, b])
        XCTAssertEqual(navigator.root, home)
        XCTAssertEqual(navigator.path, [a, b])
    }

    func testShorterPathPopsToTheLastKeptEntry() {
        var popped: [String] = []
        let (navigator, publish) = makeNavigator { popped.append($0) }
        publish([home, a, b])
        navigator.userChangedPath([a])
        navigator.userChangedPath([])
        XCTAssertEqual(popped, ["2", "1"])
    }

    func testPushesFromTheViewAreIgnored() {
        var popped: [String] = []
        let (navigator, publish) = makeNavigator { popped.append($0) }
        publish([home, a])
        navigator.userChangedPath([a, b])
        navigator.userChangedPath([b])
        XCTAssertEqual(navigator.path, [a])
        XCTAssertTrue(popped.isEmpty)
    }

    func testBackgroundAndReturnAreReportedOnce() {
        // The order SwiftUI goes through when the user leaves the app and comes back.
        XCTAssertNil(adarPhase(from: .active, to: .inactive))
        XCTAssertEqual(adarPhase(from: .inactive, to: .background), .disappear)
        XCTAssertEqual(adarPhase(from: .background, to: .inactive), .appear)
        XCTAssertNil(adarPhase(from: .inactive, to: .active))
    }
}
