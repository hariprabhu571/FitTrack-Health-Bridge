package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

/** Pure straight-ARGB validation of the deterministic paused blueprint tone. */
class WorkoutBlueprintToneTest{
    private val stage=0xff1a2430.toInt()
    private fun tone(argb:Long)=WorkoutBlueprintTone.tonePixel(argb.toInt(),stage)
    @Test fun transparentAndAlphaSemantics(){
        assertEquals(0,tone(0x00ff9040))
        val semi=tone(0x80404040)
        assertEquals(0x80,semi ushr 24)
        assertEquals(tone(0xff404040) and 0x00ffffff,semi and 0x00ffffff)
    }
    @Test fun neutralEndpointsMatchStageAndBlueprintInk(){
        assertEquals(stage,tone(0xffffffff))
        assertEquals(0xffd6e5f1.toInt(),tone(0xff000000))
    }
    @Test fun saturatedMuscleAndGearColorsAreExact(){
        assertEquals(0xfffb8734.toInt(),tone(0xfffb8734))
        assertEquals(0xffc42f2b.toInt(),tone(0xffc42f2b))
        assertEquals(0x8073bfea.toInt(),tone(0x8073bfea))
    }
    @Test fun neutralMidtonesAreDeterministicAndMonotonic(){
        val middle=tone(0xff808080)
        assertEquals(middle,tone(0xff808080))
        assertTrue(kotlin.math.abs(((middle ushr 16) and 255)-136)<=1)
        assertTrue(kotlin.math.abs(((middle ushr 8) and 255)-149)<=1)
        assertTrue(kotlin.math.abs((middle and 255)-160)<=1)
        val dark=tone(0xff404040);val light=tone(0xffc0c0c0)
        for(shift in listOf(0,8,16)){
            val d=(dark ushr shift) and 255;val m=(middle ushr shift) and 255;val l=(light ushr shift) and 255
            assertTrue(d>m&&m>l)
        }
    }
}
