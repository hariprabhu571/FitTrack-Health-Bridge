package com.fittrack.healthbridge

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Reference-matched table for actual local tape entries, with legacy-compatible history. */
class BodyMeasurementsActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

    private val prefs by lazy{getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE)}
    private val ui by lazy{BodyPageUi(this)}
    private val palette get()=FitTrackTheme.palette(this)
    private val fields=linkedMapOf<String,EditText>()
    private val priorLabels=linkedMapOf<String,TextView>()
    private val deltaLabels=linkedMapOf<String,TextView>()
    private val items=listOf("neck" to "Neck","chest" to "Chest","waist" to "Waist","hip" to "Hip",
        "upper_arm" to "Upper Arm","thigh" to "Thigh","wrist" to "Wrist","calf" to "Calf")
    private lateinit var lastSaved:TextView
    private lateinit var lastTime:TextView
    private lateinit var previousDate:TextView
    private lateinit var previousDays:TextView
    private lateinit var currentHeader:TextView
    private lateinit var previousHeader:TextView
    private lateinit var ratioValue:TextView
    private lateinit var ratioChange:TextView
    private lateinit var previousRatio:TextView
    private lateinit var current: TapeSnapshot
    private var previous:TapeSnapshot?=null
    private var bind=false
    private lateinit var recent:LinearLayout
    private lateinit var saveButton:TextView
    private var screen:ScrollView?=null
    private fun dp(n:Int)=ui.dp(n)
    private fun value(v:Float?,digits:Int=1)=ui.number(v,digits)
    // Ref 14 is intentionally dense. Large font/touch exploration keeps 48dp form targets.
    private val compact:Boolean get()=resources.configuration.screenWidthDp>=360 &&
        resources.configuration.fontScale<=1.12f &&
        !(getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager).isTouchExplorationEnabled
    private val rowHeight:Int get()=if(compact)46 else 56
    // At 1080px reference density the evenly spaced table rows need one extra px.
    private val rowHeightPx:Int get()=dp(rowHeight)+(if(compact) (resources.displayMetrics.density*.35f).toInt().coerceAtLeast(1) else 0)
    private val formAccent:Int get()=if(FitTrackTheme.isDark(this))Color.rgb(165,145,229) else Color.rgb(119,101,169)

    override fun onCreate(savedInstanceState:Bundle?) {
        if(FitTrackTheme.isDark(this))setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        current=TapeHistory.current(prefs);previous=TapeHistory.read(prefs).firstOrNull{it.timestamp<current.timestamp}
        val root=ui.col().apply{setPadding(0,0,0,dp(12))}
        ui.editorialHeader(root,"Tape Measurements","")

        // Reference 14: paired saved-set dates, then compact editable previous/current/change table.
        val overview=ui.card(13,7).apply{setPadding(dp(15),dp(7),dp(15),dp(7))}
        val dates=ui.row()
        fun dateColumn(icon:String,title:String):Pair<LinearLayout,Pair<TextView,TextView>> {
            val cell=ui.row().apply{minimumHeight=dp(if(compact)43 else 48)}
            val tapeIcon=icon=="tape"
            if(!tapeIcon)cell.setPadding(dp(12),0,0,0)
            cell.addView(if(tapeIcon)ui.referenceIcon("tape_reel",formAccent) else FitTrackUi.icon(this,"calendar",palette.secondaryText),
                LinearLayout.LayoutParams(dp(if(tapeIcon)27 else 18),dp(if(tapeIcon)27 else 18)).apply{marginEnd=dp(if(tapeIcon)16 else 11)})
            val content=ui.col()
            ui.add(content,ui.text(title,12.5f,true))
            val heading=ui.text("",16f,false,true).apply{
                if(compact){
                    maxLines=2
                }
            }
            ui.add(content,heading,2)
            val caption=ui.text("",11.5f,true)
            ui.add(content,caption,2)
            cell.addView(content,LinearLayout.LayoutParams(0,-2,1f))
            return cell to (heading to caption)
        }
        val first=dateColumn("tape","Last Saved");lastSaved=first.second.first;lastTime=first.second.second
        val second=dateColumn("timeline","Previous");previousDate=second.second.first;previousDays=second.second.second
        dates.addView(first.first,ui.weight(1.13f));ui.divider(dates,40);dates.addView(second.first,ui.weight(.87f))
        ui.add(overview,dates)
        ui.add(root,overview,11)

        val table=ui.card(12,6).apply{setPadding(dp(11),dp(if(compact)4 else 6),dp(11),dp(6))}
        val header=ui.row().apply{
            minimumHeight=dp(if(compact)40 else 48)
            if(FitTrackTheme.isDark(this@BodyMeasurementsActivity))background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(23,27,34),Color.rgb(14,17,22))).apply{cornerRadius=dp(7).toFloat()}
        }
        header.addView(ui.text("Measurement (cm)",12f).apply{setPadding(dp(4),0,0,0);if(compact)textScaleX=.95f},LinearLayout.LayoutParams(0,-2,1.18f))
        val prevHead=ui.col().apply{gravity=Gravity.CENTER}
        prevHead.addView(ui.text("Previous",12.5f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
        previousHeader=ui.text("",11f,true).apply{gravity=Gravity.CENTER}
        prevHead.addView(previousHeader,LinearLayout.LayoutParams(-1,-2))
        header.addView(prevHead,LinearLayout.LayoutParams(0,-2,.92f))
        val currentHead=ui.col().apply{gravity=Gravity.CENTER}
        currentHead.addView(ui.text("Current",12.5f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
        currentHeader=ui.text("",11f,true).apply{gravity=Gravity.CENTER}
        currentHead.addView(currentHeader,LinearLayout.LayoutParams(-1,-2))
        header.addView(currentHead,LinearLayout.LayoutParams(0,-2,.98f))
        header.addView(ui.text("Change",12.5f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,.98f))
        ui.add(table,header)
        items.forEach{(key,title)->
            ui.line(table)
            val line=ui.row().apply{minimumHeight=rowHeightPx;setPadding(0,dp(2),0,dp(2))}
            line.addView(ui.text(title,14f).apply{
                setPadding(dp(6),0,0,0);typeface=android.graphics.Typeface.create(FitTrackUi.sans(this@BodyMeasurementsActivity,false),500,false)
            },LinearLayout.LayoutParams(0,-2,1.18f))
            val previousText=ui.text("",15f).apply{gravity=Gravity.CENTER;if(compact)textScaleX=.94f}
            line.addView(previousText,LinearLayout.LayoutParams(0,-2,.92f))
            priorLabels[key]=previousText
            val field=EditText(this).apply{
                inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setSingleLine(true);setTextColor(palette.text);setHintTextColor(palette.secondaryText)
                textSize=15f;typeface=FitTrackUi.sans(this@BodyMeasurementsActivity,true)
                hint="—";contentDescription="$title in centimeters";gravity=Gravity.CENTER
                includeFontPadding=false
                minHeight=rowHeightPx-dp(4);minimumHeight=rowHeightPx-dp(4)
                if(compact)textScaleX=.92f
                val fieldSurface=if(FitTrackTheme.isDark(this@BodyMeasurementsActivity))GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,intArrayOf(Color.rgb(29,31,37),Color.rgb(19,22,28))
                ).apply{cornerRadius=dp(8).toFloat();setStroke((resources.displayMetrics.density*.72f).toInt().coerceAtLeast(1),Color.rgb(137,128,190))}
                else FitTrackUi.round(this@BodyMeasurementsActivity,palette.elevated,8,formAccent)
                background=InsetDrawable(fieldSurface,0,dp(3),0,dp(3))
                val pencil=FieldPencil(formAccent).apply{val size=dp(if(compact)10 else 12);setBounds(0,0,size,size)}
                setCompoundDrawables(null,null,pencil,null)
                // Background assignment resets padding from its InsetDrawable, so set it last.
                setPadding(dp(6),0,dp(if(compact)10 else 9),0)
                compoundDrawablePadding=dp(2)
                setText(current.values[key]?.let{value(it)}.orEmpty())
                addTextChangedListener(object:TextWatcher{
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(!bind)renderDraft()}
                    override fun afterTextChanged(s:Editable?){}
                })
            }
            fields[key]=field
            line.addView(field,LinearLayout.LayoutParams(0,-2,.98f).apply{marginStart=dp(3);marginEnd=dp(3)})
            // The entire row focuses the field, not just its small visible editor.
            line.isClickable=true;line.setOnClickListener{
                field.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT)
            }
            val change=ui.text("",12.5f,true).apply{gravity=Gravity.END;setPadding(dp(3),0,dp(if(compact)7 else 0),0)}
            deltaLabels[key]=change
            line.addView(change,LinearLayout.LayoutParams(0,-2,.98f))
            ui.add(table,line)
        }
        ui.add(root,table,8)

        val ratio=ui.card(13,7).apply{
            val vertical=if(Demo.enabled(this@BodyMeasurementsActivity)) {if(compact)4 else 5} else 7
            setPadding(dp(15),dp(vertical),dp(15),dp(vertical))
        }
        val ratioRow=ui.row()
        ratioRow.addView(ui.referenceIcon("balance",palette.secondaryText),LinearLayout.LayoutParams(dp(25),dp(25)).apply{marginEnd=dp(14)})
        val left=ui.col()
        ui.add(left,ui.text("Waist-to-Hip Ratio",13f,true))
        val ratioScore=ui.row()
        ratioValue=ui.text("—",22f,false,true);ratioScore.addView(ratioValue)
        ratioChange=ui.text("",13.5f,true);ratioScore.addView(ratioChange,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(5)})
        ui.add(left,ratioScore,3)
        ratioRow.addView(left,ui.weight(.84f))
        ui.divider(ratioRow,37)
        val ref=ui.col().apply{setPadding(dp(13),0,0,0)}
        val demoReference=Demo.enabled(this)
        ui.add(ref,ui.text(if(demoReference)"Reference (Demo)" else "Previous set",12.5f,true))
        previousRatio=ui.text("—",if(demoReference)15f else 18f,false,true)
        ui.add(ref,previousRatio,3)
        // This exact sample goal exists only in the explicitly synthetic reference scenario.
        if(demoReference)ui.add(ref,ui.text("Target ≤ "+value(BodyReferenceFixture.ratioTarget,2),11.5f,true),2)
        ratioRow.addView(ref,ui.weight(.82f))
        ui.add(ratio,ratioRow)
        ui.add(root,ratio,if(compact)6 else 8)
        saveButton=ui.action("✓  Save Measurements","Save measurements",true){save()}
        saveButton.textSize=16f
        if(compact){saveButton.typeface=android.graphics.Typeface.create(FitTrackUi.sans(this,false),600,false);saveButton.textScaleX=.93f}
        val dark=FitTrackTheme.isDark(this)
        val gradient=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,if(dark)
            intArrayOf(Color.rgb(171,158,250),Color.rgb(160,149,247),Color.rgb(154,145,246))
            else intArrayOf(Color.rgb(113,92,176),Color.rgb(90,73,149))
        ).apply{cornerRadius=dp(11).toFloat();setStroke(dp(1),formAccent)}
        saveButton.background=InsetDrawable(RippleDrawable(ColorStateList.valueOf(0x33000000),gradient,null),dp(3),dp(6),dp(3),dp(6))
        ui.add(root,saveButton,3)

        recent=ui.card(13,10).apply{setPadding(dp(10),dp(if(compact)3 else 6),dp(10),dp(if(compact)5 else 6))}
        ui.add(root,recent,4)
        ui.add(root,ui.text(if(Demo.enabled(this))"ⓘ  DEMO data only. Not a medical diagnosis or health advice."
            else "ⓘ  Tape measurements are not a medical diagnosis or health advice.",11f,true).apply{gravity=Gravity.CENTER},10)

        bind=true
        renderSaved()
        bind=false
        screen=ui.shell(root)
        FitTrackTheme.fadeIn(root)
    }

    /** Native outline-pencil marker retained inside each editable cell. */
    private class FieldPencil(private val tint:Int):Drawable(){
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=tint;style=Paint.Style.STROKE;strokeWidth=1.7f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
        }
        override fun draw(canvas:Canvas){
            canvas.save();canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
            canvas.scale(bounds.width()/24f,bounds.height()/24f)
            val path=Path().apply{moveTo(3f,21f);lineTo(4f,16f);lineTo(17f,3f);lineTo(21f,7f);lineTo(8f,20f);close()}
            canvas.drawPath(path,pen);canvas.drawLine(14f,6f,18f,10f,pen);canvas.restore()
        }
        override fun setAlpha(alpha:Int){pen.alpha=alpha;invalidateSelf()}
        override fun setColorFilter(filter:ColorFilter?){pen.colorFilter=filter;invalidateSelf()}
        @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
    }

    private fun parse(field:EditText):Float?{
        val raw=field.text.toString().trim().replace(',','.')
        if(raw.isEmpty())return null
        return raw.toFloatOrNull()?.takeIf{it.isFinite()&&it>0f&&it<=300f}
    }

    private fun draft()=fields.mapNotNull{(key,field)->parse(field)?.let{key to it}}.toMap()

    private fun renderDraft(){
        if(!::ratioValue.isInitialized)return
        val draft=draft()
        currentHeader.text=if(draft!=current.values)"Editing" else ui.date(current.timestamp)
        val prior=previous?.values.orEmpty()
        // Exact reference sample styling is demo-only; actual/unmatched changes remain neutral.
        val demo=Demo.enabled(this)
        fun changeColor(key:String,v:Float?,p:Float?) = if(demo&&BodyReferenceFixture.isSampleDecrease(key,v,p))
            palette.success else palette.secondaryText
        for((key,_) in items){
            priorLabels[key]?.text=value(prior[key])
            deltaLabels[key]?.apply{
                text=ui.delta(draft[key],prior[key])
                setTextColor(changeColor(key,draft[key],prior[key]))
            }
        }
        val rr=ui.ratio(draft); val pr=ui.ratio(prior)
        ratioValue.text=value(rr,2);ratioChange.text=ui.delta(rr,pr,"",2)
        ratioChange.setTextColor(changeColor("ratio",rr,pr))
        previousRatio.text=value(if(demo)BodyReferenceFixture.ratioTarget else pr,2)
        if(draft!=current.values)saveButton.contentDescription="Save measurements"
    }

    private fun renderSaved(){
        current=TapeHistory.current(prefs)
        val history=TapeHistory.read(prefs)
        previous=history.firstOrNull{it.timestamp<current.timestamp}
        lastSaved.text=ui.date(current.timestamp)
        lastTime.text=if(current.timestamp>0)"${ui.time(current.timestamp)} · Manual entry" else "No saved set"
        previousDate.text=ui.date(previous?.timestamp?:0L)
        previousDays.setTextColor(palette.secondaryText)
        previousDays.text=previous?.timestamp?.takeIf{it>0L}?.let{ms->
            val days=ChronoUnit.DAYS.between(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate(),Demo.today(this@BodyMeasurementsActivity))
            if(Demo.enabled(this)&&days==7L)previousDays.setTextColor(palette.success)
            when{days==0L->"Today";days>0L->"$days days ago";else->ui.time(ms)}
        }?:"No previous set"
        previousHeader.text=ui.date(previous?.timestamp?:0L)
        renderDraft()
        recent.removeAllViews()
        val title=ui.row()
        title.addView(ui.referenceIcon("history",formAccent),LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginEnd=dp(7)})
        title.addView(ui.text("History (Recent)",14.5f),ui.weight())
        ui.add(recent,title)
        ui.line(recent)
        if(history.isEmpty())ui.add(recent,ui.text("No saved measurement sets",12f,true),8)
        else{
            val list=ui.col()
            history.forEachIndexed{index,item->
                val rowContainer=ui.col()
                if(index>0)ui.line(rowContainer)
                ui.add(rowContainer,historyRow(item),3)
                ui.add(list,rowContainer)
            }
            if(history.size<=15)ui.add(recent,list)
            else ui.add(recent,TapeHistoryViewport().apply{
                isFillViewport=false;isVerticalScrollBarEnabled=true;isNestedScrollingEnabled=true
                contentDescription="Tape history, ${history.size} saved sets, scroll for older records"
                addView(list,android.widget.FrameLayout.LayoutParams(-1,-2))
            })
        }
    }

    /** First 15 rows' actual measured height, including wrapped labels and dividers.
     * All older rows remain accessible within the nested viewport. */
    private inner class TapeHistoryViewport:ScrollView(this@BodyMeasurementsActivity){
        override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            val list=getChildAt(0) as? LinearLayout?:return
            if(list.childCount<=15)return
            val cap=(0 until 15).sumOf{index->
                val child=list.getChildAt(index)
                val lp=child.layoutParams as? LinearLayout.LayoutParams
                child.measuredHeight+(lp?.topMargin?:0)+(lp?.bottomMargin?:0)
            }+list.paddingTop+list.paddingBottom+paddingTop+paddingBottom
            if(cap<=0)return
            val mode=View.MeasureSpec.getMode(heightMeasureSpec)
            val allowed=if(mode==View.MeasureSpec.UNSPECIFIED)cap else minOf(cap,View.MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(allowed,View.MeasureSpec.EXACTLY))
        }
    }

    private fun historyRow(item:TapeSnapshot)=ui.row().apply{
        setPadding(dp(9),0,dp(3),0)
        minimumHeight=dp(if(compact)48 else 56);isClickable=true;isFocusable=true
        contentDescription="Tape measurement set "+ui.date(item.timestamp)+" · "+ui.time(item.timestamp)+
            " · Waist "+(item.values["waist"]?.let{value(it)+" cm"}?:"not recorded")+
            " · Hip "+(item.values["hip"]?.let{value(it)+" cm"}?:"not recorded")+
            " · WHR "+value(ui.ratio(item.values),2)
        setOnClickListener{showSnapshot(item)}
        val date=ui.col()
        ui.add(date,ui.text(ui.date(item.timestamp),13.5f,false,true).apply{if(compact)textScaleX=.9f});ui.add(date,ui.text(ui.time(item.timestamp),12.5f,true),3)
        addView(date,ui.weight(1.03f));ui.divider(this,34)
        fun cell(title:String,v:String){
            val col=ui.col()
            ui.add(col,ui.text(title,12f,true))
            ui.add(col,ui.text(v,13.5f,false,true),3)
            addView(col,ui.weight())
        }
        cell("Waist",item.values["waist"]?.let{value(it)+" cm"}?:"—")
        cell("Hip",item.values["hip"]?.let{value(it)+" cm"}?:"—")
        cell("WHR",value(ui.ratio(item.values),2))
        addView(ui.text("›",20f,true))
    }

    private fun showSnapshot(item:TapeSnapshot){
        val details=items.map{(key,title)->"$title   "+(item.values[key]?.let{value(it)+" cm"}?:"Not recorded")}
        val dialog=AlertDialog.Builder(this).setTitle(ui.date(item.timestamp)+" · "+ui.time(item.timestamp))
            .setMessage(details.joinToString("\n")+"\n\nWaist-to-hip ratio: "+value(ui.ratio(item.values),2))
            .setPositiveButton("Close",null).show()
        FitScreen.tint(this,dialog)
    }

    private fun save(){
        for((_,field) in fields){
            if(field.text.isNotBlank()&&parse(field)==null){
                field.error="Enter a valid circumference between 0 and 300 cm";field.requestFocus();return
            }
        }
        val changed=TapeHistory.save(prefs,draft(),Demo.now(this))
        renderSaved()
        saveButton.contentDescription="Save measurements"
        lastSaved.contentDescription=if(changed)"Saved locally · "+ui.date(current.timestamp) else "No changes · "+ui.date(current.timestamp)
        Toast.makeText(this,if(changed)"Saved locally." else "No changes to save.",Toast.LENGTH_SHORT).show()
        // Show the new saved-set date after committing; preserve the form and history.
        screen?.smoothScrollTo(0,0)
    }
}
