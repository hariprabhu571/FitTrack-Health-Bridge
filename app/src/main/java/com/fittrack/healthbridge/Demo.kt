package com.fittrack.healthbridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.sin

/** Bound once per activity. An outstanding callback cannot switch storage when the task changes. */
interface DemoSession {
    val demoSession: Boolean
}

object Demo {
    private const val CONTROL="fittrack_preview_mode"
    private const val PREFIX="preview_v1_"
    private val stores=setOf("fittrack_appearance","fittrack_local_v3","fittrack_goals",
        "fittrack_body_measurements","hb411_profile","hb411_history","fittrack_sync","fittrack_habits")

    fun current(base:Context)=base.getSharedPreferences(CONTROL,0).getBoolean("enabled",false)
    fun enabled(context:Context)=(context as? DemoSession)?.demoSession==true
    fun file(name:String?,active:Boolean):String?=if(active && name in stores) PREFIX+name else name

    fun blocked(context:Context) {
        Toast.makeText(context,"Exit demo to use this feature with your own data.",Toast.LENGTH_SHORT).show()
    }

    fun switch(a:Activity) {
        val app=a.applicationContext
        val next=!enabled(a)
        if(next) seed(app)
        app.getSharedPreferences(CONTROL,0).edit().putBoolean("enabled",next).apply()
        a.startActivity(Intent(a,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private val branded=java.util.WeakHashMap<Activity,Boolean>()
    fun markHeader(a:Activity){branded[a]=true}
    fun wrap(a:Activity,bar:LinearLayout):LinearLayout {
        if(!enabled(a) || branded[a]==true)return bar
        val p=FitTrackTheme.palette(a)
        val banner=FitTrackUi.label(a,"Demo  ·  Sample data      Exit demo  ×",13f,false,true).apply{
            setTextColor(p.accent)
            gravity=Gravity.CENTER
            contentDescription="Exit demo"
            isFocusable=true
            setOnClickListener{switch(a)}
        }
        return LinearLayout(a).apply{
            orientation=LinearLayout.VERTICAL
            addView(banner,LinearLayout.LayoutParams(-1,FitTrackUi.dp(a,30)))
            addView(bar,LinearLayout.LayoutParams(-1,-2))
        }
    }

    private fun seed(app:Context) {
        fun edit(name:String)=app.getSharedPreferences(PREFIX+name,0).edit().clear()
        val today=LocalDate.now()
        val zone=ZoneId.systemDefault()
        val stamp=System.currentTimeMillis()
        val days=JSONObject()
        val manual=JSONArray()
        val history=mutableListOf<String>()
        val habits=JSONArray()
        val checks=JSONObject()
        val origin="Demo meals"
        fun item(id:String,title:String,mode:String,target:Int) {
            habits.put(JSONObject().put("id",id).put("name",title).put("mode",mode)
                .put("target",target).put("created",today.minusDays(90).toString())
                .put("weekdays",JSONArray(listOf(1,2,3,4,5,6,7))))
            if(mode=="MANUAL")checks.put(id,JSONObject())
        }
        item("steps","10,000 steps","STEPS",10000)
        item("protein","100 g protein","PROTEIN",100)
        item("water","Drink water","MANUAL",1)
        item("smoke","No smoking","MANUAL",1)
        item("gym","Gym / workout","MANUAL",1)
        for(i in 0..90){
            val date=today.minusDays(i.toLong())
            val day=date.toString()
            fun at(h:Int,m:Int)=date.atTime(h,m).atZone(zone).toInstant().toEpochMilli()
            val row=JSONObject()
            fun record(key:String,value:Number,source:String="Demo activity"){
                row.put(key,value).put(key+"Source",source).put(key+"UpdatedAt",stamp)
            }
            record("steps",if(i==0)10420 else 11300+(2050*sin(i*1.93)).toInt())
            record("sleepHours",if(i==0) 7+20.0/60 else 7.3+1.1*sin(i*1.74),"Demo sleep")
            record("exerciseMinutes",30+(i*13)%45)
            record("water",2.0+(i*7%12)*.1)
            val kg=when(i){0->90.0;1->90.4;20,29->93.4;else->90.35+minOf(i,29)*.103+sin(i*.8)*.32+(i-29).coerceAtLeast(0)*.03}
            val bmi=kg/(1.73*1.73)
            val fat=35+(kg-90)*.52
            val muscle=31.8-(kg-90)*.32
            history.add(String.format(Locale.US,"%s 06:30:00 | %.2f kg | BMI %.1f | Fat %.1f%% | Muscle %.1f%% | Water %.1f%% | Protein 16.9%% | Bone 3.1 kg | BMR %d | Visceral 11 | Subcutaneous 23.4%% | Body age 28",day,kg,bmi,fat,muscle,54.2-(kg-90)*.4,1720+i%20))
            val meals=JSONArray()
            fun meal(title:String,h:Int,m:Int,type:Int,kcal:Int,protein:Int,carbs:Int,fatGrams:Int,fiber:Int,sugar:Int){
                meals.put(JSONObject().put("id","sample-$day-$type").put("name",title).put("source",origin)
                    .put("time",at(h,m)).put("mealType",type).put("calories",kcal).put("protein",protein)
                    .put("carbs",carbs).put("fat",fatGrams).put("extras",JSONObject()
                    .put("Dietary fiber (g)",fiber).put("Sugar (g)",sugar)))
            }
            val variation=if(i==0)0 else 4+i*5%23
            meal("Greek yogurt & berries",7,15,1,220,24,22,4,3,11)
            meal("Chicken & rice bowl",13,0,2,420,46,41,8,4,3)
            meal("Protein shake",16,30,4,280,32,15,11,2,8)
            if(i>0)meal("Salmon & vegetables",19,30,3,500+variation*4,30+variation,50,20,8,6)
            record("calories",if(i==0)920 else 1420+variation*4,origin)
            record("protein",if(i==0)102 else 132+variation,origin)
            record("carbs",if(i==0)78 else 128,origin)
            record("fat",if(i==0)23 else 43,origin)
            row.put("meals",meals).put("mealsSource",origin).put("mealsUpdatedAt",stamp)
            days.put(day,row)
            for((key,period) in listOf("water" to 5,"smoke" to 11,"gym" to 3)){
                if(i==0 && key=="gym")continue
                checks.getJSONObject(key).put(day,if(i%period==1)"MISSED" else "COMPLETE")
            }
            if(i>0){
                fun log(kind:String,title:String,hour:Int,key:String,value:Number){
                    manual.put(JSONObject().put("id",UUID.randomUUID().toString()).put("date",day)
                        .put("timestamp",at(hour,0)).put("kind",kind).put("title",title)
                        .put("values",JSONObject().put(key,value)))
                }
                log("water","Water",15,"water",.5)
                log("exercise","Evening walk",18,"exerciseMinutes",30)
            }
        }
        edit("fittrack_appearance").putString("theme_mode",app.getSharedPreferences("fittrack_appearance",0).getString("theme_mode","system")).apply()
        edit("fittrack_goals").putFloat("target",80f).putFloat("start",93.4f).apply()
        edit("hb411_profile").putInt("age",28).putInt("height",173).putInt("sex",0).apply()
        edit("fittrack_body_measurements").putFloat("waist",94f).putFloat("chest",102f).putFloat("hip",103f)
            .putFloat("neck",38f).putFloat("upper_arm",32f).putFloat("wrist",17f).putFloat("thigh",58f)
            .putFloat("calf",37f).putLong("updated_at",stamp).apply()
        edit("hb411_history").putString("records",history.joinToString("\n")).apply()
        edit("fittrack_sync").putString("days",days.toString()).putLong("last_attempt",stamp)
            .putString("availability",JSONObject().put("nutrition","Sample records only").toString()).apply()
        edit("fittrack_habits").putString("items",habits.toString()).putString("logs",checks.toString()).apply()
        edit("fittrack_local_v3").putString("name","Alex Morgan").putString("logs",manual.toString())
            .putString("goal_steps","10000").putString("goal_calories","1600").putString("goal_protein","130")
            .putString("goal_sleepHours","8").putString("goal_water","3")
            .putString("reminder_Weigh-in","06:30").putString("reminder_Meal logging","12:45")
            .putString("reminder_Sleep log","22:15").putString("sync_status","Sample records · live sync disabled").apply()
    }
}
