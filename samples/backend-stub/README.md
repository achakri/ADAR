# backend-stub

Stands in for the application's inference proxy. It returns scripted proposals, holds no key and calls no vendor.

`./gradlew :samples:backend-stub:run` serves `POST http://127.0.0.1:8787/inference`.

## Using it from the sample apps

Debug builds only, and off unless asked for. With the stub running:

| Platform | Switch it on |
|---|---|
| iOS simulator | launch with `-cloudStub YES` |
| Android emulator | `adb shell am start -n io.github.achakri.adar.sample.android/.MainActivity --ez cloudStub true` (stop the app first) |

Then ask the assistant "where did my money go", a phrase only the stub understands. The apps use plain
HTTP here, to this machine only. A real backend needs TLS and its own check of who is calling.

In cloud mode the sample allows personal data to reach the backend, because what a user types is
personal. That is an explicit `CloudPolicy` in `SampleRuntime.kt`.

The UI tests for this are skipped when the stub is not running.
