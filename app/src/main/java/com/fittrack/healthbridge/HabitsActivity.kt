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
        showSelectedDay=savedInstanceState?.getBoolean("show_selected_day",false)?:false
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
    override fun onResume() { super.onResume(); render() }
    private fun render() {
        window.statusBarColor = p.background; window.navigationBarColor = p.background
        window.decorView.systemUiVisibility = if (FitTrackTheme.isDark(this)) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val shell = col().apply { background=FitTrackTheme.pageBackground(p);clipChildren=false;clipToPadding=true }
        shell.addView(FitTrackUi.brandHeader(this))
        content = col().apply { clipToPadding=false;setPadding(dp(if(detailId==null)19 else 15), dp(2), dp(if(detailId==null)16 else 19), dp(10)) }
        selectedDayPanel=null
        val scroll=ScrollView(this).apply { isFillViewport=false;clipChildren=true;clipToPadding=true;addView(content) }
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
    private fun title(text:String,subtitle:String,back:Boolean=false,icon:String?=null){
        val r=row()
        if(back)r.addView(FitTrackUi.iconButton(this,"back","Back"){onBackPressed()},LinearLayout.LayoutParams(dp(32),dp(40)))
        if(icon!=null){
            val tile=FrameLayout(this).apply{background=FitTrackUi.gradientCard(this@HabitsActivity,11,true)}
            tile.addView(FitTrackUi.icon(this,icon,HabitNutritionCharts.violet(this)),FrameLayout.LayoutParams(dp(29),dp(29),Gravity.CENTER))
            r.addView(tile,LinearLayout.LayoutParams(dp(45),dp(45)).apply{marginStart=dp(10);marginEnd=dp(14)})
        }
        val box=col()
        box.addView(label(text,if(back)27f else 30f,bold=true).apply{typeface=FitTrackUi.editorial(this@HabitsActivity);setPadding(0,dp(2),0,0)})
        box.addView(label(subtitle,12f,secondary=false).apply{setPadding(0,0,0,0);textScaleX=if(back)1.04f else .93f})
        r.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply{if(!back)marginStart=dp(8)});content.addView(r,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(back)4 else 0);bottomMargin=dp(if(back)11 else 7)})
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
            h.id==NutritionHabitReferenceFixture.SLEEP_ID && h.mode==FitTrackHabits.Mode.SLEEP -> (v?.let{val mins=(it*60).roundToInt();"${mins/60}h ${mins%60}m"}?:"—")+" / "+format(h.target)+"h"
            sampleMindfulness(h)->(v?.let{format(it)}?:"—")+" / "+format(h.target)+" min"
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
    private fun miniTabs():LinearLayout=row().apply{
        background=FitTrackUi.round(this@HabitsActivity,p.surface,9,p.divider)
        listOf("Daily","Weekly","Monthly").forEachIndexed{i,t->
            addView(action(t,i==overviewPeriod){overviewPeriod=i;render()}.apply{textSize=11.7f;isSelected=i==overviewPeriod;minimumHeight=dp(34)},LinearLayout.LayoutParams(0,-2,1f))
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
        val overview=card().apply{setPadding(dp(10),dp(10),dp(10),dp(10))};val chart=if(wide)row().apply{gravity=Gravity.CENTER_VERTICAL} else col()
        val ring=FrameLayout(this)
        ring.addView(HabitNutritionCharts.Ring(this,if(states.isEmpty())null else completed*100/states.size,-2f),FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            addView(label("Daily\nCompletion",13.8f).apply{gravity=Gravity.CENTER})
            addView(label("$completed/${states.size}",35f,bold=true).apply{gravity=Gravity.CENTER})
            addView(label("habits",12.8f).apply{gravity=Gravity.CENTER})
        }
        ring.addView(center,FrameLayout.LayoutParams(-1,-1))
        chart.addView(ring,if(wide)LinearLayout.LayoutParams(0,habitScaledHeight(141),.94f) else LinearLayout.LayoutParams(-1,habitScaledHeight(166)))
        chart.addView(View(this).apply{setBackgroundColor(p.divider)},if(wide)LinearLayout.LayoutParams(dp(1),habitScaledHeight(141)).apply{setMargins(dp(6),0,dp(7),0)} else LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(8),0,dp(8))})
        val trend=col()
        trend.addView(label("Completion Trend",13.5f,bold=true).apply{gravity=Gravity.START;setPadding(dp(3),dp(3),0,dp(4))})
        val trendDates=(6 downTo 0).map{selected.minusDays(it.toLong())}
        val rates=trendDates.map{d->val st=scheduled(d);if(st.isEmpty())null else st.count{it==FitTrackHabits.Status.COMPLETE}*100.0/st.size}
        trend.addView(HabitNutritionCharts.Bars(this,rates,100.0,trendDates.map{it.format(DateTimeFormatter.ofPattern("EEE",Locale.getDefault()))}),LinearLayout.LayoutParams(-1,habitScaledHeight(84)))
        trend.addView(miniTabs(),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
        chart.addView(trend,if(wide)LinearLayout.LayoutParams(0,-2,1.06f) else LinearLayout.LayoutParams(-1,-2));overview.addView(chart)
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
        content.addView(dateRow,LinearLayout.LayoutParams(-1,-2).apply{setMargins(dp(5),0,dp(5),0)})
        val heading=row().apply{setPadding(dp(4),0,dp(3),0)}
        heading.addView(label(if(showArchived)"Archived habits" else listOf("Daily Habits","Weekly Habits","Monthly Habits")[overviewPeriod],18f,bold=true).apply{typeface=FitTrackUi.editorial(this@HabitsActivity)},LinearLayout.LayoutParams(0,-2,1f))
        if(overviewPeriod==0)heading.addView(label("$completed/${states.size} complete",13.4f))
        content.addView(heading)
        if(visible.isEmpty())card().addView(label(if(showArchived)"No archived habits." else "Create your first habit.",secondary=true))
        visible.forEach{h->
            val c=card().apply{setPadding(dp(9),dp(5),dp(7),dp(5));(layoutParams as LinearLayout.LayoutParams).apply{bottomMargin=dp(4);marginStart=dp(3);marginEnd=dp(4)}}
            val r=row().apply{minimumHeight=dp(34)}
            val iconColor=if(h.mode==FitTrackHabits.Mode.PROTEIN || sampleMindfulness(h))HabitNutritionCharts.violet(this) else if(h.mode==FitTrackHabits.Mode.STEPS)p.text else p.accent
            r.addView(if(sampleMindfulness(h))HabitNutritionCharts.Symbol(this,"lotus",iconColor) else FitTrackUi.icon(this,habitIcon(h),iconColor),LinearLayout.LayoutParams(dp(26),dp(26)).apply{marginEnd=dp(9)})
            val labels=col()
            labels.addView(label(h.name,12.2f,bold=true).apply{setPadding(0,0,0,0)})
            val start=when(overviewPeriod){1->FitTrackHabits.weekRange(selected);2->month.atDay(1);else->selected}
            val end=when(overviewPeriod){1->minOf(today,start.plusDays(6));2->minOf(today,month.atEndOfMonth());else->selected}
            val summary=FitTrackHabits.summarize(generateSequence(start){it.plusDays(1)}.takeWhile{it<=end}.map{snap.status(h,it)}.toList())
            val state=snap.status(h,selected)
            val mode=if(manualCheck(h))"Manual" else "Automatic"
            val source=snap.sourceOf(h,selected)
            val subtitle=if(overviewPeriod==0)sampleHabitSubtitle(h,selected,state)?:listOfNotNull(mode,if(state==FitTrackHabits.Status.COMPLETE)null else stateLabel(state),source?.let{if(demoSession){if(manualCheck(h))"Sample check-in" else "Sample records"}else it}).joinToString(" · ")
                else "${summary.complete} done · ${summary.missed} missed · ${summary.unknown} unknown/pending"
            labels.addView(label(subtitle,10.7f,secondary=true).apply{setPadding(0,dp(2),0,0);contentDescription=subtitle})
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            if(overviewPeriod==0){
                if((h.mode!=FitTrackHabits.Mode.MANUAL || sampleMindfulness(h)) && state!=FitTrackHabits.Status.UNSCHEDULED){
                    val value=snap.value(h,selected)
                    val valueLabel=label(sampleHabitValue(h,value)?:if(h.mode==FitTrackHabits.Mode.WEIGHT){if(value!=null)"Recorded" else "—"} else (value?.let{format(it)}?:"—")+" / "+format(h.target)+(if(h.mode==FitTrackHabits.Mode.STEPS)"" else " "+h.mode.unit),12.5f,bold=true).apply{gravity=if(wide)Gravity.END else Gravity.START;if(wide)maxWidth=dp(115);setPadding(dp(if(wide)5 else 0),dp(2),dp(3),dp(2))}
                    if(wide)r.addView(valueLabel) else labels.addView(valueLabel)
                }
                if(manualCheck(h) && !h.archived){
                    r.addView(CheckBox(this).apply{
                        isChecked=state==FitTrackHabits.Status.COMPLETE;minWidth=0;minimumWidth=0
                        isEnabled=state!=FitTrackHabits.Status.UNSCHEDULED && selected<=today
                        contentDescription="Complete ${h.name} "+if(selected==today)"today" else selected.format(dateFmt)
                        buttonTintList=android.content.res.ColorStateList.valueOf(if(isChecked)p.success else p.secondaryText)
                        setOnCheckedChangeListener{_,checked->FitTrackHabits.setManual(this@HabitsActivity,h,selected,if(checked)FitTrackHabits.Status.COMPLETE else FitTrackHabits.Status.NO_DATA);render()}
                    },LinearLayout.LayoutParams(dp(36),dp(40)))
                }else{
                    val mark=label(if(state==FitTrackHabits.Status.COMPLETE)"✓" else if(state==FitTrackHabits.Status.MISSED)"×" else "○",13f,bold=true).apply{
                        gravity=Gravity.CENTER;contentDescription=stateLabel(state)
                        if(state==FitTrackHabits.Status.COMPLETE){background=FitTrackUi.round(this@HabitsActivity,p.success,5);setTextColor(p.background)}
                        else setTextColor(if(state==FitTrackHabits.Status.MISSED)p.missed else p.secondaryText)
                    }
                    r.addView(mark,LinearLayout.LayoutParams(dp(21),dp(22)).apply{marginStart=dp(7);marginEnd=dp(4)})
                }
            }else r.addView(label(summary.percentage?.let{"$it%"}?:"—",13f,bold=true))
            val click={openHabit(h,selected)}
            r.setOnClickListener{click()};labels.setOnClickListener{click()};r.isFocusable=true
            labels.contentDescription="Details "+h.name
            r.contentDescription=h.name+" · "+stateLabel(state)+(source?.let{" · "+it}?:"")
            c.addView(r)
        }
        if(!showArchived){
            val buttons=row()
            buttons.addView(action("+ Add habit"){edit(null)}.apply{background=HabitNutritionCharts.slate(this@HabitsActivity,10,true);textSize=13.8f;typeface=FitTrackUi.sans(this@HabitsActivity,false);minimumHeight=dp(42)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(7)})
            val detailsButton=row().apply{
                background=HabitNutritionCharts.slate(this@HabitsActivity,10,true);setPadding(dp(10),0,dp(6),0)
                addView(FitTrackUi.icon(this@HabitsActivity,"analytics"),LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginEnd=dp(6)})
                addView(label("Habit Details",13.8f).apply{gravity=Gravity.CENTER;minimumHeight=dp(42)},LinearLayout.LayoutParams(0,-2,1f))
                addView(FitTrackUi.icon(this@HabitsActivity,"chevron"),LinearLayout.LayoutParams(dp(18),dp(18)))
                contentDescription="Habit Details ›";isClickable=true;isFocusable=true;setOnClickListener{habitChooser(all,selected)}
            }
            buttons.addView(detailsButton,LinearLayout.LayoutParams(0,-2,1f))
            content.addView(buttons,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5);bottomMargin=dp(12)})
            card().apply{
                background=HabitNutritionCharts.slate(this@HabitsActivity,10);setPadding(dp(9),dp(7),dp(9),dp(8))
                (layoutParams as LinearLayout.LayoutParams).apply{marginStart=-dp(9);marginEnd=-dp(6)}
                addView(historyText("Habit history",15.5f,bold=true))
                addView(historyText("$completed / ${states.size} completed · Open a habit for its calendar",12f,secondary=true))
                fun historyRow(name:String,value:String,hit:(()->Unit)?=null){
                    addView(View(this@HabitsActivity).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(2);bottomMargin=dp(2)})
                    val line=row()
                    line.addView(historyText(name,secondary=true).apply{setPadding(0,dp(1),0,dp(1))},LinearLayout.LayoutParams(0,-2,1f))
                    line.addView(historyText(value,bold=true).apply{gravity=Gravity.END;setPadding(0,dp(1),0,dp(1))})
                    if(hit!=null){line.isClickable=true;line.isFocusable=true;line.setOnClickListener{hit()}}
                    addView(line)
                }
                historyRow(if(selected==today)"Today" else selected.format(dateFmt),"$completed / ${states.size}")
                historyRow("Habit types",visible.map{if(manualCheck(it))"Manual" else "Auto"}.distinct().joinToString(" + ").replace("Auto + Manual","Auto + manual"))
                historyRow("Review","Weekly overview →"){overviewPeriod=1;render()}
            }
        }
        if(showArchived)addAction("Show active habits"){showArchived=false;render()}
    }
    private fun openHabit(h:FitTrackHabits.Habit,date:LocalDate){
        detailId=h.id;range=0;customEnd=null;selectedHabitDate=date;detailMonth=YearMonth.from(date);showSelectedDay=false;render()
    }
    private fun habitChooser(all:List<FitTrackHabits.Habit>,date:LocalDate){
        val active=all.filterNot{it.archived}
        val options=active.map{it.name}+"Archived habits (${all.count{it.archived}})"
        AlertDialog.Builder(this).setTitle("Habit Details").setItems(options.toTypedArray()){_,index->
            if(index==active.size){showArchived=true;render()}else openHabit(active[index],date)
        }.setNegativeButton("Close",null).show().also{FitScreen.tint(this,it)}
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
        title("Habit Detail",if(sampleManualGoal(h) && h.mode==FitTrackHabits.Mode.PROTEIN)"Protein" else h.name,true,habitIcon(h))
        val current=snap.value(h,today)
        val state=snap.status(h,today)
        val wide=wideHabitColumns()
        val progress=card().apply{setPadding(dp(13),dp(9),dp(13),dp(9))}
        val split=if(wide)row() else col()
        val left=col()
        left.addView(label("Progress (Today)",13.2f,bold=true))
        val observed=when(h.mode){FitTrackHabits.Mode.MANUAL->stateLabel(state);FitTrackHabits.Mode.WEIGHT->if(current!=null)"Recorded" else "—";else->current?.let{format(it)}?:"—"}
        val remainder=if(h.mode==FitTrackHabits.Mode.MANUAL || h.mode==FitTrackHabits.Mode.WEIGHT)"" else " / "+format(h.target)+" "+h.mode.unit
        left.addView(label(observed+remainder,30f,bold=true).apply{
            if(remainder.isNotBlank())text=android.text.SpannableString(observed+remainder).apply{
                setSpan(android.text.style.RelativeSizeSpan(.66f),observed.length,length,0);setSpan(android.text.style.StyleSpan(Typeface.NORMAL),observed.length,length,0)
            }
        })
        if(h.mode!=FitTrackHabits.Mode.MANUAL && current!=null && h.target>0){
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
        metric("goal","Goal",if(h.mode==FitTrackHabits.Mode.MANUAL)"Check in" else format(h.target)+" "+h.mode.unit+" daily",HabitNutritionCharts.violet(this))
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
        val c = card().apply{setPadding(dp(9),dp(6),dp(9),dp(6))}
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
        if(h.mode!=FitTrackHabits.Mode.MANUAL && h.mode!=FitTrackHabits.Mode.WEIGHT){
            stat("Best",recordedValues.maxOrNull()?.let{format(it)+" "+h.mode.unit}?:"—")
            past.addView(View(this).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,dp(1)))
            stat("Avg.",recordedValues.takeIf{it.isNotEmpty()}?.average()?.let{format(it)+" "+h.mode.unit}?:"—")
        }else{
            stat("Best streak","${summary.best}")
            stat("Completion",summary.percentage?.let{"$it%"}?:"—")
        }
        results.addView(streak,if(wide)LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)} else LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(6)})
        results.addView(past,if(wide)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
        content.addView(results,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        val editButton=row().apply{
            background=HabitNutritionCharts.slate(this@HabitsActivity,11,true);setPadding(dp(17),0,dp(8),0)
            isFocusable=true;isClickable=true;contentDescription="Edit habit";setOnClickListener{edit(h)}
            addView(FitTrackUi.icon(this@HabitsActivity,"edit",p.accent),LinearLayout.LayoutParams(dp(23),dp(24)).apply{marginEnd=dp(8)})
            addView(label("Edit habit",15f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            addView(FitTrackUi.icon(this@HabitsActivity,"chevron"),LinearLayout.LayoutParams(dp(20),dp(23)))
        }
        content.addView(editButton,LinearLayout.LayoutParams(-1,habitScaledHeight(43)).apply{bottomMargin=dp(8)})
        val history=card().apply{
            background=HabitNutritionCharts.slate(this@HabitsActivity,10);setPadding(dp(9),dp(6),dp(9),dp(6))
            (layoutParams as LinearLayout.LayoutParams).apply{topMargin=dp(14);marginStart=-dp(4);marginEnd=-dp(9)}
        }
        history.addView(historyText("Recorded days",15.5f,bold=true))
        history.addView(historyText("Completed, missed and unknown shown separately.",12f,true))
        dates.filter{it<=today}.takeLast(3).asReversed().forEach{date->
            history.addView(View(this).apply{setBackgroundColor(p.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(3);bottomMargin=dp(3)})
            val line=row()
            line.addView(historyText(date.format(if(demoSession)DateTimeFormatter.ofPattern("d MMM",Locale.US) else dateFmt),secondary=true).apply{setPadding(0,dp(1),0,dp(1));contentDescription=date.format(dateFmt)},LinearLayout.LayoutParams(0,-2,1f))
            val st=snap.status(h,date)
            line.addView(historyText(snap.value(h,date)?.let{format(it)+" "+h.mode.unit}?:if(sampleManualGoal(h))"No entry" else stateLabel(st),bold=true).apply{setPadding(0,dp(1),0,dp(1))})
            line.setOnClickListener{selectedHabitDate=date;showSelectedDay=true;revealSelectedDay=true;render()};history.addView(line)
        }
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
    private fun manageHabit(h:FitTrackHabits.Habit){
        val archive=if(h.archived)"Restore habit" else "Archive habit"
        AlertDialog.Builder(this).setTitle("Manage habit").setItems(arrayOf(archive,"Delete habit")){_,i->
            if(i==0){
                val updated=h.copy(archived=!h.archived);FitTrackHabits.save(this,updated);syncReminder(updated);detailId=null;showSelectedDay=false;render()
            }else AlertDialog.Builder(this).setTitle("Delete ${h.name}?").setMessage("This removes only this habit and its check-ins, not health measurements.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->syncReminder(h.copy(archived=true));FitTrackHabits.delete(this,h.id);detailId=null;showSelectedDay=false;render()}.show().also{FitScreen.tint(this,it)}
        }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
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
    private fun dayDetail(h:FitTrackHabits.Habit,date:LocalDate,snap:FitTrackHabits.Snapshot):LinearLayout {
        val panel=card()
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
        if(h.mode!=FitTrackHabits.Mode.MANUAL){
            val recorded=if(state==FitTrackHabits.Status.FUTURE || state==FitTrackHabits.Status.UNSCHEDULED)"—"
                else if(h.mode==FitTrackHabits.Mode.WEIGHT)if(value!=null)"Reading recorded" else "—"
                else if(value!=null)format(value)+" "+h.mode.unit else "—"
            detailRow("Recorded",recorded)
            detailRow("Target",if(h.mode==FitTrackHabits.Mode.WEIGHT)"Record a reading" else format(h.target)+" "+h.mode.unit)
            detailRow("Source",if(state==FitTrackHabits.Status.FUTURE || state==FitTrackHabits.Status.UNSCHEDULED)"—" else snap.sourceOf(h,date)?:"—")
            if(state==FitTrackHabits.Status.NO_DATA && value!=null)panel.addView(label("Recorded value available; this day's completion is not established.",12f,secondary=true))
        }else{
            detailRow("Recorded",when(state){FitTrackHabits.Status.COMPLETE->"Completed";FitTrackHabits.Status.MISSED->"Missed";else->"—"})
            detailRow("Target","Check in")
            detailRow("Source",snap.sourceOf(h,date)?:"—")
        }
        if(manualCheck(h) && !h.archived && state!=FitTrackHabits.Status.UNSCHEDULED && state!=FitTrackHabits.Status.FUTURE){
                if(sampleManualGoal(h))panel.addView(label("Sample manual check-in; not an assertion that the numeric goal was met.",10f,true))
                fun mark(next:FitTrackHabits.Status){FitTrackHabits.setManual(this,h,date,next);revealSelectedDay=true;render()}
                val controls=row()
                controls.addView(action("Mark completed"){mark(FitTrackHabits.Status.COMPLETE)},LinearLayout.LayoutParams(0,dp(48),1f).apply{marginEnd=dp(4)})
                controls.addView(action("Mark missed"){mark(FitTrackHabits.Status.MISSED)},LinearLayout.LayoutParams(0,dp(48),1f))
                panel.addView(controls)
                panel.addView(action("Clear check-in"){mark(FitTrackHabits.Status.NO_DATA)},LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(4)})
        }
        return panel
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
    private fun edit(existing: FitTrackHabits.Habit?) {
        val box=col().apply{setPadding(dp(20),dp(4),dp(20),dp(8))}
        fun field(hintValue:String,value:String="",number:Boolean=false):EditText=EditText(this).apply{
            hint=hintValue;setText(value);if(number)inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if(value.isNotBlank())box.addView(label(hintValue,12f,true));box.addView(this)
        }
        val name=field("Habit name",existing?.name.orEmpty())
        val desc=field("Description (optional)",existing?.description.orEmpty())
        val icon=field("Icon / emoji",existing?.icon?:"✓")
        box.addView(label("Tracking mode",13f))
        val modes=FitTrackHabits.Mode.values()
        val mode=Spinner(this).apply{
            adapter=ArrayAdapter(this@HabitsActivity,android.R.layout.simple_spinner_dropdown_item,modes.map{it.label})
            setSelection(existing?.mode?.ordinal?:0);box.addView(this)
        }
        val target=field("Daily target (automatic only)",existing?.target?.let{format(it)}?:"1",true)
        val weekly=field("Weekly completed-day goal (0 for daily)",existing?.weeklyTarget?.toString()?:"0",true)
        box.addView(label("Scheduled days",13f))
        val selectedDays=(existing?.weekdays ?: (1..7).toSet()).toMutableSet()
        val names=listOf("Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday")
        val days=names.mapIndexed{index,title->
            CheckBox(this).apply{text=title;isChecked=index+1 in selectedDays
                setOnCheckedChangeListener{_,checked->if(checked)selectedDays.add(index+1) else selectedDays.remove(index+1)}
                box.addView(this)}
        }
        val reminder=field("Reminder HH:mm (optional)",existing?.reminder.orEmpty())
        FitScreen.style(this,box)
        val builder=AlertDialog.Builder(this).setTitle(if(existing==null)"Create habit" else "Edit habit").setView(ScrollView(this).apply{addView(box)})
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null)
        if(existing!=null)builder.setNeutralButton("Manage"){_,_->manageHabit(existing)}
        val dialog=builder.create()
        dialog.show();FitScreen.tint(this,dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim()
            val m=modes[mode.selectedItemPosition.coerceIn(modes.indices)]
            val t=if(m==FitTrackHabits.Mode.MANUAL && existing!=null && sampleMindfulness(existing))target.text.toString().toDoubleOrNull() else if(m==FitTrackHabits.Mode.MANUAL || m==FitTrackHabits.Mode.WEIGHT)1.0 else target.text.toString().toDoubleOrNull()
            val w=weekly.text.toString().toIntOrNull()
            val r=reminder.text.toString().trim()
            when {
                n.isBlank() -> name.error="Name is required"
                t==null || !t.isFinite() || t<=0 -> target.error="Enter a positive target"
                selectedDays.isEmpty() -> days.first().error="Select at least one day"
                w==null || w !in 0..selectedDays.size -> weekly.error="Choose 0 through ${selectedDays.size}"
                r.isNotBlank() && !r.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) -> reminder.error="Use HH:mm (24-hour)"
                else -> {
                    val h=(existing?:FitTrackHabits.Habit(name=n,created=today)).copy(name=n,description=desc.text.toString().trim(),
                        icon=icon.text.toString().trim().ifBlank{"✓"}.take(8),mode=m,target=t,weeklyTarget=w,weekdays=selectedDays.toSet(),reminder=r)
                    FitTrackHabits.save(this,h);syncReminder(h);dialog.dismiss();render()
                }
            }
        }
    }
}
