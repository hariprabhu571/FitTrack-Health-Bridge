package com.fittrack.healthbridge

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BodyTrendMetricsTest {
    private fun row(date:String,metrics:Map<String,Double>)=ScaleEntry(date,metrics)
    @Test fun exactlyTwentyBodyCardsAndLegacyKeysResolve(){
        assertEquals(20,BodyTrendMetric.cards.size)
        assertEquals(BodyTrendMetric.BFR,BodyTrendMetric.fromKey("Body fat"))
        assertEquals(BodyTrendMetric.PHYSICAL_AGE,BodyTrendMetric.fromKey("Body age"))
        assertEquals(BodyTrendMetric.MUSCLE_RATE,BodyTrendMetric.fromKey("Muscle"))
        assertEquals(BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.fromKey("Manual weight"))
        assertEquals(20,BodyTrendMetric.cards.map{it.title}.distinct().size)
    }
    @Test fun computedHistoryUsesSameObservationAndRetainsNegativeReferenceValues(){
        val records=listOf(
            row("2026-12-23 08:00:00",mapOf("Weight" to 100.0,"Body fat" to 25.0,"BMI" to 30.0,"Muscle" to 42.0)),
            row("2026-12-24 08:00:00",mapOf("Weight" to 96.0)), // never borrow another day's fat rate
            row("2026-12-25 08:00:00",mapOf("Weight" to 90.0,"Body fat" to 20.0,"BMI" to 27.0,"Muscle" to 40.0))
        )
        fun pts(metric:BodyTrendMetric)=bodyTrendPoints(metric,records,emptyList(),true,false)
        assertEquals(listOf(25.0,18.0),pts(BodyTrendMetric.FAT_MASS).map{it.value})
        assertEquals(listOf(75.0,72.0),pts(BodyTrendMetric.LEAN_MASS).map{it.value})
        assertTrue(pts(BodyTrendMetric.WEIGHT_CONTROL).all{it.value<0})
        assertEquals(listOf("Class I","Overweight"),pts(BodyTrendMetric.OBESITY_LEVEL).map{bodyTrendValue(BodyTrendMetric.OBESITY_LEVEL,it.value,false)})
        assertTrue(bodyTrendPoints(BodyTrendMetric.OBESITY_LEVEL,records,emptyList(),false,false).isEmpty())
        assertEquals("40.0 %",bodyTrendValue(BodyTrendMetric.MUSCLE_RATE,pts(BodyTrendMetric.MUSCLE_RATE).last().value,false))
    }
    @Test fun customRangeIncludesBothEndsAndNeverFillsMissingDays(){
        val records=listOf(
            row("2026-12-20 08:00:00",mapOf("Weight" to 94.0)),
            row("2026-12-22 08:00:00",mapOf("Weight" to 93.0)),
            row("2026-12-25 08:00:00",mapOf("Weight" to 90.0))
        )
        val points=bodyTrendPoints(BodyTrendMetric.WEIGHT,records,emptyList(),true,false)
        assertEquals(listOf(94.0,93.0),bodyTrendRange(points,LocalDate.parse("2026-12-25"),0,LocalDate.parse("2026-12-20") to LocalDate.parse("2026-12-22")).map{it.value})
        assertEquals(listOf(90.0),bodyTrendRange(points,LocalDate.parse("2026-12-25"),1,null).map{it.value})
    }
}
