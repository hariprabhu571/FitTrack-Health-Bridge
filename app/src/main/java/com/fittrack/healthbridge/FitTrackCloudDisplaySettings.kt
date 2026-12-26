package com.fittrack.healthbridge

/** Only portable, non-sensitive display choices. Device/theme/notification
 * enablement and permission state remain device-local. */
internal object FitTrackCloudDisplaySettings{
    val allowed=mapOf(
        "date_display" to setOf("app","device","dmy","mdy","iso"),
        "time_display" to setOf("app","device","12","24"),
        "weight_display" to setOf("kg","lb")
    )
    fun accepts(key:String,value:String)=allowed[key]?.contains(value)==true
}
