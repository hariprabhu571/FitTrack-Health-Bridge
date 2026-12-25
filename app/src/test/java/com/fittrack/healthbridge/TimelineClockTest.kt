package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class TimelineClockTest {
    private val day=LocalDate.parse("2026-12-25")
    private val zone=ZoneId.of("Asia/Kolkata")
    @Test fun scaleClockShowsAmPmWithoutSeconds() {
        assertEquals("7:05 AM",TimelineClock.scale("2026-12-25 07:05:13",day).label)
        assertEquals("6:42 PM",TimelineClock.scale("2026-12-25T18:42:11",day).label)
        assertNull(TimelineClock.scale("2026-12-25",day).time)
        assertNull(TimelineClock.scale("2026-12-24 07:05:13",day).time)
    }
    @Test fun backdatedManualEntryDoesNotInventEventTime() {
        val created=Instant.parse("2026-12-25T12:15:00Z").toEpochMilli()
        assertEquals("5:45 PM",TimelineClock.manual(created,day,zone).label)
        val past=TimelineClock.manual(created,day.minusDays(1),zone)
        assertNull(past.time);assertEquals("—",past.label)
        assertEquals("Entry created 25 Dec 2026, 5:45 PM",past.note)
    }
    @Test fun importsKeepTrueLocalTimeAndEndDate() {
        val start=Instant.parse("2026-12-25T17:30:00Z").toEpochMilli()
        val end=Instant.parse("2026-12-25T19:00:00Z").toEpochMilli()
        val row=TimelineClock.imported(start,end,day,zone)
        assertEquals(LocalTime.of(23,0),row.time);assertEquals("11:00 PM",row.label)
        assertEquals("Until 26 Dec 2026, 12:30 AM",row.note)
        assertNull(TimelineClock.imported(start,end,day.minusDays(1),zone).time)
    }
    @Test fun absentAndInvalidTimestampsStayUnscheduled() {
        assertNull(TimelineClock.manual(0L,day,zone).time)
        assertNull(TimelineClock.imported(0L,0L,day,zone).time)
        assertNull(TimelineClock.scale("2026-12-25 99:99:99",day).time)
    }
}
