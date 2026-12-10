# ADR-0002: Reducer-first pipeline; strategies only for intent events; strategies propose, never execute

Status: Proposed. It clarifies the order of the spec §5 pipeline and needs approval.

## Context
The spec §5 pipeline lists strategy selection before state projection. It also requires that:
- "every event must have a deterministic execution path"
- "do not invoke an LLM for every button tap"
- "immediate loading or optimistic UI states through deterministic state transitions" (§13)
- the agent "proposes, never directly mutates" (§2)

If an event first had to wait for strategy routing, a button tap would need a routing step it never uses, and a natural-language request would show no loading state until the model answered.

## Decision
1. **Every event is reduced first** on its screen lane by the screen's pure `StateProjector`. The result is the immediate state, effects, and the deterministic commands (ADR-0008). This *is* the deterministic path, and it always runs.
2. Only events that the screen classifies as `EventClass.Intent` go on to **strategy selection**. Selection is done by the deterministic `PolicyEngine.route`, and the chain always ends with `DETERMINISTIC`.
3. `ExecutionStrategy.execute` returns `ExecutionResult`, which is a sealed type with two cases: `Proposal(commands, decision)` or `Failed(error)`. **No strategy executes anything.** The runtime's `ExecutionManager` validates, authorizes and executes the commands, whatever strategy produced them.
4. `DeterministicStrategy` handles intent events without AI. It uses app-registered `IntentRule`s, such as keyword or regex rules. If no rule matches, the screen's `intentFallback` event is used.

## Alternatives
- Route every event through a strategy, with the deterministic strategy calling the reducer. Rejected: it puts state ownership inside a strategy, adds a hop for every tap, and blurs "proposal" with "execution".
- Let deterministic commands bypass policy. Rejected: authorization must not depend on who produced the command.

## Consequences
- Taps cost one reduce plus a commit. AI cost happens only for declared intents.
- Strategy outputs are uniform and auditable through `DecisionRecord`.
- The spec's `ExecutionResult` name is kept, with the meaning "result of strategy evaluation". The final outcome of an interaction is `ADARExecutionResult` (see ADR-0011).
