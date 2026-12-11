package io.github.achakri.adar.contracts

import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Source of unique ids; replace it for deterministic tests. */
public fun interface IdGenerator {
    public fun next(): String

    public companion object {
        @OptIn(ExperimentalUuidApi::class)
        public val Random: IdGenerator = IdGenerator { Uuid.random().toString() }
    }
}

/** Source of time; replace it for deterministic tests. */
public fun interface ADARClock {
    public fun nowMillis(): Long

    public companion object {
        public val System: ADARClock = ADARClock { Clock.System.now().toEpochMilliseconds() }
    }
}
