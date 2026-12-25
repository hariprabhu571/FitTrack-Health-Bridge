package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class ReminderReceiverTest {
    @Test fun timeValidationAndFormatting() {
        assertEquals(8 to 0,ReminderReceiver.parseTime("08:00"))
        assertEquals(17 to 45,ReminderReceiver.parseTime(ReminderReceiver.timeText(17,45)))
        assertEquals(0 to 0,ReminderReceiver.parseTime("00:00"))
        assertEquals(23 to 59,ReminderReceiver.parseTime("23:59"))
        listOf("","24:00","12:60","-1:00","abc","10:10:10").forEach{assertNull(ReminderReceiver.parseTime(it))}
    }
    @Test fun stableReminderIdentityAndLabels() {
        val a=ReminderReceiver.newCustomKey()
        val b=ReminderReceiver.newCustomKey()
        assertTrue(ReminderReceiver.isCustomKey(a))
        assertNotEquals(a,b)
        assertNotEquals(ReminderReceiver.timeKey(a),ReminderReceiver.timeKey(b))
        assertNotEquals(ReminderReceiver.timeKey(a),ReminderReceiver.titleKey(a))
        assertNotEquals(ReminderReceiver.habitKey("habit-A"),ReminderReceiver.habitKey("habit-B"))
        assertFalse(ReminderReceiver.isCustomKey("Water"))
        assertFalse(ReminderReceiver.isCustomKey("Custom: invalid"))
        val keys=ReminderReceiver.activities.map{it.key}
        assertEquals(keys.size,keys.toSet().size)
        assertTrue(keys.containsAll(listOf("Weigh-in","Sleep log","Steps","Protein","Calories","Water","Workout")))
    }
    @Test fun customTitlesAreExplicitAndCompact() {
        assertTrue(ReminderReceiver.validCustomTitle("Studio practice"))
        assertFalse(ReminderReceiver.validCustomTitle(""))
        assertFalse(ReminderReceiver.validCustomTitle(" Studio practice "))
        assertFalse(ReminderReceiver.validCustomTitle("a".repeat(65)))
        assertFalse(ReminderReceiver.validCustomTitle("invalid\nname"))
    }
}
