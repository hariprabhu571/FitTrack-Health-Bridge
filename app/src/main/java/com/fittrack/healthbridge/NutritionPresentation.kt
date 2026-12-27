package com.fittrack.healthbridge

import java.math.BigDecimal
import java.math.RoundingMode

/** Presentation states describe nutrition-record coverage, never whether a diet is healthy. */
internal object NutritionPresentation {
    enum class Coverage(val label: String) {
        RECORDED("All four nutrients"), PARTIAL("Partial"), NO_DATA("No records"), FUTURE("Future")
    }

    fun coverage(hasRecords: Boolean, values: List<Double?>, future: Boolean = false): Coverage {
        if (future) return Coverage.FUTURE
        if (!hasRecords) return Coverage.NO_DATA
        return if (values.size == 4 && values.all { it != null && it.isFinite() && it >= 0.0 })
            Coverage.RECORDED else Coverage.PARTIAL
    }

    /** Round only the display; use extra precision for trace amounts and never render
     * a non-zero trace as an actual zero. Keep missing/invalid values distinct. */
    fun nutrientDisplay(key: String, value: Double?): Pair<String, String> {
        val match = Regex("""^(.*)\s+\(([^()]*)\)$""").matchEntire(key)
        val title = (match?.groupValues?.get(1) ?: key).let { if (it == "Dietary fiber") "Fiber" else it }
        val unit = match?.groupValues?.get(2).orEmpty()
        val amount = value?.takeIf { it.isFinite() && it >= 0.0 }?.let {
            val digits = if (it > 0.0 && it < 0.01) 3 else 2
            val rounded = BigDecimal.valueOf(it).setScale(digits, RoundingMode.HALF_UP).stripTrailingZeros()
            val text = if (it > 0.0 && rounded.signum() == 0) "<0.001" else rounded.toPlainString()
            text + if (unit.isBlank()) "" else " " + unit
        } ?: "—"
        return title to amount
    }

    data class NutrientTotal(val value: Double?, val supplied: Int, val records: Int)

    /** Only report a day total when every selected record supplies this exact nutrient/unit. */
    fun nutrientTotal(values: List<Double?>): NutrientTotal {
        val supplied = values.count { it != null && it.isFinite() && it >= 0.0 }
        return NutrientTotal(NutritionImport.completeTotal(values), supplied, values.size)
    }
}
