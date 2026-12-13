# Architecture Decision Records

| ADR | Title | Status |
|---|---|---|
| [0001](0001-typed-events-json-envelope.md) | Typed events at the edges, JsonElement in the envelope | Accepted |
| [0002](0002-reducer-first-pipeline.md) | Reducer-first pipeline; strategies only for intents; strategies propose | Accepted |
| [0003](0003-module-graph-and-strategy-location.md) | Module graph; strategy interface in contracts | Accepted |
| [0004](0004-dispatch-semantics.md) | `dispatch` = accepted into lane | Accepted |
| [0005](0005-typed-screen-handle.md) | `ADARScreen<S, E>`; events as sealed classes | Accepted |
| [0006](0006-swift-bridging.md) | Swift bridging: ObjC export + pure-Swift package + glue | Accepted |
| [0007](0007-screen-lifetime-and-navigation-adapters.md) | Screen lifetime = back-stack entry; Navigation 3 / NavigationStack | Accepted |
| [0008](0008-commands-and-result-mapping.md) | Commands in `StateTransition`; result mappers | Accepted |
| [0009](0009-ui-vs-business-cancellation.md) | UI and business cancellation | Accepted |
| [0010](0010-build-targets.md) | jvm + iOS targets; Android consumes jvm | Accepted |
| [0011](0011-spec-naming-reconciliation.md) | Spec name and signature reconciliation | Accepted |
| [0012](0012-phase-boundaries.md) | Phase boundary adjustments | Accepted |
| [0013](0013-data-classification.md) | `@Classified` + deny-by-default cloud | Accepted |
| [0014](0014-ios-sample-project-generation.md) | XcodeGen for the iOS sample | Accepted |
| [0015](0015-phase1-implementation-deviations.md) | Phase 1 implementation deviations | Accepted |
| [0016](0016-phase2-implementation-deviations.md) | Phase 2 implementation deviations | Accepted |
| [0017](0017-phase3-implementation-deviations.md) | Phase 3 implementation deviations | Accepted |
| [0018](0018-on-device-model-adapter.md) | On-device model adapter | Accepted |
| [0019](0019-session-recording-and-replay.md) | Session recording and replay | Accepted |
| [0020](0020-versioning.md) | Versioning and migration | Accepted |
| [0021](0021-security-review.md) | Fixes from the security review | Accepted |
| [0022](0022-streaming-data.md) | Read-only streams: reducer-started, conflated, no direct model access | Accepted |
| [0023](0023-second-security-review.md) | Fixes from the second security review | Accepted 2026-12-11 |
| [0024](0024-bounded-agent-loop.md) | Bounded agent loop: opt-in multi-step requests with runtime-enforced limits | Accepted 2026-12-13 |

The owner accepted records up to 0022 on 2026-12-10 0023 on 2026-12-11 and 0024 on 2026-12-13. A new deviation starts as "Proposed" and needs approval.
