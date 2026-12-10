# ADR-0021: Fixes from the security review

Status: Proposed; implemented, awaiting owner approval.

| Behaviour | Reason | Alternative considered |
|---|---|---|
| Commands from a reducer reacting to a model-emitted event run with agent origin | Otherwise a model reached hidden capabilities and closed screens | Trust the application to keep such reducers harmless |
| A bare value, or map keys, outside any property count as `PERSONAL` | They were never redacted, whatever the policy | Require every capability to return a class |
| A type's `@Classified` is honoured on value classes and enums | A `SECRET` value class was sent as plain text | Property annotations only |
| `SchemaValidationFailed.detail` is removed from telemetry and from recordings below `PERSONAL` | Applications write it, and it may quote the user | Document it |
| Refused capability input is recorded in telemetry | It left no audit trail | None |
| Recorded commands carry no idempotency or supersede keys | Free text that replay does not use | Redact them |

**Open for the owner:** whether results of model-chosen capability calls should also keep agent origin.
It would close the gap in `docs/SECURITY.md`, and would stop legitimate result handling such as opening
a screen that models may not open.
