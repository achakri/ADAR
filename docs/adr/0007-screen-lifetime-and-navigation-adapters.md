# ADR-0007: A screen instance lives as long as its back-stack entry; Navigation 3 on Android, a path-bound NavigationStack on iOS

Status: Accepted by the owner on 2026-12-10.

## Context
ViewModels normally survive configuration changes and back navigation because they are scoped to back-stack entries. Without ViewModels, ADAR needs its own scoping rule. Navigation is runtime-controlled (spec §2), and the adapters for NavigationStack and Compose must stay consistent with the runtime's back stack.

## Decision
- **Screen state belongs to the runtime back-stack entry.** Push creates the instance, with initial state from typed route params. Pop, Replace or ResetTo dispose it. Views only attach and detach. Leaving composition or disappearing does not destroy state.
- The navigation state, `NavigationState.backStack`, lives in `ADARApplicationState` and changes only on the app lane through the pure `NavigationCoordinator.reduce`, with guards applied. Screens request navigation through `ADARCommand.Navigate`, never through state flags. That satisfies spec §7: navigation is not a persistent screen-state mutation.
- **Android:** use androidx.navigation3 `NavDisplay`, whose back stack is a plain list that the caller owns. That list is fed from runtime state. System back calls `bridge.navigate(Pop)`. No `NavController` and no ViewModel store decorator are used.
- **iOS:** use `NavigationStack(path:)`. The path is derived from the runtime back stack, and the root is entry 0. When the user swipes back, the binding setter fires, and the navigator calls `popTo(lastKeptId)`. Pushes that originate in the binding are ignored, because only the runtime pushes.

## Alternatives
- Navigation 2 (`NavHost`/`NavController`). Rejected: it owns its own back stack, which would give two sources of truth.
- A custom `AnimatedContent` host with no navigation library. Possible, but it loses predictive back and per-entry saveable state.

## Consequences
- Rotation and process-alive back navigation keep state with no ViewModel.
- Process-death restoration is explicit (Phase 2).
- Navigation 3 is a network dependency, and its API is young. Its use is isolated inside `ADARNavHost`.
