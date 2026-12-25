package com.fittrack.healthbridge

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The reference's shared editorial treatment for the two dedicated measurement activities. */
internal class BodyPageUi(private val a:Activity) {
    private val p get()=FitTrackTheme.palette(a)
    fun dp(n:Int)=FitTrackUi.dp(a,n)
    fun col()=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
    fun row()=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    fun text(value:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(a,value,size,muted,bold)
    fun card(radius:Int=12,padding:Int=12)=col().apply{
        background=FitTrackTheme.card(p,radius.toFloat(),a.resources.displayMetrics.density)
        setPadding(dp(padding),dp(padding),dp(padding),dp(padding))
    }
    fun add(parent:LinearLayout,view:View,margin:Int=0){parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(margin)})}
    fun line(parent:LinearLayout){parent.addView(View(a).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,(a.resources.displayMetrics.density*.65f).toInt().coerceAtLeast(1)))}
    fun divider(parent:LinearLayout,height:Int=42){parent.addView(View(a).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(dp(1),dp(height)).apply{marginStart=dp(8);marginEnd=dp(8)})}
    fun weight(n:Float=1f)=LinearLayout.LayoutParams(0,-2,n)
    fun action(value:String,description:String=value,accent:Boolean=false,run:()->Unit)=TextView(a).apply{
        text=value;contentDescription=description;textSize=14f
        typeface=FitTrackUi.sans(a,true)
        minHeight=dp(48);gravity=Gravity.CENTER
        setTextColor(if(accent)p.background else p.text)
        background=FitTrackUi.ripple(a,if(accent)p.accent else p.elevated,12,p.divider)
        setPadding(dp(5),dp(4),dp(5),dp(4));isClickable=true;isFocusable=true
        setOnClickListener{performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);run()}
    }
    fun editorialHeader(parent:LinearLayout,title:String,subtitle:String){
        add(parent,FitTrackUi.brandHeader(a) {
            a.startActivity(Intent(a,MainActivity::class.java).apply{
                putExtra(FitTrackBottomNav.DESTINATION,"Reminders");addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        })
        add(parent,text(title,30f,false,true).apply{
            typeface=FitTrackUi.editorial(a);includeFontPadding=false
            setPadding(dp(5),0,dp(5),0)
        })
        add(parent,text(Demo.today(a).format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy",Locale.getDefault())),12f,true).apply{
            setPadding(dp(5),0,dp(5),0)
        },2)
        add(parent,text(subtitle,if(a.resources.configuration.fontScale>1.15f)12f else 10.5f,true).apply{
            setPadding(dp(5),0,dp(3),0)
        },3)
    }
    fun shell(content:LinearLayout):ScrollView{
        val root=col().apply{background=FitTrackTheme.pageBackground(p);clipChildren=false;clipToPadding=true;setPadding(dp(9),dp(2),dp(9),0)}
        FitScreen.insets(a,root)
        content.setPadding(dp(6),0,dp(6),0)
        val scroll=ScrollView(a).apply{isFillViewport=false;isVerticalScrollBarEnabled=false;addView(content);FitScreen.clipScrollViewport(this)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(FitTrackBottomNav.create(a),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        a.setContentView(root)
        // The GL body surface is exempt from alpha/translation changes; other content fades itself.
        return scroll
    }
    fun date(ms:Long)=if(ms>0L)Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MMM d, yyyy",Locale.getDefault())) else "Not recorded"
    fun dateWithWeekday(ms:Long)=if(ms>0L)Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy",Locale.getDefault())) else "Not recorded"
    fun time(ms:Long)=if(ms>0L)Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("h:mm a",Locale.getDefault()))else "Time unavailable"
    fun ratio(values:Map<String,Float>):Float?{
        val waist=values["waist"]?:return null
        val hip=values["hip"]?:return null
        return if(waist>0&&hip>0)waist/hip else null
    }
    fun number(value:Float?,digits:Int=1)=value?.let{String.format(Locale.US,"%.${digits}f",it)}?:"—"
    fun delta(value:Float?,previous:Float?,unit:String="cm",digits:Int=1):String{
        if(value==null||previous==null)return "—"
        val difference=value-previous
        val amount=String.format(Locale.US,"%+.${digits}f",difference)
        return if(difference==0f)"→ "+number(0f,digits)+(if(unit.isEmpty())"" else " $unit")
            else (if(difference>0f)"↑ " else "↓ ")+amount+(if(unit.isEmpty())"" else " $unit")
    }
}
