package com.fittrack.healthbridge

import java.math.BigDecimal

/** Inclusive duration interval. An old single target is retained as the lower bound. */
data class SleepGoalRange(val minimum: Double, val maximum: Double) {
    init { require(valid(minimum, maximum)) }
    fun contains(duration: Double?): Boolean =
        duration != null && duration.isFinite() && duration + 1e-9 >= minimum && duration - 1e-9 <= maximum
    val label: String get() = "${format(minimum)}–${format(maximum)} h"
    fun status(duration: Double?): String = when {
        duration == null || !duration.isFinite() || duration !in 0.0..24.0 -> "No recorded sleep duration"
        contains(duration) -> "Goal met"
        duration < minimum -> "Below goal"
        else -> "Above goal"
    }
    companion object {
        fun valid(minimum: Double, maximum: Double): Boolean =
            minimum.isFinite() && maximum.isFinite() && minimum > 0 && maximum <= 24 && minimum < maximum
        fun fromStored(lower: String?, upper: String?): SleepGoalRange {
            val min = lower?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it < 24 } ?: 7.0
            val max = upper?.toDoubleOrNull()?.takeIf { valid(min, it) } ?: maxOf(9.0, minOf(24.0, min + 1.0))
            return SleepGoalRange(min, max)
        }
        private fun format(value:Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }
}
