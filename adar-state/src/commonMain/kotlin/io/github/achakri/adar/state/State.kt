package io.github.achakri.adar.state

import io.github.achakri.adar.contracts.ADARAppEffect
import io.github.achakri.adar.contracts.ADARCommand
import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARScreenSnapshot
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARStateUpdate
import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.StreamCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A pure reducer: the only way screen state changes. */
public fun interface StateProjector<S, E> {
    public fun reduce(current: S, event: E): StateTransition<S>
}

/** A reducer's answer: the next state, one-off effects and commands to run. */
public data class StateTransition<S>(
    val state: S,
    val effects: List<ADARAppEffect> = emptyList(),
    val commands: List<ADARCommand> = emptyList(),
    /** Live sources to start or stop, applied before [commands]. */
    val streams: List<StreamCommand> = emptyList(),
)

/** App-defined invariants. An empty list means valid. Must be pure and fast. */
public fun interface StateValidator<S> {
    public fun validate(state: S): List<String>
}

/** Whether a state update was applied. */
public sealed interface CommitResult<out S : ADARScreenState> {
    public data class Committed<S : ADARScreenState>(val snapshot: ADARScreenSnapshot<S>) : CommitResult<S>
    public data class Rejected(val error: ADARError) : CommitResult<Nothing>
}

/** Revisioned holder of one screen instance's state. Single writer: the instance's lane. */
@InternalADARApi
public class ScreenStateStore<S : ADARScreenState>(
    instanceId: String,
    screenId: String,
    initial: S,
    private val validator: StateValidator<S>?,
) {
    private val mutable = MutableStateFlow(ADARScreenSnapshot(instanceId, screenId, 0, initial, null, null))
    public val snapshot: StateFlow<ADARScreenSnapshot<S>> = mutable.asStateFlow()

    public fun commit(update: ADARStateUpdate<S>): CommitResult<S> {
        val current = mutable.value
        if (update.instanceId != current.instanceId ||
            update.baseRevision != current.revision ||
            update.revision != update.baseRevision + 1
        ) {
            return CommitResult.Rejected(
                ADARError.StaleStateUpdate(current.instanceId, current.revision, update.baseRevision),
            )
        }
        val violations = validator?.validate(update.state).orEmpty()
        if (violations.isNotEmpty()) {
            return CommitResult.Rejected(ADARError.SchemaValidationFailed(current.screenId, violations.joinToString()))
        }
        val next = current.copy(
            revision = update.revision,
            state = update.state,
            lastUpdateId = update.updateId,
            lastCorrelationId = update.correlationId,
        )
        mutable.value = next
        return CommitResult.Committed(next)
    }
}
