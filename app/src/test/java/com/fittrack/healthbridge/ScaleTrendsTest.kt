package com.fittrack.healthbridge

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ScaleTrendsTest {
    private fun e(timestamp:String,weight:Double,fat:Double=35.0)=ScaleEntry(timestamp,mapOf("Weight" to weight,"Body fat" to fat))

    @Test fun latestValidValuePerRecordedDayExcludesInvalidDuplicateAndOutOfRangeDates(){
        val end=LocalDate.parse("2026-12-25")
        val records=listOf(
            e("2026-12-19 06:00:00",90.0,35.0),
            e("2026-12-20 22:00:00",0.0,45.0),
            e("2026-12-20 10:00:00",89.0,34.5),
            e("2026-12-20 08:00:00",89.3,35.0),
            e("2026-12-21 10:00:00",Double.NaN),
            e("2026-12-23 12:00:00",88.0,120.0),
            e("2026-12-23 08:00:00",88.2,34.0),
            e("2026-12-18 12:00:00",92.0),
            e("2026-12-26 12:00:00",87.0),
            e("invalid",90.0)
        )
        assertEquals(listOf(end.minusDays(6) to 90.0,end.minusDays(5) to 89.0,end.minusDays(2) to 88.0),scaleDailySeries(records,"Weight",end,7))
        assertEquals(listOf(end.minusDays(6) to 35.0,end.minusDays(5) to 34.5,end.minusDays(2) to 34.0),scaleDailySeries(records,"Body fat",end,7))
        assertTrue(scaleDailySeries(records,"Weight",end,0).isEmpty())
        assertTrue(scaleDailySeries(emptyList(),"Weight",end,7).isEmpty())
    }

    @Test fun progressRequiresRecordedInputsAndHandlesBothDirections(){
        assertNull(recordedWeightProgress(null,90.0,80.0))
        assertNull(recordedWeightProgress(0.0,90.0,80.0))
        assertNull(recordedWeightProgress(100.0,Double.NaN,80.0))
        assertNull(recordedWeightProgress(80.0,80.0,80.0))
        assertEquals(RecordedWeightProgress(50,10.0,false),recordedWeightProgress(100.0,90.0,80.0))
        assertEquals(RecordedWeightProgress(50,5.0,false),recordedWeightProgress(70.0,75.0,80.0))
        assertEquals(RecordedWeightProgress(100,0.0,false),recordedWeightProgress(90.0,80.0,80.0))
        assertEquals(RecordedWeightProgress(0,25.0,true),recordedWeightProgress(100.0,105.0,80.0))
        assertEquals(RecordedWeightProgress(50,10.0,false),recordedWeightProgress(100.0,70.0,80.0))
    }
}
