# Security

## Trust

| Trusted | Not trusted |
|---|---|
| Application code: reducers, capabilities, authorizers, intent rules, descriptions | Model output |
| The runtime's policy engine | User text and anything a capability or service returns |
| | Deep links, envelopes from the host, saved state, recordings |

**Your server is the authority.** The app runs on a device the user controls; every check here can be
removed by someone who modifies it. Enforce authentication, authorization, amounts and idempotency
server side.

## Threats and controls

| Threat | Control | Tested by |
|---|---|---|
| A model asks for an operation it should not have | Only `PROPOSABLE` capabilities and `agentExposed` screens; the runtime re-checks every proposal and rejects it whole | `AgentTest`, `IntentTest` |
| A model uses an allowed screen event to reach more | Commands caused directly by that event keep the model's limits | `ConfusedDeputyTest` |
| Prompt injection, direct or through retrieved data | Untrusted text stays under `untrusted` keys; the action set is closed | `InjectionCorpusTest`, `LiveModelTests` |
| A model moves money | Financial operations always need the user's confirmation; text of the dialog comes from validated input | `IntentTest`, `OperationsTest` |
| A model chains actions in a loop (experimental, [ADR-0024](adr/0024-bounded-agent-loop.md)) | Opt-in; limits on steps, time, repeats and changes enforced by the runtime; each change a model proposes is confirmed, and only reversible ones the user allowed for the session skip it | `IntentTest`, `PolicyEngineTest` |
| Text in a result steers a loop | In a loop a model sees a status and only the view the capability wrote; a loop that read text never skips confirmation; the action set stays closed | `IntentTest`, `ContextManagerTest`, `AgentTest` |
| Duplicate or replayed side effects | Idempotency keys, which a model cannot choose | `OperationsTest` |
| Private data sent to the cloud | Cloud off by default; redaction by classification; unannotated data is `PERSONAL` | `ContextManagerTest`, `RedactionLeakTest` |
| Data leaking through diagnostics | Telemetry has no payload fields; validation messages are removed | `LeakTest` |
| Live data outliving the right to read it | Streams are authorized on start and every session change, and end at expiry; models cannot ask for one | `StreamTest` |
| One user seeing another's data | Screens, cache and saved state are bound to the user | `SessionTest` |
| Credentials in the app | Cloud goes through your backend; `scripts/check-secrets.sh` | `CloudIntegrationTest` |

## Your responsibilities

- Annotate secrets `@Classified(SECRET)`. Nothing can infer that a string is a token.
- Keep `CapabilityExecutionFailed.code` and a provider's `InferenceUnavailable.reason` as short codes.
  They reach telemetry as written.
- Never let a model author text the user reads as fact. A real model invented account data in testing.
- Think about what your `onResult` mappers do. See below.

## Known gaps

- **The bounded agent loop is experimental and unreviewed by a person.** It reduces prompt injection,
  and does not prevent it. Results of the calls it chains are still handled with application authority (see
  the first gap below), so a longer chain widens that gap. A loop that stops at a limit leaves what it
  already did in place; nothing is rolled back. It was tested with scripted models and on the device's model
  only for a single step. On a real on-device model, for tasks that need one step, a loop was about three times
  slower and no more accurate ([measurements](benchmarks/inference-eval.md)); tasks that need several steps
  were not measured.
- A loop that ends because the user signed out, switched user or popped its screen is not reported with
  its own reason yet. It ends, and its confirmations are withdrawn.
- A change that waits for the user's confirmation does not count towards a loop's active-time budget, only
  towards its total time.

- **Results of model-chosen calls are handled with application authority.** If a model invokes a
  permitted capability and your result mapper then issues commands, those commands are yours, although
  the model chose the arguments. Financial operations are still confirmed.
- **A screen a model opens loads with application authority**, using parameters the model chose. Mark a
  screen `agentExposed` only if whatever it does for any parameters is acceptable, and check ownership of
  those parameters on your server.
- **`dispatch` is as trusted as your own code.** It accepts any of a screen's events, including ones that
  report results. Never forward data from outside the app into it.
- Side effects issued in response to stream values run again when a source repeats a value, for example
  on resuming. Record in state what has been handled.
- `@Classified` on an intermediate class of a sealed hierarchy has no effect.
- Event type and route strings supplied by a host appear in telemetry.
- Recordings hold state hashes that could be guessed for very small states. Treat them as sensitive.
- Session expiry is checked when something is attempted, not on a timer.
- The injection corpus is small and the real model has seen only three attempts.
- Reviewed once by a second AI agent ([ADR-0023](adr/0023-second-security-review.md)). **No human or
  professional security review or penetration test has been done.** That review did not examine iOS
  behaviour, the Swift packages, Compose navigation, the build's dependencies, hostile recordings,
  oversized saved state, or real-thread races.
