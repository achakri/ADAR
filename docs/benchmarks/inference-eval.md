# On-device inference evaluation (P4-01)

**Status: not done. No engine is selected and nothing has been measured.**

## What can be measured now (checked 2026-12-10)

| Item | Finding |
|---|---|
| Host | Apple M1 Pro, macOS 26.6.2, Xcode 26.6 |
| Apple Foundation Models | Reports `available` on the host Mac |
| Physical iPhone | None connected |
| Physical Android device | None connected (emulator only) |

## Consequences

- iOS: an adapter can be built and exercised on the Mac. Latency and memory figures would describe the Mac, not a phone.
- Android: candidate engines cannot be compared meaningfully on an emulator. ML Kit GenAI (Gemini Nano) needs a supported device.

## Still required

Availability, binary size, memory, P95 latency and classification accuracy per candidate, on a 200-utterance fixture that does not exist yet.
