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
    private val today get() = LocalDate.now()
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy")
    private lateinit var content: LinearLayout
    private var detailId: String? = null
    private var showArchived = false
    private var range = 30
    private var customEnd: LocalDate? = null
    private var month = YearMonth.now()
    private var overviewPeriod = 0 // daily/weekly/monthly
    private var selectedHabitDate:LocalDate?=null
    private var selectedDayPanel:View?=null
    private var revealSelectedDay=false
    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private fun label(textValue: String, size: Float = 15f, secondary: Boolean = false, bold: Boolean = false) =
        TextView(this).apply {
            text = textValue; textSize = size
            setTextColor(if (secondary) p.secondaryText else p.text)
            if (bold) setTypeface(null, Typeface.BOLD)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun action(title: String, accent: Boolean = false, hit: () -> Unit): TextView =
        label(title, 14f, bold = true).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(10), dp(8), dp(10), dp(8))
            background = FitTrackUi.ripple(this@HabitsActivity,if(accent)p.accent else p.surface,14,p.divider)
            if (accent) setTextColor(p.background)
            isClickable = true; isFocusable = true
            setOnClickListener { hit() }
        }
    private fun card(): LinearLayout = col().apply {
        background = FitTrackTheme.card(p, 18f, resources.displayMetrics.density)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    private fun addAction(title: String, accent: Boolean = false, hit: () -> Unit) {
        content.addView(action(title, accent, hit), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        detailId = savedInstanceState?.getString("detail") ?: intent.getStringExtra("habitId")
        range = savedInstanceState?.getInt("range", 30) ?: 30
        customEnd=savedInstanceState?.getString("custom_end")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
        selectedHabitDate=savedInstanceState?.getString("selected_day")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
        overviewPeriod=savedInstanceState?.getInt("overview_period",0)?.coerceIn(0,2)?:0
        month=savedInstanceState?.getString("month")?.let{runCatching{YearMonth.parse(it)}.getOrNull()}?:YearMonth.now()
        showArchived=savedInstanceState?.getBoolean("show_archived",false)?:false
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("detail", detailId); outState.putInt("range", range)
        outState.putString("custom_end",customEnd?.toString());outState.putString("selected_day",selectedHabitDate?.toString())
        outState.putInt("overview_period",overviewPeriod);outState.putString("month",month.toString());outState.putBoolean("show_archived",showArchived)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Compatibility with native Activity")
    override fun onBackPressed() { if (detailId != null) { detailId = null; render() } else super.onBackPressed() }
    override fun onResume() { super.onResume(); render() }
    private fun render() {
        window.statusBarColor = p.background; window.navigationBarColor = p.background
        window.decorView.systemUiVisibility = if (FitTrackTheme.isDark(this)) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val shell = col().apply { setBackgroundColor(p.background) }
        val header = row().apply { setPadding(dp(12), dp(8), dp(12), dp(6)) }
        header.addView(FitTrackUi.iconButton(this,"back","Back") { onBackPressed() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(label(if (detailId == null) "Habits" else "Habit detail", 19f, bold = true).apply {
            gravity=Gravity.CENTER;setPadding(0,0,dp(48),0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        shell.addView(header)
        content = col().apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }
        selectedDayPanel=null
        val scroll=ScrollView(this).apply { isFillViewport=true;addView(content) }
        shell.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val h = FitTrackHabits.list(this).firstOrNull { it.id == detailId }
        if (h == null) { detailId = null; overview() } else detail(h)
        FitScreen.insets(this,shell);shell.addView(FitTrackBottomNav.create(this));setContentView(shell)
        if(revealSelectedDay){revealSelectedDay=false;selectedDayPanel?.let{panel->scroll.post{scroll.scrollTo(0,panel.top)}}}
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) FitTrackTheme.fadeIn(content)
    }
    private fun overview() {
        
        val tabs = row()
        listOf("Daily", "Weekly", "Monthly").forEachIndexed { i, title ->
            tabs.addView(action(title, i == overviewPeriod) { overviewPeriod = i; render() },
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        }
        content.addView(tabs)
        if (overviewPeriod == 2) {
            val monthRow = row()
            monthRow.addView(action("‹") { month = month.minusMonths(1); render() })
            monthRow.addView(label(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), 16f, bold=true).apply { gravity=Gravity.CENTER },
                LinearLayout.LayoutParams(0,-2,1f))
            monthRow.addView(action("›") { if (month < YearMonth.now()) { month=month.plusMonths(1); render() } })
            content.addView(monthRow)
        }
        val all = FitTrackHabits.list(this)
        val visible = all.filter { it.archived == showArchived }
        val snap = FitTrackHabits.Snapshot(this)
        if(overviewPeriod==0 && !showArchived){
            card().apply{
                addView(label(today.format(dateFmt),13f,secondary=true))
                addView(label(FitTrackHabits.todaySummary(this@HabitsActivity),23f,bold=true))
                val states=visible.map{snap.status(it,today)}.filter{it!=FitTrackHabits.Status.UNSCHEDULED}
                if(states.isNotEmpty())addView(label("${states.count{it==FitTrackHabits.Status.PENDING}} pending · ${states.count{it==FitTrackHabits.Status.NO_DATA}} awaiting data",12f,secondary=true))
            }
        } else if(overviewPeriod==1){
            content.addView(label("Week of "+FitTrackHabits.weekRange(today).format(dateFmt),14f,secondary=true))
        }
        if (visible.isEmpty()) card().addView(label(if (showArchived) "No archived habits." else "Create your first habit. Choose manual check-ins or available device data.", secondary = true))
        visible.forEach { h ->
            val c = card().apply{setPadding(dp(10),dp(6),dp(6),dp(6))}
            val r = row().apply{minimumHeight=dp(54)}
            if (h.mode == FitTrackHabits.Mode.MANUAL && !h.archived && overviewPeriod == 0) {
                val state = snap.status(h, today)
                r.addView(CheckBox(this).apply {
                    isChecked = state == FitTrackHabits.Status.COMPLETE
                    minWidth=dp(48);minHeight=dp(48)
                    isEnabled = state != FitTrackHabits.Status.UNSCHEDULED
                    contentDescription = "Complete ${h.name} today"
                    buttonTintList = android.content.res.ColorStateList.valueOf(if(isChecked)p.success else p.secondaryText)
                    setOnCheckedChangeListener { _, _ -> FitTrackHabits.toggleToday(this@HabitsActivity, h.id); render() }
                })
            }
            val labels = col()
            labels.addView(label("${h.icon}  ${h.name}",16f,bold=true))
            val mode=if(h.mode==FitTrackHabits.Mode.MANUAL)"Manual" else "Auto · "+h.mode.label
            if(h.weeklyTarget>0)labels.addView(label("${h.weeklyTarget} days / week",12f,secondary=true))
                val rangeStart = when(overviewPeriod) { 1 -> FitTrackHabits.weekRange(today); 2 -> month.atDay(1); else -> today }
            val end = if(overviewPeriod == 2) month.atEndOfMonth() else today
            val states = generateSequence(rangeStart) { it.plusDays(1) }.takeWhile { it <= end }.map { snap.status(h, it) }.toList()
            val summary = FitTrackHabits.summarize(states)
            val state=snap.status(h,today)
            if(overviewPeriod==0 && h.mode!=FitTrackHabits.Mode.MANUAL && state!=FitTrackHabits.Status.UNSCHEDULED){
                val value=snap.value(h,today)
                val observed=if(h.mode==FitTrackHabits.Mode.WEIGHT){
                    if(value!=null)"Reading recorded" else "No reading recorded"
                }else (if(value!=null)format(value) else "—")+" / "+format(h.target)+" "+h.mode.unit
                labels.addView(label(observed,16f,bold=true))
            }
            val subtitle=if(overviewPeriod==0)mode+" · "+stateLabel(state)
                else "${summary.complete} done · ${summary.missed} missed · ${summary.unknown} unknown/pending"
            labels.addView(label(subtitle,12f,secondary=true))
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            if(overviewPeriod!=0 || h.mode!=FitTrackHabits.Mode.MANUAL){
                val ring=FrameLayout(this)
                ring.addView(FitTrackUi.Ring(this,summary.percentage),FrameLayout.LayoutParams(-1,-1))
                val rate=summary.percentage?.let{"$it%"}?:"—"
                ring.addView(FitTrackUi.label(this,rate,10f,false,true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
                ring.contentDescription="Completion $rate for recorded days"
                r.addView(ring,LinearLayout.LayoutParams(dp(48),dp(48)))
            }
    val click={detailId=h.id;range=30;customEnd=null;selectedHabitDate=today;render()}; labels.setOnClickListener{click()};r.addView(FitTrackUi.iconButton(this,"chevron","Details "+h.name,click),LinearLayout.LayoutParams(dp(48),dp(48)))
            c.addView(r)
        }

        if(!showArchived)addAction("+ Add habit",true){edit(null)}
        addAction(if (showArchived) "Show active habits" else "Archived habits (${all.count { it.archived }})") { showArchived = !showArchived; render() }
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
        val snap = FitTrackHabits.Snapshot(this)
        card().apply {
            addView(label("${h.icon}  ${h.name}", 22f, bold=true))
            if(h.description.isNotBlank()) addView(label(h.description, secondary=true))
            addView(label("${h.mode.label} · ${when(h.mode){FitTrackHabits.Mode.MANUAL->"Check-in";FitTrackHabits.Mode.WEIGHT->"Record a reading";else->"${format(h.target)} ${h.mode.unit}"}}", 14f, secondary=true))
            val v=snap.value(h,today)
            val state=snap.status(h,today)
            val todayText=when{
                state==FitTrackHabits.Status.UNSCHEDULED->stateLabel(state)
                h.mode==FitTrackHabits.Mode.WEIGHT && v!=null->"Reading recorded"
                v!=null->format(v)+" "+h.mode.unit
                else->stateLabel(state)
            }
            addView(label("Today: $todayText",16f,bold=true))
            if(h.weeklyTarget > 0) {
                val start = FitTrackHabits.weekRange(today)
                val n = generateSequence(start){it.plusDays(1)}.takeWhile{it <= today}.count{snap.status(h,it)==FitTrackHabits.Status.COMPLETE}
                addView(label("This week: $n / ${h.weeklyTarget} days", 16f, bold=true))
            }
            if(h.reminder.isNotBlank()) {
                val scheduled = FitTrackData(this@HabitsActivity).get("reminder_" + reminderKey(h)).isNotBlank()
                addView(label(if(scheduled) "Reminder: ${h.reminder} (approximate)" else "Reminder: ${h.reminder} · not scheduled", 12f, secondary=true))
            }
        }
        val tabs = row()
        listOf(30 to "30 days",90 to "90 days",0 to "Custom").forEach { (value,title) ->
            tabs.addView(action(title, if(value==0) customEnd!=null else customEnd==null && range==value) {
                if(value==0) customRange() else { range=value; customEnd=null; render() }
            }, LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(4) })
        }
        content.addView(tabs)
        val end = customEnd ?: today
        val start = end.minusDays(range.toLong()-1)
        val dates = (0 until range).map { start.plusDays(it.toLong()) }
        val states = dates.map { snap.status(h,it) }
        val summary = FitTrackHabits.summarize(states)
        val selected=selectedHabitDate?.takeIf{it>=start && it<=end}?:minOf(today,end).coerceAtLeast(start)
        selectedHabitDate=selected
        selectedDayPanel=dayDetail(h,selected,snap)
        val c = card()
        c.addView(label("${start.format(dateFmt)} – ${end.format(dateFmt)}", 14f, secondary=true))
        val headings = row()
        listOf("M","T","W","T","F","S","S").forEach { title ->
            headings.addView(label(title, 12f, secondary=true).apply { gravity=Gravity.CENTER },LinearLayout.LayoutParams(0,-2,1f))
        }
        c.addView(headings)
        val cells = List<LocalDate?>(start.dayOfWeek.value-1) { null } + dates
        cells.chunked(7).forEach { week ->
            val line = row()
            repeat(7) { i ->
                val d = week.getOrNull(i)
                val cell = TextView(this).apply {
                    gravity=Gravity.CENTER; textSize=13f; minHeight=dp(48)
                    if(d != null) {
                        val st=snap.status(h,d)
                        text=d.dayOfMonth.toString(); setTextColor(onColor(color(st)))
                        if(st==FitTrackHabits.Status.FUTURE || st==FitTrackHabits.Status.UNSCHEDULED) setTextColor(p.secondaryText)
                        background=GradientDrawable().apply {
                            cornerRadius=dp(8).toFloat(); setColor(color(st))
                            setStroke(dp(if(d==selected)2 else 1),if(d==selected)p.accent else p.divider)
                        }
                        contentDescription="${d.format(dateFmt)} · ${stateLabel(st)}"
                        isSelected=d==selected;isFocusable=true
                        setOnClickListener { selectedHabitDate=d;revealSelectedDay=true;render() }
                    }
                }
                line.addView(cell,LinearLayout.LayoutParams(0,dp(48),1f).apply{setMargins(dp(2),dp(2),dp(2),dp(2))})
            }
            c.addView(line)
        }
        val results=row()
        listOf("Completion" to (summary.percentage?.let{"$it%"}?:"—"),"Streak" to summary.current.toString(),"Best" to summary.best.toString()).forEach{(name,value)->
            val tile=col().apply{
                background=FitTrackUi.round(this@HabitsActivity,p.elevated,12)
                gravity=Gravity.CENTER;setPadding(0,dp(4),0,dp(4))
                addView(label(name,11f,secondary=true).apply{gravity=Gravity.CENTER})
                addView(label(value,17f,bold=true).apply{gravity=Gravity.CENTER})
            }
            results.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(3)})
        }
        c.addView(results)
        c.addView(label("${summary.complete} completed · ${summary.missed} missed · ${summary.unknown} unknown / pending",12f,secondary=true))
        c.addView(label("Completion uses recorded outcomes. Streaks count scheduled days in this period.",12f,secondary=true))
        c.addView(label("Fixed status colors",13f,bold=true))
        val statuses=listOf(FitTrackHabits.Status.COMPLETE,FitTrackHabits.Status.MISSED,FitTrackHabits.Status.NO_DATA,FitTrackHabits.Status.PENDING,FitTrackHabits.Status.UNSCHEDULED,FitTrackHabits.Status.FUTURE)
        statuses.chunked(2).forEach{pair->
            val legend=row()
            pair.forEach{st->
                legend.addView(View(this).apply{background=FitTrackUi.round(this@HabitsActivity,color(st),6,p.divider)},LinearLayout.LayoutParams(dp(11),dp(11)).apply{marginEnd=dp(4)})
                legend.addView(label(stateLabel(st),12f,secondary=true),LinearLayout.LayoutParams(0,-2,1f))
            }
            c.addView(legend)
        }
            if(!h.archived && h.mode==FitTrackHabits.Mode.MANUAL && today.dayOfWeek.value in h.weekdays)
            addAction(if(snap.status(h,today)==FitTrackHabits.Status.COMPLETE) "Undo today's check-in" else "Complete today",true) {
                FitTrackHabits.toggleToday(this,h.id); render()
            }
        addAction("Edit habit") { edit(h) }
        addAction(if(h.archived) "Restore habit" else "Archive habit") { val updated=h.copy(archived=!h.archived); FitTrackHabits.save(this,updated);syncReminder(updated);detailId=null;render() }
        addAction("Delete habit") {
            AlertDialog.Builder(this).setTitle("Delete ${h.name}?").setMessage("This removes only this habit and its check-ins, not health measurements.")
                .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->syncReminder(h.copy(archived=true));FitTrackHabits.delete(this,h.id);detailId=null;render()}.show().also{FitScreen.tint(this,it)}
        }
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
            val line=row().apply{minimumHeight=dp(40)}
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
            if(!h.archived && state!=FitTrackHabits.Status.UNSCHEDULED && state!=FitTrackHabits.Status.FUTURE){
                fun mark(next:FitTrackHabits.Status){FitTrackHabits.setManual(this,h,date,next);revealSelectedDay=true;render()}
                val controls=row()
                controls.addView(action("Mark completed"){mark(FitTrackHabits.Status.COMPLETE)},LinearLayout.LayoutParams(0,dp(48),1f).apply{marginEnd=dp(4)})
                controls.addView(action("Mark missed"){mark(FitTrackHabits.Status.MISSED)},LinearLayout.LayoutParams(0,dp(48),1f))
                panel.addView(controls)
                panel.addView(action("Clear check-in"){mark(FitTrackHabits.Status.NO_DATA)},LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(4)})
            }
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
        val dialog=AlertDialog.Builder(this).setTitle(if(existing==null)"Create habit" else "Edit habit").setView(ScrollView(this).apply{addView(box)})
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.show();FitScreen.tint(this,dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim()
            val m=modes[mode.selectedItemPosition.coerceIn(modes.indices)]
            val t=if(m==FitTrackHabits.Mode.MANUAL || m==FitTrackHabits.Mode.WEIGHT)1.0 else target.text.toString().toDoubleOrNull()
            val w=weekly.text.toString().toIntOrNull()
            val r=reminder.text.toString().trim()
            when {
                n.isBlank() -> name.error="Name is required"
                t==null || !t.isFinite() || t<=0 -> target.error="Enter a positive target"
                selectedDays.isEmpty() -> days.first().error="Select at least one day"
                w==null || w !in 0..selectedDays.size -> weekly.error="Choose 0 through ${selectedDays.size}"
                r.isNotBlank() && !r.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) -> reminder.error="Use HH:mm (24-hour)"
                else -> {
                    val h=(existing?:FitTrackHabits.Habit(name=n)).copy(name=n,description=desc.text.toString().trim(),
                        icon=icon.text.toString().trim().ifBlank{"✓"}.take(8),mode=m,target=t,weeklyTarget=w,weekdays=selectedDays.toSet(),reminder=r)
                    FitTrackHabits.save(this,h);syncReminder(h);dialog.dismiss();render()
                }
            }
        }
    }
}
