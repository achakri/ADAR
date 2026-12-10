# ADR-0005: `ADARScreen<S, E>` has two type parameters; events are sealed classes

Status: Proposed. It is a small deviation from the spec's DX example.

## Context
The spec's §9 examples use `ADARScreen<AccountState>` together with `screen.send(AccountEvent.OnRefresh)` and Swift `screen.send(.refresh)`. With only `S`, `send` would have to accept any `ADARScreenEvent`, so a typo such as sending a ProfileEvent to the account screen would compile.

## Decision
- The Kotlin type is `ADARScreen<S : ADARScreenState, E : ADARScreenEvent>`, and the Swift type is `ADARScreen<State, Event>`. Apps write `typealias AccountScreen = ADARScreen<AccountState, AccountEvent>` to get the spec's one-name ergonomics.
- Screen events must be `@Serializable sealed class` (not `sealed interface`). Kotlin classes export to ObjC as classes. That lets Swift declare `extension AccountEvent { static var refresh: AccountEvent { … } }`, so `.refresh` resolves against the concrete generic parameter. Implicit member syntax does not work on protocol existentials.
- The Kotlin class is exported as `ADARScreenHandle` (`@ObjCName`), so it does not clash with the Swift adapter's `ADARScreen`.
- The typed handle comes from `ScreenDefinition.attach(runtime, instanceId)`. That is a member of a generic class, so Swift keeps the types. ObjC export erases generic *functions*, so `runtime.attach` stays the untyped primitive.

## Consequences
- Event mix-ups are caught at compile time on both platforms.
- There is one sugar extension per screen in Swift. It is optional, and app code owns it.
