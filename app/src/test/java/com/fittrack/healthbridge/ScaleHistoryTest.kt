package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class ScaleHistoryTest {
    @Test fun legacyHistoryKeepsTimestampAndExactMetricLabels() {
        val entry = ScaleHistory.parse("2026-12-25 08:01:00 | 90.90 kg | BMI 30.4 | Fat 35.0% | Muscle 31.0% | Subcutaneous 19.0%").single()
        assertEquals("2026-12-25 08:01:00",entry.timestamp)
        assertEquals(90.90,entry.metrics.getValue("Weight"),0.001)
        assertEquals(35.0,entry.metrics.getValue("Body fat"),0.001)
        assertEquals(19.0,entry.metrics.getValue("Subcutaneous fat"),0.001)
        assertNull(entry.metrics["Protein"])
    }
    @Test fun historySortsAndDeduplicatesWithoutReplacingOlderMetric() {
        val first="2026-12-24 08:01:00 | 91.00 kg | Protein 15.0%"
        val second="2026-12-25 08:01:00 | 90.90 kg"
        val list=ScaleHistory.parse("$first\n$second\n$first")
        assertEquals(2,list.size)
        assertEquals(second.take(19),list.first().timestamp)
        assertEquals(first.take(19),list.first{it.metrics.containsKey("Protein")}.timestamp)
    }
}
