package com.fittrack.healthbridge

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MeasurementTrendDataTest {
    private val zone=ZoneId.of("UTC")
    private fun entry(raw:String,weight:Double,fat:Double)=ScaleEntry(raw,mapOf("Weight" to weight,"Body fat" to fat))
    @Test fun chartKeepsRecordedSameDayPointsAndExcludesInvalidMetricValues() {
        val records=listOf(
            entry("2026-12-25 06:30:00",90.0,35.0),
            entry("2026-12-25 06:00:00",90.4,35.5),
            entry("2026-12-23 07:00:00",91.0,101.0),
            entry("2026-12-20 08:00:00",0.0,35.0),
            entry("2026-12-15 08:00:00",92.0,34.0)
        )
        val end=LocalDate.parse("2026-12-25")
        val points=measurementRange(measurementTrendPoints(records,emptyList(),"Weight"),end,7)
        assertEquals(listOf(91.0,90.4,90.0),points.map{it.value})
        assertTrue(points[1].axis<points[2].axis)
        assertEquals(listOf(35.5,35.0),measurementRange(measurementTrendPoints(records,emptyList(),"Body fat"),end,7).map{it.value})
        assertEquals(4,measurementRange(measurementTrendPoints(records,emptyList(),"Weight"),end,null).size)
        assertTrue(measurementRange(points,end,0).isEmpty())
    }
    @Test fun manualAndScaleSourcesAreNotCombinedAndDateTimeIsHonest() {
        val scale=listOf(entry("2026-12-25 06:30:00",90.0,35.0))
        val savedAt=Instant.parse("2026-12-25T18:45:19Z").toEpochMilli()
        val manual=listOf(
            LocalLog("1","2026-12-25",savedAt,"weight","Manual weight",mapOf("manualWeight" to 83.25)),
            LocalLog("2","2026-12-24",savedAt,"weight","Manual weight",mapOf("manualWeight" to 83.75)),
            LocalLog("3","2026-12-25",savedAt,"water","Water",mapOf("water" to .75))
        )
        assertEquals(listOf(90.0),measurementTrendPoints(scale,manual,"Weight",zone).map{it.value})
        val manualPoints=measurementTrendPoints(scale,manual,"Manual weight",zone)
        assertEquals(listOf(83.75,83.25),manualPoints.map{it.value})
        assertEquals("24 Dec 2026",manualPoints[0].dateText)
        assertEquals("25 Dec 2026 · 6:45 PM",manualPoints[1].dateText)
        assertEquals("25 Dec 2026 · 6:30 AM",displayScaleTimestamp(scale.single().timestamp))
        assertEquals("25 Dec 2026",displayScaleTimestamp("2026-12-25"))
        assertEquals("Date unavailable",displayScaleTimestamp("invalid"))
    }
    @Test fun deltasUseActualValuesAndPercentagePoints(){
        assertEquals("90.00 kg",measurementValue("Weight",90.0))
        assertEquals("↓ −0.40 kg",measurementChange("Weight",90.0,90.4))
        assertEquals("↑ +0.5 pp",measurementChange("Body fat",35.5,35.0))
        assertEquals("Unchanged",measurementChange("Manual weight",83.25,83.25))
    }
}
