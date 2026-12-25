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
    fun pageBackground(palette: Palette,style:String="default"): Drawable = CurvedSurface(palette,0f,0f,true,false,false,style)
    fun card(palette: Palette, radiusDp: Float, density: Float): Drawable =
        CurvedSurface(palette,radiusDp*density,density.coerceAtLeast(1f)*.7f,false,false,false,"default")
    fun accentCard(palette: Palette, radiusDp: Float, density: Float, violet:Boolean=false): Drawable =
        CurvedSurface(palette,radiusDp*density,density.coerceAtLeast(1f)*.7f,false,violet,true,"default")

    private class CurvedSurface(
        val p:Palette, val radius:Float, val stroke:Float, val page:Boolean,val violet:Boolean,val accentCard:Boolean,val pageStyle:String
    ):Drawable(){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape=Path()
        private val ribbon=Path()
        private val dark=Color.red(p.background)<100
        private var drawableAlpha=255
        override fun draw(canvas:Canvas){
            val w=bounds.width().toFloat();val h=bounds.height().toFloat()
            if(w<=0f||h<=0f)return
            // Paint is reused between frames; reset opacity after translucent decorative strokes.
            ink.color=Color.WHITE;ink.alpha=255;ink.shader=null;ink.style=Paint.Style.FILL
            val alphaLayer=if(drawableAlpha<255)canvas.saveLayerAlpha(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),bounds.bottom.toFloat(),drawableAlpha) else -1
            canvas.save()
            canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
            val rect=RectF(stroke/2,stroke/2,w-stroke/2,h-stroke/2)
            shape.reset();shape.addRoundRect(rect,radius,radius,Path.Direction.CW);canvas.clipPath(shape)
            ink.style=Paint.Style.FILL
            val top=if(page) {if(dark)Color.rgb(4,5,8) else p.background} else if(dark) Color.rgb(18,22,27) else p.surface
            val bottom=if(page) p.background else if(dark) Color.rgb(7,10,14) else Color.rgb(240,245,250)
            ink.shader=LinearGradient(0f,0f,w*.92f,h,top,bottom,Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,w,h,ink);ink.shader=null
            // A restrained blue/violet curved surface catches light like the approved panels.
            ribbon.reset()
            if(page && pageStyle=="Measure"){
                // The Measure board has the larger diagonal arc, always below status chrome.
                ribbon.moveTo(w*.67f,h*.036f)
                ribbon.cubicTo(w*.48f,h*.13f,w*.28f,h*.13f,0f,h*.205f)
                ribbon.lineTo(0f,h*.47f)
                ribbon.cubicTo(w*.48f,h*.41f,w*.72f,h*.43f,w,h*.33f)
                ribbon.lineTo(w,h*.036f);ribbon.close()
            }else if(page){
                // Other concept pages have a low-contrast crest behind the upper right card.
                // Match the shallow, softly lit crest on the approved dark reference.
                ribbon.moveTo(w*.68f,h*.14f)
                ribbon.cubicTo(w*.77f,h*.123f,w*.866f,h*.108f,w*.928f,h*.1125f)
                ribbon.cubicTo(w*.963f,h*.112f,w*.974f,h*.125f,w*.974f,h*.149f)
                ribbon.lineTo(w*.974f,h*.205f)
                ribbon.cubicTo(w*.83f,h*.20f,w*.69f,h*.181f,w*.68f,h*.14f);ribbon.close()
            }else if(accentCard){
                ribbon.moveTo(w,h*.18f)
                ribbon.cubicTo(w*.84f,h*.72f,w*.70f,h*.91f,w*.38f,h)
                ribbon.lineTo(w,h);ribbon.close()
            }else{
                ribbon.moveTo(w,h*.63f)
                ribbon.cubicTo(w*.89f,h*.83f,w*.80f,h*.94f,w*.63f,h)
                ribbon.lineTo(w,h);ribbon.close()
            }
            val tint=if(violet)Color.rgb(154,138,218) else Color.rgb(111,193,237)
            val topRibbon=if(dark)Color.argb(if(page&&pageStyle=="Measure")24 else if(page)21 else if(accentCard)12 else 0,Color.red(tint),Color.green(tint),Color.blue(tint))
                else Color.argb(if(page)10 else if(accentCard)6 else 0,Color.red(p.accent),Color.green(p.accent),Color.blue(p.accent))
            val endRibbon=if(dark)Color.argb(if(page)4 else if(accentCard)20 else 0,Color.red(tint),Color.green(tint),Color.blue(tint))
                else Color.argb(if(page||accentCard)4 else 0,Color.red(p.accent),Color.green(p.accent),Color.blue(p.accent))
            ink.color=Color.WHITE;ink.alpha=255
            ink.shader=if(page&&pageStyle=="Measure"&&dark) android.graphics.RadialGradient(w*.48f,h*.16f,w*.66f,
                intArrayOf(Color.argb(128,43,58,75),Color.argb(90,29,39,50),Color.argb(0,22,30,41)),floatArrayOf(0f,.46f,1f),Shader.TileMode.CLAMP)
                else if(page&&dark)LinearGradient(0f,h*.112f,0f,h*.166f,
                intArrayOf(Color.argb(105,72,76,82),Color.argb(46,55,62,70),Color.argb(0,45,52,61)),floatArrayOf(0f,.32f,1f),Shader.TileMode.CLAMP)
                else LinearGradient(0f,0f,w,h,topRibbon,endRibbon,Shader.TileMode.CLAMP)
            canvas.drawPath(ribbon,ink);ink.shader=null
            if(page&&pageStyle!="Measure"&&dark){
                val lip=Path().apply{moveTo(w*.68f,h*.14f);cubicTo(w*.77f,h*.123f,w*.866f,h*.108f,w*.928f,h*.1125f);cubicTo(w*.963f,h*.112f,w*.974f,h*.125f,w*.974f,h*.149f)}
                ink.style=Paint.Style.STROKE;ink.strokeWidth=(w/1080f)*1.7f;ink.color=Color.argb(100,67,72,76);canvas.drawPath(lip,ink);ink.style=Paint.Style.FILL
            }
            canvas.restore()
            if(stroke>0f){
                canvas.save();canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
                ink.style=Paint.Style.STROKE;ink.strokeWidth=stroke;ink.color=if(dark&&!accentCard)Color.rgb(35,39,47) else p.divider
                canvas.drawRoundRect(rect,radius,radius,ink);ink.style=Paint.Style.FILL;canvas.restore()
            }
            ink.color=Color.WHITE;ink.alpha=255;ink.shader=null;ink.style=Paint.Style.FILL
            if(alphaLayer>=0)canvas.restoreToCount(alphaLayer)
        }
        override fun setAlpha(alpha:Int){drawableAlpha=alpha.coerceIn(0,255);invalidateSelf()}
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
