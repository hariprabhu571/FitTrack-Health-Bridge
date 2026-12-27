package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * Authorized illustrative reference fixtures. These are written only by Demo.seed
 * into the demo-prefixed stores; they are never actual imported health records.
 *
 * The reference art combines manual logging checks and numeric goal progress.
 * The seeded protein/hydration habits count manual check-ins separately from
 * their observed quantities, so a logged meal or water entry is not a met target.
 */
internal object NutritionHabitReferenceFixture {
    const val SOURCE="Demo meals"
    const val STEPS_ID="sample-reference-steps"
    const val PROTEIN_ID="sample-reference-protein"
    const val WATER_ID="sample-reference-water"
    const val SLEEP_ID="sample-reference-sleep"
    const val MINDFULNESS_ID="sample-reference-mindfulness"

    fun usesManualGoalCheckIn(h:FitTrackHabits.Habit):Boolean=
        (h.id==PROTEIN_ID && h.mode==FitTrackHabits.Mode.PROTEIN) ||
        (h.id==WATER_ID && h.mode==FitTrackHabits.Mode.WATER)

    fun isMindfulness(h:FitTrackHabits.Habit):Boolean=
        h.id==MINDFULNESS_ID && h.mode==FitTrackHabits.Mode.MANUAL

    fun seedHabits(habits:JSONArray, checks:JSONObject, today:LocalDate) {
        fun item(id:String,title:String,mode:String,target:Double,manual:Boolean=false){
            habits.put(JSONObject().put("id",id).put("name",title).put("mode",mode)
                .put("target",target).put("created",today.minusDays(90).toString())
                .put("weekdays",JSONArray((1..7).toList())))
            if(manual)checks.put(id,JSONObject())
        }
        item(STEPS_ID,"Move 8,000+ steps","STEPS",8000.0)
        item(PROTEIN_ID,"Hit protein goal (130 g)","PROTEIN",130.0,true)
        item(WATER_ID,"Drink 2.0 L water","WATER",2.0,true)
        item(SLEEP_ID,"Sleep 7+ hours","SLEEP",7.0)
        item(MINDFULNESS_ID,"5 min mindfulness","MANUAL",5.0,true)
    }

    internal fun habitCheckValue(id:String,date:LocalDate,today:LocalDate):Boolean? {
        val ago=java.time.temporal.ChronoUnit.DAYS.between(date,today)
        if(ago<0)return null
        val referenceMonth=date.year==2025 && date.monthValue==1
        return when(id){
            PROTEIN_ID -> if(referenceMonth && date.dayOfMonth==18)null
                else if(referenceMonth)date.dayOfMonth !in setOf(3,8,13) else ago%7!=3L
            WATER_ID -> ago%5!=1L
            MINDFULNESS_ID -> if(ago==0L)null else ago%4!=1L
            else -> null
        }
    }

    fun seedHabitDay(checks:JSONObject,date:LocalDate,today:LocalDate){
        // Manual check-in history is independent of numeric goal achievement.
        for(id in listOf(PROTEIN_ID,WATER_ID,MINDFULNESS_ID)){
            habitCheckValue(id,date,today)?.let{complete->
                checks.optJSONObject(id)?.put(date.toString(),if(complete)"COMPLETE" else "MISSED")
            }
        }
    }

    internal data class DailyFixture(val calories:Int,val protein:Int?,val carbs:Int?,val fat:Int?)

    // As of the approved demo date Jan 23: 20 elapsed recorded days, 3 without
    // records. Total energy exactly 27,560 kcal and recorded-day mean 1,378 kcal.
    // Reference art's alternative 1,954 kcal average and 26/31 count conflict
    // with these dates; the UI must compute from records rather than invent them.
    private val januaryDates=listOf(1,2,3,6,7,8,9,10,11,12,13,14,16,17,18,19,20,21,22)
    private val januaryCalories=listOf(1180,1320,1240,1450,1490,1280,1370,1560,1420,1400,1230,1450,1550,1610,1340,1430,1520,1490,1310)
    private val januaryProtein=listOf<Int?>(131,122,108,131,132,113,127,144,130,126,98,132,140,155,116,136,134,null,136)
    internal fun dailyFixture(date:LocalDate,today:LocalDate):DailyFixture?{
        if(date>today)return null
        if(date==today)return DailyFixture(920,102,78,28)
        val ago=java.time.temporal.ChronoUnit.DAYS.between(date,today).toInt()
        if(date.year==2025 && date.monthValue==1){
            val i=januaryDates.indexOf(date.dayOfMonth)
            if(i<0)return null
            val partial=date.dayOfMonth in setOf(2,8,10,12,16,20)
            return DailyFixture(januaryCalories[i],januaryProtein[i],
                if(partial && i%2==0)null else 85+(i*17)%72,
                if(partial && i%2==1)null else 27+(i*7)%28)
        }
        return DailyFixture(1380+(ago*29)%300,115+(ago*7)%40,88+(ago*11)%59,30+(ago*5)%24)
    }

    internal data class MealFixture(val title:String,val hour:Int,val minute:Int,val type:Int,val method:String,
                                   val calories:Int,val protein:Int?,val carbs:Int?,val fat:Int?)
    private fun distribute(total:Int?,weights:List<Int>):List<Int?> {
        if(total==null)return List(weights.size){null}
        val denominator=weights.sum()
        val pieces=weights.dropLast(1).map{total*it/denominator}
        return pieces+(total-pieces.sum())
    }

    internal fun meals(date:LocalDate,today:LocalDate,day:DailyFixture):List<MealFixture>{
        if(date==today)return listOf(
            MealFixture("Breakfast",7,30,1,"Manual",320,38,18,10),
            MealFixture("Lunch",12,20,2,"Photo",410,38,46,12),
            MealFixture("Snack",15,45,4,"Barcode",120,16,12,2),
            MealFixture("Dinner",19,10,3,"Manual",70,10,2,4)
        )
        val kcal=distribute(day.calories,listOf(320,410,120,70))
        val protein=distribute(day.protein,listOf(38,38,16,10))
        val carbs=distribute(day.carbs,listOf(18,46,12,2))
        val fat=distribute(day.fat,listOf(10,12,2,4))
        return listOf(
            MealFixture("Breakfast",7,30,1,"Manual",kcal[0]!!,protein[0],carbs[0],fat[0]),
            MealFixture("Lunch",12,20,2,"Photo",kcal[1]!!,protein[1],carbs[1],fat[1]),
            MealFixture("Snack",15,45,4,"Barcode",kcal[2]!!,protein[2],carbs[2],fat[2]),
            MealFixture("Dinner",19,10,3,"Manual",kcal[3]!!,protein[3],carbs[3],fat[3])
        )
    }

    // Exercise display-only rounding of a floating-point import without changing the illustrated value.
    internal val lunchExtras=mapOf("Dietary fiber (g)" to 7.6,"Sugar (g)" to 6.100000000000001,
        "Sodium (mg)" to 680.0,"Cholesterol (mg)" to 95.0,"Saturated fat (g)" to 3.4)

    fun seedNutritionDay(row:JSONObject,date:LocalDate,today:LocalDate,stamp:Long,zone:ZoneId){
        val day=dailyFixture(date,today)?:return
        val entries=meals(date,today,day)
        val json=JSONArray()
        entries.forEach{m->
            val obj=JSONObject().put("id","sample-$date-${m.type}").put("name",m.title)
                .put("source",SOURCE).put("sampleMethod",m.method)
                .put("time",date.atTime(m.hour,m.minute).atZone(zone).toInstant().toEpochMilli()).put("mealType",m.type)
                .put("calories",m.calories)
            m.protein?.let{obj.put("protein",it)};m.carbs?.let{obj.put("carbs",it)};m.fat?.let{obj.put("fat",it)}
            if(date==today && m.type==2){
                obj.put("sampleIllustration","reference-lunch")
                obj.put("extras",JSONObject(lunchExtras))
            }
            json.put(obj)
        }
        // Derive daily totals strictly from sample meal fields. Missing nutrients
        // remain absent rather than silently borrowed or summed as zeros.
        NutritionImport.keys.forEach{key->
            val total=NutritionImport.completeTotal((0 until json.length()).map{ i->
                json.getJSONObject(i).optDouble(key,Double.NaN).takeIf{it.isFinite()}
            })
            if(total!=null)row.put(key,total).put(key+"Source",SOURCE).put(key+"UpdatedAt",stamp)
        }
        row.put("meals",json).put("mealsSource",SOURCE).put("mealsUpdatedAt",stamp)
    }

    /** Only recognized demo fixture records are eligible for method labels/artwork. */
    fun isReferenceMeal(meal:JSONObject):Boolean=
        meal.optString("source")==SOURCE && meal.optString("id").startsWith("sample-") &&
            meal.optString("sampleMethod") in setOf("Manual","Photo","Barcode")
}
