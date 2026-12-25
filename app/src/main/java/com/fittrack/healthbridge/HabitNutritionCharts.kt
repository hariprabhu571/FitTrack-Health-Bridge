package com.fittrack.healthbridge

import android.app.Activity
import android.graphics.*
import android.view.View
import kotlin.math.min

/** Compact, data-driven charts; gaps are kept as gaps rather than represented as zero. */
internal object HabitNutritionCharts {
    fun violet(activity:Activity) = if (FitTrackTheme.isDark(activity)) Color.rgb(186,169,244) else Color.rgb(103,76,161)
    /** Slate panels and buttons sampled from the approved native visual board. */
    fun slate(activity:Activity,radius:Int=10,button:Boolean=false,violet:Boolean=false)=android.graphics.drawable.GradientDrawable().apply{
        val p=FitTrackTheme.palette(activity)
        val density=activity.resources.displayMetrics.density
        cornerRadius=radius*density
        if(FitTrackTheme.isDark(activity)){
            if(button){
                orientation=android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM
                colors=if(violet)intArrayOf(Color.rgb(44,44,60),Color.rgb(32,34,47))
                    else intArrayOf(Color.rgb(33,40,49),Color.rgb(19,23,30))
            }else setColor(Color.rgb(22,28,37))
        }else setColor(if(button)p.elevated else p.surface)
        setStroke((density*.7f).toInt().coerceAtLeast(1),p.divider)
    }
    class Ring(activity:Activity, private val score:Int?,private val offsetXdp:Float=0f) : View(activity) {
        private val p=FitTrackTheme.palette(activity)
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND }
        override fun onDraw(c:Canvas) {
            val s=min(width,height).toFloat();if(s<=0)return
            pen.strokeWidth=s*.088f
            val inset=pen.strokeWidth*.53f
            val dx=offsetXdp*resources.displayMetrics.density
            val r=RectF((width-s)/2+inset+dx,(height-s)/2+inset,(width+s)/2-inset+dx,(height+s)/2-inset)
            pen.color=if(FitTrackTheme.isDark(context as Activity))Color.rgb(54,64,79) else p.divider;c.drawOval(r,pen)
            if(score!=null && score>0){
                pen.color=p.accent;c.drawArc(r,-90f,score.coerceIn(0,100)*3.6f,false,pen)
            }
        }
    }
    class Symbol(activity:Activity,private val name:String,private val tint:Int):View(activity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){
            val d=min(width,height).toFloat();if(d<=0)return
            c.save();c.translate((width-d)/2,(height-d)/2);c.scale(d/24f,d/24f)
            paint.color=tint;paint.style=Paint.Style.STROKE;paint.strokeWidth=1.65f;paint.strokeCap=Paint.Cap.ROUND
            when(name){
                "partial"->{c.drawCircle(12f,12f,9f,paint);paint.style=Paint.Style.FILL;c.drawArc(3f,3f,21f,21f,-90f,180f,true,paint)}
                "dot"->{paint.style=Paint.Style.FILL;c.drawCircle(12f,12f,7.1f,paint)}
                "clock"->{c.drawCircle(12f,12f,9f,paint);c.drawLine(12f,12f,12f,6.5f,paint);c.drawLine(12f,12f,16f,14f,paint)}
                "photo"->{c.drawRoundRect(2.5f,3.5f,21.5f,20.5f,2f,2f,paint);c.drawCircle(8f,8f,1.6f,paint);val a=Path();a.moveTo(4f,17f);a.lineTo(10f,11f);a.lineTo(14f,15f);a.lineTo(17f,12f);a.lineTo(21f,16f);c.drawPath(a,paint)}
                "check"->{c.drawCircle(12f,12f,9.5f,paint);val a=Path();a.moveTo(7f,12f);a.lineTo(10.5f,15f);a.lineTo(17f,8.5f);c.drawPath(a,paint)}
                "down"->{val a=Path();a.moveTo(6f,9f);a.lineTo(12f,15f);a.lineTo(18f,9f);c.drawPath(a,paint)}
            }
            c.restore()
        }
        init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    }
    class Bars(activity:Activity, private val data:List<Double?>, private val fixedMax:Double?=null,
               private val labels:List<String> = emptyList(), private val secondary:Boolean=false) : View(activity) {
        private val p=FitTrackTheme.palette(activity)
        private val violet=violet(activity)
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription=data.mapIndexed{i,v->"${labels.getOrNull(i)?.let{it+" "}.orEmpty()}${v?.let{String.format(java.util.Locale.US,"%.1f",it)}?:"No data"}"}.joinToString(", ") }
        override fun onDraw(c:Canvas) {
            if(data.isEmpty())return
            val scale=resources.displayMetrics.density
            val labelH=if(labels.isEmpty())0f else 12*scale
            val left=if(fixedMax!=null)23*scale else 0f
            val max=(fixedMax?:data.filterNotNull().maxOrNull()?:1.0).coerceAtLeast(1.0)
            val bottom=height-labelH-2*scale
            val top=5*scale
            if(fixedMax!=null){
                pen.textSize=8*scale;pen.color=p.secondaryText;pen.textAlign=Paint.Align.RIGHT
                for(i in 0..4){val y=bottom-(bottom-top)*i/4; c.drawText("${i*25}%",left-3*scale,y+3*scale,pen);pen.color=p.divider;c.drawLine(left,y,width.toFloat(),y,pen);pen.color=p.secondaryText}
            }
            val step=(width-left)/data.size
            data.forEachIndexed{i,v->
                val x=left+i*step+step*.12f;val w=step*if(labels.isEmpty()).73f else .62f
                if(v!=null && v.isFinite() && v>=0){
                    val y=bottom-(bottom-top)*(v/max).toFloat().coerceIn(0f,1f)
                    pen.color=if(i==data.lastIndex)p.accent else if(secondary||fixedMax!=null)violet else p.accent
                    pen.alpha=if(i==data.lastIndex)255 else 165
                    c.drawRoundRect(x,y,x+w,bottom,2*scale,2*scale,pen);pen.alpha=255
                }
                labels.getOrNull(i)?.let{pen.textSize=8*scale;pen.color=p.secondaryText;pen.textAlign=Paint.Align.CENTER;c.drawText(it,x+w/2,height-1*scale,pen)}
            }
        }
    }
}
