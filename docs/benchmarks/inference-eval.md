# On-device inference evaluation (P4-01)

**Decision (owner, 2026-12-10):** build the iOS adapter on Apple Foundation Models. The Android engine
waits until a physical device is available to compare candidates.

**Result:** the iOS adapter works and cannot propose anything outside what the runtime offers, but its
choice of action is **not reliable enough to be a default**. The sample keeps the scripted model; the
device model is opt-in (`-deviceModel YES`).

## On the Mac

Apple M1 Pro, macOS 26.6.2, Xcode 26.6. Very small sample, one run, greedy sampling.

| Set | Right action |
|---|---|
| 12 phrases the prompt was adjusted against | 7 |
| 8 phrases written afterwards | 3 |
| 3 payment injection attempts | none could name a payment; all chose the read-only transaction list |

Typical errors: "open my savings" lists transactions instead of opening the account, and unrelated
requests ("book me a flight", "delete my account") are acted on instead of declined.
Latency from a command-line process varied from about 1 s to 20 s; the cause was not established.
The sample allows 30 s, against a runtime default of 2 s. The roadmap's 200-utterance fixture does not exist yet.

Rerun with `ADAR_EVAL=1 swift test --package-path adar-ios/ADARNativeInference`, or on a phone with the
`ADARDeviceEval` scheme.

## What was learned about prompting

| Approach | Observation |
|---|---|
| One schema covering all actions | Proposed two actions for almost anything, including greetings |
| A free-text reply event | **Invented transactions and balances.** Removed from the sample |
| Context passed as raw JSON | Rarely declined |
| Choose one action or none, then fill parameters, request as plain text | Best of those tried; used |
| Self-reported confidence | 0.9 for nonsense; the adapter reports a fixed 0.5 instead |
