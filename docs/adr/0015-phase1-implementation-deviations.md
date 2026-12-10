# ADR-0015: Phase 1 implementation deviations

Status: Implemented, awaiting owner approval.

Where the Phase 1 code differs from `docs/ARCHITECTURE.md`, and why.

| Deviation | Reason | Alternative considered |
|---|---|---|
| `ScreenDefinition.attachOrNull` added | A screen popped before first render would make `attach` throw, which Swift cannot catch | `@Throws` on `attach`: forces `try` on every call site |
| `ADARScreenHost` added to ADARSwiftUI | Attaches once per view identity and handles the nil case above | Repeating this in every app |
| The runtime enforces `AccessRequirement` for capabilities and destinations in Phase 1 | Without it, a protected screen or read would be open until `adar-security` exists | Ignore access until Phase 2 (fails open) |
| Job tracking and cancellation live in the screen lane, not behind the `ExecutionManager` mutex | One writer, no lock, no race between a result and a cancel | Mutex as designed; Phase 2 still needs runtime-wide tracking for side effects |
| `RuntimeLimits` holds only `maxConcurrentOperations` and `dedupWindow` | Unused fields would be misleading | Declare all fields now |
| `EventAccepted` has no `queueDepth`; no queue-depth warning | Not needed for the Phase 1 gate | Counter per lane |
| `InteractionCompleted` telemetry is declared but not emitted | Needs per-correlation tracking that Phase 2 introduces | Partial emission |
| `ADARBuiltInEffect.ConfirmationRequired` and `ADAREventTypes.CAPABILITY_RESULT` not declared | Phase 2 and Phase 3 features | Declare unused types |
| `StrategyKind` declared in Phase 1 | `ADARExecutionResult` refers to it | Remove the field until Phase 3 |
| `assertStableSerialNames` checks names only | Round trips need instances; covered by explicit tests | Reflection (not available in common code) |
| Compose BOM 2026.06.00, lifecycle 2.10.0, navigation3 1.1.2 | Newer releases require compileSdk 37, which is not installed | Install SDK 37 and move up |

Superseded by Phase 2: access checks now live in `adar-security`, `RuntimeLimits` has all the fields in use, and `ADARSwiftUI` effects changed (ADR-0016).
