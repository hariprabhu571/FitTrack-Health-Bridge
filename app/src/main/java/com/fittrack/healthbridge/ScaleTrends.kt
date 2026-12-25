package com.fittrack.healthbridge

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/** Use the same valid saved measurements for individual comparisons and trends. */
internal fun validScaleMetric(entry: ScaleEntry, key: String): Double? {
    if(entry.date==null || entry.metrics["Weight"]?.let{it.isFinite()&&it>0}!=true)return null
    return entry.metrics[key]?.takeIf{it.isFinite()&&it>0&&(ScaleHistory.units[key]!="%"||it<=100)}
}

/** Latest valid value per actual recorded day; never synthesize missing days. */
internal fun scaleDailySeries(entries: List<ScaleEntry>, key: String, end: LocalDate, days: Int): List<Pair<LocalDate,Double>> {
    if(days<1)return emptyList()
    val start=end.minusDays(days.toLong()-1)
    return entries.asSequence().filter{it.date?.let{date->!date.isBefore(start)&&!date.isAfter(end)}==true}
        .sortedByDescending{it.timestamp}
        .mapNotNull{entry->validScaleMetric(entry,key)?.let{entry.date!! to it}}
        .distinctBy{it.first}.sortedBy{it.first}.toList()
}

internal data class RecordedWeightProgress(val percent:Int,val remainingKg:Double,val furtherAway:Boolean)

/** Progress means reduction in distance to an explicit numeric target, not medical advice. */
internal fun recordedWeightProgress(start:Double?,current:Double?,target:Double?):RecordedWeightProgress? {
    if(start==null||current==null||target==null)return null
    if(!listOf(start,current,target).all{it.isFinite()&&it>0})return null
    val initial=abs(start-target)
    if(initial<0.00001)return null
    val remaining=abs(current-target)
    return RecordedWeightProgress(((initial-remaining)/initial*100).coerceIn(0.0,100.0).roundToInt(),remaining,remaining>initial)
}
