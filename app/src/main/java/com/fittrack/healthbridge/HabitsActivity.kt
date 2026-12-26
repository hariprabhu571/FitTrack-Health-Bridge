package com.fittrack.healthbridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

class HabitsActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

    private val p get() = FitTrackTheme.palette(this)
    private val today get() = Demo.today(this)
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy")
    private lateinit var content: LinearLayout
    private var detailId: String? = null
    private var showArchived = false
    private var range = 0
    private var customEnd: LocalDate? = null
    private var month = YearMonth.now()
    private var overviewPeriod = 0 // daily/weekly/monthly
    private var selectedHabitDate:LocalDate?=null
    private var overviewDate=LocalDate.now()
    private var detailMonth=YearMonth.now()
    private var selectedDayPanel:View?=null
    private var revealSelectedDay=false
    private var showSelectedDay=false
    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private fun label(textValue: String, size: Float = 15f, secondary: Boolean = false, bold: Boolean = false) =
        TextView(this).apply {
            text = textValue; textSize = size
            setTextColor(if (secondary) p.secondaryText else p.text)
            typeface=FitTrackUi.sans(this@HabitsActivity,bold)
            includeFontPadding=false; fontFeatureSettings="tnum"; setPadding(dp(1), dp(2), dp(1), dp(2))
        }
    /** Programmatically rendered history panels in the approved boards use DejaVu. */
    private fun historyText(text:String,size:Float=12.3f,secondary:Boolean=false,bold:Boolean=false)=
        label(text,size,secondary,bold).apply{typeface=FitTrackUi.overlaySans(this@HabitsActivity,bold)}
    private fun wideHabitColumns()=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<1.30f
    private fun habitScaledHeight(base:Int)=dp((base*resources.configuration.fontScale.coerceAtLeast(1f)).roundToInt())
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun action(title: String, accent: Boolean = false, hit: () -> Unit): TextView =
        label(title, 14f, bold = true).apply {
            gravity = Gravity.CENTER; minHeight = dp(32); setPadding(dp(6), dp(3), dp(6), dp(3))
            background = FitTrackUi.ripple(this@HabitsActivity,if(accent)p.accent else p.surface,9,p.divider)
            if (accent) setTextColor(p.background)
            isClickable = true; isFocusable = true
            setOnClickListener { hit() }
        }
    private fun card(): LinearLayout = col().apply {
        background = FitTrackTheme.card(p, 12f, resources.displayMetrics.density)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    }
    private fun addAction(title: String, accent: Boolean = false, hit: () -> Unit) {
        content.addView(action(title, accent, hit), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        detailId = savedInstanceState?.getString("detail") ?: intent.getStringExtra("habitId")
        range = savedInstanceState?.getInt("range", 0) ?: 0
        customEnd=savedInstanceState?.getString("custom_end")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
        selectedHabitDate=savedInstanceState?.getString("selected_day")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
        overviewPeriod=savedInstanceState?.getInt("overview_period",0)?.coerceIn(0,2)?:0
        month=savedInstanceState?.getString("month")?.let{runCatching{YearMonth.parse(it)}.getOrNull()}?:YearMonth.from(today)
        showArchived=savedInstanceState?.getBoolean("show_archived",false)?:false
        showSelectedDay=savedInstanceState?.getBoolean("show_selected_day",false)?:intent.getBooleanExtra("habitEntry",false)
        overviewDate=savedInstanceState?.getString("overview_date")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}?:today
        detailMonth=savedInstanceState?.getString("detail_month")?.let{runCatching{YearMonth.parse(it)}.getOrNull()}?:YearMonth.from(selectedHabitDate?:today)
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("detail", detailId); outState.putInt("range", range)
        outState.putString("custom_end",customEnd?.toString());outState.putString("selected_day",selectedHabitDate?.toString())
        outState.putInt("overview_period",overviewPeriod);outState.putString("month",month.toString());outState.putBoolean("show_archived",showArchived)
        outState.putBoolean("show_selected_day",showSelectedDay)
        outState.putString("overview_date",overviewDate.toString());outState.putString("detail_month",detailMonth.toString())
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Compatibility with native Activity")
    override fun onBackPressed() { if (detailId != null) { detailId = null; showSelectedDay=false; render() } else super.onBackPressed() }
    override fun onResume() {
        super.onResume()
        if(intent.getBooleanExtra("habitEntry",false)&&detailId!=null&&showSelectedDay){
            revealSelectedDay=true;intent.removeExtra("habitEntry")
        }
        render()
    }
    private fun render() {
        window.statusBarColor = p.background; window.navigationBarColor = p.background
        window.decorView.systemUiVisibility = if (FitTrackTheme.isDark(this)) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val shell = col().apply { background=FitTrackTheme.pageBackground(p);clipChildren=false;clipToPadding=true }
        shell.addView(FitTrackUi.brandHeader(this))
        content = col().apply { clipToPadding=false;setPadding(dp(if(detailId==null)19 else 15), dp(2), dp(if(detailId==null)16 else 19), dp(10)) }
        selectedDayPanel=null
        // Keep the raised Quick Add dock outside the shell's clipping, but keep
        // both habit pages' scrolling content strictly inside its own viewport.
        val scroll=ScrollView(this).apply {
            isFillViewport=false;addView(content);FitScreen.clipScrollViewport(this)
        }
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val h = FitTrackHabits.list(this).firstOrNull { it.id == detailId }
        if (h == null) { detailId = null; overview() } else detail(h)
        FitScreen.insets(this,shell);shell.addView(FitTrackBottomNav.create(this,"Habits"){page->
            if(page=="Habits"){detailId=null;showSelectedDay=false;render()}
            else startActivity(Intent(this,MainActivity::class.java).apply{putExtra(FitTrackBottomNav.DESTINATION,page);addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)})
        },LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(9);marginEnd=dp(9);topMargin=dp(8)});setContentView(shell)
        if(revealSelectedDay){revealSelectedDay=false;selectedDayPanel?.let{panel->scroll.post{scroll.scrollTo(0,panel.top)}}}
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) FitTrackTheme.fadeIn(content)
    }
    private fun title(text:String,subtitle:String,back:Boolean=false,icon:String?=null,customIcon:String?=null,editHabit:FitTrackHabits.Habit?=null){
        val r=row()
        if(back)r.addView(FitTrackUi.iconButton(this,"back","Back"){onBackPressed()},LinearLayout.LayoutParams(dp(32),dp(40)))
        if(icon!=null){
            val tile=FrameLayout(this).apply{background=FitTrackUi.gradientCard(this@HabitsActivity,11,true)}
            tile.addView(habitVisual(customIcon,icon,HabitNutritionCharts.violet(this)),FrameLayout.LayoutParams(dp(29),dp(29),Gravity.CENTER))
            r.addView(tile,LinearLayout.LayoutParams(dp(45),dp(45)).apply{marginStart=dp(10);marginEnd=dp(14)})
        }
        val box=col()
        box.addView(label(text,if(back)27f else 30f,bold=true).apply{typeface=FitTrackUi.editorial(this@HabitsActivity);setPadding(0,dp(2),0,0)})
        box.addView(label(subtitle,12f,secondary=false).apply{setPadding(0,0,0,0);textScaleX=if(back)1.04f else .93f})
        r.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply{if(!back)marginStart=dp(8)})
        if(editHabit!=null)r.addView(FitTrackUi.iconButton(this,"edit","Edit habit"){edit(editHabit)},LinearLayout.LayoutParams(dp(48),dp(48)))
        content.addView(r,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(back)4 else 0);bottomMargin=dp(if(back)11 else 7)})
    }
    private fun sampleManualGoal(h:FitTrackHabits.Habit)=demoSession && NutritionHabitReferenceFixture.usesManualGoalCheckIn(h)
    private fun sampleMindfulness(h:FitTrackHabits.Habit)=demoSession && NutritionHabitReferenceFixture.isMindfulness(h)
    private fun manualCheck(h:FitTrackHabits.Habit)=FitTrackHabits.usesManualCheckIn(this,h)
    private fun sampleHabitSubtitle(h:FitTrackHabits.Habit,date:LocalDate,state:FitTrackHabits.Status):String? {
        if(!demoSession)return null
        return when {
            h.id==NutritionHabitReferenceFixture.STEPS_ID && h.mode==FitTrackHabits.Mode.STEPS -> "Automatic · Source: App (Demo)"
            h.id==NutritionHabitReferenceFixture.SLEEP_ID && h.mode==FitTrackHabits.Mode.SLEEP -> "Automatic · Source: Wearable (Demo)"
            h.id==NutritionHabitReferenceFixture.PROTEIN_ID && sampleManualGoal(h) -> "Manual · "+if(state==FitTrackHabits.Status.COMPLETE)"Logged"+if(date==today)" today" else "" else stateLabel(state)
            h.id==NutritionHabitReferenceFixture.WATER_ID && sampleManualGoal(h) -> {
                val count=FitTrackData(this).logs().count{it.kind=="water" && it.date==date.toString()}
                "Manual · "+if(count>0)"$count entries" else if(state==FitTrackHabits.Status.COMPLETE)"Sample check-in" else stateLabel(state)
            }
            sampleMindfulness(h)->"Manual · "+if(state==FitTrackHabits.Status.PENDING)"Not yet logged" else stateLabel(state)
            else->null
        }
    }
    private fun sampleHabitValue(h:FitTrackHabits.Habit,v:Double?):String? {
        if(!demoSession)return null
        fun integer(n:Double)=String.format(Locale.US,"%,.0f",n)
        return when{
            h.id==NutritionHabitReferenceFixture.STEPS_ID && h.mode==FitTrackHabits.Mode.STEPS -> (v?.let{integer(it)}?:"—")+" / "+integer(h.target)
            h.id==NutritionHabitReferenceFixture.WATER_ID && sampleManualGoal(h) -> (v?.let{String.format(Locale.US,"%.1f",it)}?:"—")+" / "+String.format(Locale.US,"%.1f",h.target)+" L"
            h.id==NutritionHabitReferenceFixture.SLEEP_ID && h.mode==FitTrackHabits.Mode.SLEEP -> (v?.let{val mins=(it*60).roundToInt();"${mins/60}h ${mins%60}m"}?:"—")+" / "+habitDisplay(h,h.target)+"h"
            sampleMindfulness(h)->(v?.let{format(it)}?:"—")+" / "+habitDisplay(h,h.target)+" min"
            else->null
        }
    }
    private fun habitIcon(h:FitTrackHabits.Habit)=when{
        sampleMindfulness(h)->"meditate"
        else->when(h.mode){
        FitTrackHabits.Mode.STEPS->"shoe";FitTrackHabits.Mode.PROTEIN->"nutrition"
        FitTrackHabits.Mode.SLEEP->if(demoSession && h.id==NutritionHabitReferenceFixture.SLEEP_ID)"sleepbed" else "sleep";FitTrackHabits.Mode.WATER->"water"
        FitTrackHabits.Mode.CALORIES->"nutrition";FitTrackHabits.Mode.WEIGHT->"measure"
        FitTrackHabits.Mode.EXERCISE->"pulse"
        else->when{h.name.contains("water",true)->"water";h.name.contains("gym",true)||h.name.contains("workout",true)->"pulse";else->"check"}
        }
    }
    // Presets use the app's existing vector paths exclusively. Map legacy
    // saved emoji to the equivalent vector without ever displaying the emoji.
    private data class HabitIconPreset(val key:String,val title:String,val glyph:String)
    private val habitIconPresets=listOf(
        HabitIconPreset("auto","Default","habitcheck"),
        HabitIconPreset("shoe","Steps","shoe"),
        HabitIconPreset("water","Water","water"),
        HabitIconPreset("moon","Sleep","moon"),
        HabitIconPreset("nutrition","Nutrition","nutrition"),
        HabitIconPreset("workout","Exercise","workout"),
        HabitIconPreset("lotus","Mindfulness","lotus"),
        HabitIconPreset("goal","Goal","goal"),
        HabitIconPreset("report","Reading","report"),
        HabitIconPreset("sun","Morning","sun"),
        HabitIconPreset("edit","Journal","edit"),
        HabitIconPreset("pulse","Wellbeing","pulse")
    )
    private fun habitPresetKey(saved:String?):String{
        val stable=saved?.removePrefix("icon:")
        if(saved?.startsWith("icon:")==true&&habitIconPresets.any{it.key==stable})return stable!!
        return when(saved){
            "👟"->"shoe";"💧"->"water";"🌙"->"moon";"🥗"->"nutrition";"💪"->"workout"
            "🧘"->"lotus";"🎯"->"goal";"📚"->"report";"☀","☀️"->"sun";"📝"->"edit"
            "❤","❤️"->"pulse";else->"auto"
        }
    }
    private fun habitVisual(saved:String?,fallback:String,tint:Int):View{
        val key=habitPresetKey(saved)
        val glyph=if(key=="auto")fallback else habitIconPresets.first{it.key==key}.glyph
        return FitTrackUi.icon(this,glyph,tint)
    }
    // Draw every list status in exactly the same centered fixed-size square.
    // Automatic status remains an informational marker, and a manual checkbox
    // keeps native CheckBox accessibility and checked/toggle semantics.
    private fun drawListStatus(c:android.graphics.Canvas,w:Int,h:Int,state:FitTrackHabits.Status,ink:android.graphics.Paint){
        val side=minOf(dp(22).toFloat(),w.toFloat(),h.toFloat())
        if(side<=0f)return
        val x=w/2f;val y=h/2f;val radius=side/2f
        val bounds=android.graphics.RectF(x-radius,y-radius,x+radius,y+radius)
        val complete=state==FitTrackHabits.Status.COMPLETE
        val missed=state==FitTrackHabits.Status.MISSED
        ink.shader=null;ink.strokeWidth=dp(2).toFloat();ink.strokeCap=android.graphics.Paint.Cap.ROUND;ink.strokeJoin=android.graphics.Paint.Join.ROUND
        ink.style=if(complete)android.graphics.Paint.Style.FILL else android.graphics.Paint.Style.STROKE
        ink.color=if(complete)p.success else if(missed)p.missed else p.secondaryText
        val corner=dp(5).toFloat()
        c.drawRoundRect(bounds,corner,corner,ink)
        ink.style=android.graphics.Paint.Style.STROKE
        if(complete){
            ink.color=p.background
            val check=android.graphics.Path().apply{moveTo(x-side*.24f,y);lineTo(x-side*.065f,y+side*.17f);lineTo(x+side*.25f,y-side*.19f)}
            c.drawPath(check,ink)
        }else if(missed){
            val d=side*.20f;c.drawLine(x-d,y-d,x+d,y+d,ink);c.drawLine(x-d,y+d,x+d,y-d,ink)
        }
    }
    private fun habitListMark(h:FitTrackHabits.Habit,state:FitTrackHabits.Status):View=object:View(this){
        private val ink=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:android.graphics.Canvas){drawListStatus(c,width,height,state,ink)}
    }.apply{
        contentDescription="Habit status "+h.name+" · "+stateLabel(state)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private fun habitListCheck(h:FitTrackHabits.Habit,date:LocalDate,state:FitTrackHabits.Status):CheckBox=object:CheckBox(this){
        private val ink=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:android.graphics.Canvas){
            val shown=if(isChecked)FitTrackHabits.Status.COMPLETE
            else if(state==FitTrackHabits.Status.MISSED)state else FitTrackHabits.Status.NO_DATA
            drawListStatus(c,width,height,shown,ink)
        }
    }.apply{
        buttonDrawable=null
        background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,12)
        minWidth=0;minimumWidth=0;minimumHeight=dp(48);setPadding(0,0,0,0)
        gravity=Gravity.CENTER;isChecked=state==FitTrackHabits.Status.COMPLETE
        isEnabled=state!=FitTrackHabits.Status.UNSCHEDULED&&state!=FitTrackHabits.Status.FUTURE&&date<=today
        contentDescription="Complete "+h.name+" "+if(date==today)"today" else date.format(dateFmt)
        setOnCheckedChangeListener{_,checked->FitTrackHabits.setManual(this@HabitsActivity,h,date,if(checked)FitTrackHabits.Status.COMPLETE else FitTrackHabits.Status.NO_DATA);render()}
    }
    private fun habitEye(h:FitTrackHabits.Habit,open:()->Unit):FrameLayout=FrameLayout(this).apply{
        background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,12)
        contentDescription="Details "+h.name;isClickable=true;isFocusable=true
        minimumWidth=dp(48);minimumHeight=dp(48)
        addView(object:View(this@HabitsActivity){
            private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                color=p.secondaryText;style=android.graphics.Paint.Style.STROKE
                strokeCap=android.graphics.Paint.Cap.ROUND;strokeJoin=android.graphics.Paint.Join.ROUND
            }
            override fun onDraw(c:android.graphics.Canvas){
                val side=minOf(width,height)/24f
                if(side<=0f)return
                c.save();c.translate((width-24f*side)/2f,(height-24f*side)/2f);c.scale(side,side)
                pen.strokeWidth=1.7f
                val eye=android.graphics.Path().apply{
                    moveTo(2.5f,12f);quadTo(12f,1.5f,21.5f,12f);quadTo(12f,22.5f,2.5f,12f);close()
                }
                c.drawPath(eye,pen);c.drawCircle(12f,12f,3f,pen);c.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
        setOnClickListener{open()}
    }
    /** Same open-arc visual language as Measure, with actual completion progress. */
    private fun habitCompletionArc(score:Int?):View=object:View(this){
        private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
            style=android.graphics.Paint.Style.STROKE;strokeCap=android.graphics.Paint.Cap.ROUND
        }
        override fun onDraw(c:android.graphics.Canvas){
            val stroke=dp(10).toFloat()
            val radius=minOf(width*.37f,(height-stroke*2)/2f)
            if(radius<=0f)return
            val cx=width/2f;val cy=height*.53f
            val r=android.graphics.RectF(cx-radius,cy-radius,cx+radius,cy+radius)
            pen.strokeWidth=stroke;pen.shader=null;pen.color=p.divider
            c.drawArc(r,150f,240f,false,pen)
            if(score!=null&&score>0){
                pen.shader=android.graphics.LinearGradient(r.left,r.top,r.right,r.bottom,p.accent,HabitNutritionCharts.violet(this@HabitsActivity),android.graphics.Shader.TileMode.CLAMP)
                c.drawArc(r,150f,240f*score.coerceIn(0,100)/100f,false,pen);pen.shader=null
            }
        }
    }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
    private fun miniTabs():LinearLayout=row().apply{
        background=FitTrackUi.round(this@HabitsActivity,p.surface,12,p.divider)
        setPadding(dp(3),dp(3),dp(3),dp(3))
        listOf("Daily","Weekly","Monthly").forEachIndexed{i,t->
            addView(action(t,i==overviewPeriod){overviewPeriod=i;render()}.apply{
                textSize=15f;isSelected=i==overviewPeriod;minimumHeight=dp(48)
                background=FitTrackUi.ripple(this@HabitsActivity,if(i==overviewPeriod)p.accent else Color.TRANSPARENT,10)
            },LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(3)})
        }
    }
    private fun overview() {
        title("Habits","Build healthy consistency")
        val all=FitTrackHabits.list(this)
        val visible=all.filter{it.archived==showArchived}
        val snap=FitTrackHabits.Snapshot(this)
        val selected=overviewDate.coerceAtMost(today)
        fun scheduled(date:LocalDate)=visible.map{snap.status(it,date)}.filter{it!=FitTrackHabits.Status.UNSCHEDULED && it!=FitTrackHabits.Status.FUTURE}
        val states=scheduled(selected)
        val completed=states.count{it==FitTrackHabits.Status.COMPLETE}
        val wide=wideHabitColumns()

        // Daily snapshot stays separate from the period controls for the list.
        val completion=card().apply{
            setPadding(dp(14),dp(14),dp(14),dp(10))
            (layoutParams as LinearLayout.LayoutParams).bottomMargin=dp(10)
        }
        val score=states.takeIf{it.isNotEmpty()}?.let{completed*100/it.size}
        val ring=FrameLayout(this)
        ring.addView(habitCompletionArc(score),FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            addView(label("Daily Completion",14f,secondary=true).apply{gravity=Gravity.CENTER})
            addView(label("$completed/${states.size}",39f,bold=true).apply{gravity=Gravity.CENTER})
            addView(label(score?.let{"$it% complete"}?:"No scheduled habits",13f).apply{gravity=Gravity.CENTER})
        }
        ring.addView(center,FrameLayout.LayoutParams(-1,-1))
        completion.addView(ring,LinearLayout.LayoutParams(-1,habitScaledHeight(194)))
        completion.addView(label(selected.format(DateTimeFormatter.ofPattern("EEE, d MMM",Locale.getDefault())),12.5f,true).apply{
            gravity=Gravity.CENTER;setPadding(0,dp(6),0,0)
        })

        // Retain the real seven daily record percentages, now as a full-width graph.
        val trend=card().apply{
            setPadding(dp(12),dp(12),dp(12),dp(10))
            (layoutParams as LinearLayout.LayoutParams).bottomMargin=dp(10)
        }
        trend.addView(label("Weekly Completion Trend",16f,bold=true).apply{gravity=Gravity.START})
        val trendDates=(6 downTo 0).map{selected.minusDays(it.toLong())}
        val shortDate=DateTimeFormatter.ofPattern("d MMM",Locale.getDefault())
        trend.addView(label("${trendDates.first().format(shortDate)} – ${trendDates.last().format(shortDate)}",12f,true))
        val rates=trendDates.map{d->val st=scheduled(d);if(st.isEmpty())null else st.count{it==FitTrackHabits.Status.COMPLETE}*100.0/st.size}
        trend.addView(HabitNutritionCharts.Bars(this,rates,100.0,trendDates.map{it.format(DateTimeFormatter.ofPattern("EEE",Locale.getDefault()))}),LinearLayout.LayoutParams(-1,habitScaledHeight(116)).apply{topMargin=dp(4)})

        // These tabs filter the habit list, independently of the weekly graph.
        content.addView(miniTabs(),LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(10)})
        val dateRow=row()
        if(overviewPeriod==2){
            dateRow.addView(action("‹"){month=month.minusMonths(1);render()},LinearLayout.LayoutParams(dp(40),habitScaledHeight(38)))
            dateRow.addView(label(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),13f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            dateRow.addView(action("›"){if(month<YearMonth.from(today)){month=month.plusMonths(1);render()}},LinearLayout.LayoutParams(dp(40),habitScaledHeight(38)))
        }else{
            dateRow.addView(action("‹"){overviewDate=selected.minusDays(if(overviewPeriod==1)7 else 1);render()},LinearLayout.LayoutParams(dp(40),habitScaledHeight(38)))
            val dateText=if(overviewPeriod==1)"Week of "+FitTrackHabits.weekRange(selected).format(dateFmt) else if(demoSession)selected.format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.US)) else selected.format(dateFmt)
            val dateButton=row().apply{
                gravity=Gravity.CENTER;minimumHeight=dp(38);setPadding(dp(6),dp(3),dp(6),dp(3));contentDescription=if(overviewPeriod==0)selected.format(dateFmt) else dateText
                background=FitTrackUi.ripple(this@HabitsActivity,p.surface,9,p.divider)
                addView(FitTrackUi.icon(this@HabitsActivity,"calendar"),LinearLayout.LayoutParams(dp(17),dp(20)).apply{marginEnd=dp(5)})
                addView(label(dateText,14f,bold=false).apply{gravity=Gravity.CENTER;if(wide)maxWidth=dp((resources.configuration.screenWidthDp*.52f).toInt())},if(wide)LinearLayout.LayoutParams(-2,-2) else LinearLayout.LayoutParams(0,-2,1f));addView(HabitNutritionCharts.Symbol(this@HabitsActivity,"down",p.text),LinearLayout.LayoutParams(dp(12),dp(13)).apply{marginStart=dp(4)})
                isClickable=true;isFocusable=true
                setOnClickListener{
                    android.app.DatePickerDialog(this@HabitsActivity,{_,y,m,d->overviewDate=LocalDate.of(y,m+1,d);render()},selected.year,selected.monthValue-1,selected.dayOfMonth).apply{datePicker.maxDate=if(demoSession)today.atTime(23,59,59).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() else System.currentTimeMillis()}.show()
                }
            }
            dateRow.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(6),0,dp(6),0)})
            dateRow.addView(action("›"){overviewDate=minOf(today,selected.plusDays(if(overviewPeriod==1)7 else 1));render()}.apply{isEnabled=selected<today},LinearLayout.LayoutParams(dp(40),habitScaledHeight(38)))
        }
        content.addView(dateRow,LinearLayout.LayoutParams(-1,-2).apply{setMargins(dp(5),0,dp(5),dp(8))})
        val heading=row().apply{setPadding(dp(4),dp(2),dp(3),dp(4))}
        val headingText=col()
        headingText.addView(label(if(showArchived)"Archived habits" else "List of Habits",20f,bold=true).apply{typeface=FitTrackUi.editorial(this@HabitsActivity)})
        headingText.addView(label(listOf("Daily Habits","Weekly Habits","Monthly Habits")[overviewPeriod],12.5f,secondary=true))
        heading.addView(headingText,LinearLayout.LayoutParams(0,-2,1f))
        if(overviewPeriod==0)heading.addView(label("$completed/${states.size} complete",13.4f))
        content.addView(heading)
        if(visible.isEmpty())card().addView(label(if(showArchived)"No archived habits." else "Create your first habit.",secondary=true))
        visible.forEach{h->
            val c=card().apply{setPadding(dp(9),dp(5),dp(7),dp(5));(layoutParams as LinearLayout.LayoutParams).apply{bottomMargin=dp(4);marginStart=dp(3);marginEnd=dp(4)}}
            val r=row().apply{minimumHeight=dp(48)}
            val iconColor=if(h.mode==FitTrackHabits.Mode.PROTEIN || sampleMindfulness(h))HabitNutritionCharts.violet(this) else if(h.mode==FitTrackHabits.Mode.STEPS)p.text else p.accent
            r.addView(if(sampleMindfulness(h)&&habitPresetKey(h.icon)=="auto")HabitNutritionCharts.Symbol(this,"lotus",iconColor) else habitVisual(h.icon,habitIcon(h),iconColor),LinearLayout.LayoutParams(dp(26),dp(26)).apply{marginEnd=dp(9)})
            val labels=col().apply{gravity=Gravity.CENTER_VERTICAL}
            labels.addView(label(h.name,13f,bold=true).apply{
                setPadding(0,0,0,0);setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.END
            },LinearLayout.LayoutParams(-1,-2))
            val start=when(overviewPeriod){1->FitTrackHabits.weekRange(selected);2->month.atDay(1);else->selected}
            val end=when(overviewPeriod){1->minOf(today,start.plusDays(6));2->minOf(today,month.atEndOfMonth());else->selected}
            val summary=FitTrackHabits.summarize(generateSequence(start){it.plusDays(1)}.takeWhile{it<=end}.map{snap.status(h,it)}.toList())
            val state=snap.status(h,selected)
            val source=snap.sourceOf(h,selected)
            // Keep measured progress visible, but no mode/status/source subtitle.
            if(overviewPeriod==0&&(h.mode!=FitTrackHabits.Mode.MANUAL||sampleMindfulness(h)||h.isQuantitative)&&state!=FitTrackHabits.Status.UNSCHEDULED){
                val value=snap.value(h,selected)
                val progress=sampleHabitValue(h,value)?:if(h.mode==FitTrackHabits.Mode.WEIGHT){if(value!=null)"Recorded" else "—"} else (value?.let{habitDisplay(h,it)}?:"—")+" / "+habitDisplay(h,h.target)+(if(h.mode==FitTrackHabits.Mode.STEPS)"" else " "+h.unitLabel)
                labels.addView(label(progress,12.5f,secondary=true,bold=true).apply{setPadding(0,dp(3),0,0);maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
            }else if(overviewPeriod!=0){
                val percentage=summary.percentage
                val (band,ink)=when{
                    percentage==null->"No recorded outcome" to p.secondaryText
                    percentage<50->"Below half" to p.missed
                    percentage<75->"Moderate completion" to if(FitTrackTheme.isDark(this))0xfff2ca77.toInt() else 0xff805500.toInt()
                    percentage<100->"High completion" to p.accent
                    else->"Full completion" to p.success
                }
                labels.addView(label(percentage?.let{"$it%"}?:"—",12.5f,secondary=true,bold=true).apply{
                    setPadding(0,dp(3),0,0);setTextColor(ink)
                    contentDescription=percentage?.let{"$it% recorded-day completion, $band"}?:band
                })
            }
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            // Equal status and eye columns on every row and every period. The
            // period summary has no date-specific checkbox, but keeps its slot.
            val status=if(overviewPeriod!=0)View(this)
                else if(manualCheck(h)&&!h.archived)habitListCheck(h,selected,state)
                else habitListMark(h,state)
            r.addView(status,LinearLayout.LayoutParams(dp(48),dp(48)))
            val canEnter=(manualCheck(h)||h.isQuantitative)&&!h.archived&&state!=FitTrackHabits.Status.UNSCHEDULED&&state!=FitTrackHabits.Status.FUTURE
            val click={openHabit(h,selected,canEnter)}
            r.setOnClickListener{click()};labels.setOnClickListener{click()};r.isFocusable=true
            labels.contentDescription=if(canEnter&&h.isQuantitative)"Log amount for "+h.name else if(canEnter)"Check in "+h.name else "Open habit "+h.name
            r.contentDescription=h.name+" · "+stateLabel(state)+(source?.let{" · "+it}?:"")
            r.addView(habitEye(h){openHabit(h,selected)},LinearLayout.LayoutParams(dp(48),dp(48)))
            c.addView(r)
        }
        if(!showArchived){
            val addButton=action("+ Add habit"){edit(null)}.apply{
                background=HabitNutritionCharts.slate(this@HabitsActivity,12,true)
                textSize=15f;minimumHeight=dp(48)
            }
            content.addView(addButton,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8);bottomMargin=dp(6)})
            val archivedCount=all.count{it.archived}
            if(archivedCount>0)content.addView(action("Archived habits ($archivedCount)"){showArchived=true;render()}.apply{
                contentDescription="Archived habits"
                textSize=13f;background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,10)
            },LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(6)})
        }
        if(showArchived)addAction("Show active habits"){showArchived=false;render()}
    }
    private fun openHabit(h:FitTrackHabits.Habit,date:LocalDate,entry:Boolean=false){
        detailId=h.id;range=0;customEnd=null;selectedHabitDate=date;detailMonth=YearMonth.from(date)
        showSelectedDay=entry;revealSelectedDay=entry;render()
    }
    private fun stateLabel(s: FitTrackHabits.Status) = when(s) {
        FitTrackHabits.Status.COMPLETE -> "Completed"
        FitTrackHabits.Status.MISSED -> "Missed"
        FitTrackHabits.Status.NO_DATA -> "No data"
        FitTrackHabits.Status.FUTURE -> "Future"
        FitTrackHabits.Status.UNSCHEDULED -> "Not scheduled"
        FitTrackHabits.Status.PENDING -> "Pending"
    }
    private fun color(s: FitTrackHabits.Status): Int = when(s) {
        FitTrackHabits.Status.COMPLETE -> p.success
        FitTrackHabits.Status.MISSED -> p.missed
        FitTrackHabits.Status.NO_DATA -> p.elevated
        FitTrackHabits.Status.PENDING -> p.divider
        else -> p.surface
    }
    private fun onColor(value: Int): Int {
        val luminance = .2126 * Color.red(value) + .7152 * Color.green(value) + .0722 * Color.blue(value)
        return if(luminance > 145) Color.BLACK else Color.WHITE
    }
    private fun detail(h: FitTrackHabits.Habit) {
        val snap=FitTrackHabits.Snapshot(this)
        title("Habit Detail",if(sampleManualGoal(h) && h.mode==FitTrackHabits.Mode.PROTEIN)"Protein" else h.name,true,habitIcon(h),h.icon,h)
        val current=snap.value(h,today)
        val state=snap.status(h,today)
        val wide=wideHabitColumns()
        val progress=card().apply{setPadding(dp(14),dp(14),dp(14),dp(12));(layoutParams as LinearLayout.LayoutParams).bottomMargin=dp(10)}
        val split=if(wide)row() else col()
        val left=col()
        left.addView(label("Progress (Today)",13.2f,bold=true))
        val observed=if(h.isQuantitative)current?.let{habitDisplay(h,it)}?:"—" else when(h.mode){FitTrackHabits.Mode.MANUAL->stateLabel(state);FitTrackHabits.Mode.WEIGHT->if(current!=null)"Recorded" else "—";else->current?.let{format(it)}?:"—"}
        val remainder=if((h.mode==FitTrackHabits.Mode.MANUAL&&!h.isQuantitative) || h.mode==FitTrackHabits.Mode.WEIGHT)"" else " / "+habitDisplay(h,h.target)+" "+h.unitLabel
        left.addView(label(observed+remainder,30f,bold=true).apply{
            if(remainder.isNotBlank())text=android.text.SpannableString(observed+remainder).apply{
                setSpan(android.text.style.RelativeSizeSpan(.66f),observed.length,length,0);setSpan(android.text.style.StyleSpan(Typeface.NORMAL),observed.length,length,0)
            }
        })
        if((h.mode!=FitTrackHabits.Mode.MANUAL||h.isQuantitative) && current!=null && h.target>0){
            val rate=(100*current/h.target).toInt().coerceIn(0,100)
            val bar=FrameLayout(this).apply{background=FitTrackUi.round(this@HabitsActivity,p.divider,8)}
            bar.post{bar.addView(View(this).apply{background=FitTrackUi.round(this@HabitsActivity,HabitNutritionCharts.violet(this@HabitsActivity),8)},FrameLayout.LayoutParams(bar.width*rate/100,-1))}
            left.addView(bar,LinearLayout.LayoutParams(-1,dp(13)).apply{topMargin=dp(6)})
            left.addView(label("$rate% of goal",13f,secondary=true))
        }
        split.addView(left,if(wide)LinearLayout.LayoutParams(0,-2,1.35f) else LinearLayout.LayoutParams(-1,-2))
        split.addView(View(this).apply{setBackgroundColor(p.divider)},if(wide)LinearLayout.LayoutParams(dp(1),habitScaledHeight(90)).apply{setMargins(dp(10),0,dp(10),0)} else LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(8),0,dp(8))})
        val right=col()
        fun metric(iconName:String,title:String,value:String,tint:Int){
            val r=row();r.addView(if(iconName=="check")HabitNutritionCharts.Symbol(this,iconName,tint) else FitTrackUi.icon(this,iconName,tint),LinearLayout.LayoutParams(dp(20),dp(22)).apply{marginEnd=dp(9)})
            val textBox=col();textBox.addView(label(title,11.8f,false));textBox.addView(label(value,13.8f,bold=false))
            r.addView(textBox,LinearLayout.LayoutParams(0,-2,1f));right.addView(r)
        }
        metric("goal","Goal",if(h.mode==FitTrackHabits.Mode.MANUAL&&!h.isQuantitative)"Check in" else habitDisplay(h,h.target)+" "+h.unitLabel+" daily",HabitNutritionCharts.violet(this))
        right.addView(View(this).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(4);bottomMargin=dp(4)})
        metric("check","Status",if(sampleManualGoal(h)&&state==FitTrackHabits.Status.COMPLETE)"Logged today" else stateLabel(state),if(state==FitTrackHabits.Status.COMPLETE)p.success else p.secondaryText)
        split.addView(right,if(wide)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2));progress.addView(split)
        if(h.description.isNotBlank())progress.addView(label(h.description,11f,true))
        if(h.reminder.isNotBlank()){
            val scheduled=FitTrackData(this).get("reminder_"+reminderKey(h)).isNotBlank()
            progress.addView(label("Reminder: "+h.reminder+if(scheduled)" (approximate)" else " · not scheduled",10f,true))
        }
        if(h.weeklyTarget>0){
            val attained=generateSequence(FitTrackHabits.weekRange(today)){it.plusDays(1)}.takeWhile{it<=today}.count{snap.status(h,it)==FitTrackHabits.Status.COMPLETE}
            progress.addView(label("This week: $attained / ${h.weeklyTarget} days",11f,true))
        }
        val end = customEnd ?: if(range==0) detailMonth.atEndOfMonth() else today
        val start = if(customEnd==null && range==0)detailMonth.atDay(1) else end.minusDays(range.toLong()-1)
        val dates = generateSequence(start){it.plusDays(1)}.takeWhile{it<=end}.toList()
        val states = dates.map { snap.status(h,it) }
        val summary = FitTrackHabits.summarize(states)
        val selected=selectedHabitDate?.takeIf{it>=start && it<=end}?:minOf(today,end).coerceAtLeast(start)
        selectedHabitDate=selected
        val c = card().apply{setPadding(dp(11),dp(10),dp(11),dp(10));(layoutParams as LinearLayout.LayoutParams).bottomMargin=dp(10)}
        val monthNav=row()
        monthNav.addView(action("‹"){detailMonth=detailMonth.minusMonths(1);range=0;customEnd=null;render()}.apply{background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,8)},LinearLayout.LayoutParams(dp(37),habitScaledHeight(36)))
        val monthLabel=if(customEnd==null && range==0)detailMonth.format(DateTimeFormatter.ofPattern("MMMM yyyy")) else "${start.format(dateFmt)} – ${end.format(dateFmt)}"
        monthNav.addView(row().apply{
            gravity=Gravity.CENTER
            addView(FitTrackUi.icon(this@HabitsActivity,"calendar"),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(5)})
            addView(label(monthLabel,14.7f,bold=false).apply{gravity=Gravity.CENTER;if(wide)maxWidth=dp((resources.configuration.screenWidthDp*.50f).toInt())},if(wide)LinearLayout.LayoutParams(-2,-2) else LinearLayout.LayoutParams(0,-2,1f))
            isClickable=true;isFocusable=true;contentDescription="Change habit date range · "+monthLabel;setOnClickListener{chooseRange()}
        },LinearLayout.LayoutParams(0,-2,1f))
        monthNav.addView(action("›"){if(detailMonth<YearMonth.from(today)){detailMonth=detailMonth.plusMonths(1);range=0;customEnd=null;render()}}.apply{background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,8)},LinearLayout.LayoutParams(dp(37),habitScaledHeight(36)))
        c.addView(monthNav)
        val headings = row()
        listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach { title ->
            headings.addView(label(title, 11.5f, secondary=true).apply { gravity=Gravity.CENTER },LinearLayout.LayoutParams(0,-2,1f))
        }
        c.addView(headings)
        val cells = List<LocalDate?>(start.dayOfWeek.value%7) { null } + dates
        cells.chunked(7).forEach { week ->
            val line = row()
            repeat(7) { i ->
                val d = week.getOrNull(i)
                val adjacent=if(d==null && range==0 && customEnd==null){val offset=cells.chunked(7).indexOf(week)*7+i-start.dayOfWeek.value%7;start.plusDays(offset.toLong())}else null
                val st=d?.let{snap.status(h,it)}
                val cell=HabitNutritionCharts.DayCell(this,d?.dayOfMonth?.toString()?:adjacent?.dayOfMonth?.toString(),st,d==selected,d==null&&adjacent!=null).apply{
                    if(d!=null && st!=null){
                        contentDescription="${d.format(dateFmt)} · ${stateLabel(st)}"
                        isSelected=d==selected;isFocusable=true
                        setOnClickListener{selectedHabitDate=d;showSelectedDay=true;revealSelectedDay=true;render()}
                    }
                }
                line.addView(cell,LinearLayout.LayoutParams(0,habitScaledHeight(28),1f).apply{setMargins(dp(2),dp(2),dp(2),dp(2))})
            }
            c.addView(line)
        }
        val legend=row()
        (listOf((if(sampleManualGoal(h))"✓ Logged" else "✓ Complete") to p.success,"× Missed" to p.missed,"○ No data" to p.secondaryText)+if(states.any{it==FitTrackHabits.Status.PENDING})listOf("◐ Pending" to p.secondaryText) else emptyList()).forEach{(t,color)->
            legend.addView(label(t,10.8f).apply{setTextColor(color);gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        }
        c.addView(legend,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        legend.contentDescription=if(sampleManualGoal(h))"Fixed status colors · Logged check-in, Missed check-in, No data, Pending. Future days have a faded hollow marker; check-ins do not imply goal met." else "Fixed status colors · Completed, Missed, No data, Pending. Future days have a faded hollow marker; unscheduled days have no marker."
        val results=if(wide)row() else col()
        fun resultTile():LinearLayout=col().apply{background=FitTrackTheme.card(p,11f,resources.displayMetrics.density);setPadding(dp(9),dp(6),dp(9),dp(6));minimumHeight=dp(78)}
        val streak=resultTile()
        val streakTitle=row()
        streakTitle.addView(FitTrackUi.icon(this,"flame",HabitNutritionCharts.violet(this)),LinearLayout.LayoutParams(dp(21),dp(21)).apply{marginEnd=dp(5)})
        streakTitle.addView(label("Current streak",12.5f,false).apply{setPadding(dp(5),dp(2),0,dp(2))});streak.addView(streakTitle)
        streak.addView(label("${summary.current} days",24f,bold=true).apply{setPadding(dp(25),dp(2),0,0)})
        val past=resultTile()
        val pastTitle=row();pastTitle.addView(FitTrackUi.icon(this,"analytics",HabitNutritionCharts.violet(this)),LinearLayout.LayoutParams(dp(21),dp(21)).apply{marginEnd=dp(5)})
        pastTitle.addView(label("Past records (daily)",12.2f,false).apply{setPadding(0,0,0,0)});past.addView(pastTitle)
        val recordedValues=dates.filter{it<=today && snap.status(h,it)!=FitTrackHabits.Status.UNSCHEDULED}.mapNotNull{snap.value(h,it)}
        fun stat(name:String,value:String){
            val r=row().apply{setPadding(dp(3),0,0,0)};r.addView(label(name,11.7f,false).apply{setPadding(0,dp(1),0,dp(1))},LinearLayout.LayoutParams(0,-2,1f));r.addView(label(value,14f,bold=true).apply{setPadding(0,dp(1),0,dp(1))});past.addView(r)
        }
        if((h.mode!=FitTrackHabits.Mode.MANUAL||h.isQuantitative) && h.mode!=FitTrackHabits.Mode.WEIGHT){
            stat("Best",recordedValues.maxOrNull()?.let{habitDisplay(h,it)+" "+h.unitLabel}?:"—")
            past.addView(View(this).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,dp(1)))
            stat("Avg.",recordedValues.takeIf{it.isNotEmpty()}?.average()?.let{habitDisplay(h,it)+" "+h.unitLabel}?:"—")
        }else{
            stat("Best streak","${summary.best}")
            stat("Completion",summary.percentage?.let{"$it%"}?:"—")
        }
        results.addView(streak,if(wide)LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)} else LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(6)})
        results.addView(past,if(wide)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
        content.addView(results,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        if(showSelectedDay){
            selectedDayPanel=dayDetail(h,selected,snap)
            addAction("Close selected day"){showSelectedDay=false;render()}
        }
    }
    private fun chooseRange(){
        val opts=arrayOf("Calendar month","30 days","90 days","Custom")
        AlertDialog.Builder(this).setTitle("Habit date range").setItems(opts){_,i->
            when(i){
                0->{range=0;customEnd=null;showSelectedDay=false;render()}
                1,2->{range=if(i==1)30 else 90;customEnd=null;showSelectedDay=false;render()}
                3->customRange()
            }
        }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
    }
    private fun archiveHabit(h:FitTrackHabits.Habit,after:()->Unit){
        val action=if(h.archived)"Restore habit" else "Archive habit"
        val message=if(h.archived)"Restore this habit to your active list. Existing check-ins are kept." else "Move this habit to Archived habits. Existing check-ins are kept."
        AlertDialog.Builder(this).setTitle(action+"?").setMessage(message)
            .setNegativeButton("Cancel",null).setPositiveButton(action){_,_->
                val updated=h.copy(archived=!h.archived);FitTrackHabits.save(this,updated);syncReminder(updated)
                detailId=null;showSelectedDay=false;after();render()
            }.show().also{FitScreen.tint(this,it)}
    }
    private fun deleteHabit(h:FitTrackHabits.Habit,after:()->Unit){
        AlertDialog.Builder(this).setTitle("Delete ${h.name}?").setMessage("This removes only this habit and its check-ins, not health measurements.")
            .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                syncReminder(h.copy(archived=true));FitTrackHabits.delete(this,h.id)
                detailId=null;showSelectedDay=false;after();render()
            }.show().also{FitScreen.tint(this,it)}
    }
    private fun habitManagementIcon(kind:String,description:String,click:()->Unit):FrameLayout=FrameLayout(this).apply{
        contentDescription=description;isFocusable=true;isClickable=true
        background=FitTrackUi.ripple(this@HabitsActivity,Color.TRANSPARENT,12)
        addView(object:View(this@HabitsActivity){
            private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                color=if(kind=="delete")p.missed else p.accent
                style=android.graphics.Paint.Style.STROKE;strokeWidth=1.7f;strokeCap=android.graphics.Paint.Cap.ROUND;strokeJoin=android.graphics.Paint.Join.ROUND
            }
            override fun onDraw(c:android.graphics.Canvas){
                val scale=minOf(width,height)/24f;if(scale<=0f)return
                c.save();c.translate((width-24f*scale)/2f,(height-24f*scale)/2f);c.scale(scale,scale)
                if(kind=="delete"){
                    c.drawRoundRect(6f,7f,18f,21f,2f,2f,pen);c.drawLine(3f,7f,21f,7f,pen)
                    c.drawRoundRect(9f,3f,15f,7f,1.5f,1.5f,pen)
                    c.drawLine(10f,10f,10f,17f,pen);c.drawLine(14f,10f,14f,17f,pen)
                }else{
                    c.drawRoundRect(4f,7f,20f,21f,2f,2f,pen);c.drawRoundRect(3f,3f,21f,7f,1.5f,1.5f,pen)
                    val arrow=android.graphics.Path().apply{
                        if(kind=="restore"){moveTo(8f,14f);lineTo(12f,10f);lineTo(16f,14f);moveTo(12f,10f);lineTo(12f,18f)}
                        else{moveTo(8f,14f);lineTo(12f,18f);lineTo(16f,14f);moveTo(12f,10f);lineTo(12f,18f)}
                    }
                    c.drawPath(arrow,pen)
                }
                c.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
        setOnClickListener{click()}
    }
    private fun reminderKey(h: FitTrackHabits.Habit) = "Habit: " + h.id
    private fun syncReminder(h: FitTrackHabits.Habit) {
        if(demoSession)return
        val key=reminderKey(h)
        val store=FitTrackData(this)
        ReminderReceiver.cancel(this,key)
        store.set("reminder_"+key,"")
        if(h.archived || h.reminder.isBlank())return
        val time=h.reminder.split(':')
        val hour=time.getOrNull(0)?.toIntOrNull() ?: return
        val minute=time.getOrNull(1)?.toIntOrNull() ?: return
        if(ReminderReceiver.schedule(this,key,hour,minute)) store.set("reminder_"+key,h.reminder)
        else {
            Toast.makeText(this,"Habit saved. Allow notifications in Reminders, then edit this habit to schedule it.",Toast.LENGTH_LONG).show()
        }
    }
    private fun format(v: Double)=if(v%1==0.0) v.toLong().toString() else String.format(Locale.US,"%.1f",v)
    private fun habitDisplay(h:FitTrackHabits.Habit,v:Double)=if(h.isQuantitative)v.toString().removeSuffix(".0") else format(v)
    private fun dayDetail(h:FitTrackHabits.Habit,date:LocalDate,snap:FitTrackHabits.Snapshot):LinearLayout {
        val panel=card().apply{setPadding(dp(14),dp(12),dp(14),dp(12))}
        val state=snap.status(h,date)
        val value=snap.value(h,date)
        val header=row()
        header.addView(label("Selected day",17f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        header.addView(label(stateLabel(state),13f,bold=true).apply{
            setTextColor(when(state){FitTrackHabits.Status.COMPLETE->p.success;FitTrackHabits.Status.MISSED->p.missed;else->p.secondaryText})
        })
        panel.addView(header)
        panel.addView(label(date.format(dateFmt),13f,secondary=true))
        fun detailRow(name:String,detail:String){
            val line=row().apply{minimumHeight=dp(24)}
            line.addView(label(name,13f,secondary=true),LinearLayout.LayoutParams(0,-2,1f))
            line.addView(label(detail,15f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1.5f))
            panel.addView(line)
        }
        if(h.mode!=FitTrackHabits.Mode.MANUAL||h.isQuantitative){
            val recorded=if(state==FitTrackHabits.Status.FUTURE || state==FitTrackHabits.Status.UNSCHEDULED)"—"
                else if(h.mode==FitTrackHabits.Mode.WEIGHT)if(value!=null)"Reading recorded" else "—"
                else if(value!=null)habitDisplay(h,value)+" "+h.unitLabel else "—"
            detailRow("Recorded",recorded)
            detailRow("Target",if(h.mode==FitTrackHabits.Mode.WEIGHT)"Record a reading" else habitDisplay(h,h.target)+" "+h.unitLabel)
            detailRow("Source",if(state==FitTrackHabits.Status.FUTURE || state==FitTrackHabits.Status.UNSCHEDULED)"—" else snap.sourceOf(h,date)?:"—")
            if(state==FitTrackHabits.Status.NO_DATA && value!=null)panel.addView(label("Recorded value available; this day's completion is not established.",12f,secondary=true))
        }else{
            detailRow("Recorded",when(state){FitTrackHabits.Status.COMPLETE->"Completed";FitTrackHabits.Status.MISSED->"Missed";else->"—"})
            detailRow("Target","Check in")
            detailRow("Source",snap.sourceOf(h,date)?:"—")
        }
        val canAmount=h.isQuantitative&&!h.archived&&state!=FitTrackHabits.Status.UNSCHEDULED&&state!=FitTrackHabits.Status.FUTURE
        val canCheck=manualCheck(h) && !h.archived && state!=FitTrackHabits.Status.UNSCHEDULED && state!=FitTrackHabits.Status.FUTURE
        if(canAmount){
            panel.addView(label("Enter the actual amount for this date. Your completion updates from the recorded total.",12.5f,true).apply{setPadding(0,dp(6),0,0)})
            panel.addView(action(if(value==null)"Log actual amount" else "Edit actual amount",true){amountDialog(h,date,value)},LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(8)})
            if(value!=null)panel.addView(action("Clear amount"){
                AlertDialog.Builder(this).setTitle("Clear this amount?").setMessage("Remove only the recorded amount for "+date.format(dateFmt)+".")
                    .setNegativeButton("Cancel",null).setPositiveButton("Clear"){_,_->FitTrackHabits.setAmount(this,h,date,null);revealSelectedDay=true;render()}.show().also{FitScreen.tint(this,it)}
            },LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(6)})
        }else if(canCheck){
            if(sampleManualGoal(h))panel.addView(label("Sample manual check-in; not an assertion that the numeric goal was met.",12f,true))
            fun mark(next:FitTrackHabits.Status){FitTrackHabits.setManual(this,h,date,next);revealSelectedDay=true;render()}
            val controls=row()
            controls.addView(action("Mark completed"){mark(FitTrackHabits.Status.COMPLETE)},LinearLayout.LayoutParams(0,dp(48),1f).apply{marginEnd=dp(6)})
            controls.addView(action("Mark missed"){mark(FitTrackHabits.Status.MISSED)},LinearLayout.LayoutParams(0,dp(48),1f))
            panel.addView(controls,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
            panel.addView(action("Clear check-in"){mark(FitTrackHabits.Status.NO_DATA)},LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(6)})
        }else{
            val reason=when{
                h.archived->"Archived habit · Restore it to check in."
                state==FitTrackHabits.Status.FUTURE->if(demoSession)"Future sample date · Demo today is "+today.format(dateFmt)+"." else "Future days cannot be checked in yet."
                state==FitTrackHabits.Status.UNSCHEDULED->"This habit is not scheduled for the selected date."
                h.mode==FitTrackHabits.Mode.WATER->"Automatic habit · Completion follows recorded water intake for this date. Update the day's Water Log to change its progress."
                else->"Automatic habit · Completion follows the recorded metric for this date, not a manual check-in."
            }
            panel.addView(label(reason,12.5f,true).apply{setPadding(0,dp(8),0,0)})
        }
        return panel
    }
    private fun amountDialog(h:FitTrackHabits.Habit,date:LocalDate,observed:Double?){
        val box=col().apply{setPadding(dp(20),dp(6),dp(20),dp(10))}
        box.addView(label(h.name,17f,bold=true));box.addView(label(date.format(dateFmt)+" · Goal "+habitDisplay(h,h.target)+" "+h.customUnit,13f,true))
        val amount=EditText(this).apply{
            hint="Actual amount ("+h.customUnit+")";contentDescription=hint
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            observed?.let{setText(it.toString().removeSuffix(".0"))}
            box.addView(this)
        }
        FitScreen.style(this,box)
        val dialog=AlertDialog.Builder(this).setTitle("Log actual amount").setView(box).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.show();FitScreen.tint(this,dialog);dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val value=amount.text.toString().trim().toDoubleOrNull()
            if(value==null||!value.isFinite()||value<0.0)amount.error="Enter a non-negative actual amount"
            else{FitTrackHabits.setAmount(this,h,date,value);dialog.dismiss();revealSelectedDay=true;render()}
        }
    }
    private fun customRange() {
        val box=col().apply{setPadding(dp(20),0,dp(20),0)}
        val begin=EditText(this).apply{hint="Start YYYY-MM-DD";setText(today.minusDays(29).toString())}
        val end=EditText(this).apply{hint="End YYYY-MM-DD";setText(today.toString())}
        box.addView(label("Start · YYYY-MM-DD",13f,true));box.addView(begin);box.addView(label("End · YYYY-MM-DD",13f,true));box.addView(end);FitScreen.style(this,box)
        val dialog=AlertDialog.Builder(this).setTitle("Custom date range (up to 366 days)").setView(box)
            .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create()
        dialog.show();FitScreen.tint(this,dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val a=runCatching{LocalDate.parse(begin.text.toString())}.getOrNull()
            val b=runCatching{LocalDate.parse(end.text.toString())}.getOrNull()
            val days=if(a!=null && b!=null)ChronoUnit.DAYS.between(a,b)+1 else 0
            if(days !in 1L..366L || b==null){begin.error="Enter a valid range";return@setOnClickListener}
            range=days.toInt();customEnd=b;dialog.dismiss();render()
        }
    }
    /** Native dialog actions stay keyboard-safe and pinned, with a consistent
     * gap and inset rather than touching full-size framework buttons. */
    private fun polishHabitDialogButtons(dialog:AlertDialog){
        val cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        listOf(cancel to false,save to true).forEach{(button,primary)->
            button.apply{
                setTextColor(if(primary)p.background else p.text);typeface=FitTrackUi.sans(this@HabitsActivity,true);textSize=14f;isAllCaps=false
                minHeight=dp(48);minimumHeight=dp(48);minWidth=dp(96);minimumWidth=dp(96)
                gravity=Gravity.CENTER;backgroundTintList=null;stateListAnimator=null;elevation=0f
                background=FitTrackUi.ripple(this@HabitsActivity,if(primary)p.accent else p.elevated,12,if(primary)p.accent else p.divider)
                setPaddingRelative(dp(16),dp(8),dp(16),dp(8))
                (layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let{params->
                    params.width=if(resources.configuration.fontScale<=1.25f)dp(104) else -2
                    params.height=-2
                    params.setMargins(dp(4),dp(4),dp(4),dp(4));layoutParams=params
                }
            }
        }
        (save.parent as? LinearLayout)?.apply{
            setPaddingRelative(dp(12),dp(4),dp(12),dp(10))
            if(orientation==LinearLayout.HORIZONTAL)gravity=Gravity.END or Gravity.CENTER_VERTICAL
        }
    }
    private fun edit(existing: FitTrackHabits.Habit?) {
        val box=col().apply{setPadding(dp(20),dp(8),dp(20),dp(12))}
        fun section(text:String){
            box.addView(label(text,15f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(14);bottomMargin=dp(3)})
        }
        fun hint(text:String){
            box.addView(label(text,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2);bottomMargin=dp(5)})
        }
        fun field(hintValue:String,value:String="",number:Boolean=false):EditText{
            box.addView(label(hintValue,13f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8);bottomMargin=dp(4)})
            return EditText(this).apply{
                hint=hintValue;contentDescription=hintValue;setText(value)
                setTextColor(p.text);setHintTextColor(p.secondaryText);textSize=15f
                typeface=FitTrackUi.sans(this@HabitsActivity)
                backgroundTintList=null;background=FitTrackUi.ripple(this@HabitsActivity,p.surface,12,p.divider)
                minimumHeight=dp(48);setPadding(dp(12),dp(9),dp(12),dp(9))
                if(number)inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else setSingleLine(true)
                box.addView(this,LinearLayout.LayoutParams(-1,-2))
            }
        }
        val name=field("Habit name",existing?.name.orEmpty())

        section("Icon")
        var chosenIcon=habitPresetKey(existing?.icon)
        var iconChanged=false
        val iconStatus=label("",12f,true,bold=true)
        val iconViews=mutableListOf<Pair<HabitIconPreset,FrameLayout>>()
        fun refreshIcons(){
            iconStatus.text="Selected: "+habitIconPresets.first{it.key==chosenIcon}.title
            iconViews.forEach{(preset,tile)->
                val selected=preset.key==chosenIcon
                tile.isSelected=selected
                tile.background=FitTrackUi.ripple(this@HabitsActivity,if(selected)p.accent else p.surface,12,if(selected)p.accent else p.divider)
                tile.removeAllViews()
                tile.addView(FitTrackUi.icon(this@HabitsActivity,preset.glyph,if(selected)p.background else p.text),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
            }
        }
        // Icons have no text, editable glyphs or emoji keyboard. Preserve a
        // 48dp minimum touch target and balanced columns on compact screens.
        val iconColumns=when{
            resources.configuration.screenWidthDp>=420->6
            resources.configuration.screenWidthDp>=300->4
            else->3
        }
        habitIconPresets.chunked(iconColumns).forEach{group->
            val line=row()
            group.forEach{preset->
                val chip=FrameLayout(this).apply{
                    minimumHeight=dp(48);contentDescription="Choose "+preset.title+" icon"
                    isFocusable=true;isClickable=true;setOnClickListener{chosenIcon=preset.key;iconChanged=true;refreshIcons()}
                }
                iconViews.add(preset to chip)
                line.addView(chip,LinearLayout.LayoutParams(0,dp(48),1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})
            }
            repeat(iconColumns-group.size){line.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{setMargins(dp(3),0,dp(3),0)})}
            box.addView(line)
        }
        box.addView(iconStatus,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        refreshIcons()

        section("Tracking")
        box.addView(label("Tracking mode",13f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
        // Keep the stored MANUAL mode for compatibility; a separate explicit
        // amount-goal choice adds a nonblank unit to the same habit's target.
        val modeChoices=listOf(FitTrackHabits.Mode.MANUAL to false,FitTrackHabits.Mode.MANUAL to true)+FitTrackHabits.Mode.values().drop(1).map{it to false}
        val mode=Spinner(this).apply{
            contentDescription="Tracking mode"
            adapter=ArrayAdapter(this@HabitsActivity,android.R.layout.simple_spinner_dropdown_item,modeChoices.map{(m,amount)->if(amount)"Manual amount (numeric goal)" else m.label})
            setSelection(modeChoices.indexOf((existing?.mode?:FitTrackHabits.Mode.MANUAL) to (existing?.isQuantitative==true)).coerceAtLeast(0))
            backgroundTintList=null;background=FitTrackUi.ripple(this@HabitsActivity,p.surface,12,p.divider)
            minimumHeight=dp(48);setPadding(dp(12),dp(8),dp(12),dp(8))
            box.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        val target=field("Daily target (automatic only)",existing?.let{habitDisplay(it,it.target)}?:"1",true)
        val targetLabel=box.getChildAt(box.childCount-2) as TextView
        val unit=field("Goal unit (e.g. km, minutes, pages)",existing?.customUnit.orEmpty())
        val unitLabel=box.getChildAt(box.childCount-2)
        val unitHint=label("Changing the unit keeps earlier records but does not convert their amounts.",12f,true)
        box.addView(unitHint,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        fun refreshGoalFields(){
            val(m,custom)=modeChoices[mode.selectedItemPosition.coerceIn(modeChoices.indices)]
            val numeric=custom||(m!=FitTrackHabits.Mode.MANUAL&&m!=FitTrackHabits.Mode.WEIGHT)||(existing!=null&&sampleMindfulness(existing)&&m==FitTrackHabits.Mode.MANUAL)
            targetLabel.text=if(custom)"Daily goal value" else "Daily target (automatic only)"
            target.hint=targetLabel.text;target.contentDescription=targetLabel.text
            targetLabel.visibility=if(numeric)View.VISIBLE else View.GONE;target.visibility=targetLabel.visibility
            unitLabel.visibility=if(custom)View.VISIBLE else View.GONE;unit.visibility=unitLabel.visibility;unitHint.visibility=unitLabel.visibility
        }
        mode.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){refreshGoalFields()}
            override fun onNothingSelected(parent:AdapterView<*>?){}
        }
        refreshGoalFields()
        val weekly=field("Weekly completed-day goal (0 for daily)",existing?.weeklyTarget?.toString()?:"0",true)
        hint("Number of scheduled days to complete per week. Use 0 for a daily-only goal.")
        section("Scheduled days")
        val selectedDays=(existing?.weekdays ?: (1..7).toSet()).toMutableSet()
        val names=listOf("Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday")
        val days=names.mapIndexed{index,title->
            CheckBox(this).apply{
                text=title;isChecked=index+1 in selectedDays
                setTextColor(p.text);typeface=FitTrackUi.sans(this@HabitsActivity);textSize=14f
                minimumHeight=dp(48);buttonTintList=android.content.res.ColorStateList.valueOf(p.accent)
                setOnCheckedChangeListener{_,checked->if(checked)selectedDays.add(index+1) else selectedDays.remove(index+1)}
            }
        }
        val dayColumns=if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<1.2f)2 else 1
        days.chunked(dayColumns).forEach{group->
            val line=row()
            group.forEach{line.addView(it,LinearLayout.LayoutParams(0,-2,1f))}
            repeat(dayColumns-group.size){line.addView(View(this),LinearLayout.LayoutParams(0,1,1f))}
            box.addView(line)
        }
        section("Reminder")
        val reminder=field("Reminder HH:mm (optional)",existing?.reminder.orEmpty())
        var editDialog:AlertDialog?=null
        val builder=AlertDialog.Builder(this).setView(ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(box)})
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null)
        if(existing==null)builder.setTitle("Create habit")
        else{
            val header=row().apply{setPadding(dp(18),dp(10),dp(8),dp(4))}
            header.addView(label("Edit habit",20f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            header.addView(habitManagementIcon(if(existing.archived)"restore" else "archive",if(existing.archived)"Restore habit" else "Archive habit"){archiveHabit(existing){editDialog?.dismiss()}},LinearLayout.LayoutParams(dp(48),dp(48)))
            header.addView(habitManagementIcon("delete","Delete habit"){deleteHabit(existing){editDialog?.dismiss()}},LinearLayout.LayoutParams(dp(48),dp(48)))
            builder.setCustomTitle(header)
        }
        val dialog=builder.create()
        editDialog=dialog
        dialog.show();FitScreen.tint(this,dialog);polishHabitDialogButtons(dialog)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim()
            val(m,custom)=modeChoices[mode.selectedItemPosition.coerceIn(modeChoices.indices)]
            val t=if(custom||(m==FitTrackHabits.Mode.MANUAL&&existing!=null&&sampleMindfulness(existing)))target.text.toString().trim().toDoubleOrNull() else if(m==FitTrackHabits.Mode.MANUAL || m==FitTrackHabits.Mode.WEIGHT)1.0 else target.text.toString().toDoubleOrNull()
            val customUnit=if(custom)unit.text.toString().trim() else ""
            val w=weekly.text.toString().toIntOrNull()
            val r=reminder.text.toString().trim()
            when {
                n.isBlank() -> name.error="Name is required"
                t==null || !t.isFinite() || t<=0 -> target.error="Enter a positive target"
                custom&&!FitTrackHabits.validCustomUnit(customUnit) -> unit.error="Enter a unit, up to 24 characters"
                selectedDays.isEmpty() -> days.first().error="Select at least one day"
                w==null || w !in 0..selectedDays.size -> weekly.error="Choose 0 through ${selectedDays.size}"
                r.isNotBlank() && !r.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) -> reminder.error="Use HH:mm (24-hour)"
                else -> {
                    // A legacy description and saved icon remain untouched unless the
                    // user deliberately changes the icon; new habits use vectors only.
                    val icon=if(existing!=null&&!iconChanged)existing.icon else "icon:"+chosenIcon
                    val h=(existing?:FitTrackHabits.Habit(name=n,created=today)).copy(name=n,
                        icon=icon,mode=m,target=t,weeklyTarget=w,weekdays=selectedDays.toSet(),reminder=r,customUnit=customUnit)
                    FitTrackHabits.save(this,h);syncReminder(h);dialog.dismiss();render()
                }
            }
        }
    }
}
