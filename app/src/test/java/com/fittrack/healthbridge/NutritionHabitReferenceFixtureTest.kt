package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Pure JVM tests: do not call Android's mockable org.json implementation. */
class NutritionHabitReferenceFixtureTest {
    private val today=LocalDate.of(2025,1,23)
    @Test fun exactReferenceMealsAndDerivedTotals(){
        val day=NutritionHabitReferenceFixture.dailyFixture(today,today)!!
        val meals=NutritionHabitReferenceFixture.meals(today,today,day)
        assertEquals(listOf("Breakfast","Lunch","Snack","Dinner"),meals.map{it.title})
        assertEquals(listOf("Manual","Photo","Barcode","Manual"),meals.map{it.method})
        assertEquals(920,meals.sumOf{it.calories})
        assertEquals(102,meals.sumOf{it.protein!!})
        assertEquals(78,meals.sumOf{it.carbs!!})
        assertEquals(28,meals.sumOf{it.fat!!})
        val lunch=meals.single{it.type==2}
        assertEquals(410,lunch.calories)
        assertEquals(38,lunch.protein)
        assertEquals(46,lunch.carbs)
        assertEquals(12,lunch.fat)
        assertEquals(12,lunch.hour)
        assertEquals(20,lunch.minute)
        assertEquals(7.6,NutritionHabitReferenceFixture.lunchExtras.getValue("Dietary fiber (g)"),0.0)
        assertEquals(680.0,NutritionHabitReferenceFixture.lunchExtras.getValue("Sodium (mg)"),0.0)
        assertFalse(NutritionHabitReferenceFixture.lunchExtras.containsKey("Trans fat (g)"))
    }
    @Test fun monthlyTotalsAndMissingDaysRemainTruthful(){
        val rows=(1..23).map{d->NutritionHabitReferenceFixture.dailyFixture(today.withDayOfMonth(d),today)}
        val recorded=rows.filterNotNull()
        assertEquals(20,recorded.size)
        assertEquals(27560,recorded.sumOf{it.calories})
        assertEquals(1378.0,recorded.map{it.calories}.average(),0.0)
        assertEquals(13,recorded.count{it.protein!=null && it.carbs!=null && it.fat!=null})
        assertEquals(7,recorded.count{it.protein==null || it.carbs==null || it.fat==null})
        assertNull(rows[20]!!.protein)
        assertEquals(136,rows[21]!!.protein)
        val observed=recorded.mapNotNull{it.protein}
        assertEquals(155,observed.maxOrNull())
        assertEquals(127.0,observed.average(),0.0)
        assertNull(NutritionHabitReferenceFixture.dailyFixture(today.plusDays(1),today))
        rows.forEachIndexed { i,day->
            if(day!=null){
                val mealValues=NutritionHabitReferenceFixture.meals(today.withDayOfMonth(i+1),today,day)
                assertEquals(day.calories,mealValues.sumOf{it.calories})
                assertEquals(day.protein?.toDouble(),NutritionImport.completeTotal(mealValues.map{it.protein?.toDouble()}))
                assertEquals(day.carbs?.toDouble(),NutritionImport.completeTotal(mealValues.map{it.carbs?.toDouble()}))
                assertEquals(day.fat?.toDouble(),NutritionImport.completeTotal(mealValues.map{it.fat?.toDouble()}))
            }
        }
    }
    @Test fun referenceCheckInsDoNotClaimNumericGoalCompletion(){
        assertEquals(true,NutritionHabitReferenceFixture.habitCheckValue(NutritionHabitReferenceFixture.PROTEIN_ID,today,today))
        assertEquals(true,NutritionHabitReferenceFixture.habitCheckValue(NutritionHabitReferenceFixture.WATER_ID,today,today))
        assertNull(NutritionHabitReferenceFixture.habitCheckValue(NutritionHabitReferenceFixture.MINDFULNESS_ID,today,today))
        assertNull(NutritionHabitReferenceFixture.habitCheckValue(NutritionHabitReferenceFixture.PROTEIN_ID,today.plusDays(1),today))
        assertEquals(FitTrackHabits.Status.PENDING,FitTrackHabits.evaluate(today,today,today,(1..7).toSet(),FitTrackHabits.Mode.PROTEIN,130.0,null,102.0))
        assertEquals(FitTrackHabits.Status.COMPLETE,FitTrackHabits.evaluate(today,today,today,(1..7).toSet(),FitTrackHabits.Mode.MANUAL,130.0,"COMPLETE",null))
    }
}
