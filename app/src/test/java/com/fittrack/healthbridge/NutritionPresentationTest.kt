package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import com.fittrack.healthbridge.NutritionPresentation.Coverage

class NutritionPresentationTest {
    @Test fun additionalNutrientFormattingRemovesFloatingPointNoise() {
        assertEquals("Potassium" to "1935.32 mg", NutritionPresentation.nutrientDisplay("Potassium (mg)",1935.319999999))
        assertEquals("Sugar" to "6.1 g", NutritionPresentation.nutrientDisplay("Sugar (g)",6.100000000000001))
        assertEquals("Fiber" to "7.6 g", NutritionPresentation.nutrientDisplay("Dietary fiber (g)",7.6))
        assertEquals("Sodium" to "680 mg", NutritionPresentation.nutrientDisplay("Sodium (mg)",680.0))
        assertEquals("Iron" to "2.35 mg", NutritionPresentation.nutrientDisplay("Iron (mg)",2.345))
    }

    @Test fun traceAmountsUseAtMostThreeDecimalsAndNeverBecomeZero() {
        assertEquals("Vitamin" to "0.005 mg", NutritionPresentation.nutrientDisplay("Vitamin (mg)",0.0049))
        assertEquals("Vitamin" to "<0.001 mg", NutritionPresentation.nutrientDisplay("Vitamin (mg)",0.00021))
        assertEquals("Vitamin" to "0.01 mg", NutritionPresentation.nutrientDisplay("Vitamin (mg)",0.011))
    }

    @Test fun missingInvalidAndExplicitZeroStayDistinct() {
        assertEquals("Trans fat" to "0 g", NutritionPresentation.nutrientDisplay("Trans fat (g)",0.0))
        for (invalid in listOf(null,-1.0,Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY))
            assertEquals("Omega-3" to "—", NutritionPresentation.nutrientDisplay("Omega-3 (g)",invalid))
        assertEquals("Unknown unit" to "3.14", NutritionPresentation.nutrientDisplay("Unknown unit",3.14159))
    }

    @Test fun roundingOnlyOccursAfterCompleteRecordAggregation() {
        val complete = NutritionPresentation.nutrientTotal(listOf(0.104,0.105))
        assertEquals(0.209,complete.value!!,1e-12)
        assertEquals("Fiber" to "0.21 g",NutritionPresentation.nutrientDisplay("Dietary fiber (g)",complete.value))
        val partial = NutritionPresentation.nutrientTotal(listOf(0.104,null))
        assertEquals("Fiber" to "—",NutritionPresentation.nutrientDisplay("Dietary fiber (g)",partial.value))
    }

    @Test fun recordedCoverageNeverTreatsMissingAsZeroOrFutureAsFailure() {
        assertEquals(Coverage.RECORDED, NutritionPresentation.coverage(true, listOf(0.0, 21.0, 40.0, 0.0)))
        assertEquals(Coverage.PARTIAL, NutritionPresentation.coverage(true, listOf(30.0, null, 0.0, 3.0)))
        assertEquals(Coverage.PARTIAL, NutritionPresentation.coverage(true, listOf(null, null, null, null)))
        assertEquals(Coverage.NO_DATA, NutritionPresentation.coverage(false, listOf(null, null, null, null)))
        assertEquals(Coverage.FUTURE, NutritionPresentation.coverage(false, emptyList(), true))
    }

    @Test fun extraNutrientRequiresAllSelectedMealsAndKeepsValidZero() {
        assertEquals(6.0, NutritionPresentation.nutrientTotal(listOf(2.0, 4.0)).value!!, 0.0)
        val partial = NutritionPresentation.nutrientTotal(listOf(4.0, null, 0.0))
        assertNull(partial.value)
        assertEquals(2, partial.supplied)
        assertEquals(3, partial.records)
        assertEquals(0.0, NutritionPresentation.nutrientTotal(listOf(0.0)).value!!, 0.0)
        assertNull(NutritionPresentation.nutrientTotal(emptyList()).value)
    }
}
