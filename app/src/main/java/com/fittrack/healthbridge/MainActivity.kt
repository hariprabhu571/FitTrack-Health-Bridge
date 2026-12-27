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

class MainActivity : ComponentActivity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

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
    private var inlineScaleSessionController: InlineScaleSession? = null
    private val inlineScalePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        inlineScaleSessionController?.permissionResult(result.isNotEmpty() && result.values.all { it })
    }
    private val inlineMeasureActive: Boolean get() = inlineScaleSessionController?.active == true
    private val inlineMeasureEntry: ScaleEntry? get() = inlineScaleSessionController?.entry
    private val inlineMeasureLabel: String get() = inlineScaleSessionController?.label.orEmpty()
    private val inlineMeasureMessage: String get() = inlineScaleSessionController?.message.orEmpty()
    private fun startInlineMeasure() {
        if (screen != "Measure" || isFinishing || isDestroyed) return
        val session = inlineScaleSessionController ?: InlineScaleSession(
            this, demoSession,
            requestPermissions = { inlineScalePermissionLauncher.launch(it) },
            onChange = {
                if (screen == "Measure" && !isFinishing && !isDestroyed && ::content.isInitialized) {
                    val previousY = (content.parent as? ScrollView)?.scrollY ?: 0
                    render()
                    val currentScroll = content.parent as? ScrollView
                    currentScroll?.post {
                        if (screen == "Measure" && content.parent === currentScroll) currentScroll?.scrollTo(0, previousY)
                    }
                }
            },
            onError = { toast(it) }
        ).also { inlineScaleSessionController = it }
        session.start()
    }
    private fun cancelInlineMeasure() { inlineScaleSessionController?.cancel() }
    private fun leaveInlineMeasure() { inlineScaleSessionController?.cancel(notify = false) }
    private val permissionLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { refresh() }
    private val workoutPlannerLauncher=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(::content.isInitialized&&screen=="Log Workout")render()
    }
    private fun openWorkoutPlanner(sessionId:String?=null){
        if(inlineMeasureActive)cancelInlineMeasure()
        workoutPlannerLauncher.launch(Intent(this,WorkoutPlannerActivity::class.java).apply{
            sessionId?.let{putExtra(WorkoutPlannerActivity.EXTRA_SESSION,it)}
        })
    }
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(demoSession)return@registerForActivityResult
        if (uri != null) runCatching { contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(backup().toString(2)) } ?: error("Cannot open file") }.onSuccess { toast("Backup exported") }.onFailure { toast("Export failed") }
    }
    // Merge missing records only. Never replace the active profile, permissions or sync cache.
    private val restorePicker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(demoSession)return@registerForActivityResult
        if(uri!=null)runCatching{
            val raw=contentResolver.openInputStream(uri)?.use{stream->
                val buffer=java.io.ByteArrayOutputStream()
                val bytes=ByteArray(8192)
                while(true){
                    val n=stream.read(bytes);if(n<0)break
                    require(buffer.size()+n<=16000000)
                    buffer.write(bytes,0,n)
                }
                buffer.toString("UTF-8")
            }?:error("Cannot open backup")
            val json=JSONObject(raw)
            require(json.getInt("schema")==1)
            val incoming=json.getJSONObject("hb411_history").optString("records","").lineSequence().filter{it.isNotBlank()}.toList()
            require(incoming.all{ScaleHistory.parse(it).singleOrNull()?.metrics?.get("Weight")?.let{w->w>0}==true})
            val incomingLocal=json.getJSONObject("fittrack_local_v3")
            val manual=org.json.JSONArray(incomingLocal.optString("logs","[]"))
            val logs=(0 until manual.length()).map{i->
                val item=manual.getJSONObject(i)
                java.util.UUID.fromString(item.getString("id"))
                LocalDate.parse(item.getString("date"))
                require(item.getLong("timestamp")>0 && item.getString("title").isNotBlank() && item.getString("kind") in forms)
                val values=item.getJSONObject("values")
                require(values.length()>0 && values.keys().asSequence().all{k->values.getDouble(k).let{it.isFinite() && it>=0}})
                item
            }
            val importedSessions=WorkoutDomain.objects(org.json.JSONArray(incomingLocal.optString(WorkoutStore.SESSIONS,"[]"))).map(WorkoutDomain.Session::from)
            val importedRoutines=WorkoutDomain.objects(org.json.JSONArray(incomingLocal.optString(WorkoutStore.ROUTINES,"[]"))).map(WorkoutDomain.Routine::from)
            require(importedSessions.map{it.id}.distinct().size==importedSessions.size && importedRoutines.map{it.id}.distinct().size==importedRoutines.size)
            require(importedSessions.all{session->
                val matching=logs.filter{it.getString("id")==session.id}
                matching.size==1 && matching.single().getString("kind")=="exercise" &&
                matching.single().getString("title")==session.plan.name &&
                matching.single().getString("date")==session.date.toString() &&
                matching.single().getLong("timestamp")==session.timestamp &&
                matching.single().getJSONObject("values").getDouble("exerciseMinutes")==session.minutes
            })
            AlertDialog.Builder(this).setTitle("Restore missing records?")
                .setMessage("Check "+incoming.size+" scale records and "+logs.size+" manual entries, including "+importedSessions.size+" planner sessions and "+importedRoutines.size+" routines. Existing records win. Settings, photos, habits and sync data stay unchanged.")
                .setNegativeButton("Cancel",null).setPositiveButton("Merge"){_,_->
                    runCatching{
                        val scale=getSharedPreferences("hb411_history",MODE_PRIVATE)
                        val saved=scale.getString("records","").orEmpty()
                        val times=ScaleHistory.parse(saved).map{it.timestamp}.toMutableSet()
                        val extra=incoming.filter{times.add(it.substringBefore('|').trim())}
                        val local=getSharedPreferences("fittrack_local_v3",MODE_PRIVATE)
                        val current=org.json.JSONArray(local.getString("logs","[]"))
                        val ids=(0 until current.length()).map{current.getJSONObject(it).getString("id")}.toMutableSet()
                        val additions=logs.filter{ids.add(it.getString("id"))}
                        additions.forEach{current.put(it)}
                        if(extra.isNotEmpty())scale.edit().putString("records",(extra+saved).joinToString("\n")).apply()
                        val sessions=org.json.JSONArray(local.getString(WorkoutStore.SESSIONS,"[]"))
                        val routines=org.json.JSONArray(local.getString(WorkoutStore.ROUTINES,"[]"))
                        val sessionIds=WorkoutDomain.objects(sessions).map{it.getString("id")}.toMutableSet()
                        val routineIds=WorkoutDomain.objects(routines).map{it.getString("id")}.toMutableSet()
                        val addedLogIds=additions.map{it.getString("id")}.toSet()
                        importedSessions.filter{it.id in addedLogIds&&sessionIds.add(it.id)}.forEach{sessions.put(it.toJson())}
                        importedRoutines.filter{routineIds.add(it.id)}.forEach{routines.put(it.toJson())}
                        // Preserve existing records; complete snapshot and summary are restored together.
                        check(local.edit().putString("logs",current.toString()).putString(WorkoutStore.SESSIONS,sessions.toString())
                            .putString(WorkoutStore.ROUTINES,routines.toString()).commit())
                        toast("Added "+extra.size+" scale and "+additions.size+" manual records");render()
                    }.onFailure{toast("Could not merge records")}
                }.show().also{FitScreen.tint(this,it)}
        }.onFailure{toast("Select a valid FitTrack backup up to 16 MB")}
    }
    private var reportExportEnd=LocalDate.now()
    private var reportExportDays=30
    private val reportExport=registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        if(demoSession)return@registerForActivityResult
        if(uri!=null)runCatching{
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{writer->
                writer.write("Date,Metric,Value,Unit\n")
                (ScaleHistory.units.keys+analyticKeys.keys).forEach{name->reportSeries(name,reportExportDays,reportExportEnd).forEach{(d,v)->writer.write("$d,$name,$v,${unitFor(name)}\n")}}
                // Append habit outcome and quantity rows without changing the original CSV schema/metric rows.
                reportHabitPeriods(reportExportEnd,reportExportDays).forEach{(habit,period)->
                    HabitReport.csvRows(habit,period,reportExportEnd).forEach{writer.write(it+"\n")}
                }
            }?:error("File unavailable")
        }.onSuccess{toast("Report exported")}.onFailure{toast("Export failed")}
    }
    private var mealPhoto:android.graphics.Bitmap?=null
    private var photoLabel:TextView?=null
    private var mealEntryDialog:android.app.Dialog?=null
    private var mealPhotoRequestDialog:android.app.Dialog?=null
    private fun photoFile(id:String)=java.io.File(filesDir,(if(demoSession)"preview-meal-" else "meal-")+java.util.UUID.fromString(id)+".jpg")
    private val photoPicker=registerForActivityResult(ActivityResultContracts.GetContent()){uri->
        val requestedDialog=mealPhotoRequestDialog
        mealPhotoRequestDialog=null
        if(demoSession)return@registerForActivityResult
        // A photo returned after its popup was dismissed must never attach to a
        // different form. Legacy full-screen Log Meal remains supported.
        val popupActive=requestedDialog!=null&&requestedDialog===mealEntryDialog&&requestedDialog.isShowing
        val legacyActive=requestedDialog==null&&screen=="Log Meal"
        if(uri!=null && (popupActive||legacyActive))runCatching{
            mealPhoto=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver,uri)){decoder,info,_->
                val size=maxOf(info.size.width,info.size.height)
                decoder.setTargetSampleSize((size/800).coerceAtLeast(1))
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            photoLabel?.text="Photo attached · Choose another"
            if(popupActive)(photoLabel?.parent as? View)?.contentDescription="Photo attached · Choose another"
        }.onFailure{toast("Could not open photo")}
    }
    private var profileEditDialog:android.app.Dialog?=null
    private var avatarRequestDialog:android.app.Dialog?=null
    private var pendingProfileAvatar:android.graphics.Bitmap?=null
    private var profileAvatarPreview:((android.graphics.Bitmap)->Unit)?=null
    private val avatarPicker=registerForActivityResult(ActivityResultContracts.GetContent()){uri->
        val requested=avatarRequestDialog
        avatarRequestDialog=null
        if(demoSession||requested==null||requested!==profileEditDialog||!requested.isShowing||screen!="Profile")
            return@registerForActivityResult
        if(uri!=null)runCatching{
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver,uri)){decoder,info,_->
                val size=maxOf(info.size.width,info.size.height).coerceAtLeast(1)
                val scale=minOf(1f,320f/size)
                decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1))
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.onSuccess{bitmap->
            // The edit owns this selection; Cancel leaves the saved photo intact.
            pendingProfileAvatar=bitmap;profileAvatarPreview?.invoke(bitmap)
        }.onFailure{toast("Could not open photo")}
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        day=savedInstanceState?.getString("day")?.let{LocalDate.parse(it)}?:Demo.today(this@MainActivity)
        reportExportEnd=Demo.today(this@MainActivity);reportEnd=Demo.today(this@MainActivity)
        val requested=if(savedInstanceState==null) intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf{it in FitTrackBottomNav.externalDestinations} else null
        screen = savedInstanceState?.getString("page")?.takeUnless{it=="Quick add"} ?: requested?.takeUnless{it in setOf("Quick add","Habits","Workout planner")} ?: "Home"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (inlineMeasureActive && screen == "Measure") { cancelInlineMeasure(); return }
                if (back.isNotEmpty()) { screen = back.removeLast(); render(true) }
                else if (screen != "Home") { screen = "Home"; render(true) }
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        render(true)
        if(requested=="Quick add" || requested=="Habits" || requested=="Workout planner") content.post{navigateDestination(requireNotNull(requested))}
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf{it in FitTrackBottomNav.externalDestinations}?.let{page->
            navigateDestination(page)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("page",screen);outState.putString("day",day.toString()); super.onSaveInstanceState(outState) }
    override fun onResume() { super.onResume(); ReminderReceiver.rescheduleIfNeeded(this); if (::content.isInitialized && !screen.startsWith("Log ")) render(); if (!demoSession && !busy && !FitTrackManualSync.running && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE && (screen=="Nutrition" || System.currentTimeMillis()-syncPrefs.getLong("last_attempt",0L)>5*60*1000)) refresh() }
    override fun onStop() {
        // The permission dialog may temporarily cover the Activity. A real
        // scan stops on background, never continuing to write unattended.
        if (inlineScaleSessionController?.awaitingPermission != true) leaveInlineMeasure()
        super.onStop()
    }
    override fun onDestroy() {
        leaveInlineMeasure()
        inlineScaleSessionController = null
        mealEntryDialog?.dismiss()
        mealPhotoRequestDialog=null;mealPhoto=null;photoLabel=null
        super.onDestroy()
    }
    private fun dp(n:Int) = (n*resources.displayMetrics.density+.5f).toInt()
    private fun col() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun label(t:String, size:Float=14f, muted:Boolean=false, bold:Boolean=false) = TextView(this).apply {
        text=t; textSize=size; setTextColor(if(muted) palette.secondaryText else palette.text)
        typeface=FitTrackUi.sans(this@MainActivity,bold)
        fontFeatureSettings="tnum"
        includeFontPadding=false
        setLineSpacing(0f,1.08f)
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
        background=FitTrackUi.ripple(this@MainActivity,palette.elevated,13,palette.divider)
        isClickable=true; isFocusable=true
        setOnClickListener { click() }
    }
    private fun button(t:String, click:()->Unit) { add(content,action(t,click),10) }
    private fun link(parent:LinearLayout,t:String,click:()->Unit) { add(parent,action(t,click),6) }
    private fun navigateDestination(page:String) {
        if(page=="Workout planner"){openWorkoutPlanner();return}
        if(page=="Quick add"){if(inlineMeasureActive)cancelInlineMeasure();showQuickActions();return}
        if(page=="Habits"){launch(HabitsActivity::class.java);return}
        if(page.startsWith("Log ")){day=Demo.today(this@MainActivity);mealPhoto=null;if(page=="Log Water")waterPeriod=0;if(page=="Log Workout")workoutPeriod=0}
        if(page=="Nutrition" || page=="Manual entries" || page=="Timeline")day=Demo.today(this@MainActivity)
        if(page=="Sleep"){day=Demo.today(this@MainActivity);sleepPeriod=0}
        if(page==screen){render();return}
        open(page,page in FitTrackBottomNav.tabDestinations)
    }
    private fun selectedTab()=when(screen){
            "Trends & History"->"Measure"
            "Analytics","Timeline","Steps","Calories"->"Home"
            "Nutrition","Sleep","Log Meal","Log Water","Log Workout","Log Sleep","Manual entries"->"Home"
            "Goals","Reports","Data sync","Settings","Reminders"->"Profile"
            "Log Manual weight"->"Measure"
            else->screen
        }
    private fun showQuickActions(){
        FitTrackQuickActions.show(this,selectedTab()){action->navigateDestination(FitTrackBottomNav.quickDestination(action))}
    }
    private fun open(page:String, tab:Boolean=false) {
        if(page=="Quick add"){if(inlineMeasureActive)cancelInlineMeasure();showQuickActions();return}
        if(page=="Habits"){launch(HabitsActivity::class.java);return}
        if (screen==page) return
        if(screen=="Measure")leaveInlineMeasure()
        if(tab) back.clear() else back.addLast(screen)
        screen=page; render(true)
        if(page=="Nutrition" && !Demo.enabled(this) && !busy && !FitTrackManualSync.running && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)refresh()
    }
    private fun launch(type:Class<*>) { if(inlineMeasureActive)cancelInlineMeasure();startActivity(Intent(this,type)) }
    private fun toast(message:String) = Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun render(motion:Boolean=false) {
        if(screen!="Measure" && inlineMeasureActive)leaveInlineMeasure()
        val dark=FitTrackTheme.isDark(this)
        window.statusBarColor=palette.background; window.navigationBarColor=palette.background
        window.decorView.systemUiVisibility=if(dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=col().apply { background=FitTrackTheme.pageBackground(palette,screen);clipChildren=true;clipToPadding=true }
        root.setOnApplyWindowInsetsListener { v,i ->
            if(android.os.Build.VERSION.SDK_INT>=30) { val bars=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()); v.setPadding(bars.left,bars.top,bars.right,bars.bottom) }
            else { v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom) }
            i
        }
        if(android.os.Build.VERSION.SDK_INT>=30) window.setDecorFitsSystemWindows(false)
        // Every main destination uses the same avatar beside Notifications.
        // A detail-page shortcut keeps the previous destination on Back.
        val header=FitTrackUi.brandHeader(this,{open("Reminders")},{open("Profile",screen=="Home")},onManualSyncFinished={if(!screen.startsWith("Log ")&&!inlineMeasureActive)render()})
        add(root,header)
        val scroll=ScrollView(this).apply { isFillViewport=true;isVerticalScrollBarEnabled=false;FitScreen.clipScrollViewport(this) }
        content=col().apply { clipChildren=false;clipToPadding=false;setPadding(dp(15),0,dp(15),dp(12)) }
        scroll.addView(content);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val navHost=col().apply{setPadding(dp(9),dp(8),dp(9),0);clipChildren=false;clipToPadding=false;setBackgroundColor(palette.background)}
        val selected=selectedTab()
        navHost.addView(FitTrackBottomNav.create(this,selected){page->navigateDestination(page)})
        add(root,navHost)
        setContentView(root)
        when(screen) {
            "Home" -> home()
            "Steps" -> stepsPage()
            "Calories" -> metricHistory(screen)
            "Measure" -> measure()
            "Trends & History" -> measurementTrends()
            "Analytics" -> analytics()
            "Profile" -> profile()
            "Timeline" -> timeline()
            "Nutrition" -> nutrition()
            "Sleep" -> sleep()
            "Goals" -> goals()
            "Reports" -> reports()
            "Reminders" -> reminders()
            "Data sync" -> sync()
            "Settings" -> settings()
            "Manual entries" -> quickAdd()
            else -> forms.entries.firstOrNull{"Log "+it.value==screen}?.let{entry(it.key)}?:home()
        }
        if(motion && ValueAnimator.areAnimatorsEnabled()) FitTrackTheme.fadeIn(content)
    }
    private fun number(v:Double?,digits:Int=1) = v?.let { "%.${digits}f".format(Locale.US,it) } ?: "—"
    private var cacheText:String?=null
    private var parsedDays=JSONObject()
    private fun daysJson():JSONObject{
        val text=syncPrefs.getString("days","{}").orEmpty()
        if(text!=cacheText){
            parsedDays=runCatching{JSONObject(text)}.getOrDefault(JSONObject())
            cacheText=text
        }
        return parsedDays
    }
    private fun nutritionPreference()=syncPrefs.getString("nutrition_source",null)
    private fun stepSourcePreference()=syncPrefs.getString(StepSources.PREF,StepSources.COMBINED).orEmpty()
    private fun stepSourceName(origin:String)=StepSources.label(origin)?:writerName(origin,true)
    private fun synced(d:LocalDate,key:String):Double? {
        val cachedDay=daysJson().optJSONObject(d.toString())
        return if(key=="steps")StepSources.value(cachedDay,stepSourcePreference())
        else if(key in NutritionImport.keys) NutritionImport.cachedValue(cachedDay,key,nutritionPreference())
        else cachedDay?.optDouble(key)?.takeIf { it.isFinite() && it>=0 }
    }
    /** Non-Timeline demo boards depict separate approved examples. Keep seeded alternate rows
     * accessible in Timeline/Manual entries, and include every later user-created demo record. */
    private fun scenarioLogs(exclude: String):List<LocalLog> = data.logs().filterNot{
        demoSession && HomeTimelineReferenceFixture.recordKind(it.id)==exclude
    }
    private fun local(d:LocalDate,key:String):Double? {
        val values=data.logs().filter{it.date==d.toString()}.mapNotNull{it.values[key]}
        return if(key=="manualWeight")values.firstOrNull() else values.takeIf{it.isNotEmpty()}?.sum()
    }
    // Imported nutrition is preferred, not summed with manual records, avoiding cross-source double-counting.
    private fun daily(d:LocalDate,key:String):Double? {
        val value=synced(d,key)
        if(key=="steps"&&stepSourcePreference().isNotBlank())return value
        if(key !in NutritionImport.keys)return value?:local(d,key)
        val manualMealValues=data.logs().filter{it.date==d.toString() && it.kind=="food"}.map{it.values[key]}
        val hasImported=NutritionImport.hasCachedNutrition(daysJson().optJSONObject(d.toString()),nutritionPreference())
        return NutritionImport.displayedValue(value,manualMealValues,hasImported)
    }
    private fun source(d:LocalDate,key:String):String{
        if(synced(d,key)!=null){
            if(demoSession)return "Sample data"
            if(key=="steps"){
                val selected=stepSourcePreference()
                if(selected.isNotBlank())return stepSourceName(selected)
                val origins=daysJson().optJSONObject(d.toString())?.optString("stepsSource").orEmpty()
                    .split(",").map{it.trim()}.filter{it.isNotBlank()&&it!="Health Connect"}
                return if(origins.isEmpty())"Health Connect" else origins.joinToString(" · "){stepSourceName(it)}
            }
            val cachedDay=daysJson().optJSONObject(d.toString())
            val raw=cachedDay?.optString(key+"Source").orEmpty().ifBlank {
                if(key in NutritionImport.keys)cachedDay?.optString("mealsSource").orEmpty() else ""
            }
            return writerName(raw,key in NutritionImport.keys)
        }
        return if(daily(d,key)!=null)"Manual" else "No data"
    }
    private fun displayDate(d:LocalDate,fallback:String,locale:Locale=Locale.US)=FitTrackDisplayFormat.date(this,d,fallback,locale)
    private fun displayTime(t:java.time.LocalTime,fallback:String="h:mm a",locale:Locale=Locale.US)=FitTrackDisplayFormat.time(this,t,fallback,locale)
    private fun dateLabel(d:LocalDate) = displayDate(d,"EEE, d MMM yyyy",Locale.getDefault())
    private fun stat(parent:LinearLayout,name:String,value:String,sub:String) {
        val box=col().apply { background=FitTrackTheme.card(palette,14f,resources.displayMetrics.density); setPadding(dp(12),dp(10),dp(10),dp(10)); addView(label(name,12f,true)); addView(label(value,23f,bold=true)); addView(label(sub,11f,true)) }
        parent.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=dp(5) })
    }
    // Presentation only: the existing repositories remain the source of truth.
    private fun uiText(t:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(this,t,size,muted,bold)
    private fun uiCard(radius:Int=16)=col().apply {
        background=FitTrackTheme.card(palette,radius.toFloat(),resources.displayMetrics.density)
    }
    private fun uiLine(parent:LinearLayout) {
        parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{marginStart=dp(12);marginEnd=dp(12)})
    }
    private fun smallIcon(name:String,color:Int=palette.secondaryText,size:Int=22):View =
        FrameLayout(this).apply { addView(FitTrackUi.icon(this@MainActivity,name,color),FrameLayout.LayoutParams(dp(size),dp(size),Gravity.CENTER)) }
    private fun menuRow(parent:LinearLayout,icon:String,title:String,subtitle:String?=null,click:()->Unit) {
        val r=row().apply {
            setPadding(dp(12),dp(8),dp(12),dp(8));minimumHeight=dp(52)
            background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,12)
            isClickable=true;isFocusable=true;contentDescription=if(subtitle==null)title else "$title, $subtitle"
            setOnClickListener { click() }
        }
        r.addView(smallIcon(icon,palette.text,20),LinearLayout.LayoutParams(dp(34),dp(34)).apply{marginEnd=dp(9)})
        val textBox=col().apply {
            addView(uiText(title,14f,bold=true))
            if(!subtitle.isNullOrBlank())addView(uiText(subtitle,11f,true).apply{setPadding(0,dp(3),0,0);maxLines=2})
        }
        r.addView(textBox,LinearLayout.LayoutParams(0,-2,1f))
        r.addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(20),dp(24)))
        parent.addView(r,LinearLayout.LayoutParams(-1,-2))
    }
    private fun sectionTitle(title:String,actionText:String?=null,click:(()->Unit)?=null):LinearLayout {
        return row().apply {
            setPadding(dp(1),dp(3),dp(1),dp(4))
            addView(uiText(title,17f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            if(actionText!=null && click!=null) addView(uiText(actionText,12f,true,true).apply{
                gravity=Gravity.CENTER;minHeight=dp(48);setPadding(dp(8),0,dp(5),0);background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,10)
                isFocusable=true;isClickable=true;setOnClickListener{click()}
            })
        }
    }
    private fun measureTile(name:String,value:String,sub:String,icon:String,click:()->Unit):LinearLayout=uiCard(12).apply {
        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(9),dp(6),dp(7),dp(6));minimumHeight=dp(49)
        background=FitTrackUi.ripple(this@MainActivity,palette.surface,12,palette.divider)
        addView(smallIcon(icon,palette.secondaryText,18),LinearLayout.LayoutParams(dp(24),dp(28)).apply{marginEnd=dp(7)})
        val texts=col().apply {
            addView(uiText(value,16f,bold=true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END})
            addView(uiText(if(sub.isBlank())name else "$name · $sub",11f,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END})
        }
        addView(texts,LinearLayout.LayoutParams(0,-2,1f))
        contentDescription="$name, $value, $sub";isClickable=true;isFocusable=true;setOnClickListener{click()}
    }
    private fun habitIcon(mode:FitTrackHabits.Mode)=when(mode) {
        FitTrackHabits.Mode.STEPS->"steps";FitTrackHabits.Mode.PROTEIN->"protein";FitTrackHabits.Mode.CALORIES->"nutrition"
        FitTrackHabits.Mode.SLEEP->"sleep";FitTrackHabits.Mode.WATER->"water";FitTrackHabits.Mode.WEIGHT->"measure"
        FitTrackHabits.Mode.EXERCISE->"protein";else->"check"
    }
    private fun habitDetail(id:String,entry:Boolean=false) {startActivity(Intent(this,HabitsActivity::class.java).putExtra("habitId",id).putExtra("habitEntry",entry))}
    private fun simpleValue(value:Double?,unit:String,digits:Int=0):String = if(value==null)"—" else ("%,."+digits+"f").format(Locale.US,value)+(if(unit.isBlank())"" else " $unit")
    /** Presentation-only dashboard, matched to the approved S24 geometry. */
    private val dashboardMetricFace by lazy {
        runCatching{android.graphics.Typeface.createFromAsset(assets,"fonts/Lato-Metric-Bold.ttf")}.getOrElse{FitTrackUi.sans(this,true)}
    }
    private val dashboardScoreFace by lazy {
        runCatching{android.graphics.Typeface.createFromAsset(assets,"fonts/DejaVuSerif-Bold.ttf")}.getOrElse{FitTrackUi.editorial(this)}
    }
    private fun homeMuted():Int=if(FitTrackTheme.isDark(this))android.graphics.Color.rgb(193,195,204) else palette.secondaryText
    // Keep the approved title/dock scale; give data and supporting labels more room.
    // Width/font preferences still determine the layout and TextView uses system sp.
    private fun homeRoomFactor():Float=1f+((resources.configuration.screenHeightDp-850)/250f).coerceIn(0f,1f)*.10f
    private fun homeRoom(base:Int):Int=dp(Math.round(base*homeRoomFactor()))
    private fun homeUiText(t:String,size:Float=14f,muted:Boolean=false,bold:Boolean=false)=uiText(t,if(size<18f)size*(1.14f+(homeRoomFactor()-1f)*.4f) else size,muted,bold).apply{
        if(muted)setTextColor(homeMuted())
    }
    private fun referenceSurface(card:LinearLayout, radius:Int, timeline:Boolean=false) {
        // Reference boards use smooth slate-to-black surfaces, not glossy ribbons on every card.
        if(!FitTrackTheme.isDark(this@MainActivity))return
        card.background=android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            if(timeline)intArrayOf(android.graphics.Color.rgb(21,25,31),android.graphics.Color.rgb(16,19,25),android.graphics.Color.rgb(11,13,17))
            else intArrayOf(android.graphics.Color.rgb(16,20,24),android.graphics.Color.rgb(10,12,15),android.graphics.Color.rgb(6,8,11))
        ).apply{cornerRadius=dp(radius).toFloat();setStroke(Math.round(resources.displayMetrics.density*.65f).coerceAtLeast(1),android.graphics.Color.rgb(32,36,40))}
    }
    private fun referenceRegularSpan(text:android.text.SpannableString,start:Int,end:Int){
        if(start>=end)return
        text.setSpan(object:android.text.style.MetricAffectingSpan(){
            override fun updateDrawState(p:android.text.TextPaint){p.typeface=FitTrackUi.sans(this@MainActivity,false)}
            override fun updateMeasureState(p:android.text.TextPaint){p.typeface=FitTrackUi.sans(this@MainActivity,false)}
        },start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    private fun home() {
        val today=Demo.today(this@MainActivity)
        val stacked=resources.configuration.run { screenWidthDp<380 || fontScale>1.15f }
        val accessible=(getSystemService(ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled==true
        val habits=FitTrackHabits.todayItems(this)
        val allHabits=FitTrackHabits.list(this).filterNot{it.archived}
        val habitById=allHabits.associateBy{it.id}
        val snapshot=FitTrackHabits.Snapshot(this)
        val done=habits.count{it.status==FitTrackHabits.Status.COMPLETE}
        val eligible=habits.count{it.status in setOf(FitTrackHabits.Status.COMPLETE,FitTrackHabits.Status.MISSED,FitTrackHabits.Status.PENDING)}
        val originalHome=demoSession && today==HomeTimelineReferenceFixture.day &&
            HomeTimelineReferenceFixture.isOriginalHome(habits) &&
            getSharedPreferences("fittrack_habits",MODE_PRIVATE).let{p->
                val stamp=HomeTimelineReferenceFixture.habitStamp(p.getString("items","[]").orEmpty(),p.getString("logs","{}").orEmpty())
                stamp==data.get("reference_home_habits_stamp")
            }
        val calculatedScore=if(eligible>0) (100.0*done/eligible).toInt().coerceIn(0,100) else null
        val score=if(originalHome)HomeTimelineReferenceFixture.illustratedConsistency else calculatedScore
        val weekly=(6L downTo 0L).map{offset->
            val date=today.minusDays(offset)
            val states=allHabits.map{snapshot.status(it,date,today)}
                .filter{it in setOf(FitTrackHabits.Status.COMPLETE,FitTrackHabits.Status.MISSED,FitTrackHabits.Status.PENDING)}
            date to if(originalHome) HomeTimelineReferenceFixture.weeklyCompletion[(6L-offset).toInt()] else if(states.isEmpty())null else 100*states.count{it==FitTrackHabits.Status.COMPLETE}/states.size
        }
        val todayTitle=homeUiText("Today",31f,bold=true).apply{
            typeface=FitTrackUi.editorial(this@MainActivity);setPadding(dp(8),0,0,0);gravity=Gravity.CENTER_VERTICAL
            if(!stacked){translationY=-dp(1).toFloat();textScaleX=1.025f}
        }
        content.addView(todayTitle,LinearLayout.LayoutParams(-1,if(stacked) -2 else dp(37)).apply{if(!stacked)topMargin=dp(4)})
        add(content,homeUiText(displayDate(today,"EEE, MMM d",Locale.getDefault()),11.2f,true).apply{
            setPadding(dp(9),0,0,0);contentDescription=dateLabel(today);if(!stacked)textScaleX=1f
        },if(stacked)0 else 2)

        val hero=uiCard(12).apply {
            referenceSurface(this,12)
            orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),dp(if(stacked)8 else 5),dp(10),dp(if(stacked)8 else 5))
        }
        val ringFrame=FrameLayout(this).apply{
            addView(FitTrackUi.Ring(this@MainActivity,score,.07f).apply{if(!stacked){scaleX=1.009f;scaleY=1.009f;translationX=dp(1).toFloat();translationY=0f}},FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER;setPadding(dp(8),0,dp(8),0)
                if(!stacked)translationX=dp(2).toFloat()
                addView(homeUiText("Daily\nConsistency",10.3f,true,false).apply{gravity=Gravity.CENTER;setLineSpacing(0f,1.03f)},LinearLayout.LayoutParams(-1,-2))
                addView(homeUiText(score?.let{"$it%"}?:"—",34f,false,true).apply{
                    typeface=dashboardScoreFace
                    gravity=Gravity.CENTER;fontFeatureSettings="\'lnum\' 1, \'tnum\' 1";if(!stacked)textScaleX=.96f
                },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3);bottomMargin=dp(3)})
                addView(homeUiText(if(score==null)"No score" else if(eligible==habits.size)"$done/$eligible habits" else "$done/$eligible tracked",10.1f,true).apply{gravity=Gravity.CENTER; if(!stacked)textScaleX=1f},LinearLayout.LayoutParams(-1,-2))
            }
            addView(center,FrameLayout.LayoutParams(-1,-1))
            contentDescription=if(score==null)"Daily habit consistency, no score" else if(originalHome)"Daily habit consistency, illustrative demo score $score out of 100, $done of $eligible checked; sample score is independent of habit count" else "Daily habit consistency $score out of 100, $done of $eligible tracked, not a medical score"
            isFocusable=true;isClickable=true;setOnClickListener{launch(HabitsActivity::class.java)}
        }
        val ringHeight=if(stacked)dp(Math.round(186f*resources.configuration.fontScale.coerceAtLeast(1f))) else homeRoom(160)
        hero.addView(ringFrame,if(stacked) LinearLayout.LayoutParams(-1,ringHeight) else LinearLayout.LayoutParams(0,ringHeight,1.04f))
        if(!stacked)hero.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),ringHeight-dp(20)).apply{marginStart=dp(5);marginEnd=dp(11)})
        val week=col().apply{
            if(!stacked)setPadding(dp(6),0,0,0)
            addView(homeUiText("Weekly Completion",10.9f,true,true).apply{if(!stacked)textScaleX=.98f})
            addView(HomeWeekBars(weekly).apply{if(!stacked)translationX=-dp(2).toFloat()},LinearLayout.LayoutParams(-1,homeRoom(92)).apply{topMargin=dp(5)})
            val timelineTarget=FrameLayout(this@MainActivity).apply{
                minimumHeight=dp(if(stacked||accessible)52 else 42);isClickable=true;isFocusable=true;contentDescription="Daily timeline"
                val visual=row().apply{
                    setPadding(dp(6),0,dp(6),0);minimumHeight=dp(34)
                    val violetFill=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(39,40,55) else palette.elevated
                    val violetIcon=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(190,181,245) else palette.accent
                    background=FitTrackUi.ripple(this@MainActivity,violetFill,9,palette.divider)
                    addView(smallIcon("trend",violetIcon,18),LinearLayout.LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(6)})
                    addView(homeUiText("Timeline",10.2f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                    addView(smallIcon("chevron",palette.secondaryText,14),LinearLayout.LayoutParams(dp(17),dp(23)))
                }
                if(!stacked)visual.translationY=dp(1).toFloat()
                addView(visual,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER))
                setOnClickListener{day=today;open("Timeline")}
            }
            addView(timelineTarget,LinearLayout.LayoutParams(-1,-2))
        }
        hero.addView(week,if(stacked)LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)} else LinearLayout.LayoutParams(0,-2,1.20f).apply{gravity=Gravity.CENTER_VERTICAL;topMargin=dp(4)})
        add(content,hero,9)

        val steps=daily(today,"steps")
        val protein=daily(today,"protein")
        val calories=daily(today,"calories")
        val sleepObservation=sleepRawReading(today)?.takeIf{it.amount.isFinite()&&it.amount in 0.0..24.0};val sleep=sleepObservation?.amount
        val water=waterReading(today)?.amount
        val sleepText=sleep?.let{homeDuration(it)}?:"—"
        val previousSteps=daily(today.minusDays(1),"steps")
        val stepsChange=if(steps!=null && previousSteps!=null && previousSteps>0)
            String.format(Locale.US,"%+.0f%% vs yesterday",100.0*(steps-previousSteps)/previousSteps)
            else data.target("steps")?.let{"Target "+simpleValue(it,"")}?: "Recorded steps"
        val proteinGoal=data.target("protein")
        val calorieGoal=data.target("calories")
        val sleepGoal=sleepTarget()
        val waterGoal=data.target("water")
        // An explicitly partial cached total or failed/stale refresh is not a confirmed
        // missed target. Do not bridge a gap or falsely claim failure while awaiting backfill.
        fun unverified(date:LocalDate,key:String):Boolean {
            if(demoSession || date>=today)return false
            val close=date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val cached=synced(date,key)
            val stamp=if(key=="steps")StepSources.timestamp(daysJson().optJSONObject(date.toString()),stepSourcePreference())
                else daysJson().optJSONObject(date.toString())?.optLong(key+"UpdatedAt",0L)?:0L
            if(cached!=null && stamp<close)return true
            val lastSync=syncPrefs.getLong("last_sync",0L)
            return cached==null && local(date,key)==null && lastSync in 1L until close
        }
        val stepsStreak=DashboardStreak.minimum(today,data.target("steps"),{unverified(it,"steps")}){daily(it,"steps")}
        val proteinStreak=DashboardStreak.minimum(today,proteinGoal,{unverified(it,"protein")}){daily(it,"protein")}
        val calorieLogging=DashboardStreak.calories(today,{unverified(it,"calories")}){daily(it,"calories")}
        val sleepRange=data.sleepGoalRange()
        val sleepStreak=DashboardStreak.count(today,DashboardStreak.Kind.GOAL,{unverified(it,"sleepHours")}){date->
            sleepRange.contains(sleepRawReading(date)?.amount)
        }
        val waterStreak=DashboardStreak.minimum(today,waterGoal,{unverified(it,"water")}){waterReading(it)?.amount}
        val stepsTile=homeMetricTile("Steps",simpleValue(steps,""),null,"shoe",stepsStreak,{
            val trend=if(steps!=null&&previousSteps!=null&&previousSteps>0&&steps!=previousSteps){
                val prefix=if(steps>previousSteps)"▲ " else "▼ "
                android.text.SpannableString(prefix+stepsChange).apply{
                    val end=(prefix+stepsChange).indexOf(" vs").takeIf{it>=0}?:length
                    setSpan(android.text.style.ForegroundColorSpan(if(steps>previousSteps)palette.success else palette.missed),0,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }else android.text.SpannableString(stepsChange)
            addView(homeUiText(trend.toString(),9.5f,true).apply{text=trend})
            val points=series("Steps",7)
            if(points.size>=2)addView(HomeSparkline(points,today,originalHome && steps==8420.0 && previousSteps==7518.0),LinearLayout.LayoutParams(-1,homeRoom(23)).apply{topMargin=dp(3);if(!stacked)marginEnd=-dp(1)})
        }){openSteps(today)}
        val proteinTile=homeMetricTile("Protein",if(proteinGoal==null)simpleValue(protein,"g") else simpleValue(protein,""),proteinGoal?.let{"/"+simpleValue(it,"g")},"nutrition",proteinStreak,{
            homeProgress(this,protein,proteinGoal,"g",if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(181,169,249) else palette.accent)
        }){day=today;open("Nutrition")}
        val weightTile=homeWeightTile(today)
        val caloriesTile=homeMetricTile("Calories",if(calorieGoal==null)simpleValue(calories,"kcal") else simpleValue(calories,""),calorieGoal?.let{"/"+simpleValue(it,"kcal")},"flame",calorieLogging,{
            // A recorded calorie total is not evidence of a nutritionally sufficient day.
            // Show the comparison neutrally; do not reward being below a calorie limit.
            addView(homeUiText(DashboardStreak.calorieBudgetLabel(calories,calorieGoal),9.7f,true))
        }){day=today;nutritionPeriod=0;open("Nutrition")}
        val sleepTile=homeMetricTile("Sleep",sleepText,null,"moonstar",sleepStreak,{
            val originalSleep=demoSession && sleepGoal==7.5 && today==HomeTimelineReferenceFixture.day && sleep!=null && kotlin.math.abs(sleep-(7.0+20.0/60.0))<.001 &&
                data.logs().none{it.date==today.toString() && it.kind=="sleep" && HomeTimelineReferenceFixture.recordKind(it.id)!="sleep"}
            if(originalSleep){
                addView(HomeSampleSleepBand(),LinearLayout.LayoutParams(-1,dp(12)).apply{topMargin=dp(2)})
                addView(row().apply{
                    addView(homeUiText("12:10 AM",9.5f,true),LinearLayout.LayoutParams(0,-2,1f))
                    addView(homeUiText("7:30 AM",9.5f,true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1f))
                    contentDescription="Dashboard design sample sleep interval 12:10 AM to 7:30 AM"
                },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            }else{
                homeProgress(this,sleep,sleepGoal,"h",if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(181,169,249) else palette.accent,showLabel=false)
                val points=series("Sleep",7)
                addView(homeUiText("${sleepRange.label} · ${points.size}/7 nights",10.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            }
        }){navigateDestination("Sleep")}
        val waterTile=homeMetricTile("Water",if(waterGoal==null)simpleValue(water,"L",1) else simpleValue(water,"",1),waterGoal?.let{"/"+simpleValue(it,"L",1)},"water",waterStreak,{
            homeProgress(this,water,waterGoal,"L",if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(144,214,253) else palette.accent,segments=4)
        }){day=today;logDialog("water")}
        listOf(stepsTile to proteinTile,weightTile to caloriesTile,sleepTile to waterTile).forEach{(a,b)->
            if(stacked){add(content,a,9);add(content,b,9)}
            else {
                val line=row().apply{gravity=Gravity.TOP}
                line.addView(a,LinearLayout.LayoutParams(0,-1,1f).apply{marginEnd=dp(3)})
                line.addView(b,LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=dp(3)})
                add(content,line,9)
            }
        }

        val pendingHabits=FitTrackHabits.pendingHomeItems(habits)
        val compact=!stacked && !accessible
        val habitHeight=if(compact)Math.round(40f*homeRoomFactor()) else 48
        val titleRow=row().apply{
            setPadding(dp(8),0,dp(2),0);minimumHeight=dp(if(compact)36 else 48)
            addView(homeUiText("Today Habits",19.5f,bold=true).apply{
                typeface=FitTrackUi.editorial(this@MainActivity);contentDescription="Today's habits";gravity=Gravity.CENTER_VERTICAL
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(FitTrackUi.iconButton(this@MainActivity,"chevron","See all habits"){launch(HabitsActivity::class.java)},LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        add(content,titleRow,8)
        if(habits.isEmpty()){
            val empty=uiCard(10);menuRow(empty,"plus","Add your first habit"){launch(HabitsActivity::class.java)};add(content,empty,2)
        }else if(pendingHabits.isEmpty()){
            add(content,homeUiText(FitTrackHabits.homeResolvedMessage(habits),11f,true).apply{setPadding(dp(8),dp(6),dp(8),dp(6))},2)
        }else pendingHabits.forEach{item->
            val r=row().apply{
                setPadding(dp(10),dp(2),dp(5),dp(2));minimumHeight=dp(habitHeight)
                val stroke=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(27,31,37) else palette.divider
                background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,stroke)
            }
            val complete=item.status==FitTrackHabits.Status.COMPLETE
            val habit=habitById[item.id]
            val quantitative=habit?.isQuantitative==true
            val isManual=item.mode==FitTrackHabits.Mode.MANUAL&&!quantitative
            val statusColour=when(item.status){FitTrackHabits.Status.COMPLETE->if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(161,241,188) else palette.success;FitTrackHabits.Status.MISSED->palette.missed;else->palette.secondaryText}
            val visualIcon=FitTrackHabits.homeHabitIcon(item,habit?.icon)
            val visualIconLabel=when(visualIcon){
                "shoe"->"Steps";"moon","sleepbed"->"Sleep";"sun"->"Morning"
                "lotus"->"Mindfulness";"report"->"Reading";"edit"->"Journal"
                "pulse"->"Wellbeing";"workout"->"Exercise";"measure"->"Weight"
                else->visualIcon.replaceFirstChar{it.uppercase()}
            }
            r.addView(smallIcon(visualIcon,if(item.mode==FitTrackHabits.Mode.STEPS||visualIcon=="nutrition")palette.secondaryText else if(visualIcon=="lotus"&&FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(185,176,241) else palette.accent,21),LinearLayout.LayoutParams(dp(32),dp(habitHeight)).apply{marginEnd=dp(10)})
            val detail=when(item.status){
                FitTrackHabits.Status.NO_DATA->"Awaiting data"
                FitTrackHabits.Status.MISSED->"Missed"
                FitTrackHabits.Status.COMPLETE->"Completed"
                else->if(quantitative)"Manual amount pending" else if(isManual)"Manual pending" else "In progress"
            }
            val observed=habit?.takeIf{!isManual}?.let{snapshot.value(it,today)}
            val labels=homeUiText(item.name,10.8f).apply{
                if(compact)textScaleX=1f
                gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(maxOf(48,habitHeight))
                contentDescription=item.name+", "+detail+(if(observed==null)"" else ", observed "+(if(quantitative)observed.toString().removeSuffix(".0") else number(observed,1))+" "+(habit?.unitLabel?:item.mode.unit))+
                    (if(quantitative&&habit!=null)", goal "+habit.target.toString().removeSuffix(".0")+" "+habit.customUnit else "")+", habit icon: "+visualIconLabel
                isFocusable=true;isClickable=true;setOnClickListener{habitDetail(item.id,quantitative)}
            }
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val check=FrameLayout(this).apply{
                contentDescription=if(complete)"Completed ${item.name}" else if(quantitative)"Log amount for ${item.name}" else if(isManual)"Mark ${item.name} complete" else "${item.name} ${item.status.name.lowercase()}"
                val square=FrameLayout(this@MainActivity).apply{
                    background=FitTrackUi.round(this@MainActivity,if(complete)statusColour else android.graphics.Color.TRANSPARENT,4,statusColour)
                    if(complete)addView(HomeHabitCheck(),FrameLayout.LayoutParams(dp(15),dp(15),Gravity.CENTER))
                }
                addView(square,FrameLayout.LayoutParams(dp(19),dp(19),Gravity.CENTER))
                isClickable=true;isFocusable=true
                setOnClickListener{if(isManual){FitTrackHabits.toggleToday(this@MainActivity,item.id);render()}else habitDetail(item.id,quantitative)}
            }
            r.addView(check,LinearLayout.LayoutParams(dp(48),dp(maxOf(48,habitHeight))))
            content.addView(r,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(compact)3 else 4);marginStart=dp(3);marginEnd=dp(3)})
        }
    }
    private inner class HomeHabitCheck:View(this@MainActivity){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}
        override fun onDraw(canvas:Canvas){
            ink.color=palette.background;ink.strokeWidth=resources.displayMetrics.density*1.6f
            val mark=android.graphics.Path().apply{moveTo(width*.21f,height*.51f);lineTo(width*.40f,height*.70f);lineTo(width*.79f,height*.31f)}
            canvas.drawPath(mark,ink)
        }
    }
    private inner class HomeWeightSurface:android.graphics.drawable.Drawable(){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas:Canvas){
            val b=android.graphics.RectF(bounds);val w=b.width();val h=b.height();if(w<=0||h<=0)return
            val radius=dp(12).toFloat()
            val clip=android.graphics.Path().apply{addRoundRect(b,radius,radius,android.graphics.Path.Direction.CW)}
            ink.style=Paint.Style.FILL;ink.shader=android.graphics.LinearGradient(b.left,b.top,b.right,b.bottom,
                android.graphics.Color.rgb(17,20,24),android.graphics.Color.rgb(9,11,14),android.graphics.Shader.TileMode.CLAMP)
            canvas.drawPath(clip,ink);ink.shader=null
            canvas.save();canvas.clipPath(clip)
            val edge=android.graphics.Path().apply{moveTo(b.right,b.top+h*.16f);cubicTo(b.right-w*.05f,b.top+h*.44f,b.right-w*.13f,b.top+h*.81f,b.left+w*.79f,b.bottom)}
            val shine=android.graphics.Path(edge).apply{lineTo(b.right,b.bottom);close()}
            ink.shader=android.graphics.LinearGradient(b.right-w*.2f,b.top,b.right,b.bottom,android.graphics.Color.rgb(27,32,39),android.graphics.Color.rgb(13,16,21),android.graphics.Shader.TileMode.CLAMP)
            canvas.drawPath(shine,ink);ink.shader=null;ink.style=Paint.Style.STROKE;ink.strokeWidth=resources.displayMetrics.density*.6f;ink.color=android.graphics.Color.rgb(37,42,48);canvas.drawPath(edge,ink)
            canvas.restore()
            ink.color=android.graphics.Color.rgb(42,47,53);ink.strokeWidth=resources.displayMetrics.density*.65f
            val outer=android.graphics.RectF(b).apply{inset(ink.strokeWidth/2f,ink.strokeWidth/2f)}
            canvas.drawRoundRect(outer,radius,radius,ink);ink.style=Paint.Style.FILL
        }
        override fun setAlpha(alpha:Int){ink.alpha=alpha}
        override fun setColorFilter(colorFilter:android.graphics.ColorFilter?){ink.colorFilter=colorFilter}
        @Deprecated("Deprecated in Android") override fun getOpacity()=android.graphics.PixelFormat.TRANSLUCENT
    }
    private enum class DailyGoalStatus(val label:String){
        MET("Goal met"),BELOW("Below goal"),ABOVE("Above goal"),PENDING("Pending"),PARTIAL("Partial data"),
        NO_GOAL("No goal"),NO_DATA("No data"),FUTURE("Future")
    }
    private fun dailyGoalStatus(date:LocalDate,today:LocalDate,key:String,value:Double?,goal:Double?,writer:String):DailyGoalStatus{
        if(date>today)return DailyGoalStatus.FUTURE
        if(value==null||!value.isFinite()||value<0)return DailyGoalStatus.NO_DATA
        if(goal==null||!goal.isFinite()||goal<=0)return DailyGoalStatus.NO_GOAL
        if(key=="sleepHours" && value > data.sleepGoalRange().maximum+1e-9)return DailyGoalStatus.ABOVE
        if(value+1e-9>=goal)return DailyGoalStatus.MET
        if(date==today)return DailyGoalStatus.PENDING
        // A historical synced total last read before that day closed is only a
        // partial observation, not proof that the full-day target was missed.
        val cached=synced(date,key)
        if(writer!="Manual"&&cached!=null&&kotlin.math.abs(cached-value)<1e-7){
            val updated=if(key=="steps")StepSources.timestamp(daysJson().optJSONObject(date.toString()),stepSourcePreference())
                else daysJson().optJSONObject(date.toString())?.optLong(key+"UpdatedAt",0L)?:0L
            val closed=date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if(updated<closed)return DailyGoalStatus.PARTIAL
        }
        return DailyGoalStatus.BELOW
    }
    private fun dailyGoalTint(status:DailyGoalStatus,neutral:Int)=when(status){
        DailyGoalStatus.MET->palette.success
        DailyGoalStatus.BELOW,DailyGoalStatus.ABOVE->palette.missed
        else->neutral
    }
    private var stepsPeriod=0
    private var stepsMetric=0
    private var stepsDay:LocalDate?=null
    private var stepsCalendarMonth:java.time.YearMonth?=null
    private fun recordedSteps(date:LocalDate)=daily(date,"steps")?.takeIf{it.isFinite()&&it>=0}
    private fun openSteps(date:LocalDate){
        stepsDay=date;stepsPeriod=0;stepsMetric=0;stepsCalendarMonth=java.time.YearMonth.from(date)
        open("Steps")
    }
    private fun activityEnergyReader(today:LocalDate):(LocalDate)->ActivityEnergyMath.Reading?{
        // All readings and profile details come from this Activity's demo-scoped
        // preferences/data repositories. Never search another session's records.
        val height=runCatching{getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("height",0)}.getOrNull()?.takeIf{it in 80..250}
        val weights=mutableListOf<ActivityEnergyMath.Weight>()
        ScaleHistory.read(this).forEach{entry->
            val date=entry.date?:return@forEach
            val value=entry.metrics["Weight"]?.takeIf{it.isFinite()&&it>0}?:return@forEach
            if(date<=today)weights.add(ActivityEnergyMath.Weight(date,TimelineClock.scale(entry.timestamp,date).time,value,2))
        }
        val zone=ZoneId.systemDefault()
        data.logs().filter{it.kind=="weight"}.forEach{entry->
            val date=runCatching{LocalDate.parse(entry.date)}.getOrNull()?:return@forEach
            val value=entry.values["manualWeight"]?.takeIf{it.isFinite()&&it>0}?:return@forEach
            if(date<=today)weights.add(ActivityEnergyMath.Weight(date,TimelineClock.manual(entry.timestamp,date,zone).time,value,1))
        }
        daysJson().keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}.filter{it<=today}.forEach{date->
            val weight=synced(date,"weight")?.takeIf{it.isFinite()&&it>0}?:return@forEach
            weights.add(ActivityEnergyMath.Weight(date,null,weight,0))
        }
        val readings=mutableMapOf<LocalDate,ActivityEnergyMath.Reading?>()
        return {date->
            if(date>today)null else if(readings.containsKey(date))readings[date] else
                // Health Connect stores all-activity active energy, not a walking-only
                // record. There is no identified walking-specific energy cache.
                ActivityEnergyMath.reading(null,recordedSteps(date),height,
                    ActivityEnergyMath.latestWeightAtOrBefore(date,weights)).also{readings[date]=it}
        }
    }
    private fun showStepSourceInfo(
        dates:List<LocalDate>,distance:Double?,distanceDays:Int,totalEnergy:Double?,
        walkingSourceDays:Int,estimatedDays:Int,allActivityEnergy:Double?,activityEnergyDays:Int,knownStepDays:Int
    ){
        val initial=stepSourcePreference()
        var pending=initial
        val available=StepSources.origins(daysJson()).toMutableSet().apply{if(initial.isNotBlank())add(initial)}
        val keys=listOf(StepSources.COMBINED)+available.sortedWith(compareBy<String>{stepSourceName(it)}.thenBy{it})
        val baseNames=keys.map{if(it.isBlank())"Health Connect combined" else stepSourceName(it)}
        val labels=baseNames.mapIndexed{i,name->
            if(baseNames.count{it==name}>1)"$name (${baseNames.take(i+1).count{it==name}})" else name
        }
        val body=col().apply{setPadding(dp(20),dp(5),dp(20),dp(10))}
        body.addView(s24Text("Choose steps source",13f,true))
        val buttons=mutableListOf<android.widget.RadioButton>()
        keys.forEachIndexed{index,key->
            val values=dates.mapNotNull{StepSources.value(daysJson().optJSONObject(it.toString()),key)}
            val total=values.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
            val line=row().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(52);setPadding(0,dp(3),0,dp(3))}
            val radio=android.widget.RadioButton(this).apply{
                text=labels[index];textSize=14f;setTextColor(palette.text);typeface=FitTrackUi.sans(this@MainActivity)
                buttonTintList=android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(palette.accent,palette.secondaryText))
                isChecked=key==pending;minimumHeight=dp(48);setPadding(0,0,dp(6),0)
            }
            buttons.add(radio)
            radio.setOnClickListener{
                pending=key;buttons.forEachIndexed{j,button->button.isChecked=keys[j]==pending}
            }
            val amount=col().apply{
                gravity=Gravity.END
                addView(s24Text(simpleValue(total,"",0),13f,bold=true).apply{
                    contentDescription=if(total==null)"No recorded steps" else simpleValue(total,"steps",0)
                    gravity=Gravity.END;maxLines=1
                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                },LinearLayout.LayoutParams(-1,nutritionScaledHeight(24)))
                if(dates.size>1)addView(s24Text("${values.size}/${dates.size} days",10.5f,true).apply{gravity=Gravity.END})
            }
            line.addView(radio,LinearLayout.LayoutParams(0,-2,1f))
            line.addView(amount,LinearLayout.LayoutParams(dp(if(resources.configuration.fontScale>1.15f)115 else 104),-2))
            body.addView(line,LinearLayout.LayoutParams(-1,-2))
            s24Line(body)
        }
        if(available.isEmpty())body.addView(s24Text("No source breakdown for this period. Sync to fetch available sources.",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
        fun explanation(title:String,text:String){
            body.addView(s24Text(title,13.5f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(14)})
            body.addView(s24Text(text,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        }
        body.addView(s24Text("Source totals can overlap. Combined uses Health Connect priority, not their sum.",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        if(dates.size>1)body.addView(s24Text("$knownStepDays of ${dates.size} days recorded for the currently applied steps source.",11.5f,true).apply{setPadding(0,dp(6),0,0)})
        if(!demoSession){
            val status=runCatching{JSONObject(syncPrefs.getString("availability","{}").orEmpty()).optString("stepSources")}.getOrDefault("")
            if(status.isNotBlank()&&status!="ok"&&status!="no records")body.addView(s24Text("Source refresh unavailable; showing last saved source totals.",12f,true))
        }
        if(initial.isNotBlank()&&dates.any{StepSources.value(daysJson().optJSONObject(it.toString()),initial)==null})
            body.addView(s24Text("Dates without this source remain unknown; choose combined to view older records.",12f,true))
        explanation("Distance",when{
            distance==null->"No shared record. All-activity distance comes from Health Connect."
            dates.size==1->"All-activity distance from Health Connect."
            else->"All-activity distance from Health Connect · $distanceDays of ${dates.size} days shared."
        })
        val energyOrigin=when{
            totalEnergy==null->"No walking calorie estimate. Recorded steps, height and a weight at or before the date are required."
            estimatedDays==0->"Walking-specific recorded energy."
            walkingSourceDays==0->"Estimated walking calories from recorded steps, height and weight. Step length ≈40% of saved height; flat-walking net energy ≈0.5 kcal/kg/km."
            else->"$walkingSourceDays walking-specific days · $estimatedDays estimated walking days."
        }
        val otherEnergy=if(allActivityEnergy!=null) "\nOther active calories: "+simpleValue(allActivityEnergy,"kcal")+
            " (all activity"+(if(dates.size>1)", $activityEnergyDays/${dates.size} days" else "")+")." else ""
        explanation("Calories",energyOrigin+otherEnergy+"\nWalking energy is separate from food intake and all-activity calories. Fat burned is not measured.")
        body.addView(s24Text(if(dates.size==1)"Percentages compare with yesterday." else "Percentages compare with the previous equivalent recorded period.",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(14)})
        val dialog=AlertDialog.Builder(this).setTitle("Activity sources")
            .setView(ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(body)})
            .setPositiveButton("Done"){_,_->
                if(pending!=initial){syncPrefs.edit().putString(StepSources.PREF,pending).apply();render()}
            }.create()
        if(!demoSession&&(distance==null||totalEnergy==null))link(body,"Review activity data access"){dialog.dismiss();open("Data sync")}
        dialog.show()
        FitScreen.tint(this,dialog)
    }
    private fun stepsPage(){
        val today=Demo.today(this@MainActivity)
        val selected=minOf(stepsDay?:today,today)
        val isSteps=stepsMetric==0
        val metricKey=if(isSteps)"steps" else "activeCalories"
        val unit=if(isSteps)"steps" else "kcal"
        val activeEnergy=activityEnergyReader(today)
        fun reading(d:LocalDate)=if(isSteps)recordedSteps(d) else activeEnergy(d)?.kcal
        val span=when(stepsPeriod){0->1;1->7;else->30}
        val start=selected.minusDays(span.toLong()-1L)
        val dates=(span-1 downTo 0).map{selected.minusDays(it.toLong())}
        val previousDates=dates.map{it.minusDays(span.toLong())}
        val stepValues=dates.map(::recordedSteps)
        val energyValues=dates.map(activeEnergy)
        val knownSteps=stepValues.filterNotNull()
        val knownEnergy=energyValues.filterNotNull()
        val totalSteps=knownSteps.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
        val totalEnergy=knownEnergy.takeIf{it.isNotEmpty()}?.sumOf{it.kcal}?.takeIf{it.isFinite()}
        val stepChange=ActivityEnergyMath.percentChange(stepValues,previousDates.map(::recordedSteps))
        val energyChange=ActivityEnergyMath.energyPercentChange(energyValues,previousDates.map(activeEnergy))
        val walkingSourceDays=knownEnergy.count{it.origin==ActivityEnergyMath.Origin.WALKING_SPECIFIC}
        val estimatedDays=knownEnergy.count{it.origin==ActivityEnergyMath.Origin.ESTIMATED_WALKING}
        val stepGoal=data.target("steps")?.takeIf{it.isFinite()&&it>0}
        val goal=if(isSteps)stepGoal else null
        val isDaily=stepsPeriod==0
        val summaryDate=if(isDaily)nutritionDisplayDate(selected) else start.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))+" – "+selected.format(DateTimeFormatter.ofPattern("d MMM yyyy",Locale.US))
        val reportAction=s24Action("Reports","Open reports","report",compact=true){
            range=if(stepsPeriod==2)30 else 7;reportEnd=selected;open("Reports")
        }.apply{minimumHeight=dp(48)}
        val wide=resources.configuration.screenWidthDp>=380&&resources.configuration.fontScale<=1.15f
        s24PageTitle(if(isSteps)"Steps" else "Walking calories",summaryDate,size=if(isSteps)31f else 27f,extra=if(wide)reportAction else null)
        if(!wide)add(content,row().apply{gravity=Gravity.END;addView(reportAction,LinearLayout.LayoutParams(-2,-2))},5)
        // Direct activity-only toggle. Dietary Calories history remains in Nutrition.
        val activityTabs=row().apply{
            background=FitTrackUi.round(this@MainActivity,palette.surface,12,palette.divider)
            setPadding(dp(4),dp(4),dp(4),dp(4))
        }
        listOf("Steps","Calories").forEachIndexed{index,title->
            activityTabs.addView(nutritionAction(title){stepsMetric=index;render()}.apply{
                isSelected=index==stepsMetric
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
                setTextColor(if(isSelected)palette.background else palette.text)
                typeface=FitTrackUi.sans(this@MainActivity,isSelected)
                minimumHeight=dp(48);contentDescription=if(index==0)"Steps activity" else "Walking calories activity"
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        add(content,activityTabs,8)
        val tabs=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider);setPadding(dp(4),dp(4),dp(4),dp(4))}
        listOf("Daily","Weekly","Monthly").forEachIndexed{index,title->
            tabs.addView(nutritionAction(title){stepsPeriod=index;render()}.apply{
                isSelected=index==stepsPeriod
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
                setTextColor(if(isSelected)palette.background else palette.text)
                typeface=FitTrackUi.sans(this@MainActivity,isSelected)
                contentDescription=title
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        add(content,tabs,8)
        fun setDate(date:LocalDate){stepsDay=minOf(date,today);stepsCalendarMonth=java.time.YearMonth.from(stepsDay!!);render()}
        val navigation=row().apply{
            gravity=Gravity.CENTER_VERTICAL
            addView(nutritionAction("‹"){setDate(selected.minusDays(span.toLong()))}.apply{contentDescription="Previous step period"},LinearLayout.LayoutParams(dp(44),-2))
            val dateButton=nutritionAction(if(isDaily)nutritionDisplayDate(selected) else start.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))+" – "+selected.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))){
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->setDate(LocalDate.of(y,m+1,d))},selected.year,selected.monthValue-1,selected.dayOfMonth)
                    .apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity)}.show()
            }.apply{contentDescription="Choose steps date, "+dateLabel(selected)}
            addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(6);marginEnd=dp(6)})
            addView(nutritionAction("›"){setDate(selected.plusDays(span.toLong()))}.apply{isEnabled=selected<today;contentDescription="Next step period"},LinearLayout.LayoutParams(dp(44),-2))
        }
        add(content,navigation,8)
        val dailyValue=reading(selected)
        val distanceValues=dates.mapNotNull{synced(it,"distanceKm")?.takeIf{v->v.isFinite()&&v>=0}}
        val distance=distanceValues.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
        val allActivityEnergyValues=dates.mapNotNull{synced(it,"activeCalories")?.takeIf{v->v.isFinite()&&v>=0}}
        val allActivityEnergy=allActivityEnergyValues.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
        if(isSteps){
            s24Place(content,s24Card(12,12).apply{
                val periodGoal=stepGoal?.let{it*span}?.takeIf{it.isFinite()&&it>0}
                val progress=NutritionImport.targetProgress(totalSteps,periodGoal)
                val progressPercent=if(totalSteps!=null&&periodGoal!=null)(totalSteps/periodGoal*100.0).takeIf{it.isFinite()}?.let{number(it,0)} else null
                val stacked=resources.configuration.screenWidthDp<380||resources.configuration.fontScale>1.15f
                val holder=FrameLayout(this@MainActivity)
                val hero=col().apply{
                    orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity=Gravity.CENTER_VERTICAL
                    minimumHeight=dp(185)
                }
                val left=col().apply{
                    gravity=Gravity.CENTER_HORIZONTAL
                    val ring=FrameLayout(this@MainActivity).apply{
                        contentDescription=if(totalSteps==null)"Steps total · No recorded steps" else "Steps total · "+simpleValue(totalSteps,"steps")
                        isFocusable=true
                    }
                    ring.addView(HabitNutritionCharts.Ring(this@MainActivity,progress),FrameLayout.LayoutParams(-1,-1))
                    val center=col().apply{
                        gravity=Gravity.CENTER
                        addView(s24Text(simpleValue(totalSteps,""),25f,bold=true).apply{
                            gravity=Gravity.CENTER;maxLines=1
                            if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(14,25,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                        },LinearLayout.LayoutParams(-1,nutritionScaledHeight(34)))
                        addView(s24Text("Steps",13f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
                    }
                    ring.addView(center,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER).apply{marginStart=dp(17);marginEnd=dp(17)})
                    val ringSize=if(stacked)minOf((resources.configuration.screenWidthDp-80).coerceAtLeast(116),(156*resources.configuration.fontScale.coerceAtLeast(1f)).toInt()) else (resources.configuration.screenWidthDp*.35f).toInt().coerceIn(122,156)
                    val actualRingSize=dp(ringSize)
                    addView(ring,LinearLayout.LayoutParams(actualRingSize,actualRingSize))
                    val goalLabel=when{
                        periodGoal==null->"No daily goal"
                        progressPercent==null->"No recorded steps"
                        isDaily->"$progressPercent% of daily goal"
                        knownSteps.size<span->"$progressPercent% recorded"
                        else->"$progressPercent% of period goal"
                    }
                    addView(s24Text(goalLabel,12.2f,true).apply{
                        gravity=Gravity.CENTER
                        if(progressPercent!=null)contentDescription=if(isDaily)"$progressPercent percent of daily goal" else "$progressPercent percent of period goal, based on recorded steps"
                    },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
                    if(periodGoal!=null)addView(s24Text("Target "+simpleValue(periodGoal,"steps"),11.5f,true).apply{gravity=Gravity.CENTER})
                    if(stepChange!=null)addView(s24Text(String.format(Locale.US,"%+.0f%%",stepChange)+(if(isDaily)" vs yesterday" else " vs previous"),11.2f,bold=true).apply{
                        gravity=Gravity.CENTER;setTextColor(if(stepChange>0)palette.success else if(stepChange<0)palette.missed else palette.secondaryText)
                        contentDescription=String.format(Locale.US,"%+.0f percent compared with previous equivalent recorded period",stepChange)
                    },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
                }
                hero.addView(left,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(10)})
                val right=col().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    fun metric(label:String,amount:Double?,units:String,digits:Int,comparison:Double?,description:String){
                        val block=col().apply{
                            contentDescription=description+(comparison?.let{String.format(Locale.US,", %+.0f percent compared with previous equivalent recorded period",it)}?:"")
                            isFocusable=true
                            addView(s24Text(label,13f,true))
                            val valueRow=row().apply{gravity=Gravity.CENTER_VERTICAL}
                            val rendered=simpleValue(amount,units,digits)
                            valueRow.addView(s24Text(rendered,25f,bold=true).apply{
                                if(amount!=null && units.isNotBlank()){
                                    val start=rendered.length-units.length
                                    text=android.text.SpannableString(rendered).apply{
                                        setSpan(android.text.style.RelativeSizeSpan(.66f),start,rendered.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                        setSpan(android.text.style.ForegroundColorSpan(palette.secondaryText),start,rendered.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                    }
                                }
                                maxLines=1;gravity=Gravity.CENTER_VERTICAL
                                if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(14,25,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                            },LinearLayout.LayoutParams(0,nutritionScaledHeight(34),1f))
                            if(comparison!=null)valueRow.addView(s24Text(String.format(Locale.US,"%+.0f%%",comparison),11.5f,bold=true).apply{
                                setTextColor(palette.secondaryText);contentDescription=String.format(Locale.US,"%+.0f percent compared with previous equivalent recorded period",comparison)
                            },LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(4)})
                            addView(valueRow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
                        }
                        addView(block,LinearLayout.LayoutParams(-1,-2))
                    }
                    metric("Distance",distance,"km",2,null,"Distance, "+(if(distance==null)"No shared record" else simpleValue(distance,"km",2)+", all activity"))
                    addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(12);bottomMargin=dp(12)})
                    val energyDescription=when{
                        totalEnergy==null->"Calories, No walking calorie estimate"
                        estimatedDays>0->"Calories, "+simpleValue(totalEnergy,"kcal")+", Estimated walking calories"
                        else->"Calories, "+simpleValue(totalEnergy,"kcal")+", Walking-specific record"
                    }
                    metric("Calories",totalEnergy,"kcal",0,energyChange,energyDescription)
                }
                hero.addView(right,if(stacked)LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(15)} else LinearLayout.LayoutParams(0,-2,1.08f))
                holder.addView(hero,FrameLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(stacked)32 else 30)})
                val info=smallIcon("info",palette.secondaryText,19).apply{
                    contentDescription="Activity sources and estimates";isFocusable=true;isClickable=true
                    background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,18)
                    setOnClickListener{showStepSourceInfo(dates,distance,distanceValues.size,totalEnergy,walkingSourceDays,estimatedDays,allActivityEnergy,allActivityEnergyValues.size,knownSteps.size)}
                }
                holder.addView(info,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP or Gravity.END))
                addView(holder,LinearLayout.LayoutParams(-1,-2))
            },topPx=18,insetPx=4)
        }else{
            s24Place(content,s24Card(12,12).apply{
                // The ring occupies the left side only. Keep its centre empty;
                // both recorded period totals and comparable changes sit on the right.
                val periodGoal=goal?.let{it*span}?.takeIf{it.isFinite()&&it>0}
                val progress=NutritionImport.targetProgress(if(isSteps)totalSteps else null,periodGoal)
                val progressPercent=if(isSteps&&totalSteps!=null&&periodGoal!=null)(totalSteps/periodGoal*100.0).takeIf{it.isFinite()}?.let{number(it,0)} else null
                val hero=row().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    minimumHeight=nutritionScaledHeight(if(nutritionStacked())208 else 185)
                }
                val left=col().apply{
                    gravity=Gravity.CENTER
                    val ring=FrameLayout(this@MainActivity)
                    ring.addView(HabitNutritionCharts.Ring(this@MainActivity,progress),FrameLayout.LayoutParams(-1,-1))
                    addView(ring,LinearLayout.LayoutParams(-1,nutritionScaledHeight(if(nutritionStacked())145 else 132)))
                    val goalLabel=when{
                        !isSteps->"No burn goal"
                        periodGoal==null->"No daily goal"
                        progressPercent==null->"No recorded steps"
                        isDaily->"$progressPercent% of daily goal"
                        knownSteps.size<span->"$progressPercent% recorded"
                        else->"$progressPercent% of period goal"
                    }
                    addView(s24Text(goalLabel,12.5f,true).apply{
                        gravity=Gravity.CENTER
                        if(progressPercent!=null)contentDescription=if(isDaily)"$progressPercent percent of daily goal" else "$progressPercent percent of period goal, based on recorded steps"
                    },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                    if(periodGoal!=null)addView(s24Text("Target "+simpleValue(periodGoal,"steps"),11.5f,true).apply{gravity=Gravity.CENTER})
                }
                hero.addView(left,LinearLayout.LayoutParams(0,-2,.85f).apply{marginEnd=dp(9)})
                val right=col().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    val heading=if(isDaily)"Daily totals" else if(stepsPeriod==1)"7-day recorded totals" else "30-day recorded totals"
                    addView(s24Text(heading,12f,true))
                    fun totalRow(title:String,value:Double?,unitLabel:String,change:Double?,primary:Boolean,neutralChange:Boolean){
                        addView(s24Text(title,13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
                        val valueRow=row().apply{gravity=Gravity.CENTER_VERTICAL}
                        val displayed=simpleValue(value,unitLabel,0)
                        valueRow.addView(s24Text(displayed,if(primary)25f else 20f,bold=true).apply{
                            gravity=Gravity.CENTER_VERTICAL;maxLines=1
                            if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(15,if(primary)25 else 20,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                        },LinearLayout.LayoutParams(0,nutritionScaledHeight(if(primary)34 else 29),1f))
                        if(change!=null)valueRow.addView(s24Text(String.format(Locale.US,"%+.0f%%",change),12f,bold=true).apply{
                            setTextColor(if(neutralChange)palette.secondaryText else if(change>0)palette.success else if(change<0)palette.missed else palette.secondaryText)
                            contentDescription=String.format(Locale.US,"%+.0f percent compared with previous equivalent recorded period",change)
                        },LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(4)})
                        addView(valueRow)
                    }
                    val stepsLabel=if(isDaily&&selected==today)"Today's steps" else if(isDaily)"Recorded steps" else "Total recorded steps"
                    totalRow(stepsLabel,totalSteps,"steps",stepChange,isSteps,false)
                    if(!isDaily)addView(s24Text("${knownSteps.size} of $span days recorded",11.5f,true))
                    totalRow(if(estimatedDays>0)"Walking calories (estimated)" else "Walking calories",totalEnergy,"kcal",energyChange,!isSteps,true)
                    val provenance=when{
                        totalEnergy==null->"No walking calorie estimate"
                        estimatedDays==0->if(isDaily)"Walking-specific record" else "$walkingSourceDays of $span walking-specific days"
                        walkingSourceDays==0->if(isDaily)"From recorded steps" else "$estimatedDays of $span days estimated walking"
                        else->"$walkingSourceDays walking-specific · $estimatedDays estimated walking"
                    }
                    addView(s24Text(provenance,11.5f,true))
                }
                hero.addView(right,LinearLayout.LayoutParams(0,-2,1.15f))
                addView(hero,LinearLayout.LayoutParams(-1,-2))
            },topPx=18,insetPx=4)
            // Health Connect distance remains a separate all-activity measurement.
            // It is never reused as walking distance for the fallback estimate.
            add(content,s24Card(11,12).apply{
                val line=row().apply{gravity=Gravity.CENTER_VERTICAL}
                line.addView(smallIcon("shoe",palette.accent,23),LinearLayout.LayoutParams(dp(30),dp(30)).apply{marginEnd=dp(7)})
                line.addView(col().apply{
                    addView(s24Text("Distance (all activity)",14f,true))
                    addView(s24Text(simpleValue(distance,"km",2),23f,bold=true))
                    addView(s24Text(if(distance==null)"No shared record" else if(isDaily)source(selected,"distanceKm") else "${distanceValues.size} of $span days recorded",12f,true))
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(line)
                if(allActivityEnergy!=null){
                    s24Line(this)
                    addView(s24Text("All-activity active calories · "+simpleValue(allActivityEnergy,"kcal"),14f,bold=true))
                    addView(s24Text(if(isDaily)"Health Connect · Not walking-specific" else "${allActivityEnergyValues.size} of $span days shared · Not walking-specific",12f,true))
                }
            },8)
            caption(content,"Walking estimate: recorded steps, step length ≈40% of saved height, latest weight recorded on or before that date, and flat-walking net energy ≈0.5 kcal/kg/km. No estimate without these inputs. All-activity calories and food intake are separate; fat burned is not measured.")
            if(!demoSession&&(distance==null||totalEnergy==null))link(content,"Review activity data access"){open("Data sync")}
        }
        val chartSpan=if(isDaily)7 else span
        val chartValues=(chartSpan-1 downTo 0).map{selected.minusDays(it.toLong())}.map{it to reading(it)}
        s24Place(content,s24Card(12,12).apply{
            val trendName=if(isSteps)"Steps" else "Walking calories"
            addView(s24Text(if(isSteps)"Steps trend" else "Walking calories trend",18f,bold=true))
            addView(s24Text(if(isSteps)"Daily recorded steps · Last $chartSpan days" else "Walking energy from steps · Last $chartSpan days",13f,true))
            fun selectedText(d:LocalDate,v:Double?):String{
                val origin=if(!isSteps&&v!=null)activeEnergy(d)?.let{if(it.origin==ActivityEnergyMath.Origin.ESTIMATED_WALKING)" · Walking calories (estimated)" else " · Walking-specific record"}.orEmpty() else ""
                return dateLabel(d)+" · "+(v?.let{simpleValue(it,unit)}?: "No record")+origin
            }
            val selection=s24Text(selectedText(selected,dailyValue),14f,bold=true)
            addView(MetricHistoryBars(trendName,unit,chartValues,goal,selected){d,v->selection.text=selectedText(d,v)},LinearLayout.LayoutParams(-1,dp(190)).apply{topMargin=dp(10)})
            addView(selection,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            val known=chartValues.count{it.second!=null}
            addView(s24Text(if(known==0)"No recorded days" else "$known of $chartSpan days recorded",13f,true))
            if(!isSteps){
                val origins=chartValues.mapNotNull{(d,_)->activeEnergy(d)?.origin}
                addView(s24Text("${origins.count{it==ActivityEnergyMath.Origin.ESTIMATED_WALKING}} estimated walking days · ${origins.count{it==ActivityEnergyMath.Origin.WALKING_SPECIFIC}} walking-specific days",12f,true))
            }
        },topPx=18,insetPx=4)
        activityHistoryCalendar(selected,today,isSteps,goal,activeEnergy)
    }
    /** Month calendar for genuine daily records. Choosing a date reopens the
     * existing Daily view for that exact activity metric; paging is independent. */
    private fun activityHistoryCalendar(selected:LocalDate,today:LocalDate,isSteps:Boolean,goal:Double?,activeEnergy:(LocalDate)->ActivityEnergyMath.Reading?){
        val currentMonth=java.time.YearMonth.from(today)
        val month=(stepsCalendarMonth?:java.time.YearMonth.from(selected)).coerceAtMost(currentMonth)
        val key=if(isSteps)"steps" else "activeCalories"
        val unit=if(isSteps)"steps" else "kcal"
        fun switchMonth(delta:Long){
            val next=month.plusMonths(delta)
            if(next>currentMonth)return
            val scrollY=(content.parent as? ScrollView)?.scrollY?:0
            stepsCalendarMonth=next;render()
            (content.parent as? ScrollView)?.let{scroll->scroll.post{scroll.scrollTo(0,scrollY)}}
        }
        val panel=s24Card(8,12)
        panel.addView(s24Text(if(isSteps)"Daily step history" else "Daily walking calories history",18f,bold=true).apply{setPadding(dp(4),dp(3),dp(4),dp(4))})
        val header=row().apply{gravity=Gravity.CENTER_VERTICAL}
        header.addView(nutritionAction("‹"){switchMonth(-1)}.apply{contentDescription="Previous steps history month";minimumHeight=dp(48)},LinearLayout.LayoutParams(dp(44),-2))
        header.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),15.5f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        header.addView(nutritionAction("›"){switchMonth(1)}.apply{contentDescription="Next steps history month";isEnabled=month<currentMonth;minimumHeight=dp(48)},LinearLayout.LayoutParams(dp(44),-2))
        panel.addView(header)
        val headings=row()
        listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach{title->
            headings.addView(uiText(title,10.5f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(24)},LinearLayout.LayoutParams(0,-2,1f))
        }
        panel.addView(headings)
        val dates=(1..month.lengthOfMonth()).map{month.atDay(it)}
        val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value%7){null}+dates
        val tickFits=resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f
        cells.chunked(7).forEach{week->
            val line=row()
            repeat(7){index->
                val date=week.getOrNull(index)
                val cell=col().apply{
                    gravity=Gravity.CENTER
                    setPadding(dp(3),dp(3),dp(3),dp(3))
                    if(date!=null){
                        val future=date>today
                        val energy=if(!isSteps&&!future)activeEnergy(date) else null
                        val amount=if(future)null else if(isSteps)recordedSteps(date) else energy?.kcal
                        val estimated=energy?.origin==ActivityEnergyMath.Origin.ESTIMATED_WALKING
                        val writer=if(estimated)"Walking calories (estimated)" else if(amount!=null)source(date,key) else ""
                        val state=dailyGoalStatus(date,today,key,amount,goal,writer)
                        val tint=dailyGoalTint(state,palette.accent)
                        val chosen=date==selected
                        background=if(chosen)FitTrackUi.ripple(this@MainActivity,palette.elevated,8,palette.accent)
                            else FitTrackUi.ripple(this@MainActivity,palette.surface,8,palette.divider)
                        val title=row().apply{gravity=Gravity.CENTER}
                        title.addView(uiText(date.dayOfMonth.toString(),13f,true,chosen).apply{
                            setTextColor(if(future)palette.secondaryText else palette.text)
                            gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        })
                        if(state==DailyGoalStatus.MET&&tickFits)title.addView(smallIcon("check",palette.success,11),LinearLayout.LayoutParams(dp(12),dp(12)).apply{marginStart=dp(1)})
                        addView(title,LinearLayout.LayoutParams(-1,-2))
                        val rawPercent=if(amount!=null&&goal!=null)(amount/goal*100.0).takeIf{it.isFinite()} else null
                        val fraction=if(amount!=null&&goal!=null)(amount/goal).coerceIn(0.0,1.0).toFloat() else 0f
                        val progress=object:View(this@MainActivity){
                            private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
                            override fun onDraw(canvas:Canvas){
                                super.onDraw(canvas)
                                val radius=height/2f
                                paint.color=palette.divider
                                canvas.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),radius,radius,paint)
                                if(rawPercent!=null&&fraction>0f){
                                    paint.color=tint
                                    canvas.drawRoundRect(0f,0f,width*fraction,height.toFloat(),radius,radius,paint)
                                }
                            }
                        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
                        if(!future)addView(progress,LinearLayout.LayoutParams(-1,dp(4)).apply{topMargin=dp(3);marginStart=dp(1);marginEnd=dp(1)})
                        val marker=when{
                            future->"Future"
                            amount==null->"—"
                            !isSteps->(if(estimated)"~" else "")+simpleValue(amount,"",0)
                            goal==null->"Logged"
                            rawPercent==null||rawPercent>999->">999%"
                            else->number(rawPercent,0)+"%"
                        }
                        addView(uiText(marker,10.5f,true,state==DailyGoalStatus.MET).apply{
                            gravity=Gravity.CENTER;maxLines=1
                            setTextColor(if(rawPercent!=null)tint else palette.secondaryText)
                            if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(8,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },LinearLayout.LayoutParams(-1,nutritionScaledHeight(17)).apply{topMargin=dp(2)})
                        contentDescription=dateLabel(date)+" · "+(amount?.let{simpleValue(it,unit,0)}?:if(future)"Future date" else "No recorded "+unit)+
                            (if(estimated)" · Walking calories (estimated)" else if(energy!=null)" · Walking-specific record" else "")+
                            (rawPercent?.let{" · "+number(it,0)+" percent of goal"}?:"")+" · "+state.label+
                            (goal?.let{" · Daily target "+simpleValue(it,unit,0)}?:"")
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        isSelected=chosen
                        if(!future){
                            isClickable=true;isFocusable=true;setOnClickListener{
                                stepsDay=date;stepsPeriod=0;stepsCalendarMonth=java.time.YearMonth.from(date)
                                render()
                            }
                        }else isEnabled=false
                    }else importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                line.addView(cell,LinearLayout.LayoutParams(0,nutritionScaledHeight(57).coerceAtLeast(dp(48)),1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
            }
            panel.addView(line)
        }
        val legend=if(!isSteps)"Walking calories (kcal). ~ Estimated walking. No burn goal. — No record; future unavailable."
            else if(goal==null)"No steps goal set; logged days are neutral. — No record; future dates unavailable."
            else "Bars and % use your current steps goal. ✓ Goal met; red below goal; — No record; future dates unavailable."
        add(panel,uiText(legend,12f,true),6)
        add(panel,uiText("Tap a date to view its daily details.",12f,true),3)
        s24Place(content,panel,topPx=18,insetPx=4)
    }
    private var metricHistoryPeriod=7
    private var metricHistoryVisibleRows=30
    private fun metricHistory(metricName:String){
        val isSteps=metricName=="Steps"
        val key=if(isSteps)"steps" else "calories"
        val unit=if(isSteps)"steps" else "kcal"
        val icon=if(isSteps)"shoe" else "flame"
        val today=Demo.today(this@MainActivity)
        val dates=(metricHistoryPeriod-1 downTo 0).map{today.minusDays(it.toLong())}
        fun valueFor(d:LocalDate)=daily(d,key)?.takeIf{it.isFinite()&&it>=0}
        val values=dates.map{d->d to valueFor(d)}
        val current=values.last().second
        val goal=data.target(key)?.takeIf{it.isFinite()&&it>0}
        val picker=row().apply{
            gravity=Gravity.CENTER_VERTICAL;background=s24Surface(12,0xff1b232e.toInt(),0xff11161e.toInt())
            setPadding(dp(9),dp(4),dp(7),dp(4));minimumHeight=dp(42)
            addView(s24Text(metricName,14f,bold=true))
            addView(smallIcon("chevron",palette.secondaryText,15).apply{rotation=90f},LinearLayout.LayoutParams(dp(22),dp(22)))
            contentDescription="Select metric, $metricName";isClickable=true;isFocusable=true
            setOnClickListener{
                val metrics=arrayOf("Steps","Calories")
                AlertDialog.Builder(this@MainActivity).setTitle("Select metric")
                    .setSingleChoiceItems(metrics,metrics.indexOf(metricName)){ dialog,index->
                        dialog.dismiss();metricHistoryVisibleRows=30
                        if(metrics[index]=="Steps")openSteps(today) else if(metrics[index]!=screen)open(metrics[index]) else render()
                    }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this@MainActivity,it)}
            }
        }
        s24PageTitle(metricName,dateLabel(today),size=29f)
        val metricActions=row().apply{gravity=Gravity.CENTER_VERTICAL}
        metricActions.addView(picker,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
        metricActions.addView(s24Action("Reports","Open reports","report",compact=true){range=if(metricHistoryPeriod==7)7 else 30;reportEnd=today;open("Reports")},LinearLayout.LayoutParams(0,-2,1f))
        add(content,metricActions,7)
        s24Place(content,s24Card(12,12).apply{
            val r=row().apply{gravity=Gravity.CENTER_VERTICAL}
            r.addView(smallIcon(icon,palette.accent,25),LinearLayout.LayoutParams(dp(32),dp(32)).apply{marginEnd=dp(10)})
            r.addView(col().apply{
                addView(s24Text("Today's "+metricName.lowercase(Locale.US),15f,true))
                addView(homeUiText(simpleValue(current,unit),32f,bold=true))
                addView(s24Text(if(current==null)"No recorded "+metricName.lowercase(Locale.US) else source(today,key),13f,true))
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(r)
            homeProgress(this,current,goal,unit,palette.accent)
        },topPx=18,insetPx=4)
        val periods=listOf(7,30,90,365)
        val periodLabels=listOf("7D","30D","90D","1Y")
        val periodRail=row().apply{
            background=s24Surface(14,0xff141a23.toInt(),0xff10141a.toInt())
            setPadding(dp(4),dp(4),dp(4),dp(4));gravity=Gravity.CENTER_VERTICAL
        }
        periods.forEachIndexed{index,days->
            val selected=metricHistoryPeriod==days
            periodRail.addView(s24Text(periodLabels[index],14f,bold=selected).apply{
                gravity=Gravity.CENTER;minimumHeight=dp(42)
                setTextColor(if(selected)palette.background else palette.secondaryText)
                if(selected)background=FitTrackUi.round(this@MainActivity,palette.accent,10)
                contentDescription=if(days==365)"1 year" else "$days days";isSelected=selected;isClickable=true;isFocusable=true
                setOnClickListener{metricHistoryPeriod=days;metricHistoryVisibleRows=30;render()}
            },LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(2);marginEnd=dp(2)})
        }
        add(content,periodRail,8)
        s24Place(content,s24Card(12,12).apply{
            addView(s24Text("$metricName trend",18f,bold=true))
            addView(s24Text("Daily recorded "+metricName.lowercase(Locale.US)+" · Last $metricHistoryPeriod days",13f,true))
            val selection=s24Text(dateLabel(today)+" · "+(current?.let{simpleValue(it,unit)}?: "No record"),14f,bold=true)
            addView(MetricHistoryBars(metricName,unit,values,goal,today){d,v->selection.text=dateLabel(d)+" · "+(v?.let{simpleValue(it,unit)}?: "No record")},LinearLayout.LayoutParams(-1,dp(190)).apply{topMargin=dp(10)})
            addView(selection,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            val recorded=values.mapNotNull{it.second}
            addView(s24Text(if(recorded.isEmpty())"No recorded days" else "Daily average "+simpleValue(recorded.average(),unit)+" · "+recorded.size+" of $metricHistoryPeriod days",13f,true))
        },topPx=18,insetPx=4)
        metricHistoryRows(metricName,unit,values,goal,today,metricHistoryVisibleRows,::valueFor){metricHistoryVisibleRows+=30;render()}
    }
    private fun metricHistoryRows(metricName:String,unit:String,values:List<Pair<LocalDate,Double?>>,goal:Double?,today:LocalDate,
                                  visibleRows:Int,valueFor:(LocalDate)->Double?,showMore:()->Unit){
        val isSteps=metricName=="Steps"
        add(content,homeUiText(if(isSteps)"Daily step history" else "Daily calorie history",20f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},12)
        if(values.none{it.second!=null})add(content,s24Text("No records for this period.",14f,true),8)
        val tableHeading=row().apply{
            setPadding(dp(8),dp(4),dp(8),0)
            listOf("Date",if(isSteps)"Steps" else "Calories","Change").forEachIndexed{i,title->
                addView(s24Text(title,12f,true).apply{gravity=if(i==0)Gravity.START else Gravity.CENTER},LinearLayout.LayoutParams(0,-2,if(i==0)1.15f else 1f))
            }
            addView(s24Text("Goal",12f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(dp(46),-2))
        }
        add(content,tableHeading,3)
        values.asReversed().take(visibleRows).forEach{(date,value)->
            val previous=valueFor(date.minusDays(1))
            val delta=if(value!=null&&previous!=null&&previous>0)100.0*(value-previous)/previous else null
            val progress=if(value!=null&&goal!=null)kotlin.math.round(value/goal*100).toInt().coerceAtLeast(0) else null
            val textDelta=delta?.let{String.format(Locale.US,"%+.1f%%",it)}?:"—"
            val r=s24Card(7,11).apply{
                addView(row().apply{
                    gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(44)
                    addView(s24Text(date.format(DateTimeFormatter.ofPattern(if(date.year==today.year)"EEE, d MMM" else "d MMM yy",Locale.US)),13f,bold=true),LinearLayout.LayoutParams(0,-2,1.15f))
                    addView(s24Text(value?.let{simpleValue(it,"")}?: "—",15f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
                    addView(s24Text(textDelta,13f,bold=true).apply{
                        gravity=Gravity.CENTER;setTextColor(when{delta==null||kotlin.math.abs(delta)<.0001->palette.secondaryText;delta>0->palette.success;else->palette.missed})
                    },LinearLayout.LayoutParams(0,-2,1f))
                    val ring=FrameLayout(this@MainActivity).apply{
                        val score=progress?.coerceAtMost(100)
                        addView(FitTrackUi.Ring(this@MainActivity,score,.10f),FrameLayout.LayoutParams(-1,-1))
                        if(progress!=null&&progress>=100)addView(FitTrackUi.icon(this@MainActivity,"check",palette.success),FrameLayout.LayoutParams(dp(18),dp(18),Gravity.CENTER))
                        else addView(s24Text(progress?.let{"$it%"}?:"—",10f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
                        contentDescription=if(progress==null)"No goal progress" else "$progress percent of goal"+if(progress>=100)", goal reached" else ""
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    }
                    addView(ring,LinearLayout.LayoutParams(dp(46),dp(46)))
                    contentDescription=dateLabel(date)+", "+(value?.let{simpleValue(it,unit)}?:"No record")+", "+(delta?.let{textDelta+" vs previous day"}?:"No comparison")+", "+(progress?.let{"$it percent of goal"}?:"No goal progress")
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                })
            }
            add(content,r,5)
        }
        if(visibleRows<values.size)add(content,profileButton("Show more days"){
            val scrollY=(content.parent as? ScrollView)?.scrollY?:0
            showMore()
            val scroll=content.parent as? ScrollView
            scroll?.let{it.post{it.scrollTo(0,scrollY)}}
        },7)
    }
    private inner class MetricHistoryBars(
        private val metricName:String,private val unit:String,private val values:List<Pair<LocalDate,Double?>>,private val goal:Double?,
        initial:LocalDate,private val onSelected:(LocalDate,Double?)->Unit
    ):View(this@MainActivity){
        private val ink=Paint(Paint.ANTI_ALIAS_FLAG)
        private var selected=initial
        private var chartLeft=0f
        private var chartRight=0f
        init{isClickable=true;isFocusable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES;describe()}
        private fun describe(){contentDescription="Recorded daily "+metricName.lowercase(Locale.US)+". "+values.joinToString{(d,v)->"$d: "+(v?.let{simpleValue(it,unit)}?: "No record")}+". Selected $selected."}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            if(values.isEmpty())return
            val font=11f*resources.displayMetrics.scaledDensity
            ink.textSize=font;ink.typeface=FitTrackUi.sans(this@MainActivity)
            val max=maxOf(values.mapNotNull{it.second}.maxOrNull()?:0.0,goal?:0.0,1000.0)
            val topValue=kotlin.math.ceil(max/1000.0)*1000.0
            chartLeft=maxOf(dp(38).toFloat(),ink.measureText(simpleValue(topValue,""))+dp(7))
            chartRight=width-dp(6).toFloat()
            val top=font;val bottom=height-font*1.8f
            if(chartRight<=chartLeft || bottom<=top)return
            fun y(v:Double)=bottom-((v/topValue).toFloat().coerceIn(0f,1f))*(bottom-top)
            ink.strokeWidth=dp(1).toFloat()
            for(i in 0..4){
                val v=topValue*i/4
                val tick=y(v);ink.color=palette.divider;canvas.drawLine(chartLeft,tick,chartRight,tick,ink)
                ink.color=palette.secondaryText;ink.textAlign=Paint.Align.RIGHT;canvas.drawText(simpleValue(v,""),chartLeft-dp(4),tick+font*.3f,ink)
            }
            goal?.let{ink.color=palette.secondaryText;ink.pathEffect=android.graphics.DashPathEffect(floatArrayOf(dp(3).toFloat(),dp(3).toFloat()),0f);canvas.drawLine(chartLeft,y(it),chartRight,y(it),ink);ink.pathEffect=null}
            val slot=(chartRight-chartLeft)/values.size
            val interval=maxOf(1,kotlin.math.ceil(font*3.2f/slot).toInt(),if(values.size>30)(values.size/5) else 1)
            if(values.size>30){
                ink.color=palette.accent;ink.style=Paint.Style.STROKE;ink.strokeWidth=dp(2).toFloat();ink.strokeCap=Paint.Cap.ROUND
                values.zipWithNext().forEachIndexed{i,(a,b)->
                    if(a.second!=null&&b.second!=null){
                        canvas.drawLine(chartLeft+slot*(i+.5f),y(a.second!!),chartLeft+slot*(i+1.5f),y(b.second!!),ink)
                    }
                }
                ink.style=Paint.Style.FILL
            }
            values.forEachIndexed{i,(date,value)->
                val x=chartLeft+slot*(i+.5f);val bw=slot*.64f
                ink.color=if(date==selected)palette.accent else if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(139,128,196) else s24Violet
                if(values.size<=30){
                    if(value!=null)canvas.drawRoundRect(x-bw/2,y(value).coerceAtMost(bottom-dp(1)),x+bw/2,bottom,dp(3).toFloat(),dp(3).toFloat(),ink)
                    else {ink.color=palette.divider;canvas.drawLine(x-bw/4,bottom-dp(1),x+bw/4,bottom-dp(1),ink)}
                }else if(value!=null){
                    canvas.drawCircle(x,y(value),if(date==selected)dp(4).toFloat() else dp(1).toFloat(),ink)
                }
                if((i%interval==0 && values.lastIndex-i>=interval/2) || i==values.lastIndex){
                    ink.color=palette.secondaryText;ink.textAlign=Paint.Align.CENTER
                    val text=date.format(DateTimeFormatter.ofPattern(if(values.size<=7)"EEE" else if(values.size<=30)"d" else "d MMM",Locale.US))
                    val tx=x.coerceIn(chartLeft+ink.measureText(text)/2,chartRight-ink.measureText(text)/2)
                    canvas.drawText(text,tx,bottom+font*1.3f,ink)
                }
            }
        }
        override fun onTouchEvent(event:android.view.MotionEvent):Boolean{
            if(event.actionMasked==android.view.MotionEvent.ACTION_UP && chartRight>chartLeft){
                val i=((event.x-chartLeft)/(chartRight-chartLeft)*values.size).toInt().coerceIn(0,values.lastIndex)
                val item=values[i];selected=item.first;describe();invalidate();onSelected(item.first,item.second);performClick();return true
            }
            return event.actionMasked==android.view.MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
        }
        override fun performClick():Boolean{super.performClick();return true}
    }
    private fun homeDuration(hours:Double):String {
        val mins=Math.round(hours*60)
        return "${mins/60}h ${mins%60}m"
    }
    private fun homeStreakBadge(streak:DashboardStreak.Count):View=row().apply {
        val recordedCount=streak.days?:0
        val tint=if(streak.kind.reward&&recordedCount>0) {
            if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(255,181,104)
            else android.graphics.Color.rgb(157,74,20)
        }else palette.secondaryText
        addView(smallIcon(if(streak.kind.reward)"flame" else "calendar",tint,14),LinearLayout.LayoutParams(dp(15),dp(20)))
        addView(homeUiText(streak.display,9.5f,bold=true).apply{
            setTextColor(tint);fontFeatureSettings="tnum";includeFontPadding=false
            maxLines=1;gravity=Gravity.CENTER_VERTICAL
        },LinearLayout.LayoutParams(-2,-2))
        setPadding(dp(3),0,0,0)
        contentDescription=streak.description(demoSession)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private fun homeMetricTile(name:String,value:String,suffix:String?,icon:String,streak:DashboardStreak.Count,body:LinearLayout.()->Unit,click:()->Unit):LinearLayout=uiCard(12).apply {
        referenceSurface(this,12)
        minimumHeight=homeRoom(108);setPadding(dp(14),dp(8),dp(13),dp(8))
        foreground=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,12)
        addView(row().apply{
            addView(smallIcon(icon,if(icon in listOf("nutrition","sleep","moonstar") && FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(185,176,241) else palette.accent,20),LinearLayout.LayoutParams(dp(26),dp(24)).apply{marginEnd=dp(5)})
            addView(homeUiText(name,10.2f,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
            addView(homeStreakBadge(streak),LinearLayout.LayoutParams(-2,-2))
        })
        val headline=value+(suffix?.let{" $it"}?:"")
        val amount=android.text.SpannableString(headline)
        if(suffix!=null){
            referenceRegularSpan(amount,value.length,headline.length)
            amount.setSpan(android.text.style.RelativeSizeSpan(if(name=="Protein").63f else .65f),value.length,headline.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            amount.setSpan(android.text.style.ForegroundColorSpan(homeMuted()),value.length,headline.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        addView(homeUiText(headline,28f,bold=true).apply{
            typeface=dashboardMetricFace;text=amount;fontFeatureSettings="tnum";gravity=Gravity.CENTER_VERTICAL
            textScaleX=1f
        },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3);bottomMargin=dp(2)})
        body()
        val spoken=mutableListOf<String>()
        fun describeChild(view:View){
            if(view.contentDescription==streak.description(demoSession))return
            if(view is TextView){val text=view.text.toString();if(text !in listOf(name,headline))spoken.add(text)}
            else if(view is android.view.ViewGroup)(0 until view.childCount).forEach{describeChild(view.getChildAt(it))}
            else view.contentDescription?.toString()?.takeIf{it.isNotBlank()}?.let{spoken.add(it)}
        }
        (0 until childCount).forEach{describeChild(getChildAt(it))}
        contentDescription=(listOf(name,headline)+spoken+streak.description(demoSession)).joinToString(", ")
        isFocusable=true;isClickable=true;setOnClickListener{click()}
    }
    private fun homeProgress(parent:LinearLayout,value:Double?,target:Double?,unit:String,tint:Int,showLabel:Boolean=true,segments:Int=1){
        if(target==null){
            if(showLabel)parent.addView(homeUiText("No configured target",10.5f,true));return
        }
        if(value==null){
            if(showLabel)parent.addView(homeUiText("Target "+simpleValue(target,unit,if(unit in listOf("g","steps","kcal"))0 else 1),10.5f,true));return
        }
        val fraction=(value/target).coerceIn(0.0,1.0)
        val progress=object:View(this){
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas:Canvas){
                val y=height/2f
                val gap=if(segments==1)0f else dp(2).toFloat()
                val segmentWidth=(width-gap*(segments-1))/segments
                val radius=dp(5).toFloat()
                for(i in 0 until segments){
                    val x=i*(segmentWidth+gap)
                    paint.color=palette.divider;canvas.drawRoundRect(x,y-dp(5),x+segmentWidth,y+dp(5),radius,radius,paint)
                    val fill=(fraction*segments-i).coerceIn(0.0,1.0)
                    if(fill>0){paint.color=tint;canvas.drawRoundRect(x,y-dp(5),(x+segmentWidth*fill).toFloat(),y+dp(5),radius,radius,paint)}
                }
            }
        }.apply{contentDescription="Recorded progress "+number(100*value/target,0)+" percent"}
        parent.addView(progress,LinearLayout.LayoutParams(-1,dp(12)).apply{topMargin=dp(2)})
        if(showLabel)parent.addView(homeUiText(number(100*value/target,0)+"% of goal",9.7f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
    }
    private inner class HomeWeekBars(private val days:List<Pair<LocalDate,Int?>>):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=homeUiText("",9f).typeface}
        private var progress=1f
        private var animator:ValueAnimator?=null
        override fun onAttachedToWindow(){
            super.onAttachedToWindow()
            if(ValueAnimator.areAnimatorsEnabled()){
                animator=ValueAnimator.ofFloat(0f,1f).apply{
                    duration=220L
                    addUpdateListener{progress=it.animatedValue as Float;invalidate()}
                    start()
                }
            }
        }
        override fun onDetachedFromWindow(){animator?.cancel();animator=null;super.onDetachedFromWindow()}
        init{contentDescription="Weekly completion. "+days.joinToString{(date,score)->"$date: "+(score?.let{"$it percent"}?:"No recorded score")}}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val l=dp(29).toFloat();val r=width-dp(3).toFloat();val top=dp(7).toFloat();val bottom=height-dp(20).toFloat()
            if(bottom<=top || r<=l)return
            paint.textSize=(9.4f*resources.displayMetrics.scaledDensity).coerceAtMost((width/8.5f).coerceAtLeast(dp(8).toFloat()));paint.textAlign=Paint.Align.RIGHT;paint.strokeWidth=resources.displayMetrics.density*.55f
            for(score in listOf(0,25,50,75,100)){
                val y=bottom-(bottom-top)*score/100f
                paint.color=palette.divider;paint.pathEffect=android.graphics.DashPathEffect(floatArrayOf(dp(1).toFloat(),dp(2).toFloat()),0f);canvas.drawLine(l,y,r,y,paint)
                paint.pathEffect=null;paint.color=palette.secondaryText;canvas.drawText("$score%",l-dp(3),y+dp(3),paint)
            }
            val step=(r-l)/7f
            days.forEachIndexed{index,(date,score)->
                val cx=l+step*(index+.5f)
                val bar=step*.62f
                if(score==null){
                    paint.color=palette.secondaryText;canvas.drawLine(cx-bar*.2f,bottom-dp(2).toFloat(),cx+bar*.2f,bottom-dp(2).toFloat(),paint)
                }else {
                    val dark=FitTrackTheme.isDark(this@MainActivity)
                    val todayBar=index==days.lastIndex
                    val y=(bottom-(bottom-top)*score.coerceIn(0,100)/100f*progress).coerceAtMost(bottom-dp(1))
                    paint.color=if(todayBar)palette.accent else if(dark)android.graphics.Color.rgb(128,118,169) else palette.secondaryText
                    if(dark)paint.shader=android.graphics.LinearGradient(0f,y,0f,bottom,
                        if(todayBar)palette.accent else android.graphics.Color.rgb(130,125,185),
                        if(todayBar)android.graphics.Color.rgb(90,157,187) else android.graphics.Color.rgb(71,66,102),
                        android.graphics.Shader.TileMode.CLAMP)
                    val bounds=android.graphics.RectF(cx-bar/2,y,cx+bar/2,bottom)
                    val radius=dp(3).toFloat()
                    val shape=android.graphics.Path().apply{addRoundRect(bounds,floatArrayOf(radius,radius,radius,radius,0f,0f,0f,0f),android.graphics.Path.Direction.CW)}
                    canvas.drawPath(shape,paint);paint.shader=null
                }
                paint.color=palette.secondaryText;paint.textAlign=Paint.Align.CENTER
                canvas.drawText(date.format(DateTimeFormatter.ofPattern("EEE",Locale.getDefault())),cx,height-dp(3).toFloat(),paint)
            }
        }
    }
    private inner class HomeSparkline(private val values:List<Pair<LocalDate,Double>>,private val end:LocalDate,private val illustrative:Boolean=false,private val digits:Int=0):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init{contentDescription=(if(illustrative)"Illustrative design-preview steps sparkline. Actual sample records: " else "Recorded values. ")+values.joinToString{(day,value)->"$day: "+number(value,digits)}}
        override fun onDraw(canvas:Canvas){
            if(values.size<2 || width<=dp(8) || height<=dp(6))return
            val x1=if(illustrative)0f else dp(4).toFloat();val x2=width-dp(if(illustrative)4 else 4).toFloat();val y1=dp(3).toFloat();val y2=height-dp(3).toFloat()
            if(illustrative){
                val plot=android.graphics.Path().apply{
                    fun xx(f:Float)=x1+(x2-x1)*f
                    fun yy(f:Float)=y1+(y2-y1)*f
                    moveTo(xx(0f),yy(.94f));lineTo(xx(.075f),yy(.94f))
                    cubicTo(xx(.14f),yy(.92f),xx(.18f),yy(.36f),xx(.245f),yy(.39f))
                    cubicTo(xx(.29f),yy(.40f),xx(.32f),yy(.81f),xx(.36f),yy(.76f))
                    cubicTo(xx(.42f),yy(.76f),xx(.43f),yy(.41f),xx(.465f),yy(.43f))
                    cubicTo(xx(.50f),yy(.44f),xx(.52f),yy(.79f),xx(.56f),yy(.75f))
                    cubicTo(xx(.60f),yy(.74f),xx(.63f),yy(.42f),xx(.66f),yy(.43f))
                    cubicTo(xx(.70f),yy(.43f),xx(.72f),yy(.67f),xx(.77f),yy(.64f))
                    cubicTo(xx(.84f),yy(.62f),xx(.87f),yy(.03f),xx(.92f),yy(.03f))
                    lineTo(xx(1f),yy(.03f))
                }
                val area=android.graphics.Path(plot).apply{lineTo(x2,height.toFloat());lineTo(x1,height.toFloat());close()}
                paint.style=Paint.Style.FILL;paint.shader=android.graphics.LinearGradient(0f,y1,0f,height.toFloat(),(palette.accent and 0x00FFFFFF) or 0x40000000,android.graphics.Color.TRANSPARENT,android.graphics.Shader.TileMode.CLAMP)
                canvas.drawPath(area,paint);paint.shader=null
                paint.color=palette.accent;paint.strokeWidth=resources.displayMetrics.density*1.5f;paint.strokeCap=Paint.Cap.ROUND;paint.style=Paint.Style.STROKE
                canvas.drawPath(plot,paint);paint.style=Paint.Style.FILL;canvas.drawCircle(x2,y1+(y2-y1)*.03f,resources.displayMetrics.density*2.7f,paint)
                return
            }
            val low=values.minOf{it.second};val high=values.maxOf{it.second};val start=end.minusDays(6).toEpochDay()
            fun x(date:LocalDate)=x1+(x2-x1)*(date.toEpochDay()-start).toFloat()/6
            fun y(value:Double)=if(high==low)(y1+y2)/2 else y2-(y2-y1)*((value-low)/(high-low)).toFloat()
            paint.color=palette.accent;paint.strokeWidth=resources.displayMetrics.density*1.5f;paint.strokeCap=Paint.Cap.ROUND
            values.zipWithNext().forEach{(a,b)->
                if(b.first.toEpochDay()-a.first.toEpochDay()==1L){
                    val xa=x(a.first);val xb=x(b.first);val ya=y(a.second);val yb=y(b.second)
                    val segment=android.graphics.Path().apply{
                        moveTo(xa,ya);cubicTo(xa+(xb-xa)/3,ya,xb-(xb-xa)/3,yb,xb,yb)
                    }
                    // Only shade between consecutive measured days, never bridge absent dates.
                    val area=android.graphics.Path(segment).apply{lineTo(xb,height.toFloat());lineTo(xa,height.toFloat());close()}
                    paint.style=Paint.Style.FILL
                    paint.shader=android.graphics.LinearGradient(0f,y1,0f,height.toFloat(),(palette.accent and 0x00FFFFFF) or 0x40000000,android.graphics.Color.TRANSPARENT,android.graphics.Shader.TileMode.CLAMP)
                    canvas.drawPath(area,paint);paint.shader=null
                    paint.style=Paint.Style.STROKE;canvas.drawPath(segment,paint)
                }
            }
            paint.style=Paint.Style.FILL
            values.lastOrNull()?.let{(date,value)->canvas.drawCircle(x(date),y(value),resources.displayMetrics.density*2.6f,paint)}
        }
    }
    /** The approved sleep band is an illustrative demo artwork, not measured sleep stages. */
    private inner class HomeSampleSleepBand:View(this){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init{contentDescription="Illustrative demo sleep band; no sleep-stage data measured"}
        override fun onDraw(canvas:Canvas){
            val y=height/2f;val h=dp(5).toFloat()
            val bounds=android.graphics.RectF(0f,y-h,width.toFloat(),y+h)
            val rounded=android.graphics.Path().apply{addRoundRect(bounds,h,h,android.graphics.Path.Direction.CW)}
            canvas.save();canvas.clipPath(rounded)
            val points=floatArrayOf(0f,.13f,.25f,.46f,.64f,.80f,.91f,1f)
            for(i in 0 until points.lastIndex){
                paint.color=if(i%2==0)android.graphics.Color.rgb(81,79,123) else android.graphics.Color.rgb(184,174,244)
                canvas.drawRect(points[i]*width,y-h,points[i+1]*width,y+h,paint)
            }
            canvas.restore()
        }
    }
    private data class HomeWeight(val value:Double,val date:LocalDate,val time:java.time.LocalTime?,val sourceId:String)
    private fun homeWeightTile(today:LocalDate):LinearLayout {
        val records=mutableListOf<HomeWeight>()
        ScaleHistory.read(this).forEach{entry->
            val date=entry.date?:return@forEach
            val value=entry.metrics["Weight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            if(date<=today)records.add(HomeWeight(value,date,TimelineClock.scale(entry.timestamp,date).time,"scale"))
        }
        val zone=ZoneId.systemDefault()
        data.logs().filter{it.kind=="weight"}.forEach{entry->
            val date=runCatching{LocalDate.parse(entry.date)}.getOrNull()?:return@forEach
            val value=entry.values["manualWeight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            if(date<=today)records.add(HomeWeight(value,date,TimelineClock.manual(entry.timestamp,date,zone).time,"manual"))
        }
        daysJson().keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}.filter{it<=today}.forEach{date->
            val value=synced(date,"weight")?.takeIf{it.isFinite() && it>0}?:return@forEach
            val writer=source(date,"weight")
            records.add(HomeWeight(value,date,null,"sync:$writer"))
        }
        // Daily synced weight has no event timestamp, so same-day timestamped local readings take priority.
        val sorted=records.sortedWith(compareByDescending<HomeWeight>{it.date}.thenByDescending{it.time!=null}.thenByDescending{it.time}.thenBy{it.sourceId})
        val originalWeightSample=demoSession && today==HomeTimelineReferenceFixture.day &&
            data.logs().none{it.kind=="weight" && it.date==today.toString() && HomeTimelineReferenceFixture.recordKind(it.id)!="weight"}
        val newest=if(originalWeightSample)sorted.firstOrNull{it.sourceId=="scale"}?:sorted.firstOrNull() else sorted.firstOrNull()
        val matching=if(newest==null)emptyList() else sorted.filter{it.sourceId==newest.sourceId}
        val yesterday=if(newest?.date==today)matching.firstOrNull{it.date==today.minusDays(1)} else null
        val previous=yesterday?:matching.dropWhile{it!=newest}.drop(1).firstOrNull()
        val comparisonLabel=if(yesterday!=null)"vs yesterday" else "vs last check-in"
        val points=matching.filter{it.date>=today.minusDays(6)}.distinctBy{it.date}.sortedBy{it.date}.map{it.date to it.value}
        val reading=if(newest==null)"—" else simpleValue(newest.value,"",1)
        val weightStreak=DashboardStreak.weight(today,records.map{it.date}.toHashSet())
        return homeMetricTile("Weight",reading,newest?.let{"kg"},"scaleReading",weightStreak,{
            if(newest!=null&&previous!=null){
                val delta=100.0*(newest.value-previous.value)/previous.value
                val prefix=when{delta>0.00001->"▲ ";delta<-.00001->"▼ ";else->""}
                val change=String.format(Locale.US,"%+.1f%%",delta)
                val text=android.text.SpannableString(prefix+change+" "+comparisonLabel).apply{
                    setSpan(android.text.style.ForegroundColorSpan(palette.accent),0,prefix.length+change.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                addView(homeUiText(text.toString(),9.5f,true).apply{this.text=text})
            }else addView(homeUiText(if(newest==null)"No saved measurement" else "First recorded weight",9.5f,true))
            if(points.size>=2)addView(HomeSparkline(points,today,digits=1),LinearLayout.LayoutParams(-1,homeRoom(23)).apply{topMargin=dp(3)})
        }){open("Measure")}
    }

    // S24 flow-specific geometry; the root owns brand header, background and navigation.
    private val s24Violet get()=if(FitTrackTheme.isDark(this))android.graphics.Color.rgb(190,174,238) else android.graphics.Color.rgb(105,87,155)
    private fun s24Text(t:String,size:Float,muted:Boolean=false,bold:Boolean=false,serif:Boolean=false)=uiText(t,size,muted,bold).apply{
        includeFontPadding=false;setPadding(0,0,0,0)
        if(serif)typeface=FitTrackUi.editorial(this@MainActivity) else if(size<=18f)typeface=android.graphics.Typeface.create("sans-serif",if(bold)android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }
    private fun s24Span(referencePixels:Int):Int =
        Math.round(resources.displayMetrics.widthPixels*referencePixels/1080f).coerceAtLeast(0)
    private fun s24Place(parent:LinearLayout,view:View,topPx:Int=0,insetPx:Int=0,minPx:Int=0){
        if(minPx>0)view.minimumHeight=maxOf(view.minimumHeight,s24Span(minPx))
        parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply{
            topMargin=s24Span(topPx);marginStart=Math.round(resources.displayMetrics.widthPixels*insetPx/1080f);marginEnd=marginStart
        })
    }
    private fun s24Surface(radius:Int,top:Int,bottom:Int=top,stroke:Int=0xff343b45.toInt()):android.graphics.drawable.Drawable {
        if(!FitTrackTheme.isDark(this))return FitTrackUi.round(this,palette.surface,radius,palette.divider)
        return android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,intArrayOf(top,bottom)).apply{
            cornerRadius=dp(radius).toFloat();setStroke(s24Span(2).coerceAtLeast(1),stroke)
        }
    }
    private fun s24Card(pad:Int=12,radius:Int=12,solid:Boolean=false)=col().apply{
        background=if(!FitTrackTheme.isDark(this@MainActivity))FitTrackTheme.card(palette,radius.toFloat(),resources.displayMetrics.density) else if(solid)s24Surface(radius,0xff161c25.toInt()) else when(screen){
            "Log Water","Log Workout"->s24Surface(radius,0xff0d1115.toInt(),0xff090c0f.toInt(),0xff2a3036.toInt())
            "Sleep"->s24Surface(radius,0xff101319.toInt(),0xff0a0c11.toInt(),0xff30353c.toInt())
            "Trends & History"->s24Surface(radius,0xff171a20.toInt(),0xff0b0e13.toInt(),0xff30343e.toInt())
            "Log Manual weight"->s24Surface(radius,0xff14171d.toInt(),0xff0d1015.toInt(),0xff303640.toInt())
            else->s24Surface(radius,0xff11151b.toInt(),0xff090c11.toInt(),0xff292f38.toInt())
        }
        setPadding(dp(pad),dp(pad),dp(pad),dp(pad))
    }
    private fun s24Back(){if(back.isNotEmpty()){screen=back.removeLast();render(true)}else open("Home",true)}
    private fun s24PageTitle(title:String,subtitle:String?=null,backIcon:Boolean=true,serif:Boolean=true,size:Float=29f,extra:View?=null,top:Int=4){
        val titleLine=row()
        if(backIcon)titleLine.addView(FitTrackUi.iconButton(this,"back","Back"){s24Back()},LinearLayout.LayoutParams(dp(29),dp(36)))
        val textBox=col().apply{
            if(!backIcon)setPadding(dp(7),0,0,0)
            addView(s24Text(title,size,bold=!serif,serif=serif))
            subtitle?.let{addView(s24Text(it,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})}
        }
        titleLine.addView(textBox,LinearLayout.LayoutParams(0,-2,1f))
        extra?.let{titleLine.addView(it,LinearLayout.LayoutParams(-2,-2))}
        add(content,titleLine,top)
    }
    private fun s24ShortDate(date:LocalDate,time:java.time.LocalTime?=null):String{
        val d=displayDate(date,if(date.year==Demo.today(this@MainActivity).year)"d MMM" else "d MMM uuuu")
        return d+(time?.let{" · "+displayTime(it)}?:"")
    }
    private fun s24Action(text:String,desc:String=text,icon:String?=null,filled:Boolean=false,chevron:Boolean=false,compact:Boolean=false,run:()->Unit):LinearLayout=row().apply{
        minimumHeight=s24Span(if(compact)100 else if(filled)158 else 106);setPadding(dp(10),dp(6),dp(10),dp(6))
        background=if(FitTrackTheme.isDark(this@MainActivity)){
            val colors=when{
                filled->intArrayOf(0xffb5e6fe.toInt(),0xff8ed0f4.toInt())
                icon=="workout"->intArrayOf(0xff303047.toInt(),0xff262634.toInt())
                else->intArrayOf(0xff1d222b.toInt(),0xff171c24.toInt())
            }
            val surface=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,colors).apply{
                cornerRadius=dp(if(filled&&!compact)28 else 12).toFloat()
                if(!filled)setStroke(s24Span(2),0xff545c6c.toInt())
            }
            android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),surface,null)
        }else FitTrackUi.ripple(this@MainActivity,if(filled)palette.accent else palette.elevated,if(filled&&!compact)28 else 12,if(filled)null else palette.divider)
        val tint=if(filled)palette.background else palette.text
        gravity=Gravity.CENTER
        if(chevron&&filled)addView(View(this@MainActivity),LinearLayout.LayoutParams(dp(24),dp(24)))
        val centered=row().apply{gravity=if(chevron&&!filled)Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER}
        if(icon!=null)centered.addView(if(icon=="workout")S24MeasureGlyph(this@MainActivity,"dumbbell",s24Violet) else if(icon=="measure")S24MeasureGlyph(this@MainActivity,"scale",tint) else smallIcon(icon,tint,25),LinearLayout.LayoutParams(dp(28),dp(28)).apply{marginEnd=dp(8)})
        centered.addView(s24Text(text,if(filled&&!compact)18f else 15f,bold=true).apply{setTextColor(tint);gravity=Gravity.CENTER})
        addView(centered,if(chevron)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-2,-2))
        if(chevron)addView(if(filled)S24MeasureGlyph(this@MainActivity,"arrow",tint) else smallIcon("chevron",tint,18),LinearLayout.LayoutParams(dp(24),dp(24)))
        contentDescription=desc;isFocusable=true;isClickable=true;setOnClickListener{run()}
    }
    private fun s24FooterText(t:String,size:Float,muted:Boolean=false,bold:Boolean=false)=s24Text(t,size,muted,bold).apply{
        typeface=FitTrackUi.overlaySans(this@MainActivity,bold)
        if(FitTrackTheme.isDark(this@MainActivity))setTextColor(if(muted)0xffabb6c7.toInt() else 0xfff5f7ff.toInt())
    }
    private fun s24Line(parent:LinearLayout){parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)))}
    private fun s24RecordRow(parent:LinearLayout,icon:String,left:String,right:String,desc:String="$left, $right",tile:Boolean=false,plain:Boolean=false,highlight:Boolean=false,rowPx:Int=if(tile)66 else 74,rightBold:Boolean=true,rightScale:Float=1f,onClick:(()->Unit)?=null){
        val cfg=resources.configuration
        val accessible=cfg.fontScale>1.15f || (getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        val longRight=right.length>20 || accessible
        val line=row().apply{
            minimumHeight=maxOf(s24Span(rowPx),dp(if(accessible)48 else if(onClick!=null)36 else 34));setPadding(dp(if(plain)0 else if(tile&&icon in listOf("water","workout"))7 else 5),dp(2),dp(if(plain)0 else 5),dp(2))
            if(tile)background=if(highlight)s24Surface(9,0xff242b34.toInt(),0xff1b2128.toInt(),0xff2c333d.toInt())
                else s24Surface(9,0xff15191f.toInt(),0xff0b0e13.toInt(),0xff232a33.toInt())
        }
        if(!plain)line.addView(if(icon=="workout")S24MeasureGlyph(this@MainActivity,"dumbbell",s24Violet) else smallIcon(icon,if(icon=="water")palette.accent else palette.secondaryText,16),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(if(tile&&icon in listOf("water","workout"))14 else 7)})
        line.addView(if(plain)s24FooterText(left,12.4f,true) else s24Text(left,13.2f),LinearLayout.LayoutParams(0,-2,1f))
        line.addView((if(plain)s24FooterText(right,12.4f,bold=rightBold) else s24Text(right,if(rightBold)14f else 13.2f,bold=rightBold)).apply{gravity=Gravity.END;textScaleX=rightScale},LinearLayout.LayoutParams(if(longRight)0 else -2,-2,if(longRight)1.25f else 0f).apply{marginStart=dp(5)})
        if(onClick!=null){
            if(!plain)line.addView(smallIcon("chevron",palette.secondaryText,14),LinearLayout.LayoutParams(dp(18),dp(18)).apply{marginStart=dp(4)})
            line.isFocusable=true;line.isClickable=true;line.contentDescription=desc;line.setOnClickListener{onClick()}
        }
        parent.addView(line,LinearLayout.LayoutParams(-1,-2).apply{if(tile)topMargin=dp(2)})
    }
    private fun s24Section(parent:LinearLayout,title:String,actionLabel:String?=null,actionDesc:String?=null,click:(()->Unit)?=null){
        val r=row()
        r.addView(s24Text(title,14f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        if(actionLabel!=null&&click!=null)r.addView(row().apply{
            minimumHeight=s24Span(61);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(5),0,0,0)
            if(actionLabel=="Edit")addView(smallIcon("edit",s24Violet,17),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(3)})
            addView(s24Text(actionLabel,12f,bold=true).apply{setTextColor(s24Violet)})
            contentDescription=actionDesc?:actionLabel;isClickable=true;isFocusable=true;setOnClickListener{click()}
        })
        parent.addView(r)
    }
    private fun s24MetricIcon(metric:String,color:Int):View=if(metric=="Weight")smallIcon("measure",color,22)
        else S24MetricIcon(this,metric,color)
    private fun s24MetricTitle(metric:String,forMeasure:Boolean=false)=when(metric){
        "Body fat"->if(forMeasure)"Fat" else "Body fat"
        "Body water"->"Water"
        else->metric
    }
    private fun s24DeltaColor(c:SavedComparison?):Int{
        val comparison=c?:return palette.accent
        val prior=comparison.previous?.metrics?.get(comparison.key)?:return palette.accent
        val age=getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("age",0)
        return trendDeltaColor(BodyTrendMetric.fromKey(comparison.key),comparison.value,prior,age)
    }
    /** Blue chips show observed changes without a supported health judgement. */
    private fun s24ChangeChip(delta:String,color:Int,size:Float=11.5f):TextView=s24Text(delta,size,bold=true).apply{
        setTextColor(color);gravity=Gravity.CENTER
        contentDescription=bodyTrendSpokenChange(delta)
        background=if(FitTrackTheme.isDark(this@MainActivity))when(color){
            palette.success->s24Surface(14,0xff1f3d34.toInt(),0xff19362d.toInt(),0xff36594a.toInt())
            palette.missed->s24Surface(14,0xff40292e.toInt(),0xff332025.toInt(),0xff74434b.toInt())
            else->s24Surface(14,0xff253744.toInt(),0xff1b2c39.toInt(),0xff41596b.toInt())
        }else{
            val fill=when(color){palette.success->0xffe6f5eb.toInt();palette.missed->0xfffbe9eb.toInt();else->0xffe7f2fa.toInt()}
            FitTrackUi.round(this@MainActivity,fill,14,color)
        }
        setPadding(dp(6),dp(3),dp(6),dp(3))
    }
    private fun s24ReferenceValue(metric:String,value:Double)=if(demoSession)MeasureReferenceFixture.value(metric,value) else measurementValue(metric,value)
    private fun s24ReferenceChange(metric:String,latest:Double,previous:Double)=if(demoSession)MeasureReferenceFixture.change(metric,latest,previous) else measurementChange(metric,latest,previous)
    private fun s24SavedValue(c:SavedComparison)=if(demoSession)MeasureReferenceFixture.value(c.key,c.value) else c.display(c.value)
    private fun s24SavedChange(c:SavedComparison):String?{
        val previous=c.previous?.metrics?.get(c.key)?:return null
        if(!previous.isFinite()||!c.value.isFinite()||kotlin.math.abs(c.value-previous)<1e-9)return null
        return if(demoSession)MeasureReferenceFixture.change(c.key,c.value,previous) else c.change()
    }
    private fun s24ReferenceDay(d:LocalDate,full:Boolean=false):String{
        if(!demoSession)return if(full)dateLabel(d) else s24ShortDate(d)
        val pattern=if(full)"EEE, MMM d, uuuu" else if(d==MeasureReferenceFixture.activityDate)"'Today,' MMM d" else "EEE, MMM d"
        return displayDate(d,pattern)
    }
    private fun s24MetricCard(metric:String,c:SavedComparison?,forMeasure:Boolean,selected:Boolean=false,small:Boolean=false,onClick:()->Unit):LinearLayout{
        val accent=if(metric in listOf("BMI","Body water","Weight"))palette.accent else s24Violet
        val title=s24MetricTitle(metric,forMeasure)
        return s24Card(if(forMeasure)11 else if(small)7 else 7,12).apply{
            minimumHeight=s24Span(if(forMeasure)236 else if(small)210 else 218)
            if(selected)background=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,intArrayOf(0xff263743.toInt(),0xff0e141d.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(s24Span(4).coerceAtLeast(2),0xff9bdcfd.toInt())} else FitTrackUi.round(this@MainActivity,palette.elevated,12,palette.accent)
            if(forMeasure&&FitTrackTheme.isDark(this@MainActivity)){
                background=S24MetricCornerDrawable(dp(12).toFloat(),dp(1).toFloat(),palette.divider,
                    if(metric in listOf("BMI","Body water"))0xff24404e.toInt() else 0xff3a344a.toInt())
            }
            val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f
            if(!forMeasure&&compact)setPadding(dp(14),dp(7),dp(7),dp(7))
            if(forMeasure){
                val r=row().apply{gravity=Gravity.TOP}
                val icon=FrameLayout(this@MainActivity).apply{
                    background=if(FitTrackTheme.isDark(this@MainActivity))FitTrackUi.round(this@MainActivity,if(metric in listOf("BMI","Body water"))0xff243641.toInt() else 0xff332e42.toInt(),10) else FitTrackUi.round(this@MainActivity,palette.elevated,10)
                    addView(s24MetricIcon(metric,accent),FrameLayout.LayoutParams(dp(25),dp(25),Gravity.CENTER))
                }
                r.addView(icon,LinearLayout.LayoutParams(dp(35),dp(35)).apply{marginEnd=dp(if(compact)11 else 8)})
                val values=col()
                values.addView(s24Text(title,15f,true,bold=false))
                val rendered=c?.let(::s24SavedValue)?:"—"
                val numberPart=rendered.substringBefore(' ')
                val unit=rendered.substringAfter(' ',"")
                val valueLine=row().apply{gravity=Gravity.BOTTOM}
                valueLine.addView(s24Text(numberPart,27f,bold=true))
                if(unit.isNotEmpty())valueLine.addView(s24Text(unit,17f,true).apply{setPadding(dp(3),0,0,dp(2))})
                values.addView(valueLine)
                val change=c?.let(::s24SavedChange)
                if(change!=null)values.addView(s24ChangeChip(change,s24DeltaColor(c),12f),LinearLayout.LayoutParams(-2,-2))
                else if(c==null)values.addView(s24Text("Not recorded",12f,true))
                r.addView(values,LinearLayout.LayoutParams(0,-2,1f));addView(r)
            }else{
                val titleRow=row()
                titleRow.addView(s24MetricIcon(metric,palette.secondaryText),LinearLayout.LayoutParams(dp(18),dp(18)).apply{marginEnd=dp(5)})
                titleRow.addView(s24Text(title,if(small)12.5f else 15f,true).apply{if(compact)textScaleX=.95f},LinearLayout.LayoutParams(0,-2,1f))
                titleRow.addView(smallIcon("chevron",palette.secondaryText,12),LinearLayout.LayoutParams(dp(13),dp(18)))
                addView(titleRow)
                addView(s24Text(c?.let(::s24SavedValue)?:"—",if(small)21f else 25f,bold=true).apply{if(compact)textScaleX=.92f})
                val change=c?.let(::s24SavedChange)
                if(change!=null){
                    val previous=c.previous?.metrics?.get(metric)
                    val relative=if(previous!=null&&previous>0&&c.delta!=null)
                        " ("+String.format(Locale.US,"%+.1f%%",100.0*c.delta!!/previous)+")" else ""
                    addView(s24ChangeChip(change+relative,s24DeltaColor(c),if(small)11f else 12.5f),LinearLayout.LayoutParams(-2,-2))
                }else if(c==null)addView(s24Text("Not recorded",12f,true))
            }
            contentDescription=(if(metric=="Weight")"Scale weight" else metric)+", "+(c?.let(::s24SavedValue)?:"not recorded")+(c?.let(::s24SavedChange)?.let{", "+bodyTrendSpokenChange(it)}?:"")
            isSelected=selected;isFocusable=true;isClickable=true;setOnClickListener{onClick()}
        }
    }
    private fun s24Comparison(records:List<ScaleEntry>,metric:String)=
        compareSaved(records,metric,getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble())
    private fun measure() {
        val realRecords=ScaleHistory.read(this)
        val active=inlineMeasureActive
        val savedRecords=if(demoSession)MeasureReferenceFixture.scale(realRecords,false) else realRecords
        val records=if(active)listOfNotNull(inlineMeasureEntry) else savedRecords
        val ready=row().apply{
            background=FitTrackUi.round(this@MainActivity,palette.surface,24,palette.success)
            setPadding(dp(10),dp(6),dp(11),dp(6));minimumHeight=dp(30)
            addView(View(this@MainActivity).apply{background=FitTrackUi.round(this@MainActivity,palette.success,8)},LinearLayout.LayoutParams(dp(8),dp(8)).apply{marginEnd=dp(8)})
            addView(s24Text("Ready",13f,bold=true));contentDescription=if(demoSession)"Ready for sample preview, Bluetooth off" else "Ready to start measurement; no live reading"
        }
        s24PageTitle("Measure",backIcon=false,serif=false,size=30f,extra=if(active)null else ready,top=28)
        val c=s24Comparison(records,"Weight")
        val pounds=data.get("weight_display")=="lb"
        val hero=FrameLayout(this).apply{clipChildren=false;clipToPadding=false}
        hero.addView(S24SavedWeightArc(this,palette,c!=null),FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            val status=inlineMeasureLabel
            if(status.isNotBlank())addView(s24Text(status,15.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
            val valueRow=row().apply{gravity=Gravity.CENTER}
            val value=c?.value?.let{if(pounds)it*2.20462262 else it}?:if(active)0.0 else null
            val valueText=value?.let{number(it,if(kotlin.math.abs(it*10-kotlin.math.round(it*10))<1e-7)1 else 2)}?:"—"
            valueRow.addView(s24Text(valueText,if(resources.configuration.fontScale>1.15f)42f else if(valueText.length>5)60f else 78f,bold=true).apply{
                fontFeatureSettings="'lnum' 1";textScaleX=if(resources.configuration.fontScale<=1.12f).885f else .92f
            })
            if(value!=null)valueRow.addView(s24Text(if(pounds)"lb" else "kg",25f,true).apply{setPadding(dp(4),dp(24),0,0)})
            addView(valueRow,LinearLayout.LayoutParams(-1,-2).apply{if(resources.configuration.fontScale<=1.12f)bottomMargin=-s24Span(22)})
            val delta=if(active)null else if(pounds&&c?.delta!=null&&c.delta!=0.0)(if(c.delta!!>0)"↑ +" else "↓ −")+number(kotlin.math.abs(c.delta!!)*2.20462262,2)+" lb" else c?.let(::s24SavedChange)
            if(delta!=null)addView(s24Text(delta,20f,bold=true).apply{gravity=Gravity.CENTER;setTextColor(c?.let{v->v.previous?.metrics?.get(v.key)?.let{prior->measureDeltaColor(BodyTrendMetric.WEIGHT,v.value,prior,getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("age",0))}}?:palette.secondaryText);setPadding(0,dp(3),0,0)},LinearLayout.LayoutParams(-1,-2))
            val date=if(active)null else c?.latest?.let{entry->measurementTrendPoints(listOf(entry),emptyList(),"Weight").lastOrNull()}
            val detail=if(active)inlineMeasureMessage else if(date==null)"No saved measurements" else "Last saved "+if(demoSession)displayDate(date.date,"d MMM")+" • "+date.time?.let{displayTime(it)}.orEmpty() else s24ShortDate(date.date,date.time)
            if(detail.isNotBlank())addView(s24Text(detail,14f,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(if(resources.configuration.fontScale<=1.12f)7 else 5),0,0)},LinearLayout.LayoutParams(-1,-2))
            contentDescription=(if(active)status+(if(c==null)" · Temporary placeholder" else " · Live weight") else "Saved measurement")+" · "+
                (value?.let{number(it,2)+" "+if(pounds)"lb" else "kg"}?:"No saved measurements")+
                (delta?.let{" · $it"}?:"")+(date?.let{" · "+it.dateText}?:"")+
                (if(active&&detail.isNotBlank())" · "+detail else "")
        }
        val largeFont=resources.configuration.fontScale>1.15f
        hero.addView(center,FrameLayout.LayoutParams(-1,-2,if(largeFont)Gravity.CENTER else Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply{
            if(!largeFont)topMargin=s24Span(if(inlineMeasureLabel.isBlank())155 else 123)
        })
        content.addView(hero,LinearLayout.LayoutParams(-1,s24Span(if(largeFont)710 else 588)).apply{topMargin=s24Span(11)})
        // Three equally sized commands in a single row, immediately beneath the hero.
        // Labels wrap inside buttons instead of forcing a second action row.
        val actions=row().apply{gravity=Gravity.TOP}
        fun measureCommand(text:String,desc:String,icon:String,filled:Boolean=false,click:()->Unit)=col().apply{
            gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL;minimumHeight=dp(76)
            setPadding(dp(4),dp(9),dp(4),dp(9))
            val tint=if(filled)palette.background else s24Violet
            background=if(FitTrackTheme.isDark(this@MainActivity)&&filled){
                val gradient=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xffb5e6fe.toInt(),0xff8ed0f4.toInt())).apply{cornerRadius=dp(14).toFloat()}
                android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),gradient,null)
            }else FitTrackUi.ripple(this@MainActivity,if(filled)palette.accent else palette.elevated,14,if(filled)null else palette.divider)
            addView(if(icon=="measure")S24MeasureGlyph(this@MainActivity,"scale",tint) else smallIcon(icon,tint,23),
                LinearLayout.LayoutParams(dp(27),dp(27)))
            addView(s24Text(text,13f,bold=true).apply{setTextColor(tint);gravity=Gravity.CENTER},
                LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            contentDescription=desc;isFocusable=true;isClickable=true;setOnClickListener{click()}
        }
        actions.addView(measureCommand("Manual entry","Add manual weight","edit"){if(inlineMeasureActive)cancelInlineMeasure();day=Demo.today(this@MainActivity);logDialog("weight")},LinearLayout.LayoutParams(0,-1,1f))
        actions.addView(measureCommand("Trends & history","Trends & History","trend"){if(inlineMeasureActive)cancelInlineMeasure();measurementMetric="Weight";measurementDays=7;measurementHistoryLimit=4;open("Trends & History")},LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=dp(7)})
        actions.addView(measureCommand(if(active)"Cancel" else "Measure",if(active)"Cancel measurement" else "Start measurement","measure",true){if(inlineMeasureActive)cancelInlineMeasure() else startInlineMeasure()},LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=dp(7)})
        s24Place(content,actions,topPx=25,insetPx=16)
        measureCompositionGrid(records,c?.latest,connecting=active&&inlineMeasureEntry==null,live=active,muscleValuesAreMass=!active&&demoSession)
    }

    /** Render numeric measurement and unit together; preserve readable wrap at extreme width. */
    private fun measureValueWithUnit(value:String,unit:String,numberSize:Float,unitSize:Float):TextView{
        val unitTypeface=Typeface.create("sans-serif",Typeface.NORMAL)
        val unitColor=palette.secondaryText
        return object:TextView(this){
            private var lastWidthSpec=-1
            private var lastWidthMode=-1
            private fun formatted(numberSp:Float,unitSp:Float):android.text.SpannableString{
                val start=value.length+1
                return android.text.SpannableString("$value $unit").apply{
                    setSpan(android.text.style.RelativeSizeSpan(unitSp/numberSp),start,length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(android.text.style.ForegroundColorSpan(unitColor),start,length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(object:android.text.style.MetricAffectingSpan(){
                        override fun updateDrawState(tp:android.text.TextPaint){tp.typeface=unitTypeface}
                        override fun updateMeasureState(tp:android.text.TextPaint){tp.typeface=unitTypeface}
                    },start,length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                val mode=View.MeasureSpec.getMode(widthMeasureSpec)
                val width=View.MeasureSpec.getSize(widthMeasureSpec)-paddingLeft-paddingRight
                if(width!=lastWidthSpec||mode!=lastWidthMode){
                    lastWidthSpec=width;lastWidthMode=mode
                    var valueSp=numberSize
                    var suffixSp=unitSize
                    fun needed():Float{
                        val probe=android.text.TextPaint(paint).apply{
                            textSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,valueSp,resources.displayMetrics)
                        }
                        return android.text.Layout.getDesiredWidth(formatted(valueSp,suffixSp),probe)
                    }
                    if(mode!=View.MeasureSpec.UNSPECIFIED&&width>0){
                        while(needed()>width&&valueSp>16f)valueSp=(valueSp-.5f).coerceAtLeast(16f)
                        while(needed()>width&&suffixSp>12f)suffixSp=(suffixSp-.5f).coerceAtLeast(12f)
                        while(needed()>width&&valueSp>14f)valueSp=(valueSp-.5f).coerceAtLeast(14f)
                        maxLines=if(needed()<=width)1 else Int.MAX_VALUE
                    }else maxLines=Int.MAX_VALUE
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,valueSp)
                    text=formatted(valueSp,suffixSp)
                }
                super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            }
        }.apply{
            setTextColor(palette.text);typeface=FitTrackUi.sans(this@MainActivity,true)
            fontFeatureSettings="tnum";includeFontPadding=false;setLineSpacing(0f,1.08f)
            setPadding(0,0,0,0);setHorizontallyScrolling(false)
            text="$value $unit"
        }
    }

    private data class MeasureGridItem(
        val title:String,val icon:String,val value:String?,val unit:String="",val note:String?=null,
        val comparison:SavedComparison?=null,val record:ScaleEntry?=null,val screeningStatus:String?=null,
        val numeric:Double?=null,val numericChange:Pair<Double,Double>?=null
    )

    private var measureInfoSelection="Weight"

    private fun measureCompositionGrid(records:List<ScaleEntry>,weightRecord:ScaleEntry?,connecting:Boolean=false,live:Boolean=false,muscleValuesAreMass:Boolean=demoSession){
        val age=getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("age",0)
        val adult=age>=20
        val height=getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("height",0).toDouble()
        // The real Measure screen is the current observation, not a collage of
        // older values. Historical metrics remain available in Trends & history.
        val currentOnly=!demoSession
        fun field(title:String,key:String,icon:String=key):MeasureGridItem{
            val c=s24Comparison(records,key)?.takeIf{!currentOnly||it.latest==weightRecord}
            val unit=measurementUnit(key)
            val rendered=c?.let{if(!live&&demoSession)s24SavedValue(it) else measurementValue(key,it.value)}
            return MeasureGridItem(title,icon,rendered?.let{if(unit.isNotEmpty())it.removeSuffix(" "+unit) else it},unit,
                comparison=if(live)null else c,record=c?.latest,screeningStatus=if(key=="BMI")adultBmiScreeningLabel(c?.value,age) else null,
                numeric=c?.value,numericChange=if(live)null else c?.let{v->v.previous?.metrics?.get(v.key)?.let{v.value to it}})
        }
        // Do not calculate anything from a previous load after a new weight-only
        // reading. Demo fixtures remain isolated and unchanged.
        val derivedAll=records.sortedByDescending{it.timestamp}.distinctBy{it.timestamp}
            .map{it to deriveMeasureComposition(it,adult,muscleValuesAreMass)}
        val derived=derivedAll.filter{!currentOnly||it.first==weightRecord}
        fun estimate(title:String,icon:String,unit:String,detail:String,take:(MeasureCompositionData)->Double?):MeasureGridItem{
            val pair=derived.firstOrNull{take(it.second)!=null}
            val value=pair?.let{take(it.second)}
            val previous=pair?.let{p->derivedAll.firstOrNull{it.first.timestamp<p.first.timestamp&&take(it.second)!=null}}?.let{take(it.second)}
            return MeasureGridItem(title,icon,value?.let{number(it,1)},unit,detail,record=pair?.first,numeric=value,
                numericChange=if(!live&&value!=null&&previous!=null)value to previous else null)
        }
        fun category(title:String,take:(MeasureCompositionData)->String?):MeasureGridItem{
            val pair=derived.firstOrNull{take(it.second)!=null}
            val value=pair?.let{take(it.second)}
            val prior=pair?.let{p->derivedAll.firstOrNull{it.first.timestamp<p.first.timestamp&&take(it.second)!=null}}?.let{take(it.second)}
            val metric=BodyTrendMetric.fromKey(title)
            val now=value?.let{metric.categories.indexOf(it).takeIf{n->n>=0}?.toDouble()}
            val before=prior?.let{metric.categories.indexOf(it).takeIf{n->n>=0}?.toDouble()}
            return MeasureGridItem(title,"BMI",value,note="Adult BMI category, not a diagnosis",record=pair?.first,numeric=now,
                numericChange=if(!live&&now!=null&&before!=null)now to before else null)
        }
        val muscleRate=if(muscleValuesAreMass)estimate("Muscle Rate","Muscle","%","Calculated from sample kg and weight"){it.muscleRate}
            else field("Muscle Rate","Muscle","Muscle")
        val muscleMass=estimate("Muscle Mass","Muscle","kg",if(muscleValuesAreMass)"Sample muscle mass" else "Calculated: weight × muscle rate"){it.muscleMass}
        val bmiReference="Estimated using BMI 22 reference"
        val items=listOf(
            field("Weight","Weight"),field("BMI","BMI"),field("BFR","Body fat"),
            field("Body Water","Body water"),field("Bone Mass","Bone mass"),field("BMR","BMR"),
            field("Protein Rate","Protein"),field("Physical Age","Body age"),field("Visceral Fat Index","Visceral fat index"),
            field("Subcutaneous Fat","Subcutaneous fat"),
            estimate("Fat Mass","Body fat","kg","Calculated: weight × BFR"){it.fatMass},
            estimate("Protein Mass","Protein","kg","Calculated: weight × protein rate"){it.proteinMass},
            category("Obesity Level"){it.obesityLevel},category("Body Type"){it.bodyType},
            estimate("Obesity Index","BMI","%","Compared with BMI 22 reference"){it.obesityIndex},
            muscleRate,muscleMass,
            estimate("Standard Weight","Weight","kg",bmiReference){it.standardWeight},
            estimate("Weight Control","Weight","kg","Reference weight minus recorded weight"){it.weightControl},
            estimate("Lean Body Mass","Muscle","kg","Calculated: weight minus fat mass"){it.leanBodyMass}
        )
        fun explain(item:MeasureGridItem):MeasureMetricInfo.Reading=MeasureMetricInfo.describe(
            BodyTrendMetric.fromKey(item.title),item.numeric,item.record?.let{validScaleMetric(it,"BMI")},
            age,height,!connecting&&item.value!=null)
        fun statusTint(s:MeasureMetricInfo.Status)=when(s){
            MeasureMetricInfo.Status.IN_RANGE->palette.success
            MeasureMetricInfo.Status.CAUTION->if(FitTrackTheme.isDark(this))0xffffcf70.toInt() else 0xff865b00.toInt()
            MeasureMetricInfo.Status.OUTSIDE->palette.missed
            MeasureMetricInfo.Status.NEUTRAL->palette.secondaryText
        }
        fun statusGlyph(s:MeasureMetricInfo.Status)=when(s){
            MeasureMetricInfo.Status.CAUTION->"!"
            MeasureMetricInfo.Status.OUTSIDE->"▲"
            else->null
        }
        val infoPanel=s24Card(12,12)
        val metricTiles=mutableListOf<Pair<MeasureGridItem,LinearLayout>>()
        fun refreshSelection(){
            metricTiles.forEach{(item,tile)->
                val selected=item.title==measureInfoSelection
                tile.isSelected=selected
                val stroke=if(selected)palette.accent else palette.divider
                tile.background=if(FitTrackTheme.isDark(this))
                    S24MetricCornerDrawable(dp(12).toFloat(),dp(1).toFloat(),stroke,
                        if(item.icon in listOf("BMI","Body water","Weight"))0xff24404e.toInt() else 0xff3a344a.toInt())
                    else FitTrackUi.round(this,palette.surface,12,stroke)
            }
        }
        fun showInfo(item:MeasureGridItem,scrollToPanel:Boolean=false){
            measureInfoSelection=item.title
            refreshSelection()
            val info=explain(item)
            infoPanel.removeAllViews()
            fun line(value:String,size:Float=13f,muted:Boolean=true,bold:Boolean=false){
                infoPanel.addView(s24Text(value,size,muted,bold),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            }
            fun bullets(value:String,muted:Boolean){
                // Break long descriptions at sentence and paragraph boundaries,
                // without splitting decimal quantities or changing their meaning.
                value.split(Regex("\\n|(?<=\\.)\\s+(?=[A-Z])")).map{it.trim()}.filter{it.isNotEmpty()}.forEach{part->
                    val bullet=row().apply{
                        gravity=Gravity.TOP
                        addView(s24Text("•",12.5f,muted),LinearLayout.LayoutParams(dp(13),-2))
                        addView(s24Text(part,12.5f,muted),LinearLayout.LayoutParams(0,-2,1f))
                    }
                    infoPanel.addView(bullet,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
                }
            }
            infoPanel.addView(s24Text("Body composition information",12f,true,true).apply{
                contentDescription="Body composition information · "+item.title
            })
            line(item.title,17f,false,true)
            val value=if(connecting||item.value==null)"Not recorded" else item.value+(if(item.unit.isNotEmpty())" "+item.unit else "")
            line(value,16f,false,true)
            val statusText=statusGlyph(info.status)?.let{"$it  "+info.label}?:info.label
            infoPanel.addView(s24Text(statusText,12.5f,false,true).apply{
                setTextColor(statusTint(info.status))
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            bullets(info.explanation,true)
            bullets(info.range,false)
            item.note?.let{bullets(it,true)}
            if(!connecting&&item.record!=null)line((if(live)"Live reading" else if(demoSession)"Demo sample" else "Saved reading")+" · "+FitTrackDisplayFormat.scaleTimestamp(this,item.record.timestamp),11.5f)
            // Keep the evidence reachable without exposing a long URL in the card.
            val sourceUrl=info.source.substringAfter(": https://","").takeIf{it.isNotBlank()}?.let{"https://"+it}
            if(sourceUrl!=null)infoPanel.addView(s24Text("Source ↗",11.5f,false).apply{
                setTextColor(palette.accent);gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(40)
                contentDescription="Reference source: "+info.source.substringBefore(": https://")
                isFocusable=true;isClickable=true
                setOnClickListener{
                    runCatching{startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(sourceUrl)))}
                        .onFailure{toast("Could not open reference source")}
                }
            },LinearLayout.LayoutParams(-1,-2))
            if(scrollToPanel)infoPanel.post{
                val scroll=content.parent as? ScrollView ?: return@post
                if(infoPanel.parent!==content)return@post
                val rect=android.graphics.Rect(0,0,infoPanel.width,infoPanel.height)
                content.offsetDescendantRectToMyCoords(infoPanel,rect)
                scroll.smoothScrollTo(0,rect.top)
                infoPanel.announceForAccessibility(item.title+" information. "+info.label)
            }
        }
        s24Place(content,col().apply{
            addView(s24Text("Body composition",16f,bold=true))
            val caption=when{
                connecting->"Waiting for measurement · nothing saved"
                live->"Live reading • only available measurements shown"
                !demoSession&&weightRecord?.metrics?.keys==setOf("Weight")->"Weight saved · body composition unavailable"
                else->"Scale/profile estimates; calculated fields are labelled"
            }
            addView(s24Text(caption,12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            if(!connecting)addView(s24Text("Adult BMI (20+) is screening, not a diagnosis. Other scale ranges are unverified.",11.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        },topPx=26,insetPx=16)
        val cfg=resources.configuration
        // Three equal, compact phone tiles; reserve extra space for accessibility
        // text, using two columns on narrow or very large-font layouts.
        val columns=if(cfg.screenWidthDp<340||cfg.fontScale>1.5f)2 else 3
        val labelSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)12f else 13f
        val numberSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)20f else 22f
        val unitSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)12.5f else 13f
        var cardHeight=dp((74f*maxOf(1f,cfg.fontScale)+4f).toInt())
        val cardWidth=((resources.displayMetrics.widthPixels-content.paddingLeft-content.paddingRight-2*s24Span(16)-(columns-1)*dp(7))/columns).coerceAtLeast(dp(64))
        items.chunked(columns).forEach{group->
            val r=row().apply{gravity=Gravity.TOP}
            group.forEachIndexed{i,item->
                val current=item.value?.takeUnless{connecting}
                val unit=if(current==null)"" else item.unit
                val accent=if(item.icon in listOf("BMI","Body water","Weight"))palette.accent else s24Violet
                val metric=BodyTrendMetric.fromKey(item.title)
                val change=item.numericChange
                val delta=change?.let{bodyTrendChange(metric,it.first,it.second,demoSession)}
                    ?.replace(Regex("^(↑|↓)\\s*[+−-]\\s*")){it.groupValues[1]+" "}
                val info=explain(item)
                val stale=if(!live&&item.record!=null&&weightRecord!=null&&item.record!=weightRecord)FitTrackDisplayFormat.scaleTimestamp(this@MainActivity,item.record.timestamp) else null
                val tile=s24Card(7,12).apply{
                    // Icon belongs beside the metric name, as in Trends & history.
                    // Reserve a two-line heading and fit only long unbroken words
                    // to the real title width; keep accessibility font scaling.
                    val iconDp=if(cfg.screenWidthDp<365)16 else 18
                    val iconGap=if(cfg.screenWidthDp<365)3 else 4
                    val heading=row().apply{
                        gravity=Gravity.TOP
                        addView(s24MetricIcon(item.icon,accent).apply{
                            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },LinearLayout.LayoutParams(dp(iconDp),dp(iconDp)).apply{marginEnd=dp(iconGap)})
                        val headingText=if(item.title=="Subcutaneous Fat")"Subcutaneous\nFat" else item.title
                        addView(s24Text(headingText,labelSize,true,bold=true).apply{
                            minLines=2;gravity=Gravity.TOP
                            val available=(cardWidth-dp(7)*2-dp(iconDp)-dp(iconGap)).coerceAtLeast(dp(30))
                            val longest=headingText.split(Regex("\\s+")).maxOfOrNull{paint.measureText(it)}?:0f
                            if(cfg.fontScale<=1.15f&&longest>available){
                                // A little narrower type keeps Subcutaneous intact
                                // without a tiny font or stretching the entire card.
                                textScaleX=measureTitleWidthScale(longest,available.toFloat())
                            }
                            maxLines=Int.MAX_VALUE
                            setHorizontallyScrolling(false)
                        },LinearLayout.LayoutParams(0,-2,1f))
                    }
                    addView(heading,LinearLayout.LayoutParams(-1,-2))
                    // Missing readings remain absent (and announced via the
                    // card description); no decorative dash or placeholder.
                    if(current!=null){
                        val valueView=if(unit.isNotEmpty())measureValueWithUnit(current,unit,numberSize,unitSize)
                            else s24Text(current,if(current.length>7)labelSize+1 else numberSize,bold=true)
                        addView(valueView,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
                    }
                    // One compact row only when a real delta or supported alert
                    // exists. The entire card opens its details; no standalone i.
                    val glyph=statusGlyph(info.status).takeIf{current!=null}
                    if(delta!=null&&change!=null||glyph!=null){
                        val details=row().apply{
                            gravity=Gravity.CENTER_VERTICAL
                            if(delta!=null&&change!=null)addView(s24Text(delta,10.5f,false,bold=true).apply{
                                setTextColor(measureDeltaColor(metric,change.first,change.second,age))
                            },LinearLayout.LayoutParams(0,-2,1f))
                            else addView(View(this@MainActivity),LinearLayout.LayoutParams(0,1,1f))
                            glyph?.let{mark->
                                addView(s24Text(mark,14f,false,true).apply{
                                    gravity=Gravity.CENTER;setTextColor(statusTint(info.status))
                                    contentDescription=item.title+" status: "+info.label
                                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                },LinearLayout.LayoutParams(dp(16),dp(18)).apply{marginStart=dp(3)})
                            }
                        }
                        addView(details,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
                    }
                    val description=if(current==null)if(connecting)"waiting for reading" else "not recorded" else current+(if(unit.isNotEmpty())" $unit" else "")
                    contentDescription=item.title+", "+description+
                        (item.note?.takeIf{current!=null}?.let{", $it"}?:"")+
                        (item.screeningStatus?.takeIf{current!=null}?.let{", BMI screening: $it"}?:"")+
                        (delta?.let{", "+bodyTrendSpokenChange(it)}?:"")+(stale?.let{", Last saved $it"}?:"")+", Status: "+info.label
                    isClickable=true;isFocusable=true
                    setOnClickListener{showInfo(item,true)}
                }
                metricTiles+=item to tile
                // Measure every tile at its available width first. Use the
                // tallest natural content across the complete grid, rather than
                // clipping long numerical units or labels under font scaling.
                tile.measure(View.MeasureSpec.makeMeasureSpec(cardWidth,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                cardHeight=maxOf(cardHeight,tile.measuredHeight)
                r.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(7)})
            }
            repeat(columns-group.size){r.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{marginStart=dp(7)})}
            s24Place(content,r,topPx=12,insetPx=16)
        }
        metricTiles.forEach{(_,tile)->tile.layoutParams=tile.layoutParams.apply{this.height=cardHeight}}
        s24Place(content,infoPanel,topPx=18,insetPx=16)
        showInfo(items.firstOrNull{it.title==measureInfoSelection}?:items.first())
    }

    private var measurementMetric="Weight"
    private var measurementDays=7
    private var measurementHistoryLimit=4 // Kept for existing Measure card navigation.
    private var measurementCustomRange:Pair<LocalDate,LocalDate>?=null

    private fun selectMeasurementCustomRange(rangeEnd:LocalDate){
        val dateFormat=DateTimeFormatter.ofPattern("d MMM uuuu",Locale.US)
        val initial=measurementCustomRange?.takeIf{measurementDays==0}
            ?:(rangeEnd.minusDays((measurementDays.takeIf{it>0}?:7).toLong()-1) to rangeEnd)
        var start=initial.first
        var end=initial.second
        val body=col().apply{setPadding(dp(22),dp(8),dp(22),dp(5))}
        body.addView(s24Text("Choose the first and last dates to show in the graph.",13f,true))
        val startButton=s24Action(start.format(dateFormat),desc="Start date · "+start.format(dateFormat),chevron=true,compact=true){}.apply{minimumHeight=dp(48)}
        val endButton=s24Action(end.format(dateFormat),desc="End date · "+end.format(dateFormat),chevron=true,compact=true){}.apply{minimumHeight=dp(48)}
        val error=s24Text("",13f,true).apply{setTextColor(palette.missed)}
        add(body,s24Text("Start date",13f,true,bold=true),12)
        add(body,startButton,4)
        add(body,s24Text("End date",13f,true,bold=true),12)
        add(body,endButton,4);add(body,error,4)
        val popup=AlertDialog.Builder(this).setTitle("Custom date range").setView(body)
            .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create()
        fun refreshRange(){
            fun rename(target:LinearLayout,label:String,date:LocalDate){
                val dateText=date.format(dateFormat)
                target.contentDescription="$label · $dateText"
                (target.getChildAt(0) as? LinearLayout)?.getChildAt(0)?.let{(it as? TextView)?.text=dateText}
            }
            rename(startButton,"Start date",start);rename(endButton,"End date",end)
            val valid=!start.isAfter(end)
            error.text=if(valid)"" else "Start date must be on or before end date."
            popup.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled=valid
        }
        fun chooseDate(isStart:Boolean){
            val initialDate=if(isStart)start else end
            android.app.DatePickerDialog(this,{_,y,m,d->
                val selected=LocalDate.of(y,m+1,d)
                if(isStart)start=selected else end=selected
                refreshRange()
            },initialDate.year,initialDate.monthValue-1,initialDate.dayOfMonth).apply{setTitle(if(isStart)"Start date" else "End date")}.show()
        }
        startButton.setOnClickListener{chooseDate(true)}
        endButton.setOnClickListener{chooseDate(false)}
        popup.show();FitScreen.tint(this,popup);refreshRange()
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(!start.isAfter(end)){
                measurementCustomRange=start to end
                measurementDays=0
                popup.dismiss();render()
            }
        }
    }

    /** Shared graph/card semantic colors. Neutral blue is not a medical verdict. */
    private fun measureDeltaColor(metric:BodyTrendMetric,latest:Double,prior:Double,profileAge:Int):Int{
        val target=getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble()
        return when(measureDeltaTint(metric,latest,prior,profileAge,target)){
            MeasureDeltaTint.GREEN->palette.success
            MeasureDeltaTint.RED->palette.missed
            MeasureDeltaTint.NONE->palette.secondaryText
        }
    }

    private fun trendDeltaColor(metric:BodyTrendMetric,latest:Double,prior:Double,profileAge:Int):Int{
        val target=getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble()
        return when(bodyTrendTone(metric,latest,prior,profileAge,target)){
            BodyTrendTone.IMPROVEMENT->palette.success
            BodyTrendTone.SETBACK->palette.missed
            BodyTrendTone.NEUTRAL->palette.accent
        }
    }

    private fun measurementTrends(){
        s24PageTitle("Trends & history",serif=false,size=22f,top=15)
        val realRecords=ScaleHistory.read(this)
        val records=if(demoSession)MeasureReferenceFixture.scale(realRecords,true) else realRecords
        val manual=scenarioLogs("weight")
        val metric=BodyTrendMetric.fromKey(measurementMetric)
        val profileAge=getSharedPreferences("hb411_profile",MODE_PRIVATE).getInt("age",0)
        val adult=profileAge>=20
        val history=bodyTrendPoints(metric,records,manual,adult,demoSession)
        val rangeEnd=if(demoSession&&metric!=BodyTrendMetric.MANUAL_WEIGHT)MeasureReferenceFixture.scaleDate else Demo.today(this@MainActivity)
        val custom=measurementCustomRange.takeIf{measurementDays==0}
        val points=bodyTrendRange(history,rangeEnd,measurementDays,custom)
        val rangeDays=custom?.let{java.time.temporal.ChronoUnit.DAYS.between(it.first,it.second)+1}?:measurementDays.toLong()
        val periodText=if(custom!=null)"Custom dates" else "$measurementDays days"
        val ranges=listOf(7,30,90,365,0)
        val rail=row().apply{background=s24Surface(13,0xff14181e.toInt(),0xff10141a.toInt(),0xff373d46.toInt());setPadding(dp(2),dp(2),dp(2),dp(2))}
        listOf("7D","30D","90D","1Y","Custom").forEachIndexed{i,t->
            val on=ranges[i]==measurementDays
            rail.addView(s24Text(t,if(i==4)12.5f else 14f,bold=on).apply{
                gravity=Gravity.CENTER;minimumHeight=dp(32)
                setTextColor(if(on)palette.background else palette.secondaryText)
                if(on)background=FitTrackUi.round(this@MainActivity,palette.accent,12)
                contentDescription=if(i==4)"Custom date range" else "${ranges[i]} days"
                isSelected=on;isFocusable=true;isClickable=true
                setOnClickListener{if(i==4)selectMeasurementCustomRange(rangeEnd)else{measurementDays=ranges[i];render()}}
            },LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(2)})
        }
        s24Place(content,rail,topPx=16,insetPx=20)
        if(custom!=null){
            val fmt=DateTimeFormatter.ofPattern("d MMM uuuu",Locale.US)
            val rangeCaption=custom.first.format(fmt)+" – "+custom.second.format(fmt)
            s24Place(content,s24Text(rangeCaption,12.5f,true,bold=true).apply{
                gravity=Gravity.END;setTextColor(s24Violet);contentDescription="Custom range · $rangeCaption"
                isFocusable=true;isClickable=true;setOnClickListener{selectMeasurementCustomRange(rangeEnd)}
            },topPx=10,insetPx=20)
        }
        val source=if(metric==BodyTrendMetric.MANUAL_WEIGHT){
            if(demoSession)"Sample manual entries" else "Manual entries"
        }else if(demoSession)"Sample scale readings" else "Scale readings"
        val coverage="${points.map{it.date}.distinct().size} of $rangeDays"
        val chartCard=s24Card(10,12).apply{background=s24Surface(12,0xff13171c.toInt(),0xff0a0e13.toInt(),0xff282e36.toInt());setPadding(dp(14),dp(10),dp(10),dp(10))}
        val wideChartHeader=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
        val top=row().apply{gravity=Gravity.TOP;if(!wideChartHeader)orientation=LinearLayout.VERTICAL}
        val values=col()
        val metricHeader=row()
        metricHeader.addView(S24MeasureGlyph(this@MainActivity,"scale",palette.secondaryText),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(6)})
        metricHeader.addView(s24Text(metric.title,15f,true).apply{contentDescription="${metric.title} · $periodText"},LinearLayout.LayoutParams(0,-2,1f))
        metricHeader.addView(smallIcon("chevron",palette.secondaryText,12),LinearLayout.LayoutParams(dp(13),dp(18)).apply{marginStart=dp(4)})
        metricHeader.isClickable=true;metricHeader.isFocusable=true
        metricHeader.contentDescription="${metric.title} · $periodText · Select metric or source"
        metricHeader.setOnClickListener{
            val options=listOf(BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT)+BodyTrendMetric.cards.drop(1)
            AlertDialog.Builder(this).setTitle("Metric and source").setItems(options.map{it.title}.toTypedArray()){_,idx->
                measurementMetric=options[idx].title;render()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        values.addView(metricHeader)
        val latest=points.lastOrNull()
        val prior=if(demoSession&&metric==BodyTrendMetric.WEIGHT&&measurementDays==7)
            history.lastOrNull{it.date==rangeEnd.minusDays(7)}?:points.firstOrNull() else points.firstOrNull()
        val delta=if(points.size>1&&latest!=null&&prior!=null)bodyTrendChange(metric,latest.value,prior.value,demoSession) else null
        val headline=latest?.let{bodyTrendValue(metric,it.value,demoSession)}?:"—"
        val adjacentMetric=metric in listOf(BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT,BodyTrendMetric.BMI)
        // Long units and categorical values use a stacked summary instead of
        // squeezing the value or its chip against the coverage badge.
        val stackSummary=resources.configuration.fontScale>1.3f||resources.configuration.screenWidthDp<300||
            metric.isCategory||headline.length>11||(delta?.length?:0)>15
        val summary=row().apply{
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            if(stackSummary)orientation=LinearLayout.VERTICAL
        }
        val compactSummary=resources.configuration.fontScale>1.15f||resources.configuration.screenWidthDp<350||!adjacentMetric
        val wrapValue=adjacentMetric||stackSummary
        summary.addView(s24Text(headline,if(metric.isCategory)18f else if(compactSummary)25f else 30f,bold=true),
            LinearLayout.LayoutParams(if(wrapValue)-2 else 0,-2,if(wrapValue)0f else 1f).apply{if(!stackSummary)marginEnd=dp(6)})
        if(delta!=null&&latest!=null&&prior!=null){
            val color=trendDeltaColor(metric,latest.value,prior.value,profileAge)
            val caption=if(demoSession&&metric==BodyTrendMetric.WEIGHT&&measurementDays==7)"vs. 7 days ago" else "Range change"
            summary.addView(col().apply{
                addView(s24ChangeChip(delta,color,13.5f).apply{
                    contentDescription="Range change · "+bodyTrendSpokenChange(delta)
                },LinearLayout.LayoutParams(-2,-2))
                addView(s24Text(caption,11f,true).apply{gravity=Gravity.CENTER})
            },LinearLayout.LayoutParams(-2,-2).apply{if(stackSummary)topMargin=dp(5)})
        }
        values.addView(summary);top.addView(values,if(wideChartHeader)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
        val badge=row().apply{
            background=if(FitTrackTheme.isDark(this@MainActivity))s24Surface(10,0xff292836.toInt(),0xff21212c.toInt(),0xff615a78.toInt()) else FitTrackUi.round(this@MainActivity,palette.elevated,10,s24Violet)
            setPadding(dp(5),dp(5),dp(5),dp(5));gravity=Gravity.CENTER
            addView(S24MeasureGlyph(this@MainActivity,"checkring",s24Violet),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(5)})
            addView(col().apply{addView(s24Text(coverage,13f,bold=true));addView(s24Text("recorded days",10.5f,true))})
            contentDescription="$source · $coverage recorded days"
        }
        top.addView(badge,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(5);topMargin=dp(4);if(!wideChartHeader)gravity=Gravity.START})
        chartCard.addView(top)
        metric.detail?.let{chartCard.addView(s24Text(it,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})}
        if(delta?.contains(" pp")==true)chartCard.addView(s24Text("pp = percentage points",11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        if(points.isEmpty())chartCard.addView(s24Text("No recorded values in this range.",13f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(200)})
        else{
            val chart=MeasurementTrendChart(this,points,metric.title,palette,
                formatValue={v->bodyTrendValue(metric,v,demoSession)},categoryLabels=metric.categories){_ -> }
            chartCard.addView(chart,LinearLayout.LayoutParams(-1,s24Span(510)).apply{topMargin=s24Span(26);marginStart=-dp(6)})
            chartCard.addView(s24Text("Tap a chart point to view its recorded date, time and value.",11.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
        }
        s24Place(content,chartCard,topPx=22)
        s24Place(content,s24Text("Body metrics",16f,bold=true),topPx=22)
        val cfg=resources.configuration
        val columns=if(cfg.screenWidthDp<300||cfg.fontScale>1.5f)2 else 3
        val labelSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)12f else 13.5f
        val numberSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)20f else 22f
        val unitSize=if(cfg.screenWidthDp<350||cfg.fontScale>1.15f)13.5f else 14f
        val cardMinimum=dp(if(cfg.fontScale>1.15f)130 else 112)
        BodyTrendMetric.cards.chunked(columns).forEach{keys->
            val r=row().apply{gravity=Gravity.TOP;minimumHeight=cardMinimum}
            keys.forEachIndexed{i,item->
                val cardEnd=if(demoSession)MeasureReferenceFixture.scaleDate else rangeEnd
                val all=bodyTrendRange(bodyTrendPoints(item,records,manual,adult,demoSession),cardEnd,measurementDays,custom)
                val point=all.lastOrNull()
                val previous=all.getOrNull(all.size-2)
                val current=point?.let{bodyTrendValue(item,it.value,demoSession)}?:"—"
                val delta=if(point!=null&&previous!=null)bodyTrendChange(item,point.value,previous.value,demoSession) else null
                val on=metric==item
                val unit=item.unit.takeIf{point!=null&&current.endsWith(" "+it)&&it.isNotEmpty()}.orEmpty()
                val numeric=if(unit.isEmpty())current else current.removeSuffix(" "+unit)
                val coolAccent=item.icon in listOf("BMI","Body water","Weight")
                val accent=if(coolAccent)palette.accent else s24Violet
                val status=if(item==BodyTrendMetric.BMI)adultBmiScreeningLabel(point?.value,profileAge) else null
                val tile=s24Card(8,12).apply{
                    minimumHeight=cardMinimum
                    if(FitTrackTheme.isDark(this@MainActivity))background=S24MetricCornerDrawable(dp(12).toFloat(),dp(if(on)2 else 1).toFloat(),if(on)palette.accent else palette.divider,
                        if(coolAccent)0xff24404e.toInt() else 0xff3a344a.toInt())
                    else if(on)background=FitTrackUi.round(this@MainActivity,palette.elevated,12,palette.accent)
                    val titleRow=row().apply{gravity=Gravity.CENTER_VERTICAL}
                    titleRow.addView(FrameLayout(this@MainActivity).apply{
                        background=FitTrackUi.round(this@MainActivity,palette.elevated,9)
                        addView(s24MetricIcon(item.icon,accent),FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
                    },LinearLayout.LayoutParams(dp(25),dp(25)).apply{marginEnd=dp(4)})
                    titleRow.addView(s24Text(item.title,labelSize,true,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                    addView(titleRow)
                    val valueView=if(unit.isNotEmpty())measureValueWithUnit(numeric,unit,numberSize,unitSize)
                        else s24Text(current,if(item.isCategory||current.length>7)labelSize+1 else numberSize,bold=true)
                    addView(valueView,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
                    if(point==null)addView(s24Text("Not recorded",11.5f,true))
                    else if(delta!=null&&previous!=null)addView(s24ChangeChip(delta,trendDeltaColor(item,point.value,previous.value,profileAge)),LinearLayout.LayoutParams(-2,-2).apply{topMargin=dp(2)})
                    status?.let{addView(s24Text(it,11.5f,true,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})}
                    val label=if(item==BodyTrendMetric.WEIGHT)"Scale weight" else item.title
                    contentDescription="$label, ${if(point==null)"not recorded" else current}"+(delta?.let{", "+bodyTrendSpokenChange(it)}?:"")+
                        (status?.let{", BMI screening: $it"}?:"")+(item.detail?.takeIf{point!=null}?.let{", $it"}?:"")
                    isSelected=on;isFocusable=true;isClickable=true
                    setOnClickListener{measurementMetric=item.title;render()}
                }
                r.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(7)})
            }
            repeat(columns-keys.size){r.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{marginStart=dp(7)})}
            s24Place(content,r,topPx=18)
        }
    }

    private fun primary(t:String,click:()->Unit) {
        add(content,action(t,click).apply{background=FitTrackUi.ripple(this@MainActivity,palette.accent,14);setTextColor(palette.background)},10)
    }
    private fun group(vararg items:Triple<String,String,()->Unit>) {
        val box=uiCard()
        items.forEachIndexed{i,item->if(i>0)uiLine(box);menuRow(box,item.first,item.second,click=item.third)}
        add(content,box,10)
    }
    private fun tabs(options:List<String>,active:Int,choose:(Int)->Unit) {
        val bar=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,16,palette.divider);setPadding(dp(3),dp(3),dp(3),dp(3))}
        options.forEachIndexed{i,t->bar.addView(action(t){choose(i)}.apply{
            textSize=13f;isSelected=i==active
            background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,13)
            setTextColor(if(isSelected)palette.background else palette.text)
        },LinearLayout.LayoutParams(0,-2,1f))}
        add(content,bar,8)
    }
    private fun chooseDay() {
        val r=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,14)}; r.addView(action("‹") { day=day.minusDays(1);render() },LinearLayout.LayoutParams(dp(48),dp(48)))
        r.addView(label(dateLabel(day),15f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        r.addView(action("›") { if(day.isBefore(Demo.today(this@MainActivity))) { day=day.plusDays(1);render() } },LinearLayout.LayoutParams(dp(48),dp(48)));add(content,r,5)
    }
    private fun timelineColor(r:Int,g:Int,b:Int):Int=
        if(FitTrackTheme.isDark(this))android.graphics.Color.rgb(r,g,b) else palette.secondaryText
    private data class TimelineEvent(val moment:TimelineClock,val title:String,val source:String,
        val value:String?,val detail:String?,val icon:String,val domain:Int,val origin:Int,val spokenDetail:String?=detail,val manual:LocalLog?=null)
    private fun timelineCompact():Boolean{
        val conf=resources.configuration
        val accessible=(getSystemService(ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled==true
        return conf.screenWidthDp>=380 && conf.fontScale<=1.15f && !accessible
    }
    private fun timeline() {
        content.clipToPadding=false
        val today=Demo.today(this@MainActivity)
        val zone=ZoneId.systemDefault()
        if(day>today)day=today
        add(content,uiText("Timeline",30f,bold=true).apply{
            typeface=FitTrackUi.editorial(this@MainActivity);setPadding(dp(23),0,0,0)
        },7)
        // One truthful daily total per metric, separate from actual timestamped events.
        // Never sum imported meals with manual duplicates or turn a daily aggregate into an event.
        val summaryKeys=listOf("Steps" to "steps","Water" to "water","Protein" to "protein","Sleep" to "sleepHours")
        data class SummaryMetric(val name:String,val value:String,val origin:String,val status:DailyGoalStatus,val target:String?)
        val totals=summaryKeys.mapNotNull{(name,key)->
            val (value,writer)=timelineDailyReading(day,key)?:return@mapNotNull null
            val displayed=when(key){
                "sleepHours"->s24SleepAmount(value)
                "water"->s24WaterAmount(value)
                "protein"->simpleValue(value,"g",0)
                else->simpleValue(value,"",0)
            }
            val goal=(if(key=="sleepHours")sleepTarget() else data.target(key))?.takeIf{it.isFinite()&&it>0}
            val target=goal?.let{g->when(key){
                "sleepHours"->data.sleepGoalRange().label
                "water"->s24WaterAmount(g)
                "protein"->simpleValue(g,"g",0)
                else->simpleValue(g,"steps",0)
            }}
            SummaryMetric(name,displayed,writer,dailyGoalStatus(day,today,key,value,goal,writer),target)
        }
        run{
            val summary=uiCard(13).apply{referenceSurface(this,13,false);setPadding(dp(12),dp(8),dp(12),dp(10))}
            summary.addView(row().apply{
                minimumHeight=dp(48);isClickable=true;isFocusable=true
                contentDescription="Day Summary, view trends"
                addView(smallIcon("analytics",palette.accent,19),LinearLayout.LayoutParams(dp(25),dp(26)).apply{marginEnd=dp(6)})
                addView(uiText("Day Summary",13.6f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(20),dp(24)))
                setOnClickListener{
                    metric="Steps";analyticsEnd=day
                    open("Analytics")
                }
            })
            val compact=timelineCompact()
            val grid=if(compact)row() else col()
            totals.forEachIndexed{index,(name,value,origin,status,target)->
                if(compact && index>0)grid.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(40)))
                val cell=col().apply{
                    gravity=Gravity.CENTER;setPadding(dp(3),dp(5),dp(3),dp(4))
                    addView(uiText(value,15f,bold=true).apply{fontFeatureSettings="tnum";gravity=Gravity.CENTER;setTextColor(dailyGoalTint(status,palette.text))},LinearLayout.LayoutParams(-1,-2))
                    addView(uiText(name,11.5f,true).apply{gravity=Gravity.CENTER;setTextColor(timelineColor(219,221,225))},LinearLayout.LayoutParams(-1,-2))
                    addView(uiText(status.label,11f,true).apply{gravity=Gravity.CENTER})
                    contentDescription="$name, $value, $origin; daily total, not an event time · "+status.label+
                        (target?.let{" · Target "+it}?:"")
                    if(!demoSession)addView(uiText(origin,10.5f,true).apply{gravity=Gravity.CENTER})
                }
                grid.addView(cell,if(compact)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
            }
            if(totals.isEmpty())summary.addView(uiText("No daily totals recorded for this date.",13f,true))
            else summary.addView(grid)
            content.addView(summary,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(11);marginStart=dp(5);marginEnd=0})
        }
        timelineDatePicker(today)
        // Every stored activity/meal/scale event for the chosen date is shown,
        // without category/source filters. Cached totals are not fabricated events.
        val referenceDay=demoSession && day==HomeTimelineReferenceFixture.day
        val history=ScaleHistory.read(this)
        val meals=NutritionImport.cachedMeals(daysJson().optJSONObject(day.toString()),null)
        val dataEvents=mutableListOf<TimelineEvent>()
        data.logs().filter{it.date==day.toString()}.forEach{log->
            val domain=when(log.kind){"exercise"->1;"food"->2;"water"->3;"sleep"->4;"weight"->5;else->0}
            val sampleKind=if(referenceDay)HomeTimelineReferenceFixture.recordKind(log.id) else null
            // The old reference boards stored three alternative illustrative rows
            // for weight, breakfast and wearable sleep. Suppress only those exact
            // unchanged demo overlays when the matching canonical record/total is
            // present. Independent water logs, all imported meals, and every
            // user-created record are retained. No real record is deduplicated.
            val recordedMoment=TimelineClock.manual(log.timestamp,day,zone)
            val demoOverlay=when(sampleKind){
                "weight"->log.title=="Weight"&&recordedMoment.time==java.time.LocalTime.of(7,30)&&log.values==mapOf("manualWeight" to 89.6) && history.any{
                    it.date==day && HomeTimelineReferenceFixture.isAlternativeScale(it.timestamp) && it.metrics["Weight"]==89.6
                }
                "breakfast"->log.title=="Breakfast"&&recordedMoment.time==java.time.LocalTime.of(8,0)&&log.values==mapOf("calories" to 420.0,"protein" to 28.0,"carbs" to 52.0,"fat" to 11.0) &&
                    meals.any{HomeTimelineReferenceFixture.isAlternativeMeal(it.optString("id")) && it.optString("name")=="Breakfast"}
                "sleep"->log.title=="Sleep"&&recordedMoment.time==java.time.LocalTime.of(22,45)&&log.values.keys==setOf("sleepHours") &&
                    log.values["sleepHours"]?.let{v->kotlin.math.abs(v-(7.0+20.0/60.0))<1e-6 &&
                        synced(day,"sleepHours")?.let{kotlin.math.abs(it-v)<1e-6}==true}==true
                else->false
            }
            if(demoOverlay)return@forEach
            val symbol=when(domain){1->"workout";2->"nutrition";3->"water";4->"moonstar";5->if(sampleKind=="weight"||sampleKind=="previous-weight")"scaleReading" else "measure";else->"calendar"}
            val primaryKey=when(domain){1->"exerciseMinutes";2->"calories";3->"water";4->"sleepHours";5->"manualWeight";else->null}
            val amount=primaryKey?.let{log.values[it]}?.takeIf{it.isFinite() && it>=0}
            val mainValue=when(domain){
                1->amount?.let{simpleValue(it,"min",0)}
                2->amount?.let{simpleValue(it,"kcal",0)}
                3->amount?.let{simpleValue(it,"L",if(sampleKind=="water")1 else 2)}
                4->amount?.let{homeDuration(it)}
                5->amount?.let{simpleValue(it,"kg",if(sampleKind=="weight"||sampleKind=="previous-weight")1 else 2)}
                else->null
            }
            val detail=if(domain==2)listOf("protein" to "Protein","carbs" to "Carbs").mapNotNull{(key,title)->
                log.values[key]?.takeIf{it.isFinite() && it>=0}?.let{"$title "+number(it,if(it%1.0==0.0)0 else 1)+" g"}
            }.joinToString(" · ").ifBlank{null} else if(domain==3){
                waterReading(day)?.amount?.let{v->"Total "+s24WaterAmount(v)+(data.target("water")?.let{" / "+s24WaterAmount(it)}?:"")}
            }else when(sampleKind){
                "weight"-> ScaleHistory.read(this).firstOrNull{it.date==day.minusDays(1)}?.let{prev->
                        val previous=prev.metrics["Weight"]
                        if(previous==null || amount==null)null else {
                            val difference=amount-previous
                            val change=number(kotlin.math.abs(difference),1)
                            val arrow=if(difference<0)"↓ −" else if(difference>0)"↑ +" else ""
                            arrow+change+" kg vs. "+prev.date?.format(DateTimeFormatter.ofPattern("MMM d",Locale.US)).orEmpty()
                        }
                    }
                else->if(domain==0)describe(log).ifBlank{null} else null
            }
            // The stored recording clock is authoritative; never substitute an
            // illustrative reference clock or infer a bedtime from a daily total.
            val moment=recordedMoment
            val displayTitle=log.title.ifBlank{forms[log.kind]?: "Manual entry"}
            dataEvents.add(TimelineEvent(moment,displayTitle,
                "Manual entry",mainValue,detail,symbol,domain,1,describe(log),log))
        }
        history.filter{it.date==day}.forEach{entry->
            val value=entry.metrics["Weight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            val previous=history.firstOrNull{it.timestamp<entry.timestamp && it.metrics["Weight"]?.let{v->v.isFinite()&&v>0}==true}
            val diff=previous?.metrics?.get("Weight")?.let{value-it}
            val detail=if(diff==null)null else {
                val delta=when{ kotlin.math.abs(diff)<.00001->"Unchanged";diff>0->"↑ +"+number(diff,2)+" kg";else->"↓ −"+number(kotlin.math.abs(diff),2)+" kg" }
                delta+(previous?.date?.let{" vs "+it.format(DateTimeFormatter.ofPattern("MMM d",Locale.getDefault()))}?:"")
            }
            val metrics=listOf("BMI","Body fat","Muscle").mapNotNull{name->entry.metrics[name]?.let{"$name "+number(it,1)+ScaleHistory.units[name].orEmpty()}}
            dataEvents.add(TimelineEvent(TimelineClock.scale(entry.timestamp,day),"Weight",if(demoSession)"Sample HB-411" else "HB-411",
                simpleValue(value,"kg",2),detail,"scaleReading",5,2,metrics.joinToString(" · ").ifBlank{null}))
        }
        meals.forEach{meal->
            val value=meal.optDouble("calories").takeIf{it.isFinite() && it>=0}?.let{simpleValue(it,"kcal",0)}
            val moment=TimelineClock.imported(meal.optLong("time",0L),meal.optLong("end",0L),day,zone)
            val writer=meal.optString("source").ifBlank{daysJson().optJSONObject(day.toString())?.optString("mealsSource").orEmpty()}
            val name=meal.optString("name").ifBlank{"Nutrition record"}
            val detail=listOf("protein" to "Protein","carbs" to "Carbs").mapNotNull{(key,label)->
                meal.optDouble(key).takeIf{it.isFinite() && it>=0}?.let{"$label "+number(it,if(it%1.0==0.0)0 else 1)+" g"}
            }.joinToString(" · ").ifBlank{null}
            dataEvents.add(TimelineEvent(moment,name,writerName(writer,true),value,detail,"nutrition",2,3,mealMacros(meal)))
        }
        val events=dataEvents.sortedWith(compareBy<TimelineEvent>{it.moment.time==null}.thenBy{it.moment.time}.thenBy{it.origin}.thenBy{it.title})
        var untimed=false
        events.forEachIndexed{index,event->
            if(!untimed && event.moment.time==null){
                add(content,uiText("Time not recorded",10.5f,true,true),6);untimed=true
            }
            timelineEventRow(event,index==0 || (event.moment.time==null && events.getOrNull(index-1)?.moment?.time!=null),
                index==events.lastIndex || (event.moment.time!=null && events.getOrNull(index+1)?.moment?.time==null))
        }
        if(events.isEmpty())caption(content,if(totals.isEmpty())"No events recorded on this day." else "No individual events recorded.")
    }

    /** Match the respective domain page's preferred daily total, without adding
     * overlapping manual and connected totals. Keep the originating writer. */
    private fun timelineDailyReading(date:LocalDate,key:String):Pair<Double,String>? {
        if(key in listOf("water","sleepHours","exerciseMinutes")){
            val daily=when(key){
                "water"->waterReading(date)
                "sleepHours"->sleepRawReading(date)?.takeIf{it.amount in 0.0..24.0}
                else->s24Daily(date,key,preferManual=!demoSession||data.logs().any{
                    it.kind=="exercise"&&it.date==date.toString()&&!MeasureReferenceFixture.isSeedLog(it)
                })
            }
            return daily?.takeIf{it.amount.isFinite()&&it.amount>=0}?.let{it.amount to it.writer}
        }
        return daily(date,key)?.takeIf{it.isFinite()&&it>=0}?.let{it to source(date,key)}
    }
    private fun timelineDatePicker(today:LocalDate) {
        val compact=timelineCompact()
        val h=dp(48)
        val dateRow=row().apply{setPadding(dp(7),0,dp(3),0);gravity=Gravity.CENTER_VERTICAL}
        dateRow.addView(FitTrackUi.iconButton(this,"back","Previous day"){day=day.minusDays(1);render()}.apply{
            background=FitTrackUi.ripple(this@MainActivity,if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(17,21,27) else palette.surface,9,palette.divider)
        },LinearLayout.LayoutParams(h,h).apply{marginEnd=dp(6)})
        val shortDate=displayDate(day,"EEE, MMM d",Locale.getDefault())
        val dateButton=row().apply{
            gravity=Gravity.CENTER;minimumHeight=h;isClickable=true;isFocusable=true;setPadding(dp(8),dp(6),dp(8),dp(6))
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
            addView(smallIcon("calendar",palette.text,18),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginEnd=dp(6)})
            addView(uiText(shortDate+"  ⌄",14.2f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            contentDescription="Select timeline date, "+dateLabel(day)
            setOnClickListener{
                val dialog=android.app.DatePickerDialog(this@MainActivity,{_,year,month,number->
                    val chosen=LocalDate.of(year,month+1,number)
                    if(chosen<=today){day=chosen;render()}
                },day.year,day.monthValue-1,day.dayOfMonth)
                dialog.datePicker.maxDate=today.atTime(23,59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                dialog.show();FitScreen.tint(this@MainActivity,dialog)
            }
        }
        dateRow.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f))
        dateRow.addView(FitTrackUi.iconButton(this,"chevron","Next day"){if(day<today){day=day.plusDays(1);render()}}.apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
            isEnabled=day<today;alpha=if(isEnabled)1f else .68f
        },LinearLayout.LayoutParams(h,h).apply{marginStart=dp(6)})
        add(content,dateRow,8)
    }
    private fun timelineEventRow(event:TimelineEvent,first:Boolean,last:Boolean){
        val stacked=!timelineCompact()
        val holder=if(stacked)col() else row().apply{gravity=Gravity.TOP}
        val displayedTime=event.moment.time?.let{displayTime(it)}?:event.moment.label
        val time=uiText(displayedTime,12f,true).apply{
            setTextColor(timelineColor(230,232,235))
            fontFeatureSettings="tnum";gravity=if(stacked)Gravity.START else Gravity.END
            contentDescription=event.moment.time?.let{displayedTime}?:"Time not recorded"
            setPadding(0,dp(if(stacked)10 else 21),dp(2),0)
        }
        if(stacked)holder.addView(time,LinearLayout.LayoutParams(-1,-2))
        else{
            holder.addView(time,LinearLayout.LayoutParams(dp(65),-2))
            holder.addView(object:View(this){
                private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c:Canvas){
                    val cy=dp(27).toFloat();val cx=width/2f-dp(1)
                    paint.color=timelineColor(211,215,222);paint.strokeWidth=resources.displayMetrics.density*.65f
                    c.drawLine(cx,if(first)cy else 0f,cx,if(last)cy else height.toFloat(),paint)
                    paint.color=if(event.domain==2 && FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(185,176,241) else palette.accent;c.drawCircle(cx,cy,dp(4).toFloat(),paint)
                    paint.color=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(178,214,238) else palette.divider
                    paint.style=Paint.Style.STROKE;paint.strokeWidth=resources.displayMetrics.density*.55f;c.drawCircle(cx,cy,dp(4).toFloat(),paint);paint.style=Paint.Style.FILL
                }
            }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(21),-1))
        }
        val box=uiCard(12).apply{
            referenceSurface(this,12,true)
            setPadding(dp(10),dp(9),dp(10),dp(9));minimumHeight=dp(if(stacked)58 else 62)
            val top=row().apply{
                gravity=Gravity.CENTER_VERTICAL
                val eventTint=when{
                    event.domain==5->palette.secondaryText
                    event.domain in listOf(1,2,4)&&FitTrackTheme.isDark(this@MainActivity)->android.graphics.Color.rgb(185,176,241)
                    else->palette.accent
                }
                addView(smallIcon(event.icon,eventTint,if(event.domain in listOf(4,5))25 else 24),LinearLayout.LayoutParams(dp(28),dp(33)).apply{marginEnd=dp(if(stacked)9 else 7)})
                addView(col().apply{
                    addView(uiText(event.title,13.4f,bold=true))
                    val displaySource=if(demoSession && event.source=="Sample HB-411")"HB-411" else event.source
                    addView(uiText("Source: "+displaySource,10.8f,true).apply{setTextColor(timelineColor(207,209,214))},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(stacked)1 else 3)})
                    if(stacked && event.value!=null)addView(uiText(event.value,19f,bold=true).apply{fontFeatureSettings="tnum"})
                    if(stacked && event.detail!=null)addView(uiText(event.detail,12f,true).apply{setTextColor(timelineColor(220,222,225))})
                },LinearLayout.LayoutParams(0,-2,if(stacked)1f else if(event.domain==4)1.13f else 1.07f))
                if(!stacked)addView(col().apply{
                    gravity=Gravity.END
                    if(event.value!=null){
                        val amount=android.text.SpannableString(event.value)
                        if(event.domain in listOf(1,2,3,5)){
                            val space=event.value.lastIndexOf(' ')
                            if(space>=0)referenceRegularSpan(amount,space,event.value.length)
                        }
                        addView(uiText(event.value,19.2f,bold=true).apply{fontFeatureSettings="tnum";gravity=Gravity.END;text=amount})
                    }
                    if(event.detail!=null)addView(uiText(event.detail.replace(" g"," g"),10.7f,true).apply{setTextColor(timelineColor(220,222,225));gravity=Gravity.END},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(1)})
                },LinearLayout.LayoutParams(0,-2,1.07f).apply{marginStart=dp(4);gravity=Gravity.TOP})
            }
            addView(top)
            event.moment.note?.let{note->addView(uiText(note,11.5f,true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(-1,-2))}
            contentDescription=listOfNotNull(displayedTime,event.title,event.source,event.value,event.detail,event.spokenDetail,event.moment.note).distinct().joinToString(", ")
            event.manual?.let{log->isClickable=true;isFocusable=true;setOnClickListener{manualRecordDetail(log)}}
        }
        if(stacked)holder.addView(box,LinearLayout.LayoutParams(-1,-2))
        else holder.addView(box,LinearLayout.LayoutParams(0,-2,1f))
        if(!stacked && !first){
            val railGap=object:View(this){
                private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas:Canvas){
                    pen.color=timelineColor(211,215,222);pen.strokeWidth=resources.displayMetrics.density*.65f
                    val x=dp(65)+dp(21)/2f-dp(1)
                    canvas.drawLine(x,0f,x,height.toFloat(),pen)
                }
            }
            railGap.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            content.addView(railGap,LinearLayout.LayoutParams(-1,dp(10)))
        }
        content.addView(holder,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(first)14 else if(stacked)10 else 0);if(!stacked)marginEnd=0})
    }

    private fun dailySummary(key:String,title:String,unit:String){
        val value=daily(day,key);val goal=data.target(key)
        val ratio=if(goal!=null && value!=null)(100*value/goal).toInt().coerceIn(0,100) else null
        card {
            val frame=FrameLayout(this@MainActivity)
            if(ratio!=null)frame.addView(FitTrackUi.Ring(this@MainActivity,ratio),FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(uiText(title,13f,true,true).apply{gravity=Gravity.CENTER})
                val display=if(key=="sleepHours" && value!=null){
                    val minutes=Math.round(value*60)
                    "${minutes/60}h ${minutes%60}m"
                }else number(value,0)+" "+unit
                addView(uiText(display,24f,bold=true).apply{gravity=Gravity.CENTER})
                if(goal!=null)addView(uiText("Goal "+number(goal,if(key=="calories")0 else 1)+" "+unit,12f,true).apply{gravity=Gravity.CENTER})
            }
            frame.addView(center,FrameLayout.LayoutParams(-1,-1))
            addView(frame,LinearLayout.LayoutParams(-1,dp(if(ratio!=null)218 else 100)))
            caption(this,source(day,key))
        }
    }
    private fun importedMeals(d:LocalDate):List<JSONObject> =
        NutritionImport.cachedMeals(daysJson().optJSONObject(d.toString()),nutritionPreference())
    private fun writerName(origin:String,identifyOrigin:Boolean=false):String{
        val known=NutritionImport.sourceLabel(origin)
        if(known!="Health Connect" || origin.isBlank() || Demo.enabled(this))return known
        val fallback=if(identifyOrigin)origin else known
        return runCatching{
            val label=packageManager.getApplicationLabel(packageManager.getApplicationInfo(origin,0)).toString()
            label.takeUnless{it==origin || it.isBlank()}?:fallback
        }.getOrDefault(fallback)
    }
    private fun referenceMealMethod(meal:JSONObject):String? =
        meal.optString("sampleMethod").takeIf{demoSession && NutritionHabitReferenceFixture.isReferenceMeal(meal)}
    private fun mealTime(meal:JSONObject):String{
        fun clock(ms:Long)=displayTime(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime(),if(referenceMealMethod(meal)!=null)"h:mm a" else "HH:mm")
        val start=meal.optLong("time",0L)
        if(start<=0)return ""
        val end=meal.optLong("end",0L)
        return clock(start)+if(end-start>=60000)"–"+clock(end) else ""
    }
    private fun mealMacros(meal:JSONObject):String{
        fun amount(key:String)=meal.optDouble(key).takeIf{it.isFinite() && it>=0}?.let{number(it,1)+" g"}?:"—"
        return "Protein "+amount("protein")+" · Carbs "+amount("carbs")+" · Fat "+amount("fat")
    }
    private fun nutritionSources(){
        val current=nutritionPreference()
        val origins=(syncPrefs.getStringSet("nutrition_origins",emptySet()).orEmpty()+listOfNotNull(current)).filter{it.isNotBlank()}.distinct().sorted()
        val options=listOf<String?>(null)+origins
        val names=options.map{pkg->if(pkg==null)"Automatic" else writerName(pkg,true)}
        val labels=names.mapIndexed{i,name->if(options[i]!=null && names.count{it==name}>1) "$name (${options[i]})" else name}
        val active=options.indexOf(current)
        val list=col().apply{setPadding(dp(18),0,dp(18),dp(8))}
        val enabled=!Demo.enabled(this)
        if(!enabled)caption(list,"Sample records only. Exit demo to connect apps.")
        else{
            caption(list,"FitTrack uses one writer per day. Automatic prefers SnapCalorie when available.")
            caption(list,"In Health Connect, allow FitTrack to read nutrition. Check whether SnapCalorie can write nutrition. If it cannot, use a supported writer or enter meals manually.")
            caption(list,"Only shared fields are shown. Daily totals cannot reveal individual foods.")
        }
        val dialog=AlertDialog.Builder(this).setTitle("Nutrition sources").setView(ScrollView(this).apply{addView(list)}).setNegativeButton("Close",null).create()
        if(enabled){
            labels.forEachIndexed{i,name->link(list,name+if(i==active)" · Selected" else ""){
                if(!busy){syncPrefs.edit().putString("nutrition_source",options[i]).apply();dialog.dismiss();refresh()}
            }}
            link(list,"Allow nutrition access"){
                dialog.dismiss()
                if(HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)
                    permissionLauncher.launch(setOf(androidx.health.connect.client.permission.HealthPermission.getReadPermission(androidx.health.connect.client.records.NutritionRecord::class)))
                else toast("Health Connect unavailable")
            }
            link(list,"Refresh meals"){dialog.dismiss();refresh()}
        }
        dialog.show()
        FitScreen.tint(this,dialog)
    }
    private var nutritionPeriod=0
    private fun nutritionCoverage(date:LocalDate):NutritionPresentation.Coverage{
        if(date.isAfter(Demo.today(this@MainActivity)))return NutritionPresentation.Coverage.FUTURE
        val hasRecords=NutritionImport.hasCachedNutrition(daysJson().optJSONObject(date.toString()),nutritionPreference()) ||
            data.logs().any{it.date==date.toString() && it.kind=="food"}
        return NutritionPresentation.coverage(hasRecords,NutritionImport.keys.map{daily(date,it)})
    }
    private fun nutritionStacked()=resources.configuration.screenWidthDp<360 || resources.configuration.fontScale>=1.30f
    private fun nutritionScaledHeight(base:Int)=dp((base*resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
    private fun nutritionGlyph(name:String,color:Int=palette.text,size:Int=20):View{
        val variant=when(name){"bowl"->"salad";"dinner"->"cloche";"grain"->"wheat";"coffee"->"coffeeCup";"fatFlame"->"fatFlame";else->null}
        return if(variant==null)smallIcon(name,color,size) else FrameLayout(this).apply{addView(HabitNutritionCharts.Symbol(this@MainActivity,variant,color),FrameLayout.LayoutParams(dp(size),dp(size),Gravity.CENTER))}
    }
    private fun nutritionDisplayDate(d:LocalDate)=if(demoSession)displayDate(d,"EEE, MMM d") else dateLabel(d)
    private fun nutritionIconTint(key:String):Int{
        val dark=FitTrackTheme.isDark(this)
        return when(key){
            "calories"->if(dark)0xfff3bb70.toInt() else 0xff855018.toInt()
            "protein"->HabitNutritionCharts.violet(this)
            "carbs"->if(dark)0xff89d6ec.toInt() else 0xff006579.toInt()
            "fat"->if(dark)0xfff2a8b8.toInt() else 0xff9d405b.toInt()
            else->palette.accent
        }
    }
    private fun nutritionCalendar(){
        val today=Demo.today(this@MainActivity)
        val month=java.time.YearMonth.from(day)
        fun switchMonth(delta:Long){
            val next=month.plusMonths(delta)
            if(next>java.time.YearMonth.from(today))return
            day=minOf(today,next.atDay(minOf(day.dayOfMonth,next.lengthOfMonth())))
            render()
        }
        val dates=(1..month.lengthOfMonth()).map{month.atDay(it)}
        val coverage=dates.associateWith(::nutritionCoverage)
        val full=coverage.values.count{it==NutritionPresentation.Coverage.RECORDED}
        val partial=coverage.values.count{it==NutritionPresentation.Coverage.PARTIAL}
        val elapsed=coverage.values.count{it!=NutritionPresentation.Coverage.FUTURE}
        val energyDays=dates.filter{it<=today}.mapNotNull{daily(it,"calories")}
        val overview=nutritionCard().apply{setPadding(dp(14),dp(9),dp(12),dp(10))}
        val title=if(nutritionStacked())col() else row()
        title.addView(uiText("Monthly Overview",15.5f,bold=true),if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
        title.addView(uiText(month.atDay(1).format(DateTimeFormatter.ofPattern("MMM d"))+" – "+minOf(today,month.atEndOfMonth()).format(DateTimeFormatter.ofPattern("MMM d")),12f,true))
        overview.addView(title)
        val metrics=if(nutritionStacked())col() else row()
        nutritionMetric(metrics,"Recorded kcal",if(energyDays.isEmpty())"—" else String.format(Locale.US,"%,.0f kcal",energyDays.sum()),"flame",iconTint=nutritionIconTint("calories"))
        nutritionMetric(metrics,"Avg. recorded day",if(energyDays.isEmpty())"—" else String.format(Locale.US,"%,.0f kcal",energyDays.average()),"goal",iconTint=nutritionIconTint("carbs"))
        nutritionMetric(metrics,"Days with records","${full+partial}/$elapsed","check",iconTint=palette.success)
        add(overview,metrics,5)
        metrics.contentDescription="${full+partial} / $elapsed Days with records · ${energyDays.size} days supplied complete energy totals"
        add(content,overview,10);(overview.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(7);marginEnd=dp(2)}
        val panel=nutritionCard().apply{setPadding(dp(9),dp(7),dp(9),dp(9))}
        val header=row()
        header.addView(nutritionAction("‹"){switchMonth(-1)}.apply{contentDescription="Previous nutrition month"},LinearLayout.LayoutParams(dp(40),nutritionScaledHeight(40)))
        header.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),16f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        header.addView(nutritionAction("›"){switchMonth(1)}.apply{contentDescription="Next nutrition month";isEnabled=month<java.time.YearMonth.from(today)},LinearLayout.LayoutParams(dp(40),nutritionScaledHeight(40)))
        panel.addView(header)
        val headings=row()
        listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach{title->headings.addView(uiText(title,11.5f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(25)},LinearLayout.LayoutParams(0,-2,1f))}
        panel.addView(headings,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
        val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value%7){null}+dates
        cells.chunked(7).forEach{week->
            val line=row()
            repeat(7){i->
                val date=week.getOrNull(i)
                val cell=col().apply{
                    gravity=Gravity.CENTER
                    if(date!=null){
                        val state=coverage.getValue(date)
                        val selected=date==day
                        if(selected)background=android.graphics.drawable.GradientDrawable().apply{
                            setColor(palette.surface);cornerRadius=dp(10).toFloat();setStroke(dp(2),palette.accent)
                        }
                        addView(uiText(date.dayOfMonth.toString(),13f,state==NutritionPresentation.Coverage.FUTURE,false).apply{gravity=Gravity.CENTER;setTextColor(if(state==NutritionPresentation.Coverage.FUTURE)palette.secondaryText else palette.text)})
                        val marker:View=when(state){
                            NutritionPresentation.Coverage.PARTIAL->HabitNutritionCharts.Symbol(this@MainActivity,"partial",HabitNutritionCharts.violet(this@MainActivity))
                            NutritionPresentation.Coverage.NO_DATA->HabitNutritionCharts.Symbol(this@MainActivity,"dot",palette.secondaryText)
                            NutritionPresentation.Coverage.RECORDED->HabitNutritionCharts.Symbol(this@MainActivity,"recorded",palette.success)
                            else->View(this@MainActivity)
                        }
                        addView(marker,LinearLayout.LayoutParams(dp(19),dp(19)))
                        contentDescription=dateLabel(date)+" · "+state.label
                        isSelected=selected
                        if(state!=NutritionPresentation.Coverage.FUTURE){isClickable=true;isFocusable=true;setOnClickListener{day=date;render()}}
                    }
                }
                line.addView(cell,LinearLayout.LayoutParams(0,nutritionScaledHeight(45),1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
            }
            panel.addView(line)
        }
        val legend=if(nutritionStacked())col() else row()
        listOf("✓" to "All four nutrients","◐" to "Partial","●" to "No records").forEachIndexed{i,(symbol,name)->
            val key=row().apply{gravity=Gravity.CENTER}
            val marker:View=if(i==0)HabitNutritionCharts.Symbol(this@MainActivity,"recorded",palette.success)
            else HabitNutritionCharts.Symbol(this@MainActivity,if(i==1)"partial" else "dot",if(i==1)HabitNutritionCharts.violet(this@MainActivity) else palette.secondaryText)
            key.addView(marker,LinearLayout.LayoutParams(dp(18),dp(18)))
            key.addView(uiText("  "+name,11.5f,true),LinearLayout.LayoutParams(0,-2,1f));legend.addView(key,if(nutritionStacked())LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)} else LinearLayout.LayoutParams(0,-2,1f))
        }
        add(panel,legend,4)
        add(content,panel,8);(panel.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(7);marginEnd=dp(2)}
        val selected=nutritionCard()
        selected.addView(uiText("Selected day: "+nutritionDisplayDate(day),15.5f,bold=true).apply{setPadding(dp(3),0,0,0)})
        val values=if(nutritionStacked())col() else row()
        listOf("calories" to "Calories","protein" to "Protein","carbs" to "Carbs","fat" to "Fat").forEach{(key,title)->
            nutritionMetric(values,title,nutritionAmount(daily(day,key),if(key=="calories")"kcal" else "g",0),when(key){"protein"->"nutrition";"fat"->"water";"carbs"->"grain";else->"flame"},true,iconTint=nutritionIconTint(key))
        }
        add(selected,values,5);add(content,selected,8);(selected.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(7);marginEnd=dp(2)}
        val counts=nutritionCard().apply{setPadding(dp(11),dp(8),dp(11),dp(8))};val stats=if(nutritionStacked())col() else row()
        fun countTile(name:String,value:String,icon:String){
            if(stats.childCount>0)stats.addView(View(this).apply{setBackgroundColor(palette.divider)},if(nutritionStacked())LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(6),0,dp(6))} else LinearLayout.LayoutParams(dp(1),dp(47)).apply{setMargins(dp(7),0,dp(7),0)})
            val item=row().apply{minimumHeight=dp(49)}
            item.addView(if(icon=="check")HabitNutritionCharts.Symbol(this,"check",palette.success) else smallIcon(icon,palette.text,23),LinearLayout.LayoutParams(dp(28),dp(30)).apply{marginEnd=dp(7)})
            val txt=col();txt.addView(uiText(name,12f,true));txt.addView(uiText(value,23f,bold=true));item.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
            stats.addView(item,if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
        }
        countTile("Recorded days","${full+partial}/$elapsed","calendar")
        countTile("All four supplied","$full/$elapsed","check")
        counts.addView(stats)
        counts.contentDescription="Recorded days ${full+partial}/$elapsed; All four supplied $full/$elapsed; $partial partial; future days excluded; coverage is not a goal score"
        add(content,counts,8);(counts.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(7);marginEnd=dp(2)}
        selected.isClickable=true;selected.isFocusable=true
        selected.contentDescription="Selected day: "+dateLabel(day)+" · Open daily nutrition"
        selected.setOnClickListener{nutritionPeriod=0;render()}
    }
    private fun nutritionCard()=uiCard(12).apply{setPadding(dp(11),dp(11),dp(11),dp(11))}
    private fun nutritionAction(t:String,click:()->Unit)=action(t,click).apply{
        minHeight=0;minimumHeight=dp(38);setPadding(dp(5),dp(5),dp(5),dp(5));textSize=14.5f; background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
    }
    private fun nutritionMetric(parent:LinearLayout,title:String,value:String,icon:String,centered:Boolean=false,iconTint:Int?=null,valueSize:Float?=null){
        val stacked=parent.orientation==LinearLayout.VERTICAL
        if(parent.childCount>0)parent.addView(View(this).apply{setBackgroundColor(palette.divider)},if(stacked)LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(6),0,dp(6))} else LinearLayout.LayoutParams(dp(1),dp(48)).apply{setMargins(dp(4),0,dp(4),0)})
        val tile=col().apply{
            if(centered&&!stacked)gravity=Gravity.CENTER_HORIZONTAL
            addView(nutritionGlyph(icon,iconTint?:if(centered)palette.text else palette.accent,21),LinearLayout.LayoutParams(dp(24),dp(22)))
            addView(uiText(value,valueSize?:if(centered)17f else 18f,bold=true).apply{
                if(centered&&!stacked)gravity=Gravity.CENTER
                val split=value.indexOf(' ')
                if(split>0)text=android.text.SpannableString(value).apply{setSpan(android.text.style.RelativeSizeSpan(.79f),split,length,0);setSpan(android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),split,length,0)}
            })
            addView(uiText(title,12f,true).apply{if(centered&&!stacked)gravity=Gravity.CENTER})
        }
        parent.addView(tile,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
    }
    private fun nutritionTabs(){
        val bar=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider);setPadding(dp(3),dp(3),dp(3),dp(3))}
        listOf("Daily","Monthly").forEachIndexed{i,t->bar.addView(nutritionAction(t){nutritionPeriod=i;render()}.apply{
            isSelected=i==nutritionPeriod
            background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
            setTextColor(if(isSelected)palette.background else palette.text);typeface=FitTrackUi.sans(this@MainActivity,isSelected)
        },LinearLayout.LayoutParams(0,-2,1f))}
        add(content,bar,7);(bar.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(5);marginEnd=dp(2)}
    }
    private fun nutritionDay(){
        val nav=row()
        nav.addView(nutritionAction("‹"){day=day.minusDays(1);render()},LinearLayout.LayoutParams(dp(40),nutritionScaledHeight(40)))
        val dateButton=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(40);setPadding(dp(5),dp(4),dp(5),dp(4));contentDescription=dateLabel(day);isFocusable=true;isClickable=true
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,8,palette.divider)
            addView(smallIcon("calendar",palette.text,16),LinearLayout.LayoutParams(dp(20),dp(21)).apply{marginEnd=dp(4)})
            addView(uiText(nutritionDisplayDate(day),14f,bold=false).apply{gravity=Gravity.CENTER;if(!nutritionStacked())maxWidth=dp((resources.configuration.screenWidthDp*.52f).toInt())},if(nutritionStacked())LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-2,-2))
            setOnClickListener{
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->day=LocalDate.of(y,m+1,d);render()},day.year,day.monthValue-1,day.dayOfMonth).apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity)}.show()
            }
        }
        nav.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(8),0,dp(8),0)})
        nav.addView(nutritionAction("›"){if(day<Demo.today(this@MainActivity)){day=day.plusDays(1);render()}}.apply{isEnabled=day<Demo.today(this@MainActivity)},LinearLayout.LayoutParams(dp(40),nutritionScaledHeight(40)))
        add(content,nav,10);(nav.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(8);marginEnd=dp(5)}
    }
    private fun nutritionMacroCards(){
        val energy=daily(day,"calories");val goal=data.target("calories")
        val stacked=nutritionStacked()
        val top=if(stacked)col() else row()
        val calories=nutritionCard().apply{setPadding(dp(6),dp(4),dp(6),dp(4))}
        val ring=FrameLayout(this)
        ring.addView(HabitNutritionCharts.Ring(this,NutritionImport.targetProgress(energy,goal),2f),FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            addView(uiText("Calories",15f,true).apply{gravity=Gravity.CENTER;contentDescription="Energy · Calories"})
            val cal=nutritionAmount(energy,"kcal",0)
            addView(uiText(cal,if((energy?:0.0)>=1000)23f else 27f,bold=true).apply{
                gravity=Gravity.CENTER
                val split=cal.indexOf(' ');if(split>0)text=android.text.SpannableString(cal).apply{setSpan(android.text.style.RelativeSizeSpan(.75f),split,length,0)}
            })
            addView(uiText(if(goal==null)"No target" else "of "+String.format(Locale.US,"%,.0f",goal)+" kcal",13f,true).apply{gravity=Gravity.CENTER})
        }
        ring.addView(center,FrameLayout.LayoutParams(-1,-1))
        calories.addView(ring,LinearLayout.LayoutParams(-1,-1))
        top.addView(calories,if(stacked)LinearLayout.LayoutParams(-1,nutritionScaledHeight(171)).apply{bottomMargin=dp(7)} else LinearLayout.LayoutParams(0,nutritionScaledHeight(160),1.10f).apply{marginEnd=dp(6)})
        val protein=nutritionCard().apply{setPadding(dp(15),dp(9),dp(12),dp(9))}
        val head=row();head.addView(smallIcon("nutrition",HabitNutritionCharts.violet(this),23),LinearLayout.LayoutParams(dp(28),dp(25)))
        head.addView(uiText("Protein",13.6f,bold=true).apply{setPadding(dp(2),0,0,0)});protein.addView(head)
        val value=daily(day,"protein");val target=data.target("protein")
        fun concise(v:Double?):String=if(v==null)"—" else number(v,if(v%1.0==0.0)0 else 1)
        val observed=concise(value)
        val remainder=if(target==null)" g" else " / "+concise(target)+" g"
        add(protein,uiText(observed+remainder,30f,bold=true).apply{
            text=android.text.SpannableString(observed+remainder).apply{setSpan(android.text.style.RelativeSizeSpan(.62f),observed.length,length,0);setSpan(android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),observed.length,length,0)}
            contentDescription=if(target==null)observed+" grams" else observed+" grams · Target "+number(target,1)+" g"
        },1)
        NutritionImport.targetProgress(value,target)?.let{percent->
            val bar=FrameLayout(this).apply{background=FitTrackUi.round(this@MainActivity,palette.divider,6);contentDescription="Protein target progress: $percent percent"}
            bar.post{bar.addView(View(this).apply{background=FitTrackUi.round(this@MainActivity,HabitNutritionCharts.violet(this@MainActivity),6)},FrameLayout.LayoutParams((bar.width*percent/100).coerceAtLeast(0),-1))}
            protein.addView(bar,LinearLayout.LayoutParams(-1,dp(14)).apply{topMargin=dp(8)})
            add(protein,uiText("$percent% of target",14f,true),5)
        }
        top.addView(protein,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,nutritionScaledHeight(160),1f));add(content,top,10)
        val bottom=if(stacked)col() else row()
        listOf("carbs" to "Carbs","fat" to "Fat").forEachIndexed{i,(key,title)->
            val tile=nutritionCard().apply{setPadding(dp(if(i==0)20 else 26),dp(6),dp(16),dp(6))}
            val line=row();line.addView(nutritionGlyph(if(key=="fat")"fatFlame" else "grain",nutritionIconTint(key),20),LinearLayout.LayoutParams(dp(26),dp(23)));line.addView(uiText(title,13.5f,bold=true).apply{setPadding(dp(6),0,0,0)});tile.addView(line)
            val amount=daily(day,key)
            val shown=nutritionAmount(amount,"g",if(amount!=null&&amount%1.0==0.0)0 else 1)
            add(tile,uiText(shown,30f,bold=true).apply{val split=shown.indexOf(' ');if(split>0)text=android.text.SpannableString(shown).apply{setSpan(android.text.style.RelativeSizeSpan(.72f),split,length,0);setSpan(android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),split,length,0)}},2)
            val series=(12 downTo 0).map{daily(day.minusDays(it.toLong()),key)}
            tile.addView(HabitNutritionCharts.Bars(this,series,secondary=i==1),LinearLayout.LayoutParams(-1,dp(31)).apply{topMargin=dp(2)})
            tile.contentDescription=title+" · "+nutritionAmount(amount,"g",1)+" · ${series.count{it!=null}} of 13 days recorded"
            bottom.addView(tile,if(stacked)LinearLayout.LayoutParams(-1,-2).apply{if(i==0)bottomMargin=dp(7)} else LinearLayout.LayoutParams(0,-2,1f).apply{if(i==0)marginEnd=dp(6)})
        }
        add(content,bottom,10)
    }
    private fun nutritionDialog(title:String,block:(LinearLayout)->Unit):AlertDialog{
        val body=col().apply{setPadding(dp(if(title=="Meal detail")8 else 10),dp(if(title=="Meal detail")12 else 7),dp(if(title=="Meal detail")8 else 10),dp(if(title=="Meal detail")34 else 8))}
        block(body)
        val sheet=title=="Meal detail"
        lateinit var dialog:AlertDialog
        val behind=content.parent as? ScrollView
        val behindY=behind?.scrollY?:0
        val behindRoot=behind?.parent as? LinearLayout
        val behindHeader=behindRoot?.getChildAt(0)
        val oldScrollForeground=behind?.foreground
        val oldHeaderForeground=behindHeader?.foreground
        if(sheet){
            val handle=View(this).apply{background=FitTrackUi.round(this@MainActivity,palette.secondaryText,5)}
            body.addView(handle,0,LinearLayout.LayoutParams(dp(44),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(9)})
            val head=row()
            head.addView(nutritionGlyph("bowl",palette.text,25),LinearLayout.LayoutParams(dp(30),dp(30)).apply{marginEnd=dp(14)})
            head.addView(uiText("Meal Detail",24f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);contentDescription=title},LinearLayout.LayoutParams(0,-2,1f))
            head.addView(FitTrackUi.iconButton(this,"close","Close"){dialog.dismiss()},LinearLayout.LayoutParams(dp(44),dp(44)))
            body.addView(head,1,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=0})
        }
        val builder=AlertDialog.Builder(this)
        if(!sheet)builder.setTitle(title)
        if(!sheet)builder.setPositiveButton("Close",null)
        if(sheet)behind?.scrollTo(0,0)
        val detailScroll=object:ScrollView(this){
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                if(!sheet){super.onMeasure(widthMeasureSpec,heightMeasureSpec);return}
                val maxHeight=(resources.displayMetrics.heightPixels-dp(if(resources.configuration.screenHeightDp>=720)152 else 55)).coerceAtLeast(dp(180))
                val offered=View.MeasureSpec.getSize(heightMeasureSpec)
                val available=if(View.MeasureSpec.getMode(heightMeasureSpec)==View.MeasureSpec.UNSPECIFIED)maxHeight else minOf(offered,maxHeight)
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(available,View.MeasureSpec.AT_MOST))
            }
        }.apply{addView(body)}
        dialog=builder.setView(detailScroll).show()
        FitScreen.tint(this,dialog)
        if(sheet){
            dialog.window?.setGravity(Gravity.BOTTOM)
            dialog.window?.setDimAmount(0f)
            behind?.foreground=android.graphics.drawable.ColorDrawable(android.graphics.Color.argb(145,0,0,0))
            behindHeader?.foreground=android.graphics.drawable.ColorDrawable(android.graphics.Color.argb(145,0,0,0))
            if(FitTrackTheme.isDark(this))dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(android.graphics.Color.rgb(22,26,34),android.graphics.Color.rgb(4,6,9))).apply{
                val radius=dp(23).toFloat()
                cornerRadii=floatArrayOf(radius,radius,radius,radius,0f,0f,0f,0f)
            })
            val width=resources.displayMetrics.widthPixels-dp(22)
            dialog.window?.setLayout(width,-2)
            dialog.window?.let{w->w.attributes=w.attributes.apply{y=dp(if(resources.configuration.screenHeightDp>=720)102 else 8)}}
            dialog.setOnDismissListener{behind?.foreground=oldScrollForeground;behindHeader?.foreground=oldHeaderForeground;behind?.let{scroll->scroll.post{scroll.scrollTo(0,behindY)}}}
        }
        return dialog
    }
    private fun nutritionValueRow(parent:LinearLayout,title:String,value:String,sub:String?=null){
        val stacked=nutritionStacked()
        val box=(if(stacked)col() else row()).apply{minimumHeight=dp(29);setPadding(dp(3),dp(4),dp(3),dp(4))}
        val left=col()
        left.addView(uiText(title,13.4f).apply{if(title=="Fiber")contentDescription="Dietary fiber"})
        if(!sub.isNullOrBlank())left.addView(uiText(sub,12.5f,true))
        box.addView(left,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1.3f))
        box.addView(uiText(value,13.4f,bold=true).apply{gravity=if(stacked)Gravity.START else Gravity.END},if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
        parent.addView(box);uiLine(parent)
    }
    private fun nutritionAmount(value:Double?,unit:String,digits:Int=1):String =
        value?.takeIf{it.isFinite() && it>=0}?.let{number(it,digits)+" "+unit}?:"—"
    private fun importedNutrients(parent:LinearLayout,meals:List<JSONObject>,showCommon:Boolean=false){
        val extras=meals.map{it.optJSONObject("extras")}
        val supplied=extras.flatMap{it?.keys()?.asSequence()?.toList().orEmpty()}.distinct()
        val common=if(showCommon)listOf("Dietary fiber (g)","Sugar (g)","Sodium (mg)","Cholesterol (mg)","Saturated fat (g)","Trans fat (g)","Omega-3 (g)") else emptyList()
        val keys=(common+supplied.sorted()).distinct()
        if(keys.isEmpty()){
            caption(parent,"No additional nutrients were supplied for these records.")
            return
        }
        keys.forEach{key->
            val values=extras.map{it?.optDouble(key)?.takeIf{n->n.isFinite() && n>=0}}
            val total=NutritionPresentation.nutrientTotal(values)
            val (name,amount)=NutritionPresentation.nutrientDisplay(key,total.value)
            nutritionValueRow(parent,name,amount,if(total.supplied in 1 until total.records)"${total.supplied} of ${total.records} records supplied this value" else null)
        }
    }
    private fun moreNutrition(meals:List<JSONObject>,hasImported:Boolean){
        nutritionDialog("More nutrients"){body->
            add(body,uiText(dateLabel(day),15f,true,true))
            caption(body,if(demoSession && hasImported)"Sample meal records only · Manual sample entries are separate" else if(hasImported)"Imported records only · Manual meals are separate" else "Manual entry records calories and three macros")
            if(meals.isEmpty())caption(body,"No additional nutrient records available.")
            else importedNutrients(body,meals)
            caption(body,"— means the nutrient was not supplied for every selected record.")
        }
    }
    private fun importedMealDetail(meal:JSONObject){
        nutritionDialog("Meal detail"){body->
            val macro=nutritionCard().apply{setPadding(dp(11),dp(10),dp(11),dp(12))}
            val kind=when(meal.optInt("mealType")){1->"Breakfast";2->"Lunch";3->"Dinner";4->"Snack";else->null}
            val stacked=nutritionStacked()
            val info=(if(stacked)col() else row()).apply{gravity=Gravity.TOP}
            val sampleMethod=referenceMealMethod(meal)
            val illustrativeLunch=sampleMethod=="Photo" && meal.optInt("mealType")==2 &&
                meal.optString("sampleIllustration")=="reference-lunch"
            info.addView(FrameLayout(this).apply{
                background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider)
                clipToOutline=true
                val sampleBitmap=if(illustrativeLunch)runCatching{
                    assets.open("demo_reference_lunch.png").use{android.graphics.BitmapFactory.decodeStream(it)}
                }.getOrNull() else null
                if(sampleBitmap!=null)addView(ImageView(this@MainActivity).apply{
                    setImageBitmap(sampleBitmap);scaleType=ImageView.ScaleType.CENTER_CROP
                    contentDescription="Illustrative demo lunch photo, not a real meal record"
                },FrameLayout.LayoutParams(-1,-1))
                else addView(smallIcon("bowl",palette.accent,35),FrameLayout.LayoutParams(-1,-1))
            },LinearLayout.LayoutParams(dp(76),dp(73)).apply{if(stacked)bottomMargin=dp(6) else marginEnd=dp(12)})
            val texts=col().apply{setPadding(0,0,0,0)}
            texts.addView(uiText(meal.optString("name").ifBlank{"Nutrition record"},20f,bold=true))
            val dateTime=row()
            dateTime.addView(smallIcon("calendar",palette.text,14),LinearLayout.LayoutParams(dp(16),dp(16)).apply{marginEnd=dp(5)})
            dateTime.addView(uiText(nutritionDisplayDate(day),12f))
            val time=mealTime(meal)
            texts.addView(dateTime,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            if(time.isNotBlank()){
                val timeRow=row()
                timeRow.addView(HabitNutritionCharts.Symbol(this,"clock",palette.text),LinearLayout.LayoutParams(dp(16),dp(16)).apply{marginEnd=dp(5)})
                timeRow.addView(uiText(time,12f))
                texts.addView(timeRow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            }
            val sourceRow=row()
            sourceRow.addView(if(sampleMethod=="Photo")HabitNutritionCharts.Symbol(this,"photo",palette.text) else smallIcon("nutrition",palette.text,14),LinearLayout.LayoutParams(dp(16),dp(16)).apply{marginEnd=dp(5)})
            sourceRow.addView(uiText(if(sampleMethod!=null)"$sampleMethod · Demo" else listOfNotNull(kind,writerName(meal.optString("source"),true)).joinToString(" · "),12f))
            texts.addView(sourceRow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            info.addView(texts,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f));macro.addView(info);uiLine(macro)
            val values=(if(stacked)col() else row()).apply{setPadding(dp(3),dp(11),0,dp(3))}
            listOf("calories" to "Calories","protein" to "Protein","carbs" to "Carbs","fat" to "Fat").forEach{(key,name)->
                val tint=nutritionIconTint(key)
                nutritionMetric(values,name,nutritionAmount(meal.optDouble(key),if(key=="calories")"kcal" else "g",if(key=="calories" || (sampleMethod!=null && meal.optDouble(key)%1.0==0.0))0 else 1),when(key){"fat"->"water";"carbs"->"grain";"calories"->"flame";else->"nutrition"},true,iconTint=tint)
            }
            macro.addView(values);add(body,macro,8)
            add(body,uiText("More Nutrients",16.5f,bold=true).apply{setPadding(dp(8),0,0,0);contentDescription="More nutrients"},5)
            val extras=nutritionCard().apply{setPadding(dp(21),dp(3),dp(13),dp(3))};importedNutrients(extras,listOf(meal),true);add(body,extras,5)
        }
    }
    private fun manualMealDetail(meal:LocalLog)=manualRecordDetail(meal)
    private fun nutritionMealRow(title:String,subtitle:String,energy:String,icon:String="nutrition",click:()->Unit){
        val line=row().apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,10,palette.divider)
            setPadding(dp(10),dp(6),dp(8),dp(6));minimumHeight=dp(44)
            isClickable=true;isFocusable=true;setOnClickListener{click()}
        }
        line.addView(nutritionGlyph(icon,palette.text,23),LinearLayout.LayoutParams(dp(32),dp(32)).apply{marginEnd=dp(10)})
        val texts=col().apply{addView(uiText(title,13.5f,bold=true));addView(uiText(subtitle,11.2f,true));if(nutritionStacked())addView(uiText(energy,14.5f,bold=true))}
        line.addView(texts,LinearLayout.LayoutParams(0,-2,1f))
        if(!nutritionStacked())line.addView(uiText(energy,14.5f,bold=true).apply{maxWidth=dp(104);gravity=Gravity.END})
        line.addView(FitTrackUi.iconButton(this,"chevron","Meal detail",click),LinearLayout.LayoutParams(dp(36),dp(38)))
        add(content,line,4);(line.layoutParams as LinearLayout.LayoutParams).marginStart=dp(2)
    }
    private fun nutritionOptions(meals:List<JSONObject>,hasImported:Boolean){
        AlertDialog.Builder(this).setTitle("Nutrition options").setItems(arrayOf("Nutrition sources","More nutrients")){_,i->
            when(i){0->nutritionSources();1->moreNutrition(meals,hasImported)}
        }.setNegativeButton("Close",null).show().also{FitScreen.tint(this,it)}
    }
    /** A single in-place manual meal form; no intermediate choice or navigation page. */
    private fun showMealEntryDialog(entryDate:LocalDate){
        if(mealEntryDialog?.isShowing==true)return
        mealPhoto=null
        val dialog=android.app.Dialog(this)
        mealEntryDialog=dialog
        dialog.setOwnerActivity(this)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        val root=object:LinearLayout(this){
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                val offered=View.MeasureSpec.getSize(heightMeasureSpec)
                val limit=(resources.displayMetrics.heightPixels*.85f).toInt().coerceAtLeast(dp(220))
                val height=if(View.MeasureSpec.getMode(heightMeasureSpec)==View.MeasureSpec.UNSPECIFIED)limit else minOf(limit,offered)
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST))
            }
        }.apply{
            orientation=LinearLayout.VERTICAL
            background=FitTrackUi.round(this@MainActivity,palette.surface,20,palette.divider)
            setPadding(dp(15),dp(15),dp(15),dp(13))
            isFocusableInTouchMode=true
        }
        val heading=row().apply{gravity=Gravity.CENTER_VERTICAL}
        heading.addView(FrameLayout(this).apply{
            background=FitTrackUi.round(this@MainActivity,palette.elevated,12)
            addView(nutritionGlyph("bowl",palette.accent,24),FrameLayout.LayoutParams(dp(30),dp(30),Gravity.CENTER))
        },LinearLayout.LayoutParams(dp(44),dp(44)).apply{marginEnd=dp(10)})
        val titles=col().apply{
            addView(uiText("Add Meal",22f,bold=true))
            addView(uiText("Manual entry",12.5f,true))
        }
        heading.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(heading)
        val dateRow=row().apply{
            setPadding(dp(2),dp(6),dp(2),dp(2))
            addView(smallIcon("calendar",palette.secondaryText,17),LinearLayout.LayoutParams(dp(22),dp(22)).apply{marginEnd=dp(5)})
            addView(uiText(dateLabel(entryDate),13.5f,true),LinearLayout.LayoutParams(0,-2,1f))
            contentDescription="Meal date · "+dateLabel(entryDate)
        }
        root.addView(dateRow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        uiLine(root)
        val scroll=ScrollView(this).apply{isVerticalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS}
        val body=col().apply{setPadding(0,dp(10),0,dp(8))}
        scroll.addView(body)
        root.addView(scroll,LinearLayout.LayoutParams(-1,-2,1f))
        fun outlinedInput(title:String,initial:String,numeric:Boolean,id:Int)=field(title,initial,numeric).apply{
            this.id=id
            hint=if(numeric)"Optional" else "e.g. Lunch"
            textSize=16f;minHeight=dp(48);minimumHeight=dp(48)
            setPadding(dp(10),dp(7),dp(10),dp(7))
            if(!numeric)inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background=android.graphics.drawable.StateListDrawable().apply{
                addState(intArrayOf(android.R.attr.state_focused),FitTrackUi.round(this@MainActivity,palette.elevated,11,palette.accent))
                addState(intArrayOf(),FitTrackUi.round(this@MainActivity,palette.elevated,11,palette.divider))
            }
        }
        fun inputBlock(title:String,input:EditText)=col().apply{
            addView(uiText(title,13.5f,bold=true),LinearLayout.LayoutParams(-1,-2))
            addView(input,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        }
        val name=outlinedInput("Meal name","Meal",false,901)
        body.addView(inputBlock("Meal name",name))
        val fields=linkedMapOf("calories" to "Energy (kcal)","protein" to "Protein (g)","carbs" to "Carbohydrates (g)","fat" to "Fat (g)")
        val inputs=fields.entries.mapIndexed{i,(key,title)->key to outlinedInput(title,"",true,902+i)}.toMap()
        // A compact two-column form on typical phones; a single column keeps
        // the field labels readable at narrow widths or larger accessibility text.
        val columns=if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)2 else 1
        fields.keys.toList().chunked(columns).forEach{keys->
            val line=row().apply{gravity=Gravity.TOP}
            keys.forEachIndexed{i,key->
                line.addView(inputBlock(fields.getValue(key),inputs.getValue(key)),LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(9)})
            }
            body.addView(line,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        }
        body.addView(uiText("Enter at least one value. Leave unknown nutrients blank.",12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        val attach=row().apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.elevated,11,palette.divider)
            minimumHeight=dp(48);setPadding(dp(10),dp(7),dp(10),dp(7))
            addView(HabitNutritionCharts.Symbol(this@MainActivity,"photo",palette.accent),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginEnd=dp(8)})
            val label=uiText("Add Meal Photo",14f,bold=true)
            photoLabel=label
            addView(label,LinearLayout.LayoutParams(0,-2,1f))
            contentDescription="Add Meal Photo";isClickable=true;isFocusable=true
            setOnClickListener{
                if(demoSession)Demo.blocked(this@MainActivity) else {
                    mealPhotoRequestDialog=dialog
                    photoPicker.launch("image/*")
                }
            }
        }
        body.addView(attach,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        uiLine(root)
        val buttons=row().apply{setPadding(0,dp(10),0,0)}
        buttons.addView(action("Cancel"){dialog.dismiss()}.apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
        },LinearLayout.LayoutParams(0,-2,1f))
        buttons.addView(action("Save entry") save@{
            val values=mutableMapOf<String,Double>()
            if(name.text.isBlank()){name.error="Enter a name";name.requestFocus();return@save}
            for((key,input) in inputs){
                val raw=input.text.toString().trim()
                if(raw.isEmpty())continue
                val n=raw.replace(',','.').toDoubleOrNull()
                if(n==null||!n.isFinite()||n<0){
                    input.error="Check "+fields.getValue(key);input.requestFocus();return@save
                }
                values[key]=n
            }
            if(values.isEmpty()){
                inputs.values.first().apply{error="Add a value";requestFocus()};return@save
            }
            val id=runCatching{data.saveLog("food",name.text.toString().trim(),values,entryDate)}
                .getOrElse{toast("Could not save meal");return@save}
            var photoFailed=false
            mealPhoto?.let{bitmap->
                val target=photoFile(id)
                val temp=java.io.File(target.parentFile,target.name+".tmp")
                runCatching{
                    temp.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it))}
                    check(temp.renameTo(target))
                }.onFailure{temp.delete();photoFailed=true}
            }
            dialog.dismiss()
            render()
            toast(if(photoFailed)"Meal saved without photo" else "Saved on this phone")
        }.apply{
            setTextColor(palette.background)
            background=FitTrackUi.ripple(this@MainActivity,palette.accent,12)
        },LinearLayout.LayoutParams(0,-2,1.15f).apply{marginStart=dp(8)})
        FitScreen.compactDialogActions(this,buttons,(0 until buttons.childCount).map{buttons.getChildAt(it) as TextView})
        root.addView(buttons)
        dialog.setContentView(root)
        dialog.setOnDismissListener{
            if(mealEntryDialog===dialog){
                mealEntryDialog=null;mealPhoto=null;photoLabel=null
            }
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root.requestFocus()
        dialog.show()
        dialog.window?.apply{
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout(minOf(resources.displayMetrics.widthPixels-dp(28),dp(520)),-2)
        }
    }
    private fun nutrition() {
        if(day.isAfter(Demo.today(this@MainActivity)))day=Demo.today(this@MainActivity)
        add(content,uiText("Nutrition",33f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);textScaleX=1.07f;setPadding(dp(7),0,0,0)},9)
        nutritionTabs()
        if(nutritionPeriod==0)nutritionDay() else nutritionCalendar()
        val sample=Demo.enabled(this)
        val meals=importedMeals(day)
        val localMeals=scenarioLogs("breakfast").filter{it.date==day.toString() && it.kind=="food"}
        val importedDay=daysJson().optJSONObject(day.toString())
        val hasImported=NutritionImport.hasCachedNutrition(importedDay,nutritionPreference())
        val origin=meals.firstOrNull()?.optString("source")?.takeIf{it.isNotBlank()}
            ?:NutritionImport.keys.firstOrNull{synced(day,it)!=null}?.let{importedDay?.optString(it+"Source")}.orEmpty()
        val hiddenCachedRecords=NutritionImport.cachedMeals(importedDay,null).size>meals.size ||
            NutritionImport.keys.any{NutritionImport.cachedValue(importedDay,it,null)!=null && synced(day,it)==null}
        val status=runCatching{JSONObject(syncPrefs.getString("availability","{}").orEmpty()).optString("nutrition")}.getOrDefault("")
        val read=syncPrefs.getLong("nutrition_read",0L)
        val badge=when{
            sample->"Demo meals"
            busy->"Refreshing meals…"
            HealthConnectClient.getSdkStatus(this)!=HealthConnectClient.SDK_AVAILABLE->"Health Connect unavailable"
            status!="ok"->NutritionImport.statusLabel(status)
            hasImported->writerName(origin,true)
            localMeals.isNotEmpty()->"Manual meals"
            else->"No imported meals"
        }
        if(nutritionPeriod==1)return
        nutritionMacroCards()
        val mealHeading=row().apply{setPadding(dp(8),0,dp(4),0);translationY=-dp(3).toFloat()}
        mealHeading.addView(uiText("Meals",20f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
        mealHeading.addView(uiText(nutritionAmount(daily(day,"calories"),"kcal",0),17f,bold=true))
        add(content,mealHeading,9)
        if(!sample)caption(content,badge)
        if(!sample && read>0L)caption(content,"Last read · "+FitTrackDisplayFormat.dateTime(this@MainActivity,Instant.ofEpochMilli(read).atZone(ZoneId.systemDefault()).toLocalDateTime(),"d MMM","HH:mm",", ",Locale.getDefault()))
        if(!sample && status!="ok" && hasImported)caption(content,"Showing previously read records.")
        if(!sample && hiddenCachedRecords)caption(content,"Cached records from another writer are hidden by your source selection.")
        if(hasImported && localMeals.isNotEmpty())caption(content,if(sample)"Sample meal totals only · Manual sample entries listed separately" else "Imported totals only · Manual meals listed separately")
        if(hasImported && NutritionImport.keys.any{synced(day,it)==null})caption(content,"— means a value was not shared for every record.")
        else if(!hasImported && localMeals.isNotEmpty() && NutritionImport.keys.any{daily(day,it)==null})caption(content,"— means a value was not entered for every meal.")
        if(!hasImported && localMeals.isEmpty() && !busy)caption(content,"No meals for this day. Check Nutrition sources or add a meal manually.")
        meals.forEach{meal->
            val mealKind=when(meal.optInt("mealType")){1->"Breakfast";2->"Lunch";3->"Dinner";4->"Snack";else->""}
            val sampleMethod=referenceMealMethod(meal)
            val subtitle=if(sampleMethod!=null)listOf(mealTime(meal),sampleMethod).filter{it.isNotBlank()}.joinToString(" · ")
                else listOf(mealKind,mealTime(meal),writerName(meal.optString("source"),true)).filter{it.isNotBlank()}.joinToString(" · ")
            nutritionMealRow(meal.optString("name").ifBlank{"Nutrition record"},subtitle,
                nutritionAmount(meal.optDouble("calories"),"kcal",0),when(mealKind){"Breakfast"->"coffee";"Lunch"->"bowl";"Dinner"->"dinner";"Snack"->"apple";else->"nutrition"}){importedMealDetail(meal)}
        }
        if(localMeals.isNotEmpty())add(content,uiText("Manual meals",12f,true))
        localMeals.forEach { meal ->
            nutritionMealRow(meal.title,if(demoSession)"Sample manual entry" else "Manual entry",nutritionAmount(meal.values["calories"],"kcal",0)){manualMealDetail(meal)}
        }
        val mealActions=row()
        mealActions.addView(nutritionAction("＋ Add Meal"){showMealEntryDialog(day)}.apply{
            minimumHeight=dp(46);contentDescription="Add meal";typeface=FitTrackUi.sans(this@MainActivity,false)
            background=HabitNutritionCharts.slate(this@MainActivity,10,true,true)
        },LinearLayout.LayoutParams(0,-2,1f))
        mealActions.addView(nutritionAction("More"){nutritionOptions(meals,hasImported)}.apply{
            minimumHeight=dp(46);minWidth=dp(64);contentDescription="Nutrition options"
        },LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(7)})
        add(content,mealActions,7)
    }
    private var sleepPeriod=0

    private fun sleepRawReading(date:LocalDate)=s24Daily(date,"sleepHours",demoSession)
    private fun sleepTarget()=data.sleepGoalRange().minimum
    private fun sleepGoalMet(duration:Double?,goal:SleepGoalRange) = goal.contains(duration)
    private fun sleepRecordedStatus(date:LocalDate,reading:S24Daily?,goal:SleepGoalRange):String {
        val status=goal.status(reading?.amount)
        if(!demoSession&&status=="Below goal"&&reading!=null&&date<Demo.today(this)&&reading.writer!="Manual"){
            val close=date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if((daysJson().optJSONObject(date.toString())?.optLong("sleepHoursUpdatedAt",0L)?:0L)<close)return "Partial data"
        }
        return status
    }

    private fun editSleepGoal(){
        val initial=data.sleepGoalRange()
        val minimum=field("Minimum sleep (hours)",initial.minimum.toString())
        val maximum=field("Maximum sleep (hours)",initial.maximum.toString())
        val form=col().apply{
            setPadding(dp(19),dp(10),dp(19),dp(12))
            addView(uiText("Set your daily sleep range in hours.",15f,bold=true))
            addView(uiText("For example, 7–9 hours. Both bounds are included.",13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            addView(minimum,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
            addView(maximum,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        val popup=AlertDialog.Builder(this).setTitle("Sleep goal").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
        FitScreen.tint(this,popup)
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val low=minimum.text.toString().trim().replace(',','.').toDoubleOrNull()
            val high=maximum.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(low==null||high==null||!SleepGoalRange.valid(low,high)){
                maximum.error="Enter a range with 0 < minimum < maximum ≤ 24"
                maximum.requestFocus();return@setOnClickListener
            }
            data.setSleepGoalRange(SleepGoalRange(low,high))
            popup.dismiss();render();toast("Sleep goal updated")
        }
    }

    private fun sleepDayNavigation(){
        val today=Demo.today(this)
        val nav=row()
        nav.addView(nutritionAction("‹"){day=day.minusDays(1);render()}.apply{
            contentDescription="Previous sleep day";minimumHeight=dp(44)
        },LinearLayout.LayoutParams(dp(45),-2))
        val dateButton=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(44);setPadding(dp(5),dp(4),dp(5),dp(4))
            contentDescription="Choose sleep date · "+dateLabel(day);isClickable=true;isFocusable=true
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
            addView(smallIcon("calendar",palette.text,17),LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginEnd=dp(5)})
            addView(uiText(nutritionDisplayDate(day),14.5f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            setOnClickListener{
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->day=LocalDate.of(y,m+1,d);render()},day.year,day.monthValue-1,day.dayOfMonth)
                    .apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity)}.show()
            }
        }
        nav.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(7),0,dp(7),0)})
        nav.addView(nutritionAction("›"){if(day<today){day=day.plusDays(1);render()}}.apply{
            contentDescription="Next sleep day";isEnabled=day<today;minimumHeight=dp(44)
        },LinearLayout.LayoutParams(dp(45),-2))
        s24Place(content,nav,topPx=14,insetPx=7)
    }

    private fun sleepDaily(){
        sleepDayNavigation()
        val raw=sleepRawReading(day)
        val current=raw?.takeIf{it.amount.isFinite()&&it.amount in 0.0..24.0}
        val goal=data.sleepGoalRange()
        val met=sleepGoalMet(current?.amount,goal)
        val status=when{
            raw!=null&&current==null->"Check recorded duration"
            else->sleepRecordedStatus(day,current,goal)
        }
        val ringSize=dp(minOf(190,(resources.configuration.screenWidthDp-96)*58/100).coerceAtLeast(125))
        val hero=nutritionCard().apply{
            gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(12),dp(10),dp(12),dp(12))
            val ring=FrameLayout(this@MainActivity)
            ring.addView(HabitNutritionCharts.Ring(this@MainActivity,NutritionImport.targetProgress(current?.amount,goal.minimum)),FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(smallIcon("moonstar",s24Violet,21),LinearLayout.LayoutParams(dp(24),dp(24)))
                addView(uiText("Sleep Duration",12.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                addView(uiText(current?.let{s24SleepAmount(it.amount)}?:"—",26f,bold=true).apply{
                    gravity=Gravity.CENTER;maxLines=1
                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(16,26,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                },LinearLayout.LayoutParams(-1,nutritionScaledHeight(35)))
            }
            ring.addView(center,FrameLayout.LayoutParams(-1,-1))
            ring.contentDescription="Sleep Duration · "+(current?.let{s24SleepAmount(it.amount)}?:"No valid recorded duration")+
                " · Target "+goal.label+" · $status"
            if(raw!=null){
                ring.isClickable=true;ring.isFocusable=true
                ring.contentDescription="${ring.contentDescription} · View sleep records"
                ring.setOnClickListener{s24DailyDetails(day,"sleepHours",::s24SleepAmount)}
            }
            addView(row().apply{
                gravity=Gravity.CENTER_VERTICAL
                addView(ring,LinearLayout.LayoutParams(ringSize,ringSize).apply{marginEnd=dp(11)})
                addView(col().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    addView(uiText("Sleep goal",13.5f,true))
                    addView(uiText(goal.label,23f,bold=true))
                    addView(uiText(status,13.5f,bold=true).apply{
                        setTextColor(if(met)palette.success else if(current!=null&&status!="Partial data")palette.missed else palette.secondaryText)
                    },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
                },LinearLayout.LayoutParams(0,-2,1f))
            },LinearLayout.LayoutParams(-1,-2))
            current?.let{addView(uiText("Source: "+it.writer,12.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})}
            if(current!=null&&current.writer!="Manual"&&synced(day,"sleepHours")!=null){
                addView(uiText("Daily total only; sleep start and end times were not shared.",11.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            }
            val actions=row()
            actions.addView(s24Action("Manual Log","Manual Log","edit",compact=true){logDialog("sleep")}.apply{minimumHeight=dp(48)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)})
            actions.addView(s24Action("Sleep Goal","Sleep Goal","goal",compact=true){editSleepGoal()}.apply{minimumHeight=dp(48)},LinearLayout.LayoutParams(0,-2,1f))
            addView(actions,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
        }
        s24Place(content,hero,topPx=18,insetPx=7)
        // History and manual records remain stored; the monthly selected-day
        // summary and Settings entry manager retain access, without duplicating
        // the daily dashboard's overview.
    }

    /** Filled red cross, matching the diameter and line weight of Nutrition's recorded marker. */
    private fun sleepMissedMarker():View=object:View(this){
        private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:android.graphics.Canvas){
            val scale=minOf(width,height)/24f;if(scale<=0f)return
            c.save();c.translate((width-24f*scale)/2f,(height-24f*scale)/2f);c.scale(scale,scale)
            pen.style=android.graphics.Paint.Style.FILL;pen.color=palette.missed;c.drawCircle(12f,12f,10.5f,pen)
            pen.style=android.graphics.Paint.Style.STROKE;pen.color=palette.background;pen.strokeWidth=2f
            pen.strokeCap=android.graphics.Paint.Cap.ROUND
            c.drawLine(8f,8f,16f,16f,pen);c.drawLine(16f,8f,8f,16f,pen);c.restore()
        }
    }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
    private fun sleepMonthly(){
        val today=Demo.today(this)
        val month=java.time.YearMonth.from(day)
        val dates=(1..month.lengthOfMonth()).map{month.atDay(it)}
        val elapsed=dates.filter{it<=today}
        val raw=elapsed.associateWith(::sleepRawReading)
        val readings=raw.mapValues{(_,entry)->entry?.takeIf{it.amount.isFinite()&&it.amount in 0.0..24.0}}
        val durations=readings.values.mapNotNull{it?.amount}
        val goal=data.sleepGoalRange()
        val met=durations.count{sleepGoalMet(it,goal)}
        val avg=durations.takeIf{it.isNotEmpty()}?.average()
        val overview=nutritionCard().apply{
            val header=if(nutritionStacked())col() else row()
            header.addView(uiText("Monthly overview",15.5f,bold=true),if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            val fmt=DateTimeFormatter.ofPattern("MMM d",Locale.US)
            header.addView(uiText(month.atDay(1).format(fmt)+" – "+minOf(today,month.atEndOfMonth()).format(fmt),12f,true))
            addView(header)
            val tiles=if(nutritionStacked())col() else row().apply{gravity=Gravity.TOP}
            nutritionMetric(tiles,"Average sleep",avg?.let(::s24SleepAmount)?:"—","sleepbed",valueSize=22f,iconTint=s24Violet)
            nutritionMetric(tiles,"Days with records","${durations.size}/${elapsed.size}","calendar",valueSize=22f)
            nutritionMetric(tiles,"Sleep goal",goal.label,"goal",valueSize=22f)
            add(this,tiles,7)
            val score=when{
                durations.isEmpty()->"No recorded days to evaluate"
                else->"Goal met days · $met of ${durations.size} recorded days"
            }
            addView(uiText(score,14.5f,bold=true).apply{setTextColor(if(met>0)palette.success else palette.secondaryText)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
        }
        s24Place(content,overview,topPx=16,insetPx=7)
        fun navigateMonth(delta:Long){
            val next=month.plusMonths(delta)
            if(next>java.time.YearMonth.from(today))return
            day=minOf(today,next.atDay(minOf(day.dayOfMonth,next.lengthOfMonth())));render()
        }
        val calendar=nutritionCard().apply{
            val header=row()
            header.addView(nutritionAction("‹"){navigateMonth(-1)}.apply{contentDescription="Previous sleep month";minimumHeight=dp(44)},LinearLayout.LayoutParams(dp(45),-2))
            header.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),16f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            header.addView(nutritionAction("›"){navigateMonth(1)}.apply{contentDescription="Next sleep month";isEnabled=month<java.time.YearMonth.from(today);minimumHeight=dp(44)},LinearLayout.LayoutParams(dp(45),-2))
            addView(header)
            val headings=row()
            listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach{title->headings.addView(uiText(title,11f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(25)},LinearLayout.LayoutParams(0,-2,1f))}
            addView(headings,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value%7){null}+dates
            cells.chunked(7).forEach{week->
                val line=row()
                repeat(7){i->
                    val date=week.getOrNull(i)
                    val tile=col().apply{
                        gravity=Gravity.CENTER;setPadding(dp(1),dp(1),dp(1),dp(1))
                        if(date!=null){
                            val future=date>today
                            val entry=readings[date]
                            val duration=entry?.amount
                            val achieved=sleepGoalMet(duration,goal)
                            val selected=date==day
                            val status=when{
                                future->"Future day"
                                duration==null&&raw[date]!=null->"Invalid daily total"
                                duration==null->"No record"
                                else->sleepRecordedStatus(date,entry,goal)
                            }
                            if(selected)background=GradientDrawable().apply{
                                setColor(palette.surface);cornerRadius=dp(10).toFloat();setStroke(dp(2),palette.accent)
                            }
                            addView(uiText(date.dayOfMonth.toString(),13f,future,bold=selected).apply{gravity=Gravity.CENTER})
                            val marker=when{
                                future->View(this@MainActivity)
                                duration==null||status=="Partial data"->HabitNutritionCharts.Symbol(this@MainActivity,"dot",palette.secondaryText)
                                achieved->HabitNutritionCharts.Symbol(this@MainActivity,"recorded",palette.success)
                                else->sleepMissedMarker()
                            }
                            addView(marker,LinearLayout.LayoutParams(dp(19),dp(19)))
                            contentDescription=dateLabel(date)+" · "+(duration?.let{s24SleepAmount(it)+" · "}?: "")+status
                            isSelected=selected
                            if(!future){isFocusable=true;isClickable=true;setOnClickListener{day=date;render()}}
                        }
                    }
                    line.addView(tile,LinearLayout.LayoutParams(0,nutritionScaledHeight(45),1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
                }
                addView(line)
            }
            val legend=if(nutritionStacked())col() else row()
            val keys=listOf(Triple("✓","Goal met",palette.success),Triple("×","Outside range",palette.missed),Triple("—","Unknown",palette.secondaryText))
            keys.forEach{(symbol,label,tone)->
                val key=row().apply{
                    gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(28)
                    val marker=when(symbol){
                        "✓"->HabitNutritionCharts.Symbol(this@MainActivity,"recorded",tone)
                        "×"->sleepMissedMarker()
                        else->HabitNutritionCharts.Symbol(this@MainActivity,"dot",tone)
                    }
                    addView(marker,LinearLayout.LayoutParams(dp(19),dp(19)))
                    addView(uiText(label,11.5f,true),LinearLayout.LayoutParams(0,-2,1f))
                }
                legend.addView(key,if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            }
            addView(legend,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            addView(uiText("Future dates are inactive. Tap a date for recorded duration.",11.5f,true))
        }
        s24Place(content,calendar,topPx=18,insetPx=7)
        val selected=readings[day]
        val detail=nutritionCard().apply{
            addView(uiText("Selected day: "+nutritionDisplayDate(day),15.5f,bold=true))
            addView(uiText(selected?.let{s24SleepAmount(it.amount)}?:if(raw[day]!=null)"Check recorded duration" else "No recorded duration",26f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            selected?.let{entry->addView(uiText(sleepRecordedStatus(day,entry,goal)+" · "+entry.writer,13f,true))}
        }
        s24Place(content,detail,topPx=18,insetPx=7)
    }

    private fun sleep(){
        if(day.isAfter(Demo.today(this)))day=Demo.today(this)
        s24PageTitle("Sleep",if(sleepPeriod==0)nutritionDisplayDate(day) else java.time.YearMonth.from(day).format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.US)),backIcon=false,size=30f)
        val tabs=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider);setPadding(dp(3),dp(3),dp(3),dp(3))}
        listOf("Daily","Monthly").forEachIndexed{i,label->
            tabs.addView(nutritionAction(label){sleepPeriod=i;render()}.apply{
                isSelected=i==sleepPeriod;contentDescription=label
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
                setTextColor(if(isSelected)palette.background else palette.text)
                typeface=FitTrackUi.sans(this@MainActivity,isSelected)
            },LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(3)})
        }
        s24Place(content,tabs,topPx=14,insetPx=7)
        if(sleepPeriod==0)sleepDaily() else sleepMonthly()
    }
    private val analyticKeys=linkedMapOf("Manual weight" to "manualWeight","Health Connect weight" to "weight","Health Connect body fat" to "bodyFat","Exercise (minutes)" to "exerciseMinutes","Steps" to "steps","Calories" to "calories","Protein intake" to "protein","Sleep" to "sleepHours","Water intake (L)" to "water")
    private fun series(name:String,days:Int):List<Pair<LocalDate,Double>> {
        val now=Demo.today(this@MainActivity)
        if(name in ScaleHistory.units) return scaleDailySeries(ScaleHistory.read(this),name,now,days)
        val key=analyticKeys[name] ?: return emptyList()
        return (days-1 downTo 0).mapNotNull { offset -> val d=now.minusDays(offset.toLong());daily(d,key)?.let { d to it } }
    }
    private var weightSource=0
    private fun comparison(points:List<Pair<LocalDate,Double>>,unit:String):String{
        if(points.size<2)return "—"
        val diff=points.last().second-points.first().second
        if(diff==0.0)return "Unchanged"
        return (if(diff>0)"↑ " else "↓ ")+String.format(Locale.US,"%+.2f",diff)+" "+if(unit=="%")"pp" else unit
    }
    private var analyticsEnd:LocalDate?=null
    private var analyticsRange=30
    private fun analyticsSeries(name:String,days:Int,end:LocalDate):List<Pair<LocalDate,Double>>{
        if(name in ScaleHistory.units)return scaleDailySeries(ScaleHistory.read(this),name,end,days).filter{it.second.isFinite()}
        val key=analyticKeys[name]?:return emptyList()
        return (days-1 downTo 0).mapNotNull{offset->
            val date=end.minusDays(offset.toLong())
            timelineDailyReading(date,key)?.first?.let{date to it}
        }
    }
    private fun analytics(){
        val today=Demo.today(this@MainActivity)
        val end=(analyticsEnd?:today).coerceAtMost(today)
        val weightNames=listOf("Weight","Health Connect weight","Manual weight")
        val primary=listOf("Steps","Calories","Protein intake","Water intake (L)","Sleep","Exercise (minutes)","Weight")
        val options=(primary+(ScaleHistory.units.keys+analyticKeys.keys).filterNot{it in weightNames.drop(1)}).distinct()
        if(metric !in options)metric="Steps"
        val ranges=listOf(7,30,90,365)
        if(analyticsRange !in ranges)analyticsRange=30
        val reportsAction=s24Action("Reports","Open reports","report",compact=true){
            range=if(analyticsRange==7)7 else 30;reportEnd=end;open("Reports")
        }.apply{minimumHeight=dp(48)}
        val wide=resources.configuration.screenWidthDp>=380&&resources.configuration.fontScale<=1.15f
        s24PageTitle("Day Summary",dateLabel(end),size=28f,extra=if(wide)reportsAction else null)
        if(!wide)add(content,row().apply{gravity=Gravity.END;addView(reportsAction,LinearLayout.LayoutParams(-2,-2))},5)
        // One full-width dropdown replaces the old horizontal metric rail.
        val selector=row().apply{
            gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(56);setPadding(dp(12),dp(7),dp(12),dp(7))
            background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
            addView(smallIcon("analytics",palette.accent,23),LinearLayout.LayoutParams(dp(34),dp(34)).apply{marginEnd=dp(9)})
            addView(col().apply{
                addView(uiText("Metric",12f,true))
                addView(uiText(metric,17f,bold=true))
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(smallIcon("chevron",palette.secondaryText,19).apply{rotation=90f},LinearLayout.LayoutParams(dp(26),dp(26)))
            isClickable=true;isFocusable=true;contentDescription="Select day summary metric, $metric"
            setOnClickListener{
                AlertDialog.Builder(this@MainActivity).setTitle("Select metric")
                    .setSingleChoiceItems(options.toTypedArray(),options.indexOf(metric)){dialog,index->
                        dialog.dismiss();metric=options[index];render()
                    }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this@MainActivity,it)}
            }
        }
        add(content,selector,9)
        if(metric=="Weight")tabs(listOf("HB-411","Health Connect","Manual"),weightSource){weightSource=it;render()}
        tabs(listOf("7D","30D","90D","1Y"),ranges.indexOf(analyticsRange)){analyticsRange=ranges[it];render()}
        val seriesName=if(metric=="Weight")weightNames[weightSource] else metric
        val start=end.minusDays(analyticsRange.toLong()-1)
        val points=analyticsSeries(seriesName,analyticsRange,end)
        val unit=if(seriesName=="Steps")"steps" else unitFor(seriesName)
        fun reading(value:Double)=when(seriesName){
            "Steps","Calories","Exercise (minutes)"->simpleValue(value,unit,0)
            "Sleep"->s24SleepAmount(value)
            else->simpleValue(value,unit,1)
        }
        card{
            addView(uiText("$metric trend",20f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)})
            addView(uiText(start.format(DateTimeFormatter.ofPattern("d MMM yyyy",Locale.US))+" – "+end.format(DateTimeFormatter.ofPattern("d MMM yyyy",Locale.US)),13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            if(points.isEmpty()){
                caption(this,when(seriesName){
                    "Manual weight"->"Log a manual weight or choose another period."
                    "Health Connect weight"->"Check weight permissions and refresh Health Connect, or choose another period."
                    "Weight"->"Choose another source or save a completed HB-411 reading."
                    else->"No recorded values in this period."
                })
                addView(uiText("0 of $analyticsRange days recorded",14f,true))
            }else{
                val newest=points.last()
                addView(uiText(reading(newest.second),29f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
                addView(uiText("Latest · "+dateLabel(newest.first),13.5f,true))
                if(points.size>1)addView(uiText(comparison(points,unit),14f,bold=true).apply{setTextColor(palette.accent)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                addView(Trend(points,start,end),LinearLayout.LayoutParams(-1,dp(if(resources.configuration.fontScale>1.25f)255 else 225)).apply{topMargin=dp(8)})
                addView(uiText("Daily average "+reading(points.map{it.second}.average()),14f,bold=true))
                addView(uiText("${points.size} of $analyticsRange days recorded",13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            }
        }
        if(seriesName=="Weight"){
            val comparisons=listOf("Body fat","Muscle","BMI").map{it to analyticsSeries(it,analyticsRange,end)}.filter{it.second.isNotEmpty()}
            if(comparisons.isNotEmpty())card{
                comparisons.forEachIndexed{i,(name,values)->
                    if(i>0)uiLine(this)
                    val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
                    val line=(if(compact)row() else col()).apply{minimumHeight=dp(56);setPadding(0,dp(4),0,dp(4))}
                    val lead=col().apply{
                        addView(uiText(name,15f,bold=true))
                        addView(uiText(values.last().first.toString(),13f,true))
                    }
                    if(compact)line.addView(lead,LinearLayout.LayoutParams(0,-2,1f)) else add(line,lead)
                    val right=col().apply{
                        addView(uiText(number(values.last().second)+" "+unitFor(name),17f,bold=true))
                        if(values.size>1)addView(uiText(comparison(values,unitFor(name)),14f,true))
                        if(compact)gravity=Gravity.END
                    }
                    line.addView(right,LinearLayout.LayoutParams(if(compact)-2 else -1,-2))
                    line.setOnClickListener{metric=name;render()};line.isFocusable=true
                    addView(line)
                }
            }
        }
        caption(content,"Changes compare first and last recorded days. Missing days are not treated as zero or joined. pp = percentage points.")
    }
    private fun unitFor(name:String)=ScaleHistory.units[name]?:when(analyticKeys[name]){
        "manualWeight","weight"->"kg";"bodyFat"->"%";"sleepHours"->"h";"water"->"L";"exerciseMinutes"->"min";"calories"->"kcal";"protein"->"g";else->""
    }
    /** The plot uses the selected calendar interval, actual values and gaps.
     * It has no decorative/synthetic points or interpolation across missing days. */
    private inner class Trend(private val values:List<Pair<LocalDate,Double>>,private val start:LocalDate,private val end:LocalDate):View(this@MainActivity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init{
            contentDescription="Chart: "+values.joinToString{ "${it.first}: ${number(it.second)}" }+". Period $start to $end"
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            if(values.isEmpty())return
            val dataMin=values.minOf{it.second};val dataMax=values.maxOf{it.second}
            val delta=dataMax-dataMin
            val spread=if(delta>0)delta*1.16 else maxOf(kotlin.math.abs(dataMax)*.10,.1)
            val rough=spread/4.0
            val magnitude=Math.pow(10.0,kotlin.math.floor(kotlin.math.log10(rough)))
            val ratio=rough/magnitude
            val step=(when{ratio<=1->1.0;ratio<=2->2.0;ratio<=2.5->2.5;ratio<=5->5.0;else->10.0})*magnitude
            if(!step.isFinite()||step<=0)return
            val margin=if(delta>0)delta*.08 else step
            val low=(kotlin.math.floor((dataMin-margin)/step)*step).let{if(dataMin>=0)it.coerceAtLeast(0.0) else it}
            val high=maxOf(low+step,kotlin.math.ceil((dataMax+margin)/step)*step)
            if(!low.isFinite()||!high.isFinite()||high<=low)return
            val count=kotlin.math.round((high-low)/step).toInt().coerceIn(1,6)
            val tickStep=(high-low)/count
            val digits=when{
                kotlin.math.abs(tickStep-kotlin.math.round(tickStep))<1e-6->0
                kotlin.math.abs(tickStep*10-kotlin.math.round(tickStep*10))<1e-6->1
                kotlin.math.abs(tickStep*100-kotlin.math.round(tickStep*100))<1e-6->2
                else->3
            }
            fun axis(v:Double)=String.format(Locale.US,"%,.${digits}f",v)
            val font=12.5f*resources.displayMetrics.scaledDensity
            paint.textSize=font;paint.typeface=FitTrackUi.sans(this@MainActivity)
            paint.textAlign=Paint.Align.RIGHT
            val labelWidth=(0..count).maxOf{paint.measureText(axis(low+tickStep*it))}
            val left=labelWidth+dp(10).toFloat()
            val right=width-dp(8).toFloat()
            val top=font*.80f+dp(4);val bottom=height-font*1.65f-dp(5)
            if(right<=left||bottom<=top)return
            val days=(end.toEpochDay()-start.toEpochDay()).coerceAtLeast(1)
            fun x(d:LocalDate)=left+(right-left)*((d.toEpochDay()-start.toEpochDay()).toFloat()/days.toFloat()).coerceIn(0f,1f)
            fun y(v:Double)=bottom-(bottom-top)*((v-low)/(high-low)).toFloat().coerceIn(0f,1f)
            paint.style=Paint.Style.FILL;paint.strokeWidth=dp(1).toFloat()
            for(i in 0..count){
                val v=low+tickStep*i;val gy=y(v)
                paint.color=palette.divider
                canvas.drawLine(left,gy,right,gy,paint)
                paint.color=palette.secondaryText
                canvas.drawText(axis(v),left-dp(5),gy+font*.33f,paint)
            }
            val format=DateTimeFormatter.ofPattern(if(days>180)"MMM yy" else "d MMM",Locale.US)
            val firstLabel=start.format(format);val lastLabel=end.format(format)
            val middle=start.plusDays(days/2)
            val middleLabel=middle.format(format)
            paint.textAlign=Paint.Align.LEFT;paint.color=palette.secondaryText
            val rowY=bottom+font+dp(4)
            canvas.drawText(firstLabel,left,rowY,paint)
            val endX=right-paint.measureText(lastLabel)
            if(endX>left+paint.measureText(firstLabel)+dp(4)){
                canvas.drawText(lastLabel,endX,rowY,paint)
                val middleX=x(middle)-paint.measureText(middleLabel)/2
                if(middleX>left+paint.measureText(firstLabel)+dp(6)&&middleX+paint.measureText(middleLabel)<endX-dp(6))canvas.drawText(middleLabel,middleX,rowY,paint)
            }
            val groups=mutableListOf<MutableList<Pair<LocalDate,Double>>>()
            values.sortedBy{it.first}.forEach{v->
                val last=groups.lastOrNull()
                if(last==null || v.first.toEpochDay()-last.last().first.toEpochDay()>1L)groups.add(mutableListOf(v)) else last.add(v)
            }
            groups.forEach{group->
                if(group.size>1){
                    val path=android.graphics.Path().apply{
                        moveTo(x(group.first().first),y(group.first().second))
                        group.drop(1).forEach{lineTo(x(it.first),y(it.second))}
                    }
                    val area=android.graphics.Path(path).apply{
                        lineTo(x(group.last().first),bottom);lineTo(x(group.first().first),bottom);close()
                    }
                    paint.style=Paint.Style.FILL
                    paint.shader=android.graphics.LinearGradient(0f,top,0f,bottom,
                        intArrayOf((palette.accent and 0x00FFFFFF) or 0x48000000,(palette.accent and 0x00FFFFFF) or 0x08000000),null,android.graphics.Shader.TileMode.CLAMP)
                    canvas.drawPath(area,paint);paint.shader=null
                    paint.color=palette.accent;paint.style=Paint.Style.STROKE;paint.strokeWidth=dp(2).toFloat()
                    paint.strokeCap=Paint.Cap.ROUND;paint.strokeJoin=Paint.Join.ROUND
                    canvas.drawPath(path,paint);paint.style=Paint.Style.FILL
                }
                group.forEachIndexed{i,v->
                    if(values.size<=30 || group.size==1 || i==0 || i==group.lastIndex){
                        paint.color=if(v==values.last())palette.accent else palette.text
                        canvas.drawCircle(x(v.first),y(v.second),dp(if(v==values.last())4 else 2).toFloat(),paint)
                    }
                }
            }
        }
    }
    // Shared within profile/goal/report pages, not a second navigation or theme system.
    // Profile/report pages share the compact editorial hierarchy of reference screens 16–23.
    private fun profileTitle(title:String,subtitle:String){
        add(content,uiText(title,30f,bold=true).apply{
            typeface=FitTrackUi.editorial(this@MainActivity)
            setLineSpacing(0f,1f)
        },1)
        add(content,uiText(subtitle,13f,true),3)
    }
    private fun profileSection(title:String,actionLabel:String?=null,onAction:(()->Unit)?=null):LinearLayout {
        return row().apply{
            minimumHeight=dp(if(onAction==null)26 else 38)
            addView(uiText(title,20f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
            if(onAction!=null&&actionLabel!=null){
                val btn=uiText(actionLabel,13f,bold=true).apply{
                    gravity=Gravity.CENTER;setPadding(dp(11),dp(4),dp(11),dp(4))
                    minimumHeight=dp(34)
                    background=FitTrackUi.ripple(this@MainActivity,palette.elevated,10,palette.divider)
                    isClickable=true;isFocusable=true;setOnClickListener{onAction()}
                }
                addView(btn,LinearLayout.LayoutParams(-2,dp(38)))
            }
        }
    }
    private fun profilePanel(parent:LinearLayout=content,top:Int=7,padding:Int=11,block:LinearLayout.()->Unit={}):LinearLayout {
        val panel=uiCard(14).apply{
            setPadding(dp(padding),dp(padding),dp(padding),dp(padding))
            block()
        }
        add(parent,panel,top);return panel
    }
    private fun profileDivider(parent:LinearLayout){
        parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)))
    }
    private fun profileVRule(parent:LinearLayout,height:Int=48){
        parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(height)).apply{
            marginStart=dp(8);marginEnd=dp(8)
        })
    }
    private fun profileButton(title:String,emphasis:Boolean=false,onTap:()->Unit):TextView {
        return uiText(title,14f,bold=true).apply{
            gravity=Gravity.CENTER;minimumHeight=dp(48)
            setPadding(dp(10),dp(7),dp(10),dp(7))
            background=FitTrackUi.ripple(this@MainActivity,if(emphasis)palette.accent else palette.elevated,12,palette.divider)
            if(emphasis)setTextColor(palette.background)
            isFocusable=true;isClickable=true;setOnClickListener{onTap()}
        }
    }
    private fun profileEyebrow(parent:LinearLayout,title:String) {
        add(parent,uiText(title,12f,true,true),2)
    }
    private fun profileProgress(parent:LinearLayout,percent:Int,description:String) {
        val track=FrameLayout(this).apply{
            background=FitTrackUi.round(this@MainActivity,palette.divider,5)
            contentDescription=description+", "+percent.coerceIn(0,100)+" percent"
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val fill=View(this).apply{background=FitTrackUi.round(this@MainActivity,palette.accent,5)}
        track.addView(fill,FrameLayout.LayoutParams(0,-1,Gravity.START))
        track.addOnLayoutChangeListener{v,_,_,_,_,_,_,_,_->
            val desired=(v.width*(percent.coerceIn(0,100)/100f)).toInt()
            if(fill.layoutParams.width!=desired)fill.layoutParams=fill.layoutParams.apply{width=desired}
        }
        parent.addView(track,LinearLayout.LayoutParams(-1,dp(7)).apply{topMargin=dp(5)})
    }
    private fun profileInfoRow(parent:LinearLayout,icon:String,title:String,value:String,subtitle:String) {
        val line=row().apply{minimumHeight=dp(43);setPadding(0,dp(5),0,dp(5))}
        line.addView(smallIcon(icon,palette.accent,21),LinearLayout.LayoutParams(dp(28),dp(30)).apply{marginEnd=dp(6)})
        val words=col().apply{
            addView(uiText(title,14f,bold=true))
            if(subtitle.isNotBlank())addView(uiText(subtitle,11f,true).apply{setPadding(0,dp(2),0,0)})
        }
        line.addView(words,LinearLayout.LayoutParams(0,-2,1f))
        line.addView(uiText(value,15f,bold=true).apply{gravity=Gravity.END})
        parent.addView(line)
    }
    // The reference footer tables are compact, border-separated label/value pairs without icons.
    private fun profileFootRow(parent:LinearLayout,title:String,value:String,onTap:(()->Unit)?=null){
        val r=row().apply{
            minimumHeight=dp(if(onTap==null)25 else 34);setPadding(0,dp(2),0,dp(2))
        }
        r.addView(uiText(title,12f,true),LinearLayout.LayoutParams(0,-2,1f))
        r.addView(uiText(value,13f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1.1f))
        if(onTap!=null){
            r.isClickable=true;r.isFocusable=true;r.contentDescription="$title, $value"
            r.background=FitTrackUi.ripple(this,palette.surface,8);r.setOnClickListener{onTap()}
        }
        parent.addView(r)
    }
    private fun profileSecondarySpace(){
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(78)))
    }
    private fun profileCompactModeTabs(options:List<String>,active:Int,choose:(Int)->Unit){
        val bar=row().apply{
            background=FitTrackUi.round(this@MainActivity,palette.surface,18,palette.divider)
            setPadding(dp(2),dp(2),dp(2),dp(2))
        }
        options.forEachIndexed{i,t->
            bar.addView(uiText(t,13f,bold=true).apply{
                gravity=Gravity.CENTER;minimumHeight=dp(30);isSelected=i==active
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,16)
                if(isSelected)setTextColor(palette.background)
                isClickable=true;isFocusable=true;setOnClickListener{choose(i)}
            },LinearLayout.LayoutParams(0,dp(32),1f))
        }
        add(content,bar,6)
    }
    private fun profileCompactMenu(parent:LinearLayout,icon:String,title:String,subtitle:String,onTap:()->Unit){
        val r=row().apply{minimumHeight=dp(42);setPadding(dp(9),dp(4),dp(9),dp(4))}
        r.addView(smallIcon(icon,palette.text,22),LinearLayout.LayoutParams(dp(30),dp(27)).apply{marginEnd=dp(8)})
        val body=col().apply{
            addView(uiText(title,14f,bold=true))
            if(subtitle.isNotBlank())add(this,uiText(subtitle,11f,true),2)
        }
        r.addView(body,LinearLayout.LayoutParams(0,-2,1f))
        r.addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(20),dp(22)))
        r.isClickable=true;r.isFocusable=true;r.contentDescription="$title, $subtitle";r.setOnClickListener{onTap()}
        parent.addView(r)
    }
    private fun profileCompactAction(title:String,icon:String,emphasis:Boolean=false,click:()->Unit):LinearLayout{
        return row().apply{
            minimumHeight=dp(37);gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(11),dp(3),dp(11),dp(3))
            background=FitTrackUi.ripple(this@MainActivity,if(emphasis)palette.accent else palette.elevated,12,palette.divider)
            val ink=if(emphasis)palette.background else palette.text
            addView(View(this@MainActivity),LinearLayout.LayoutParams(0,1,1f))
            addView(smallIcon(icon,ink,19),LinearLayout.LayoutParams(dp(25),dp(23)))
            addView(uiText(title,14f,bold=true).apply{setTextColor(ink);gravity=Gravity.CENTER})
            addView(View(this@MainActivity),LinearLayout.LayoutParams(0,1,1f))
            if(!emphasis)addView(smallIcon("chevron",ink,16),LinearLayout.LayoutParams(dp(16),dp(20)))
            isClickable=true;isFocusable=true;contentDescription=title;setOnClickListener{click()}
        }
    }
    private fun profileRing(percent:Int?,title:String,subtitle:String,large:Boolean=true):FrameLayout=FrameLayout(this).apply{
        val ring=object:View(this@MainActivity){
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
            var fraction=if(ValueAnimator.areAnimatorsEnabled())0f else (percent?:0).coerceIn(0,100)/100f
            var anim:ValueAnimator?=null
            override fun onAttachedToWindow(){
                super.onAttachedToWindow()
                if(ValueAnimator.areAnimatorsEnabled()&&percent!=null){
                    anim=ValueAnimator.ofFloat(fraction,percent.coerceIn(0,100)/100f).apply{duration=300;addUpdateListener{fraction=it.animatedValue as Float;invalidate()};start()}
                }
            }
            override fun onDetachedFromWindow(){anim?.cancel();super.onDetachedFromWindow()}
            override fun onDraw(c:Canvas){
                val size=minOf(width,height).toFloat()
                paint.strokeWidth=size*(if(large).080f else .105f)
                val pad=paint.strokeWidth*(if(large).55f else .75f)+size*.015f
                val b=android.graphics.RectF((width-size)/2+pad,(height-size)/2+pad,(width+size)/2-pad,(height+size)/2-pad)
                paint.color=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(52,62,73) else palette.divider;c.drawOval(b,paint)
                if(percent!=null&&fraction>0f){
                    paint.color=palette.accent
                    if(FitTrackTheme.isDark(this@MainActivity))paint.shader=android.graphics.LinearGradient(b.left,b.top,b.right,b.bottom,intArrayOf(android.graphics.Color.rgb(116,205,238),android.graphics.Color.rgb(158,229,249)),null,android.graphics.Shader.TileMode.CLAMP)
                    c.drawArc(b,-90f,360*fraction,false,paint);paint.shader=null
                }
            }
        }
        ring.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(ring,FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            if(title.isNotBlank())addView(uiText(title,if(large)11f else 8.5f,!large).apply{gravity=Gravity.CENTER})
            addView(uiText(percent?.let{"$it%"}?:"—",if(large)40f else 21f,bold=true).apply{
                gravity=Gravity.CENTER
                if(large)typeface=FitTrackUi.editorial(this@MainActivity)
            })
            if(subtitle.isNotBlank())addView(uiText(subtitle,if(large)11f else 8.5f,!large).apply{gravity=Gravity.CENTER})
        }
        addView(center,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        contentDescription=title+", "+(percent?.let{"$it percent"}?:"Not recorded")+", "+subtitle
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private fun profileSpark(values:List<Double?>,color:Int=palette.accent,horizontal:Boolean=false):View=object:View(this){
        private val brush=Paint(Paint.ANTI_ALIAS_FLAG)
        init{contentDescription="Recent recorded values: "+values.joinToString { it?.let{v->number(v)}?:"No record" }}
        override fun onDraw(c:Canvas){
            val max=values.mapNotNull{it}.maxOrNull()?.takeIf{it>0.0}?:1.0
            val cell=width.toFloat()/values.size.coerceAtLeast(1)
            if(horizontal){
                val mid=height*.55f;val h=dp(10).toFloat()
                values.forEachIndexed{i,value->val next=(i+1)*cell-dp(1);val left=i*cell+dp(1);val ratio=(value?.div(max)?:0.0).coerceIn(0.0,1.0);brush.color=if(value==null)palette.divider else color;brush.alpha=if(value==null)255 else (125+ratio*130).toInt();c.drawRoundRect(left,mid-h/2,next,mid+h/2,dp(2).toFloat(),dp(2).toFloat(),brush)};brush.alpha=255;return
            }
            values.forEachIndexed{i,value->
                val x=i*cell+cell*.15f
                val h=if(value==null)0f else (height*.90f*(value/max).coerceIn(0.0,1.0)).toFloat().coerceAtLeast(dp(2).toFloat())
                brush.color=if(value==null)palette.divider else color
                val bottom=height-dp(1).toFloat()
                val top=if(value==null)bottom-dp(1) else bottom-h
                c.drawRoundRect(x,top,x+cell*.70f,bottom,dp(2).toFloat(),dp(2).toFloat(),brush)
            }
        }
    }
    private fun profileFact(parent:LinearLayout,label:String,value:String,icon:String?=null,valueSize:Float=19f){
        val lead=col().apply{
            if(icon!=null){
                val r=row();r.addView(smallIcon(icon,palette.accent,19),LinearLayout.LayoutParams(dp(22),dp(22)))
                r.addView(uiText(label,12f,true));addView(r)
            }else addView(uiText(label,12f,true))
            add(this,uiText(value,valueSize,bold=true),2)
        }
        parent.addView(lead,LinearLayout.LayoutParams(0,-2,1f))
    }
    /** Full-width navigation rows. Subtitle and chevron stay aligned
     * when the title wraps at accessibility font sizes. */
    private fun profileNavigationRow(parent:LinearLayout,title:String,subtitle:String,icon:String,tint:Int,onTap:()->Unit){
        val visibleTitle=when(title){
            "3D body view"->"3D Body";"Body measurements"->"Tape";"Devices & data sync"->"Data Sync";else->title
        }
        val visibleSubtitle=when(title){
            "Body measurements"->"Log measurements";"Devices & data sync"->"Sources & access";"Reports"->"Trend summaries";else->subtitle
        }
        val line=row().apply{
            minimumHeight=dp(58);setPadding(dp(10),dp(7),dp(9),dp(7))
            background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,10)
            val tintBackground=android.graphics.Color.argb(if(FitTrackTheme.isDark(this@MainActivity))32 else 21,
                android.graphics.Color.red(tint),android.graphics.Color.green(tint),android.graphics.Color.blue(tint))
            val iconHolder=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.round(this@MainActivity,tintBackground,12)
                addView(referencePanelIcon(icon,tint,22),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            addView(iconHolder,LinearLayout.LayoutParams(dp(42),dp(42)).apply{marginEnd=dp(12)})
            addView(col().apply{
                addView(uiText(visibleTitle,15.5f,bold=true))
                addView(uiText(visibleSubtitle,12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(smallIcon("chevron",palette.secondaryText,16).apply{
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },LinearLayout.LayoutParams(dp(24),dp(28)).apply{marginStart=dp(8)})
            contentDescription="$title, $subtitle";isClickable=true;isFocusable=true
            setOnClickListener{onTap()}
        }
        parent.addView(line,LinearLayout.LayoutParams(-1,-2))
    }

    // Measured primary content typography and optical positions, with normal accessibility fallback.
    private fun referenceCompactBody()=resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f
    private fun referenceBodyLabel(text:String,size:Float,muted:Boolean=false,bold:Boolean=false,ratio:Float=1f,medium:Boolean=false,dx:Int=0,dy:Int=0):TextView =
        uiText(text,size,muted,bold).apply{
            if(referenceCompactBody()){
                textScaleX=ratio
                if(medium)typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                translationX=dp(dx).toFloat();translationY=dp(dy).toFloat()
            }
        }
    private fun referenceBodyLift(view:View,x:Int=0,y:Int=0){if(referenceCompactBody()){view.translationX=dp(x).toFloat();view.translationY=dp(y).toFloat()}}
    private fun referenceWeightText(value:Double?,size:Float=20f):TextView {
        val display=simpleValue(value,"kg",1)
        return referenceBodyLabel(display,size,bold=true,medium=true).apply{
            if(referenceCompactBody()&&display.endsWith(" kg")){
                text=android.text.SpannableString(display).apply{
                    setSpan(android.text.style.RelativeSizeSpan(.78f),display.length-2,display.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(android.text.style.TypefaceSpan("sans-serif"),display.length-2,display.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
    }
    private fun goals() {
        referenceProfileTitle("Goals & Plan","Edit your personal targets",7)
        val goalPrefs=getSharedPreferences("fittrack_goals",MODE_PRIVATE)
        val now=Demo.today(this@MainActivity)
        val domains=listOf(
            Triple("weight","Weight","scaleReading"),
            Triple("steps","Steps","shoe"),
            Triple("water","Water","water"),
            Triple("protein","Protein","nutrition"),
            Triple("sleepHours","Sleep","moonstar"),
            Triple("calories","Calories","flame"),
            Triple("exerciseMinutes","Workout","workout")
        )
        val units=mapOf("weight" to "kg","steps" to "steps","water" to "L","protein" to "g",
            "sleepHours" to "hours","calories" to "kcal","exerciseMinutes" to "minutes")
        fun target(key:String):Double?=when(key){
            "weight"->goalPrefs.getFloat("target",0f).toDouble().takeIf{it.isFinite()&&it>0}
            "sleepHours"->sleepTarget()
            "exerciseMinutes"->workoutGoal()
            else->data.target(key)
        }
        fun dueDate(key:String):LocalDate?=runCatching{LocalDate.parse(data.get("goal_due_"+key))}.getOrNull()
        fun targetDisplay(key:String,value:Double?):String{
            if(value==null)return "Not set"
            if(key=="sleepHours")return data.sleepGoalRange().label
            if(key=="weight")return value.toFloat().toString()+" kg"
            val unit=if(key=="exerciseMinutes")"min" else units.getValue(key)
            val digits=java.math.BigDecimal.valueOf(value).stripTrailingZeros().scale().coerceAtLeast(if(key=="water")1 else 0)
            return if(digits<=6&&value<1e12)simpleValue(value,unit,digits) else value.toString()+" "+unit
        }
        fun editTarget(key:String,title:String){
            val initial=target(key)
            var due=dueDate(key)
            val initialText=if(key=="weight")initial?.toFloat()?.toString().orEmpty() else initial?.toString().orEmpty()
            val numeric=field(if(key=="sleepHours")"Minimum sleep (hours)" else "$title target ("+units.getValue(key)+")",initialText).apply{
                textSize=16f;minHeight=dp(48);minimumHeight=dp(48)
                setPadding(dp(12),dp(8),dp(12),dp(8))
                setOnFocusChangeListener{_,focused->
                    background=FitTrackUi.round(this@MainActivity,palette.elevated,11,if(focused)palette.accent else palette.divider)
                }
            }
            val sleepMaximum=if(key=="sleepHours")field("Maximum sleep (hours)",data.sleepGoalRange().maximum.toString()) else null
            val box=col().apply{
                setPadding(dp(18),dp(8),dp(18),dp(11))
                addView(uiText(if(key=="weight")"Target weight (kg)" else if(key=="exerciseMinutes")"Daily duration (minutes)" else if(key=="sleepHours")"Daily sleep range (hours)" else "Daily target ("+units.getValue(key)+")",14f,bold=true))
                addView(numeric,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
                sleepMaximum?.let{addView(it,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})}
            }
            add(box,uiText("Due date (optional)",13.5f,true),11)
            val dateRow=row()
            val dateButton=action(due?.let{dateLabel(it)}?:"Set optional due date"){}.apply{
                contentDescription="Set due date";minHeight=dp(46)
            }
            val clearButton=action("Clear"){
                due=null;dateButton.text="Set optional due date"
            }.apply{
                contentDescription="Clear due date";minHeight=dp(46)
                visibility=if(due!=null)View.VISIBLE else View.GONE
            }
            clearButton.setOnClickListener{due=null;dateButton.text="Set optional due date";clearButton.visibility=View.GONE}
            dateButton.setOnClickListener{
                val selected=(due?:now).coerceAtLeast(now)
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->
                    due=LocalDate.of(y,m+1,d);dateButton.text=due?.let{dateLabel(it)};clearButton.visibility=View.VISIBLE
                },selected.year,selected.monthValue-1,selected.dayOfMonth).apply{
                    datePicker.minDate=now.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.show()
            }
            dateRow.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f))
            dateRow.addView(clearButton,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(7)})
            add(box,dateRow,4)
            val dialog=AlertDialog.Builder(this@MainActivity).setTitle("$title target")
                .setView(ScrollView(this@MainActivity).apply{isVerticalScrollBarEnabled=false;addView(box)})
                .setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
            FitScreen.tint(this@MainActivity,dialog)
            dialog.window?.apply{
                setBackgroundDrawable(FitTrackUi.round(this@MainActivity,palette.surface,20,palette.divider))
                setLayout(minOf(dp(380),resources.displayMetrics.widthPixels-dp(32)).coerceAtLeast(dp(200)),-2)
                setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val value=numeric.text.toString().trim().replace(',','.').toDoubleOrNull()
                val upper=sleepMaximum?.text?.toString()?.trim()?.replace(',','.')?.toDoubleOrNull()
                val valid=value!=null&&value.isFinite()&&value>0&&when(key){
                    "weight"->value in 25.0..350.0
                    "steps"->value%1.0==0.0
                    "sleepHours"->upper!=null&&SleepGoalRange.valid(value,upper)
                    "exerciseMinutes"->value<=1440.0
                    else->true
                }
                if(!valid){
                    numeric.error=when(key){
                        "weight"->"Enter a target from 25 to 350 kg"
                        "steps"->"Enter a positive whole number of steps"
                        "sleepHours"->"Enter a range with 0 < minimum < maximum ≤ 24"
                        "exerciseMinutes"->"Enter a positive target up to 1440 minutes"
                        else->"Enter a valid positive target"
                    }
                    numeric.requestFocus();return@setOnClickListener
                }
                val n=value!!
                if(key=="weight"){
                    // Keep the existing start-weight baseline for reports when
                    // modifying a weight target, but never display progress here.
                    if(initial==null||kotlin.math.abs(initial-n)>.00005){
                        val history=ScaleHistory.read(this@MainActivity).filter{it.date?.isAfter(now)==false}
                        val current=compareSaved(history,"Weight",null)?.value
                        goalPrefs.edit().putFloat("target",n.toFloat()).apply{
                            if(current!=null)putFloat("start",current.toFloat())else remove("start")
                        }.apply()
                    }
                }else if(key=="sleepHours")data.setSleepGoalRange(SleepGoalRange(n,upper!!))
                else data.set("goal_"+key,n.toString())
                data.set("goal_due_"+key,due?.toString().orEmpty())
                dialog.dismiss();render()
            }
        }
        fun customGoal(id:String)=FitTrackHabits.list(this@MainActivity).firstOrNull{it.id==id&&!it.archived&&it.isQuantitative&&it.target.isFinite()&&it.target>0}
        fun editCustomTarget(id:String){
            val habit=customGoal(id)?:return
            val unit=habit.customUnit
            val amount=field(habit.name+" target ($unit)",habit.target.toString()).apply{
                textSize=16f;minHeight=dp(48);minimumHeight=dp(48)
                setPadding(dp(12),dp(8),dp(12),dp(8))
                setOnFocusChangeListener{_,focused->
                    background=FitTrackUi.round(this@MainActivity,palette.elevated,11,if(focused)palette.accent else palette.divider)
                }
            }
            val box=col().apply{
                setPadding(dp(18),dp(8),dp(18),dp(11))
                addView(uiText("Target ($unit)",14f,bold=true))
                addView(amount,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            }
            val dialog=AlertDialog.Builder(this@MainActivity).setTitle(habit.name+" target")
                .setView(ScrollView(this@MainActivity).apply{isVerticalScrollBarEnabled=false;addView(box)})
                .setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
            FitScreen.tint(this@MainActivity,dialog)
            dialog.window?.apply{
                setBackgroundDrawable(FitTrackUi.round(this@MainActivity,palette.surface,20,palette.divider))
                setLayout(minOf(dp(380),resources.displayMetrics.widthPixels-dp(32)).coerceAtLeast(dp(200)),-2)
                setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val n=amount.text.toString().trim().replace(',','.').toDoubleOrNull()
                if(n==null||!n.isFinite()||n<=0){
                    amount.error="Enter a valid positive target";amount.requestFocus();return@setOnClickListener
                }
                // Resolve ID on Save so deleting or archiving a Habit never
                // recreates it, and current fields cannot be overwritten.
                val latest=customGoal(id)
                if(latest==null||latest.customUnit!=unit){
                    toast("Habit changed. Close and reopen its target.");return@setOnClickListener
                }
                runCatching{FitTrackHabits.save(this@MainActivity,latest.copy(target=n))}
                    .onSuccess{dialog.dismiss();render()}.onFailure{toast("Could not update habit target")}
            }
        }
        fun targetRow(title:String,display:String,glyph:View,due:LocalDate?=null,click:()->Unit){
            referenceProfilePanel(top=8,padding=10,start=0,end=0){
                val r=row().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(56)}
                r.addView(glyph,LinearLayout.LayoutParams(dp(37),dp(37)).apply{marginEnd=dp(8)})
                r.addView(col().apply{
                    addView(uiText(title,16f,bold=true))
                    if(due!=null)addView(uiText("Due "+dateLabel(due),12f,true))
                },LinearLayout.LayoutParams(0,-2,1f))
                r.addView(uiText(display,20f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1f))
                r.addView(FitTrackUi.iconButton(this@MainActivity,"edit","Edit $title target",click),LinearLayout.LayoutParams(dp(48),dp(48)))
                addView(r)
                contentDescription="$title target, "+display+(due?.let{", due "+dateLabel(it)}?:"")
                isClickable=true;isFocusable=true;setOnClickListener{click()}
            }
        }
        // Health-specific icon accents, with readable hues in both themes.
        val dark=FitTrackTheme.isDark(this@MainActivity)
        fun goalTint(key:String):Int=when(key){
            "weight"->if(dark)0xffa8c8fa.toInt() else 0xff365e9d.toInt()
            "steps"->if(dark)0xff99e0be.toInt() else 0xff226b4d.toInt()
            "water"->if(dark)0xff89d6ec.toInt() else 0xff006579.toInt()
            "protein"->HabitNutritionCharts.violet(this@MainActivity)
            "sleepHours"->if(dark)0xffa8a7ed.toInt() else 0xff545298.toInt()
            "calories"->if(dark)0xfff3bb70.toInt() else 0xff855018.toInt()
            "exerciseMinutes"->if(dark)0xfff2a8b8.toInt() else 0xff9d405b.toInt()
            else->palette.accent
        }
        fun customGlyph(saved:String):View{
            // Match the stable vector preset keys selected by the Habit editor.
            // Legacy emoji values are mapped to the same vectors, not rendered.
            val allowed=setOf("shoe","water","moon","nutrition","workout","lotus","goal","report","sun","edit","pulse")
            val key=saved.removePrefix("icon:").takeIf{saved.startsWith("icon:")&&it in allowed}?:when(saved){
                "👟"->"shoe";"💧"->"water";"🌙"->"moon";"🥗"->"nutrition";"💪"->"workout"
                "🧘"->"lotus";"🎯"->"goal";"📚"->"report";"☀","☀️"->"sun";"📝"->"edit"
                "❤","❤️"->"pulse";else->"habitcheck"
            }
            val domain=when(key){
                "shoe"->"steps";"water"->"water";"moon"->"sleepHours";"nutrition"->"protein"
                "workout"->"exerciseMinutes";"sun"->"calories";"pulse"->"exerciseMinutes"
                else->"custom"
            }
            return smallIcon(key,goalTint(domain),25)
        }
        domains.forEach{(key,title,icon)->
            val tint=goalTint(key)
            val glyph=if(key=="exerciseMinutes")S24MeasureGlyph(this@MainActivity,"dumbbell",tint) else smallIcon(icon,tint,25)
            targetRow(title,targetDisplay(key,target(key)),glyph,dueDate(key)){editTarget(key,title)}
        }
        // Quantitative custom habits use only the Habit record as their source
        // of truth, not separate target preferences. Boolean/built-in automatic
        // habits do not duplicate the core health targets here.
        FitTrackHabits.list(this@MainActivity).filter{!it.archived&&it.isQuantitative&&it.target.isFinite()&&it.target>0}.forEach{habit->
            val digits=java.math.BigDecimal.valueOf(habit.target).stripTrailingZeros().scale().coerceAtLeast(0)
            val display=if(digits<=6&&habit.target<1e12)simpleValue(habit.target,habit.customUnit,digits)
                else habit.target.toString()+" "+habit.customUnit
            val glyph=customGlyph(habit.icon)
            targetRow(habit.name,display,glyph){editCustomTarget(habit.id)}
        }
    }


    private var reportEnd=LocalDate.now()
    private fun reportSeries(name:String,days:Int,end:LocalDate):List<Pair<LocalDate,Double>>{
        if(name in ScaleHistory.units)return scaleDailySeries(ScaleHistory.read(this),name,end,days)
        val key=analyticKeys[name]?:return emptyList()
        return (days-1 downTo 0).mapNotNull{offset->
            val d=end.minusDays(offset.toLong());timelineDailyReading(d,key)?.first?.let{d to it}
        }
    }
    private fun reportAverage(name:String,points:List<Pair<LocalDate,Double>>):String{
        if(points.isEmpty())return "—"
        val avg=points.map{it.second}.average()
        return when(name){
            "Steps"->simpleValue(avg,"/ day")
            "Sleep"->{
                val mins=kotlin.math.round(avg*60).toInt()
                "${mins/60}h ${mins%60}m"
            }
            else->simpleValue(avg,unitFor(name),if(name=="Calories")0 else 1)
        }
    }
    // Report plot only: native, date-indexed rendering, no interpolation across missing record days.
    private fun reportPlot(values:List<Pair<LocalDate,Double>>,start:LocalDate,end:LocalDate,weekly:Boolean,digits:Int=1):View=object:View(this){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init{contentDescription="Chart: "+values.joinToString{ "${it.first}: ${number(it.second)}" };importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES}
        override fun onDraw(c:Canvas){
            if(values.isEmpty())return
            val left=dp(35).toFloat();val right=width-dp(15).toFloat()
            val top=dp(8).toFloat();val bottom=height-dp(20).toFloat()
            if(right<=left||bottom<=top)return
            val dataMin=values.minOf{it.second};val dataMax=values.maxOf{it.second}
            val minimum=kotlin.math.floor(dataMin*2.0)/2.0-.5
            val maximum=kotlin.math.ceil(dataMax*2.0)/2.0+.5
            val span=(maximum-minimum).coerceAtLeast(1.0)
            val days=(end.toEpochDay()-start.toEpochDay()).coerceAtLeast(1)
            fun x(d:LocalDate)=left+(right-left)*((d.toEpochDay()-start.toEpochDay()).toFloat()/days.toFloat()).coerceIn(0f,1f)
            fun y(v:Double)=bottom-(bottom-top)*((v-minimum)/span).toFloat().coerceIn(0f,1f)
            paint.style=Paint.Style.FILL;paint.textSize=dp(9).toFloat();paint.strokeWidth=1f
            for(i in 0..3){
                val gy=top+(bottom-top)*i/3f
                paint.color=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(39,48,57) else palette.divider;paint.pathEffect=android.graphics.DashPathEffect(floatArrayOf(dp(1).toFloat(),dp(1).toFloat()),0f)
                c.drawLine(left,gy,right,gy,paint);paint.pathEffect=null
                paint.color=palette.secondaryText
                c.drawText(String.format(Locale.US,"%.${digits}f",maximum-span*i/3.0),0f,gy+dp(3),paint)
            }
            val fmt=DateTimeFormatter.ofPattern(if(weekly)"EEE" else "d MMM")
            val labels=if(weekly)(0..6).map{start.plusDays(it.toLong())} else listOf(start,start.plusDays(days/2),end)
            labels.forEach{d->
                val label=d.format(fmt);val px=(x(d)-paint.measureText(label)/2).coerceIn(left, right-paint.measureText(label))
                c.drawText(label,px,bottom+dp(15),paint)
            }
            val groups=mutableListOf<MutableList<Pair<LocalDate,Double>>>()
            values.sortedBy{it.first}.forEach{v->
                val group=groups.lastOrNull()
                if(group==null||v.first.toEpochDay()-group.last().first.toEpochDay()>1)groups.add(mutableListOf(v)) else group.add(v)
            }
            groups.forEach{group->
                if(group.size>1){
                    val path=android.graphics.Path();path.moveTo(x(group.first().first),y(group.first().second))
                    group.drop(1).forEach{path.lineTo(x(it.first),y(it.second))}
                    val area=android.graphics.Path(path);area.lineTo(x(group.last().first),bottom);area.lineTo(x(group.first().first),bottom);area.close()
                    paint.shader=android.graphics.LinearGradient(0f,top,0f,bottom,intArrayOf((palette.accent and 0x00FFFFFF) or 0x50000000,(palette.accent and 0x00FFFFFF) or 0x14000000),null,android.graphics.Shader.TileMode.CLAMP)
                    c.drawPath(area,paint);paint.shader=null
                    paint.color=palette.accent;paint.style=Paint.Style.STROKE;paint.strokeWidth=dp(1).toFloat()*1.5f
                    c.drawPath(path,paint);paint.style=Paint.Style.FILL
                }
                group.forEach{v->paint.color=palette.accent;c.drawCircle(x(v.first),y(v.second),dp(if(v==values.last())4 else 3).toFloat(),paint)}
            }
        }
    }
    private fun reportRow(panel:LinearLayout,icon:String,title:String,value:String,detail:String){
        val r=row().apply{minimumHeight=dp(36);setPadding(0,dp(2),0,dp(2))}
        r.addView(smallIcon(icon,if(icon=="nutrition"||icon=="moon"||icon=="check")android.graphics.Color.rgb(186,171,236) else if(icon=="measure"||icon=="shoe")palette.text else palette.accent,18),LinearLayout.LayoutParams(dp(32),dp(22)))
        r.addView(referenceBodyLabel(title,13f,medium=true),LinearLayout.LayoutParams(0,-2,.85f))
        r.addView(referenceBodyLabel(value,14f,bold=true,medium=true,ratio=.97f).apply{gravity=Gravity.START},LinearLayout.LayoutParams(0,-2,1.24f).apply{marginStart=dp(4)})
        r.addView(uiText(detail,12f,false).apply{gravity=Gravity.START},LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(5)})
        panel.addView(r)
    }
    private fun reportHabitPeriods(end:LocalDate,days:Int):List<Pair<FitTrackHabits.Habit,HabitReport.Period>>{
        val snapshot=FitTrackHabits.Snapshot(this)
        val dates=(days-1 downTo 0).map{end.minusDays(it.toLong())}
        return FitTrackHabits.list(this).filterNot{it.archived}.map{habit->
            val outcomes=dates.map{date->
                val state=snapshot.status(habit,date)
                // The Snapshot only returns custom values recorded with the habit's
                // current unit; previous units remain stored but aren't combined.
                val amount=if(habit.isQuantitative&&state!=FitTrackHabits.Status.UNSCHEDULED&&state!=FitTrackHabits.Status.FUTURE)
                    snapshot.value(habit,date)?.takeIf{it.isFinite()&&it>=0} else null
                HabitReport.Day(date,state,amount)
            }
            habit to HabitReport.Period(outcomes)
        }
    }
    private fun reportHabitRow(panel:LinearLayout,habit:FitTrackHabits.Habit,period:HabitReport.Period){
        val completed="${period.complete} / ${period.scheduled}"
        val coverage=if(period.scheduled==0)"No scheduled days" else "Completed / scheduled"
        val outcome=period.percentage?.let{"$it% of ${period.observed} observed outcomes"}?:"No observed outcomes"
        val details="${period.missed} missed · ${period.noData} no data · ${period.pending} pending"
        val ignored=buildList{
            if(period.unscheduled>0)add("${period.unscheduled} not scheduled")
            if(period.future>0)add("${period.future} future")
        }.joinToString(" · ")
        val quantity=if(habit.isQuantitative){
            fun amount(value:Double)=value.toString().removeSuffix(".0")+" "+habit.customUnit
            val latest=period.latestAmount
            val actual=latest?.recordedAmount
            val recorded=if(latest!=null&&actual!=null)"Latest recorded "+amount(actual)+" · "+latest.date.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))
                else "No recorded amounts in current unit"
            val target=habit.target.takeIf{it.isFinite()&&it>0}?.let{amount(it)}
            recorded+" · "+period.amountDays+" matching-unit days"+(target?.let{" · Current daily target "+it}?:"")
        }else null
        val block=col().apply{
            setPadding(dp(2),dp(6),dp(2),dp(6))
            val header=row().apply{gravity=Gravity.CENTER_VERTICAL}
            header.addView(smallIcon(habitIcon(habit.mode),palette.accent,20),LinearLayout.LayoutParams(dp(27),dp(28)).apply{marginEnd=dp(5)})
            header.addView(uiText(habit.name,14.5f,bold=true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(0,-2,1f))
            val count=col().apply{
                gravity=Gravity.END
                addView(uiText(completed,16f,bold=true).apply{gravity=Gravity.END;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
                addView(uiText(coverage,11.5f,true).apply{gravity=Gravity.END;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
            }
            header.addView(count,LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(8)})
            addView(header)
            fun line(text:String,bold:Boolean=false){
                addView(uiText(text,12.5f,!bold,bold).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},
                    LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3);marginStart=dp(32)})
            }
            line(outcome,true);line(details)
            if(ignored.isNotBlank())line(ignored)
            quantity?.let{line(it)}
            contentDescription="Habit report · ${habit.name} · ${period.complete} completed of ${period.scheduled} scheduled · $outcome · $details"+
                (if(ignored.isNotBlank())" · $ignored" else "")+(quantity?.let{" · "+it}?:"")
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        panel.addView(block,LinearLayout.LayoutParams(-1,-2))
    }
    private fun reports() {
        referenceProfileTitle("Reports","Your progress over time",6)
        val periodTabs=row().apply{referenceBodyLift(this,y=3);background=referenceProfileSurface(16);setPadding(dp(2),dp(2),dp(2),dp(2))}
        listOf("Weekly","Monthly").forEachIndexed{i,label->val selected=(range==7&&i==0)||(range!=7&&i==1)
            periodTabs.addView(referenceBodyLabel(label,14f,bold=true,ratio=.9f,medium=true).apply{gravity=Gravity.CENTER;minimumHeight=dp(48);isSelected=selected;isClickable=true;isFocusable=true;background=if(selected)referenceProfileAction(true) else null;if(selected)setTextColor(palette.background);setOnClickListener{range=if(i==0)7 else 30;reportEnd=reportEnd.coerceAtMost(Demo.today(this@MainActivity));render()}},LinearLayout.LayoutParams(0,-2,1f))}
        content.addView(periodTabs,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7);marginStart=dp(4);marginEnd=dp(3)})
        val n=if(range==7)7 else 30
        val end=reportEnd.coerceAtMost(Demo.today(this@MainActivity))
        val start=end.minusDays(n-1L)
        val fmt=DateTimeFormatter.ofPattern("MMM d")
        val interval=row().apply{gravity=Gravity.CENTER}
        interval.addView(FitTrackUi.iconButton(this,"back","Previous report period"){reportEnd=end.minusDays(n.toLong());render()},LinearLayout.LayoutParams(dp(38),dp(32)))
        interval.addView(uiText(start.format(fmt)+" – "+end.format(fmt)+", "+end.year,14f,bold=true).apply{gravity=Gravity.CENTER;contentDescription=if(end==Demo.today(this@MainActivity))"Last $n days, "+text else text.toString()},LinearLayout.LayoutParams(-2,-2))
        interval.addView(FitTrackUi.iconButton(this,"chevron","Next report period"){
            if(end<Demo.today(this@MainActivity)){reportEnd=end.plusDays(n.toLong()).coerceAtMost(Demo.today(this@MainActivity));render()}
        }.apply{alpha=if(end.isBefore(Demo.today(this@MainActivity)))1f else .4f;isEnabled=end.isBefore(Demo.today(this@MainActivity))},LinearLayout.LayoutParams(dp(38),dp(32)))
        add(content,interval,1)
        val weightNames=listOf("Weight","Health Connect weight","Manual weight")
        val preferred=weightNames[weightSource]
        val weightOrder=listOf(preferred)+weightNames.filter{it!=preferred}
        val sourceName=weightOrder.firstOrNull{reportSeries(it,n,end).isNotEmpty()}
        val names=(listOfNotNull(sourceName)+listOf("Steps","Calories","Protein intake","Sleep","Body fat","Muscle","BMI")+analyticKeys.keys.filterNot{it in weightNames}).distinct()
        val recorded=names.associateWith{reportSeries(it,n,end)}.filterValues{it.isNotEmpty()}
        val habitPeriods=reportHabitPeriods(end,n)
        val dayCoverage=recorded.values.flatten().map{it.first}.toSet()
        val coverage=row().apply{setPadding(dp(3),0,dp(10),0)}
        coverage.addView(smallIcon("calendar",palette.accent,22),LinearLayout.LayoutParams(dp(37),dp(23)))
        coverage.addView(uiText("${dayCoverage.size} of $n days recorded",13f),LinearLayout.LayoutParams(0,-2,1.35f))
        val markers=row()
        for(offset in n-1 downTo 0){
            val d=end.minusDays(offset.toLong());val present=d in dayCoverage
            markers.addView(View(this).apply{
                background=FitTrackUi.round(this@MainActivity,if(present)palette.accent else palette.divider,3)
                contentDescription=dateLabel(d)+if(present)" · Has records" else " · No record"
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            },LinearLayout.LayoutParams(0,dp(if(n==7)12 else 6),1f).apply{marginEnd=dp(if(n==7)4 else 1)})
        }
        coverage.addView(markers,LinearLayout.LayoutParams(0,-2,.82f))
        add(content,coverage,3)
        val weights=sourceName?.let{recorded.getValue(it)}.orEmpty()
        val weightLabel=if(sourceName=="Weight")"HB-411" else sourceName.orEmpty()
        referenceProfilePanel(top=7,padding=8,start=-1,end=-1){
            val r=row().apply{referenceBodyLift(this,y=-4)}
            r.addView(smallIcon("measure",palette.text,24),LinearLayout.LayoutParams(dp(33),dp(30)))
            r.addView(uiText("Weight Trend",15f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);if(referenceCompactBody()){textScaleX=.89f;translationX=dp(3).toFloat()}},LinearLayout.LayoutParams(0,-2,1f))
            r.addView(uiText(simpleValue(weights.lastOrNull()?.second,"kg",1),17f,bold=true))
            r.addView(uiText("  "+comparison(weights,"kg"),13f,true))
            addView(r)
            if(weights.isNotEmpty())addView(reportPlot(weights,start,end,n==7),LinearLayout.LayoutParams(-1,dp(115)))
            else add(this,uiText(if(weights.size==1)"Only one recorded day" else "No recorded weight in this period",15f,true),10)
            if(weights.isNotEmpty())r.contentDescription="Weight Trend · $weightLabel · ${weights.size} recorded days"
        }
        val trendMetrics=listOf(
            Triple("Steps","Steps","shoe"),Triple("Protein","Protein intake","nutrition"),
            Triple("Calories","Calories","flame"),Triple("Water","Water intake (L)","water"),Triple("Sleep","Sleep","moonstar")
        )
        trendMetrics.forEach{(label,name,icon)->
            val points=recorded[name].orEmpty()
            referenceProfilePanel(top=8,padding=10,start=-1,end=-1){
                val head=row().apply{gravity=Gravity.CENTER_VERTICAL}
                head.addView(smallIcon(icon,palette.accent,22),LinearLayout.LayoutParams(dp(32),dp(30)))
                head.addView(uiText("$label Trend",17f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
                head.addView(uiText(reportAverage(name,points),16f,bold=true))
                addView(head)
                addView(uiText("Daily average · "+points.size+" of $n recorded days",12f,true))
                if(points.isNotEmpty())addView(reportPlot(points,start,end,n==7,if(name in listOf("Steps","Calories","Protein intake"))0 else 1),LinearLayout.LayoutParams(-1,dp(115)).apply{topMargin=dp(9)})
                else add(this,uiText("No recorded $label in this period",14f,true),8)
            }
        }
        referenceProfilePanel(top=5,padding=7,start=-1,end=-1){
            addView(uiText(if(n==7)"Weekly Summary" else "Monthly Summary",14.5f,bold=true).apply{
                typeface=FitTrackUi.editorial(this@MainActivity);referenceBodyLift(this,x=2,y=-4);contentDescription=if(n==7)"Weekly highlights" else "Monthly highlights"
            })
            fun detail(key:String,title:String):String{
                val points=recorded[title].orEmpty()
                if(points.isEmpty())return "No records"
                val current=points.map{it.second}.average()
                val goal=data.target(key)
                if(key=="protein"||key=="water"){
                    return if(goal!=null)"${(current/goal*100).toInt()}% of goal" else "${points.size} recorded"
                }
                val prior=reportSeries(title,n,end.minusDays(n.toLong())).map{it.second}
                if(prior.isEmpty())return "${points.size} recorded"
                val prev=prior.average()
                return when(key){
                    "steps"->if(prev>0.0)String.format(Locale.US,"%+.0f%%",(current-prev)/prev*100) else "Previous 0"
                    "sleepHours"->String.format(Locale.US,"%+.0f min",(current-prev)*60)
                    else->"${points.size} recorded"
                }
            }
            val previous=sourceName?.let{reportSeries(it,n,end.minusDays(n.toLong())).lastOrNull()?.second}
            val newest=weights.lastOrNull()?.second
            val delta=if(newest!=null&&previous!=null)String.format(Locale.US,"%+.2f kg",newest-previous)+"\nvs prior $n days" else if(weights.isNotEmpty())comparison(weights,"kg")+"\nwithin period" else "No records"
            profileDivider(this)
            reportRow(this,"measure","Weight",simpleValue(newest,"kg",1),delta)
            profileDivider(this);reportRow(this,"shoe","Steps",reportAverage("Steps",recorded["Steps"].orEmpty()),detail("steps","Steps"))
            profileDivider(this);reportRow(this,"nutrition","Protein",reportAverage("Protein intake",recorded["Protein intake"].orEmpty()),detail("protein","Protein intake"))
            profileDivider(this);reportRow(this,"flame","Calories",reportAverage("Calories",recorded["Calories"].orEmpty()),detail("calories","Calories"))
            profileDivider(this);reportRow(this,"water","Water",reportAverage("Water intake (L)",recorded["Water intake (L)"].orEmpty()),detail("water","Water intake (L)"))
            profileDivider(this);reportRow(this,"moon","Sleep",reportAverage("Sleep",recorded["Sleep"].orEmpty()),detail("sleepHours","Sleep"))
            profileDivider(this)
            addView(uiText("Habits",16f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5);bottomMargin=dp(3)})
            if(habitPeriods.isEmpty())addView(uiText("No active habits",13f,true))
            else habitPeriods.forEachIndexed{index,(habit,period)->
                if(index>0)profileDivider(this)
                reportHabitRow(this,habit,period)
            }
        }
        add(content,profileCompactAction("Export report","export",false){
            if(demoSession)Demo.blocked(this)
            else {
                reportExportEnd=end;reportExportDays=n
                reportExport.launch("FitTrack-$n-days-$end.csv")
            }
        }.apply{background=referenceProfileAction(false);minimumHeight=dp(48);for(i in 0 until childCount){val child=getChildAt(i);if(child is TextView&&referenceCompactBody()){child.textScaleX=1f;child.typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);child.translationY=-dp(2).toFloat()}}},5)
        add(content,profileButton("Export data backup"){if(demoSession)Demo.blocked(this) else exportLauncher.launch("FitTrack-backup.json")},7)
    }


    private fun reminders() {
        val heading=uiText("Reminders",30f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);textScaleX=1.05f}
        content.addView(heading,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(10);topMargin=dp(10)})
        content.addView(uiText("Stay consistent with timely nudges",14f).apply{setTextColor(palette.text);typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)},LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(10);topMargin=dp(1)})
        val sample=Demo.enabled(this)
        val stack=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350
        data class ReminderRow(val key:String,val title:String,val icon:String,val description:String,val habit:FitTrackHabits.Habit?=null)
        data class ReminderChoice(val key:String?,val title:String)
        val activityChoices=ReminderReceiver.activities
        val activeHabits=FitTrackHabits.list(this).filter{!it.archived}
        val customRows=ReminderReceiver.customReminders(this)
        fun stored(key:String)=data.get(ReminderReceiver.timeKey(key))
        fun validTime(key:String)=ReminderReceiver.parseTime(stored(key))!=null
        val sampleDescriptions=listOf("Drink 2.0 L daily","Move 30–45 min","Log weight","Complete daily habit","Log a meal","Start wind-down")
        val sampleLabels=listOf("Water","Workout","Weigh-in","Habit","Meal","Sleep")
        val rows=activityChoices.mapIndexedNotNull{i,activity->
            if(i>=6&&!validTime(activity.key))null
            else ReminderRow(activity.key,if(i<6)if(sample)sampleLabels[i] else activity.key else activity.label,activity.icon,
                if(sample&&i<6)sampleDescriptions[i] else activity.description)
        }+activeHabits.filter{ReminderReceiver.parseTime(it.reminder)!=null}.map{h->
            ReminderRow(ReminderReceiver.habitKey(h.id),h.name,"check_box","Habit · ${if(h.isQuantitative)"Manual amount" else h.mode.label}",h)
        }+customRows.map{ReminderRow(it.key,it.title,"bell","Custom daily reminder")}
        fun isConfigured(row:ReminderRow)=if(sample&&row.habit!=null)ReminderReceiver.parseTime(row.habit.reminder)!=null else validTime(row.key)
        val configured=rows.count(::isConfigured)
        val allowed=ReminderReceiver.notificationsAllowed(this)
        fun clock(t:String)=runCatching{displayTime(java.time.LocalTime.parse(t),"h:mm a",Locale.getDefault())}.getOrDefault(t)
        fun permission(){
            if(sample){Demo.blocked(this);return}
            if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),20)
            }else if(!allowed){
                startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
            }else toast("Notifications are allowed")
        }
        fun saveReminder(key:String,hour:Int,minute:Int,customTitle:String?=null):Boolean{
            val success=ReminderReceiver.configure(this,key,hour,minute,customTitle)
            if(success){if(sample)toast("Demo reminder saved · no notification");render()}
            return success
        }
        fun editTime(item:ReminderRow){
            val desired=ReminderReceiver.parseTime(item.habit?.reminder.orEmpty())?:ReminderReceiver.parseTime(stored(item.key))?: (8 to 0)
            val dialog=android.app.TimePickerDialog(this,{_,h,m->
                if(!saveReminder(item.key,h,m))toast("Enable notifications in Settings and retry")
            },desired.first,desired.second,FitTrackDisplayFormat.is24Hour(this))
            dialog.setTitle(item.title);dialog.show();FitScreen.tint(this,dialog)
        }
        fun addReminderDialog(){
            val choices=activityChoices.filterNot{validTime(it.key)}.map{ReminderChoice(it.key,it.label)}+
                activeHabits.filter{ReminderReceiver.parseTime(it.reminder)==null&&!validTime(ReminderReceiver.habitKey(it.id))}.mapIndexed{index,h->
                    val suffix=if(activeHabits.count{it.name.equals(h.name,true)}>1)" · "+(index+1) else ""
                    ReminderChoice(ReminderReceiver.habitKey(h.id),"Habit · "+h.name+suffix)
                }+ReminderChoice(null,"Custom")
            var selectedTime=8 to 0
            val body=col().apply{setPadding(dp(20),dp(8),dp(20),dp(10))}
            body.addView(uiText("Activity or habit",14f,bold=true))
            val selector=Spinner(this@MainActivity).apply{
                adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,choices.map{it.title})
                contentDescription="Reminder activity"
                backgroundTintList=null;setBackgroundColor(android.graphics.Color.TRANSPARENT)
                minimumHeight=dp(52);setPadding(dp(10),dp(6),dp(8),dp(6))
            }
            val dropdown=row().apply{
                background=FitTrackUi.ripple(this@MainActivity,palette.surface,12,palette.divider);setPadding(0,0,dp(12),0)
                addView(selector,LinearLayout.LayoutParams(0,-2,1f))
                addView(HabitNutritionCharts.Symbol(this@MainActivity,"down",palette.secondaryText),LinearLayout.LayoutParams(dp(18),dp(18)))
                setOnClickListener{selector.performClick()}
            }
            body.addView(dropdown,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            val nameLabel=uiText("Custom reminder name",14f,bold=true)
            val name=EditText(this@MainActivity).apply{
                hint="e.g. Swimming practice";contentDescription="Custom reminder name"
                setSingleLine(true);textSize=15f;setTextColor(palette.text);setHintTextColor(palette.secondaryText)
                backgroundTintList=null;background=FitTrackUi.ripple(this@MainActivity,palette.surface,12,palette.divider)
                minimumHeight=dp(48);setPadding(dp(12),dp(8),dp(12),dp(8))
            }
            body.addView(nameLabel,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
            body.addView(name,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            body.addView(uiText("Daily reminder time",14f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
            val timeButton=uiText("",15f,bold=true).apply{
                gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(48);setPadding(dp(12),dp(8),dp(12),dp(8))
                background=FitTrackUi.ripple(this@MainActivity,palette.surface,12,palette.divider)
                isFocusable=true;isClickable=true;contentDescription="Choose reminder time"
            }
            fun refreshTime(){
                val display=clock(ReminderReceiver.timeText(selectedTime.first,selectedTime.second))
                timeButton.text=display;timeButton.contentDescription="Choose reminder time, "+display
            }
            refreshTime()
            timeButton.setOnClickListener{
                android.app.TimePickerDialog(this@MainActivity,{_,hour,minute->selectedTime=hour to minute;refreshTime()},
                    selectedTime.first,selectedTime.second,FitTrackDisplayFormat.is24Hour(this@MainActivity)).apply{setTitle("Reminder time");show();FitScreen.tint(this@MainActivity,this)}
            }
            body.addView(timeButton,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            body.addView(uiText(if(sample)"Demo preview only · no Android notification is scheduled." else "Daily local notification · delivery may vary with Android battery settings.",12.5f,true),
                LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
            val error=uiText("",13f).apply{setTextColor(palette.missed)}
            body.addView(error)
            fun refreshChoice(){
                val custom=choices[selector.selectedItemPosition.coerceIn(choices.indices)].key==null
                nameLabel.visibility=if(custom)View.VISIBLE else View.GONE;name.visibility=nameLabel.visibility
                error.text=""
            }
            selector.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){refreshChoice()}
                override fun onNothingSelected(parent:AdapterView<*>?){}
            }
            selector.setSelection(0);refreshChoice()
            val dialog=AlertDialog.Builder(this).setTitle("Add reminder").setView(ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(body)})
                .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
            dialog.show();FitScreen.tint(this,dialog);dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val choice=choices[selector.selectedItemPosition.coerceIn(choices.indices)]
                val custom=choice.key==null
                val entered=if(custom)name.text.toString().trim() else null
                if(custom){
                    val label=entered.orEmpty()
                    when{
                        !ReminderReceiver.validCustomTitle(label)->{name.error="Enter a reminder name, up to 64 characters";return@setOnClickListener}
                        ReminderReceiver.customReminders(this).any{it.title.equals(label,ignoreCase=true)}->{name.error="A reminder with this name already exists";return@setOnClickListener}
                        activityChoices.any{it.key.equals(label,true)||it.label.equals(label,true)}||activeHabits.any{it.name.equals(label,true)}->{name.error="Choose this activity or habit from the dropdown";return@setOnClickListener}
                    }
                }else if(choice.key!=null&&(validTime(choice.key)||activeHabits.any{ReminderReceiver.habitKey(it.id)==choice.key&&ReminderReceiver.parseTime(it.reminder)!=null})){
                    error.text="This reminder already exists.";return@setOnClickListener
                }
                val key=choice.key?:ReminderReceiver.newCustomKey()
                if(saveReminder(key,selectedTime.first,selectedTime.second,entered)){dialog.dismiss()}
                else error.text="Could not schedule reminder. Allow notifications and retry."
            }
        }
        referenceProfilePanel(top=19,padding=9,start=3,end=3){
            val r=row().apply{minimumHeight=dp(54)}
            r.addView(smallIcon("bell",palette.text,28),LinearLayout.LayoutParams(dp(49),dp(38)).apply{marginEnd=dp(4)})
            val desc=col().apply{
                addView(uiText("Notification Permission",15.5f,bold=true).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)})
                add(this,uiText(if(sample)"Demo reminders · no notifications" else "Get local reminder alerts",13f).apply{if(FitTrackTheme.isDark(this@MainActivity))setTextColor(0xffd7dce3.toInt())},3)
            }
            r.addView(desc,LinearLayout.LayoutParams(0,-2,1f))
            val permissionButton=profileButton(if(sample)"Demo" else if(allowed)"Allowed" else "Allow notifications",sample||allowed){permission()}.apply{minimumHeight=dp(42);setPadding(dp(9),dp(2),dp(9),dp(2));textSize=14f
                if(sample||allowed){
                    if(FitTrackTheme.isDark(this@MainActivity))background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xffa1dff8.toInt(),0xff83cdeb.toInt())).apply{cornerRadius=dp(10).toFloat()}
                    else background=referenceProfileAction(true)
                }else background=referenceProfileAction(false)
            }
            if(stack){addView(r);addView(permissionButton,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})}
            else{r.addView(permissionButton,LinearLayout.LayoutParams(if(sample||allowed)s24Span(224) else -2,-2));addView(r)}
        }
        rows.forEachIndexed{i,item->
            val key=item.key
            val time=if(sample&&item.habit!=null)item.habit.reminder else stored(key)
            val enabled=isConfigured(item)
            val desired=item.habit?.reminder?.takeIf{ReminderReceiver.parseTime(it)!=null}
            referenceProfilePanel(top=if(i==0)15 else 9,padding=7,start=3,end=3){
                val line=row().apply{minimumHeight=dp(55)}
                val iconTint=when(key){"Water"->palette.accent;"Habit check","Sleep log"->if(FitTrackTheme.isDark(this@MainActivity))0xffc2b0f2.toInt() else palette.accent;else->palette.text}
                val icon=if(key=="Weigh-in")S24MeasureGlyph(this@MainActivity,"scale",iconTint) else referencePanelIcon(item.icon,iconTint,30)
                line.addView(icon,LinearLayout.LayoutParams(dp(55),dp(40)))
                val words=col().apply{
                    addView(uiText(item.title,17f,bold=true).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);if(sample&&i<6)contentDescription=key})
                    add(this,uiText(item.description,13f).apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL);if(FitTrackTheme.isDark(this@MainActivity))setTextColor(0xffd9dde4.toInt())},3)
                }
                line.addView(words,LinearLayout.LayoutParams(0,-2,if(stack)1f else 1.35f))
                if(!stack)profileVRule(line,42)
                val controls=if(stack)row().apply{gravity=Gravity.END or Gravity.CENTER_VERTICAL;setPadding(dp(5),0,0,0)} else line
                val previewClock=if(sample&&!enabled&&key=="Meal logging")displayTime(java.time.LocalTime.of(12,30)) else null
                val clockBox=uiText(if(enabled)clock(time) else desired?.let{clock(it)+"\nNot scheduled"}?:previewClock?:"Not scheduled",if(enabled||previewClock!=null)19f else 13f,muted=!enabled&&previewClock==null,bold=false).apply{gravity=Gravity.CENTER;typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)}
                controls.addView(clockBox,if(stack)LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(12)} else LinearLayout.LayoutParams(0,-2,1.15f))
                val toggle=Switch(this@MainActivity).apply{
                    isChecked=enabled;minHeight=dp(48);minWidth=dp(48)
                    contentDescription=if(enabled)"Disable "+item.title else "Enable "+item.title
                    // Explicit checked/unchecked shapes keep the selected toggle bright instead of
                    // Android's default translucent track and dark-on-dark thumb.
                    thumbTintList=null;trackTintList=null
                    thumbDrawable=android.graphics.drawable.GradientDrawable().apply{
                        shape=android.graphics.drawable.GradientDrawable.OVAL
                        setSize(dp(19),dp(19))
                        setColor(android.graphics.Color.WHITE)
                    }
                    trackDrawable=android.graphics.drawable.GradientDrawable().apply{
                        setSize(dp(37),dp(21));cornerRadius=dp(12).toFloat()
                        if(enabled&&FitTrackTheme.isDark(this@MainActivity)){orientation=android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM;colors=intArrayOf(0xffa3dff8.toInt(),0xff80cce9.toInt())}
                        else setColor(if(enabled)palette.accent else if(FitTrackTheme.isDark(this@MainActivity))0xff434954.toInt() else palette.divider)
                        if(!enabled)setStroke(dp(1),if(FitTrackTheme.isDark(this@MainActivity))0xff757e8a.toInt() else palette.divider)
                    }
                    switchMinWidth=dp(39)
                    splitTrack=false
                    setOnClickListener{
                        isChecked=enabled
                        if(enabled){ReminderReceiver.disable(this@MainActivity,key);render()}
                        else editTime(item)
                    }
                }
                controls.addView(toggle,LinearLayout.LayoutParams(dp(49),-2))
                line.isClickable=true;line.isFocusable=true;line.setOnClickListener{editTime(item)}
                addView(line)
                if(stack){addView(controls);controls.isClickable=true;controls.isFocusable=true;controls.setOnClickListener{editTime(item)}}
            }
        }
        val addReminder=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(43);background=referenceProfileAction(false);isClickable=true;isFocusable=true;contentDescription="+  Add reminder"
            addView(smallIcon("plus",if(FitTrackTheme.isDark(this@MainActivity))0xffc2b0f2.toInt() else palette.accent,25),LinearLayout.LayoutParams(dp(28),dp(28)).apply{marginEnd=dp(9)})
            addView(uiText("Add reminder",14f).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)})
            setOnClickListener{addReminderDialog()}
        }
        content.addView(addReminder,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(17);marginStart=dp(3);marginEnd=dp(3)})
        profileSecondarySpace()
        add(content,uiText(if(sample)"$configured of ${rows.size} preview reminders · No notifications scheduled." else "$configured of ${rows.size} active · Delivery may vary with battery settings.",13f,true),5)
        add(content,uiText("Tap a row to adjust its time. Disable to remove a custom reminder.",13f,true),4)
    }
    // Reference-specific surfaces and geometry: independent margins preserve the common navigation.
    // Keep natural wrap for larger accessibility fonts instead of clipping to fixed pixel heights.
    private fun referenceProfileTitle(title:String,subtitle:String,inset:Int=0,top:Int=1) {
        val large=resources.configuration.fontScale>1.15f
        val heading=uiText(title,28f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);setLineSpacing(0f,1f)}
        content.addView(heading,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(if(large)0 else inset);topMargin=dp(top)})
        content.addView(uiText(subtitle,13f,true),LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(if(large)0 else inset);topMargin=dp(1)})
    }
    private fun referenceProfileSurface(radius:Int=10,footer:Boolean=false):android.graphics.drawable.GradientDrawable {
        val dark=FitTrackTheme.isDark(this)
        // The approved progress and goals surfaces are darker than the profile/settings group.
        val a=if(!dark){if(footer)palette.elevated else palette.surface}else if(footer)android.graphics.Color.rgb(22,28,37) else when(screen){
            "Goals"->android.graphics.Color.rgb(14,17,22)
            "Reports"->android.graphics.Color.rgb(16,20,25)
            "Reminders"->android.graphics.Color.rgb(19,22,27)
            else->android.graphics.Color.rgb(20,25,31)
        }
        val b=if(footer||!dark)a else when(screen){
            "Goals"->android.graphics.Color.rgb(5,7,10)
            "Reports"->android.graphics.Color.rgb(7,10,13)
            "Reminders"->android.graphics.Color.rgb(10,13,17)
            else->android.graphics.Color.rgb(13,18,25)
        }
        return android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,intArrayOf(a,b)).apply{
            cornerRadius=dp(radius).toFloat();setStroke(if(dark)(dp(1)*.75f).toInt().coerceAtLeast(1) else dp(1),if(dark)android.graphics.Color.rgb(51,58,66) else palette.divider)
        }
    }
    private fun referenceProfileAction(primary:Boolean,radius:Int=10):android.graphics.drawable.GradientDrawable {
        val dark=FitTrackTheme.isDark(this)
        val a=if(dark){if(primary)android.graphics.Color.rgb(142,218,244) else android.graphics.Color.rgb(45,48,62)}else if(primary)palette.accent else palette.elevated
        val b=if(dark){if(primary)android.graphics.Color.rgb(125,204,243) else android.graphics.Color.rgb(30,34,45)}else a
        return android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(a,b)).apply{cornerRadius=dp(radius).toFloat();setStroke(dp(1),if(dark){if(primary)android.graphics.Color.rgb(180,232,248) else android.graphics.Color.rgb(88,94,115)}else palette.divider)}
    }
    private fun referenceProfilePanel(top:Int=6,padding:Int=7,start:Int=0,end:Int=0,footer:Boolean=false,block:LinearLayout.()->Unit):LinearLayout {
        val panel=col().apply{
            background=referenceProfileSurface(if(footer)11 else 10,footer)
            setPadding(dp(padding),dp(padding),dp(padding),dp(padding));block()
        }
        content.addView(panel,LinearLayout.LayoutParams(-1,-2).apply{
            topMargin=dp(top)
            if(resources.configuration.fontScale<=1.15f&&resources.configuration.screenWidthDp>=360){marginStart=dp(start);marginEnd=dp(end)}
        })
        return panel
    }
    // Original native outline icons specific to the approved profile/goal/settings card hierarchy.
    private fun referencePanelIcon(name:String,tint:Int,size:Int):View{
        if(name !in setOf("layers","flag","ring","cube","tape_roll","cloud_upload","monitor","apple","lightbulb","check_box","bowl","moon_star"))return smallIcon(name,tint,size)
        return object:View(this){
            private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeWidth=1.7f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND;this.color=tint}
            override fun onDraw(c:Canvas){
                val d=minOf(width,height,dp(size)).toFloat();if(d<=0f)return
                c.save();c.translate((width-d)/2,(height-d)/2);c.scale(d/24f,d/24f)
                fun path(vararg xy:Float){val p=android.graphics.Path();p.moveTo(xy[0],xy[1]);for(i in 2 until xy.size step 2)p.lineTo(xy[i],xy[i+1]);c.drawPath(p,ink)}
                when(name){
                    "layers"->{path(12f,2f,22f,9f,12f,16f,2f,9f,12f,2f);path(2f,12f,12f,19f,22f,12f);path(2f,15f,12f,22f,22f,15f)}
                    "flag"->{path(5f,22f,5f,3f,15f,3f,20f,5f,17f,10f,20f,14f,15f,13f,5f,12f)}
                    "ring"->c.drawCircle(12f,12f,9f,ink)
                    "cube"->{path(12f,2f,22f,7f,22f,17f,12f,22f,2f,17f,2f,7f,12f,2f);path(2f,7f,12f,12f,22f,7f);path(12f,12f,12f,22f)}
                    "tape_roll"->{c.drawOval(2f,3f,19f,11f,ink);c.drawOval(7f,5.5f,14f,8.5f,ink);path(2f,7f,2f,17f,5f,20f,22f,20f,22f,11f,14f,11f);for(i in 7..19 step 4)path(i.toFloat(),16f,i.toFloat(),20f)}
                    "cloud_upload"->{val p=android.graphics.Path().apply{moveTo(6f,19f);cubicTo(0f,19f,0f,10f,5f,10f);cubicTo(5f,4f,14f,1f,18f,8f);cubicTo(25f,7f,25f,19f,18f,19f)};c.drawPath(p,ink);path(12f,22f,12f,10f,7f,15f);path(12f,10f,17f,15f)}
                    "monitor"->{c.drawRoundRect(2f,3f,22f,17f,2f,2f,ink);path(12f,17f,12f,21f);path(7f,21f,17f,21f)}
                    "apple"->{val p=android.graphics.Path().apply{moveTo(12f,8f);cubicTo(0f,2f,1f,19f,7f,22f);cubicTo(10f,23f,11f,20f,12f,20f);cubicTo(14f,23f,19f,23f,21f,16f);cubicTo(24f,8f,18f,5f,12f,8f)};c.drawPath(p,ink);path(12f,8f,11f,3f);c.drawOval(12f,1f,18f,5f,ink)}
                    "lightbulb"->{val p=android.graphics.Path().apply{moveTo(8f,17f);cubicTo(8f,13f,3f,13f,3f,8f);cubicTo(3f,0f,21f,0f,21f,8f);cubicTo(21f,13f,16f,13f,16f,17f);close()};c.drawPath(p,ink);path(8f,20f,16f,20f);path(10f,22f,14f,22f)}
                    "check_box"->{c.drawRoundRect(2f,2f,22f,22f,3f,3f,ink);path(6f,12f,10f,16f,18f,8f)}
                    "bowl"->{val p=android.graphics.Path().apply{moveTo(2f,13f);lineTo(22f,13f);cubicTo(22f,24f,2f,24f,2f,13f)};c.drawPath(p,ink);for(x in listOf(7f,12f,17f)){val steam=android.graphics.Path().apply{moveTo(x,10f);cubicTo(x-3,7f,x+3,5f,x,2f)};c.drawPath(steam,ink)}}
                    "moon_star"->{val p=android.graphics.Path().apply{moveTo(17f,2f);cubicTo(4f,1f,0f,13f,7f,20f);cubicTo(14f,26f,24f,18f,22f,11f);cubicTo(13f,16f,8f,8f,17f,2f)};c.drawPath(p,ink);path(18f,3f,18f,9f);path(15f,6f,21f,6f)}
                }
                c.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
    }
    // The approved review-board support panels are separate native overlay typography:
    // verified DejaVu Sans/Bold at 37/28/30px on the 1080px (2.75 density) reference.
    private fun referenceFooterText(text:String,referencePx:Float,bold:Boolean):TextView{
        return uiText(text,referencePx/2.75f,!bold,bold).apply{
            typeface=FitTrackUi.overlaySans(this@MainActivity,bold)
            includeFontPadding=false;letterSpacing=0f;textScaleX=1f
            setLineSpacing(0f,1f)
            if(FitTrackTheme.isDark(this@MainActivity))setTextColor(if(bold)android.graphics.Color.rgb(245,247,255) else android.graphics.Color.rgb(171,182,199))
        }
    }
    private fun referenceProfileFooter(title:String,description:String,top:Int=8,body:LinearLayout.()->Unit){
        val panel=referenceProfilePanel(top=top,padding=9,start=-4,end=-4,footer=true){
            // Tight original programmatic footer geometry. Text may still wrap for large font scale.
            setPadding(dp(10),dp(10),dp(10),dp(3))
            if(FitTrackTheme.isDark(this@MainActivity))background=android.graphics.drawable.GradientDrawable().apply{
                setColor(android.graphics.Color.rgb(22,28,37));cornerRadius=dp(11).toFloat()
                setStroke((dp(1)*.75f).toInt().coerceAtLeast(1),android.graphics.Color.rgb(52,64,79))
            }
            addView(referenceFooterText(title,42f,true).apply{minimumHeight=dp(16);gravity=Gravity.START or Gravity.CENTER_VERTICAL})
            add(this,referenceFooterText(description,34f,false).apply{minimumHeight=dp(12);gravity=Gravity.START or Gravity.CENTER_VERTICAL},2)
            addView(View(this@MainActivity),LinearLayout.LayoutParams(-1,dp(4)))
            profileDivider(this)
            body()
            // Only these isolated footer separators use the measured overlay color/2px rule.
            for(i in 0 until childCount){
                val child=getChildAt(i)
                if(child.javaClass==View::class.java&&child.layoutParams.height==dp(1)){
                    if(FitTrackTheme.isDark(this@MainActivity))child.setBackgroundColor(android.graphics.Color.rgb(48,60,75))
                    child.layoutParams=child.layoutParams.apply{height=(dp(1)*.75f).toInt().coerceAtLeast(1)}
                }
            }
        }
        if(resources.configuration.fontScale<=1.15f&&resources.configuration.screenWidthDp>=360)panel.layoutParams=(panel.layoutParams as LinearLayout.LayoutParams).apply{
            marginStart=-dp(4)-1;marginEnd=-dp(4)-2
        }
    }
    private fun referenceProfileFootRow(parent:LinearLayout,title:String,value:String,click:(()->Unit)?=null){
        val r=row().apply{minimumHeight=dp(if(click!=null)48 else 32);gravity=Gravity.CENTER_VERTICAL;setPadding(0,0,0,0)}
        r.addView(referenceFooterText(title,35f,false),LinearLayout.LayoutParams(0,-2,1f))
        r.addView(referenceFooterText(value.replace("  ›"," →"),35f,true).apply{
            gravity=Gravity.END
            if(value.endsWith("%") && value.dropLast(1).toDoubleOrNull()!=null){
                contentDescription="$title, ${value.dropLast(1)} percent"
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
        },LinearLayout.LayoutParams(0,-2,1.1f))
        if(click!=null){r.isClickable=true;r.isFocusable=true;r.contentDescription="$title, $value";r.setOnClickListener{click()}}
        parent.addView(r)
    }
    private fun referenceProfileMenu(parent:LinearLayout,icon:String,title:String,subtitle:String,onTap:()->Unit){
        val r=row().apply{minimumHeight=dp(48);setPadding(dp(9),dp(5),dp(9),dp(5))}
        r.addView(smallIcon(icon,palette.text,19),LinearLayout.LayoutParams(dp(29),dp(26)).apply{marginEnd=dp(5)})
        val labels=col().apply{addView(uiText(title,13f,bold=true));add(this,uiText(subtitle,11f,true),1)}
        r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
        r.addView(smallIcon("chevron",palette.secondaryText,15),LinearLayout.LayoutParams(dp(19),dp(22)))
        r.contentDescription="$title, $subtitle";r.isClickable=true;r.isFocusable=true;r.setOnClickListener{onTap()}
        parent.addView(r)
    }
    private fun sync(){
        referenceProfileTitle("Data Sync Center","Data sources & access",3)
        val availability=runCatching{JSONObject(syncPrefs.getString("availability","{}"))}.getOrDefault(JSONObject())
        val states=availability.keys().asSequence().map{it to availability.optString(it)}.toList()
        val last=syncPrefs.getLong("last_sync",0L)
        val attempt=syncPrefs.getLong("last_attempt",0L)
        val sdkAvailable=!demoSession&&runCatching{HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE}.getOrDefault(false)
        val cache=daysJson()
        val today=Demo.today(this)
        val datedCache=cache.keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}
            .filter{!it.isAfter(today)}.sortedDescending().toList()
        fun stamp(ms:Long)=FitTrackDisplayFormat.dateTime(this@MainActivity,Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime(),"d MMM uuuu","h:mm a")
        fun recordDate(date:LocalDate)=displayDate(date,"d MMM uuuu")
        data class CachedReading(val date:LocalDate,val rawOrigin:String)
        fun latest(key:String):CachedReading?=datedCache.firstNotNullOfOrNull{date->
            val item=cache.optJSONObject(date.toString())?:return@firstNotNullOfOrNull null
            if(key=="nutrition"){
                if(!NutritionImport.hasCachedNutrition(item,nutritionPreference()))return@firstNotNullOfOrNull null
                val raw=item.optString("mealsSource").ifBlank{
                    NutritionImport.keys.firstNotNullOfOrNull{k->item.optString(k+"Source").takeIf{it.isNotBlank()}}.orEmpty()
                }
                CachedReading(date,raw)
            }else if(item.optDouble(key).let{it.isFinite()&&it>=0})CachedReading(date,item.optString(key+"Source").trim()) else null
        }
        fun installedLabel(pkg:String):String?=runCatching{
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()
        }.getOrNull()
        fun displayOrigin(raw:String)=if(demoSession)"Sample data" else DataSyncPresentation.friendlyOrigins(raw,::installedLabel)
        fun permissions(){
            if(demoSession){Demo.blocked(this);return}
            if(HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)permissionLauncher.launch(FitTrackSync.permissions)
            else toast("Health Connect unavailable")
        }
        val permissionsNeeded=states.any{it.second=="permission missing"}
        val failed=states.any{it.second!="ok"&&it.second!="no records"&&it.second!="permission missing"}
        val didRead=states.any{it.second=="ok"||it.second=="no records"}
        val returnedRecords=states.any{it.second=="ok"}
        val overviewStatus=when{
            demoSession->"Sample data"
            busy->"Reading records"
            !sdkAvailable->"Health Connect unavailable"
            states.isEmpty()&&attempt>0->"Read not completed"
            permissionsNeeded->"Some access needed"
            failed&&didRead->"Partial read"
            failed->"Read issue"
            didRead&&!returnedRecords->"No records returned"
            didRead->"Last read completed"
            else->"Not synced yet"
        }
        val overview=nutritionCard().apply{
            val heading=row()
            heading.addView(smallIcon("sync",palette.accent,23),LinearLayout.LayoutParams(dp(29),dp(25)).apply{marginEnd=dp(7)})
            heading.addView(uiText("Sync overview",16f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            heading.addView(uiText(if(demoSession)"Demo" else "Read only",12f,bold=true).apply{
                background=FitTrackUi.round(this@MainActivity,palette.elevated,9,palette.divider);setPadding(dp(8),dp(4),dp(8),dp(4))
            })
            addView(heading)
            addView(uiText(overviewStatus,22f,bold=true).apply{
                setTextColor(if(!demoSession&&!busy&&(!sdkAvailable||permissionsNeeded||failed))palette.secondaryText else palette.text)
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
            if(demoSession){
                addView(uiText("Demo session · no live sync",13f,true))
                addView(uiText("Sample records only. Exit demo to sync your own data.",12.5f,true))
            }else{
                addView(uiText("Last successful read",12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
                addView(uiText(if(last>0)stamp(last) else "Not yet",15.5f,bold=true))
                // Do not display the same timestamp twice, or call a partial/failed attempt a successful sync.
                if(attempt>0&&attempt!=last)addView(uiText("Last attempt · "+stamp(attempt),13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
                val notice=when{
                    busy->"Checking permitted data types…"
                    !sdkAvailable->"Health Connect is not currently available. Saved data stays on this phone."
                    permissionsNeeded&&didRead&&!returnedRecords->"Some permissions are missing; accessible data types returned no records."
                    permissionsNeeded->"Review permissions to allow missing data types."
                    failed->"Some reads did not complete; earlier cached records may remain."
                    states.isEmpty()&&attempt>0->"The last attempt did not complete; earlier cache may remain."
                    didRead&&!returnedRecords->"Accessible data types returned no matching records in the last 30-day read."
                    else->"Results are from the last read, not live connection status."
                }
                addView(uiText(notice,12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
                addView(uiText("Auto sync on app use after 5 minutes; Nutrition may refresh sooner. No background schedule.",12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
            }
            addView(s24Action(if(busy)"Reading…" else "Sync Now","Refresh records",icon="sync",filled=true,compact=true){
                if(demoSession)Demo.blocked(this@MainActivity)else refresh()
            }.apply{isEnabled=!busy;isClickable=!busy;alpha=if(busy).6f else 1f},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
            if(!demoSession&&sdkAvailable)addView(s24Action("Review permissions","Review permissions",icon="shield",compact=true){permissions()},
                LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        s24Place(content,overview,topPx=18,insetPx=2)
        if(!demoSession)s24Place(content,s24Action("Cloud sync","Cloud sync",icon="cloud_upload",compact=true){FitTrackCloudSettings.show(this@MainActivity)},topPx=12,insetPx=2)
        s24Place(content,uiText("Data sources",17f,bold=true),topPx=22,insetPx=4)
        s24Place(content,uiText(if(demoSession)"These are sample records, not connected devices." else "Sources below reflect saved readings and last-read access results.",12.5f,true),topPx=4,insetPx=4)

        fun tone(s:DataSyncPresentation.Status)=when(s.tone){
            DataSyncPresentation.Tone.POSITIVE->palette.success
            DataSyncPresentation.Tone.NEEDS_ATTENTION->s24Violet
            else->palette.secondaryText
        }
        fun sourceLine(parent:LinearLayout,key:String,title:String){
            val observation=latest(key)
            val status=DataSyncPresentation.status(availability.optString(key),observation!=null,sdkAvailable,busy,demoSession)
            val line=col().apply{setPadding(dp(2),dp(7),dp(2),dp(7))}
            val top=row().apply{gravity=Gravity.TOP}
            top.addView(uiText(title,14.5f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            top.addView(uiText(status.text,12.5f,bold=true).apply{gravity=Gravity.END;setTextColor(tone(status))},LinearLayout.LayoutParams(0,-2,1.2f).apply{marginStart=dp(6)})
            line.addView(top)
            observation?.let{item->
                val writer=displayOrigin(item.rawOrigin)
                line.addView(uiText(writer+" · Latest cached day "+recordDate(item.date),12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
            }
            parent.addView(line)
        }
        fun groupHeader(parent:LinearLayout,title:String,icon:String,actionLabel:String?=null,onTap:(()->Unit)?=null){
            val top=row().apply{minimumHeight=dp(38);gravity=Gravity.CENTER_VERTICAL}
            top.addView(smallIcon(icon,s24Violet,22),LinearLayout.LayoutParams(dp(27),dp(25)).apply{marginEnd=dp(6)})
            top.addView(uiText(title,16f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            if(onTap!=null){
                top.addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(20),dp(21)))
                top.contentDescription="$title, "+(actionLabel?:"Open")
                top.isFocusable=true;top.isClickable=true;top.setOnClickListener{onTap()}
            }
            parent.addView(top)
        }
        fun divider(parent:LinearLayout){parent.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)))}
        val activity=nutritionCard().apply{
            groupHeader(this,"Activity & Steps","shoe","Open steps"){openSteps(today)}
            sourceLine(this,"steps","Steps")
            divider(this);sourceLine(this,"exerciseMinutes","Workouts")
            divider(this);sourceLine(this,"distanceKm","Distance")
            divider(this);sourceLine(this,"activeCalories","Active calories")
        }
        s24Place(content,activity,topPx=13,insetPx=2)
        val nutrition=nutritionCard().apply{
            groupHeader(this,"Nutrition","nutrition","Open nutrition"){day=today;nutritionPeriod=0;open("Nutrition")}
            sourceLine(this,"nutrition","Food records")
            val preference=nutritionPreference()
            addView(uiText(if(demoSession)"Sample writer selection" else if(preference==null)"Writer: Automatic" else "Writer: "+DataSyncPresentation.friendlyOrigin(preference,::installedLabel),12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            addView(s24Action("Nutrition sources","Nutrition sources",icon="nutrition",compact=true){nutritionSources()},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        s24Place(content,nutrition,topPx=12,insetPx=2)
        val savedScale=ScaleHistory.read(this).firstOrNull{validScaleMetric(it,"Weight")!=null}
        val scale=nutritionCard().apply{
            groupHeader(this,"Physical scale","measure","Open Measure"){open("Measure")}
            addView(uiText(if(savedScale!=null)if(demoSession)"Sample saved measurement" else "Saved on this phone" else "No saved readings",14.5f,bold=true))
            savedScale?.let{entry->addView(uiText("Last saved · "+displayScaleTimestamp(entry.timestamp),12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})}
            addView(uiText("Local history, separate from Health Connect weight.",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        }
        s24Place(content,scale,topPx=12,insetPx=2)
        val body=nutritionCard().apply{
            groupHeader(this,"Body metrics (Health Connect)","measure")
            sourceLine(this,"weight","Weight")
            divider(this);sourceLine(this,"bodyFat","Body fat")
        }
        s24Place(content,body,topPx=12,insetPx=2)
        val recovery=nutritionCard().apply{
            groupHeader(this,"Sleep","moonstar","Open sleep"){navigateDestination("Sleep")}
            sourceLine(this,"sleepHours","Sleep duration")
            divider(this)
            groupHeader(this,"Hydration","water","Open water"){day=today;logDialog("water")}
            sourceLine(this,"water","Water intake")
        }
        s24Place(content,recovery,topPx=12,insetPx=2)
        fun advancedDiagnostics(){
            val panel=col().apply{setPadding(dp(18),dp(4),dp(18),dp(14))}
            panel.addView(uiText(if(demoSession)"Demo: sample store only. No real Health Connect reads." else "Read-only Health Connect diagnostics. Package identifiers identify recorded writers, not currently connected devices.",13f,true))
            if(!demoSession){
                add(panel,uiText("SDK available: $sdkAvailable",13f,bold=true),8)
                add(panel,uiText("Last successful read: "+(if(last>0)stamp(last) else "Never"),13f,true),4)
                add(panel,uiText("Last attempt: "+(if(attempt>0)stamp(attempt) else "Never"),13f,true),4)
                val storedStatus=syncPrefs.getString("status",null)?:data.get("sync_status")
                if(storedStatus.isNotBlank())add(panel,uiText(storedStatus,13f,true),5)
                add(panel,uiText("Raw read results",15f,bold=true),10)
                if(states.isEmpty())add(panel,uiText("No saved read results.",13f,true),4)
                states.forEach{(key,state)->add(panel,uiText("$key · $state",13f,true),5)}
                add(panel,uiText("Cached record origins",15f,bold=true),10)
                val keys=listOf("steps","exerciseMinutes","distanceKm","activeCalories","nutrition","weight","bodyFat","sleepHours","water")
                val cached=keys.mapNotNull{k->latest(k)?.let{k to it}}
                if(cached.isEmpty())add(panel,uiText("No cached origins.",13f,true),4)
                cached.forEach{(key,record)->add(panel,uiText("$key · ${record.rawOrigin.ifBlank{"Unknown origin"}} · "+recordDate(record.date),13f,true),5)}
            }
            panel.addView(s24Action("Open imported metrics","Open imported metrics",icon="analytics",compact=true){
                // Raw writer and source choices stay in diagnostics rather than on the main sync page.
                metric="Weight";weightSource=1;open("Analytics")
            }.apply{visibility=if(demoSession)View.GONE else View.VISIBLE},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
            val dialog=AlertDialog.Builder(this).setTitle("Advanced Diagnostics")
                .setView(ScrollView(this).apply{addView(panel)})
                .setNeutralButton("Scale diagnostics"){_,_->startActivity(Intent(this@MainActivity,BluetoothScanActivity::class.java).putExtra("section","advanced"))}
                .setPositiveButton("Close",null).create()
            // Dismiss before navigation to avoid leaving the modal over the imported metrics page.
            val imported=panel.getChildAt(panel.childCount-1)
            imported.setOnClickListener{dialog.dismiss();metric="Weight";weightSource=1;open("Analytics")}
            dialog.show();FitScreen.tint(this,dialog)
        }
        s24Place(content,s24Action("Advanced Diagnostics","Advanced Diagnostics",icon="pulse",compact=true){advancedDiagnostics()},topPx=16,insetPx=2)
    }
    private fun refresh() {
        if(FitTrackManualSync.running)return
        if(demoSession){Demo.blocked(this);return}
        if(busy)return
        if(HealthConnectClient.getSdkStatus(this)!=HealthConnectClient.SDK_AVAILABLE){data.set("sync_status","Health Connect unavailable");render();return}
        busy=true;data.set("sync_status","Reading Health Connect…");render()
        lifecycleScope.launch {
            val status=try { FitTrackSync.refresh(this@MainActivity,30) } catch(e:Exception) { "Sync failed: "+(e.message ?: "Unknown error") }
            busy=false;data.set("sync_status",status);if(!screen.startsWith("Log "))render()
        }
    }
    private fun savedProfileAvatar():android.graphics.Bitmap?{
        if(demoSession)return null
        val picture=java.io.File(filesDir,"profile_avatar.jpg")
        return if(picture.isFile)runCatching{android.graphics.BitmapFactory.decodeFile(picture.absolutePath)}.getOrNull() else null
    }
    private fun paintProfileAvatar(frame:FrameLayout,rawName:String,bitmap:android.graphics.Bitmap?,initialSize:Float){
        frame.removeAllViews()
        if(bitmap!=null)frame.addView(ImageView(this).apply{setImageBitmap(bitmap);scaleType=ImageView.ScaleType.CENTER_CROP},FrameLayout.LayoutParams(-1,-1))
        else if(rawName.isNotBlank()){
            val initials=if(demoSession&&rawName=="FitTrack User")"FT" else rawName.trim().split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
            frame.addView(uiText(initials,initialSize,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
        }else frame.addView(FitTrackUi.icon(this,"profile",palette.secondaryText),FrameLayout.LayoutParams(dp(35),dp(35),Gravity.CENTER))
    }
    private fun profileAvatarFrame(rawName:String,bitmap:android.graphics.Bitmap?,initialSize:Float)=FrameLayout(this).apply{
        background=android.graphics.drawable.GradientDrawable().apply{
            shape=android.graphics.drawable.GradientDrawable.OVAL
            colors=if(FitTrackTheme.isDark(this@MainActivity))intArrayOf(android.graphics.Color.rgb(41,56,76),android.graphics.Color.rgb(13,21,30)) else intArrayOf(palette.elevated,palette.surface)
            setStroke(dp(2),palette.accent)
        }
        clipToOutline=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        paintProfileAvatar(this,rawName,bitmap,initialSize)
    }
    private fun commitProfileAvatar(bitmap:android.graphics.Bitmap):Boolean{
        if(demoSession)return false
        val target=java.io.File(filesDir,"profile_avatar.jpg")
        val temp=java.io.File(filesDir,"profile_avatar.tmp")
        return runCatching{
            temp.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,it))}
            check(temp.renameTo(target))
        }.isSuccess.also{temp.delete()}
    }
    private fun editDisplayName() {
        if(profileEditDialog?.isShowing==true)return
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val dialog=android.app.Dialog(this)
        profileEditDialog=dialog;pendingProfileAvatar=null
        // Keep the native modal and its real underlying Profile; in the approved dark demo,
        // dim header + scrolling content independently so the dock remains legible.
        val selectiveDim=demoSession&&FitTrackTheme.isDark(this)
        val behind=if(selectiveDim)content.parent as? ScrollView else null
        val behindHeader=(behind?.parent as? LinearLayout)?.getChildAt(0)
        val oldScrollForeground=behind?.foreground
        val oldHeaderForeground=behindHeader?.foreground
        val canDim=selectiveDim&&behind!=null&&behindHeader!=null
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val stack=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350
        val panel=uiCard(24).apply{
            background=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(android.graphics.Color.rgb(28,33,40),android.graphics.Color.rgb(9,12,15))).apply{cornerRadius=dp(24).toFloat();setStroke(dp(1),android.graphics.Color.rgb(65,72,84))} else referenceProfileSurface(24)
            if(resources.configuration.screenHeightDp>=720&&resources.configuration.fontScale<=1.15f)minimumHeight=dp(373)
            setPadding(dp(19),dp(10),dp(16),dp(20))
            isFocusableInTouchMode=true
        }
        var selectedSex=when(p.getInt("sex",-1)){0->0;1->1;else->-1}
        val nameInput=field("Display name",data.get("name"),false).apply{
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters=arrayOf(android.text.InputFilter.LengthFilter(80));textSize=15f
        }
        val ageInput=field("Age (years)",if(p.contains("age"))p.getInt("age",0).toString() else "").apply{
            inputType=InputType.TYPE_CLASS_NUMBER;textSize=19f
        }
        val heightInput=field("Height (cm)",if(p.contains("height"))p.getInt("height",0).toString() else "").apply{
            inputType=InputType.TYPE_CLASS_NUMBER;textSize=19f
        }
        panel.addView(View(this).apply{background=FitTrackUi.round(this@MainActivity,palette.secondaryText,5)},LinearLayout.LayoutParams(dp(45),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL})
        val heading=row()
        val titles=col().apply{
            addView(uiText("Edit Profile",26f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);contentDescription="Edit profile"})
            add(this,uiText("Update your basic information",14f,true),2)
        }
        heading.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        heading.addView(FitTrackUi.iconButton(this,"close","Close edit profile"){dialog.dismiss()},LinearLayout.LayoutParams(dp(48),dp(48)))
        add(panel,heading,10)
        val body=col()
        val photoAvatar=profileAvatarFrame(data.get("name"),savedProfileAvatar(),23f)
        val photoStatus=uiText(if(demoSession)"Demo photo preview" else "Photo stays on this phone",12f,true)
        val photoChange=profileButton("Change photo"){
            if(demoSession)Demo.blocked(this@MainActivity)
            else{
                avatarRequestDialog=dialog
                runCatching{avatarPicker.launch("image/*")}.onFailure{
                    avatarRequestDialog=null;toast("Could not open photo picker")
                }
            }
        }.apply{
            contentDescription="Change profile photo";minimumHeight=dp(48)
            background=referenceProfileAction(false,10)
        }
        body.addView(row().apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(5),0,dp(6))
            addView(photoAvatar,LinearLayout.LayoutParams(dp(58),dp(58)).apply{marginEnd=dp(12)})
            val labels=col().apply{
                addView(uiText("Profile photo",15f,bold=true))
                addView(photoStatus)
            }
            addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            if(!stack)addView(photoChange,LinearLayout.LayoutParams(-2,-2))
        })
        if(stack)add(body,photoChange,4)
        profileAvatarPreview={bitmap->
            paintProfileAvatar(photoAvatar,data.get("name"),bitmap,23f)
            photoStatus.text="Photo selected · Save to apply"
        }
        profileDivider(body)
        fun formRow(icon:String,title:String,input:EditText,unit:String){
            val compact=title=="Name"
            val r=row().apply{minimumHeight=dp(if(compact)44 else 60);setPadding(0,dp(3),0,dp(3))}
            r.addView(smallIcon(icon,palette.text,25),LinearLayout.LayoutParams(dp(43),dp(if(compact)30 else 36)))
            r.addView(uiText(title,if(compact)14f else 15f,bold=true).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)},LinearLayout.LayoutParams(0,-2,.9f))
            val fieldBox=row().apply{
                background=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(android.graphics.Color.rgb(29,34,42),android.graphics.Color.rgb(17,21,27))).apply{cornerRadius=dp(10).toFloat();setStroke(dp(1),android.graphics.Color.rgb(88,97,112))}else referenceProfileSurface(10)
                input.background=null;input.minHeight=dp(if(compact)42 else 42);input.setPadding(dp(12),dp(3),dp(5),dp(3))
                input.textSize=if(compact)15f else 20f
                if(!compact)input.typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.BOLD)
                setPadding(0,0,dp(8),0)
            }
            fieldBox.addView(input,if(unit.isBlank())LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(dp(if(stack)65 else 62),-2))
            if(unit.isNotBlank()){fieldBox.addView(uiText(unit,15f).apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)});fieldBox.addView(View(this@MainActivity),LinearLayout.LayoutParams(0,1,1f));fieldBox.addView(smallIcon("chevron",palette.text,13).apply{rotation=90f;contentDescription="Edit $title";isClickable=true;isFocusable=true;setOnClickListener{input.requestFocus();(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)}},LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginStart=dp(6)})}
            if(stack){
                body.addView(r)
                body.addView(fieldBox,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(43);bottomMargin=dp(8)})
            }else{r.addView(fieldBox,LinearLayout.LayoutParams(0,-2,1.83f));body.addView(r)}
            profileDivider(body)
        }
        formRow("profile","Name",nameInput,"")
        formRow("calendar","Age",ageInput,"years")
        formRow("tape","Height",heightInput,"cm")
        val sexRow=row().apply{minimumHeight=dp(52);setPadding(0,dp(4),0,dp(4))}
        sexRow.addView(smallIcon("profile",palette.text,25),LinearLayout.LayoutParams(dp(34),dp(35)))
        sexRow.addView(uiText("Sex",16f,bold=true).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);contentDescription="Sex used for estimates"},LinearLayout.LayoutParams(0,-2,.90f))
        val seg=row().apply{
            background=referenceProfileSurface(10)
            setPadding(dp(2),dp(2),dp(2),dp(2))
        }
        val values=listOf(1,0,-1)
        val labels=listOf("Female","Male","Not set")
        val buttons=mutableListOf<TextView>()
        fun restyle(){
            buttons.forEachIndexed{i,b->
                val selected=selectedSex==values[i]
                b.isSelected=selected
                b.background=if(selected&&FitTrackTheme.isDark(this@MainActivity))android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(android.graphics.Color.rgb(193,179,246),android.graphics.Color.rgb(169,154,227))).apply{cornerRadius=dp(10).toFloat();setStroke(dp(1),android.graphics.Color.rgb(224,215,249))}else FitTrackUi.ripple(this@MainActivity,if(selected){
                    if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(186,171,236) else palette.accent
                }else android.graphics.Color.TRANSPARENT,10)
                b.setTextColor(if(selected)palette.background else palette.text);b.typeface=android.graphics.Typeface.create("sans-serif",if(selected)android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }
        labels.forEachIndexed{i,label->
            val control=uiText(label,14f,bold=false).apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL);
                minimumHeight=dp(42);gravity=Gravity.CENTER;isClickable=true;isFocusable=true
                setOnClickListener{selectedSex=values[i];restyle()}
            }
            buttons.add(control);seg.addView(control,LinearLayout.LayoutParams(0,-2,1f))
        }
        restyle()
        if(stack){body.addView(sexRow);body.addView(seg,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(8);bottomMargin=dp(6)})}
        else{sexRow.addView(seg,LinearLayout.LayoutParams(0,-2,2.4f));body.addView(sexRow)}
        add(body,uiText("Age, height and sex are used for future scale estimates. Saved readings stay unchanged.",12f,true).apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)},2)
        val scroll=object:ScrollView(this){
            override fun onMeasure(widthSpec:Int,heightSpec:Int){
                val desired=(resources.displayMetrics.heightPixels*(if(stack).52f else .48f)).toInt()
                val available=View.MeasureSpec.getSize(heightSpec)
                val cap=if(View.MeasureSpec.getMode(heightSpec)==View.MeasureSpec.UNSPECIFIED)desired else minOf(desired,available)
                super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(cap.coerceAtLeast(0),View.MeasureSpec.AT_MOST))
            }
        }.apply{isVerticalScrollBarEnabled=false;addView(body)}
        add(panel,scroll,3)
        val actions=row()
        actions.addView(profileButton("Cancel"){dialog.dismiss()}.apply{background=referenceProfileAction(false);minimumHeight=dp(48)},LinearLayout.LayoutParams(0,-2,1f))
        val save=profileButton("Save profile",true){
            val age=ageInput.text.toString().trim().toIntOrNull()
            val height=heightInput.text.toString().trim().toIntOrNull()
            val hasExisting=p.contains("age")||p.contains("height")||p.contains("sex")
            val needsEstimate=hasExisting||ageInput.text.isNotBlank()||heightInput.text.isNotBlank()||selectedSex!=-1
            if(needsEstimate){
                if(age==null||age !in 1..120){ageInput.error="Enter age from 1 to 120 years";ageInput.requestFocus();return@profileButton}
                if(height==null||height !in 80..250){heightInput.error="Enter height from 80 to 250 cm";heightInput.requestFocus();return@profileButton}
                if(selectedSex==-1){toast("Select sex used for estimates");return@profileButton}
            }
            val photo=pendingProfileAvatar
            if(photo!=null&&!demoSession&&!commitProfileAvatar(photo)){
                toast("Could not save photo");return@profileButton
            }
            if(needsEstimate&&age!=null&&height!=null)p.edit().putInt("age",age).putInt("height",height).putInt("sex",selectedSex).apply()
            data.set("name",nameInput.text.toString().trim())
            dialog.dismiss();render()
        }
        save.contentDescription="Save profile";save.text="Save";save.background=if(FitTrackTheme.isDark(this))android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xff98dcfc.toInt(),0xff86d3f9.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(dp(1),0xffa2dff8.toInt())},null) else referenceProfileAction(true);save.minimumHeight=dp(48)
        actions.addView(save,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(8)})
        FitScreen.compactDialogActions(this,actions,(0 until actions.childCount).map{actions.getChildAt(it) as TextView})
        add(panel,actions,8);dialog.setContentView(panel)
        dialog.setCancelable(true);dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply{
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);setDimAmount(if(canDim)0f else .35f)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            attributes=attributes.apply{y=dp(if(resources.configuration.screenHeightDp>=720)125 else 12);windowAnimations=0}
        }
        dialog.setOnDismissListener{
            if(canDim){behind?.foreground=oldScrollForeground;behindHeader?.foreground=oldHeaderForeground}
            if(avatarRequestDialog===dialog)avatarRequestDialog=null
            if(profileEditDialog===dialog){
                profileEditDialog=null;profileAvatarPreview=null;pendingProfileAvatar=null
            }
        }
        dialog.show()
        if(canDim){
            behind?.foreground=android.graphics.drawable.ColorDrawable(android.graphics.Color.argb(89,0,0,0))
            behindHeader?.foreground=android.graphics.drawable.ColorDrawable(android.graphics.Color.argb(89,0,0,0))
        }
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels-dp(16),dp(520)),android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        panel.requestFocus()
        if(ValueAnimator.areAnimatorsEnabled()){
            panel.translationY=dp(14).toFloat();panel.alpha=.4f
            panel.animate().translationY(0f).alpha(1f).setDuration(200).start()
        }
    }

    private fun profileMetric(parent:LinearLayout,title:String,value:String) {
        val box=uiCard(13).apply {
            gravity=Gravity.CENTER;setPadding(dp(7),dp(10),dp(7),dp(10))
            addView(uiText(value,21f,bold=true).apply{gravity=Gravity.CENTER;setLineSpacing(0f,1.0f)})
            addView(uiText(title,12f,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(5),0,0)})
        }
        parent.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(5)})
    }
    private fun profile() {
        referenceProfileTitle("My Profile",if(demoSession)"Demo Account • Personalized for Scale Estimation" else "Personalized for Scale Estimation",0)
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val rawName=data.get("name")
        val name=rawName.ifBlank{"Your profile"}
        val age=p.getInt("age",0).takeIf{it>0};val height=p.getInt("height",0).takeIf{it>0}
        val sex=when(p.getInt("sex",-1)){0->"Male";1->"Female";else->null}
        referenceProfilePanel(top=6,padding=12,start=-4,end=-4){
            setPadding(dp(12),dp(12),dp(12),dp(12))
            val identity=row().apply{gravity=Gravity.TOP}
            val avatar=profileAvatarFrame(rawName,savedProfileAvatar(),30f)
            identity.addView(avatar,LinearLayout.LayoutParams(dp(78),dp(78)).apply{marginEnd=dp(12)})
            val textBox=col().apply{
                setPadding(0,dp(7),0,0)
                addView(referenceBodyLabel(name,20f,bold=true))
                add(this,referenceBodyLabel(if(demoSession)"Demo Profile" else "Private local profile",13f,true),3)
            }
            identity.addView(textBox,LinearLayout.LayoutParams(0,-2,1f))
            val pencil=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,24)
                addView(smallIcon("edit",palette.text,23),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                contentDescription="Edit profile";isClickable=true;isFocusable=true
                minimumWidth=dp(48);minimumHeight=dp(48)
                setOnClickListener{editDisplayName()}
            }
            identity.addView(pencil,LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginStart=dp(5)})
            addView(identity)
            addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(12);bottomMargin=dp(9)})
            val stacked=resources.configuration.fontScale>1.15f||resources.configuration.screenWidthDp<350
            val values=if(stacked)col() else row().apply{gravity=Gravity.CENTER_VERTICAL}
            fun physicalFact(title:String,value:String?,unit:String,icon:String){
                val box=col().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(3),dp(5),dp(3),dp(3))}
                val labelRow=row().apply{gravity=Gravity.CENTER}
                labelRow.addView(smallIcon(icon,s24Violet,17),LinearLayout.LayoutParams(dp(21),dp(22)).apply{marginEnd=dp(3)})
                labelRow.addView(uiText(title,13.5f,true))
                box.addView(labelRow)
                val valueRow=row().apply{gravity=Gravity.CENTER}
                valueRow.addView(uiText(value?:"—",19f,bold=true))
                if(value!=null&&unit.isNotBlank())valueRow.addView(uiText(" "+unit,12f,true).apply{setPadding(0,0,0,dp(2))})
                box.addView(valueRow)
                box.contentDescription="$title, "+(value?: "not recorded")+(if(value!=null&&unit.isNotBlank())" $unit" else "")
                box.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                values.addView(box,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            }
            physicalFact("Age",age?.toString(),"years","calendar")
            if(stacked)profileDivider(values) else profileVRule(values,37)
            physicalFact("Height",height?.toString(),"cm","tape")
            if(stacked)profileDivider(values) else profileVRule(values,37)
            physicalFact("Sex",sex,"","profile")
            add(this,values,4)
        }
        data class Destination(val icon:String,val title:String,val subtitle:String,val tint:Int,val action:()->Unit)
        fun listGroup(title:String,items:List<Destination>){
            val section=col()
            val eyebrow=uiText(title,12.5f,true,bold=true).apply{
                setPadding(dp(10),0,dp(10),dp(5));isAccessibilityHeading=true
            }
            section.addView(eyebrow,LinearLayout.LayoutParams(-1,-2))
            items.forEachIndexed{i,item->
                if(i>0)section.addView(View(this).apply{setBackgroundColor(palette.divider)},
                    LinearLayout.LayoutParams(-1,dp(1)).apply{marginStart=dp(64);marginEnd=dp(10)})
                profileNavigationRow(section,item.title,item.subtitle,item.icon,item.tint,item.action)
            }
            add(content,section,12)
        }
        val dark=FitTrackTheme.isDark(this)
        val sage=if(dark)android.graphics.Color.rgb(155,220,185) else android.graphics.Color.rgb(35,117,78)
        val amber=if(dark)android.graphics.Color.rgb(239,195,127) else android.graphics.Color.rgb(139,85,21)
        listGroup("Body & measurements",listOf(
            Destination("cube","3D body view","Visualize shape",s24Violet){launch(BodyModelActivity::class.java)},
            Destination("tape_roll","Body measurements","Log circumferences",palette.accent){launch(BodyMeasurementsActivity::class.java)}
        ))
        listGroup("Data & reports",listOf(
            Destination("cloud_upload","Devices & data sync","Sources & permissions",palette.accent){open("Data sync")},
            Destination("analytics","Reports","Trends & summaries",sage){open("Reports")},
            Destination("export","AI Share","Share a local progress summary",palette.accent){aiShareRange()},
            Destination("export","Data export & backup","Private local records",s24Violet){dataManagementMenu()}
        ))
        listGroup("Preferences",listOf(
            Destination("bell","Reminders","Local daily alerts",amber){open("Reminders")},
            Destination("settings","Settings","Privacy & more",palette.accent){open("Settings")}
        ))
    }
    private fun aiShareRange(){
        val options=AiShareReport.Range.values()
        AlertDialog.Builder(this).setTitle("AI Share")
            .setItems(options.map{it.label}.toTypedArray()){_,index->aiSharePreview(options[index])}
            .setNegativeButton("Cancel",null).show()
    }
    private fun aiSharePreview(range:AiShareReport.Range){
        val end=Demo.today(this)
        val start=range.start(end)
        val days=(java.time.temporal.ChronoUnit.DAYS.between(start,end)+1).toInt()
        val points=mutableListOf<AiShareReport.Series>()
        val totalNames=setOf("Steps","Calories","Protein intake","Sleep","Water intake (L)","Exercise (minutes)")
        (ScaleHistory.units.keys+analyticKeys.keys).distinct().forEach{name->
            val label=if(name in ScaleHistory.units)"Scale $name" else name
            points+=AiShareReport.Series(label,unitFor(name),reportSeries(name,days,end),name in totalNames)
        }
        for((key,label) in listOf("carbs" to "Carbohydrate intake","fat" to "Fat intake","fiber" to "Fiber intake")){
            val dailyValues=(0 until days).mapNotNull{offset->
                val date=start.plusDays(offset.toLong())
                timelineDailyReading(date,key)?.first?.let{date to it}
            }
            points+=AiShareReport.Series(label,"g",dailyValues,true)
        }
        val history=TapeHistory.read(getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE))
        HumanBodyMesh.Region.values().forEach{region->
            val key=region.key?:return@forEach
            val values=TapeHistory.regionReadings(history,key).mapNotNull{entry->
                if(entry.timestamp<=0L)return@mapNotNull null
                val date=Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault()).toLocalDate()
                entry.values[key]?.toDouble()?.let{date to it}
            }
            points+=AiShareReport.Series("Tape "+region.label,"cm",values)
        }
        val workouts=data.logs().filter{it.kind=="exercise"}.mapNotNull{log->
            val date=runCatching{LocalDate.parse(log.date)}.getOrNull()?:return@mapNotNull null
            val value=log.values["exerciseMinutes"]?.takeIf{it.isFinite()&&it>=0}?:return@mapNotNull null
            if(date !in start..end)return@mapNotNull null
            Triple(AiShareReport.safeLabel(log.title),date,value)
        }.groupBy{it.first}
        workouts.forEach{(title,records)->
            val daily=records.groupBy{it.second}.map{(date,items)->date to items.sumOf{it.third}}
            points+=AiShareReport.Series("Manual workout: $title","min",daily,true)
        }
        val habits=reportHabitPeriods(end,days).map{(habit,period)->
            AiShareReport.HabitSummary(AiShareReport.safeLabel(habit.name),period.days.map{
                AiShareReport.HabitDay(it.date,it.state.name,it.recordedAmount)
            },if(habit.isQuantitative)AiShareReport.safeLabel(habit.customUnit) else "")
        }
        val report=AiShareReport.build(range,end,demoSession,points,habits)
        val body=col().apply{
            setPadding(dp(18),dp(10),dp(18),dp(8))
            addView(uiText(if(demoSession)"DEMO / SAMPLE DATA ONLY" else "Private health summary",15f,bold=true))
            addView(uiText("${range.label} · $start – $end",14f,bold=true))
            addView(uiText("Includes steps, workouts, nutrition, sleep, water, weight, composition, circumference and habit outcomes. Habit names and workout titles are included. Review the full text before sharing; nothing is sent automatically. Only available saved records are included; missing days are not zero.",13f,true))
            addView(ScrollView(this@MainActivity).apply{
                isFillViewport=true
                addView(uiText(report,12.5f).apply{setTextIsSelectable(true)})
            },LinearLayout.LayoutParams(-1,dp(240)).apply{topMargin=dp(10)})
            addView(action("Copy summary"){
                val clipboard=getSystemService(android.content.ClipboardManager::class.java)
                val clip=android.content.ClipData.newPlainText("FitTrack AI summary",report)
                if(android.os.Build.VERSION.SDK_INT>=33){
                    clip.description.extras=android.os.PersistableBundle().apply{
                        putBoolean("android.content.extra.IS_SENSITIVE",true)
                    }
                }
                clipboard?.setPrimaryClip(clip)
                toast(if(clipboard!=null)"Summary copied. Paste into ChatGPT." else "Clipboard unavailable")
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        AlertDialog.Builder(this).setTitle("AI Share preview").setView(body)
            .setNegativeButton("Cancel",null).setNeutralButton("Change range"){_,_->aiShareRange()}
            .setPositiveButton("Share with ChatGPT"){_,_->
                val send=Intent(Intent.ACTION_SEND).apply{
                    type="text/plain"
                    putExtra(Intent.EXTRA_TEXT,report)
                }
                runCatching{startActivity(Intent.createChooser(send,"Choose ChatGPT"))}
                    .onFailure{toast("No sharing app available")}
            }.show()
    }
    private fun dataManagementMenu(){
        val dialog=AlertDialog.Builder(this).setTitle("Data export & backup").setNegativeButton("Close",null).create()
        val body=col().apply{setPadding(dp(16),dp(8),dp(16),dp(12))}
        add(body,uiText(if(demoSession)"Demo cannot export or restore your private records." else "Your records stay on this phone by default. Optional cloud sync and exports let you keep supported records elsewhere.",14f,true),0)
        fun item(title:String,description:String,icon:String,contentDesc:String,onTap:()->Unit){
            val action=uiCard(12).apply{
                setPadding(dp(12),dp(10),dp(10),dp(10));background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
                val line=row().apply{minimumHeight=dp(48)}
                line.addView(smallIcon(icon,s24Violet,24),LinearLayout.LayoutParams(dp(33),dp(30)).apply{marginEnd=dp(7)})
                line.addView(col().apply{
                    addView(uiText(title,16f,bold=true));addView(uiText(description,13f,true))
                },LinearLayout.LayoutParams(0,-2,1f))
                line.addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(22),dp(24)))
                addView(line);contentDescription=contentDesc;isClickable=true;isFocusable=true
                setOnClickListener{
                    if(demoSession)Demo.blocked(this@MainActivity)
                    else{dialog.dismiss();onTap()}
                }
            }
            add(body,action,8)
        }
        item("Export Data","Create a private JSON backup","export","Export local data, Private JSON backup"){exportLauncher.launch("FitTrack-backup.json")}
        item("Restore Data","Merge missing scale & manual records only","sync","Restore scale & manual entries, Merge missing records only"){restorePicker.launch(arrayOf("application/json","text/plain"))}
        add(body,uiText("Existing records take priority. Settings and imported data are not overwritten by restore.",12.5f,true),8)
        dialog.setView(ScrollView(this).apply{addView(body);isVerticalScrollBarEnabled=false})
        dialog.show();FitScreen.tint(this,dialog)
    }
    private fun settings() {
        referenceProfileTitle("Settings",if(demoSession)"Demo • App Preferences, Data & Privacy" else "App Preferences, Data & Privacy",14)
        referenceProfilePanel(top=6,padding=8,start=7,end=6){
            addView(uiText(if(demoSession)"Demo mode" else "Try demo mode",16f,bold=true))
            add(this,uiText(if(demoSession)"Sample records only. Reopening demo resets samples." else "Preview 91 sample days without touching your history.",13f,true),4)
            add(this,profileButton(if(demoSession)"End demo" else "Start demo"){
                if(busy)toast("Wait for the current refresh to finish") else Demo.switch(this@MainActivity)
            },5)
        }
        val modes=listOf("light","dark","system")
        val currentMode=FitTrackTheme.mode(this)
        referenceProfilePanel(top=6,padding=6,start=7,end=6){
            val title=row().apply{referenceBodyLift(this,y=0)}
            title.addView(referencePanelIcon("monitor",palette.text,20),LinearLayout.LayoutParams(dp(37),dp(24)))
            title.addView(referenceBodyLabel("Appearance",14f,bold=true,ratio=.98f,medium=true))
            addView(title)
            val segments=row().apply{
                referenceBodyLift(this,y=0)
                background=referenceProfileSurface(11)
                setPadding(dp(2),dp(2),dp(2),dp(2))
            }
            modes.forEachIndexed{i,mode->
                val selected=currentMode==mode
                val selectionColor=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(103,94,145) else palette.accent
                val tile=col().apply{
                    minimumHeight=dp(48);gravity=Gravity.CENTER
                    background=if(selected&&FitTrackTheme.isDark(this@MainActivity))android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,intArrayOf(android.graphics.Color.rgb(105,102,153),android.graphics.Color.rgb(81,78,122))).apply{cornerRadius=dp(11).toFloat();setStroke(dp(1),android.graphics.Color.rgb(180,175,211))}else FitTrackUi.ripple(this@MainActivity,if(selected)selectionColor else android.graphics.Color.TRANSPARENT,11)
                    val icon=listOf("sun","moon","insight")[i]
                    addView(FitTrackUi.icon(this@MainActivity,icon,if(selected&&FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.WHITE else if(selected)palette.background else palette.text),LinearLayout.LayoutParams(dp(19),dp(19)))
                    add(this,referenceBodyLabel(mode.replaceFirstChar{it.uppercase()},13f,bold=true,ratio=.98f,medium=true).apply{
                        gravity=Gravity.CENTER
                        if(selected)setTextColor(if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.WHITE else palette.background)
                    },1)
                    contentDescription=mode.replaceFirstChar{it.uppercase()}
                    isSelected=selected;isClickable=true;isFocusable=true
                    setOnClickListener{FitTrackTheme.setMode(this@MainActivity,mode);recreate()}
                }
                segments.addView(tile,LinearLayout.LayoutParams(0,-1,1f))
            }
            add(this,segments,2)
        }
        fun weightUnits(){
            val labels=arrayOf("Kilograms","Pounds")
            AlertDialog.Builder(this).setTitle("Saved weight display").setSingleChoiceItems(labels,if(data.get("weight_display")=="lb")1 else 0){dialog,index->
                data.set("weight_display",if(index==1)"lb" else "kg");dialog.dismiss();render()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        fun preferenceChoice(title:String,labels:Array<String>,values:Array<String>,selected:String,key:String){
            AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,values.indexOf(selected).coerceAtLeast(0)){dialog,index->
                if(index in values.indices)data.set(key,values[index])
                dialog.dismiss();render()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        fun timeFormatChoice(){
            preferenceChoice("Time format",arrayOf("App default","Device default","12-hour (AM/PM)","24-hour"),
                arrayOf("app","device","12","24"),FitTrackDisplayFormat.timeMode(this),"time_display")
        }
        fun dateFormatChoice(){
            preferenceChoice("Date format",arrayOf("App default","Device default","DD/MM/YYYY","MM/DD/YYYY","YYYY-MM-DD"),
                arrayOf("app","device","dmy","mdy","iso"),FitTrackDisplayFormat.dateMode(this),"date_display")
        }
        referenceProfilePanel(top=6,padding=10,start=7,end=6){
            val title=row().apply{gravity=Gravity.CENTER_VERTICAL}
            title.addView(smallIcon("calendar",palette.accent,23),LinearLayout.LayoutParams(dp(33),dp(28)).apply{marginEnd=dp(5)})
            val heading=col().apply{
                addView(uiText("Time, Date & Units",16f,bold=true))
                addView(uiText("Display preferences",12.5f,true))
            }
            title.addView(heading,LinearLayout.LayoutParams(0,-2,1f));addView(title)
            addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(9)})
            val stacked=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350
            fun displayRow(icon:String,label:String,value:String,description:String="$label, $value",onTap:(()->Unit)?=null){
                val r=row().apply{
                    minimumHeight=dp(48);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(3),dp(6),dp(4),dp(6))
                    contentDescription=description;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    if(onTap!=null){
                        isClickable=true;isFocusable=true
                        background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,10)
                        setOnClickListener{onTap()}
                    }
                }
                r.addView(smallIcon(icon,if(onTap==null)palette.secondaryText else s24Violet,19),LinearLayout.LayoutParams(dp(25),dp(24)).apply{marginEnd=dp(8)})
                if(stacked){
                    r.addView(col().apply{
                        addView(uiText(label,14f,true))
                        add(this,uiText(value,16f,bold=true),2)
                    },LinearLayout.LayoutParams(0,-2,1f))
                }else{
                    r.addView(uiText(label,14.5f,true),LinearLayout.LayoutParams(0,-2,1f))
                    r.addView(uiText(value,15f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1.1f))
                }
                if(onTap!=null)r.addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(19),dp(24)).apply{marginStart=dp(5)})
                addView(r)
            }
            val timeMode=FitTrackDisplayFormat.timeMode(this@MainActivity)
            val timeValue=when(timeMode){"12"->"12-hour (AM/PM)";"24"->"24-hour";"device"->"Device · "+if(FitTrackDisplayFormat.is24Hour(this@MainActivity))"24-hour" else "12-hour";else->"AM/PM (App default)"}
            displayRow("clock","Time format",timeValue,"Time format, $timeValue"){timeFormatChoice()}
            profileDivider(this)
            val dateValue=displayDate(Demo.today(this@MainActivity),"MMM d, yyyy",Locale.getDefault())
            displayRow("calendar","Date format",dateValue,"Date format, $dateValue"){dateFormatChoice()}
            profileDivider(this)
            val pounds=data.get("weight_display")=="lb"
            displayRow("measure","Weight display",if(pounds)"Pounds (lb)" else "Kilograms (kg)",
                if(pounds)"Saved weight display, Pounds" else "Saved weight display, Kilograms"){weightUnits()}
            add(this,uiText("Date and time choices change supported record labels and pickers. Stored timestamps stay unchanged.",12.5f,true),4)
            add(this,uiText("Measure cards only. Goals, charts and stored weights use kilograms.",12.5f,true).apply{
                setPadding(dp(3),0,dp(3),0)
            },4)
        }
        fun simpleRow(icon:String,title:String,subtitle:String,onTap:()->Unit){
            referenceProfilePanel(top=4,padding=0,start=7,end=6){referenceProfileMenu(this,icon,title,subtitle,onTap)}
        }
        simpleRow("accessibility","Accessibility","System text size, motion and contrast"){
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        simpleRow("shield","Privacy","Health Connect permissions and access"){open("Data sync")}
        referenceProfilePanel(top=7,padding=3,start=7,end=6){referenceProfileMenu(this,"pulse","Diagnostics","App health, logs & troubleshooting"){
            startActivity(Intent(this@MainActivity,BluetoothScanActivity::class.java).putExtra("section","advanced"))
        };getChildAt(0).contentDescription="Advanced scale diagnostics, App health, logs & troubleshooting"}
        referenceProfileFooter("Privacy & data","Export and restore options are in Profile.",top=25){
            referenceProfileFootRow(this,"Storage","On device")
            profileDivider(this);referenceProfileFootRow(this,"Export","Supported records")
            profileDivider(this);referenceProfileFootRow(this,"Sync permissions","Review access  ›"){open("Data sync")}
        }
        add(content,uiText("Motion follows Android's system animator settings.",13f,true),5)
        add(content,uiText("Records are local by default. Optional cloud sync is private and limited to supported records. Export files include personal data; keep them private. Health Connect access is read-only.",13f,true),5)
    }
    private fun quickAdd() {
        chooseDay()
        val logs=data.logs().filter{it.date==day.toString()}.sortedByDescending{it.timestamp}
        heading("Manual entries")
        add(content,uiText("Saved on this phone; supported records may also sync if enabled. Filter by date; imported data is not edited here.",14f,true),4)
        if(logs.isEmpty())card{addView(uiText("No manual entries recorded for this day.",15f,true))}
        logs.forEach{log->card{
            addView(label(log.title,18f,bold=true))
            add(this,uiText(describe(log),15f,true),4);link(this,"Edit"){manualRecordDetail(log)}
        }}
        button("Quick add"){showQuickActions()}
    }
    private fun describe(log:LocalLog)=log.values.entries.joinToString(" · "){(key,v)->
        val unit=mapOf("calories" to "kcal","protein" to "g protein","carbs" to "g carbs","fat" to "g fat","water" to "L","exerciseMinutes" to "min","sleepHours" to "h","manualWeight" to "kg")[key]?:key
        "${number(v,2)} $unit"
    }
    private fun field(title:String,initial:String,numeric:Boolean=true)=EditText(this).apply{
        hint=title;contentDescription=title;setText(initial);textSize=17f;setSingleLine()
        if(numeric)inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        background=FitTrackUi.round(this@MainActivity,palette.elevated,12,palette.divider)
        setTextColor(palette.text);setHintTextColor(palette.secondaryText);setPadding(dp(12),dp(10),dp(12),dp(10));minHeight=dp(50)
    }
    private fun valueDialog(title:String,initial:String,save:(Double)->Unit) {
        val f=field(title,initial)
        val box=col().apply{setPadding(dp(18),dp(12),dp(18),dp(16));addView(f)}
        val d=AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
        FitScreen.tint(this,d)
        d.getButton(-1).setOnClickListener{
            val n=f.text.toString().replace(',','.').toDoubleOrNull()
            if(n==null || !n.isFinite() || n<=0) f.error="Enter a positive number" else {d.dismiss();save(n)}
        }
    }
    private val forms=mapOf("food" to "Meal","water" to "Water","exercise" to "Workout","sleep" to "Sleep","weight" to "Manual weight")
    private fun logDialog(kind:String){mealPhoto=null;if(kind=="water")waterPeriod=0;if(kind=="exercise")workoutPeriod=0;open("Log "+forms.getValue(kind))}
    private data class S24Daily(val date:LocalDate,val amount:Double,val writer:String,val count:Int?)
    private fun s24Daily(d:LocalDate,key:String,preferManual:Boolean=true):S24Daily? {
        val manual=(if(key=="sleepHours")scenarioLogs("sleep") else data.logs()).filter{it.date==d.toString()}.mapNotNull{it.values[key]}
        val cached=synced(d,key)
        return when{
            manual.isNotEmpty()&&(preferManual||cached==null)->S24Daily(d,manual.sum(),"Manual",manual.size)
            cached!=null->S24Daily(d,cached,if(demoSession&&key=="sleepHours")daysJson().optJSONObject(d.toString())?.optString("sleepHoursSource").orEmpty().ifBlank{"Sample data"} else source(d,key),null)
            else->null
        }
    }
    private fun s24DailyHistory(key:String,preferManual:Boolean=true):List<S24Daily>{
        val dates=(data.logs().filter{key in it.values}.map{it.date}+daysJson().keys().asSequence().toList()).distinct()
        return dates.mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}
            .sortedDescending().mapNotNull{s24Daily(it,key,preferManual)}
    }
    private fun s24DailyDetails(d:LocalDate,key:String,unit:(Double)->String){
        val manual=(if(key=="sleepHours")scenarioLogs("sleep") else data.logs()).filter{it.date==d.toString()&&key in it.values}
        val cached=synced(d,key)
        val body=col().apply{setPadding(dp(18),dp(8),dp(18),dp(8))}
        if(cached!=null)add(body,uiText(source(d,key)+": "+unit(cached)+" · Read-only",14f,true),4)
        if(manual.isEmpty()&&cached==null)add(body,uiText("No recorded value.",14f,true),4)
        lateinit var popup:AlertDialog
        manual.forEach{log->
            val whenRecorded=localLogRecordedTime(log)?.let{s24ShortDate(it.first,it.second)}?:"Recorded time unavailable"
            val title=log.title+" · "+unit(log.values.getValue(key))+" · "+whenRecorded
            add(body,action(title){popup.dismiss();manualRecordDetail(log)},7)
        }
        popup=AlertDialog.Builder(this).setTitle(dateLabel(d)).setView(ScrollView(this).apply{addView(body)})
            .setPositiveButton("Done",null).show()
        FitScreen.tint(this,popup)
    }
    private fun s24Amount(v:Double)=number(v,if(v%1.0==0.0)0 else 2)
    private fun s24WaterAmount(v:Double)=(if(demoSession)number(v,if(kotlin.math.abs(v*10-kotlin.math.round(v*10))<1e-7)1 else 2) else s24Amount(v))+" L"
    private fun s24Minutes(v:Double)=s24Amount(v)+" min"
    private fun s24SleepAmount(v:Double):String{val m=Math.round(v*60);return if(demoSession)String.format(Locale.US,"%dh %02dm",m/60,m%60) else "${m/60}h ${m%60}m"}
    private fun s24SaveDialog(kind:String){
        val water=kind=="water"
        val entryDate=day
        val name=if(water)null else field("Name","Workout",false)
        val amount=field(if(water)"Water amount" else "Duration (minutes)","")
        val unitSelector=if(water)Spinner(this,Spinner.MODE_DROPDOWN).apply{
            val units=listOf("mL","L")
            adapter=object:ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_spinner_item,units){
                private fun style(view:View):View=view.apply{
                    if(this is TextView){setTextColor(palette.text);textSize=16f;typeface=FitTrackUi.sans(this@MainActivity,true);minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),dp(6),dp(8),dp(6))}
                }
                override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup)=style(super.getView(position,convertView,parent))
                override fun getDropDownView(position:Int,convertView:View?,parent:android.view.ViewGroup)=style(super.getDropDownView(position,convertView,parent))
            }.apply{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
            setSelection(0);contentDescription="Water unit";minimumHeight=dp(50)
            backgroundTintList=null;setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPopupBackgroundDrawable(FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider))
        } else null
        val box=col().apply{
            setPadding(dp(18),dp(12),dp(18),dp(8));name?.let{addView(it)}
            if(unitSelector!=null){
                addView(uiText("Water amount · "+nutritionDisplayDate(entryDate),14f,bold=true))
                val amountRow=row().apply{
                    gravity=Gravity.CENTER_VERTICAL
                    addView(amount,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
                    val unit=row().apply{
                        gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(50);setPadding(0,0,dp(9),0)
                        background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
                        addView(unitSelector,LinearLayout.LayoutParams(0,-2,1f))
                        addView(HabitNutritionCharts.Symbol(this@MainActivity,"down",palette.secondaryText),LinearLayout.LayoutParams(dp(18),dp(18)))
                        setOnClickListener{unitSelector.performClick()}
                    }
                    addView(unit,LinearLayout.LayoutParams(dp(100),-2))
                }
                add(this,amountRow,8)
            }else add(this,amount,8)
        }
        val dialog=AlertDialog.Builder(this).setTitle(if(water)"Log Water" else "Log Workout")
            .setView(box).setNegativeButton("Cancel",null).setPositiveButton("Save entry",null).show()
        FitScreen.tint(this,dialog)
        dialog.getButton(-1).setOnClickListener{
            val entered=amount.text.toString().trim().replace(',','.').toDoubleOrNull()
            val n=if(water&&unitSelector?.selectedItemPosition==0)entered?.div(1000.0) else entered
            if(n==null||!n.isFinite()||n<=0||(!water&&n>1440)){amount.error="Enter a valid positive value";return@setOnClickListener}
            if(name!=null&&name.text.isBlank()){name.error="Enter a name";return@setOnClickListener}
            data.saveLog(kind,name?.text?.toString()?.trim()?:"Water",mapOf((if(water)"water" else "exerciseMinutes") to n),entryDate)
            dialog.dismiss();render();toast("Saved on this phone")
        }
    }
    private var waterPeriod=0

    private fun waterReading(date:LocalDate):S24Daily? =
        s24Daily(date,"water")?.takeIf{it.amount.isFinite()&&it.amount>=0.0}

    private fun waterMetGoal(amount:Double?,goal:Double?):Boolean =
        amount!=null && goal!=null && amount+1e-9>=goal

    private fun waterPercent(amount:Double?,goal:Double?):String?{
        if(amount==null||goal==null||goal<=0)return null
        val percent=amount/goal*100.0
        return if(percent.isFinite()&&percent<100000.0) "${Math.round(percent)}% of goal" else "Above target"
    }

    private fun waterDateNavigation(){
        val today=Demo.today(this)
        val nav=row()
        nav.addView(nutritionAction("‹"){day=day.minusDays(1);render()}.apply{
            contentDescription="Previous water day";minimumHeight=dp(44)
        },LinearLayout.LayoutParams(dp(45),-2))
        val dateButton=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(44);setPadding(dp(5),dp(4),dp(5),dp(4))
            contentDescription="Choose water date · "+dateLabel(day);isFocusable=true;isClickable=true
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
            addView(smallIcon("calendar",palette.text,17),LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginEnd=dp(5)})
            addView(uiText(nutritionDisplayDate(day),14.5f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            setOnClickListener{
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->day=LocalDate.of(y,m+1,d);render()},day.year,day.monthValue-1,day.dayOfMonth)
                    .apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity)}.show()
            }
        }
        nav.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(7),0,dp(7),0)})
        nav.addView(nutritionAction("›"){if(day<today){day=day.plusDays(1);render()}}.apply{
            contentDescription="Next water day";isEnabled=day<today;minimumHeight=dp(44)
        },LinearLayout.LayoutParams(dp(45),-2))
        s24Place(content,nav,topPx=14,insetPx=7)
    }

    private fun editWaterGoal(){
        val amount=field("Water target (L)",data.target("water")?.toString().orEmpty())
        val form=col().apply{
            setPadding(dp(19),dp(10),dp(19),dp(12))
            addView(uiText("Set your daily water target in litres.",15f,bold=true))
            addView(amount,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
        }
        val popup=AlertDialog.Builder(this).setTitle("Water goal").setView(form)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
        FitScreen.tint(this,popup)
        popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val value=amount.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(value==null||!value.isFinite()||value<=0){
                amount.error="Enter a valid positive water target";amount.requestFocus();return@setOnClickListener
            }
            // Same target and validation as Goals & Plan; preserve the optional due date.
            data.set("goal_water",value.toString())
            popup.dismiss();render();toast("Water goal updated")
        }
    }

    private fun waterDaily(){
        waterDateNavigation()
        val today=Demo.today(this)
        val current=waterReading(day)
        val goal=data.target("water")
        val percent=waterPercent(current?.amount,goal)
        val intakeLabel=if(day==today)"Today's Intake" else "Daily intake"
        val ringSize=dp(minOf((200*resources.configuration.fontScale.coerceAtLeast(1f)).toInt(),resources.configuration.screenWidthDp-64).coerceAtLeast(120))
        val hero=nutritionCard().apply{
            gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(12),dp(10),dp(12),dp(10))
            val ring=FrameLayout(this@MainActivity)
            ring.addView(HabitNutritionCharts.Ring(this@MainActivity,NutritionImport.targetProgress(current?.amount,goal),2f),FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(smallIcon("water",palette.accent,22),LinearLayout.LayoutParams(dp(26),dp(26)))
                addView(uiText(intakeLabel,14f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                addView(uiText(current?.let{s24WaterAmount(it.amount)}?:"—",32f,bold=true).apply{gravity=Gravity.CENTER})
                addView(uiText(goal?.let{"of "+s24WaterAmount(it)}?:"Target not set",13.5f,true).apply{gravity=Gravity.CENTER})
            }
            ring.addView(center,FrameLayout.LayoutParams(-1,-1))
            ring.contentDescription=intakeLabel+" · "+(current?.let{s24WaterAmount(it.amount)}?:"No recorded intake")+
                (goal?.let{" · Target "+s24WaterAmount(it)}?:" · Target not set")+(percent?.let{" · $it"}?:"")
            val ringPanel=FrameLayout(this@MainActivity)
            ringPanel.addView(ring,FrameLayout.LayoutParams(ringSize,ringSize,Gravity.CENTER))
            ringPanel.addView(FitTrackUi.iconButton(this@MainActivity,"edit","Edit water goal"){editWaterGoal()},FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP or Gravity.END))
            addView(ringPanel,LinearLayout.LayoutParams(-1,ringSize))
            val status=when{
                current==null->"No recorded intake"
                goal==null->"Daily target not set"
                waterMetGoal(current.amount,goal)->"Goal reached · "+percent.orEmpty()
                else->percent.orEmpty()
            }
            addView(uiText(status,14.5f,bold=true).apply{
                gravity=Gravity.CENTER
                setTextColor(if(waterMetGoal(current?.amount,goal))palette.success else if(current!=null&&goal!=null)palette.accent else palette.secondaryText)
            },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            if(current!=null)addView(uiText("Source: "+current.writer,12f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        }
        s24Place(content,hero,topPx=18,insetPx=7)
        val quick=nutritionCard().apply{
            addView(uiText("Quick add",15.5f,bold=true))
            addView(uiText("Log water for "+nutritionDisplayDate(day),12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            val choices=row()
            listOf(250,500,750).forEachIndexed{i,ml->
                val tile=col().apply{
                    gravity=Gravity.CENTER;minimumHeight=dp(65);setPadding(dp(3),dp(6),dp(3),dp(6))
                    background=FitTrackUi.ripple(this@MainActivity,palette.elevated,11,palette.divider)
                    addView(S24MeasureGlyph(this@MainActivity,"bottle",palette.accent),LinearLayout.LayoutParams(dp(24),dp(24)))
                    addView(uiText("+$ml mL",14.5f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
                    contentDescription="+$ml mL";isFocusable=true;isClickable=true
                    setOnClickListener{
                        data.saveLog("water","Water",mapOf("water" to ml/1000.0),day);render();toast("Saved on this phone")
                    }
                }
                choices.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(7)})
            }
            addView(choices,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
            addView(s24Action("Custom amount","Log custom water amount",icon="water",filled=true,compact=true){s24SaveDialog("water")},
                LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        s24Place(content,quick,topPx=18,insetPx=7)
        val logs=data.logs().filter{it.kind=="water"&&it.date==day.toString()&&it.values["water"]?.let{v->v.isFinite()&&v>=0}==true}
        val cached=synced(day,"water")?.takeIf{it.isFinite()&&it>=0.0}
        val logPanel=nutritionCard().apply{
            s24Section(this,"Water Log")
            val sum=logs.sumOf{it.values.getValue("water")}
            addView(uiText(if(logs.isEmpty())"No individual manual entries" else "${logs.size} individual entries · "+(if(sum.isFinite())s24WaterAmount(sum) else "Total unavailable"),12.5f,true))
            if(cached!=null){
                val description=if(logs.isEmpty())"Synced daily total" else "Separate synced daily total (not added to manual entries)"
                addView(uiText(description+" · "+s24WaterAmount(cached)+" · "+source(day,"water"),12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
                if(logs.isEmpty())addView(uiText("Individual times were not shared.",12f,true))
            }else if(logs.isEmpty())addView(uiText("No saved water records for this date.",12.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            logs.sortedByDescending{it.timestamp}.forEachIndexed{i,log->
                if(i>0)s24Line(this)
                val observation=localLogRecordedTime(log)
                val observed=observation?.let{(d,t)->s24ShortDate(d,t)+(if(t==null)" · Time not recorded" else "")}?:dateLabel(day)+" · Time unavailable"
                val ml=s24Amount(log.values.getValue("water")*1000)+" mL"
                s24RecordRow(this,"water",observed,ml,"Water entry · $observed · $ml",tile=true,rowPx=92){
                    manualRecordDetail(log)
                }
            }
        }
        s24Place(content,logPanel,topPx=18,insetPx=7)
    }

    private fun waterMonthly(){
        val today=Demo.today(this)
        val month=java.time.YearMonth.from(day)
        val dates=(1..month.lengthOfMonth()).map{month.atDay(it)}
        val elapsed=dates.filter{it<=today}
        val readings=elapsed.associateWith(::waterReading)
        val amounts=readings.values.mapNotNull{it?.amount}
        val goal=data.target("water")
        val met=goal?.let{target->amounts.count{waterMetGoal(it,target)}}
        val total=amounts.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
        val average=amounts.takeIf{it.isNotEmpty()}?.average()?.takeIf{it.isFinite()}
        val overview=nutritionCard().apply{
            val header=if(nutritionStacked())col() else row()
            header.addView(uiText("Monthly overview",15.5f,bold=true),if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            val fmt=DateTimeFormatter.ofPattern("MMM d",Locale.US)
            header.addView(uiText(month.atDay(1).format(fmt)+" – "+minOf(today,month.atEndOfMonth()).format(fmt),12f,true))
            addView(header)
            val tiles=if(nutritionStacked())col() else row()
            nutritionMetric(tiles,"Recorded intake",total?.let(::s24WaterAmount)?:"—","water")
            nutritionMetric(tiles,"Avg. recorded day",average?.let(::s24WaterAmount)?:"—","goal")
            nutritionMetric(tiles,"Days with records","${amounts.size}/${elapsed.size}","calendar")
            add(this,tiles,7)
            val goalStatus=when{
                goal==null->"Daily target not set"
                amounts.isEmpty()->"No recorded days to evaluate"
                else->"Goal met days · $met of ${amounts.size} recorded days"
            }
            addView(uiText(goalStatus,14.5f,bold=true).apply{setTextColor(if(met!=null&&met>0)palette.success else palette.secondaryText)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9)})
            val coverage=if(amounts.isEmpty())"No recorded values" else "${amounts.size} of ${elapsed.size} elapsed days recorded"
            addView(uiText(coverage+" · No records ≠ zero",12.5f,true))
            goal?.let{addView(uiText("Compared with current daily target of "+s24WaterAmount(it),12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})}
        }
        s24Place(content,overview,topPx=16,insetPx=7)
        fun changeMonth(delta:Long){
            val next=month.plusMonths(delta)
            if(next>java.time.YearMonth.from(today))return
            day=minOf(today,next.atDay(minOf(day.dayOfMonth,next.lengthOfMonth())));render()
        }
        // Only goal-met dates have a solid circular badge; below-target
        // observations use an ordinary dot and missing records remain neutral.
        fun calendarMarker(symbol:String):View{
            val tint=when(symbol){"✓"->palette.success;"•"->palette.accent;else->palette.secondaryText}
            return if(symbol=="✓")FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.round(this@MainActivity,tint,20)
                addView(smallIcon("check",palette.background,12),FrameLayout.LayoutParams(dp(13),dp(13),Gravity.CENTER))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }else uiText(symbol,13f,bold=true).apply{
                gravity=Gravity.CENTER;setTextColor(tint);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        val panel=nutritionCard().apply{
            val header=row()
            header.addView(nutritionAction("‹"){changeMonth(-1)}.apply{contentDescription="Previous water month";minimumHeight=dp(44)},LinearLayout.LayoutParams(dp(45),-2))
            header.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),16f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            header.addView(nutritionAction("›"){changeMonth(1)}.apply{contentDescription="Next water month";isEnabled=month<java.time.YearMonth.from(today);minimumHeight=dp(44)},LinearLayout.LayoutParams(dp(45),-2))
            addView(header)
            addView(uiText("Daily intake in litres (L)",12.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
            val headings=row()
            listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach{title->
                headings.addView(uiText(title,11f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(24)},LinearLayout.LayoutParams(0,-2,1f))
            }
            addView(headings)
            val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value%7){null}+dates
            cells.chunked(7).forEach{week->
                val line=row().apply{gravity=Gravity.TOP}
                repeat(7){i->
                    val date=week.getOrNull(i)
                    val cell=col().apply{
                        gravity=Gravity.CENTER;setPadding(dp(2),dp(3),dp(2),dp(3))
                        if(date!=null){
                            val future=date>today
                            val amount=readings[date]?.amount
                            val achieved=waterMetGoal(amount,goal)
                            val selected=date==day
                            if(selected)background=GradientDrawable().apply{setColor(palette.surface);cornerRadius=dp(9).toFloat();setStroke(dp(2),palette.accent)}
                            val status=when{future->"Future day";amount==null->"No record";goal==null->"Recorded";achieved->"Goal met";else->"Below goal"}
                            val tint=when{future||amount==null->palette.secondaryText;achieved->palette.success;else->palette.accent}
                            addView(uiText(date.dayOfMonth.toString(),12.5f,future,bold=selected).apply{
                                gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },LinearLayout.LayoutParams(-1,nutritionScaledHeight(20)))
                            if(!future){
                                val amountLabel=amount?.let{number(it,if(kotlin.math.abs(it*10-kotlin.math.round(it*10))<1e-8)1 else 2)}?:"—"
                                addView(uiText(amountLabel,11f,bold=true).apply{
                                    gravity=Gravity.CENTER;setTextColor(tint);maxLines=1
                                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                },LinearLayout.LayoutParams(-1,nutritionScaledHeight(20)))
                                val symbol=when{achieved->"✓";amount!=null->"•";else->"—"}
                                addView(calendarMarker(symbol),LinearLayout.LayoutParams(dp(17),dp(17)).apply{topMargin=dp(3)})
                            }
                            contentDescription=dateLabel(date)+" · "+(if(amount==null)status else s24WaterAmount(amount)+" · "+status)
                            isSelected=selected
                            if(!future){isClickable=true;isFocusable=true;setOnClickListener{day=date;render()}}
                        }
                    }
                    line.addView(cell,LinearLayout.LayoutParams(0,nutritionScaledHeight(68).coerceAtLeast(dp(48)),1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
                }
                addView(line)
            }
            val legend=if(nutritionStacked())col() else row()
            val keys=if(goal==null)listOf("•" to "Recorded","—" to "No record") else listOf("✓" to "Goal met","•" to "Below goal","—" to "No record")
            keys.forEach{(symbol,label)->
                val tile=row().apply{
                    gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(25)
                    addView(calendarMarker(symbol),LinearLayout.LayoutParams(dp(17),dp(17)).apply{marginEnd=dp(5)})
                    addView(uiText(label,11.5f,true),LinearLayout.LayoutParams(0,-2,1f))
                }
                legend.addView(tile,if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            }
            addView(legend,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            addView(uiText("Future dates are inactive.",11.5f,true))
        }
        s24Place(content,panel,topPx=18,insetPx=7)
        val selected=readings[day]
        val detail=nutritionCard().apply{
            val header=if(nutritionStacked())col() else row().apply{gravity=Gravity.CENTER_VERTICAL}
            header.addView(uiText("Selected day",13f,true),if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            header.addView(uiText(nutritionDisplayDate(day),14.5f,bold=true).apply{
                setTextColor(palette.accent);setPadding(dp(8),dp(4),dp(8),dp(4))
                background=FitTrackUi.round(this@MainActivity,palette.elevated,10,palette.divider)
                if(!nutritionStacked())gravity=Gravity.END
            })
            header.contentDescription="Selected day: "+dateLabel(day)
            addView(header)
            addView(uiText(selected?.let{s24WaterAmount(it.amount)}?:"No recorded intake",26f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            selected?.let{entry->
                addView(uiText((waterPercent(entry.amount,goal)?:"No daily target")+" · "+entry.writer,13f,true))
            }
        }
        s24Place(content,detail,topPx=18,insetPx=7)
    }

    private fun s24Water(){
        if(day.isAfter(Demo.today(this)))day=Demo.today(this)
        s24PageTitle("Water",if(waterPeriod==0)"Daily hydration" else java.time.YearMonth.from(day).format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.US)),size=30f)
        val tabs=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider);setPadding(dp(3),dp(3),dp(3),dp(3))}
        listOf("Daily","Monthly").forEachIndexed{i,label->
            tabs.addView(nutritionAction(label){waterPeriod=i;render()}.apply{
                isSelected=i==waterPeriod
                contentDescription=label
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
                setTextColor(if(isSelected)palette.background else palette.text)
                typeface=FitTrackUi.sans(this@MainActivity,isSelected)
            },LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(3)})
        }
        s24Place(content,tabs,topPx=14,insetPx=7)
        if(waterPeriod==0)waterDaily() else waterMonthly()
    }
    private var workoutPeriod=0
    private fun workoutReading(date:LocalDate):S24Daily?=
        s24Daily(date,"exerciseMinutes",preferManual=!demoSession||data.logs().any{
            it.kind=="exercise"&&it.date==date.toString()&&!MeasureReferenceFixture.isSeedLog(it)
        })?.takeIf{it.amount.isFinite()&&it.amount>=0.0}
    private fun workoutGoal()=data.target("exerciseMinutes")?.takeIf{it<=1440.0}
    private fun workoutInput(title:String,initial:String="",numeric:Boolean=true)=field(title,initial,numeric).apply{
        textSize=15.5f;minHeight=dp(48);minimumHeight=dp(48)
        setPadding(dp(12),dp(8),dp(12),dp(8))
        background=FitTrackUi.round(this@MainActivity,palette.elevated,10,palette.divider)
        setOnFocusChangeListener{_,focused->
            background=FitTrackUi.round(this@MainActivity,palette.elevated,10,if(focused)palette.accent else palette.divider)
        }
    }
    private fun workoutFormScroll(box:LinearLayout)=ScrollView(this).apply{
        isFillViewport=false;isVerticalScrollBarEnabled=false
        addView(box,FrameLayout.LayoutParams(-1,-2))
    }
    private fun styleWorkoutDialog(dialog:AlertDialog){
        FitScreen.tint(this,dialog)
        dialog.window?.apply{
            setBackgroundDrawable(FitTrackUi.round(this@MainActivity,palette.surface,20,palette.divider))
            setLayout(minOf(dp(380),resources.displayMetrics.widthPixels-dp(32)).coerceAtLeast(dp(200)),-2)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
    }
    private fun editWorkoutGoal(){
        val current=workoutGoal()
        val amount=workoutInput("Workout goal (minutes)",current?.toString()?.removeSuffix(".0").orEmpty())
        val box=col().apply{
            setPadding(dp(18),dp(8),dp(18),dp(10))
            addView(s24Text("Set your daily workout duration in minutes.",13.5f,true))
            add(this,s24Text("Daily duration goal (minutes)",13.5f,bold=true),12)
            add(this,amount,5)
        }
        val builder=AlertDialog.Builder(this).setTitle("Daily workout goal")
            .setView(workoutFormScroll(box)).setNegativeButton("Cancel",null).setPositiveButton("Save goal",null)
        if(current!=null)builder.setNeutralButton("Clear goal"){_,_->
            data.set("goal_exerciseMinutes","");render()
        }
        val dialog=builder.show();styleWorkoutDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=amount.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(n==null||!n.isFinite()||n<=0.0||n>1440.0){
                amount.error="Enter a positive duration up to 1440 minutes";amount.requestFocus();return@setOnClickListener
            }
            data.set("goal_exerciseMinutes",n.toString());dialog.dismiss();render()
        }
    }
    private fun workoutAddDialog(selected:LocalDate){
        val name=workoutInput("Workout name","Workout",false)
        val amount=workoutInput("Duration (minutes)")
        val box=col().apply{
            setPadding(dp(18),dp(5),dp(18),dp(10))
            addView(row().apply{
                setPadding(dp(2),dp(2),dp(2),dp(2))
                addView(smallIcon("calendar",palette.accent,18),LinearLayout.LayoutParams(dp(22),dp(23)).apply{marginEnd=dp(6)})
                addView(s24Text(nutritionDisplayDate(selected),14f,true),LinearLayout.LayoutParams(0,-2,1f))
                contentDescription="Workout date · "+dateLabel(selected)
            })
            add(this,s24Text("Workout name",13.5f,bold=true),12)
            add(this,name,5)
            add(this,s24Text("Duration (minutes)",13.5f,bold=true),11)
            add(this,amount,5)
            add(this,s24Text("Saved on this phone · Manual entry",12.5f,true),10)
        }
        val dialog=AlertDialog.Builder(this).setTitle("Add Workout").setView(workoutFormScroll(box))
            .setNegativeButton("Cancel",null).setPositiveButton("Save entry",null).show()
        styleWorkoutDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            if(name.text.isBlank()){name.error="Enter a name";name.requestFocus();return@setOnClickListener}
            val n=amount.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(n==null||!n.isFinite()||n<=0.0||n>1440.0){
                amount.error="Enter a valid positive duration up to 1440 minutes";amount.requestFocus();return@setOnClickListener
            }
            if(selected>Demo.today(this@MainActivity)){dialog.dismiss();toast("Select today or an earlier day");return@setOnClickListener}
            data.saveLog("exercise",name.text.toString().trim(),mapOf("exerciseMinutes" to n),selected)
            dialog.dismiss();render();toast("Saved on this phone")
        }
    }
    private fun s24Workout(){
        val today=Demo.today(this@MainActivity)
        if(day>today)day=today
        s24PageTitle("Workout Stats",null,size=30f)
        val tabs=row().apply{background=FitTrackUi.round(this@MainActivity,palette.surface,10,palette.divider);setPadding(dp(3),dp(3),dp(3),dp(3))}
        listOf("Daily","Monthly").forEachIndexed{i,title->
            tabs.addView(nutritionAction(title){workoutPeriod=i;render()}.apply{
                isSelected=i==workoutPeriod;contentDescription=title
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else android.graphics.Color.TRANSPARENT,9)
                setTextColor(if(isSelected)palette.background else palette.text)
                typeface=FitTrackUi.sans(this@MainActivity,isSelected)
            },LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(3)})
        }
        s24Place(content,tabs,topPx=14,insetPx=7)
        if(workoutPeriod==0)workoutDaily(today) else workoutMonthly(today)
    }
    private fun workoutDaily(today:LocalDate){
        val selected=day
        val dateNav=row().apply{gravity=Gravity.CENTER_VERTICAL}
        dateNav.addView(nutritionAction("‹"){day=selected.minusDays(1);render()}.apply{
            contentDescription="Previous workout day"
        },LinearLayout.LayoutParams(dp(44),nutritionScaledHeight(44)))
        val dateButton=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(44);setPadding(dp(5),dp(4),dp(5),dp(4))
            contentDescription="Choose workout date, "+dateLabel(selected);isFocusable=true;isClickable=true
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,palette.divider)
            addView(smallIcon("calendar",palette.text,18),LinearLayout.LayoutParams(dp(22),dp(23)).apply{marginEnd=dp(4)})
            addView(s24Text(nutritionDisplayDate(selected),14f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            setOnClickListener{
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->
                    day=LocalDate.of(y,m+1,d).coerceAtMost(Demo.today(this@MainActivity));render()
                },selected.year,selected.monthValue-1,selected.dayOfMonth)
                    .apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity)}.show()
            }
        }
        dateNav.addView(dateButton,LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(7),0,dp(7),0)})
        dateNav.addView(nutritionAction("›"){day=selected.plusDays(1).coerceAtMost(today);render()}.apply{
            contentDescription="Next workout day";isEnabled=selected<today
        },LinearLayout.LayoutParams(dp(44),nutritionScaledHeight(44)))
        s24Place(content,dateNav,topPx=22,insetPx=7)

        val current=workoutReading(selected)
        val minutes=current?.amount
        val goal=workoutGoal()
        val percent=if(minutes!=null&&goal!=null)minutes/goal*100.0 else null
        val progress=percent?.takeIf{it.isFinite()}?.coerceIn(0.0,100.0)?.let{Math.round(it).toInt()}
        val dailySectionTitle=if(selected==today)"Today's Workout" else "Daily Workout"
        val overview=row().apply{gravity=Gravity.CENTER_VERTICAL}
        val summary=col().apply{
            addView(s24Text(dailySectionTitle,16f,bold=true))
            val detail=if(current==null)"No recorded activity" else if(current.count!=null)
                "${current.count} session"+(if(current.count==1)"" else "s")+" · "+current.writer
                else current.writer+" · Daily total"
            addView(s24Text(detail,13f,true))
        }
        overview.addView(S24MeasureGlyph(this,"dumbbell",s24Violet),LinearLayout.LayoutParams(dp(27),dp(27)).apply{marginEnd=dp(7)})
        overview.addView(summary,LinearLayout.LayoutParams(0,-2,1f))
        s24Place(content,overview,topPx=24,insetPx=7)

        // Both panels remain in one row, with a wider chart and a compact,
        // responsive goal ring. Missing recordings and unset goals stay unknown.
        val tiles=row().apply{gravity=Gravity.TOP;clipChildren=false}
        val goalCard=nutritionCard().apply{
            setPadding(dp(7),dp(8),dp(7),dp(7))
            minimumHeight=nutritionScaledHeight(180)
            addView(s24Text("Duration goal",14f,bold=true).apply{gravity=Gravity.CENTER})
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(s24Text(minutes?.let(::s24Amount)?:"—",23f,bold=true).apply{
                    gravity=Gravity.CENTER;maxLines=1
                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(12,23,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                },LinearLayout.LayoutParams(-1,nutritionScaledHeight(28)))
                if(minutes!=null)addView(s24Text("min",12f,true).apply{gravity=Gravity.CENTER})
            }
            // Constrain text to the circular interior rather than the full card width.
            val ring=object:FrameLayout(this@MainActivity){
                override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                    val diameter=minOf(View.MeasureSpec.getSize(widthMeasureSpec),View.MeasureSpec.getSize(heightMeasureSpec))
                    center.layoutParams.width=(diameter*.70f).toInt().coerceAtLeast(1)
                    super.onMeasure(widthMeasureSpec,heightMeasureSpec)
                }
            }
            ring.addView(HabitNutritionCharts.Ring(this@MainActivity,progress),FrameLayout.LayoutParams(-1,-1))
            ring.addView(center,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
            ring.contentDescription="Workout duration · "+(minutes?.let(::s24Minutes)?:"not recorded")+" · "+
                (goal?.let{"Goal "+s24Minutes(it)}?:"No target")+
                (percent?.takeIf{it.isFinite()}?.let{" · "+Math.round(it)+" percent of goal"}?:"")
            addView(ring,LinearLayout.LayoutParams(-1,nutritionScaledHeight(117)).apply{topMargin=dp(2)})
            addView(s24Text(goal?.let{s24Minutes(it)+" goal"}?:"Set a daily target",12f,true).apply{gravity=Gravity.CENTER})
            add(this,nutritionAction(if(goal==null)"Set goal" else "Edit goal"){editWorkoutGoal()}.apply{
                contentDescription=if(goal==null)"Set workout goal" else "Edit workout goal"
                minimumHeight=dp(40);textSize=13f
            },5)
        }
        val weekly=nutritionCard().apply{
            setPadding(dp(6),dp(8),dp(5),dp(7))
            minimumHeight=nutritionScaledHeight(180);gravity=Gravity.CENTER_VERTICAL
            addView(s24Text("Weekly Recorded Minutes",14f,bold=true))
            val days=(6 downTo 0).map{selected.minusDays(it.toLong())}.map{d->d to workoutReading(d)?.amount}
            val chart=S24ActivityBars(this@MainActivity,days,palette,false,selected){d->toast(dateLabel(d)+": "+(days.first{it.first==d}.second?.let(::s24Minutes)?:"No record"))}
            addView(chart,LinearLayout.LayoutParams(-1,nutritionScaledHeight(135)).apply{topMargin=dp(4)})
        }
        tiles.addView(goalCard,LinearLayout.LayoutParams(0,-1,.92f).apply{marginEnd=dp(7)})
        tiles.addView(weekly,LinearLayout.LayoutParams(0,-1,1.16f))
        s24Place(content,tiles,topPx=10,insetPx=7)

        add(content,nutritionAction("＋ Add Workout"){workoutAddDialog(selected)}.apply{
            minimumHeight=dp(46);contentDescription="Add Workout";typeface=FitTrackUi.sans(this@MainActivity,false)
            background=HabitNutritionCharts.slate(this@MainActivity,10,true,true)
        },10)
        workoutSessionDetails(selected)
    }

    /** The chosen date owns the visible manual sessions. The aggregate from
     * Health Connect remains separate in the daily hero, not a duplicate row. */
    private fun workoutSessionDetails(selected:LocalDate){
        val selectedLogs=data.logs().filter{it.kind=="exercise"&&it.date==selected.toString()&&"exerciseMinutes" in it.values}
            .sortedByDescending{it.timestamp}
        s24Place(content,s24Card(8,12,solid=true).apply{
            setPadding(dp(10),dp(8),dp(10),dp(7))
            s24Section(this,"Session details")
            if(selectedLogs.isEmpty())addView(s24Text("No manual workout saved for this day",13f,true))
            selectedLogs.forEachIndexed{i,log->
                if(i>0)s24Line(this)
                val recorded=localLogRecordedTime(log)?.let{(d,t)->s24ShortDate(d,t)}?:"Recorded time unavailable"
                val duration=s24Minutes(log.values.getValue("exerciseMinutes"))
                val session=col().apply{
                    addView(s24Text(log.title,15f,bold=true))
                    addView(s24Text(recorded,12.5f,true))
                }
                val item=row().apply{
                    minimumHeight=dp(48);setPadding(dp(4),dp(5),dp(4),dp(5))
                    addView(S24MeasureGlyph(this@MainActivity,"dumbbell",s24Violet),LinearLayout.LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(8)})
                    addView(session,LinearLayout.LayoutParams(0,-2,1f))
                    addView(s24Text(duration,15f,bold=true),LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(5)})
                    addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(20),dp(20)).apply{marginStart=dp(5)})
                    contentDescription="${log.title}, $duration, $recorded";isFocusable=true;isClickable=true
                    setOnClickListener{manualRecordDetail(log)}
                }
                addView(item)
            }
        },topPx=20,insetPx=7)
    }

    private fun workoutMonthly(today:LocalDate){
        val month=java.time.YearMonth.from(day)
        val dates=(1..month.lengthOfMonth()).map{month.atDay(it)}
        val elapsed=dates.filter{it<=today}
        val readings=elapsed.associateWith(::workoutReading)
        val minutes=readings.values.mapNotNull{it?.amount}
        val goal=workoutGoal()
        val met=goal?.let{target->minutes.count{it+1e-9>=target}}
        val total=minutes.takeIf{it.isNotEmpty()}?.sum()?.takeIf{it.isFinite()}
        val overview=nutritionCard().apply{
            addView(uiText("Monthly overview",16f,bold=true))
            val fmt=DateTimeFormatter.ofPattern("MMM d",Locale.US)
            addView(uiText(month.atDay(1).format(fmt)+" – "+minOf(today,month.atEndOfMonth()).format(fmt),12f,true))
            val tiles=if(nutritionStacked())col() else row()
            nutritionMetric(tiles,"Recorded minutes",total?.let(::s24Minutes)?:"—","workout")
            nutritionMetric(tiles,"Days with records","${minutes.size}/${elapsed.size}","calendar")
            nutritionMetric(tiles,"Workout goal",goal?.let(::s24Minutes)?:"—","goal")
            add(this,tiles,8)
            val score=when{
                goal==null->"Workout target not set"
                minutes.isEmpty()->"No recorded days to evaluate"
                else->"Goal met days · $met of ${minutes.size} recorded days"
            }
            addView(uiText(score,14.5f,bold=true).apply{setTextColor(if(met!=null&&met>0)palette.success else palette.secondaryText)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
            if(met!=null&&minutes.isNotEmpty())addView(uiText("${minutes.size-met} below goal · Compared with current target",12.5f,true))
            addView(uiText("${minutes.size} of ${elapsed.size} elapsed days recorded · No records are not zero",12f,true))
        }
        s24Place(content,overview,topPx=16,insetPx=7)
        fun changeMonth(delta:Long){
            val next=month.plusMonths(delta)
            if(next>java.time.YearMonth.from(today))return
            day=minOf(today,next.atDay(minOf(day.dayOfMonth,next.lengthOfMonth())));render()
        }
        fun status(date:LocalDate,amount:Double?):String=when{
            date>today->"Future day"
            amount==null->"No record"
            goal==null->"Recorded"
            amount+1e-9>=goal->"Goal met"
            amount==0.0&&date<today->"Missed goal · Recorded zero"
            else->"Recorded below goal"
        }
        val partialTint=if(FitTrackTheme.isDark(this))android.graphics.Color.rgb(239,195,127)
            else android.graphics.Color.rgb(139,85,21)
        fun symbol(state:String):String=when{
            state=="Future day"->""
            state=="No record"||state.startsWith("Missed goal")->"×"
            state=="Recorded"||state=="Goal met"->"✓"
            else->"◐"
        }
        fun markerTint(symbol:String)=when(symbol){
            "✓"->if(goal==null)palette.accent else palette.success
            "×"->palette.missed
            "◐"->partialTint
            else->palette.secondaryText
        }
        fun marker(symbol:String):View{
            val tint=markerTint(symbol)
            return if(symbol=="✓")FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.round(this@MainActivity,tint,20)
                addView(smallIcon("check",palette.background,12),FrameLayout.LayoutParams(dp(13),dp(13),Gravity.CENTER))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }else uiText(symbol,15f,bold=true).apply{
                gravity=Gravity.CENTER;setTextColor(tint);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        val panel=nutritionCard().apply{
            val header=row()
            header.addView(nutritionAction("‹"){changeMonth(-1)}.apply{contentDescription="Previous workout month";minimumHeight=dp(48)},LinearLayout.LayoutParams(dp(45),-2))
            header.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),16f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            header.addView(nutritionAction("›"){changeMonth(1)}.apply{contentDescription="Next workout month";minimumHeight=dp(48);isEnabled=month<java.time.YearMonth.from(today)},LinearLayout.LayoutParams(dp(45),-2))
            addView(header)
            addView(uiText("Recorded workout duration (minutes)",12f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            val headings=row()
            listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat").forEach{title->
                headings.addView(uiText(title,11f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(24)},LinearLayout.LayoutParams(0,-2,1f))
            }
            addView(headings)
            val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value%7){null}+dates
            cells.chunked(7).forEach{week->
                val line=row()
                repeat(7){i->
                    val date=week.getOrNull(i)
                    val cell=col().apply{
                        gravity=Gravity.CENTER;setPadding(dp(2),dp(3),dp(2),dp(3))
                        if(date!=null){
                            val future=date>today
                            val amount=readings[date]?.amount
                            val state=status(date,amount)
                            val selected=date==day
                            if(selected)background=GradientDrawable().apply{setColor(palette.surface);cornerRadius=dp(9).toFloat();setStroke(dp(2),palette.accent)}
                            addView(uiText(date.dayOfMonth.toString(),12.5f,future,bold=selected).apply{
                                gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },LinearLayout.LayoutParams(-1,nutritionScaledHeight(20)))
                            if(!future){
                                val symbol=symbol(state)
                                // Missing observations remain unknown (the amount stays —). The
                                // X is only a visual no-record marker, never fabricated zero duration.
                                val tint=if(amount==null)palette.secondaryText else markerTint(symbol)
                                addView(uiText(amount?.let(::s24Amount)?:"—",11f,bold=true).apply{
                                    gravity=Gravity.CENTER;setTextColor(tint);maxLines=1
                                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                },LinearLayout.LayoutParams(-1,nutritionScaledHeight(20)))
                                addView(marker(symbol),LinearLayout.LayoutParams(dp(17),dp(17)).apply{topMargin=dp(3)})
                            }
                            contentDescription=dateLabel(date)+" · "+(amount?.let{s24Minutes(it)+" · "}?: "")+state+
                                if(future)"" else " · "+symbol(state)
                            isSelected=selected
                            if(!future){isClickable=true;isFocusable=true;setOnClickListener{day=date;render()}}else isEnabled=false
                        }
                    }
                    line.addView(cell,LinearLayout.LayoutParams(0,nutritionScaledHeight(68).coerceAtLeast(dp(48)),1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
                }
                addView(line)
            }
            val keys=if(goal==null)listOf("✓" to "Recorded","×" to "No record")
                else listOf("✓" to "Goal met","◐" to "Below goal","×" to "Recorded zero","×" to "No record")
            keys.chunked(if(nutritionStacked())1 else 2).forEach{pair->
                val legend=row()
                pair.forEach{(symbol,name)->
                    val item=row().apply{
                        gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(27)
                        contentDescription="Workout calendar legend · $symbol $name"
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        addView(marker(symbol),LinearLayout.LayoutParams(dp(17),dp(17)).apply{marginEnd=dp(5)})
                        addView(uiText(name,11.5f,true),LinearLayout.LayoutParams(0,-2,1f))
                    }
                    legend.addView(item,LinearLayout.LayoutParams(0,-2,1f))
                }
                addView(legend)
            }
            addView(uiText("Future dates are inactive. Missing observations are not missed workouts.",11.5f,true))
        }
        s24Place(content,panel,topPx=18,insetPx=7)
        val selected=readings[day]
        val detail=nutritionCard().apply{
            val heading=if(nutritionStacked())col() else row().apply{gravity=Gravity.CENTER_VERTICAL}
            heading.contentDescription="Selected day: "+dateLabel(day)
            heading.addView(uiText("Selected day",13f,true),if(nutritionStacked())LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            heading.addView(uiText(nutritionDisplayDate(day),14.5f,bold=true).apply{
                setTextColor(palette.accent);setPadding(dp(8),dp(4),dp(8),dp(4))
                background=FitTrackUi.round(this@MainActivity,palette.elevated,10,palette.divider)
            })
            addView(heading)
            addView(uiText(selected?.let{s24Minutes(it.amount)}?:"No recorded workout",26f,bold=true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
            selected?.let{entry->
                val percent=goal?.let{entry.amount/it*100.0}?.takeIf{it.isFinite()}?.let{"${Math.round(it)}% of goal"}?:"No daily target"
                addView(uiText(percent+" · "+entry.writer,13f,true))
            }
        }
        s24Place(content,detail,topPx=18,insetPx=7)
        workoutSessionDetails(day)
    }
    private fun s24ManualWeight(){
        // Reference-specific native surfaces: the form darkens vertically rather than diagonally.
        fun surface(radius:Int,colors:IntArray,border:Int):android.graphics.drawable.Drawable{
            if(!FitTrackTheme.isDark(this@MainActivity))return FitTrackUi.round(this@MainActivity,palette.surface,radius,palette.divider)
            return android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,colors).apply{
                cornerRadius=dp(radius).toFloat();setStroke(s24Span(2).coerceAtLeast(1),border)
            }
        }
        fun place(view:View,top:Int,min:Int=0,left:Int=16,right:Int=7){
            if(min>0)view.minimumHeight=maxOf(view.minimumHeight,s24Span(min))
            content.addView(view,LinearLayout.LayoutParams(-1,-2).apply{topMargin=s24Span(top);marginStart=s24Span(left);marginEnd=s24Span(right)})
        }
        val title=col().apply{
            addView(s24Text("Manual Weight Entry",29f,serif=true).apply{textScaleX=1.055f;translationY=-s24Span(5).toFloat()})
            addView(s24Text("Add a weight measurement manually",14f).apply{setTextColor(palette.text)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
        }
        place(title,top=44,left=34,right=0)
        val stack=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350
        val manual=measurementTrendPoints(emptyList(),scenarioLogs("weight"),"Manual weight")
        val observations=manual.ifEmpty{measurementTrendPoints(ScaleHistory.read(this),emptyList(),"Weight")}
        val actual=observations.lastOrNull()
        place(s24Card(8,13).apply{
            background=surface(13,intArrayOf(0xff161a1f.toInt(),0xff0d1014.toInt()),0xff30353c.toInt())
            setPadding(s24Span(46),dp(8),dp(9),dp(8))
            val r=row().apply{gravity=Gravity.TOP}
            r.addView(S24MeasureGlyph(this@MainActivity,"scale",palette.text),LinearLayout.LayoutParams(s24Span(66),s24Span(66)).apply{marginEnd=s24Span(48);topMargin=s24Span(7)})
            r.addView(col().apply{
                addView(s24Text("Latest Weight",14.5f))
                val shown=actual?.let{s24ReferenceValue("Manual weight",it.value)}?:"—"
                addView(row().apply{
                    gravity=Gravity.BOTTOM
                    addView(s24Text(shown.substringBefore(' '),if(stack)26f else 29f,bold=true))
                    val unit=shown.substringAfter(' ',"")
                    if(unit.isNotEmpty())addView(s24Text(unit,if(stack)18f else 22f).apply{setPadding(dp(3),0,0,dp(1))})
                })
                contentDescription=(actual?.let{s24ReferenceValue("Manual weight",it.value)+" · "+it.dateText}?:"No saved weight")+" · "+if(manual.isNotEmpty())"Manual" else "Scale"
                if(actual==null||manual.isEmpty())addView(s24Text(if(actual==null)"No saved weight" else "Scale",12f,true))
            },LinearLayout.LayoutParams(0,-2,1f).apply{topMargin=s24Span(5)})
            if(!stack)r.addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),s24Span(124)).apply{marginEnd=s24Span(64);topMargin=s24Span(7)})
            val changeView=col().apply{
                val comparison=if(observations.size>1){
                    if(demoSession)MeasureReferenceFixture.change("Manual weight",observations.last().value,observations[observations.lastIndex-1].value,sign=true)
                    else s24ReferenceChange("Manual weight",observations.last().value,observations[observations.lastIndex-1].value)
                }else "—"
                addView(s24Text(comparison,16f))
                addView(s24Text("vs. last check-in",13f))
            }
            if(stack){addView(r);addView(changeView,LinearLayout.LayoutParams(-1,-2).apply{marginStart=s24Span(104);topMargin=dp(8)})}
            else{r.addView(changeView,LinearLayout.LayoutParams(0,-2,.83f).apply{topMargin=s24Span(18)});addView(r)}
        },top=44,min=194)
        var chosenDate=day.coerceAtMost(Demo.today(this@MainActivity))
        var chosenTime=if(demoSession)java.time.LocalTime.of(7,45) else java.time.LocalTime.now().withSecond(0).withNano(0)
        val value=field("Weight (kg)",if(demoSession)"89.2" else "").apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.BOLD);textSize=29f;minHeight=dp(48);hint="";setPadding(dp(12),dp(1),dp(8),dp(1));background=null}
        val form=s24Card(10,13).apply{
            setPadding(dp(10),dp(15),dp(10),dp(10))
            background=surface(13,intArrayOf(0xff1b1f26.toInt(),0xff111419.toInt(),0xff0b0e11.toInt()),0xff353b43.toInt())
        }
        form.addView(row().apply{
            gravity=Gravity.TOP
            addView(S24MeasureGlyph(this@MainActivity,"scale",palette.text),LinearLayout.LayoutParams(s24Span(if(stack)74 else 130),dp(31)).apply{marginEnd=s24Span(if(stack)12 else 28);topMargin=0})
            addView(col().apply{
                addView(s24Text("New Weight (kg)",15f))
                add(this,row().apply{
                    background=surface(10,intArrayOf(0xff1d2128.toInt(),0xff191d23.toInt()),0xffb9b5d3.toInt())
                    addView(value,LinearLayout.LayoutParams(0,-2,1f))
                    addView(s24Text("kg",17f).apply{setPadding(0,0,dp(10),0)})
                },4)
            },LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=s24Span(26)})
        })
        form.addView(View(this),LinearLayout.LayoutParams(-1,s24Span(18)))
        val dateLabel=s24Text(displayDate(chosenDate,if(demoSession)"EEE, MMM d, yyyy" else "EEE, d MMM yyyy"),15f)
        val timeLabel=s24Text(displayTime(chosenTime),15f)
        fun pickerRow(name:String,display:View,icon:String,click:()->Unit){
            s24Line(form)
            val r=row().apply{minimumHeight=dp(48);isFocusable=true;isClickable=true;contentDescription=name;setOnClickListener{click()}}
            r.addView(if(icon=="clock")S24MeasureGlyph(this@MainActivity,"clock",palette.text) else smallIcon(icon,palette.text,21),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginStart=s24Span(20);marginEnd=s24Span(50)})
            r.addView(s24Text(name,15f),LinearLayout.LayoutParams(0,-2,1f))
            val picker=row().apply{
                background=surface(9,intArrayOf(0xff1b1f26.toInt(),0xff181c23.toInt()),0xff5a626f.toInt());minimumHeight=dp(42)
                setPadding(dp(8),dp(2),dp(5),dp(2))
                addView(display,LinearLayout.LayoutParams(0,-2,1f))
                addView(S24MeasureGlyph(this@MainActivity,"down",palette.secondaryText),LinearLayout.LayoutParams(dp(18),dp(18)))
            }
            if(stack){
                form.addView(r)
                form.addView(picker,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(16);marginEnd=dp(8);bottomMargin=dp(9)})
                picker.isClickable=true;picker.isFocusable=true;picker.contentDescription=name;picker.setOnClickListener{click()}
            }else{
                r.addView(picker,LinearLayout.LayoutParams(0,-2,1.65f).apply{marginEnd=s24Span(20)})
                form.addView(r)
            }
        }
        pickerRow("Date",dateLabel,"calendar"){
            android.app.DatePickerDialog(this,{_,y,m,d->chosenDate=LocalDate.of(y,m+1,d);dateLabel.text=displayDate(chosenDate,if(demoSession)"EEE, MMM d, yyyy" else "EEE, d MMM yyyy")},chosenDate.year,chosenDate.monthValue-1,chosenDate.dayOfMonth).apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity);show()}
        }
        pickerRow("Time",timeLabel,"clock"){
            android.app.TimePickerDialog(this,{_,h,m->chosenTime=java.time.LocalTime.of(h,m);timeLabel.text=displayTime(chosenTime)},chosenTime.hour,chosenTime.minute,FitTrackDisplayFormat.is24Hour(this)).show()
        }
        s24Line(form)
        form.addView(row().apply{
            minimumHeight=dp(48);addView(S24MeasureGlyph(this@MainActivity,"layers",palette.text),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginStart=s24Span(20);marginEnd=s24Span(50)})
            addView(s24Text("Source",15f),LinearLayout.LayoutParams(0,-2,1f))
            addView(row().apply{
                addView(s24Text("Manual",14f,bold=true).apply{setTextColor(s24Violet);background=s24Surface(13,0xff383546.toInt(),0xff30303f.toInt(),0xff3b394b.toInt());setPadding(dp(11),dp(4),dp(11),dp(4))})
            },LinearLayout.LayoutParams(0,-2,1.65f))
        })
        s24Line(form)
        val buttons=row()
        buttons.addView(s24Action("Cancel",compact=true){s24Back()}.apply{if(FitTrackTheme.isDark(this@MainActivity))background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),surface(12,intArrayOf(0xff1a1e25.toInt(),0xff191d24.toInt()),0xff626b77.toInt()),null)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
        buttons.addView(s24Action("Save","Save entry",filled=true,compact=true){
            val n=value.text.toString().replace(',','.').toDoubleOrNull()
            if(n==null||!n.isFinite()||n<=0||n>500){value.error="Enter a valid weight";return@s24Action}
            val timestamp=chosenDate.atTime(chosenTime).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            if(timestamp<=0||timestamp>System.currentTimeMillis()){toast("Choose a date and time in the past");return@s24Action}
            data.saveLog("weight","Manual weight",mapOf("manualWeight" to n),chosenDate,timestamp)
            s24Back();toast("Saved on this phone")
        }.apply{
            if(FitTrackTheme.isDark(this@MainActivity))background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),surface(12,intArrayOf(0xff92dafc.toInt(),0xff85d5fc.toInt()),0xff9bdcf9.toInt()),null)
        },LinearLayout.LayoutParams(0,-2,1f))
        s24Place(form,buttons,topPx=26)
        place(form,top=32,min=712)
        place(row().apply{
            addView(s24Text("Weight History",21f,serif=true).apply{textScaleX=1.04f},LinearLayout.LayoutParams(0,-2,1f))
            addView(s24Text("${manual.size} entries",14f,true).apply{
                minimumHeight=dp(31);gravity=Gravity.CENTER_VERTICAL
                contentDescription="Show weight history";isClickable=true;isFocusable=true;setOnClickListener{
                if(manual.isNotEmpty()){
                     val points=manual.asReversed()
                     AlertDialog.Builder(this@MainActivity).setTitle("Weight History").setItems(points.map{s24ShortDate(it.date,it.time)+" · "+s24ReferenceValue("Manual weight",it.value)}.toTypedArray()){_,index->
                         manualWeightRecord(points[index])?.let(::manualRecordDetail)
                     }.setPositiveButton("Done",null).show().also{FitScreen.tint(this@MainActivity,it)}
                 }
                }
            })
        },top=24,left=22,right=16)
        place(s24Card(9,12).apply{
            background=surface(12,intArrayOf(0xff14181d.toInt(),0xff0d1014.toInt()),0xff30353c.toInt())
            setPadding(dp(13),dp(4),dp(10),dp(4))
            if(manual.isEmpty())addView(s24Text("No manual weight records",12f,true))
            manual.asReversed().take(if(demoSession)3 else 4).forEachIndexed{i,p->
                if(i>0)s24Line(this)
                val value=s24ReferenceValue("Manual weight",p.value)
                val date=if(demoSession)s24ReferenceDay(p.date,true)+", "+p.time?.let{displayTime(it)}.orEmpty() else s24ShortDate(p.date,p.time)
                val item=row().apply{
                    minimumHeight=dp(52);isFocusable=true;isClickable=true;contentDescription="$value, $date, Manual"
                    addView(S24MeasureGlyph(this@MainActivity,"scale",palette.text),LinearLayout.LayoutParams(dp(21),dp(21)).apply{marginEnd=dp(16)})
                    val weightLine=row().apply{
                        gravity=Gravity.BOTTOM
                        addView(s24Text(value.substringBefore(' '),19f,bold=true))
                        val unit=value.substringAfter(' ',"")
                        if(unit.isNotEmpty())addView(s24Text(unit,17f).apply{setPadding(dp(2),0,0,0)})
                    }
                    val details=col().apply{addView(s24Text(date,13f));addView(s24Text("Manual",13f,true))}
                    if(stack)addView(col().apply{addView(weightLine);addView(details)},LinearLayout.LayoutParams(0,-2,1f))
                    else{addView(weightLine,LinearLayout.LayoutParams(0,-2,.73f));addView(details,LinearLayout.LayoutParams(0,-2,1.47f))}
                    addView(smallIcon("chevron",palette.secondaryText,14),LinearLayout.LayoutParams(dp(18),dp(18)))
                    setOnClickListener{manualWeightRecord(p)?.let(::manualRecordDetail)}
                }
                addView(item)
            }
        },top=10)
    }
    /** A dedicated, minimal sleep entry. The Sleep overview owns history. */
    private fun sleepEntry(){
        s24PageTitle("Log Sleep")
        val today=Demo.today(this)
        var chosenDate=day.coerceAtMost(today)
        val dateValue=uiText(nutritionDisplayDate(chosenDate),16f,bold=true)
        val dateRow=row().apply{
            gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(52);setPadding(dp(12),dp(7),dp(12),dp(7))
            background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
            addView(smallIcon("calendar",palette.accent,21),LinearLayout.LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(10)})
            addView(dateValue,LinearLayout.LayoutParams(0,-2,1f))
            addView(smallIcon("chevron",palette.secondaryText,18),LinearLayout.LayoutParams(dp(20),dp(20)))
            contentDescription="Sleep entry date · "+dateLabel(chosenDate)
            isClickable=true;isFocusable=true
            setOnClickListener{
                android.app.DatePickerDialog(this@MainActivity,{_,y,m,d->
                    chosenDate=LocalDate.of(y,m+1,d).coerceAtMost(today)
                    dateValue.text=nutritionDisplayDate(chosenDate)
                    contentDescription="Sleep entry date · "+dateLabel(chosenDate)
                },chosenDate.year,chosenDate.monthValue-1,chosenDate.dayOfMonth).apply{
                    datePicker.maxDate=Demo.maxPickerDate(this@MainActivity);show()
                }
            }
        }
        val hours=field("Hours","").apply{id=902;minHeight=dp(54);hint="e.g. 7.5"}
        card{
            addView(label("Date",15f,true));add(this,dateRow,4)
            add(this,label("Sleep duration (hours)",15f,true),12)
            add(this,hours,4)
            addView(uiText("7.5 hours = 7h 30m",12f,true))
        }
        primary("Save entry"){
            val duration=hours.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(duration==null||!duration.isFinite()||duration<=0||duration>24){
                hours.error="Enter a sleep duration between 0 and 24 hours";hours.requestFocus();return@primary
            }
            if(chosenDate>Demo.today(this@MainActivity)){toast("Choose a date on or before today");return@primary}
            data.saveLog("sleep","Sleep",mapOf("sleepHours" to duration),chosenDate)
            day=chosenDate;sleepPeriod=0
            screen=back.removeLastOrNull()?:"Home";render(true);toast("Saved on this phone")
        }
    }
    private fun entry(kind:String) {
        when(kind){"water"->{s24Water();return};"exercise"->{s24Workout();return};"weight"->{s24ManualWeight();return};"sleep"->{sleepEntry();return}}

        val fields=when(kind){"food"->linkedMapOf("calories" to "Energy (kcal)","protein" to "Protein (g)","carbs" to "Carbohydrates (g)","fat" to "Fat (g)");"water"->linkedMapOf("water" to "Water (L)");"exercise"->linkedMapOf("exerciseMinutes" to "Duration (minutes)");"sleep"->linkedMapOf("sleepHours" to "Hours");else->linkedMapOf("manualWeight" to "Weight (kg)")}
        val saved=data.logs().filter{it.kind==kind && it.date==day.toString()}
        add(content,uiText(dateLabel(day)+" · Manual entry",16f,true),10)
        if(saved.isNotEmpty())add(content,uiText("Latest entry · "+describe(saved.first()),15f,true),5)
        val name=field("Name",forms.getValue(kind),false).apply{id=901;minHeight=dp(54)}
        val inputs=fields.mapValues{field(it.value,"").apply{id=902+fields.keys.indexOf(it.key);minHeight=dp(54)}}
        card{
            addView(label("Name",15f,true));add(this,name,4)
            inputs.forEach{(k,f)->add(this,label(fields.getValue(k),15f,true),8);add(this,f,3)}
        }
        if(kind=="food"){
            add(content,uiText("Enter at least one value. Leave unknown nutrients blank.",14f,true),5)
            val attach=action("Attach meal photo"){if(demoSession)Demo.blocked(this@MainActivity) else photoPicker.launch("image/*")}
            photoLabel=attach;add(content,attach,6)
        }
        if(kind=="weight")caption(content,"Manual weight stays separate from scale readings.")
        primary("Save entry"){
            val values=mutableMapOf<String,Double>()
            if(name.text.isBlank()){name.error="Enter a name";return@primary}
            for((k,f) in inputs){
                val raw=f.text.toString().trim()
                if(raw.isEmpty())continue
                val n=raw.replace(',','.').toDoubleOrNull()
                if(n==null || !n.isFinite() || n<0 || (kind!="food" && n==0.0) || (k=="sleepHours" && n>24) || (k=="manualWeight" && n>500) || (k=="exerciseMinutes" && n>1440)){
                    f.error="Check "+fields[k];f.requestFocus();return@primary
                }
                values[k]=n
            }
            if(values.isEmpty()){inputs.values.first().error="Add a value";return@primary}
            val id=data.saveLog(kind,name.text.toString().trim(),values,day)
            if(kind=="food")mealPhoto?.let{bitmap->
                runCatching{photoFile(id).outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it))}}.onFailure{toast("Meal saved without photo")}
                mealPhoto=null
            }
            screen=back.removeLastOrNull()?:"Home";render(true);toast("Saved on this phone")
        }
        if(kind!="food")entrySavedHistory(kind)
    }
    private fun entrySavedHistory(kind:String){
        val logs=data.logs().filter{it.kind==kind}
            .sortedWith(compareByDescending<LocalLog>{it.date}.thenByDescending{it.timestamp})
            .filter{localLogRecordedTime(it)!=null}
        val records=logs.map{log->
            val whenRecorded=localLogRecordedTime(log)!!.let{FitTrackDisplayFormat.measurementDate(this@MainActivity,it.first,it.second)}
            whenRecorded+" · "+log.title to describe(log)
        }
        entryHistoryList("Saved records",records,"No manual records saved.",onRecord={index->manualRecordDetail(logs[index])})
        val key=when(kind){"water"->"water";"exercise"->"exerciseMinutes";"sleep"->"sleepHours";else->return}
        val unit=when(kind){"water"->"L";"exercise"->"min";else->"h"}
        val cache=daysJson()
        val dailyRecords=cache.keys().asSequence().mapNotNull{raw->
            val date=runCatching{LocalDate.parse(raw)}.getOrNull()?:return@mapNotNull null
            val value=synced(date,key)?:return@mapNotNull null
            Triple(date,value,source(date,key))
        }.sortedByDescending{it.first}.map{(date,value,writer)->
            date.format(DateTimeFormatter.ofPattern("d MMM uuuu",Locale.US))+" · "+writer to number(value,2)+" "+unit
        }.toList()
        if(dailyRecords.isNotEmpty())entryHistoryList("Synced daily totals",dailyRecords,"",if(demoSession)"Sample daily summaries · Separate from manual entries" else "Health Connect daily summaries · Separate from manual entries")
    }
    /** Expand in-place so an unfinished entry's form is never discarded. */
    private fun entryHistoryList(title:String,records:List<Pair<String,String>>,empty:String,subtitle:String?=null,onRecord:((Int)->Unit)?=null){
        heading(title)
        if(subtitle!=null)add(content,uiText(subtitle,14f,true),5)
        if(records.isEmpty()){if(empty.isNotBlank())add(content,uiText(empty,14f,true),4);return}
        val panel=uiCard()
        add(content,panel,7)
        var count=5
        fun populate(){
            panel.removeAllViews()
            records.take(count).forEachIndexed{i,record->
                if(i>0)uiLine(panel)
                val line=row().apply{setPadding(dp(10),dp(8),dp(10),dp(8));minimumHeight=dp(48)}
                val stack=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350||record.second.length>38
                if(stack){line.addView(col().apply{addView(label(record.first,15f,true));addView(label(record.second,17f,bold=true))},LinearLayout.LayoutParams(0,-2,1f))}
                else{line.addView(label(record.first,15f,true),LinearLayout.LayoutParams(0,-2,1.1f));line.addView(label(record.second,17f,bold=true).apply{setPadding(dp(8),0,0,0);gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,.9f))}
                if(onRecord!=null){
                    line.isClickable=true;line.isFocusable=true;line.contentDescription=record.first+" · "+record.second
                    line.setOnClickListener{onRecord(i)}
                }
                panel.addView(line)
            }
            if(count<records.size)add(panel,action(if(count==5)"Show full history" else "Show more records"){
                count=if(count==5)30 else count+30;populate()
            },5)
            if(count>5)add(panel,action("Collapse history"){count=5;populate()},5)
        }
        populate()
    }
    private fun manualWeightRecord(point:MeasurementPoint):LocalLog?=data.logs().singleOrNull{
        it.kind=="weight"&&it.timestamp.toString().padStart(20,'0')+"-"+it.id==point.order
    }
    private fun manualRecordDetail(log:LocalLog){
        val original=data.logs().singleOrNull{it.id==log.id}?:run{toast("Record is no longer available");return}
        if(original.kind=="exercise"){
            val linked=runCatching{WorkoutStore(this).session(original.id)}.getOrNull()
            if(linked!=null){openWorkoutPlanner(original.id);return}
        }
        val fields=ManualLogEdit.fields(original.kind)
        if(fields.isEmpty())return
        val title=when(original.kind){"food"->"Edit meal";"water"->"Edit water";"sleep"->"Edit sleep";"exercise"->"Edit workout";else->"Edit manual weight"}
        val body=col().apply{setPadding(dp(18),dp(6),dp(18),dp(8))}
        val dateTime=localLogRecordedTime(original)?.let{s24ShortDate(it.first,it.second)}?:original.date
        add(body,uiText(dateTime+" · Manual entry",13f,true),3)
        if(original.kind=="food")runCatching{val file=photoFile(original.id);if(file.isFile)add(body,ImageView(this).apply{
            setImageURI(android.net.Uri.fromFile(file));contentDescription="Meal photo";adjustViewBounds=true;maxHeight=dp(140)
        },8)}
        fun input(label:String,value:String,numeric:Boolean)=field(label,value,numeric).apply{
            minHeight=dp(48);minimumHeight=dp(48);textSize=16f
            setPadding(dp(10),dp(6),dp(10),dp(6))
            if(!numeric)inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val name=if(ManualLogEdit.hasName(original.kind))input(if(original.kind=="food")"Meal name" else "Workout name",original.title,false) else null
        name?.let{add(body,uiText(it.hint.toString(),13.5f,bold=true),10);add(body,it,3)}
        val inputs=fields.associate{spec->
            val initial=original.values[spec.key]?.let{java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}.orEmpty()
            val control=input(spec.label,initial,true)
            add(body,uiText(spec.label,13.5f,bold=true),9);add(body,control,3)
            spec.key to control
        }
        if(original.kind=="food")add(body,uiText("Leave unknown nutrients blank.",12.5f,true),5)
        lateinit var popup:AlertDialog
        add(body,action("Delete"){confirmDelete(original){popup.dismiss()}}.apply{
            setTextColor(palette.missed);contentDescription="Delete record";minHeight=dp(48)
        },10)
        popup=AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply{addView(body)})
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).show()
        FitScreen.tint(this,popup)
        popup.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        fun draft()=ManualLogEdit.draft(original,name?.text?.toString()?:original.title,inputs.mapValues{it.value.text.toString()})
        val save=popup.getButton(AlertDialog.BUTTON_POSITIVE)
        fun refresh(){save.isEnabled=draft()?.changed==true}
        val watcher=object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){refresh()}
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        inputs.values.forEach{it.addTextChangedListener(watcher)}
        name?.addTextChangedListener(watcher)
        refresh()
        save.setOnClickListener{
            val update=draft()?.takeIf{it.changed}?:return@setOnClickListener
            if(data.updateLog(original,update.title,update.changes)){
                popup.dismiss();render();toast("Record updated")
            }else toast("Record changed or could not be saved. Reopen it to try again.")
        }
    }
    private fun confirmDelete(log:LocalLog,onDeleted:()->Unit={}){
        AlertDialog.Builder(this).setTitle("Delete this record?")
            .setMessage(log.title+" · "+describe(log)+"\nThis removes only this manual record.")
            .setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->
                if(data.deleteLog(log)){
                    if(log.kind=="food")runCatching{photoFile(log.id).delete()}
                    onDeleted();render();toast("Record deleted")
                }else toast("Record changed or could not be deleted. Reopen it to try again.")
            }.show().also{FitScreen.tint(this,it)}
    }
    private fun backup():JSONObject {
        val result=JSONObject().put("schema",1)
        listOf("hb411_history","hb411_profile","fittrack_body_measurements","fittrack_goals","fittrack_appearance","fittrack_local_v3","fittrack_sync","fittrack_habits").forEach { name -> result.put(name,JSONObject(getSharedPreferences(name,MODE_PRIVATE).all)) }
        return result
    }
}
