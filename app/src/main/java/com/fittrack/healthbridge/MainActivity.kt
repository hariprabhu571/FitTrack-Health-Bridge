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
    private val reportExport=registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        if(demoSession)return@registerForActivityResult
        if(uri!=null)runCatching{
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{writer->
                writer.write("Date,Metric,Value,Unit\n")
                (ScaleHistory.units.keys+analyticKeys.keys).forEach{name->series(name,if(range==7)7 else 30).forEach{(d,v)->writer.write("$d,$name,$v,${unitFor(name)}\n")}}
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
        day=savedInstanceState?.getString("day")?.let{LocalDate.parse(it)}?:LocalDate.now()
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
        typeface=Typeface.create(if(bold)"sans-serif-medium" else "sans-serif",Typeface.NORMAL)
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
        if(page.startsWith("Log ")){day=LocalDate.now();mealPhoto=null}
        if(page=="Nutrition" || page=="Manual entries")day=LocalDate.now()
        if(page==screen){render();return}
        open(page,page in FitTrackBottomNav.tabDestinations)
    }
    private fun showQuickActions(){
        FitTrackQuickActions.show(this){action->navigateDestination(FitTrackBottomNav.quickDestination(action))}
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
        val root=col().apply { setBackgroundColor(palette.background) }
        root.setOnApplyWindowInsetsListener { v,i ->
            if(android.os.Build.VERSION.SDK_INT>=30) { val bars=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()); v.setPadding(bars.left,bars.top,bars.right,bars.bottom) }
            else { v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom) }
            i
        }
        if(android.os.Build.VERSION.SDK_INT>=30) window.setDecorFitsSystemWindows(false)
        val header=row().apply { setPadding(dp(14),dp(4),dp(14),dp(4));minimumHeight=dp(54) }
        if(screen=="Home") {
            val logo=FrameLayout(this).apply{
                background=FitTrackUi.round(this@MainActivity,palette.elevated,20,palette.divider)
                addView(FitTrackUi.icon(this@MainActivity,"pulse",palette.accent),FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
            }
            header.addView(logo,LinearLayout.LayoutParams(dp(40),dp(40)).apply{marginEnd=dp(10)})
            header.addView(uiText("FitTrack AI",22f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            header.addView(FitTrackUi.iconButton(this,"bell","Reminders"){open("Reminders")},LinearLayout.LayoutParams(dp(48),dp(48)))
        } else {
            header.addView(FitTrackUi.iconButton(this,"back","Back"){if(back.isNotEmpty()){screen=back.removeLast();render(true)}else open("Home",true)},LinearLayout.LayoutParams(dp(48),dp(48)))
            header.addView(uiText(if(screen=="Profile")"Profile" else screen,22f,bold=true).apply{gravity=Gravity.CENTER;typeface=Typeface.create("serif",Typeface.NORMAL)},LinearLayout.LayoutParams(0,-2,1f))
            if(screen=="Profile") header.addView(FitTrackUi.iconButton(this,"settings","Settings"){open("Settings")},LinearLayout.LayoutParams(dp(48),dp(48)))
            else header.addView(View(this),LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        add(root,header)
        val scroll=ScrollView(this).apply { isFillViewport=true;isVerticalScrollBarEnabled=false;clipToPadding=false }
        content=col().apply { setPadding(dp(14),0,dp(14),dp(16)) }
        scroll.addView(content);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val navHost=col().apply{setPadding(dp(10),dp(3),dp(10),dp(7));clipChildren=false;clipToPadding=false}
        val selected=when(screen){
            "Trends & History"->"Measure"
            "Analytics"->"Timeline"
            "Nutrition","Sleep","Log Meal","Log Water","Log Workout","Log Sleep","Manual entries"->"Home"
            "Goals","Reports","Insights","Data sync","Settings","Reminders"->"Profile"
            "Log Manual weight"->"Measure"
            else->screen
        }
        navHost.addView(FitTrackBottomNav.create(this,selected){page->navigateDestination(page)})
        add(root,navHost)
        setContentView(root)
        when(screen) {
            "Home" -> home()
            "Measure" -> measure()
            "Trends & History" -> measurementTrends()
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
        background=FitTrackUi.round(this@MainActivity,palette.surface,radius,palette.divider)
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
    /** Presentation-only home cards; no new values are written or inferred. */
    private fun home() {
        val today=LocalDate.now()
        val stacked=resources.configuration.run { screenWidthDp<360 || fontScale>1.15f }
        val habits=FitTrackHabits.todayItems(this)
        val allHabits=FitTrackHabits.list(this).filterNot{it.archived}
        val habitById=allHabits.associateBy{it.id}
        val snapshot=FitTrackHabits.Snapshot(this)
        val done=habits.count{it.status==FitTrackHabits.Status.COMPLETE}
        val eligible=habits.count{it.status in setOf(FitTrackHabits.Status.COMPLETE,FitTrackHabits.Status.MISSED,FitTrackHabits.Status.PENDING)}
        val score=if(eligible>0) (100.0*done/eligible).toInt().coerceIn(0,100) else null
        // Match the actual dashboard score definition for each recorded day. Unknown days stay blank.
        val weekly=(6L downTo 0L).map{offset->
            val date=today.minusDays(offset)
            val states=allHabits.map{snapshot.status(it,date,today)}
                .filter{it in setOf(FitTrackHabits.Status.COMPLETE,FitTrackHabits.Status.MISSED,FitTrackHabits.Status.PENDING)}
            date to if(states.isEmpty())null else 100*states.count{it==FitTrackHabits.Status.COMPLETE}/states.size
        }
        add(content,uiText("Today",36f,bold=true).apply{typeface=Typeface.create("serif",Typeface.NORMAL)},4)
        add(content,uiText(dateLabel(today),14f,true),4)

        val hero=uiCard(20).apply {
            orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(8),dp(10),dp(8))
        }
        val ringFrame=FrameLayout(this).apply{
            addView(FitTrackUi.Ring(this@MainActivity,score),FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER;setPadding(dp(8),0,dp(8),0)
                addView(uiText("Daily\nconsistency",12f,true,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
                addView(uiText(score?.let{"$it%"}?:"—",32f,bold=true).apply{
                    gravity=Gravity.CENTER;fontFeatureSettings="tnum"
                },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                addView(uiText(if(score==null)"No score" else "$done/$eligible tracked",11f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
            }
            addView(center,FrameLayout.LayoutParams(-1,-1))
            contentDescription=if(score==null)"Daily habit consistency, no score" else "Daily habit consistency $score out of 100, not a medical score"
            isFocusable=true;isClickable=true;setOnClickListener{launch(HabitsActivity::class.java)}
        }
        val ringHeight=dp((if(stacked)166f*resources.configuration.fontScale.coerceAtLeast(1f) else 130f).toInt())
        hero.addView(ringFrame,if(stacked) LinearLayout.LayoutParams(-1,ringHeight) else LinearLayout.LayoutParams(0,ringHeight,1f))
        if(!stacked)hero.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),ringHeight-dp(8)).apply{marginStart=dp(6);marginEnd=dp(12)})
        val week=col().apply{
            addView(uiText("Weekly completion",14f,bold=true))
            addView(HomeWeekBars(weekly),LinearLayout.LayoutParams(-1,dp(65)).apply{topMargin=dp(5)})
            val timelineAction=row().apply{
                minimumHeight=dp(48);setPadding(dp(8),dp(4),dp(6),dp(4))
                background=FitTrackUi.ripple(this@MainActivity,palette.elevated,12,palette.divider)
                addView(smallIcon("timeline",palette.accent,20),LinearLayout.LayoutParams(dp(23),dp(24)).apply{marginEnd=dp(6)})
                addView(uiText("Daily timeline",13f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                addView(smallIcon("chevron",palette.secondaryText,16),LinearLayout.LayoutParams(dp(18),dp(24)))
                isClickable=true;isFocusable=true;setOnClickListener{day=today;open("Timeline")}
            }
            addView(timelineAction,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
        }
        hero.addView(week,if(stacked)LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)} else LinearLayout.LayoutParams(0,-2,1.25f))
        add(content,hero,12)

        val steps=daily(today,"steps")
        val calories=daily(today,"calories")
        val protein=daily(today,"protein")
        val sleep=daily(today,"sleepHours")
        val water=daily(today,"water")
        val sleepText=sleep?.let{homeDuration(it)}?:"—"
        val previousSteps=daily(today.minusDays(1),"steps")
        val stepsChange=if(steps!=null && previousSteps!=null && previousSteps>0)
            String.format(Locale.US,"%+.0f%% vs yesterday's records",100.0*(steps-previousSteps)/previousSteps)
            else data.target("steps")?.let{"Target "+simpleValue(it,"")}?: "Recorded steps"
        val stepsTile=homeMetricTile("Steps",simpleValue(steps,""),"steps",source(today,"steps"),{
            addView(uiText(stepsChange,11f,true))
            val points=series("Steps",7)
            if(points.size>=2)addView(HomeSparkline(points,today),LinearLayout.LayoutParams(-1,dp(20)).apply{topMargin=dp(6)})
        }){metric="Steps";open("Analytics")}
        val proteinTile=homeMetricTile("Protein",simpleValue(protein,"g"),"protein",source(today,"protein"),{
            homeProgress(this,protein,data.target("protein"),"g")
            addView(uiText("Energy "+simpleValue(calories,"kcal"),11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        }){day=today;open("Nutrition")}
        val sleepTile=homeMetricTile("Sleep",sleepText,"sleep",source(today,"sleepHours"),{
            homeProgress(this,sleep,data.target("sleepHours"),"h")
            val points=series("Sleep",7)
            addView(uiText("${points.size}/7 nights recorded",11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        }){day=today;open("Sleep")}
        val waterTile=homeMetricTile("Water",simpleValue(water,"L",1),"water",source(today,"water"),{
            homeProgress(this,water,data.target("water"),"L")
        }){day=today;logDialog("water")}
        listOf(stepsTile to proteinTile,sleepTile to waterTile).forEach{(a,b)->
            if(stacked){add(content,a,8);add(content,b,8)}
            else {
                val line=row().apply{gravity=Gravity.TOP}
                line.addView(a,LinearLayout.LayoutParams(0,-1,1f).apply{marginEnd=dp(4)})
                line.addView(b,LinearLayout.LayoutParams(0,-1,1f).apply{marginStart=dp(4)})
                add(content,line,8)
            }
        }
        homeLatestWeight(today)

        add(content,sectionTitle("Today's habits","See all"){launch(HabitsActivity::class.java)}.apply{
            (getChildAt(0) as? TextView)?.apply{textSize=23f;typeface=Typeface.create("serif",Typeface.NORMAL)}
        },12)
        if(habits.isNotEmpty())add(content,uiText("$done of ${habits.size} complete",12f,true),2)
        val habitsCard=uiCard(16)
        if(habits.isEmpty())menuRow(habitsCard,"plus","Add your first habit","Create a daily routine"){launch(HabitsActivity::class.java)}
        else habits.take(5).forEachIndexed{index,item->
            if(index>0)uiLine(habitsCard)
            val r=row().apply{setPadding(dp(8),dp(2),dp(4),dp(2));minimumHeight=dp(49)}
            val complete=item.status==FitTrackHabits.Status.COMPLETE
            val isManual=item.mode==FitTrackHabits.Mode.MANUAL
            val statusColour=when(item.status){FitTrackHabits.Status.COMPLETE->palette.success;FitTrackHabits.Status.MISSED->palette.missed;else->palette.secondaryText}
            r.addView(smallIcon(habitIcon(item.mode),palette.accent,20),LinearLayout.LayoutParams(dp(28),dp(31)).apply{marginEnd=dp(8)})
            val labels=col().apply{
                addView(uiText(item.name,14f,bold=true))
                val habit=habitById[item.id]
                val observed=habit?.takeIf{!isManual}?.let{snapshot.value(it,today)}
                val quantity=if(habit!=null && observed!=null && item.mode!=FitTrackHabits.Mode.WEIGHT)
                    simpleValue(observed,item.mode.unit,if(item.mode.unit in listOf("L","hours"))1 else 0)+" / "+simpleValue(habit.target,item.mode.unit,if(item.mode.unit in listOf("L","hours"))1 else 0) else null
                val detail=when(item.status){
                    FitTrackHabits.Status.NO_DATA->"Awaiting data"
                    FitTrackHabits.Status.MISSED->"Missed"
                    FitTrackHabits.Status.COMPLETE->"Completed"
                    else->if(isManual)"Manual • Pending" else "In progress"
                }
                addView(uiText(if(quantity==null)detail else "$quantity · $detail",11f,true).apply{setPadding(0,dp(3),0,0)})
                minimumHeight=dp(48);gravity=Gravity.CENTER_VERTICAL
                isFocusable=true;setOnClickListener{habitDetail(item.id)}
            }
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val check=FrameLayout(this).apply{
                contentDescription=if(complete)"Completed ${item.name}" else if(isManual)"Mark ${item.name} complete" else "${item.name} ${item.status.name.lowercase()}"
                val square=FrameLayout(this@MainActivity).apply{
                    background=FitTrackUi.round(this@MainActivity,if(complete)statusColour else android.graphics.Color.TRANSPARENT,7,statusColour)
                    if(complete)addView(FitTrackUi.icon(this@MainActivity,"check",palette.background),FrameLayout.LayoutParams(dp(15),dp(15),Gravity.CENTER))
                }
                addView(square,FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                isClickable=true;isFocusable=true;background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,20)
                setOnClickListener{if(isManual){FitTrackHabits.toggleToday(this@MainActivity,item.id);render()}else habitDetail(item.id)}
            }
            r.addView(check,LinearLayout.LayoutParams(dp(48),dp(48)));habitsCard.addView(r)
        }
        if(habits.size>5){uiLine(habitsCard);menuRow(habitsCard,"check","All ${habits.size} habits"){launch(HabitsActivity::class.java)}}
        add(content,habitsCard,6)
        val tracking=uiCard(14)
        menuRow(tracking,"timeline","Daily timeline","Browse your recorded activity and logs"){day=today;open("Timeline")}
        uiLine(tracking)
        menuRow(tracking,"sync","Data sync",if(demoSession)"Sample data · Exit demo to connect apps" else if(busy)"Reading Health Connect…" else if(syncPrefs.getLong("last_sync",0)>0)"Last read "+Instant.ofEpochMilli(syncPrefs.getLong("last_sync",0)).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, h:mm a",Locale.getDefault())) else "Check data sources"){open("Data sync")}
        add(content,tracking,10)
        add(content,uiText("Consistency reflects tracked habits, not a medical score. Unknown days are not counted.",11f,true),10)
    }
    private fun homeDuration(hours:Double):String {
        val mins=Math.round(hours*60)
        return "${mins/60}h ${mins%60}m"
    }
    private fun homeMetricTile(name:String,value:String,icon:String,recordSource:String,body:LinearLayout.()->Unit,click:()->Unit):LinearLayout=uiCard(16).apply {
        minimumHeight=dp(100);setPadding(dp(10),dp(8),dp(10),dp(8))
        background=FitTrackUi.ripple(this@MainActivity,palette.surface,16,palette.divider)
        addView(row().apply{
            addView(smallIcon(icon,palette.accent,20),LinearLayout.LayoutParams(dp(23),dp(20)).apply{marginEnd=dp(6)})
            addView(uiText(name,13f,true,true),LinearLayout.LayoutParams(0,-2,1f))
        })
        addView(uiText(value,26f,bold=true).apply{fontFeatureSettings="tnum"},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3);bottomMargin=dp(3)})
        body()
        addView(uiText(recordSource,11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
        val spoken=mutableListOf<String>()
        fun describeChild(view:View){
            if(view is TextView){val text=view.text.toString();if(text !in listOf(name,value,recordSource))spoken.add(text)}
            else if(view is android.view.ViewGroup)(0 until view.childCount).forEach{describeChild(view.getChildAt(it))}
            else view.contentDescription?.toString()?.takeIf{it.isNotBlank()}?.let{spoken.add(it)}
        }
        (0 until childCount).forEach{describeChild(getChildAt(it))}
        contentDescription=(listOf(name,value,recordSource)+spoken).joinToString(", ")
        isFocusable=true;isClickable=true;setOnClickListener{click()}
    }
    private fun homeProgress(parent:LinearLayout,value:Double?,target:Double?,unit:String){
        if(target==null){
            parent.addView(uiText("No configured target",11f,true));return
        }
        if(value==null){
            parent.addView(uiText("Target "+simpleValue(target,unit,if(unit=="g")0 else 1),11f,true));return
        }
        val fraction=(value/target).coerceIn(0.0,1.0)
        val progress=object:View(this){
            private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas:Canvas){
                val y=height/2f
                paint.color=palette.divider;canvas.drawRoundRect(0f,y-dp(3),width.toFloat(),y+dp(3),dp(3).toFloat(),dp(3).toFloat(),paint)
                if(fraction>0){paint.color=palette.accent;canvas.drawRoundRect(0f,y-dp(3),(width*fraction).toFloat(),y+dp(3),dp(3).toFloat(),dp(3).toFloat(),paint)}
            }
        }.apply{
            contentDescription="Recorded progress "+number(100*value/target,0)+" percent"
        }
        parent.addView(progress,LinearLayout.LayoutParams(-1,dp(8)))
        parent.addView(uiText(number(100*value/target,0)+"% · "+simpleValue(target,unit,if(unit=="g")0 else 1)+" target",11f,true))
    }
    private inner class HomeWeekBars(private val days:List<Pair<LocalDate,Int?>>):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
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
            val l=dp(25).toFloat();val r=width-dp(3).toFloat();val top=dp(6).toFloat();val bottom=height-dp(17).toFloat()
            if(bottom<=top || r<=l)return
            paint.textSize=dp(9).toFloat();paint.textAlign=Paint.Align.RIGHT;paint.strokeWidth=resources.displayMetrics.density
            for(score in listOf(0,50,100)){
                val y=bottom-(bottom-top)*score/100f
                paint.color=palette.divider;canvas.drawLine(l,y,r,y,paint)
                paint.color=palette.secondaryText;canvas.drawText("$score%",l-dp(3),y+dp(3),paint)
            }
            val step=(r-l)/7f
            days.forEachIndexed{index,(date,score)->
                val cx=l+step*(index+.5f)
                val bar=step*.62f
                if(score==null){
                    paint.color=palette.secondaryText;canvas.drawLine(cx-bar*.2f,bottom-dp(2).toFloat(),cx+bar*.2f,bottom-dp(2).toFloat(),paint)
                }else {
                    paint.color=if(index==days.lastIndex)palette.accent else palette.secondaryText
                    val y=bottom-(bottom-top)*score.coerceIn(0,100)/100f*progress
                    canvas.drawRoundRect(cx-bar/2,y.coerceAtMost(bottom-dp(1)),cx+bar/2,bottom,dp(3).toFloat(),dp(3).toFloat(),paint)
                }
                paint.color=palette.secondaryText;paint.textAlign=Paint.Align.CENTER
                canvas.drawText(date.format(DateTimeFormatter.ofPattern("EEE",Locale.getDefault())).take(2),cx,height-dp(3).toFloat(),paint)
            }
        }
    }
    private inner class HomeSparkline(private val values:List<Pair<LocalDate,Double>>,private val end:LocalDate):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init{contentDescription="Recorded values. "+values.joinToString{(day,value)->"$day: "+number(value,0)}}
        override fun onDraw(canvas:Canvas){
            if(values.size<2 || width<=dp(8) || height<=dp(6))return
            val x1=dp(4).toFloat();val x2=width-dp(4).toFloat();val y1=dp(3).toFloat();val y2=height-dp(3).toFloat()
            val low=values.minOf{it.second};val high=values.maxOf{it.second};val start=end.minusDays(6).toEpochDay()
            fun x(date:LocalDate)=x1+(x2-x1)*(date.toEpochDay()-start).toFloat()/6
            fun y(value:Double)=if(high==low)(y1+y2)/2 else y2-(y2-y1)*((value-low)/(high-low)).toFloat()
            paint.color=palette.accent;paint.strokeWidth=dp(2).toFloat();paint.strokeCap=Paint.Cap.ROUND
            values.zipWithNext().forEach{(a,b)->if(b.first.toEpochDay()-a.first.toEpochDay()==1L)canvas.drawLine(x(a.first),y(a.second),x(b.first),y(b.second),paint)}
            values.forEach{(date,value)->canvas.drawCircle(x(date),y(value),dp(2).toFloat(),paint)}
        }
    }
    private data class HomeWeight(val value:Double,val date:LocalDate,val time:java.time.LocalTime?,val sourceId:String,val sourceName:String)
    private fun homeLatestWeight(today:LocalDate) {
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
        val newest=sorted.firstOrNull()
        val previous=sorted.drop(1).firstOrNull{it.sourceId==newest?.sourceId}
        val weightCard=uiCard(16).apply{
            minimumHeight=dp(74);setPadding(dp(11),dp(10),dp(11),dp(10))
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,16,palette.divider)
            addView(smallIcon("measure",palette.accent,24),LinearLayout.LayoutParams(dp(34),dp(36)).apply{marginEnd=dp(8)})
            addView(col().apply{
                addView(uiText("Latest weight",13f,true,true))
                addView(uiText(simpleValue(newest?.value,"kg",1),27f,bold=true).apply{fontFeatureSettings="tnum"})
                if(newest!=null)addView(uiText(newest.sourceName+" · "+newest.date.format(DateTimeFormatter.ofPattern("d MMM",Locale.getDefault())),11f,true))
            },LinearLayout.LayoutParams(0,-2,1f))
            if(newest!=null && previous!=null){
                val delta=newest.value-previous.value
                val deltaText=when{ kotlin.math.abs(delta)<.00001->"Unchanged";delta>0->"↑ +"+number(delta,2)+" kg";else->"↓ −"+number(kotlin.math.abs(delta),2)+" kg" }
                addView(col().apply{
                    gravity=Gravity.END;setPadding(dp(6),0,0,0)
                    addView(uiText(deltaText,15f,bold=true))
                    addView(uiText("vs previous ${newest.sourceName}",11f,true).apply{gravity=Gravity.END})
                },LinearLayout.LayoutParams(0,-2,.84f))
            }else addView(smallIcon("chevron",palette.secondaryText,18),LinearLayout.LayoutParams(dp(22),dp(28)))
            isClickable=true;isFocusable=true;setOnClickListener{open("Measure")}
        }
        add(content,weightCard,8)
    }
    private fun measure() {
        // Live acquisition always starts in the established scale screen; a saved value is
        // never presented as a current live reading.
        card {
            addView(label("Live scale reading",17f,bold=true))
            caption(this,if(demoSession)"Sample preview only · Bluetooth is off" else "Step on your scale when ready.")
            val start=action("Measure now"){launch(BluetoothScanActivity::class.java)}.apply{
                setTextColor(palette.background)
                background=FitTrackUi.ripple(this@MainActivity,palette.accent,15)
            }
            add(this,start,8)
        }
        add(content,SavedMetrics.panel(this,compact=true),10)
        val manual=measurementTrendPoints(emptyList(),data.logs(),"Manual weight")
        card {
            addView(label("Manual weight",16f,bold=true))
            val recent=manual.lastOrNull()
            if(recent==null)caption(this,"No manual weight saved")
            else{
                val summary=row()
                summary.addView(label(measurementValue("Manual weight",recent.value),23f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                val previous=manual.getOrNull(manual.lastIndex-1)
                if(previous!=null)summary.addView(label(measurementChange("Manual weight",recent.value,previous.value),13f,true,true))
                addView(summary);caption(this,recent.dateText+" · Manual entry")
            }
            link(this,"Add manual weight"){day=LocalDate.now();logDialog("weight")}
        }
        primary("Trends & History"){measurementMetric="Weight";measurementDays=7;measurementHistoryLimit=3;open("Trends & History")}
        val shortcuts=row()
        shortcuts.addView(action("3D body visualization"){launch(BodyModelActivity::class.java)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
        shortcuts.addView(action("Tape measurements"){launch(BodyMeasurementsActivity::class.java)},LinearLayout.LayoutParams(0,-2,1f))
        add(content,shortcuts,10)
    }

    private var measurementMetric="Weight"
    private var measurementDays:Int?=7
    private var measurementHistoryLimit=3
    private fun measurementMetricTitle(k:String)=when(k){
        "Weight"->"Scale weight"
        "Visceral fat index"->"Visceral index"
        "Subcutaneous fat"->"Under-skin fat"
        else->k
    }
    private fun measurementTrends() {
        val records=ScaleHistory.read(this)
        val manual=data.logs()
        val metrics=listOf("Weight","Manual weight")+ScaleHistory.units.keys.filter{it!="Weight"}
        val history=measurementTrendPoints(records,manual,measurementMetric)
        val points=measurementRange(history,LocalDate.now(),measurementDays)
        val ranges=listOf<Int?>(7,30,90,null)
        val source=if(demoSession) {
            if(measurementMetric=="Manual weight")"Sample manual entries" else "Sample scale readings"
        } else if(measurementMetric=="Manual weight")"Manual entries" else "Scale readings"
        tabs(listOf("7 days","30 days","90 days","All"),ranges.indexOf(measurementDays)){i->
            measurementDays=ranges[i];render()
        }
        card {
            val title=if(measurementMetric=="Weight")"Weight" else measurementMetricTitle(measurementMetric)
            addView(label(title+(measurementDays?.let{" · $it days"}?:" · All records"),18f,bold=true))
            caption(this,source+" · "+(measurementDays?.let{"${points.map{point->point.date}.distinct().size} of $it recorded days"}
                ?:"${points.map{it.date}.distinct().size} recorded days"))
            if(points.isEmpty())caption(this,"No recorded values in this range.")
            else {
                val latest=points.last()
                val top=row()
                top.addView(label(measurementValue(measurementMetric,latest.value),29f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                if(points.size>1){
                    val first=points.first()
                    top.addView(label(measurementChange(measurementMetric,latest.value,first.value),14f,true,true))
                }
                addView(top)
                caption(this,if(points.size>1)"First-to-last change in this range" else "One recorded observation")
                val selected=label("",14f,bold=true)
                val controls=row()
                var index=points.lastIndex
                lateinit var chart:MeasurementTrendChart
                lateinit var previous:TextView
                lateinit var next:TextView
                fun showPoint(i:Int){
                    index=i
                    val point=points[i]
                    selected.text=measurementValue(measurementMetric,point.value)+" · "+point.dateText
                    selected.contentDescription="Selected point: "+selected.text
                    previous.isEnabled=i>0;previous.alpha=if(previous.isEnabled)1f else .5f
                    next.isEnabled=i<points.lastIndex;next.alpha=if(next.isEnabled)1f else .5f
                }
                chart=MeasurementTrendChart(this@MainActivity,points,measurementMetric,palette,::showPoint)
                addView(chart,LinearLayout.LayoutParams(-1,dp(170)))
                add(this,selected,5)
                previous=action("Previous point"){chart.selectPoint(index-1)}
                next=action("Next point"){chart.selectPoint(index+1)}
                controls.addView(previous,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)})
                controls.addView(next,LinearLayout.LayoutParams(0,-2,1f))
                add(this,controls,4)
                showPoint(index)
                caption(this,"Tap a point for its recorded value and date.")
            }
        }
        heading("Metrics")
        val columns=if(resources.configuration.screenWidthDp<350||resources.configuration.fontScale>1.2f)1 else 2
        val goal=getSharedPreferences("fittrack_goals",MODE_PRIVATE).getFloat("target",0f).toDouble()
        metrics.chunked(columns).forEach{group->
            val tiles=row()
            group.forEachIndexed{i,key->
                val values=measurementTrendPoints(records,manual,key)
                val last=values.lastOrNull()
                val prior=values.getOrNull(values.lastIndex-1)
                val selected=measurementMetric==key
                val tile=col().apply{
                    background=FitTrackUi.round(this@MainActivity,palette.surface,14,if(selected)palette.accent else palette.divider)
                    setPadding(dp(10),dp(9),dp(10),dp(9))
                    minimumHeight=dp(84);isClickable=true;isFocusable=true;isSelected=selected
                    addView(label(measurementMetricTitle(key),13f,true,true))
                    addView(label(last?.let{measurementValue(key,it.value)}?:"—",20f,bold=true))
                    if(last!=null&&prior!=null){
                        val tint=if(key=="Manual weight")palette.secondaryText else when(compareSaved(records,key,goal)?.progress){
                            1->palette.success;-1->palette.missed;else->palette.secondaryText
                        }
                        addView(label(measurementChange(key,last.value,prior.value),12f,true,true).apply{setTextColor(tint)})
                    }else addView(label(if(last==null)"Not recorded" else "One reading",12f,true))
                    contentDescription=measurementMetricTitle(key)+(if(last==null)", not recorded" else ", "+measurementValue(key,last.value))+
                        (if(last!=null&&prior!=null)", "+measurementChange(key,last.value,prior.value) else "")
                    setOnClickListener{measurementMetric=key;measurementHistoryLimit=3;render()}
                }
                tiles.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(i>0)marginStart=dp(7)})
            }
            if(group.size<columns)tiles.addView(View(this),LinearLayout.LayoutParams(0,-1,1f))
            add(content,tiles,7)
        }
        heading("History")
        caption(content,"All saved "+if(measurementMetric=="Manual weight")"manual weight records" else "observations for "+measurementMetricTitle(measurementMetric).lowercase(Locale.US))
        if(measurementMetric!="Manual weight")button("Scale history import / export"){
            startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","history"))
        }
        if(measurementHistoryLimit>3)button("Collapse history"){measurementHistoryLimit=3;render()}
        if(history.isEmpty())card{caption(this,"No saved measurements for this metric.")}
        else {
            val list=uiCard()
            history.asReversed().take(measurementHistoryLimit).forEachIndexed{i,point->
                if(i>0)uiLine(list)
                val line=row().apply{setPadding(dp(12),dp(7),dp(12),dp(7));minimumHeight=dp(48)}
                line.addView(label(point.dateText,13f,true),LinearLayout.LayoutParams(0,-2,1f))
                line.addView(label(measurementValue(measurementMetric,point.value),15f,bold=true))
                list.addView(line)
            }
            add(content,list,6)
            if(measurementHistoryLimit<history.size)button(if(measurementHistoryLimit==3)"Show full history" else "Show more records"){
                val scroll=content.parent as? ScrollView
                val y=scroll?.scrollY?:0
                measurementHistoryLimit=if(measurementHistoryLimit==3)30 else measurementHistoryLimit+30
                render()
                (content.parent as? ScrollView)?.post{(content.parent as? ScrollView)?.scrollTo(0,y)}
            }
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
        r.addView(action("›") { if(day.isBefore(LocalDate.now())) { day=day.plusDays(1);render() } },LinearLayout.LayoutParams(dp(48),dp(48)));add(content,r,5)
    }
    private var filterIndex=0
    private var timelineDomain=0
    private val timelineDomains=listOf("All","Activity","Nutrition","Hydration","Sleep","Weight")
    private val timelineSources=listOf("All sources","Manual","Scale","Sync")
    private data class TimelineEvent(val moment:TimelineClock,val title:String,val source:String,
        val value:String?,val detail:String?,val icon:String,val domain:Int,val origin:Int)
    private fun timeline() {
        val today=LocalDate.now()
        val zone=ZoneId.systemDefault()
        if(day>today)day=today
        add(content,uiText("Daily timeline",29f,bold=true).apply{typeface=Typeface.create("serif",Typeface.NORMAL)},4)
        timelineDatePicker(today)
        timelineFilters(timelineDomains,timelineDomain){timelineDomain=it;render()}
        timelineFilters(timelineSources,filterIndex){filterIndex=it;render()}
        val dataEvents=mutableListOf<TimelineEvent>()
        data.logs().filter{it.date==day.toString()}.forEach{log->
            val domain=when(log.kind){"exercise"->1;"food"->2;"water"->3;"sleep"->4;"weight"->5;else->0}
            if(domain==0)return@forEach
            val symbol=when(domain){1->"protein";2->"nutrition";3->"water";4->"sleep";else->"measure"}
            val primaryKey=when(domain){1->"exerciseMinutes";2->"calories";3->"water";4->"sleepHours";else->"manualWeight"}
            val amount=log.values[primaryKey]?.takeIf{it.isFinite() && it>=0}
            val mainValue=when(domain){
                1->amount?.let{simpleValue(it,"min",0)}
                2->amount?.let{simpleValue(it,"kcal",0)}
                3->amount?.let{simpleValue(it,"L",2)}
                4->amount?.let{homeDuration(it)}
                else->amount?.let{simpleValue(it,"kg",2)}
            }
            val detail=if(domain==2)listOf("protein" to "Protein","carbs" to "Carbs","fat" to "Fat").mapNotNull{(key,title)->
                log.values[key]?.takeIf{it.isFinite() && it>=0}?.let{"$title "+number(it,1)+" g"}
            }.joinToString(" · ").ifBlank{null} else null
            dataEvents.add(TimelineEvent(TimelineClock.manual(log.timestamp,day,zone),log.title.ifBlank{forms[log.kind]?: "Manual entry"},
                if(demoSession)"Sample · Manual" else "Manual entry",mainValue,detail,symbol,domain,1))
        }
        ScaleHistory.read(this).filter{it.date==day}.forEach{entry->
            val value=entry.metrics["Weight"]?.takeIf{it.isFinite() && it>0}?:return@forEach
            val metrics=listOf("BMI","Body fat","Muscle").mapNotNull{name->entry.metrics[name]?.let{"$name "+number(it,1)+ScaleHistory.units[name].orEmpty()}}
            dataEvents.add(TimelineEvent(TimelineClock.scale(entry.timestamp,day),"Weight",if(demoSession)"Sample HB-411" else "HB-411",
                simpleValue(value,"kg",2),metrics.joinToString(" · ").ifBlank{null},"measure",5,2))
        }
        importedMeals(day).forEach{meal->
            val value=meal.optDouble("calories").takeIf{it.isFinite() && it>=0}?.let{simpleValue(it,"kcal",0)}
            val moment=TimelineClock.imported(meal.optLong("time",0L),meal.optLong("end",0L),day,zone)
            val writer=meal.optString("source").ifBlank{daysJson().optJSONObject(day.toString())?.optString("mealsSource").orEmpty()}
            val name=meal.optString("name").ifBlank{"Nutrition record"}
            dataEvents.add(TimelineEvent(moment,name,writerName(writer,true),value,mealMacros(meal),"nutrition",2,3))
        }
        val events=dataEvents.filter{(timelineDomain==0 || it.domain==timelineDomain) && (filterIndex==0 || it.origin==filterIndex)}
            .sortedWith(compareBy<TimelineEvent>{it.moment.time==null}.thenBy{it.moment.time}.thenBy{it.origin}.thenBy{it.title})
        var untimed=false
        events.forEachIndexed{index,event->
            if(!untimed && event.moment.time==null){
                add(content,uiText("Time not recorded",12f,true,true),10);untimed=true
            }
            timelineEventRow(event,index==0 || (event.moment.time==null && events.getOrNull(index-1)?.moment?.time!=null),
                index==events.lastIndex || (event.moment.time!=null && events.getOrNull(index+1)?.moment?.time==null))
        }

        // Health Connect stores some kinds as day-level aggregate totals, not individual event times.
        // Never put their daily totals on the time axis or add them to the manual meal total.
        val totalKeys=listOf(Triple("Steps","steps",1),Triple("Exercise (minutes)","exerciseMinutes",1),
            Triple("Calories","calories",2),Triple("Protein intake","protein",2),Triple("Water intake (L)","water",3),
            Triple("Sleep","sleepHours",4),Triple("Health Connect weight","weight",5),Triple("Health Connect body fat","bodyFat",5))
        val totals=if(filterIndex==1 || filterIndex==2)emptyList() else totalKeys.filter{(_,_,domain)->timelineDomain==0 || timelineDomain==domain}.mapNotNull{(name,key,_) ->
            val value=(if(filterIndex==3 || key=="weight" || key=="bodyFat")synced(day,key) else daily(day,key))
                ?.takeIf{it.isFinite() && it>=0}?:return@mapNotNull null
            val displayed=when(key){
                "sleepHours"->homeDuration(value)
                "weight"->simpleValue(value,"kg",2)
                "bodyFat"->simpleValue(value,"%",1)
                "water"->simpleValue(value,"L",2)
                else->simpleValue(value,unitFor(name),if(key=="protein")1 else 0)
            }
            Triple(name,displayed,source(day,key))
        }
        if(events.isEmpty())caption(content,if(totals.isEmpty())"No events recorded on this day." else "No individual events recorded. Daily totals are shown below.")
        val summary=uiCard(18).apply{setPadding(dp(12),dp(10),dp(12),dp(10))}
        summary.addView(uiText("Day summary",17f,bold=true))
        summary.addView(uiText(dateLabel(day)+" · "+timelineSources[filterIndex],12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        totals.forEach{(name,value,origin)->
            uiLine(summary)
            summary.addView(row().apply{
                minimumHeight=dp(45);setPadding(0,dp(5),0,dp(5))
                addView(col().apply{
                    addView(uiText(name,13f,bold=true))
                    addView(uiText(origin,11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(uiText(value,17f,bold=true).apply{fontFeatureSettings="tnum"})
            })
        }
        uiLine(summary)
        summary.addView(row().apply{
            minimumHeight=dp(38)
            addView(uiText("Recorded events",13f,true),LinearLayout.LayoutParams(0,-2,1f))
            addView(uiText(events.size.toString(),17f,bold=true))
        })
        summary.addView(uiText("Sources stay separate. Daily aggregates have no event time; missing values are not estimated.",11f,true))
        add(content,summary,12)
        primary("Add a log"){open("Quick add")}
    }
    private fun timelineDatePicker(today:LocalDate) {
        val dateRow=row().apply{setPadding(0,0,0,0)}
        dateRow.addView(FitTrackUi.iconButton(this,"back","Previous day"){day=day.minusDays(1);render()}.apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,13,palette.divider)
        },LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(6)})
        dateRow.addView(action(dateLabel(day)+"  ⌄"){
            val dialog=android.app.DatePickerDialog(this,{_,year,month,number->
                val chosen=LocalDate.of(year,month+1,number)
                if(chosen<=today){day=chosen;render()}
            },day.year,day.monthValue-1,day.dayOfMonth)
            dialog.datePicker.maxDate=today.atTime(23,59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            dialog.show();FitScreen.tint(this,dialog)
        }.apply{contentDescription="Select timeline date, "+dateLabel(day);textSize=14f},LinearLayout.LayoutParams(0,-2,1f))
        dateRow.addView(FitTrackUi.iconButton(this,"chevron","Next day"){if(day<today){day=day.plusDays(1);render()}}.apply{
            background=FitTrackUi.ripple(this@MainActivity,palette.surface,13,palette.divider)
            isEnabled=day<today;alpha=if(isEnabled)1f else .4f
        },LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginStart=dp(6)})
        add(content,dateRow,8)
    }
    private fun timelineFilters(options:List<String>,active:Int,choose:(Int)->Unit) {
        val rail=row().apply{setPadding(0,0,0,0)}
        options.forEachIndexed{index,name->
            rail.addView(action(name){choose(index)}.apply{
                textSize=13f;isSelected=active==index
                background=FitTrackUi.ripple(this@MainActivity,if(isSelected)palette.accent else palette.surface,17,palette.divider)
                setTextColor(if(isSelected)palette.background else palette.text)
            },LinearLayout.LayoutParams(-2,-2).apply{marginEnd=dp(6)})
        }
        val scroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;addView(rail)}
        add(content,scroll,7)
        scroll.post{rail.getChildAt(active)?.let{if(it.right>scroll.width)scroll.scrollTo(it.left,0)}}
    }
    private fun timelineEventRow(event:TimelineEvent,first:Boolean,last:Boolean){
        val stacked=resources.configuration.run{screenWidthDp<360 || fontScale>1.15f}
        val holder=if(stacked)col() else row().apply{gravity=Gravity.TOP}
        val time=uiText(event.moment.label,12f,true,true).apply{
            fontFeatureSettings="tnum";gravity=if(stacked)Gravity.START else Gravity.END
            contentDescription=event.moment.time?.let{event.moment.label}?:"Time not recorded"
            setPadding(0,dp(12),dp(3),dp(4))
        }
        if(stacked)holder.addView(time,LinearLayout.LayoutParams(-1,-2))
        else{
            holder.addView(time,LinearLayout.LayoutParams(dp(59),-2))
            holder.addView(object:View(this){
                private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(c:Canvas){
                    val cy=dp(23).toFloat();val cx=width/2f
                    paint.color=palette.divider;paint.strokeWidth=dp(1).toFloat()
                    c.drawLine(cx,if(first)cy else 0f,cx,if(last)cy else height.toFloat(),paint)
                    paint.color=palette.accent;c.drawCircle(cx,cy,dp(4).toFloat(),paint)
                }
            }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(17),-1))
        }
        val box=uiCard(16).apply{
            setPadding(dp(9),dp(9),dp(9),dp(9));minimumHeight=dp(62)
            val top=row().apply{
                gravity=Gravity.TOP
                addView(smallIcon(event.icon,palette.accent,20).apply{background=FitTrackUi.round(this@MainActivity,palette.elevated,12)},LinearLayout.LayoutParams(dp(32),dp(34)).apply{marginEnd=dp(7)})
                addView(col().apply{
                    addView(uiText(event.title,15f,bold=true))
                    addView(uiText(event.source,11f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})
                },LinearLayout.LayoutParams(0,-2,1f))
                if(!stacked && event.value!=null)addView(uiText(event.value,18f,bold=true).apply{
                    fontFeatureSettings="tnum";gravity=Gravity.END
                },LinearLayout.LayoutParams(0,-2,.86f).apply{marginStart=dp(5)})
            }
            addView(top)
            if(stacked && event.value!=null)addView(uiText(event.value,20f,bold=true).apply{fontFeatureSettings="tnum"},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
            listOfNotNull(event.detail,event.moment.note).forEach{detail->addView(uiText(detail,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})}
        }
        if(stacked)holder.addView(box,LinearLayout.LayoutParams(-1,-2))
        else holder.addView(box,LinearLayout.LayoutParams(0,-2,1f))
        add(content,holder,7)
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
    private fun mealTime(meal:JSONObject):String{
        fun clock(ms:Long)=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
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
        if(date.isAfter(LocalDate.now()))return NutritionPresentation.Coverage.FUTURE
        val hasRecords=NutritionImport.hasCachedNutrition(daysJson().optJSONObject(date.toString()),nutritionPreference()) ||
            data.logs().any{it.date==date.toString() && it.kind=="food"}
        return NutritionPresentation.coverage(hasRecords,NutritionImport.keys.map{daily(date,it)})
    }
    private fun nutritionCalendar(){
        val today=LocalDate.now()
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
        val panel=uiCard(18).apply{setPadding(dp(5),dp(8),dp(5),dp(10))}
        val monthRow=row()
        monthRow.addView(action("‹"){switchMonth(-1)}.apply{contentDescription="Previous nutrition month"},LinearLayout.LayoutParams(dp(48),dp(48)))
        monthRow.addView(uiText(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.getDefault())),17f,bold=true).apply{
            gravity=Gravity.CENTER
        },LinearLayout.LayoutParams(0,-2,1f))
        monthRow.addView(action("›"){switchMonth(1)}.apply{
            contentDescription="Next nutrition month";isEnabled=month < java.time.YearMonth.from(today)
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        panel.addView(monthRow)
        val headings=row()
        listOf("M","T","W","T","F","S","S").forEach{title->
            headings.addView(uiText(title,11f,true,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,dp(28),1f))
        }
        panel.addView(headings)
        val cellHeight=dp((48*resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
        val cells=List<LocalDate?>(month.atDay(1).dayOfWeek.value-1){null}+dates
        cells.chunked(7).forEach{week->
            val line=row()
            repeat(7){i->
                val date=week.getOrNull(i)
                val cell=col().apply{
                    gravity=Gravity.CENTER
                    if(date!=null){
                        val state=coverage.getValue(date)
                        val selected=date==day
                        val shade=when{
                            selected->palette.accent
                            state==NutritionPresentation.Coverage.RECORDED || state==NutritionPresentation.Coverage.PARTIAL->palette.elevated
                            else->palette.surface
                        }
                        background=FitTrackUi.round(this@MainActivity,shade,10,if(selected)palette.accent else palette.divider)
                        addView(uiText(date.dayOfMonth.toString(),14f,state==NutritionPresentation.Coverage.FUTURE,true).apply{
                            gravity=Gravity.CENTER;if(selected)setTextColor(palette.background)
                        },LinearLayout.LayoutParams(-1,-2))
                        val symbol=when(state){
                            NutritionPresentation.Coverage.RECORDED->"●"
                            NutritionPresentation.Coverage.PARTIAL->"◐"
                            NutritionPresentation.Coverage.NO_DATA->"·"
                            NutritionPresentation.Coverage.FUTURE->""
                        }
                        addView(uiText(symbol,10f,true,true).apply{
                            gravity=Gravity.CENTER
                            setTextColor(if(selected)palette.background else if(state==NutritionPresentation.Coverage.RECORDED)palette.accent else palette.secondaryText)
                        },LinearLayout.LayoutParams(-1,-2))
                        contentDescription=dateLabel(date)+" · "+state.label
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        isSelected=selected
                        if(state!=NutritionPresentation.Coverage.FUTURE){
                            isClickable=true;isFocusable=true;setOnClickListener{day=date;render()}
                        }
                    }
                }
                line.addView(cell,LinearLayout.LayoutParams(0,cellHeight,1f).apply{setMargins(dp(1),dp(1),dp(1),dp(1))})
            }
            panel.addView(line)
        }
        caption(panel,"● All four nutrients    ◐ Partial    · No records")
        add(panel,uiText("${full+partial} of $elapsed days with records",15f,bold=true),4)
        caption(panel,"$full all four nutrients · $partial partial · Future days excluded")
        caption(panel,"Coverage describes available records, not meals consumed or goals met.")
        add(content,panel,8)
        add(content,sectionTitle("Selected day"),8)
        add(content,uiText(dateLabel(day),15f,true,true))
    }
    private fun nutritionDialog(title:String,block:(LinearLayout)->Unit):AlertDialog{
        val body=col().apply{setPadding(dp(18),dp(8),dp(18),dp(12))}
        block(body)
        val dialog=AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply{addView(body)})
            .setPositiveButton("Close",null).show()
        FitScreen.tint(this,dialog)
        return dialog
    }
    private fun nutritionValueRow(parent:LinearLayout,title:String,value:String,sub:String?=null){
        val box=row().apply{minimumHeight=dp(48);setPadding(dp(3),dp(6),dp(3),dp(6))}
        val left=col()
        left.addView(uiText(title,14f,true))
        if(!sub.isNullOrBlank())left.addView(uiText(sub,11f,true))
        box.addView(left,LinearLayout.LayoutParams(0,-2,1f))
        box.addView(uiText(value,16f,bold=true).apply{gravity=Gravity.END})
        parent.addView(box);uiLine(parent)
    }
    private fun nutritionAmount(value:Double?,unit:String,digits:Int=1):String =
        value?.takeIf{it.isFinite() && it>=0}?.let{number(it,digits)+" "+unit}?:"—"
    private fun nutrientDisplay(key:String,value:Double?):Pair<String,String>{
        val match=Regex("""^(.*)\s+\(([^()]*)\)$""").matchEntire(key)
        val title=match?.groupValues?.get(1)?:key
        val unit=match?.groupValues?.get(2).orEmpty()
        val amount=(value?.takeIf{it.isFinite() && it>=0}?.let{java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}?:"—")+(if(unit.isBlank())"" else " "+unit)
        return title to amount
    }
    private fun importedNutrients(parent:LinearLayout,meals:List<JSONObject>){
        val extras=meals.map{it.optJSONObject("extras")}
        val keys=extras.flatMap{it?.keys()?.asSequence()?.toList().orEmpty()}.distinct().sorted()
        if(keys.isEmpty()){
            caption(parent,"No additional nutrients were supplied for these records.")
            return
        }
        keys.forEach{key->
            val values=extras.map{it?.optDouble(key)?.takeIf{n->n.isFinite() && n>=0}}
            val total=NutritionPresentation.nutrientTotal(values)
            val (name,amount)=nutrientDisplay(key,total.value)
            nutritionValueRow(parent,name,amount,if(total.supplied<total.records)"${total.supplied} of ${total.records} records supplied this value" else null)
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
            add(body,uiText(meal.optString("name").ifBlank{"Nutrition record"},23f,bold=true))
            val kind=when(meal.optInt("mealType")){1->"Breakfast";2->"Lunch";3->"Dinner";4->"Snack";else->null}
            caption(body,listOfNotNull(kind,dateLabel(day),mealTime(meal).takeIf{it.isNotBlank()}).joinToString(" · "))
            caption(body,writerName(meal.optString("source"),true))
            listOf("calories" to "Energy","protein" to "Protein","carbs" to "Carbohydrates","fat" to "Fat").forEach{(key,name)->
                nutritionValueRow(body,name,nutritionAmount(meal.optDouble(key),if(key=="calories")"kcal" else "g",if(key=="calories")0 else 1))
            }
            add(body,uiText("Additional nutrients",17f,bold=true),12)
            importedNutrients(body,listOf(meal))
        }
    }
    private fun manualMealDetail(meal:LocalLog){
        lateinit var dialog:AlertDialog
        dialog=nutritionDialog("Meal detail"){body->
            add(body,uiText(meal.title,23f,bold=true))
            caption(body,"Meal date · "+dateLabel(day))
            if(meal.timestamp>0)caption(body,"Logged · "+Instant.ofEpochMilli(meal.timestamp).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")))
            caption(body,if(demoSession)"Sample manual record" else "Manual entry")
            runCatching{val file=photoFile(meal.id);if(file.isFile)add(body,ImageView(this).apply{
                setImageURI(android.net.Uri.fromFile(file));contentDescription="Meal photo";adjustViewBounds=true;maxHeight=dp(220)
            },8)}
            listOf("calories" to "Energy","protein" to "Protein","carbs" to "Carbohydrates","fat" to "Fat").forEach{(key,name)->
                nutritionValueRow(body,name,nutritionAmount(meal.values[key],if(key=="calories")"kcal" else "g",if(key=="calories")0 else 1))
            }
            link(body,"Remove meal"){dialog.dismiss();confirmDelete(meal)}
        }
    }
    private fun nutrition() {
        if(day.isAfter(LocalDate.now()))day=LocalDate.now()
        tabs(listOf("Daily","Monthly"),nutritionPeriod){nutritionPeriod=it;render()}
        if(nutritionPeriod==0)chooseDay() else nutritionCalendar()
        val sample=Demo.enabled(this)
        val meals=importedMeals(day)
        val localMeals=data.logs().filter{it.date==day.toString() && it.kind=="food"}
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
        add(content,sectionTitle(badge,"Nutrition sources"){nutritionSources()},5)
        if(!sample && read>0L)caption(content,"Last read · "+Instant.ofEpochMilli(read).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")))
        if(!sample && status!="ok" && hasImported)caption(content,"Showing previously read records.")
        if(!sample && hiddenCachedRecords)caption(content,"Cached records from another writer are hidden by your source selection.")
        val energy=daily(day,"calories")
        val goal=data.target("calories")
        if(hasImported || localMeals.isNotEmpty()){
            add(content,sectionTitle("Recorded nutrition"),6)
            val summary=uiCard(18).apply{setPadding(dp(8),dp(8),dp(10),dp(8))}
            val layout=row()
            val circle=FrameLayout(this)
            NutritionImport.targetProgress(energy,goal)?.let{percent->
                circle.addView(FitTrackUi.Ring(this,percent),FrameLayout.LayoutParams(-1,-1))
            }
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(uiText("Energy",12f,true).apply{gravity=Gravity.CENTER})
                addView(uiText(number(energy,0),24f,bold=true).apply{gravity=Gravity.CENTER})
                addView(uiText(if(goal==null)"kcal" else "/ "+number(goal,0)+" kcal",12f,true).apply{gravity=Gravity.CENTER})
            }
            circle.addView(center,FrameLayout.LayoutParams(-1,-1))
            val macros=col()
            listOf("protein" to "Protein","carbs" to "Carbs","fat" to "Fat").forEach{(key,title)->
                val value=daily(day,key)
                val line=row()
                line.addView(smallIcon(if(key=="protein")"protein" else "nutrition",palette.secondaryText),LinearLayout.LayoutParams(dp(26),dp(30)))
                val textBox=col()
                textBox.addView(uiText(title,13f,true))
                textBox.addView(uiText(if(value==null)"—" else number(value,1)+" g",16f,bold=true))
                // Protein is the only configurable macro goal in Goals & Plan. Do not
                // infer carbohydrate/fat targets or show progress from incomplete meals.
                val macroGoal=if(key=="protein")data.target(key) else null
                if(macroGoal!=null)add(textBox,uiText("Target "+number(macroGoal,1)+" g",11f,true))
                NutritionImport.targetProgress(value,macroGoal)?.let{percent->
                    val progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
                        isIndeterminate=false;max=100;this.progress=percent
                        progressTintList=android.content.res.ColorStateList.valueOf(palette.accent)
                        progressBackgroundTintList=android.content.res.ColorStateList.valueOf(palette.divider)
                        contentDescription="$title target progress: $percent percent"
                    }
                    textBox.addView(progress,LinearLayout.LayoutParams(-1,dp(8)).apply{topMargin=dp(4)})
                }
                line.addView(textBox,LinearLayout.LayoutParams(0,-2,1f));add(macros,line,7)
            }
            if(resources.configuration.run{screenWidthDp<350 || fontScale>1.2f}){
                add(summary,circle.apply{minimumHeight=dp(185)})
                add(summary,macros)
            }else{
                layout.addView(circle,LinearLayout.LayoutParams(0,dp(180),1.1f));layout.addView(macros,LinearLayout.LayoutParams(0,-2,1f))
                add(summary,layout)
            }
            val coverage=nutritionCoverage(day)
            caption(summary,if(coverage==NutritionPresentation.Coverage.RECORDED)"All four nutrients supplied" else "Partial nutrient data")
            caption(summary,if(hasImported && sample)"Sample meal totals" else if(hasImported)"Imported totals · "+writerName(origin,true) else if(sample)"Sample manual totals" else "Manual totals")
            add(content,summary,8)
            if(hasImported && localMeals.isNotEmpty())caption(content,if(sample)"Sample meal totals only · Manual sample entries listed separately" else "Imported totals only · Manual meals listed separately")
            if(hasImported && NutritionImport.keys.any{synced(day,it)==null})caption(content,"— means a value was not shared for every record.")
            else if(!hasImported && localMeals.isNotEmpty() && NutritionImport.keys.any{daily(day,it)==null})caption(content,"— means a value was not entered for every meal.")
        }else if(!busy)card{
            addView(uiText("No meals for this day",17f,bold=true))
            caption(this,"Check Nutrition sources to connect a food tracker or add a meal manually.")
        }
        button("More nutrients"){moreNutrition(meals,hasImported)}
        button("Enter manually"){logDialog("food")}
        if(meals.isNotEmpty())heading(if(sample)"Sample records" else "Imported records")
        meals.forEach{meal->
            card{
                val head=row()
                head.addView(uiText(meal.optString("name").ifBlank{"Nutrition record"},16f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                head.addView(uiText(nutritionAmount(meal.optDouble("calories"),"kcal",0),14f,bold=true))
                addView(head)
                val mealKind=when(meal.optInt("mealType")){1->"Breakfast";2->"Lunch";3->"Dinner";4->"Snack";else->""}
                caption(this,listOf(mealKind,mealTime(meal),writerName(meal.optString("source"),true)).filter{it.isNotBlank()}.joinToString(" · "))
                caption(this,mealMacros(meal))
                link(this,"Meal detail"){importedMealDetail(meal)}
            }
        }
        if(localMeals.isNotEmpty())heading("Manual meals")
        localMeals.forEach { meal -> card {
            val head=row()
            head.addView(uiText(meal.title,16f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            head.addView(uiText(nutritionAmount(meal.values["calories"],"kcal",0),14f,bold=true));addView(head)
            caption(this,if(demoSession)"Sample manual entry" else "Manual entry")
            caption(this,mealMacros(JSONObject(meal.values)))
            link(this,"Meal detail"){manualMealDetail(meal)}
        } }
        button("Nutrition trends") { metric="Calories";open("Analytics") }
    }
    private var sleepWindow=7
    private fun sleep() {
        chooseDay()
        dailySummary("sleepHours","Sleep duration","h")
        tabs(listOf("7 nights","30 nights"),if(sleepWindow==7)0 else 1){sleepWindow=if(it==0)7 else 30;render()}
        val nights=(sleepWindow-1 downTo 0).mapNotNull{offset->
            val d=day.minusDays(offset.toLong())
            daily(d,"sleepHours")?.takeIf{it in 0.0..24.0}?.let{d to it}
        }
        if(nights.isEmpty())card{caption(this,"No sleep duration recorded in the last $sleepWindow nights.")}
        else{
            val totalMinutes=Math.round(nights.map{it.second}.average()*60)
            val goal=data.target("sleepHours")
            val summary=row()
            profileMetric(summary,"Average","${totalMinutes/60}h ${totalMinutes%60}m")
            if(goal==null)profileMetric(summary,"Nights recorded","${nights.size}/$sleepWindow")
            else profileMetric(summary,"Nights at goal","${nights.count{it.second>=goal}} / ${nights.size}")
            add(content,summary,8)
            card{
                addView(label("Last $sleepWindow nights",16f,bold=true))
                val chart=row().apply{gravity=Gravity.BOTTOM}
                for(index in sleepWindow-1 downTo 0){
                    val date=day.minusDays(index.toLong())
                    val duration=nights.firstOrNull{it.first==date}?.second
                    val bar=View(this@MainActivity).apply{
                        background=FitTrackUi.round(this@MainActivity,when{
                            duration==null -> palette.divider
                            date==day -> palette.accent
                            else -> palette.secondaryText
                        },4)
                        contentDescription=dateLabel(date)+" · "+(duration?.let{number(it)+" hours"}?:"No record")
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    }
                    val pixels=if(duration==null)dp(2) else dp((duration*7).toInt().coerceAtLeast(3))
                    chart.addView(bar,LinearLayout.LayoutParams(0,pixels,1f).apply{marginEnd=dp(if(sleepWindow==7)6 else 2)})
                }
                add(this,chart,6)
                caption(this,"${nights.size} of $sleepWindow recorded · ending "+dateLabel(day))
            }
        }
        primary("Log sleep duration"){logDialog("sleep")}
        group(Triple("analytics","Sleep trends",{metric="Sleep";open("Analytics")}),Triple("sync","Sync",{refresh()}))
        if(nights.isNotEmpty())entryHistoryList("Recorded sleep history",nights.asReversed().map{(date,hours)->
            val minutes=Math.round(hours*60)
            (dateLabel(date)+" · "+source(date,"sleepHours")) to "${minutes/60}h ${minutes%60}m"
        },"")
    }
    private val analyticKeys=linkedMapOf("Manual weight" to "manualWeight","Health Connect weight" to "weight","Health Connect body fat" to "bodyFat","Exercise (minutes)" to "exerciseMinutes","Steps" to "steps","Calories" to "calories","Protein intake" to "protein","Sleep" to "sleepHours","Water intake (L)" to "water")
    private fun series(name:String,days:Int):List<Pair<LocalDate,Double>> {
        val now=LocalDate.now()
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
                textSize=14f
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
            val title=row()
            title.addView(uiText("$metric trend",17f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            if(points.size>1)title.addView(uiText(comparison(points,unit),14f,true,true))
            addView(title)
            if(points.isEmpty())caption(this,when(seriesName){
                "Manual weight"->"Log a manual weight with the center button, or try another period."
                "Health Connect weight"->"Check weight permissions and refresh Health Connect, or try another period."
                "Weight"->"Choose another source or save a completed HB-411 reading."
                else->"No readings in this period. Try a longer range."
            }) else {
                val newest=points.last()
                addView(label(number(newest.second)+" "+unit,26f,bold=true))
                caption(this,"Latest · "+dateLabel(newest.first))
                if(points.size>1)addView(Trend(points),LinearLayout.LayoutParams(-1,dp(145)))
                caption(this,"Average "+number(points.map{it.second}.average())+" "+unit+" · ${points.size} of $range days")
            }
        }
        if(seriesName=="Weight"){
            val comparisons=listOf("Body fat","Muscle","BMI").map{it to series(it,range)}.filter{it.second.isNotEmpty()}
            if(comparisons.isNotEmpty())card{
                comparisons.forEachIndexed{i,(name,values)->
                    if(i>0)uiLine(this)
                    val line=row().apply{minimumHeight=dp(48)}
                    val lead=col().apply{
                        addView(uiText(name,14f,bold=true))
                        addView(uiText(values.last().first.toString(),11f,true))
                    }
                    line.addView(lead,LinearLayout.LayoutParams(0,-2,1f))
                    line.addView(uiText(number(values.last().second)+" "+unitFor(name),15f,bold=true))
                    if(values.size>1)line.addView(uiText("   "+comparison(values,unitFor(name)),13f,true))
                    line.setOnClickListener{metric=name;render()};line.isFocusable=true
                    addView(line)
                }
            }
        }
        group(Triple("report","Weekly / monthly reports",{open("Reports")}),Triple("insight","Insights",{open("Insights")}),Triple("check","Habit trends",{launch(HabitsActivity::class.java)}),Triple("goal","Goals & plan",{open("Goals")}))
        caption(content,"Changes compare first and last recorded days. Missing days are excluded. pp = percentage points.")
    }
    private fun unitFor(name:String)=ScaleHistory.units[name]?:when(analyticKeys[name]){
        "manualWeight","weight"->"kg";"bodyFat"->"%";"sleepHours"->"h";"water"->"L";"exerciseMinutes"->"min";"calories"->"kcal";"protein"->"g";else->""
    }
    private inner class Trend(val values:List<Pair<LocalDate,Double>>):View(this) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription="Chart: "+values.joinToString { "${it.first}: ${number(it.second)}" } }
        override fun onDraw(canvas:Canvas) {
            val left=dp(56).toFloat();val right=width-dp(18).toFloat();val top=dp(12).toFloat();val bottom=height-dp(24).toFloat()
            if(values.isEmpty() || right<=left || bottom<=top)return
            val min=values.minOf{it.second};val max=values.maxOf{it.second};val span=(max-min).coerceAtLeast(0.001)
            paint.color=palette.divider;paint.strokeWidth=1f
            for(i in 0..3){ val y=top+(bottom-top)*i/3;canvas.drawLine(left,y,right,y,paint) }
            val first=values.first().first.toEpochDay();val elapsed=(values.last().first.toEpochDay()-first).coerceAtLeast(1)
            fun x(i:Int)=if(values.size==1)(left+right)/2 else left+(right-left)*(values[i].first.toEpochDay()-first).toFloat()/elapsed.toFloat()
            fun y(i:Int)=if(max==min)(top+bottom)/2 else bottom-(bottom-top)*((values[i].second-min)/span).toFloat()
            paint.color=palette.secondaryText;paint.textSize=dp(11).toFloat()
            canvas.drawText(number(max),0f,top+dp(4),paint)
            if(min!=max)canvas.drawText(number(min),0f,bottom,paint)
            val fmt=DateTimeFormatter.ofPattern("d MMM")
            canvas.drawText(values.first().first.format(fmt),left,bottom+dp(18),paint)
            if(values.size>1){val end=values.last().first.format(fmt);canvas.drawText(end,right-paint.measureText(end),bottom+dp(18),paint)}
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
    private fun profileEyebrow(parent:LinearLayout,title:String) {
        add(parent,uiText(title.uppercase(Locale.getDefault()),11f,true,true).apply{
            letterSpacing=.09f
        },2)
    }
    private fun profileProgress(parent:LinearLayout,percent:Int,description:String) {
        add(parent,ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList=android.content.res.ColorStateList.valueOf(palette.accent)
            progressBackgroundTintList=android.content.res.ColorStateList.valueOf(palette.divider)
            max=100;progress=percent.coerceIn(0,100);minimumHeight=dp(8)
            contentDescription=description
        },6)
    }
    private fun profileInfoRow(parent:LinearLayout,icon:String,title:String,value:String,subtitle:String) {
        val line=row().apply{minimumHeight=dp(58);setPadding(0,dp(7),0,dp(7))}
        line.addView(smallIcon(icon,palette.accent,22),LinearLayout.LayoutParams(dp(34),dp(36)).apply{marginEnd=dp(8)})
        val words=col().apply{
            addView(uiText(title,14f,bold=true))
            if(subtitle.isNotBlank())addView(uiText(subtitle,12f,true).apply{setPadding(0,dp(4),0,0)})
        }
        line.addView(words,LinearLayout.LayoutParams(0,-2,1f))
        line.addView(uiText(value,17f,bold=true).apply{gravity=Gravity.END})
        parent.addView(line)
    }
    private fun profileRing(percent:Int?,title:String,subtitle:String):FrameLayout=FrameLayout(this).apply{
        val ring=FitTrackUi.Ring(this@MainActivity,percent?.coerceIn(0,100))
        addView(ring,FrameLayout.LayoutParams(-1,-1))
        val center=col().apply{
            gravity=Gravity.CENTER
            addView(uiText(title,11f,true).apply{gravity=Gravity.CENTER})
            addView(uiText(percent?.let{"$it%"}?:"—",28f,bold=true).apply{gravity=Gravity.CENTER})
            addView(uiText(subtitle,11f,true).apply{gravity=Gravity.CENTER})
        }
        addView(center,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        contentDescription=title+", "+(percent?.let{"$it percent"}?:"Not recorded")+", "+subtitle
    }
    private fun goals() {
        val goalPrefs=getSharedPreferences("fittrack_goals",MODE_PRIVATE)
        val units=mapOf("steps" to "steps","calories" to "kcal","protein" to "g","sleepHours" to "h","water" to "L")
        val domains=listOf(Triple("steps","Steps","steps"),Triple("calories","Energy (kcal)","nutrition"),
            Triple("protein","Protein (g)","protein"),Triple("sleepHours","Sleep (hours)","sleep"),Triple("water","Water (L)","water"))
        val now=LocalDate.now()
        val configured=domains.filter{data.target(it.first)!=null}
        val observed=configured.filter{daily(now,it.first)!=null}
        val met=observed.count{(k,_,_)->if(k=="calories")daily(now,k)!!<=data.target(k)!! else daily(now,k)!!>=data.target(k)!!}
        card{
            profileEyebrow(this,"Today's plan")
            addView(uiText("${configured.size} of ${domains.size} daily targets set",24f,bold=true))
            caption(this,"${observed.size} with records · $met currently at target · energy uses a budget")
            profileProgress(this,if(configured.isEmpty())0 else (100*observed.size/configured.size),"Recorded target coverage")
            caption(this,dateLabel(now))
        }
        heading("Weight target")
        val history=ScaleHistory.read(this).filter{it.date?.isAfter(now)==false}
        val current=compareSaved(history,"Weight",null)?.value
        val target=goalPrefs.getFloat("target",0f).toDouble().takeIf{it.isFinite()&&it>0}
        val start=goalPrefs.getFloat("start",0f).toDouble().takeIf{it.isFinite()&&it>0}
        card {
            profileEyebrow(this,"Weight goal progress")
            val weightProgress=recordedWeightProgress(start,current,target)
            val hero=row()
            hero.addView(profileRing(weightProgress?.percent,"Weight goal","Distance reduced"),LinearLayout.LayoutParams(0,dp(138),1f).apply{marginEnd=dp(10)})
            val facts=col().apply{
                addView(uiText("Starting weight",12f,true))
                addView(uiText(simpleValue(start,"kg",1),19f,bold=true))
                add(this,uiText("Current HB-411",12f,true),8)
                addView(uiText(simpleValue(current,"kg",1),19f,bold=true))
                add(this,uiText("Target weight",12f,true),8)
                addView(uiText(simpleValue(target,"kg",1),19f,bold=true))
            }
            hero.addView(facts,LinearLayout.LayoutParams(0,-2,1f))
            add(this,hero,8)
            uiLine(this)
            if(weightProgress!=null){
                profileInfoRow(this,"goal","Distance to target",simpleValue(weightProgress.remainingKg,"kg",1),
                    "Original distance "+simpleValue(kotlin.math.abs(start!!-target!!),"kg",1))
                if(weightProgress.furtherAway)caption(this,"Current weight is further from the target than the starting weight.")
            }else if(target!=null && start!=null && current!=null){
                caption(this,"Starting weight matched the target · ${number(kotlin.math.abs(current-target))} kg from target")
            }else if(target!=null)caption(this,"A recorded starting and current weight are needed for progress.")
            else caption(this,"No target set")
            link(this,"Set target"){
                valueDialog("Weight target (kg)",target?.toString().orEmpty()){n->
                    if(n in 25.0..350.0){
                        goalPrefs.edit().putFloat("target",n.toFloat()).apply{
                            if(current!=null)putFloat("start",current.toFloat()) else remove("start")
                        }.apply()
                        render()
                    }else toast("Enter a valid weight")
                }
            }
        }
        heading("Daily goals")
        domains.chunked(2).forEach{pair->
            val grid=row().apply{gravity=Gravity.TOP}
            pair.forEachIndexed{i,(key,title,icon)->
                val value=daily(now,key)
                val dailyTarget=data.target(key)
                val unit=units.getValue(key)
                val digits=if(key=="sleepHours"||key=="water")1 else 0
                val progress=if(value!=null&&dailyTarget!=null)(value/dailyTarget*100).coerceIn(0.0,Int.MAX_VALUE.toDouble()).toInt() else null
                val tile=uiCard(14).apply{
                    setPadding(dp(10),dp(10),dp(10),dp(8))
                    val top=row()
                    top.addView(smallIcon(icon,palette.accent,22),LinearLayout.LayoutParams(dp(27),dp(28)))
                    top.addView(uiText(title.substringBefore(" ("),14f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                    addView(top)
                    add(this,uiText(simpleValue(dailyTarget,unit,digits),23f,bold=true),5)
                    caption(this,if(dailyTarget==null)"No target set" else if(key=="calories")"Daily budget" else "Daily target")
                    add(this,uiText("Today · "+simpleValue(value,unit,digits),13f,bold=true),9)
                    caption(this,when{
                        value==null->"No record today"
                        dailyTarget==null->source(now,key)
                        key=="calories"->if(value>dailyTarget)"${simpleValue(value-dailyTarget,unit,digits)} over" else "${simpleValue(dailyTarget-value,unit,digits)} remaining"
                        else->"$progress% · "+source(now,key)
                    })
                    if(progress!=null)profileProgress(this,progress,"$title target progress")
                    link(this,"Set target"){valueDialog("$title target",dailyTarget?.toString().orEmpty()){n->
                        if(n>0){data.set("goal_"+key,n.toString());render()}else toast("Target must be positive")
                    }}
                }
                grid.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(i==0&&pair.size==2)marginEnd=dp(8)})
            }
            if(pair.size==1)grid.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply{marginStart=dp(8)})
            add(content,grid,8)
        }
    }
    private fun reports() {
        tabs(listOf("Weekly","Monthly"),if(range==7)0 else 1){range=if(it==0)7 else 30;render()}
        val n=if(range==7)7 else 30
        val end=LocalDate.now()
        val start=end.minusDays(n-1L)
        val fmt=DateTimeFormatter.ofPattern("d MMM")
        val weightNames=listOf("Weight","Health Connect weight","Manual weight")
        val preferred=weightNames[weightSource]
        val weightOrder=listOf(preferred)+weightNames.filter{it!=preferred}
        val sourceName=weightOrder.firstOrNull{series(it,n).isNotEmpty()}
        val measures=listOfNotNull(sourceName)+listOf("Steps","Calories","Protein intake","Sleep","Body fat","Muscle","BMI")+
            analyticKeys.keys.filterNot{it in weightNames}
        val recorded=measures.distinct().associateWith{series(it,n)}.filterValues{it.isNotEmpty()}
        val habits=FitTrackHabits.list(this).filterNot{it.archived}
        val snap=FitTrackHabits.Snapshot(this)
        val summary=FitTrackHabits.summarize(habits.flatMap{habit->(0 until n).map{snap.status(habit,end.minusDays(it.toLong()))}})
        val daysRecorded=recorded.values.flatten().map{it.first}.distinct().size
        card{
            profileEyebrow(this,"Period summary")
            addView(uiText(if(n==7)"Weekly highlights" else "Monthly highlights",22f,bold=true))
            caption(this,"Last $n days · "+start.format(fmt)+" – "+end.format(fmt))
            val stats=row()
            profileMetric(stats,"Recorded days","$daysRecorded / $n")
            profileMetric(stats,"Habit completion",summary.percentage?.let{"$it%"}?:"—")
            addView(stats)
            val dayCoverage=recorded.values.flatten().map{it.first}.toSet()
            val markers=row()
            for(offset in n-1 downTo 0){
                val d=end.minusDays(offset.toLong())
                val present=d in dayCoverage
                markers.addView(View(this@MainActivity).apply{
                    background=FitTrackUi.round(this@MainActivity,if(present)palette.accent else palette.divider,4)
                    contentDescription=dateLabel(d)+if(present)" · Has records" else " · No record"
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                },LinearLayout.LayoutParams(0,dp(if(n==7)12 else 8),1f).apply{marginEnd=dp(2)})
            }
            add(this,markers,9)
            if(recorded.isEmpty() && summary.percentage==null)
                caption(this,"This period has no recorded outcomes. Add a log or refresh data sync.")
            else{
                if(sourceName!=null){
                    uiLine(this)
                    val weights=recorded.getValue(sourceName)
                    val source=if(sourceName=="Weight")"HB-411" else sourceName
                    profileInfoRow(this,"measure","Weight change",comparison(weights,"kg"),"$source · ${weights.size} recorded days")
                }
                summary.percentage?.let{
                    uiLine(this)
                    profileInfoRow(this,"check","Habit completion","$it%","${summary.complete} complete · ${summary.missed} missed · unknowns excluded")
                }
                recorded["Steps"]?.let{points->data.target("steps")?.let{goal->
                    uiLine(this)
                    profileInfoRow(this,"steps","Step goal","${points.count{it.second>=goal}} / ${points.size}","Recorded days at configured target")
                }}
            }
        }
        if(sourceName!=null){
            val weights=recorded.getValue(sourceName)
            card{
                profileEyebrow(this,"Selected weight source")
                val title=row()
                title.addView(uiText("Weight trend",19f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                title.addView(uiText(simpleValue(weights.last().second,"kg",1),23f,bold=true))
                addView(title)
                caption(this,(if(sourceName=="Weight")"HB-411" else sourceName)+" · "+comparison(weights,"kg"))
                if(weights.size>1)addView(Trend(weights),LinearLayout.LayoutParams(-1,dp(140)))
                caption(this,"${weights.size} of $n recorded days")
            }
        }
        if(recorded.isNotEmpty())card{
            addView(uiText("Daily averages",19f,bold=true))
            caption(this,"Available records only")
            recorded.entries.forEachIndexed{_,(name,points)->
                uiLine(this)
                val icon=when(name){"Steps"->"steps";"Sleep"->"sleep";"Protein intake"->"protein";"Calories"->"nutrition";"Water intake (L)"->"water";else->"measure"}
                val days= "${points.size} of $n days"
                val value=number(points.map{it.second}.average())+" "+unitFor(name)
                profileInfoRow(this,icon,if(name=="Weight")"Weight · HB-411" else name,value,days)
            }
        }
        caption(content,"Only recorded days are averaged. Choose a weight source in Analytics. If it has no records, the first available source is shown.")
        heading("Export")
        primary("Export report"){if(demoSession)Demo.blocked(this@MainActivity) else reportExport.launch("FitTrack-$n-days.csv")}
        button("Export data backup") { if(demoSession)Demo.blocked(this@MainActivity) else exportLauncher.launch("FitTrack-backup.json") }
    }

    private var insightDays=7
    private fun insights() {
        val periods=listOf(1,7,30)
        tabs(listOf("Today","Weekly","Monthly"),periods.indexOf(insightDays)){insightDays=periods[it];render()}
        val weightName=listOf("Weight","Health Connect weight","Manual weight")[weightSource]
        val points=series(weightName,insightDays)
        val metrics=analyticKeys.filterKeys{it!="Manual weight" && it!="Health Connect weight"}
            .map{(name,key)->Triple(name,key,series(name,insightDays))}.filter{it.third.isNotEmpty()}
        card{
            profileEyebrow(this,"On-device · Recorded evidence")
            val title=row()
            title.addView(smallIcon("insight",palette.accent,24),LinearLayout.LayoutParams(dp(34),dp(38)))
            title.addView(uiText("Your insights",22f,bold=true));addView(title)
            caption(this,"${if(insightDays==1)"Today's record" else "Last $insightDays days"} · No invented missing values")
            uiLine(this)
            val weightLabel=if(weightName=="Weight")"HB-411" else weightName
            profileInfoRow(this,"measure","Weight trend",when{
                points.size>1->comparison(points,"kg")
                points.size==1->number(points.first().second)+" kg"
                else->"—"
            },when{
                points.size>1->"$weightLabel · ${points.size} recorded days"
                points.size==1->weightLabel+" · "+dateLabel(points.first().first)
                else->"No recorded weight for selected source"
            })
            if(metrics.isEmpty())caption(this,"Record more activity or refresh available sources to see insights.")
        }
        if(metrics.isNotEmpty()){
            heading("Recorded patterns")
            card{
                metrics.forEachIndexed{i,(name,key,rows)->
                    if(i>0)uiLine(this)
                    val target=data.target(key)
                    val summary=if(insightDays==1)"Today" else "Average · ${rows.size} of $insightDays days"
                    val detail=summary+when{
                        target==null->""
                        key=="calories"->" · Budget "+number(target,0)+" kcal"
                        else->" · Goal met on ${rows.count{it.second>=target}}/${rows.size} days"
                    }
                    val icon=when(key){"steps"->"steps";"sleepHours"->"sleep";"protein"->"protein";"calories"->"nutrition";"water"->"water";else->"analytics"}
                    profileInfoRow(this,icon,name,number(rows.map{it.second}.average())+" "+unitFor(name),detail)
                }
            }
        }
        heading("Evidence & uncertainty")
        card{
            val recordedDays=(points+metrics.flatMap{it.third}).map{it.first}.distinct().size
            profileInfoRow(this,"timeline","Recorded coverage","$recordedDays / $insightDays","Unique days with available outcomes")
            uiLine(this)
            caption(this,"Short-term changes can vary. Unrecorded data stays unknown; no prediction or diagnosis is inferred.")
            val configured=metrics.filter{data.target(it.second)!=null&&it.second!="calories"}
            if(configured.isNotEmpty()){
                uiLine(this)
                add(this,uiText("Review your targets",16f,bold=true),7)
                configured.forEach{(title,key,rows)->
                    val goal=data.target(key)!!
                    caption(this,title+" · "+number(goal,if(key=="water"||key=="sleepHours")1 else 0)+" "+unitFor(title)+" configured; ${rows.count{it.second>=goal}} / ${rows.size} recorded days at goal")
                }
            }
        }
        heading("Actions for today")
        group(Triple("check","Review habits",{launch(HabitsActivity::class.java)}),Triple("goal","Adjust goals",{open("Goals")}))
        caption(content,"Offline summaries based on recorded days. Missing values are excluded; these are not medical recommendations.")
    }
    private fun reminders() {
        val sample=Demo.enabled(this)
        val names=listOf("Weigh-in","Habit check","Meal logging","Sleep log","Water","Workout")
        val icons=listOf("measure","check","nutrition","sleep","water","steps")
        val descriptions=listOf("Save a scale reading","Check daily habit progress","Log today's meals","Record sleep duration","Review hydration","Record today's workout")
        val enabledCount=names.count{data.get("reminder_"+it).isNotBlank()}
        val allowed=android.os.Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED
        fun clock(t:String)=runCatching{java.time.LocalTime.parse(t).format(DateTimeFormatter.ofPattern("h:mm a",Locale.getDefault()))}.getOrDefault(t)
        card{
            profileEyebrow(this,"Daily schedule")
            addView(uiText("$enabledCount of ${names.size} active",26f,bold=true))
            profileProgress(this,100*enabledCount/names.size,"Configured daily reminders")
            caption(this,when{
                sample->"Demo reminders are examples. No notifications will be scheduled."
                !allowed->"Notifications are blocked by Android. Grant permission for delivery."
                else->"Local reminders · delivery depends on device battery settings"
            })
        }
        if(!sample && !allowed)primary("Allow notifications"){requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),20)}
        heading("Reminders")
        val panel=uiCard()
        names.forEachIndexed{i,name->
            val time=data.get("reminder_"+name)
            val enabled=time.isNotBlank()
            fun editTime(){
                if(sample){Demo.blocked(this@MainActivity);return}
                val parts=time.split(":")
                val dialog=android.app.TimePickerDialog(this@MainActivity,{_,h,m->
                    if(ReminderReceiver.schedule(this@MainActivity,name,h,m)){
                        data.set("reminder_"+name,"%02d:%02d".format(Locale.US,h,m));render()
                    }else toast("Enable notifications in Settings and retry")
                },parts.firstOrNull()?.toIntOrNull()?:8,parts.getOrNull(1)?.toIntOrNull()?:0,false)
                dialog.setTitle(name);dialog.show();FitScreen.tint(this@MainActivity,dialog)
            }
            if(i>0)uiLine(panel)
            val line=row().apply{setPadding(dp(12),dp(9),dp(10),dp(9))}
            line.addView(smallIcon(icons[i],if(enabled)palette.accent else palette.secondaryText,24),LinearLayout.LayoutParams(dp(34),dp(40)))
            val textBlock=col().apply{
                minimumHeight=dp(62);gravity=Gravity.CENTER_VERTICAL
                addView(uiText(name,16f,bold=true))
                addView(uiText(if(enabled)clock(time)+" · Daily" else "Not scheduled",13f,muted=!enabled,bold=enabled).apply{setPadding(0,dp(3),0,0)})
                addView(uiText(descriptions[i],12f,true).apply{setPadding(0,dp(3),0,0)})
                setOnClickListener{editTime()};isFocusable=true;isClickable=true
                background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,12)
            }
            line.addView(textBlock,LinearLayout.LayoutParams(0,-2,1f))
            val toggle=Switch(this).apply{
                isChecked=enabled;minHeight=dp(48);minWidth=dp(52)
                contentDescription=if(enabled)"Disable $name" else "Enable $name"
                thumbTintList=android.content.res.ColorStateList.valueOf(if(enabled)palette.accent else palette.secondaryText)
                trackTintList=android.content.res.ColorStateList.valueOf(palette.divider)
                setOnClickListener{
                    isChecked=enabled
                    if(sample)Demo.blocked(this@MainActivity)
                    else if(enabled){ReminderReceiver.cancel(this@MainActivity,name);data.set("reminder_"+name,"");render()}
                    else editTime()
                }
            }
            line.addView(toggle);panel.addView(line)
        }
        add(content,panel,10)
        caption(content,"Tap a row to adjust its time.")
        group(Triple("check","Habit reminders",{launch(HabitsActivity::class.java)}))
    }
    private fun sync() {
        val availability=runCatching{JSONObject(syncPrefs.getString("availability","{}"))}.getOrDefault(JSONObject())
        val states=availability.keys().asSequence().map{it to availability.optString(it)}.toList()
        val successful=states.count{it.second=="ok"}
        val noRecords=states.count{it.second=="no records"}
        val failed=states.size-successful-noRecords
        val last=syncPrefs.getLong("last_sync",0L)
        val attempt=syncPrefs.getLong("last_attempt",0L)
        fun clock(ms:Long)=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM yyyy · h:mm a"))
        card{
            profileEyebrow(this,"Integration status")
            addView(uiText(if(demoSession)"Sample data" else if(busy)"Reading Health Connect…" else "Health Connect",23f,bold=true))
            caption(this,if(demoSession)"Demo session · no live sync" else data.get("sync_status","Not synced"))
            if(!demoSession){
                val counts=row()
                profileMetric(counts,"With records",if(states.isEmpty())"—" else successful.toString())
                profileMetric(counts,"No records",if(states.isEmpty())"—" else noRecords.toString())
                profileMetric(counts,"Needs review",if(states.isEmpty())"—" else failed.toString())
                addView(counts)
                if(last>0)caption(this,"Last read · "+clock(last))
                if(attempt>last)caption(this,"Last attempt · "+clock(attempt))
                link(this,"Review permissions"){
                    if(HealthConnectClient.getSdkStatus(this@MainActivity)==HealthConnectClient.SDK_AVAILABLE)permissionLauncher.launch(FitTrackSync.permissions)
                    else toast("Health Connect unavailable")
                }
                link(this,"Refresh records"){refresh()}
            }
        }
        heading("Data sources")
        val sources=uiCard()
        menuRow(sources,"nutrition","Nutrition",if(demoSession)"Sample meals" else NutritionImport.statusLabel(availability.optString("nutrition"))){open("Nutrition")}
        uiLine(sources)
        menuRow(sources,"measure","HB-411",ScaleHistory.read(this).firstOrNull()?.let{"Saved "+it.timestamp}?:"No saved readings"){open("Measure")}
        add(content,sources,8)
        if(!demoSession){
            if(states.isNotEmpty()){
                heading("Read results")
                card{
                    states.forEachIndexed{i,(key,state)->
                        if(i>0)uiLine(this)
                        val value=when(state){"ok"->"Recorded";"no records"->"No records";"permission missing"->"Permission missing";else->"Read issue"}
                        val icon=if(state=="ok")"check" else "sync"
                        profileInfoRow(this,icon,key.replaceFirstChar{it.uppercase()},value,if(state.startsWith("read failed"))"Refresh or review permissions" else "")
                    }
                }
            }
            // Show writers from actual cached records rather than presumed app connections.
            val cache=daysJson()
            val today=LocalDate.now()
            val recentDays=cache.keys().asSequence().mapNotNull{runCatching{LocalDate.parse(it)}.getOrNull()}
                .filter{!it.isAfter(today)&&!it.isBefore(today.minusDays(29))}.sortedDescending().toList()
            val domains=listOf("steps" to "Steps","sleepHours" to "Sleep","exerciseMinutes" to "Exercise",
                "weight" to "Weight","bodyFat" to "Body fat","water" to "Water")
            val observed=domains.mapNotNull{(key,title)->
                recentDays.firstNotNullOfOrNull{date->
                    val record=cache.optJSONObject(date.toString()) ?: return@firstNotNullOfOrNull null
                    val raw=record.optString(key+"Source").trim()
                    if(raw.isBlank() || !record.optDouble(key).let{it.isFinite()&&it>=0})null
                    else Triple(title,date,raw)
                }
            }
            if(observed.isNotEmpty())card{
                addView(uiText("Recorded Health Connect sources",18f,bold=true))
                observed.forEachIndexed{i,(title,date,raw)->
                    if(i>0)uiLine(this)
                    val names=raw.split(',').map{it.trim()}.filter{it.isNotEmpty()}
                        .map{writerName(it,true)}.distinct().joinToString(", ")
                    add(this,uiText(title+" · "+names,14f,bold=true),8)
                    caption(this,date.format(DateTimeFormatter.ofPattern("d MMM yyyy")))
                }
                caption(this,"Latest cached day for each metric · not live connection status")
            }
            heading("Source priority")
            caption(content,"Steps use Health Connect's system priority. Choose a food writer in Nutrition sources or a weight series in Analytics.")
            heading("Food tracker setup")
            card{
                caption(this,"In Health Connect, check which apps can write nutrition. If SnapCalorie appears, allow writing there and reading in FitTrack.")
                link(this,"Nutrition sources"){nutritionSources()}
            }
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
        // Existing preferences, no migration: the same values drive scale composition estimates.
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val nameInput=field("Display name",data.get("name"),false).apply{
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters=arrayOf(android.text.InputFilter.LengthFilter(80))
        }
        val ageInput=field("Age (years)",if(p.contains("age"))p.getInt("age",0).toString() else "").apply{inputType=InputType.TYPE_CLASS_NUMBER}
        val heightInput=field("Height (cm)",if(p.contains("height"))p.getInt("height",0).toString() else "").apply{inputType=InputType.TYPE_CLASS_NUMBER}
        val sexOptions=RadioGroup(this).apply{orientation=RadioGroup.VERTICAL}
        val options=listOf("Not set","Male","Female")
        options.forEachIndexed{i,word->
            sexOptions.addView(RadioButton(this).apply{
                id=View.generateViewId();text=word;minHeight=dp(48)
                setTextColor(palette.text);buttonTintList=android.content.res.ColorStateList.valueOf(palette.accent)
                background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,12)
            },RadioGroup.LayoutParams(-1,-2))
        }
        val selected=if(p.contains("sex"))p.getInt("sex",0).coerceIn(0,1)+1 else 0
        sexOptions.check(sexOptions.getChildAt(selected).id)
        val body=col().apply{
            setPadding(dp(20),dp(8),dp(20),dp(16))
            addView(uiText("Personal details",17f,bold=true))
            add(this,uiText("Display name",13f,true),9);add(this,nameInput,4)
            add(this,uiText("Measurement profile",17f,bold=true),16)
            caption(this,"Saved on this device. Age, height and sex are used for body composition estimates.")
            add(this,uiText("Age · years",13f,true),10);add(this,ageInput,4)
            add(this,uiText("Height · cm",13f,true),10);add(this,heightInput,4)
            add(this,uiText("Sex used for estimates",13f,true),10);add(this,sexOptions,4)
            if(!demoSession)caption(this,"Changing these details affects future estimates, not saved readings.")
        }
        val panel=ScrollView(this).apply{isFillViewport=false;addView(body)}
        val dialog=AlertDialog.Builder(this).setTitle("Edit profile").setView(panel)
            .setNegativeButton("Cancel",null).setPositiveButton("Save profile",null).show()
        FitScreen.tint(this,dialog)
        dialog.getButton(-1).setOnClickListener{
            val age=ageInput.text.toString().trim().toIntOrNull()
            val height=heightInput.text.toString().trim().toIntOrNull()
            val sex=(0 until sexOptions.childCount).firstOrNull{sexOptions.getChildAt(it).id==sexOptions.checkedRadioButtonId}?:0
            val hasExisting=p.contains("age")||p.contains("height")||p.contains("sex")
            val needsEstimate=hasExisting||ageInput.text.isNotBlank()||heightInput.text.isNotBlank()||sex!=0
            if(needsEstimate){
                if(age==null||age !in 1..120){ageInput.error="Enter age from 1 to 120 years";ageInput.requestFocus();return@setOnClickListener}
                if(height==null||height !in 80..250){heightInput.error="Enter height from 80 to 250 cm";heightInput.requestFocus();return@setOnClickListener}
                if(sex==0){toast("Select sex used for estimates");return@setOnClickListener}
                p.edit().putInt("age",age).putInt("height",height).putInt("sex",sex-1).apply()
            }
            data.set("name",nameInput.text.toString().trim())
            dialog.dismiss();render()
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
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val name=data.get("name").ifBlank{"Your profile"}
        val age=p.getInt("age",0).takeIf{it>0};val height=p.getInt("height",0).takeIf{it>0}
        val sex=when(p.getInt("sex",-1)){0->"Male";1->"Female";else->null}
        val details=listOfNotNull(age?.let{"$it years"},height?.let{"$it cm"},sex).joinToString(" · ")
        card{
            profileEyebrow(this,"Personal profile")
            val identity=row().apply{setPadding(0,dp(9),0,dp(7))}
            val portrait=FrameLayout(this@MainActivity)
            val avatar=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.round(this@MainActivity,palette.elevated,60,palette.divider)
                clipToOutline=true
                val picture=java.io.File(filesDir,"profile_avatar.jpg")
                val bitmap=if(!demoSession && picture.isFile)android.graphics.BitmapFactory.decodeFile(picture.absolutePath) else null
                if(bitmap!=null)addView(ImageView(this@MainActivity).apply{setImageBitmap(bitmap);scaleType=ImageView.ScaleType.CENTER_CROP},FrameLayout.LayoutParams(-1,-1))
                else if(data.get("name").isNotBlank()){
                    val initials=name.split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
                    addView(uiText(initials,28f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
                }else addView(FitTrackUi.icon(this@MainActivity,"profile",palette.secondaryText),FrameLayout.LayoutParams(dp(36),dp(36),Gravity.CENTER))
                isClickable=true;isFocusable=true;contentDescription="Change profile photo"
                setOnClickListener{if(demoSession)Demo.blocked(this@MainActivity) else avatarPicker.launch("image/*")}
            }
            portrait.addView(avatar,FrameLayout.LayoutParams(dp(72),dp(72),Gravity.CENTER))
            val edit=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.ripple(this@MainActivity,palette.elevated,22,palette.divider)
                contentDescription="Change profile photo";isClickable=true;isFocusable=true
                addView(FitTrackUi.icon(this@MainActivity,"edit",palette.text),FrameLayout.LayoutParams(dp(16),dp(16),Gravity.CENTER))
                setOnClickListener{if(demoSession)Demo.blocked(this@MainActivity) else avatarPicker.launch("image/*")}
            }
            edit.background=android.graphics.drawable.InsetDrawable(edit.background,dp(7))
            portrait.addView(edit,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.BOTTOM or Gravity.END))
            identity.addView(portrait,LinearLayout.LayoutParams(dp(90),dp(90)).apply{marginEnd=dp(10)})
            val textBox=col().apply{
                addView(uiText(name,25f,bold=true))
                add(this,uiText(details.ifBlank{"Add your profile details"},13f,true),5)
                add(this,uiText(if(demoSession)"Demo profile" else "Stored privately on this device",12f,true),4)
                isFocusable=true;isClickable=true;setOnClickListener{editDisplayName()}
            }
            identity.addView(textBox,LinearLayout.LayoutParams(0,-2,1f))
            addView(identity)
            link(this,"Edit profile"){editDisplayName()}
        }
        card{
            profileEyebrow(this,"Physical details · for scale estimates")
            val physical=row()
            profileMetric(physical,"Age",age?.let{"$it yr"}?:"—")
            profileMetric(physical,"Height",height?.let{"$it cm"}?:"—")
            profileMetric(physical,"Sex",sex?:"—")
            add(this,physical,6)
        }
        val history=ScaleHistory.read(this).filter{it.date?.isAfter(LocalDate.now())==false}
        val chosen=listOf("Weight","Body fat","BMI")
        heading("Latest saved metrics")
        val metrics=row()
        chosen.forEach{key->
            val reading=history.firstOrNull{it.metrics.containsKey(key)}
            profileMetric(metrics,key,simpleValue(reading?.metrics?.get(key),ScaleHistory.units[key].orEmpty(),1))
        }
        add(content,metrics,5)
        if(history.isNotEmpty()){
            val dates=chosen.mapNotNull{key->history.firstOrNull{it.metrics.containsKey(key)}?.timestamp?.take(10)}.distinct()
            if(dates.isNotEmpty())caption(content,if(dates.size==1)"Saved body metrics · "+dates.first() else "Saved body metrics · mixed dates; open Trends for timestamps")
        }
        val progress=uiCard()
        val titleRow=sectionTitle("My progress","30 days"){range=30;metric="Weight";open("Analytics")}
        titleRow.setPadding(dp(12),0,dp(7),0);progress.addView(titleRow)
        val recently=history.filter{it.date?.let{d->d>=LocalDate.now().minusDays(29)&&d<=LocalDate.now()}==true && it.metrics["Weight"]!=null}
        val change=if(recently.size>=2)recently.first().metrics.getValue("Weight")-recently.last().metrics.getValue("Weight") else null
        val snap=FitTrackHabits.Snapshot(this)
        val statuses=FitTrackHabits.list(this).filter{!it.archived}.flatMap{habit->(0..29).map{offset->snap.status(habit,LocalDate.now().minusDays(offset.toLong()))}}
        val completed=statuses.count{it==FitTrackHabits.Status.COMPLETE}
        val observed=completed+statuses.count{it==FitTrackHabits.Status.MISSED}
        val consistency=if(observed>0)"${(100.0*completed/observed).toInt()}%" else "—"
        val pr=row().apply{setPadding(dp(9),0,dp(4),dp(8))}
        profileMetric(pr,"Weight change",change?.let{String.format(Locale.US,"%+.1f kg",it)}?:"—")
        profileMetric(pr,"Habit consistency",consistency)
        progress.addView(pr)
        val goalRing=row().apply{setPadding(dp(12),0,dp(12),dp(8))}
        goalRing.addView(profileRing(if(observed>0)(100.0*completed/observed).toInt() else null,"Habit","Consistency"),LinearLayout.LayoutParams(dp(100),dp(100)))
        val goalNote=col().apply{
            addView(uiText("30-day consistency",16f,bold=true))
            caption(this,if(observed>0)"$completed complete · $observed observed" else "Awaiting recorded habit outcomes")
            add(this,action("Goals & plan"){open("Goals")},6)
        }
        goalRing.addView(goalNote,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(10)})
        progress.addView(goalRing)
        add(progress,uiText("${recently.mapNotNull{it.date}.distinct().size} recorded weight days · $completed / $observed observed habit days",12f,true).apply{
            setPadding(dp(12),0,dp(12),dp(12))
        })
        add(content,progress,12)
        fun menuSection(title:String,items:List<Triple<String,String,Pair<String,()->Unit>>>) {
            heading(title)
            val panel=uiCard()
            items.forEachIndexed{i,item->
                if(i>0)uiLine(panel)
                menuRow(panel,item.first,item.second,item.third.first,item.third.second)
            }
            add(content,panel,6)
        }
        menuSection("Your account",listOf(
            Triple("profile","My profile","Name, age, height and estimate profile" to {editDisplayName()}),
            Triple("goal","Goals & plan","Targets and recorded progress" to {open("Goals")}),
            Triple("bell","Reminders","Local daily reminders" to {open("Reminders")})
        ))
        menuSection("Health & progress",listOf(
            Triple("report","Reports","Recorded weekly and monthly outcomes" to {open("Reports")}),
            Triple("insight","Insights","On-device patterns" to {open("Insights")}),
            Triple("body","3D body view","Illustrative measurement-driven model" to {launch(BodyModelActivity::class.java)}),
            Triple("tape","Body measurements","Local tape measurements" to {launch(BodyMeasurementsActivity::class.java)})
        ))
        menuSection("Device & privacy",listOf(
            Triple("sync","Devices & data sync","Review read sources and permissions" to {open("Data sync")}),
            Triple("export","Data export & backup","Private local records" to {if(demoSession)Demo.blocked(this@MainActivity) else exportLauncher.launch("FitTrack-backup.json");Unit}),
            Triple("settings","Settings","Appearance, preferences, privacy" to {open("Settings")})
        ))
    }
    private fun settings() {
        card{
            profileEyebrow(this,"Data mode")
            addView(uiText(if(demoSession)"Demo preview" else "Your records",23f,bold=true))
            caption(this,if(demoSession)"Sample records only. Reopening demo resets samples." else "Your data is kept separately on this device. Preview 91 days of sample records without touching your history.")
            link(this,if(demoSession)"End demo" else "Start demo"){
                if(busy)toast("Wait for the current refresh to finish") else Demo.switch(this@MainActivity)
            }
        }
        heading("Appearance")
        val modes=listOf("system","light","dark")
        card{
            profileEyebrow(this,"Theme")
            val mode=FitTrackTheme.mode(this@MainActivity)
            addView(uiText("${mode.replaceFirstChar{it.uppercase()}} mode",19f,bold=true))
            caption(this,"Readable, consistent colours across pages")
        }
        tabs(listOf("System","Light","Dark"),modes.indexOf(FitTrackTheme.mode(this))){FitTrackTheme.setMode(this,modes[it]);recreate()}
        caption(content,"Motion follows Android's system animator settings.")
        heading("Preferences")
        val preferences=uiCard()
        menuRow(preferences,"goal","Goals & plan","Daily targets"){open("Goals")};uiLine(preferences)
        menuRow(preferences,"check","Habit settings","Manage habits"){launch(HabitsActivity::class.java)};uiLine(preferences)
        menuRow(preferences,"bell","Reminders","Configure local notifications"){open("Reminders")};uiLine(preferences)
        menuRow(preferences,"sync","Sync permissions","Read-only access"){open("Data sync")}
        add(content,preferences,6)
        heading("Saved weight display")
        tabs(listOf("Kilograms","Pounds"),if(data.get("weight_display")=="lb")1 else 0){data.set("weight_display",if(it==1)"lb" else "kg");render()}
        caption(content,"Measure cards only. Goals, charts and stored weights use kilograms.")
        heading("Data & privacy")
        val privacy=uiCard()
        menuRow(privacy,"export","Export local data","Private JSON backup"){
            if(demoSession)Demo.blocked(this) else exportLauncher.launch("FitTrack-backup.json")
        };uiLine(privacy)
        menuRow(privacy,"sync","Restore scale & manual entries","Merge missing records only"){
            if(demoSession)Demo.blocked(this) else restorePicker.launch(arrayOf("application/json","text/plain"))
        };uiLine(privacy)
        menuRow(privacy,"measure","Scale history import / export","Preserve existing readings"){
            startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","history"))
        };uiLine(privacy)
        menuRow(privacy,"settings","Advanced scale diagnostics","Technical scale information"){
            startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","advanced"))
        }
        add(content,privacy,6)
        caption(content,"Stored on this phone. Export files include personal data. Keep them private. Health Connect access is read-only.")
    }
    private fun quickAdd() {
        chooseDay()
        val logs=data.logs().filter{it.date==day.toString()}.sortedByDescending{it.timestamp}
        heading("Manual entries")
        caption(content,"Saved only on this phone. Filter by date; imported data is not edited here.")
        if(logs.isEmpty())card{caption(this,"No manual entries recorded for this day.")}
        logs.forEach{log->card{
            addView(label(log.title,16f,bold=true))
            caption(this,describe(log));link(this,"Remove"){confirmDelete(log)}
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
    private fun entry(kind:String) {
        val fields=when(kind){"food"->linkedMapOf("calories" to "Energy (kcal)","protein" to "Protein (g)","carbs" to "Carbohydrates (g)","fat" to "Fat (g)");"water"->linkedMapOf("water" to "Water (L)");"exercise"->linkedMapOf("exerciseMinutes" to "Duration (minutes)");"sleep"->linkedMapOf("sleepHours" to "Hours");else->linkedMapOf("manualWeight" to "Weight (kg)")}
        val saved=data.logs().filter{it.kind==kind && it.date==day.toString()}
        add(content,uiText(dateLabel(day)+" · Manual entry",14f,true),10)
        if(saved.isNotEmpty())caption(content,"Latest entry · "+describe(saved.first()))
        val name=field("Name",forms.getValue(kind),false).apply{id=901}
        val inputs=fields.mapValues{field(it.value,"").apply{id=902+fields.keys.indexOf(it.key)}}
        card{
            caption(this,"Name");add(this,name,4)
            inputs.forEach{(k,f)->add(this,label(fields.getValue(k),13f,true),8);add(this,f,3)}
        }
        if(kind=="food"){
            caption(content,"Enter at least one value. Leave unknown nutrients blank.")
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
        if(subtitle!=null)caption(content,subtitle)
        if(records.isEmpty()){if(empty.isNotBlank())caption(content,empty);return}
        val panel=uiCard()
        add(content,panel,7)
        var count=5
        fun populate(){
            panel.removeAllViews()
            records.take(count).forEachIndexed{i,record->
                if(i>0)uiLine(panel)
                val line=row().apply{setPadding(dp(10),dp(8),dp(10),dp(8));minimumHeight=dp(48)}
                line.addView(label(record.first,13f,true),LinearLayout.LayoutParams(0,-2,1f))
                line.addView(label(record.second,15f,bold=true).apply{setPadding(dp(8),0,0,0)})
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
