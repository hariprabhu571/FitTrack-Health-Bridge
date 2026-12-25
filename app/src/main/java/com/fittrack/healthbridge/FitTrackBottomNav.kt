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

/** Fixed five-position navigation. The centre action is quick logging, not a fake tab. */
object FitTrackBottomNav {
    const val DESTINATION = "fittrack_ui_destination"
    private data class Item(val title: String,val icon: String)
    private val items = listOf(Item("Home","home"),Item("Measure","measure"),Item("Quick add","plus"),Item("Analytics","analytics"),Item("Profile","profile"))

    fun create(activity: Activity): LinearLayout {
        val current=when(activity) {
            is BodyModelActivity, is BodyMeasurementsActivity, is BluetoothScanActivity -> "Measure"
            is ProgressDashboardActivity -> "Analytics"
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
            setPadding(dp(6),dp(5),dp(6),dp(5))
            background=FitTrackUi.round(activity,p.surface,22,p.divider)
        }
        items.forEach { item ->
            val centre=item.title=="Quick add"
            val selected=item.title==current && !centre
            val tint=if(selected)p.accent else p.text
            val tab=LinearLayout(activity).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                minimumHeight=dp(58);isClickable=true;isFocusable=true;isSelected=selected
                contentDescription=item.title
                background=FitTrackUi.ripple(activity,Color.TRANSPARENT,18)
                if(centre) {
                    val disc=FrameLayout(activity).apply {
                        background=FitTrackUi.round(activity,p.accent,32)
                        addView(FitTrackUi.icon(activity,"plus",p.background),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                    }
                    addView(disc,LinearLayout.LayoutParams(dp(46),dp(46)))
                } else {
                    addView(FitTrackUi.icon(activity,item.icon,tint),LinearLayout.LayoutParams(dp(22),dp(22)).apply{bottomMargin=dp(5)})
                    addView(FitTrackUi.label(activity,item.title,11f,!selected,selected).apply{setTextColor(tint);gravity=Gravity.CENTER})
                }
                if(ValueAnimator.areAnimatorsEnabled()) {
                    val symbol=getChildAt(0)
                    if(selected) {
                        symbol.scaleX=.88f
                        symbol.scaleY=.88f
                        symbol.animate().scaleX(1f).scaleY(1f).setDuration(190).start()
                    }
                    setOnTouchListener { _, event ->
                        val scale=if(event.actionMasked==MotionEvent.ACTION_DOWN) .92f else 1f
                        if(event.actionMasked!=MotionEvent.ACTION_MOVE)
                            symbol.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
                        false
                    }
                }
                setOnClickListener{navigate(item.title)}
            }
            bar.addView(tab,LinearLayout.LayoutParams(0,-2,1f))
        }
        return Demo.wrap(activity,bar)
    }
}
