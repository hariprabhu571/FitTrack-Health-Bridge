package com.fittrack.healthbridge

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.min

/** Modal launcher over the current page; the underlying Activity and its data stay untouched. */
object FitTrackQuickActions {
    private data class Item(val name:String,val icon:String,val hint:String)
    private val openDialogs=WeakHashMap<Activity,WeakReference<Dialog>>()
    private val items=listOf(
        Item("Measure","measure","Scale or manual weight"),
        Item("Meal","nutrition","Food and nutrients"),
        Item("Water","water","Log hydration"),
        Item("Workout","steps","Record an activity"),
        Item("Sleep","sleep","Log sleep duration"),
        Item("Habit","check","Your daily habits")
    )

    fun show(activity:Activity,navigate:(String)->Unit){
        if(activity.isFinishing || activity.isDestroyed)return
        if(openDialogs[activity]?.get()?.isShowing==true)return
        val p=FitTrackTheme.palette(activity)
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        fun col()=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        fun row()=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        fun label(value:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(activity,value,size,muted,bold)
        fun add(parent:LinearLayout,child:View,top:Int=0){
            parent.addView(child,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)})
        }
        val dialog=Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle("Quick add")
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        val panel=col().apply{
            setPadding(dp(16),dp(13),dp(16),dp(14))
            background=FitTrackUi.round(activity,p.surface,26,p.divider)
            if(android.os.Build.VERSION.SDK_INT>=28)accessibilityPaneTitle="Quick add"
        }
        var closing=false
        fun close(action:String?=null){
            if(closing)return
            closing=true
            fun finish(){
                if(!dialog.isShowing)return
                dialog.dismiss()
                if(action!=null&&!activity.isFinishing&&!activity.isDestroyed)navigate(action)
            }
            if(!ValueAnimator.areAnimatorsEnabled() || !panel.isLaidOut)finish()
            else {
                panel.animate().cancel()
                panel.animate().translationY(dp(12).toFloat()).alpha(0f).setDuration(130)
                    .withEndAction{finish()}.start()
            }
        }

        val heading=row()
        val leading=col()
        add(leading,label("QUICK ACTIONS",11f,true,true).apply{letterSpacing=.09f;setTextColor(p.accent)})
        add(leading,label("Quick add",24f,false,true),4)
        add(leading,label("Choose what to record",13f,true),5)
        heading.addView(leading,LinearLayout.LayoutParams(0,-2,1f))
        heading.addView(FrameLayout(activity).apply{
            background=FitTrackUi.ripple(activity,p.elevated,24,p.divider)
            contentDescription="Close quick add";isClickable=true;isFocusable=true
            addView(label("×",27f,false,true).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},FrameLayout.LayoutParams(-1,-1))
            setOnClickListener{close()}
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        add(panel,heading)

        fun tile(item:Item):LinearLayout=col().apply{
            setPadding(dp(13),dp(11),dp(11),dp(11))
            minimumHeight=dp(96)
            background=FitTrackUi.ripple(activity,p.elevated,17,p.divider)
            isClickable=true;isFocusable=true;contentDescription=item.name
            val iconRow=row()
            val icon=FrameLayout(activity).apply{
                background=FitTrackUi.round(activity,p.surface,11,p.divider)
                addView(FitTrackUi.icon(activity,item.icon,p.accent),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
            }
            iconRow.addView(icon,LinearLayout.LayoutParams(dp(40),dp(40)))
            iconRow.addView(View(activity),LinearLayout.LayoutParams(0,1,1f))
            iconRow.addView(FitTrackUi.icon(activity,"chevron",p.secondaryText),LinearLayout.LayoutParams(dp(18),dp(24)))
            addView(iconRow)
            add(this,label(item.name,17f,false,true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},8)
            add(this,label(item.hint,12f,true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},3)
            setOnClickListener{performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);close(item.name)}
        }
        val grid=col()
        items.chunked(2).forEach{pair->
            val r=row().apply{gravity=Gravity.TOP}
            pair.forEachIndexed{i,item->
                r.addView(tile(item),LinearLayout.LayoutParams(0,-1,1f).apply{if(i==0)marginEnd=dp(8)})
            }
            add(grid,r,8)
        }
        // Keep small screens / large fonts usable without clipping. The existing page remains behind the dialog.
        val scroll=object:ScrollView(activity){
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                val cap=(activity.resources.displayMetrics.heightPixels*.60f).toInt().coerceAtLeast(dp(96))
                val available=View.MeasureSpec.getSize(heightMeasureSpec)
                val limit=if(View.MeasureSpec.getMode(heightMeasureSpec)==View.MeasureSpec.UNSPECIFIED)cap else min(cap,available)
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(limit,View.MeasureSpec.AT_MOST))
            }
        }.apply{isFillViewport=false;isVerticalScrollBarEnabled=false;addView(grid)}
        add(panel,scroll,7)

        val footer=row().apply{
            setPadding(dp(12),dp(8),dp(12),dp(8));minimumHeight=dp(54)
            background=FitTrackUi.ripple(activity,p.elevated,15,p.divider)
            contentDescription="Manual entries";isClickable=true;isFocusable=true
            setOnClickListener{performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);close("Manual entries")}
        }
        footer.addView(FitTrackUi.icon(activity,"timeline",p.accent),LinearLayout.LayoutParams(dp(25),dp(25)).apply{marginEnd=dp(10)})
        val footerText=col().apply{
            addView(label("Manual entries",15f,false,true))
            add(this,label("Review your saved manual logs",12f,true),2)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        footer.addView(footerText,LinearLayout.LayoutParams(0,-2,1f))
        footer.addView(FitTrackUi.icon(activity,"chevron",p.secondaryText),LinearLayout.LayoutParams(dp(18),dp(24)))
        add(panel,footer,12)
        val gesture=View(activity).apply{
            background=FitTrackUi.round(activity,p.divider,4)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        panel.addView(gesture,LinearLayout.LayoutParams(dp(34),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(13)})

        dialog.setContentView(panel)
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.42f)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            attributes=attributes.apply{
                y=dp(10)
                windowAnimations=0
            }
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener{if(openDialogs[activity]?.get()===dialog)openDialogs.remove(activity)}
        openDialogs[activity]=WeakReference(dialog)
        dialog.show()
        val width=(activity.resources.displayMetrics.widthPixels-dp(20)).coerceAtLeast(dp(1))
        dialog.window?.setLayout(min(width,dp(520)),WindowManager.LayoutParams.WRAP_CONTENT)
        if(ValueAnimator.areAnimatorsEnabled()){
            panel.alpha=0f;panel.translationY=dp(18).toFloat()
            panel.animate().alpha(1f).translationY(0f).setDuration(210).start()
        }
    }
}
