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
        val rowHeight=if(compact)dp(48) else dp(39)-1
        val title=FitTrackUi.label(activity,"Quick add",if(compact)22f else 19.3f,false,false).apply{
            typeface=if(compact)FitTrackUi.editorialRegular(activity) else FitTrackUi.overlaySerif(activity);gravity=Gravity.CENTER
        }
        actionBlock.addView(title,LinearLayout.LayoutParams(-1,dp(30)).apply{bottomMargin=dp(3)})
        val menu=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding((metrics.widthPixels*.295f).toInt(),0,(metrics.widthPixels*.089f).toInt(),0)
        }
        items.forEachIndexed{i,item->
            val row=LinearLayout(activity).apply{
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
                isClickable=true;isFocusable=true;contentDescription=item.name
                setOnClickListener{performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);close(item.name)}
            }
            val disc=FrameLayout(activity).apply{
                background=FitTrackUi.round(activity,p.accent,100)
                addView(FitTrackUi.icon(activity,item.icon,referenceInk),FrameLayout.LayoutParams(dp(25),dp(25),Gravity.CENTER))
            }
            row.addView(disc,LinearLayout.LayoutParams(rowHeight,rowHeight).apply{marginEnd=dp(10)})
            val pill=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(if(compact)10 else 11),dp(3),dp(10),dp(3))
                background=FitTrackUi.round(activity,p.elevated,30,referenceOutline)
                addView(FitTrackUi.label(activity,item.name,if(compact)11.5f else 11.65f,false,true).apply{
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    if(!compact)typeface=FitTrackUi.overlaySans(activity,true)
                    maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                })
                addView(FitTrackUi.label(activity,item.hint,if(compact)9.5f else 8.85f,true).apply{
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    if(!compact)typeface=FitTrackUi.overlaySans(activity)
                    maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
                })
            }
            row.addView(pill,LinearLayout.LayoutParams(0,rowHeight-dp(3),1f))
            menu.addView(row,LinearLayout.LayoutParams(-1,rowHeight).apply{if(i>0)topMargin=dp(if(compact)5 else 12)})
        }
        val scroll=ScrollView(activity).apply{
            isFillViewport=false;isVerticalScrollBarEnabled=false;addView(menu)
        }
        val availableHeight=(metrics.heightPixels*.39f).toInt()
        actionBlock.addView(scroll,LinearLayout.LayoutParams(-1,min(availableHeight,rowHeight*items.size+dp(if(compact)5 else 12)*(items.size-1))))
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
