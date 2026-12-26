package com.fittrack.healthbridge

import android.app.Activity
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Shared five-place dock redrawn to the approved reference, with real navigation. */
object FitTrackBottomNav {
    const val DESTINATION = "fittrack_ui_destination"
    private data class Item(val title:String,val icon:String)
    private val items=listOf(Item("Home","home"),Item("Habits","habitcheck"),Item("Quick add","plus"),Item("Measure","measure"),Item("Profile","profile"))
    val tabDestinations=setOf("Home","Habits","Measure","Profile")
    val externalDestinations=tabDestinations+setOf("Quick add","Timeline","Analytics","Nutrition","Log Water","Log Workout","Workout planner","Log Sleep","Sleep","Habits","Manual entries","Reminders","Goals")
    fun quickDestination(action:String):String=when(action){
        "Meal"->"Nutrition";"Water"->"Log Water";"Workout Stats"->"Log Workout";"Workout"->"Workout planner";"Sleep"->"Sleep";"Habit"->"Habits"
        "Goals & Plan"->"Goals"
        else->action
    }
    fun defaultCurrent(activity:Activity)=when(activity){
        is BodyModelActivity,is BodyMeasurementsActivity,is BluetoothScanActivity->"Measure"
        is HabitsActivity->"Habits"
        is ProgressDashboardActivity->"Home"
        else->"Home"
    }
    fun create(activity:Activity):LinearLayout=create(activity,defaultCurrent(activity)){page->
        activity.startActivity(Intent(activity,MainActivity::class.java).apply {
            putExtra(DESTINATION,page);addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }
    fun create(activity:Activity,current:String,navigate:(String)->Unit):LinearLayout =
        Demo.wrap(activity,bar(activity,current,false){ action->
            if(action=="Quick add")FitTrackQuickActions.show(activity,current){navigate(quickDestination(it))}
            else navigate(action)
        })
    fun overlayBar(activity:Activity,current:String,navigate:(String)->Unit):LinearLayout=
        bar(activity,current,true,navigate)

    private fun bar(activity:Activity,current:String,expanded:Boolean,navigate:(String)->Unit):LinearLayout{
        val p=FitTrackTheme.palette(activity);val dark=FitTrackTheme.isDark(activity)
        val fontScale=activity.resources.configuration.fontScale.coerceAtLeast(1f)
        val widthDp=activity.resources.configuration.screenWidthDp
        // Five equal, full-height targets; only the caption can wrap for large text.
        val labelLines=if(fontScale>1.30f || widthDp<330 || (widthDp<360 && fontScale>1.15f))2 else 1
        val labelHeight=kotlin.math.ceil(15.5f*fontScale*labelLines).toInt()
        val tabHeight=(30+labelHeight+4).coerceAtLeast(48)
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        val dock=if(dark)Color.rgb(18,24,32) else p.surface
        val outline=if(dark)Color.rgb(44,55,68) else p.divider
        val selectedTint=Color.argb(if(dark)29 else 17,Color.red(p.accent),Color.green(p.accent),Color.blue(p.accent))
        val bar=LinearLayout(activity).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            clipChildren=false;clipToPadding=false
            setPadding(dp(3),dp(3),dp(3),dp(3))
            background=FitTrackUi.round(activity,dock,18,outline)
            elevation=dp(2).toFloat()
            minimumHeight=dp(tabHeight+6)
        }
        items.forEach{item->
            val centre=item.title=="Quick add";val selected=item.title==current&&!centre
            val tint=if(selected||centre)p.accent else p.secondaryText
            val tab=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
                isClickable=true;isFocusable=true;isSelected=selected
                contentDescription=if(centre&&expanded)"Close quick add" else item.title
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                background=FitTrackUi.ripple(activity,Color.TRANSPARENT,13)
                val symbol=FrameLayout(activity).apply{
                    // Same icon shelf/baseline for every tab; no oversized floating circle.
                    if(centre){
                        background=FitTrackUi.round(activity,p.accent,15)
                        addView(FitTrackUi.icon(activity,if(expanded)"close" else "plus",p.background),
                            FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
                    }else{
                        if(selected)background=FitTrackUi.round(activity,selectedTint,10)
                        // Use the normal rounded 1.65-unit vector stroke, not the old heavy nav variant.
                        addView(FitTrackUi.icon(activity,item.icon,tint),FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
                    }
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(symbol,LinearLayout.LayoutParams(dp(if(centre)32 else 36),dp(30)))
                val caption=FitTrackUi.label(activity,if(centre&&expanded)"Close" else item.title,11.3f,false,false).apply{
                    setTextColor(tint);gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    maxLines=labelLines;ellipsize=android.text.TextUtils.TruncateAt.END
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(caption,LinearLayout.LayoutParams(-1,dp(labelHeight)).apply{topMargin=dp(3)})
                if(ValueAnimator.areAnimatorsEnabled())setOnTouchListener{_,event->
                    if(event.actionMasked!=MotionEvent.ACTION_MOVE){
                        val scale=if(event.actionMasked==MotionEvent.ACTION_DOWN).93f else 1f
                        symbol.animate().cancel()
                        symbol.animate().scaleX(scale).scaleY(scale).setDuration(100)
                            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                    }
                    false
                }
                setOnClickListener{
                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    navigate(if(centre&&expanded)"Close quick add" else item.title)
                }
                if(centre)setOnLongClickListener{navigate("Manual entries");true}
            }
            bar.addView(tab,LinearLayout.LayoutParams(0,dp(tabHeight),1f))
        }
        return bar
    }
}
