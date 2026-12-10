# Versioning

## Data: events, saved state, capability input

Each has a version number. A payload must match it exactly unless you say how to upgrade older ones:

```kotlin
eventSchemaVersion = 2
migrateEvents(oldestSupported = 1) { from, payload -> /* return the version 2 shape, including "type" */ }

stateSchemaVersion = 2
migrateState(oldestSupported = 1) { from, state -> /* ... */ }

CapabilityDescriptor(key /* version = 2 */, ..., inputMigration = SchemaMigration(1) { from, input -> /* ... */ })
```

- Raise the version whenever an older payload would no longer decode or would mean something else.
- The upgraded payload is decoded, validated and authorized like any other.
- Newer versions are always refused. So are model proposals that are not current.
- If saved state cannot be upgraded, that screen starts from its initial state.

## Code: the SDK's public API

Each module's public surface is committed under `<module>/api/`.

```bash
./gradlew checkKotlinAbi     # fails if the code and the dumps disagree
./gradlew updateKotlinAbi    # after an intended change; review the diff and commit it
```

`adar-compose` and the Swift packages are not covered. The project is before 1.0: no compatibility
is promised yet, the dumps make changes visible.

## Recordings with streams

Recordings made without streams still replay. One that contains `stream` entries cannot be read by an
SDK from before streams existed.
