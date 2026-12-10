# Architecture Decision Records

| ADR | Title | Status |
|---|---|---|
| [0001](0001-typed-events-json-envelope.md) | Typed events at the edges, JsonElement in the envelope | Proposed |
| [0002](0002-reducer-first-pipeline.md) | Reducer-first pipeline; strategies only for intents; strategies propose | Proposed |
| [0003](0003-module-graph-and-strategy-location.md) | Module graph; strategy interface in contracts | Accepted |
| [0004](0004-dispatch-semantics.md) | `dispatch` = accepted into lane | Proposed |
| [0005](0005-typed-screen-handle.md) | `ADARScreen<S, E>`; events as sealed classes | Proposed |
| [0006](0006-swift-bridging.md) | Swift bridging: ObjC export + pure-Swift package + glue | Proposed |
| [0007](0007-screen-lifetime-and-navigation-adapters.md) | Screen lifetime = back-stack entry; Navigation 3 / NavigationStack | Proposed |
| [0008](0008-commands-and-result-mapping.md) | Commands in `StateTransition`; result mappers | Proposed |
| [0009](0009-ui-vs-business-cancellation.md) | UI and business cancellation | Accepted |
| [0010](0010-build-targets.md) | jvm + iOS targets; Android consumes jvm | Proposed (verify in P1-01) |
| [0011](0011-spec-naming-reconciliation.md) | Spec name and signature reconciliation | Proposed |
| [0012](0012-phase-boundaries.md) | Phase boundary adjustments | Proposed |
| [0013](0013-data-classification.md) | `@Classified` + deny-by-default cloud | Proposed |
| [0014](0014-ios-sample-project-generation.md) | XcodeGen for the iOS sample | Proposed |
| [0015](0015-phase1-implementation-deviations.md) | Phase 1 implementation deviations | Implemented, needs approval |
| [0016](0016-phase2-implementation-deviations.md) | Phase 2 implementation deviations | Implemented, needs approval |
| [0017](0017-phase3-implementation-deviations.md) | Phase 3 implementation deviations | Implemented, needs approval |
| [0018](0018-on-device-model-adapter.md) | On-device model adapter | Implemented, needs approval |
| [0019](0019-session-recording-and-replay.md) | Session recording and replay | Implemented, needs approval |
| [0020](0020-versioning.md) | Versioning and migration | Implemented, needs approval |

"Proposed" means the ADR deviates from or interprets the spec and needs the owner's approval before its phase starts. The implementer follows proposed ADRs unless they are rejected.
