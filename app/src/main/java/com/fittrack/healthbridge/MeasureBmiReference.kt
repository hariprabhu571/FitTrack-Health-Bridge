package com.fittrack.healthbridge
/** CDC adult BMI screening categories, for profile age 20+ only. Not a diagnosis or manufacturer classification.
 * https://www.cdc.gov/bmi/adult-calculator/bmi-categories.html */
internal fun adultBmiScreeningLabel(value:Double?,profileAge:Int):String? {
    if(profileAge<20||value==null||!value.isFinite()||value<=0.0)return null
    return when{
        value<18.5->"Underweight"
        value<25.0->"Healthy weight"
        value<30.0->"Overweight"
        else->"Obesity range"
    }
}
