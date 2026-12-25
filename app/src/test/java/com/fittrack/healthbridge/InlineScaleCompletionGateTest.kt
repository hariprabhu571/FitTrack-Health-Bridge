package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class InlineScaleCompletionGateTest {
    @Test fun repeatedCompletionWithoutActivePhaseCannotSave() {
        val gate = InlineScaleCompletionGate()
        repeat(30) { assertFalse(gate.observe(91.2, 255, 450, it * 600L)) }
    }

    @Test fun activeThenSettledCompletionPermitsOnlyOneSave() {
        val gate = InlineScaleCompletionGate()
        assertFalse(gate.observe(91.2, 0, 0, 0L))
        repeat(3) { assertFalse(gate.observe(91.2, 255, 450, (it + 1) * 500L)) }
        assertTrue(gate.observe(91.2, 255, 450, 2000L))
        // A save is not consumed just because composition is unavailable.
        assertTrue(gate.observe(91.2, 255, 450, 2500L))
        gate.markSaved()
        assertFalse(gate.observe(91.2, 255, 450, 3000L))
    }

    @Test fun invalidAdcOrWeightDoesNotSave() {
        val gate = InlineScaleCompletionGate()
        assertFalse(gate.observe(91.2, 0, 0, 0L))
        repeat(6) { assertFalse(gate.observe(91.2, 255, 65535, (it + 1) * 500L)) }
        assertFalse(gate.observe(Double.NaN, 255, 450, 3500L))
        assertFalse(gate.observe(999.0, 255, 450, 4000L))
        assertTrue(gate.observe(91.2, 255, 450, 4500L))
    }

    @Test fun changedWeightAndLongGapResetSettling() {
        val gate = InlineScaleCompletionGate()
        assertFalse(gate.observe(91.0, 0, 0, 0L))
        repeat(3) { assertFalse(gate.observe(91.0, 255, 450, (it + 1) * 500L)) }
        assertFalse(gate.observe(91.3, 255, 450, 2000L))
        repeat(3) { assertFalse(gate.observe(91.3, 255, 450, 2500L + it * 500L)) }
        assertFalse(gate.observe(91.3, 255, 450, 7000L))
        repeat(3) { assertFalse(gate.observe(91.3, 255, 450, 7500L + it * 500L)) }
        assertTrue(gate.observe(91.3, 255, 450, 9000L))
    }

    @Test fun scanRestartDoesNotReusePreviousSession() {
        val old = InlineScaleCompletionGate()
        old.observe(91.0, 0, 0, 0L)
        repeat(4) { old.observe(91.0, 255, 450, 500L + it * 500L) }
        val restarted = InlineScaleCompletionGate()
        repeat(12) { assertFalse(restarted.observe(91.0, 255, 450, it * 500L)) }
    }
}
