package com.fittrack.healthbridge

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * Explicit synthetic scenario from approved Body/Tape reference boards.
 * Only Demo.seed invokes this helper. It never reads or writes the real tape store.
 * This is an illustrative demo reference/goal, not clinical guidance or measured regional fat.
 */
internal object BodyReferenceFixture {
    const val ratioTarget = .90f
    val currentValues:Map<String,Float> = linkedMapOf(
        "neck" to 38f,"chest" to 104f,"waist" to 86f,"hip" to 100f,
        "upper_arm" to 34f,"thigh" to 56f,"wrist" to 17.5f,"calf" to 37.5f
    )
    val previousValues:Map<String,Float> = linkedMapOf(
        "neck" to 38.5f,"chest" to 105.5f,"waist" to 88f,"hip" to 101f,
        "upper_arm" to 34.5f,"thigh" to 57f,"wrist" to 17.5f,"calf" to 38f
    )

    /** Start an explicitly new demo session. Actual history and later user edits are never reseeded on reads. */
    fun seed(app:Context,today:LocalDate,zone:ZoneId) {
        val store=checkNotNull(Demo.file("fittrack_body_measurements",true))
        check(store!="fittrack_body_measurements")
        val prefs=app.applicationContext.getSharedPreferences(store,Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val (prior,current)=timestamps(today,zone)
        check(TapeHistory.save(prefs,previousValues,prior))
        check(TapeHistory.save(prefs,currentValues,current))
    }

    internal fun timestamps(today:LocalDate,zone:ZoneId)=
        today.minusDays(7).atTime(12,8).atZone(zone).toInstant().toEpochMilli() to
            today.atTime(12,14).atZone(zone).toInstant().toEpochMilli()

    /**
     * Apply the requested sample green trend styling only to its known reference decrease.
     * Real comparisons and user-edited non-reference values remain neutral.
     */
    fun isSampleDecrease(key:String,value:Float?,prior:Float?):Boolean{
        if(value==null||prior==null||value>=prior)return false
        val a=if(key=="ratio")currentValues.getValue("waist")/currentValues.getValue("hip") else currentValues[key]
        val b=if(key=="ratio")previousValues.getValue("waist")/previousValues.getValue("hip") else previousValues[key]
        return a!=null&&b!=null&&abs(value-a)<.0001f&&abs(prior-b)<.0001f
    }
}
