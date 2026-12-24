package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import com.fittrack.healthbridge.FitTrackHabits.Status
import java.time.LocalDate

class FitTrackHabitsTest {
    private val today=LocalDate.of(2026,12,25)
    private val days=(1..7).toSet()
    private val created=today.minusDays(7)
    private fun state(date:LocalDate=today,mode:FitTrackHabits.Mode=FitTrackHabits.Mode.STEPS,value:Double?=null,mark:String?=null)=
        FitTrackHabits.evaluate(date,today,created,days,mode,100.0,mark,value)
    @Test fun missingDataIsNeverMissed() {
        assertEquals(FitTrackHabits.Status.NO_DATA,state(today.minusDays(1)))
        assertEquals(FitTrackHabits.Status.NO_DATA,state(value=Double.NaN))
        assertEquals(FitTrackHabits.Status.PENDING,state(value=10.0))
        assertEquals(FitTrackHabits.Status.MISSED,state(today.minusDays(1),value=10.0))
    }
    @Test fun scheduleAndManualCheckins() {
        assertEquals(FitTrackHabits.Status.FUTURE,state(today.plusDays(1),value=100.0))
        assertEquals(FitTrackHabits.Status.UNSCHEDULED,state(today.minusDays(8),value=100.0))
        assertEquals(FitTrackHabits.Status.COMPLETE,state(mode=FitTrackHabits.Mode.MANUAL,mark="COMPLETE"))
        assertEquals(FitTrackHabits.Status.NO_DATA,state(today.minusDays(1),FitTrackHabits.Mode.MANUAL))
    }
    @Test fun unknownExcludedFromCompletionAndStreak() {
        val summary=FitTrackHabits.summarize(listOf(Status.COMPLETE,Status.UNSCHEDULED,Status.COMPLETE,Status.NO_DATA,Status.MISSED,Status.COMPLETE,Status.PENDING))
        assertEquals(75,summary.percentage)
        assertEquals(2,summary.best)
        assertEquals(1,summary.current)
        assertNull(FitTrackHabits.summarize(listOf(Status.NO_DATA,Status.FUTURE)).percentage)
    }
}
