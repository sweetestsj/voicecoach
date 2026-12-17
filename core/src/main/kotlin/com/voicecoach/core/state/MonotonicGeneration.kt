package com.voicecoach.core.state

/**
 * Monotonic generation guard (`gen++`) for async operations and cache-hit fast paths.
 *
 * Every async load or transition request acquires a strictly increasing generation token via
 * [next] and commits results only when [isCurrent] holds. Thread-safe via synchronization so
 * concurrent dispatchers cannot issue duplicate or out-of-order tokens.
 */
class MonotonicGeneration(initial: Long = 0L) {
    private var current: Long = initial.coerceAtLeast(0L)

    @Synchronized
    fun current(): Long = current

    @Synchronized
    fun next(): Long {
        current += 1L
        return current
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == current && token > 0L
}
