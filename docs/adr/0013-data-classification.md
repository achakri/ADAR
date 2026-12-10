# ADR-0013: Data classification through `@SerialInfo` annotations; deny-by-default for cloud

Status: Accepted by the owner on 2026-12-10.

## Context
Spec §4.4 and §10 say that sensitive information must be classified and filtered before cloud inference, that tokens never reach prompts, and that sensitive data never reaches logs.

## Decision
- The `@Classified(level)` annotation is a `@SerialInfo` annotation, so it can be read from `SerialDescriptor` at runtime on every target. It goes on properties of screen state, capability I/O and events.
- Levels are PUBLIC < INTERNAL < PERSONAL < SENSITIVE < SECRET. **Unannotated properties default to PERSONAL.**
- `redact(json, descriptor, max)` lives in contracts, and every consumer uses it:
  - Cloud context: max = `CloudPolicy.maxClassification`, default INTERNAL; cloud is off by default.
  - Local context: max = SENSITIVE.
  - Recordings: max = INTERNAL.
  - SECRET is always removed.
- Routing also excludes cloud when the intent's declared `privacy` exceeds the policy.
- Telemetry types have no payload fields at all.

## Consequences
- Developers must annotate fields to share them with cloud models. The safe default costs some intelligence.
- Classification is checked in tests by redaction snapshot tests on the sample screens.
