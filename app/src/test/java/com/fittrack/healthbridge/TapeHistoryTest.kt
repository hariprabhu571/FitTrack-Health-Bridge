package com.fittrack.healthbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapeHistoryTest {
    private val old = TapeSnapshot(100L,mapOf("waist" to 94f,"hip" to 100f))
    private val current = TapeSnapshot(200L,mapOf("waist" to 96f,"hip" to 100f))

    @Test fun legacySnapshotsRemainAvailableAndDuplicatesAreRemoved() {
        assertEquals(listOf(current,old),TapeHistory.mergeSnapshots(listOf(old),listOf(old,current)))
        assertTrue(TapeHistory.mergeSnapshots(emptyList(),listOf(TapeSnapshot(0L,emptyMap()))).isEmpty())
    }

    @Test fun sameValueSaveDoesNotInventHistoryAndClearPreservesEarlierSnapshot() {
        assertNull(TapeHistory.changedSnapshot(listOf(current,old),current,current.values,300L))
        val next=TapeHistory.changedSnapshot(listOf(current,old),current,mapOf("hip" to 100f),199L)!!
        assertEquals(201L,next.timestamp)
        assertEquals(mapOf("hip" to 100f),next.values)
        assertEquals(listOf(next,current,old),TapeHistory.mergeSnapshots(listOf(next,current,old),listOf(current)))
    }

    @Test fun unchangedCarriedValuesRetainTheirActualOriginalDate() {
        val third=TapeSnapshot(300L,mapOf("waist" to 96f,"hip" to 102f))
        val blank=TapeSnapshot(400L,mapOf("hip" to 102f))
        val reentered=TapeSnapshot(500L,mapOf("waist" to 96f,"hip" to 102f))
        val history=listOf(reentered,blank,third,current,old)
        assertEquals(listOf(500L,200L,100L),TapeHistory.regionReadings(history,"waist").map{it.timestamp})
        assertEquals(listOf(300L,100L),TapeHistory.regionReadings(history,"hip").map{it.timestamp})
    }
}
