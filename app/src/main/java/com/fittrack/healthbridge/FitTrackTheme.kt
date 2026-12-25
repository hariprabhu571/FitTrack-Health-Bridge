package com.fittrack.healthbridge

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * FitTrack premium design foundation.
 * Layered graphite surfaces and ice-blue accents create consistent visual hierarchy.
 * Green/red are only semantic statuses, never decorative backgrounds.
 */
object FitTrackTheme {
    private const val PREFS = "fittrack_appearance"
    private const val MODE = "theme_mode"
    const val SYSTEM = "system"
    const val DARK = "dark"
    const val LIGHT = "light"

    data class Palette(
        val background: Int, val surface: Int, val elevated: Int,
        val text: Int, val secondaryText: Int, val divider: Int,
        val accent: Int, val success: Int, val missed: Int
    )

    fun setMode(activity: Activity, mode: String) {
        require(mode in setOf(SYSTEM, DARK, LIGHT))
        activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).edit()
            .putString(MODE, mode).apply()
    }

    fun mode(activity: Activity): String =
        activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
            .getString(MODE, SYSTEM) ?: SYSTEM

    fun isDark(activity: Activity): Boolean = when (mode(activity)) {
        DARK -> true
        LIGHT -> false
        else -> activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(activity: Activity): Palette = if (isDark(activity)) Palette(
        background = Color.rgb(8, 9, 12),
        surface = Color.rgb(14, 17, 22),
        elevated = Color.rgb(26, 36, 48),
        text = Color.rgb(249, 250, 255),
        secondaryText = Color.rgb(170, 181, 198),
        divider = Color.rgb(44, 50, 60),
        accent = Color.rgb(156, 221, 255),
        success = Color.rgb(153, 238, 181),
        missed = Color.rgb(251, 150, 163)
    ) else Palette(
        background = Color.rgb(246, 249, 252),
        surface = Color.rgb(255, 255, 255),
        elevated = Color.rgb(232, 240, 248),
        text = Color.rgb(18, 29, 41),
        secondaryText = Color.rgb(77, 93, 111),
        divider = Color.rgb(196, 208, 221),
        accent = Color.rgb(38, 86, 124),
        success = Color.rgb(23, 111, 68),
        missed = Color.rgb(167, 58, 75)
    )

    /** The curved ribbon is drawn natively, not as a flattened reference image. */
    fun pageBackground(palette: Palette): Drawable = CurvedSurface(palette,0f,0f,true,false)
    fun card(palette: Palette, radiusDp: Float, density: Float): Drawable =
        CurvedSurface(palette,radiusDp*density,density.coerceAtLeast(1f)*.7f,false,false)
    fun accentCard(palette: Palette, radiusDp: Float, density: Float, violet:Boolean=false): Drawable =
        CurvedSurface(palette,radiusDp*density,density.coerceAtLeast(1f)*.7f,false,violet)

    private class CurvedSurface(
        val p:Palette, val radius:Float, val stroke:Float, val page:Boolean,val violet:Boolean
    ):Drawable(){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape=Path()
        private val ribbon=Path()
        private val dark=Color.red(p.background)<100
        override fun draw(canvas:Canvas){
            val w=bounds.width().toFloat();val h=bounds.height().toFloat()
            if(w<=0f||h<=0f)return
            canvas.save()
            canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
            val rect=RectF(stroke/2,stroke/2,w-stroke/2,h-stroke/2)
            shape.reset();shape.addRoundRect(rect,radius,radius,Path.Direction.CW);canvas.clipPath(shape)
            ink.style=Paint.Style.FILL
            val top=if(page) p.background else if(dark) Color.rgb(22,26,32) else p.surface
            val bottom=if(page) p.background else if(dark) Color.rgb(8,10,13) else Color.rgb(240,245,250)
            ink.shader=LinearGradient(0f,0f,w*.92f,h,top,bottom,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,w,h,ink);ink.shader=null
            // A restrained blue/violet curved surface catches light like the approved panels.
            ribbon.reset()
            if(page){
                ribbon.moveTo(w*.68f,0f)
                ribbon.cubicTo(w*.52f,h*.12f,w*.23f,h*.15f,0f,h*.22f)
                ribbon.lineTo(0f,h*.49f)
                ribbon.cubicTo(w*.40f,h*.41f,w*.75f,h*.44f,w,h*.27f)
                ribbon.lineTo(w,0f);ribbon.close()
            }else{
                ribbon.moveTo(w,h*.12f)
                ribbon.cubicTo(w*.81f,h*.75f,w*.65f,h*.90f,w*.40f,h)
                ribbon.lineTo(w,h);ribbon.close()
            }
            val tint=if(violet)Color.rgb(154,138,218) else Color.rgb(111,193,237)
            val topRibbon=if(dark)Color.argb(if(page)24 else 9,Color.red(tint),Color.green(tint),Color.blue(tint))
                else Color.argb(if(page)16 else 12,Color.red(p.accent),Color.green(p.accent),Color.blue(p.accent))
            val endRibbon=if(dark)Color.argb(if(page)3 else 18,Color.red(tint),Color.green(tint),Color.blue(tint))
                else Color.argb(5,Color.red(p.accent),Color.green(p.accent),Color.blue(p.accent))
            ink.shader=LinearGradient(0f,0f,w,h,topRibbon,endRibbon,Shader.TileMode.CLAMP)
            canvas.drawPath(ribbon,ink);ink.shader=null
            canvas.restore()
            if(stroke>0f){
                canvas.save();canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
                ink.style=Paint.Style.STROKE;ink.strokeWidth=stroke;ink.color=p.divider
                canvas.drawRoundRect(rect,radius,radius,ink);ink.style=Paint.Style.FILL;canvas.restore()
            }
        }
        override fun setAlpha(alpha:Int){ink.alpha=alpha;invalidateSelf()}
        override fun setColorFilter(colorFilter:ColorFilter?){ink.colorFilter=colorFilter;invalidateSelf()}
        @Deprecated("Deprecated in Java")
        override fun getOpacity():Int=PixelFormat.TRANSLUCENT
    }

    fun fadeIn(view: View, durationMs: Long = 220L) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { view.alpha = 1f; view.translationY=0f;return }
        view.animate().cancel()
        view.alpha = .88f
        view.translationY = 6f * view.resources.displayMetrics.density
        view.animate().alpha(1f).translationY(0f).setDuration(durationMs)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    fun text(view: TextView, palette: Palette, secondary: Boolean = false) {
        view.setTextColor(if (secondary) palette.secondaryText else palette.text)
    }
}
