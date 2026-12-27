package com.fittrack.healthbridge

import org.json.JSONObject

/** Combined total is the Health Connect aggregate, never the sum of source totals. */
internal object StepSources {
    const val PREF = "step_source"
    const val BREAKDOWN = "stepsBySource"
    const val STAMP = "stepsBySourceUpdatedAt"
    const val COMBINED = ""
    fun breakdown(day:JSONObject?): Map<String,Double> {
        val items=day?.optJSONObject(BREAKDOWN)?:return emptyMap()
        return items.keys().asSequence().mapNotNull { key ->
            items.optDouble(key,Double.NaN).takeIf{key.isNotBlank()&&it.isFinite()&&it>=0&&it%1.0==0.0}?.let{key to it}
        }.toMap().toSortedMap()
    }
    fun value(day:JSONObject?,selected:String?):Double? =
        if(selected.isNullOrBlank())day?.optDouble("steps",Double.NaN)?.takeIf{it.isFinite()&&it>=0}
        else breakdown(day)[selected]
    fun timestamp(day:JSONObject?,selected:String?):Long =
        day?.optLong(if(selected.isNullOrBlank())"stepsUpdatedAt" else STAMP,0L)?:0L
    fun origins(days:JSONObject):Set<String> = days.keys().asSequence()
        .flatMap{breakdown(days.optJSONObject(it)).keys.asSequence()}.toSortedSet()
    fun label(origin:String):String? = when {
        origin=="com.sec.android.app.shealth"->"Samsung Health"
        origin=="com.xiaomi.wearable"->"Mi Fitness"
        origin=="android"||origin=="com.android.healthconnect.phone"||origin.startsWith("com.android.healthconnect.phone.")->"Phone step counter"
        origin=="sample.samsung"->"Sample Samsung Health"
        origin=="sample.watch"->"Sample watch"
        else->null
    }
}
