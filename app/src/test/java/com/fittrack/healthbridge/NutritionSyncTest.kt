package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class NutritionSyncTest {
 private val snap="com.snapcalorie.alpha002"
 private fun item(id:String,source:String,protein:Double?)=NutritionImport.Item(id,source,mapOf("calories" to 300.0,"protein" to protein,"fat" to 0.0))
 @Test fun duplicateAndMirroredRecordsCountOnce(){
  val original=item("a",snap,12.0)
  val chosen=NutritionImport.select(listOf(original,original,item("a","mirror",12.0)),null)
  assertEquals(listOf(original),chosen)
  assertEquals(300.0,NutritionImport.totals(chosen).getValue("calories"),0.001)
 }
 @Test fun sourceSelectionIsStrict(){
  val rows=listOf(item("a",snap,10.0),item("b","other",20.0),item("c","other",5.0))
  assertEquals(snap,NutritionImport.select(rows,null).single().origin)
  assertEquals(2,NutritionImport.select(rows,"other").size)
  assertTrue(NutritionImport.select(rows,"missing").isEmpty())
  assertEquals("SnapCalorie",NutritionImport.sourceLabel(snap))
  assertEquals("Health Connect",NutritionImport.sourceLabel("not."+snap))
 }
 @Test fun partialNutrientsStayUnavailable(){
  val totals=NutritionImport.totals(listOf(item("a",snap,10.0),item("b",snap,null)))
  assertNull(totals["protein"])
  assertNull(totals["carbs"])
  assertEquals(0.0,totals.getValue("fat"),0.0)
  assertEquals(600.0,totals.getValue("calories"),0.0)
  assertTrue(NutritionImport.totals(emptyList()).isEmpty())
 }
 @Test fun noPermissionDoesNotClaimAnyAccess(){
  assertEquals("Nutrition permission needed",NutritionImport.statusLabel("permission missing"))
  assertFalse(NutritionImport.statusLabel("").contains("granted"))
 }
 @Test fun incompleteManualMealsNeverProduceACompleteDailyTotal(){
  assertNull(NutritionImport.displayedValue(null,listOf(15.0,null),false))
  assertNull(NutritionImport.displayedValue(null,listOf(null,null),false))
  assertNull(NutritionImport.displayedValue(null,emptyList(),false))
  assertEquals(15.0,NutritionImport.displayedValue(null,listOf(15.0,0.0),false)!!,0.0)
  assertEquals(0.0,NutritionImport.displayedValue(null,listOf(0.0),false)!!,0.0)
  assertNull(NutritionImport.completeTotal(listOf(Double.NaN)))
  assertNull(NutritionImport.completeTotal(listOf(-1.0,2.0)))
  assertNull(NutritionImport.completeTotal(listOf(Double.MAX_VALUE,Double.MAX_VALUE)))
 }
 @Test fun selectedWriterNeverShowsOtherCachedOrigins(){
  assertTrue(NutritionImport.matchesOrigin(null,snap))
  assertTrue(NutritionImport.matchesOrigin(snap,snap))
  assertFalse(NutritionImport.matchesOrigin(snap,"other"))
  assertFalse(NutritionImport.matchesOrigin(snap,null))
 }
 @Test fun progressRequiresCompleteDataAndConfiguredPositiveTarget(){
  val incomplete=NutritionImport.totals(listOf(item("a",snap,10.0),item("b",snap,null)))
  assertNull(NutritionImport.targetProgress(incomplete["protein"],130.0))
  assertNull(NutritionImport.targetProgress(75.0,null))
  assertNull(NutritionImport.targetProgress(75.0,0.0))
  assertNull(NutritionImport.targetProgress(-1.0,130.0))
  assertNull(NutritionImport.targetProgress(Double.NaN,130.0))
  assertNull(NutritionImport.targetProgress(75.0,Double.POSITIVE_INFINITY))
  assertEquals(0,NutritionImport.targetProgress(0.0,130.0))
  assertEquals(78,NutritionImport.targetProgress(102.0,130.0))
  assertEquals(100,NutritionImport.targetProgress(160.0,130.0))
 }
 @Test fun manualEntriesDoNotSupplementOrOverwriteImports(){
  assertEquals(0.0,NutritionImport.displayedValue(0.0,listOf(7.0),true)!!,0.0)
  assertNull(NutritionImport.displayedValue(null,listOf(7.0),true))
  assertEquals(7.0,NutritionImport.displayedValue(null,listOf(7.0),false)!!,0.0)
 }
}

