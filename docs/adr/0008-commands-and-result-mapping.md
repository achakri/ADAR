# ADR-0008: `StateTransition` carries commands; capability results map back through screen-registered mappers

Status: Proposed. It adds a field to the spec's `StateTransition`.

## Context
The spec's `StateTransition<S>(state, effects)` has no way for a deterministic reducer to request a capability, such as "on Refresh, set loading and fetch details". The ADR-0002 pipeline needs reducers to emit work. Results must come back into the same screen as typed events.

## Decision
- `StateTransition<S>(state, effects = [], commands: List<ADARCommand> = [])`. The new field has a default, so the spec's shape still compiles.
- `ADARCommand` is **pure serializable data**: `Invoke`, `Navigate` and `EmitScreenEvent`. Typed construction goes through `CapabilityKey.command(input, …)` and `DestinationKey(params)`.
- Results are mapped by `ScreenBuilder.onResult(capabilityKey) { CapabilityResult<O> -> E? }`, registered once per screen. Commands carry no lambdas. Agent-proposed and reducer-produced commands therefore share one recordable format, and results reach the screen through the same typed reducer.
- A result is delivered to the screen instance that originated the correlation. If no mapper is registered, a `Failure` becomes `ADARBuiltInEffect.ErrorOccurred`, and a `Success` is ignored with a STANDARD telemetry event. This is valid for fire-and-forget side effects.

## Alternatives
- A callback lambda in the command, such as `onResult: (CapabilityResult<O>) -> E`. Rejected: it cannot be recorded, replayed or produced by an agent.
- Putting commands into `ADARAppEffect`. Rejected: effects are UI-transient (spec §7), and commands go to the runtime.

## Consequences
- Reducers stay pure and fully unit-testable. A test asserts on the commands returned.
