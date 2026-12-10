# ADR-0001: Typed events at the edges, JsonElement in the envelope

Status: Proposed. This resolves a tension inside the spec and needs approval.

## Context
Spec §7 defines `ADAREventEnvelope.payload: JsonElement`. Spec §4.1 says "avoid untyped maps and arbitrary JSON as the main application contract", and §9 wants typed `send(AccountEvent.OnRefresh)`. Replay (§15), versioning (§7, rule 11) and validating model output all need a serializable form.

## Decision
- **App-facing contract is typed.** Screens declare a `@Serializable` state class `S` and a sealed event class `E`. Capabilities declare `I` and `O`. App code never handles JSON.
- **The envelope is the wire and record format.** `payload` is produced only by encoding a typed value with its registered `KSerializer`, and consumed only by decoding with it. Decoding is schema validation. `eventType` is the stable `@SerialName`, and `schemaVersion` is the screen's event schema version.
- The same rule applies to `ADARCommand.Invoke.input`, `CapabilityResult` recordings and agent proposals. JSON exists only between a serializer pair, never as free-form maps.
- **In-process fast path.** The runtime's internal `LaneMessage.Event` may carry the already-decoded value, so the runtime does not decode its own messages twice. Envelopes from outside, from replay, or from an agent are always decoded.
- Explicit `@SerialName` values are mandatory, and a test helper enforces them.

## Alternatives
- Generic envelope `ADAREventEnvelope<E>`. Rejected: it cannot be recorded or replayed heterogeneously, and agent output would need a parallel untyped path anyway.
- Typed-only, with no JSON. Rejected: no replay, no versioned wire format, and model output would have no validation boundary.

## Consequences
- Every event costs one encode. The JVM micro-benchmark in Phase 1 has to show this stays under the 10 ms P95 dispatch target. Expected cost is in microseconds.
- All screen and capability types must be `@Serializable`. Non-serializable state, such as lambdas or platform objects, is not allowed in screen state.
