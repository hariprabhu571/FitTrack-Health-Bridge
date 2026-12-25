package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class SavedComparisonTest {
    private fun entry(day:Int,w:Double,bmi:Double=0.0,fat:Double=0.0)=ScaleEntry("2026-01-0$day 08:30:00",mapOf("Weight" to w,"BMI" to bmi,"Body fat" to fat))
    private val history=listOf(entry(1,93.4,31.2,36.2),entry(2,91.0),entry(3,90.0,30.1,35.0))
    @Test fun missing(){
        assertNull(compareSaved(emptyList(),"Weight",80.0))
        assertNull(compareSaved(history.take(1),"Weight",80.0)!!.change())
        assertNull(compareSaved(listOf(entry(1,0.0),entry(2,Double.NaN)),"Weight",null))
    }
    @Test fun goal(){
        assertEquals(1,compareSaved(history,"Weight",80.0)!!.progress)
        assertEquals(-1,compareSaved(history,"Weight",100.0)!!.progress)
        assertEquals(0,compareSaved(history,"Weight",null)!!.progress)
        assertEquals("↓ −1.00 kg",compareSaved(history,"Weight",null)!!.change())
        assertEquals(1,compareSaved(history,"BMI",80.0)!!.progress)
        assertEquals(0,compareSaved(history,"Body fat",80.0)!!.progress)
    }
    @Test fun independentDates(){
        val fat=compareSaved(history+history.last(),"Body fat",null)!!
        assertEquals(history.first(),fat.previous)
        assertEquals("↓ −1.2 pp",fat.change())
        assertEquals("↑ +1.00 kg",compareSaved(listOf(entry(1,90.0),entry(2,91.0)),"Weight",null)!!.change())
    }
}
