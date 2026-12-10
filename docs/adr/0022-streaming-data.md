# ADR-0022: Streaming data

Status: Accepted by the owner on 2026-12-10, with all recommendations.

## Summary

Today a capability returns one `CapabilityResult`. A screen therefore cannot observe a database query,
a socket or a location feed (`docs/MIGRATING_FROM_VIEWMODEL.md`). This ADR adds **read-only streams**.
A stream is a new kind of capability that returns a `Flow`. A reducer starts and stops one by returning
pure data in `StateTransition`. The runtime authorizes it, collects it in the screen's scope and keeps
only the **latest** undelivered value, so a fast producer never floods the lane. Each value reaches the
reducer through an `onStream` mapper, the same way `onResult` works. A model cannot ask for a stream, though
it can cause one by opening a screen that observes on appearing (see *Security*).
Streams pause while the screen is hidden or the app is in the background, and they are re-authorized on
every session change.

## Decisions for the owner

| # | Choice | Recommendation | Main alternative |
|---|---|---|---|
| 1 | How a reducer starts a stream | Keyed **commands** in a new `StateTransition.streams` field. The same key with the same input does nothing; a new input replaces the stream | Declarative `subscriptions(state)` (Elm style). It loses who caused the change (see 4) |
| 2 | Backpressure | **Latest value only** (conflation) in v1. Streams must emit state, such as the whole query result, not deltas | Also a bounded buffer that ends the stream with an error on overflow |
| 3 | Default lifetime | **Paused while the screen is not visible or the app is in the background**. A stream can opt in to `WHILE_ALIVE` | Run as long as the back-stack entry exists, like read-only calls |
| 4 | Models | **No direct access**: not proposable, not in the agent catalogue, refused with agent origin | Allow `PROPOSABLE` streams |
| 5 | Session | **Re-authorize live streams on every session change. End them when the session expires**, using a timer | Check only at start |
| 6 | Type | **`StreamCapability<I, O>` reuses `CapabilityKey` and `CapabilityDescriptor`**, in its own registry | A separate key, descriptor and authorizer family |
| 7 | Debounce | **Not in this change** | Add it now |

## API

```kotlin
// adar-capabilities
public interface StreamCapability<I, O> {
    public val descriptor: CapabilityDescriptor<I, O>   // READ_ONLY, confirmation NEVER, HIDDEN: checked at registration
    public fun validate(input: I): List<String> = emptyList()
    /** Cold. Success is a value; Failure ends the stream. Opened, closed and reopened at will. */
    public fun open(input: I, context: CapabilityContext): Flow<CapabilityResult<O>>
}

// adar-contracts
@Serializable public enum class StreamActivity { WHILE_VISIBLE, WHILE_ALIVE }
@Serializable public sealed interface StreamCommand {
    @Serializable @SerialName("observe") public data class Observe(
        val streamId: String, val input: JsonElement, val inputVersion: Int,
        val key: String, val activeWhen: StreamActivity = StreamActivity.WHILE_VISIBLE,
    ) : StreamCommand
    @Serializable @SerialName("stop") public data class Stop(val key: String) : StreamCommand
}
public fun <I, O> CapabilityKey<I, O>.observe(input: I, key: String = id, activeWhen: StreamActivity = WHILE_VISIBLE): StreamCommand.Observe
public sealed interface StreamUpdate<out O> {
    public data class Value<O>(val value: O) : StreamUpdate<O>
    public data class Failed(val error: ADARError) : StreamUpdate<Nothing>   // terminal
    public data object Completed : StreamUpdate<Nothing>                     // terminal
}

// adar-state: a new field with a default, so existing calls still compile
public data class StateTransition<S>(val state: S, val effects: List<ADARAppEffect> = emptyList(),
    val commands: List<ADARCommand> = emptyList(), val streams: List<StreamCommand> = emptyList())

// adar-runtime
fun ADARConfigBuilder.registerStream(stream: StreamCapability<*, *>)       // ids unique across capabilities and streams
fun <O> ScreenBuilder<*, *, E>.onStream(key: CapabilityKey<*, O>, map: (StreamUpdate<O>) -> E?)
RuntimeLimits(maxActiveStreams = 16)                                       // per runtime
```

Usage:

```kotlin
class TransactionFeed(private val dao: TransactionDao) : StreamCapability<AccountParams, List<Transaction>> {
    override val descriptor = CapabilityDescriptor(TxKeys.feed, "Transactions of one account, live", SideEffect.READ_ONLY)
    override fun open(input: AccountParams, context: CapabilityContext) =
        dao.observe(input.accountId).map { CapabilityResult.Success(it) }
}
// Reducer: safe to repeat on every APPEAR, because the same key and input do nothing.
AccountEvent.Appeared -> StateTransition(state, streams = listOf(TxKeys.feed.observe(AccountParams(state.id))))
is AccountEvent.TxChanged -> StateTransition(state.copy(transactions = event.items))
// Screen
onStream(TxKeys.feed) { when (it) {
    is StreamUpdate.Value -> AccountEvent.TxChanged(it.value)
    is StreamUpdate.Failed -> AccountEvent.FeedFailed
    StreamUpdate.Completed -> null
} }
```

Starting and stopping:
- `Observe` with a new key opens the stream. The same key with a new input cancels the old collection
  and opens the new one (switch-map). `Stop(key)` closes it and delivers nothing.
- `screen.cancel(correlationId)` stops streams started by that correlation and delivers
  `Failed(OperationCancelled(UI))`, as for read-only calls (ADR-0009).
- `Failed` and `Completed` release the key, so observing again with the same input opens a new stream.
  This is how a retry button works.
- Every value carries the correlation id of the event that started the stream. Values apply with
  `UpdateSource.CAPABILITY_RESULT`. They are never classified as intents, because only outside events
  are (`ScreenInstance.handle`).
- A thrown exception ends the stream with `Failed(CapabilityExecutionFailed(id, "exception"))`. A
  retryable failure reopens it under the descriptor's `RetryPolicy`. `descriptor.timeout` bounds the
  wait for the **first** value only.

## Lifetime

| Situation | Behaviour |
|---|---|
| Screen created, no APPEAR yet | `WHILE_VISIBLE` streams wait. The lane already sees lifecycle events before the mapper |
| DISAPPEAR, or covered by a push | `WHILE_VISIBLE`: collection is cancelled and the key is kept. Nothing is delivered |
| APPEAR again | Reopened with the same input. A database flow sends its current value first |
| App BACKGROUND / FOREGROUND | `WHILE_VISIBLE` pauses and resumes from the runtime's own `AppLifecycle`. This matters because Android sends DISAPPEAR on background (`LifecycleStartEffect`) but SwiftUI `onDisappear` does not |
| `WHILE_ALIVE` | Runs until the screen is disposed. The OS may still suspend the process; ADAR does no background execution |
| Popped, replaced or reset | `dispose()` cancels the instance scope. Nothing is delivered (same as read-only calls) |
| Sign-out or user switch | `changeSession` resets the stack, which disposes the screens and their streams |
| Same user, new epoch | Each live stream is re-authorized. Allowed: it continues under the new epoch. Denied: `Failed(UnauthorizedOperation)` |
| Process death | Streams are not saved. The restored screen gets APPEAR from the UI and its reducer observes again |
| `shutdown()` | Cancelled with the runtime scope |

## Backpressure and ordering

The screen inbox is `Channel.UNLIMITED` (`ScreenInstance.kt`). Posting every value would grow memory and
queue user events behind thousands of values. Instead each subscription has a **one-slot holder**. The
producer overwrites the slot. It posts one `LaneMessage.StreamReady(token)` only when the slot was empty.
So the inbox holds at most one stream message per subscription, and a user event waits behind at most
`active streams` stream messages. Values of one stream stay in order, with skips. The terminal
`Failed`/`Completed` is never overwritten and comes after the last value. Output validation (encoding with
the output serializer, pipeline step 10) runs per **delivered** value, so skipped values cost nothing.
Conflation is wrong for delta feeds, such as chat messages: those must emit the accumulated state.

## Security

- **When checked.** At `Observe`, through the existing pipeline: resolve, `PolicyEngine.authorize`
  (epoch, expiry, access, origin, app `CapabilityAuthorizer`s), input version and migration, decode,
  `validate`, then the screen owner check. Again on every session change. Before each delivery, a
  cheap expiry check, plus a timer at `expiresAtMillis`. When the session expires mid-stream, collection
  stops, buffered values are dropped and `Failed(UnauthorizedOperation(SESSION_INVALID))` is delivered.
  For streams this closes the gap "expiry is checked when something is attempted, not on a timer"
  (`SECURITY.md`).
- **No side effects.** Registration requires `READ_ONLY`, confirmation `NEVER` and no retries other than
  read ones. Streams get no idempotency key, no confirmation and no operations entry. The runtime opens,
  pauses and reopens them freely, so the contract says opening must be safe to repeat. Like any
  `READ_ONLY` capability, this is a promise by trusted application code that the runtime cannot prove.
  Commands a reducer issues in reaction to a value go through normal governance, and stream data is
  untrusted input like any service response.
- **A model cannot ask for a stream. There are four barriers:**
  1. `ProposedAction` has no stream action.
  2. Streams live outside `CapabilityRegistry`, so the agent's catalogue never lists them.
  3. `StreamCommand` is not an `ADARCommand`, so `acceptable()` and recorded decisions cannot hold one.
  4. Through the ADR-0021 path (a reducer reacting to a model-emitted event runs with `AGENT` origin), an
     `Observe` is refused with `AGENT_NOT_ALLOWED`, whatever the descriptor says.

  **These do not cover indirect starts.** A reducer reacting to a screen appearing, or to the result of a
  call a model chose, runs with application authority. A model that may open a screen, with parameters it
  chooses, can therefore cause that screen's streams, as it causes its calls today. The existing control is
  the same: only mark a screen `agentExposed` if anything it loads for any parameters is acceptable.
  Option 1 of the decisions (declarative subscriptions) would lose this attribution: a model event could
  change state and so derive a subscription.

## Telemetry, audit, recording, replay

- **Telemetry** has no payload, as today:
  - `AuthorizationDecided` at start and at each re-check.
  - New `StreamStarted(t, correlationId, streamId)`.
  - New `StreamStopped(t, correlationId, streamId, reason, delivered, skipped)`, where `reason` is one of
    `STOPPED`, `REPLACED`, `DISPOSED`, `FAILED`, `COMPLETED`, `SESSION` or `LIMIT`.
  - Each delivered value already gives a `StateCommitted`. There is no per-value event, because it would
    flood telemetry.
- **Recording.** New `RecordedEntry.StreamValue(correlationId, streamId, value?, error?, end)`, written
  on the lane at delivery. The value is redacted by the output descriptor as `Result` is, so nothing goes
  above the recorder's maximum and secrets never do.
- **Replay.** The stub stream for `(correlationId, streamId)` emits only when `Replay.run` reaches the
  entry. Values therefore interleave with user inputs exactly as recorded. This is better than for
  calls, where timing is not reproduced (ADR-0019).

## Platforms, testing, versioning

- **iOS and Android.** UIs only read state, so `ADARSwiftUI` and `ADARCompose` do not change. Streams are
  implemented in Kotlin; a Swift-implemented source, such as CoreLocation, needs a later callback
  adapter (plan step 8). Pausing uses `AppLifecycle`, so both platforms behave the same in the background.
- **Testing.** `FakeStream<I, O>` in `adar-testing` provides `emit`, `fail`, `complete`, `isOpen`,
  `openCount` and `lastInput`. Reducers are still tested with `reduceAll` by asserting
  `transition.streams`.
- **ABI.** New public types in contracts, capabilities, runtime, observability and testing.
  - `StateTransition` gains a defaulted field: source-compatible, binary-incompatible. Acceptable before
    1.0, and visible in `checkKotlinAbi`.
  - The new `TelemetryEvent` and `RecordedEntry` cases break exhaustive `when` in applications.
- **Schema.** Stream input uses `CapabilityKey.version` and `inputMigration`.
  - Old recordings still replay.
  - New recordings with `stream` entries fail to parse with an older SDK. `VERSIONING.md` should say so.

## Debounce

Out of scope. It is a separate listed gap and needs a different mechanism: timers on the **input** path,
which affect event ordering and replay timing. Streams do not need it, because conflation plus lane
pacing bound the load. The switch-map on a changed input helps search, but every keystroke would still
open a query. A later ADR should cover debounce.

## Alternatives considered

| Alternative | Why not |
|---|---|
| **Do nothing**: the app collects the flow and calls `screen.send` | Values become `USER_INTERACTION` events. They could be classified as intents and wake a model, they are recorded as user input, and they bypass authorization and session checks. Nothing bounds the UNLIMITED inbox, so user events starve. The app must manage lifetime against sign-out, background and the iOS/Android lifecycle difference, and collectors can outlive the user. A Swift app would collect a Kotlin `Flow` |
| A capability returning many results through `onResult` | Breaks the one-result contract (ADR-0008). It would hold a `maxConcurrentOperations` permit forever, and idempotency and timeouts would not mean anything |
| Declarative `subscriptions(state)` | Automatic restoration, but it loses origin attribution (confused deputy) and runs after every commit |
| `ADARCommand.Observe` | Would put streams in the type that models propose and recordings store. Keeping it apart makes "models cannot" structural |
| Buffer every value | Unbounded memory and lane starvation |
| Let models start `PROPOSABLE` streams | Continuous data exposure to context and long-lived resource use, for no identified benefit |

## Implementation plan

| Step | Work | Acceptance test |
|---|---|---|
| 1 | Contract types, `StateTransition.streams`, `observe()`, ABI dumps | Serialization round trip; `reduceAll` sees `streams`; `checkKotlinAbi` updated |
| 2 | `StreamCapability`, stream registry, registration checks, `FakeStream` | Registration rejects non-READ_ONLY, confirmation, PROPOSABLE and duplicate ids; agent catalogue lists no streams |
| 3 | Runtime `StreamManager` on the lane: authorize, open, replace, stop, dispose, slot, limit | Value reaches the reducer; same key and input means `openCount == 1`; new input replaces; Stop and dispose deliver nothing; 10,000 fast values and a user event: the event is reduced within `streams + 1` lane messages and the last value always arrives |
| 4 | Lifetime: visibility, background, session re-check, expiry timer, owner, retry, first-value timeout | Virtual-time tests for each row of *Lifetime* |
| 5 | Agent barrier, direct path | `ConfusedDeputyTest`: an allowed model event whose reducer observes is refused, and the stream never opens |
| 6 | Telemetry, `RecordedEntry.StreamValue`, replay | `LeakTest` and `RedactionLeakTest` cover stream values; replay of interleaved values and taps reports no mismatch |
| 7 | Sample and docs: live transactions on the account screen; MIGRATING, SECURITY, ARCHITECTURE, VERSIONING | Android `SampleFlowTest` sees a fake database update; the iOS sample builds and shows it |
| 8 | Later: Swift callback adapter for streams | Swift test drives a stream from a closure |

## As built

All eight steps are implemented. Differences and gaps:

- A refused `Observe` from a model-caused transition leaves an existing stream with that key running.
- The strict-mode warning for a host that never sends APPEAR was not added.
- The cost of validating large values has not been benchmarked.
- Step 8, streams implemented in Swift, was added later as `NativeStreamCapability`. It is tested from
  Kotlin with a scripted source and from the iOS UI test, not by a separate Swift unit test.

Since then the SwiftUI adapter also reports DISAPPEAR and APPEAR around the background, as Android does.

## Known risks

- Conflation silently skips values. A delta feed used by mistake loses data. Mitigation: documentation,
  and the skipped count in `StreamStopped`.
- A host that never sends APPEAR leaves `WHILE_VISIBLE` streams waiting forever. Mitigation: a
  strict-mode warning.
- Encoding every delivered value for validation may hurt the P95 targets on large lists. Benchmark it in
  step 3.
- `WHILE_ALIVE` streams on screens deep in the back stack hold sockets and database observers.
- The breaking changes to the `StateTransition` binary and to exhaustive `when` affect early adopters.
