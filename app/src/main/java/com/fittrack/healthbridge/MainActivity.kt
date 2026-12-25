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
        screen = savedInstanceState?.getString("page") ?: intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf { it in listOf("Home","Measure","Quick add","Analytics","Profile") } ?: "Home"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (back.isNotEmpty()) { screen = back.removeLast(); render() }
                else if (screen != "Home") { screen = "Home"; render() }
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        render()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(FitTrackBottomNav.DESTINATION)?.takeIf{it in listOf("Home","Measure","Quick add","Analytics","Profile")}?.let{page->
            if(page=="Quick add")day=LocalDate.now()
            open(page,true)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("page",screen);outState.putString("day",day.toString()); super.onSaveInstanceState(outState) }
    override fun onResume() { super.onResume(); if (::content.isInitialized && !screen.startsWith("Log ")) render(); if (!demoSession && !busy && HealthConnectClient.getSdkStatus(this)==HealthConnectClient.SDK_AVAILABLE && (screen=="Nutrition" || System.currentTimeMillis()-syncPrefs.getLong("last_attempt",0L)>5*60*1000)) refresh() }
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
        background=FitTrackUi.ripple(this@MainActivity,palette.elevated,13,palette.divider)
        isClickable=true; isFocusable=true
        setOnClickListener { click() }
    }
    private fun button(t:String, click:()->Unit) { add(content,action(t,click),10) }
    private fun link(parent:LinearLayout,t:String,click:()->Unit) { add(parent,action(t,click),6) }
    private fun open(page:String, tab:Boolean=false) {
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
            header.addView(FitTrackUi.iconButton(this,"back","Back"){if(back.isNotEmpty()){screen=back.removeLast();render()}else open("Home",true)},LinearLayout.LayoutParams(dp(48),dp(48)))
            header.addView(uiText(if(screen=="Profile")"Profile" else screen,19f,bold=true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
            if(screen=="Profile") header.addView(FitTrackUi.iconButton(this,"settings","Settings"){open("Settings")},LinearLayout.LayoutParams(dp(48),dp(48)))
            else header.addView(View(this),LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        add(root,header)
        val scroll=ScrollView(this).apply { isFillViewport=true;isVerticalScrollBarEnabled=false;clipToPadding=false }
        content=col().apply { setPadding(dp(14),0,dp(14),dp(16)) }
        scroll.addView(content);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val navHost=col().apply{setPadding(dp(8),dp(4),dp(8),dp(5))}
        val selected=when(screen){"Timeline","Nutrition","Sleep","Reminders"->"Home";"Goals","Reports","Insights","Data sync","Settings"->"Profile";else->screen}
        navHost.addView(FitTrackBottomNav.create(this,selected){page->if(page=="Quick add"){day=LocalDate.now();open(page)}else open(page,true)})
        add(root,navHost)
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
    private fun home() {
        val today=LocalDate.now()
        val name=data.get("name").trim().substringBefore(' ')
        val hour=java.time.LocalTime.now().hour
        val greeting=when(hour){in 0..11->"Good morning";in 12..16->"Good afternoon";else->"Good evening"}
        add(content,uiText(if(name.isBlank())greeting else "$greeting, $name",23f,bold=true),5)
        add(content,uiText(dateLabel(today),13f,true),5)
        val habits=FitTrackHabits.todayItems(this)
        val done=habits.count{it.status==FitTrackHabits.Status.COMPLETE}
        val eligible=habits.count{it.status!=FitTrackHabits.Status.NO_DATA}
        val score=if(eligible>0) (100.0*done/eligible).toInt().coerceIn(0,100) else null
        val stacked=resources.configuration.run { screenWidthDp<360 || fontScale>1.15f }
        val hero=if(stacked) col() else row().apply{gravity=Gravity.TOP}
        val ring=uiCard(16).apply{
            gravity=Gravity.CENTER;setPadding(dp(6),dp(9),dp(6),dp(9))
            addView(uiText("Daily consistency",13f,false,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2))
            val ringFrame=FrameLayout(this@MainActivity)
            ringFrame.addView(FitTrackUi.Ring(this@MainActivity,score),FrameLayout.LayoutParams(-1,-1))
            val center=col().apply{
                gravity=Gravity.CENTER
                addView(uiText(score?.toString()?:"—",44f,bold=true).apply{gravity=Gravity.CENTER})
                addView(uiText(if(score==null)"No score" else "/ 100",13f,true).apply{gravity=Gravity.CENTER})
            }
            ringFrame.addView(center,FrameLayout.LayoutParams(-1,-1))
            addView(ringFrame,LinearLayout.LayoutParams(-1,0,1f))
            addView(uiText(if(score==null)"Log a habit to begin" else "$done of $eligible tracked",11f,true).apply{gravity=Gravity.CENTER;maxLines=2},LinearLayout.LayoutParams(-1,-2))
            contentDescription=if(score==null)"Daily habit consistency, no score" else "Daily habit consistency $score out of 100, not a medical score"
            isClickable=true;isFocusable=true;setOnClickListener{launch(HabitsActivity::class.java)}
        }
        val tileHeight=dp((50*resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
        val summaryHeight=4*tileHeight+dp(24)
        hero.addView(ring,if(stacked) LinearLayout.LayoutParams(-1,summaryHeight).apply{bottomMargin=dp(8)}
            else LinearLayout.LayoutParams(0,summaryHeight,1.15f).apply{marginEnd=dp(8)})
        val stack=col()
        val steps=daily(today,"steps");val calories=daily(today,"calories");val protein=daily(today,"protein");val sleep=daily(today,"sleepHours")
        val sleepText=sleep?.let{v->val mins=Math.round(v*60).toInt();"${mins/60}h ${mins%60}m"}?:"—"
        val tiles=listOf(
            measureTile("Steps",simpleValue(steps,""),if(steps==null)"No data" else data.target("steps")?.let{"/ "+simpleValue(it,"")}?: "", "steps"){metric="Steps";open("Analytics")},
            measureTile("Calories",simpleValue(calories,"kcal"),if(calories==null)"No data" else "", "nutrition"){day=today;open("Nutrition")},
            measureTile("Protein",simpleValue(protein,"g"),if(protein==null)"No data" else data.target("protein")?.let{"/ "+simpleValue(it,"g")}?: "", "protein"){day=today;open("Nutrition")},
            measureTile("Sleep",sleepText,if(sleep==null)"No data" else "", "sleep"){day=today;open("Sleep")}
        )
        tiles.forEachIndexed{i,tile->stack.addView(tile,LinearLayout.LayoutParams(-1,tileHeight).apply{if(i>0)topMargin=dp(8)})}
        hero.addView(stack,if(stacked) LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-2,1f));add(content,hero,15)
        val habitsCard=uiCard()
        val header=sectionTitle("Today's habits"+if(habits.isNotEmpty())" ($done/${habits.size})" else "","See all"){launch(HabitsActivity::class.java)}
        header.setPadding(dp(12),0,dp(5),0);habitsCard.addView(header)
        if(habits.isEmpty()) menuRow(habitsCard,"plus","Add your first habit","Create a daily routine"){launch(HabitsActivity::class.java)}
        else habits.take(5).forEach{item->
            uiLine(habitsCard)
            val r=row().apply{setPadding(dp(10),0,dp(6),0);minimumHeight=dp(48)}
            val complete=item.status==FitTrackHabits.Status.COMPLETE
            val isManual=item.mode==FitTrackHabits.Mode.MANUAL
            val statusColour=if(complete)palette.success else if(item.status==FitTrackHabits.Status.MISSED)palette.missed else palette.secondaryText
            val badge=smallIcon(habitIcon(item.mode),if(complete)palette.success else palette.secondaryText,17).apply{background=FitTrackUi.round(this@MainActivity,palette.elevated,8)}
            r.addView(badge,LinearLayout.LayoutParams(dp(31),dp(31)).apply{marginEnd=dp(8)})
            val labels=col().apply{
                addView(uiText(item.name,14f,bold=true).apply{maxLines=2})
                val detail=when(item.status){FitTrackHabits.Status.NO_DATA->"Awaiting data";FitTrackHabits.Status.MISSED->"Missed";else->if(isManual)"Manual" else "Automatic"}
                addView(uiText(detail,11f,true).apply{setPadding(0,dp(3),0,0)})
            }
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val check=FrameLayout(this).apply{
                contentDescription=if(complete)"Completed ${item.name}" else if(isManual)"Mark ${item.name} complete" else "${item.name} ${item.status.name.lowercase()}"
                val dot=FrameLayout(this@MainActivity).apply{
                    background=FitTrackUi.round(this@MainActivity,if(complete)statusColour else android.graphics.Color.TRANSPARENT,30,statusColour)
                    if(complete)addView(FitTrackUi.icon(this@MainActivity,"check",android.graphics.Color.BLACK),FrameLayout.LayoutParams(dp(14),dp(14),Gravity.CENTER))
                }
                addView(dot,FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER))
                isClickable=true;isFocusable=true;background=FitTrackUi.ripple(this@MainActivity,android.graphics.Color.TRANSPARENT,20)
                setOnClickListener{if(isManual){FitTrackHabits.toggleToday(this@MainActivity,item.id);render()}else habitDetail(item.id)}
            }
            r.addView(check,LinearLayout.LayoutParams(dp(48),dp(48)))
            labels.minimumHeight=dp(48);labels.gravity=Gravity.CENTER_VERTICAL;labels.setOnClickListener{habitDetail(item.id)};labels.isFocusable=true;habitsCard.addView(r)
        }
        add(content,habitsCard,11)
        val last=ScaleHistory.read(this).firstOrNull()
        val tracking=uiCard()
        menuRow(tracking,"measure","Weight & body composition",last?.let{simpleValue(it.metrics["Weight"],"kg",2)+" · "+it.timestamp.take(10)}?:"No saved measurement"){open("Measure")}
        uiLine(tracking);menuRow(tracking,"timeline","Daily timeline","View your activity and logs"){day=today;open("Timeline")}
        uiLine(tracking);menuRow(tracking,"sync","Data sync",if(busy)"Reading Health Connect…" else if(syncPrefs.getLong("last_sync",0)>0)"Last read "+Instant.ofEpochMilli(syncPrefs.getLong("last_sync",0)).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")) else "Check data sources"){open("Data sync")}
        add(content,tracking,11)
        add(content,uiText("Consistency reflects recorded habits, not a medical health score. Missing automatic data is excluded.",11f,true),10)
    }
    private fun measure() {
        val entries=ScaleHistory.read(this)
        add(content,SavedMetrics.panel(this),8)
        val actions=row()
        actions.addView(action("Measure now"){launch(BluetoothScanActivity::class.java)}.apply{
            setTextColor(palette.background);background=FitTrackUi.ripple(this@MainActivity,palette.accent,15)
        },LinearLayout.LayoutParams(0,-2,1.3f).apply{marginEnd=dp(8)})
        actions.addView(action("History"){startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","history"))},LinearLayout.LayoutParams(0,-2,1f))
        add(content,actions,10)
        val shortcuts=row()
        shortcuts.addView(action("3D body visualization"){launch(BodyModelActivity::class.java)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
        shortcuts.addView(action("Tape measurements"){launch(BodyMeasurementsActivity::class.java)},LinearLayout.LayoutParams(0,-2,1f))
        add(content,shortcuts,8)
        if(entries.isNotEmpty()){
            caption(content,"Composition estimates · Tap a value for reading details")
            val points=scaleDailySeries(entries,"Weight",LocalDate.now(),7)
            if(points.isNotEmpty())card{
                addView(label("Weight · 7 days",17f,bold=true))
                if(points.size>1){
                    addView(label(comparison(points,"kg"),19f,bold=true))
                    addView(Trend(points),LinearLayout.LayoutParams(-1,dp(126)))
                }else caption(this,"One recorded day · "+number(points.single().second,2)+" kg")
                caption(this,(if(demoSession)"Sample HB-411" else "HB-411")+" · ${points.size} of 7 recorded days")
            }
            button("View trends") { weightSource=0;range=7;metric="Weight";open("Analytics") }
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
    private fun timeline() {
        chooseDay()
        tabs(listOf("All","Manual","Scale","Sync"),filterIndex){filterIndex=it;render()}
        val events=mutableListOf<Triple<String,String,String>>()
        if(filterIndex in 0..1)data.logs().filter{it.date==day.toString()}.forEach{
            events.add(Triple(Instant.ofEpochMilli(it.timestamp).atZone(ZoneId.systemDefault()).toLocalTime().toString().take(5),it.title,"Manual · "+describe(it)))}
        if(filterIndex==0 || filterIndex==2)ScaleHistory.read(this).filter{it.date==day}.forEach{
            events.add(Triple(it.timestamp.drop(11).take(5),"Weight · HB-411",number(it.metrics["Weight"],2)+" kg"))}
        if(filterIndex==0 || filterIndex==3)importedMeals(day).forEach{meal->
            val time=mealTime(meal)
            if(time.isNotBlank())events.add(Triple(time,meal.optString("name").ifBlank{"Nutrition record"},writerName(meal.optString("source"),true)+" · "+(meal.optDouble("calories").takeIf{it.isFinite()}?.let{number(it,0)+" kcal"}?:mealMacros(meal))))
        }
        events.sortedBy{it.first}.forEach{(time,title,detail)->
            val line=row()
            line.addView(uiText(time,13f,true,true),LinearLayout.LayoutParams(dp(54),-2))
            val box=row().apply{
                background=FitTrackUi.round(this@MainActivity,palette.surface,15,palette.divider)
                setPadding(dp(10),dp(10),dp(12),dp(10))
                val symbol=when{title.contains("HB-411")->"measure";title=="Water"->"water";detail.contains("kcal")->"nutrition";else->"timeline"}
                addView(smallIcon(symbol,palette.text,20).apply{background=FitTrackUi.round(this@MainActivity,palette.elevated,18)},LinearLayout.LayoutParams(dp(36),dp(36)).apply{marginEnd=dp(10)})
                val copy=col().apply{addView(uiText(title,15f,bold=true));caption(this,detail)}
                addView(copy,LinearLayout.LayoutParams(0,-2,1f))
            }
            line.addView(box,LinearLayout.LayoutParams(0,-2,1f));add(content,line,8)
        }
        val totals=analyticKeys.filter{(name,key)->name!="Manual weight" && synced(day,key)!=null && (filterIndex==0 || filterIndex==3)}
        if(totals.isNotEmpty())heading("Daily totals")
        totals.forEach{(name,key)->card{addView(label(name+" · "+number(synced(day,key))+" "+unitFor(name),16f,bold=true));caption(this,source(day,key))}}
        if(events.isEmpty() && totals.isEmpty())caption(content,"No events recorded on this day.")
        primary("Add a log"){open("Quick add")}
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
        fun amount(key:String)=meal.optDouble(key).takeIf{it.isFinite()}?.let{number(it,1)+" g"}?:"—"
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
    private fun nutrition() {
        chooseDay()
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
                add(content,circle.apply{minimumHeight=dp(185)})
                add(content,macros)
            }else{
                layout.addView(circle,LinearLayout.LayoutParams(0,dp(180),1.1f));layout.addView(macros,LinearLayout.LayoutParams(0,-2,1f))
                add(content,layout)
            }
            if(hasImported && localMeals.isNotEmpty())caption(content,"Imported totals only · Manual meals listed separately")
            if(hasImported && NutritionImport.keys.any{synced(day,it)==null})caption(content,"— means a value was not shared for every record.")
            else if(!hasImported && localMeals.isNotEmpty() && NutritionImport.keys.any{daily(day,it)==null})caption(content,"— means a value was not entered for every meal.")
        }else if(!busy)card{
            addView(uiText("No meals for this day",17f,bold=true))
            caption(this,"Check Nutrition sources to connect a food tracker or add a meal manually.")
        }
        button("Enter manually"){logDialog("food")}
        if(meals.isNotEmpty())heading(if(sample)"Sample records" else "Imported records")
        meals.forEach{meal->
            card{
                val head=row()
                head.addView(uiText(meal.optString("name").ifBlank{"Nutrition record"},16f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
                head.addView(uiText(meal.optDouble("calories").takeIf{it.isFinite()}?.let{number(it,0)+" kcal"}?:"— kcal",14f,bold=true))
                addView(head)
                val mealKind=when(meal.optInt("mealType")){1->"Breakfast";2->"Lunch";3->"Dinner";4->"Snack";else->""}
                caption(this,listOf(mealKind,mealTime(meal),writerName(meal.optString("source"),true)).filter{it.isNotBlank()}.joinToString(" · "))
                caption(this,mealMacros(meal))
                meal.optJSONObject("extras")?.let{extra->
                    val keys=extra.keys().asSequence().sorted().toList()
                    if(keys.isNotEmpty())link(this,"More nutrients"){
                        val details=keys.joinToString("\n"){key->key+"   "+java.math.BigDecimal.valueOf(extra.getDouble(key)).stripTrailingZeros().toPlainString()}
                        AlertDialog.Builder(this@MainActivity).setTitle("Nutrients").setMessage(details).setPositiveButton("Close",null).show().also{FitScreen.tint(this@MainActivity,it)}
                    }
                }
            }
        }
        if(localMeals.isNotEmpty())heading("Manual meals")
        localMeals.forEach { meal -> card { addView(label(meal.title,17f,bold=true));runCatching{val file=photoFile(meal.id);if(file.isFile)addView(ImageView(this@MainActivity).apply{setImageURI(android.net.Uri.fromFile(file));contentDescription=meal.title},LinearLayout.LayoutParams(-1,dp(140)))}; caption(this,describe(meal)); link(this,"Remove meal") { confirmDelete(meal) } } }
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
    private fun goals() {
        val goalPrefs=getSharedPreferences("fittrack_goals",MODE_PRIVATE)
        card {
            addView(label("Weight target",18f,bold=true))
            val target=goalPrefs.getFloat("target",0f).toDouble().takeIf{it.isFinite()&&it>0}
            val start=goalPrefs.getFloat("start",0f).toDouble().takeIf{it.isFinite()&&it>0}
            val history=ScaleHistory.read(this@MainActivity).filter{it.date?.isAfter(LocalDate.now())==false}
            val current=compareSaved(history,"Weight",null)?.value
            caption(this,if(target!=null) "${number(target)} kg · latest ${number(current)} kg" else "No target set")
            val weightProgress=recordedWeightProgress(start,current,target)
            if(weightProgress!=null){
                caption(this,"Start ${number(start)} kg · ${number(weightProgress.remainingKg)} kg from target")
                addView(uiText("Distance reduced · ${weightProgress.percent}%",15f,bold=true))
                addView(ProgressBar(this@MainActivity,null,android.R.attr.progressBarStyleHorizontal).apply{
                    progressTintList=android.content.res.ColorStateList.valueOf(palette.accent);max=100;progress=weightProgress.percent
                })
                if(weightProgress.furtherAway)caption(this,"Current weight is further from the target than the starting weight.")
            }else if(target!=null && start!=null && current!=null){
                caption(this,"Starting weight matched the target · ${number(kotlin.math.abs(current-target))} kg from target")
            }else if(target!=null)caption(this,"A recorded starting and current weight are needed for progress.")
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
        listOf("steps" to "Steps","calories" to "Energy (kcal)","protein" to "Protein (g)","sleepHours" to "Sleep (hours)","water" to "Water (L)").forEach { (key,title)->card { addView(label(title,18f,bold=true)); val v=daily(LocalDate.now(),key);val target=data.target(key);caption(this,"Today ${number(v)} · Target ${number(target)}"); if(v!=null && target!=null)addView(ProgressBar(this@MainActivity,null,android.R.attr.progressBarStyleHorizontal).apply{progressTintList=android.content.res.ColorStateList.valueOf(palette.accent);max=100;progress=(v/target*100).toInt().coerceIn(0,100)}); link(this,"Set target"){valueDialog("$title target",target?.toString().orEmpty()){n->if(n>0){data.set("goal_"+key,n.toString());render()}else toast("Target must be positive")}} } }
    }
    private fun reports() {
        tabs(listOf("Weekly","Monthly"),if(range==7)0 else 1){range=if(it==0)7 else 30;render()}
        val n=if(range==7)7 else 30
        val end=LocalDate.now()
        val start=end.minusDays(n-1L)
        val fmt=DateTimeFormatter.ofPattern("d MMM")
        caption(content,"Last $n days · "+start.format(fmt)+" – "+end.format(fmt))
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
        if(recorded.isEmpty() && summary.percentage==null)caption(content,"This period has no recorded outcomes. Add a log or refresh data sync.")
        else{
            card{
                addView(label(if(n==7)"Weekly highlights" else "Monthly highlights",17f,bold=true))
                if(sourceName!=null){
                    val weights=recorded.getValue(sourceName)
                    val source=if(sourceName=="Weight")"HB-411" else sourceName
                    if(weights.size>1)addView(label(source+" · "+comparison(weights,"kg"),16f))
                    else caption(this,"$source · one recorded day")
                }
                summary.percentage?.let{addView(label("Habit completion · $it%",16f));caption(this,"${summary.complete} complete · ${summary.missed} missed · unknowns excluded")}
                recorded["Steps"]?.let{points->data.target("steps")?.let{goal->
                    caption(this,"Step goal met on ${points.count{it.second>=goal}} of ${points.size} recorded days")
                }}
            }
            if(recorded.isNotEmpty())card{
                addView(label("Daily averages",17f,bold=true))
                recorded.forEach{(name,points)->
                    uiLine(this)
                    val line=row().apply{minimumHeight=dp(46)}
                    val icon=when(name){"Steps"->"steps";"Sleep"->"sleep";"Protein intake"->"protein";"Calories"->"nutrition";else->"measure"}
                    line.addView(smallIcon(icon,palette.secondaryText,17),LinearLayout.LayoutParams(dp(28),dp(30)))
                    val desc=col().apply{
                        addView(uiText(if(name=="Weight")"Weight · HB-411" else name,14f,bold=true))
                        addView(uiText("${points.size} of $n days",11f,true))
                    }
                    line.addView(desc,LinearLayout.LayoutParams(0,-2,1f))
                    line.addView(uiText(number(points.map{it.second}.average())+" "+unitFor(name),16f,bold=true))
                    addView(line)
                }
            }
        }
        caption(content,"Only recorded days are averaged. Choose a weight source in Analytics. If it has no records, the first available source is shown.")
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
            val title=row()
            title.addView(smallIcon("insight",palette.accent,20),LinearLayout.LayoutParams(dp(32),dp(34)))
            title.addView(uiText("Your insights",18f,bold=true));addView(title)
            addView(label("Weight trend",15f,bold=true))
            val weightLabel=if(weightName=="Weight")"HB-411" else weightName
            caption(this,when{
                points.size>1->weightLabel+" · "+comparison(points,"kg")+" across ${points.size} recorded days"
                points.size==1->weightLabel+" · "+number(points.first().second)+" kg on "+dateLabel(points.first().first)
                else->"Choose a recorded weight source in Analytics or log your weight."
            })
            metrics.forEach{(name,key,rows)->
                uiLine(this)
                val target=data.target(key)
                val summary=if(insightDays==1)"Today" else "Average · ${rows.size} of $insightDays days"
                addView(label(name+"   "+number(rows.map{it.second}.average())+" "+unitFor(name),15f,bold=true))
                caption(this,summary+when{
                    target==null->""
                    key=="calories"->" · Budget "+number(target,0)+" kcal"
                    else->" · Goal met on ${rows.count{it.second>=target}}/${rows.size} days"
                })
            }
        }
        heading("Actions for today")
        group(Triple("check","Review habits",{launch(HabitsActivity::class.java)}),Triple("goal","Adjust goals",{open("Goals")}))
        caption(content,"Offline summaries based on recorded days. Missing values are excluded.")
    }
    private fun reminders() {
        val sample=Demo.enabled(this)
        val names=listOf("Weigh-in","Habit check","Meal logging","Sleep log","Water","Workout")
        val icons=listOf("measure","check","nutrition","sleep","water","steps")
        if(sample)caption(content,"Demo reminders are examples. No notifications will be scheduled.")
        val panel=uiCard()
        names.forEachIndexed{i,name->
            val time=data.get("reminder_"+name)
            val enabled=time.isNotBlank()
            fun editTime(){
                if(sample){Demo.blocked(this@MainActivity);return}
                val parts=time.split(":")
                android.app.TimePickerDialog(this@MainActivity,{_,h,m->
                    if(ReminderReceiver.schedule(this@MainActivity,name,h,m)){
                        data.set("reminder_"+name,"%02d:%02d".format(Locale.US,h,m));render()
                    }else toast("Enable notifications in Settings and retry")
                },parts.firstOrNull()?.toIntOrNull()?:8,parts.getOrNull(1)?.toIntOrNull()?:0,true).show()
            }
            if(i>0)uiLine(panel)
            val line=row().apply{setPadding(dp(12),dp(8),dp(10),dp(8))}
            line.addView(smallIcon(icons[i],palette.text,21),LinearLayout.LayoutParams(dp(32),dp(36)))
            val textBlock=col().apply{
                minimumHeight=dp(52);gravity=Gravity.CENTER_VERTICAL
                addView(uiText(name,16f,bold=true))
                caption(this,if(enabled)"Daily · $time" else "Set daily reminder")
                setOnClickListener{editTime()};isFocusable=true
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
        add(content,panel,12)
        caption(content,"Tap a row to choose the local time. Delivery can vary with battery settings.")
        if(!sample && android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            primary("Allow notifications"){requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),20)}
        }
        group(Triple("check","Habit reminders",{launch(HabitsActivity::class.java)}))
    }
    private fun sync() {
        val availability=runCatching{JSONObject(syncPrefs.getString("availability","{}"))}.getOrDefault(JSONObject())
        card{
            addView(uiText("Health Connect",19f,bold=true))
            caption(this,data.get("sync_status","Not synced"))
            val last=syncPrefs.getLong("last_sync",0)
            if(!demoSession && last>0)caption(this,"Last read · "+Instant.ofEpochMilli(last).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")))
            if(!demoSession){
                availability.keys().forEach{key->
                    val state=availability.optString(key)
                    if(state!="ok")caption(this,key.replaceFirstChar{it.uppercase()}+" · "+state)
                }
                link(this,"Review permissions"){
                    if(HealthConnectClient.getSdkStatus(this@MainActivity)==HealthConnectClient.SDK_AVAILABLE)permissionLauncher.launch(FitTrackSync.permissions)
                    else toast("Health Connect unavailable")
                }
                link(this,"Refresh records"){refresh()}
            }
        }
        val sources=uiCard()
        menuRow(sources,"nutrition","Nutrition",if(demoSession)"Sample meals" else NutritionImport.statusLabel(availability.optString("nutrition"))){open("Nutrition")}
        uiLine(sources)
        menuRow(sources,"measure","HB-411",ScaleHistory.read(this).firstOrNull()?.let{"Saved "+it.timestamp}?:"No saved readings"){open("Measure")}
        add(content,sources,10)
        if(!demoSession){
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
                addView(label("Recorded Health Connect sources",16f,bold=true))
                observed.forEach{(title,date,raw)->
                    val names=raw.split(',').map{it.trim()}.filter{it.isNotEmpty()}
                        .map{writerName(it,true)}.distinct().joinToString(", ")
                    addView(uiText(title+" · "+names,14f,bold=true))
                    caption(this,date.format(DateTimeFormatter.ofPattern("d MMM yyyy")))
                }
                caption(this,"Latest cached day for each metric · not live connection status")
            }
            caption(content,"Steps use Health Connect's system priority. Choose a food writer in Nutrition sources or a weight series in Analytics.")
            heading("Food tracker setup")
            caption(content,"In Health Connect, check which apps can write nutrition. If SnapCalorie appears, allow writing there and reading in FitTrack.")
            button("Nutrition sources"){nutritionSources()}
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
        val field=EditText(this).apply{setText(data.get("name"));hint="Display name";setSingleLine(true)}
        AlertDialog.Builder(this).setTitle("Display name").setView(field).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->data.set("name",field.text.toString().trim());render()}.show().also{FitScreen.tint(this,it)}
    }
    private fun profileMetric(parent:LinearLayout,title:String,value:String) {
        val box=uiCard(12).apply {
            gravity=Gravity.CENTER;setPadding(dp(7),dp(11),dp(7),dp(11))
            addView(uiText(value,19f,bold=true).apply{gravity=Gravity.CENTER})
            addView(uiText(title,12f,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(5),0,0)})
        }
        parent.addView(box,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(5)})
    }
    private fun profile() {
        val p=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val name=data.get("name").ifBlank{"Your profile"}
        val age=p.getInt("age",0).takeIf{it>0};val height=p.getInt("height",0).takeIf{it>0}
        val details=listOfNotNull(age?.let{"$it years"},height?.let{"$it cm"},if(p.contains("sex"))if(p.getInt("sex",0)==0)"Male" else "Female" else null).joinToString(" · ")
        val identity=col().apply{
            gravity=Gravity.CENTER;setPadding(dp(10),dp(5),dp(10),dp(14))
            val portrait=FrameLayout(this@MainActivity)
            val avatar=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.round(this@MainActivity,palette.elevated,60,palette.divider)
                clipToOutline=true
                val picture=java.io.File(filesDir,"profile_avatar.jpg")
                val bitmap=if(!demoSession && picture.isFile)android.graphics.BitmapFactory.decodeFile(picture.absolutePath) else null
                if(bitmap!=null)addView(ImageView(this@MainActivity).apply{setImageBitmap(bitmap);scaleType=ImageView.ScaleType.CENTER_CROP},FrameLayout.LayoutParams(-1,-1))
                else if(data.get("name").isNotBlank()) {
                    val initials=name.split(Regex("\\s+")).take(2).joinToString(""){it.take(1).uppercase()}
                    addView(uiText(initials,30f,bold=true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
                } else addView(FitTrackUi.icon(this@MainActivity,"profile",palette.secondaryText),FrameLayout.LayoutParams(dp(43),dp(43),Gravity.CENTER))
                isClickable=true;isFocusable=true;contentDescription="Change profile photo";setOnClickListener{if(demoSession)Demo.blocked(this@MainActivity) else avatarPicker.launch("image/*")}
            }
            portrait.addView(avatar,FrameLayout.LayoutParams(dp(88),dp(88),Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            val edit=FrameLayout(this@MainActivity).apply{
                background=FitTrackUi.ripple(this@MainActivity,palette.elevated,18,palette.divider);contentDescription="Change profile photo";isClickable=true;isFocusable=true
                addView(FitTrackUi.icon(this@MainActivity,"edit",palette.text),FrameLayout.LayoutParams(dp(16),dp(16),Gravity.CENTER))
                setOnClickListener{if(demoSession)Demo.blocked(this@MainActivity) else avatarPicker.launch("image/*")}
            }
            edit.background=android.graphics.drawable.InsetDrawable(edit.background,dp(5))
            portrait.addView(edit,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.BOTTOM or Gravity.END))
            addView(portrait,LinearLayout.LayoutParams(dp(108),dp(99)))
            addView(uiText(name,23f,bold=true).apply{gravity=Gravity.CENTER;minimumHeight=dp(48);setOnClickListener{editDisplayName()}})
            addView(uiText(details.ifBlank{"Add your profile details"},13f,true).apply{gravity=Gravity.CENTER})
        }
        add(content,identity)
        val history=ScaleHistory.read(this)
        val metrics=row()
        profileMetric(metrics,"Weight",simpleValue(history.firstOrNull{it.metrics.containsKey("Weight")}?.metrics?.get("Weight"),"kg",1))
        profileMetric(metrics,"Body fat",simpleValue(history.firstOrNull{it.metrics.containsKey("Body fat")}?.metrics?.get("Body fat"),"%",1))
        profileMetric(metrics,"BMI",simpleValue(history.firstOrNull{it.metrics.containsKey("BMI")}?.metrics?.get("BMI"),"",1))
        add(content,metrics,2)
        if(history.isNotEmpty()){val dates=listOf("Weight","Body fat","BMI").mapNotNull{key->history.firstOrNull{it.metrics.containsKey(key)}?.timestamp?.take(10)}.distinct();add(content,uiText(if(dates.size==1)"Saved body metrics · "+dates.first() else "Saved body metrics · mixed dates; open Measure for timestamps",10f,true).apply{gravity=Gravity.CENTER;setOnClickListener{open("Measure")}},5)}
        val progress=uiCard()
        val titleRow=sectionTitle("My progress","30 days"){range=30;metric="Weight";open("Analytics")}
        titleRow.setPadding(dp(12),0,dp(7),0);progress.addView(titleRow)
        val recently=history.filter{it.date?.let{d->d>=LocalDate.now().minusDays(29)&&d<=LocalDate.now()}==true}
        val change=if(recently.size>=2)recently.first().metrics.getValue("Weight")-recently.last().metrics.getValue("Weight") else null
        val snap=FitTrackHabits.Snapshot(this)
        val statuses=FitTrackHabits.list(this).filter{!it.archived}.flatMap{habit->(0..29).map{offset->snap.status(habit,LocalDate.now().minusDays(offset.toLong()))}}
        val completed=statuses.count{it==FitTrackHabits.Status.COMPLETE}
        val observed=completed+statuses.count{it==FitTrackHabits.Status.MISSED}
        val consistency=if(observed>0)"${(100.0*completed/observed).toInt()}%" else "—"
        val pr=row().apply{setPadding(dp(8),0,dp(3),dp(8))}
        profileMetric(pr,"Weight change",change?.let{String.format(Locale.US,"%+.1f kg",it)}?:"—")
        profileMetric(pr,"Habit consistency",consistency)
        progress.addView(pr);add(content,progress,12)
        val account=uiCard()
        val menu:List<Triple<String,String,()->Unit>> = listOf(
            Triple("profile","My profile",{editDisplayName()}),
            Triple("goal","Goals & plan",{open("Goals")}),
            Triple("report","Reports",{open("Reports")}),
            Triple("sync","Devices & data sync",{open("Data sync")}),
            Triple("export","Data export & backup",{if(demoSession)Demo.blocked(this@MainActivity) else exportLauncher.launch("FitTrack-backup.json")}),
            Triple("insight","Insights",{open("Insights")}),
            Triple("body","3D body view",{launch(BodyModelActivity::class.java)}),
            Triple("tape","Body measurements",{launch(BodyMeasurementsActivity::class.java)}),
            Triple("measure","Edit scale profile",{startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","profile"))}),
            Triple("bell","Reminders",{open("Reminders")}),
            Triple("settings","Settings",{open("Settings")})
        )
        menu.forEachIndexed{i,item->if(i>0)uiLine(account);menuRow(account,item.first,item.second,click=item.third)}
        add(content,account,12)
    }
    private fun settings() {
        primary(if(demoSession)"End demo" else "Start demo"){
            if(busy)toast("Wait for the current refresh to finish") else Demo.switch(this)
        }
        caption(content,if(demoSession)"Sample records only. Reopening demo resets samples." else "Preview 91 days of sample records. Your data stays separate.")

        heading("Appearance")
        val modes=listOf("system","light","dark")
        tabs(listOf("System","Light","Dark"),modes.indexOf(FitTrackTheme.mode(this))){FitTrackTheme.setMode(this,modes[it]);recreate()}
        heading("Preferences")
        group(Triple("goal","Goals & plan",{open("Goals")}),Triple("check","Habit settings",{launch(HabitsActivity::class.java)}),Triple("bell","Reminders",{open("Reminders")}),Triple("sync","Sync permissions",{open("Data sync")}))
        heading("Saved weight display")
        tabs(listOf("Kilograms","Pounds"),if(data.get("weight_display")=="lb")1 else 0){data.set("weight_display",if(it==1)"lb" else "kg");render()}
        caption(content,"Measure cards only. Goals, charts and stored weights use kilograms.")
        heading("Data & privacy")
        group(Triple("export","Export local data",{if(demoSession)Demo.blocked(this@MainActivity) else exportLauncher.launch("FitTrack-backup.json")}),Triple("sync","Restore scale & manual entries",{if(demoSession)Demo.blocked(this@MainActivity) else restorePicker.launch(arrayOf("application/json","text/plain"))}),Triple("measure","Scale history import / export",{startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","history"))}),Triple("settings","Advanced scale diagnostics",{startActivity(Intent(this,BluetoothScanActivity::class.java).putExtra("section","advanced"))}))
        caption(content,"Stored on this phone. Export files include personal data. Keep them private. Health Connect access is read-only.")
    }
    private fun quickAdd() {
        add(content,uiText(dateLabel(day),14f,true),8)
        group(Triple("nutrition","Meal",{open("Nutrition")}),Triple("water","Water",{logDialog("water")}),Triple("steps","Workout",{logDialog("exercise")}),Triple("sleep","Sleep",{logDialog("sleep")}),Triple("measure","Manual weight",{logDialog("weight")}))
        group(Triple("check","Habit",{launch(HabitsActivity::class.java)}),Triple("tape","Tape measurement",{launch(BodyMeasurementsActivity::class.java)}),Triple("pulse","Scale reading",{launch(BluetoothScanActivity::class.java)}))
        val logs=data.logs().filter{it.date==day.toString()}
        if(logs.isNotEmpty())heading("Manual entries")
        logs.forEach{log->card{addView(label(log.title,16f,bold=true));caption(this,describe(log));link(this,"Remove"){confirmDelete(log)}}}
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
        if(kind=="weight")caption(content,"Manual weight is tracked separately from completed HB-411 readings.")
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
            screen=back.removeLastOrNull()?:"Quick add";render(true);toast("Saved on this phone")
        }
    }
    private fun confirmDelete(log:LocalLog) { AlertDialog.Builder(this).setTitle("Remove "+log.title+"?").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->data.removeLog(log.id);if(log.kind=="food")runCatching{photoFile(log.id).delete()};render()}.show() }
    private fun backup():JSONObject {
        val result=JSONObject().put("schema",1)
        listOf("hb411_history","hb411_profile","fittrack_body_measurements","fittrack_goals","fittrack_appearance","fittrack_local_v3","fittrack_sync","fittrack_habits").forEach { name -> result.put(name,JSONObject(getSharedPreferences(name,MODE_PRIVATE).all)) }
        return result
    }
}
