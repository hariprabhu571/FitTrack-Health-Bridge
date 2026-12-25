package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class ManualLogEditTest {
    private fun log(kind:String,values:Map<String,Double>,title:String=kind)=
        LocalLog("record-A","2025-01-23",1000L,kind,title,values)

    @Test fun identicalAndRevertedValuesAreNotChanges(){
        val original=log("water",mapOf("water" to .5,"unrelated" to 7.0))
        assertFalse(ManualLogEdit.draft(original,"ignored",mapOf("water" to "0.50"))!!.changed)
        val edit=ManualLogEdit.draft(original,"ignored",mapOf("water" to "0,65"))!!
        assertEquals(mapOf("water" to .65),edit.changes)
        assertEquals(original.title,edit.title)
        assertTrue(edit.changed)
        assertFalse(ManualLogEdit.draft(original,"ignored",mapOf("water" to ".5"))!!.changed)
        assertNull(ManualLogEdit.draft(original,"ignored",mapOf("water" to "0")))
        assertNull(ManualLogEdit.draft(original,"ignored",mapOf("water" to "")))
        assertNull(ManualLogEdit.draft(original,"ignored",mapOf("water" to "NaN")))
    }

    @Test fun optionalMealMacrosPreserveUnknownAndOnlyChangeSpecificFields(){
        val original=log("food",mapOf("calories" to 350.0,"protein" to 20.0,"fiber" to 8.0),"Lunch")
        val draft=ManualLogEdit.draft(original,"Lunch",mapOf("calories" to "350","protein" to "","fat" to "10"))!!
        assertEquals(mapOf("protein" to null,"fat" to 10.0),draft.changes)
        assertTrue(draft.changed)
        assertNull(ManualLogEdit.draft(original,"Lunch",emptyMap()))
        assertNull(ManualLogEdit.draft(original,"",mapOf("calories" to "350")))
        assertFalse(ManualLogEdit.draft(original," Lunch ",mapOf("calories" to "350","protein" to "20.00"))!!.changed)
        val restored=log("food",mapOf("calories" to -0.0)," Lunch ")
        assertFalse(ManualLogEdit.draft(restored," Lunch ",mapOf("calories" to "0"))!!.changed)
        val rename=ManualLogEdit.draft(original,"Dinner",mapOf("calories" to "350","protein" to "20"))!!
        assertTrue(rename.changed);assertTrue(rename.changes.isEmpty())
    }

    @Test fun rejectsOutOfRangeDurationWeightAndUnsupportedKinds(){
        assertNull(ManualLogEdit.draft(log("sleep",mapOf("sleepHours" to 8.0)),"sleep",mapOf("sleepHours" to "24.01")))
        assertNull(ManualLogEdit.draft(log("exercise",mapOf("exerciseMinutes" to 10.0)),"Workout",mapOf("exerciseMinutes" to "1441")))
        assertNull(ManualLogEdit.draft(log("weight",mapOf("manualWeight" to 90.0)),"weight",mapOf("manualWeight" to "501")))
        assertNull(ManualLogEdit.draft(log("imported",mapOf("water" to .5)),"External",mapOf("water" to ".75")))
    }
}
