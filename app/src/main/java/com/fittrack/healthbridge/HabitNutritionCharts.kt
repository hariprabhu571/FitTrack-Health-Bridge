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
    class Ring(activity:Activity, private val score:Int?) : View(activity) {
        private val p=FitTrackTheme.palette(activity)
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE; strokeCap=Paint.Cap.ROUND }
        override fun onDraw(c:Canvas) {
            val s=min(width,height).toFloat();if(s<=0)return
            pen.strokeWidth=s*.088f
            val inset=pen.strokeWidth*.65f
            val r=RectF((width-s)/2+inset,(height-s)/2+inset,(width+s)/2-inset,(height+s)/2-inset)
            pen.color=if(FitTrackTheme.isDark(context as Activity))Color.rgb(54,64,79) else p.divider;c.drawOval(r,pen)
            if(score!=null && score>0){
                pen.color=p.accent;c.drawArc(r,-90f,score.coerceIn(0,100)*3.6f,false,pen)
            }
        }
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
            val left=if(fixedMax!=null)24*scale else 0f
            val max=(fixedMax?:data.filterNotNull().maxOrNull()?:1.0).coerceAtLeast(1.0)
            val bottom=height-labelH-2*scale
            val top=5*scale
            if(fixedMax!=null){
                pen.textSize=8*scale;pen.color=p.secondaryText;pen.textAlign=Paint.Align.RIGHT
                for(i in 0..4){val y=bottom-(bottom-top)*i/4; c.drawText("${i*25}%",left-3*scale,y+3*scale,pen);pen.color=p.divider;c.drawLine(left,y,width.toFloat(),y,pen);pen.color=p.secondaryText}
            }
            val step=(width-left)/data.size
            data.forEachIndexed{i,v->
                val x=left+i*step+step*.18f;val w=step*if(labels.isEmpty()).78f else .7f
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
