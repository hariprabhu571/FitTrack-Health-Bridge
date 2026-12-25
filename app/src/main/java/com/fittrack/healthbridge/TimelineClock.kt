package com.fittrack.healthbridge

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Keeps the recording clock separate from a manually assigned historical day. */
internal data class TimelineClock(val time:LocalTime?, val label:String, val note:String?=null) {
    companion object {
        private val clock=DateTimeFormatter.ofPattern("h:mm a",Locale.US)
        private val dateClock=DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a",Locale.US)
        private fun unknown(note:String?=null)=TimelineClock(null,"—",note)
        fun manual(recordedMillis:Long,day:LocalDate,zone:ZoneId):TimelineClock {
            if(recordedMillis<=0L)return unknown()
            val recorded=Instant.ofEpochMilli(recordedMillis).atZone(zone)
            if(recorded.toLocalDate()!=day)return unknown("Entry created "+recorded.format(dateClock))
            return TimelineClock(recorded.toLocalTime(),recorded.format(clock))
        }
        fun scale(timestamp:String,day:LocalDate):TimelineClock {
            val date=runCatching{LocalDate.parse(timestamp.take(10))}.getOrNull()
            // The existing scale storage uses local dates and time, not UTC.
            if(date!=day || timestamp.length<16 || timestamp[10] !in listOf(' ','T'))return unknown()
            val time=runCatching{LocalTime.parse(timestamp.substring(11))}.getOrNull()?:return unknown()
            return TimelineClock(time,time.format(clock))
        }
        fun imported(startMillis:Long,endMillis:Long,day:LocalDate,zone:ZoneId):TimelineClock {
            if(startMillis<=0L)return unknown()
            val start=Instant.ofEpochMilli(startMillis).atZone(zone)
            if(start.toLocalDate()!=day)return unknown("Record starts "+start.format(dateClock))
            val note=if(endMillis>startMillis && endMillis-startMillis>=60000L){
                val end=Instant.ofEpochMilli(endMillis).atZone(zone)
                "Until "+end.format(if(end.toLocalDate()==day)clock else dateClock)
            }else null
            return TimelineClock(start.toLocalTime(),start.format(clock),note)
        }
    }
}
