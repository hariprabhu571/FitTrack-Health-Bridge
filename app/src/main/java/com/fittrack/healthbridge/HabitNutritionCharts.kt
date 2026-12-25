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
            val inset=pen.strokeWidth*.61f
            val dx=offsetXdp*resources.displayMetrics.density
            val r=RectF((width-s)/2+inset+dx,(height-s)/2+inset,(width+s)/2-inset+dx,(height+s)/2-inset)
            pen.color=if(FitTrackTheme.isDark(context as Activity))Color.rgb(54,64,79) else p.divider;c.drawOval(r,pen)
            if(score!=null && score>0){
                pen.color=p.accent
                if(FitTrackTheme.isDark(context as Activity))pen.shader=LinearGradient(r.left,r.top,r.right,r.bottom,intArrayOf(Color.rgb(135,216,248),Color.rgb(171,228,252),Color.rgb(121,205,242)),null,Shader.TileMode.CLAMP)
                c.drawArc(r,-90f,score.coerceIn(0,100)*3.6f,false,pen);pen.shader=null
            }
        }
    }
    class DayCell(activity:Activity,private val dayText:String?,private val state:FitTrackHabits.Status?,private val selectedDay:Boolean,private val adjacent:Boolean=false):View(activity){
        private val palette=FitTrackTheme.palette(activity)
        private val regular=FitTrackUi.sans(activity,false)
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){
            if(dayText==null||width<=0||height<=0)return
            val d=resources.displayMetrics.density
            val rect=RectF(d*.35f,d*.35f,width-d*.35f,height-d*.35f)
            pen.style=Paint.Style.FILL
            pen.color=if(selectedDay)palette.accent else palette.surface
            c.drawRoundRect(rect,5*d,5*d,pen)
            pen.style=Paint.Style.STROKE;pen.strokeWidth=d*.65f
            pen.color=if(selectedDay)palette.accent else palette.divider
            if(adjacent)pen.alpha=100
            c.drawRoundRect(rect,5*d,5*d,pen);pen.alpha=255
            val hasMarker=state!=null && state!=FitTrackHabits.Status.UNSCHEDULED
            pen.style=Paint.Style.FILL;pen.textAlign=Paint.Align.CENTER;pen.typeface=regular
            pen.textSize=12.4f*resources.displayMetrics.scaledDensity
            val stacked=hasMarker && (resources.configuration.fontScale>=1.30f || pen.measureText(dayText)>width*.42f)
            if(pen.measureText(dayText)>width-d*4)pen.textSize*=((width-d*4).coerceAtLeast(1f)/pen.measureText(dayText))
            val x=width*if(hasMarker&&!stacked).33f else .50f
            val y=height*if(stacked).30f else .50f
            pen.color=if(selectedDay)palette.background else if(adjacent||state==FitTrackHabits.Status.FUTURE||state==FitTrackHabits.Status.UNSCHEDULED)palette.secondaryText else palette.text
            if(adjacent)pen.alpha=115
            c.drawText(dayText,x,y-(pen.ascent()+pen.descent())*.5f,pen);pen.alpha=255
            if(!hasMarker)return
            val mx=width*if(stacked).50f else .72f
            val markerY=height*if(stacked).76f else .50f
            pen.style=Paint.Style.STROKE;pen.strokeWidth=d*1.55f;pen.strokeCap=Paint.Cap.ROUND;pen.strokeJoin=Paint.Join.ROUND
            pen.color=if(selectedDay)palette.background else when(state){
                FitTrackHabits.Status.COMPLETE->palette.success
                FitTrackHabits.Status.MISSED->palette.missed
                else->palette.secondaryText
            }
            when(state){
                FitTrackHabits.Status.COMPLETE->{val path=Path();path.moveTo(mx-4.5f*d,markerY);path.lineTo(mx-1.3f*d,markerY+3f*d);path.lineTo(mx+4.9f*d,markerY-3.9f*d);c.drawPath(path,pen)}
                FitTrackHabits.Status.MISSED->{c.drawLine(mx-3.5f*d,markerY-3.5f*d,mx+3.5f*d,markerY+3.5f*d,pen);c.drawLine(mx+3.5f*d,markerY-3.5f*d,mx-3.5f*d,markerY+3.5f*d,pen)}
                FitTrackHabits.Status.NO_DATA,FitTrackHabits.Status.FUTURE->{if(state==FitTrackHabits.Status.FUTURE)pen.alpha=145;pen.strokeWidth=d*1.05f;c.drawCircle(mx,markerY,4.1f*d,pen)}
                FitTrackHabits.Status.PENDING->{pen.strokeWidth=d*1.05f;c.drawCircle(mx,markerY,4.1f*d,pen);pen.style=Paint.Style.FILL;c.drawArc(mx-4.1f*d,markerY-4.1f*d,mx+4.1f*d,markerY+4.1f*d,-90f,180f,true,pen)}
                else->Unit
            }
            pen.alpha=255
        }
    }
    class Symbol(activity:Activity,private val name:String,private val tint:Int):View(activity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){
            val d=min(width,height).toFloat();if(d<=0)return
            c.save();c.translate((width-d)/2,(height-d)/2);c.scale(d/24f,d/24f)
            paint.color=tint;paint.style=Paint.Style.STROKE;paint.strokeWidth=1.65f;paint.strokeCap=Paint.Cap.ROUND
            when(name){
                "recorded"->{paint.style=Paint.Style.FILL;c.drawCircle(12f,12f,10.5f,paint);paint.style=Paint.Style.STROKE;paint.strokeWidth=2f;paint.color=FitTrackTheme.palette(context as Activity).background;val q=Path();q.moveTo(6.5f,12f);q.lineTo(10.4f,15.8f);q.lineTo(17.5f,8.1f);c.drawPath(q,paint)}
                "partial"->{c.drawCircle(12f,12f,9f,paint);paint.style=Paint.Style.FILL;c.drawArc(3f,3f,21f,21f,-90f,180f,true,paint)}
                "dot"->{paint.style=Paint.Style.FILL;c.drawCircle(12f,12f,7.1f,paint)}
                "clock"->{c.drawCircle(12f,12f,9f,paint);c.drawLine(12f,12f,12f,6.5f,paint);c.drawLine(12f,12f,16f,14f,paint)}
                "photo"->{c.drawRoundRect(2.5f,3.5f,21.5f,20.5f,2f,2f,paint);c.drawCircle(8f,8f,1.6f,paint);val a=Path();a.moveTo(4f,17f);a.lineTo(10f,11f);a.lineTo(14f,15f);a.lineTo(17f,12f);a.lineTo(21f,16f);c.drawPath(a,paint)}
                "check"->{c.drawCircle(12f,12f,9.5f,paint);val a=Path();a.moveTo(7f,12f);a.lineTo(10.5f,15f);a.lineTo(17f,8.5f);c.drawPath(a,paint)}
                "down"->{val a=Path();a.moveTo(6f,9f);a.lineTo(12f,15f);a.lineTo(18f,9f);c.drawPath(a,paint)}
                "salad"->{c.drawArc(2f,7f,22f,22f,0f,180f,false,paint);c.drawLine(2f,14.5f,22f,14.5f,paint);c.drawLine(7f,22f,17f,22f,paint);val a=Path();a.moveTo(7f,13f);a.cubicTo(4f,7f,10f,5f,12f,9f);a.cubicTo(13f,4f,19f,6f,17f,12f);c.drawPath(a,paint);c.drawLine(17f,9f,21f,2f,paint)}
                "cloche"->{c.drawArc(3f,6f,21f,25f,180f,180f,false,paint);c.drawLine(2f,16f,22f,16f,paint);c.drawLine(1f,20f,23f,20f,paint);c.drawCircle(12f,4.5f,1.5f,paint)}
                "wheat"->{c.drawLine(5f,21f,19f,3f,paint);for(i in 0..2){val x=7f+i*3.5f;val y=17f-i*4.3f;c.save();c.rotate(-25f,x,y);c.drawOval(x-5f,y-3f,x+1f,y+1f,paint);c.rotate(90f,x,y);c.drawOval(x-5f,y-3f,x+1f,y+1f,paint);c.restore()}}
                "lotus"->{val a=Path();a.moveTo(12f,21f);a.cubicTo(5f,17f,7f,8f,12f,3f);a.cubicTo(17f,8f,19f,17f,12f,21f);a.moveTo(12f,21f);a.cubicTo(3f,21f,0f,14f,3f,9f);a.cubicTo(7f,9f,11f,14f,12f,21f);a.moveTo(12f,21f);a.cubicTo(21f,21f,24f,14f,21f,9f);a.cubicTo(17f,9f,13f,14f,12f,21f);c.drawPath(a,paint)}
                "coffeeCup"->{c.drawArc(2f,4f,18f,20f,0f,180f,false,paint);c.drawLine(2f,12f,18f,12f,paint);c.drawArc(17f,11f,23f,18f,-90f,180f,false,paint);c.drawLine(4f,21.5f,19f,21.5f,paint);c.drawLine(6f,7f,11f,7f,paint);c.drawLine(14f,7f,18f,7f,paint)}
                "fatFlame"->{val a=Path();a.moveTo(12f,3f);a.cubicTo(12f,8f,4f,12f,5f,17f);a.cubicTo(6f,24f,18f,23f,19f,16f);a.cubicTo(20f,11f,15f,8f,12f,3f);c.drawPath(a,paint);val b=Path();b.moveTo(13f,11f);b.cubicTo(9f,14f,9f,18f,13f,20f);c.drawPath(b,paint)}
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
            val textScale=resources.displayMetrics.scaledDensity
            val labelH=if(labels.isEmpty())0f else 14*textScale
            val left=if(fixedMax!=null)29*textScale else 0f
            val max=(fixedMax?:data.filterNotNull().maxOrNull()?:1.0).coerceAtLeast(1.0)
            val bottom=height-labelH-2*scale
            val top=8*textScale
            if(fixedMax!=null){
                pen.textSize=9.5f*textScale;pen.color=p.secondaryText;pen.textAlign=Paint.Align.RIGHT
                for(i in 0..4){val y=bottom-(bottom-top)*i/4; c.drawText("${i*25}%",left-3*scale,y+3.3f*textScale,pen);pen.color=p.divider;c.drawLine(left,y,width.toFloat(),y,pen);pen.color=p.secondaryText}
            }
            val step=(width-left)/data.size
            data.forEachIndexed{i,v->
                val x=left+i*step+step*.12f;val w=step*if(labels.isEmpty()).73f else .62f
                if(v!=null && v.isFinite() && v>0){
                    val y=bottom-(bottom-top)*(v/max).toFloat().coerceIn(0f,1f)
                    pen.color=if(i==data.lastIndex)p.accent else if(secondary||fixedMax!=null)violet else p.accent
                    if(FitTrackTheme.isDark(context as Activity)){
                        val isSelected=i==data.lastIndex
                        val colors=if(isSelected)intArrayOf(Color.rgb(156,221,255),Color.rgb(119,190,229)) else if(secondary||fixedMax!=null)intArrayOf(Color.rgb(181,170,237),Color.rgb(92,81,141)) else intArrayOf(Color.rgb(130,192,222),Color.rgb(67,119,164))
                        pen.shader=LinearGradient(0f,y,0f,bottom,colors,null,Shader.TileMode.CLAMP)
                    }else pen.alpha=if(i==data.lastIndex)255 else 165
                    if(y<bottom)c.drawRoundRect(x,y,x+w,bottom,1.35f*scale,1.35f*scale,pen);pen.shader=null;pen.alpha=255
                }
                labels.getOrNull(i)?.let{pen.textSize=9.2f*textScale;pen.color=p.secondaryText;pen.textAlign=Paint.Align.CENTER;c.drawText(it,x+w/2,height-2*scale,pen)}
            }
        }
    }
}
