# ADR-0011: Reconciling spec names and small signature changes

Status: Proposed. All of these are minor and need approval as a batch.

| Spec | Design | Reason |
|---|---|---|
| `ExecutionStrategy.execute(event, context: ApplicationContext)` | `context: ADARContext` (`ApplicationContext` is its application scope) | The spec lists both `ADARContext` and "four scopes". One type carries all four |
| `ExecutionStrategy` returns `ExecutionResult` | Kept. A sealed type with two cases: `Proposal` or `Failed` | ADR-0002: strategies propose |
| `ADARExecutionResult` (contracts list) | Final interaction outcome, emitted in `TelemetryEvent.InteractionCompleted` | Distinct from the strategy result |
| `ADARCapabilityResult` and `CapabilityResult<O>` | One type: `CapabilityResult<O>` in contracts | No duplicate types (rule 10) |
| `Capability.descriptor: CapabilityDescriptor` | `CapabilityDescriptor<I, O>`, which carries a typed `CapabilityKey<I, O>` | Input and output schemas come from the key's serializers, so there is a single source of truth |
| `observeScreen(screenId: String)` | The parameter is the back-stack **instanceId**. `screenId` is the definition id, such as "account" | Several instances of one screen can exist, for example two account details |
| `navigate(destination: Destination)` | Kept, plus `navigate(request: NavigationRequest)` for pop, replace and reset | Back-stack operations need more than push |
| `runtime.start()` in the §17 DX, but missing from the §4.2 interface | Added `fun start()` to the interface | Consistency with §17 |
| Not in spec | `attach(instanceId)` and `resolveConfirmation(id, approved)` added to the runtime | A typed handle source, and a user-confirmation channel that the agent cannot reach |
| `registerScreen<AccountScreenState>(screenId = "account")` | `registerScreen(AccountScreen)`, where `AccountScreen = screenDefinition(AccountRoute, …) { … }` | The definition carries the serializers, the reducer, the mappers and the route params type |
| `StateTransition<S>(state, effects)` | Adds `commands` with a default | ADR-0008 |
| `ADARScreen<AccountState>` | `ADARScreen<AccountState, AccountEvent>` | ADR-0005 |
| `executionMode = HYBRID` inside `intelligence {}` | Kept. `intelligence {}` is an extension provided by `adar-agent` | ADR-0003 |
