package com.fittrack.healthbridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Draw and select real observations in chronological position, with no generated values. */
internal class MeasurementTrendChart(
    context:Context,
    private val points:List<MeasurementPoint>,
    private val metric:String,
    private val palette:FitTrackTheme.Palette,
    private val chosen:(Int)->Unit
):View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val density=resources.displayMetrics.density
    private fun dp(n:Int)=n*density
    private var selected=points.lastIndex
    private var xs=FloatArray(0)
    private var ys=FloatArray(0)
    private val dateFmt=DateTimeFormatter.ofPattern("d MMM",Locale.US)
    init {
        isClickable=true
        isFocusable=true
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES
        updateDescription()
    }
    private fun updateDescription(){
        val point=points.getOrNull(selected)
        contentDescription=if(point==null)"No recorded points"
        else "$metric chart. Selected ${measurementValue(metric,point.value)}, ${point.dateText}. Use previous or next point for accessible selection."
    }
    fun selectPoint(index:Int){
        if(index !in points.indices)return
        selected=index
        updateDescription()
        invalidate()
        chosen(index)
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        if(points.isEmpty()||width<dp(80)||height<dp(70))return
        val minValue=points.minOf{it.value}
        val maxValue=points.maxOf{it.value}
        val gap=maxOf((maxValue-minValue)*.12,abs(minValue)*.015,.1)
        val low=(minValue-gap).coerceAtLeast(0.0)
        val high=maxValue+gap
        paint.style=Paint.Style.FILL
        paint.textSize=dp(10)
        val tickLabels=(0..2).map { i->
            val v=high-(high-low)*i/2
            val digits=if(metric in listOf("Weight","Manual weight"))2 else if(metric in listOf("BMR","Body age","Visceral fat index"))0 else 1
            String.format(Locale.US,"%.${digits}f",v)
        }
        val left=dp(7)+tickLabels.maxOf{paint.measureText(it)}+dp(9)
        val right=(width-dp(9)).coerceAtLeast(left+dp(2))
        val top=dp(12)
        val bottom=(height-dp(24)).coerceAtLeast(top+dp(2))
        val start=points.first().axis
        val end=points.last().axis
        xs=FloatArray(points.size){i->
            if(end-start<1e-9)(left+right)/2 else left+((points[i].axis-start)/(end-start)).toFloat()*(right-left)
        }
        ys=FloatArray(points.size){i->bottom-((points[i].value-low)/(high-low)).toFloat()*(bottom-top)}
        paint.strokeWidth=dp(1)
        tickLabels.forEachIndexed{i,text->
            val y=top+(bottom-top)*i/2
            paint.color=palette.divider
            canvas.drawLine(left,y,right,y,paint)
            paint.color=palette.secondaryText
            canvas.drawText(text,dp(3),y+dp(3),paint)
        }
        paint.color=palette.secondaryText
        val first=points.first().date.format(dateFmt)
        val last=points.last().date.format(dateFmt)
        canvas.drawText(first,left,bottom+dp(17),paint)
        if(first!=last)canvas.drawText(last,right-paint.measureText(last),bottom+dp(17),paint)
        if(points.size>1){
            val line=Path().apply{
                moveTo(xs[0],ys[0]);for(i in 1 until xs.size)lineTo(xs[i],ys[i])
            }
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=dp(2)
            paint.strokeJoin=Paint.Join.ROUND
            paint.strokeCap=Paint.Cap.ROUND
            paint.color=palette.accent
            canvas.drawPath(line,paint)
            paint.style=Paint.Style.FILL
        }
        paint.color=palette.accent
        for(i in points.indices)canvas.drawCircle(xs[i],ys[i],dp(if(points.size>60)2 else 3),paint)
        if(selected in points.indices){
            val x=xs[selected];val y=ys[selected]
            paint.color=palette.secondaryText
            paint.strokeWidth=dp(1)
            canvas.drawLine(x,top,x,bottom,paint)
            paint.color=palette.surface
            canvas.drawCircle(x,y,dp(6),paint)
            paint.color=palette.accent
            canvas.drawCircle(x,y,dp(4),paint)
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        if(points.isEmpty())return false
        if(event.actionMasked==MotionEvent.ACTION_DOWN)return true
        if(event.actionMasked==MotionEvent.ACTION_UP&&xs.size==points.size){
            // Pick closest plotted observation, including different same-day values.
            val index=points.indices.minByOrNull{i->
                val dx=xs[i]-event.x;val dy=ys[i]-event.y
                dx*dx+dy*dy
            }
            if(index!=null)selectPoint(index)
            performClick()
            return true
        }
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
}
