package com.fittrack.healthbridge

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** Presentation only. LocalDate/LocalTime/epoch values and saved record formats stay unchanged. */
internal object FitTrackDisplayFormat {
    private fun preference(context:Context,key:String)=
        context.getSharedPreferences("fittrack_local_v3",Context.MODE_PRIVATE).getString(key,"app").orEmpty()
    fun dateMode(context:Context)=preference(context,"date_display").takeIf{it in setOf("app","device","dmy","mdy","iso")}?: "app"
    fun timeMode(context:Context)=preference(context,"time_display").takeIf{it in setOf("app","device","12","24")}?: "app"
    fun date(context:Context,value:LocalDate,fallback:String,locale:Locale=Locale.US):String=when(dateMode(context)){
        "device"->android.text.format.DateFormat.getDateFormat(context).format(Date.from(value.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant()))
        "dmy"->value.format(DateTimeFormatter.ofPattern("dd/MM/uuuu",locale))
        "mdy"->value.format(DateTimeFormatter.ofPattern("MM/dd/uuuu",locale))
        "iso"->value.format(DateTimeFormatter.ISO_LOCAL_DATE)
        else->value.format(DateTimeFormatter.ofPattern(fallback,locale))
    }
    fun is24Hour(context:Context,fallback:Boolean=false):Boolean=when(timeMode(context)){
        "24"->true
        "12"->false
        "device"->android.text.format.DateFormat.is24HourFormat(context)
        else->fallback
    }
    fun time(context:Context,value:LocalTime,fallback:String,locale:Locale=Locale.US):String{
        val pattern=if(timeMode(context)=="app")fallback else if(is24Hour(context))"HH:mm" else "h:mm a"
        return value.format(DateTimeFormatter.ofPattern(pattern,locale))
    }
    fun dateTime(context:Context,value:LocalDateTime,datePattern:String,timePattern:String,separator:String=" · ",locale:Locale=Locale.US)=
        date(context,value.toLocalDate(),datePattern,locale)+separator+time(context,value.toLocalTime(),timePattern,locale)
    fun measurementDate(context:Context,value:LocalDate,recordedTime:LocalTime?):String=
        date(context,value,"d MMM uuuu")+(recordedTime?.let{" · "+time(context,it,"h:mm a")}?:"")
    fun scaleTimestamp(context:Context,raw:String):String{
        val date=runCatching{LocalDate.parse(raw.take(10))}.getOrNull()?:return "Date unavailable"
        return measurementDate(context,date,scaleDateTime(raw)?.toLocalTime())
    }
}
