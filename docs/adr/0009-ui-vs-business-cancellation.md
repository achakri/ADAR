# ADR-0009: UI cancellation and business cancellation are separated by side-effect class

Status: Accepted. It implements spec §11.

## Decision
- READ_ONLY capability jobs and agent interactions run in the **screen instance scope**. They are cancelled on `cancel(correlationId)` and on disposal.
- Side-effecting jobs (REVERSIBLE, SENSITIVE, FINANCIAL_OR_IRREVERSIBLE) run in the **runtime `operationsScope`**. Once a job has entered `Capability.execute`, neither `cancel(correlationId)` nor screen disposal nor logout cancels it. Before that point, while it is queued or awaiting confirmation, it can be cancelled.
- Outcomes of side-effecting operations whose screen is gone are recorded in `ADARApplicationState.operations` (`detached = true`) and in telemetry.
- A side-effecting timeout yields `ExecutionTimeout(outcomeUnknown = true)` and the phase `OUTCOME_UNKNOWN`. The app reconciles through a READ_ONLY capability. Any retry must reuse the same idempotency key.
- Cancelled results are delivered to `onResult` as `OperationCancelled`, so reducers can leave a loading state. Superseded results (same `supersedeKey`) are dropped silently as stale.

## Consequences
- "A submitted transaction must not be assumed cancelled because its screen was closed" holds structurally.
- `shutdown()` is the only path that can cut a running side effect. It waits `shutdownGrace` first, and server-side idempotency is the backstop.
