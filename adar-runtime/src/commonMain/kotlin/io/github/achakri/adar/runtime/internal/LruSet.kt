package io.github.achakri.adar.runtime.internal

/** Bounded set of recently seen ids. Not thread-safe: owned by one lane. */
internal class LruSet(private val capacity: Int) {
    private val items = LinkedHashSet<String>()

    /** False if [id] was already present. */
    fun add(id: String): Boolean {
        if (!items.add(id)) return false
        if (items.size > capacity) {
            val eldest = items.iterator()
            eldest.next()
            eldest.remove()
        }
        return true
    }
}
