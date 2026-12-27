package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DashboardStreakTest {
    private val today=LocalDate.parse("2026-01-10")
    @Test fun pendingTodayPreservesYesterdayButClosedGapBreaks() {
        val records=mutableMapOf(today.minusDays(1) to 10.0,today.minusDays(2) to 12.0,today.minusDays(4) to 15.0)
        val prior=DashboardStreak.minimum(today,10.0){records[it]}
        assertEquals(2,prior.days);assertFalse(prior.includesToday)
        records[today]=10.0
        assertEquals(3,DashboardStreak.minimum(today,10.0){records[it]}.days)
        records.remove(today.minusDays(1))
        assertEquals(1,DashboardStreak.minimum(today,10.0){records[it]}.days)
        records.remove(today)
        assertEquals(0,DashboardStreak.minimum(today,10.0){records[it]}.days)
    }
    @Test fun missingGoalInvalidAndBelowTargetNeverCount() {
        assertNull(DashboardStreak.minimum(today,null){100.0}.days)
        assertFalse(DashboardStreak.goalMet(Double.NaN,3.0))
        assertFalse(DashboardStreak.goalMet(-1.0,3.0))
        assertFalse(DashboardStreak.goalMet(2.99,3.0))
        assertTrue(DashboardStreak.goalMet(3.0,3.0))
    }
    @Test fun weightCountsDatedUniqueObservationsNotDirection() {
        val dates=setOf(today,today.minusDays(1),today.minusDays(3))
        assertEquals(2,DashboardStreak.weight(today,dates).days)
        assertEquals(1,DashboardStreak.weight(today.plusDays(1),setOf(today)).days)
        assertEquals(0,DashboardStreak.weight(today.plusDays(2),setOf(today)).days)
    }
    @Test fun calorieLoggingNeverRewardsRestrictionOrBudget() {
        val values=mapOf(today to 2300.0,today.minusDays(1) to 1500.0,today.minusDays(2) to 100.0)
        val count=DashboardStreak.calories(today){values[it]}
        assertEquals(3,count.days);assertFalse(count.kind.reward)
        assertEquals("Logged: 50% of budget",DashboardStreak.calorieBudgetLabel(1000.0,2000.0))
        assertEquals("No calories logged",DashboardStreak.calorieBudgetLabel(null,2000.0))
    }
    @Test fun inclusiveSleepRangeAndUnverifiedHistory() {
        val range=SleepGoalRange(7.0,9.0)
        val values=mapOf(today to 9.0,today.minusDays(1) to 7.0,today.minusDays(2) to 9.01)
        val count=DashboardStreak.count(today,DashboardStreak.Kind.GOAL){range.contains(values[it])}
        assertEquals(2,count.days)
        val uncertain=DashboardStreak.minimum(today,10.0,{it==today.minusDays(1)}){null}
        assertTrue(uncertain.historicalUnverified);assertEquals("—",uncertain.display)
    }
}
