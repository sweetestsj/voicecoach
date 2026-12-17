package com.voicecoach.core.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonotonicGenerationTest {
    @Test
    fun initialTokenZeroIsNeverCurrent() {
        val gate = MonotonicGeneration()
        assertEquals(0L, gate.current())
        assertFalse(gate.isCurrent(0L))
        assertFalse(gate.isCurrent(-1L))
        assertFalse(gate.isCurrent(1L))
    }

    @Test
    fun negativeInitialValueClampsToZero() {
        val gate = MonotonicGeneration(initial = -42L)
        assertEquals(0L, gate.current())
        assertFalse(gate.isCurrent(-42L))
        assertEquals(1L, gate.next())
        assertTrue(gate.isCurrent(1L))
    }

    @Test
    fun nextAdvancesMonotonicallyAndInvalidatesOlderTokens() {
        val gate = MonotonicGeneration()
        val first = gate.next()
        assertEquals(1L, first)
        assertTrue(gate.isCurrent(first))

        val second = gate.next()
        assertEquals(2L, second)
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        assertFalse(gate.isCurrent(3L))
    }
}
