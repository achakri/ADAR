# ADR-0004: `suspend fun dispatch` means "accepted into the lane", not "processed"

Status: Proposed. It clarifies an ambiguity in the spec.

## Context
Spec §4.2 declares `suspend fun dispatch(event)` returning `Unit`, without saying what the suspension waits for. If dispatch waited for full processing, UI callers would block on capability I/O or inference, which conflicts with rule 9. UI callbacks, such as Compose `onClick` and Swift button actions, are not suspend contexts, and launching one coroutine per tap does not preserve order.

## Decision
- Each screen instance, and the app, has a lane: a `Channel(UNLIMITED)` consumed by one coroutine. `dispatch` routes the envelope and calls `trySend`. It returns once the envelope is enqueued, and it never waits for reduction or execution. Deduplication and decoding happen on the lane, which is the single writer, so no lock is needed.
- `dispatch` keeps the spec's `suspend` signature, so backpressure can be added later without an API break.
- Non-suspending, **ordered** entry points for UI are `ADARScreen.send(event): String` (it returns the correlationId) and `ADARPlatformBridge.navigate(...)`. They use the same `trySend` path, so FIFO order per producer is preserved.
- To observe completion: state through `StateFlow`, the interaction outcome through `TelemetryEvent.InteractionCompleted`, and in tests through `ADARTestScope.awaitIdle()`.
- Rejections, such as duplicates, schema errors or unknown routes, never throw to the caller. They are recorded in telemetry and, where meaningful, raised as error effects. `strictMode` throws for programming errors.

## Consequences
- Dispatch overhead is small and bounded: one allocation and one channel send.
- The queue is unbounded. A warning is recorded in telemetry once depth exceeds 64. A stuck lane is a bug that tests surface.
