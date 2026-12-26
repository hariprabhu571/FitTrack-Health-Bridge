package com.fittrack.healthbridge

import kotlin.math.abs

/** Measure rendering only. Neutral vendor estimates use direction colors, not
 * health judgments. Keep the shared Trends policy unchanged. */
internal enum class MeasureDeltaTint { GREEN, RED, NONE }

internal fun measureDeltaTint(metric:BodyTrendMetric,latest:Double,prior:Double,age:Int,target:Double?):MeasureDeltaTint{
    if(!latest.isFinite()||!prior.isFinite()||abs(latest-prior)<1e-9)return MeasureDeltaTint.NONE
    return when(bodyTrendTone(metric,latest,prior,age,target)){
        BodyTrendTone.IMPROVEMENT->MeasureDeltaTint.GREEN
        BodyTrendTone.SETBACK->MeasureDeltaTint.RED
        BodyTrendTone.NEUTRAL->if(latest>prior)MeasureDeltaTint.GREEN else MeasureDeltaTint.RED
    }
}

/** Uses measured text width, not hard-coded guesses for one device. Avoid
 * extreme compression: very narrow/accessibility layouts use natural wrapping. */
internal fun measureTitleWidthScale(longestWordPx:Float,availablePx:Float):Float{
    if(!longestWordPx.isFinite()||!availablePx.isFinite()||longestWordPx<=0f||availablePx<=0f)return 1f
    return (availablePx/longestWordPx).coerceIn(.70f,1f)
}
