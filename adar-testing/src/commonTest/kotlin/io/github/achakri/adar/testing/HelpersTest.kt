package io.github.achakri.adar.testing

import io.github.achakri.adar.state.StateProjector
import io.github.achakri.adar.state.StateTransition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HelpersTest {
    @Serializable
    sealed class Good {
        @Serializable @SerialName("good.a") data object A : Good()
    }

    @Serializable
    sealed class Bad {
        @Serializable data object A : Bad()
    }

    @Test
    fun reduceAllFoldsEvents() {
        val adder = StateProjector<Int, Int> { current, event -> StateTransition(current + event) }
        assertEquals(listOf(1, 3), adder.reduceAll(0, 1, 2).map { it.state })
    }

    @Test
    fun reduceAllDetectsNonDeterminism() {
        var hidden = 0
        val impure = StateProjector<Int, Int> { _, _ -> StateTransition(++hidden) }
        assertFailsWith<IllegalStateException> { impure.reduceAll(0, 1) }
    }

    @Test
    fun serialNamesAreChecked() {
        assertStableSerialNames(Good.serializer(), "good")
        assertFailsWith<IllegalStateException> { assertStableSerialNames(Bad.serializer(), "bad") }
    }
}
