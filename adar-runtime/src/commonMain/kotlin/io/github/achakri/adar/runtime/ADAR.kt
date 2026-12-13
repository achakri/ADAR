package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ADARApplicationState
import io.github.achakri.adar.contracts.ADAREventEnvelope
import io.github.achakri.adar.contracts.ADARScreenSnapshot
import io.github.achakri.adar.contracts.Destination
import io.github.achakri.adar.contracts.ExperimentalADARLoop
import io.github.achakri.adar.contracts.NavigationRequest
import io.github.achakri.adar.runtime.internal.DefaultADARRuntime
import kotlinx.coroutines.flow.StateFlow

/** One instance per application session. Owns canonical application and screen state. */
public interface ADARApplicationRuntime {
    public val applicationState: StateFlow<ADARApplicationState>

    /** Idempotent. Pushes the start destination and begins processing. */
    public fun start()

    /** [screenId] is a back-stack entry's instance id (ADR-0011). */
    public fun observeScreen(screenId: String): StateFlow<ADARScreenSnapshot<*>>

    /** Untyped handle; prefer [ScreenDefinition.attach]. */
    public fun attach(instanceId: String): ADARScreen<*, *>

    /** Returns once the event is queued, not once it has been processed (ADR-0004). */
    public suspend fun dispatch(event: ADAREventEnvelope)

    public suspend fun navigate(destination: Destination)

    public suspend fun navigate(request: NavigationRequest)

    public suspend fun cancel(correlationId: String)

    /** Answers an `ADARBuiltInEffect.ConfirmationRequired`. Unknown or expired ids are ignored. */
    public suspend fun resolveConfirmation(confirmationId: String, approved: Boolean)

    /**
     * As above. With [allowForSession], when the confirmation offered it (`canAllowForSession`), the model
     * may use that capability in later loops of this session without asking again (ADR-0024).
     */
    public suspend fun resolveConfirmation(confirmationId: String, approved: Boolean, allowForSession: Boolean)

    /** What the user allowed a model to do without asking, this session. */
    @ExperimentalADARLoop
    public val agentApprovals: AgentApprovals

    public suspend fun shutdown()
}

/** Creates the runtime. */
public object ADAR {
    public fun create(configure: ADARConfigBuilder.() -> Unit): ADARApplicationRuntime {
        val config = ADARConfigBuilder().apply(configure)
        config.validate()
        return DefaultADARRuntime(config)
    }
}
