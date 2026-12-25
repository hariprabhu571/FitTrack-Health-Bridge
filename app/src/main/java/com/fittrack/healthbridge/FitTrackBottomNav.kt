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
    val externalDestinations=tabDestinations+setOf("Quick add","Timeline","Analytics","Nutrition","Log Water","Log Workout","Log Sleep","Habits","Manual entries","Reminders")
    fun quickDestination(action:String):String=when(action){
        "Meal"->"Nutrition";"Water"->"Log Water";"Workout"->"Log Workout";"Sleep"->"Log Sleep";"Habit"->"Habits"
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
        val refCompact=activity.resources.configuration.screenWidthDp>=360 && activity.resources.configuration.fontScale<=1.15f
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        val dock=if(dark)Color.rgb(20,26,35) else p.surface
        val selectedFill=if(dark)Color.rgb(34,51,69) else p.elevated
        val outline=if(dark)Color.rgb(56,69,82) else p.divider
        val bar=LinearLayout(activity).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            clipChildren=false;clipToPadding=false
            setPadding(dp(1),dp(4),dp(1),dp(4))
            background=FitTrackUi.round(activity,dock,22,outline)
            minimumHeight=dp(if(refCompact)71 else 75)
        }
        items.forEach{item->
            val centre=item.title=="Quick add";val selected=item.title==current&&!centre
            val tint=if(selected)p.accent else p.secondaryText
            val tab=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL
                clipChildren=false;clipToPadding=false;minimumHeight=dp(if(refCompact)62 else 66)
                isClickable=true;isFocusable=true;isSelected=selected
                contentDescription=if(centre&&expanded)"Close quick add" else item.title
                if(centre){
                    val disc=FrameLayout(activity).apply{
                        background=FitTrackUi.round(activity,p.accent,32,if(dark)Color.rgb(67,100,125) else p.accent).apply{setStroke(dp(2),if(dark)Color.rgb(44,68,86) else p.accent)}
                        elevation=dp(2).toFloat()
                        addView(FitTrackUi.icon(activity,if(expanded)"nav-close" else "nav-plus",if(dark)Color.rgb(12,22,32) else p.background),
                            FrameLayout.LayoutParams(dp(32),dp(32),Gravity.CENTER))
                    }
                    addView(disc,LinearLayout.LayoutParams(dp(60),dp(60)).apply{topMargin=dp(if(refCompact)-11 else -12);bottomMargin=dp(1)})
                    addView(FitTrackUi.label(activity,"Quick add",if(refCompact)10.2f else 12f,false,true).apply{
                        if(refCompact){typeface=FitTrackUi.overlaySans(activity,true);translationX=dp(1).toFloat();translationY=dp(1).toFloat()}
                        setTextColor(p.accent);gravity=Gravity.CENTER;isSingleLine=true
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                } else {
                    val panel=LinearLayout(activity).apply{
                        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                        background=FitTrackUi.ripple(activity,if(selected)selectedFill else Color.TRANSPARENT,13)
                        addView(FitTrackUi.icon(activity,"nav-"+item.icon,tint).apply{
                            if(refCompact&&item.icon=="measure"){scaleX=.96f;scaleY=.94f;translationY=dp(1).toFloat()}
                            if(refCompact&&item.icon=="timeline"){scaleY=.91f;translationY=dp(1).toFloat()}
                        },LinearLayout.LayoutParams(dp(28),dp(28)).apply{bottomMargin=dp(2)})
                        addView(FitTrackUi.label(activity,item.title,if(refCompact)10.9f else 12f,!selected,selected).apply{
                            if(refCompact){typeface=FitTrackUi.overlaySans(activity,selected);translationY=dp(1).toFloat();textScaleX=1.05f}
                            setTextColor(tint);gravity=Gravity.CENTER;isSingleLine=true
                            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        })
                    }
                    addView(panel,LinearLayout.LayoutParams(dp(minOf(61,(activity.resources.configuration.screenWidthDp-34)/5)),dp(if(refCompact)53 else 55)).apply{topMargin=dp(2)})
                    addView(View(activity).apply{
                        background=FitTrackUi.round(activity,if(selected)p.accent else Color.TRANSPARENT,3)
                    },LinearLayout.LayoutParams(dp(18),dp(4)).apply{topMargin=dp(5)})
                }
                if(ValueAnimator.areAnimatorsEnabled()){
                    val symbol=getChildAt(0)
                    setOnTouchListener{_,event->
                        val scale=if(event.actionMasked==MotionEvent.ACTION_DOWN).94f else 1f
                        if(event.actionMasked!=MotionEvent.ACTION_MOVE)symbol.animate().scaleX(scale).scaleY(scale).setDuration(100).start()
                        false
                    }
                }
                setOnClickListener{
                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    navigate(if(centre&&expanded)"Close quick add" else item.title)
                }
                if(centre)setOnLongClickListener{navigate("Manual entries");true}
            }
            bar.addView(tab,LinearLayout.LayoutParams(0,dp(if(refCompact)64 else 68),if(!refCompact&&centre)1.08f else 1f).apply{marginStart=dp(1);marginEnd=dp(1)})
        }
        return bar
    }
}
