package com.fittrack.healthbridge

import com.fittrack.healthbridge.FitTrackHabits.Status
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HabitReportTest{
    private val end=LocalDate.of(2026,12,25)
    private fun day(offset:Long,state:Status,amount:Double?=null)=HabitReport.Day(end.minusDays(offset),state,amount)

    @Test fun reportDenominatorsKeepUnknownAndPendingDistinct(){
        val report=HabitReport.Period(listOf(
            day(5,Status.COMPLETE,2.0),day(4,Status.MISSED,0.0),day(3,Status.NO_DATA),
            day(2,Status.UNSCHEDULED,10.0),day(1,Status.PENDING,1.0),day(0,Status.FUTURE,99.0)
        ))
        assertEquals(1,report.complete)
        assertEquals(1,report.missed)
        assertEquals(1,report.noData)
        assertEquals(1,report.pending)
        assertEquals(1,report.unscheduled)
        assertEquals(1,report.future)
        assertEquals(4,report.scheduled)
        assertEquals(2,report.observed)
        assertEquals(50,report.percentage)
        assertEquals(3,report.amountDays)
        assertEquals(1.0,report.latestAmount!!.recordedAmount!!,0.0)
        assertNull(HabitReport.Period(listOf(day(1,Status.NO_DATA),day(0,Status.PENDING))).percentage)
    }

    @Test fun exportRowsPreserveNumericSchemaAndEscapeUserText(){
        val h=FitTrackHabits.Habit(id="habit-id",name="Read, \"learn\"",target=2.5,customUnit="pages")
        val p=HabitReport.Period(listOf(day(2,Status.COMPLETE,3.0),day(1,Status.NO_DATA),day(0,Status.PENDING,0.0)))
        val rows=HabitReport.csvRows(h,p,end)
        assertTrue(rows.any{it.contains("\"Habit [habit-id] Read, \"\"learn\"\" · Status: Complete\",1,day")})
        assertTrue(rows.any{it.contains("Status: No data\",1,day")})
        assertTrue(rows.any{it.contains("Recorded amount\",0.0,pages")})
        assertFalse(rows.any{it.startsWith(end.minusDays(1).toString())&&it.contains("Recorded amount")})
        assertTrue(rows.any{it.contains("Completed days\",1,days")})
        assertTrue(rows.any{it.contains("Scheduled days\",3,days")})
        assertTrue(rows.any{it.contains("Observed outcomes\",1,days")})
        assertTrue(rows.any{it.contains("No-data days\",1,days")})
        assertTrue(rows.any{it.contains("Completion of observed outcomes\",100,%")})
        assertTrue(rows.any{it.contains("Current daily target\",2.5,pages")})
        val unsafe=h.copy(name="=example",customUnit="=formula")
        assertTrue(HabitReport.csvRows(unsafe,p,end).any{it.endsWith(",'=formula")})
    }

    @Test fun noOutcomesDoesNotExportAFalsePercentageOrCheckboxAmount(){
        val h=FitTrackHabits.Habit(name="Manual check")
        val p=HabitReport.Period(listOf(day(0,Status.PENDING),day(1,Status.NO_DATA)))
        val rows=HabitReport.csvRows(h,p,end)
        assertFalse(rows.any{it.contains("Completion of observed outcomes")||it.contains("Recorded amount")})
        assertTrue(rows.any{it.contains("Scheduled days,2,days")})
        assertTrue(rows.any{it.contains("Observed outcomes,0,days")})
    }
}
