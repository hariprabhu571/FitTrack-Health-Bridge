package com.fittrack.healthbridge

import java.time.LocalDate
import java.time.LocalTime

/** Walking-only net energy estimate, not nutrition intake or total energy.
 * Flat ACSM horizontal walking component: 0.1 mL O2/kg/m × about 5 kcal/L
 * = 0.5 kcal/kg/km. Step-distance is an approximation of 0.4 × saved height.
 * Only a genuinely walking-specific energy record can take precedence;
 * all-activity active-calories aggregates must never be passed here. */
internal object ActivityEnergyMath {
    enum class Origin { WALKING_SPECIFIC, ESTIMATED_WALKING }
    data class Reading(val kcal:Double,val origin:Origin)
    data class Weight(val date:LocalDate,val time:LocalTime?,val kilograms:Double,val sourceRank:Int=0)

    fun latestWeightAtOrBefore(date:LocalDate,weights:List<Weight>):Double? =
        weights.asSequence().filter{it.date<=date&&it.kilograms.isFinite()&&it.kilograms>0}
            .maxWithOrNull(compareBy<Weight>{it.date}.thenBy{it.time!=null}.thenBy{it.time}.thenBy{it.sourceRank})?.kilograms

    fun reading(walkingSpecificKcal:Double?,steps:Double?,heightCm:Int?,weightKg:Double?):Reading?{
        walkingSpecificKcal?.takeIf{it.isFinite()&&it>=0}?.let{return Reading(it,Origin.WALKING_SPECIFIC)}
        if(steps==null||!steps.isFinite()||steps<0||
            heightCm==null||heightCm !in 80..250||
            weightKg==null||!weightKg.isFinite()||weightKg<=0)return null
        val walkingKm=steps*(heightCm/100.0*.40)/1000.0
        val estimate=.50*weightKg*walkingKm
        return estimate.takeIf{it.isFinite()&&it>=0}?.let{Reading(it,Origin.ESTIMATED_WALKING)}
    }

    /** Period comparison is meaningful only across equal completed record sets.
     * A genuine zero is a record but cannot be the percent denominator. */
    fun percentChange(current:List<Double?>,previous:List<Double?>):Double?{
        if(current.isEmpty()||current.size!=previous.size||
            current.any{it==null||!it.isFinite()||it<0}||previous.any{it==null||!it.isFinite()||it<0})return null
        val now=current.filterNotNull().sum();val before=previous.filterNotNull().sum()
        if(before<=0||!before.isFinite()||!now.isFinite())return null
        return (100.0*(now-before)/before).takeIf{it.isFinite()}
    }

    /** A walking-specific measured amount and a walking-only estimate are not
     * equivalent methods, so never report a percent comparison across them. */
    fun energyPercentChange(current:List<Reading?>,previous:List<Reading?>):Double?{
        val origins=(current+previous).mapNotNull{it?.origin}.toSet()
        if(origins.size!=1)return null
        return percentChange(current.map{it?.kcal},previous.map{it?.kcal})
    }
}
