package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ActivityEnergyMathTest {
    @Test fun walkingSpecificEnergyWinsIncludingZero(){
        val shared=ActivityEnergyMath.reading(0.0,10000.0,180,80.0)!!
        assertEquals(0.0,shared.kcal,0.0)
        assertEquals(ActivityEnergyMath.Origin.WALKING_SPECIFIC,shared.origin)
        assertEquals(210.0,ActivityEnergyMath.reading(210.0,null,null,null)!!.kcal,0.0)
    }
    @Test fun estimateUsesOnlyValidStoredPrerequisitesIncludingZeroSteps(){
        val estimate=ActivityEnergyMath.reading(null,10000.0,180,80.0)!!
        assertEquals(288.0,estimate.kcal,1e-8)
        assertEquals(ActivityEnergyMath.Origin.ESTIMATED_WALKING,estimate.origin)
        assertEquals(0.0,ActivityEnergyMath.reading(null,0.0,178,89.6)!!.kcal,0.0)
        assertNull(ActivityEnergyMath.reading(null,null,178,89.6))
        assertNull(ActivityEnergyMath.reading(null,8420.0,null,89.6))
        assertNull(ActivityEnergyMath.reading(null,8420.0,178,null))
        assertNull(ActivityEnergyMath.reading(null,8420.0,79,89.6))
        assertNull(ActivityEnergyMath.reading(null,8420.0,178,-1.0))
        assertEquals(268.577792,ActivityEnergyMath.reading(null,8420.0,178,89.6)!!.kcal,1e-6)
    }
    @Test fun weightMustBeSameDateOrEarlierNotFutureOrInvalid(){
        val date=LocalDate.of(2025,1,23)
        val values=listOf(
            ActivityEnergyMath.Weight(date.plusDays(1),null,95.0),
            ActivityEnergyMath.Weight(date.minusDays(1),null,90.0),
            ActivityEnergyMath.Weight(date,LocalTime.of(7,0),89.7),
            ActivityEnergyMath.Weight(date,LocalTime.of(8,0),89.6),
            ActivityEnergyMath.Weight(date,LocalTime.of(9,0),Double.NaN)
        )
        assertEquals(89.6,ActivityEnergyMath.latestWeightAtOrBefore(date,values)!!,0.0)
        assertEquals(90.0,ActivityEnergyMath.latestWeightAtOrBefore(date.minusDays(1),values)!!,0.0)
        assertNull(ActivityEnergyMath.latestWeightAtOrBefore(date.minusDays(2),values))
    }
    @Test fun periodComparisonRequiresEquivalentCompleteRecordsAndMethod(){
        assertEquals(50.0,ActivityEnergyMath.percentChange(listOf(10.0,20.0),listOf(10.0,10.0))!!,1e-8)
        assertNull(ActivityEnergyMath.percentChange(listOf(10.0,null),listOf(10.0,20.0)))
        assertNull(ActivityEnergyMath.percentChange(listOf(10.0),listOf(0.0)))
        val actual=ActivityEnergyMath.Reading(100.0,ActivityEnergyMath.Origin.WALKING_SPECIFIC)
        val estimate=ActivityEnergyMath.Reading(100.0,ActivityEnergyMath.Origin.ESTIMATED_WALKING)
        assertNull(ActivityEnergyMath.energyPercentChange(listOf(actual),listOf(estimate)))
        assertEquals(0.0,ActivityEnergyMath.energyPercentChange(listOf(estimate),listOf(estimate))!!,0.0)
    }
}
