package com.fittrack.healthbridge

import kotlin.math.roundToInt

/** ANSUR II 2012 measured U.S. Army participants; illustrative comparison, not medical ideals. */
internal object ReferenceAnthropometry {
    data class Estimate(val cm:Float,val lowCm:Float,val highCm:Float,val holdoutMaeCm:Float)
    data class Result(val targetKg:Double,val estimates:Map<String,Estimate>,val nearbySamples:Int){
        fun perimeters():Map<String,Float> = estimates.mapValues{it.value.cm}
    }
    private data class Row(val key:String,val intercept:Double,val age:Double,val height:Double,val weight:Double,val low:Double,val high:Double,val mae:Double)
    private val male=listOf(
        Row("neck",37.706115,0.163408,-0.746960,1.560724,-1.77,2.40,0.95),
        Row("chest",97.721988,0.917971,-2.753199,6.334970,-4.87,3.92,2.08),
        Row("waist",84.327308,2.259715,-3.612609,7.547694,-5.47,4.79,2.46),
        Row("hip",94.131180,-0.396839,-1.446454,5.726903,-3.97,2.66,1.72),
        Row("upper_arm",32.917969,-0.172478,-1.392078,2.562373,-2.43,3.32,1.22),
        Row("wrist",16.826287,0.033822,0.294999,0.375289,-0.87,1.08,0.46),
        Row("thigh",56.782941,-0.731280,-2.246785,4.770861,-2.64,2.77,1.42),
        Row("calf",36.526927,-0.293379,-0.796256,2.086203,-1.83,2.65,1.10)
    )
    private val female=listOf(
        Row("neck",33.028322,0.176406,-0.413676,1.449052,-1.40,1.50,0.77),
        Row("chest",94.312231,1.097019,-3.152686,7.175602,-5.40,5.03,2.51),
        Row("waist",85.014219,1.074440,-4.807408,9.253789,-6.61,6.93,3.41),
        Row("hip",102.615232,0.085640,-1.820058,7.041130,-4.36,2.72,1.86),
        Row("upper_arm",30.281527,0.203576,-1.300052,2.780164,-1.81,1.89,0.92),
        Row("wrist",15.769513,-0.044351,0.308188,0.407195,-0.78,0.92,0.37),
        Row("thigh",61.481367,-0.215849,-2.030795,5.392514,-2.91,2.75,1.43),
        Row("calf",37.396722,-0.368894,-0.532714,2.270741,-2.54,2.20,1.32)
    )
    // Aggregate ANSUR BMI20–24 counts within ±5y & ±5cm at grid centers.
    // Age rows 20:5:50; male height 160:5:190; female 145:5:180.
    private val maleSupport=arrayOf(intArrayOf(12,62,126,166,150,86,34),intArrayOf(20,91,179,232,211,124,46),intArrayOf(11,56,99,118,102,62,24),intArrayOf(6,31,58,55,40,22,9),intArrayOf(4,18,34,34,28,16,7),intArrayOf(1,8,17,22,25,15,6),intArrayOf(1,3,6,10,11,7,4))
    private val femaleSupport=arrayOf(intArrayOf(11,27,83,154,152,88,36,10),intArrayOf(15,43,118,230,233,131,53,12),intArrayOf(7,31,68,126,137,82,34,6),intArrayOf(4,19,41,61,55,33,16,3),intArrayOf(3,14,35,46,36,26,14,2),intArrayOf(1,9,22,34,29,15,6,0),intArrayOf(0,5,10,12,8,3,2,0))
    fun estimate(age:Int,heightCm:Float,sex:Int):Result? {
        if(age !in 20..50 || !heightCm.isFinite() || sex !in 0..1)return null
        val minH=if(sex==0)160 else 145
        val maxH=if(sex==0)190 else 180
        if(heightCm !in minH.toFloat()..maxH.toFloat())return null
        val count=(if(sex==0)maleSupport else femaleSupport)[((age-20)/5.0).roundToInt()][((heightCm-minH)/5f).roundToInt()]
        if(count<10)return null
        val w=22.0*(heightCm/100.0)*(heightCm/100.0)
        val a=(age-30)/10.0;val h=(heightCm-170)/10.0;val kg=(w-70)/10.0
        val values=(if(sex==0)male else female).associate{r->
            val cm=r.intercept+r.age*a+r.height*h+r.weight*kg
            r.key to Estimate(cm.toFloat(),(cm+r.low).toFloat(),(cm+r.high).toFloat(),r.mae.toFloat())
        }
        return Result(w,values,count)
    }
}
