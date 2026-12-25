package com.fittrack.healthbridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
class MeasureBmiReferenceTest {
    @Test fun adultCutoffsAreExact() {
        assertEquals("Underweight",adultBmiScreeningLabel(18.49,20))
        assertEquals("Healthy weight",adultBmiScreeningLabel(18.5,20))
        assertEquals("Healthy weight",adultBmiScreeningLabel(24.99,40))
        assertEquals("Overweight",adultBmiScreeningLabel(25.0,40))
        assertEquals("Overweight",adultBmiScreeningLabel(29.99,40))
        assertEquals("Obesity range",adultBmiScreeningLabel(30.0,40))
        assertEquals("Obesity range",adultBmiScreeningLabel(40.0,40))
    }
    @Test fun missingOrUnsupportedProfileDoesNotGetCategory() {
        assertNull(adultBmiScreeningLabel(27.8,19))
        assertNull(adultBmiScreeningLabel(27.8,0))
        assertNull(adultBmiScreeningLabel(null,32))
        assertNull(adultBmiScreeningLabel(Double.NaN,32))
        assertNull(adultBmiScreeningLabel(Double.POSITIVE_INFINITY,32))
        assertNull(adultBmiScreeningLabel(0.0,32))
        assertNull(adultBmiScreeningLabel(-1.0,32))
    }
}
