package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class BodyReferenceFixtureTest {
    @Test fun matchesApprovedSyntheticTapeValuesAndDerivedRatios(){
        val current=BodyReferenceFixture.currentValues
        val prior=BodyReferenceFixture.previousValues
        assertEquals(TapeHistory.keys.toSet(),current.keys)
        assertEquals(TapeHistory.keys.toSet(),prior.keys)
        assertEquals(86f,current.getValue("waist"),0f)
        assertEquals(88f,prior.getValue("waist"),0f)
        assertEquals(104f,current.getValue("chest"),0f)
        assertEquals(105.5f,prior.getValue("chest"),0f)
        val ratio=current.getValue("waist")/current.getValue("hip")
        val before=prior.getValue("waist")/prior.getValue("hip")
        assertEquals(.86f,ratio,.00001f)
        assertEquals(88f/101f,before,.00001f)
        assertTrue(BodyReferenceFixture.isSampleDecrease("ratio",ratio,before))
        assertTrue(BodyReferenceFixture.isSampleDecrease("waist",86f,88f))
        assertFalse(BodyReferenceFixture.isSampleDecrease("wrist",17.5f,17.5f))
        assertFalse(BodyReferenceFixture.isSampleDecrease("waist",85f,88f))
        assertFalse(BodyReferenceFixture.isSampleDecrease("waist",86f,null))
    }

    @Test fun scenarioDatesPreserveTheTwoExplicitLocalTimestamps(){
        val zone=ZoneOffset.ofHoursMinutes(5,30)
        val (prior,current)=BodyReferenceFixture.timestamps(LocalDate.of(2025,1,23),zone)
        assertEquals(LocalDateTime.of(2025,1,16,12,8),Instant.ofEpochMilli(prior).atOffset(zone).toLocalDateTime())
        assertEquals(LocalDateTime.of(2025,1,23,12,14),Instant.ofEpochMilli(current).atOffset(zone).toLocalDateTime())
        assertTrue(prior<current)
    }
}
