package com.fittrack.healthbridge
import org.junit.Assert.*
import org.junit.Test
class ReferenceAnthropometryTest {
    @Test fun adultMaleExampleUsesProfileAndTargetBmi() {
        val r=requireNotNull(ReferenceAnthropometry.estimate(22,165f,0))
        assertEquals(59.895,r.targetKg,0.001)
        assertEquals(setOf("neck","chest","waist","hip","upper_arm","wrist","thigh","calf"),r.estimates.keys)
        assertEquals(76.70f,r.estimates.getValue("waist").cm,.01f)
        assertEquals(91.96f,r.estimates.getValue("chest").cm,.01f)
        assertEquals(31.16f,r.estimates.getValue("upper_arm").cm,.01f)
        assertEquals(53.67f,r.estimates.getValue("thigh").cm,.01f)
        assertTrue(r.estimates.values.all{it.lowCm<it.cm && it.highCm>it.cm && it.holdoutMaeCm>0f})
        assertEquals(r.estimates.mapValues{it.value.cm},r.perimeters())
        assertEquals(62,r.nearbySamples)
        assertNotEquals(r.estimates.getValue("waist").cm,requireNotNull(ReferenceAnthropometry.estimate(25,165f,0)).estimates.getValue("waist").cm)
    }
    @Test fun femaleAndDemoSeparate() {
        val f=requireNotNull(ReferenceAnthropometry.estimate(22,165f,1))
        assertEquals(77.21f,f.estimates.getValue("waist").cm,.01f)
        val demo=requireNotNull(ReferenceAnthropometry.estimate(32,178f,0))
        assertEquals(81.666f,demo.perimeters().getValue("waist"),.01f)
        assertEquals(69.7048,demo.targetKg,.001)
    }
    @Test fun unsupportedProfileDoesNotInventValues() {
        assertNull(ReferenceAnthropometry.estimate(19,165f,0))
        assertNull(ReferenceAnthropometry.estimate(22,165f,-1))
        assertNull(ReferenceAnthropometry.estimate(22,Float.NaN,0))
        assertNull(ReferenceAnthropometry.estimate(22,199f,0))
        assertNull(ReferenceAnthropometry.estimate(50,160f,0))
    }
}
