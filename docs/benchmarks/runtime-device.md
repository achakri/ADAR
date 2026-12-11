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

**Not measured:** cold launch, CPU, battery, the size ADAR adds to an app (the whole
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

## Scrolling a long list that is changing

A list of 1,000 rows, updated every 100 ms while a UI test scrolls it. Same phone, release build,
2026-12-11, ten measured scrolls each. The hitch ratio is the time frames arrived late per second of
scrolling; lower is better. Apple's guidance treats under 5 ms/s as good and over 10 ms/s as poor.

| List | Rows identified by | Hitch ratio, average | Range | Hitches per scroll |
|---|---|---|---|---|
| Plain SwiftUI | their text | 6.0 ms/s | 0 to 17 | 1.2 |
| Through ADAR | their text, held in Kotlin | **24.4 ms/s** | 0 to 47 | 4.9 |
| Through ADAR | their text, copied into Swift | 12.7 ms/s | 0 to 23 | 2.6 |
| Through ADAR | **position** | **2.0 ms/s** | 0 to 13 | 0.3 |
| Runtime updating, rows not read from it | their text | 12.4 ms/s | 0 to 20 | 2.4 |

**Do not identify SwiftUI rows by values that live in Kotlin** (`id: \.self` on a list from state).
SwiftUI hashes and compares every identity on each update, and doing that across the language boundary
is slow: reading and hashing 1,000 strings took 0.59 ms from Kotlin state against 0.02 ms natively. With
rows identified by position, the same data through ADAR scrolled well, so the runtime and the crossing of
the rows themselves are not what stutters.

Readings are noisy: plain SwiftUI averaged 0 ms/s in an earlier run of five scrolls. Treat differences of
about 6 ms/s as no difference, which includes the last row of the table.

Position only suits lists whose rows do not move. For rows that do, identify them by an ID field.

### Rows that move

The same phone and method, with the last of the 1,000 rows moving to the top, renamed, on every update.

| List | Hitch ratio, average | Range | Hitches per scroll |
|---|---|---|---|
| Plain SwiftUI | 49 ms/s | 27 to 62 | 7.8 |
| Through ADAR, identified by the Kotlin object's ID field | 38 ms/s | 0 to 69 | 6.4 |
| Through ADAR, copied into Swift values first | 51 ms/s | 0 to 90 | 8.2 |

All three stutter. **ADAR adds nothing measurable here**: moving rows in a list this long, ten times a
second, is expensive in SwiftUI itself. The spread is too wide to rank the three. Identifying by an ID
field (`List(state.items, id: \.id)`) needs no copying.

Only a move of one row was measured, not insertion or removal.

Run the `ADARScroll` scheme on a device.

## Running it

Build the sample for a device in the Release configuration, then launch it with `-benchmark YES`:

```bash
xcrun devicectl device process launch --console --device <device> io.github.achakri.adar.ADARSample -benchmark YES
```

This replaces the XCTest metrics planned in `ARCHITECTURE.md` section 14: the figures needed here are
microsecond timings inside the runtime, which those metrics do not give.
