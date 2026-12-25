package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import com.fittrack.healthbridge.NutritionPresentation.Coverage

class NutritionPresentationTest {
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
