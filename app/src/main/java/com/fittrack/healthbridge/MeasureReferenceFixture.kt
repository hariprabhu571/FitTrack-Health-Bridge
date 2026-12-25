package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** Approved, illustrative demo-only observations; never read or write real stores. */
internal object MeasureReferenceFixture {
    val activityDate:LocalDate=LocalDate.of(2025,1,23)
    val scaleDate:LocalDate=LocalDate.of(2025,12,25)
    private val water=listOf(1.5,2.0,1.8,1.6,2.0)
    private val exercise=listOf(45,30,45,30,null,30,15)
    private val sleepMinutes=listOf(440,450,445,430,415,425,410)
    private val manualWeights=listOf(89.6,90.0,89.8,90.1,90.3)

    private fun idFor(date:LocalDate,kind:String,slot:Int)=java.util.UUID.nameUUIDFromBytes("reference-${date}-$kind-$slot".toByteArray(Charsets.UTF_8)).toString()
    fun isSeedLog(log:LocalLog):Boolean{
        val date=runCatching{LocalDate.parse(log.date)}.getOrNull()?:return false
        return (0..2).any{log.id==idFor(date,log.kind,it)}
    }

    /** Invoke only from Demo.seed, after its normal sample-row and manual-log construction. */
    fun applyDay(date:LocalDate,today:LocalDate,row:JSONObject,manual:JSONArray){
        val i=(today.toEpochDay()-date.toEpochDay()).toInt()
        if(i !in 0..6)return
        fun at(h:Int,m:Int)=date.atTime(h,m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun remove(kind:String){
            for(index in manual.length()-1 downTo 0){
                val item=manual.optJSONObject(index)?:continue
                if(item.optString("date")==date.toString()&&item.optString("kind")==kind)manual.remove(index)
            }
        }
        fun log(kind:String,title:String,key:String,value:Number,h:Int,m:Int,slot:Int=0){
            val id=idFor(date,kind,slot)
            manual.put(JSONObject().put("id",id).put("date",date.toString()).put("timestamp",at(h,m))
                .put("kind",kind).put("title",title).put("values",JSONObject().put(key,value)))
        }
        fun cache(key:String,value:Number?,source:String,h:Int=7,m:Int=45){
            if(value==null){row.remove(key);row.remove(key+"Source");row.remove(key+"UpdatedAt")}
            else row.put(key,value).put(key+"Source",source).put(key+"UpdatedAt",at(h,m))
        }
        if(i<water.size){
            remove("water")
            cache("water",water[i],"Demo hydration",14,14)
            if(i==0){
                log("water","Water","water",.5,8,15,0)
                log("water","Water","water",.5,11,10,1)
                log("water","Water","water",.5,14,14,2)
            }else log("water","Water","water",water[i],14,14)
        }
        remove("exercise")
        cache("exerciseMinutes",exercise[i],"Demo daily activity",18,0)
        when(i){
            0->log("exercise","Strength training","exerciseMinutes",45,7,45)
            2->log("exercise","Workout","exerciseMinutes",30,18,0)
            3->log("exercise","Workout","exerciseMinutes",45,18,0)
            5->log("exercise","Workout","exerciseMinutes",30,18,0)
        }
        cache("sleepHours",sleepMinutes[i]/60.0,"Wearable (Demo)")
        if(i in 1..manualWeights.size){
            remove("weight")
            val minute=when(i){1->30;2->35;3->40;else->30}
            log("weight","Manual weight","manualWeight",manualWeights[i-1],7,minute)
        }
    }

    /**
     * The approved Measure and Trends illustrations depict different metric sets on Dec 25.
     * Keep those page-specific, visibly DEMO samples separate from the editable Jan 23 store.
     */
    fun scale(base:List<ScaleEntry>,trend:Boolean):List<ScaleEntry>{
        val originals=base.sortedByDescending{it.timestamp}
        val count=maxOf(8,originals.size)
        val weights=listOf(89.6,90.0,90.1,90.3,90.72,90.6,90.85,90.0)
        val times=listOf("08:14:00","08:11:00","08:16:00","08:12:00","08:13:00","08:13:00","08:13:00","08:13:00")
        return (0 until count).map{i->
            val d=scaleDate.minusDays(i.toLong())
            val original=originals.getOrNull(i)?.metrics.orEmpty()
            val kg=weights.getOrNull(i)?:original["Weight"]?:90.0
            val metrics=original.toMutableMap()
            metrics["Weight"]=kg
            // Older canonical sample observations use the actual scale's percentage field.
            // The reference illustrations use kilograms; convert those older entries once
            // within this isolated display scenario rather than relabel a percentage as kg.
            original["Muscle"]?.let{metrics["Muscle"]=kg*it/100.0}
            if(i<2){
                metrics["BMI"]=if(trend)if(i==0)27.6 else 27.7 else if(i==0)27.8 else 28.0
                metrics["Body fat"]=if(trend)if(i==0)24.8 else 25.1 else if(i==0)27.1 else 27.7
                metrics["Muscle"]=if(trend)if(i==0)36.9 else 36.7 else if(i==0)36.8 else 36.5
                metrics["Body water"]=if(trend)if(i==0)55.8 else 55.5 else if(i==0)53.9 else 54.1
            }
            val time=if(trend)times.getOrNull(i)?:"08:13:00" else if(i==0)"06:31:00" else "06:30:00"
            ScaleEntry("$d $time",metrics)
        }
    }

    fun value(metric:String,v:Double):String{
        val unit=if(metric=="Muscle")"kg" else measurementUnit(metric)
        val digits=if(metric in listOf("BMR","Body age","Visceral fat index"))0
            else if(metric in listOf("Weight","Manual weight")&&abs(v*10-kotlin.math.round(v*10))>1e-6)2 else 1
        return String.format(Locale.US,"%.${digits}f",v)+(if(unit.isBlank())"" else " $unit")
    }
    fun change(metric:String,latest:Double,previous:Double,sign:Boolean=false):String{
        val delta=latest-previous
        if(abs(delta)<1e-9)return "Unchanged"
        return (if(delta>0)if(sign)"↑ +" else "↑ " else if(sign)"↓ −" else "↓ ")+value(metric,abs(delta)).replace(" %"," pp")
    }
}
