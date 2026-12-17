package com.voicecoach.core.state

/**
 * Monotonic generation guard (`gen++`) for async operations and cache-hit fast paths.
 *
 * Every async load or transition request acquires a positive generation token via
 * [next] and commits results only when [isCurrent] holds. Thread-safe via synchronization so
 * concurrent dispatchers cannot issue duplicate or out-of-order tokens.
 *
 * If [Long.MAX_VALUE] is ever reached, [next] wraps fail-safely to `1L` (never `0L` or
 * negative) while invalidating the previous [Long.MAX_VALUE] token.
 */
class MonotonicGeneration(initial: Long = 0L) {
    private var current: Long = initial.coerceAtLeast(0L)

    @Synchronized
    fun current(): Long = current

    @Synchronized
    fun next(): Long {
        current = if (current >= Long.MAX_VALUE) 1L else current + 1L
        return current
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == current && token > 0L
}
