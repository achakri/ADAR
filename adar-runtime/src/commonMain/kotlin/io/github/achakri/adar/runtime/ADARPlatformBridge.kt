package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ADARApplicationState
import io.github.achakri.adar.contracts.AppLifecycle
import io.github.achakri.adar.contracts.Connectivity
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.runtime.internal.DefaultADARRuntime
import kotlinx.coroutines.launch

/** Non-suspending entry points for platform adapters. */
public class ADARPlatformBridge(runtime: ADARApplicationRuntime) {
    private val runtime = requireNotNull(runtime as? DefaultADARRuntime) { "Use a runtime built by ADAR.create" }

    public fun watchApplication(onChange: (ADARApplicationState) -> Unit): ADARSubscription {
        val job = runtime.mainScope().launch { runtime.applicationState.collect(onChange) }
        return ADARSubscription { job.cancel() }
    }

    public fun navigate(request: NavigationRequest) {
        runtime.postNavigation(request)
    }

    /** Idempotent: a no-op when [instanceId] is already on top. */
    public fun popTo(instanceId: String) {
        navigate(NavigationRequest.PopTo(instanceId))
    }

    public fun appLifecycle(state: AppLifecycle) {
        runtime.postLifecycle(state)
    }

    public fun connectivity(state: Connectivity) {
        runtime.postConnectivity(state)
    }

    public fun resolveConfirmation(confirmationId: String, approved: Boolean) {
        runtime.postConfirmation(confirmationId, approved, false)
    }

    public fun resolveConfirmation(confirmationId: String, approved: Boolean, allowForSession: Boolean) {
        runtime.postConfirmation(confirmationId, approved, allowForSession)
    }

    /** Stops the work of a request, for example the Cancel button of an agent loop's progress row. */
    public fun cancel(correlationId: String) {
        runtime.postCancel(correlationId)
    }

    public fun openDeepLink(uri: String) {
        runtime.postDeepLink(uri)
    }

    /** Navigation plus the state of screens that set `persistState`. Pass it back as `restoredState`. */
    public fun saveState(): String = runtime.saveState()
}
