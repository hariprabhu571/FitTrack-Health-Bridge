package com.fittrack.healthbridge

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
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
        background=FitTrackTheme.card(p,minOf(radius,11).toFloat(),a.resources.displayMetrics.density)
        setPadding(dp(padding),dp(padding),dp(padding),dp(padding))
    }
    fun add(parent:LinearLayout,view:View,margin:Int=0){parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(margin)})}
    fun line(parent:LinearLayout){parent.addView(View(a).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,(a.resources.displayMetrics.density*.80f).toInt().coerceAtLeast(1)))}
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
        val compact=a.resources.configuration.screenWidthDp>=360 && a.resources.configuration.fontScale<=1.12f &&
            !(a.getSystemService(Activity.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        add(parent,text(title,30f,false,true).apply{
            typeface=FitTrackUi.editorial(a);includeFontPadding=false
            textScaleX=if(title=="Body View")1.075f else .96f
            setPadding(dp(8),0,dp(5),0)
        },if(compact)2 else 0)
        add(parent,text(Demo.today(a).format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy",Locale.getDefault())),13.5f,true).apply{
            setPadding(dp(11),0,dp(5),0)
            if(compact)textScaleX=.89f
        },if(compact)2 else 4)
        if(subtitle.isNotBlank())add(parent,text(subtitle,12.5f,true).apply{
            setPadding(dp(11),0,dp(3),0)
            if(compact)textScaleX=.96f
        },4)
    }
    /** Original editable line vectors matching the reference's icon families. */
    fun referenceIcon(kind:String,tint:Int):View=object:View(a){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            color=tint;style=Paint.Style.STROKE;strokeWidth=1.65f
            strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
        }
        init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val side=minOf(width,height)/24f
            if(side<=0f)return
            canvas.save();canvas.translate((width-24f*side)/2,(height-24f*side)/2);canvas.scale(side,side)
            fun path(vararg xy:Float){val shape=Path();shape.moveTo(xy[0],xy[1]);for(i in 2 until xy.size step 2)shape.lineTo(xy[i],xy[i+1]);canvas.drawPath(shape,ink)}
            fun line(x:Float,y:Float,xx:Float,yy:Float)=canvas.drawLine(x,y,xx,yy,ink)
            when(kind){
                "tape_reel"->{
                    canvas.drawOval(2f,4f,17f,12f,ink);canvas.drawOval(7f,6.5f,12f,9.5f,ink)
                    line(2f,8f,2f,16f);line(17f,8f,17f,16f)
                    canvas.drawArc(2f,12f,17f,20f,0f,180f,false,ink)
                    path(17f,11.5f,22f,11.5f,22f,20f,17f,17f)
                    line(6f,13f,6f,16f);line(10f,14f,10f,17f);line(14f,13f,14f,16f)
                }
                "balance"->{
                    line(12f,3f,12f,21f);line(7f,21f,17f,21f);line(3f,8f,21f,8f)
                    path(5f,8f,1.5f,15f,8.5f,15f,5f,8f);canvas.drawArc(1.5f,13f,8.5f,19f,0f,180f,false,ink)
                    path(19f,8f,15.5f,15f,22.5f,15f,19f,8f);canvas.drawArc(15.5f,13f,22.5f,19f,0f,180f,false,ink)
                }
                "history"->{
                    canvas.drawArc(4f,4f,21f,21f,208f,320f,false,ink)
                    path(2f,6f,2f,12f,8f,12f);path(12.5f,7f,12.5f,13f,16f,15f)
                }
            }
            canvas.restore()
        }
    }

    /** Subtle native contact shadow anchors the actual transparent 3-D mannequin. */
    fun floorGlow():View=object:View(a){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
        init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
        override fun onDraw(canvas:Canvas){
            if(width<=0||height<=0)return
            canvas.save();canvas.translate(width*.5f,height*.66f);canvas.scale(width*.43f,height*.32f)
            val glow=if(FitTrackTheme.isDark(a))Color.argb(72,121,151,181)else Color.argb(32,65,87,110)
            ink.shader=RadialGradient(0f,0f,1f,intArrayOf(glow,Color.TRANSPARENT),floatArrayOf(0f,1f),Shader.TileMode.CLAMP)
            canvas.drawCircle(0f,0f,1f,ink);ink.shader=null;canvas.restore()
        }
    }

    fun shell(content:LinearLayout):ScrollView{
        val root=col().apply{background=FitTrackTheme.pageBackground(p);clipChildren=false;clipToPadding=true;setPadding(dp(9),dp(2),dp(9),0)}
        FitScreen.insets(a,root)
        // Keep the shared bell/profile header visible when the tall 3D content is scrolled.
        if(content.childCount>0){
            val header=content.getChildAt(0)
            content.removeViewAt(0)
            root.addView(header,LinearLayout.LayoutParams(-1,-2))
        }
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
