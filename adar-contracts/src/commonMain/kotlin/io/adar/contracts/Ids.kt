package io.adar.contracts

import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

public fun interface IdGenerator {
    public fun next(): String

    public companion object {
        @OptIn(ExperimentalUuidApi::class)
        public val Random: IdGenerator = IdGenerator { Uuid.random().toString() }
    }
}

public fun interface ADARClock {
    public fun nowMillis(): Long

    public companion object {
        public val System: ADARClock = ADARClock { Clock.System.now().toEpochMilliseconds() }
    }
}
