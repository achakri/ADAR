import ADARSwiftUI
import Network
import SampleShared
import SwiftUI

/// One runtime per application session.
@MainActor
final class AppEnvironment {
    let runtime: ADARApplicationRuntime
    let bridge: ADARPlatformBridge
    let navigator: ADARNavigator
    private let network = NWPathMonitor()

    init(restoredState: String?) {
        // Stands in for the real auth layer persisting its own session.
        let signedIn = UserDefaults.standard.bool(forKey: "signedIn")
        runtime = SampleRuntimeKt.createSampleRuntime(
            signedIn: signedIn, restoredState: restoredState, engine: DeviceModelEngine.ifRequested(),
            backendUrl: Self.stubURL(), activity: SwiftActivitySource.ifRequested()
        )
        runtime.start()
        bridge = ADARPlatformBridge(runtime: runtime)
        navigator = ADARNavigator(bridge: bridge)
        _ = bridge.watchApplication { state in
            UserDefaults.standard.set(state.session is ADARSessionAuthenticated, forKey: "signedIn")
        }
        // The runtime routes on this; until it is told, it never uses the cloud.
        // The environment is main-actor bound, so it may cross into the handler; the bridge may not.
        network.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            Task { @MainActor in self?.bridge.connectivity(state: online ? .online : .offline) }
        }
        network.start(queue: .global(qos: .utility))
    }
}

extension AppEnvironment {
    /// Opt-in with `-cloudStub YES`, debug builds only. Reaches the Mac from the simulator, not from a phone.
    static func stubURL() -> String? {
        #if DEBUG
        UserDefaults.standard.bool(forKey: "cloudStub") ? "http://127.0.0.1:8787/inference" : nil
        #else
        nil
        #endif
    }
}

@main
struct ADARSampleApp: App {
    var body: some Scene {
        WindowGroup {
            if let mode = UserDefaults.standard.string(forKey: "scrollBenchmark") {
                ScrollBenchmarkView(mode: mode)
            } else if UserDefaults.standard.bool(forKey: "renderBenchmark") {
                RenderBenchmarkView()
            } else if UserDefaults.standard.bool(forKey: "benchmark") {
                BenchmarkView()
            } else {
                RootView()
            }
        }
    }
}

struct RootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @SceneStorage("adar.state") private var savedState: String?
    @State private var environment: AppEnvironment?

    var body: some View {
        Group {
            if let environment {
                ADARNavigationStack(navigator: environment.navigator) { entry in
                    destination(entry, environment)
                }
            } else {
                Color.clear
            }
        }
        .onAppear {
            if environment == nil { environment = AppEnvironment(restoredState: savedState) }
        }
        .onChange(of: scenePhase) { _, phase in
            guard let environment else { return }
            switch phase {
            case .active:
                environment.bridge.appLifecycle(state: .foreground)
            case .background:
                savedState = environment.bridge.saveState()
                environment.bridge.appLifecycle(state: .background)
            default:
                break
            }
        }
    }

    @ViewBuilder
    private func destination(_ entry: ADAREntry, _ environment: AppEnvironment) -> some View {
        let runtime = environment.runtime
        let id = entry.instanceId
        let screens = SampleScreens.shared
        switch entry.destinationId {
        case screens.login.screenId:
            ADARScreenHost({ .attach(screens.login, runtime: runtime, instanceId: id) }) { LoginView(screen: $0) }
        case screens.home.screenId:
            ADARScreenHost({ .attach(screens.home, runtime: runtime, instanceId: id) }) { HomeView(screen: $0) }
        case screens.account.screenId:
            ADARScreenHost({ .attach(screens.account, runtime: runtime, instanceId: id) }) { AccountView(screen: $0) }
        case screens.payment.screenId:
            ADARScreenHost({ .attach(screens.payment, runtime: runtime, instanceId: id) }) {
                PaymentView(screen: $0, bridge: environment.bridge)
            }
        case screens.profile.screenId:
            ADARScreenHost({ .attach(screens.profile, runtime: runtime, instanceId: id) }) { ProfileView(screen: $0) }
        case screens.assistant.screenId:
            ADARScreenHost({ .attach(screens.assistant, runtime: runtime, instanceId: id) }) { AssistantView(screen: $0) }
        default:
            Text("Unknown destination")
        }
    }
}
