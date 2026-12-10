# ADR-0012: Phase boundaries — READ_ONLY capabilities in Phase 1, mock inference in Phase 3

Status: Proposed. It changes the spec §16 phase contents slightly.

## Context
- The Phase 1 acceptance criterion is that a complete screen runs through ADAR. A real screen loads data, but capabilities are scheduled for Phase 2.
- Phase 3 agent tests need a mock inference provider (spec §15), but inference is scheduled for Phase 4.

## Decision
- **Phase 1** includes a minimal `adar-capabilities`: the interface, descriptor, registry and context. The `ExecutionManager` in Phase 1 executes **READ_ONLY only**, with timeout, supersede, cancellation and result mapping. Everything else is denied, so the behaviour is fail-closed. The policy engine, authorization, confirmation, idempotency and retries stay in Phase 2.
- **Phase 3** creates `adar-inference` with the interfaces, `MockInferenceProvider`, `FallbackInferenceProvider` and JSON-schema generation. Phase 4 adds the real local and cloud providers, the native engines and offline behaviour.
- Navigation deep links and restoration go into Phase 2, because they depend on guards and policy.

## Consequences
- Phase 1 delivers a real vertical slice with no AI and no ViewModel.
- Phase 2 widens the `ExecutionManager` without changing the API.
