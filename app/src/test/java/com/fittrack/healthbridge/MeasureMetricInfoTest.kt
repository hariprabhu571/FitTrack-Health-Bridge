package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class MeasureMetricInfoTest {
    @Test fun bmiBoundariesAdultOnly(){
        fun bmi(n:Double,age:Int=22)=MeasureMetricInfo.describe(BodyTrendMetric.BMI,n,n,age,165.0,true)
        assertEquals(MeasureMetricInfo.Status.CAUTION,bmi(18.49).status)
        assertEquals(MeasureMetricInfo.Status.IN_RANGE,bmi(18.5).status)
        assertEquals(MeasureMetricInfo.Status.IN_RANGE,bmi(24.99).status)
        assertEquals(MeasureMetricInfo.Status.CAUTION,bmi(25.0).status)
        assertEquals(MeasureMetricInfo.Status.OUTSIDE,bmi(30.0).status)
        assertTrue(bmi(30.0).label.contains("Class I "))
        assertTrue(bmi(35.0).label.contains("Class II "))
        assertTrue(bmi(40.0).label.contains("Class III "))
        assertEquals(MeasureMetricInfo.Status.NEUTRAL,bmi(30.0,19).status)
        assertEquals(MeasureMetricInfo.Status.NEUTRAL,bmi(Double.NaN).status)
        assertEquals(MeasureMetricInfo.Status.NEUTRAL,MeasureMetricInfo.describe(BodyTrendMetric.BMI,32.0,32.0,22,165.0,false).status)
    }
    @Test fun weightUsesActualProfileHeight(){
        val r=MeasureMetricInfo.describe(BodyTrendMetric.WEIGHT,59.895,null,22,165.0,true)
        assertEquals(MeasureMetricInfo.Status.IN_RANGE,r.status)
        assertTrue(r.range.contains("50.4–<68.1 kg"));assertTrue(r.range.contains("59.9 kg"))
        assertEquals(MeasureMetricInfo.Status.NEUTRAL,MeasureMetricInfo.describe(BodyTrendMetric.WEIGHT,59.895,null,22,null,true).status)
        assertNull(MeasureMetricInfo.profileWeightRange(19,165.0))
        assertNull(MeasureMetricInfo.profileWeightRange(22,Double.NaN))
    }
    @Test fun unknownVendorIndicesNeverGetClinicalStatus(){
        val screening=setOf(BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.BMI,BodyTrendMetric.OBESITY_LEVEL,BodyTrendMetric.BODY_TYPE)
        for(metric in BodyTrendMetric.cards.filterNot{it in screening}){
            val r=MeasureMetricInfo.describe(metric,99.0,35.0,22,165.0,true)
            assertEquals(metric.title,MeasureMetricInfo.Status.NEUTRAL,r.status)
            assertTrue(r.explanation.isNotBlank());assertTrue(r.range.isNotBlank())
            assertTrue(r.source.startsWith("CDC")||r.source.startsWith("NIH")||r.source.startsWith("NIDDK"))
        }
    }
}
