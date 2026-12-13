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
    /// One-off interactions not yet handled. Consume them with `.adarEffects(_:perform:)`.
    @Published public private(set) var pendingEffects: [AnyObject] = []

    /// What a running agent loop is doing, or nil. Set it up with `observeAgentActivity(_:)`.
    @Published public private(set) var agentActivity: AnyObject?

    private let sendEvent: (Event) -> Void
    private let report: (ADARScreenPhase) -> Void
    private var subscription: Subscription?
    private var activitySubscription: Subscription?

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
        subscription = Subscription(watch(
            { [weak self] next in self?.state = next },
            { [weak self] effect in self?.enqueue(effect) }
        ))
    }

    /// Starts publishing the loop's progress as `agentActivity`. The closure is the runtime's
    /// `watchAgentActivity`; it returns how to stop. Calling this again replaces the first.
    public func observeAgentActivity(
        _ watch: (_ onActivity: @escaping @MainActor (AnyObject?) -> Void) -> (() -> Void)
    ) {
        activitySubscription = Subscription(watch { [weak self] activity in self?.agentActivity = activity })
    }

    private func enqueue(_ effect: AnyObject) {
        pendingEffects.append(effect)
        if pendingEffects.count > 16 { pendingEffects.removeFirst() }
    }

    /// Returns and clears the pending effects, so each is handled once.
    public func takeEffects() -> [AnyObject] {
        let taken = pendingEffects
        if !taken.isEmpty { pendingEffects = [] }
        return taken
    }

    public func send(_ event: Event) {
        sendEvent(event)
    }

    func lifecycle(_ phase: ADARScreenPhase) {
        report(phase)
    }
}

/// What a shown screen reports when the app's scene changes. SwiftUI sends no `onDisappear` when the
/// app is backgrounded, but Android stops the screen, so both report the same here.
func adarPhase(from old: ScenePhase, to new: ScenePhase) -> ADARScreenPhase? {
    if new == .background { return .disappear }
    // Returning passes through `.inactive`, so this fires once. A mere `.inactive` blip reports nothing.
    if old == .background { return .appear }
    return nil
}

private struct LifecycleReporter<State: AnyObject, Event: AnyObject>: ViewModifier {
    let screen: ADARScreen<State, Event>
    @Environment(\.scenePhase) private var scenePhase
    @SwiftUI.State private var isShown = false

    func body(content: Content) -> some View {
        content
            .onAppear {
                isShown = true
                screen.lifecycle(.appear)
            }
            .onDisappear {
                isShown = false
                screen.lifecycle(.disappear)
            }
            .onChange(of: scenePhase) { old, new in
                if isShown, let phase = adarPhase(from: old, to: new) { screen.lifecycle(phase) }
            }
    }
}

public extension View {
    /// Reports appearance to the runtime, including leaving and returning to the foreground.
    func adarLifecycle<State, Event>(_ screen: ADARScreen<State, Event>) -> some View {
        modifier(LifecycleReporter(screen: screen))
    }
}

public extension View {
    /// Handles a screen's effects while the view is shown. Effects raised meanwhile wait.
    func adarEffects<State, Event>(
        _ screen: ADARScreen<State, Event>,
        perform: @escaping @MainActor (AnyObject) -> Void
    ) -> some View {
        onReceive(screen.$pendingEffects) { pending in
            guard !pending.isEmpty else { return }
            // `@Published` fires before the value is stored, so take it on the next turn.
            Task { @MainActor in screen.takeEffects().forEach(perform) }
        }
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
