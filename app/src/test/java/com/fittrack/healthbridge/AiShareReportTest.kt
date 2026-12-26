package com.fittrack.healthbridge
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AiShareReportTest {
    private val end=LocalDate.parse("2026-12-26")
    @Test fun datesAndMissingVersusZero(){
        val text=AiShareReport.build(AiShareReport.Range.WEEK,end,false,listOf(
            AiShareReport.Series("Steps","steps",listOf(end.minusDays(7) to 900.0,end to 0.0,end.plusDays(1) to 800.0),true),
            AiShareReport.Series("Weight","kg",emptyList())
        ),emptyList())
        assertTrue(text.contains("2026-12-20 through 2026-12-26"))
        assertTrue(text.contains("recorded days: 1/7"))
        assertTrue(text.contains("2026-12-26: 0"))
        assertFalse(text.contains("900"))
        assertFalse(text.contains("800"))
        assertTrue(text.contains("No recorded values in range."))
    }
    @Test fun monthlyAndCalendarRanges(){
        assertEquals(end.minusDays(29),AiShareReport.Range.MONTH.start(end))
        assertEquals(LocalDate.parse("2026-06-27"),AiShareReport.Range.HALF_YEAR.start(end))
        assertEquals(LocalDate.parse("2025-12-27"),AiShareReport.Range.YEAR.start(end))
    }
    @Test fun demoWeeklyWithHabitStatuses(){
        val start=AiShareReport.Range.YEAR.start(end)
        val text=AiShareReport.build(AiShareReport.Range.YEAR,end,true,listOf(
            AiShareReport.Series("Workout","min",listOf(start to 5.0,start.plusDays(5) to 30.0),true)
        ),listOf(AiShareReport.HabitSummary("Gym",listOf(
            AiShareReport.HabitDay(start,"COMPLETE"),AiShareReport.HabitDay(start.plusDays(1),"NO_DATA")
        ))))
        assertTrue(text.contains("DEMO / SAMPLE DATA ONLY"))
        assertTrue(text.contains("Gym"))
        assertTrue(text.contains("2025-12-27 to 2026-01-02: n=2, sum=35"))
        assertTrue(text.contains("complete=1, missed=0, no data=1"))
    }
    @Test fun annualCoverageCanDifferAcrossMetrics(){
        val start=AiShareReport.Range.YEAR.start(end)
        val allWorkouts=(0L..364L).map{start.plusDays(it) to 20.0}
        val limitedSteps=(0L..29L).map{end.minusDays(it) to if(it==0L)0.0 else 1000.0}
        val report=AiShareReport.build(AiShareReport.Range.YEAR,end,false,listOf(
            AiShareReport.Series("Workouts","min",allWorkouts,true),
            AiShareReport.Series("Steps","steps",limitedSteps,true)),emptyList())
        assertTrue(report.contains("recorded days: 365/365"))
        assertTrue(report.contains("recorded days: 30/365"))
        assertTrue(report.contains("Recorded total: 29000"))
        assertTrue(report.contains("Missing values are not zero"))
    }
    @Test fun labelsAndIntentBounds(){
        assertFalse(AiShareReport.safeLabel("Pushups\nname@example.org 1234567890").contains("example.org"))
        assertFalse(AiShareReport.safeLabel("Pushups 1234567890").contains("1234567890"))
        assertTrue(AiShareReport.safeLabel("X".repeat(100)).length<=72)
        val points=(0L..364L).map{end.minusDays(it) to 1234.5}
        val report=AiShareReport.build(AiShareReport.Range.YEAR,end,false,(1..100).map{AiShareReport.Series("Metric $it","cm",points)},emptyList())
        assertTrue(report.length<=AiShareReport.MAX_CHARS)
        assertTrue(report.contains("Detailed rows omitted"))
        assertTrue(report.contains("Metric 100"))
    }
}
