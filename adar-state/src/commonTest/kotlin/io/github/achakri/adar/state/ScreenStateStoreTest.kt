@file:OptIn(InternalADARApi::class)

package io.github.achakri.adar.state

import io.github.achakri.adar.contracts.ADARError
import io.github.achakri.adar.contracts.ADARScreenState
import io.github.achakri.adar.contracts.ADARStateUpdate
import io.github.achakri.adar.contracts.InternalADARApi
import io.github.achakri.adar.contracts.UpdateSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ScreenStateStoreTest {
    private data class Counter(val count: Int) : ADARScreenState

    private fun store(id: String = "a") =
        ScreenStateStore(id, "counter", Counter(0)) { if (it.count < 0) listOf("negative") else emptyList() }

    private fun update(base: Long, count: Int) =
        ADARStateUpdate("u", "c", "a", base + 1, base, Counter(count), UpdateSource.EVENT)

    @Test
    fun commitIncrementsRevision() {
        val store = store()
        assertIs<CommitResult.Committed<Counter>>(store.commit(update(0, 1)))
        assertEquals(1, store.snapshot.value.revision)
    }

    @Test
    fun staleBaseIsRejected() {
        val store = store()
        store.commit(update(0, 1))
        val result = assertIs<CommitResult.Rejected>(store.commit(update(0, 2)))
        assertIs<ADARError.StaleStateUpdate>(result.error)
        assertEquals(Counter(1), store.snapshot.value.state)
    }

    @Test
    fun invalidStateIsRejected() {
        val store = store()
        val result = assertIs<CommitResult.Rejected>(store.commit(update(0, -1)))
        assertIs<ADARError.SchemaValidationFailed>(result.error)
        assertEquals(0, store.snapshot.value.revision)
    }

    @Test
    fun storesAreIsolated() {
        val a = store("a")
        val b = store("b")
        a.commit(update(0, 5))
        assertEquals(Counter(0), b.snapshot.value.state)
    }
}
