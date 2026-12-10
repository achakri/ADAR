# ADR-0019: Session recording and replay

Status: Implemented, awaiting owner approval.

| Behaviour | Reason | Alternative considered |
|---|---|---|
| Entries for screens, host navigation and confirmation answers, added to the designed set | A payment flow cannot be replayed without them | Replay screen inputs only |
| Recordings keep nothing above `INTERNAL` unless the application raises it; secrets never | Recordings leave the device in practice | Keep everything needed to replay |
| Capability results record a value or an error, not an opaque element | Replay must tell the two apart | A tagged JSON element |
| `Replay.install` and `Replay.run` inside `runADARTest`, not `Replayer.replay(configure)` | `runADARTest` cannot return a value on every target | A second test harness |
| The replayed strategy poses as the local agent | Routing then needs no connectivity or cloud policy | Recreate the recorded environment |
| `sha256Hex` moved from `adar-context` to `adar-contracts` as internal API | The runtime must not depend on the context module | A second copy |

## Limits

- A change of signed-in user does not replay, because capabilities are stubbed.
- Cancellations, supersession and the timing of overlapping work are not reproduced.
- `DecisionRecord` details (model, latency, response) are not recorded, only the strategy and commands.
- A state hash of a small, guessable state could be reversed by trial; treat recordings as sensitive.
