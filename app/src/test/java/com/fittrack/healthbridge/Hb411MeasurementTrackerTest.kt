package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class Hb411MeasurementTrackerTest {
    @Test fun completionWithoutStableIsNotReady() {
        val tracker = Hb411MeasurementTracker()
        repeat(108) {
            val result = tracker.observe(91.0, false, 255)
            assertFalse(result.readyForAutomaticSave)
            assertTrue(result.completedWithoutStable)
            assertNull(result.hardwareConfirmedKg)
        }
    }

    @Test fun stableThenCompletionIsReady() {
        val tracker = Hb411MeasurementTracker()
        assertFalse(tracker.observe(91.0, true, 0).readyForAutomaticSave)
        val result = tracker.observe(91.0, false, 255)
        assertTrue(result.readyForAutomaticSave)
        assertEquals(91.0, result.hardwareConfirmedKg!!, 0.001)
    }

    @Test fun changedWeightInvalidatesOldStableValue() {
        val tracker = Hb411MeasurementTracker()
        tracker.observe(91.0, true, 0)
        val result = tracker.observe(92.0, false, 255)
        assertFalse(result.readyForAutomaticSave)
        assertNull(result.hardwareConfirmedKg)
    }

    @Test fun resetPreventsPreviousSessionReuse() {
        val tracker = Hb411MeasurementTracker()
        tracker.observe(91.0, true, 0)
        tracker.reset()
        assertFalse(tracker.observe(91.0, false, 255).readyForAutomaticSave)
    }

    @Test fun invalidWeightsAreIgnored() {
        val tracker = Hb411MeasurementTracker()
        assertNull(tracker.observe(Double.NaN, true, 255).candidateKg)
        assertNull(tracker.observe(999.0, true, 255).candidateKg)
    }
}
