# ADAR — Agent-Driven Application Runtime
## Master Engineering Prompt & Technical Implementation Specification

**Role:** Principal Mobile Architect, Kotlin Multiplatform Engineer, AI Systems Architect, and Technical Lead.

**Project:** ADAR — Agent-Driven Application Runtime  
**Specification version:** 1.0  
**Architecture status:** Approved baseline  
**Target platforms:** iOS and Android  
**Shared technology:** Kotlin Multiplatform (KMP)  
**Presentation:** SwiftUI and Jetpack Compose

---

# 1. MISSION

Design and implement a reusable, production-grade mobile application runtime called **ADAR (Agent-Driven Application Runtime)**.

The objective is to fundamentally change how mobile applications manage application behavior.

Traditional mobile architecture relies on ViewModels to:
- Receive UI events.
- Manage screen state.
- Execute business workflows.
- Coordinate use cases.
- Handle navigation decisions.
- Orchestrate application operations.

ADAR introduces an application-level reactive agent runtime that assumes the decision-making and orchestration responsibilities traditionally implemented in ViewModels.

The UI must remain state-driven and preserve its existing presentation components.

The application must not depend on ViewModels as its primary interaction mechanism.

Instead, UI components interact with ADAR through a standardized contract consisting of:
- Typed events.
- Observable state.
- UI effects.
- Navigation requests.
- Execution results.

**Core architectural principle:**

The agent is not the source of truth for application state. It is the decision-making engine behind a deterministic, validated, event-driven application runtime.

The runtime owns canonical application state and state transitions. Individual screens receive isolated, typed, observable projections of that state.

AI must enhance application intelligence without compromising reliability, security, responsiveness, or deterministic behavior.

---

# 2. ARCHITECTURAL DECISIONS

Treat the following decisions as approved baseline requirements.

| Decision | Specification |
|---|---|
| Architecture | Agent-Driven Application Runtime |
| Scope | Entire application |
| Execution | Hybrid: on-device and cloud |
| Intelligence | Reactive, event-driven |
| Shared implementation | Kotlin Multiplatform |
| iOS presentation | SwiftUI |
| Android presentation | Jetpack Compose |
| State management | Immutable, reducer-based |
| Communication | Typed event/state contracts |
| Agent authority | Propose decisions, never directly mutate state |
| Business execution | Registered capabilities |
| Navigation | Runtime-controlled |
| AI availability | Optional |
| Failure strategy | Deterministic fallback |
| Security | Independent authorization and policy enforcement |
| Runtime ownership | Application runtime owns canonical application and screen state |

Do not change these decisions without documenting the architectural implications and obtaining approval.

---

# 3. ARCHITECTURAL VISION

Implement the following logical architecture:

```text
PRESENTATION LAYER
|
+-- SwiftUI
+-- Jetpack Compose
|
v
ADAR PRESENTATION ADAPTERS
|
v
ADAR APPLICATION RUNTIME
|
+-- Event Dispatcher
+-- Application Agent
+-- Context Manager
+-- State Projector
+-- Navigation Coordinator
+-- Execution Manager
+-- Policy Engine
+-- Screen Registry
|
v
EXECUTION STRATEGIES
|
+-- Deterministic Strategy
+-- Local Agent Strategy
+-- Cloud Agent Strategy
+-- Hybrid Agent Strategy
|
v
CAPABILITY REGISTRY
|
+-- Account Capabilities
+-- Profile Capabilities
+-- Payment Capabilities
+-- Search Capabilities
+-- Navigation Capabilities
|
v
DOMAIN LAYER
|
+-- Use Cases
+-- Domain Services
+-- Repositories
|
v
DATA LAYER
|
+-- APIs
+-- Databases
+-- Local Storage
+-- Backend Services
```

Intelligence infrastructure must remain independent:

```text
INFERENCE INFRASTRUCTURE

+-- Inference Provider Interface
|
+-- Local Inference Provider
|
+-- Cloud Inference Provider
|
+-- Fallback Inference Provider
|
+-- Mock Inference Provider
```

The runtime must not be tightly coupled to a particular AI model, inference provider, or cloud vendor.

---

# 4. CORE MODULES

Implement the SDK using modular Kotlin Multiplatform architecture.

Required modules:

```text
adar/
|
+-- adar-contracts/
+-- adar-runtime/
+-- adar-agent/
+-- adar-context/
+-- adar-state/
+-- adar-navigation/
+-- adar-capabilities/
+-- adar-inference/
+-- adar-security/
+-- adar-observability/
+-- adar-testing/
|
+-- adar-ios/
|   +-- ADARSwiftUI/
|   +-- ADARNativeInference/
|
+-- adar-android/
    +-- ADARCompose/
    +-- ADARNativeInference/
```

Each module must have:
- A clearly defined responsibility.
- Minimal public API.
- Explicit dependencies.
- Unit tests.
- Documentation.
- No unnecessary platform dependencies in common code.

Use dependency inversion and keep infrastructure implementations behind interfaces.

## 4.1 adar-contracts

Define the public communication protocol.

Core types:

```kotlin
interface ADARScreenState

interface ADARScreenEvent
```

Define:
- ADAREventEnvelope
- ADARApplicationState
- ADARScreenSnapshot
- ADARStateUpdate
- ADARAppEffect
- ADARCommand
- ADARExecutionResult
- ADARCapabilityResult
- ADARContext
- ADARError

Use strongly typed Kotlin models.

Use sealed interfaces for event and effect hierarchies where appropriate.

Avoid untyped maps and arbitrary JSON as the main application contract.

## 4.2 adar-runtime

Implement the application-level runtime.

Public API:

```kotlin
interface ADARApplicationRuntime {

    val applicationState:
        StateFlow<ADARApplicationState>

    fun observeScreen(
        screenId: String
    ): StateFlow<ADARScreenSnapshot>

    suspend fun dispatch(
        event: ADAREventEnvelope
    )

    suspend fun navigate(
        destination: Destination
    )

    suspend fun cancel(
        correlationId: String
    )

    suspend fun shutdown()
}
```

Responsibilities:
- Application lifecycle.
- Event routing.
- Runtime initialization.
- State ownership.
- Screen registration.
- Execution coordination.
- Context management.
- Navigation coordination.
- Error handling.

Use one runtime instance per application session.

The runtime must support isolated screen state subscriptions.

Do not expose one giant mutable application state object to all UI components.

## 4.3 adar-agent

Implement the reactive application agent.

The agent must:
- Receive application events.
- Interpret event semantics.
- Understand current application context.
- Determine the appropriate execution strategy.
- Select registered capabilities when required.
- Produce structured execution proposals.
- Return validated, typed results.

The agent must not:
- Directly mutate application state.
- Access arbitrary repositories.
- Execute unrestricted code.
- Bypass authorization.
- Initiate untriggered background workflows.
- Treat model output as trusted application data.

Agent behavior must be reactive.

A user event, lifecycle event, system event, or capability result can trigger processing.

No autonomous background planning loops in v1.

> **Amended by ADR-0024 (accepted 2026-12-13):** no autonomous background work. A bounded agent loop may run only inside one interaction started by the user, only while the app is in the foreground and the triggering screen exists, within limits the runtime enforces, and the user can cancel it at any time. A loop never starts or resumes because of a capability result, stream value, lifecycle or system event, host envelope, timer, push message or restored state. The original text above is kept as written.

Multi-step execution within one triggered interaction is permitted.

## 4.4 adar-context

Implement context management with four scopes:

1. Application context.
2. Navigation context.
3. Screen context.
4. Interaction context.

Context must be structured, bounded, and explicitly managed.

Do not send the entire application state or full interaction history to an LLM.

Only provide context required for the current decision.

Sensitive information must be classified and filtered before cloud inference.

## 4.5 adar-capabilities

Implement a strongly typed capability registry.

Public interface:

```kotlin
interface Capability<I, O> {

    val descriptor: CapabilityDescriptor

    suspend fun execute(
        input: I,
        context: CapabilityContext
    ): CapabilityResult<O>
}
```

Each capability descriptor must include:
- Capability identifier.
- Description.
- Input schema.
- Output schema.
- Required permissions.
- Authentication requirements.
- Side-effect classification.
- Confirmation requirements.
- Timeout.
- Retry policy.
- Audit policy.

Example capabilities:

```text
account.getDetails
account.getTransactions
profile.getInformation
profile.updateAddress
payment.validate
payment.submit
navigation.openScreen
```

The agent can request capabilities only through the registry.

Never expose unrestricted repository access to the model.

## 4.6 adar-state

Implement immutable application and screen state management.

Use deterministic reducers.

```kotlin
interface StateProjector<S, E> {

    fun reduce(
        current: S,
        event: E
    ): StateTransition<S>
}
```

```kotlin
data class StateTransition<S>(
    val state: S,
    val effects: List<ADARAppEffect>
)
```

Requirements:
- Immutable state.
- Deterministic transitions.
- State schema validation.
- Revision management.
- Stale update detection.
- Partial updates.
- Explicit error states.
- Independent screen projections.

AI outputs must never be applied directly without validation.

The State Projector must enforce application-defined transition rules.

## 4.7 adar-navigation

Implement application-wide navigation coordination.

Support:
- Registered destinations.
- Typed route parameters.
- Navigation requests.
- Back-stack consistency.
- Deep links.
- Authentication guards.
- Permission guards.
- Navigation restoration.

The agent may propose a navigation request.

The Navigation Coordinator validates and authorizes it.

Provide separate platform adapters for SwiftUI NavigationStack and Jetpack Compose navigation.

## 4.8 adar-inference

Implement a provider-independent inference interface.

```kotlin
interface InferenceProvider {

    suspend fun generate(
        request: InferenceRequest
    ): InferenceResult
}
```

Implement provider adapters independently.

Required abstraction types:
- LocalInferenceProvider.
- CloudInferenceProvider.
- FallbackInferenceProvider.
- MockInferenceProvider.

Use structured model output and strict schema validation.

Inference must be optional.

The application must initialize and function without any configured AI provider.

---

# 5. REACTIVE EXECUTION MODEL

Implement this event-processing pipeline:

```text
Application Event
       |
       v
Event Dispatcher
       |
       v
Context Resolution
       |
       v
Execution Strategy Selection
       |
       +---- Deterministic
       |
       +---- Local Agent
       |
       +---- Cloud Agent
       |
       +---- Hybrid Agent
       |
       v
Agent Decision / Capability Proposal
       |
       v
Policy Validation
       |
       v
Capability Execution
       |
       v
Result Validation
       |
       v
State Projection
       |
       v
Observable UI State
```

Every event must have a deterministic execution path.

The runtime must not invoke an LLM for every button tap or screen lifecycle event.

Examples:

| Event | Execution |
|---|---|
| Screen appearance | Deterministic |
| Refresh | Deterministic |
| Button tap | Deterministic |
| Form validation | Deterministic |
| Natural language request | Local first |
| Ambiguous intent | Local or cloud |
| Complex orchestration | Cloud when necessary |
| Payment execution | Deterministic and authorized |
| Offline interaction | Local or deterministic |

Implement an ExecutionStrategy abstraction.

```kotlin
interface ExecutionStrategy {

    suspend fun execute(
        event: ADAREventEnvelope,
        context: ApplicationContext
    ): ExecutionResult
}
```

Required strategies:
- DeterministicStrategy.
- LocalAgentStrategy.
- CloudAgentStrategy.
- HybridAgentStrategy.

Routing must be controlled by a deterministic policy engine.

Do not let an LLM independently decide which model provider to invoke.

---

# 6. HYBRID INTELLIGENCE

Implement three execution tiers.

### Tier 1: Deterministic

Used for ordinary application operations.

No AI required.

### Tier 2: On-device intelligence

Used for:
- Intent classification.
- Lightweight interpretation.
- Structured extraction.
- Offline intelligence.
- Local contextual operations.

### Tier 3: Cloud intelligence

Used for:
- Complex reasoning.
- Ambiguous requests.
- Multi-capability orchestration.
- Complex contextual interpretation.

The routing engine must consider:
- Event classification.
- Required capability.
- Network availability.
- Device capability.
- Local model availability.
- Privacy classification.
- Latency requirements.
- Cost limits.

Keep inference implementations replaceable.

Evaluate native and portable runtime options independently:
- Apple Foundation Models where available.
- LiteRT.
- ONNX Runtime Mobile.
- llama.cpp.

Do not make all these dependencies mandatory.

Benchmark device compatibility, binary size, memory usage, battery consumption, inference latency, and model quality before selecting implementations.

---

# 7. EVENT AND STATE PROTOCOL

Every event must have a standardized envelope.

```kotlin
data class ADAREventEnvelope(
    val eventId: String,
    val correlationId: String,
    val timestamp: Long,
    val source: EventSource,
    val route: String?,
    val eventType: String,
    val payload: JsonElement,
    val schemaVersion: Int
)
```

Supported sources:

```kotlin
enum class EventSource {
    USER_INTERACTION,
    SYSTEM,
    NAVIGATION,
    CAPABILITY_RESULT,
    LIFECYCLE
}
```

Use versioned schemas.

Implement:
- Unique event IDs.
- Correlation IDs.
- Duplicate event detection.
- Event ordering where required.
- Event cancellation.
- Structured error propagation.
- Trace correlation.

State updates must include:
- Update ID.
- Correlation ID.
- Screen ID.
- Revision.
- Base revision.
- Typed payload.
- Update source.

Reject stale updates.

Keep UI state, application state, and domain state separate.

Domain state must remain authoritative in the domain/data layer.

Use separate state and effect streams.

Navigation, dialogs, snackbars, and transient interactions must not be represented as persistent state mutations.

---

# 8. APPLICATION STATE OWNERSHIP

The application runtime owns canonical application and screen state.

Use a centralized ownership model with isolated screen projections.

```text
ApplicationRuntime
|
+-- ApplicationState
|
+-- NavigationState
|
+-- ScreenRegistry
|     |
|     +-- HomeState
|     +-- AccountState
|     +-- ProfileState
|     +-- PaymentState
|
+-- AgentRuntime
|
+-- CapabilityRegistry
|
+-- ExecutionManager
```

Each screen receives a typed observable state projection.

Screen state must not become globally mutable.

The runtime controls state transitions.

Screens can dispatch events but cannot arbitrarily modify canonical state.

---

# 9. CROSS-PLATFORM IMPLEMENTATION

Use Kotlin Multiplatform for the shared runtime.

Use:
- SwiftUI for iOS.
- Jetpack Compose for Android.
- Kotlin Coroutines.
- StateFlow.
- Immutable data structures.
- Platform-specific inference adapters.
- Platform-specific lifecycle adapters.

The public APIs must feel idiomatic to each platform.

### iOS

Provide a Swift adapter that exposes observable state and typed event dispatch.

Example intended developer experience:

```swift
struct AccountView: View {

    @StateObject var screen: ADARScreen<AccountState>

    var body: some View {
        VStack {
            Text(screen.state.balance?.formatted ?? "")

            Button("Refresh") {
                screen.send(.refresh)
            }
        }
    }
}
```

### Android

Provide typed Compose integration.

Example intended developer experience:

```kotlin
@Composable
fun AccountScreen(
    screen: ADARScreen<AccountState>
) {
    val state by screen.state.collectAsState()

    Column {
        Text(state.balance?.formatted.orEmpty())

        Button(
            onClick = {
                screen.send(AccountEvent.OnRefresh)
            }
        ) {
            Text("Refresh")
        }
    }
}
```

These examples illustrate the target API. Implement the actual adapters with correct lifecycle handling, typed events, and cancellation semantics.

The UI must not directly depend on the agent implementation.

---

# 10. SECURITY AND GOVERNANCE

Security is mandatory.

Implement a capability authorization boundary independent of the AI model.

Before any capability executes, validate:
- User authentication.
- User permissions.
- Capability authorization.
- Input schema.
- Domain constraints.
- Confirmation requirements.
- Session validity.

Classify capabilities:

1. Read-only.
2. Reversible.
3. Sensitive.
4. Financial or irreversible.

Financial and irreversible operations require explicit user confirmation and authoritative server-side authorization.

Additional mandatory rules:
- No API secrets embedded in the application.
- No unrestricted database access from agents.
- No arbitrary code execution.
- No direct model-generated SQL.
- No authentication tokens in model prompts.
- No sensitive context sent to cloud without an approved policy.
- Idempotency for side-effecting operations.
- Auditable capability execution.
- Strict validation of all model-generated arguments.
- Protection against prompt injection and untrusted retrieved content.

The model is never an authorization authority.

---

# 11. LIFECYCLE AND CONCURRENCY

Use structured concurrency.

Support:
- Application session initialization.
- Authentication changes.
- Screen registration.
- Screen disposal.
- Background suspension.
- Foreground restoration.
- Logout cleanup.
- Runtime shutdown.

Implement:
- Application event dispatcher.
- Independent screen state streams.
- Per-interaction execution jobs.
- Cancellation by correlation ID.
- Concurrency limits.
- Operation ordering.
- Timeout handling.
- Duplicate operation protection.

Distinguish UI cancellation from business operation cancellation.

A submitted transaction must not be assumed cancelled because its screen was closed.

Persist only explicitly approved durable state.

---

# 12. ERROR HANDLING AND FALLBACK

The application must remain usable when all AI providers are unavailable.

Implement typed error categories:

```text
InferenceUnavailable
InvalidModelOutput
CapabilityExecutionFailed
UnauthorizedOperation
StaleStateUpdate
ExecutionTimeout
OperationCancelled
UnsupportedEvent
NetworkUnavailable
SchemaValidationFailed
```

Define fallback behavior for each category.

Do not allow invalid AI output to corrupt application state.

The deterministic execution path must remain operational independently of the AI infrastructure.

---

# 13. PERFORMANCE REQUIREMENTS

Initial engineering targets:

| Metric | Target |
|---|---|
| Event dispatch overhead | P95 < 10 ms |
| State projection | P95 < 20 ms |
| Local classification | P95 < 500 ms |
| UI state propagation | P95 < 100 ms |
| Runtime initialization | P95 < 300 ms |
| UI frame budget | 16.7 ms at 60 FPS |

These are initial targets, not guaranteed performance figures.

All cloud inference must be asynchronous and non-blocking.

Provide immediate loading or optimistic UI states through deterministic state transitions.

Benchmark:
- CPU usage.
- Memory usage.
- Battery consumption.
- Network usage.
- Binary size.
- Local inference latency.
- Cloud inference latency.
- State update throughput.

---

# 14. OBSERVABILITY

Implement structured observability.

Track:
- Event processing.
- Execution strategy selection.
- Inference provider selection.
- Inference latency.
- Capability invocation.
- Authorization decisions.
- State projection.
- Navigation decisions.
- Execution failures.
- Cancellation.
- Fallback usage.

Use correlation IDs across the complete event lifecycle.

Do not log sensitive user data, authentication tokens, private prompts, or raw domain records.

Provide configurable diagnostic levels and production-safe telemetry.

---

# 15. TESTING REQUIREMENTS

Implement the following testing levels:

### Contract tests
Validate event schemas, state schemas, serialization, and version compatibility.

### Runtime tests
Validate event routing, lifecycle, concurrency, and cancellation.

### Agent tests
Validate decisions using deterministic mock inference providers and controlled model responses.

### Capability tests
Validate authorization, input validation, domain operations, and idempotency.

### State tests
Validate reducer determinism, revision checks, stale updates, and state isolation.

### UI integration tests
Validate SwiftUI and Compose adapters.

### Replay tests
Support recording sanitized event sequences and replaying them to reproduce runtime behavior.

For AI decisions, record appropriate diagnostic metadata:
- Provider/model version.
- Prompt/template version.
- Sanitized context reference.
- Structured response.
- Capability requests.
- Execution result.
- Final state transition.

Never require a live LLM for ordinary unit tests.

---

# 16. IMPLEMENTATION ROADMAP

Implement the project in the following phases.

## Phase 1 — Runtime foundation

Implement:
- Contracts.
- Event envelopes.
- Application runtime.
- Event dispatcher.
- Screen registry.
- State projector.
- Navigation coordinator.
- Lifecycle integration.

**Acceptance criterion:** A complete mobile screen can operate through ADAR without a ViewModel and without AI integration.

## Phase 2 — Capability architecture

Implement:
- Typed capability registry.
- Capability schemas.
- Execution manager.
- Policy engine.
- Authorization.
- Idempotency.
- Error handling.

**Acceptance criterion:** Existing application operations can be invoked through registered capabilities.

## Phase 3 — Reactive agent

Implement:
- Agent decision interface.
- Event classification.
- Context manager.
- Structured proposals.
- Execution strategy selection.
- Agent-to-capability integration.

**Acceptance criterion:** The agent can react to application events and coordinate registered capabilities.

## Phase 4 — Hybrid intelligence

Implement:
- Local inference.
- Cloud inference.
- Routing policy.
- Provider fallback.
- Offline behavior.
- Privacy filtering.

**Acceptance criterion:** The same application supports deterministic, local AI, and cloud AI execution.

## Phase 5 — Production readiness

Implement:
- Observability.
- Replay testing.
- Performance benchmarks.
- Security validation.
- SDK documentation.
- Versioning.
- Migration support.

**Acceptance criterion:** ADAR is reusable as an independently documented and testable SDK.

---

# 17. SDK DEVELOPER EXPERIENCE

The final SDK should provide a minimal public configuration API.

Target developer experience:

```kotlin
val runtime = ADAR.create {

    applicationId = "com.example.app"

    intelligence {
        executionMode = HYBRID
        behavior = REACTIVE
    }

    registerCapability(AccountCapabilities())
    registerCapability(ProfileCapabilities())
    registerCapability(PaymentCapabilities())

    registerScreen<AccountScreenState>(
        screenId = "account"
    )
}

runtime.start()
```

The SDK must:
- Start without AI providers.
- Support deterministic-only execution.
- Support hybrid inference.
- Allow new capabilities to be registered.
- Support typed screen contracts.
- Expose observable state.
- Expose lifecycle-safe adapters.
- Support mock execution.
- Support testing and replay.

Do not expose internal orchestration complexity to application developers unless explicitly required.

---

# 18. ENGINEERING RULES

Follow these rules throughout implementation:

1. Never couple UI components directly to AI models.
2. Never let AI mutate canonical application state.
3. Never let AI bypass registered capabilities.
4. Never make AI mandatory for basic application functionality.
5. Never use LLM inference for operations that should be deterministic.
6. Never expose unrestricted application data to an agent.
7. Never assume model-generated output is valid.
8. Never allow unvalidated navigation requests.
9. Never sacrifice UI responsiveness for cloud inference.
10. Never introduce unnecessary abstraction layers.
11. Keep all public contracts versioned.
12. Prefer small, testable modules.
13. Use dependency inversion.
14. Preserve platform-specific native capabilities.
15. Keep shared application behavior in KMP.
16. Design for cancellation, lifecycle, and concurrency from day one.
17. Make execution observable and reproducible.
18. Maintain deterministic fallback behavior.

Any architectural deviation must be documented in an Architecture Decision Record (ADR), including alternatives and trade-offs.

---

# 19. EXPECTED DELIVERABLES

Work as a Principal Architect and senior implementation engineer.

Produce the following artifacts:

1. Complete architecture documentation.
2. Architecture diagrams.
3. Module dependency diagram.
4. Public SDK API specification.
5. Event and state protocol specification.
6. Capability registration specification.
7. Execution strategy specification.
8. Security and authorization specification.
9. Navigation integration specification.
10. SwiftUI adapter specification.
11. Jetpack Compose adapter specification.
12. Inference provider specification.
13. Runtime lifecycle specification.
14. Error handling specification.
15. Testing strategy.
16. Performance benchmark plan.
17. Implementation roadmap.
18. Working KMP implementation.
19. iOS integration example.
20. Android integration example.
21. Sample application demonstrating ADAR without AI.
22. Sample application demonstrating reactive AI orchestration.
23. Developer documentation and onboarding guide.

Do not merely generate documentation or illustrative code. Implement working, compilable modules with tests.

---

# 20. HOW TO APPROACH THE WORK

Before writing code:

1. Inspect the existing repository and its architecture.
2. Identify existing Kotlin Multiplatform configuration.
3. Identify current ViewModels, navigation, use cases, repositories, and state contracts.
4. Determine existing platform integration constraints.
5. Produce a repository assessment.
6. Propose the implementation plan.
7. Identify risks and architectural decisions requiring approval.

Then implement incrementally.

Do not attempt to rewrite the entire application in one operation.

Start with Phase 1 and deliver a complete vertical slice before proceeding.

For each phase:
- Implement the code.
- Compile all affected targets.
- Run unit tests.
- Run integration tests where available.
- Update documentation.
- Report completed work.
- Report known limitations.
- Identify the next implementation step.

Do not claim a feature is complete without verifying it through compilation or tests.

If the existing repository differs from this specification, document the differences and recommend the safest migration approach.

---

# FINAL ENGINEERING OBJECTIVE

Build ADAR as a reusable, provider-independent, cross-platform mobile application runtime that makes traditional ViewModel-driven orchestration unnecessary.

The final architecture must preserve the best properties of traditional mobile development:

- Deterministic state.
- Strong typing.
- Predictable lifecycle.
- Native UI performance.
- Testability.
- Security.
- Maintainability.

While introducing:

- Application-wide contextual awareness.
- Reactive AI-driven decision-making.
- Capability-based execution.
- Hybrid local/cloud intelligence.
- Cross-screen orchestration.
- Extensible agent infrastructure.

**The result should not be a chatbot embedded in a mobile application.**

It should be a new application runtime in which AI is an integrated execution and orchestration capability, while the UI remains a predictable, native, state-driven presentation layer.

**Build the runtime first. Integrate intelligence second. Preserve application reliability throughout.**
