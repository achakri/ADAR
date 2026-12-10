# ADR-0017: Phase 3 implementation deviations

Status: Implemented, awaiting owner approval.

Where Phase 3 differs from `docs/ARCHITECTURE.md`.

| Behaviour | Reason | Alternative considered |
|---|---|---|
| Add-ons register through `strategies { environment -> … }`, not `strategy(instance)` | A strategy needs the capability catalog and clock, which exist only at `create` | Let applications build the catalog twice |
| An add-on cannot register a `DETERMINISTIC` strategy | The runtime trusts that kind, so a model-backed one could claim it | Trust the declared kind |
| `adar-agent` depends on `adar-runtime` | The `intelligence {}` DSL extends `ADARConfigBuilder`. The runtime still depends on no AI module | A separate DSL module |
| `intentCompleted` added to screen definitions | A screen needs to know when to stop its progress indicator | Infer it from results |
| Follow-up steps reuse the original trigger envelope; results arrive in `priorSteps` | The model needs the user's goal at every step | A `CAPABILITY_RESULT` envelope per step |
| `ProposalValidator` checks that destinations and events were offered; the runtime alone decodes their parameters and payloads | The agent's context carries schemas, not serializers | Put serializers in `ADARContext` |
| Proposed idempotency and supersede keys are discarded; the runtime derives the idempotency key | A model must not influence deduplication | Accept them |
| `PromptTemplates` has only `plan` | Nothing uses a separate classification call: screens classify events | Ship an unused template |

## Consequences

- If the runtime refuses a proposal that the agent accepted (bad destination parameters or event payload), the screen gets `intentFallback`. A hybrid strategy does not escalate to the cloud for it.
- The cloud call budget covers follow-up steps (added in Phase 4). A hybrid attempt counts against it even when it stays on the device.
- `DecisionRecord` is produced but only summarized into telemetry. Recording it for replay is Phase 5.
