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

/** Consistent, accessible floating nav. The centre control opens an overlay, not a page. */
object FitTrackBottomNav {
    const val DESTINATION = "fittrack_ui_destination"
    private data class Item(val title: String,val icon: String)
    private val items = listOf(Item("Home","home"),Item("Measure","measure"),Item("Quick add","plus"),Item("Timeline","timeline"),Item("Profile","profile"))
    val tabDestinations = setOf("Home","Measure","Timeline","Profile")
    val externalDestinations = tabDestinations + setOf("Quick add","Analytics","Nutrition","Log Water","Log Workout","Log Sleep","Habits","Manual entries")
    fun quickDestination(action:String):String = when(action) {
        "Meal" -> "Nutrition"
        "Water" -> "Log Water"
        "Workout" -> "Log Workout"
        "Sleep" -> "Log Sleep"
        "Habit" -> "Habits"
        else -> action
    }

    fun create(activity: Activity): LinearLayout {
        val current=when(activity) {
            is BodyModelActivity, is BodyMeasurementsActivity, is BluetoothScanActivity -> "Measure"
            is ProgressDashboardActivity -> "Timeline"
            else -> "Home"
        }
        return create(activity,current) { page ->
            activity.startActivity(Intent(activity,MainActivity::class.java).apply {
                putExtra(DESTINATION,page);addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    fun create(activity: Activity, current: String, navigate: (String)->Unit): LinearLayout {
        val p=FitTrackTheme.palette(activity)
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        val bar=LinearLayout(activity).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            clipChildren=false;clipToPadding=false
            setPadding(dp(5),dp(5),dp(5),dp(5))
            background=FitTrackUi.round(activity,p.surface,26,p.divider)
            elevation=dp(5).toFloat()
        }
        items.forEach { item ->
            val centre=item.title=="Quick add"
            val selected=item.title==current && !centre
            val tint=if(selected)p.accent else p.secondaryText
            val tab=LinearLayout(activity).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                minimumHeight=dp(67);isClickable=true;isFocusable=true;isSelected=selected
                contentDescription=item.title
                background=FitTrackUi.ripple(activity,Color.TRANSPARENT,19)
                if(centre) {
                    val disc=FrameLayout(activity).apply {
                        background=FitTrackUi.round(activity,p.accent,32,p.accent)
                        elevation=dp(3).toFloat()
                        addView(FitTrackUi.icon(activity,"plus",p.background),FrameLayout.LayoutParams(dp(28),dp(28),Gravity.CENTER))
                    }
                    addView(disc,LinearLayout.LayoutParams(dp(51),dp(51)).apply{bottomMargin=dp(2)})
                    addView(FitTrackUi.label(activity,item.title,11.5f,false,true).apply{
                        setTextColor(p.accent);gravity=Gravity.CENTER;isSingleLine=true
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                } else {
                    val symbol=FrameLayout(activity).apply {
                        background=FitTrackUi.round(activity,if(selected)p.elevated else Color.TRANSPARENT,15)
                        addView(FitTrackUi.icon(activity,item.icon,tint),FrameLayout.LayoutParams(dp(27),dp(27),Gravity.CENTER))
                    }
                    addView(symbol,LinearLayout.LayoutParams(dp(51),dp(37)).apply{bottomMargin=dp(3)})
                    addView(FitTrackUi.label(activity,item.title,12f,!selected,selected).apply{
                        setTextColor(tint);gravity=Gravity.CENTER;isSingleLine=true
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    addView(View(activity).apply {
                        background=FitTrackUi.round(activity,if(selected)p.accent else Color.TRANSPARENT,3)
                    },LinearLayout.LayoutParams(dp(18),dp(3)).apply{topMargin=dp(4)})
                }
                if(ValueAnimator.areAnimatorsEnabled()) {
                    val symbol=getChildAt(0)
                    if(selected) {
                        symbol.scaleX=.94f;symbol.scaleY=.94f
                        symbol.animate().scaleX(1f).scaleY(1f).setDuration(170).start()
                    }
                    setOnTouchListener { _, event ->
                        val scale=if(event.actionMasked==MotionEvent.ACTION_DOWN) .94f else 1f
                        if(event.actionMasked!=MotionEvent.ACTION_MOVE)
                            symbol.animate().scaleX(scale).scaleY(scale).setDuration(100).start()
                        false
                    }
                }
                setOnClickListener{
                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    if(centre)FitTrackQuickActions.show(activity){action->navigate(quickDestination(action))}
                    else navigate(item.title)
                }
            }
            bar.addView(tab,LinearLayout.LayoutParams(0,-2,if(centre)1.08f else 1f))
        }
        return Demo.wrap(activity,bar)
    }
}
