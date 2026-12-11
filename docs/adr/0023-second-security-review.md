# ADR-0023: Fixes from the second security review

Status: Accepted by the owner on 2026-12-11. Implemented.

An agent with no part in writing the code attacked it on 2026-12-10. Its proofs are now tests
(`SecurityReviewTest`, `RedactionShapeTest`).

| Severity | What was wrong | Behaviour now |
|---|---|---|
| High | `SECRET` data survived redaction inside a value class's property, under a sealed base class, or as a map key | All three are removed |
| High | Application code throwing on the app lane (for example a deep-link resolver) stopped it for good, so sign-out no longer cleared screens | A throwing resolver, guard or authorizer refuses; the lane survives |
| Medium | A refused model command's failure was handled with application authority, so a retry ran it | Failures keep the caller's authority. Successful results are unchanged (ADR-0021) |
| Medium | Side effects caused by later stream values were silently dropped as repeats | Each delivery has its own generated key; a retry keeps its key |
| Low | A payment could run after the session expired while waiting its turn | Authorized again immediately before executing, and before each retry |
| Low | Saving during a user switch labelled one user's screens as another's | Nothing is saved mid-switch |
| Low | One user's operations stayed visible to the next | Shown to their own user only |
| Low | Restored state skipped the screen's validator | Invalid state is discarded |
| Low | A model-caused transition could stop an application stream | Refused |
| Low | Streams needing recent authentication outlived it | Checked at every open and delivery, and ended on time |
| Low | A host envelope could claim `SYSTEM` navigation origin | Always `USER` |
| Low | A model could ask for the same payment several times | One financial command per intent |

**Choices the owner accepted:**

- A model's reducer path can no longer stop a stream. If a "stop watching" request in plain words should
  work, this needs to become opt-in.
- `dispatch` still accepts any of a screen's events, including ones meant to report results. Treat it as
  trusted. Letting screens declare which events come from outside would be a new API.
