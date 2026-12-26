package com.fittrack.healthbridge
import org.junit.Assert.*
import org.junit.Test
class ReferenceAnthropometryTest {
    @Test fun adultMaleExampleUsesProfileAndTargetBmi() {
        val r=requireNotNull(ReferenceAnthropometry.estimate(22,165f,0))
        assertEquals(59.895,r.targetKg,0.001)
        assertEquals(setOf("neck","chest","waist","hip","upper_arm","wrist","thigh","calf","shoulders","forearm","back","hand","foot"),r.estimates.keys)
        assertEquals(76.70f,r.estimates.getValue("waist").cm,.01f)
        assertEquals(91.96f,r.estimates.getValue("chest").cm,.01f)
        assertEquals(31.16f,r.estimates.getValue("upper_arm").cm,.01f)
        assertEquals(53.67f,r.estimates.getValue("thigh").cm,.01f)
        assertTrue(r.estimates.values.all{it.lowCm<it.cm && it.highCm>it.cm && it.holdoutMaeCm>0f})
        assertEquals(r.estimates.filterKeys{it !in setOf("shoulders","forearm","back","hand","foot")}.mapValues{it.value.cm},r.perimeters())
        assertEquals(62,r.nearbySamples)
        assertNotEquals(r.estimates.getValue("waist").cm,requireNotNull(ReferenceAnthropometry.estimate(25,165f,0)).estimates.getValue("waist").cm)
    }
    @Test fun additionalReferenceDimensionsKeepTheirOwnProtocols() {
        val male=requireNotNull(ReferenceAnthropometry.estimate(22,165f,0))
        val female=requireNotNull(ReferenceAnthropometry.estimate(22,165f,1))
        val keys=listOf("shoulders","forearm","back","hand","foot")
        val expectedMale=listOf(107.93f,27.86f,41.47f,18.08f,25.40f)
        val expectedFemale=listOf(100.05f,25.22f,38.75f,18.13f,24.66f)
        val maeMale=listOf(2.24f,.93f,1.82f,.65f,.67f)
        val maeFemale=listOf(2.10f,.80f,1.68f,.60f,.72f)
        keys.forEachIndexed{i,key->
            val m=male.estimates.getValue(key);val f=female.estimates.getValue(key)
            assertEquals(expectedMale[i],m.cm,.01f)
            assertEquals(expectedFemale[i],f.cm,.01f)
            assertEquals(maeMale[i],m.holdoutMaeCm,.001f)
            assertEquals(maeFemale[i],f.holdoutMaeCm,.001f)
            assertTrue(m.lowCm<m.cm && m.highCm>m.cm)
            assertTrue(f.lowCm<f.cm && f.highCm>f.cm)
            assertFalse(male.perimeters().containsKey(key))
            assertFalse(female.perimeters().containsKey(key))
        }
        assertEquals(8,male.perimeters().size)
        assertEquals(8,female.perimeters().size)
        assertFalse(male.estimates.containsKey("head"))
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
