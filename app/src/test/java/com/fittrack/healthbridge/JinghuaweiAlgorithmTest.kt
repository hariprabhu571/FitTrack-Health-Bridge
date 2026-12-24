package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class JinghuaweiAlgorithmTest {
 @Test fun validImpedanceProducesAllMetrics() {
  val c = JinghuaweiAlgorithm.calculate(90.9, 637, Sex.Male, 22, 173)
  assertNotNull(c)
  assertTrue(c!!.bmi in 20.0..40.0)
  assertTrue(c.bodyFatPercent in 5.0..50.0)
  assertTrue(c.proteinPercent in 10.0..50.0)
  assertTrue(c.waterPercent in 20.0..70.0)
  assertTrue(c.musclePercent in 15.0..75.0)
 }
 @Test fun missingImpedanceRejectsComposition() {
  assertNull(JinghuaweiAlgorithm.calculate(90.9, 65535, Sex.Male, 22, 173))
  assertNull(JinghuaweiAlgorithm.calculate(90.9, 0, Sex.Male, 22, 173))
 }
}
