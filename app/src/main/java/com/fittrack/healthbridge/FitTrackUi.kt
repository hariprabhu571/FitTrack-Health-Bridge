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
        stroke?.let { setStroke((activity.resources.displayMetrics.density*.65f+.5f).toInt().coerceAtLeast(1), it) }
    }
    fun ripple(activity: Activity, fill: Int, radius: Int = 12, stroke: Int? = null): RippleDrawable {
        val p = FitTrackTheme.palette(activity)
        return RippleDrawable(ColorStateList.valueOf((p.accent and 0x00FFFFFF) or 0x26000000),
            round(activity,fill,radius,stroke),round(activity,android.graphics.Color.WHITE,radius))
    }
    private val faces=mutableMapOf<String,Typeface>()
    fun editorial(activity:Activity):Typeface=font(activity,"editorial-bold.ttf","serif",Typeface.BOLD)
    fun editorialRegular(activity:Activity):Typeface=font(activity,"editorial-regular.ttf","serif",Typeface.NORMAL)
    fun sans(activity:Activity,bold:Boolean=false):Typeface=font(activity,if(bold)"inter-bold.ttf" else "inter-regular.ttf","sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
    // DejaVu is restricted to the reference's programmatically typeset supplemental
    // UI (bottom dock, quick actions and support panels). Core health screens
    // retain their Inter and Playfair hierarchy.
    fun overlaySans(activity:Activity,bold:Boolean=false):Typeface=font(activity,if(bold)"DejaVuSans-Bold.ttf" else "DejaVuSans.ttf","sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
    fun overlaySerif(activity:Activity):Typeface=font(activity,"DejaVuSerif.ttf","serif",Typeface.NORMAL)
    private fun font(activity:Activity,asset:String,fallback:String,style:Int):Typeface =
        faces.getOrPut(asset){runCatching{Typeface.createFromAsset(activity.assets,"fonts/"+asset)}.getOrElse{Typeface.create(fallback,style)}}
    fun gradientCard(activity:Activity,radius:Int=12,violet:Boolean=false)=FitTrackTheme.accentCard(FitTrackTheme.palette(activity),radius.toFloat(),activity.resources.displayMetrics.density,violet)
    private var headerAvatarCacheKey:String?=null
    private var headerAvatarCache:android.graphics.Bitmap?=null
    /** Reuse only the private real photo while its atomic file has not changed.
     * Demo sessions never read the real file or the real cached photo. */
    private fun headerAvatarBitmap(activity:Activity):android.graphics.Bitmap?{
        if(Demo.enabled(activity))return null
        val picture=java.io.File(activity.filesDir,"profile_avatar.jpg")
        if(!picture.isFile){headerAvatarCacheKey=null;headerAvatarCache=null;return null}
        val key=picture.absolutePath+":"+picture.lastModified()+":"+picture.length()
        if(key!=headerAvatarCacheKey){
            headerAvatarCache=runCatching{android.graphics.BitmapFactory.decodeFile(picture.absolutePath)}.getOrNull()
            headerAvatarCacheKey=key
        }
        return headerAvatarCache
    }
    private fun profileHeaderShortcut(activity:Activity,sample:Boolean,onTap:()->Unit)=FrameLayout(activity).apply{
        contentDescription="Open profile";isClickable=true;isFocusable=true
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        foreground=ripple(activity,android.graphics.Color.TRANSPARENT,24)
        val p=FitTrackTheme.palette(activity)
        val badge=FrameLayout(activity).apply{
            background=GradientDrawable().apply{
                shape=GradientDrawable.OVAL
                colors=if(FitTrackTheme.isDark(activity))intArrayOf(android.graphics.Color.rgb(41,56,76),android.graphics.Color.rgb(13,21,30)) else intArrayOf(p.elevated,p.surface)
                setStroke(dp(activity,1),p.accent)
            }
            clipToOutline=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val bitmap=if(sample)null else headerAvatarBitmap(activity)
            val name=FitTrackData(activity).get("name").trim()
            if(bitmap!=null)addView(android.widget.ImageView(activity).apply{
                setImageBitmap(bitmap);scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
            },FrameLayout.LayoutParams(-1,-1))
            else if(name.isNotBlank()){
                val initials=if(sample&&name=="FitTrack User")"FT" else name.split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
                addView(label(activity,initials,12f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
            }else addView(icon(activity,"profile",p.secondaryText),FrameLayout.LayoutParams(dp(activity,20),dp(activity,20),Gravity.CENTER))
        }
        addView(badge,FrameLayout.LayoutParams(dp(activity,30),dp(activity,30),Gravity.CENTER))
        setOnClickListener{onTap()}
    }
    private class ManualSyncShortcut(
        activity:Activity,
        onFinished:(()->Unit)?
    ):FrameLayout(activity),FitTrackManualSync.Indicator{
        private val glyph=icon(activity,"sync",FitTrackTheme.palette(activity).text).apply{
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val progress=android.widget.ProgressBar(activity,null,android.R.attr.progressBarStyleSmall).apply{
            indeterminateTintList=ColorStateList.valueOf(FitTrackTheme.palette(activity).accent)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        init{
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isFocusable=true
            foreground=ripple(activity,android.graphics.Color.TRANSPARENT,24)
            addView(glyph,FrameLayout.LayoutParams(dp(activity,20),dp(activity,20),Gravity.CENTER))
            addView(progress,FrameLayout.LayoutParams(dp(activity,20),dp(activity,20),Gravity.CENTER))
            setOnClickListener{FitTrackManualSync.start(activity,onFinished)}
            FitTrackManualSync.observe(this)
        }
        override fun showRunning(value:Boolean){
            contentDescription=if(value)"Sync in progress" else "Manual sync"
            isEnabled=!value;isClickable=!value
            glyph.visibility=if(value)View.GONE else View.VISIBLE
            progress.visibility=if(value)View.VISIBLE else View.GONE
        }
    }
    /** Shared branded line. The demo badge is also the existing exit-demo action. */
    fun brandHeader(activity:Activity,remindersAction:(()->Unit)?=null):LinearLayout=
        brandHeader(activity,remindersAction,null,null)
    fun brandHeader(activity:Activity,remindersAction:(()->Unit)?,profileAction:(()->Unit)?,onManualSyncFinished:(()->Unit)?=null):LinearLayout{
        val p=FitTrackTheme.palette(activity)
        val sample=Demo.enabled(activity)
        // The system-invoked Health Connect rationale is not an in-app
        // navigation destination and does not need to expose a private photo.
        val showProfile=activity !is PermissionsRationaleActivity
        val bodyScreen=activity is BodyModelActivity || activity is BodyMeasurementsActivity
        val header=LinearLayout(activity).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=if(showProfile)Gravity.CENTER_VERTICAL else Gravity.BOTTOM
            setPadding(dp(activity,if(bodyScreen)8 else 22),0,dp(activity,12),0)
            minimumHeight=dp(activity,if(showProfile)48 else 28)
        }
        header.addView(icon(activity,"brand",p.accent),LinearLayout.LayoutParams(dp(activity,18),dp(activity,18)).apply{marginEnd=dp(activity,7)})
        val brand=label(activity,"FITTRACK",11.5f,false,true).apply{
            letterSpacing=.13f;isSingleLine=true
            val cfg=activity.resources.configuration
            if(showProfile){
                // Preserve all three equal trailing touch targets and DEMO.
                // Only the decorative wordmark may ellipsize on narrow/large text displays.
                val reserved=(if(bodyScreen)8 else 22)+12+25+48+48+48+4+(if(sample)kotlin.math.ceil(48*cfg.fontScale).toInt() else 0)
                maxWidth=dp(activity,(cfg.screenWidthDp-reserved).coerceAtLeast(0))
                ellipsize=android.text.TextUtils.TruncateAt.END
            }
        }
        header.addView(brand,LinearLayout.LayoutParams(-2,-2))
        if(sample){
            val badge=label(activity,"DEMO",9f,true,true).apply{
                gravity=Gravity.CENTER;setPadding(dp(activity,5),dp(activity,2),dp(activity,5),dp(activity,2))
                background=round(activity,p.elevated,6,p.divider);contentDescription="Exit demo"
                isClickable=true;isFocusable=true;setOnClickListener{Demo.switch(activity)}
            }
            header.addView(badge,LinearLayout.LayoutParams(-2,dp(activity,16)).apply{marginStart=dp(activity,8)})
            Demo.markHeader(activity)
        }
        header.addView(View(activity),LinearLayout.LayoutParams(0,1,1f))
        val bell=FrameLayout(activity).apply{
            contentDescription="Reminders";isClickable=true;isFocusable=true
            foreground=ripple(activity,android.graphics.Color.TRANSPARENT,24)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(icon(activity,"bell",p.text),FrameLayout.LayoutParams(dp(activity,20),dp(activity,20),if(showProfile)Gravity.CENTER else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            setOnClickListener{
                if(remindersAction!=null)remindersAction.invoke()
                else activity.startActivity(android.content.Intent(activity,MainActivity::class.java).apply{
                    putExtra(FitTrackBottomNav.DESTINATION,"Reminders")
                    addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
        }
        header.addView(bell,LinearLayout.LayoutParams(dp(activity,if(showProfile)48 else 42),dp(activity,if(showProfile)48 else 28)))
        if(showProfile){
            header.addView(ManualSyncShortcut(activity,onManualSyncFinished),LinearLayout.LayoutParams(dp(activity,48),dp(activity,48)).apply{gravity=Gravity.CENTER_VERTICAL})
            header.addView(profileHeaderShortcut(activity,sample){
                if(profileAction!=null)profileAction.invoke()
                else activity.startActivity(android.content.Intent(activity,MainActivity::class.java).apply{
                    putExtra(FitTrackBottomNav.DESTINATION,"Profile")
                    addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            },LinearLayout.LayoutParams(dp(activity,48),dp(activity,48)).apply{gravity=Gravity.CENTER_VERTICAL})
        }
        return header
    }
    fun label(activity: Activity, text: String, size: Float, muted: Boolean = false, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(if(muted) FitTrackTheme.palette(activity).secondaryText else FitTrackTheme.palette(activity).text)
        typeface = sans(activity,bold)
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
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=tint;strokeWidth=if(name.startsWith("nav-"))2.05f else 1.65f;style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
        init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas:Canvas) {
            super.onDraw(canvas)
            val navGlyph=name.startsWith("nav-") && name !in setOf("nav-plus","nav-close")
            val compactNav=name.startsWith("nav-") && resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
            pen.strokeCap=if(compactNav)Paint.Cap.BUTT else Paint.Cap.ROUND
            val s=min(width,height)/24f*(if(navGlyph)1.10f else 1f)
            if(s<=0f)return
            canvas.save();canvas.translate((width-24f*s)/2,(height-24f*s)/2);canvas.scale(s,s)
            fun line(x1:Float,y1:Float,x2:Float,y2:Float)=canvas.drawLine(x1,y1,x2,y2,pen)
            fun path(vararg coords:Float){ val p=Path();p.moveTo(coords[0],coords[1]);for(i in 2 until coords.size step 2)p.lineTo(coords[i],coords[i+1]);canvas.drawPath(p,pen) }
            fun rect(l:Float,t:Float,r:Float,b:Float,rad:Float=2f)=canvas.drawRoundRect(l,t,r,b,rad,rad,pen)
            fun circle(x:Float,y:Float,r:Float)=canvas.drawCircle(x,y,r,pen)
            when(name.removePrefix("nav-")) {
                "home" -> {if(compactNav){path(2f,11f,12f,2f,22f,11f);path(5f,10f,5f,21f,10f,21f,10f,15f,14f,15f,14f,21f,19f,21f,19f,10f)}else path(3f,10f,12f,3f,21f,10f,21f,21f,15f,21f,15f,15f,9f,15f,9f,21f,3f,21f,3f,10f)}
                "scaleReading" -> {rect(3f,3f,21f,21f,4f);rect(8f,6f,16f,11f,1.5f);line(11f,8.5f,13f,8.5f);circle(6.8f,16.5f,1f);circle(17.2f,16.5f,1f)}
                "measure" -> {if(compactNav){rect(3f,3f,21f,21f,3.3f);canvas.drawArc(6.5f,6f,17.5f,15f,190f,160f,false,pen);line(12f,11f,15.3f,7.5f)}else{rect(3f,3f,21f,21f,4f);canvas.drawArc(7f,6f,17f,15f,190f,160f,false,pen);line(12f,10f,14f,7.5f)}}
                "timeline" -> {if(compactNav){line(3.5f,5f,3.5f,19f);for(y in listOf(5f,12f,19f)){pen.style=Paint.Style.FILL;circle(3.5f,y,1.65f);pen.style=Paint.Style.STROKE;line(8.3f,y,22.3f,y)}}else{line(5f,4f,5f,20f);for(y in listOf(5f,12f,19f)){circle(5f,y,1.1f);line(10f,y,21f,y)}}}
                "brand" -> {val old=pen.strokeWidth;pen.strokeWidth=5.2f;line(3f,18f,12f,5f);line(12f,18f,21f,5f);pen.strokeWidth=old}
                "workout" -> {line(3f,9f,3f,15f);line(6f,5f,6f,19f);line(8f,8f,8f,16f);line(16f,8f,16f,16f);line(18f,5f,18f,19f);line(21f,9f,21f,15f);line(8f,12f,16f,12f)}
                "sleepbed" -> {line(3f,5f,3f,21f);rect(3f,12f,21f,18f);rect(4f,8f,10f,12f);rect(10f,9f,21f,12f);line(21f,12f,21f,21f)}
                "calendar" -> {rect(4f,5f,20f,21f);line(8f,3f,8f,7f);line(16f,3f,16f,7f);line(4f,10f,20f,10f)}
                "trend" -> {path(3f,19f,9f,12f,13f,16f,21f,6f);path(14f,6f,21f,6f,21f,13f)}
                "sun" -> {circle(12f,12f,4.5f);for(i in 0..7){val a=i*Math.PI/4;line((12+7*kotlin.math.cos(a)).toFloat(),(12+7*kotlin.math.sin(a)).toFloat(),(12+10*kotlin.math.cos(a)).toFloat(),(12+10*kotlin.math.sin(a)).toFloat())}}
                "shield" -> {val p=Path();p.moveTo(12f,2.5f);p.lineTo(21f,6f);p.lineTo(20f,13f);p.quadTo(19f,18f,12f,22f);p.quadTo(5f,18f,4f,13f);p.lineTo(3f,6f);p.close();canvas.drawPath(p,pen);path(8f,12f,11f,15f,16f,9f)}
                "accessibility" -> {circle(12f,5f,2.2f);path(4f,9f,12f,11f,20f,9f);line(12f,11f,12f,15f);path(12f,15f,7f,22f);path(12f,15f,17f,22f)}
                "database" -> {canvas.drawOval(4f,3f,20f,9f,pen);line(4f,6f,4f,18f);line(20f,6f,20f,18f);canvas.drawArc(4f,9f,20f,15f,0f,180f,false,pen);canvas.drawArc(4f,15f,20f,21f,0f,180f,false,pen)}
                "info" -> {circle(12f,12f,9f);line(12f,11f,12f,17f);circle(12f,7f,.6f)}
                "analytics" -> {line(4f,21f,21f,21f);line(4f,16f,4f,21f);line(9f,12f,9f,21f);line(14f,7f,14f,21f);line(19f,3f,19f,21f)}
                "profile" -> {circle(12f,7f,3.5f);if(compactNav)canvas.drawArc(3f,12f,21f,26f,190f,160f,false,pen) else canvas.drawArc(4f,12f,20f,25f,190f,160f,false,pen)}
                "plus" -> {val old=pen.strokeWidth;if(name.startsWith("nav-"))pen.strokeWidth=2.7f;if(compactNav){line(12f,3.5f,12f,20.5f);line(3.5f,12f,20.5f,12f)}else{line(12f,5f,12f,19f);line(5f,12f,19f,12f)};pen.strokeWidth=old}
                "close" -> {val old=pen.strokeWidth;if(name.startsWith("nav-"))pen.strokeWidth=2.7f;line(6f,6f,18f,18f);line(18f,6f,6f,18f);pen.strokeWidth=old}
                "bell" -> {path(4f,18f,6f,15f,6f,10f);canvas.drawArc(6f,4f,18f,16f,180f,180f,false,pen);path(18f,10f,18f,15f,20f,18f,4f,18f);canvas.drawArc(9f,18f,15f,23f,0f,180f,false,pen)}
                "pulse" -> {path(2f,12f,6f,12f,9f,5f,13f,20f,16f,10f,19f,12f,22f,12f)}
                "shoe" -> {val p=Path();p.moveTo(2.5f,15f);p.cubicTo(5f,14f,6.5f,12f,8f,8f);p.lineTo(10.3f,6.8f);p.lineTo(13.2f,11f);p.lineTo(17f,13.1f);p.cubicTo(19f,13.4f,22f,14.3f,22f,17f);p.lineTo(22f,19f);p.lineTo(3f,19f);p.cubicTo(1.5f,18f,1.5f,16f,2.5f,15f);canvas.drawPath(p,pen);line(3f,16.5f,21.5f,16.5f);line(10f,11f,12f,9f);line(12.6f,12.6f,14.4f,10.5f)}
                "flame" -> {val p=Path();p.moveTo(12f,2f);p.cubicTo(15f,8f,21f,11f,20f,16f);p.cubicTo(19f,23f,5f,24f,4f,16f);p.cubicTo(3f,11f,7f,8f,9f,6f);p.cubicTo(7f,11f,14f,12f,12f,2f);canvas.drawPath(p,pen)}
                "grain" -> {line(12f,4f,12f,21f);for(y in listOf(6f,11f,16f)){canvas.drawOval(4f,y,11f,y+4,pen);canvas.drawOval(13f,y-2,20f,y+2,pen)}}
                "bowl","dinner" -> {line(3f,11f,21f,11f);canvas.drawArc(3f,4f,21f,21f,0f,180f,false,pen);line(9f,21f,15f,21f);for(x in listOf(8f,12f,16f))canvas.drawArc(x-2,3f,x+2,9f,90f,180f,false,pen)}
                "coffee" -> {rect(4f,8f,17f,19f,3f);canvas.drawArc(16f,8f,22f,16f,-90f,180f,false,pen);line(3f,21f,20f,21f);for(x in listOf(8f,13f))line(x,3f,x,5f)}
                "apple" -> {val p=Path();p.moveTo(12f,7f);p.cubicTo(2f,1f,1f,17f,8f,21f);p.quadTo(12f,22f,12f,20f);p.quadTo(14f,23f,17f,21f);p.cubicTo(23f,15f,22f,3f,12f,7f);canvas.drawPath(p,pen);line(12f,7f,14f,3f);canvas.drawOval(14f,2f,20f,5f,pen)}
                "steps" -> {canvas.drawOval(4f,3f,10f,12f,pen);canvas.drawOval(4.5f,14f,9.5f,18f,pen);canvas.drawOval(14f,7f,20f,16f,pen);canvas.drawOval(14.5f,18f,19.5f,22f,pen)}
                "nutrition" -> {path(3f,3f,3f,10f,9f,10f,9f,3f);line(6f,3f,6f,22f);path(17f,3f,14f,9f,14f,12f,18f,12f,18f,22f);line(18f,3f,18f,12f)}
                "protein" -> {path(7f,8f,17f,8f,17f,16f,7f,16f,7f,8f);rect(3f,6f,7f,18f,1f);rect(17f,6f,21f,18f,1f)}
                "sleep","moon" -> {val p=Path();p.moveTo(18f,3f);p.cubicTo(5f,1f,1f,16f,10f,20f);p.cubicTo(15f,23f,21f,19f,22f,13f);p.cubicTo(12f,17f,8f,8f,18f,3f);canvas.drawPath(p,pen)}
                "water" -> {val p=Path();p.moveTo(12f,3f);p.cubicTo(9f,8f,5f,11f,5f,15f);p.cubicTo(5f,24f,19f,24f,19f,15f);p.cubicTo(19f,11f,15f,8f,12f,3f);canvas.drawPath(p,pen)}
                "meditate" -> {circle(12f,4.5f,2.5f);path(12f,8f,8f,13f,4f,15f);path(12f,8f,16f,13f,20f,15f);path(12f,11f,12f,17f);canvas.drawOval(3f,16f,21f,21f,pen);line(8f,17f,12f,19f);line(16f,17f,12f,19f)}
                "habitcheck" -> {rect(3.5f,3.5f,20.5f,20.5f,3f);path(7f,12f,10.6f,15.6f,17f,8.5f)}
                "lotus" -> {val a=Path();a.moveTo(12f,19f);a.cubicTo(6f,17f,5f,11f,12f,4f);a.cubicTo(19f,11f,18f,17f,12f,19f);canvas.drawPath(a,pen);val l=Path();l.moveTo(12f,19f);l.cubicTo(5f,21f,1f,15f,3f,9f);l.cubicTo(8f,10f,9f,14f,12f,19f);canvas.drawPath(l,pen);val r=Path();r.moveTo(12f,19f);r.cubicTo(19f,21f,23f,15f,21f,9f);r.cubicTo(16f,10f,15f,14f,12f,19f);canvas.drawPath(r,pen)}
                "moonstar" -> {val a=Path();a.moveTo(16f,2.5f);a.cubicTo(5f,1.5f,2f,11f,6f,17f);a.cubicTo(10f,23f,19f,21f,21f,15f);a.cubicTo(14f,16f,9f,7f,16f,2.5f);canvas.drawPath(a,pen);path(19f,3f,19.7f,5.5f,22f,6f,19.7f,6.7f,19f,9f,18.3f,6.7f,16f,6f,18.3f,5.5f,19f,3f)}
                "moonfill" -> {val moon=Path();moon.moveTo(17.5f,3f);moon.cubicTo(6f,1f,1.4f,12f,7.1f,19.3f);moon.cubicTo(11.6f,25f,21.4f,21f,22f,13.1f);moon.cubicTo(13.4f,17.5f,9.8f,8.1f,17.5f,3f);moon.close();pen.style=Paint.Style.FILL;canvas.drawPath(moon,pen);pen.style=Paint.Style.STROKE}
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
    class Ring(activity: Activity, val score: Int?, private val strokeFraction:Float=.082f) : View(activity) {
        private val p=FitTrackTheme.palette(activity)
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND }
        private var fraction=if(ValueAnimator.areAnimatorsEnabled()) 0f else (score?:0)/100f
        private var motion:ValueAnimator?=null
        init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onAttachedToWindow() { super.onAttachedToWindow();motion?.cancel();if(score!=null && ValueAnimator.areAnimatorsEnabled())motion=ValueAnimator.ofFloat(fraction,(score/100f).coerceIn(0f,1f)).apply{duration=320;addUpdateListener{fraction=it.animatedValue as Float;invalidate()};start()} else fraction=((score?:0)/100f).coerceIn(0f,1f) }
        override fun onDetachedFromWindow(){motion?.cancel();motion=null;super.onDetachedFromWindow()}
        override fun onDraw(c:Canvas) {
            val size=min(width,height).toFloat(); paint.strokeWidth=size*strokeFraction
            val pad=paint.strokeWidth*.8f+size*.045f
            val bounds=RectF((width-size)/2+pad,(height-size)/2+pad,(width+size)/2-pad,(height+size)/2-pad)
            paint.color=p.divider;c.drawOval(bounds,paint)
            if(score!=null && fraction>0f){
                paint.color=p.accent
                if(FitTrackTheme.isDark(context as Activity))paint.shader=android.graphics.LinearGradient(bounds.left,bounds.top,bounds.right,bounds.bottom,
                    if(strokeFraction<.08f)intArrayOf(p.accent,android.graphics.Color.rgb(132,212,250),p.accent) else intArrayOf(android.graphics.Color.rgb(111,204,248),p.accent),null,android.graphics.Shader.TileMode.CLAMP)
                c.drawArc(bounds,-90f,360f*fraction.coerceIn(0f,1f),false,paint)
                paint.shader=null
            }
        }
    }
}
