package com.fittrack.healthbridge

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** One actual saved observation. A missing time remains missing rather than being invented. */
internal data class MeasurementPoint(
    val date:LocalDate,val time:LocalTime?,val value:Double,val order:String
) {
    val axis:Double get()=date.toEpochDay().toDouble()+(time?.toSecondOfDay()?.div(86400.0)?:0.0)
    val dateText:String get()=formatMeasurementDate(date,time)
}

internal fun formatMeasurementDate(date:LocalDate,time:LocalTime?):String {
    val day=date.format(DateTimeFormatter.ofPattern("d MMM uuuu",Locale.US))
    return if(time==null)day else "$day · "+time.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US))
}

internal fun scaleDateTime(raw:String):LocalDateTime? =
    listOf("uuuu-MM-dd HH:mm:ss","uuuu-MM-dd HH:mm").firstNotNullOfOrNull{pattern->
        runCatching{LocalDateTime.parse(raw.trim(),DateTimeFormatter.ofPattern(pattern,Locale.US))}.getOrNull()
    }

internal fun displayScaleTimestamp(raw:String):String {
    val date=runCatching{LocalDate.parse(raw.take(10))}.getOrNull()?:return "Date unavailable"
    return formatMeasurementDate(date,scaleDateTime(raw)?.toLocalTime())
}

internal fun localLogRecordedTime(log:LocalLog,zone:ZoneId=ZoneId.systemDefault()):Pair<LocalDate,LocalTime?>? {
    val date=runCatching{LocalDate.parse(log.date)}.getOrNull()?:return null
    // A back-dated manual entry's save-time belongs to another day. Show the selected date,
    // not an invented measurement time on that day.
    val saved=if(log.timestamp>0)runCatching{Instant.ofEpochMilli(log.timestamp).atZone(zone)}.getOrNull() else null
    return date to saved?.takeIf{it.toLocalDate()==date}?.toLocalTime()
}

internal fun measurementTrendPoints(
    scale:List<ScaleEntry>,manual:List<LocalLog>,metric:String,zone:ZoneId=ZoneId.systemDefault()
):List<MeasurementPoint> {
    val points=if(metric=="Manual weight") manual.asSequence().filter{it.kind=="weight"}.mapNotNull{entry->
        val value=entry.values["manualWeight"]?.takeIf{it.isFinite()&&it>0}?:return@mapNotNull null
        val (date,time)=localLogRecordedTime(entry,zone)?:return@mapNotNull null
        MeasurementPoint(date,time,value,entry.timestamp.toString().padStart(20,'0')+"-"+entry.id)
    } else scale.asSequence().mapNotNull{entry->
        val value=validScaleMetric(entry,metric)?:return@mapNotNull null
        MeasurementPoint(entry.date!!,scaleDateTime(entry.timestamp)?.toLocalTime(),value,entry.timestamp)
    }
    return points.sortedWith(compareBy<MeasurementPoint>{it.date}.thenBy{it.time?:LocalTime.MIN}.thenBy{it.order}).toList()
}

/** Inclusive actual recorded days, with null meaning full saved history. */
internal fun measurementRange(points:List<MeasurementPoint>,today:LocalDate,days:Int?):List<MeasurementPoint> {
    if(days==null)return points.filter{!it.date.isAfter(today)}
    if(days<1)return emptyList()
    val start=today.minusDays(days.toLong()-1)
    return points.filter{!it.date.isBefore(start)&&!it.date.isAfter(today)}
}

internal fun measurementUnit(metric:String)=if(metric=="Manual weight")"kg" else ScaleHistory.units[metric].orEmpty()

internal fun measurementValue(metric:String,value:Double):String {
    val digits=when(metric){
        "Weight","Manual weight"->2
        "BMR","Body age","Visceral fat index"->0
        else->1
    }
    val unit=measurementUnit(metric)
    return String.format(Locale.US,"%.${digits}f",value)+(if(unit.isBlank())"" else " $unit")
}

internal fun measurementChange(metric:String,latest:Double,previous:Double):String {
    val delta=latest-previous
    if(abs(delta)<1e-9)return "Unchanged"
    return (if(delta>0)"↑ +" else "↓ −")+measurementValue(metric,abs(delta)).replace(" %"," pp")
}
