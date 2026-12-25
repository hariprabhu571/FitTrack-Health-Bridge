package com.fittrack.healthbridge

/**
 * Presentation-only calculations from co-observed weight and composition rates.
 * No values are written to scale history and missing source values remain missing.
 */
internal data class MeasureCompositionData(
    val fatMass:Double?,
    val proteinMass:Double?,
    val muscleRate:Double?,
    val muscleMass:Double?,
    val leanBodyMass:Double?,
    val obesityLevel:String?,
    val bodyType:String?,
    val obesityIndex:Double?,
    val standardWeight:Double?,
    val weightControl:Double?
)

internal fun deriveMeasureComposition(entry:ScaleEntry,adultProfile:Boolean,muscleValuesAreMass:Boolean=false):MeasureCompositionData {
    val weight=validScaleMetric(entry,"Weight")
    val fatRate=validScaleMetric(entry,"Body fat")
    val proteinRate=validScaleMetric(entry,"Protein")
    val muscle=validScaleMetric(entry,"Muscle")
    fun mass(rate:Double?)=if(weight!=null&&rate!=null)weight*rate/100.0 else null
    val muscleRate=if(muscleValuesAreMass){
        if(weight!=null&&muscle!=null&&muscle<=weight)100.0*muscle/weight else null
    }else muscle
    val muscleMass=if(muscleValuesAreMass)muscle?.takeIf{weight!=null&&it<=weight} else mass(muscleRate)
    val fatMass=mass(fatRate)
    val bmi=validScaleMetric(entry,"BMI")?.takeIf{adultProfile&&weight!=null}
    // A simple, explicitly labelled adult BMI reference of 22, NOT a vendor
    // reading or a personalized healthy-weight recommendation. Height is inferred
    // from co-observed weight and BMI; the recorded BMI may be rounded.
    val standardWeight=if(weight!=null&&bmi!=null)weight*22.0/bmi else null
    val obesityIndex=if(weight!=null&&standardWeight!=null)100.0*(weight/standardWeight-1.0) else null
    val weightControl=if(weight!=null&&standardWeight!=null)standardWeight-weight else null
    val obesityLevel=bmi?.let{when{
        it<18.5->"Underweight"
        it<25.0->"Normal"
        it<30.0->"Overweight"
        it<35.0->"Class I"
        it<40.0->"Class II"
        else->"Class III"
    }}
    val bodyType=bmi?.let{when{
        it<18.5->"Underweight"
        it<25.0->"Normal"
        else->"Overweight"
    }}
    return MeasureCompositionData(fatMass,mass(proteinRate),muscleRate,muscleMass,
        if(weight!=null&&fatMass!=null)weight-fatMass else null,
        obesityLevel,bodyType,obesityIndex,standardWeight,weightControl)
}
