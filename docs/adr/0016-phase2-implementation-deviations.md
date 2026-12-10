# ADR-0016: Phase 2 implementation deviations

Status: Implemented, awaiting owner approval.

Where Phase 2 differs from `docs/ARCHITECTURE.md`, mostly to close a gap the design left open.

| Behaviour | Reason | Alternative considered |
|---|---|---|
| Only successful results are cached by idempotency key | Caching failures would block a legitimate retry for the whole TTL, and an unknown outcome must be retried with the same key | Cache every result, as designed |
| A key reused with different input is refused | Returning the first payment's result for a different payment would be wrong | Ignore the input |
| The idempotency cache is scoped to the user | One user must never receive another's result | Key by capability and key only |
| Switching user, not only logging out, discards every screen | Screens hold the previous user's data | Reset only on logout, as designed |
| A screen's commands are refused if the signed-in user is no longer the one it was created for | Closes the window between a session change and the screens being disposed | Rely on disposal alone |
| Closing a screen abandons its operations that still await confirmation | Nobody can answer, and nothing has been submitted | Wait for the 2 minute timeout |
| An exception from a side-effecting capability gives `OUTCOME_UNKNOWN` (`code = "outcome_unknown"`) | The effect may have happened | Report `FAILED` |
| Saved state records the user and is ignored for anyone else; it is all or nothing | Restoration must not leak or bypass access rules | Restore what is permitted |
| Side-effect tracking is an `OperationManager` using atomic state, not one mutex in `ExecutionManager` | Cancel must be callable without suspending, and one compare-and-set decides cancel versus execute | Mutex |
| `adar-security` also depends on `adar-navigation` | `asNavigationGuard()` returns a `NavigationGuard` | Move the guard into the runtime |
| `NavigationCoordinator.validate` added | Deep links and restoration check destinations without changing the stack | Dry-run `reduce` |
| `ADARSwiftUI` exposes `pendingEffects` and `.adarEffects` instead of an `AsyncStream` | Cancelling the consumer of an `AsyncStream` ends it, so effects were lost after navigating away and back | Recreate the stream per consumer |
| Error-table rows are tested within `RuntimeTest`, `OperationsTest` and `SessionTest` | A separate suite would repeat them | `ErrorFallbackTest` |

Not done: audit records do not include redacted input for `AuditPolicy.METADATA_WITH_REDACTED_INPUT` (telemetry types carry no payload); that needs an audit sink, planned with Phase 5 observability.
