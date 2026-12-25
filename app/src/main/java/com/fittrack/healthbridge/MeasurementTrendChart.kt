package com.fittrack.healthbridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Chronological real points only, rendered as a native line/area graph. */
internal class MeasurementTrendChart(
    context:Context,
    private val points:List<MeasurementPoint>,
    private val metric:String,
    private val palette:FitTrackTheme.Palette,
    private val formatValue:(Double)->String={measurementValue(metric,it)},
    private val categoryLabels:List<String> = emptyList(),
    private val chosen:(Int)->Unit
):View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val density=resources.displayMetrics.density
    private fun dp(n:Int)=n*density
    private var selected=-1
    private var xs=FloatArray(0)
    private var ys=FloatArray(0)
    private var downX=0f;private var downY=0f;private var moved=false
    private val touchSlop=android.view.ViewConfiguration.get(context).scaledTouchSlop
    private val dateFmt=DateTimeFormatter.ofPattern("d MMM",Locale.US)
    init {
        isClickable=true;isFocusable=true;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES
        updateDescription()
    }
    private fun updateDescription(){
        val point=points.getOrNull(selected)
        contentDescription=when{
            points.isEmpty()->"$metric chart. No recorded points"
            point==null->"$metric chart. No point selected. Tap a plotted point or use previous/next accessibility actions."
            else->"$metric chart. Selected point: ${formatValue(point.value)} · ${point.dateText}. Tap or use previous/next accessibility actions."
        }
    }
    fun selectPoint(index:Int){
        if(index !in points.indices)return
        selected=index;updateDescription();invalidate();chosen(index)
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        if(points.isEmpty()||width<dp(80)||height<dp(70))return
        val min=points.minOf{it.value};val max=points.maxOf{it.value}
        val padding=maxOf((max-min)*.12,abs(min)*.006,.1)
        val rawSpan=(max-min)+padding*2
        val unit=when {
            rawSpan<1->.2
            rawSpan<2.5->.5
            rawSpan<5->1.0
            rawSpan<10->2.0
            rawSpan<25->5.0
            rawSpan<50->10.0
            rawSpan<100->20.0
            else->ceil(rawSpan/5)
        }
        val categorical=categoryLabels.size>1
        val low=if(categorical)0.0 else (floor((min-padding)/unit)*unit).let{if(min>=0)it.coerceAtLeast(0.0) else it}
        val high=if(categorical)categoryLabels.lastIndex.toDouble() else maxOf(low+unit,ceil((max+padding)/unit)*unit)
        val steps=if(categorical)categoryLabels.lastIndex else ((high-low)/unit).toInt().coerceIn(2,7)
        val fontScale=resources.configuration.fontScale.coerceIn(1f,1.6f)
        val axisSize=dp(11)*fontScale
        paint.style=Paint.Style.FILL;paint.textSize=axisSize;paint.typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL);paint.textAlign=Paint.Align.RIGHT
        val tickLabels=if(categorical)categoryLabels.asReversed() else (0..steps).map{i->val v=high-(high-low)*i/steps;String.format(Locale.US,if(unit<1)"%.1f" else "%.0f",v)}
        val widestLabel=tickLabels.maxOf{paint.measureText(it)}
        val labelLimit=width*.36f
        if(widestLabel>labelLimit)paint.textSize=axisSize*labelLimit/widestLabel
        val left=dp(5)+tickLabels.maxOf{paint.measureText(it)}+dp(8)
        val right=(width-dp(1)).coerceAtLeast(left+dp(2))
        val top=maxOf(height*.034f,axisSize*.6f);val bottom=(height-maxOf(height*.132f,axisSize*1.6f)).coerceAtLeast(top+dp(2))
        val start=points.first().axis;val end=points.last().axis
        val insetStart=(left+dp(16)).coerceAtMost(right)
        val insetEnd=(right-dp(13)).coerceAtLeast(insetStart)
        xs=FloatArray(points.size){i->if(end-start<1e-9)(insetStart+insetEnd)/2 else insetStart+((points[i].axis-start)/(end-start)).toFloat()*(insetEnd-insetStart)}
        ys=FloatArray(points.size){i->bottom-((points[i].value-low)/(high-low)).toFloat()*(bottom-top)}
        val dash=DashPathEffect(floatArrayOf(dp(2),dp(3)),0f)
        paint.strokeWidth=dp(1)
        tickLabels.forEachIndexed{i,text->
            val y=top+(bottom-top)*i/steps;paint.color=palette.divider;paint.pathEffect=dash
            canvas.drawLine(left,y,right,y,paint);paint.pathEffect=null
            paint.color=palette.secondaryText;canvas.drawText(text,left-dp(4),y+axisSize*.33f,paint)
        }
        paint.textSize=axisSize
        val axisCapacity=((right-left)/(axisSize*3.2f)).toInt().coerceIn(2,7)
        val labelIndexes=if(points.size<=axisCapacity)points.indices.toList() else (0 until axisCapacity).map{it*points.lastIndex/(axisCapacity-1)}.distinct()
        labelIndexes.forEach{i->
            val x=xs[i];paint.color=palette.divider;paint.pathEffect=dash;canvas.drawLine(x,top,x,bottom,paint);paint.pathEffect=null
            val label=points[i].date.format(dateFmt);paint.color=palette.secondaryText;paint.textAlign=Paint.Align.CENTER
            canvas.drawText(label,x.coerceIn(paint.measureText(label)/2,width-paint.measureText(label)/2),bottom+axisSize*1.15f,paint)
        }
        paint.color=palette.divider;canvas.drawLine(left,bottom,right,bottom,paint);canvas.drawLine(left,top,left,bottom,paint)
        if(points.size>1){
            fun buildLine(closed:Boolean)=Path().apply{
                moveTo(xs[0],ys[0]);for(i in 1 until xs.size){
                    // Monotone smooth joins stay between real adjacent observations.
                    if(categorical){lineTo(xs[i],ys[i-1]);lineTo(xs[i],ys[i])}
                    else{val middle=(xs[i-1]+xs[i])/2;cubicTo(middle,ys[i-1],middle,ys[i],xs[i],ys[i])}
                }
                if(closed){lineTo(xs.last(),bottom);lineTo(xs.first(),bottom);close()}
            }
            if(!categorical&&min>=0){
            paint.shader=LinearGradient(0f,top,0f,bottom,
                Color.argb(78,Color.red(palette.accent),Color.green(palette.accent),Color.blue(palette.accent)),
                Color.argb(0,Color.red(palette.accent),Color.green(palette.accent),Color.blue(palette.accent)),Shader.TileMode.CLAMP)
            canvas.drawPath(buildLine(true),paint);paint.shader=null
            }
            paint.style=Paint.Style.STROKE;paint.strokeWidth=density*1.15f
            paint.strokeJoin=Paint.Join.ROUND;paint.strokeCap=Paint.Cap.ROUND;paint.color=palette.accent
            canvas.drawPath(buildLine(false),paint);paint.style=Paint.Style.FILL
        }
        for(i in points.indices){paint.color=palette.accent;canvas.drawCircle(xs[i],ys[i],dp(if(points.size>60)1 else 2),paint);if(points.size<=60){paint.color=palette.text;canvas.drawCircle(xs[i],ys[i],dp(1),paint)}}
        if(selected in points.indices){
            val x=xs[selected];val y=ys[selected]
            paint.color=palette.secondaryText;paint.pathEffect=dash;paint.strokeWidth=dp(1)
            canvas.drawLine(x,top,x,bottom,paint);paint.pathEffect=null
            paint.color=palette.surface;canvas.drawCircle(x,y,dp(6),paint)
            paint.style=Paint.Style.STROKE;paint.color=palette.accent;paint.strokeWidth=dp(2);canvas.drawCircle(x,y,dp(6),paint);paint.style=Paint.Style.FILL
            paint.color=palette.text;canvas.drawCircle(x,y,dp(3),paint)
            val point=points[selected];val tip=formatValue(point.value);val dateTip=point.dateText
            paint.textSize=dp(12)*fontScale;paint.textAlign=Paint.Align.LEFT
            val maxTextWidth=(width-dp(20)).coerceAtLeast(dp(20))
            val widest=maxOf(paint.measureText(tip),paint.measureText(dateTip))
            if(widest>maxTextWidth)paint.textSize*=maxTextWidth/widest
            val w=maxOf(paint.measureText(tip),paint.measureText(dateTip))+dp(14);val h=maxOf(dp(43),paint.textSize*3.2f)
            val x1=(x-w/2).coerceIn(2*density,(width-w-dp(2)).coerceAtLeast(dp(2)))
            val y1=(y-h-dp(18)).coerceAtLeast(0f)
            paint.color=palette.secondaryText;paint.strokeWidth=density*.5f;canvas.drawLine(x,y1+h,x,y-dp(5),paint)
            paint.color=palette.elevated;canvas.drawRoundRect(x1,y1,x1+w,y1+h,dp(5),dp(5),paint)
            paint.style=Paint.Style.STROKE;paint.color=palette.secondaryText;paint.strokeWidth=dp(1);canvas.drawRoundRect(x1,y1,x1+w,y1+h,dp(5),dp(5),paint);paint.style=Paint.Style.FILL
            paint.color=palette.text;canvas.drawText(tip,x1+dp(7),y1+h*.36f,paint)
            paint.color=palette.secondaryText;canvas.drawText(dateTip,x1+dp(7),y1+h*.77f,paint)
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        if(points.isEmpty())return false
        if(event.actionMasked==MotionEvent.ACTION_DOWN){downX=event.x;downY=event.y;moved=false;return true}
        if(event.actionMasked==MotionEvent.ACTION_MOVE){if(abs(event.x-downX)>touchSlop||abs(event.y-downY)>touchSlop)moved=true;return true}
        if(event.actionMasked==MotionEvent.ACTION_CANCEL){moved=true;return true}
        if(event.actionMasked==MotionEvent.ACTION_UP&&!moved&&xs.size==points.size){
            val index=points.indices.minByOrNull{i->val dx=xs[i]-event.x;val dy=ys[i]-event.y;dx*dx+dy*dy}
            // A scroll or tap on empty plot area must not select an unrelated point.
            val hitRadius=dp(30)
            if(index!=null&&abs(xs[index]-event.x)<=hitRadius&&abs(ys[index]-event.y)<=hitRadius)selectPoint(index)
            performClick();return true
        }
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
    private fun step(delta:Int):Boolean{
        val i=if(selected<0){if(delta>0)0 else points.lastIndex}else selected+delta
        if(i !in points.indices)return false;selectPoint(i);return true
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo){
        super.onInitializeAccessibilityNodeInfo(info)
        if(points.isNotEmpty()&&(selected<0||selected>0))info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        if(selected<points.lastIndex)info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }
    override fun performAccessibilityAction(action:Int,args:android.os.Bundle?):Boolean=when(action){
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD->step(-1)
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD->step(1)
        else->super.performAccessibilityAction(action,args)
    }
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean=when(keyCode){
        KeyEvent.KEYCODE_DPAD_LEFT->step(-1);KeyEvent.KEYCODE_DPAD_RIGHT->step(1)
        else->super.onKeyDown(keyCode,event)
    }
}
