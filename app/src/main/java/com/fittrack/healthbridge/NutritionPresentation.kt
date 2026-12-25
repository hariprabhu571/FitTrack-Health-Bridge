package com.fittrack.healthbridge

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

    data class NutrientTotal(val value: Double?, val supplied: Int, val records: Int)

    /** Only report a day total when every selected record supplies this exact nutrient/unit. */
    fun nutrientTotal(values: List<Double?>): NutrientTotal {
        val supplied = values.count { it != null && it.isFinite() && it >= 0.0 }
        return NutrientTotal(NutritionImport.completeTotal(values), supplied, values.size)
    }
}
