package com.fittrack.healthbridge

import android.app.Activity
import android.view.*
import android.widget.*

object FitScreen {
    /**
     * Polish standard native alerts and option lists without replacing their adapters,
     * callbacks, focus behavior or validation. Custom forms/sheets and system date/
     * time pickers keep the established tint; their owning layout controls the UI.
     */
    fun tint(a:Activity,d:android.app.AlertDialog){
        fun androidView(name:String):View? {
            val id=a.resources.getIdentifier(name,"id","android")
            return if(id==0)null else d.findViewById<View>(id)
        }
        val customPanel=androidView("customPanel")
        val customFrame=androidView("custom") as? ViewGroup
        if(d is android.app.DatePickerDialog || d is android.app.TimePickerDialog ||
            customPanel?.visibility==View.VISIBLE || (customFrame?.childCount?:0)>0){
            legacyTint(a,d)
            return
        }
        val p=FitTrackTheme.palette(a)
        fun dp(n:Int)=FitTrackUi.dp(a,n)
        d.window?.apply{
            setBackgroundDrawable(FitTrackUi.round(a,p.surface,18,p.divider))
            setDimAmount(.50f)
        }
        d.findViewById<TextView>(android.R.id.message)?.apply{
            setTextColor(p.text);textSize=15f;typeface=FitTrackUi.sans(a)
            setLineSpacing(0f,1.13f)
        }
        (androidView("alertTitle") as? TextView)?.apply{
            setTextColor(p.text);textSize=21f;typeface=FitTrackUi.editorial(a)
            setLineSpacing(0f,1.06f)
        }
        styleDialogActions(a,d)
        d.listView?.let { list ->
            // Framework list items are recycled. Keep the adapter and native checked/
            // click state, but style each actual row once as it becomes visible.
            list.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            list.divider=android.graphics.drawable.ColorDrawable(p.divider)
            list.dividerHeight=dp(1)
            list.selector=android.graphics.drawable.StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_pressed),FitTrackUi.round(a,p.elevated,8))
                addState(intArrayOf(android.R.attr.state_focused),FitTrackUi.round(a,p.elevated,8))
                addState(intArrayOf(android.R.attr.state_selected),FitTrackUi.round(a,p.elevated,8))
                addState(intArrayOf(),android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
            val rowColors=android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(p.secondaryText,p.accent,p.text))
            val checkColors=android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(p.secondaryText,p.accent,p.secondaryText))
            val styled=java.util.WeakHashMap<TextView,Boolean>()
            fun styleVisibleRows(){
                for(i in 0 until list.childCount){
                    val row=list.getChildAt(i) as? TextView ?:continue
                    if(styled.put(row,true)!=null)continue
                    row.setTextColor(rowColors);row.typeface=FitTrackUi.sans(a);row.textSize=15f
                    row.setSingleLine(false);row.ellipsize=null;row.maxLines=Int.MAX_VALUE
                    row.gravity=Gravity.CENTER_VERTICAL or Gravity.START
                    row.minHeight=dp(48);row.minimumHeight=dp(48)
                    row.setPaddingRelative(dp(24),dp(7),dp(20),dp(7))
                    row.layoutParams?.let{params->
                        if(params.height!=ViewGroup.LayoutParams.WRAP_CONTENT){
                            params.height=ViewGroup.LayoutParams.WRAP_CONTENT
                            row.layoutParams=params
                        }
                    }
                    if(row is CheckedTextView)row.checkMarkTintList=checkColors
                }
            }
            styleVisibleRows()
            val observer=list.viewTreeObserver
            val listener=ViewTreeObserver.OnPreDrawListener{styleVisibleRows();true}
            if(observer.isAlive)observer.addOnPreDrawListener(listener)
            list.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
                override fun onViewAttachedToWindow(v:View){}
                override fun onViewDetachedFromWindow(v:View){
                    if(observer.isAlive)observer.removeOnPreDrawListener(listener)
                    list.removeOnAttachStateChangeListener(this)
                    styled.clear()
                }
            })
        }
    }

    private fun legacyTint(a:Activity,d:android.app.AlertDialog){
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
        if(d is android.app.DatePickerDialog || d is android.app.TimePickerDialog){
            // Keep established picker theme; native picker actions are not reparented.
            for(i in -3..-1)d.getButton(i)?.apply{
                setTextColor(if(i==-1)p.background else p.text)
                isAllCaps=false;textSize=14f
                minHeight=FitTrackUi.dp(a,48)
                background=FitTrackUi.ripple(a,if(i==-1)p.accent else p.elevated,13,p.divider)
                setPadding(FitTrackUi.dp(a,12),FitTrackUi.dp(a,6),FitTrackUi.dp(a,12),FitTrackUi.dp(a,6))
            }
        }else styleDialogActions(a,d)
    }

    /** Actual action views keep their native IDs, callbacks and enabled/validation state.
     * Only the app-owned footer layout is normalized. */
    private fun styleDialogActions(a:Activity,d:android.app.AlertDialog){
        val p=FitTrackTheme.palette(a)
        val actions=listOf(android.app.AlertDialog.BUTTON_NEUTRAL,
            android.app.AlertDialog.BUTTON_NEGATIVE,android.app.AlertDialog.BUTTON_POSITIVE)
            .mapNotNull{ id->d.getButton(id)?.takeIf{it.visibility==View.VISIBLE}?.also{button->
                val primary=id==android.app.AlertDialog.BUTTON_POSITIVE
                button.setTextColor(android.content.res.ColorStateList(
                    arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),
                    intArrayOf(p.secondaryText,if(primary)p.background else p.text)))
                button.typeface=FitTrackUi.sans(a,primary)
                button.isAllCaps=false;button.backgroundTintList=null
                button.stateListAnimator=null;button.elevation=0f
                button.background=android.graphics.drawable.StateListDrawable().apply{
                    addState(intArrayOf(-android.R.attr.state_enabled),FitTrackUi.round(a,p.elevated,12,p.divider))
                    addState(intArrayOf(),FitTrackUi.ripple(a,if(primary)p.accent else p.elevated,12,p.divider))
                }
            }}
        if(actions.isEmpty())return
        val nativeRow=actions.first().parent as? LinearLayout
        if(nativeRow==null||actions.any{it.parent!==nativeRow})return
        // A framework ButtonBarLayout can stack or reorder its child buttons. Give it
        // a single, app-owned row instead, preserving every actual visible Button.
        if(nativeRow.tag=="fittrack-dialog-actions")return
        // Remove the framework's invisible weight spacer too, so its automatic
        // stacking cannot reintroduce empty space on a subsequent layout pass.
        nativeRow.removeAllViews()
        nativeRow.setPadding(0,0,0,0)
        nativeRow.minimumHeight=0
        val footer=LinearLayout(a).apply{
            tag="fittrack-dialog-actions"
            val inset=FitTrackUi.dp(a,12)
            setPadding(inset,FitTrackUi.dp(a,8),inset,inset)
        }
        nativeRow.addView(footer,LinearLayout.LayoutParams(-1,-2))
        compactDialogActions(a,footer,actions)
    }

    /** Fourteen-sp labels, comfortable minimum touch target and a real ten-dp gap.
     * Stack at narrow widths/large text rather than squeeze or truncate action labels. */
    fun compactDialogActions(a:Activity,row:LinearLayout,actions:List<TextView>){
        if(actions.isEmpty())return
        fun dp(v:Int)=FitTrackUi.dp(a,v)
        actions.forEach{v->
            v.textSize=14f;v.gravity=Gravity.CENTER
            v.setSingleLine(false);v.ellipsize=null;v.maxLines=Int.MAX_VALUE
            v.minHeight=dp(48);v.minimumHeight=dp(48);v.minWidth=dp(48)
            v.setPaddingRelative(dp(10),dp(5),dp(10),dp(5))
        }
        val longest=actions.maxOf{it.paint.measureText(it.text.toString())}+dp(20)
        val safeWidth=dp(minOf(a.resources.configuration.screenWidthDp,380)-64)
        val stack=actions.size>1&&(a.resources.configuration.fontScale>1.30f||
            longest*actions.size+dp(10)*(actions.size-1)>safeWidth)
        row.orientation=if(stack)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        row.gravity=Gravity.CENTER_VERTICAL or Gravity.END
        row.removeAllViews()
        actions.forEachIndexed{i,view->
            val params=when{
                stack->LinearLayout.LayoutParams(-1,-2).apply{if(i>0)topMargin=dp(10)}
                actions.size==1->LinearLayout.LayoutParams(-2,-2)
                else->LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(10)}
            }
            row.addView(view,params)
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
