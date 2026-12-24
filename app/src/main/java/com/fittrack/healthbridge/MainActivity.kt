package com.fittrack.healthbridge

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val data by lazy { FitTrackData(this) }
    private val palette get() = FitTrackTheme.palette(this)
    private lateinit var content: LinearLayout
    private var screen = "Home"
    private val back = ArrayDeque<String>()
    private var range = 30
    private var metric = "Weight"
    private var day = LocalDate.now()
    private var busy = false
    private val syncPrefs by lazy { getSharedPreferences("fittrack_sync", MODE_PRIVATE) }
    private val permissionLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { refresh() }
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching { contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(backup().toString(2)) } ?: error("Cannot open file") }.onSuccess { toast("Backup exported") }.onFailure { toast("Export failed") }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        screen = savedInstanceState?.getString("page") ?: "Home"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (back.isNotEmpty()) { screen = back.removeLast(); render() }
                else if (screen != "Home") { screen = "Home"; render() }
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("page",screen); super.onSaveInstanceState(outState) }
    override fun onResume() { super.onResume(); if (::content.isInitialized) render(); if (!busy && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE && System.currentTimeMillis()-syncPrefs.getLong("last_attempt",0L)>15*60*1000) refresh() }
    private fun dp(n:Int) = (n*resources.displayMetrics.density+.5f).toInt()
    private fun col() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun label(t:String, size:Float=14f, muted:Boolean=false, bold:Boolean=false) = TextView(this).apply {
        text=t; textSize=size; setTextColor(if(muted) palette.secondaryText else palette.text)
        if(bold) setTypeface(null,Typeface.BOLD)
        setPadding(0,dp(3),0,dp(3))
    }
    private fun add(parent:LinearLayout, view:View, top:Int=0) { parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(top) }) }
    private fun card(parent:LinearLayout=content, block:LinearLayout.()->Unit):LinearLayout {
        val v=col().apply { background=FitTrackTheme.card(palette,18f,resources.displayMetrics.density); setPadding(dp(16),dp(12),dp(16),dp(12)); block() }
        add(parent,v,10); return v
    }
    private fun caption(parent:LinearLayout,t:String) { add(parent,label(t,12f,true)) }
    private fun heading(t:String) { add(content,label(t,19f,bold=true),16) }
    private fun action(t:String, click:()->Unit) = label(t,15f,bold=true).apply {
        gravity=Gravity.CENTER; minHeight=dp(48); setPadding(dp(10),dp(8),dp(10),dp(8))
        background=GradientDrawable().apply { setColor(palette.elevated); cornerRadius=dp(13).toFloat() }
        isClickable=true; isFocusable=true
        setOnClickListener { click() }
    }
    private fun button(t:String, click:()->Unit) { add(content,action(t,click),10) }
    private fun link(parent:LinearLayout,t:String,click:()->Unit) { add(parent,action(t,click),6) }
    private fun open(page:String, tab:Boolean=false) {
        if (screen==page) return
        if(tab) back.clear() else back.addLast(screen)
        screen=page; render(true)
    }
    private fun launch(type:Class<*>) { startActivity(Intent(this,type)) }
    private fun toast(message:String) = Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun render(motion:Boolean=false) {
        val dark=FitTrackTheme.isDark(this)
        window.statusBarColor=palette.background; window.navigationBarColor=palette.background
        window.decorView.systemUiVisibility=if(dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=col().apply { setBackgroundColor(palette.background) }
        root.setOnApplyWindowInsetsListener { v,i ->
            if(android.os.Build.VERSION.SDK_INT>=30) { val bars=i.getInsets(WindowInsets.Type.systemBars()); v.setPadding(bars.left,bars.top,bars.right,bars.bottom) }
            else { v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom) }
            i
        }
        if(android.os.Build.VERSION.SDK_INT>=30) window.setDecorFitsSystemWindows(false)
        val header=row().apply { setPadding(dp(18),dp(8),dp(18),dp(8)) }
        if(screen !in listOf("Home","Measure","Analytics","Profile")) {
            header.addView(action("‹") { if(back.isNotEmpty()) { screen=back.removeLast();render() } else open("Home",true) },LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        header.addView(label(if(screen=="Home") "FitTrack AI" else screen,24f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        header.addView(action("+") { day=LocalDate.now();open("Quick add") }.apply { contentDescription="Quick add" },LinearLayout.LayoutParams(dp(48),dp(48)))
        add(root,header)
        val scroll=ScrollView(this).apply { isFillViewport=true }
        content=col().apply { setPadding(dp(16),0,dp(16),dp(20)) }
        scroll.addView(content); root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val nav=row().apply { setPadding(dp(6),dp(6),dp(6),dp(6)); setBackgroundColor(palette.surface) }
        listOf("Home" to "⌂","Habits" to "✓","Measure" to "◉","Analytics" to "▥","Profile" to "○").forEach { (page,icon) ->
            val selected=screen==page
            val tab=label("$icon\n$page",12f,bold=selected).apply {
                gravity=Gravity.CENTER; minHeight=dp(54); setTextColor(if(selected) palette.accent else palette.secondaryText)
                contentDescription=page; isSelected=selected; isFocusable=true
                setOnClickListener { if(page=="Habits") launch(HabitsActivity::class.java) else open(page,true) }
            }
            nav.addView(tab,LinearLayout.LayoutParams(0,-2,1f))
        }
        add(root,nav)
        setContentView(root)
        when(screen) {
            "Home" -> home()
            "Measure" -> measure()
            "Analytics" -> analytics()
            "Profile" -> profile()
            "Timeline" -> timeline()
            "Nutrition" -> nutrition()
            "Sleep" -> sleep()
            "Goals" -> goals()
            "Reports" -> reports()
            "Insights" -> insights()
            "Reminders" -> reminders()
            "Data sync" -> sync()
            "Settings" -> settings()
            "Quick add" -> quickAdd()
            else -> home()
        }
        if(motion && ValueAnimator.areAnimatorsEnabled()) FitTrackTheme.fadeIn(content)
    }
    private fun number(v:Double?,digits:Int=1) = v?.let { "%.${digits}f".format(Locale.US,it) } ?: "—"
    private fun daysJson()=runCatching { JSONObject(syncPrefs.getString("days","{}")) }.getOrDefault(JSONObject())
    private fun synced(d:LocalDate,key:String):Double? = daysJson().optJSONObject(d.toString())?.optDouble(key)?.takeIf { it.isFinite() && it>=0 }
    private fun local(d:LocalDate,key:String):Double? = data.logs().filter { it.date==d.toString() }.mapNotNull { it.values[key] }.takeIf { it.isNotEmpty() }?.sum()
    // Imported nutrition is preferred, not summed with manual records, avoiding cross-source double-counting.
    private fun daily(d:LocalDate,key:String):Double? = synced(d,key) ?: local(d,key)
    private fun source(d:LocalDate,key:String) = when { synced(d,key)!=null -> daysJson().optJSONObject(d.toString())?.optString(key+"Source")?.takeIf{it.isNotBlank()}?.let{"Health Connect · "+it} ?: "Health Connect";local(d,key)!=null -> "Manual";else -> "No data" }
    private fun dateLabel(d:LocalDate) = d.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy",Locale.getDefault()))
    private fun stat(parent:LinearLayout,name:String,value:String,sub:String) {
        val box=col().apply { background=FitTrackTheme.card(palette,14f,resources.displayMetrics.density); setPadding(dp(12),dp(10),dp(10),dp(10)); addView(label(name,12f,true)); addView(label(value,23f,bold=true)); addView(label(sub,11f,true)) }
        parent.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(5) })
    }
    private fun home() {
        add(content,label("Your day",30f,bold=true)); caption(content,dateLabel(LocalDate.now()))
        val today=LocalDate.now()
        val last=ScaleHistory.read(this).firstOrNull()
        card { addView(label("Latest weight",14f,true)); addView(label(number(last?.metrics?.get("Weight"),2)+" kg",38f,bold=true)); caption(this,last?.timestamp ?: "No completed measurement"); link(this,"Measure") { open("Measure") } }
        val r=row(); stat(r,"Steps",number(daily(today,"steps"),0),source(today,"steps")); stat(r,"Sleep",number(daily(today,"sleepHours"))+" h",source(today,"sleepHours")); add(content,r,10)
        val r2=row(); stat(r2,"Calories",number(daily(today,"calories"),0),source(today,"calories")); stat(r2,"Protein",number(daily(today,"protein"),0)+" g",source(today,"protein")); add(content,r2,10)
        heading("Daily tracking")
        card { addView(label(FitTrackHabits.todaySummary(this@MainActivity),16f,bold=true)); FitTrackHabits.todayItems(this@MainActivity).forEach { item -> val line=CheckBox(this@MainActivity).apply {text=item.name+" · "+item.status.name.lowercase().replace("_"," ");setTextColor(palette.text);isChecked=item.status==FitTrackHabits.Status.COMPLETE;isEnabled=item.mode==FitTrackHabits.Mode.MANUAL;minHeight=dp(48);setOnCheckedChangeListener{_,_->FitTrackHabits.toggleToday(this@MainActivity,item.id);render()}};addView(line) }; link(this,"Habits and calendar") { launch(HabitsActivity::class.java) }; link(this,"Today's timeline") { day=LocalDate.now();open("Timeline") }; link(this,"Nutrition") { open("Nutrition") }; link(this,"Sleep") { open("Sleep") } }
        button("Refresh Health Connect") { refresh() }; caption(content,data.get("sync_status","No sync performed in this version"))
    }
    private fun measure() {
        val entries=ScaleHistory.read(this)
        val latest=entries.firstOrNull()
        card { addView(label("HB-411 scale",18f,bold=true)); caption(this,"Bluetooth advertising · start a measurement to check live status"); link(this,"Measure now") { launch(BluetoothScanActivity::class.java) }; link(this,"3D body visualization") { launch(BodyModelActivity::class.java) }; link(this,"Tape measurements") { launch(BodyMeasurementsActivity::class.java) } }
        heading("Latest saved body composition")
        if(latest==null) caption(content,"No completed HB-411 measurement. Saved values appear here after measurement.")
        ScaleHistory.units.entries.chunked(2).forEach { group ->
            val r=row()
            group.forEach { (name,unit) ->
                val entry=entries.firstOrNull { it.metrics.containsKey(name) }
                stat(r,name,if(entry==null) "—" else number(entry.metrics[name],if(name=="Weight") 2 else 1)+" "+unit,entry?.timestamp ?: "Not recorded")
            }
            add(content,r,8)
        }
        caption(content,"Weight: HB-411. Composition: estimates from scale impedance and profile, not individual direct readings. Older values retain their timestamp.")
        if(latest!=null && entries.size>1) card { addView(label("Previous measurement")); addView(label(number(entries[1].metrics["Weight"],2)+" kg · "+entries[1].timestamp)); caption(this,"Change "+number((latest.metrics["Weight"]?:0.0)-(entries[1].metrics["Weight"]?:0.0),2)+" kg") }
        heading("History")
        entries.take(30).forEach { e -> card { addView(label(number(e.metrics["Weight"],2)+" kg",20f,bold=true));caption(this,e.timestamp+" · HB-411") } }
        button("View trends") { open("Analytics") }
    }
    private fun chooseDay() {
        val r=row(); r.addView(action("‹") { day=day.minusDays(1);render() },LinearLayout.LayoutParams(dp(48),dp(48)))
        r.addView(label(dateLabel(day),15f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        r.addView(action("›") { if(day.isBefore(LocalDate.now())) { day=day.plusDays(1);render() } },LinearLayout.LayoutParams(dp(48),dp(48)));add(content,r,5)
    }
    private fun timeline() {
        chooseDay()
        val logs=data.logs().filter { it.date==day.toString() }
        val weights=ScaleHistory.read(this).filter { it.date==day }
        val events=mutableListOf<Pair<String,String>>()
        logs.forEach { events.add(Instant.ofEpochMilli(it.timestamp).atZone(ZoneId.systemDefault()).toLocalTime().toString().take(5) to (it.title+" · Manual · "+it.values.entries.joinToString { v -> "${v.key} ${number(v.value)}" })) }
        weights.forEach { events.add(it.timestamp.drop(11).take(5) to ("Weight · "+number(it.metrics["Weight"],2)+" kg · HB-411")) }
        events.sortedBy { it.first }.forEach { (time,desc)->card { caption(this,time);addView(label(desc,16f,bold=true)) } }
        val values=listOf("steps","sleepHours","calories","protein","water")
        values.forEach { key -> synced(day,key)?.let { v -> card { addView(label("$key · ${number(v)}",16f,bold=true));caption(this,"Daily aggregate · Health Connect · time not recorded here") } } }
        if(events.isEmpty() && values.none { synced(day,it)!=null }) caption(content,"No events recorded on this day.")
        button("Add a log") { open("Quick add") }
    }
    private fun nutrition() {
        chooseDay()
        card { addView(label("Energy",14f,true)); addView(label(number(daily(day,"calories"),0)+" kcal",36f,bold=true)); caption(this,source(day,"calories")); listOf("protein" to "Protein","carbs" to "Carbohydrates","fat" to "Fat").forEach { (key,title)->addView(label("$title  ${number(daily(day,key))} g"));caption(this,source(day,key)) } }
        caption(content,"Health Connect values take precedence over manual totals to avoid duplicate counting. SnapCalorie direct integration has not been verified.")
        button("Log meal") { logDialog("food") }; button("Sync from Health Connect") { refresh() }
        heading("Imported meals")
        val imported=daysJson().optJSONObject(day.toString())?.optJSONArray("meals")
        if(imported==null || imported.length()==0) caption(content,"No imported meals for this date.")
        for(i in 0 until (imported?.length()?:0)){val meal=imported?.optJSONObject(i)?:continue;card{addView(label(meal.optString("name","Imported meal"),17f,bold=true));caption(this,meal.optString("source"));caption(this,listOf("calories","protein","carbs","fat").filter{meal.has(it)}.joinToString(" · "){"$it "+number(meal.optDouble(it))})}}
        heading("Manual meals")
        val meals=data.logs().filter { it.date==day.toString() && it.kind=="food" }
        if(meals.isEmpty()) caption(content,"No manual meals on this date.")
        meals.forEach { meal -> card { addView(label(meal.title,17f,bold=true)); caption(this,meal.values.entries.joinToString(" · ") { "${it.key} ${number(it.value)}" }); link(this,"Remove meal") { confirmDelete(meal) } } }
        button("Nutrition trends") { metric="Calories";open("Analytics") }
    }
    private fun sleep() {
        chooseDay()
        card { addView(label(number(daily(day,"sleepHours"))+" h",38f,bold=true));caption(this,source(day,"sleepHours")); caption(this,"Duration only; no fabricated sleep score or efficiency.") }
        button("Log sleep duration") { logDialog("sleep") }; button("Sleep trends") { metric="Sleep";open("Analytics") };button("Sync") { refresh() }
    }
    private val analyticKeys=linkedMapOf("Manual weight" to "manualWeight","Health Connect weight" to "weight","Health Connect body fat" to "bodyFat","Exercise (minutes)" to "exerciseMinutes","Steps" to "steps","Calories" to "calories","Protein intake" to "protein","Sleep" to "sleepHours","Water intake (L)" to "water")
    private fun series(name:String,days:Int):List<Pair<LocalDate,Double>> {
        val now=LocalDate.now(); val min=now.minusDays(days.toLong()-1)
        if(name in ScaleHistory.units) return ScaleHistory.read(this).filter{it.date?.let{d->!d.isBefore(min)&&!d.isAfter(now)}==true}.groupBy{it.date!!}.mapNotNull{(d,es)->es.firstNotNullOfOrNull{it.metrics[name]}?.let { d to it }}.sortedBy { it.first }
        val key=analyticKeys[name] ?: return emptyList()
        return (days-1 downTo 0).mapNotNull { offset -> val d=now.minusDays(offset.toLong());daily(d,key)?.let { d to it } }
    }
    private fun rangeButtons() {
        val r=row()
        listOf(7,30,90,365).forEach { n -> r.addView(action(if(n==365) "1Y" else "${n}D") { range=n;render() }.apply { if(range==n) setTextColor(palette.accent) },LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(4) }) };add(content,r,8)
    }
    private fun analytics() {
        val metrics=ScaleHistory.units.keys.toList()+analyticKeys.keys
        val spinner=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,metrics);setSelection(metrics.indexOf(metric).coerceAtLeast(0)) }
        add(content,spinner); spinner.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{override fun onNothingSelected(p:AdapterView<*>?){};override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long){if(metric!=metrics[position]){metric=metrics[position];render()}}}
        rangeButtons()
        val points=series(metric,range)
        card { addView(label("$metric trend",20f,bold=true)); if(points.isEmpty()) caption(this,"No records in this period.") else { addView(label(number(points.last().second),32f,bold=true));caption(this,"Latest · "+points.last().first);addView(Trend(points),LinearLayout.LayoutParams(-1,dp(180)));caption(this,"${points.size} recorded days · average ${number(points.map{it.second}.average())}");if(points.size>1) caption(this,"First-to-last change: ${number(points.last().second-points.first().second)}") } }
        caption(content,"Missing days are not zeros. Scale values use the last valid entry per day.")
        button("Weekly / monthly reports") { open("Reports") };button("Insights") { open("Insights") };button("Habit trends") { launch(HabitsActivity::class.java) }
    }
    private inner class Trend(val values:List<Pair<LocalDate,Double>>):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription="Chart: "+values.joinToString { "${it.first}: ${number(it.second)}" } }
        override fun onDraw(canvas:Canvas) {
            val left=dp(18).toFloat();val right=width-dp(18).toFloat();val top=dp(12).toFloat();val bottom=height-dp(24).toFloat()
            if(values.isEmpty() || right<=left || bottom<=top)return
            val min=values.minOf{it.second};val max=values.maxOf{it.second};val span=(max-min).coerceAtLeast(0.001)
            paint.color=palette.divider;paint.strokeWidth=1f
            for(i in 0..3){ val y=top+(bottom-top)*i/3;canvas.drawLine(left,y,right,y,paint) }
            val first=values.first().first.toEpochDay();val elapsed=(values.last().first.toEpochDay()-first).coerceAtLeast(1)
            fun x(i:Int)=if(values.size==1)(left+right)/2 else left+(right-left)*(values[i].first.toEpochDay()-first).toFloat()/elapsed.toFloat()
            fun y(i:Int)=if(max==min)(top+bottom)/2 else bottom-(bottom-top)*((values[i].second-min)/span).toFloat()
            paint.color=palette.accent;paint.strokeWidth=dp(2).toFloat();for(i in 1 until values.size)canvas.drawLine(x(i-1),y(i-1),x(i),y(i),paint)
            for(i in values.indices)canvas.drawCircle(x(i),y(i),dp(3).toFloat(),paint)
        }
    }
    private fun goals() {
        val goalPrefs=getSharedPreferences("fittrack_goals",MODE_PRIVATE)
        card { addView(label("Weight target",18f,bold=true)); val target=goalPrefs.getFloat("target",0f).takeIf{it>0};val current=ScaleHistory.read(this@MainActivity).firstOrNull()?.metrics?.get("Weight");caption(this,if(target!=null) "${number(target.toDouble())} kg · latest ${number(current)} kg" else "No target set");link(this,"Set target") { valueDialog("Weight target (kg)",target?.toString().orEmpty()) { n-> if(n in 25.0..350.0){goalPrefs.edit().putFloat("target",n.toFloat()).putFloat("start",(current?:0.0).toFloat()).apply();render()}else toast("Enter a valid weight") } } }
        listOf("steps" to "Steps","protein" to "Protein (g)","sleepHours" to "Sleep (hours)","water" to "Water (L)").forEach { (key,title)->card { addView(label(title,18f,bold=true)); val v=daily(LocalDate.now(),key);val target=data.target(key);caption(this,"Today ${number(v)} · Target ${number(target)}"); if(v!=null && target!=null)addView(ProgressBar(this@MainActivity,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progress=(v/target*100).toInt().coerceIn(0,100)}); link(this,"Set target"){valueDialog("$title target",target?.toString().orEmpty()){n->if(n>0){data.set("goal_"+key,n.toString());render()}else toast("Target must be positive")}} } }
    }
    private fun reports() {
        val r=row(); listOf(7,30).forEach { n->r.addView(action(if(n==7)"Weekly" else "Monthly"){range=n;render()},LinearLayout.LayoutParams(0,dp(48),1f)) };add(content,r)
        val n=if(range==7)7 else 30
        caption(content,"Last $n days · recorded days only")
        (listOf("Weight","Body fat","Muscle")+analyticKeys.keys).forEach { name->val p=series(name,n);card {addView(label(name,16f,bold=true));addView(label(if(p.isEmpty())"No data" else number(p.map{it.second}.average())+" average",22f));caption(this,"${p.size} recorded days")}}
        button("Export data backup") { exportLauncher.launch("FitTrack-backup.json") }
    }
    private fun insights() {
        caption(content,"Offline summaries of recorded data. Not a medical diagnosis or medical health score.")
        val p=series("Weight",30)
        card { addView(label("Weight trend",18f,bold=true));caption(this,if(p.size>=2) "Recorded first-to-last change over the last 30 days: ${number(p.last().second-p.first().second,2)} kg across ${p.size} days." else "Record measurements on more than one day to see a trend.") }
        analyticKeys.forEach { (name,key)->val points=series(name,7); val target=data.target(key);card {addView(label(name,18f,bold=true)); caption(this,if(points.isEmpty()) "No records in the last 7 days." else "${points.size} days with data; recorded average ${number(points.map{it.second}.average())}." + if(target!=null) " Target met on ${points.count{it.second>=target}} recorded days." else "") } }
    }
    private fun reminders() {
        caption(content,"Local reminders use your system clock. Notification permission is required on Android 13+.")
        val names=listOf("Weigh-in","Habit check","Meal logging","Sleep log")
        names.forEach { name->card {addView(label(name,17f,bold=true));val time=data.get("reminder_"+name);caption(this,if(time.isBlank()) "Not scheduled" else "Daily at $time");link(this,"Set daily reminder"){android.app.TimePickerDialog(this@MainActivity,{_,h,m-> if(ReminderReceiver.schedule(this@MainActivity,name,h,m)){data.set("reminder_"+name,"%02d:%02d".format(h,m));render()}else toast("Enable notifications in Settings and retry")},8,0,true).show()}; if(time.isNotBlank())link(this,"Disable"){ReminderReceiver.cancel(this@MainActivity,name);data.set("reminder_"+name,"");render()} } }
        if(android.os.Build.VERSION.SDK_INT>=33)button("Allow notifications"){requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),20)}
    }
    private fun sync() {
        card { addView(label("Health Connect",20f,bold=true));caption(this,data.get("sync_status","Not synced")); val lastSync=syncPrefs.getLong("last_sync",0);if(lastSync>0)caption(this,"Last successful read: "+Instant.ofEpochMilli(lastSync).atZone(ZoneId.systemDefault()).toLocalDateTime().toString());val availability=runCatching{JSONObject(syncPrefs.getString("availability","{}"))}.getOrDefault(JSONObject());availability.keys().forEach{key->caption(this,"$key · "+availability.optString(key))};link(this,"Grant / review permissions"){if(HealthConnectClient.getSdkStatus(this@MainActivity)==HealthConnectClient.SDK_AVAILABLE) permissionLauncher.launch(FitTrackSync.permissions) else toast("Health Connect unavailable")};link(this,"Refresh records"){refresh()} }
        card { addView(label("HB-411",20f,bold=true));caption(this,ScaleHistory.read(this@MainActivity).firstOrNull()?.let{"Last saved "+it.timestamp} ?: "No saved readings");link(this,"Open measurement"){open("Measure")} }
        card {addView(label("SnapCalorie",20f,bold=true));caption(this,"Direct API or automatic sync unverified. Nutrition records written to Health Connect can be read with permission. Manual logging is available.");link(this,"Nutrition"){open("Nutrition")} }
        caption(content,"Mi Fitness and Samsung Health data are available only when those apps write supported records to Health Connect.")
    }
    private fun refresh() {
        if(busy)return
        if(HealthConnectClient.getSdkStatus(this)!=HealthConnectClient.SDK_AVAILABLE){data.set("sync_status","Health Connect unavailable");render();return}
        busy=true;data.set("sync_status","Reading Health Connect…");render()
        lifecycleScope.launch {
            val status=try { FitTrackSync.refresh(this@MainActivity,30) } catch(e:Exception) { "Sync failed: "+(e.message ?: "Unknown error") }
            busy=false;data.set("sync_status",status);render()
        }
    }
    private fun profile() {
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        card { addView(label(data.get("name").ifBlank{"Your profile"},26f,bold=true));caption(this,listOfNotNull(p.getInt("age",0).takeIf{it>0}?.let{"$it years"},p.getInt("height",0).takeIf{it>0}?.let{"$it cm"},if(p.contains("sex"))if(p.getInt("sex",0)==0)"Male" else "Female" else null).joinToString(" · ").ifBlank{"Profile not set"});link(this,"Edit name"){val field=EditText(this@MainActivity).apply{setText(data.get("name"));hint="Display name"};AlertDialog.Builder(this@MainActivity).setTitle("Display name").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->data.set("name",field.text.toString().trim());render()}.show()};link(this,"Edit scale profile"){launch(BluetoothScanActivity::class.java)} }
        listOf("Goals","Reports","Insights","Reminders","Data sync","Settings").forEach { page->button(page){open(page)} }
        button("Body measurements"){launch(BodyMeasurementsActivity::class.java)};button("3D body"){launch(BodyModelActivity::class.java)}
    }
    private fun settings() {
        heading("Appearance")
        listOf(FitTrackTheme.SYSTEM,FitTrackTheme.LIGHT,FitTrackTheme.DARK).forEach { mode->button(mode.replaceFirstChar{it.uppercase()}+if(FitTrackTheme.mode(this)==mode)" · Selected" else ""){FitTrackTheme.setMode(this,mode);recreate()} }
        heading("Data & preferences")
        button("Habit settings"){launch(HabitsActivity::class.java)};button("Reminders"){open("Reminders")};button("Sync permissions"){open("Data sync")};button("Export local data"){exportLauncher.launch("FitTrack-backup.json")}
        caption(content,"Data is stored on this device. Existing HB-411 history export and import are available in the scale screen. No cloud service is required.")
        button("Scale history import / export"){launch(BluetoothScanActivity::class.java)}
    }
    private fun quickAdd() {
        listOf("food" to "Meal","water" to "Water","exercise" to "Workout","sleep" to "Sleep","weight" to "Manual weight").forEach { (kind,title)->button(title){logDialog(kind)} }
        button("Habit"){launch(HabitsActivity::class.java)};button("Tape measurement"){launch(BodyMeasurementsActivity::class.java)};button("Scale reading"){launch(BluetoothScanActivity::class.java)}
    }
    private fun valueDialog(title:String,initial:String,save:(Double)->Unit) {
        val f=EditText(this).apply {inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL;setText(initial)}
        AlertDialog.Builder(this).setTitle(title).setView(f).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->f.text.toString().toDoubleOrNull()?.takeIf{it.isFinite()}?.let(save)?:toast("Invalid number")}.show()
    }
    private fun logDialog(kind:String) {
        val fields=when(kind){"food"->linkedMapOf("calories" to "Energy (kcal)","protein" to "Protein (g)","carbs" to "Carbohydrates (g)","fat" to "Fat (g)");"water"->linkedMapOf("water" to "Water (L)");"exercise"->linkedMapOf("exerciseMinutes" to "Duration (minutes)");"sleep"->linkedMapOf("sleepHours" to "Hours");else->linkedMapOf("manualWeight" to "Weight (kg)")}
        val form=col().apply{setPadding(dp(20),0,dp(20),0)}
        val name=EditText(this).apply{hint="Name";setText(kind.replaceFirstChar{it.uppercase()})};form.addView(name)
        val inputs=fields.mapValues{(_,hint)->EditText(this).apply{this.hint=hint;inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL;form.addView(this)}}
        val dialog=AlertDialog.Builder(this).setTitle("Log "+kind+" · "+dateLabel(day)).setView(form).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val values=inputs.mapNotNull{(k,v)->val raw=v.text.toString().trim();if(raw.isEmpty())null else k to (raw.toDoubleOrNull()?:Double.NaN)}.toMap()
            if(name.text.isBlank()||values.isEmpty()||values.values.any{!it.isFinite()||it<0}||values["sleepHours"]?.let{it>24}==true||values["manualWeight"]?.let{it<=0||it>500}==true){toast("Enter valid values");return@setOnClickListener}
            data.saveLog(kind,name.text.toString().trim(),values,day);dialog.dismiss();render()
        } };dialog.show()
    }
    private fun confirmDelete(log:LocalLog) { AlertDialog.Builder(this).setTitle("Remove "+log.title+"?").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->data.removeLog(log.id);render()}.show() }
    private fun backup():JSONObject {
        val result=JSONObject().put("schema",1)
        listOf("hb411_history","hb411_profile","fittrack_body_measurements","fittrack_goals","fittrack_appearance","fittrack_local_v3","fittrack_sync","fittrack_habits").forEach { name -> result.put(name,JSONObject(getSharedPreferences(name,MODE_PRIVATE).all)) }
        return result
    }
}
