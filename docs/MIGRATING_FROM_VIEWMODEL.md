# Moving from ViewModels to ADAR

Read [ONBOARDING.md](ONBOARDING.md) first. ADAR is pre-1.0: try it on one self-contained flow before
committing an application to it.

## Check these before starting

| If your screens… | Then |
|---|---|
| Observe a stream of changes (chat messages, events) | Streams keep only the **latest** value, so each emission must carry the whole list or state |
| Debounce input, as in search-as-you-type | No debounce. `supersedeKey` cancels the earlier call but still starts each one |
| Page through long lists | No paging support |
| Share a navigation graph with screens you cannot migrate | See *Migrating step by step* |

## Where each thing goes

| With a ViewModel | With ADAR |
|---|---|
| `UiState` in a `StateFlow` | `ADARScreenState`, read from `screen.state` |
| Public functions (`onRetryClick()`) | Events sent with `screen.send` |
| Logic inside those functions | A reducer: pure, no I/O |
| Repository calls in `viewModelScope` | A `Capability`, asked for by a command from the reducer |
| Collecting a repository `Flow` | A `StreamCapability`, observed from the reducer; see *Live data* |
| `try`/`catch` around the call | `onResult` maps success or failure to an event |
| `job?.cancel()` before relaunching | `supersedeKey` |
| `init { load() }` | `onLifecycle`: handle `APPEAR` |
| Channel of one-off events | `effects` of a `StateTransition` |
| `SavedStateHandle` | `persistState = true`, `saveState()` and `restoredState` |
| Constructor injection | Dependencies go into capabilities, given to `ADAR.create` |
| `NavController.navigate` | `ADARCommand.Navigate`; the runtime owns the back stack |
| `viewModelScope` surviving rotation | The runtime outlives activities; a screen lives as long as its back-stack entry |

## Example

Before:

```kotlin
class HomeViewModel(private val accounts: AccountRepository) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state = _state.asStateFlow()
    private var job: Job? = null

    init { load() }

    fun retry() = load()

    private fun load() {
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            runCatching { accounts.list() }
                .onSuccess { list -> _state.update { it.copy(isLoading = false, accounts = list) } }
                .onFailure { _state.update { it.copy(isLoading = false, error = "Could not load accounts") } }
        }
    }
}
```

After, the decisions are a pure function:

```kotlin
val HomeReducer = StateProjector<HomeState, HomeEvent> { state, event ->
    fun load() = StateTransition(
        state.copy(isLoading = true, error = null),
        commands = listOf(AccountKeys.list.command(Unit, supersedeKey = "home.load")),
    )
    when (event) {
        // APPEAR arrives every time the screen is shown, unlike init.
        HomeEvent.Appeared -> if (state.accounts.isEmpty() && !state.isLoading) load() else StateTransition(state)
        HomeEvent.Retry -> load()
        is HomeEvent.Loaded -> StateTransition(state.copy(isLoading = false, accounts = event.accounts))
        HomeEvent.LoadFailed -> StateTransition(state.copy(isLoading = false, error = "Could not load accounts"))
    }
}
```

The I/O is a capability, and the screen definition joins them. The complete version is in
`samples/shared` (`Home.kt`, `Accounts.kt`, `SampleRuntime.kt`).

## Behaviour that differs

- **`APPEAR` repeats**, on returning to a screen and on returning from the background, on both platforms.
  Guard loads, or you reload on every return.
- **Capabilities require a signed-in user** unless the descriptor says `AccessRequirement.None`.
- **Writes outlive their screen.** Anything that is not `READ_ONLY` keeps running after the screen
  closes and appears in `applicationState.operations`. Check there, not the screen, for its outcome.
- **A lost response is not a failure.** Side effects report an unknown outcome; retry with the same
  idempotency key.
- **Events are data.** They need `@SerialName`, and renaming one is a schema change
  ([VERSIONING.md](VERSIONING.md)).
- **In SwiftUI, do not identify rows by values from Kotlin state.** `List(state.rows, id: \.self)` made a
  changing 1,000-row list stutter. Identify rows by an ID field (`id: \.id`), or by position
  (`rows.indices`) if they never move ([measurements](benchmarks/runtime-device.md)).

## Live data

```kotlin
class ActivityStream(private val dao: ActivityDao) : StreamCapability<String, List<String>> {
    override val descriptor = CapabilityDescriptor(Keys.activity, "Recent activity", SideEffect.READ_ONLY)
    override fun open(input: String, context: CapabilityContext) =
        dao.observe(input).map { CapabilityResult.Success(it) }
}

// reducer: safe on every appearance
Event.Appeared -> StateTransition(state, streams = listOf(Keys.activity.observe(state.accountId)))
// screen
onStream(Keys.activity) { (it as? StreamUpdate.Value)?.let { update -> Event.ActivityChanged(update.value) } }
// app
registerStream(ActivityStream(dao))
```

- A stream pauses while its screen is hidden or the app is in the background, unless observed with
  `StreamActivity.WHILE_ALIVE`. The host must send screen appearances and app lifecycle.
- **A source must emit within the descriptor's timeout** (10 s by default) or it fails. A database query
  does; a quiet socket needs to emit its current state on connecting, or a longer timeout.
- Do not observe again on every `Failed`: a refusal would repeat forever. Offer a retry action.
- At most 16 streams run at once (`RuntimeLimits.maxActiveStreams`).

A source can also be written in Swift. Declare the descriptor in shared Kotlin, wrap it with
`NativeStreamCapability(descriptor, source)`, and implement `NativeStreamSource`
(`SwiftActivitySource.swift` in the iOS sample). Values cross as JSON. **ADAR calls `open` off the main
thread**, so the Swift type must not be main-actor bound, or Swift 6 stops the app.

## Migrating step by step

`ADARNavHost` renders only registered ADAR screens, and an ADAR screen cannot be placed inside another
navigation library. So migrate a whole flow, for example in its own activity, rather than one screen in
the middle of an existing graph.

A screen you have not migrated can be registered with an empty state and a composable that keeps its
ViewModel, but **`ADARNavHost` does not give each entry its own `ViewModelStore`**: `viewModel()` there
is scoped to the activity and is not cleared when the screen closes. This has not been tried.

## Testing

Reducers are tested as plain functions with `reduceAll`. Whole flows run headless with `runADARTest`,
using virtual time and `FakeCapability`; no emulator or `Dispatchers.setMain` is needed.
