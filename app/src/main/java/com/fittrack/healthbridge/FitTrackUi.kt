package com.fittrack.healthbridge

import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/** Native, theme-aware vector components for the approved FitTrack design. */
object FitTrackUi {
    fun dp(activity: Activity, n: Int): Int = (activity.resources.displayMetrics.density * n + .5f).toInt()
    fun round(activity: Activity, color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(activity, radius).toFloat()
        stroke?.let { setStroke(dp(activity, 1).coerceAtLeast(1), it) }
    }
    fun ripple(activity: Activity, fill: Int, radius: Int = 12, stroke: Int? = null): RippleDrawable {
        val p = FitTrackTheme.palette(activity)
        return RippleDrawable(ColorStateList.valueOf((p.accent and 0x00FFFFFF) or 0x26000000),
            round(activity,fill,radius,stroke),round(activity,android.graphics.Color.WHITE,radius))
    }
    fun label(activity: Activity, text: String, size: Float, muted: Boolean = false, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(if(muted) FitTrackTheme.palette(activity).secondaryText else FitTrackTheme.palette(activity).text)
        typeface = Typeface.create(if(bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        setLineSpacing(0f,1.08f)
    }
    fun icon(activity: Activity, name: String, color: Int = FitTrackTheme.palette(activity).text) = IconView(activity,name,color)
    fun iconButton(activity: Activity, name: String, description: String, action: () -> Unit): FrameLayout =
        FrameLayout(activity).apply {
            background = ripple(activity,android.graphics.Color.TRANSPARENT,24)
            contentDescription = description
            isFocusable = true
            isClickable = true
            minimumWidth=dp(activity,48);minimumHeight=dp(activity,48)
            addView(icon(activity,name),FrameLayout.LayoutParams(dp(activity,25),dp(activity,25),Gravity.CENTER))
            setOnClickListener { action() }
        }

    class IconView(activity: Activity, private val name:String, private val tint:Int) : View(activity) {
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=tint;strokeWidth=1.65f;style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
        init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas:Canvas) {
            super.onDraw(canvas)
            val s=min(width,height)/24f
            if(s<=0f)return
            canvas.save();canvas.translate((width-24f*s)/2,(height-24f*s)/2);canvas.scale(s,s)
            fun line(x1:Float,y1:Float,x2:Float,y2:Float)=canvas.drawLine(x1,y1,x2,y2,pen)
            fun path(vararg coords:Float){ val p=Path();p.moveTo(coords[0],coords[1]);for(i in 2 until coords.size step 2)p.lineTo(coords[i],coords[i+1]);canvas.drawPath(p,pen) }
            fun rect(l:Float,t:Float,r:Float,b:Float,rad:Float=2f)=canvas.drawRoundRect(l,t,r,b,rad,rad,pen)
            fun circle(x:Float,y:Float,r:Float)=canvas.drawCircle(x,y,r,pen)
            when(name) {
                "home" -> {path(3f,10f,12f,3f,21f,10f,21f,21f,15f,21f,15f,15f,9f,15f,9f,21f,3f,21f,3f,10f)}
                "measure" -> {rect(3f,3f,21f,21f,4f);canvas.drawArc(7f,6f,17f,15f,190f,160f,false,pen);line(12f,10f,14f,7.5f)}
                "timeline" -> {rect(4f,5f,20f,21f);line(8f,3f,8f,7f);line(16f,3f,16f,7f);line(4f,10f,20f,10f);line(8f,14f,16f,14f);line(8f,17f,14f,17f)}
                "analytics" -> {line(4f,21f,21f,21f);line(4f,16f,4f,21f);line(9f,12f,9f,21f);line(14f,7f,14f,21f);line(19f,3f,19f,21f)}
                "profile" -> {circle(12f,7f,3.5f);canvas.drawArc(4f,12f,20f,25f,190f,160f,false,pen)}
                "plus" -> {line(12f,5f,12f,19f);line(5f,12f,19f,12f)}
                "close" -> {line(6f,6f,18f,18f);line(18f,6f,6f,18f)}
                "bell" -> {path(4f,18f,6f,15f,6f,10f);canvas.drawArc(6f,4f,18f,16f,180f,180f,false,pen);path(18f,10f,18f,15f,20f,18f,4f,18f);canvas.drawArc(9f,18f,15f,23f,0f,180f,false,pen)}
                "pulse" -> {path(2f,12f,6f,12f,9f,5f,13f,20f,16f,10f,19f,12f,22f,12f)}
                "steps" -> {canvas.drawOval(4f,3f,10f,12f,pen);canvas.drawOval(4.5f,14f,9.5f,18f,pen);canvas.drawOval(14f,7f,20f,16f,pen);canvas.drawOval(14.5f,18f,19.5f,22f,pen)}
                "nutrition" -> {circle(16.5f,7.5f,3.5f);line(16.5f,11f,16.5f,22f);path(3f,3f,3f,10f,9f,10f,9f,3f);line(6f,3f,6f,22f)}
                "protein" -> {path(7f,8f,17f,8f,17f,16f,7f,16f,7f,8f);rect(3f,6f,7f,18f,1f);rect(17f,6f,21f,18f,1f)}
                "sleep" -> {val p=Path();p.moveTo(18f,3f);p.cubicTo(5f,1f,1f,16f,10f,20f);p.cubicTo(15f,23f,21f,19f,22f,13f);p.cubicTo(12f,17f,8f,8f,18f,3f);canvas.drawPath(p,pen)}
                "water" -> {val p=Path();p.moveTo(12f,3f);p.cubicTo(9f,8f,5f,11f,5f,15f);p.cubicTo(5f,24f,19f,24f,19f,15f);p.cubicTo(19f,11f,15f,8f,12f,3f);canvas.drawPath(p,pen)}
                "check" -> path(5f,12f,10f,17f,19f,7f)
                "chevron" -> path(9f,5f,16f,12f,9f,19f)
                "back" -> path(15f,5f,8f,12f,15f,19f)
                "edit" -> {path(3f,21f,4f,16f,17f,3f,21f,7f,8f,20f,3f,21f);line(14f,6f,18f,10f)}
                "goal" -> {circle(12f,12f,9f);circle(12f,12f,5f);circle(12f,12f,1f)}
                "sync" -> {canvas.drawArc(4f,4f,20f,20f,200f,150f,false,pen);path(20f,3f,20f,9f,14f,9f);canvas.drawArc(4f,4f,20f,20f,20f,150f,false,pen);path(4f,21f,4f,15f,10f,15f)}
                "settings" -> {circle(12f,12f,8f);circle(12f,12f,3f);for(i in 0..7){val a=i*Math.PI/4;line((12+8*kotlin.math.cos(a)).toFloat(),(12+8*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat())}}
                "export" -> {path(5f,13f,5f,21f,19f,21f,19f,13f);line(12f,3f,12f,16f);path(7f,8f,12f,3f,17f,8f)}
                "body" -> {circle(12f,4f,2.5f);path(3f,10f,8f,8f,16f,8f,21f,10f);path(8f,8f,9f,15f,7f,22f);path(16f,8f,15f,15f,17f,22f)}
                "tape" -> {rect(3f,7f,21f,17f);for(i in 6..18 step 3)line(i.toFloat(),7f,i.toFloat(),if(i%2==0)12f else 10f)}
                "report" -> {rect(5f,3f,19f,21f);line(8f,8f,16f,8f);line(8f,12f,16f,12f);line(8f,16f,14f,16f)}
                "insight" -> {path(12f,2f,14f,9f,21f,12f,14f,15f,12f,22f,10f,15f,3f,12f,10f,9f,12f,2f)}
                else -> {circle(12f,12f,9f);line(12f,10f,12f,17f);circle(12f,7f,.6f)}
            }
            canvas.restore()
        }
    }

    /** Progress only; a neutral ring is used when no recorded routine is available. */
    class Ring(activity: Activity, val score: Int?) : View(activity) {
        private val p=FitTrackTheme.palette(activity)
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND }
        private var fraction=if(ValueAnimator.areAnimatorsEnabled()) 0f else (score?:0)/100f
        private var motion:ValueAnimator?=null
        init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onAttachedToWindow() { super.onAttachedToWindow();motion?.cancel();if(score!=null && ValueAnimator.areAnimatorsEnabled())motion=ValueAnimator.ofFloat(fraction,(score/100f).coerceIn(0f,1f)).apply{duration=320;addUpdateListener{fraction=it.animatedValue as Float;invalidate()};start()} else fraction=((score?:0)/100f).coerceIn(0f,1f) }
        override fun onDetachedFromWindow(){motion?.cancel();motion=null;super.onDetachedFromWindow()}
        override fun onDraw(c:Canvas) {
            val size=min(width,height).toFloat(); paint.strokeWidth=size*.062f
            val pad=paint.strokeWidth*.8f+size*.045f
            val bounds=RectF((width-size)/2+pad,(height-size)/2+pad,(width+size)/2-pad,(height+size)/2-pad)
            paint.color=p.divider;c.drawOval(bounds,paint)
            if(score!=null && fraction>0f){
                paint.color=p.accent
                if(FitTrackTheme.isDark(context as Activity))paint.shader=android.graphics.LinearGradient(bounds.left,bounds.top,bounds.right,bounds.bottom,
                    intArrayOf(p.accent,android.graphics.Color.rgb(185,170,239)),null,android.graphics.Shader.TileMode.CLAMP)
                c.drawArc(bounds,-90f,360f*fraction.coerceIn(0f,1f),false,paint)
                paint.shader=null
            }
        }
    }
}
