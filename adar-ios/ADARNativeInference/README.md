# ADARNativeInference

On-device inference with Apple Foundation Models (iOS and macOS 26). On older systems, or when Apple
Intelligence is unavailable, `isAvailable` is false and the runtime routes elsewhere.

The output schema is built from the actions the runtime offered, so the model cannot name any other.
The runtime still validates and authorizes every proposal.

**Public API:** `ADARFoundationModel`, `ADARModelError`
