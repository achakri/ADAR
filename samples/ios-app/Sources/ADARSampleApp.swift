import ADARSwiftUI
import SampleShared
import SwiftUI

/// One runtime per application session.
@MainActor
final class AppEnvironment {
    let runtime: ADARApplicationRuntime
    let bridge: ADARPlatformBridge
    let navigator: ADARNavigator

    init() {
        runtime = SampleRuntimeKt.createSampleRuntime()
        runtime.start()
        bridge = ADARPlatformBridge(runtime: runtime)
        navigator = ADARNavigator(bridge: bridge)
    }
}

@main
struct ADARSampleApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var environment = AppEnvironment()

    var body: some Scene {
        WindowGroup {
            ADARNavigationStack(navigator: environment.navigator) { entry in
                destination(entry)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active: environment.bridge.appLifecycle(state: .foreground)
            case .background: environment.bridge.appLifecycle(state: .background)
            default: break
            }
        }
    }

    @ViewBuilder
    private func destination(_ entry: ADAREntry) -> some View {
        let runtime = environment.runtime
        switch entry.destinationId {
        case SampleScreens.shared.home.screenId:
            ADARScreenHost({ .attach(SampleScreens.shared.home, runtime: runtime, instanceId: entry.instanceId) }) {
                HomeView(screen: $0)
            }
        case SampleScreens.shared.account.screenId:
            ADARScreenHost({ .attach(SampleScreens.shared.account, runtime: runtime, instanceId: entry.instanceId) }) {
                AccountView(screen: $0)
            }
        default:
            Text("Unknown destination")
        }
    }
}
