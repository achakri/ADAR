import Combine
import SwiftUI

public struct ADAREntry: Hashable, Sendable {
    public let instanceId: String
    public let destinationId: String

    public init(instanceId: String, destinationId: String) {
        self.instanceId = instanceId
        self.destinationId = destinationId
    }
}

/// Mirrors the runtime-owned back stack. The UI may only ask to go back.
@MainActor
public final class ADARNavigator: ObservableObject {
    @Published public private(set) var root: ADAREntry?
    @Published public private(set) var path: [ADAREntry] = []

    private let popTo: (String) -> Void
    private var subscription: Subscription?

    public init(
        watch: (_ onBackStack: @escaping @MainActor ([ADAREntry]) -> Void) -> (() -> Void),
        popTo: @escaping (_ instanceId: String) -> Void
    ) {
        self.popTo = popTo
        subscription = Subscription(watch { [weak self] stack in self?.apply(stack) })
    }

    /// Called by the NavigationStack binding. Only a shorter prefix of the current path (a back
    /// gesture or button) is honoured; pushes originate in the runtime.
    public func userChangedPath(_ newPath: [ADAREntry]) {
        guard newPath.count < path.count, Array(path.prefix(newPath.count)) == newPath,
              let target = newPath.last ?? root
        else {
            objectWillChange.send()
            return
        }
        path = newPath
        popTo(target.instanceId)
    }

    private func apply(_ stack: [ADAREntry]) {
        if root != stack.first { root = stack.first }
        let rest = Array(stack.dropFirst())
        if path != rest { path = rest }
    }
}

public struct ADARNavigationStack<Content: View>: View {
    @ObservedObject private var navigator: ADARNavigator
    private let content: (ADAREntry) -> Content

    public init(navigator: ADARNavigator, @ViewBuilder content: @escaping (ADAREntry) -> Content) {
        self.navigator = navigator
        self.content = content
    }

    public var body: some View {
        NavigationStack(path: Binding(get: { navigator.path }, set: { navigator.userChangedPath($0) })) {
            if let root = navigator.root {
                content(root)
                    .id(root.instanceId)
                    .navigationDestination(for: ADAREntry.self) { entry in
                        content(entry).id(entry.instanceId)
                    }
            }
        }
    }
}
