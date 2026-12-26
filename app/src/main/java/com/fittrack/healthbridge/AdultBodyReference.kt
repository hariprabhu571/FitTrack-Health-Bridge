package com.fittrack.healthbridge

/**
 * Adult-only illustrative BMI 22 weight comparison using recorded profile height.
 * CDC adult BMI categories (age 20+): healthy weight 18.5 to less than 25.
 * BMI does NOT determine a healthy individual weight or regional circumference.
 * https://www.cdc.gov/bmi/adult-calculator/bmi-categories.html
 * https://www.cdc.gov/bmi/faq/
 */
internal class AdultBodyReference private constructor(val heightCm:Float,val age:Int){
    private val heightSquared:Double get()=(heightCm/100.0)*(heightCm/100.0)
    val comparisonKg:Double get()=22.0*heightSquared
    val healthyLowerKg:Double get()=18.5*heightSquared
    val healthyUpperExclusiveKg:Double get()=25.0*heightSquared

    companion object {
        fun from(age:Int,heightCm:Float):AdultBodyReference?=
            if(age>=20&&heightCm.isFinite()&&heightCm in 80f..250f)AdultBodyReference(heightCm,age) else null
    }
}
