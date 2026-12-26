package com.fittrack.healthbridge

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Workout planner uses only packaged catalog and private local records. */
class WorkoutPlannerActivity:Activity(),DemoSession {
    override val demoSession by lazy{Demo.current(baseContext)}
    override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences=super.getSharedPreferences(Demo.file(name,demoSession),mode)
    private val store by lazy{WorkoutStore(this)}
    private val data by lazy{FitTrackData(this)}
    private val palette get()=FitTrackTheme.palette(this)
    private val catalog by lazy{
        val raw=assets.open("workout/catalog.json").bufferedReader(Charsets.UTF_8).use{it.readText()}
        val json=JSONObject(raw)
        require(json.getString("commit")=="02e4fd1a676455a4a7624d8d2d96cb8e2fd59e70")
        WorkoutDomain.objects(json.getJSONArray("exercises")).map(WorkoutDomain.Exercise::from).sortedBy{it.name.lowercase(Locale.ROOT)}
            .also{require(it.size==1157&&it.map{e->e.id}.distinct().size==it.size)}
    }
    private val byId by lazy{catalog.associateBy{it.id}}
    private val thumbs=object:android.util.LruCache<String,Bitmap>(8*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val timerHandler=Handler(Looper.getMainLooper())
    private var resumed=false
    private var guide:AnimatedImageDrawable?=null
    private var guideWanted=false
    private var elapsedText:TextView?=null
    private var timerText:TextView?=null
    private var page="home"
    private var selectedRoutineId=""
    private var editingId=""
    private var editingName=""
    private var editingMoves=listOf<WorkoutDomain.Move>()
    private var fromBuilder=false
    private var detailExerciseId=""
    private var query=""
    private var muscle:String?=null
    private var equipment:String?=null
    private var limit=20
    private var activeMove=0
    private var sessionId=""
    private var historyRange=30
    private val dateFormat=DateTimeFormatter.ofPattern("EEE, d MMM yyyy",Locale.US)
    private val timerTick=object:Runnable{
        override fun run(){
            if(!resumed||page!="active")return
            store.draft()?.let{d->
                elapsedText?.text=clock(((System.currentTimeMillis()-d.startedMs).coerceAtLeast(0)/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                timerText?.text=clock(d.rest.remaining(System.currentTimeMillis()))
            }
            timerHandler.postDelayed(this,500)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        if(FitTrackTheme.isDark(this))setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        savedInstanceState?.let{b->
            page=b.getString("page","home");activeMove=b.getInt("activeMove");query=b.getString("query","")
            muscle=b.getString("muscle");equipment=b.getString("equipment");limit=b.getInt("limit",20)
            fromBuilder=b.getBoolean("fromBuilder");detailExerciseId=b.getString("detailExerciseId","")
            selectedRoutineId=b.getString("selectedRoutineId","");editingId=b.getString("editingId","");editingName=b.getString("editingName","")
            editingMoves=runCatching{WorkoutDomain.objects(org.json.JSONArray(b.getString("editingMoves","[]"))).map(WorkoutDomain.Move::from)}.getOrDefault(emptyList())
            sessionId=b.getString("sessionId","");historyRange=b.getInt("historyRange",30)
        }?:run{
            sessionId=intent.getStringExtra(EXTRA_SESSION).orEmpty()
            if(sessionId.isNotBlank())page="session"
        }
        show()
    }
    override fun onSaveInstanceState(out:Bundle){
        super.onSaveInstanceState(out)
        out.putString("page",page);out.putInt("activeMove",activeMove);out.putString("query",query)
        out.putString("muscle",muscle);out.putString("equipment",equipment);out.putInt("limit",limit)
        out.putBoolean("fromBuilder",fromBuilder);out.putString("detailExerciseId",detailExerciseId)
        out.putString("selectedRoutineId",selectedRoutineId);out.putString("editingId",editingId);out.putString("editingName",editingName)
        out.putString("editingMoves",org.json.JSONArray(editingMoves.map{it.toJson()}).toString())
        out.putString("sessionId",sessionId);out.putInt("historyRange",historyRange)
    }
    override fun onResume(){super.onResume();resumed=true;if(guideWanted)guide?.start();startTicker()}
    override fun onPause(){resumed=false;guide?.stop();timerHandler.removeCallbacks(timerTick);super.onPause()}
    override fun onDestroy(){guide?.stop();timerHandler.removeCallbacks(timerTick);thumbs.evictAll();super.onDestroy()}
    @Deprecated("Activity system callback") override fun onBackPressed(){back()}
    private fun startTicker(){timerHandler.removeCallbacks(timerTick);if(resumed&&page=="active")timerHandler.post(timerTick)}
    private fun back(){
        when(page){
            "home"->finish()
            "library"->{page=if(fromBuilder)"builder" else "home";show()}
            "detail"->{page="library";show()}
            "builder"->confirm("Discard unsaved routine changes?","Saved routines are not changed.","Discard"){page="home";show()}
            "active","history"->{page="home";show()}
            "session"->{if(intent.hasExtra(EXTRA_SESSION))finish() else {page="history";show()}}
            else->{page="home";show()}
        }
    }
    private fun dp(n:Int)=FitTrackUi.dp(this,n)
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(s:String,size:Float=15f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(this,s,size,muted,bold)
    private fun accent(s:String,size:Float=13f)=label(s,size,bold=true).apply{setTextColor(palette.accent)}
    private fun add(parent:LinearLayout,v:View,top:Int=8){parent.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)})}
    private fun card(elevated:Boolean=false)=col().apply{
        background=FitTrackUi.round(this@WorkoutPlannerActivity,if(elevated)palette.elevated else palette.surface,14,palette.divider)
        setPadding(dp(13),dp(12),dp(13),dp(12))
    }
    private fun action(s:String,primary:Boolean=false,small:Boolean=false,onTap:()->Unit)=label(s,if(small)13f else 15f,bold=true).apply{
        gravity=Gravity.CENTER;minHeight=dp(48);setPadding(dp(9),dp(8),dp(9),dp(8))
        background=FitTrackUi.ripple(this@WorkoutPlannerActivity,if(primary)palette.accent else palette.elevated,11,palette.divider)
        setTextColor(if(primary)palette.background else palette.text)
        isClickable=true;isFocusable=true;contentDescription=s;setOnClickListener{onTap()}
    }
    private fun two(a:View,b:View)=row().apply{addView(a,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(7)});addView(b,LinearLayout.LayoutParams(0,-2,1f))}
    private fun section(s:String,actionTitle:String?=null,click:(()->Unit)?=null)=row().apply{
        addView(label(s,18f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        if(actionTitle!=null&&click!=null)addView(action(actionTitle,small=true,onTap=click),LinearLayout.LayoutParams(-2,-2))
    }
    private fun divider(parent:LinearLayout){add(parent,View(this).apply{setBackgroundColor(palette.divider)},7);parent.getChildAt(parent.childCount-1).layoutParams.height=dp(1)}
    private fun textInput(hint:String,value:String="",numeric:Boolean=false)=EditText(this).apply{
        this.hint=hint;setText(value);contentDescription=hint;setTextColor(palette.text);setHintTextColor(palette.secondaryText)
        textSize=15f;typeface=FitTrackUi.sans(this@WorkoutPlannerActivity);minHeight=dp(48)
        inputType=if(numeric)InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true);setPadding(dp(12),dp(7),dp(12),dp(7))
        background=FitTrackUi.round(this@WorkoutPlannerActivity,palette.elevated,10,palette.divider)
    }
    private fun dialog(title:String,body:LinearLayout,positive:String,save:(AlertDialog)->Unit){
        body.setPadding(dp(18),dp(6),dp(18),dp(8))
        val d=AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply{isFillViewport=false;addView(body)})
            .setNegativeButton("Cancel",null).setPositiveButton(positive,null).show()
        FitScreen.tint(this,d);d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{save(d)}
    }
    private fun confirm(title:String,message:String,positive:String,ok:()->Unit){
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null).setPositiveButton(positive){_,_->ok()}.show().also{FitScreen.tint(this,it)}
    }
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    private fun saved(ok:Boolean,onSuccess:()->Unit){if(ok){setResult(RESULT_OK);onSuccess()}else toast("Could not save. Your existing records were not replaced.")}
    private fun clock(seconds:Int):String=String.format(Locale.US,"%02d:%02d",seconds/60,seconds%60)
    private fun show(){
        guide?.stop();guide=null;guideWanted=false;elapsedText=null;timerText=null;timerHandler.removeCallbacks(timerTick)
        runCatching{
            when(page){
                "home"->home()
                "library"->library()
                "detail"->detail()
                "builder"->builder()
                "active"->active()
                "history"->history()
                "session"->session()
                else->{page="home";home()}
            }
        }.onFailure{
            val body=col()
            add(body,label("Workout could not be opened",22f,bold=true))
            add(body,label("The bundled catalog or local records could not be read. Existing workout data has not been changed.",14f,true))
            add(body,action("Back to recorded activity"){finish()})
            chrome("Workout",body)
        }
        startTicker()
    }
    private fun chrome(title:String,body:LinearLayout,footer:View?=null,subtitle:String?=null){
        val root=col().apply{
            background=FitTrackTheme.pageBackground(palette);setPadding(dp(9),0,dp(9),0);clipToPadding=true
        }
        FitScreen.insets(this,root)
        root.addView(FitTrackUi.brandHeader(this))
        val titleBar=row().apply{
            setPadding(dp(6),dp(1),dp(6),dp(8))
            addView(FitTrackUi.iconButton(this@WorkoutPlannerActivity,"back","Back"){back()},LinearLayout.LayoutParams(dp(42),dp(48)))
            val text=col().apply{addView(label(title,25f,bold=true));subtitle?.let{addView(label(it,13f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})}}
            addView(text,LinearLayout.LayoutParams(0,-2,1f))
        }
        root.addView(titleBar)
        body.setPadding(dp(6),0,dp(6),dp(12))
        root.addView(ScrollView(this).apply{
            isFillViewport=false;isVerticalScrollBarEnabled=false;addView(body);FitScreen.clipScrollViewport(this)
        },LinearLayout.LayoutParams(-1,0,1f))
        footer?.let{root.addView(it,LinearLayout.LayoutParams(-1,-2).apply{setMargins(dp(6),dp(4),dp(6),dp(5))})}
        root.addView(FitTrackBottomNav.create(this),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4)})
        setContentView(root)
    }
    private fun thumb(id:String):View{
        val frame=FrameLayout(this).apply{
            background=FitTrackUi.round(this@WorkoutPlannerActivity,palette.elevated,10,palette.divider)
            clipToOutline=true
        }
        val bmp=thumbs.get(id)?:runCatching{
            assets.open("workout/media/$id.webp").use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=4})}
        }.getOrNull()?.also{thumbs.put(id,it)}
        if(bmp!=null)frame.addView(ImageView(this).apply{setImageBitmap(bmp);scaleType=ImageView.ScaleType.FIT_CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},FrameLayout.LayoutParams(-1,-1))
        else frame.addView(FitTrackUi.icon(this,"workout",palette.accent),FrameLayout.LayoutParams(dp(26),dp(26),Gravity.CENTER))
        return frame
    }
    private fun animationPanel(ex:WorkoutDomain.Exercise):LinearLayout=card(true).apply{
        addView(accent("Exercise guide"))
        val frame=FrameLayout(this@WorkoutPlannerActivity)
        val image=ImageView(this@WorkoutPlannerActivity).apply{scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Exercise illustration: "+ex.name;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES}
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        val drawable=runCatching{ImageDecoder.decodeDrawable(ImageDecoder.createSource(assets,ex.webp)){decoder,info,_->
            val size=info.size;val longest=maxOf(size.width,size.height)
            if(longest>900)decoder.setTargetSize((size.width.toDouble()*900/longest).toInt(),(size.height.toDouble()*900/longest).toInt())
        }}.getOrNull()
        if(drawable!=null)image.setImageDrawable(drawable)
        else frame.addView(label("Exercise illustration unavailable",14f,true).apply{gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-1))
        addView(frame,LinearLayout.LayoutParams(-1,dp(190)).apply{topMargin=dp(5)})
        if(drawable is AnimatedImageDrawable){
            image.contentDescription="Exercise animation · "+ex.id
            guide=drawable;drawable.repeatCount=AnimatedImageDrawable.REPEAT_INFINITE
            guideWanted=ValueAnimator.areAnimatorsEnabled()
            if(resumed&&guideWanted)drawable.start()
            lateinit var toggle:TextView
            toggle=action(if(guideWanted)"Pause animation" else "Play animation",small=true){
                guideWanted=!guideWanted
                if(guideWanted&&resumed)drawable.start()else drawable.stop()
                toggle.text=if(guideWanted)"Pause animation" else "Play animation";toggle.contentDescription=toggle.text
            };add(this,toggle,4)
        }
        add(this,label("Illustration by Laurent Wu · CC BY 4.0",11f,true),6)
    }
    private fun statRow(stats:List<Pair<String,String>>)=row().apply{
        stats.forEach{(value,title)->addView(col().apply{addView(label(value,19f,bold=true));addView(label(title,11.5f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(4)})}
    }
    private fun minutesText(v:Double)=WorkoutDomain.fmt(v)+" min"
    private fun existingDay(date:LocalDate):Pair<Double?,String>{
        val manual=data.logs().filter{it.kind=="exercise"&&it.date==date.toString()}.mapNotNull{it.values["exerciseMinutes"]}
        val cached=FitTrackSync.days(this).optJSONObject(date.toString())?.optDouble("exerciseMinutes")?.takeIf{it.isFinite()&&it>=0}
        val preferManual=!demoSession||data.logs().any{it.kind=="exercise"&&it.date==date.toString()&&!MeasureReferenceFixture.isSeedLog(it)}
        return if(manual.isNotEmpty()&&(preferManual||cached==null))manual.sum() to "Local sessions" else cached to (if(demoSession)"Sample data" else "Synced activity")
    }
    private fun home(){
        val body=col();val routines=store.routines();val d=store.draft()
        if(selectedRoutineId !in routines.map{it.id})selectedRoutineId=routines.firstOrNull()?.id.orEmpty()
        val selected=routines.firstOrNull{it.id==selectedRoutineId}
        if(d!=null){
            add(body,card(true).apply{
                addView(accent("WORKOUT IN PROGRESS"));add(this,label(d.plan.name,23f,bold=true),5)
                add(this,label("${d.entries.size} / ${d.plan.totalSets} sets logged",14f,true),6)
                add(this,action("Resume workout",true){activeMove=0;page="active";show()},10)
            },3)
        }else if(selected!=null){
            add(body,card(true).apply{
                addView(accent("READY TO TRAIN"));add(this,label(selected.name,24f,bold=true),4)
                add(this,statRow(listOf(selected.moves.size.toString() to "Exercises",selected.totalSets.toString() to "Sets",selected.estimatedMinutes.toString() to "Est. min")),12)
                add(this,action("Start workout",true){start(selected)},12)
            },3)
        }else{
            add(body,card(true).apply{
                addView(accent("READY TO TRAIN"));add(this,label("Build your first routine",23f,bold=true),6)
                add(this,label("Choose your exercises, sets and rest time, then record what you actually complete.",14f,true),8)
                add(this,action("Create routine",true){newRoutine()},12)
            },3)
        }
        add(body,section("Workout calendar","View history"){page="history";show()},14)
        add(body,card().apply{
            val today=Demo.today(this@WorkoutPlannerActivity)
            addView(label("Last 7 days",15f,bold=true))
            val days=(6 downTo 0).map{today.minusDays(it.toLong())}
            val week= row()
            days.forEach{date->
                val (value,source)=existingDay(date)
                val tile=col().apply{
                    gravity=Gravity.CENTER;background=FitTrackUi.ripple(this@WorkoutPlannerActivity,if(value!=null&&value>0)palette.elevated else palette.surface,9,if(date==today)palette.accent else palette.divider)
                    setPadding(dp(1),dp(5),dp(1),dp(5));minimumHeight=dp(53)
                    addView(label(date.dayOfWeek.name.take(1),11f,true));addView(label(date.dayOfMonth.toString(),13f,bold=true))
                    addView(label(if(value!=null&&value>0)"✓" else if(value==null)"—" else "0",14f,bold=true).apply{setTextColor(if(value!=null&&value>0)palette.success else palette.secondaryText)})
                    contentDescription=date.format(dateFormat)+": "+(value?.let{minutesText(it)+" · "+source}?:"No record")
                    isFocusable=true;isClickable=true;setOnClickListener{toast(contentDescription.toString())}
                }
                week.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(3)})
            }
            add(this,week,8);add(this,label("Checked: recorded · —: no data · 0: recorded zero",12f,true),7)
        },4)
        add(body,section("My routines","+ Create routine"){newRoutine()},14)
        if(routines.isEmpty())add(body,label("No saved routines yet. Create your own; suggested plans are not recorded as workouts.",13f,true),4)
        routines.forEach{r->
            add(body,card().apply{
                val line=row()
                line.addView(thumb(r.moves.first().exerciseId),LinearLayout.LayoutParams(dp(66),dp(66)).apply{marginEnd=dp(10)})
                line.addView(col().apply{addView(label(r.name,17f,bold=true));add(this,label("${r.moves.size} exercises · ${r.totalSets} sets",13f,true),4);add(this,accent("~${r.estimatedMinutes} min"),4)},LinearLayout.LayoutParams(0,-2,1f))
                line.addView(action("Edit",small=true){editRoutine(r)},LinearLayout.LayoutParams(-2,-2))
                addView(line)
                add(this,action(if(selectedRoutineId==r.id)"Selected routine" else "Select routine",small=true){selectedRoutineId=r.id;show()},5)
                add(this,action("Delete routine",small=true){confirm("Delete routine?","Saved session history will stay. An active workout retains its own plan.","Delete"){saved(store.deleteRoutine(r.id)){show()}}},5)
            },8)
        }
        if(routines.isEmpty()){
            add(body,section("Suggested routines"),12)
            listOf("Push Day" to listOf("barbell-bench-press","dumbbell-lateral-raise","cable-triceps-pushdown"),
                "Pull Day" to listOf("lat-pulldown","barbell-bent-over-row"),
                "Leg Day" to listOf("leg-press","seated-leg-curl")).forEach{(name,ids)->
                add(body,action("Use $name template"){editingId=WorkoutDomain.uuid();editingName=name;editingMoves=ids.mapNotNull{byId[it]?.plan()};page="builder";show()},7)
            }
        }
        add(body,action("Exercise library"){fromBuilder=false;resetLibrary();page="library";show()},10)
        add(body,action("Recorded activity · Daily / Monthly"){finish()},8)
        chrome("Workout",body,subtitle="Train with purpose. Track every set.")
    }
    private fun resetLibrary(){query="";muscle=null;equipment=null;limit=20}
    private fun newRoutine(){editingId=WorkoutDomain.uuid();editingName="New routine";editingMoves=emptyList();page="builder";show()}
    private fun editRoutine(r:WorkoutDomain.Routine){editingId=r.id;editingName=r.name;editingMoves=r.moves.toList();page="builder";show()}
    private fun library(){
        val body=col()
        val search=textInput("Search exercises",query)
        val muscleText=label(if(muscle==null)"All muscles" else WorkoutDomain.label(muscle!!),13f,bold=true)
        val gearText=label(if(equipment==null)"All equipment" else WorkoutDomain.label(equipment!!),13f,bold=true)
        val results=col()
        fun populate(){
            results.removeAllViews()
            val matches=catalog.filter{it.search(query,muscle,equipment)}
            add(results,label("${matches.size} exercises · A–Z",14f,true,true),6)
            matches.take(limit).forEach{ex->
                add(results,card().apply{
                    val line=row()
                    line.addView(thumb(ex.id),LinearLayout.LayoutParams(dp(65),dp(65)).apply{marginEnd=dp(10)})
                    val text=col().apply{
                        addView(label(ex.name,16f,bold=true))
                        add(this,label(ex.muscles.take(5).joinToString(" · "){WorkoutDomain.label(it)},12f,true),4)
                        add(this,accent((ex.equipment.ifEmpty{listOf("bodyweight")}).joinToString(" · "){WorkoutDomain.label(it)},11f),4)
                    }
                    line.addView(text,LinearLayout.LayoutParams(0,-2,1f))
                    text.isClickable=true;text.isFocusable=true;text.contentDescription="Exercise details: "+ex.name
                    text.setOnClickListener{detailExerciseId=ex.id;page="detail";show()}
                    if(fromBuilder)line.addView(action("＋",small=true){addExercise(ex)}.apply{contentDescription="Add exercise: "+ex.name},LinearLayout.LayoutParams(dp(48),dp(48)))
                    else line.addView(FitTrackUi.iconButton(this@WorkoutPlannerActivity,"chevron","View "+ex.name){detailExerciseId=ex.id;page="detail";show()},LinearLayout.LayoutParams(dp(48),dp(48)))
                    addView(line)
                },7)
            }
            if(matches.size>limit)add(results,action("Load more exercises"){limit+=20;populate()},8)
            if(matches.isEmpty())add(results,label("No matching exercises. Try a different search or filter.",14f,true),10)
            add(results,action("Catalog credits",small=true){credits()},10)
        }
        fun choose(title:String,values:List<String>,selection:String?,set:(String?)->Unit){
            val labels=listOf("All")+values.map(WorkoutDomain::label)
            AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels.toTypedArray(),selection?.let{values.indexOf(it)+1}?:0){d,w->
                set(if(w==0)null else values[w-1]);limit=20;d.dismiss();populate()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        add(body,search,3)
        val muscleButton=action(muscleText.text.toString(),small=true){choose("Filter by muscle",catalog.flatMap{it.muscles}.distinct().sorted(),muscle){muscle=it;muscleText.text=it?.let(WorkoutDomain::label)?:"All muscles";show()}}
        val gearButton=action(gearText.text.toString(),small=true){choose("Filter by equipment",(catalog.flatMap{it.equipment}+"bodyweight").distinct().sorted(),equipment){equipment=it;gearText.text=it?.let(WorkoutDomain::label)?:"All equipment";show()}}
        add(body,two(muscleButton,gearButton),7)
        add(body,results,4);populate()
        search.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){query=s?.toString().orEmpty();limit=20;populate()}
            override fun afterTextChanged(s:Editable?){}
        })
        chrome("Exercise library",body,subtitle="1,157 exercises · Stored on this phone")
    }
    private fun credits(){
        val text=assets.open("workout/attribution.txt").bufferedReader().use{it.readText()}
        AlertDialog.Builder(this).setTitle("Exercise catalog credits").setMessage(text).setPositiveButton("Done",null).show().also{FitScreen.tint(this,it)}
    }
    private fun detail(){
        val ex=byId.getValue(detailExerciseId);val body=col()
        add(body,animationPanel(ex),3)
        add(body,card().apply{
            addView(accent("PRIMARY MUSCLES"));add(this,label(ex.primary.joinToString(", "){WorkoutDomain.label(it)}.ifBlank{"Not listed"},16f,bold=true),4)
            add(this,accent("SECONDARY MUSCLES"),10);add(this,label(ex.secondary.joinToString(", "){WorkoutDomain.label(it)}.ifBlank{"Not listed"},14f),4)
            add(this,label("Equipment · "+ex.equipment.ifEmpty{listOf("bodyweight")}.joinToString(" · "){WorkoutDomain.label(it)},14f,true),10)
            add(this,label("Metrics · "+ex.measures.joinToString(" · "){WorkoutDomain.metricLabel(it)},13f,true),5)
        },10)
        add(body,section("How to perform"),13)
        ex.steps.forEachIndexed{i,s->add(body,card().apply{addView(label("${i+1}. $s",14f))},6)}
        if(ex.tips.isNotEmpty()){add(body,section("Technique tips"),13);ex.tips.forEach{add(body,label("• $it",14f,true),6)}}
        add(body,label("Illustrative exercise guidance; use a comfortable range and stop if you experience pain.",12f,true),9)
        add(body,action("Catalog credits",small=true){credits()},7)
        chrome(ex.name,body,if(fromBuilder)action("Add to routine",true){addExercise(ex)}else null)
    }
    private fun addExercise(ex:WorkoutDomain.Exercise){
        if(editingMoves.size>=100||editingMoves.sumOf{it.sets}+3>500){toast("Routine limit reached");return}
        editingMoves=editingMoves+ex.plan();page="builder";show()
    }
    private fun builder(){
        val body=col()
        val nameField=textInput("Routine name",editingName)
        nameField.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){editingName=s.toString()}
            override fun afterTextChanged(s:Editable?){}
        })
        add(body,card().apply{addView(accent("ROUTINE NAME"));add(this,nameField,5)},3)
        val estimates=runCatching{WorkoutDomain.Routine(editingId,editingName.trim(),editingMoves).estimatedMinutes}.getOrNull()
        add(body,card(true).apply{addView(statRow(listOf(editingMoves.size.toString() to "Exercises",editingMoves.sumOf{it.sets}.toString() to "Total sets",(estimates?.toString()?:"—") to "Est. min")))},9)
        add(body,section("Exercises","+ Add exercise"){fromBuilder=true;resetLibrary();page="library";show()},12)
        if(editingMoves.isEmpty())add(body,label("Add movements from the exercise library to build your plan.",14f,true),6)
        editingMoves.forEachIndexed{index,move->
            add(body,card().apply{
                val line=row()
                line.addView(thumb(move.exerciseId),LinearLayout.LayoutParams(dp(62),dp(62)).apply{marginEnd=dp(9)})
                line.addView(col().apply{addView(label(move.name,16f,bold=true));add(this,label("Tap Edit to customize",12f,true),4)},LinearLayout.LayoutParams(0,-2,1f))
                line.addView(action("Edit",small=true){editMove(index)},LinearLayout.LayoutParams(-2,-2));addView(line)
                divider(this);add(this,label("${move.sets} sets · ${move.targetsText()} · ${move.restSeconds}s rest",14f,bold=true),7)
                val controls=row()
                controls.addView(action("↑",small=true){moveRoutinePosition(index,-1)}.apply{contentDescription="Move ${move.name} up";isEnabled=index>0},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(6)})
                controls.addView(action("↓",small=true){moveRoutinePosition(index,1)}.apply{contentDescription="Move ${move.name} down";isEnabled=index<editingMoves.lastIndex},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(6)})
                controls.addView(action("Remove",small=true){editingMoves=editingMoves.filterIndexed{i,_->i!=index};show()}.apply{contentDescription="Remove ${move.name}"},LinearLayout.LayoutParams(0,-2,1f))
                add(this,controls,5)
            },7)
        }
        val save=action("Save routine",true){
            val name=editingName.trim()
            if(!WorkoutDomain.validName(name)){nameField.error="Enter a name up to 80 characters";nameField.requestFocus();return@action}
            val r=runCatching{WorkoutDomain.Routine(editingId,name,editingMoves)}.getOrElse{toast("Add at least one exercise; up to 500 sets per routine");return@action}
            saved(store.saveRoutine(r)){selectedRoutineId=r.id;page="home";show();toast("Routine saved")}
        }
        chrome("Routine builder",body,save,subtitle="Customize your training plan.")
    }
    private fun moveRoutinePosition(i:Int,delta:Int){val new=i+delta;if(new !in editingMoves.indices)return
        editingMoves=editingMoves.toMutableList().apply{add(new,removeAt(i))};show()}
    private fun editMove(index:Int){
        val old=editingMoves[index];val box=col()
        val sets=textInput("Sets",old.sets.toString(),true)
        val rest=textInput("Rest seconds",old.restSeconds.toString(),true)
        add(box,label("Sets",14f,bold=true),2);add(box,sets,3)
        val inputs=old.measures.associateWith{k->textInput(WorkoutDomain.metricLabel(k),WorkoutDomain.fmt(old.targets.getValue(k)),true).also{add(box,label(WorkoutDomain.metricLabel(k),14f,bold=true),9);add(box,it,3)}}
        add(box,label("Rest seconds",14f,bold=true),9);add(box,rest,3)
        add(box,label("Targets are only a plan, not recorded exercise results.",12f,true),6)
        dialog("Edit "+old.name,box,"Save exercise"){d->
            val n=sets.text.toString().toIntOrNull();val r=rest.text.toString().toIntOrNull()
            if(n==null||n !in 1..30){sets.error="1–30 sets";return@dialog}
            if(r==null||r !in 0..3600){rest.error="0–3600 seconds";return@dialog}
            val values=readValues(inputs)?:return@dialog
            if(editingMoves.sumOf{it.sets}-old.sets+n>500){sets.error="Routine limit 500 sets";return@dialog}
            editingMoves=editingMoves.mapIndexed{i,m->if(i==index)m.copy(sets=n,targets=values,restSeconds=r)else m};d.dismiss();show()
        }
    }
    private fun readValues(inputs:Map<String,EditText>):Map<String,Double>?{
        val values=linkedMapOf<String,Double>()
        inputs.forEach{(key,f)->
            val n=f.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(n==null||!WorkoutDomain.validValue(key,n)){f.error="Enter valid "+WorkoutDomain.metricLabel(key).lowercase(Locale.ROOT);f.requestFocus();return null};values[key]=n
        }
        return values
    }
    private fun start(r:WorkoutDomain.Routine){
        if(store.draft()!=null){page="active";show();return}
        val draft=WorkoutDomain.Draft(WorkoutDomain.uuid(),r,System.currentTimeMillis(),Demo.today(this))
        saved(store.saveDraft(draft)){activeMove=0;page="active";show()}
    }
    private fun active(){
        val d=store.draft()?:run{page="home";home();return}
        activeMove=activeMove.coerceIn(0,d.plan.moves.lastIndex)
        val move=d.plan.moves[activeMove];val body=col()
        val summary=card(true)
        val line=row()
        elapsedText=label(clock(((System.currentTimeMillis()-d.startedMs).coerceAtLeast(0)/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),24f,bold=true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        line.addView(col().apply{addView(label("ELAPSED",11f,true,true));add(this,elapsedText!!,4)},LinearLayout.LayoutParams(0,-2,1f))
        line.addView(col().apply{addView(label("PROGRESS",11f,true,true));add(this,label("${d.entries.size} / ${d.plan.totalSets} sets",21f,bold=true),4)},LinearLayout.LayoutParams(0,-2,1f))
        summary.addView(line)
        val progress=android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=d.plan.totalSets;this.progress=d.entries.size;progressTintList=android.content.res.ColorStateList.valueOf(palette.accent);contentDescription="Completed sets: ${d.entries.size} of ${d.plan.totalSets}"}
        add(summary,progress,7);add(body,summary,3)
        add(body,section(move.name),12)
        add(body,label("Exercise ${activeMove+1} / ${d.plan.moves.size} · ${WorkoutDomain.label(move.laterality)}",13f,true),3)
        byId[move.exerciseId]?.let{add(body,animationPanel(it),8)}
        add(body,card().apply{
            addView(label("Set tracker",18f,bold=true));add(this,label("Planned · "+move.targetsText(),13f,true),4)
            val sessions=store.sessions()
            for(i in 0 until move.sets){
                divider(this)
                val completed=d.entries.firstOrNull{it.moveIndex==activeMove&&it.setIndex==i}
                val prev=WorkoutDomain.previous(sessions,move.exerciseId,i)
                val item=row()
                item.addView(col().apply{
                    addView(label("Set ${i+1}",15f,bold=true))
                    add(this,label("Previous: "+(prev?.takeIf{it.values.keys==move.measures.toSet()}?.let{WorkoutDomain.setText(it,move)}?:"—"),12f,true),3)
                    if(completed!=null)add(this,label(WorkoutDomain.setText(completed,move),14f,bold=true).apply{setTextColor(palette.success)},3)
                    else add(this,label("Not logged",13f,true),3)
                },LinearLayout.LayoutParams(0,-2,1f))
                item.addView(action(if(completed==null)"Log set" else "✓ Edit",small=true){setDialog(d,activeMove,i)}.apply{contentDescription=if(completed==null)"Log set ${i+1}" else "Edit set ${i+1}"},LinearLayout.LayoutParams(-2,-2))
                add(this,item,5)
            }
            if(move.sets<30&&d.plan.totalSets<500)add(this,action("+ Add set"){saved(store.saveDraft(d.extraSet(activeMove))){show()}},6)
        },10)
        val now=System.currentTimeMillis()
        add(body,card(true).apply{
            addView(accent("REST TIMER"))
            timerText=label(clock(d.rest.remaining(now)),28f,bold=true).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
            add(this,timerText!!,4)
            val buttons=row()
            listOf("-15s" to -15,if(d.rest.running(now))"Pause" to 0 else "Resume" to 0,"+15s" to 15).forEach{(name,delta)->
                buttons.addView(action(name,small=true){
                    val current=store.draft()?:return@action;val time=System.currentTimeMillis()
                    val changed=if(delta==0){if(current.rest.running(time))current.rest.pause(time) else current.rest.resume(time)}else current.rest.adjust(time,delta)
                    saved(store.saveDraft(current.copy(rest=changed))){show()}
                },LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(4)})
            }
            add(this,buttons,6)
            add(this,action("Skip rest",small=true){val current=store.draft()?:return@action;saved(store.saveDraft(current.copy(rest=WorkoutDomain.Rest()))){show()}},5)
        },10)
        val nav=two(action("Previous exercise",small=true){if(activeMove>0){activeMove--;show()}}.apply{isEnabled=activeMove>0},
            action("Next exercise",small=true){if(activeMove<d.plan.moves.lastIndex){activeMove++;show()}}.apply{isEnabled=activeMove<d.plan.moves.lastIndex})
        add(body,nav,10)
        if(activeMove<d.plan.moves.lastIndex)add(body,label("Up next · "+d.plan.moves[activeMove+1].name,14f,true),7)
        add(body,action("Discard workout",small=true){confirm("Discard this active workout?","Only this unfinished session and its sets are removed.","Discard"){saved(store.discardDraft(d.id)){page="home";show()}}},11)
        chrome(d.plan.name,body,action("Finish workout",true){finishWorkout()},subtitle="Workout in progress")
    }
    private fun setDialog(d:WorkoutDomain.Draft,moveIndex:Int,setIndex:Int){
        val move=d.plan.moves[moveIndex];val actual=d.entries.firstOrNull{it.moveIndex==moveIndex&&it.setIndex==setIndex}
        val box=col();add(box,label("Actual values · Planned ${move.targetsText()}",13f,true),2)
        val fields=move.measures.associateWith{k->
            textInput(WorkoutDomain.metricLabel(k),actual?.values?.get(k)?.let(WorkoutDomain::fmt).orEmpty(),true).also{
                it.hint="Target ${WorkoutDomain.fmt(move.targets.getValue(k))} ${WorkoutDomain.metricUnit(k)}"
                add(box,label(WorkoutDomain.metricLabel(k),14f,bold=true),8);add(box,it,3)
            }
        }
        val dlg=AlertDialog.Builder(this).setTitle("Set ${setIndex+1} · ${move.name}").setView(ScrollView(this).apply{box.setPadding(dp(18),dp(8),dp(18),dp(8));addView(box)})
            .setNegativeButton("Cancel",null).setPositiveButton("Save set",null)
        if(actual!=null)dlg.setNeutralButton("Clear set"){_,_->val latest=store.draft()?:return@setNeutralButton;saved(store.saveDraft(latest.unrecord(moveIndex,setIndex))){show()}}
        val dialog=dlg.show();FitScreen.tint(this,dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val values=readValues(fields)?:return@setOnClickListener
            val latest=store.draft()?:return@setOnClickListener
            if(latest.id!=d.id){toast("Workout changed; reopen set");dialog.dismiss();return@setOnClickListener}
            saved(store.saveDraft(latest.record(moveIndex,setIndex,values,System.currentTimeMillis()))){dialog.dismiss();show()}
        }
    }
    private fun finishWorkout(){
        val draft=store.draft()?:return
        if(draft.entries.isEmpty()){toast("Log at least one completed set before finishing");return}
        val elapsed=((System.currentTimeMillis()-draft.startedMs).coerceAtLeast(1000)/60000.0).coerceIn(.1,1440.0)
        val field=textInput("Workout duration (minutes)",WorkoutDomain.fmt(elapsed),true)
        val box=col();add(box,label("${draft.entries.size} of ${draft.plan.totalSets} planned sets recorded.",15f,bold=true),2)
        add(box,label("Only logged sets are saved. Review the actual session duration.",14f,true),6)
        add(box,label("Duration (minutes)",14f,bold=true),8);add(box,field,4)
        dialog("Finish workout?",box,"Save workout"){dialog->
            val min=field.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(min==null||!min.isFinite()||min<=0||min>1440){field.error="Enter duration between 0 and 1440 minutes";return@dialog}
            val current=store.draft()
            if(current==null||current.id!=draft.id){toast("Workout changed; reopen it");dialog.dismiss();return@dialog}
            val completed=current.finish(Demo.timestampForDate(this,current.date),min)
            saved(store.complete(current,completed)){dialog.dismiss();sessionId=completed.id;page="session";show();toast("Workout saved")}
        }
    }
    private fun history(){
        val body=col();val cutoff=Demo.today(this).minusDays((historyRange-1).toLong())
        val all=store.sessions().filter{it.date>=cutoff&&it.date<=Demo.today(this)}
        add(body,two(action(if(historyRange==7)"7 days ✓" else "7 days",small=true){historyRange=7;show()},action(if(historyRange==30)"30 days ✓" else "30 days",small=true){historyRange=30;show()}),3)
        add(body,card(true).apply{
            addView(statRow(listOf(all.size.toString() to "Planned sessions",minutesText(all.sumOf{it.minutes}) to "Duration",all.sumOf{it.entries.size}.toString() to "Logged sets")))
            add(this,label("Recorded planner sessions only. Imported daily totals stay in recorded activity.",12f,true),8)
        },8)
        add(body,section("Completed sessions"),14)
        if(all.isEmpty())add(body,label("No completed planner sessions in this range.",14f,true),6)
        all.forEach{s->
            val title=s.plan.name+" · "+s.date.format(dateFormat)
            add(body,card().apply{
                addView(label(s.plan.name,18f,bold=true));add(this,label(s.date.format(dateFormat),13f,true),4)
                add(this,label("${s.entries.size} logged sets · ${minutesText(s.minutes)}",14f,bold=true),6)
                add(this,action("View session",small=true){sessionId=s.id;page="session";show()}.apply{contentDescription="View session: $title"},7)
            },7)
        }
        add(body,section("Exercise progress"),14)
        val exercises=all.flatMap{s->s.entries.map{e->s.plan.moves[e.moveIndex].exerciseId}}.distinct()
        if(exercises.isEmpty())add(body,label("Record sets to see your exercise trends.",14f,true),6)
        exercises.forEach{exerciseId->
            val rows=all.asReversed().flatMap{s->s.plan.moves.mapIndexedNotNull{i,m->if(m.exerciseId==exerciseId){
                val entries=s.entries.filter{it.moveIndex==i};if(entries.isNotEmpty())Triple(s.date,m,entries) else null
            }else null}}
            if(rows.isEmpty())return@forEach
            add(body,card().apply{
                addView(label(rows.last().second.name,16f,bold=true))
                rows.takeLast(5).forEach{(date,move,entries)->
                    val parts=move.measures.map{k->
                        val nums=entries.map{it.values.getValue(k)};val v=if(k=="weight")nums.maxOrNull()!! else nums.sum()
                        WorkoutDomain.fmt(v)+" "+WorkoutDomain.metricUnit(k)
                    }
                    add(this,label(date.format(DateTimeFormatter.ofPattern("d MMM",Locale.US))+" · "+entries.size+" sets · "+parts.joinToString(" · "),13f,true),5)
                }
                add(this,label("Weight: heaviest set; other metrics: recorded set totals.",11.5f,true),6)
            },8)
        }
        add(body,action("All recorded activity · Daily / Monthly"){finish()},10)
        chrome("Workout progress",body,subtitle="Your actual completed sessions")
    }
    private fun session(){
        val s=store.session(sessionId)?:run{toast("Session no longer available");page="history";history();return}
        val body=col()
        add(body,card(true).apply{
            addView(accent("COMPLETED WORKOUT"));add(this,label(s.date.format(dateFormat),14f,true),5)
            add(this,statRow(listOf(minutesText(s.minutes) to "Duration",s.entries.size.toString() to "Logged sets",s.plan.moves.size.toString() to "Planned exercises")),12)
        },3)
        s.plan.moves.forEachIndexed{i,m->
            add(body,card().apply{
                addView(label(m.name,17f,bold=true));val entries=s.entries.filter{it.moveIndex==i}
                if(entries.isEmpty())add(this,label("No sets logged",13f,true),5)
                entries.forEach{e->add(this,label("Set ${e.setIndex+1} · "+WorkoutDomain.setText(e,m),14f),6)}
            },9)
        }
        add(body,action("Delete completed session",small=true){confirm("Delete completed workout?","This removes only this session and its linked local duration record.","Delete"){saved(store.deleteSession(s.id)){page="history";show()}}},12)
        chrome(s.plan.name,body,action("Done",true){if(intent.hasExtra(EXTRA_SESSION))finish()else{page="home";show()}},subtitle="Saved session details")
    }
    companion object{const val EXTRA_SESSION="workout_session_id"}
}
