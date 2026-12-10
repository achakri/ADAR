// The only file that knows both ADARSwiftUI and the Kotlin framework.
import ADARSwiftUI
@preconcurrency import SampleShared

extension ADARScreen {
    /// Nil when the runtime no longer holds `instanceId`.
    static func attach<P: AnyObject>(
        _ definition: ScreenDefinition<P, State, Event>,
        runtime: ADARApplicationRuntime,
        instanceId: String
    ) -> ADARScreen<State, Event>? {
        guard let handle = definition.attachOrNull(runtime: runtime, instanceId: instanceId) else { return nil }
        return ADARScreen(
            initial: handle.currentState,
            watch: { onState, onEffect in
                // Kotlin delivers both callbacks on the main thread.
                let subscription = handle.watch(
                    onState: { state in
                        nonisolated(unsafe) let value = state
                        MainActor.assumeIsolated { onState(value) }
                    },
                    onEffect: { effect in
                        nonisolated(unsafe) let value = effect as AnyObject
                        MainActor.assumeIsolated { onEffect(value) }
                    }
                )
                return { subscription.close() }
            },
            send: { _ = handle.send(event: $0) },
            lifecycle: { handle.lifecycle(phase: $0 == .appear ? .appear : .disappear) }
        )
    }
}

extension ADARNavigator {
    convenience init(bridge: ADARPlatformBridge) {
        self.init(
            watch: { onBackStack in
                let subscription = bridge.watchApplication { state in
                    let entries = state.navigation.backStack.map {
                        ADAREntry(instanceId: $0.instanceId, destinationId: $0.destination.id)
                    }
                    MainActor.assumeIsolated { onBackStack(entries) }
                }
                return { subscription.close() }
            },
            popTo: { bridge.popTo(instanceId: $0) }
        )
    }
}
