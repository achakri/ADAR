@file:OptIn(ExperimentalObjCName::class)

package io.github.achakri.adar.runtime

import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.contracts.ADARScreenEvent
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ScreenLifecycle
import io.github.achakri.adar.runtime.internal.ScreenInstance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.experimental.ExperimentalObjCName
import kotlin.native.ObjCName

/** An active observation; close it to stop. */
public fun interface ADARSubscription {
    public fun close()
}

/** The only thing a view needs: observe [state], [send] events. */
@ObjCName("ADARScreenHandle", exact = true)
public class ADARScreen<S : ADARScreenState, E : ADARScreenEvent> internal constructor(
    private val instance: ScreenInstance<*, S, E>,
) {
    internal val definition: ScreenDefinition<*, S, E> get() = instance.definition

    public val instanceId: String get() = instance.instanceId
    public val screenId: String get() = instance.definition.screenId
    public val state: StateFlow<S> = instance.state.asStateFlow()
    public val currentState: S get() = state.value

    /** Single consumer. Holds the 16 most recent effects until collected. */
    public val effects: Flow<ADARAppEffect> = instance.effects.receiveAsFlow()

    public val isActive: Boolean get() = instance.isActive

    /** Queues an event in order without suspending and returns its correlation id. */
    public fun send(event: E): String = instance.send(event, null)

    public fun send(event: E, correlationId: String) {
        instance.send(event, correlationId)
    }

    public fun cancel(correlationId: String) {
        instance.cancel(correlationId)
    }

    public fun lifecycle(phase: ScreenLifecycle) {
        instance.lifecycle(phase)
    }

    /** Callback bridge for non-coroutine platforms. Callbacks arrive on the main dispatcher. */
    public fun watch(onState: (S) -> Unit, onEffect: (ADARAppEffect) -> Unit): ADARSubscription {
        val job = instance.mainScope.launch {
            launch { state.collect(onState) }
            launch { effects.collect(onEffect) }
        }
        return ADARSubscription { job.cancel() }
    }
}
