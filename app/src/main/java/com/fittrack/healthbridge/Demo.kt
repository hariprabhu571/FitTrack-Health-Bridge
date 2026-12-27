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
    // Reference preview has its own logical calendar. Physical data and OS time are never changed.
    val referenceDate:LocalDate=LocalDate.of(2025,1,23)
    fun today(context:Context):LocalDate=if(enabled(context))referenceDate else LocalDate.now()
    fun now(context:Context):Long=if(enabled(context))referenceDate.atTime(java.time.LocalTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() else System.currentTimeMillis()
    fun timestampForDate(context:Context,date:LocalDate):Long=if(enabled(context))date.atTime(java.time.LocalTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() else System.currentTimeMillis()
    fun maxPickerDate(context:Context):Long=if(enabled(context))referenceDate.atTime(23,59,59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() else System.currentTimeMillis()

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
        val today=referenceDate
        val zone=ZoneId.systemDefault()
        val stamp=today.atTime(7,42).atZone(zone).toInstant().toEpochMilli()
        val days=JSONObject()
        val manual=JSONArray()
        val history=mutableListOf<String>()
        val habits=JSONArray()
        val checks=JSONObject()
        NutritionHabitReferenceFixture.seedHabits(habits,checks,today)
        for(i in 0..90){
            val date=today.minusDays(i.toLong())
            val day=date.toString()
            fun at(h:Int,m:Int)=date.atTime(h,m).atZone(zone).toInstant().toEpochMilli()
            val row=JSONObject()
            fun record(key:String,value:Number,source:String="Demo activity"){
                row.put(key,value).put(key+"Source",source).put(key+"UpdatedAt",stamp)
            }
            record("steps",when(i){0->8420;1->7518;else->8100+(1700*sin(i*1.93)).toInt()})
            if(i==0)row.put(StepSources.BREAKDOWN,JSONObject().put("sample.samsung",8100).put("sample.watch",8420)).put(StepSources.STAMP,stamp)
            record("sleepHours",if(i==0) 7+20.0/60 else 7.3+1.1*sin(i*1.74),"Demo sleep")
            record("exerciseMinutes",30+(i*13)%45)
            record("water",2.0+(i*7%12)*.1)
            val kg=when(i){0->89.6;1->90.0;2->90.1;3->90.3;4->90.72;5->90.6;6->90.85;7->90.0;20,29->93.4;else->90.0+minOf(i,29)*.117+sin(i*.8)*.32+(i-29).coerceAtLeast(0)*.03}
            val bmi=when(i){0->27.8;1->28.0;else->kg/(1.79*1.79)}
            val fat=when(i){0->27.1;1->27.7;else->27.1+(kg-89.6)*.52}
            val muscle=31.8-(kg-89.6)*.32
            history.add(String.format(Locale.US,"%s 06:30:00 | %.2f kg | BMI %.1f | Fat %.1f%% | Muscle %.1f%% | Water %.1f%% | Protein 16.9%% | Bone 3.1 kg | BMR %d | Visceral 11 | Subcutaneous 23.4%% | Body age 28",day,kg,bmi,fat,muscle,53.9-(kg-89.6)*.4,1720+i%20))
            NutritionHabitReferenceFixture.seedNutritionDay(row,date,today,stamp,zone)
            NutritionHabitReferenceFixture.seedHabitDay(checks,date,today)
            MeasureReferenceFixture.applyDay(date,today,row,manual)
            days.put(day,row)
        }
        HomeTimelineReferenceFixture.appendTimelineRecords(manual,zone)
        edit("fittrack_appearance").putString("theme_mode",app.getSharedPreferences("fittrack_appearance",0).getString("theme_mode","system")).apply()
        edit("fittrack_goals").putFloat("target",80f).putFloat("start",93.4f).apply()
        edit("hb411_profile").putInt("age",32).putInt("height",178).putInt("sex",0).apply()
        BodyReferenceFixture.seed(app,today,zone)
        edit("hb411_history").putString("records",history.joinToString("\n")).apply()
        edit("fittrack_sync").putString("days",days.toString()).putLong("last_attempt",stamp)
            .putString("availability",JSONObject().put("nutrition","Sample records only").toString()).apply()
        edit("fittrack_habits").putString("items",habits.toString()).putString("logs",checks.toString()).apply()
        edit("fittrack_local_v3").putString("name","FitTrack User").putString("logs",manual.toString())
            .putString("reference_home_habits_stamp",HomeTimelineReferenceFixture.habitStamp(habits.toString(),checks.toString()))
            .putString("goal_steps","8000").putString("goal_calories","2000").putString("goal_protein","130")
            .putString("goal_sleepHours","7.5").putString("goal_water","2")
            .putString("reminder_Weigh-in","07:30").putString("reminder_Meal logging","")
            .putString("reminder_Water","09:00").putString("reminder_Workout","18:30")
            .putString("reminder_Habit check","20:00").putString("reminder_Sleep log","22:30").putString("sync_status","Sample records · live sync disabled").apply()
    }
}
