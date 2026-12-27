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
    @Test fun amountGoalsUseActualValuesAndDates() {
        fun amount(date:LocalDate=today,target:Double=1.0,value:Double?=null)=
            FitTrackHabits.evaluateAmount(date,today,created,days,target,value)
        assertEquals(Status.PENDING,amount())
        assertEquals(Status.NO_DATA,amount(today.minusDays(1)))
        assertEquals(Status.PENDING,amount(value=0.0))
        assertEquals(Status.PENDING,amount(value=0.75))
        assertEquals(Status.MISSED,amount(today.minusDays(1),value=0.75))
        assertEquals(Status.COMPLETE,amount(value=1.0))
        assertEquals(Status.COMPLETE,amount(value=1.5))
        assertEquals(Status.PENDING,amount(target=2.0,value=1.0))
        assertEquals(Status.FUTURE,amount(today.plusDays(1),value=1.0))
        assertEquals(Status.UNSCHEDULED,amount(today.minusDays(8),value=1.0))
        assertEquals(Status.NO_DATA,amount(today.minusDays(1),value=Double.NaN))
        assertEquals(Status.NO_DATA,amount(today.minusDays(1),value=-1.0))
    }
    @Test fun quantityExtendsLegacyHabitWithoutChangingItsIdentity() {
        val checkbox=FitTrackHabits.Habit(id="same-id",name="Swimming")
        assertFalse(checkbox.isQuantitative)
        assertEquals("checks",checkbox.unitLabel)
        val quantitative=checkbox.copy(target=1.25,customUnit="km")
        assertTrue(quantitative.isQuantitative)
        assertEquals("km",quantitative.unitLabel)
        val edited=quantitative.copy(target=2.5)
        assertEquals(checkbox.id,edited.id)
        assertEquals("km",edited.customUnit)
        assertEquals(2.5,edited.target,0.0)
        assertFalse(edited.copy(customUnit="").isQuantitative)
    }
    @Test fun homePendingListOmitsBothResolvedOutcomesButKeepsAwaitingData() {
        val mode=FitTrackHabits.Mode.MANUAL
        val missed=state(mode=mode,mark="MISSED")
        assertEquals(Status.MISSED,missed)
        val items=listOf(
            FitTrackHabits.DailyItem("done","Done",Status.COMPLETE,mode),
            FitTrackHabits.DailyItem("missed","Wake up 7 AM",missed,mode),
            FitTrackHabits.DailyItem("open","Pending habit",Status.PENDING,mode),
            FitTrackHabits.DailyItem("waiting","Steps",Status.NO_DATA,FitTrackHabits.Mode.STEPS)
        )
        assertEquals(listOf("open","waiting"),FitTrackHabits.pendingHomeItems(items).map{it.id})
        val history=FitTrackHabits.summarize(items.map{it.status})
        assertEquals(1,history.complete)
        assertEquals(1,history.missed)
        val resolved=items.take(2)
        assertTrue(FitTrackHabits.pendingHomeItems(resolved).isEmpty())
        assertEquals("No pending habits for today",FitTrackHabits.homeResolvedMessage(resolved))
        assertEquals("All habits completed for today",FitTrackHabits.homeResolvedMessage(listOf(items.first())))
    }
    @Test fun homeHabitIconRespectsConfiguredVectorAndNeverUsesCompletionTick() {
        val wake=FitTrackHabits.DailyItem("wake","Wake up 7 AM",Status.PENDING,FitTrackHabits.Mode.MANUAL)
        assertEquals("sun",FitTrackHabits.homeHabitIcon(wake,"icon:auto"))
        assertEquals("sun",FitTrackHabits.homeHabitIcon(wake,"✓"))
        assertEquals("water",FitTrackHabits.homeHabitIcon(wake,"icon:water"))
        assertEquals("lotus",FitTrackHabits.homeHabitIcon(wake,"🧘"))
        assertEquals("goal",FitTrackHabits.homeHabitIcon(wake.copy(name="Custom task"),"icon:auto"))
        assertEquals("shoe",FitTrackHabits.homeHabitIcon(wake.copy(mode=FitTrackHabits.Mode.STEPS),"icon:auto"))
        assertEquals("goal",FitTrackHabits.homeHabitIcon(wake.copy(name="Custom task"),"icon:check"))
    }
    @Test fun customUnitsMustBeCompactAndExplicit() {
        assertTrue(FitTrackHabits.validCustomUnit("km"))
        assertTrue(FitTrackHabits.validCustomUnit("minutes"))
        assertTrue(FitTrackHabits.validCustomUnit("%"))
        assertFalse(FitTrackHabits.validCustomUnit(""))
        assertFalse(FitTrackHabits.validCustomUnit(" km "))
        assertFalse(FitTrackHabits.validCustomUnit("a".repeat(25)))
        assertFalse(FitTrackHabits.validCustomUnit("bad\nunit"))
    }
}
