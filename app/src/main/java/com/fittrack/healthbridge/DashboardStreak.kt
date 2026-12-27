package com.fittrack.healthbridge

import java.time.LocalDate

/**
 * A count of consecutive qualifying dated observations. Today is provisional:
 * if it has not qualified yet, count back from yesterday; a closed-day gap
 * always breaks the streak. Never fill missing days with a prior reading.
 * Counts are derived against the current configured goal, not persisted awards.
 */
internal object DashboardStreak {
    enum class Kind(val description: String, val reward: Boolean) {
        GOAL("goal streak", true),
        WEIGHT("measurement logging streak", true),
        CALORIES("days with meals logged", false)
    }

    data class Count(val kind: Kind, val days: Int?, val includesToday: Boolean, val historicalUnverified: Boolean = false) {
        val display: String get() = if (historicalUnverified && days==0) "—" else days?.toString() ?: "—"
        fun description(sample: Boolean = false): String {
            val prefix = if (sample) "Sample " else ""
            val count = days ?: return "${prefix}${kind.description}: no configured goal"
            val unit = if (count == 1) "day" else "days"
            val today = if (includesToday) "includes today" else "today not counted yet"
            val uncertainty = if(historicalUnverified) ", older date not verified" else ""
            return "${prefix}${kind.description}: $count $unit, $today$uncertainty"
        }
    }

    fun count(today: LocalDate, kind: Kind, unverified: (LocalDate) -> Boolean = { false }, qualifies: (LocalDate) -> Boolean): Count {
        val includesToday = qualifies(today)
        var cursor = if (includesToday) today else today.minusDays(1)
        var count = 0
        while (qualifies(cursor)) {
            count++
            cursor = cursor.minusDays(1)
        }
        return Count(kind, count, includesToday, unverified(cursor))
    }

    fun goalMet(value: Double?, target: Double?): Boolean =
        target != null && target.isFinite() && target > 0.0 &&
            validRecord(value) && value!! + 1e-9 >= target

    fun minimum(today: LocalDate, target: Double?, unverified: (LocalDate) -> Boolean = { false }, reading: (LocalDate) -> Double?): Count {
        if (target == null || !target.isFinite() || target <= 0.0)
            return Count(Kind.GOAL, null, false)
        return count(today, Kind.GOAL, unverified) { goalMet(reading(it), target) }
    }

    fun validRecord(value: Double?): Boolean =
        value != null && value.isFinite() && value >= 0.0

    /** Logging is independent of the amount consumed or of any calorie budget. */
    fun calories(today: LocalDate, unverified: (LocalDate) -> Boolean = { false }, reading: (LocalDate) -> Double?): Count =
        count(today, Kind.CALORIES, unverified) { validRecord(reading(it)) }

    /** Only dates with a positive saved weight count; daily direction is irrelevant. */
    fun weight(today: LocalDate, measuredDates: Set<LocalDate>): Count =
        count(today, Kind.WEIGHT) { it in measuredDates }

    /** Descriptive comparison only, not a target-met award or health judgment. */
    fun calorieBudgetLabel(value: Double?, budget: Double?): String {
        if (budget == null || !budget.isFinite() || budget <= 0.0) return "No configured budget"
        if (!validRecord(value)) return "No calories logged"
        val ratio = value!! / budget * 100.0
        return if (!ratio.isFinite() || ratio > 100_000.0) "Logged above budget"
        else "Logged: ${Math.round(ratio)}% of budget"
    }
}
