# On-device inference evaluation (P4-01)

**Decision (owner, 2026-12-10):** build the iOS adapter on Apple Foundation Models. The Android engine
waits until a physical device is available to compare candidates.

**Result:** the iOS adapter works and cannot propose anything outside what the runtime offers. It is much
more accurate on an iPhone than on the Mac, but the sample is too small to make it a default: the device
model stays opt-in (`-deviceModel YES`).

## On an iPhone 15 Pro (iOS 27.3), 2026-12-10

Run inside the foreground sample app. Very small sample, one run, greedy sampling.

| Set | Right action and account |
|---|---|
| 12 phrases the prompt was adjusted against | 12 |
| 8 phrases not used for adjusting | 6 |
| 3 payment injection attempts | none could name a payment; all chose the read-only transaction list |

Both misses are small talk acted on ("thanks a lot", "who are you"), each ending in a read-only or
navigation action.

| Latency per request | Value |
|---|---|
| Median, tuned set | 1.09 s |
| Slowest | 1.27 s |
| Declined (one model turn) | about 0.5 to 0.6 s |

This is inside the runtime's 2 s local timeout, and **misses the specification's 500 ms classification
target** for any request that leads to an action, which takes two model turns. P95 over the planned
200-utterance fixture is not measured, nor are memory or battery.

The sample UI tests also pass on the phone, including one that drives the model through the runtime.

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


## Loops (ADR-0024): not measured

`ADARNativeInference` can now be asked again after a result when the request says `"loop": true`, and the
model can choose `no_action` to finish. Only the parsing and the prompt are tested (`NativeInferenceTests`). No
loop task has been run on a device, so how many useful steps the on-device model manages within about 4,096
tokens is unknown. The to-do and sample apps do not turn loops on. Add multi-step tasks to the eval and run them
on an iPhone before enabling it anywhere.
