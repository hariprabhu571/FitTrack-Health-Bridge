package com.fittrack.healthbridge

import org.junit.Assert.assertEquals
import org.junit.Test

class FitTrackSyncMathTest {
 @Test fun overlapIsNotCountedTwice() {
  assertEquals(18L, FitTrackSyncMath.unionSeconds(listOf(12L to 20L, 2L to 14L, 5L to 9L)))
 }
 @Test fun disjointIntervalsAreSummed() {
  assertEquals(9L, FitTrackSyncMath.unionSeconds(listOf(8L to 14L, 0L to 3L, 7L to 7L)))
  assertEquals(0L, FitTrackSyncMath.unionSeconds(emptyList()))
 }
 @Test fun originSelectionNeverSumsAcrossApps() {
  assertEquals("preferred", FitTrackSyncMath.chooseSource(mapOf("other" to 10, "preferred" to 1), "preferred"))
  assertEquals("a", FitTrackSyncMath.chooseSource(mapOf("b" to 2, "a" to 2), null))
  assertEquals(null, FitTrackSyncMath.chooseSource(emptyMap(), "other"))
 }
}
