package com.fittrack.healthbridge

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.min

/** A compact, native bottom panel. The current screen remains visible behind the scrim. */
object FitTrackQuickActions {
    private data class Item(val name:String,val icon:String,val hint:String)
    private val openDialogs=WeakHashMap<Activity,WeakReference<Dialog>>()
    private val items=listOf(
        Item("Meal","nutrition","Nutrition log"),
        Item("Water","water","Hydration"),
        Item("Workout Stats","workout","Activity log"),
        Item("Workout","workout","Train with your routine"),
        Item("Sleep","moonstar","Sleep log"),
        Item("Timeline","timeline","Review your day"),
        Item("Goals & Plan","goal","Set your targets")
    )
    fun show(activity:Activity,current:String=FitTrackBottomNav.defaultCurrent(activity),navigate:(String)->Unit){
        if(activity.isFinishing||activity.isDestroyed||openDialogs[activity]?.get()?.isShowing==true)return
        val p=FitTrackTheme.palette(activity)
        val dark=FitTrackTheme.isDark(activity)
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        val metrics=activity.resources.displayMetrics
        val dialog=Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle("Quick add")
        dialog.setCancelable(true)
        var viewportHeight=metrics.heightPixels
        val root=object:FrameLayout(activity){
            override fun onMeasure(w:Int,h:Int){
                if(View.MeasureSpec.getMode(h)!=View.MeasureSpec.UNSPECIFIED)viewportHeight=View.MeasureSpec.getSize(h)
                super.onMeasure(w,h)
            }
        }.apply{
            setBackgroundColor(Color.TRANSPARENT);clipChildren=false;clipToPadding=false
            if(android.os.Build.VERSION.SDK_INT>=28)accessibilityPaneTitle="Quick add"
        }
        val actionBlock=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(14),dp(8),dp(14),dp(8))
            background=FitTrackUi.round(activity,if(dark)Color.rgb(18,24,32) else p.surface,20,
                if(dark)Color.rgb(52,62,75) else p.divider)
            elevation=dp(5).toFloat()
            // An unused part of the panel is not an outside-dismiss target.
            isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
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
            if(!ValueAnimator.areAnimatorsEnabled()||!actionBlock.isLaidOut)finish()
            else {
                actionBlock.animate().cancel()
                actionBlock.animate().alpha(0f).translationY(dp(12).toFloat()).setDuration(120)
                    .setInterpolator(android.view.animation.AccelerateInterpolator())
                    .withEndAction{finish()}.start()
            }
        }
        root.setOnClickListener{close()}
        val header=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        val heading=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            addView(FitTrackUi.label(activity,"Quick add",21f).apply{typeface=FitTrackUi.editorialRegular(activity)})
            addView(FitTrackUi.label(activity,"Log activity or review your day",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        }
        header.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        header.addView(FrameLayout(activity).apply{
            contentDescription="Dismiss quick actions";isClickable=true;isFocusable=true
            background=FitTrackUi.ripple(activity,Color.TRANSPARENT,12)
            addView(FitTrackUi.icon(activity,"close",p.secondaryText),FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER))
            setOnClickListener{close()}
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        actionBlock.addView(header,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        val menu=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        items.forEachIndexed{i,item->
            if(i>0)menu.addView(View(activity).apply{setBackgroundColor(p.divider);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},
                LinearLayout.LayoutParams(-1,dp(1)).apply{marginStart=dp(42);marginEnd=dp(5)})
            val row=LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
                minimumHeight=dp(51);setPadding(dp(5),dp(6),dp(5),dp(6))
                background=FitTrackUi.ripple(activity,Color.TRANSPARENT,11)
                isClickable=true;isFocusable=true;contentDescription=item.name
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                setOnClickListener{performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);close(item.name)}
            }
            row.addView(FrameLayout(activity).apply{
                addView(FitTrackUi.icon(activity,item.icon,p.accent),FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },LinearLayout.LayoutParams(dp(32),dp(32)).apply{marginEnd=dp(10)})
            val copy=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL
                addView(FitTrackUi.label(activity,item.name,14.5f,false,true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
                addView(FitTrackUi.label(activity,item.hint,12f,true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},
                    LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            }
            row.addView(copy,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(FitTrackUi.icon(activity,"chevron",p.secondaryText),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginStart=dp(8)})
            menu.addView(row,LinearLayout.LayoutParams(-1,-2))
        }
        // As text grows or the device is short/landscape, retain scrolling rather
        // than reducing the type size or overlapping the system inset/dock.
        lateinit var dock:LinearLayout
        val scroll=object:ScrollView(activity){
            override fun onMeasure(w:Int,h:Int){
                val available=if(View.MeasureSpec.getMode(h)==View.MeasureSpec.UNSPECIFIED)viewportHeight else View.MeasureSpec.getSize(h)
                val maxByHeight=viewportHeight-header.measuredHeight-dock.minimumHeight-dp(32)
                val limit=min((viewportHeight*.60f).toInt(),maxByHeight).coerceAtLeast(dp(48))
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(min(available,limit),View.MeasureSpec.AT_MOST))
            }
        }.apply{isFillViewport=false;isVerticalScrollBarEnabled=false;addView(menu)}
        actionBlock.addView(scroll,LinearLayout.LayoutParams(-1,-2))
        dock=FitTrackBottomNav.overlayBar(activity,current){page->
            if(page=="Close quick add")close() else close(page)
        }
        val stack=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL;clipChildren=false;clipToPadding=false
            addView(actionBlock,LinearLayout.LayoutParams(-1,-2))
            addView(dock,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        // Panel and dock share one bottom anchor. Their measured heights, not
        // hard-coded screen coordinates, determine the gap and prevent overlap.
        root.addView(stack,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply{marginStart=dp(9);marginEnd=dp(9)})
        dialog.setContentView(root)
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.43f);setGravity(Gravity.BOTTOM)
            attributes=attributes.apply{windowAnimations=0}
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener{
            actionBlock.animate().cancel()
            if(openDialogs[activity]?.get()===dialog)openDialogs.remove(activity)
        }
        openDialogs[activity]=WeakReference(dialog)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
        if(ValueAnimator.areAnimatorsEnabled()){
            actionBlock.alpha=0f;actionBlock.translationY=dp(14).toFloat()
            actionBlock.animate().alpha(1f).translationY(0f).setDuration(185)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }
}
