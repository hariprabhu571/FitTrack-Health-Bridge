package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class MeasureCompositionDataTest {
    private fun reading(vararg values:Pair<String,Double>)=ScaleEntry("2025-12-25 06:31:00",mapOf(*values))

    @Test fun calculatesMassesFromSameReading() {
        val x=deriveMeasureComposition(reading("Weight" to 80.0,"BMI" to 25.0,"Body fat" to 25.0,"Protein" to 18.0,"Muscle" to 40.0),true)
        assertEquals(20.0,x.fatMass!!,0.0001)
        assertEquals(14.4,x.proteinMass!!,0.0001)
        assertEquals(40.0,x.muscleRate!!,0.0001)
        assertEquals(32.0,x.muscleMass!!,0.0001)
        assertEquals(60.0,x.leanBodyMass!!,0.0001)
        assertEquals(70.4,x.standardWeight!!,0.0001)
        assertEquals(-9.6,x.weightControl!!,0.0001)
        assertEquals((25.0/22.0-1.0)*100.0,x.obesityIndex!!,0.0001)
        assertEquals("Overweight",x.bodyType)
        assertEquals("Overweight",x.obesityLevel)
    }

    @Test fun demoMuscleMassIsConvertedRatherThanRelabelled() {
        val x=deriveMeasureComposition(reading("Weight" to 89.6,"Muscle" to 36.8),true,true)
        assertEquals(36.8,x.muscleMass!!,0.0001)
        assertEquals(100.0*36.8/89.6,x.muscleRate!!,0.0001)
        assertNull(x.fatMass)
        assertNull(x.leanBodyMass)
    }

    @Test fun missingInvalidAndNonAdultInputIsNotFabricated() {
        val x=deriveMeasureComposition(reading("Weight" to 80.0,"BMI" to 25.0,"Body fat" to 110.0,"Muscle" to 101.0),false)
        assertNull(x.fatMass);assertNull(x.proteinMass);assertNull(x.muscleMass);assertNull(x.leanBodyMass)
        assertNull(x.obesityLevel);assertNull(x.bodyType);assertNull(x.standardWeight);assertNull(x.weightControl);assertNull(x.obesityIndex)
        val onlyWeight=deriveMeasureComposition(reading("Weight" to 80.0),true)
        assertNull(onlyWeight.standardWeight);assertNull(onlyWeight.muscleRate)
    }
}
