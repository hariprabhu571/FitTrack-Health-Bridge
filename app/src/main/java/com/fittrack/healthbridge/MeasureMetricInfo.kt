package com.fittrack.healthbridge

import java.util.Locale

/** Evidence-based screening context, not diagnosis or invented vendor ranges. */
internal object MeasureMetricInfo {
    enum class Status { IN_RANGE, CAUTION, OUTSIDE, NEUTRAL }
    data class Reading(val status:Status,val label:String,val explanation:String,val range:String,val source:String)
    private const val CDC="CDC adult BMI screening: https://www.cdc.gov/bmi/adult-calculator/bmi-categories.html"
    private const val BIA="NIH bioimpedance consensus: https://www.ncbi.nlm.nih.gov/books/NBK15175/"
    private const val NIDDK="NIDDK Body Weight Planner: https://www.niddk.nih.gov/bwp"
    private const val NIAMS="NIH NIAMS bone density: https://www.niams.nih.gov/health-topics/osteoporosis/diagnosis-treatment-and-steps-to-take"
    private const val NO_RANGE="No established personal range for this scale's estimate."
    private const val BMI_RANGE="Adults 20+: underweight <18.5; healthy weight 18.5–<25; overweight 25–<30; obesity Class I 30–<35, Class II 35–<40, Class III ≥40. BMI is screening, not a diagnosis."
    private fun valid(n:Double?)=n?.takeIf{it.isFinite()&&it>0.0}
    private fun fmt(n:Double)=String.format(Locale.US,"%.1f",n)
    private fun bmiStatus(bmi:Double?,age:Int):Pair<Status,String>{
        val b=valid(bmi)
        if(age<20||b==null)return Status.NEUTRAL to if(age<20)"Adult screening unavailable" else "BMI screening unavailable"
        return when{
            b<18.5->Status.CAUTION to "Underweight range"
            b<25.0->Status.IN_RANGE to "Healthy BMI range"
            b<30.0->Status.CAUTION to "Overweight range"
            b<35.0->Status.OUTSIDE to "Class I obesity BMI range · screening only"
            b<40.0->Status.OUTSIDE to "Class II obesity BMI range · screening only"
            else->Status.OUTSIDE to "Class III obesity BMI range · screening only"
        }
    }
    fun profileWeightRange(age:Int,heightCm:Double?):String?{
        if(age<20||heightCm==null||!heightCm.isFinite()||heightCm !in 80.0..250.0)return null
        val h2=(heightCm/100)*(heightCm/100)
        return "At profile height: BMI 18.5–<25 corresponds to ${fmt(18.5*h2)}–<${fmt(25*h2)} kg. BMI 22 comparison: ${fmt(22*h2)} kg (illustrative, not a prescribed target)."
    }
    fun describe(metric:BodyTrendMetric,value:Double?,recordBmi:Double?,age:Int,heightCm:Double?,hasReading:Boolean):Reading{
        val profileRange=profileWeightRange(age,heightCm)
        val height=heightCm?.takeIf{it.isFinite()&&it in 80.0..250.0}
        val measuredBmi=if(metric==BodyTrendMetric.WEIGHT||metric==BodyTrendMetric.MANUAL_WEIGHT){
            if(height!=null)valid(value)?.let{it/((height/100)*(height/100))}else null
        }else if(metric==BodyTrendMetric.BMI)value else recordBmi
        val (status,statusLabel)=when(metric){
            BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.BMI,
            BodyTrendMetric.OBESITY_LEVEL,BodyTrendMetric.BODY_TYPE->if(hasReading)bmiStatus(measuredBmi,age)else Status.NEUTRAL to "Not recorded"
            else->Status.NEUTRAL to if(hasReading)"No validated personal range" else "Not recorded"
        }
        val explanation=when(metric){
            BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT->"Total body weight includes fat, muscle, water and other tissues. Fluctuations can reflect hydration, food or clothing. Status uses weight and profile height."
            BodyTrendMetric.BMI->"Weight relative to height squared (kg/m²). BMI does not directly measure body fat or distinguish muscle from fat."
            BodyTrendMetric.BFR->"Estimated percentage of body weight that is fat. Consumer bioimpedance is influenced by hydration and prediction equations."
            BodyTrendMetric.BODY_WATER->"Estimated percentage of body weight that is water. Hydration and recent activity affect the reading; it cannot diagnose dehydration."
            BodyTrendMetric.BONE_MASS->"Estimated bone mass, not bone density or a bone scan. A body scale cannot diagnose osteoporosis."
            BodyTrendMetric.BMR->"Estimated energy used at rest per day. This is not total daily energy expenditure or a calorie intake prescription."
            BodyTrendMetric.PROTEIN_RATE->"Scale-estimated proportion of body mass attributed to protein; not dietary protein intake or blood protein."
            BodyTrendMetric.PHYSICAL_AGE->"A device-generated comparison derived from its own algorithm, not your biological age or a medical measurement."
            BodyTrendMetric.VISCERAL_FAT->"A vendor-derived index related to abdominal fat around internal organs. Index scales differ between devices and are not imaging measurements."
            BodyTrendMetric.SUBCUTANEOUS_FAT->"Estimated fat beneath the skin. The scale does not directly measure the distribution of regional fat."
            BodyTrendMetric.FAT_MASS->"Calculated from weight × recorded body fat percentage ÷ 100; inherits uncertainty in the body fat estimate."
            BodyTrendMetric.PROTEIN_MASS->"Calculated from weight × recorded protein rate ÷ 100; depends on the scale estimate."
            BodyTrendMetric.OBESITY_LEVEL->"Adult BMI screening category, not directly measured fat or an individual diagnosis."
            BodyTrendMetric.BODY_TYPE->"A simplified adult BMI category used by the app, not a measurement of body shape or composition."
            BodyTrendMetric.OBESITY_INDEX->"Percentage difference from the app's historical BMI 22 comparison weight; this is not a diagnosed obesity risk score."
            BodyTrendMetric.MUSCLE_RATE->"Estimated share of weight attributed to muscle; sample observations in kg are converted to a percentage."
            BodyTrendMetric.MUSCLE_MASS->"Calculated from weight and the scale-estimated muscle rate; demo sample mass is already in kg."
            BodyTrendMetric.STANDARD_WEIGHT->"Historical card estimates comparison weight using weight and co-recorded BMI (weight × 22 ÷ BMI). Recorded BMI rounding may affect this; the separate profile-height reference below is independently calculated."
            BodyTrendMetric.WEIGHT_CONTROL->"Historical BMI 22 comparison weight minus recorded weight; a mathematical difference, not advice to gain or lose that amount."
            BodyTrendMetric.LEAN_MASS->"Calculated weight minus fat mass, including water, organs, muscle and bone; not muscle mass alone."
        }
        val range=when(metric){
            BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT->profileRange?:"Adult height and age 20+ required for a BMI-based weight comparison."
            BodyTrendMetric.BMI,BodyTrendMetric.OBESITY_LEVEL,BodyTrendMetric.BODY_TYPE->if(age>=20)BMI_RANGE+(profileRange?.let{"\n"+it}.orEmpty()) else "Adult BMI cutoffs do not apply below age 20 or without a recorded adult age."
            BodyTrendMetric.STANDARD_WEIGHT,BodyTrendMetric.WEIGHT_CONTROL,BodyTrendMetric.OBESITY_INDEX->profileRange?:"BMI 22 comparison needs recorded adult age and height; not a personal target."
            else->NO_RANGE
        }
        val source=when(metric){
            BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.BMI,BodyTrendMetric.OBESITY_LEVEL,BodyTrendMetric.BODY_TYPE,BodyTrendMetric.STANDARD_WEIGHT,BodyTrendMetric.WEIGHT_CONTROL,BodyTrendMetric.OBESITY_INDEX->CDC
            BodyTrendMetric.BMR->NIDDK
            BodyTrendMetric.BONE_MASS->NIAMS
            else->BIA
        }
        return Reading(status,statusLabel,explanation,range,source)
    }
}
