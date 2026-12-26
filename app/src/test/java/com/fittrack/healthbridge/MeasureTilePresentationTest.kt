package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class MeasureTilePresentationTest {
    @Test fun unknownVendorPolarityIsDirectionalNotClinical(){
        assertEquals(BodyTrendTone.NEUTRAL,bodyTrendTone(BodyTrendMetric.BFR,27.1,27.7,28,70.0))
        assertEquals(MeasureDeltaTint.RED,measureDeltaTint(BodyTrendMetric.BFR,27.1,27.7,28,70.0))
        assertEquals(MeasureDeltaTint.GREEN,measureDeltaTint(BodyTrendMetric.BODY_WATER,55.8,55.5,28,70.0))
        assertEquals(MeasureDeltaTint.NONE,measureDeltaTint(BodyTrendMetric.BMR,1700.0,1700.0,28,70.0))
        assertEquals(MeasureDeltaTint.NONE,measureDeltaTint(BodyTrendMetric.BMR,Double.NaN,1700.0,28,70.0))
    }
    @Test fun knownGoalAndBmiPolarityRemainsMeaningful(){
        assertEquals(MeasureDeltaTint.GREEN,measureDeltaTint(BodyTrendMetric.WEIGHT,89.6,90.0,28,70.0))
        assertEquals(MeasureDeltaTint.RED,measureDeltaTint(BodyTrendMetric.WEIGHT,69.0,70.0,28,70.0))
        assertEquals(MeasureDeltaTint.GREEN,measureDeltaTint(BodyTrendMetric.BMI,27.8,28.0,28,70.0))
        assertEquals(MeasureDeltaTint.RED,measureDeltaTint(BodyTrendMetric.BMI,17.5,18.0,28,70.0))
    }
    @Test fun longTitleFitsAvailableMeasuredWidthWithoutEnlargingShortTitles(){
        assertEquals(1f,measureTitleWidthScale(65f,80f),.001f)
        assertEquals(.8f,measureTitleWidthScale(90f,72f),.001f)
        assertEquals(.7f,measureTitleWidthScale(100f,50f),.001f)
    }
}
