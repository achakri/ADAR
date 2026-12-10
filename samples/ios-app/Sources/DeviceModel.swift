// Glue between the pure Swift model package and the Kotlin engine interface.
import ADARNativeInference
import Foundation
@preconcurrency import SampleShared

final class DeviceModelEngine: NSObject, NativeInferenceEngine {
    private let model = ADARFoundationModel()

    /// Nil unless asked for with `-deviceModel YES` and the system can run it. It is opt-in because
    /// its choice of action is not yet reliable enough to be the default.
    static func ifRequested() -> DeviceModelEngine? {
        guard UserDefaults.standard.bool(forKey: "deviceModel"), ADARFoundationModel().isAvailable else { return nil }
        return DeviceModelEngine()
    }

    var info: ProviderInfo {
        ProviderInfo(id: "apple-foundation-models", kind: .local, modelVersion: nil)
    }

    func isAvailable() -> Bool { model.isAvailable }

    func generate(requestJson: String, callback: NativeInferenceCallback) -> NativeCancellable {
        nonisolated(unsafe) let reply = callback
        let task = Task { [model] in
            do {
                reply.onSuccess(outputJson: try await model.generate(requestJson: requestJson))
            } catch {
                let code = (error as? ADARModelError)?.code ?? "cancelled"
                reply.onError(code: code, message: code)
            }
        }
        return Cancellation(task)
    }

    private final class Cancellation: NSObject, NativeCancellable {
        private let task: Task<Void, Never>

        init(_ task: Task<Void, Never>) { self.task = task }

        func cancel() { task.cancel() }
    }
}
