package com.fittrack.healthbridge

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BodyTrendMetricsTest {
    private fun row(date:String,metrics:Map<String,Double>)=ScaleEntry(date,metrics)
    @Test fun exactlyTwentyBodyCardsAndLegacyKeysResolve(){
        assertEquals(20,BodyTrendMetric.cards.size)
        assertEquals(BodyTrendMetric.BFR,BodyTrendMetric.fromKey("Body fat"))
        assertEquals(BodyTrendMetric.PHYSICAL_AGE,BodyTrendMetric.fromKey("Body age"))
        assertEquals(BodyTrendMetric.MUSCLE_RATE,BodyTrendMetric.fromKey("Muscle"))
        assertEquals(BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.fromKey("Manual weight"))
        assertEquals(20,BodyTrendMetric.cards.map{it.title}.distinct().size)
    }
    @Test fun computedHistoryUsesSameObservationAndRetainsNegativeReferenceValues(){
        val records=listOf(
            row("2026-12-23 08:00:00",mapOf("Weight" to 100.0,"Body fat" to 25.0,"BMI" to 30.0,"Muscle" to 42.0)),
            row("2026-12-24 08:00:00",mapOf("Weight" to 96.0)), // never borrow another day's fat rate
            row("2026-12-25 08:00:00",mapOf("Weight" to 90.0,"Body fat" to 20.0,"BMI" to 27.0,"Muscle" to 40.0))
        )
        fun pts(metric:BodyTrendMetric)=bodyTrendPoints(metric,records,emptyList(),true,false)
        assertEquals(listOf(25.0,18.0),pts(BodyTrendMetric.FAT_MASS).map{it.value})
        assertEquals(listOf(75.0,72.0),pts(BodyTrendMetric.LEAN_MASS).map{it.value})
        assertTrue(pts(BodyTrendMetric.WEIGHT_CONTROL).all{it.value<0})
        assertEquals(listOf("Class I","Overweight"),pts(BodyTrendMetric.OBESITY_LEVEL).map{bodyTrendValue(BodyTrendMetric.OBESITY_LEVEL,it.value,false)})
        assertTrue(bodyTrendPoints(BodyTrendMetric.OBESITY_LEVEL,records,emptyList(),false,false).isEmpty())
        assertEquals("40.0 %",bodyTrendValue(BodyTrendMetric.MUSCLE_RATE,pts(BodyTrendMetric.MUSCLE_RATE).last().value,false))
    }
    @Test fun customRangeIncludesBothEndsAndNeverFillsMissingDays(){
        val records=listOf(
            row("2026-12-20 08:00:00",mapOf("Weight" to 94.0)),
            row("2026-12-22 08:00:00",mapOf("Weight" to 93.0)),
            row("2026-12-25 08:00:00",mapOf("Weight" to 90.0))
        )
        val points=bodyTrendPoints(BodyTrendMetric.WEIGHT,records,emptyList(),true,false)
        assertEquals(listOf(94.0,93.0),bodyTrendRange(points,LocalDate.parse("2026-12-25"),0,LocalDate.parse("2026-12-20") to LocalDate.parse("2026-12-22")).map{it.value})
        assertEquals(listOf(90.0),bodyTrendRange(points,LocalDate.parse("2026-12-25"),1,null).map{it.value})
    }
    @Test fun equalNumericAndCategoricalValuesHaveNoBadge(){
        assertNull(bodyTrendChange(BodyTrendMetric.BMI,27.6,27.6,false))
        assertNull(bodyTrendChange(BodyTrendMetric.OBESITY_LEVEL,2.0,2.0,false))
        assertNull(bodyTrendChange(BodyTrendMetric.BONE_MASS,Double.NaN,3.1,false))
        assertEquals("Was Class I",bodyTrendChange(BodyTrendMetric.OBESITY_LEVEL,2.0,3.0,false))
        assertEquals("Was Underweight",bodyTrendChange(BodyTrendMetric.BODY_TYPE,1.0,0.0,false))
    }
    @Test fun percentagePointDeltasRetainUnitsAndSmallNonzeroValues(){
        assertEquals("↑ +0.5 pp",bodyTrendChange(BodyTrendMetric.BFR,25.5,25.0,false))
        assertEquals("↑ +0.5 percentage points",bodyTrendSpokenChange("↑ +0.5 pp"))
        assertEquals("↓ −0.01 kg",bodyTrendChange(BodyTrendMetric.FAT_MASS,18.0,18.01,false))
        assertEquals("↑ +0.1 kg",bodyTrendChange(BodyTrendMetric.BONE_MASS,3.2,3.1,false))
    }
    @Test fun greenRedRespectGoalsAndAdultScreeningInBothDirections(){
        fun tone(m:BodyTrendMetric,now:Double,old:Double,age:Int=30,target:Double?=80.0)=bodyTrendTone(m,now,old,age,target)
        assertEquals(BodyTrendTone.IMPROVEMENT,tone(BodyTrendMetric.WEIGHT,89.0,90.0))
        assertEquals(BodyTrendTone.IMPROVEMENT,tone(BodyTrendMetric.WEIGHT,75.0,74.0))
        assertEquals(BodyTrendTone.SETBACK,tone(BodyTrendMetric.WEIGHT,74.0,75.0))
        assertEquals(BodyTrendTone.SETBACK,tone(BodyTrendMetric.WEIGHT,91.0,90.0))
        assertEquals(BodyTrendTone.NEUTRAL,tone(BodyTrendMetric.WEIGHT,89.0,90.0,target=null))
        assertEquals(BodyTrendTone.IMPROVEMENT,tone(BodyTrendMetric.BMI,27.0,28.0))
        assertEquals(BodyTrendTone.IMPROVEMENT,tone(BodyTrendMetric.BMI,18.5,17.0))
        assertEquals(BodyTrendTone.SETBACK,tone(BodyTrendMetric.BMI,17.0,18.5))
        assertEquals(BodyTrendTone.SETBACK,tone(BodyTrendMetric.BMI,28.0,27.0))
        assertEquals(BodyTrendTone.NEUTRAL,tone(BodyTrendMetric.BMI,22.0,24.0))
        assertEquals(BodyTrendTone.NEUTRAL,tone(BodyTrendMetric.BMI,27.0,28.0,age=19))
        assertEquals(BodyTrendTone.IMPROVEMENT,tone(BodyTrendMetric.OBESITY_LEVEL,2.0,3.0))
        assertEquals(BodyTrendTone.SETBACK,tone(BodyTrendMetric.BODY_TYPE,0.0,1.0))
    }
    @Test fun unknownPersonalRangesRemainNeutralRatherThanClaimingHealthDirection(){
        for(metric in listOf(BodyTrendMetric.BFR,BodyTrendMetric.BODY_WATER,BodyTrendMetric.BONE_MASS,
            BodyTrendMetric.BMR,BodyTrendMetric.PROTEIN_RATE,BodyTrendMetric.PHYSICAL_AGE,BodyTrendMetric.FAT_MASS,
            BodyTrendMetric.MUSCLE_RATE,BodyTrendMetric.STANDARD_WEIGHT,BodyTrendMetric.WEIGHT_CONTROL)){
            assertEquals(metric.title,BodyTrendTone.NEUTRAL,bodyTrendTone(metric,20.0,21.0,30,80.0))
            assertEquals(metric.title,BodyTrendTone.NEUTRAL,bodyTrendTone(metric,21.0,20.0,30,80.0))
        }
    }
}
