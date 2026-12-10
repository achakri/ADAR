# Runtime performance on a device

Measured 2026-12-10 on an iPhone 15 Pro (iOS 27.3), release build, three runs. The table gives the
worst P95 of the three.

| Metric | Target (P95) | Measured (P95) | Note |
|---|---|---|---|
| Event dispatch | < 10 ms | 0.007 ms | `send` to reducer, one event in flight, 10,000 events |
| State projection | < 20 ms | under 0.001 ms | Trivial reducer and validator |
| State reaching the main thread | none | 0.016 ms | Without drawing; see *To the display* for the UI target |
| Runtime initialization | < 300 ms | 0.063 ms | Two screens, process already running. **Not a cold launch** |
| Throughput | ≥ 5,000/s (set for the JVM) | 395,000 to 419,000/s | One screen, trivial reducer |
| Open and close a screen | none | 0.32 ms | Navigation state only, no UI |
| Memory over 4,000 screens | stable | 21 to 25 MB, no upward trend | Whole process |

The figures are the runtime's own overhead with trivial screens. Real reducers, state validation, large
states and recording will cost more; recording and `persistState` were off.

Classification by the on-device model is far slower and misses its target: see
[inference-eval.md](inference-eval.md).

**Not measured:** scrolling frame time, cold launch, CPU, battery, the size ADAR adds to an app (the whole
release sample executable is 8.3 MB), and anything on Android.

## To the display

Time from `send` to the refresh that shows the new state, through the real SwiftUI adapter. Same phone,
release build, six runs of 300 events each. **Target: P95 under 100 ms.**

| Screen | P50 | P95, worst run | Slowest sample |
|---|---|---|---|
| One line of text | 42 to 45 ms | 54.5 ms | 63 ms |
| Text and a list of 200 rows, one changing | 47 to 60 ms | 73.2 ms | 81 ms |

The time is taken at the second display refresh after SwiftUI handles the change, so it is an upper
estimate that includes about two frames of display delay. It is not measured with a camera.

One sample in the third run took 66 s. The benchmark did not then keep the screen awake, and a locked or
covered screen stops the timer that takes the reading; that is the likely cause, not a proven one. It is
left out of the table. The later three runs kept the screen awake, reported no interruption and had none.

Launch with `-renderBenchmark YES`.

## Running it

Build the sample for a device in the Release configuration, then launch it with `-benchmark YES`:

```bash
xcrun devicectl device process launch --console --device <device> io.adar.ADARSample -benchmark YES
```

This replaces the XCTest metrics planned in `ARCHITECTURE.md` section 14: the figures needed here are
microsecond timings inside the runtime, which those metrics do not give.
