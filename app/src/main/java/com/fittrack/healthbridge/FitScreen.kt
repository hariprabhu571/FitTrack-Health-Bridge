package com.fittrack.healthbridge

import android.app.Activity
import android.view.*
import android.widget.*

object FitScreen {
    fun tint(a:Activity,d:android.app.AlertDialog){
        val p=FitTrackTheme.palette(a)
        val win=d.window
        win?.setBackgroundDrawable(FitTrackUi.round(a,p.surface,24,p.divider))
        win?.setDimAmount(.58f)
        val message=d.findViewById<TextView>(android.R.id.message)
        message?.apply{setTextColor(p.text);textSize=15f;setLineSpacing(0f,1.12f)}
        val titleId=a.resources.getIdentifier("alertTitle","id","android")
        if(titleId!=0)d.findViewById<TextView>(titleId)?.apply{
            setTextColor(p.text);textSize=20f;typeface=android.graphics.Typeface.create("sans-serif-medium",0)
        }
        for(i in -3..-1)d.getButton(i)?.apply{
            setTextColor(if(i==-1)p.background else p.text)
            isAllCaps=false; textSize=14f
            minHeight=FitTrackUi.dp(a,48)
            background=FitTrackUi.ripple(a,if(i==-1)p.accent else p.elevated,13,p.divider)
            setPadding(FitTrackUi.dp(a,12),FitTrackUi.dp(a,6),FitTrackUi.dp(a,12),FitTrackUi.dp(a,6))
        }
    }
    fun insets(a:Activity,root:View){
        val p=FitTrackTheme.palette(a)
        a.window.statusBarColor=p.background;a.window.navigationBarColor=p.background
        a.window.decorView.systemUiVisibility=if(FitTrackTheme.isDark(a))0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if(android.os.Build.VERSION.SDK_INT>=30){
            a.window.setDecorFitsSystemWindows(false)
            val x=root.paddingLeft;val y=root.paddingTop;val b=root.paddingBottom
            root.setOnApplyWindowInsetsListener{v,i->
                val bars=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(x+bars.left,y+bars.top,x+bars.right,b+bars.bottom);i
            }
        }
    }
    /** Prevent scroll content from drawing into the separate persistent navigation dock. */
    fun clipScrollViewport(scroll:ScrollView){
        scroll.clipChildren=true;scroll.clipToPadding=true
        scroll.addOnLayoutChangeListener{v,_,_,_,_,_,_,_,_->
            v.clipBounds=android.graphics.Rect(0,0,v.width,v.height)
        }
    }
    fun show(a:Activity,title:String,body:LinearLayout){
        val p=FitTrackTheme.palette(a)
        fun dp(x:Int)=FitTrackUi.dp(a,x)
        val root=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;background=FitTrackTheme.pageBackground(p);clipChildren=false;clipToPadding=true;setPadding(dp(9),0,dp(9),0)}
        insets(a,root)
        root.addView(FitTrackUi.brandHeader(a))
        val header=LinearLayout(a).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(6),0,dp(6),dp(4))}
        header.addView(FitTrackUi.iconButton(a,"back","Back"){a.finish()},LinearLayout.LayoutParams(dp(36),dp(36)))
        header.addView(FitTrackUi.label(a,title,26f,false,true).apply{typeface=FitTrackUi.editorial(a)},LinearLayout.LayoutParams(0,-2,1f))
        root.addView(header)
        body.setPadding(dp(6),0,dp(6),dp(12))
        root.addView(ScrollView(a).apply{isVerticalScrollBarEnabled=false;addView(body);clipScrollViewport(this)},LinearLayout.LayoutParams(-1,0,1f))
        root.addView(FitTrackBottomNav.create(a),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        a.setContentView(root)
        FitTrackTheme.fadeIn(body)
    }
    fun style(a:Activity,layout:LinearLayout){
        val p=FitTrackTheme.palette(a)
        fun dp(x:Int)=FitTrackUi.dp(a,x)
        for(i in 0 until layout.childCount){
            val v=layout.getChildAt(i)
            if(v is TextView){v.setTextColor(p.text);v.setHintTextColor(p.secondaryText)}
            if(v is CheckBox)v.buttonTintList=android.content.res.ColorStateList.valueOf(p.accent)
            if(v is Button || v is EditText || v is Spinner){
                v.backgroundTintList=null
                v.background=FitTrackUi.ripple(a,p.surface,14,p.divider)
                v.minimumHeight=dp(48);v.setPadding(dp(14),dp(8),dp(14),dp(8))
                if(v is Button){v.isAllCaps=false;v.textSize=15f}
            }
            v.layoutParams=LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)}
        }
    }
}
