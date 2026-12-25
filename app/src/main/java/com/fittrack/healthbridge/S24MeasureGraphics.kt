package com.fittrack.healthbridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Decorative saved-value arc, not a fabricated weight progress percentage. */
internal class S24SavedWeightArc(
    context:Context,private val palette:FitTrackTheme.Palette,private val present:Boolean
):View(context) {
    private val d=resources.displayMetrics.density
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
    init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onDraw(canvas:Canvas){
        // Circumscribed reference arc: at 1080px radius ≈354 and center ≈(532,700).
        // It scales with the view; the small offset follows font/layout-aware density.
        val radius=minOf(width*.369f,height*.603f)
        if(radius<=0)return
        val cx=width/2f-3*d;val cy=radius+6*d
        val r=RectF(cx-radius,cy-radius,cx+radius,cy+radius)
        val dark=Color.red(palette.background)<100
        paint.strokeWidth=10*d;paint.color=if(dark)0xff343943.toInt() else palette.divider;paint.shader=null
        if(dark&&present){
            // Only the unfilled right-hand tail is graphite; the opposite tail fades into the page.
            paint.shader=LinearGradient(cx,cy,cx,cy+radius*.5f,Color.rgb(68,73,85),Color.rgb(35,40,50),Shader.TileMode.CLAMP)
            canvas.drawArc(r,0f,30f,false,paint);paint.shader=null
        }else canvas.drawArc(r,150f,240f,false,paint)
        if(present){
            if(dark){
                // Native angular gradient; low-opacity first arc segment blends into graphite.
                val colors=intArrayOf(Color.rgb(194,174,247),Color.argb(39,116,166,210),Color.argb(220,118,193,237),
                    Color.rgb(126,206,250),Color.rgb(140,218,253),Color.rgb(142,220,253),Color.rgb(136,217,253),
                    Color.rgb(149,213,253),Color.rgb(165,191,252),Color.rgb(176,181,249),Color.rgb(184,170,244),
                    Color.rgb(191,170,244),Color.rgb(194,174,247))
                val stops=floatArrayOf(0f,.4167f,.4583f,.5f,.5417f,.625f,.6667f,.75f,.7917f,.8333f,.875f,.9167f,1f)
                paint.shader=android.graphics.SweepGradient(cx,cy,colors,stops)
                paint.strokeWidth=27*d;paint.alpha=5;canvas.drawArc(r,150f,210f,false,paint)
                paint.strokeWidth=21*d;paint.alpha=8;canvas.drawArc(r,150f,210f,false,paint)
                paint.strokeWidth=15*d;paint.alpha=13;canvas.drawArc(r,150f,210f,false,paint)
                paint.alpha=255;paint.strokeWidth=10*d
            }else paint.shader=LinearGradient(r.left,r.top,r.right,r.bottom,palette.accent,Color.rgb(126,109,178),Shader.TileMode.CLAMP)
            canvas.drawArc(r,150f,210f,false,paint);paint.shader=null
        }
    }
}

/** Original vector metric illustrations, sized like the S24 reference cards. */
internal class S24MetricIcon(context:Context,private val metric:String,private val tint:Int):View(context){
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=tint;style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND;strokeWidth=1.8f}
    init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onDraw(c:Canvas){
        super.onDraw(c);c.save()
        val scale=minOf(width,height)/24f;c.translate((width-scale*24)/2,(height-scale*24)/2);c.scale(scale,scale)
        when(metric){
            "Body fat"->{p.style=Paint.Style.FILL;listOf(5f to 8f,11f to 5f,17f to 9f,9f to 12f,15f to 15f,5f to 17f,20f to 16f,12f to 20f).forEach{(x,y)->c.drawCircle(x,y,1.55f,p)};p.style=Paint.Style.STROKE}
            "Muscle"->{val path=Path().apply{moveTo(3f,18f);lineTo(6f,10f);quadTo(8f,4f,12f,3f);quadTo(15f,2f,17f,4f);lineTo(17f,7f);lineTo(14f,9f);lineTo(12f,7f);lineTo(10f,12f);quadTo(17f,9f,21f,14f);quadTo(24f,20f,17f,21f);lineTo(5f,21f);quadTo(2f,21f,3f,18f)};c.drawPath(path,p)}
            "BMI"->{c.drawArc(3f,3f,21f,21f,180f,180f,false,p);c.drawRoundRect(3f,12f,21f,21f,4f,4f,p);c.drawLine(12f,12f,17f,7f,p);p.style=Paint.Style.FILL;c.drawCircle(12f,12f,1.6f,p);p.style=Paint.Style.STROKE}
            "Visceral fat index"->{c.drawCircle(12f,12f,9f,p);c.drawCircle(12f,12f,5.5f,p);p.style=Paint.Style.FILL;c.drawCircle(12f,12f,2f,p);p.style=Paint.Style.STROKE}
            "Subcutaneous fat"->{val path=Path().apply{moveTo(3f,8f);quadTo(12f,2f,21f,8f);moveTo(3f,13f);quadTo(12f,7f,21f,13f);moveTo(3f,18f);quadTo(12f,12f,21f,18f)};c.drawPath(path,p)}
            "Protein"->{c.drawLine(7f,7f,12f,12f,p);c.drawLine(12f,12f,19f,7f,p);c.drawLine(12f,12f,12f,19f,p);listOf(5.5f to 5.5f,19.5f to 5.5f,12f to 12f,12f to 19.5f).forEach{(x,y)->c.drawCircle(x,y,2.6f,p)}}
            "Bone mass"->{val path=Path().apply{moveTo(5f,9f);cubicTo(0f,8f,1f,2f,5f,3f);cubicTo(7f,0f,12f,3f,10f,7f);lineTo(17f,14f);cubicTo(21f,12f,24f,17f,21f,19f);cubicTo(22f,23f,16f,24f,15f,20f);lineTo(5f,9f);close()};c.drawPath(path,p)}
            "BMR"->{val path=Path().apply{moveTo(12f,2f);cubicTo(13f,8f,19f,9f,20f,15f);cubicTo(21f,24f,3f,24f,4f,15f);quadTo(4f,11f,8f,8f);quadTo(8f,12f,11f,13f);quadTo(14f,9f,12f,2f);close()};c.drawPath(path,p)}
            "Body age"->{c.drawCircle(12f,12f,9f,p);c.drawLine(12f,6f,12f,12f,p);c.drawLine(12f,12f,16f,15f,p)}
            else->{val path=Path().apply{moveTo(12f,2f);cubicTo(9f,6f,4f,12f,4f,16f);cubicTo(4f,24f,20f,24f,20f,16f);cubicTo(20f,12f,15f,6f,12f,2f)};c.drawPath(path,p)}
        }
        c.restore()
    }
}

/** Actual daily values only. Missing days show a blank marker, never a fabricated zero bar. */
internal class S24ActivityBars(
    context:Context,private val values:List<Pair<LocalDate,Double?>>,
    private val palette:FitTrackTheme.Palette,private val sleep:Boolean,
    selected:LocalDate,private val chosen:(LocalDate)->Unit
):View(context){
    private val d=resources.displayMetrics.density
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private var selectedDate=selected
    private var left=0f;private var right=0f
    private var barLeft=0f;private var barRight=0f
    private val dayFmt=DateTimeFormatter.ofPattern("EEE",Locale.US)
    private val dateFmt=DateTimeFormatter.ofPattern("MMM d",Locale.US)
    init{isClickable=true;isFocusable=true;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES;describe()}
    private fun duration(v:Double):String=if(sleep){val m=Math.round(v*60);String.format(Locale.US,"%dh %02dm",m/60,m%60)}else "${Math.round(v)} min"
    private fun describe(){contentDescription=(if(sleep)"Recorded sleep durations. " else "Weekly recorded minutes. ")+values.joinToString{(date,v)->"$date: "+(v?.let(::duration)?:"Not recorded")}+". Selected $selectedDate."}
    fun selectDate(date:LocalDate){if(values.none{it.first==date})return;selectedDate=date;describe();invalidate();chosen(date)}
    override fun onDraw(c:Canvas){
        super.onDraw(c);if(values.isEmpty())return
        val vals=values.mapNotNull{it.second}
        val low=if(sleep)minOf(5.0,floor(vals.minOrNull()?:5.0)) else 0.0
        val high=if(sleep)maxOf(9.0,ceil(vals.maxOrNull()?:9.0)) else maxOf(60.0,ceil((vals.maxOrNull()?:0.0)/15)*15.0)
        left=(if(sleep)35 else 42)*d;right=width-3*d
        val fontScale=resources.configuration.fontScale.coerceIn(1f,1.6f)
        val axisSize=10.5f*d*fontScale
        val valueSize=9.5f*d*fontScale
        val top=maxOf(if(sleep)5*d else 8*d,axisSize*.65f)
        val bottom=height-(if(sleep)axisSize*2.7f else axisSize*1.55f)
        if(bottom<=top||right<=left)return
        val dark=Color.red(palette.background)<100
        val axisText=if(dark)Color.rgb(218,222,229) else palette.secondaryText
        p.pathEffect=android.graphics.DashPathEffect(floatArrayOf(3*d,3*d),0f);p.strokeWidth=d*.6f;p.textSize=axisSize
        val steps=4
        for(i in 0..steps){val y=bottom-(bottom-top)*i/steps;p.color=palette.divider;c.drawLine(left,y,right,y,p)
            p.pathEffect=null;p.color=axisText;p.textAlign=Paint.Align.RIGHT
            val tick=low+(high-low)*i/steps
            c.drawText((if(sleep)"%.0fh".format(Locale.US,tick) else "%.0f".format(Locale.US,tick)),left-(if(sleep||dark)7 else 4)*d,y+axisSize*.33f,p)
            p.pathEffect=android.graphics.DashPathEffect(floatArrayOf(3*d,3*d),0f)
        }
        p.pathEffect=null
        // A small inner inset matches the reference bar centers while preserving scale and tap selection.
        barLeft=left+(if(sleep)4*d else 0f);barRight=right-(if(sleep)1.5f*d else 0f)
        val step=(barRight-barLeft)/values.size
        val bar=step*(if(sleep).72f else .68f)
        val selectedIndex=values.indexOfFirst{it.first==selectedDate}
        val labelEvery=maxOf(if(values.size>7)5 else 1,ceil(axisSize*3.2f/step).toInt())
        val violet=if(dark){if(sleep)Color.rgb(127,118,179) else Color.rgb(113,110,154)} else Color.rgb(130,111,184)
        values.forEachIndexed{i,(date,value)->
            val x=barLeft+step*(i+.5f)
            val active=date==selectedDate
            val color=if(active){if(dark){if(sleep)Color.rgb(144,215,254) else Color.rgb(144,224,255)}else palette.accent}else violet
            if(value!=null){
                val y=bottom-((value-low)/(high-low)).toFloat().coerceIn(0f,1f)*(bottom-top)
                // Independently sampled top/bottom colors preserve the navy/violet contrast and cyan saturation.
                val end=if(!dark)blend(color,palette.surface,.38f) else if(active){
                    if(sleep)Color.rgb(87,170,238) else Color.rgb(92,175,226)
                }else if(sleep)Color.rgb(74,70,109) else Color.rgb(81,81,110)
                p.shader=LinearGradient(x,y,x,bottom,color,end,Shader.TileMode.CLAMP)
                val rect=RectF(x-bar/2,y.coerceAtMost(bottom-d),x+bar/2,bottom)
                val shape=Path().apply{addRoundRect(rect,floatArrayOf(3*d,3*d,3*d,3*d,0f,0f,0f,0f),Path.Direction.CW)}
                c.drawPath(shape,p);p.shader=null
                p.color=blend(color,palette.text,.18f);p.strokeWidth=.45f*d;p.style=Paint.Style.STROKE
                c.drawPath(shape,p);p.style=Paint.Style.FILL
                if(sleep&&values.size<=7){
                    p.color=palette.text;p.textAlign=Paint.Align.CENTER;p.textSize=valueSize
                    if(active||p.measureText(duration(value))<=step-d)c.drawText(duration(value),x,(y-4*d).coerceAtLeast(valueSize),p)
                }
            }else{p.color=palette.secondaryText;p.strokeWidth=d;c.drawLine(x-2*d,bottom-1*d,x+2*d,bottom-1*d,p)}
            if(i==selectedIndex || (i%labelEvery==0 && (labelEvery==1||kotlin.math.abs(i-selectedIndex)>=labelEvery)) || (i==values.lastIndex&&kotlin.math.abs(i-selectedIndex)>=labelEvery)){
                p.color=if(date==selectedDate)palette.accent else axisText;p.textAlign=Paint.Align.CENTER;p.textSize=axisSize
                c.drawText(date.format(dayFmt),x,bottom+axisSize*1.15f,p)
                if(sleep&&values.size<=7)c.drawText(date.format(dateFmt),x,bottom+axisSize*2.25f,p)
            }
        }
        p.textAlign=Paint.Align.LEFT
    }
    private fun blend(a:Int,b:Int,f:Float)=Color.rgb((Color.red(a)*(1-f)+Color.red(b)*f).toInt(),(Color.green(a)*(1-f)+Color.green(b)*f).toInt(),(Color.blue(a)*(1-f)+Color.blue(b)*f).toInt())
    override fun onTouchEvent(e:MotionEvent):Boolean{
        if(e.actionMasked==MotionEvent.ACTION_DOWN)return true
        if(e.actionMasked==MotionEvent.ACTION_UP&&barRight>barLeft){val i=((e.x-barLeft)/(barRight-barLeft)*values.size).toInt().coerceIn(values.indices);selectDate(values[i].first);performClick();return true}
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
    private fun step(delta:Int):Boolean{val i=values.indexOfFirst{it.first==selectedDate}+delta;if(i !in values.indices)return false;selectDate(values[i].first);return true}
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo){super.onInitializeAccessibilityNodeInfo(info);info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)}
    override fun performAccessibilityAction(action:Int,args:android.os.Bundle?):Boolean=when(action){AccessibilityNodeInfo.ACTION_SCROLL_FORWARD->step(1);AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD->step(-1);else->super.performAccessibilityAction(action,args)}
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean=when(keyCode){KeyEvent.KEYCODE_DPAD_LEFT->step(-1);KeyEvent.KEYCODE_DPAD_RIGHT->step(1);else->super.onKeyDown(keyCode,event)}
}

/** Screen-specific simple line glyphs for reference forms. */
internal class S24MeasureGlyph(context:Context,private val name:String,tint:Int):View(context){
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=tint;style=Paint.Style.STROKE;strokeWidth=1.8f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}
    init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onDraw(c:Canvas){
        super.onDraw(c);c.save()
        val s=minOf(width,height)/24f;c.translate((width-s*24)/2,(height-s*24)/2);c.scale(s,s)
        fun line(x:Float,y:Float,x2:Float,y2:Float)=c.drawLine(x,y,x2,y2,p)
        when(name){
            "bottle"->{c.drawRoundRect(7f,7f,17f,22f,2f,2f,p);c.drawRoundRect(9f,2f,15f,7f,1f,1f,p);line(8f,10f,16f,10f)}
            "arrow"->{line(3f,12f,21f,12f);line(14f,5f,21f,12f);line(14f,19f,21f,12f)}
            "down"->{line(5f,9f,12f,16f);line(12f,16f,19f,9f)}
            "scale"->{c.drawRoundRect(3f,3f,21f,21f,4f,4f,p);c.drawRoundRect(9f,5f,15f,9f,2f,2f,p);line(12f,6f,12f,7f)}
            "checkring"->{c.drawCircle(12f,12f,9f,p);line(7f,12f,10.5f,15.5f);line(10.5f,15.5f,17f,8f)}
            "dumbbell"->{c.drawRoundRect(2f,8f,5f,16f,1f,1f,p);c.drawRoundRect(5f,5f,8f,19f,1f,1f,p);c.drawRoundRect(16f,5f,19f,19f,1f,1f,p);c.drawRoundRect(19f,8f,22f,16f,1f,1f,p);line(8f,11f,16f,11f);line(8f,13f,16f,13f)}
            "clock"->{c.drawCircle(12f,12f,9f,p);line(12f,6f,12f,12f);line(12f,12f,16f,14f)}
            "layers"->{val a=Path().apply{moveTo(3f,8f);lineTo(12f,3f);lineTo(21f,8f);lineTo(12f,13f);close()};c.drawPath(a,p);val b=Path().apply{moveTo(3f,13f);lineTo(12f,18f);lineTo(21f,13f)};c.drawPath(b,p)}
        }
        c.restore()
    }
}

/** Native corner illumination on dark measurement tiles; clip to the reference rounded silhouette. */
internal class S24MetricCornerDrawable(
    private val radius:Float,private val stroke:Float,private val border:Int,private val accent:Int
):android.graphics.drawable.Drawable(){
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas:Canvas){
        val r=RectF(bounds);if(r.width()<=0f||r.height()<=0f)return
        val clip=Path().apply{addRoundRect(r,radius,radius,Path.Direction.CW)}
        canvas.save();canvas.clipPath(clip)
        p.style=Paint.Style.FILL;p.shader=LinearGradient(r.left,r.top,r.right,r.bottom,
            intArrayOf(0xff151920.toInt(),0xff191e26.toInt(),0xff202935.toInt()),floatArrayOf(0f,.72f,1f),Shader.TileMode.CLAMP)
        canvas.drawRect(r,p);p.shader=null
        val corner=Path().apply{
            moveTo(r.right,r.top+r.height()*.33f)
            cubicTo(r.right-r.width()*.11f,r.top+r.height()*.90f,r.left+r.width()*.72f,r.bottom,r.left+r.width()*.45f,r.bottom)
            lineTo(r.right,r.bottom);close()
        }
        p.shader=LinearGradient(r.left+r.width()*.45f,r.top,r.right,r.bottom,
            intArrayOf(Color.TRANSPARENT,accent),null,Shader.TileMode.CLAMP)
        canvas.drawPath(corner,p);p.shader=null
        canvas.restore()
        p.color=border;p.style=Paint.Style.STROKE;p.strokeWidth=stroke
        val outline=RectF(r).apply{inset(stroke/2,stroke/2)}
        canvas.drawRoundRect(outline,radius,radius,p);p.style=Paint.Style.FILL
    }
    override fun setAlpha(alpha:Int){p.alpha=alpha;invalidateSelf()}
    override fun setColorFilter(filter:android.graphics.ColorFilter?){p.colorFilter=filter;invalidateSelf()}
    @Suppress("DEPRECATION") override fun getOpacity():Int=android.graphics.PixelFormat.TRANSLUCENT
}
