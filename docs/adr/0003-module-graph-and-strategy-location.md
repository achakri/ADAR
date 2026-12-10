# ADR-0003: Module graph; `ExecutionStrategy` and `ADARContext` live in adar-contracts

Status: Accepted (no deviation from the spec's module list).

## Context
Strategies are implemented in two places: `DeterministicStrategy` in the runtime, and the Local, Cloud and Hybrid strategies in the agent module. The runtime must call strategies, and AI must be optional (spec §4.8, rule 4). If the interface lived in `adar-runtime`, `adar-agent` would depend on the runtime. If it lived in `adar-agent`, the runtime would depend on the agent, so AI could not be optional by construction.

## Decision
- `ExecutionStrategy`, `ExecutionResult`, `ADARContext` (the spec's `ApplicationContext`), `EventClass`, `StrategyKind`, `DecisionRecord` and `CloudPolicy` live in **adar-contracts**.
- `adar-runtime` depends on contracts, state, navigation, capabilities, security and observability. It **never** depends on agent, inference or context.
- `adar-agent` depends on contracts, context, inference, capabilities (a read-only `CapabilityCatalog`) and observability. It never depends on the runtime. It plugs in through `ADARConfigBuilder.intelligence {}`, an extension function that uses `@ADARExtensionApi` registration hooks.
- `adar-context` has two jobs: bounding and redacting context for the **agent**, and building that context. The runtime resolves the structured `ADARContext` itself, because that is cheap and needs only state the runtime already owns.
- All 11 spec modules are kept. A module is created only when its phase starts, so no empty modules exist.

## Alternatives
- Merge the small modules (`state`, `observability`) into `contracts` or `runtime`. That would mean fewer Gradle and K/N compilations on a 16 GB machine. It was not done, to avoid deviating from the approved module list. It is listed as an open option in the ROADMAP.

## Consequences
- The graph is acyclic (see the ARCHITECTURE §2.2 diagram).
- A deterministic-only app links no inference code at all.
