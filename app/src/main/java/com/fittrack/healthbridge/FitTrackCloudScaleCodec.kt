package com.fittrack.healthbridge

import java.math.BigDecimal
import java.time.LocalDate

/** Projection of a legacy local scale history line onto only the measured fields
 * recognized by ScaleHistory. Unknown imported text never leaves the device.
 * Exact values remain numeric; the original local line is never rewritten. */
internal object FitTrackCloudScaleCodec{
    private val timestamp=Regex("""^\d{4}-\d{2}-\d{2}(?:[ T]\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?: ?(?:AM|PM|Z|[+-]\d{2}:?\d{2}))?)?$""")
    private val columns=linkedMapOf(
        "Weight" to ("" to " kg"),"BMI" to ("BMI " to ""), "Body fat" to ("Fat " to "%"),
        "Muscle" to ("Muscle " to "%"),"Body water" to ("Water " to "%"),"Protein" to ("Protein " to "%"),
        "Bone mass" to ("Bone " to " kg"),"BMR" to ("BMR " to ""),"Visceral fat index" to ("Visceral " to ""),
        "Subcutaneous fat" to ("Subcutaneous " to "%"),"Body age" to ("Body age " to "")
    )
    fun canonical(raw:String):String?{
        val entry=ScaleHistory.parse(raw).singleOrNull()?:return null
        if(!timestamp.matches(entry.timestamp)||runCatching{LocalDate.parse(entry.timestamp.take(10))}.isFailure)return null
        val body=columns.mapNotNull{(key,format)->entry.metrics[key]?.takeIf{it.isFinite()&&it>=0}?.let{
            format.first+BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()+format.second
        }}
        return if(body.isEmpty())null else (listOf(entry.timestamp)+body).joinToString(" | ")
    }
}
