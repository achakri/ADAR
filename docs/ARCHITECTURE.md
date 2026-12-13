# ADAR — Architecture (implementable design)

Status: Proposed v1.0 (2026-12-10). Source of truth for requirements: `docs/SPEC.md`. Deviations and clarifications: `docs/adr/`. Work plan: `docs/ROADMAP.md`.

The implementer must not invent design. If something here is ambiguous, stop and raise it. Do not guess.

---

## 0. Repository assessment

This is a greenfield repository. It is a fresh `git init` that contains only `docs/SPEC.md`. There is no existing KMP configuration, no ViewModels, no navigation, no use cases, no repositories and no state contracts, so nothing needs to be migrated. The spec's §20 steps 1–4 are therefore empty. Everything below is new code.

Verified toolchain, and this design targets exactly this:

| Tool | Version / location |
|---|---|
| Kotlin | 2.4.21; K/N prebuilt `~/.konan/kotlin-native-prebuilt-macos-aarch64-2.4.21` |
| Gradle | 9.6.0, distribution only, at `~/.gradle/wrapper/dists/gradle-9.6.0-bin/*/gradle-9.6.0/bin/gradle`; not on PATH, so generate the wrapper |
| AGP | 9.5.3, with built-in Kotlin for Android modules |
| JDK | 25 at `/Applications/Android Studio.app/Contents/jbr/Contents/Home` (moved from 21 on 2026-12-11, when Android Studio did); bytecode target stays 17 |
| Android SDK | platforms 34 and 36, build-tools 36; AVD `Pixel_3a_API_34_extension_level_7_arm64-v8a` |
| Xcode | 26.6 (`DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer`), Swift 6.3.3, iOS 26.5 simulator `iPhone 17` |
| Cached libraries | kotlinx-coroutines 1.11.0 (core, test; jvm and iOS), kotlinx-serialization-json 1.13.0 (jvm and iOS), atomicfu |
| Not cached (network needed) | Compose BOM, activity-compose, lifecycle-*-compose, lifecycle-process, navigation3, kotlinx-coroutines-android |
| Other | `xcodegen` installed (`/opt/homebrew/bin/xcodegen`) |

---

## 1. Layering

```mermaid
flowchart TB
  subgraph UI[Presentation - native]
    SUI[SwiftUI views]
    CMP[Compose composables]
  end
  subgraph ADP[ADAR presentation adapters]
    SWA[ADARSwiftUI - Swift package]
    CPA[adar-compose - Android library]
  end
  subgraph RT[ADAR application runtime - KMP]
    DIS[Event dispatcher / lanes]
    SCR[Screen registry + state stores]
    NAV[Navigation coordinator]
    EXE[Execution manager]
    POL[Policy engine]
    STR[Strategy router]
  end
  subgraph AI[Intelligence - optional, KMP]
    AGT[Application agent + agent strategies]
    CTX[Context manager]
    INF[Inference providers]
  end
  CAP[Capability registry - app capabilities]
  DOM[App domain layer: use cases, repositories]
  DATA[App data layer: APIs, DB, storage]
  UI --> ADP --> RT
  RT --> CAP --> DOM --> DATA
  STR -. ExecutionStrategy interface .-> AGT
  AGT --> CTX
  AGT --> INF
```

Rules that the module graph enforces:

- The UI never sees the agent. Adapters depend on `adar-runtime` only.
- The runtime never depends on `adar-agent`, `adar-inference` or `adar-context`, so AI is optional by construction ([ADR-0003](adr/0003-module-graph-and-strategy-location.md)). Agent strategies are plugged in through the `ExecutionStrategy` interface that `adar-contracts` defines.
- The agent never executes anything. It receives a read-only `CapabilityCatalog` and returns proposals. Only the runtime's `ExecutionManager` runs capabilities, and it always runs them after the `PolicyEngine`.
- Domain state stays in the app's domain and data layers. ADAR holds only UI and application state. Capabilities are the only bridge into the domain.

---

## 2. Modules

### 2.1 Module list (as in the spec; see ADR-0003 and ADR-0010 for the build shape)

| Gradle path | Directory | Kind | Targets | Created in phase |
|---|---|---|---|---|
| `:adar-contracts` | `adar-contracts/` | KMP | jvm, iosArm64, iosSimulatorArm64 | 1 |
| `:adar-observability` | `adar-observability/` | KMP | same | 1 |
| `:adar-state` | `adar-state/` | KMP | same | 1 |
| `:adar-navigation` | `adar-navigation/` | KMP | same | 1 |
| `:adar-capabilities` | `adar-capabilities/` | KMP | same | 1 (minimal), 2 (full) |
| `:adar-security` | `adar-security/` | KMP | same | 2 |
| `:adar-runtime` | `adar-runtime/` | KMP | same | 1 |
| `:adar-testing` | `adar-testing/` | KMP | same | 1 |
| `:adar-context` | `adar-context/` | KMP | same | 3 |
| `:adar-inference` | `adar-inference/` | KMP | same | 3 (interface + mock), 4 (providers) |
| `:adar-agent` | `adar-agent/` | KMP | same | 3 |
| `:adar-compose` | `adar-android/ADARCompose/` | Android library (AGP 9, built-in Kotlin, Compose) | android | 1 |
| `:adar-android-inference` | `adar-android/ADARNativeInference/` | Android library | android | 4 |
| — | `adar-ios/ADARSwiftUI/` | Swift package (iOS 17+, macOS 14+) | — | 1 |
| — | `adar-ios/ADARNativeInference/` | Swift package | — | 4 |
| `:samples:shared` | `samples/shared/` | KMP app module; produces the `SampleShared` iOS framework | jvm, iosArm64, iosSimulatorArm64 | 1 |
| `:samples:android-app` | `samples/android-app/` | Android application | android | 1 |
| — | `samples/ios-app/` | XcodeGen-generated Xcode app | — | 1 |
| — | `build-logic/` | Included build with a single convention plugin `adar.kmp` | — | 1 |

Package root: `io.github.achakri.adar.<module>` (for example `io.github.achakri.adar.contracts` and `io.github.achakri.adar.runtime`). Group id: `io.github.achakri.adar` (needs approval; see the ROADMAP).

All KMP SDK modules use `explicitApi()`, so every public symbol must be marked `public` on purpose, which keeps the API minimal. Cross-module plumbing that is not for app developers is `public` but annotated `@InternalADARApi`, a `@RequiresOptIn(level = ERROR)` annotation defined in `adar-contracts`. Extension points for SDK add-ons, such as `adar-agent` plugging strategies into the config builder, are annotated `@ADARExtensionApi` (opt-in, WARNING).

### 2.2 Dependency graph (acyclic)

```mermaid
flowchart BT
  contracts[adar-contracts]
  obs[adar-observability] --> contracts
  state[adar-state] --> contracts
  nav[adar-navigation] --> contracts
  caps[adar-capabilities] --> contracts
  sec[adar-security] --> caps
  sec --> contracts
  ctx[adar-context] --> contracts
  inf[adar-inference] --> contracts
  agent[adar-agent] --> ctx
  agent --> inf
  agent --> caps
  agent --> obs
  runtime[adar-runtime] --> state
  runtime --> nav
  runtime --> sec
  runtime --> caps
  runtime --> obs
  testing[adar-testing] --> runtime
  testing --> inf
  compose[adar-compose] --> runtime
  ainf[adar-android-inference] --> inf
  sshared[samples:shared] --> runtime
  sshared -. phase 3+ .-> agent
  sandroid[samples:android-app] --> compose
  sandroid --> sshared
```

The Swift packages have no Kotlin dependency. The app target bridges them; see §10.2.

External dependencies:

- `adar-contracts` uses `kotlinx-serialization-json` and `kotlinx-coroutines-core` as `api` dependencies. It needs `StateFlow` in `SessionProvider`.
- Every module uses `kotlinx-coroutines-test` for tests.
- No other third-party libraries are used in KMP modules.

### 2.3 Module responsibilities

| Module | Owns | Must not contain |
|---|---|---|
| contracts | Wire and protocol types, errors, IDs and clock, classification annotation, the `ExecutionStrategy` interface, `ADARContext` | Logic beyond small pure helpers (`redact`, key builders) |
| observability | Telemetry events, sink interface, level filtering, recorder interface | Payload logging |
| state | Reducer contract, transitions, revisioned store with CAS commit | Coroutines beyond `StateFlow` |
| navigation | Destination specs, pure back-stack reducer, guards interface, deep-link resolver interface | UI-framework code |
| capabilities | `Capability`, descriptor, registry, read-only catalog | Authorization or execution orchestration |
| security | `PolicyEngine` (authorization and strategy routing), authorizer and guard interfaces | Model calls |
| runtime | `ADAR.create`, runtime implementation, lanes, screen definitions and handles, `ExecutionManager`, `DeterministicStrategy`, platform bridge | Any reference to agent, inference or context |
| context | Bounded, classified agent context (`ContextManager`) | Network or model calls |
| inference | Provider interfaces, `FallbackInferenceProvider`, `MockInferenceProvider`, JSON-schema generation | Vendor SDKs (they live in platform modules or apps) |
| agent | `ApplicationAgent`, `ProposalValidator`, the Local, Cloud and Hybrid strategies, the `intelligence {}` DSL | Capability execution, state mutation |
| testing | Test harness, fakes, reducer assertions, recorder and replayer | Production code paths |

---

## 3. Event processing pipeline

This is the reducer-first pipeline ([ADR-0002](adr/0002-reducer-first-pipeline.md)). Every event takes the deterministic path first. Only events that their screen classifies as `EventClass.Intent` go through strategy selection.

```mermaid
flowchart TD
  A[UI / lifecycle / system / navigation event] --> B[ADAREventEnvelope built by adapter or runtime]
  B --> C{Dispatcher: route to lane}
  C -->|route == null or NAVIGATION/LIFECYCLE app events| APP[App lane]
  C -->|route == instanceId| L[Screen lane FIFO]
  L --> D[Dedup by eventId]
  D --> E[Decode payload with screen event serializer = schema validation]
  E --> F[Reduce S,E -> StateTransition]
  F --> G[Validate + CAS commit revision r+1 -> StateFlow]
  F --> H[Emit effects -> effect channel]
  F --> I[Commands from reducer, origin = REDUCER]
  E --> J{classify E}
  J -->|Deterministic| Z[done]
  J -->|Intent| K[Build ADARContext]
  K --> R[PolicyEngine.route -> chain e.g. LOCAL, CLOUD, DETERMINISTIC]
  R --> S[Strategy.execute -> ExecutionResult.Proposal]
  S -->|Failed| R2[next in chain, FallbackUsed]
  R2 -->|chain exhausted| FB[intentFallback event -> lane]
  S --> V[Runtime re-validates proposal, origin = AGENT]
  I --> P[ExecutionManager: Policy authorize]
  V --> P
  P -->|Deny| X[Failure to onResult mapper / telemetry]
  P --> Q[Decode input + domain validate + idempotency + confirmation]
  Q --> EX[Capability.execute with timeout/retry/semaphore]
  EX --> RV[Result validation: encode output with output serializer]
  RV --> RL[Result message -> origin screen lane -> onResult mapper -> event -> Reduce]
  RL -->|agent interaction, step < max| S
  I -->|Navigate| APP
  APP --> N[NavigationCoordinator.reduce + guards -> create/dispose screen instances]
```

The numbered steps, which the implementer must follow in this order:

1. **Envelope.** Adapters build envelopes from typed events: `eventType` is the serial name, `payload` is the encoded event, and `schemaVersion` is the screen's `eventSchemaVersion`. The `correlationId` is new for each user-initiated event and is inherited for results and follow-ups.
2. **Dispatch.** `dispatch` and `post` route by `route`. `null`, and all NAVIGATION or app LIFECYCLE events, go to the app lane. Everything else goes to the screen lane for that `instanceId`. An unknown or disposed instance produces `UnsupportedEvent`: the event is dropped and recorded in telemetry. A lane `trySend` never blocks (ADR-0004).
3. **Lane receive.**
   1. Deduplicate on `eventId` using an LRU window of `limits.dedupWindow`.
   2. Check `schemaVersion`: in v1 it must equal the screen's `eventSchemaVersion`. Phase 5 widens this to a range with migrations.
   3. Decode with `ADARJson`. A failure becomes `SchemaValidationFailed`.
   4. Check that the decoded serial name equals `eventType`.
4. **Reduce.** `projector.reduce(current, event)`. The reducer must be pure, and it runs on the lane coroutine. If it throws, the state is kept, `ExecutionFailed` is recorded in telemetry, and in `strictMode` the exception is rethrown.
5. **Commit.** `ScreenStateStore.commit(ADARStateUpdate(baseRevision = r, revision = r + 1))` runs the validator and then publishes the snapshot. If the state is unchanged (`==`), the commit is skipped and the revision stays the same.
6. **Effects.** Effects are sent to the instance's effect channel after the commit.
7. **Reducer commands.** These are handed to `ExecutionManager` with `origin = REDUCER`. `Navigate` commands are posted to the app lane.
8. **Intent path (Phase 3).** This applies only if `classify(event) is EventClass.Intent`.
   1. Launch an interaction job in the instance scope.
   2. Build `ADARContext`.
   3. Get the chain from `policy.route`.
   4. Try strategies in order, each with a per-tier timeout.
   5. The first `Proposal` wins.
   6. If every strategy fails, the screen's `intentFallback(event, lastError)` event is posted to the lane.
9. **Proposal validation (Phase 3).** The agent validates proposals first. The runtime then re-validates: the capability exists and is `PROPOSABLE`, the destination is `agentExposed`, and the event type is in the screen's `agentEvents` allowlist. All commands are accepted or none are.
10. **Execution.** The `ExecutionManager` pipeline is in §8.
11. **Result.** The outcome is delivered to the originating screen lane as `LaneMessage.Result`. The lane looks up `onResult(capabilityKey)`. If a mapper exists and returns an event, the lane reduces that event. If there is no mapper and the result is a `Failure`, the lane emits `ADARBuiltInEffect.ErrorOccurred`. For agent interactions, the result is also appended to `InteractionContext.priorSteps`. When all of a step's commands have settled and `step < limits.maxAgentSteps`, the same strategy kind is re-invoked with a `CAPABILITY_RESULT` trigger envelope.
12. **Completion.** When the lane has processed the event and every job for that `correlationId` has settled, `TelemetryEvent.InteractionCompleted(ADARExecutionResult)` is recorded.

---

## 4. Public API (Kotlin)

These signatures are normative. Names, nullability and defaults are design decisions. Bodies and private and internal members are left to the implementer. `public` modifiers are omitted for brevity, but every symbol shown is public.

### 4.1 adar-contracts (`io.github.achakri.adar.contracts`)

```kotlin
// ---- markers ----
interface ADARScreenState            // implement with an immutable @Serializable data class
interface ADARScreenEvent            // implement with a @Serializable sealed CLASS (not interface; ADR-0005)
interface ADARAppEffect              // apps add their own; built-ins below

@RequiresOptIn(level = RequiresOptIn.Level.ERROR) annotation class InternalADARApi
@RequiresOptIn(level = RequiresOptIn.Level.WARNING) annotation class ADARExtensionApi

// ---- protocol ----
object ADARProtocol {
    const val ENVELOPE_VERSION: Int = 1
    val json: Json   // ADARJson: ignoreUnknownKeys=false, explicitNulls=false, encodeDefaults=true,
                     // classDiscriminator="type", isLenient=false, allowSpecialFloatingPointValues=false
}

@Serializable
data class ADAREventEnvelope(
    val eventId: String,
    val correlationId: String,
    val timestamp: Long,              // epoch millis from ADARClock
    val source: EventSource,
    val route: String?,               // target screen instanceId; null = application lane
    val eventType: String,            // stable @SerialName of the concrete event, e.g. "account.refresh"
    val payload: JsonElement,         // the full encoding of the event via its screen's serializer
    val schemaVersion: Int,           // eventSchemaVersion of the target screen (or of the built-in type)
)

@Serializable enum class EventSource { USER_INTERACTION, SYSTEM, NAVIGATION, CAPABILITY_RESULT, LIFECYCLE }

object ADAREventTypes {
    const val APP_LIFECYCLE = "adar.app.lifecycle"          // payload: AppLifecycle
    const val SCREEN_LIFECYCLE = "adar.screen.lifecycle"    // payload: ScreenLifecycle
    const val NAVIGATION_REQUEST = "adar.navigation.request"// payload: NavigationRequest
    const val CAPABILITY_RESULT = "adar.capability.result"  // payload: {capabilityId, result}
    const val CONNECTIVITY = "adar.app.connectivity"        // payload: Connectivity
}

@Serializable enum class AppLifecycle { STARTING, FOREGROUND, BACKGROUND, SHUTDOWN }
@Serializable enum class ScreenLifecycle { APPEAR, DISAPPEAR }
@Serializable enum class Connectivity { UNKNOWN, ONLINE, OFFLINE }

// ---- ids / time ----
fun interface IdGenerator { fun next(): String;  companion object { val Random: IdGenerator } }   // kotlin.uuid.Uuid
fun interface ADARClock  { fun nowMillis(): Long; companion object { val System: ADARClock } }

// ---- session (supplied by the app's auth layer; never contains tokens) ----
@Serializable sealed interface ADARSession {
    val epoch: Long                                         // increments on every change
    @Serializable @SerialName("anonymous") data class Anonymous(override val epoch: Long = 0) : ADARSession
    @Serializable @SerialName("authenticated") data class Authenticated(
        override val epoch: Long,
        val subjectRef: String,                             // opaque, non-PII
        val permissions: Set<String>,
        val authenticatedAtMillis: Long,
        val expiresAtMillis: Long?,
    ) : ADARSession
}
fun interface SessionProvider { fun session(): StateFlow<ADARSession>; companion object { val Anonymous: SessionProvider } }

// ---- access requirements (shared by capabilities + destinations) ----
@Serializable enum class AuthRequirement { NONE, AUTHENTICATED, RECENTLY_AUTHENTICATED }
@Serializable data class AccessRequirement(
    val authentication: AuthRequirement = AuthRequirement.NONE,
    val permissions: Set<String> = emptySet(),
    val recentAuthMaxAgeMillis: Long = 300_000,
) { companion object { val None: AccessRequirement } }

@Serializable enum class SideEffect { READ_ONLY, REVERSIBLE, SENSITIVE, FINANCIAL_OR_IRREVERSIBLE }

// ---- data classification (ADR-0013) ----
@Serializable enum class DataClassification { PUBLIC, INTERNAL, PERSONAL, SENSITIVE, SECRET }
@OptIn(ExperimentalSerializationApi::class)
@SerialInfo @Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
annotation class Classified(val level: DataClassification)
/** Removes every property whose effective classification > max. Unannotated = default. SECRET always removed. */
fun redact(element: JsonElement, schema: SerialDescriptor, max: DataClassification,
           default: DataClassification = DataClassification.PERSONAL): JsonElement

// ---- navigation types ----
class DestinationKey<P>(val id: String, val params: KSerializer<P>) {
    operator fun invoke(params: P): Destination
}
operator fun DestinationKey<Unit>.invoke(): Destination
@Serializable data class Destination(val id: String, val params: JsonElement)
@Serializable data class BackStackEntry(val instanceId: String, val destination: Destination)
@Serializable data class NavigationState(val backStack: List<BackStackEntry>) { val top: BackStackEntry? }
@Serializable sealed interface NavigationRequest {
    @Serializable @SerialName("push")    data class Push(val destination: Destination) : NavigationRequest
    @Serializable @SerialName("replace") data class Replace(val destination: Destination) : NavigationRequest
    @Serializable @SerialName("pop")     data object Pop : NavigationRequest
    @Serializable @SerialName("popTo")   data class PopTo(val instanceId: String, val inclusive: Boolean = false) : NavigationRequest
    @Serializable @SerialName("resetTo") data class ResetTo(val destination: Destination) : NavigationRequest
}

// ---- capabilities: typed key + result ----
class CapabilityKey<I, O>(val id: String, val input: KSerializer<I>, val output: KSerializer<O>, val version: Int = 1) {
    fun command(input: I, idempotencyKey: String? = null, supersedeKey: String? = null): ADARCommand.Invoke
}
@Serializable sealed interface CapabilityResult<out O> {
    @Serializable @SerialName("success") data class Success<O>(val value: O) : CapabilityResult<O>
    @Serializable @SerialName("failure") data class Failure(val error: ADARError) : CapabilityResult<Nothing>
}

// ---- commands (pure data; ADR-0001, ADR-0008) ----
@Serializable sealed interface ADARCommand {
    @Serializable @SerialName("invoke") data class Invoke(
        val capabilityId: String,
        val input: JsonElement,
        val inputVersion: Int,
        val idempotencyKey: String? = null,   // REQUIRED by runtime for FINANCIAL_OR_IRREVERSIBLE
        val supersedeKey: String? = null,     // READ_ONLY only: latest-wins per screen instance
    ) : ADARCommand
    @Serializable @SerialName("navigate") data class Navigate(val request: NavigationRequest) : ADARCommand
    @Serializable @SerialName("emit") data class EmitScreenEvent(    // agent origin only (allowlisted)
        val instanceId: String, val eventType: String, val payload: JsonElement,
    ) : ADARCommand
}

// ---- state protocol ----
data class ADARScreenSnapshot<out S : ADARScreenState>(
    val instanceId: String, val screenId: String, val revision: Long, val state: S,
    val lastUpdateId: String?, val lastCorrelationId: String?,
)
data class ADARStateUpdate<S : ADARScreenState>(
    val updateId: String, val correlationId: String, val instanceId: String,
    val revision: Long, val baseRevision: Long, val state: S, val source: UpdateSource,
)
@Serializable enum class UpdateSource { INITIAL, EVENT, CAPABILITY_RESULT, AGENT_PROPOSAL, RESTORATION }

@Serializable enum class OperationPhase { AWAITING_CONFIRMATION, RUNNING, SUCCEEDED, FAILED, OUTCOME_UNKNOWN }
@Serializable data class OperationStatus(
    val correlationId: String, val capabilityId: String, val sideEffect: SideEffect,
    val phase: OperationPhase, val detached: Boolean,          // detached = origin screen disposed
)
data class ADARApplicationState(
    val revision: Long,
    val lifecycle: AppLifecycle,
    val session: ADARSession,
    val connectivity: Connectivity,
    val navigation: NavigationState,
    val operations: List<OperationStatus>,                     // side-effecting only; last limits.retainedOperations
)

// ---- effects ----
sealed interface ADARBuiltInEffect : ADARAppEffect {
    data class ErrorOccurred(val error: ADARError) : ADARBuiltInEffect
    data class ConfirmationRequired(                            // Phase 2
        val confirmationId: String, val capabilityId: String, val sideEffect: SideEffect,
        val summary: String,                                    // produced by Capability.confirmationSummary, never by a model
    ) : ADARBuiltInEffect
}

// ---- errors (spec §12) ----
@Serializable enum class CancellationScope { UI, BUSINESS }
@Serializable enum class DenialReason { UNKNOWN_CAPABILITY, NOT_AUTHENTICATED, REAUTH_REQUIRED, MISSING_PERMISSION,
    SESSION_INVALID, AGENT_NOT_ALLOWED, AUTHORIZER_DENIED, CONFIRMATION_DECLINED, DESTINATION_NOT_REGISTERED }
@Serializable sealed interface ADARError {
    val retryable: Boolean
    @Serializable @SerialName("inferenceUnavailable") data class InferenceUnavailable(val providerId: String?, val reason: String, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("invalidModelOutput") data class InvalidModelOutput(val providerId: String?, val violations: List<String>, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("capabilityFailed") data class CapabilityExecutionFailed(val capabilityId: String, val code: String, override val retryable: Boolean) : ADARError
    @Serializable @SerialName("unauthorized") data class UnauthorizedOperation(val subject: String, val reason: DenialReason, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("stale") data class StaleStateUpdate(val instanceId: String, val expectedRevision: Long, val actualRevision: Long, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("timeout") data class ExecutionTimeout(val operation: String, val timeoutMillis: Long, val outcomeUnknown: Boolean, override val retryable: Boolean = !outcomeUnknown) : ADARError
    @Serializable @SerialName("cancelled") data class OperationCancelled(val correlationId: String, val scope: CancellationScope, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("unsupported") data class UnsupportedEvent(val eventType: String, val route: String?, override val retryable: Boolean = false) : ADARError
    @Serializable @SerialName("network") data class NetworkUnavailable(override val retryable: Boolean = true) : ADARError
    @Serializable @SerialName("schema") data class SchemaValidationFailed(val schema: String, val detail: String, override val retryable: Boolean = false) : ADARError
}
class ADARException(val error: ADARError) : Exception(error.toString())

// ---- interaction outcome (emitted via telemetry; spec "ADARExecutionResult") ----
@Serializable enum class InteractionOutcome { COMPLETED, FAILED, CANCELLED, REJECTED }
@Serializable data class ADARExecutionResult(
    val correlationId: String, val outcome: InteractionOutcome, val strategy: StrategyKind?,
    val commandCount: Int, val errors: List<ADARError>, val durationMillis: Long,
)

// ---- intelligence contracts (Phase 3; live here so runtime never depends on agent) ----
enum class IntentComplexity { SIMPLE, AMBIGUOUS, COMPLEX }
sealed interface EventClass {
    data object Deterministic : EventClass
    data class Intent(
        val complexity: IntentComplexity = IntentComplexity.SIMPLE,
        val privacy: DataClassification = DataClassification.PERSONAL,   // highest class of data involved
    ) : EventClass
}
@Serializable enum class StrategyKind { DETERMINISTIC, LOCAL_AGENT, CLOUD_AGENT, HYBRID_AGENT }
/** Shared by routing (security) and context redaction (context); lives here to keep those modules independent. */
data class CloudPolicy(val enabled: Boolean = false, val maxClassification: DataClassification = DataClassification.INTERNAL)

data class ADARContext(                                     // spec "ApplicationContext" (ADR-0011)
    val application: ApplicationContext,
    val navigation: NavigationContext,
    val screen: ScreenContext?,
    val interaction: InteractionContext,
)
data class ApplicationContext(val applicationId: String, val lifecycle: AppLifecycle, val connectivity: Connectivity,
                              val authenticated: Boolean, val permissions: Set<String>, val localeTag: String)
data class NavigationContext(val current: Destination?, val backStackIds: List<String>, val agentDestinations: List<SchemaRef>)
data class ScreenContext(val instanceId: String, val screenId: String, val revision: Long,
                         val state: JsonElement, val stateSchema: SerialDescriptor, val agentEvents: List<SchemaRef>)
data class InteractionContext(val correlationId: String, val trigger: ADAREventEnvelope, val step: Int,
                              val priorSteps: List<InteractionStep>)
data class InteractionStep(val command: ADARCommand, val succeeded: Boolean, val result: JsonElement?, val error: ADARError?)
data class SchemaRef(val id: String, val schema: SerialDescriptor)   // destination id or event serial name

interface ExecutionStrategy {
    val kind: StrategyKind
    /** Proposes; never executes. Must not throw except CancellationException. */
    suspend fun execute(event: ADAREventEnvelope, context: ADARContext): ExecutionResult
}
sealed interface ExecutionResult {
    data class Proposal(val commands: List<ADARCommand>, val decision: DecisionRecord?) : ExecutionResult
    data class Failed(val error: ADARError, val decision: DecisionRecord?) : ExecutionResult
}
@Serializable data class DecisionRecord(
    val strategy: StrategyKind, val providerId: String?, val modelVersion: String?,
    val templateId: String?, val templateVersion: Int?, val contextRef: String?,   // contextRef = SHA-256 of sanitized context
    val response: JsonElement?,                                                    // structured, already validated output
    val latencyMillis: Long,
)
```

### 4.2 adar-observability (`io.github.achakri.adar.observability`)

```kotlin
enum class DiagnosticLevel { OFF, ERRORS, STANDARD, VERBOSE }

fun interface ADARTelemetry { fun record(event: TelemetryEvent); companion object { val None: ADARTelemetry } }

/** Never carries payloads, state values, prompts, or user text. Only ids, types, enums, durations, counts. */
sealed interface TelemetryEvent {
    val timestampMillis: Long; val correlationId: String?; val level: DiagnosticLevel
    data class EventAccepted(…, val eventId: String, val eventType: String, val source: EventSource, val route: String?, val queueDepth: Int)
    data class EventRejected(…, val eventId: String, val eventType: String, val error: ADARError)
    data class StateCommitted(…, val instanceId: String, val screenId: String, val revision: Long, val source: UpdateSource, val reduceNanos: Long)
    data class StrategySelected(…, val eventType: String, val chain: List<StrategyKind>)
    data class InferenceCompleted(…, val providerId: String, val modelVersion: String?, val latencyMillis: Long, val success: Boolean)
    data class AuthorizationDecided(…, val subject: String, val origin: String, val allowed: Boolean, val reason: DenialReason?)
    data class CapabilityCompleted(…, val capabilityId: String, val attempt: Int, val latencyMillis: Long, val success: Boolean, val sideEffect: SideEffect)
    data class NavigationDecided(…, val request: String, val destinationId: String?, val accepted: Boolean, val reason: DenialReason?)
    data class ExecutionFailed(…, val error: ADARError)
    data class Cancelled(…, val scope: CancellationScope)
    data class FallbackUsed(…, val from: StrategyKind?, val to: StrategyKind?, val error: ADARError)
    data class InteractionCompleted(…, val result: ADARExecutionResult)
}
/** Level filter applied by the runtime before calling the app sink. ERRORS = Rejected/Failed/Fallback/Authorization denials. */
fun ADARTelemetry.filtered(level: DiagnosticLevel): ADARTelemetry

// Replay recording (Phase 5). Sanitized by the runtime using @Classified before record().
@Serializable sealed interface RecordedEntry {
    @Serializable @SerialName("header") data class Header(val protocol: Int, val applicationId: String, val sdkVersion: String, val schemaVersions: Map<String, Int>) : RecordedEntry
    @Serializable @SerialName("input") data class Input(val envelope: ADAREventEnvelope) : RecordedEntry
    @Serializable @SerialName("result") data class Result(val correlationId: String, val instanceId: String?, val capabilityId: String, val result: JsonElement) : RecordedEntry
    @Serializable @SerialName("decision") data class Decision(val correlationId: String, val record: DecisionRecord, val commands: List<ADARCommand>) : RecordedEntry
    @Serializable @SerialName("commit") data class Commit(val instanceId: String, val revision: Long, val stateHash: String) : RecordedEntry
}
fun interface EventRecorder { fun record(entry: RecordedEntry) }
```

(`…` stands for the three common properties.)

### 4.3 adar-state (`io.github.achakri.adar.state`)

```kotlin
fun interface StateProjector<S, E> { fun reduce(current: S, event: E): StateTransition<S> }

data class StateTransition<S>(
    val state: S,
    val effects: List<ADARAppEffect> = emptyList(),
    val commands: List<ADARCommand> = emptyList(),   // ADR-0008
)

/** App-defined invariants ("state schema validation"). Empty list = valid. Must be pure and fast. */
fun interface StateValidator<S> { fun validate(state: S): List<String> }

@InternalADARApi
class ScreenStateStore<S : ADARScreenState>(
    instanceId: String, screenId: String, initial: S, validator: StateValidator<S>?,
) {
    val snapshot: StateFlow<ADARScreenSnapshot<S>>
    /** Single-writer. Rejects if baseRevision != current.revision or revision != baseRevision+1 (StaleStateUpdate)
     *  or validator fails (SchemaValidationFailed). */
    fun commit(update: ADARStateUpdate<S>): CommitResult<S>
}
sealed interface CommitResult<out S : ADARScreenState> {
    data class Committed<S : ADARScreenState>(val snapshot: ADARScreenSnapshot<S>) : CommitResult<S>
    data class Rejected(val error: ADARError) : CommitResult<Nothing>
}
```

"Partial updates" are reducer `copy()` calls on immutable data classes. There is no JSON patch protocol, and nothing outside a reducer can write state.

### 4.4 adar-navigation (`io.github.achakri.adar.navigation`)

```kotlin
data class DestinationSpec(
    val key: DestinationKey<*>,
    val access: AccessRequirement = AccessRequirement.None,
    val agentExposed: Boolean = false,
)
enum class NavigationOrigin { USER, REDUCER, AGENT, DEEP_LINK, SYSTEM }
fun interface NavigationGuard {
    /** null = allow. */
    fun check(spec: DestinationSpec, origin: NavigationOrigin, session: ADARSession): ADARError.UnauthorizedOperation?
}
fun interface DeepLinkResolver { fun resolve(uri: String): Destination? }

class NavigationCoordinator(destinations: List<DestinationSpec>, guards: List<NavigationGuard>, ids: IdGenerator) {
    /** Pure. Validates destination registered + params decode, applies guards, returns new back stack. */
    fun reduce(state: NavigationState, request: NavigationRequest, origin: NavigationOrigin, session: ADARSession): NavigationOutcome
}
sealed interface NavigationOutcome {
    data class Accepted(val state: NavigationState, val added: List<BackStackEntry>, val removed: List<BackStackEntry>) : NavigationOutcome
    data class Rejected(val error: ADARError) : NavigationOutcome
}
```

Back-stack rules:

- `Pop` on a single entry returns `Rejected(UnsupportedEvent)`. Platform back then leaves the app.
- `PopTo` with an unknown id is rejected.
- `Replace` swaps the top entry.
- `ResetTo` clears the stack and leaves one entry.
- Instance ids come from `IdGenerator`.

### 4.5 adar-capabilities (`io.github.achakri.adar.capabilities`)

```kotlin
enum class ConfirmationRequirement { NEVER, WHEN_AGENT_INITIATED, ALWAYS }
enum class AgentExposure { HIDDEN, PROPOSABLE }
enum class AuditPolicy { NONE, METADATA, METADATA_WITH_REDACTED_INPUT }
enum class CommandOrigin { REDUCER, AGENT }
data class RetryPolicy(val maxAttempts: Int = 1, val initialDelay: Duration = 200.milliseconds, val multiplier: Double = 2.0) {
    companion object { val None: RetryPolicy }
}

class CapabilityDescriptor<I, O>(
    val key: CapabilityKey<I, O>,
    val description: String,
    val sideEffect: SideEffect,
    val access: AccessRequirement = AccessRequirement(AuthRequirement.AUTHENTICATED),
    val confirmation: ConfirmationRequirement = defaultConfirmation(sideEffect),  // FINANCIAL→ALWAYS, SENSITIVE→WHEN_AGENT_INITIATED, else NEVER
    val timeout: Duration = 10.seconds,
    val retry: RetryPolicy = RetryPolicy.None,
    val audit: AuditPolicy = AuditPolicy.METADATA,
    val agentExposure: AgentExposure = AgentExposure.HIDDEN,
) {
    val id: String                       // = key.id
    val inputSchema: SerialDescriptor    // = key.input.descriptor
    val outputSchema: SerialDescriptor   // = key.output.descriptor
    // init: require(sideEffect != FINANCIAL_OR_IRREVERSIBLE || confirmation == ALWAYS)
    //       require(retry.maxAttempts == 1 || sideEffect == READ_ONLY)   // non-read retries only via idempotency at runtime, see §5
}

interface Capability<I, O> {
    val descriptor: CapabilityDescriptor<I, O>
    /** Domain constraints; pure; empty = valid. */
    fun validate(input: I): List<String> = emptyList()
    /** Human-readable confirmation text built from validated input (never from model text). */
    fun confirmationSummary(input: I): String = descriptor.description
    /** Must not throw for expected failures; return Failure. Exceptions → CapabilityExecutionFailed("exception"). */
    suspend fun execute(input: I, context: CapabilityContext): CapabilityResult<O>
}
data class CapabilityContext(
    val correlationId: String, val idempotencyKey: String?, val origin: CommandOrigin,
    val sessionEpoch: Long, val attempt: Int,
)
interface CapabilityProvider { val capabilities: List<Capability<*, *>> }
interface CapabilityCatalog {                   // read-only view given to the agent
    val descriptors: List<CapabilityDescriptor<*, *>>
    fun descriptor(id: String): CapabilityDescriptor<*, *>?
}
class CapabilityRegistry(capabilities: Collection<Capability<*, *>>) : CapabilityCatalog {   // duplicate id → IllegalArgumentException
    fun capability(id: String): Capability<*, *>?
}
```

Capabilities get authentication through their own repositories in the domain and data layer. ADAR never handles tokens.

### 4.6 adar-security (`io.github.achakri.adar.security`)

```kotlin
sealed interface PolicyDecision {
    data object Allow : PolicyDecision
    data class RequireConfirmation(val reason: String) : PolicyDecision
    data class Deny(val error: ADARError.UnauthorizedOperation) : PolicyDecision
}
fun interface CapabilityAuthorizer {
    /** App-specific rules (feature flags, roles). null = no opinion. Any Deny wins. */
    fun authorize(descriptor: CapabilityDescriptor<*, *>, origin: CommandOrigin, session: ADARSession): PolicyDecision.Deny?
}
enum class DeviceTier { LOW, STANDARD, HIGH }
data class RoutingInput(
    val eventClass: EventClass.Intent, val connectivity: Connectivity,
    val available: Set<StrategyKind>,             // strategies registered AND reporting available
    val cloudPolicy: CloudPolicy, val cloudBudgetExhausted: Boolean, val deviceTier: DeviceTier,
)
data class RoutingDecision(val chain: List<StrategyKind>)   // non-empty; always ends with DETERMINISTIC

class PolicyEngine(authorizers: List<CapabilityAuthorizer>, clock: ADARClock) {
    fun authorize(descriptor: CapabilityDescriptor<*, *>, origin: CommandOrigin, session: ADARSession, currentEpoch: Long, commandEpoch: Long): PolicyDecision
    fun checkAccess(subject: String, access: AccessRequirement, session: ADARSession): ADARError.UnauthorizedOperation?
    fun route(input: RoutingInput): RoutingDecision
    fun asNavigationGuard(): NavigationGuard      // checkAccess(spec.access) + AGENT origin requires spec.agentExposed
}
```

Routing table for `route`. It is deterministic, and no model takes part in it.

```
localOk = LOCAL_AGENT in available && deviceTier != LOW
cloudOk = CLOUD_AGENT in available && cloudPolicy.enabled && connectivity == ONLINE
          && eventClass.privacy <= cloudPolicy.maxClassification && !cloudBudgetExhausted
SIMPLE    -> [LOCAL_AGENT if localOk] ++ [CLOUD_AGENT if cloudOk && !localOk] ++ [DETERMINISTIC]
AMBIGUOUS -> (localOk && cloudOk && HYBRID_AGENT in available) ? [HYBRID_AGENT, DETERMINISTIC]
             : [LOCAL_AGENT if localOk] ++ [CLOUD_AGENT if cloudOk] ++ [DETERMINISTIC]
COMPLEX   -> [CLOUD_AGENT if cloudOk] ++ [LOCAL_AGENT if localOk] ++ [DETERMINISTIC]
```

### 4.7 adar-runtime (`io.github.achakri.adar.runtime`)

```kotlin
interface ADARApplicationRuntime {
    val applicationState: StateFlow<ADARApplicationState>
    /** Idempotent. Launches lanes, subscribes session, pushes startDestination. */
    fun start()
    /** instanceId = BackStackEntry.instanceId (spec's "screenId"; ADR-0011). Throws ADARException(UnsupportedEvent) if unknown. */
    fun observeScreen(screenId: String): StateFlow<ADARScreenSnapshot<*>>
    /** Untyped handle; use ScreenDefinition.attach for the typed one. Throws if unknown. */
    fun attach(instanceId: String): ADARScreen<*, *>
    /** Suspends only until accepted into the target lane (ADR-0004). */
    suspend fun dispatch(event: ADAREventEnvelope)
    suspend fun navigate(destination: Destination)                // = navigate(NavigationRequest.Push(destination))
    suspend fun navigate(request: NavigationRequest)
    suspend fun cancel(correlationId: String)
    suspend fun resolveConfirmation(confirmationId: String, approved: Boolean)   // Phase 2
    suspend fun shutdown()
}

object ADAR { fun create(configure: ADARConfigBuilder.() -> Unit): ADARApplicationRuntime }

class ADARConfigBuilder internal constructor() {
    var applicationId: String
    var startDestination: Destination
    var unauthenticatedDestination: Destination?      = null                       // Phase 2: ResetTo on logout
    var sessionProvider: SessionProvider              = SessionProvider.Anonymous
    var dispatchers: ADARDispatchers                  = ADARDispatchers.Default
    var clock: ADARClock                              = ADARClock.System
    var ids: IdGenerator                              = IdGenerator.Random
    var telemetry: ADARTelemetry                      = ADARTelemetry.None
    var diagnosticLevel: DiagnosticLevel              = DiagnosticLevel.ERRORS
    var limits: RuntimeLimits                         = RuntimeLimits()
    var strictMode: Boolean                           = false                      // throw on programming errors (tests/debug)
    var recorder: EventRecorder?                      = null                       // Phase 5
    var restoredState: String?                        = null                       // Phase 2 (from ADARPlatformBridge.saveState)
    fun registerScreen(definition: ScreenDefinition<*, *, *>)
    fun registerCapability(capability: Capability<*, *>)
    fun registerCapability(provider: CapabilityProvider)
    fun authorizer(authorizer: CapabilityAuthorizer)                               // Phase 2
    fun navigationGuard(guard: NavigationGuard)                                    // Phase 2
    fun deepLinks(resolver: DeepLinkResolver)                                      // Phase 2
    fun intentRule(rule: IntentRule)                                               // Phase 3
    @ADARExtensionApi fun strategy(strategy: ExecutionStrategy)                    // Phase 3
    @ADARExtensionApi var routing: RoutingConfig                                   // Phase 3
}
data class ADARDispatchers(val main: CoroutineDispatcher, val default: CoroutineDispatcher) {
    companion object { val Default: ADARDispatchers }   // main = Dispatchers.Main, default = Dispatchers.Default
}
data class RuntimeLimits(
    val maxConcurrentOperations: Int = 8,
    val dedupWindow: Int = 512,
    val confirmationTimeout: Duration = 2.minutes,
    val maxAgentSteps: Int = 4,
    val retainedOperations: Int = 20,
    val idempotencyCacheTtl: Duration = 5.minutes,
    val shutdownGrace: Duration = 2.seconds,
)
data class RoutingConfig(val cloudPolicy: CloudPolicy = CloudPolicy(), val deviceTier: DeviceTier = DeviceTier.STANDARD,
                         val localTimeout: Duration = 2.seconds, val cloudTimeout: Duration = 8.seconds,
                         val maxCloudCallsPerSession: Int = 50)

// ---- screen registry ----
class ScreenDefinition<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor(/* builder output */) {
    val destination: DestinationKey<P>
    val screenId: String                    // = destination.id
    val stateSerializer: KSerializer<S>
    val eventSerializer: KSerializer<E>
    val stateSchemaVersion: Int
    val eventSchemaVersion: Int
    /** Typed handle; throws IllegalArgumentException if the instance belongs to another definition. */
    fun attach(runtime: ADARApplicationRuntime, instanceId: String): ADARScreen<S, E>
}
fun <P, S : ADARScreenState, E : ADARScreenEvent> screenDefinition(
    destination: DestinationKey<P>, state: KSerializer<S>, events: KSerializer<E>,
    build: ScreenBuilder<P, S, E>.() -> Unit,
): ScreenDefinition<P, S, E>

class ScreenBuilder<P, S : ADARScreenState, E : ADARScreenEvent> internal constructor() {
    var stateSchemaVersion: Int = 1
    var eventSchemaVersion: Int = 1
    var access: AccessRequirement = AccessRequirement.None
    var agentExposed: Boolean = false                                   // Phase 3
    fun initialState(factory: (params: P) -> S)                         // required
    fun reducer(projector: StateProjector<S, E>)                        // required
    fun <O> onResult(capability: CapabilityKey<*, O>, map: (CapabilityResult<O>) -> E?)
    fun onLifecycle(map: (ScreenLifecycle) -> E?)
    fun validate(validator: StateValidator<S>)
    var persistState: Boolean = false                                   // Phase 2; restoration of this screen's state
    fun classify(classifier: (E) -> EventClass)                         // Phase 3; default Deterministic
    fun agentEvents(vararg events: KSerializer<out E>)                  // Phase 3; allowlist for EmitScreenEvent
    fun intentFallback(map: (event: E, error: ADARError) -> E?)         // Phase 3
}

// ---- typed handle (Compose uses directly; Swift via watch) ----
@ObjCName("ADARScreenHandle", exact = true)
class ADARScreen<S : ADARScreenState, E : ADARScreenEvent> internal constructor(/* … */) {
    val instanceId: String
    val screenId: String
    val state: StateFlow<S>
    val currentState: S
    val effects: Flow<ADARAppEffect>                 // single consumer; buffered 16, DROP_OLDEST
    val isActive: Boolean                            // false after the instance is disposed
    /** Non-suspending, ordered (lane trySend). Returns the new correlationId. No-op + telemetry if inactive. */
    fun send(event: E): String
    fun send(event: E, correlationId: String)
    fun cancel(correlationId: String)
    fun lifecycle(phase: ScreenLifecycle)
    /** Callbacks on ADARDispatchers.main. onState fires immediately with currentState. */
    fun watch(onState: (S) -> Unit, onEffect: (ADARAppEffect) -> Unit): ADARSubscription
}
fun interface ADARSubscription { fun close() }

/** Non-suspending entry points for platform adapters (Swift, Compose callbacks). */
class ADARPlatformBridge(runtime: ADARApplicationRuntime) {
    fun watchApplication(onChange: (ADARApplicationState) -> Unit): ADARSubscription
    fun navigate(request: NavigationRequest)
    fun popTo(instanceId: String)                    // = navigate(PopTo(instanceId))
    fun appLifecycle(state: AppLifecycle)
    fun connectivity(state: Connectivity)
    fun resolveConfirmation(confirmationId: String, approved: Boolean)    // Phase 2
    fun openDeepLink(uri: String)                                         // Phase 2
    fun saveState(): String                                               // Phase 2 (navigation + opted-in screen state)
}

// ---- deterministic intent handling (Phase 3) ----
fun interface IntentRule {
    /** Return commands if this rule handles the intent, else null. Pure, no I/O. */
    fun match(event: ADAREventEnvelope, context: ADARContext): List<ADARCommand>?
}
class DeterministicStrategy(rules: List<IntentRule>) : ExecutionStrategy   // Failed(UnsupportedEvent) when no rule matches
```

Internal classes in the runtime are not public API. Use these names so reviews stay easy:

- `DefaultADARRuntime`
- `AppLane`
- `ScreenInstance`, which holds the lane, the store, the scope, the effect channel, the dedup LRU and the supersede map
- `LaneMessage`, with the cases `Event(envelope, decoded: Any?)` and `Result(...)`
- `ExecutionManager`
- `InteractionRunner` (Phase 3)
- `LruSet`

### 4.8 adar-context (`io.github.achakri.adar.context`) — Phase 3

```kotlin
enum class InferenceTarget { LOCAL, CLOUD }
data class ContextBudget(val maxChars: Int = 6_000, val maxPriorSteps: Int = 3, val maxStringLength: Int = 500)
data class AgentContext(val payload: JsonObject, val contextRef: String, val redactedFields: Int, val truncated: Boolean)
class ContextManager(cloudPolicy: CloudPolicy, budget: ContextBudget = ContextBudget()) {
    /** LOCAL: redact > SENSITIVE. CLOUD: redact > cloudPolicy.maxClassification. Always drop SECRET.
     *  Truncates strings, keeps last maxPriorSteps, enforces maxChars, wraps user/retrieved text as untrusted data. */
    fun build(context: ADARContext, target: InferenceTarget): AgentContext
}
```
### 4.9 adar-inference (`io.github.achakri.adar.inference`) — interfaces and mock in Phase 3, providers in Phase 4

```kotlin
enum class ProviderKind { LOCAL, CLOUD, MOCK }
data class ProviderInfo(val id: String, val kind: ProviderKind, val modelVersion: String?)
enum class InferenceTask { CLASSIFY_INTENT, EXTRACT, PLAN }
data class InferenceRequest(
    val requestId: String, val task: InferenceTask,
    val templateId: String, val templateVersion: Int,
    val instructions: String,            // fixed template text (trusted)
    val input: JsonObject,               // AgentContext.payload (sanitized; untrusted parts delimited)
    val outputSchema: JsonObject,        // JSON Schema generated from AgentProposal serializer
    val maxOutputTokens: Int = 512, val timeout: Duration,
)
sealed interface InferenceResult {
    data class Success(val output: JsonElement, val info: ProviderInfo, val latencyMillis: Long) : InferenceResult
    data class Failure(val error: ADARError, val info: ProviderInfo) : InferenceResult   // InferenceUnavailable / ExecutionTimeout / NetworkUnavailable
}
interface InferenceProvider {
    val info: ProviderInfo
    suspend fun isAvailable(): Boolean
    suspend fun generate(request: InferenceRequest): InferenceResult
}
interface LocalInferenceProvider : InferenceProvider
interface CloudInferenceProvider : InferenceProvider       // MUST call the app's backend proxy; no vendor keys in app
class FallbackInferenceProvider(providers: List<InferenceProvider>) : InferenceProvider   // first Success wins
class MockInferenceProvider(info: ProviderInfo = …, respond: suspend (InferenceRequest) -> InferenceResult) : LocalInferenceProvider, CloudInferenceProvider
fun SerialDescriptor.toJsonSchema(): JsonObject           // subset: object, array, string, number, integer, boolean, enum, sealed (oneOf + "type" const)

/** Native bridge for Swift/Android engines; Kotlin wraps it with suspendCancellableCoroutine. */
interface NativeInferenceEngine {
    val info: ProviderInfo
    fun isAvailable(): Boolean
    fun generate(requestJson: String, callback: NativeInferenceCallback): NativeCancellable
}
interface NativeInferenceCallback { fun onSuccess(outputJson: String); fun onError(code: String, message: String) }
fun interface NativeCancellable { fun cancel() }
class NativeLocalInferenceProvider(engine: NativeInferenceEngine) : LocalInferenceProvider
```

### 4.10 adar-agent (`io.github.achakri.adar.agent`) — Phase 3

```kotlin
@Serializable data class AgentProposal(val confidence: Double, val actions: List<ProposedAction>)   // model output schema
@Serializable sealed interface ProposedAction {
    @Serializable @SerialName("invoke")   data class InvokeCapability(val capabilityId: String, val arguments: JsonObject) : ProposedAction
    @Serializable @SerialName("navigate") data class Navigate(val destinationId: String, val params: JsonObject) : ProposedAction
    @Serializable @SerialName("emit")     data class EmitEvent(val eventType: String, val payload: JsonObject) : ProposedAction
}
class ProposalValidator(catalog: CapabilityCatalog, maxActions: Int = 3) {
    /** All-or-nothing. Strict decode of arguments with each capability's input serializer + Capability.validate is
     *  re-run by ExecutionManager; here: catalog membership, PROPOSABLE, destination ∈ context.navigation.agentDestinations
     *  + params decode, eventType ∈ context.screen.agentEvents + payload decode, confidence in [0,1]. */
    fun validate(proposal: AgentProposal, context: ADARContext): ValidationOutcome
}
sealed interface ValidationOutcome {
    data class Valid(val commands: List<ADARCommand>, val confidence: Double) : ValidationOutcome
    data class Invalid(val error: ADARError.InvalidModelOutput) : ValidationOutcome
}
data class PromptTemplate(val id: String, val version: Int, val task: InferenceTask, val instructions: String)
class PromptTemplates(val classify: PromptTemplate, val plan: PromptTemplate) { companion object { val Default: PromptTemplates } }

class ApplicationAgent(catalog: CapabilityCatalog, contextManager: ContextManager, templates: PromptTemplates,
                       validator: ProposalValidator, clock: ADARClock) {
    suspend fun propose(event: ADAREventEnvelope, context: ADARContext, provider: InferenceProvider,
                        target: InferenceTarget, timeout: Duration): ExecutionResult
}
class LocalAgentStrategy(agent: ApplicationAgent, provider: LocalInferenceProvider, timeout: Duration) : ExecutionStrategy
class CloudAgentStrategy(agent: ApplicationAgent, provider: CloudInferenceProvider, timeout: Duration) : ExecutionStrategy
class HybridAgentStrategy(local: LocalAgentStrategy, cloud: CloudAgentStrategy, escalationThreshold: Double = 0.7) : ExecutionStrategy
    // local first; escalate to cloud if local Failed or confidence < threshold; never both in parallel

enum class ExecutionMode { DETERMINISTIC, LOCAL, CLOUD, HYBRID }
enum class Behavior { REACTIVE }                       // only value in v1 (no autonomous loops)
class IntelligenceBuilder internal constructor() {
    var executionMode: ExecutionMode = ExecutionMode.DETERMINISTIC
    var behavior: Behavior = Behavior.REACTIVE
    var localProvider: LocalInferenceProvider? = null
    var cloudProvider: CloudInferenceProvider? = null
    var cloudPolicy: CloudPolicy = CloudPolicy()
    var contextBudget: ContextBudget = ContextBudget()
    var escalationThreshold: Double = 0.7
    var templates: PromptTemplates = PromptTemplates.Default
}
@OptIn(ADARExtensionApi::class)
fun ADARConfigBuilder.intelligence(configure: IntelligenceBuilder.() -> Unit)   // registers strategies + routing
```

The DSL wiring works like this:

- `executionMode = DETERMINISTIC` registers nothing.
- `LOCAL` requires `localProvider`.
- `CLOUD` requires `cloudProvider`.
- `HYBRID` requires both, and registers the Local, Cloud and Hybrid strategies.

A missing provider fails at `create` with `IllegalStateException`.

### 4.11 adar-testing (`io.github.achakri.adar.testing`)

```kotlin
fun runADARTest(configure: ADARConfigBuilder.() -> Unit, test: suspend ADARTestScope.() -> Unit)
    // runTest + StandardTestDispatcher for main/default, fixed clock (advances with virtual time),
    // sequential ids "id-1", "id-2"…, strictMode = true, RecordingTelemetry installed, runtime.start() called.
class ADARTestScope internal constructor(…) {
    val runtime: ADARApplicationRuntime
    val telemetry: List<TelemetryEvent>
    val session: MutableStateFlow<ADARSession>
    val testScope: TestScope
    suspend fun awaitIdle()
    fun top(): BackStackEntry
    fun <P, S : ADARScreenState, E : ADARScreenEvent> screen(definition: ScreenDefinition<P, S, E>): ADARScreen<S, E>  // attaches top
}
class FakeCapability<I, O>(override val descriptor: CapabilityDescriptor<I, O>,
                           val handler: suspend (I, CapabilityContext) -> CapabilityResult<O>) : Capability<I, O> {
    val invocations: List<Pair<I, CapabilityContext>>
}
/** Runs the event sequence twice from `initial`; asserts identical transitions (determinism) and returns them. */
fun <S, E> StateProjector<S, E>.reduceAll(initial: S, vararg events: E): List<StateTransition<S>>
/** Every concrete subclass has an explicit @SerialName starting with "$prefix." and round-trips. */
fun assertStableSerialNames(serializer: KSerializer<*>, prefix: String)
class InMemoryRecorder : EventRecorder { val entries: List<RecordedEntry> }                    // Phase 5
class Replayer(entries: List<RecordedEntry>) { suspend fun replay(configure: ADARConfigBuilder.() -> Unit): ReplayReport }  // Phase 5
data class ReplayReport(val commitsCompared: Int, val mismatches: List<String>)
```

---

## 5. Concurrency model

Ownership: every piece of mutable state has exactly one writer coroutine. There are no shared mutable structures without that rule or a mutex.

| State | Owner (single writer) | Readers |
|---|---|---|
| `ADARApplicationState` (including navigation and operations) | App-lane coroutine, through `MutableStateFlow` | Anyone, through `StateFlow` |
| Screen-instance map `Map<String, ScreenInstance>` | App lane; an immutable map swapped in a `MutableStateFlow` | `attach`, `observeScreen`, dispatch routing (lock-free reads) |
| Screen state (`ScreenStateStore`) | That instance's lane coroutine | UI, through `StateFlow` |
| Dedup LRU, supersede map | That instance's lane (and the app lane for app events) | None |
| In-flight jobs, idempotency map, pending confirmations | `ExecutionManager`, guarded by one `Mutex` | None |

Scopes and jobs:

```
runtimeScope = CoroutineScope(SupervisorJob() + dispatchers.default + CoroutineExceptionHandler(→ telemetry))
├── appLane            (launch; consumes Channel<AppMessage>(UNLIMITED))
├── operationsScope    (SupervisorJob child) ── side-effecting capability jobs (REVERSIBLE/SENSITIVE/FINANCIAL)
└── instanceScope[id]  (SupervisorJob child, one per back-stack entry)
     ├── lane          (consumes Channel<LaneMessage>(UNLIMITED))
     ├── READ_ONLY capability jobs
     └── agent interaction jobs (Phase 3)
```

- **Dispatchers.** Lanes, reducers and capability jobs run on `dispatchers.default`. `watch` callbacks and `ADARPlatformBridge.watchApplication` run on `dispatchers.main`. Compose collects on Main through `collectAsStateWithLifecycle`. Capabilities that do blocking I/O switch to their platform I/O dispatcher themselves.
- **Ordering.** Within one screen instance, everything is FIFO by arrival: UI events, lifecycle events and capability results. Reductions are strictly sequential, and revisions grow by exactly 1. The app lane is FIFO. There is no ordering across instances. A reducer's `Navigate` command is posted to the app lane after that reducer's commit. Results apply in arrival order. Use `supersedeKey` for latest-wins.
- **Concurrency limits.**
  - `Semaphore(limits.maxConcurrentOperations)` around `Capability.execute`.
  - Inference concurrency is 1 for local and 2 for cloud, each with its own semaphore inside the agent strategies.
  - The queue is unbounded and nothing warns about its depth. Nothing is dropped.
- **Cancellation by `correlationId`** (`runtime.cancel` / `ADARScreen.cancel`). `ExecutionManager` looks up the jobs tracked for that id and handles each by type:

  | Job state | Action | Delivered to the screen? |
  |---|---|---|
  | READ_ONLY, running | Cancel the coroutine | Yes, `Failure(OperationCancelled(UI))` through `onResult` |
  | Any side effect, queued or `AWAITING_CONFIRMATION` (not yet in `execute`) | Cancel; the operation becomes FAILED | Yes, `Failure(OperationCancelled(BUSINESS))` |
  | Side effect ≠ READ_ONLY, **inside `execute`** | **Not cancelled.** Telemetry `Cancelled(UI)` | Normal result when it finishes |
  | Agent interaction (inference in flight) | Cancel the inference and further steps | Yes, `intentFallback(event, OperationCancelled(UI))` |
  | Superseded READ_ONLY (same `supersedeKey`) | Cancel | **No**: dropped as `StaleStateUpdate` (telemetry only) |

- **Screen disposal**, which happens when an entry is popped or reset. In order:
  1. The entry is removed from the published navigation state.
  2. The instance is removed from the map.
  3. The lane channel is closed.
  4. `instanceScope` is cancelled, which cancels READ_ONLY and agent jobs silently.

  Side-effecting jobs keep running in `operationsScope`. Their outcome updates `ADARApplicationState.operations` (`detached = true`) and audit telemetry. **A submitted transaction is never assumed cancelled because its screen closed.**
- **Session change** (`SessionProvider` emits a new `epoch`). In order:
  1. Operations that are queued or awaiting confirmation and belong to an older epoch are cancelled (`SESSION_INVALID`).
  2. Running side effects continue.
  3. If the change is to `Anonymous` and `unauthenticatedDestination != null`, the runtime runs `ResetTo(unauthenticatedDestination)`, which disposes every instance.
  4. When the user changes, the idempotency cache is cleared and the agent budget reset.
- **Background.** On BACKGROUND, the runtime cancels in-flight agent interactions, and they take the fallback path. Lanes and capability jobs continue, because the OS decides process suspension. On FOREGROUND, the top screen gets nothing automatically; adapters send `ScreenLifecycle.APPEAR` again when the UI really reappears.
- **Shutdown.** In order:
  1. New posts are rejected.
  2. The runtime waits up to `shutdownGrace` for `operationsScope` children.
  3. `runtimeScope` is cancelled.
  4. The lifecycle becomes SHUTDOWN.

  Server-side idempotency covers any operation that is cut off here.
- **Timeouts.** Each capability attempt runs under `withTimeout(descriptor.timeout)`.
  - READ_ONLY: `ExecutionTimeout(outcomeUnknown = false)`.
  - Side-effecting: `ExecutionTimeout(outcomeUnknown = true)` and the operation phase becomes `OUTCOME_UNKNOWN`. The reducer must show a "verify" state, and the app reconciles through a READ_ONLY capability. A retry is allowed only with the same idempotency key.
- **Retries.** These follow the descriptor's `retry`, and only for READ_ONLY. Delays are `initialDelay * multiplier^n`. Only errors with `retryable == true` are retried.
- **Deduplication and idempotency.**
  1. A repeated `eventId` is dropped by the lane LRU.
  2. For side-effecting `Invoke`, the idempotency key is resolved:
     - FINANCIAL_OR_IRREVERSIBLE requires an explicit key, or the runtime fails with `SchemaValidationFailed`.
     - Other side-effecting commands without a key get `"$correlationId:$capabilityId:$index"`.
  3. A second invoke with the same `(capabilityId, idempotencyKey)` joins the in-flight `Deferred`. Within `idempotencyCacheTtl` it returns the cached result instead of executing again.
  4. The key is passed in `CapabilityContext` so the backend can enforce it, which is the authoritative layer.
  5. Reducers are expected to ignore repeated submits while `submitting == true`, as the sample shows.

---

## 6. Event / state protocol and versioning

- **Typed edges, JSON core** ([ADR-0001](adr/0001-typed-events-json-envelope.md)). App code only ever sees typed `S`, `E`, `I` and `O`. Envelopes, commands, results and recordings carry `JsonElement`, which is produced and consumed only through the registered `KSerializer`s. Decoding is the schema validation step. In-process, `LaneMessage.Event` may carry the already-decoded value, so the runtime never encodes and decodes its own messages twice. The JSON is still produced for recording and telemetry.
- **Stable names.** Every concrete event, state, effect and capability I/O class must have an explicit `@SerialName("<screenId>.<name>")` (or `"<capabilityId>.input"` and so on). `assertStableSerialNames` enforces this in the contract tests.
- **Versions.**
  - `ADARProtocol.ENVELOPE_VERSION` covers the envelope shape.
  - `ScreenDefinition.eventSchemaVersion` goes in `envelope.schemaVersion`.
  - `stateSchemaVersion` is used for restoration and recordings.
  - `CapabilityKey.version` goes in `Invoke.inputVersion`.

  The compatibility rule for v1 is an exact match, and a mismatch is rejected with `SchemaValidationFailed`. Phase 5 adds `migrate(fromVersion, JsonElement): JsonElement` hooks to `ScreenBuilder` and `CapabilityDescriptor`, and accepts versions from `minSupported` to `current`.
- **State updates.** Every commit is an `ADARStateUpdate` with `updateId`, `correlationId`, `instanceId`, `revision`, `baseRevision`, the typed state and the source. The store rejects stale updates (`baseRevision != current`). Within a lane this can only happen through programming errors, so it is a guarded invariant. Stale results across time are handled by supersede and cancellation (§5).
- **Separation.**
  - Screen state is UI state.
  - `ADARApplicationState` is runtime-owned application state.
  - Domain state stays in repositories.
  - Effects are a separate stream: a single-consumer channel per instance.
  - Navigation is runtime state reached through commands. It is never a flag in screen state.
  - Dialogs and snackbars are effects.

---

## 7. Errors and fallback

| Category | Typical origin | Fallback behaviour (deterministic) | UI sees |
|---|---|---|---|
| InferenceUnavailable | Provider down, not installed, budget exhausted | Next strategy in the routing chain; ends at DeterministicStrategy, then `intentFallback` | The screen's fallback event (for example "assistant unavailable") |
| InvalidModelOutput | Proposal does not decode or fails validation | Whole proposal discarded. No retry with the same provider. Next in chain (Hybrid: escalate to cloud) | Same as above |
| CapabilityExecutionFailed | Domain error or exception | Retry per policy (READ_ONLY); then `Failure` to `onResult`, or an `ErrorOccurred` effect if there is no mapper | The reducer's explicit error state |
| UnauthorizedOperation | Policy deny or guard | Never retried. REDUCER origin: `Failure` to `onResult`. AGENT origin: proposal rejected, then fallback. `SESSION_INVALID` or `NOT_AUTHENTICATED` on navigation: `ResetTo(unauthenticatedDestination)` if configured | An error state or a redirect |
| StaleStateUpdate | Superseded result, CAS mismatch | Dropped. Telemetry at VERBOSE. Store invariant violation: `strictMode` throws | Nothing |
| ExecutionTimeout | Capability, inference, confirmation | Capability: as a failure (`outcomeUnknown` for side effects). Inference: treated as InferenceUnavailable. Confirmation: `OperationCancelled(BUSINESS)` | Error or "verify" state |
| OperationCancelled | `cancel()`, disposal, logout | Per the §5 table | As in the table |
| UnsupportedEvent | Unknown eventType or route, disposed instance, Pop at root | Dropped with telemetry. `strictMode` throws for unknown eventType (a programming error) | Nothing |
| NetworkUnavailable | Capability or cloud | Capability: `Failure` (retryable, with no automatic queueing because v1 has no untriggered background work). Routing excludes cloud while OFFLINE | An error state with a retry affordance |
| SchemaValidationFailed | Envelope decode, input decode, validator, version mismatch | Event or command rejected, state unchanged, `ErrorOccurred` effect for commands. `strictMode` throws for reducer-produced invalid state | Error effect |

Invariant: no error path writes state except through a reducer handling a typed event. Invalid AI output therefore cannot reach state.

---

## 8. Security and authorization pipeline

`ExecutionManager.run(command, origin, originInstanceId, correlationId, commandEpoch)` handles each `ADARCommand.Invoke` in exactly this order. Steps are ordered cheap-to-expensive, and every denial comes before the system touches input or the user.

1. **Resolve** the capability by id. If it is unknown, the result is `Deny(UNKNOWN_CAPABILITY)`, which is deny-by-default.
2. *(Removed in Phase 2.)*
3. **`PolicyEngine.authorize`:**
   1. Session validity: `commandEpoch == currentEpoch`, and the session is not expired. Otherwise `SESSION_INVALID`.
   2. Authentication: `access.authentication`, which may need `RECENTLY_AUTHENTICATED` within the max age.
   3. Permissions: `access.permissions ⊆ session.permissions`.
   4. Origin: AGENT requires `agentExposure == PROPOSABLE` (`AGENT_NOT_ALLOWED`).
   5. App `CapabilityAuthorizer`s, where any Deny wins.
   6. Confirmation: `ALWAYS`, or `WHEN_AGENT_INITIATED && origin == AGENT`, leads to `RequireConfirmation`.
4. **Input schema.** Strict decode of `Invoke.input` with the key's input serializer. The `inputVersion` must match.
5. **Domain constraints.** `Capability.validate(input)`.
6. **Idempotency.** Resolve the key (§5), then join an in-flight call or return a cached result.
7. **Confirmation.** If required, the operation is parked as `AWAITING_CONFIRMATION`, and `ConfirmationRequired(confirmationId = ids.next(), summary = confirmationSummary(input))` is emitted to the origin screen. The operation waits up to `confirmationTimeout` for `resolveConfirmation`. Only `ADARApplicationRuntime` and `ADARPlatformBridge` can resolve; agents have no access. Declining gives `Deny(CONFIRMATION_DECLINED)`. After approval, step 3.1 runs again because the session may have changed.
8. **Audit (pre).** Telemetry `AuthorizationDecided`. The audit policy decides whether redacted input metadata is included.
9. **Execute.** Inside the semaphore, with timeout and retry, in `operationsScope` for side effects and in `instanceScope` for READ_ONLY.
10. **Result validation.** Encode `O` with the output serializer. A failure becomes `SchemaValidationFailed`.
11. **Audit (post).** Telemetry `CapabilityCompleted`, then deliver the result (§3 step 11).

Navigation requests go through `NavigationCoordinator.reduce` with these guards: registration and decoding of params, `PolicyEngine.asNavigationGuard()` (access, plus agent-exposed for AGENT origin), and app guards.

Mandatory rules and where each is enforced:

| Rule | Enforced by |
|---|---|
| Model is never an authorization authority | Policy runs after proposals, with an `origin` that the agent cannot set. The agent has no execute access (only `CapabilityCatalog`) and no runtime reference |
| No tokens in prompts | `ADARSession` has no tokens. Context comes only from screen state, redacted by classification. `SECRET` is always removed |
| No sensitive context to cloud without policy | `CloudPolicy.enabled = false` by default. Fields are redacted above `maxClassification`, and routing excludes cloud when `intent.privacy` exceeds it |
| Financial and irreversible operations | `confirmation == ALWAYS` is enforced at descriptor construction. An explicit idempotency key is required. Server authorization is the backend's job: the descriptor documents it, and the sample's fake backend checks the key |
| Prompt injection | User and retrieved text are put in `"untrusted"` JSON fields. Instructions are fixed templates. Output can only be an `AgentProposal`, and all of it is strictly decoded and re-validated. Agent-origin SENSITIVE operations always need confirmation. Event emission is allowlisted per screen. At most 3 actions per step and 4 steps |
| No model SQL or code execution | There are no such capabilities. Proposals can only reference registered capability ids |
| No API secrets in the app | `CloudInferenceProvider` must target the app backend proxy. This is reviewed in the Phase 5 security validation |
| Logging | Telemetry types structurally cannot carry payloads. The recorder sanitizes with `redact(…, INTERNAL)` |

---

## 9. Navigation integration

- Destinations are registered by `registerScreen`. A `DestinationSpec` is derived from the definition's `destination`, `access` and `agentExposed`.
- **A screen instance lives exactly as long as its back-stack entry**, not as long as its view ([ADR-0007](adr/0007-screen-lifetime-and-navigation-adapters.md)). Pushing creates the instance with `initialState(params)` at revision 0, source INITIAL, before the new navigation state is published, so UI attach can never race. Popping disposes the instance (§5).
- Deep links (Phase 2): the platform passes the URI to the bridge. The `DeepLinkResolver` returns a `Destination`, and the coordinator handles it as `ResetTo(start)` followed by `Push(dest)` with origin `DEEP_LINK` and the guards applied.
- Restoration (Phase 2): `NavigationState`, plus the state of screens that opt in (`ScreenBuilder.persistState = true`, Phase 2), is encoded to a string. This uses `ADARPlatformBridge.saveState(): String` and `ADARConfigBuilder.restoredState: String?`. Android stores it in `onSaveInstanceState` (cap 256 KB; above that, restore navigation only). iOS uses `@SceneStorage`. Only explicitly opted-in state persists.

---

## 10. Platform adapters

### 10.1 Compose adapter (`:adar-compose`, package `io.github.achakri.adar.compose`)

```kotlin
val LocalADARRuntime: ProvidableCompositionLocal<ADARApplicationRuntime>

@Composable fun ADARNavHost(runtime: ADARApplicationRuntime, modifier: Modifier = Modifier, destinations: ADARDestinations.() -> Unit)

class ADARDestinations internal constructor() {
    fun <P, S : ADARScreenState, E : ADARScreenEvent> screen(
        definition: ScreenDefinition<P, S, E>,
        content: @Composable (screen: ADARScreen<S, E>) -> Unit,
    )
}

@Composable fun <P, S : ADARScreenState, E : ADARScreenEvent> rememberADARScreen(
    runtime: ADARApplicationRuntime, definition: ScreenDefinition<P, S, E>, instanceId: String,
): ADARScreen<S, E>                                      // remember(instanceId) { definition.attach(runtime, instanceId) }

@Composable fun ADAREffects(screen: ADARScreen<*, *>, onEffect: suspend (ADARAppEffect) -> Unit)
    // LaunchedEffect(screen) + repeatOnLifecycle(STARTED) { screen.effects.collect(onEffect) }
```

How `ADARNavHost` behaves:

1. `val nav by runtime.applicationState.map { it.navigation }.collectAsStateWithLifecycle(initial)`.
2. `NavDisplay(backStack = nav.backStack, onBack = { bridge.navigate(Pop) }, entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()), entryProvider = { entry -> NavEntry(entry) { Content(entry) } })`. This is androidx.navigation3: the app owns the back stack, which matches runtime-owned navigation. There is no `NavController` and no ViewModel decorator.
3. `Content(entry)` looks up the definition by `entry.destination.id`, calls `rememberADARScreen`, and then:
   - `LifecycleStartEffect(entry.instanceId) { screen.lifecycle(APPEAR); onStopOrDispose { screen.lifecycle(DISAPPEAR) } }`
   - `content(screen)`
4. The screen composable uses `val state by screen.state.collectAsStateWithLifecycle()`, which is the spec's DX with the lifecycle-aware collector.
5. If the back stack has one entry, `onBack` is not consumed, so the Activity finishes.

App lifecycle: the app's `Application.onCreate` registers a `ProcessLifecycleOwner` observer that calls `bridge.appLifecycle(FOREGROUND/BACKGROUND)`. The runtime is created in `Application`, one per process session, so it survives configuration changes without a ViewModel.

### 10.2 SwiftUI adapter (`adar-ios/ADARSwiftUI`, Swift package, Swift 6 language mode)

The approach ([ADR-0006](adr/0006-swift-bridging.md)) is standard Kotlin ObjC export (no SKIE, no Swift export), plus a pure-Swift package with **no import of any Kotlin framework**. A roughly 40-line glue file in the app target connects the two. This avoids the problem of KMP framework identity and naming: every app has its own umbrella framework.

The package API:

```swift
public enum ADARScreenPhase: Sendable { case appear, disappear }

@MainActor
public final class ADARScreen<State: AnyObject, Event: AnyObject>: ObservableObject {
    @Published public private(set) var state: State
    public let effects: AsyncStream<AnyObject>          // single consumer
    public init(initial: State,
                watch: (_ onState: @escaping @MainActor (State) -> Void,
                        _ onEffect: @escaping @MainActor (AnyObject) -> Void) -> (() -> Void),
                send: @escaping (Event) -> Void,
                lifecycle: @escaping (ADARScreenPhase) -> Void)
    public func send(_ event: Event)
    isolated deinit                                      // calls the stop closure returned by watch
}
public extension View {
    func adarLifecycle<S, E>(_ screen: ADARScreen<S, E>) -> some View   // onAppear/onDisappear → lifecycle
}

public struct ADAREntry: Hashable, Sendable { public let instanceId: String; public let destinationId: String }

@MainActor
public final class ADARNavigator: ObservableObject {
    @Published public private(set) var root: ADAREntry?
    @Published public private(set) var path: [ADAREntry]
    public init(watch: (_ onBackStack: @escaping @MainActor ([ADAREntry]) -> Void) -> (() -> Void),
                popTo: @escaping (_ instanceId: String) -> Void)
    /// Called by the NavigationStack binding. Shorter path → popTo(last kept id or root). Longer/other → ignored
    /// (pushes only originate from the runtime); state is re-published from the runtime either way.
    public func userChangedPath(_ newPath: [ADAREntry])
}
public struct ADARNavigationStack<Content: View>: View {
    public init(navigator: ADARNavigator, @ViewBuilder content: @escaping (ADAREntry) -> Content)
    // NavigationStack(path: Binding(get: { navigator.path }, set: navigator.userChangedPath)) {
    //     if let root = navigator.root { content(root).navigationDestination(for: ADAREntry.self, destination: content) } }
}
```

The app-target glue, `ADARBridge.swift`, is normative in shape. It uses `@preconcurrency import SampleShared`.

```swift
extension ADARScreen {
    convenience init<P: AnyObject>(_ definition: ScreenDefinition<P, State, Event>, runtime: ADARApplicationRuntime, instanceId: String) {
        let handle = definition.attach(runtime: runtime, instanceId: instanceId)    // ADARScreenHandle<State, Event>
        self.init(
            initial: handle.currentState,
            watch: { onState, onEffect in
                let sub = handle.watch(
                    onState: { s in MainActor.assumeIsolated { onState(s) } },
                    onEffect: { e in MainActor.assumeIsolated { onEffect(e as AnyObject) } })
                return { sub.close() }
            },
            send: { handle.send(event: $0) },
            lifecycle: { handle.lifecycle(phase: $0 == .appear ? .appear : .disappear) })
    }
}
extension ADARNavigator {
    convenience init(bridge: ADARPlatformBridge) { /* watchApplication → map backStack to [ADAREntry]; popTo → bridge.popTo */ }
}
```

The developer experience matches the spec's example:

```swift
typealias AccountScreen = ADARScreen<AccountState, AccountEvent>
struct AccountView: View {
    @StateObject var screen: AccountScreen
    var body: some View {
        VStack {
            Text(screen.state.balance?.formatted ?? "")
            Button("Refresh") { screen.send(.refresh) }
        }.adarLifecycle(screen)
    }
}
extension AccountEvent { static var refresh: AccountEvent { AccountEvent.Refresh.shared } }   // per-screen sugar (app code)
```

Constraints the implementer must respect:

- Kotlin events are `sealed class`, not `sealed interface`. Classes export as ObjC classes, so a Swift `extension AccountEvent { static var … }` and the implicit-member syntax `.refresh` both work.
- `ADARScreen` is exported as `ADARScreenHandle` through `@ObjCName`, which avoids a name clash with the Swift class.
- Swift never calls Kotlin `suspend` functions. Every Swift-facing entry point is non-suspending: `ADARScreen.send`, `watch`, and `ADARPlatformBridge`.
- All callbacks into Swift arrive on the main thread (`dispatchers.main` = `Dispatchers.Main` on iOS).
- The framework is `samples/shared`, with `baseName = "SampleShared"` and `isStatic = true`. It uses `export(...)` for `adar-contracts`, `adar-state`, `adar-navigation`, `adar-capabilities` and `adar-runtime` (and for `adar-agent` and `adar-inference` from Phase 3). It is built through `embedAndSignAppleFrameworkForXcode` in an Xcode pre-build script phase.
- App lifecycle comes from `@Environment(\.scenePhase)` in the `App`, which calls `bridge.appLifecycle(...)`.
- The runtime is created once in the `App` initializer and held by a `@MainActor final class AppEnvironment`.

---

## 11. Intelligence (Phase 3–4 summary)

- **Agent flow** for `ApplicationAgent.propose`:
  1. Build an `AgentContext` with `ContextManager` for the target.
  2. Build an `InferenceRequest` from a template and a JSON schema of `AgentProposal`.
  3. Run `provider.generate` under a timeout.
  4. Strictly decode the output to `AgentProposal`.
  5. Validate it with `ProposalValidator`.
  6. Return `Proposal(commands, DecisionRecord)` or `Failed(...)`.
- **Bounded loop (experimental, ADR-0024):** with `Behavior.BOUNDED_LOOP`, `ScreenInstance` keeps asking the same
  strategy after each capability result until the model returns no actions or a limit ends it
  (`AgentLoopLimits`, `LoopEndReason`). Each step goes through the usual pipeline. In a loop `PolicyEngine`
  confirms every change a model proposes unless the user allowed that reversible capability for the session
  (`AgentApprovals`) and the loop has shown the model no text; the model sees only a status and the
  capability's `agentResult` view; a call proposed twice runs once. `ADARScreen.agentActivity` publishes
  progress and `onAgentLoopEnded` lets the screen write the outcome.
- **The agent never** holds the runtime, the registry's execute path, or the session. It never retries the same provider.
- **Native engines** are evaluated in Phase 4, behind a decision gate:
  - iOS: Apple Foundation Models (iOS 26) through `adar-ios/ADARNativeInference`, a pure Swift `async` API that the app glue adapts to `NativeInferenceEngine`.
  - Android: candidates are ML Kit GenAI / Gemini Nano, LiteRT-LM, ONNX Runtime and llama.cpp, in `:adar-android-inference`.

  No engine dependency is mandatory. Without one, `MockInferenceProvider` or "no provider" applies, and the app stays fully functional.
- **Cloud** goes through `CloudInferenceProvider`, which the app implements against its own backend proxy. The sample uses `MockInferenceProvider` to simulate cloud responses. Cloud is asynchronous only, and the UI is already in its reducer-produced "working" state.

---

## 12. Observability

- The runtime emits all the `TelemetryEvent`s in §4.2, at the levels listed here:
  - ERRORS: Rejected, ExecutionFailed, FallbackUsed, and authorization denials.
  - STANDARD: adds Strategy, Inference, Capability, Navigation, Cancelled and InteractionCompleted.
  - VERBOSE: adds EventAccepted and StateCommitted.
- `correlationId` flows through:

  envelope → `LaneMessage` → `ADARStateUpdate` → `CapabilityContext` → `InferenceRequest.requestId` prefix → telemetry → `RecordedEntry`.
- Production-safe by construction: no payload fields exist in telemetry types. App sinks map to their analytics or logging.

---

## 13. Testing and replay

| Level | Where | Tooling | Run with |
|---|---|---|---|
| Contract | `adar-contracts/src/commonTest`, `samples/shared/src/commonTest` | Round-trip of every type, `assertStableSerialNames`, version mismatch rejection | `./gradlew :adar-contracts:jvmTest` |
| State | `adar-state` commonTest; app reducers | `reduceAll` (determinism), revision/stale/validator tests, instance isolation | `:adar-state:jvmTest` |
| Runtime | `adar-runtime` commonTest | `runADARTest`, virtual time, `FakeCapability` | `:adar-runtime:jvmTest`, plus `:adar-runtime:iosSimulatorArm64Test` per phase |
| Capability / security | `adar-capabilities`, `adar-security`, runtime | Pipeline order, each denial reason, idempotency join, confirmation | `jvmTest` |
| Agent | `adar-agent` commonTest | `MockInferenceProvider` scripted responses: valid, invalid JSON, schema violations, injection strings, timeouts | `:adar-agent:jvmTest` |
| UI integration (Android) | `samples/android-app/src/androidTest` | Compose UI test on AVD `Pixel_3a_API_34_extension_level_7_arm64-v8a` | `:samples:android-app:connectedDebugAndroidTest` |
| Adapter (Swift) | `adar-ios/ADARSwiftUI/Tests` | XCTest on macOS host (package supports macOS 14) | `swift test --package-path adar-ios/ADARSwiftUI` |
| UI integration (iOS) | `samples/ios-app` UI test target | XCUITest on iPhone 17 simulator | `xcodebuild test …` (see ROADMAP) |
| Replay | `adar-testing` + samples | `InMemoryRecorder` → JSON lines → `Replayer` | `jvmTest` |

How replay works (Phase 5):

1. The recorder captures `Header`, every accepted `Input` envelope, every capability `Result`, every agent `Decision`, and the `Commit` hash, which is SHA-256 of the canonical state JSON, so state values are not stored.
2. During replay, the `Replayer` builds the runtime with the same definitions. Every registered capability is replaced by a stub that returns the recorded `Result` for each `(correlationId, capabilityId, ordinal)`. Every strategy is replaced by one that returns the recorded `Decision`.
3. The `Replayer` re-feeds the `Input` envelopes in order and compares each `Commit` hash.

No live model and no network are needed. Unit tests never require an LLM.

---

## 13a. Streams

Live, read-only sources, added after the phases above. The design is
[ADR-0022](adr/0022-streaming-data.md); the code is `StreamManager.kt`.

## 14. Performance benchmark plan

| Metric (spec §13 target) | How measured | Where / when |
|---|---|---|
| Event dispatch overhead P95 < 10 ms | `send` → lane receive timestamp (`TimeSource.Monotonic`), 10k events after 1k warm-up | JVM micro-bench (`BenchmarkTest`, gated `-Dadar.bench=true`) in Phase 1; device in Phase 5 |
| State projection P95 < 20 ms | Lane receive → commit published (decode, reduce, validate, commit) | Same |
| UI state propagation P95 < 100 ms | `send` → Compose frame with new text (Macrobenchmark custom trace sections) / Swift `@Published` sink timestamp | Phase 5 on device (Pixel-class Android, iPhone 15-class). Simulator numbers are informational only |
| Runtime initialization P95 < 300 ms | `ADAR.create` → first top-screen snapshot | JVM in Phase 1 (informational); device in Phase 5 |
| Local classification P95 < 500 ms | `InferenceCompleted.latencyMillis` over a 200-utterance fixture set | Phase 4 engine evaluation, per device |
| Cloud latency | Same, against a backend proxy stub plus a real staging endpoint | Phase 4 |
| State update throughput | Events per second on one instance with a trivial reducer; target ≥ 5k/s on JVM | Phase 1 micro-bench |
| Frame budget 16.7 ms | Macrobenchmark `FrameTimingMetric` while scrolling the account list with refresh spam; iOS XCTest `XCTOSSignpostMetric.scrollingAndDecelerationMetric` | Phase 5 |
| CPU / memory | Macrobenchmark `MemoryUsageMetric`; XCTest `XCTMemoryMetric`, `XCTCPUMetric`; leak test (push/pop 500 screens, heap is stable) | Phase 5 |
| Battery / network | Android Battery Historian + Energy Profiler; Xcode Energy Organizer; count cloud calls per session | Phase 4–5 |
| Binary size | APK size delta from `apkanalyzer` (sample with and without ADAR); size of the `SampleShared.framework` release build | Phase 5, tracked per release |

A failure of the JVM micro-bench P95 thresholds fails `BenchmarkTest` in Phase 1. Device thresholds are reported, not gating, until the user approves the reference devices.

---

## 15. Runtime lifecycle summary

| Trigger | Runtime action |
|---|---|
| `ADAR.create` | Validate config: required fields; no duplicate screen, capability or destination ids; providers present for the chosen mode. Build registries. No coroutines yet |
| `start()` | Create the scopes, launch the app lane, collect `SessionProvider`, apply `Push(startDestination)` (or restored state), lifecycle STARTING → FOREGROUND when the bridge reports it |
| Screen registration | Config time only. Screens cannot be registered after `create` in v1 |
| Push / Pop | Create the instance (initial state) or dispose it (§5) |
| Auth change | §5 session change |
| Background / foreground | §5 |
| Logout | Session becomes Anonymous; §5 |
| `shutdown()` | §5. The runtime cannot be restarted; create a new one for a new session |
