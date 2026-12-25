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

/** Reference-matched six floating pills. The actual current screen remains visible behind the scrim. */
object FitTrackQuickActions {
    private data class Item(val name:String,val icon:String,val hint:String)
    private val openDialogs=WeakHashMap<Activity,WeakReference<Dialog>>()
    private val items=listOf(
        Item("Measure","measure","Live or manual"),
        Item("Meal","nutrition","Nutrition log"),
        Item("Water","water","Hydration"),
        Item("Workout","workout","Activity log"),
        Item("Sleep","moonfill","Sleep log"),
        Item("Habit","habitcheck","Check in")
    )
    fun show(activity:Activity,current:String=FitTrackBottomNav.defaultCurrent(activity),navigate:(String)->Unit){
        if(activity.isFinishing||activity.isDestroyed||openDialogs[activity]?.get()?.isShowing==true)return
        val p=FitTrackTheme.palette(activity)
        val referenceInk=if(FitTrackTheme.isDark(activity))Color.rgb(16,32,49) else p.background
        val referenceOutline=if(FitTrackTheme.isDark(activity))Color.rgb(52,67,82) else p.divider
        fun dp(n:Int)=FitTrackUi.dp(activity,n)
        val metrics=activity.resources.displayMetrics
        val compact=metrics.widthPixels/metrics.density<350 || activity.resources.configuration.fontScale>1.15f
        val dialog=Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle("Quick add")
        dialog.setCancelable(true)
        val root=FrameLayout(activity).apply{
            setBackgroundColor(Color.TRANSPARENT);clipChildren=false;clipToPadding=false
            if(android.os.Build.VERSION.SDK_INT>=28)accessibilityPaneTitle="Quick add"
        }
        var closing=false
        val actionBlock=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
        fun close(action:String?=null){
            if(closing)return
            closing=true
            fun finish(){
                if(!dialog.isShowing)return
                dialog.dismiss()
                if(action!=null&&!activity.isFinishing&&!activity.isDestroyed)navigate(action)
            }
            if(!ValueAnimator.areAnimatorsEnabled()||!actionBlock.isLaidOut)finish()
            else actionBlock.animate().alpha(0f).translationY(dp(8).toFloat()).setDuration(120).withEndAction{finish()}.start()
        }
        root.setOnClickListener{close()}
        val rowHeight=if(compact)dp(Math.round(50f*activity.resources.configuration.fontScale.coerceIn(1f,1.65f))) else dp(45)
        val title=FitTrackUi.label(activity,"Quick add",if(compact)22f else 19.3f,false,false).apply{
            typeface=if(compact)FitTrackUi.editorialRegular(activity) else FitTrackUi.overlaySerif(activity);gravity=Gravity.CENTER;minimumHeight=dp(30)
        }
        actionBlock.addView(title,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
        val menu=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding((metrics.widthPixels*(if(compact).10f else .245f)).toInt(),0,(metrics.widthPixels*(if(compact).055f else .075f)).toInt(),0)
        }
        items.forEachIndexed{i,item->
            val row=LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;minimumHeight=rowHeight
                isClickable=true;isFocusable=true;contentDescription=item.name
                setOnClickListener{performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);close(item.name)}
            }
            val disc=FrameLayout(activity).apply{
                background=FitTrackUi.round(activity,p.accent,100)
                addView(FitTrackUi.icon(activity,item.icon,referenceInk),FrameLayout.LayoutParams(dp(28),dp(28),Gravity.CENTER))
            }
            row.addView(disc,LinearLayout.LayoutParams(rowHeight,rowHeight).apply{marginEnd=dp(10)})
            val pill=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(if(compact)11 else 12),dp(5),dp(11),dp(5));minimumHeight=rowHeight-dp(3)
                background=FitTrackUi.round(activity,p.elevated,30,referenceOutline)
                addView(FitTrackUi.label(activity,item.name,13.2f,false,true).apply{
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    if(!compact)typeface=FitTrackUi.overlaySans(activity,true)
                    if(!compact){maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
                })
                addView(FitTrackUi.label(activity,item.hint,10.5f,true).apply{
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    if(!compact)typeface=FitTrackUi.overlaySans(activity)
                    if(!compact){maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
                })
            }
            row.addView(pill,LinearLayout.LayoutParams(0,-2,1f))
            menu.addView(row,LinearLayout.LayoutParams(-1,-2).apply{if(i>0)topMargin=dp(if(compact)6 else 10)})
        }
        val scroll=ScrollView(activity).apply{
            isFillViewport=false;isVerticalScrollBarEnabled=false;addView(menu)
        }
        val availableHeight=(metrics.heightPixels*(if(compact).54f else .48f)).toInt()
        actionBlock.addView(scroll,LinearLayout.LayoutParams(-1,min(availableHeight,rowHeight*items.size+dp(if(compact)6 else 10)*(items.size-1))))
        root.addView(actionBlock,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply{
            bottomMargin=dp(if(compact)94 else 140)
        })
        val dock=FitTrackBottomNav.overlayBar(activity,current){page->
            if(page=="Close quick add")close() else close(page)
        }
        root.addView(dock,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM).apply{marginStart=dp(9);marginEnd=dp(9)})
        dialog.setContentView(root)
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.545f);setGravity(Gravity.BOTTOM)
            attributes=attributes.apply{windowAnimations=0}
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnDismissListener{if(openDialogs[activity]?.get()===dialog)openDialogs.remove(activity)}
        openDialogs[activity]=WeakReference(dialog)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
        if(ValueAnimator.areAnimatorsEnabled()){
            actionBlock.alpha=0f;actionBlock.translationY=dp(12).toFloat()
            actionBlock.animate().alpha(1f).translationY(0f).setDuration(200).start()
        }
    }
}
