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
    private val permissionLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { refresh() }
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
            val manual=org.json.JSONArray(json.getJSONObject("fittrack_local_v3").optString("logs","[]"))
            val logs=(0 until manual.length()).map{i->
                val item=manual.getJSONObject(i)
                java.util.UUID.fromString(item.getString("id"))
                LocalDate.parse(item.getString("date"))
                require(item.getLong("timestamp")>0 && item.getString("title").isNotBlank() && item.getString("kind") in forms)
                val values=item.getJSONObject("values")
                require(values.length()>0 && values.keys().asSequence().all{k->values.getDouble(k).let{it.isFinite() && it>=0}})
                item
            }
            AlertDialog.Builder(this).setTitle("Restore missing records?")
                .setMessage("Check "+incoming.size+" scale records and "+logs.size+" manual entries. Existing records win. Settings, photos, habits and sync data stay unchanged.")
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
                        if(additions.isNotEmpty())local.edit().putString("logs",current.toString()).apply()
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
            }?:error("File unavailable")
        }.onSuccess{toast("Report exported")}.onFailure{toast("Export failed")}
    }
    private var mealPhoto:android.graphics.Bitmap?=null
    private var photoLabel:TextView?=null
    private fun photoFile(id:String)=java.io.File(filesDir,(if(demoSession)"preview-meal-" else "meal-")+java.util.UUID.fromString(id)+".jpg")
    private val photoPicker=registerForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(demoSession)return@registerForActivityResult
        if(uri!=null && screen=="Log Meal")runCatching{
            mealPhoto=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver,uri)){decoder,info,_->
                val size=maxOf(info.size.width,info.size.height)
                decoder.setTargetSampleSize((size/800).coerceAtLeast(1))
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            photoLabel?.text="Photo attached · Choose another"
        }.onFailure{toast("Could not open photo")}
    }
    private val avatarPicker=registerForActivityResult(ActivityResultContracts.GetContent()){ uri->
        if(demoSession)return@registerForActivityResult
        if(uri!=null) {
            runCatching {
                val bitmap=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver,uri)){ decoder,info,_ ->
                    val size=maxOf(info.size.width,info.size.height).coerceAtLeast(1)
                    val scale=minOf(1f,320f/size)
                    decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1))
                    decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
                val target=java.io.File(filesDir,"profile_avatar.jpg")
                val temp=java.io.File(filesDir,"profile_avatar.tmp")
                temp.outputStream().use{check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,90,it))}
                check(temp.renameTo(target))
            }.onFailure{toast("Could not save photo")}
            render()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        day=savedInstanceState?.getString("day")?.let{LocalDate.parse(it)}?:Demo.today(this@MainActivity)
        reportExportEnd=Demo.today(this@MainActivity);reportEnd=Demo.today(this@MainActivity)
        val requested=if(savedInstanceState==null) intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf{it in FitTrackBottomNav.externalDestinations} else null
        screen = savedInstanceState?.getString("page")?.takeUnless{it=="Quick add"} ?: requested?.takeUnless{it in setOf("Quick add","Habits")} ?: "Home"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (back.isNotEmpty()) { screen = back.removeLast(); render(true) }
                else if (screen != "Home") { screen = "Home"; render(true) }
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        render(true)
        if(requested=="Quick add" || requested=="Habits") content.post{navigateDestination(requireNotNull(requested))}
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf{it in FitTrackBottomNav.externalDestinations}?.let{page->
            navigateDestination(page)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("page",screen);outState.putString("day",day.toString()); super.onSaveInstanceState(outState) }
    override fun onResume() { super.onResume(); if (::content.isInitialized && !screen.startsWith("Log ")) render(); if (!demoSession && !busy && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE && (screen=="Nutrition" || System.currentTimeMillis()-syncPrefs.getLong("last_attempt",0L)>5*60*1000)) refresh() }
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
        if(page=="Quick add"){showQuickActions();return}
        if(page=="Habits"){launch(HabitsActivity::class.java);return}
        if(page.startsWith("Log ")){day=Demo.today(this@MainActivity);mealPhoto=null}
        if(page=="Nutrition" || page=="Manual entries")day=Demo.today(this@MainActivity)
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
        if(page=="Quick add"){showQuickActions();return}
        if(page=="Habits"){launch(HabitsActivity::class.java);return}
        if (screen==page) return
        if(tab) back.clear() else back.addLast(screen)
        screen=page; render(true)
        if(page=="Nutrition" && !Demo.enabled(this) && !busy && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)refresh()
    }
    private fun launch(type:Class<*>) { startActivity(Intent(this,type)) }
    private fun toast(message:String) = Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun render(motion:Boolean=false) {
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
        val header=FitTrackUi.brandHeader(this){open("Reminders")}
        if(screen=="Home")header.addView(homeProfileShortcut(),LinearLayout.LayoutParams(dp(44),dp(44)).apply{gravity=Gravity.CENTER_VERTICAL})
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
            "Steps","Calories" -> metricHistory(screen)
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
    private fun synced(d:LocalDate,key:String):Double? {
        val cachedDay=daysJson().optJSONObject(d.toString())
        return if(key in NutritionImport.keys) NutritionImport.cachedValue(cachedDay,key,nutritionPreference())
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
        if(key !in NutritionImport.keys)return value?:local(d,key)
        val manualMealValues=data.logs().filter{it.date==d.toString() && it.kind=="food"}.map{it.values[key]}
        val hasImported=NutritionImport.hasCachedNutrition(daysJson().optJSONObject(d.toString()),nutritionPreference())
        return NutritionImport.displayedValue(value,manualMealValues,hasImported)
    }
    private fun source(d:LocalDate,key:String):String{
        if(synced(d,key)!=null){
            if(demoSession)return "Sample data"
            val cachedDay=daysJson().optJSONObject(d.toString())
            val raw=cachedDay?.optString(key+"Source").orEmpty().ifBlank {
                if(key in NutritionImport.keys)cachedDay?.optString("mealsSource").orEmpty() else ""
            }
            return writerName(raw,key in NutritionImport.keys)
        }
        return if(daily(d,key)!=null)"Manual" else "No data"
    }
    private fun dateLabel(d:LocalDate) = d.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy",Locale.getDefault()))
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
    private fun habitDetail(id:String) {startActivity(Intent(this,HabitsActivity::class.java).putExtra("habitId",id))}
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
    private fun homeProfileShortcut():View=FrameLayout(this).apply{
        contentDescription="Open profile";isClickable=true;isFocusable=true
        foreground=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,24)
        val badge=FrameLayout(this@MainActivity).apply{
            background=GradientDrawable().apply{
                shape=GradientDrawable.OVAL
                colors=if(FitTrackTheme.isDark(this@MainActivity))intArrayOf(android.graphics.Color.rgb(41,56,76),android.graphics.Color.rgb(13,21,30)) else intArrayOf(palette.elevated,palette.surface)
                setStroke(dp(1),palette.accent)
            }
            clipToOutline=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val picture=java.io.File(filesDir,"profile_avatar.jpg")
            val bitmap=if(!demoSession&&picture.isFile)android.graphics.BitmapFactory.decodeFile(picture.absolutePath) else null
            val name=data.get("name")
            if(bitmap!=null)addView(ImageView(this@MainActivity).apply{setImageBitmap(bitmap);scaleType=ImageView.ScaleType.CENTER_CROP},FrameLayout.LayoutParams(-1,-1))
            else if(name.isNotBlank()){
                val initials=if(demoSession&&name=="FitTrack User")"FT" else name.split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
                addView(uiText(initials,12f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
            }else addView(FitTrackUi.icon(this@MainActivity,"profile",palette.secondaryText),FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
        }
        addView(badge,FrameLayout.LayoutParams(dp(30),dp(30),Gravity.CENTER))
        setOnClickListener{open("Profile",true)}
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
        add(content,homeUiText(today.format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.getDefault())),11.2f,true).apply{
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
        val sleep=daily(today,"sleepHours")
        val water=daily(today,"water")
        val sleepText=sleep?.let{homeDuration(it)}?:"—"
        val previousSteps=daily(today.minusDays(1),"steps")
        val stepsChange=if(steps!=null && previousSteps!=null && previousSteps>0)
            String.format(Locale.US,"%+.0f%% vs yesterday",100.0*(steps-previousSteps)/previousSteps)
            else data.target("steps")?.let{"Target "+simpleValue(it,"")}?: "Recorded steps"
        val proteinGoal=data.target("protein")
        val calorieGoal=data.target("calories")
        val sleepGoal=data.target("sleepHours")
        val waterGoal=data.target("water")
        val stepsTile=homeMetricTile("Steps",simpleValue(steps,""),null,"shoe",source(today,"steps"),{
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
        }){open("Steps")}
        val proteinTile=homeMetricTile("Protein",if(proteinGoal==null)simpleValue(protein,"g") else simpleValue(protein,""),proteinGoal?.let{"/"+simpleValue(it,"g")},"nutrition",source(today,"protein"),{
            homeProgress(this,protein,proteinGoal,"g",if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(181,169,249) else palette.accent)
        }){day=today;open("Nutrition")}
        val weightTile=homeWeightTile(today)
        val caloriesTile=homeMetricTile("Calories",if(calorieGoal==null)simpleValue(calories,"kcal") else simpleValue(calories,""),calorieGoal?.let{"/"+simpleValue(it,"kcal")},"flame",source(today,"calories"),{
            homeProgress(this,calories,calorieGoal,"kcal",if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(181,169,249) else palette.accent)
        }){open("Calories")}
        val sleepTile=homeMetricTile("Sleep",sleepText,null,"moonstar",source(today,"sleepHours"),{
            val originalSleep=demoSession && today==HomeTimelineReferenceFixture.day && sleep!=null && kotlin.math.abs(sleep-(7.0+20.0/60.0))<.001 &&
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
                addView(homeUiText("${points.size}/7 nights recorded",10.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(2)})
            }
        }){day=today;open("Sleep")}
        val waterTile=homeMetricTile("Water",if(waterGoal==null)simpleValue(water,"L",1) else simpleValue(water,"",1),waterGoal?.let{"/"+simpleValue(it,"L",1)},"water",source(today,"water"),{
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

        val pendingHabits=habits.filter{it.status!=FitTrackHabits.Status.COMPLETE}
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
            add(content,homeUiText("All habits completed for today",11f,true).apply{setPadding(dp(8),dp(6),dp(8),dp(6))},2)
        }else pendingHabits.forEach{item->
            val r=row().apply{
                setPadding(dp(10),dp(2),dp(5),dp(2));minimumHeight=dp(habitHeight)
                val stroke=if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(27,31,37) else palette.divider
                background=FitTrackUi.ripple(this@MainActivity,palette.surface,9,stroke)
            }
            val complete=item.status==FitTrackHabits.Status.COMPLETE
            val isManual=item.mode==FitTrackHabits.Mode.MANUAL
            val statusColour=when(item.status){FitTrackHabits.Status.COMPLETE->if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(161,241,188) else palette.success;FitTrackHabits.Status.MISSED->palette.missed;else->palette.secondaryText}
            val visualIcon=when {
                item.mode==FitTrackHabits.Mode.STEPS->"shoe"
                item.mode==FitTrackHabits.Mode.PROTEIN || (isManual && item.name.contains("protein",true))->"nutrition"
                item.mode==FitTrackHabits.Mode.SLEEP->"sleepbed"
                isManual && (item.name.contains("water",true)||item.name.contains("hydration",true))->"water"
                isManual && (item.name.contains("gym",true)||item.name.contains("workout",true))->"workout"
                isManual && item.name.contains("sleep",true)->"sleepbed"
                isManual && item.name.contains("mindfulness",true)->"lotus"
                else->habitIcon(item.mode)
            }
            r.addView(smallIcon(visualIcon,if(item.mode==FitTrackHabits.Mode.STEPS||visualIcon=="nutrition")palette.secondaryText else if(visualIcon=="lotus"&&FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(185,176,241) else palette.accent,21),LinearLayout.LayoutParams(dp(32),dp(habitHeight)).apply{marginEnd=dp(10)})
            val detail=when(item.status){
                FitTrackHabits.Status.NO_DATA->"Awaiting data"
                FitTrackHabits.Status.MISSED->"Missed"
                FitTrackHabits.Status.COMPLETE->"Completed"
                else->if(isManual)"Manual pending" else "In progress"
            }
            val habit=habitById[item.id]
            val observed=habit?.takeIf{!isManual}?.let{snapshot.value(it,today)}
            val labels=homeUiText(item.name,10.8f).apply{
                if(compact)textScaleX=1f
                gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(maxOf(48,habitHeight))
                contentDescription=item.name+", "+detail+(if(observed==null)"" else ", observed "+number(observed,1)+" "+item.mode.unit)
                isFocusable=true;isClickable=true;setOnClickListener{habitDetail(item.id)}
            }
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val check=FrameLayout(this).apply{
                contentDescription=if(complete)"Completed ${item.name}" else if(isManual)"Mark ${item.name} complete" else "${item.name} ${item.status.name.lowercase()}"
                val square=FrameLayout(this@MainActivity).apply{
                    background=FitTrackUi.round(this@MainActivity,if(complete)statusColour else android.graphics.Color.TRANSPARENT,4,statusColour)
                    if(complete)addView(HomeHabitCheck(),FrameLayout.LayoutParams(dp(15),dp(15),Gravity.CENTER))
                }
                addView(square,FrameLayout.LayoutParams(dp(19),dp(19),Gravity.CENTER))
                isClickable=true;isFocusable=true
                setOnClickListener{if(isManual){FitTrackHabits.toggleToday(this@MainActivity,item.id);render()}else habitDetail(item.id)}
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
                        if(metrics[index]!=screen)open(metrics[index]) else render()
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
        values.asReversed().take(metricHistoryVisibleRows).forEach{(date,value)->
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
        if(metricHistoryVisibleRows<values.size)add(content,profileButton("Show more days"){metricHistoryVisibleRows+=30;render()},7)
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
            values.forEachIndexed{i,(date,value)->
                val x=chartLeft+slot*(i+.5f);val bw=slot*.64f
                ink.color=if(date==selected)palette.accent else if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(139,128,196) else s24Violet
                if(value!=null)canvas.drawRoundRect(x-bw/2,y(value).coerceAtMost(bottom-dp(1)),x+bw/2,bottom,dp(3).toFloat(),dp(3).toFloat(),ink)
                else {ink.color=palette.divider;canvas.drawLine(x-bw/4,bottom-dp(1),x+bw/4,bottom-dp(1),ink)}
                if(i%interval==0 || i==values.lastIndex){
                    ink.color=palette.secondaryText;ink.textAlign=Paint.Align.CENTER
                    canvas.drawText(date.format(DateTimeFormatter.ofPattern(if(values.size<=7)"EEE" else if(values.size<=30)"d" else "d MMM",Locale.US)),x,bottom+font*1.3f,ink)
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
    private fun homeMetricTile(name:String,value:String,suffix:String?,icon:String,recordSource:String,body:LinearLayout.()->Unit,click:()->Unit):LinearLayout=uiCard(12).apply {
        referenceSurface(this,12)
        minimumHeight=homeRoom(108);setPadding(dp(14),dp(8),dp(13),dp(8))
        foreground=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,12)
        addView(row().apply{
            addView(smallIcon(icon,if(icon in listOf("nutrition","sleep","moonstar") && FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(185,176,241) else palette.accent,20),LinearLayout.LayoutParams(dp(26),dp(24)).apply{marginEnd=dp(5)})
            addView(homeUiText(name,10.2f,true),LinearLayout.LayoutParams(0,-2,1f))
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
        if(!demoSession && recordSource!="No data")addView(homeUiText(recordSource,9.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(1)})
        val spoken=mutableListOf<String>()
        fun describeChild(view:View){
            if(view is TextView){val text=view.text.toString();if(text !in listOf(name,headline,recordSource))spoken.add(text)}
            else if(view is android.view.ViewGroup)(0 until view.childCount).forEach{describeChild(view.getChildAt(it))}
            else view.contentDescription?.toString()?.takeIf{it.isNotBlank()}?.let{spoken.add(it)}
        }
        (0 until childCount).forEach{describeChild(getChildAt(it))}
        contentDescription=(listOf(name,headline,recordSource)+spoken).joinToString(", ")
        isFocusable=true;isClickable=true;setOnClickListener{click()}
    }
    private fun homeProgress(parent:LinearLayout,value:Double?,target:Double?,unit:String,tint:Int,showLabel:Boolean=true,segments:Int=1){
        if(target==null){
            if(showLabel)parent.addView(homeUiText("No configured target",10.5f,true));return
        }
        if(value==null){
            if(showLabel)parent.addView(homeUiText("Target "+simpleValue(target,unit,if(unit=="g")0 else 1),10.5f,true));return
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
    private data class HomeWeight(val value:Double,val date:LocalDate,val time:java.time.LocalTime?,val sourceId:String,val sourceName:String)
    private fun homeWeightTile(today:LocalDate):LinearLayout {
        val records=mutableListOf<HomeWeight>()
        ScaleHistory.read(this).forEach{entry->
            val date=entry.date?:return@forEach
            val value=entry.metrics["Weight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            if(date<=today)records.add(HomeWeight(value,date,TimelineClock.scale(entry.timestamp,date).time,"scale",if(demoSession)"Sample scale" else "HB-411"))
        }
        val zone=ZoneId.systemDefault()
        data.logs().filter{it.kind=="weight"}.forEach{entry->
            val date=runCatching{LocalDate.parse(entry.date)}.getOrNull()?:return@forEach
            val value=entry.values["manualWeight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            if(date<=today)records.add(HomeWeight(value,date,TimelineClock.manual(entry.timestamp,date,zone).time,"manual","Manual"))
        }
        daysJson().keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}.filter{it<=today}.forEach{date->
            val value=synced(date,"weight")?.takeIf{it.isFinite() && it>0}?:return@forEach
            val writer=source(date,"weight")
            records.add(HomeWeight(value,date,null,"sync:$writer",writer))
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
        return homeMetricTile("Weight",reading,newest?.let{"kg"},"scaleReading",newest?.sourceName?:"No data",{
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
        val d=date.format(DateTimeFormatter.ofPattern(if(date.year==Demo.today(this@MainActivity).year)"d MMM" else "d MMM uuuu",Locale.US))
        return d+(time?.let{" · "+it.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US))}?:"")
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
        if(demoSession&&c?.delta!=null&&c.delta!=0.0){
            return when(c.key){
                "Body fat"->if(c.delta!!<0)palette.success else palette.missed
                "Body water"->if(c.delta!!>0)palette.success else palette.missed
                "Muscle"->if(screen=="Trends & History")if(c.delta!!>0)palette.missed else palette.success else if(c.delta!!>0)palette.success else palette.missed
                else->when(c.progress){1->palette.success;-1->palette.missed;else->palette.secondaryText}
            }
        }
        return when(c?.progress){1->palette.success;-1->palette.missed;else->palette.secondaryText}
    }
    private fun s24ReferenceValue(metric:String,value:Double)=if(demoSession)MeasureReferenceFixture.value(metric,value) else measurementValue(metric,value)
    private fun s24ReferenceChange(metric:String,latest:Double,previous:Double)=if(demoSession)MeasureReferenceFixture.change(metric,latest,previous) else measurementChange(metric,latest,previous)
    private fun s24SavedValue(c:SavedComparison)=if(demoSession)MeasureReferenceFixture.value(c.key,c.value) else c.display(c.value)
    private fun s24SavedChange(c:SavedComparison)=if(demoSession)c.previous?.metrics?.get(c.key)?.let{MeasureReferenceFixture.change(c.key,c.value,it)} else c.change()
    private fun s24ReferenceDay(d:LocalDate,full:Boolean=false):String{
        if(!demoSession)return if(full)dateLabel(d) else s24ShortDate(d)
        val pattern=if(full)"EEE, MMM d, uuuu" else if(d==MeasureReferenceFixture.activityDate)"'Today,' MMM d" else "EEE, MMM d"
        return d.format(DateTimeFormatter.ofPattern(pattern,Locale.US))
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
                if(change!=null)values.addView(s24Text(change,13.5f,bold=false).apply{setTextColor(s24DeltaColor(c))})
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
                    addView(s24Text(change+relative,if(small)11f else 12.5f,bold=true).apply{setTextColor(s24DeltaColor(c))})
                }else if(c==null)addView(s24Text("Not recorded",12f,true))
            }
            contentDescription=(if(metric=="Weight")"Scale weight" else metric)+", "+(c?.let(::s24SavedValue)?:"not recorded")+(c?.let(::s24SavedChange)?.let{", $it"}?:"")
            isSelected=selected;isFocusable=true;isClickable=true;setOnClickListener{onClick()}
        }
    }
    private fun s24Comparison(records:List<ScaleEntry>,metric:String)=
        compareSaved(records,metric,getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble())
    private fun measure() {
        val realRecords=ScaleHistory.read(this)
        val records=if(demoSession)MeasureReferenceFixture.scale(realRecords,false) else realRecords
        val ready=row().apply{
            background=FitTrackUi.round(this@MainActivity,palette.surface,24,palette.success)
            setPadding(dp(10),dp(6),dp(11),dp(6));minimumHeight=dp(30)
            addView(View(this@MainActivity).apply{background=FitTrackUi.round(this@MainActivity,palette.success,8)},LinearLayout.LayoutParams(dp(8),dp(8)).apply{marginEnd=dp(8)})
            addView(s24Text("Ready",13f,bold=true));contentDescription=if(demoSession)"Ready for sample preview, Bluetooth off" else "Ready to start measurement; no live reading"
        }
        s24PageTitle("Measure",backIcon=false,serif=false,size=30f,extra=ready,top=28)
        val c=s24Comparison(records,"Weight")
        val pounds=data.get("weight_display")=="lb"
        val hero=FrameLayout(this).apply{clipChildren=false;clipToPadding=false}
        hero.addView(S24SavedWeightArc(this,palette,c!=null),FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            addView(s24Text("Latest saved",15.5f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
            val valueRow=row().apply{gravity=Gravity.CENTER}
            val value=c?.value?.let{if(pounds)it*2.20462262 else it}
            val valueText=value?.let{number(it,if(kotlin.math.abs(it*10-kotlin.math.round(it*10))<1e-7)1 else 2)}?:"—"
            valueRow.addView(s24Text(valueText,if(resources.configuration.fontScale>1.15f)42f else if(valueText.length>5)60f else 78f,bold=true).apply{
                fontFeatureSettings="'lnum' 1";textScaleX=if(resources.configuration.fontScale<=1.12f).885f else .92f
            })
            if(value!=null)valueRow.addView(s24Text(if(pounds)"lb" else "kg",25f,true).apply{setPadding(dp(4),dp(24),0,0)})
            addView(valueRow,LinearLayout.LayoutParams(-1,-2).apply{if(resources.configuration.fontScale<=1.12f)bottomMargin=-s24Span(22)})
            val delta=if(pounds&&c?.delta!=null&&c.delta!=0.0)(if(c.delta!!>0)"↑ +" else "↓ −")+number(kotlin.math.abs(c.delta!!)*2.20462262,2)+" lb" else c?.let(::s24SavedChange)
            if(delta!=null)addView(s24Text(delta,20f,bold=true).apply{gravity=Gravity.CENTER;setTextColor(s24DeltaColor(c));setPadding(0,dp(3),0,0)},LinearLayout.LayoutParams(-1,-2))
            val date=c?.latest?.let{entry->measurementTrendPoints(listOf(entry),emptyList(),"Weight").lastOrNull()}
            addView(s24Text(if(date==null)"No saved measurements" else "Last saved "+if(demoSession)date.date.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))+" • "+date.time?.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US)).orEmpty() else s24ShortDate(date.date,date.time),14f,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(if(resources.configuration.fontScale<=1.12f)7 else 5),0,0)},LinearLayout.LayoutParams(-1,-2))
            contentDescription="Latest saved · "+(value?.let{number(it,2)+" "+if(pounds)"lb" else "kg"}?:"No saved measurements")+
                (delta?.let{" · $it"}?:"")+(date?.let{" · "+it.dateText}?:"")
        }
        val largeFont=resources.configuration.fontScale>1.15f
        hero.addView(center,FrameLayout.LayoutParams(-1,-2,if(largeFont)Gravity.CENTER else Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply{
            if(!largeFont)topMargin=s24Span(123)
        })
        content.addView(hero,LinearLayout.LayoutParams(-1,s24Span(if(largeFont)710 else 588)).apply{topMargin=s24Span(11)})
        listOf(listOf("BMI","Body fat"),listOf("Muscle","Body water")).forEach{keys->
            val r=row()
            keys.forEachIndexed{i,key->
                val v=s24MetricCard(key,s24Comparison(records,key),true){measurementMetric=key;measurementDays=7;measurementHistoryLimit=4;open("Trends & History")}
                r.addView(v,LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(9)})
            }
            s24Place(content,r,topPx=24,insetPx=16)
        }
        s24Place(content,s24Action("Measure now",icon="measure",filled=true,chevron=true){launch(BluetoothScanActivity::class.java)},topPx=40,insetPx=16,minPx=146)
        val secondary=row()
        fun mini(text:String,desc:String,icon:String,click:()->Unit)=row().apply{
            minimumHeight=dp(48);gravity=Gravity.CENTER
            addView(smallIcon(icon,s24Violet,20),LinearLayout.LayoutParams(dp(24),dp(23)).apply{marginEnd=dp(5)})
            addView(s24Text(text,14.5f).apply{setTextColor(s24Violet)});if(desc=="Trends & History")addView(smallIcon("chevron",s24Violet,14),LinearLayout.LayoutParams(dp(16),dp(16)).apply{marginStart=dp(3)})
            contentDescription=desc;isFocusable=true;isClickable=true;setOnClickListener{click()}
        }
        secondary.addView(mini("Manual entry","Add manual weight","edit"){day=Demo.today(this@MainActivity);logDialog("weight")},LinearLayout.LayoutParams(0,-2,1f))
        secondary.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(23)))
        secondary.addView(mini("Trends & history","Trends & History","trend"){measurementMetric="Weight";measurementDays=7;measurementHistoryLimit=4;open("Trends & History")},LinearLayout.LayoutParams(0,-2,1.15f))
        s24Place(content,secondary,topPx=18,insetPx=16)
        s24Place(content,s24Card(6,10,solid=true).apply{
            setPadding(dp(9),dp(6),dp(9),dp(6))
            addView(s24FooterText("Measurement status",15f,bold=true))
            addView(s24FooterText("Live readings stay separate from the last saved values.",12f,true))
        },topPx=20,insetPx=-13,minPx=112)
    }

    private var measurementMetric="Weight"
    private var measurementDays=7
    private var measurementHistoryLimit=4
    private fun measurementMetricTitle(k:String)=s24MetricTitle(k)
    private fun measurementTrends() {
        s24PageTitle("Trends & history",serif=false,size=22f,top=15)
        val realRecords=ScaleHistory.read(this)
        val records=if(demoSession)MeasureReferenceFixture.scale(realRecords,true) else realRecords
        val manual=scenarioLogs("weight")
        val history=measurementTrendPoints(records,manual,measurementMetric)
        val rangeEnd=if(demoSession&&measurementMetric!="Manual weight")MeasureReferenceFixture.scaleDate else Demo.today(this@MainActivity)
        val points=measurementRange(history,rangeEnd,measurementDays)
        val ranges=listOf(7,30,90,365)
        val rail=row().apply{background=s24Surface(13,0xff14181e.toInt(),0xff10141a.toInt(),0xff373d46.toInt());setPadding(dp(2),dp(2),dp(2),dp(2))}
        listOf("7D","30D","90D","1Y").forEachIndexed{i,t->
            val on=ranges[i]==measurementDays
            rail.addView(s24Text(t,14f,bold=on).apply{
                gravity=Gravity.CENTER;minimumHeight=dp(27)
                setTextColor(if(on)palette.background else palette.secondaryText)
                if(on)background=FitTrackUi.round(this@MainActivity,palette.accent,12)
                contentDescription="${ranges[i]} days";isSelected=on;isFocusable=true;isClickable=true
                setOnClickListener{measurementDays=ranges[i];render()}
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        s24Place(content,rail,topPx=16,insetPx=20)
        val source=if(measurementMetric=="Manual weight"){
            if(demoSession)"Sample manual entries" else "Manual entries"
        }else if(demoSession)"Sample scale readings" else "Scale readings"
        val coverage="${points.map{it.date}.distinct().size} of $measurementDays"
        val chartCard=s24Card(10,12).apply{background=s24Surface(12,0xff13171c.toInt(),0xff0a0e13.toInt(),0xff282e36.toInt());setPadding(dp(14),dp(10),dp(10),dp(10))}
        val wideChartHeader=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
        val top=row().apply{gravity=Gravity.TOP;if(!wideChartHeader)orientation=LinearLayout.VERTICAL}
        val values=col()
        val metricHeader=row()
        metricHeader.addView(S24MeasureGlyph(this@MainActivity,"scale",palette.secondaryText),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(6)})
        metricHeader.addView(s24Text(measurementMetricTitle(measurementMetric),15f,true).apply{contentDescription="${measurementMetricTitle(measurementMetric)} · $measurementDays days"})
        metricHeader.isClickable=true;metricHeader.isFocusable=true
        metricHeader.contentDescription="${measurementMetricTitle(measurementMetric)} · $measurementDays days · Select metric or source"
        metricHeader.setOnClickListener{
            val options=listOf("Weight","Manual weight")+ScaleHistory.units.keys.filter{it!="Weight"}
            AlertDialog.Builder(this).setTitle("Metric and source").setItems(options.toTypedArray()){_,idx->
                measurementMetric=options[idx];measurementHistoryLimit=4;render()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        values.addView(metricHeader)
        val latest=points.lastOrNull()
        val prior=if(demoSession&&measurementMetric=="Weight"&&measurementDays==7)
            history.lastOrNull{it.date==rangeEnd.minusDays(7)}?:points.firstOrNull() else points.firstOrNull()
        val summary=row().apply{gravity=Gravity.START or Gravity.CENTER_VERTICAL}
        val compactSummary=resources.configuration.fontScale>1.15f||resources.configuration.screenWidthDp<350||measurementMetric !in listOf("Weight","Manual weight")
        summary.addView(s24Text(latest?.let{s24ReferenceValue(measurementMetric,it.value)}?:"—",if(compactSummary)27f else 32f,bold=true),LinearLayout.LayoutParams(if(compactSummary)0 else -2,-2,if(compactSummary)1f else 0f).apply{marginEnd=dp(if(compactSummary)4 else 12)})
        if(points.size>1&&latest!=null&&prior!=null){
            val delta=s24ReferenceChange(measurementMetric,latest.value,prior.value)
            val color=if(measurementMetric=="Weight"){
                val target=getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble()
                if(target>0){
                    val difference=kotlin.math.abs(prior.value-target)-kotlin.math.abs(latest.value-target)
                    if(difference>0)palette.success else if(difference<0)palette.missed else palette.secondaryText
                }else palette.secondaryText
            }else palette.secondaryText
            summary.addView(col().apply{
                addView(s24Text(delta,13.5f,bold=true).apply{setTextColor(color);background=if(FitTrackTheme.isDark(this@MainActivity)&&color==palette.success)s24Surface(14,0xff1f3d34.toInt(),0xff19362d.toInt(),0xff36594a.toInt()) else FitTrackUi.round(this@MainActivity,palette.elevated,14);setPadding(dp(7),dp(3),dp(7),dp(3))})
                addView(s24Text(if(demoSession&&measurementMetric=="Weight"&&measurementDays==7)"vs. 7 days ago" else "Range change",11f,true).apply{gravity=Gravity.CENTER})
            })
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
        if(points.isEmpty())chartCard.addView(s24Text("No recorded values in this range.",13f,true).apply{gravity=Gravity.CENTER;minimumHeight=dp(150)})
        else{
            val chart=MeasurementTrendChart(this,points,measurementMetric,palette,formatValue={v->s24ReferenceValue(measurementMetric,v)}){_ -> }
            chartCard.addView(chart,LinearLayout.LayoutParams(-1,s24Span(380)).apply{topMargin=s24Span(26);marginStart=-dp(6)})
        }
        s24Place(content,chartCard,topPx=22,minPx=600)
        listOf(listOf("Weight","BMI"),listOf("Body fat","Muscle","Body water")).forEach{keys->
            val r=row()
            keys.forEachIndexed{i,key->
                r.addView(s24MetricCard(key,s24Comparison(records,key),false,measurementMetric==key,keys.size==3){
                    measurementMetric=key;measurementHistoryLimit=4;render()
                },LinearLayout.LayoutParams(0,-1,if(keys.size==2){if(i==0)1.015f else .985f}else listOf(1.03f,1.02f,.95f)[i]).apply{if(i>0)marginStart=dp(8)})
            }
            s24Place(content,r,topPx=if(keys.size==2)18 else 16)
        }
        val historyCard=s24Card(8,12).apply{background=s24Surface(12,0xff15191e.toInt(),0xff0a0d12.toInt(),0xff2b3038.toInt())}
        val head=row().apply{minimumHeight=s24Span(61);isClickable=true;isFocusable=true
            contentDescription=if(measurementHistoryLimit==4)"Show full history" else "Collapse history"
            setOnClickListener{measurementHistoryLimit=if(measurementHistoryLimit==4)30 else 4;render()}
        }
        head.addView(smallIcon("timeline",palette.text,20),LinearLayout.LayoutParams(dp(24),dp(24)).apply{marginEnd=dp(11)})
        head.addView(s24Text("Measurement history",15f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        head.addView(s24Text(if(measurementHistoryLimit==4)"⌄" else "⌃",21f))
        historyCard.addView(head)
        if(history.isEmpty())historyCard.addView(s24Text("No saved observations",12f,true))
        history.asReversed().take(measurementHistoryLimit).forEachIndexed{i,point->
            if(i>0)s24Line(historyCard)
            s24RecordRow(historyCard,"calendar",if(demoSession&&measurementMetric!="Manual weight")point.date.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))+"  ·  "+point.time?.format(DateTimeFormatter.ofPattern("HH:mm",Locale.US)).orEmpty() else s24ShortDate(point.date,point.time),s24ReferenceValue(measurementMetric,point.value),
                "${point.dateText}, ${s24ReferenceValue(measurementMetric,point.value)}",tile=i==0,highlight=false,rowPx=86){
                AlertDialog.Builder(this).setTitle(measurementMetricTitle(measurementMetric))
                    .setMessage(s24ReferenceValue(measurementMetric,point.value)+"\n"+point.dateText+"\n"+source)
                    .setPositiveButton("Close",null).show().also{FitScreen.tint(this,it)}
            }
        }
        if(measurementHistoryLimit>4&&history.size>measurementHistoryLimit)historyCard.addView(s24Action("Show more records"){
            measurementHistoryLimit+=30;val y=(content.parent as? ScrollView)?.scrollY?:0;render();(content.parent as? ScrollView)?.post{(content.parent as? ScrollView)?.scrollTo(0,y)}
        })
        s24Place(content,historyCard,topPx=18)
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
    private var filterIndex=0
    private var timelineDomain=0
    private val timelineDomains=listOf("All","Activity","Nutrition","Hydration","Sleep")
    private val timelineSources=listOf("All sources","Manual","Scale","Sync")
    private data class TimelineEvent(val moment:TimelineClock,val title:String,val source:String,
        val value:String?,val detail:String?,val icon:String,val domain:Int,val origin:Int,val spokenDetail:String?=detail)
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
        if(timelineDomain !in timelineDomains.indices)timelineDomain=0
        val shortDate=day.format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.getDefault()))
        add(content,uiText("Timeline",30f,bold=true).apply{
            typeface=FitTrackUi.editorial(this@MainActivity);setPadding(dp(23),0,0,0)
        },7)
        add(content,uiText(shortDate,13.5f,true).apply{setTextColor(timelineColor(235,236,239));setPadding(dp(26),0,0,0);if(timelineCompact())textScaleX=1f},2)
        timelineDatePicker(today)
        timelineFilters(timelineDomains,timelineDomain){timelineDomain=it;render()}
        val referenceOverview=demoSession && day==HomeTimelineReferenceFixture.day && filterIndex==0 && timelineDomain==0
        val dataEvents=mutableListOf<TimelineEvent>()
        data.logs().filter{it.date==day.toString()}.forEach{log->
            val domain=when(log.kind){"exercise"->1;"food"->2;"water"->3;"sleep"->4;"weight"->5;else->0}
            if(domain==0)return@forEach
            val sampleKind=if(demoSession && day==HomeTimelineReferenceFixture.day)HomeTimelineReferenceFixture.recordKind(log.id) else null
            if(referenceOverview && sampleKind in listOf("water-other-1","water-other-2"))return@forEach
            val symbol=when(domain){1->"workout";2->"nutrition";3->"water";4->"moonstar";else->if(sampleKind=="weight"||sampleKind=="previous-weight")"scaleReading" else "measure"}
            val primaryKey=when(domain){1->"exerciseMinutes";2->"calories";3->"water";4->"sleepHours";else->"manualWeight"}
            val amount=log.values[primaryKey]?.takeIf{it.isFinite() && it>=0}
            val mainValue=when(domain){
                1->amount?.let{simpleValue(it,"min",0)}
                2->amount?.let{simpleValue(it,"kcal",0)}
                3->amount?.let{simpleValue(it,"L",if(sampleKind=="water")1 else 2)}
                4->amount?.let{homeDuration(it)}
                else->amount?.let{simpleValue(it,"kg",if(sampleKind=="weight"||sampleKind=="previous-weight")1 else 2)}
            }
            val detail=if(domain==2)listOf("protein" to "Protein","carbs" to "Carbs").mapNotNull{(key,title)->
                log.values[key]?.takeIf{it.isFinite() && it>=0}?.let{"$title "+number(it,if(it%1.0==0.0)0 else 1)+" g"}
            }.joinToString(" · ").ifBlank{null} else if(domain==3){
                (if(sampleKind=="water")daily(day,"water") else local(day,"water"))?.let{v->"Total "+simpleValue(v,"L",1)+(data.target("water")?.let{" / "+simpleValue(it,"L",1)}?:"")}
            }else when(sampleKind){
                "workout"->"Strength (upper body)"
                "sleep"->"10:45 PM – 6:05 AM"
                "weight"-> ScaleHistory.read(this).firstOrNull{it.date==day.minusDays(1)}?.let{prev->
                        val previous=prev.metrics["Weight"]
                        if(previous==null || amount==null)null else {
                            val difference=amount-previous
                            val change=number(kotlin.math.abs(difference),1)
                            val arrow=if(difference<0)"↓ −" else if(difference>0)"↑ +" else ""
                            arrow+change+" kg vs. "+prev.date?.format(DateTimeFormatter.ofPattern("MMM d",Locale.US)).orEmpty()
                        }
                    }
                else->null
            }
            val sampleSource=when(sampleKind){"water"->"App (quick add)";"sleep"->"Wearable (Demo)";else->"Manual entry"}
            val moment=if(referenceOverview && sampleKind!=null)HomeTimelineReferenceFixture.timelineTime(sampleKind,day,zone,log.timestamp) else TimelineClock.manual(log.timestamp,day,zone)
            val displayTitle=if(sampleKind=="workout")"Workout" else log.title.ifBlank{forms[log.kind]?: "Manual entry"}
            dataEvents.add(TimelineEvent(moment,displayTitle,
                sampleSource,mainValue,detail,symbol,domain,if(sampleKind=="sleep")3 else 1,describe(log)))
        }
        val history=ScaleHistory.read(this)
        history.filter{it.date==day && !(referenceOverview && HomeTimelineReferenceFixture.isAlternativeScale(it.timestamp))}.forEach{entry->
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
        importedMeals(day).filterNot{referenceOverview && HomeTimelineReferenceFixture.isAlternativeMeal(it.optString("id"))}.forEach{meal->
            val value=meal.optDouble("calories").takeIf{it.isFinite() && it>=0}?.let{simpleValue(it,"kcal",0)}
            val moment=TimelineClock.imported(meal.optLong("time",0L),meal.optLong("end",0L),day,zone)
            val writer=meal.optString("source").ifBlank{daysJson().optJSONObject(day.toString())?.optString("mealsSource").orEmpty()}
            val name=meal.optString("name").ifBlank{"Nutrition record"}
            val detail=listOf("protein" to "Protein","carbs" to "Carbs").mapNotNull{(key,label)->
                meal.optDouble(key).takeIf{it.isFinite() && it>=0}?.let{"$label "+number(it,if(it%1.0==0.0)0 else 1)+" g"}
            }.joinToString(" · ").ifBlank{null}
            dataEvents.add(TimelineEvent(moment,name,writerName(writer,true),value,detail,"nutrition",2,3,mealMacros(meal)))
        }
        val events=dataEvents.filter{(timelineDomain==0 || it.domain==timelineDomain) && (filterIndex==0 || it.origin==filterIndex)}
            .sortedWith(compareBy<TimelineEvent>{it.moment.time==null}.thenBy{it.moment.time}.thenBy{it.origin}.thenBy{it.title})
        var untimed=false
        events.forEachIndexed{index,event->
            if(!untimed && event.moment.time==null){
                add(content,uiText("Time not recorded",10.5f,true,true),6);untimed=true
            }
            timelineEventRow(event,index==0 || (event.moment.time==null && events.getOrNull(index-1)?.moment?.time!=null),
                index==events.lastIndex || (event.moment.time!=null && events.getOrNull(index+1)?.moment?.time==null))
        }
        // One truthful daily total per metric, separate from actual timestamped events.
        // Never sum imported meals with manual duplicates or turn a daily aggregate into an event.
        val summaryKeys=when(timelineDomain){
            1->listOf(Triple("Steps","steps",1),Triple("Exercise","exerciseMinutes",1))
            2->listOf(Triple("Calories","calories",2),Triple("Protein","protein",2))
            3->listOf(Triple("Water","water",3))
            4->listOf(Triple("Sleep","sleepHours",4))
            else->listOf(Triple("Steps","steps",1),Triple("Water","water",3),Triple("Protein","protein",2),Triple("Sleep","sleepHours",4))
        }
        val totals=if(filterIndex==1 || filterIndex==2)emptyList() else summaryKeys.mapNotNull{(name,key,_)->
            val value=(if(filterIndex==3)synced(day,key) else daily(day,key))?.takeIf{it.isFinite() && it>=0}?:return@mapNotNull null
            val displayed=when(key){
                "sleepHours"->homeDuration(value)
                "water"->simpleValue(value,"L",1)
                "protein"->simpleValue(value,"g",0)
                "calories"->simpleValue(value,"kcal",0)
                "exerciseMinutes"->simpleValue(value,"min",0)
                else->simpleValue(value,"",0)
            }
            Triple(name,displayed,source(day,key))
        }
        if(events.isEmpty())caption(content,if(totals.isEmpty())"No events recorded on this day." else "No individual events recorded.")
        if(totals.isNotEmpty()){
            val summary=uiCard(13).apply{referenceSurface(this,13,false);setPadding(dp(12),dp(8),dp(12),dp(10))}
            summary.addView(row().apply{
                minimumHeight=dp(48);isClickable=true;isFocusable=true
                contentDescription="Day Summary, view trends"
                addView(smallIcon("analytics",palette.accent,19),LinearLayout.LayoutParams(dp(25),dp(26)).apply{marginEnd=dp(6)})
                addView(uiText("Day Summary",13.6f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(20),dp(24)))
                setOnClickListener{
                    metric=when(timelineDomain){2->"Protein intake";3->"Water intake (L)";4->"Sleep";else->"Steps"}
                    open("Analytics")
                }
            })
            val compact=timelineCompact()
            val grid=if(compact)row() else col()
            totals.forEachIndexed{index,(name,value,origin)->
                if(compact && index>0)grid.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(40)))
                val cell=col().apply{
                    gravity=Gravity.CENTER;setPadding(dp(3),dp(5),dp(3),dp(4))
                    addView(uiText(value,15f,bold=true).apply{fontFeatureSettings="tnum";gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
                    addView(uiText(name,11.5f,true).apply{gravity=Gravity.CENTER;setTextColor(timelineColor(219,221,225))},LinearLayout.LayoutParams(-1,-2))
                    contentDescription="$name, $value, $origin; daily total, not an event time"
                    if(!demoSession)addView(uiText(origin,10.5f,true).apply{gravity=Gravity.CENTER})
                }
                grid.addView(cell,if(compact)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
            }
            summary.addView(grid)
            content.addView(summary,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(11);marginStart=dp(5);marginEnd=0})
        }
        val details=uiCard(11).apply{
            setPadding(dp(11),dp(9),dp(11),dp(7))
            background=FitTrackUi.round(this@MainActivity,if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(22,28,37) else palette.elevated,10,palette.divider)
        }
        details.addView(uiText("Day summary",13.6f,bold=true).apply{typeface=FitTrackUi.overlaySans(this@MainActivity,true)})
        details.addView(uiText("Recorded events only · Filter by date and source",11.65f,true).apply{typeface=FitTrackUi.overlaySans(this@MainActivity)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(1);bottomMargin=dp(5)})
        fun detailRow(label:String,value:String,click:(()->Unit)?=null){
            details.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,dp(1)))
            val rowView=row().apply{
                minimumHeight=dp(if(click!=null)48 else 38);setPadding(0,dp(5),0,dp(5))
                addView(uiText(label,12.4f,true).apply{typeface=FitTrackUi.overlaySans(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
                addView(uiText(value,12.4f,bold=true).apply{gravity=Gravity.END;typeface=FitTrackUi.overlaySans(this@MainActivity,true)},LinearLayout.LayoutParams(0,-2,.85f).apply{marginStart=dp(8)})
                if(click!=null){isClickable=true;isFocusable=true;contentDescription=label;setOnClickListener{click()}}
            }
            details.addView(rowView)
        }
        detailRow("Recorded events","${events.size} "+if(events.size==1)"event" else "events")
        detailRow("Source filter",timelineSources[filterIndex]){timelineSourceDialog()}
        detailRow("Previous day","View day →"){day=day.minusDays(1);render()}
        content.addView(details,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12);marginStart=0;marginEnd=0})
    }
    private fun timelineSourceDialog(){
        val dialog=AlertDialog.Builder(this).setTitle("Source filter")
            .setSingleChoiceItems((timelineSources+"Manual entries").toTypedArray(),filterIndex){d,index->
                d.dismiss()
                if(index==timelineSources.size)open("Manual entries")
                else{filterIndex=index;render()}
            }.setNegativeButton("Cancel",null).create()
        dialog.show();FitScreen.tint(this,dialog)
    }
    private fun timelineDatePicker(today:LocalDate) {
        val compact=timelineCompact()
        val h=dp(48)
        val dateRow=row().apply{setPadding(dp(7),0,dp(3),0);gravity=Gravity.CENTER_VERTICAL}
        dateRow.addView(FitTrackUi.iconButton(this,"back","Previous day"){day=day.minusDays(1);render()}.apply{
            background=FitTrackUi.ripple(this@MainActivity,if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(17,21,27) else palette.surface,9,palette.divider)
        },LinearLayout.LayoutParams(h,h).apply{marginEnd=dp(6)})
        val shortDate=day.format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.getDefault()))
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
    private fun timelineFilters(options:List<String>,active:Int,choose:(Int)->Unit) {
        val compact=timelineCompact()
        val icons=listOf(null,"shoe","nutrition","water","sleepbed")
        val h=dp(44)
        val rail=row().apply{setPadding(dp(6),0,dp(1),0)}
        val widths=intArrayOf(122,191,198,199,174)
        val gaps=intArrayOf(21,18,20,19,0)
        fun refPx(px:Int)=Math.round(px*resources.displayMetrics.widthPixels/1080f)
        options.forEachIndexed{index,name->
            val activeOption=active==index
            val tint=if(activeOption)palette.background else palette.text
            rail.addView(row().apply{
                gravity=Gravity.CENTER;minimumHeight=h
                val pad=when(index){0->16;1->7;2->8;3->5;4->8;else->6}
                setPadding(dp(if(compact)7 else pad),dp(5),dp(if(compact)7 else pad),dp(5))
                isSelected=activeOption;isClickable=true;isFocusable=true;contentDescription=name
                background=FitTrackUi.ripple(this@MainActivity,if(activeOption)palette.accent else if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(17,20,26) else palette.surface,18,palette.divider)
                icons.getOrNull(index)?.let{symbol->
                    addView(smallIcon(symbol,tint,17),LinearLayout.LayoutParams(dp(20),dp(21)).apply{marginEnd=dp(2)})
                }
                addView(uiText(name,11f,bold=true).apply{setTextColor(tint);gravity=Gravity.CENTER})
                setOnClickListener{choose(index)}
            },LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(6)})
        }
        val scroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(rail)}
        content.addView(scroll,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10);if(compact)marginEnd=-dp(2)})
        scroll.post{rail.getChildAt(active)?.let{if(it.right>scroll.width)scroll.scrollTo(it.left,0)}}
    }
    private fun timelineEventRow(event:TimelineEvent,first:Boolean,last:Boolean){
        val stacked=!timelineCompact()
        val holder=if(stacked)col() else row().apply{gravity=Gravity.TOP}
        val time=uiText(event.moment.label,12f,true).apply{
            setTextColor(timelineColor(230,232,235))
            fontFeatureSettings="tnum";gravity=if(stacked)Gravity.START else Gravity.END
            contentDescription=event.moment.time?.let{event.moment.label}?:"Time not recorded"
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
            contentDescription=listOfNotNull(event.moment.label,event.title,event.source,event.value,event.detail,event.spokenDetail,event.moment.note).distinct().joinToString(", ")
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
        fun clock(ms:Long)=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(if(referenceMealMethod(meal)!=null)"h:mm a" else "HH:mm",Locale.US))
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
    private fun nutritionDisplayDate(d:LocalDate)=if(demoSession)d.format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.US)) else dateLabel(d)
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
        nutritionMetric(metrics,"Recorded kcal",if(energyDays.isEmpty())"—" else String.format(Locale.US,"%,.0f kcal",energyDays.sum()),"flame")
        nutritionMetric(metrics,"Avg. recorded day",if(energyDays.isEmpty())"—" else String.format(Locale.US,"%,.0f kcal",energyDays.average()),"goal")
        nutritionMetric(metrics,"Days with records","${full+partial}/$elapsed","check")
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
                            NutritionPresentation.Coverage.RECORDED->HabitNutritionCharts.Symbol(this@MainActivity,"recorded",palette.accent)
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
            val marker:View=if(i==0)HabitNutritionCharts.Symbol(this@MainActivity,"recorded",palette.accent)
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
            nutritionMetric(values,title,nutritionAmount(daily(day,key),if(key=="calories")"kcal" else "g",0),when(key){"protein"->"nutrition";"fat"->"water";"carbs"->"grain";else->"flame"},true)
        }
        add(selected,values,5);add(content,selected,8);(selected.layoutParams as LinearLayout.LayoutParams).apply{marginStart=dp(7);marginEnd=dp(2)}
        val counts=nutritionCard().apply{setPadding(dp(11),dp(8),dp(11),dp(8))};val stats=if(nutritionStacked())col() else row()
        fun countTile(name:String,value:String,icon:String){
            if(stats.childCount>0)stats.addView(View(this).apply{setBackgroundColor(palette.divider)},if(nutritionStacked())LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(6),0,dp(6))} else LinearLayout.LayoutParams(dp(1),dp(47)).apply{setMargins(dp(7),0,dp(7),0)})
            val item=row().apply{minimumHeight=dp(49)}
            item.addView(if(icon=="check")HabitNutritionCharts.Symbol(this,"check",palette.accent) else smallIcon(icon,palette.text,23),LinearLayout.LayoutParams(dp(28),dp(30)).apply{marginEnd=dp(7)})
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
    private fun nutritionMetric(parent:LinearLayout,title:String,value:String,icon:String,centered:Boolean=false){
        val stacked=parent.orientation==LinearLayout.VERTICAL
        if(parent.childCount>0)parent.addView(View(this).apply{setBackgroundColor(palette.divider)},if(stacked)LinearLayout.LayoutParams(-1,dp(1)).apply{setMargins(0,dp(6),0,dp(6))} else LinearLayout.LayoutParams(dp(1),dp(48)).apply{setMargins(dp(4),0,dp(4),0)})
        val tile=col().apply{
            if(centered&&!stacked)gravity=Gravity.CENTER_HORIZONTAL
            addView(nutritionGlyph(icon,if(centered)palette.text else palette.accent,21),LinearLayout.LayoutParams(dp(24),dp(22)))
            addView(uiText(value,if(centered)17f else 18f,bold=true).apply{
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
            val line=row();line.addView(nutritionGlyph(if(key=="fat")"fatFlame" else "grain",palette.text,20),LinearLayout.LayoutParams(dp(26),dp(23)));line.addView(uiText(title,13.5f,bold=true).apply{setPadding(dp(6),0,0,0)});tile.addView(line)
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
    private fun nutrientDisplay(key:String,value:Double?):Pair<String,String>{
        val match=Regex("""^(.*)\s+\(([^()]*)\)$""").matchEntire(key)
        val title=(match?.groupValues?.get(1)?:key).let{if(it=="Dietary fiber")"Fiber" else it}
        val unit=match?.groupValues?.get(2).orEmpty()
        val amount=value?.takeIf{it.isFinite() && it>=0}?.let{java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()+(if(unit.isBlank())"" else " "+unit)}?:"—"
        return title to amount
    }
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
            val (name,amount)=nutrientDisplay(key,total.value)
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
                nutritionMetric(values,name,nutritionAmount(meal.optDouble(key),if(key=="calories")"kcal" else "g",if(key=="calories" || (sampleMethod!=null && meal.optDouble(key)%1.0==0.0))0 else 1),when(key){"fat"->"water";"carbs"->"grain";"calories"->"flame";else->"nutrition"},true)
            }
            macro.addView(values);add(body,macro,8)
            add(body,uiText("More Nutrients",16.5f,bold=true).apply{setPadding(dp(8),0,0,0);contentDescription="More nutrients"},5)
            val extras=nutritionCard().apply{setPadding(dp(21),dp(3),dp(13),dp(3))};importedNutrients(extras,listOf(meal),true);add(body,extras,5)
        }
    }
    private fun manualMealDetail(meal:LocalLog){
        lateinit var dialog:AlertDialog
        dialog=nutritionDialog("Meal detail"){body->
            add(body,uiText(meal.title,23f,bold=true))
            add(body,uiText("Meal date · "+dateLabel(day),14f,true),4)
            if(meal.timestamp>0)add(body,uiText("Logged · "+Instant.ofEpochMilli(meal.timestamp).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")),14f,true),4)
            add(body,uiText(if(demoSession)"Sample manual record" else "Manual entry",14f,true),6)
            runCatching{val file=photoFile(meal.id);if(file.isFile)add(body,ImageView(this).apply{
                setImageURI(android.net.Uri.fromFile(file));contentDescription="Meal photo";adjustViewBounds=true;maxHeight=dp(220)
            },8)}
            listOf("calories" to "Energy","protein" to "Protein","carbs" to "Carbohydrates","fat" to "Fat").forEach{(key,name)->
                nutritionValueRow(body,name,nutritionAmount(meal.values[key],if(key=="calories")"kcal" else "g",if(key=="calories")0 else 1))
            }
            link(body,"Remove meal"){dialog.dismiss();confirmDelete(meal)}
        }
    }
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
        AlertDialog.Builder(this).setTitle("Nutrition").setItems(arrayOf("Enter manually","Nutrition sources","More nutrients","Nutrition trends")){_,i->
            when(i){0->logDialog("food");1->nutritionSources();2->moreNutrition(meals,hasImported);3->{metric="Calories";open("Analytics")}}
        }.setNegativeButton("Close",null).show().also{FitScreen.tint(this,it)}
    }
    private fun nutrition() {
        if(day.isAfter(Demo.today(this@MainActivity)))day=Demo.today(this@MainActivity)
        add(content,uiText("Nutrition",33f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);textScaleX=1.07f;setPadding(dp(7),0,0,0)},9)
        add(content,uiText(if(nutritionPeriod==0)nutritionDisplayDate(day) else java.time.YearMonth.from(day).format(DateTimeFormatter.ofPattern("MMM yyyy")),14.5f,true).apply{setPadding(dp(8),dp(1),0,0);if(nutritionPeriod==0)contentDescription=dateLabel(day)})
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
        if(!sample && read>0L)caption(content,"Last read · "+Instant.ofEpochMilli(read).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")))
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
        add(content,nutritionAction("＋ Add Meal"){nutritionOptions(meals,hasImported)}.apply{
            minimumHeight=dp(46);contentDescription="Add meal · Enter manually";typeface=FitTrackUi.sans(this@MainActivity,false)
            background=HabitNutritionCharts.slate(this@MainActivity,10,true,true)
        },7)
    }
    private var sleepWindow=7
    private fun sleep() {
        s24PageTitle("Sleep",s24ReferenceDay(day,true),backIcon=false,size=30f)
        add(content,s24Text("Track your sleep duration from connected sources or manual logs.",13f,true).apply{setPadding(s24Span(31),0,0,0);textScaleX=.96f},3)
        val current=s24Daily(day,"sleepHours",demoSession)
        val goal=data.target("sleepHours")
        val dates=(sleepWindow-1 downTo 0).map{day.minusDays(it.toLong())}
        val nights=dates.map{d->d to s24Daily(d,"sleepHours",demoSession)?.amount}
        val recorded=nights.mapNotNull{it.second}
        s24Place(content,s24Card(7,12).apply{
            setPadding(dp(11),dp(7),dp(9),dp(7))
            val r=row().apply{gravity=Gravity.TOP}
            r.addView(smallIcon("sleepbed",palette.accent,24),LinearLayout.LayoutParams(dp(28),dp(24)).apply{marginEnd=dp(5)})
            r.addView(col().apply{
                addView(s24Text("Sleep Duration",15f))
                addView(s24Text(current?.let{s24SleepAmount(it.amount)}?:"—",30f,bold=true).apply{setPadding(0,dp(2),0,0)})
                addView(s24Text(if(demoSession)s24ReferenceDay(day,true) else s24ShortDate(day),12f,true))
            },LinearLayout.LayoutParams(0,-2,1.45f))
            r.addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),-1).apply{marginEnd=dp(10)})
            r.addView(S24MeasureGlyph(this@MainActivity,"layers",s24Violet),LinearLayout.LayoutParams(dp(26),dp(26)).apply{marginStart=dp(9);marginEnd=dp(9)})
            r.addView(col().apply{
                addView(s24Text("Source",15f))
                addView(s24Text(current?.writer?:"No data",14f,bold=false).apply{setPadding(0,dp(3),0,0)})
                if(demoSession&&current?.writer=="Wearable (Demo)"){
                    val saved=daysJson().optJSONObject(day.toString())?.optLong("sleepHoursUpdatedAt",0L)?:0L
                    if(saved>0)addView(s24Text("Synced at "+java.time.Instant.ofEpochMilli(saved).atZone(java.time.ZoneId.systemDefault()).toLocalTime().format(DateTimeFormatter.ofPattern("h:mm a",Locale.US)),12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
                }
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(r)
        },topPx=20,insetPx=4,minPx=212)
        val metrics=row()
        fun summary(label:String,value:String,sub:String)=s24Card(5,12).apply{
            setPadding(dp(10),dp(5),dp(8),dp(5))
            minimumHeight=s24Span(178)
            addView(row().apply{
                gravity=Gravity.TOP
                addView(smallIcon(if(label=="Goal")"goal" else "calendar",s24Violet,25),LinearLayout.LayoutParams(dp(26),dp(26)).apply{marginEnd=dp(7)})
                addView(col().apply{addView(s24Text(label,14f,true));addView(s24Text(value,22f,bold=true));addView(s24Text(sub,12f,true))},LinearLayout.LayoutParams(0,-2,1f))
            })
        }
        metrics.addView(summary("Goal",goal?.let(::s24SleepAmount)?:"—",if(goal==null)"Not set" else "(configured)"),LinearLayout.LayoutParams(0,-1,1f).apply{marginEnd=dp(8)})
        metrics.addView(summary("$sleepWindow-Night Average",recorded.takeIf{it.isNotEmpty()}?.average()?.let(::s24SleepAmount)?:"—","From ${recorded.size} of $sleepWindow nights"),LinearLayout.LayoutParams(0,-1,1f))
        s24Place(content,metrics,topPx=20,insetPx=4)
        s24Place(content,s24Card(6,13).apply{
            setPadding(dp(8),dp(4),dp(8),dp(2));clipToPadding=false
            val title=s24Text("Last $sleepWindow Nights – Sleep Duration",15f,bold=false).apply{
                minimumHeight=s24Span(57);gravity=Gravity.CENTER_VERTICAL;isClickable=true;isFocusable=true;contentDescription="Sleep range, $sleepWindow nights"
                setOnClickListener{AlertDialog.Builder(this@MainActivity).setTitle("Sleep range").setSingleChoiceItems(arrayOf("7 nights","30 nights"),if(sleepWindow==7)0 else 1){dialog,idx->sleepWindow=if(idx==0)7 else 30;dialog.dismiss();render()}.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this@MainActivity,it)}}
            }
            val chartTitle=row()
            chartTitle.addView(smallIcon("analytics",s24Violet,20),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginEnd=dp(4)});chartTitle.addView(title,LinearLayout.LayoutParams(0,-2,1f))
            chartTitle.addView(s24Text("${recorded.size}/$sleepWindow nights ("+Math.round(recorded.size*100.0/sleepWindow)+"%)",12f,true))
            addView(chartTitle)
            val selected=s24Text(if(demoSession)s24ReferenceDay(day,true) else s24ShortDate(day),13f,bold=true)
            val selectedDuration=s24Text(current?.let{s24SleepAmount(it.amount)}?:"No record",14.5f,bold=true)
            val chart=S24ActivityBars(this@MainActivity,nights,palette,true,day){d->selected.text=if(demoSession)s24ReferenceDay(d,true) else s24ShortDate(d);selectedDuration.text=nights.first{it.first==d}.second?.let(::s24SleepAmount)?:"No record"}
            addView(chart,LinearLayout.LayoutParams(-1,s24Span(380)).apply{
                marginStart=-s24Span(20);marginEnd=-s24Span(17);topMargin=s24Span(18)
            })
            val selectionCard=s24Card(6,10,solid=true).apply{
                setPadding(dp(6),dp(4),dp(6),dp(4))
                addView(row().apply{
                    minimumHeight=s24Span(108)
                    fun cell(label:String,value:View,icon:String):LinearLayout=row().apply{
                        addView(if(icon=="checkring")S24MeasureGlyph(this@MainActivity,icon,s24Violet) else smallIcon(icon,s24Violet,18),LinearLayout.LayoutParams(dp(19),dp(19)).apply{marginEnd=dp(4)})
                        addView(col().apply{addView(s24Text(label,12f,true));addView(value)},LinearLayout.LayoutParams(0,-2,1f))
                    }
                    addView(cell("Selected Night",selected,"calendar"),LinearLayout.LayoutParams(0,-2,1.5f))
                    addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(26)).apply{marginEnd=dp(5)})
                    addView(cell("Duration",selectedDuration,"sync"),LinearLayout.LayoutParams(0,-2,1f))
                    addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(26)).apply{marginEnd=dp(5)})
                    addView(cell("Coverage",s24Text(Math.round(recorded.size*100.0/sleepWindow).toString()+"%",14.5f,bold=true),"checkring"),LinearLayout.LayoutParams(0,-2,.85f))
                })
            }
            addView(selectionCard,LinearLayout.LayoutParams(-1,-2).apply{topMargin=s24Span(21);marginStart=-s24Span(12);marginEnd=-s24Span(12)})
        },topPx=13,insetPx=4,minPx=562)
        s24Place(content,s24Card(7,12).apply{
            setPadding(dp(10),dp(4),dp(10),dp(6))
            val header=row()
            header.addView(smallIcon("timeline",s24Violet,19),LinearLayout.LayoutParams(dp(22),dp(22)).apply{marginEnd=dp(4)});header.addView(s24Text("Saved Sleep Logs",15.5f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            header.addView(s24Text("+  Manual Log",12.5f,bold=true).apply{
                setTextColor(palette.background);background=if(FitTrackTheme.isDark(this@MainActivity))s24Surface(11,0xffc6d1ff.toInt(),0xffb0ace7.toInt(),0xffc6cefa.toInt()) else FitTrackUi.ripple(this@MainActivity,palette.accent,15)
                gravity=Gravity.CENTER;minimumHeight=dp(25);setPadding(dp(8),0,dp(8),0)
                contentDescription="Log sleep duration";isClickable=true;isFocusable=true;setOnClickListener{logDialog("sleep")}
            })
            addView(header)
            val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
            if(compact)addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,s24Span(2)).apply{topMargin=s24Span(15);bottomMargin=s24Span(4)})
            val records=s24DailyHistory("sleepHours",demoSession).filter{!demoSession||it.date!=day||it.writer=="Manual"}
            if(records.isEmpty())addView(s24Text("No saved sleep records",12f,true))
            records.take(5).forEachIndexed{i,r->if(i>0)s24Line(this);s24RecordRow(this,"calendar",if(demoSession)s24ReferenceDay(r.date,true) else s24ShortDate(r.date),s24SleepAmount(r.amount)+" · "+r.writer,rowPx=if(compact)86 else 96,rightBold=false,rightScale=1f){s24DailyDetails(r.date,"sleepHours",::s24SleepAmount)}}
        },topPx=16,insetPx=4,minPx=478)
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
    private fun analytics() {
        val weightNames=listOf("Weight","Health Connect weight","Manual weight")
        val options=(ScaleHistory.units.keys+analyticKeys.keys).filterNot{it in weightNames.drop(1)}
        val rail=row()
        options.forEach{name->
            rail.addView(action(name){metric=name;render()}.apply{
                textSize=15f
                if(name==metric){setTextColor(palette.background);background=FitTrackUi.round(this@MainActivity,palette.accent,14);isSelected=true}
            },LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(6)})
        }
        val scroller=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(rail)}
        add(content,scroller,8)
        scroller.post{rail.getChildAt(options.indexOf(metric).coerceAtLeast(0))?.let{scroller.scrollTo(it.left,0)}}
        if(metric=="Weight")tabs(listOf("HB-411","Health Connect","Manual"),weightSource){weightSource=it;render()}
        val ranges=listOf(7,30,90,365)
        tabs(listOf("7D","30D","90D","1Y"),ranges.indexOf(range)){range=ranges[it];render()}
        val seriesName=if(metric=="Weight")weightNames[weightSource] else metric
        val points=series(seriesName,range)
        val unit=unitFor(seriesName)
        card {
            val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.15f
            val title=if(compact)row() else col()
            if(compact)title.addView(uiText("$metric trend",18f,bold=true),LinearLayout.LayoutParams(0,-2,1f)) else add(title,uiText("$metric trend",18f,bold=true))
            if(points.size>1)title.addView(uiText(comparison(points,unit),15f,true,true))
            addView(title)
            if(points.isEmpty())caption(this,when(seriesName){
                "Manual weight"->"Log a manual weight with the center button, or try another period."
                "Health Connect weight"->"Check weight permissions and refresh Health Connect, or try another period."
                "Weight"->"Choose another source or save a completed HB-411 reading."
                else->"No readings in this period. Try a longer range."
            }) else {
                val newest=points.last()
                addView(label(number(newest.second)+" "+unit,26f,bold=true))
                add(this,label("Latest · "+dateLabel(newest.first),14f,true))
                if(points.size>1)addView(Trend(points),LinearLayout.LayoutParams(-1,dp(180)))
                add(this,label("Average "+number(points.map{it.second}.average())+" "+unit+" · ${points.size} of $range days",14f,true))
            }
        }
        if(seriesName=="Weight"){
            val comparisons=listOf("Body fat","Muscle","BMI").map{it to series(it,range)}.filter{it.second.isNotEmpty()}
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
        group(Triple("report","Weekly / monthly reports",{open("Reports")}),Triple("check","Habit trends",{launch(HabitsActivity::class.java)}),Triple("goal","Goals & plan",{open("Goals")}))
        caption(content,"Changes compare first and last recorded days. Missing days are excluded. pp = percentage points.")
    }
    private fun unitFor(name:String)=ScaleHistory.units[name]?:when(analyticKeys[name]){
        "manualWeight","weight"->"kg";"bodyFat"->"%";"sleepHours"->"h";"water"->"L";"exerciseMinutes"->"min";"calories"->"kcal";"protein"->"g";else->""
    }
    private inner class Trend(val values:List<Pair<LocalDate,Double>>):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription="Chart: "+values.joinToString { "${it.first}: ${number(it.second)}" } }
        override fun onDraw(canvas:Canvas) {
            if(values.isEmpty())return
            val min=values.minOf{it.second};val max=values.maxOf{it.second};val span=(max-min).coerceAtLeast(0.001)
            val axisSize=12f*resources.displayMetrics.scaledDensity
            paint.textSize=axisSize
            val left=(maxOf(paint.measureText(number(max)),paint.measureText(number(min)))+dp(12)).coerceAtLeast(dp(54).toFloat())
            val right=width-dp(18).toFloat();val top=axisSize+dp(4);val bottom=height-axisSize-dp(12)
            if(right<=left || bottom<=top)return
            paint.color=palette.divider;paint.strokeWidth=1f
            for(i in 0..3){ val y=top+(bottom-top)*i/3;canvas.drawLine(left,y,right,y,paint) }
            val first=values.first().first.toEpochDay();val elapsed=(values.last().first.toEpochDay()-first).coerceAtLeast(1)
            fun x(i:Int)=if(values.size==1)(left+right)/2 else left+(right-left)*(values[i].first.toEpochDay()-first).toFloat()/elapsed.toFloat()
            fun y(i:Int)=if(max==min)(top+bottom)/2 else bottom-(bottom-top)*((values[i].second-min)/span).toFloat()
            paint.color=palette.secondaryText;paint.textSize=axisSize
            canvas.drawText(number(max),0f,top+dp(4),paint)
            if(min!=max)canvas.drawText(number(min),0f,bottom,paint)
            val fmt=DateTimeFormatter.ofPattern("d MMM")
            val firstLabel=values.first().first.format(fmt)
            canvas.drawText(firstLabel,left,bottom+axisSize+dp(3),paint)
            if(values.size>1){val end=values.last().first.format(fmt);if(left+paint.measureText(firstLabel)+dp(6)<right-paint.measureText(end))canvas.drawText(end,right-paint.measureText(end),bottom+axisSize+dp(3),paint)}
            val path=android.graphics.Path()
            path.moveTo(x(0),y(0))
            for(i in 1 until values.size)path.lineTo(x(i),y(i))
            val area=android.graphics.Path(path)
            area.lineTo(x(values.lastIndex),bottom);area.lineTo(x(0),bottom);area.close()
            paint.color=palette.accent;paint.alpha=30
            canvas.drawPath(area,paint)
            paint.color=palette.text;paint.style=Paint.Style.STROKE
            paint.strokeWidth=dp(2).toFloat();paint.strokeJoin=Paint.Join.ROUND
            canvas.drawPath(path,paint)
            paint.style=Paint.Style.FILL
            for(i in values.indices)if(values.size<=14 || i==0 || i==values.lastIndex){
                paint.color=if(i==values.lastIndex)palette.accent else palette.text
                canvas.drawCircle(x(i),y(i),dp(if(i==values.lastIndex)5 else 3).toFloat(),paint)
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
    private fun profileTile(parent:LinearLayout,title:String,subtitle:String,icon:String,onTap:()->Unit){
        val display=when(title){"Goals & plan"->"Goals";"3D body view"->"3D Body";"Body measurements"->"Tape";"Devices & data sync"->"Data Sync";else->title}
        val tile=uiCard(12).apply{
            setPadding(dp(9),dp(9),dp(8),dp(9));minimumHeight=dp(74)
            background=referenceProfileSurface(9)
            addView(referencePanelIcon(icon,if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(186,171,236) else palette.accent,19),
                LinearLayout.LayoutParams(dp(24),dp(24)))
            add(this,uiText(display,14f,bold=true),1)
            val shortSubtitle=when(title){"Body measurements"->"Log measurements";"Devices & data sync"->"Sources & access";"Reports"->"Trend summaries";else->subtitle}
            val tail=row();tail.addView(uiText(shortSubtitle,11f,true),LinearLayout.LayoutParams(0,-2,1f))
            tail.addView(smallIcon("chevron",palette.secondaryText,13),LinearLayout.LayoutParams(dp(14),dp(15)))
            addView(tail)
            isClickable=true;isFocusable=true;contentDescription="$title, $subtitle"
            setOnClickListener{onTap()}
        }
        parent.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(parent.childCount>0)marginStart=dp(5)})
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
        referenceProfileTitle("Goals & Plan","Your targets, progress, and daily plan",7)
        val goalPrefs=getSharedPreferences("fittrack_goals",MODE_PRIVATE)
        val units=mapOf("steps" to "steps","calories" to "kcal","protein" to "g","sleepHours" to "h","water" to "L")
        val domains=listOf(Triple("steps","Steps","shoe"),Triple("protein","Protein","nutrition"),
            Triple("water","Water","water"),Triple("sleepHours","Sleep","moon"),Triple("calories","Energy","nutrition"))
        val now=Demo.today(this@MainActivity)
        val history=ScaleHistory.read(this).filter{it.date?.isAfter(now)==false}
        val current=compareSaved(history,"Weight",null)?.value
        val target=goalPrefs.getFloat("target",0f).toDouble().takeIf{it.isFinite()&&it>0}
        val start=goalPrefs.getFloat("start",0f).toDouble().takeIf{it.isFinite()&&it>0}
        val weightProgress=recordedWeightProgress(start,current,target)
        fun editWeight(){
            valueDialog("Weight target (kg)",target?.toString().orEmpty()){n->
                if(n in 25.0..350.0){
                    goalPrefs.edit().putFloat("target",n.toFloat()).apply{
                        if(current!=null)putFloat("start",current.toFloat()) else remove("start")
                    }.apply()
                    render()
                }else toast("Enter a valid weight")
            }
        }
        referenceProfilePanel(top=15,padding=11){
            setPadding(dp(11),dp(8),dp(11),dp(8))
            val hero=row()
            hero.addView(profileRing(weightProgress?.percent,"Weight\nGoal Progress","reduced"),LinearLayout.LayoutParams(0,dp(160),1.15f))
            profileVRule(hero,145)
            val facts=col().apply{referenceBodyLift(this,y=0)}
            fun fact(icon:String,name:String,value:Double?){
                val r=row().apply{minimumHeight=dp(53)}
                r.addView(referencePanelIcon(icon,if(icon=="flag")palette.accent else palette.text,24),LinearLayout.LayoutParams(dp(42),dp(35)).apply{marginEnd=dp(10)})
                val txt=col().apply{
                    addView(referenceBodyLabel(name,13f,ratio=.98f))
                    add(this,referenceWeightText(value),2)
                }
                r.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
                facts.addView(r)
            }
            fact("measure","Starting Weight",start);profileDivider(facts)
            fact("ring","Current Weight",current);profileDivider(facts)
            fact("flag","Target Weight",target)
            hero.addView(facts,LinearLayout.LayoutParams(0,-2,1f))
            addView(hero);addView(View(this@MainActivity),LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(4)});profileDivider(this)
            val lower=row().apply{setPadding(dp(7),0,0,0)}
            profileFact(lower,"Distance to Target",simpleValue(weightProgress?.remainingKg,"kg",1))
            profileVRule(lower,37)
            val reduce=col().apply{
                addView(uiText(weightProgress?.let{"↓ ${it.percent}%"}?:"—",17f,bold=true))
                add(this,uiText("of original distance",13f,true),1)
            }
            lower.addView(reduce,LinearLayout.LayoutParams(0,-2,1f))
            add(this,lower,6)
            if(weightProgress?.furtherAway==true)add(this,uiText("Current reading is further from the target.",13f,true),4)
            else if(target==null)add(this,uiText("Set a target to calculate progress.",13f,true),4)
            else if(weightProgress==null)add(this,uiText("Starting and current readings are needed.",13f,true),4)
            contentDescription="Weight target"
            isClickable=true;isFocusable=true;setOnClickListener{editWeight()}
        }
        val targetsHead=row().apply{setPadding(dp(7),0,0,0)}
        targetsHead.addView(uiText("Your Daily Targets",18f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
        val editButton=row().apply{background=referenceProfileAction(false);minimumHeight=dp(48);setPadding(dp(10),dp(2),dp(10),dp(2));isClickable=true;isFocusable=true;contentDescription="Set target";setOnClickListener{editWeight()}}
        editButton.addView(smallIcon("edit",palette.text,18),LinearLayout.LayoutParams(dp(25),dp(23)))
        editButton.addView(referenceBodyLabel("Edit Target",14f,bold=true,ratio=.98f,medium=true));targetsHead.addView(editButton)
        add(content,targetsHead,6)
        fun formatTarget(key:String,value:Double?):String {
            if(key=="sleepHours" && value!=null){
                val mins=kotlin.math.round(value*60).toInt()
                return "${mins/60}h ${mins%60}m"
            }
            return simpleValue(value,if(key=="steps")"" else units.getValue(key),if(key=="water")1 else 0)
        }
        fun editTarget(key:String,title:String){
            val currentTarget=data.target(key)
            valueDialog("$title target",currentTarget?.toString().orEmpty()){n->
                if(n>0){data.set("goal_"+key,n.toString());render()}else toast("Target must be positive")
            }
        }
        val visible=domains.take(4)
        visible.chunked(2).forEach{pair->
            val grid=row()
            pair.forEachIndexed{i,(key,title,icon)->
                val value=data.target(key)
                val tile=uiCard(12).apply{
                    setPadding(dp(11),dp(4),dp(11),dp(4));minimumHeight=dp(82)
                    background=referenceProfileSurface(10)
                    val name=row();name.addView(smallIcon(icon,if(key=="protein"||key=="sleepHours")android.graphics.Color.rgb(186,171,236) else palette.accent,20),LinearLayout.LayoutParams(dp(35),dp(23)))
                    name.addView(referenceBodyLabel(title,13f,ratio=.98f,dy=2));addView(name)
                    val r=row().apply{gravity=Gravity.BOTTOM}
                    val textBox=col().apply{
                        addView(referenceBodyLabel(formatTarget(key,value),21f,bold=true,medium=true,ratio=.98f))
                        add(this,uiText(if(value==null)"No target set" else "daily target",13f,true),2)
                    }
                    r.addView(textBox,LinearLayout.LayoutParams(0,-2,1f))
                    r.addView(profileSpark((6 downTo 0).map{daily(now.minusDays(it.toLong()),key)},if(key=="protein"||key=="sleepHours"){
                        if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(186,171,236) else palette.accent
                    }else palette.accent,horizontal=key=="sleepHours"),LinearLayout.LayoutParams(dp(55),dp(29)).apply{marginStart=dp(4)})
                    addView(r)
                    contentDescription="$title, "+formatTarget(key,value)+", edit target";isClickable=true;isFocusable=true
                    setOnClickListener{editTarget(key,title)}
                }
                grid.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(i==1)marginStart=dp(10)})
            }
            add(content,grid,6)
        }
        // Preserve all available target and period information below the reference's four primary targets.
        referenceProfileFooter("Progress detail","Start ${number(start)} kg • Current ${number(current)} kg • Target ${number(target)} kg",top=23){
            referenceProfileFootRow(this,"Original distance",if(start!=null&&target!=null)simpleValue(kotlin.math.abs(start-target),"kg",1) else "—")
            profileDivider(this);referenceProfileFootRow(this,"Remaining",simpleValue(weightProgress?.remainingKg,"kg",1))
            profileDivider(this);referenceProfileFootRow(this,"Distance reduced",weightProgress?.let{"${it.percent}%"}?:"—")
        }
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
        val energyTarget=data.target("calories")
        profilePanel(top=10,padding=9){
            profileInfoRow(this,"nutrition","Energy budget",formatTarget("calories",energyTarget),"Today "+formatTarget("calories",daily(now,"calories")))
            add(this,profileButton("Edit energy target"){editTarget("calories","Energy (kcal)")},3)
        }
        profilePanel(top=8,padding=10){
            addView(uiText("Today's plan",16f,bold=true))
            caption(this,dateLabel(now))
            domains.forEachIndexed{i,(key,title,icon)->
                if(i>0)profileDivider(this)
                val value=daily(now,key)
                val tgt=data.target(key)
                val desc=when{
                    value==null->"No record today"
                    tgt==null->source(now,key)
                    key=="calories"->if(value>tgt)"${simpleValue(value-tgt,"kcal",0)} over" else "${simpleValue(tgt-value,"kcal",0)} remaining"
                    else->"${(value/tgt*100).toInt()}% of target · "+source(now,key)
                }
                profileInfoRow(this,icon,title,formatTarget(key,value),desc)
            }
        }
    }
    private var reportEnd=LocalDate.now()
    private var reportExpanded=false
    private fun reportSeries(name:String,days:Int,end:LocalDate):List<Pair<LocalDate,Double>>{
        if(name in ScaleHistory.units)return scaleDailySeries(ScaleHistory.read(this),name,end,days)
        val key=analyticKeys[name]?:return emptyList()
        return (days-1 downTo 0).mapNotNull{offset->
            val d=end.minusDays(offset.toLong());daily(d,key)?.let{d to it}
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
    private fun reports() {
        referenceProfileTitle("Reports","Your progress over time",6)
        val periodTabs=row().apply{referenceBodyLift(this,y=3);background=referenceProfileSurface(16);setPadding(dp(2),dp(2),dp(2),dp(2))}
        listOf("Weekly","Monthly").forEachIndexed{i,label->val selected=(range==7&&i==0)||(range!=7&&i==1)
            periodTabs.addView(referenceBodyLabel(label,14f,bold=true,ratio=.9f,medium=true).apply{gravity=Gravity.CENTER;minimumHeight=dp(48);isSelected=selected;isClickable=true;isFocusable=true;background=if(selected)referenceProfileAction(true) else null;if(selected)setTextColor(palette.background);setOnClickListener{range=if(i==0)7 else 30;reportEnd=Demo.today(this@MainActivity);render()}},LinearLayout.LayoutParams(0,-2,1f))}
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
        val habits=FitTrackHabits.list(this).filterNot{it.archived}
        val snap=FitTrackHabits.Snapshot(this)
        val summary=FitTrackHabits.summarize(habits.flatMap{habit->(0 until n).map{snap.status(habit,end.minusDays(it.toLong()))}})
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
            profileDivider(this);reportRow(this,"check","Habits","${summary.complete} / ${summary.complete+summary.missed}",summary.percentage?.let{"$it% complete"}?:"No outcomes")
        }
        add(content,profileCompactAction("Export report","export",false){
            if(demoSession)Demo.blocked(this)
            else {
                reportExportEnd=end;reportExportDays=n
                reportExport.launch("FitTrack-$n-days-$end.csv")
            }
        }.apply{background=referenceProfileAction(false);minimumHeight=dp(48);for(i in 0 until childCount){val child=getChildAt(i);if(child is TextView&&referenceCompactBody()){child.textScaleX=1f;child.typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);child.translationY=-dp(2).toFloat()}}},5)
        referenceProfileFooter("Report coverage","Export recorded values; absent days stay unknown."){
            referenceProfileFootRow(this,"Recorded days","${dayCoverage.size} of $n")
            profileDivider(this);referenceProfileFootRow(this,"Range",if(n==7)"Weekly" else "Monthly")
            profileDivider(this);referenceProfileFootRow(this,"Export","Recorded values")
        }
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
        if(weights.isNotEmpty())add(content,uiText("$weightLabel · ${weights.size} recorded days",13f,true),2)
        add(content,profileButton(if(reportExpanded)"Hide daily averages" else "Daily averages"){
            reportExpanded=!reportExpanded;render()
        },7)
        if(reportExpanded)profilePanel(top=5,padding=10){
            addView(uiText("Daily averages",17f,bold=true))
            recorded.entries.forEach{(name,points)->
                profileDivider(this)
                reportRow(this,"analytics",if(name=="Weight")"Weight · HB-411" else name,reportAverage(name,points),"${points.size} of $n days")
            }
            add(this,uiText("Only recorded days are averaged. Choose a weight source in Analytics; when empty, the first available source is shown.",13f,true),5)
        }
        add(content,profileButton("Export data backup"){if(demoSession)Demo.blocked(this) else exportLauncher.launch("FitTrack-backup.json")},7)
    }

    private var insightDays=7
    private fun insights() {
        val period=when(insightDays){1->"Today";7->"This Week";else->"This Month"}
        val titleRow=row().apply{gravity=Gravity.TOP;setPadding(dp(5),dp(3),0,0)}
        val lead=col().apply{
            addView(uiText("Insights",28f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)})
            add(this,uiText("What your data suggests",13f,true),2)
        }
        val stackedHeader=resources.configuration.fontScale>1.15f||resources.configuration.screenWidthDp<345
        if(stackedHeader)titleRow.orientation=LinearLayout.VERTICAL
        titleRow.addView(lead,if(stackedHeader)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
        val stamps=uiCard(10).apply{
            background=referenceProfileSurface(9,footer=true);setPadding(dp(6),dp(3),dp(5),dp(3))
            fun stamp(icon:String,title:String,muted:Boolean){
                val r=row()
                r.addView(smallIcon(icon,palette.accent,13),LinearLayout.LayoutParams(dp(17),dp(18)))
                r.addView(uiText(title,11f,muted,bold=false),LinearLayout.LayoutParams(0,-2,1f))
                addView(r)
            }
            stamp("analytics","From your records",false);profileDivider(this)
            stamp("calendar","Rule-based insights",true)
        }
        // WRAP_CONTENT previously measured this badge at the whole screen width, leaving the title
        // with zero measured width and a viewport-height text layout. Explicit width keeps both visible.
        val stampWidth=if(resources.configuration.screenWidthDp<340)106 else 130
        titleRow.addView(stamps,LinearLayout.LayoutParams(if(stackedHeader)-1 else dp(stampWidth),-2).apply{if(stackedHeader)topMargin=dp(6) else marginStart=dp(6)})
        add(content,titleRow,1)
        val weightName=listOf("Weight","Health Connect weight","Manual weight")[weightSource]
        val points=series(weightName,insightDays)
        val metrics=analyticKeys.filterKeys{it!="Manual weight" && it!="Health Connect weight"}
            .map{(name,key)->Triple(name,key,series(name,insightDays))}.filter{it.third.isNotEmpty()}
        val recordedDays=(points+metrics.flatMap{it.third}).map{it.first}.distinct().size
        val weightLabel=if(weightName=="Weight")"HB-411" else weightName
        val weightChange=if(points.size>1)points.last().second-points.first().second else null
        referenceProfilePanel(top=9,padding=8,start=-1,end=-1){
            val r=row()
            r.addView(smallIcon("trend",android.graphics.Color.rgb(186,171,236),25),LinearLayout.LayoutParams(dp(if(referenceCompactBody())48 else 41),dp(29)))
            r.addView(uiText("$period at a Glance",17f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);referenceBodyLift(this,y=-2);if(referenceCompactBody())textScaleX=.95f;contentDescription="Your insights"})
            addView(r)
            val summary=when{
                weightChange!=null->"Weight "+(if(weightChange>0)"increased" else if(weightChange<0)"decreased" else "was unchanged")+
                    (if(weightChange==0.0)"" else " by "+number(kotlin.math.abs(weightChange),2)+" kg")+" across ${points.size} recorded days. "
                points.size==1->"One weight reading is recorded. "
                else->"No weight readings from the selected source. "
            }+if(recordedDays>0)"$recordedDays of $insightDays days have available outcomes." else "Add records to see patterns."
            add(this,uiText(summary,14f),4)
        }
        referenceProfilePanel(top=9,padding=9,start=-1,end=-1){
            val title=row().apply{referenceBodyLift(this,y=-3)}
            title.addView(uiText("Key Observations",16f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity)},LinearLayout.LayoutParams(0,-2,1f))
            val today=Demo.today(this@MainActivity);val fmt=DateTimeFormatter.ofPattern("MMM d")
            val span=today.minusDays(insightDays-1L).format(fmt)+" – "+today.format(fmt)
            title.addView(uiText(if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)"$span ($recordedDays / $insightDays days)" else "$recordedDays / $insightDays days",12f,true))
            addView(title)
            fun observation(icon:String,title:String,subtitle:String,route:String,metricName:String?=null){
                profileDivider(this)
                val r=row().apply{minimumHeight=dp(48);setPadding(0,dp(4),0,dp(4))}
                r.addView(smallIcon(icon,if(icon=="nutrition"||icon=="moon"){
                    if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(186,171,236) else palette.accent
                }else palette.accent,24),LinearLayout.LayoutParams(dp(35),dp(29)))
                val body=col().apply{
                    addView(referenceBodyLabel(title,13f,bold=true,medium=true,ratio=.98f))
                    add(this,uiText(subtitle,12f,true),1)
                }
                r.addView(body,LinearLayout.LayoutParams(0,-2,1f))
                r.addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(21),dp(24)))
                r.contentDescription=(if(metricName=="Weight")"Weight trend, " else "")+"$title, $subtitle"
                r.isClickable=true;r.isFocusable=true;r.setOnClickListener{
                    if(metricName!=null){metric=metricName;range=if(insightDays==30)30 else 7}
                    open(route)
                }
                addView(r)
            }
            val titleText=when{
                weightChange==null->"Weight trend"
                weightChange>0.0->"Weight trending up"
                weightChange<0.0->"Weight trending down"
                else->"Weight unchanged"
            }
            observation("measure",titleText,when{
                points.size>1->comparison(points,"kg")+" across ${points.size} days · $weightLabel"
                points.size==1->number(points.first().second)+" kg · $weightLabel"
                else->"No recorded weight · $weightLabel"
            },"Analytics","Weight")
            fun metricObservation(key:String,name:String,icon:String,targetTitle:String){
                val rows=metrics.firstOrNull{it.second==key}?.third.orEmpty()
                val avg=rows.takeIf{it.isNotEmpty()}?.map{it.second}?.average()
                val target=data.target(key)
                val detail=if(avg==null)"No recorded days" else reportAverage(name,rows)+" · "+if(target!=null)
                    "${rows.count{it.second>=target}}/${rows.size} at target" else "${rows.size} recorded days"
                observation(icon,targetTitle,detail,when(key){"protein"->"Nutrition";"sleepHours"->"Sleep";else->"Analytics"},if(key=="steps")"Steps" else null)
            }
            metricObservation("steps","Steps","shoe","Activity & steps")
            metricObservation("protein","Protein intake","nutrition","Protein progress")
            metricObservation("sleepHours","Sleep","moon","Sleep consistency")
        }
        val pair=row().apply{gravity=Gravity.TOP}
        val suggestions=uiCard(12).apply{
            background=referenceProfileSurface(10);minimumHeight=dp(141);setPadding(dp(10),dp(if(referenceCompactBody())5 else 7),dp(10),dp(8))
            val r=row();r.addView(referencePanelIcon("lightbulb",palette.accent,19),LinearLayout.LayoutParams(dp(25),dp(if(referenceCompactBody())25 else 28)))
            r.addView(referenceBodyLabel("Suggestions",15f,bold=true,ratio=.98f,medium=true));addView(r)
            val keys=listOf(Triple("steps","steps",0),Triple("protein","g",0),Triple("sleepHours","h",1))
            keys.forEach{(key,unit,digits)->
                val target=data.target(key)
                val label=when(key){"steps"->"Steps";"protein"->"Protein";else->"Sleep"}
                val suggestion=if(target==null)"Set $label target in Goals." else when(key){
                    "steps"->"Keep daily steps around "+simpleValue(target,unit,digits)+" to meet your target."
                    "protein"->"Aim for "+simpleValue(target,unit,digits)+" protein daily."
                    else->"Keep a consistent sleep schedule (target "+simpleValue(target,unit,digits)+")."
                }
                add(this,uiText("• $suggestion",13f,true),if(referenceCompactBody())4 else 5)
            }
            isClickable=true;isFocusable=true;setOnClickListener{open("Goals")}
        }
        val uncertainty=uiCard(12).apply{
            background=referenceProfileSurface(10);minimumHeight=dp(141);setPadding(dp(10),dp(if(referenceCompactBody())5 else 7),dp(10),dp(8))
            val r=row();r.addView(smallIcon("info",palette.accent,19),LinearLayout.LayoutParams(dp(25),dp(if(referenceCompactBody())25 else 28)))
            r.addView(referenceBodyLabel("Uncertainty",15f,bold=true,ratio=.98f,medium=true));addView(r)
            listOf("Based on $recordedDays of $insightDays recorded days.","Short-term changes can vary (day to day).","Not a prediction or guarantee of future results.").forEach{text->add(this,uiText("• $text",13f,true),if(referenceCompactBody())4 else 5)}
        }
        pair.addView(suggestions,LinearLayout.LayoutParams(0,-1,1f))
        pair.addView(uncertainty,LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=dp(7)})
        add(content,pair,7)
        referenceProfileFooter("Evidence","Only recorded trends; missing values remain unknown.",top=18){
            referenceProfileFootRow(this,"Evidence","Recorded data")
            profileDivider(this);referenceProfileFootRow(this,"Coverage","$recordedDays of $insightDays days")
            profileDivider(this);referenceProfileFootRow(this,"Uncertainty","Unknowns retained")
        }
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
        tabs(listOf("Today","Weekly","Monthly"),listOf(1,7,30).indexOf(insightDays)){insightDays=listOf(1,7,30)[it];render()}
        add(content,profileButton("Review habits"){launch(HabitsActivity::class.java)},7)
        add(content,profileButton("Adjust goals"){open("Goals")},7)
        // Other recorded metrics remain reachable without cluttering the approved primary observations.
        if(metrics.any{it.second !in listOf("steps","protein","sleepHours")})profilePanel(top=8,padding=10){
            addView(uiText("Recorded patterns",16f,bold=true))
            metrics.filter{it.second !in listOf("steps","protein","sleepHours")}.forEach{(name,key,rows)->
                profileDivider(this)
                profileInfoRow(this,"analytics",name,reportAverage(name,rows),"${rows.size} of $insightDays days")
            }
        }
    }

    private fun reminders() {
        val heading=uiText("Reminders",30f,bold=true).apply{typeface=FitTrackUi.editorial(this@MainActivity);textScaleX=1.05f}
        content.addView(heading,LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(10);topMargin=dp(10)})
        content.addView(uiText("Stay consistent with timely nudges",14f).apply{setTextColor(palette.text);typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)},LinearLayout.LayoutParams(-1,-2).apply{marginStart=dp(10);topMargin=dp(1)})
        val sample=Demo.enabled(this)
        val stack=resources.configuration.fontScale>1.20f||resources.configuration.screenWidthDp<350
        val names=listOf("Water","Workout","Weigh-in","Habit check","Meal logging","Sleep log")
        val icons=listOf("water","shoe","measure","check_box","bowl","moon_star")
        val descriptions=if(sample)listOf("Drink 2.0 L daily","Move 30–45 min","Log weight","Complete daily habit","Log a meal","Start wind-down") else listOf("Review hydration","Record activity","Log weight","Complete daily habits","Log a meal","Record sleep duration")
        val sampleLabels=listOf("Water","Workout","Weigh-in","Habit","Meal","Sleep")
        val configured=names.count{data.get("reminder_"+it).isNotBlank()}
        val allowed=(android.os.Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED) &&
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager).areNotificationsEnabled()
        fun clock(t:String)=runCatching{java.time.LocalTime.parse(t).format(DateTimeFormatter.ofPattern("h:mm a",Locale.getDefault()))}.getOrDefault(t)
        fun permission(){
            if(sample){Demo.blocked(this);return}
            if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),20)
            }else if(!allowed){
                startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))
            }else toast("Notifications are allowed")
        }
        fun editTime(name:String){
            if(sample){Demo.blocked(this);return}
            val parts=data.get("reminder_"+name).split(":")
            val dialog=android.app.TimePickerDialog(this,{_,h,m->
                if(ReminderReceiver.schedule(this,name,h,m)){
                    data.set("reminder_"+name,"%02d:%02d".format(Locale.US,h,m));render()
                }else toast("Enable notifications in Settings and retry")
            },parts.firstOrNull()?.toIntOrNull()?:8,parts.getOrNull(1)?.toIntOrNull()?:0,false)
            dialog.setTitle(name);dialog.show();FitScreen.tint(this,dialog)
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
        names.forEachIndexed{i,name->
            val time=data.get("reminder_"+name)
            val enabled=time.isNotBlank()
            referenceProfilePanel(top=if(i==0)15 else 9,padding=7,start=3,end=3){
                val line=row().apply{minimumHeight=dp(55)}
                val iconTint=when(i){0->palette.accent;3,5->if(FitTrackTheme.isDark(this@MainActivity))0xffc2b0f2.toInt() else palette.accent;else->palette.text}
                val icon=if(i==2)S24MeasureGlyph(this@MainActivity,"scale",iconTint) else referencePanelIcon(icons[i],iconTint,30)
                line.addView(icon,LinearLayout.LayoutParams(dp(55),dp(40)))
                val words=col().apply{
                    addView(uiText(if(sample)sampleLabels[i] else name,17f,bold=true).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL);if(sample)contentDescription=name})
                    add(this,uiText(descriptions[i],13f).apply{typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL);if(FitTrackTheme.isDark(this@MainActivity))setTextColor(0xffd9dde4.toInt())},3)
                }
                line.addView(words,LinearLayout.LayoutParams(0,-2,if(stack)1f else 1.35f))
                if(!stack)profileVRule(line,42)
                val controls=if(stack)row().apply{gravity=Gravity.END or Gravity.CENTER_VERTICAL;setPadding(dp(5),0,0,0)} else line
                val previewClock=if(sample&&!enabled&&name=="Meal logging")"12:30 PM" else null
                val clockBox=uiText(if(enabled)clock(time) else previewClock?:"Not scheduled",if(enabled||previewClock!=null)19f else 13f,muted=!enabled&&previewClock==null,bold=false).apply{gravity=Gravity.CENTER;typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL)}
                controls.addView(clockBox,if(stack)LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(12)} else LinearLayout.LayoutParams(0,-2,1.15f))
                val toggle=Switch(this@MainActivity).apply{
                    isChecked=enabled;minHeight=dp(48);minWidth=dp(48)
                    contentDescription=if(enabled)"Disable $name" else "Enable $name"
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
                        if(sample)Demo.blocked(this@MainActivity)
                        else if(enabled){ReminderReceiver.cancel(this@MainActivity,name);data.set("reminder_"+name,"");render()}
                        else editTime(name)
                    }
                }
                controls.addView(toggle,LinearLayout.LayoutParams(dp(49),-2))
                line.isClickable=true;line.isFocusable=true;line.setOnClickListener{editTime(name)}
                addView(line)
                if(stack){addView(controls);controls.isClickable=true;controls.isFocusable=true;controls.setOnClickListener{editTime(name)}}
            }
        }
        val addReminder=row().apply{
            gravity=Gravity.CENTER;minimumHeight=dp(43);background=referenceProfileAction(false);isClickable=true;isFocusable=true;contentDescription="+  Add reminder"
            addView(smallIcon("plus",if(FitTrackTheme.isDark(this@MainActivity))0xffc2b0f2.toInt() else palette.accent,25),LinearLayout.LayoutParams(dp(28),dp(28)).apply{marginEnd=dp(9)})
            addView(uiText("Add reminder",14f).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)})
            setOnClickListener{
            val unused=names.filter{data.get("reminder_"+it).isBlank()}+listOf("Habit reminders")
            AlertDialog.Builder(this@MainActivity).setTitle("Add reminder").setItems(unused.toTypedArray()){_,which->
                if(unused[which]=="Habit reminders")launch(HabitsActivity::class.java) else editTime(unused[which])
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this@MainActivity,it)}
        }
        }
        content.addView(addReminder,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(17);marginStart=dp(3);marginEnd=dp(3)})
        profileSecondarySpace()
        add(content,uiText("$configured of ${names.size} active · Delivery may vary with battery settings.",13f,true),5)
        // Habit reminders remain accessible in Add reminder and the habit screens.
        add(content,uiText("Tap a row to adjust its time.",13f,true),4)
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
    private fun sync() {
        referenceProfileTitle("Data Sync Center",if(demoSession)"Demo • Manage Data Sources & Sync" else "Manage Data Sources & Sync",2)
        val availability=runCatching{JSONObject(syncPrefs.getString("availability","{}"))}.getOrDefault(JSONObject())
        val states=availability.keys().asSequence().map{it to availability.optString(it)}.toList()
        val successful=states.count{it.second=="ok"}
        val noRecords=states.count{it.second=="no records"}
        val failed=states.size-successful-noRecords
        val last=syncPrefs.getLong("last_sync",0L)
        val attempt=syncPrefs.getLong("last_attempt",0L)
        val cache=daysJson()
        val today=Demo.today(this@MainActivity)
        val recentDays=cache.keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}
            .filter{!it.isAfter(today)&&!it.isBefore(today.minusDays(29))}.sortedDescending().toList()
        fun clock(ms:Long)=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM · h:mm a"))
        fun latest(key:String):LocalDate?=recentDays.firstOrNull{cache.optJSONObject(it.toString())?.optDouble(key)?.let{n->n.isFinite()&&n>=0}==true}
        fun latestHealthWriter(key:String):Pair<LocalDate,String>?{
            return recentDays.firstNotNullOfOrNull{date->
                val record=cache.optJSONObject(date.toString())?:return@firstNotNullOfOrNull null
                val raw=record.optString(key+"Source").trim()
                if(raw.isBlank()||!record.optDouble(key).let{it.isFinite()&&it>=0})null else date to raw
            }
        }
        val scale=ScaleHistory.read(this).firstOrNull()
        val scaleStamp=scale?.let{displayScaleTimestamp(it.timestamp)}
        val recentNutrition=recentDays.firstOrNull{importedMeals(it).isNotEmpty()}
        // The approved demo shows three simulated active source categories and one intentionally inactive source. None are actual device connections.
        val observedDemo=3
        fun permissions(){
            if(demoSession){Demo.blocked(this);return}
            if(HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE)permissionLauncher.launch(FitTrackSync.permissions)
            else toast("Health Connect unavailable")
        }
        fun referenceSyncFact(parent:LinearLayout,label:String,value:String){
            val col=col().apply{
                if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f&&label!="Last Sync")setPadding(dp(8),0,0,0)
                addView(uiText(label,11f,true));add(this,uiText(value,13f,bold=true),2)
            }
            parent.addView(col,LinearLayout.LayoutParams(0,-2,when(label){"Last Sync"->1.07f;"Next Auto Sync"->1.22f;else->.86f}))
        }
        referenceProfilePanel(top=3,padding=6,start=-6,end=21){
            val top=row()
            top.addView(referencePanelIcon("layers",palette.accent,26),LinearLayout.LayoutParams(dp(43),dp(31)))
            val words=col().apply{
                addView(referenceBodyLabel("Sync Overview",15f,bold=true,ratio=1.04f,medium=true,dy=-2).apply{if(demoSession)contentDescription="Sample data · Demo session · no live sync"})
                add(this,uiText(if(demoSession)"$observedDemo of 4 sample sources" else if(states.isNotEmpty())"$successful of ${states.size} read results with records" else "No read results yet",13f,true),1)
            }
            top.addView(words,LinearLayout.LayoutParams(0,-2,1f))
            top.addView(uiText(if(demoSession)"Demo" else if(busy)"Reading" else "Read only",14f,bold=true).apply{
                background=FitTrackUi.round(this@MainActivity,palette.elevated,11,palette.divider);setPadding(dp(8),dp(5),dp(8),dp(5))
            })
            addView(top);addView(View(this@MainActivity),LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(2)});profileDivider(this)
            val facts=row().apply{gravity=Gravity.TOP;if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)setPadding(dp(11),0,0,0)}
            referenceSyncFact(facts,"Last Sync",if(demoSession)"Today, 7:42 AM" else if(last>0)clock(last) else "—")
            profileVRule(facts,29)
            referenceSyncFact(facts,"Next Auto Sync",if(demoSession)"Today, 12:00 PM" else "On app use")
            profileVRule(facts,34)
            referenceSyncFact(facts,"Status",when{demoSession->"Demo ready";busy->"Reading";failed>0->"Review";last>0->"Read";else->"Not synced"})
            add(this,facts,4)
            if(!demoSession&&attempt>last)add(this,uiText("Last attempt · "+clock(attempt),13f,true),4)
            if(!demoSession)add(this,uiText(data.get("sync_status","Not synced"),13f,true),4)
        }
        referenceProfilePanel(top=6,padding=5,start=-6,end=21){
            val header=row()
            header.addView(uiText(if(demoSession)"Sample Sources" else "Data sources",15f,bold=true).apply{setPadding(dp(6),0,0,0)},LinearLayout.LayoutParams(0,-2,1f))
            header.addView(referenceBodyLabel("Source Priority  ⓘ",13f,true,ratio=.9f,dy=-2).apply{
                gravity=Gravity.CENTER;minimumHeight=dp(36);setPadding(dp(5),0,dp(5),0)
                background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,10)
                isClickable=true;isFocusable=true
                setOnClickListener{
                    AlertDialog.Builder(this@MainActivity).setTitle("Source priority")
                        .setMessage("Steps follow Health Connect's system priority. Nutrition uses one selected writer per day. Scale readings remain saved locally and are not merged with Health Connect weight.")
                        .setPositiveButton("Close",null).show().also{FitScreen.tint(this@MainActivity,it)}
                }
            },LinearLayout.LayoutParams(-2,-2))
            addView(header)
            fun sourceTile(icon:String,title:String,detail:String,badge:String,onTap:()->Unit){
                val tile=uiCard(10).apply{setPadding(dp(9),0,dp(8),0);background=referenceProfileSurface(9)}
                val r=row().apply{minimumHeight=dp(48)}
                val iconColor=if(icon=="nutrition"||icon=="moon"||icon=="heart")android.graphics.Color.rgb(186,171,236) else palette.accent
                r.addView(if(icon=="heart")object:View(this@MainActivity){private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;strokeWidth=dp(2).toFloat();strokeJoin=Paint.Join.ROUND;color=iconColor};override fun onDraw(c:Canvas){val d=minOf(width,height,dp(24)).toFloat();c.save();c.translate((width-d)/2,(height-d)/2);val w=d;val h=d;val path=android.graphics.Path().apply{moveTo(w*.5f,h*.77f);cubicTo(w*.12f,h*.52f,w*.02f,h*.29f,w*.21f,h*.17f);cubicTo(w*.35f,h*.08f,w*.46f,h*.19f,w*.5f,h*.29f);cubicTo(w*.54f,h*.19f,w*.65f,h*.08f,w*.79f,h*.17f);cubicTo(w*.98f,h*.29f,w*.88f,h*.52f,w*.5f,h*.77f);close()};c.drawPath(path,p);c.restore()}} else smallIcon(icon,iconColor,23),LinearLayout.LayoutParams(dp(43),dp(28)))
                val words=col().apply{
                    referenceBodyLift(this,y=0)
                    addView(referenceBodyLabel(title,10.8f,bold=true,ratio=.98f,medium=true))
                    add(this,uiText(detail,9.3f,true).apply{if(FitTrackTheme.isDark(this@MainActivity))setTextColor(android.graphics.Color.rgb(194,199,209))},0)
                }
                r.addView(words,LinearLayout.LayoutParams(0,-2,1f))
                val fixedDemoBadge=demoSession&&resources.configuration.fontScale<=1.0f&&resources.configuration.screenWidthDp>=390
                val badgeText=uiText(badge,12f,bold=true).apply{
                    background=referenceProfileAction(false,11)
                    setPadding(dp(if(fixedDemoBadge)3 else 7),dp(3),dp(if(fixedDemoBadge)3 else 7),dp(3));gravity=Gravity.CENTER;minWidth=dp(58)
                }
                r.addView(badgeText,LinearLayout.LayoutParams(if(fixedDemoBadge)dp(72) else -2,-2))
                r.addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(22),dp(24)))
                tile.addView(r);tile.isClickable=true;tile.isFocusable=true;tile.contentDescription=if(title=="Nutrition (Food Log)")"Nutrition, $detail" else "$title, $detail";tile.setOnClickListener{onTap()}
                add(this,tile,3)
            }
            val stepDay=latest("steps")
            val stepSource=if(demoSession)"Sample • Last read: 7:41 AM" else latestHealthWriter("steps")?.second?.split(',')?.map{writerName(it.trim(),true)}?.distinct()?.joinToString(", ")?:availability.optString("steps","No cached records")
            sourceTile("shoe","Activity & Steps",stepSource+(if(demoSession)"" else stepDay?.let{" · "+it.format(DateTimeFormatter.ofPattern("d MMM"))}?:""),
                if(demoSession)"Primary" else "System"){permissions()}
            val nutritionStatus=if(demoSession)"Sample • Last read: 7:35 AM" else NutritionImport.statusLabel(availability.optString("nutrition"))
            sourceTile("nutrition","Nutrition (Food Log)",nutritionStatus+(if(demoSession)"" else recentNutrition?.let{" · "+it.format(DateTimeFormatter.ofPattern("d MMM"))}?:""),
                if(demoSession)"Secondary" else "Writer"){open("Nutrition")}
            sourceTile("measure","Physical Scale",if(demoSession)"Sample • Last read: 6:58 AM" else scaleStamp?.let{"Saved · "+it}?:"No saved readings",
                if(demoSession)"Tertiary" else if(scale!=null)"Saved" else "No record"){open("Measure")}
            val sleepDate=latest("sleepHours")
            val sleepSource=if(demoSession)"Sample data" else latestHealthWriter("sleepHours")?.second?.split(',')?.map{writerName(it.trim(),true)}?.distinct()?.joinToString(", ")?:availability.optString("sleep","No cached records")
            if(demoSession)sourceTile("heart","Heart Rate (Optional)","Sample • Not connected","Off"){Demo.blocked(this@MainActivity)}
            else sourceTile("moon","Sleep",sleepSource+(sleepDate?.let{" · "+it.format(DateTimeFormatter.ofPattern("d MMM"))}?:""),"Read only"){open("Sleep")}
        }
        val pair=row()
        val nutritionCount=if(demoSession)recentDays.flatMap{importedMeals(it)}.map{it.optString("source")}.filter{it.isNotBlank()}.distinct().size
            else syncPrefs.getStringSet("nutrition_origins",emptySet()).orEmpty().size
        val nutrition=uiCard(12).apply{
            setPadding(dp(9),dp(4),dp(9),dp(4));background=referenceProfileSurface(9)
            val r=row();r.addView(referencePanelIcon("apple",android.graphics.Color.rgb(186,171,236),23),LinearLayout.LayoutParams(dp(30),dp(20)))
            r.addView(referenceBodyLabel("Nutrition Sources",13f,true,ratio=.98f,dy=-3),LinearLayout.LayoutParams(0,-2,1f));addView(r)
            add(this,uiText(if(demoSession)"2 sample writers" else "$nutritionCount writers",14f,bold=true).apply{if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)setPadding(dp(30),0,0,0)},1)
            add(this,uiText("Food logs, meal tracking",11f,true).apply{if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)setPadding(dp(30),0,0,0)},2);isClickable=true;isFocusable=true;setOnClickListener{nutritionSources()}
        }
        val scaleCard=uiCard(12).apply{
            setPadding(dp(9),dp(4),dp(9),dp(4));background=referenceProfileSurface(9)
            val r=row();r.addView(smallIcon("measure",palette.accent,23),LinearLayout.LayoutParams(dp(if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)38 else 27),dp(20)))
            r.addView(referenceBodyLabel("Scale Status",13f,true,ratio=.98f,dy=-3),LinearLayout.LayoutParams(0,-2,1f));addView(r)
            add(this,uiText(if(demoSession)"Sample connected" else if(scale==null)"No reading" else "Saved reading",14f,bold=true).apply{if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)setPadding(dp(38),0,0,0)},1)
            add(this,uiText(if(demoSession)"Last read: 6:58 AM" else scaleStamp?.let{if(it.contains(" · "))it.substringAfterLast(" · ") else it}?:"No saved reading",11f,true).apply{if(resources.configuration.screenWidthDp>=360&&resources.configuration.fontScale<=1.15f)setPadding(dp(38),0,0,0)},1)
            isClickable=true;isFocusable=true;setOnClickListener{open("Measure")}
        }
        pair.addView(nutrition,LinearLayout.LayoutParams(0,-1,.96f))
        pair.addView(scaleCard,LinearLayout.LayoutParams(0,-1,1.04f).apply{marginStart=dp(5)})
        content.addView(pair,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6);marginStart=dp(-5);marginEnd=dp(21)})
        content.addView(profileCompactAction("Sync Now","sync",true){if(demoSession)Demo.blocked(this) else refresh()}.apply{contentDescription="Refresh records";background=referenceProfileAction(true);for(i in 0 until childCount){val child=getChildAt(i);if(child is TextView&&referenceCompactBody()){child.textScaleX=.84f;child.typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)}}},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(11);marginStart=dp(-5);marginEnd=dp(22)})
        referenceProfilePanel(top=8,padding=0,start=-6,end=21){
            referenceProfileMenu(this,"pulse","Advanced Diagnostics","Check sync permissions and scale details"){
                startActivity(Intent(this@MainActivity,BluetoothScanActivity::class.java).putExtra("section","advanced"))
            }
        }
        content.addView(uiText(if(demoSession)"Demo: simulated sources, timestamps and priorities only. No live sync." else "Read-only sync · Last verified results, not live connection status.",12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(9);marginStart=dp(4);marginEnd=dp(20)})
        referenceProfileFooter("Source detail","Status and last read only when evidence exists.",top=23){
            referenceProfileFootRow(this,"Health Connect","Permission + origin")
            profileDivider(this);referenceProfileFootRow(this,"Nutrition","Writer selection")
            profileDivider(this);referenceProfileFootRow(this,"Scale","Last saved reading")
        }
        if(!demoSession){
            content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
            add(content,profileButton("Review permissions"){permissions()},7)
            if(states.isNotEmpty())profilePanel(top=7,padding=10){
                addView(uiText("Read results",16f,bold=true))
                states.forEach{(key,state)->
                    profileDivider(this)
                    val value=when(state){"ok"->"Recorded";"no records"->"No records";"permission missing"->"Permission missing";else->"Read issue"}
                    profileInfoRow(this,if(state=="ok")"check" else "sync",key.replaceFirstChar{it.uppercase()},value,if(state.startsWith("read failed"))"Refresh or review permissions" else "")
                }
            }
            val observed=listOf("steps" to "Steps","sleepHours" to "Sleep","exerciseMinutes" to "Exercise","weight" to "Weight","bodyFat" to "Body fat","water" to "Water")
                .mapNotNull{(key,title)->latestHealthWriter(key)?.let{Triple(title,it.first,it.second)}}
            if(observed.isNotEmpty())profilePanel(top=7,padding=10){
                addView(uiText("Recorded Health Connect sources",16f,bold=true))
                observed.forEach{(title,date,raw)->
                    profileDivider(this)
                    add(this,uiText("$title · "+raw.split(',').map{writerName(it.trim(),true)}.distinct().joinToString(", "),15f,bold=true),6)
                    add(this,uiText(date.format(DateTimeFormatter.ofPattern("d MMM yyyy")),13f,true),2)
                }
                add(this,uiText("Latest cached day for each metric; not live connection status.",13f,true),5)
            }
            add(content,uiText("Steps use Health Connect system priority. Choose a food writer in Nutrition sources or a weight series in Analytics.",13f,true),6)
            add(content,profileButton("Nutrition sources"){nutritionSources()},7)
        }
    }
    private fun refresh() {
        if(demoSession){Demo.blocked(this);return}
        if(busy)return
        if(HealthConnectClient.getSdkStatus(this)!=HealthConnectClient.SDK_AVAILABLE){data.set("sync_status","Health Connect unavailable");render();return}
        busy=true;data.set("sync_status","Reading Health Connect…");render()
        lifecycleScope.launch {
            val status=try { FitTrackSync.refresh(this@MainActivity,30) } catch(e:Exception) { "Sync failed: "+(e.message ?: "Unknown error") }
            busy=false;data.set("sync_status",status);if(!screen.startsWith("Log "))render()
        }
    }
    private fun editDisplayName() {
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val dialog=android.app.Dialog(this)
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
        actions.addView(profileButton("Cancel"){dialog.dismiss()}.apply{background=referenceProfileAction(false);minimumHeight=dp(44)},LinearLayout.LayoutParams(0,-2,1f))
        val save=profileButton("Save profile",true){
            val age=ageInput.text.toString().trim().toIntOrNull()
            val height=heightInput.text.toString().trim().toIntOrNull()
            val hasExisting=p.contains("age")||p.contains("height")||p.contains("sex")
            val needsEstimate=hasExisting||ageInput.text.isNotBlank()||heightInput.text.isNotBlank()||selectedSex!=-1
            if(needsEstimate){
                if(age==null||age !in 1..120){ageInput.error="Enter age from 1 to 120 years";ageInput.requestFocus();return@profileButton}
                if(height==null||height !in 80..250){heightInput.error="Enter height from 80 to 250 cm";heightInput.requestFocus();return@profileButton}
                if(selectedSex==-1){toast("Select sex used for estimates");return@profileButton}
                p.edit().putInt("age",age).putInt("height",height).putInt("sex",selectedSex).apply()
            }
            data.set("name",nameInput.text.toString().trim())
            dialog.dismiss();render()
        }
        save.contentDescription="Save profile";save.text="Save";save.background=if(FitTrackTheme.isDark(this))android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xff98dcfc.toInt(),0xff86d3f9.toInt())).apply{cornerRadius=dp(12).toFloat();setStroke(dp(1),0xffa2dff8.toInt())},null) else referenceProfileAction(true);save.minimumHeight=dp(44)
        actions.addView(save,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(8)})
        add(panel,actions,4);dialog.setContentView(panel)
        dialog.setCancelable(true);dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply{
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);setDimAmount(if(canDim)0f else .35f)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            attributes=attributes.apply{y=dp(if(resources.configuration.screenHeightDp>=720)125 else 12);windowAnimations=0}
        }
        dialog.show()
        if(canDim){
            dialog.setOnDismissListener{behind?.foreground=oldScrollForeground;behindHeader?.foreground=oldHeaderForeground}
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
        val name=data.get("name").ifBlank{"Your profile"}
        val age=p.getInt("age",0).takeIf{it>0};val height=p.getInt("height",0).takeIf{it>0}
        val sex=when(p.getInt("sex",-1)){0->"Male";1->"Female";else->null}
        referenceProfilePanel(top=6,padding=12,start=-4,end=-4){
            if(referenceCompactBody())setPadding(dp(12),dp(14),dp(12),dp(14))
            val identity=row().apply{setPadding(dp(5),0,dp(5),0)}
            val avatar=FrameLayout(this@MainActivity).apply{
                background=android.graphics.drawable.GradientDrawable().apply{shape=android.graphics.drawable.GradientDrawable.OVAL;colors=if(FitTrackTheme.isDark(this@MainActivity))intArrayOf(android.graphics.Color.rgb(41,56,76),android.graphics.Color.rgb(13,21,30)) else intArrayOf(palette.elevated,palette.surface);setStroke(dp(3),palette.accent)};clipToOutline=true
                val picture=java.io.File(filesDir,"profile_avatar.jpg")
                val bitmap=if(!demoSession&&picture.isFile)android.graphics.BitmapFactory.decodeFile(picture.absolutePath) else null
                if(bitmap!=null)addView(ImageView(this@MainActivity).apply{setImageBitmap(bitmap);scaleType=ImageView.ScaleType.CENTER_CROP},FrameLayout.LayoutParams(-1,-1))
                else if(data.get("name").isNotBlank()){
                    val initials=if(demoSession&&name=="FitTrack User")"FT" else name.split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
                    addView(uiText(initials,30f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
                }else addView(FitTrackUi.icon(this@MainActivity,"profile",palette.secondaryText),FrameLayout.LayoutParams(dp(43),dp(43),Gravity.CENTER))
                isClickable=true;isFocusable=true;contentDescription="Change profile photo"
                setOnClickListener{if(demoSession)Demo.blocked(this@MainActivity) else avatarPicker.launch("image/*")}
            }
            identity.addView(avatar,LinearLayout.LayoutParams(dp(78),dp(78)).apply{marginEnd=dp(16)})
            val textBox=col().apply{
                addView(referenceBodyLabel(name,19f,bold=true))
                add(this,referenceBodyLabel(if(demoSession)"Demo Profile" else "Private local profile",13f,true),2)
                val edit=row().apply{
                    background=referenceProfileAction(false,10);minimumHeight=dp(48)
                    setPadding(dp(9),0,dp(7),0);isClickable=true;isFocusable=true;setOnClickListener{editDisplayName()}
                }
                edit.addView(smallIcon("edit",android.graphics.Color.rgb(186,171,236),19),LinearLayout.LayoutParams(dp(27),dp(29)))
                edit.addView(referenceBodyLabel("Edit profile",14f,bold=true,ratio=.98f,medium=true),LinearLayout.LayoutParams(0,-2,1f))
                edit.addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(21),dp(24)))
                add(this,edit,5)
            }
            identity.addView(textBox,LinearLayout.LayoutParams(0,-2,1f));addView(identity)
        }
        referenceProfilePanel(top=6,padding=7,start=-4,end=-4){
            val top=row().apply{if(referenceCompactBody())setPadding(dp(7),0,0,0)}
            if(referenceCompactBody())setPadding(dp(7),dp(2),dp(7),dp(5))
            top.addView(referenceBodyLabel("Physical Details",14f,bold=true,ratio=.98f,medium=true))
            top.addView(uiText("  (scale estimation)",12f,true),LinearLayout.LayoutParams(0,-2,1f))
            top.addView(smallIcon("info",palette.secondaryText,17),LinearLayout.LayoutParams(dp(24),dp(22)))
            addView(top)
            val facts=uiCard(10).apply{background=referenceProfileSurface(10);setPadding(dp(8),dp(4),dp(8),dp(4))}
            val values=if(resources.configuration.fontScale>1.15f||resources.configuration.screenWidthDp<360)col() else row()
            val stackedFacts=values.orientation==LinearLayout.VERTICAL
            fun physicalFact(label:String,value:String?,unit:String,icon:String){
                val box=col();val labelRow=row();labelRow.addView(smallIcon(icon,if(icon=="profile")palette.text else android.graphics.Color.rgb(186,171,236),17),LinearLayout.LayoutParams(dp(25),dp(23)));labelRow.addView(referenceBodyLabel(label,13f,ratio=.98f,dx=4));box.addView(labelRow)
                val valueRow=row().apply{gravity=Gravity.BOTTOM};valueRow.addView(uiText(value?:"—",20f,bold=true));if(value!=null&&unit.isNotBlank())valueRow.addView(uiText(" "+unit,13f).apply{setPadding(0,0,0,dp(2))});box.addView(valueRow);box.contentDescription="$label, "+(value?:"not recorded")+" "+unit;values.addView(box,if(stackedFacts)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f))
            }
            physicalFact("Age",age?.toString(),"years","profile");if(stackedFacts)profileDivider(values) else profileVRule(values,35)
            physicalFact("Height",height?.toString(),"cm","tape");if(stackedFacts)profileDivider(values) else profileVRule(values,35)
            physicalFact("Sex",sex,"","profile")
            facts.addView(values)
            facts.isClickable=true;facts.isFocusable=true;facts.setOnClickListener{editDisplayName()}
            add(this,facts,if(referenceCompactBody())1 else 4)
        }
        val now=Demo.today(this@MainActivity)
        val snap=FitTrackHabits.Snapshot(this)
        val statuses=FitTrackHabits.list(this).filter{!it.archived}.flatMap{habit->(0..29).map{offset->snap.status(habit,now.minusDays(offset.toLong()))}}
        val completed=statuses.count{it==FitTrackHabits.Status.COMPLETE}
        val observed=completed+statuses.count{it==FitTrackHabits.Status.MISSED}
        val pct=if(observed>0)(100.0*completed/observed).toInt() else null
        referenceProfilePanel(top=6,padding=7,start=-4,end=-4){
            val hero=row().apply{setPadding(dp(6),0,dp(2),0);gravity=Gravity.CENTER_VERTICAL}
            hero.addView(profileRing(pct,"","Progress",false),LinearLayout.LayoutParams(dp(90),dp(83)))
            hero.addView(View(this@MainActivity),LinearLayout.LayoutParams(dp(8),1));profileVRule(hero,73);hero.addView(View(this@MainActivity),LinearLayout.LayoutParams(dp(5),1))
            val body=col().apply{
                referenceBodyLift(this,y=0)
                val title=row()
                title.addView(smallIcon("goal",palette.accent,21),LinearLayout.LayoutParams(dp(24),dp(if(referenceCompactBody())22 else 29)))
                title.addView(referenceBodyLabel("My Goal",14f,bold=true,ratio=.98f,medium=true),LinearLayout.LayoutParams(0,-2,1f))
                title.addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(19),dp(22)))
                addView(title)
                add(this,referenceBodyLabel("Improve daily consistency",15f,bold=true,ratio=.98f,medium=true),2)
                add(this,uiText(if(observed>0)"$completed of $observed observed habit days" else "Awaiting recorded habit outcomes",12f,true),2)
                val segments=row().apply{contentDescription="30-day observed habit consistency, "+(pct?.let{"$it percent"}?:"unrecorded");importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES}
                for(i in 0..4){val segment=FrameLayout(this@MainActivity).apply{background=FitTrackUi.round(this@MainActivity,palette.divider,4)};val fill=View(this@MainActivity).apply{background=FitTrackUi.round(this@MainActivity,if(i==2)android.graphics.Color.rgb(186,171,236) else palette.accent,4)};segment.addView(fill,FrameLayout.LayoutParams(0,-1,Gravity.START));val ratio=((pct?:0)/20f-i).coerceIn(0f,1f);segment.addOnLayoutChangeListener{v,_,_,_,_,_,_,_,_->val w=(v.width*ratio).toInt();if(fill.layoutParams.width!=w)fill.layoutParams=fill.layoutParams.apply{width=w}};segments.addView(segment,LinearLayout.LayoutParams(0,dp(9),1f).apply{if(i>0)marginStart=dp(2)})};add(this,segments,4)
            }
            hero.addView(body,LinearLayout.LayoutParams(0,-2,1f));addView(hero)
            isClickable=true;isFocusable=true;setOnClickListener{open("Goals")}
        }
        fun grid(items:List<Triple<String,String,Pair<String,()->Unit>>>){
            val columns=if(resources.configuration.screenWidthDp<390||resources.configuration.fontScale>1.15f)2 else 3
            items.chunked(columns).forEach{entries->
                val tiles=row().apply{gravity=Gravity.TOP}
                entries.forEach{(icon,title,pair)->profileTile(tiles,title,pair.first,icon,pair.second)}
                repeat(columns-entries.size){tiles.addView(View(this),LinearLayout.LayoutParams(0,1,1f))}
                content.addView(tiles,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5);if(resources.configuration.fontScale<=1.15f&&resources.configuration.screenWidthDp>=360){marginStart=-dp(4)-1;marginEnd=-dp(4)-2}})
            }
        }
        grid(listOf(
            Triple("flag","Goals & plan","Set & track goals" to {open("Goals")}),
            Triple("cube","3D body view","Visualize shape" to {launch(BodyModelActivity::class.java)}),
            Triple("tape_roll","Body measurements","Log circumferences" to {launch(BodyMeasurementsActivity::class.java)}),
            Triple("cloud_upload","Devices & data sync","Sources & permissions" to {open("Data sync")}),
            Triple("analytics","Reports","Trends & summaries" to {open("Reports")}),
            Triple("settings","Settings","Privacy & more" to {open("Settings")})
        ))
        referenceProfileFooter("Physical details","Edit age, height and scale estimation profile here.",top=12){
            referenceProfileFootRow(this,"Scale estimation","Physical details")
            profileDivider(this);referenceProfileFootRow(this,"History","Retained locally")
            profileDivider(this)
            referenceProfileFootRow(this,"Edit","My Profile  ›"){editDisplayName()}.also{}
        }
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
        grid(listOf(
            Triple("bell","Reminders","Local daily alerts" to {open("Reminders")}),
            Triple("export","Data export & backup","Private local records" to {if(demoSession)Demo.blocked(this) else exportLauncher.launch("FitTrack-backup.json");Unit})
        ))
        // Preserve latest scale metrics/progress through this secondary block without overcrowding the reference's upper screen.
        val history=ScaleHistory.read(this).filter{it.date?.isAfter(now)==false}
        profilePanel(top=8,padding=10){
            addView(uiText("Latest saved metrics",17f,bold=true))
            val values=row()
            listOf("Weight","Body fat","BMI").forEach{key->
                val reading=history.firstOrNull{it.metrics.containsKey(key)}
                profileFact(values,key,simpleValue(reading?.metrics?.get(key),ScaleHistory.units[key].orEmpty(),1))
            }
            add(this,values,5)
            val dates=listOf("Weight","Body fat","BMI").mapNotNull{key->history.firstOrNull{it.metrics.containsKey(key)}?.timestamp?.take(10)}.distinct()
            if(dates.isNotEmpty())add(this,uiText(if(dates.size==1)"Saved body metrics · "+dates.first() else "Saved body metrics · mixed dates; open Trends for timestamps",13f,true),3)
            profileDivider(this)
            val recent=history.filter{it.date?.let{d->d>=now.minusDays(29)&&d<=now}==true && it.metrics["Weight"]!=null}
            val change=if(recent.size>=2)recent.first().metrics.getValue("Weight")-recent.last().metrics.getValue("Weight") else null
            profileInfoRow(this,"analytics","My progress",change?.let{String.format(Locale.US,"%+.1f kg",it)}?:"—","30 days · ${recent.mapNotNull{it.date}.distinct().size} recorded weight days")
            add(this,profileButton("30 days"){range=30;metric="Weight";open("Analytics")},4)
        }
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
        referenceProfilePanel(top=6,padding=6,start=7,end=6){
            val title=row().apply{referenceBodyLift(this,y=0)}
            title.addView(smallIcon("calendar",palette.text,19),LinearLayout.LayoutParams(dp(37),dp(24)))
            title.addView(referenceBodyLabel("Time, Date & Units",14f,bold=true,ratio=.98f,medium=true),LinearLayout.LayoutParams(0,-2,1f))
            title.addView(smallIcon("chevron",palette.secondaryText,17),LinearLayout.LayoutParams(dp(20),dp(24)));addView(title)
            profileDivider(this)
            val facts=row().apply{if(referenceCompactBody()){setPadding(dp(9),0,dp(7),0);referenceBodyLift(this,y=-3)}}
            fun settingFact(label:String,value:String){val box=col();box.addView(uiText(label,12f,true));add(box,uiText(value,15f,bold=true),1);facts.addView(box,LinearLayout.LayoutParams(0,-2,1f))}
            settingFact("Time Format","AM/PM");profileVRule(facts,28)
            settingFact("Date Format",Demo.today(this@MainActivity).format(DateTimeFormatter.ofPattern("MMM d, yyyy")));profileVRule(facts,28)
            settingFact("Units",if(data.get("weight_display")=="lb")"Pounds" else "Metric")
            add(this,facts,2)
            isClickable=true;isFocusable=true;setOnClickListener{weightUnits()}
        }
        fun simpleRow(icon:String,title:String,subtitle:String,onTap:()->Unit){
            referenceProfilePanel(top=4,padding=0,start=7,end=6){referenceProfileMenu(this,icon,title,subtitle,onTap)}
        }
        simpleRow("accessibility","Accessibility","System text size, motion and contrast"){
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        referenceProfilePanel(top=4,padding=0,start=7,end=6){referenceProfileMenu(this,"bell","Notifications","Reminders and local alerts"){open("Reminders")};getChildAt(0).contentDescription="Reminders, Configure local notifications"}
        simpleRow("shield","Privacy","Health Connect permissions and access"){open("Data sync")}
        referenceProfilePanel(top=6,padding=6,start=7,end=6){
            val title=row().apply{referenceBodyLift(this,y=0)}
            title.addView(smallIcon("database",palette.text,21),LinearLayout.LayoutParams(dp(39),dp(28)))
            title.addView(referenceBodyLabel("Data Management",14f,bold=true,ratio=.98f,medium=true),LinearLayout.LayoutParams(0,-2,1f));addView(title)
            val tiles=row().apply{referenceBodyLift(this,y=0)}
            fun actionTile(title:String,subtitle:String,icon:String,action:()->Unit){
                val tile=uiCard(11).apply{
                    setPadding(dp(7),dp(6),dp(7),dp(6));background=referenceProfileAction(false,9)
                    val r=row()
                    r.addView(smallIcon(icon,if(FitTrackTheme.isDark(this@MainActivity))android.graphics.Color.rgb(186,171,236) else palette.accent,23),LinearLayout.LayoutParams(dp(28),dp(30)))
                    val txt=col().apply{
                        val display=if(title.startsWith("Restore"))"Restore Data" else "Export Data"
                        val hint=if(title.startsWith("Restore"))"Merge missing records" else "Private JSON backup"
                        addView(referenceBodyLabel(display,13f,bold=true,ratio=.98f,medium=true));add(this,uiText(hint,11f,true),2)
                    }
                    r.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
                    r.addView(smallIcon("chevron",palette.secondaryText,13),LinearLayout.LayoutParams(dp(17),dp(19)))
                    addView(r);contentDescription="$title, $subtitle";isClickable=true;isFocusable=true;setOnClickListener{action()}
                }
                tiles.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(tiles.childCount>0)marginStart=dp(5)})
            }
            actionTile("Export local data","Private JSON backup","export"){if(demoSession)Demo.blocked(this@MainActivity) else exportLauncher.launch("FitTrack-backup.json")}
            actionTile("Restore scale & manual entries","Merge missing records only","sync"){if(demoSession)Demo.blocked(this@MainActivity) else restorePicker.launch(arrayOf("application/json","text/plain"))}
            add(this,tiles,5)
            add(this,uiText("Export supported records. Restore merges missing records only.",12f,true),4)
        }
        referenceProfilePanel(top=7,padding=3,start=7,end=6){referenceProfileMenu(this,"pulse","Diagnostics","App health, logs & troubleshooting"){
            startActivity(Intent(this@MainActivity,BluetoothScanActivity::class.java).putExtra("section","advanced"))
        };getChildAt(0).contentDescription="Advanced scale diagnostics, App health, logs & troubleshooting"}
        referenceProfileFooter("Privacy & data","Show exact supported export and restore options.",top=25){
            referenceProfileFootRow(this,"Storage","On device")
            profileDivider(this);referenceProfileFootRow(this,"Export","Supported records")
            profileDivider(this);referenceProfileFootRow(this,"Sync permissions","Review access  ›"){open("Data sync")}
        }
        content.addView(View(this),LinearLayout.LayoutParams(-1,dp(8)))
        simpleRow("measure","Scale history import / export","Preserve existing readings"){
            startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","history"))
        }
        simpleRow("goal","Goals & plan","Daily targets"){open("Goals")}
        simpleRow("check","Habit settings","Manage habits"){launch(HabitsActivity::class.java)}
        profilePanel(top=7,padding=10){
            addView(uiText("Saved weight display",16f,bold=true))
            add(this,profileButton(if(data.get("weight_display")=="lb")"Pounds" else "Kilograms"){weightUnits()},5)
            add(this,uiText("Measure cards only. Goals, charts and stored weights use kilograms.",13f,true),4)
            add(this,uiText("Motion follows Android's system animator settings.",13f,true),4)
        }
        add(content,uiText("Stored on this phone. Export files include personal data. Keep them private. Health Connect access is read-only.",13f,true),5)
    }
    private fun quickAdd() {
        chooseDay()
        val logs=data.logs().filter{it.date==day.toString()}.sortedByDescending{it.timestamp}
        heading("Manual entries")
        add(content,uiText("Saved only on this phone. Filter by date; imported data is not edited here.",14f,true),4)
        if(logs.isEmpty())card{addView(uiText("No manual entries recorded for this day.",15f,true))}
        logs.forEach{log->card{
            addView(label(log.title,18f,bold=true))
            add(this,uiText(describe(log),15f,true),4);link(this,"Remove"){confirmDelete(log)}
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
    private fun logDialog(kind:String){mealPhoto=null;open("Log "+forms.getValue(kind))}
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
        val message=buildString{
            if(cached!=null)append(source(d,key)+": "+unit(cached)+"\n")
            manual.forEach{append(it.title+" · "+unit(it.values.getValue(key))+" · "+(localLogRecordedTime(it)?.let{r->s24ShortDate(r.first,r.second)}?:"")+"\n")}
            if(manual.isEmpty()&&cached==null)append("No recorded value.")
        }
        AlertDialog.Builder(this).setTitle(dateLabel(d)).setMessage(message)
            .setPositiveButton("Done",null)
            .apply{if(manual.isNotEmpty())setNeutralButton("Edit manual entries"){_,_->day=d;open("Manual entries")}}
            .show().also{FitScreen.tint(this,it)}
    }
    private fun s24Amount(v:Double)=number(v,if(v%1.0==0.0)0 else 2)
    private fun s24WaterAmount(v:Double)=(if(demoSession)number(v,if(kotlin.math.abs(v*10-kotlin.math.round(v*10))<1e-7)1 else 2) else s24Amount(v))+" L"
    private fun s24Minutes(v:Double)=s24Amount(v)+" min"
    private fun s24SleepAmount(v:Double):String{val m=Math.round(v*60);return if(demoSession)String.format(Locale.US,"%dh %02dm",m/60,m%60) else "${m/60}h ${m%60}m"}
    private fun s24SaveDialog(kind:String){
        val water=kind=="water"
        val name=if(water)null else field("Name","Workout",false)
        val amount=field(if(water)"Water (L)" else "Duration (minutes)","")
        val box=col().apply{setPadding(dp(18),dp(12),dp(18),dp(8));name?.let{addView(it)};add(this,amount,8)}
        val dialog=AlertDialog.Builder(this).setTitle(if(water)"Log Water" else "Log Workout")
            .setView(box).setNegativeButton("Cancel",null).setPositiveButton("Save entry",null).show()
        FitScreen.tint(this,dialog)
        dialog.getButton(-1).setOnClickListener{
            val n=amount.text.toString().replace(',','.').toDoubleOrNull()
            if(n==null||!n.isFinite()||n<=0||(!water&&n>1440)){amount.error="Enter a valid positive value";return@setOnClickListener}
            if(name!=null&&name.text.isBlank()){name.error="Enter a name";return@setOnClickListener}
            data.saveLog(kind,name?.text?.toString()?.trim()?:"Water",mapOf((if(water)"water" else "exerciseMinutes") to n),day)
            dialog.dismiss();render();toast("Saved on this phone")
        }
    }
    private fun s24Water(){
        val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f
        s24PageTitle("Water","Daily hydration",size=if(compact)29f else 27f)
        if(compact)((content.getChildAt(content.childCount-1) as? LinearLayout)?.getChildAt(1) as? LinearLayout)?.setPadding(dp(8),0,0,0)
        val current=s24Daily(day,"water")
        val goal=data.target("water")
        val hero=s24Card(9,13).apply{
            setPadding(s24Span(64),dp(5),s24Span(44),dp(if(compact)6 else 8))
            val top=row()
            val amount=col()
            val titleRow=row()
            titleRow.addView(smallIcon("water",palette.accent,25),LinearLayout.LayoutParams(dp(25),dp(25)).apply{marginEnd=dp(5)})
            titleRow.addView(s24Text("Today's Intake",15f).apply{if(compact)setPadding(dp(3),0,0,0)})
            amount.addView(titleRow)
            val v=row().apply{gravity=Gravity.BOTTOM}
            v.addView(s24Text(current?.let{number(it.amount,if(kotlin.math.abs(it.amount*10-kotlin.math.round(it.amount*10))<1e-8)1 else 2)}?:"—",if(compact)42f else 40f,bold=true))
            v.addView(s24Text(goal?.let{" / "+number(it,if(kotlin.math.abs(it*10-kotlin.math.round(it*10))<1e-8)1 else 2)+" L"}?:" L",if(compact)28f else 23f,true).apply{setPadding(dp(2),0,0,dp(3))})
            amount.addView(v)
            v.contentDescription=(current?.writer?:"No recorded intake")+" · "+(current?.let{s24WaterAmount(it.amount)}?:"No recorded value")
            top.addView(amount,LinearLayout.LayoutParams(0,-2,1f))
            top.addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(58)).apply{marginEnd=dp(10)})
            top.addView(col().apply{
                gravity=Gravity.CENTER
                addView(s24Text(if(current!=null&&goal!=null)"${Math.round(current.amount/goal*100)}%" else "—",if(compact)21f else 23f,bold=true).apply{gravity=Gravity.CENTER})
                addView(s24Text("of goal",12f,true).apply{gravity=Gravity.CENTER})
            },LinearLayout.LayoutParams(dp(if(compact)67 else 74),-2))
            addView(top)
            val progress=row()
            repeat(4){i->progress.addView(View(this@MainActivity).apply{
                background=if(FitTrackTheme.isDark(this@MainActivity))if(current!=null&&goal!=null&&current.amount/goal*4>=i+1-1e-9)s24Surface(8,0xff9edff5.toInt(),0xff8cd3ef.toInt(),0xff99ddf1.toInt()) else s24Surface(8,0xff373c42.toInt(),0xff30343a.toInt(),0xff383d44.toInt()) else FitTrackUi.round(this@MainActivity,if(current!=null&&goal!=null&&current.amount/goal*4>=i+1-1e-9)palette.accent else palette.divider,8)
            },LinearLayout.LayoutParams(0,dp(15),1f).apply{if(i>0)marginStart=dp(4)})}
            add(this,progress,7)
            contentDescription="Log custom water amount";isClickable=true;isFocusable=true;setOnClickListener{s24SaveDialog("water")}
        }
        s24Place(content,hero,topPx=if(compact)16 else 22,insetPx=7,minPx=316)
        s24Place(content,s24Card(8,12).apply{
            setPadding(dp(12),dp(8),dp(12),dp(8))
            val title=row()
            title.addView(s24Text("Quick Add",14f,bold=true).apply{setPadding(dp(4),0,0,0)},LinearLayout.LayoutParams(0,-2,1f))
            title.addView(s24Text("Add water to today's total",12f,true))
            addView(title)
            val quick=row()
            listOf(250,500,750).forEachIndexed{i,ml->
                val button=s24Card(5,12).apply{
                    background=s24Surface(13,0xff14191f.toInt(),0xff0e1218.toInt(),0xff333b46.toInt())
                    gravity=Gravity.CENTER;minimumHeight=dp(51)
                    addView(S24MeasureGlyph(this@MainActivity,"bottle",palette.accent),LinearLayout.LayoutParams(dp(24),dp(24)))
                    addView(s24Text("+$ml mL",15f,bold=true).apply{gravity=Gravity.CENTER});contentDescription="+$ml mL"
                    isClickable=true;isFocusable=true;setOnClickListener{
                        data.saveLog("water","Water",mapOf("water" to ml/1000.0),day);render();toast("Saved on this phone")
                    }
                }
                quick.addView(button,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(6)})
            }
            add(this,quick,5)
        },topPx=22,insetPx=7,minPx=254)
        val today=data.logs().filter{it.kind=="water"&&it.date==day.toString()}
        s24Place(content,s24Card(5,12).apply{
            setPadding(dp(14),dp(5),dp(13),dp(5))
            val log=today.firstOrNull()
            val entry=row().apply{minimumHeight=dp(33)}
            entry.addView(S24MeasureGlyph(this@MainActivity,"bottle",palette.accent),LinearLayout.LayoutParams(dp(27),dp(27)).apply{marginEnd=dp(7)})
            entry.addView(col().apply{
                addView(s24Text("Current Entry",12f,true))
                addView(s24Text(log?.let{"+"+s24Amount(it.values.getValue("water")*1000)+" mL"}?:"No manual entry saved",16f,bold=true))
            },LinearLayout.LayoutParams(0,-2,1f))
            if(log!=null){
                entry.addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(22)).apply{marginEnd=dp(8)})
                entry.addView(s24Text(localLogRecordedTime(log)?.let{if(demoSession&&it.first==MeasureReferenceFixture.activityDate)"Today, "+it.second?.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US)).orEmpty() else s24ShortDate(it.first,it.second)}?:"Manual",13f,true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(s24Span(322),-2))
                entry.contentDescription="Current Entry · "+s24Amount(log.values.getValue("water")*1000)+" mL";entry.isClickable=true;entry.isFocusable=true
                entry.setOnClickListener{s24DailyDetails(day,"water",::s24WaterAmount)}
            }
            addView(entry)
        },topPx=16,insetPx=7,minPx=118)
        s24Place(content,s24Card(6,12).apply{
            setPadding(dp(10),dp(6),dp(10),dp(6))
            s24Section(this,"Water Log","Edit","Edit water history"){open("Manual entries")}
            val records=s24DailyHistory("water")
            if(records.isEmpty())addView(s24Text("No saved water records",12f,true))
            records.take(5).forEachIndexed{i,r->s24RecordRow(this,"water",if(demoSession)s24ReferenceDay(r.date) else s24ShortDate(r.date)+" · "+r.writer,s24WaterAmount(r.amount),tile=true,highlight=i==0,rowPx=78){s24DailyDetails(r.date,"water",::s24WaterAmount)}}
        },topPx=20,insetPx=7,minPx=430)
        s24Place(content,s24Card(8,12,solid=true).apply{
            setPadding(dp(9),dp(8),dp(9),dp(2))
            addView(s24FooterText("Today’s entries",15f,bold=true).apply{contentDescription="Today's Entries"})
            if(today.isNotEmpty())addView(s24FooterText("${today.size} manual logs · "+s24WaterAmount(today.sumOf{it.values["water"]?:0.0})+" total",12f,true))
            if(today.isEmpty())addView(s24Text("No manual water entries",12f,true))
            if(today.isNotEmpty())addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,s24Span(2)).apply{topMargin=s24Span(13)})
            (if(demoSession)today.asReversed() else today).forEachIndexed{i,log->
                if(i>0)s24Line(this)
                s24RecordRow(this,"water",localLogRecordedTime(log)?.second?.format(DateTimeFormatter.ofPattern("hh:mm a",Locale.US))?:"Manual",s24Amount(log.values.getValue("water")*1000)+" mL",plain=true,rowPx=78){s24DailyDetails(day,"water",::s24WaterAmount)}
            }
        },topPx=18,insetPx=-13)
    }
    private fun s24Workout(){
        val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f
        s24PageTitle("Workout","Activity log",size=if(compact)30f else 27f)
        if(compact)((content.getChildAt(content.childCount-1) as? LinearLayout)?.getChildAt(1) as? LinearLayout)?.setPadding(dp(11),0,0,0)
        val current=s24Daily(day,"exerciseMinutes")
        s24Place(content,s24Card(7,13).apply{
            setPadding(s24Span(50),dp(7),s24Span(28),dp(7))
            val title=row().apply{
                addView(S24MeasureGlyph(this@MainActivity,"dumbbell",s24Violet),LinearLayout.LayoutParams(dp(29),dp(23)).apply{marginEnd=dp(if(compact)12 else 6)})
                addView(s24Text("Today's Workout",15f,muted=!compact))
            }
            val r=row()
            val amount=s24Text(current?.let{s24Minutes(it.amount)}?:"—",37f,bold=true).apply{
                fontFeatureSettings="'lnum' 1"
                val label=text.toString()
                if(label.endsWith(" min"))text=android.text.SpannableString(label).apply{
                    setSpan(android.text.style.TypefaceSpan(FitTrackUi.editorial(this@MainActivity)),label.length-3,label.length,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if(compact)r.addView(col().apply{addView(title);addView(amount)},LinearLayout.LayoutParams(0,-2,1f))
            else{addView(title);r.addView(amount,LinearLayout.LayoutParams(0,-2,1f))}
            r.addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(if(compact)60 else 40)).apply{marginEnd=dp(12)});r.addView(col().apply{gravity=Gravity.CENTER;addView(s24Text(if(demoSession&&current?.count!=null)"${current.count} session"+if(current.count==1)"" else "s" else current?.count?.toString()?:"—",if(demoSession)13f else 18f,bold=!compact||!demoSession).apply{gravity=Gravity.CENTER});addView(s24Text(if(demoSession)"today" else "Sessions",13f,!compact).apply{gravity=Gravity.CENTER})},LinearLayout.LayoutParams(dp(72),-2))
            addView(r);r.contentDescription=current?.writer?:"No recorded activity"
        },topPx=if(compact)13 else 22,insetPx=7,minPx=232)
        s24Place(content,s24Card(7,12).apply{
            setPadding(dp(10),dp(7),dp(10),dp(7))
            s24Section(this,"Weekly Recorded Minutes")
            val days=(6 downTo 0).map{day.minusDays(it.toLong())}.map{d->d to s24Daily(d,"exerciseMinutes",preferManual=!demoSession||data.logs().any{it.kind=="exercise"&&it.date==d.toString()&&!MeasureReferenceFixture.isSeedLog(it)})?.amount}
            val chart=S24ActivityBars(this@MainActivity,days,palette,false,day){d->toast(dateLabel(d)+": "+(days.first{it.first==d}.second?.let(::s24Minutes)?:"No record"))}
            addView(chart,LinearLayout.LayoutParams(-1,s24Span(290)).apply{marginStart=-s24Span(15);marginEnd=-s24Span(6)})
        },topPx=18,insetPx=7,minPx=370)
        s24Place(content,s24Action("Log Workout",icon="workout",chevron=true){s24SaveDialog("exercise")}.apply{
            setPadding(dp(20),dp(6),dp(7),dp(6))
            val iconLayout=(getChildAt(0) as? LinearLayout)?.getChildAt(0)?.layoutParams as? LinearLayout.LayoutParams
            iconLayout?.marginEnd=dp(14)
        },topPx=22,insetPx=7,minPx=106)
        s24Place(content,s24Card(7,12).apply{
            setPadding(dp(10),dp(7),dp(10),dp(7))
            s24Section(this,"Workout History","Edit","Edit workout history"){open("Manual entries")}
            val records=s24DailyHistory("exerciseMinutes").filter{!demoSession||it.count!=null}
            if(records.isEmpty())addView(s24Text("No saved workouts",12f,true))
            records.take(4).forEachIndexed{i,r->s24RecordRow(this,"workout",if(demoSession)s24ReferenceDay(r.date) else s24ShortDate(r.date)+" · "+r.writer,s24Minutes(r.amount),tile=true,highlight=i==0,rowPx=80){s24DailyDetails(r.date,"exerciseMinutes",::s24Minutes)}}
        },topPx=24,insetPx=7,minPx=410)
        s24Place(content,s24Card(8,12,solid=true).apply{
            setPadding(dp(9),dp(8),dp(9),dp(2))
            addView(s24FooterText("Session details",15f,bold=true))
            val log=data.logs().firstOrNull{it.kind=="exercise"}
            if(log==null)addView(s24Text("No manual workout saved",12f,true))
            else {
                addView(s24FooterText(log.title+" · "+(log.values["exerciseMinutes"]?.let(::s24Minutes)?:"—")+" · Manual entry",12f,true))
                addView(View(this@MainActivity).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(-1,s24Span(2)).apply{topMargin=s24Span(10)})
                s24RecordRow(this,"workout","Latest session",log.title,plain=true,rowPx=80){s24DailyDetails(LocalDate.parse(log.date),"exerciseMinutes",::s24Minutes)}
                s24Line(this);s24RecordRow(this,"clock","Duration",log.values["exerciseMinutes"]?.let(::s24Minutes)?:"—",plain=true,rowPx=80)
                s24Line(this);s24RecordRow(this,"workout","Source","Manual",plain=true,rowPx=80)
            }
        },topPx=24,insetPx=-13,minPx=324)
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
        val dateLabel=s24Text(chosenDate.format(DateTimeFormatter.ofPattern(if(demoSession)"EEE, MMM d, yyyy" else "EEE, d MMM yyyy",Locale.US)),15f)
        val timeLabel=s24Text(chosenTime.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US)),15f)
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
            android.app.DatePickerDialog(this,{_,y,m,d->chosenDate=LocalDate.of(y,m+1,d);dateLabel.text=chosenDate.format(DateTimeFormatter.ofPattern(if(demoSession)"EEE, MMM d, yyyy" else "EEE, d MMM yyyy",Locale.US))},chosenDate.year,chosenDate.monthValue-1,chosenDate.dayOfMonth).apply{datePicker.maxDate=Demo.maxPickerDate(this@MainActivity);show()}
        }
        pickerRow("Time",timeLabel,"clock"){
            android.app.TimePickerDialog(this,{_,h,m->chosenTime=java.time.LocalTime.of(h,m);timeLabel.text=chosenTime.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US))},chosenTime.hour,chosenTime.minute,false).show()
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
                if(manual.isNotEmpty())AlertDialog.Builder(this@MainActivity).setTitle("Weight History").setItems(manual.asReversed().map{s24ShortDate(it.date,it.time)+" · "+s24ReferenceValue("Manual weight",it.value)}.toTypedArray()){_,_->}.setPositiveButton("Done",null).show().also{FitScreen.tint(this@MainActivity,it)}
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
                val date=if(demoSession)s24ReferenceDay(p.date,true)+", "+p.time?.format(DateTimeFormatter.ofPattern("h:mm a",Locale.US)).orEmpty() else s24ShortDate(p.date,p.time)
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
                    setOnClickListener{AlertDialog.Builder(this@MainActivity).setTitle("Manual weight").setMessage(p.dateText+" · "+value).setPositiveButton("Done",null).show().also{FitScreen.tint(this@MainActivity,it)}}
                }
                addView(item)
            }
        },top=10)
    }
    private fun entry(kind:String) {
        when(kind){"water"->{s24Water();return};"exercise"->{s24Workout();return};"weight"->{s24ManualWeight();return};"sleep"->s24PageTitle("Log Sleep",dateLabel(day))}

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
        val records=data.logs().filter{it.kind==kind}
            .sortedWith(compareByDescending<LocalLog>{it.date}.thenByDescending{it.timestamp}).mapNotNull{log->
            val whenRecorded=localLogRecordedTime(log)?.let{formatMeasurementDate(it.first,it.second)}?:return@mapNotNull null
            whenRecorded+" · "+log.title to describe(log)
        }
        entryHistoryList("Saved records",records,"No manual records saved.")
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
    private fun entryHistoryList(title:String,records:List<Pair<String,String>>,empty:String,subtitle:String?=null){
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
                panel.addView(line)
            }
            if(count<records.size)add(panel,action(if(count==5)"Show full history" else "Show more records"){
                count=if(count==5)30 else count+30;populate()
            },5)
            if(count>5)add(panel,action("Collapse history"){count=5;populate()},5)
        }
        populate()
    }
    private fun confirmDelete(log:LocalLog) { AlertDialog.Builder(this).setTitle("Remove "+log.title+"?").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->data.removeLog(log.id);if(log.kind=="food")runCatching{photoFile(log.id).delete()};render()}.show().also{FitScreen.tint(this,it)} }
    private fun backup():JSONObject {
        val result=JSONObject().put("schema",1)
        listOf("hb411_history","hb411_profile","fittrack_body_measurements","fittrack_goals","fittrack_appearance","fittrack_local_v3","fittrack_sync","fittrack_habits").forEach { name -> result.put(name,JSONObject(getSharedPreferences(name,MODE_PRIVATE).all)) }
        return result
    }
}
