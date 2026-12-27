package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class SleepGoalRangeTest {
    @Test fun defaultIncludesBothEndpoints() {
        val r=SleepGoalRange.fromStored(null,null)
        assertEquals("7–9 h",r.label)
        assertTrue(r.contains(7.0));assertTrue(r.contains(9.0))
        assertFalse(r.contains(6.999));assertFalse(r.contains(9.001))
        assertFalse(r.contains(null));assertFalse(r.contains(Double.NaN))
        assertEquals("Above goal",r.status(9.5))
        assertEquals("Below goal",r.status(6.5))
    }
    @Test fun preservesLegacyMinimumAndCustomMaximum() {
        val legacy=SleepGoalRange.fromStored("7.5",null)
        assertEquals(7.5,legacy.minimum,0.0);assertEquals(9.0,legacy.maximum,0.0)
        val restored=SleepGoalRange.fromStored("8","8.5")
        assertEquals("8–8.5 h",restored.label)
        assertTrue(restored.contains(8.5));assertFalse(restored.contains(9.0))
    }
    @Test fun invalidOrIncompleteSettingsAlwaysYieldValidRange() {
        assertEquals(SleepGoalRange(7.0,9.0),SleepGoalRange.fromStored("bad","6"))
        assertEquals(SleepGoalRange(10.0,11.0),SleepGoalRange.fromStored("10","9"))
        assertEquals(SleepGoalRange(23.5,24.0),SleepGoalRange.fromStored("23.5",null))
        assertFalse(SleepGoalRange.valid(9.0,7.0));assertFalse(SleepGoalRange.valid(7.0,7.0))
        assertFalse(SleepGoalRange.valid(0.0,9.0));assertFalse(SleepGoalRange.valid(7.0,25.0))
    }
}
