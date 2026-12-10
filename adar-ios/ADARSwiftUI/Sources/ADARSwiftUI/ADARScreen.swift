import Combine
import SwiftUI

public enum ADARScreenPhase: Sendable {
    case appear, disappear
}

/// Ends a runtime subscription when its owner goes away. The stop closure must be thread-safe.
final class Subscription: @unchecked Sendable {
    private let stop: () -> Void
    init(_ stop: @escaping () -> Void) { self.stop = stop }
    deinit { stop() }
}

/// Observable projection of one runtime screen. Views read `state` and `send` events.
@MainActor
public final class ADARScreen<State: AnyObject, Event: AnyObject>: ObservableObject {
    @Published public private(set) var state: State
    /// One-off interactions. Single consumer.
    public let effects: AsyncStream<AnyObject>

    private let sendEvent: (Event) -> Void
    private let report: (ADARScreenPhase) -> Void
    private var subscription: Subscription?

    public init(
        initial: State,
        watch: (_ onState: @escaping @MainActor (State) -> Void,
                _ onEffect: @escaping @MainActor (AnyObject) -> Void) -> (() -> Void),
        send: @escaping (Event) -> Void,
        lifecycle: @escaping (ADARScreenPhase) -> Void
    ) {
        state = initial
        sendEvent = send
        report = lifecycle
        let (stream, continuation) = AsyncStream<AnyObject>.makeStream(bufferingPolicy: .bufferingNewest(16))
        effects = stream
        subscription = Subscription(watch(
            { [weak self] next in self?.state = next },
            { effect in
                nonisolated(unsafe) let value = effect
                continuation.yield(value)
            }
        ))
    }

    public func send(_ event: Event) {
        sendEvent(event)
    }

    func lifecycle(_ phase: ADARScreenPhase) {
        report(phase)
    }
}

public extension View {
    /// Reports appearance to the runtime.
    func adarLifecycle<State, Event>(_ screen: ADARScreen<State, Event>) -> some View {
        onAppear { screen.lifecycle(.appear) }
            .onDisappear { screen.lifecycle(.disappear) }
    }
}

/// Attaches a screen once per view identity and wires its lifecycle.
/// `make` returns nil when the instance was already disposed, in which case nothing is drawn.
public struct ADARScreenHost<State: AnyObject, Event: AnyObject, Content: View>: View {
    @StateObject private var holder: Holder
    private let content: (ADARScreen<State, Event>) -> Content

    @MainActor
    final class Holder: ObservableObject {
        let screen: ADARScreen<State, Event>?
        init(_ screen: ADARScreen<State, Event>?) { self.screen = screen }
    }

    public init(
        _ make: @escaping @MainActor () -> ADARScreen<State, Event>?,
        @ViewBuilder content: @escaping (ADARScreen<State, Event>) -> Content
    ) {
        _holder = StateObject(wrappedValue: Holder(make()))
        self.content = content
    }

    public var body: some View {
        if let screen = holder.screen {
            content(screen).adarLifecycle(screen)
        }
    }
}
