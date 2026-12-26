package com.fittrack.healthbridge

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

/** Offline catalog and private local records; public exercise animations downloaded on demand. */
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
    private val mediaManager by lazy{WorkoutMediaManager.get(this)}
    private var guideLease:WorkoutMediaCache.Lease?=null
    private var guideGeneration=0L
    private fun releaseGuide(){guideGeneration++;guide?.stop();guide=null;guideLease?.let{mediaManager.release(it)};guideLease=null}
    private var zoomGuide:AnimatedImageDrawable?=null
    private var zoomDialog:android.app.Dialog?=null
    private var guideWanted=false
    private var elapsedText:ClockValueView?=null
    private var timerText:ClockValueView?=null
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
    private var historyDate:LocalDate?=null
    private val dateFormat=DateTimeFormatter.ofPattern("EEE, d MMM yyyy",Locale.US)
    private val timerTick=object:Runnable{
        override fun run(){
            if(!resumed||page!="active")return
            store.draft()?.let{d->
                val now=System.currentTimeMillis()
                elapsedText?.updateValue(exerciseClockText(d,now))
                timerText?.updateValue(restClockText(d,now))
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
            sessionId=b.getString("sessionId","");historyDate=b.getString("historyDate")?.let{runCatching{LocalDate.parse(it)}.getOrNull()}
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
        out.putString("sessionId",sessionId);out.putString("historyDate",historyDate?.toString())
    }
    override fun onResume(){super.onResume();resumed=true;if(guideWanted)(zoomGuide?:guide)?.start();startTicker()}
    override fun onPause(){resumed=false;guide?.stop();zoomGuide?.stop();timerHandler.removeCallbacks(timerTick);super.onPause()}
    override fun onDestroy(){resumed=false;zoomGuide?.stop();zoomDialog?.dismiss();releaseGuide();timerHandler.removeCallbacks(timerTick);thumbs.evictAll();super.onDestroy()}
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
    private fun label(s:String,size:Float=15f,muted:Boolean=false,bold:Boolean=false)=FitTrackUi.label(this,s,size,muted,bold).apply{
        // Mirror MainActivity.s24Text: common app chrome/body typography, preserving large numeric styles.
        includeFontPadding=false;setPadding(0,0,0,0)
        if(size<=18f)typeface=android.graphics.Typeface.create("sans-serif",if(bold)android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }
    private fun pageTitle(s:String)=label(s,30f).apply{
        typeface=FitTrackUi.editorial(this@WorkoutPlannerActivity)
    }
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
        textSize=15f;minHeight=dp(48)
        inputType=if(numeric)InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true);typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL);setPadding(dp(12),dp(7),dp(12),dp(7))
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
        releaseGuide();guideWanted=false;elapsedText=null;timerText=null;timerHandler.removeCallbacks(timerTick)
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
            add(body,action("Back"){finish()})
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
            val text=col().apply{addView(pageTitle(title));subtitle?.let{addView(label(it,12f,true),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(3)})}}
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
    private fun thumbnailBitmap(id:String):Bitmap?=thumbs.get(id)?:runCatching{
        require(WorkoutMediaProtocol.exerciseRegex.matches(id))
        assets.open("workout/thumbs/$id.webp").use{BitmapFactory.decodeStream(it)}
    }.getOrNull()?.also{thumbs.put(id,it)}
    private fun thumb(id:String):View{
        val frame=FrameLayout(this).apply{
            background=FitTrackUi.round(this@WorkoutPlannerActivity,palette.elevated,10,palette.divider)
            clipToOutline=true
        }
        val bmp=thumbnailBitmap(id)
        if(bmp!=null)frame.addView(ImageView(this).apply{
            setImageBitmap(bmp);scaleType=ImageView.ScaleType.FIT_CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            WorkoutBlueprintTone.apply(this,FitTrackTheme.isDark(this@WorkoutPlannerActivity),palette.elevated)
        },FrameLayout.LayoutParams(-1,-1))
        else frame.addView(FitTrackUi.icon(this,"workout",palette.accent),FrameLayout.LayoutParams(dp(26),dp(26),Gravity.CENTER))
        return frame
    }
    private fun animationPanel(ex:WorkoutDomain.Exercise):LinearLayout=card(true).apply{
        val header=row()
        header.addView(accent("Exercise guide"),LinearLayout.LayoutParams(0,-2,1f))
        addView(header)
        val frame=FrameLayout(this@WorkoutPlannerActivity).apply{setBackgroundColor(palette.elevated)}
        val image=ImageView(this@WorkoutPlannerActivity).apply{
            scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="Exercise thumbnail · "+ex.id
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            thumbnailBitmap(ex.id)?.let{setImageBitmap(it)}
            WorkoutBlueprintTone.apply(this,FitTrackTheme.isDark(this@WorkoutPlannerActivity),palette.elevated)
        }
        frame.addView(image,FrameLayout.LayoutParams(-1,-1))
        addView(frame,LinearLayout.LayoutParams(-1,dp(216)).apply{topMargin=dp(3)})
        val status=label("Loading exercise animation…",12f,true)
        status.contentDescription="Animation loading"
        add(this,status,3)
        val owner=this
        val epoch=guideGeneration
        lateinit var retry:View
        fun load(){
            if(epoch!=guideGeneration||isDestroyed)return
            retry.visibility=View.GONE
            status.visibility=View.VISIBLE;status.text="Loading exercise animation…";status.contentDescription="Animation loading"
            mediaManager.request(ex.id){result->
                // A different screen/session may have opened while the public
                // request was pending; never attach that result to its views.
                if(epoch!=guideGeneration||isDestroyed||isFinishing){
                    result.getOrNull()?.let{mediaManager.release(it)}
                    return@request
                }
                val lease=result.getOrNull()
                val drawable=lease?.let{runCatching{
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(it.file)){decoder,info,_->
                        val size=info.size;val longest=maxOf(size.width,size.height)
                        if(longest>900)decoder.setTargetSize((size.width.toDouble()*900/longest).toInt(),(size.height.toDouble()*900/longest).toInt())
                    }
                }.getOrNull()} as? AnimatedImageDrawable
                if(lease==null||drawable==null){
                    lease?.let{mediaManager.release(it)}
                    status.text="Animation unavailable. The illustration and workout logging are available offline; connect to download."
                    status.contentDescription="Animation unavailable offline"
                    retry.visibility=View.VISIBLE
                }else{
                    guideLease?.let{mediaManager.release(it)};guideLease=lease
                    image.setImageDrawable(drawable);image.contentDescription="Exercise animation · "+ex.id
                    guide=drawable;drawable.repeatCount=AnimatedImageDrawable.REPEAT_INFINITE
                    guideWanted=true
                    if(resumed)drawable.start()
                    status.visibility=View.GONE
                    val control=playbackIcon{
                        guideWanted=!guideWanted
                        if(guideWanted&&resumed)drawable.start()else drawable.stop()
                    }
                    header.addView(control,LinearLayout.LayoutParams(dp(48),dp(48)))
                    image.isClickable=true;image.isFocusable=true;image.setOnClickListener{openGuideZoom(ex,control)}
                }
            }
        }
        retry=action("Retry animation",small=true){load()}
        retry.visibility=View.GONE
        add(owner,retry,3)
        add(this,label("Illustration by Laurent Wu · CC BY 4.0",10.5f,true).apply{
            gravity=Gravity.CENTER_VERTICAL;minHeight=dp(40)
            contentDescription="Illustration by Laurent Wu · CC BY 4.0 · View license and source"
            isFocusable=true;isClickable=true;setOnClickListener{credits()}
        },2)
        // No network requests from lists, thumbnails or completed records.
        // Only the currently opened exercise guide may request public artwork.
        load()
    }
    private fun refreshPlaybackIcon(control:FrameLayout){
        control.contentDescription=if(guideWanted)"Pause animation" else "Play animation"
        control.getChildAt(0)?.invalidate()
    }
    private fun playbackIcon(onTap:()->Unit)=FrameLayout(this).apply{
        val glyph=object:View(this@WorkoutPlannerActivity){
            override fun onDraw(canvas:android.graphics.Canvas){
                super.onDraw(canvas);val scale=minOf(width,height)/24f
                val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{color=palette.accent}
                canvas.save();canvas.translate((width-24*scale)/2f,(height-24*scale)/2f);canvas.scale(scale,scale)
                if(guideWanted){
                    canvas.drawRoundRect(7f,5f,10f,19f,1f,1f,pen);canvas.drawRoundRect(14f,5f,17f,19f,1f,1f,pen)
                }else{
                    val triangle=android.graphics.Path().apply{moveTo(8f,4f);lineTo(20f,12f);lineTo(8f,20f);close()}
                    canvas.drawPath(triangle,pen)
                }
                canvas.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        background=FitTrackUi.ripple(this@WorkoutPlannerActivity,android.graphics.Color.TRANSPARENT,22)
        isFocusable=true;isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(glyph,FrameLayout.LayoutParams(dp(23),dp(23),Gravity.CENTER))
        refreshPlaybackIcon(this)
        setOnClickListener{onTap();refreshPlaybackIcon(this)}
    }
    /** Full-screen guide owns exactly one active decoder; it does not rebuild
     * the underlying workout page or suspend either workout stopwatch. */
    private fun openGuideZoom(ex:WorkoutDomain.Exercise,mainControl:FrameLayout){
        if(zoomDialog!=null)return
        guide?.stop()
        val source=guideLease?.file?:run{toast("Download animation first");return}
        val decoded=runCatching{ImageDecoder.decodeDrawable(ImageDecoder.createSource(source)){decoder,info,_->
            val size=info.size;val maxSide=maxOf(size.width,size.height)
            if(maxSide>1600)decoder.setTargetSize((size.width.toDouble()*1600/maxSide).toInt(),(size.height.toDouble()*1600/maxSide).toInt())
        }}.getOrNull() as? AnimatedImageDrawable
        if(decoded==null){if(resumed&&guideWanted)guide?.start();toast("Full-screen guide unavailable");return}
        decoded.repeatCount=AnimatedImageDrawable.REPEAT_INFINITE
        val modal=android.app.Dialog(this)
        modal.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);modal.setCancelable(true);modal.setCanceledOnTouchOutside(false)
        zoomGuide=decoded;zoomDialog=modal
        val layout=col().apply{setBackgroundColor(palette.background);setPadding(dp(9),dp(6),dp(9),dp(10))}
        val header=row()
        header.addView(FitTrackUi.iconButton(this,"back","Close zoom"){modal.dismiss()},LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(label(ex.name,19f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
        val darkBlueprint=FitTrackTheme.isDark(this)&&WorkoutBlueprintTone.supported()
        val viewer=GuideZoomView(this,darkBlueprint,palette.elevated).apply{
            setImageDrawable(decoded);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES;isFocusable=true
            contentDescription="Fullscreen exercise animation · ${ex.id} · Zoom 100%"
            WorkoutBlueprintTone.apply(this,FitTrackTheme.isDark(this@WorkoutPlannerActivity),palette.elevated)
        }
        header.addView(playbackIcon{
            guideWanted=!guideWanted
            if(guideWanted){viewer.showLiveFrame(decoded);if(resumed)decoded.start()}
            else viewer.freezeFrame(decoded)
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        layout.addView(header)
        if(!guideWanted)viewer.freezeFrame(decoded)
        // The blueprint effect shades only image pixels, never the stage backdrop.
        val stage=FrameLayout(this).apply{
            setBackgroundColor(palette.elevated)
            addView(viewer,FrameLayout.LayoutParams(-1,-1))
        }
        layout.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        val percent=label("Zoom 100%",12f,true,true).apply{gravity=Gravity.CENTER}
        viewer.onZoomChanged={value->
            percent.text="Zoom $value%";viewer.contentDescription="Fullscreen exercise animation · ${ex.id} · Zoom $value%"
        }
        add(layout,percent,4)
        val controls=row()
        controls.addView(action("Zoom out",small=true){viewer.zoomBy(.8f)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)})
        controls.addView(action("Reset zoom",small=true){viewer.resetZoom()},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(6)})
        controls.addView(action("Zoom in",small=true){viewer.zoomBy(1.25f)},LinearLayout.LayoutParams(0,-2,1f))
        add(layout,controls,6)
        add(layout,label("Illustration by Laurent Wu · CC BY 4.0",10.5f,true).apply{gravity=Gravity.CENTER},5)
        modal.setContentView(layout)
        modal.setOnDismissListener{
            decoded.stop();if(zoomDialog===modal){
                zoomGuide=null;zoomDialog=null;refreshPlaybackIcon(mainControl)
                if(resumed&&guideWanted)guide?.start()
            }
        }
        runCatching{
            modal.show();modal.window?.apply{
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.background))
                setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,WindowManager.LayoutParams.FLAG_FULLSCREEN)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
            }
            if(resumed&&guideWanted)decoded.start()
        }.onFailure{
            decoded.stop();runCatching{modal.dismiss()}
            zoomGuide=null;zoomDialog=null;if(resumed&&guideWanted)guide?.start();toast("Full-screen guide unavailable")
        }
    }
    /** Matrix-based fit, bounded pinch zoom and pan. Reset always restores the
     * full un-cropped frame; the original animated drawable remains live. */
    private class GuideZoomView(context:android.content.Context,private val blueprintEnabled:Boolean,private val stageColor:Int):ImageView(context){
        private val pictureMatrix=android.graphics.Matrix()
        private var zoom=1f;private var x=0f;private var y=0f
        private var frozenSource:android.graphics.drawable.BitmapDrawable?=null
        private var canonicalFit:android.graphics.drawable.BitmapDrawable?=null
        private var canonicalWidth=0;private var canonicalHeight=0
        var onZoomChanged:(Int)->Unit={}
        init{scaleType=ScaleType.MATRIX}
        private fun pausedFit(source:android.graphics.drawable.BitmapDrawable):android.graphics.drawable.BitmapDrawable?{
            canonicalFit?.let{if(canonicalWidth==width&&canonicalHeight==height)return it}
            // Rasterize the actual immutable paused pose once, including its
            // transparent fit margins. Both the initial paused fit and Reset
            // use these same full-viewport pixels at an identity transform.
            // This avoids GPU resampling rounding when returning from zoom.
            val fitted=runCatching{
                val frame=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply{density=Bitmap.DENSITY_NONE}
                val ink=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
                android.graphics.Canvas(frame).drawBitmap(source.bitmap,pictureMatrix,ink)
                android.graphics.drawable.BitmapDrawable(resources,frame).apply{setFilterBitmap(false)}
            }.getOrNull()
            if(fitted!=null){canonicalFit=fitted;canonicalWidth=width;canonicalHeight=height}
            return fitted
        }
        private fun renderMatrix(center:Boolean=false){
            // At fit the displayed bitmap can have viewport dimensions;
            // all actual zoom/pan geometry must still use the intrinsic pose.
            val source=frozenSource
            val image=source?:drawable?:return
            val w=image.intrinsicWidth;val h=image.intrinsicHeight
            if(w<=0||h<=0||width<=0||height<=0)return
            val scale=minOf(width.toFloat()/w,height.toFloat()/h)*zoom
            val dw=w*scale;val dh=h*scale
            x=if(center||dw<=width)(width-dw)/2f else x.coerceIn(width-dw,0f)
            y=if(center||dh<=height)(height-dh)/2f else y.coerceIn(height-dh,0f)
            pictureMatrix.setScale(scale,scale);pictureMatrix.postTranslate(x,y)
            val exactFit=if(source!=null&&zoom==1f)pausedFit(source)else null
            if(exactFit!=null){
                if(drawable!==exactFit)setImageDrawable(exactFit)
                pictureMatrix.reset()
            }else if(drawable!==image)setImageDrawable(image)
            imageMatrix=pictureMatrix
        }
        /** Keep a real decoded pose independent of the animation renderer while
         * paused. Zoom uses intrinsic pixels; fit and Reset share one canonical
         * raster. Play restores the native live decoder. */
        fun freezeFrame(animated:AnimatedImageDrawable){
            animated.stop()
            val snapshot=runCatching{
                val w=animated.intrinsicWidth;val h=animated.intrinsicHeight
                require(w>0&&h>0)
                Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply{
                    density=Bitmap.DENSITY_NONE
                    val old=android.graphics.Rect(animated.bounds)
                    try{
                        animated.setBounds(0,0,w,h)
                        animated.draw(android.graphics.Canvas(this))
                    }finally{animated.bounds=old}
                }
            }.getOrNull()
            // The live shader is GPU accelerated. For a paused frame, the same
            // tone math is applied once to the actual decoded snapshot. Fit and
            // Reset then reuse canonical pixels without hardware re-quantization.
            val pausedBitmap=if(snapshot!=null&&blueprintEnabled)
                runCatching{WorkoutBlueprintTone.applyToPausedFrame(snapshot,stageColor);snapshot}.getOrNull()
                else snapshot
            val useNativeBlueprint=blueprintEnabled&&pausedBitmap==null
            WorkoutBlueprintTone.apply(this,useNativeBlueprint,stageColor)
            setLayerType(if(useNativeBlueprint)View.LAYER_TYPE_NONE else View.LAYER_TYPE_SOFTWARE,null)
            canonicalFit=null;canonicalWidth=0;canonicalHeight=0
            frozenSource=pausedBitmap?.let{android.graphics.drawable.BitmapDrawable(resources,it).apply{setFilterBitmap(true)}}
            // If capture/tone failed, keep the stopped original decoder with
            // the live blueprint effect rather than showing partial treatment.
            if(frozenSource==null&&drawable!==animated)setImageDrawable(animated)
            renderMatrix()
        }
        fun showLiveFrame(animated:AnimatedImageDrawable){
            canonicalFit=null;canonicalWidth=0;canonicalHeight=0;frozenSource=null
            setLayerType(View.LAYER_TYPE_NONE,null)
            WorkoutBlueprintTone.apply(this,blueprintEnabled,stageColor)
            if(drawable!==animated)setImageDrawable(animated)
            renderMatrix()
        }
        fun resetZoom(){zoom=1f;renderMatrix(true);onZoomChanged(100)}
        fun zoomBy(factor:Float,focusX:Float=width/2f,focusY:Float=height/2f){
            val next=(zoom*factor).coerceIn(1f,4f);val ratio=next/zoom
            x=(x-focusX)*ratio+focusX;y=(y-focusY)*ratio+focusY;zoom=next
            renderMatrix(zoom==1f);onZoomChanged(kotlin.math.round(zoom*100).toInt())
        }
        private val pinch=android.view.ScaleGestureDetector(context,object:android.view.ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScale(detector:android.view.ScaleGestureDetector):Boolean{
                zoomBy(detector.scaleFactor,detector.focusX,detector.focusY);return true
            }
        })
        private val pan=android.view.GestureDetector(context,object:android.view.GestureDetector.SimpleOnGestureListener(){
            override fun onDown(e:android.view.MotionEvent)=true
            override fun onScroll(e1:android.view.MotionEvent?,e2:android.view.MotionEvent,distanceX:Float,distanceY:Float):Boolean{
                if(!pinch.isInProgress&&e2.pointerCount==1&&zoom>1f){x-=distanceX;y-=distanceY;renderMatrix()};return true
            }
            override fun onDoubleTap(e:android.view.MotionEvent):Boolean{resetZoom();return true}
        })
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);renderMatrix(true)}
        override fun onTouchEvent(event:android.view.MotionEvent):Boolean{
            pinch.onTouchEvent(event);pan.onTouchEvent(event);return true
        }
    }
    private fun statRow(stats:List<Pair<String,String>>,centered:Boolean=false)=row().apply{
        stats.forEach{(value,title)->addView(col().apply{
            if(centered)gravity=Gravity.CENTER_HORIZONTAL
            addView(label(value,if(centered)24f else 19f,bold=true).apply{if(centered)gravity=Gravity.CENTER})
            addView(label(title,11.5f,true).apply{if(centered)gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(centered)2 else 3)})
        },LinearLayout.LayoutParams(0,-2,1f).apply{if(!centered)marginEnd=dp(4)})}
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
                add(this,action("Resume workout",true){page="active";show()},10)
            },3)
        }else if(selected!=null){
            add(body,card(true).apply{
                setPadding(dp(13),dp(8),dp(13),dp(9))
                addView(accent("READY TO TRAIN",12f));add(this,label(selected.name,22f,bold=true),3)
                add(this,statRow(listOf(selected.moves.size.toString() to "Exercises",selected.totalSets.toString() to "Sets",selected.estimatedMinutes.toString() to "Est. active min"),centered=true),8)
                add(this,action("Start workout",true){start(selected)},8)
            },3)
        }else{
            add(body,card(true).apply{
                setPadding(dp(13),dp(8),dp(13),dp(9))
                addView(accent("READY TO TRAIN",12f));add(this,label("Build your first routine",22f,bold=true),4)
                add(this,label("Choose your exercises and sets, then record what you actually complete.",13f,true),6)
                add(this,action("Create routine",true){newRoutine()},8)
            },3)
        }
        add(body,card().apply{
            setPadding(dp(9),dp(6),dp(9),dp(8))
            val today=Demo.today(this@WorkoutPlannerActivity)
            val calendarHeader=row()
            calendarHeader.addView(col().apply{
                addView(label("Workout calendar",16f,bold=true))
                addView(label("Last 7 days",11f,true))
            },LinearLayout.LayoutParams(0,-2,1f))
            calendarHeader.addView(label("History",13f,bold=true).apply{
                gravity=Gravity.CENTER;minHeight=dp(48);setPadding(dp(8),0,dp(5),0)
                setTextColor(palette.accent);background=FitTrackUi.ripple(this@WorkoutPlannerActivity,android.graphics.Color.TRANSPARENT,10)
                contentDescription="History";isFocusable=true;isClickable=true;setOnClickListener{historyDate=Demo.today(this@WorkoutPlannerActivity);page="history";show()}
            },LinearLayout.LayoutParams(-2,-2))
            addView(calendarHeader)
            val days=(6 downTo 0).map{today.minusDays(it.toLong())}
            // Align tile tops, and let the tallest measured tile set the shared row height.
            val week=row().apply{gravity=Gravity.TOP}
            days.forEachIndexed{index,date->
                val (value,source)=existingDay(date)
                val recorded=value!=null&&value>0
                val tile=col().apply{
                    gravity=Gravity.CENTER;background=FitTrackUi.ripple(this@WorkoutPlannerActivity,if(recorded)palette.elevated else palette.surface,8,if(date==today)palette.accent else palette.divider)
                    setPadding(dp(1),dp(2),dp(1),dp(2));minimumHeight=dp(48)
                    addView(label(date.format(DateTimeFormatter.ofPattern("EEE",Locale.US)),10.5f,true).apply{maxLines=1})
                    addView(label(date.dayOfMonth.toString(),13f,bold=true))
                    addView(label(if(recorded)"✓" else if(value==null)"—" else "0",16.5f,bold=true).apply{setTextColor(if(recorded)palette.success else palette.secondaryText)})
                    contentDescription=date.format(dateFormat)+": "+(value?.let{minutesText(it)+" · "+source}?:"No record")
                    isFocusable=true;isClickable=true;setOnClickListener{toast(contentDescription.toString())}
                }
                week.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(index<days.lastIndex)marginEnd=dp(3)})
            }
            add(this,week,2)
        },12)
        add(body,section("My routines","+ Create routine"){newRoutine()},14)
        if(routines.isEmpty())add(body,label("No saved routines yet. Create your own; suggested plans are not recorded as workouts.",13f,true),4)
        routines.forEach{r->
            val picked=selectedRoutineId==r.id
            add(body,card().apply{
                setPadding(dp(10),dp(7),dp(5),dp(7))
                val line=row()
                line.addView(thumb(r.moves.first().exerciseId),LinearLayout.LayoutParams(dp(52),dp(52)).apply{marginEnd=dp(9)})
                line.addView(col().apply{
                    addView(label(r.name,16f,bold=true))
                    add(this,label("${r.moves.size} exercises · ${r.totalSets} sets",12f,true),3)
                    add(this,accent("~${r.estimatedMinutes} active min",12f),3)
                },LinearLayout.LayoutParams(0,-2,1f))
                line.addView(FitTrackUi.iconButton(this@WorkoutPlannerActivity,"edit","Edit routine: ${r.name}"){editRoutine(r)},LinearLayout.LayoutParams(dp(48),dp(48)))
                line.addView(object:FrameLayout(this@WorkoutPlannerActivity){
                    override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo){
                        super.onInitializeAccessibilityNodeInfo(info)
                        info.className=android.widget.RadioButton::class.java.name
                        info.isCheckable=true;info.isChecked=picked;info.isSelected=picked
                    }
                }.apply{
                    background=FitTrackUi.ripple(this@WorkoutPlannerActivity,android.graphics.Color.TRANSPARENT,24)
                    contentDescription=if(picked)"Selected routine: ${r.name}" else "Select routine: ${r.name}"
                    isSelected=picked;isFocusable=true;isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    val indicator=FrameLayout(this@WorkoutPlannerActivity).apply{
                        background=FitTrackUi.round(this@WorkoutPlannerActivity,if(picked)palette.accent else palette.surface,14,if(picked)palette.accent else palette.divider)
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        if(picked)addView(FitTrackUi.icon(this@WorkoutPlannerActivity,"check",palette.background),FrameLayout.LayoutParams(dp(19),dp(19),Gravity.CENTER))
                    }
                    addView(indicator,FrameLayout.LayoutParams(dp(25),dp(25),Gravity.CENTER))
                    setOnClickListener{if(!picked){selectedRoutineId=r.id;show()}}
                },LinearLayout.LayoutParams(dp(48),dp(48)))
                addView(line)
            },6)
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
        }
        fun choose(title:String,values:List<String>,selection:String?,set:(String?)->Unit){
            val labels=listOf("All")+values.map(WorkoutDomain::label)
            AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels.toTypedArray(),selection?.let{values.indexOf(it)+1}?:0){d,w->
                set(if(w==0)null else values[w-1]);limit=20;d.dismiss();populate()
            }.setNegativeButton("Cancel",null).show().also{FitScreen.tint(this,it)}
        }
        add(body,search,3)
        add(body,action("Animation cache",small=true){mediaCacheSettings()},4)
        val muscleButton=action(muscleText.text.toString(),small=true){choose("Filter by muscle",catalog.flatMap{it.muscles}.distinct().sorted(),muscle){muscle=it;muscleText.text=it?.let(WorkoutDomain::label)?:"All muscles";show()}}
        val gearButton=action(gearText.text.toString(),small=true){choose("Filter by equipment",(catalog.flatMap{it.equipment}+"bodyweight").distinct().sorted(),equipment){equipment=it;gearText.text=it?.let(WorkoutDomain::label)?:"All equipment";show()}}
        add(body,two(muscleButton,gearButton),7)
        add(body,results,4);populate()
        search.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){query=s?.toString().orEmpty();limit=20;populate()}
            override fun afterTextChanged(s:Editable?){}
        })
        chrome("Exercise library",body,subtitle="1,157 exercises · Offline catalog")
    }
    private fun mediaCacheSettings(){
        val content=col().apply{setPadding(dp(18),dp(12),dp(18),dp(10))}
        val usage=label("Checking animation cache…",15f)
        add(content,usage)
        add(content,label("Only public downloaded exercise animations use this cache. Your workout logs and routines are never deleted by these controls.",13f,true),8)
        lateinit var dialog:AlertDialog
        fun display(result:Result<WorkoutMediaManager.Usage>){
            if(isDestroyed||!dialog.isShowing)return
            val value=result.getOrNull()
            usage.text=if(value!=null)String.format(Locale.US,"%.1f MB used · %d MB limit",value.bytes/1_000_000.0,value.limit/1_000_000)else "Could not read animation cache"
        }
        for(mb in listOf(100L,150L,200L))add(content,action("Set limit: $mb MB"){mediaManager.setLimit(mb*1_000_000L){display(it)}},6)
        add(content,action("Clear downloaded animations"){
            confirm("Clear downloaded animations?","Exercise thumbnails and workout logs are kept. The animation currently playing is retained until you close it.","Clear"){mediaManager.clear{display(it)}}
        },9)
        dialog=AlertDialog.Builder(this).setTitle("Animation cache").setView(ScrollView(this).apply{addView(content)})
            .setPositiveButton("Done",null).show()
        FitScreen.tint(this,dialog)
        mediaManager.usage{display(it)}
    }
    private fun credits(){
        val attribution=assets.open("workout/attribution.txt").bufferedReader().use{it.readText()}
        val tonalNotice="\nDark mode on supported devices applies a reversible tonal treatment; source poses and motion remain unchanged."
        val legal=label(attribution+tonalNotice,13f).apply{
            setPadding(dp(18),dp(8),dp(18),dp(12));setLinkTextColor(palette.accent)
            android.text.util.Linkify.addLinks(this,android.text.util.Linkify.WEB_URLS)
            movementMethod=android.text.method.LinkMovementMethod.getInstance()
        }
        AlertDialog.Builder(this).setTitle("Exercise illustration license").setView(ScrollView(this).apply{addView(legal)})
            .setPositiveButton("Done",null).show().also{FitScreen.tint(this,it)}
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
        add(body,card(true).apply{addView(statRow(listOf(editingMoves.size.toString() to "Exercises",editingMoves.sumOf{it.sets}.toString() to "Total sets",(estimates?.toString()?:"—") to "Est. active min")))},9)
        add(body,section("Exercises","+ Add exercise"){fromBuilder=true;resetLibrary();page="library";show()},12)
        if(editingMoves.isEmpty())add(body,label("Add movements from the exercise library to build your plan.",14f,true),6)
        editingMoves.forEachIndexed{index,move->
            add(body,card().apply{
                val line=row()
                line.addView(thumb(move.exerciseId),LinearLayout.LayoutParams(dp(62),dp(62)).apply{marginEnd=dp(9)})
                line.addView(col().apply{addView(label(move.name,16f,bold=true));add(this,label("Tap Edit to customize",12f,true),4)},LinearLayout.LayoutParams(0,-2,1f))
                line.addView(action("Edit",small=true){editMove(index)},LinearLayout.LayoutParams(-2,-2));addView(line)
                divider(this);add(this,label("${move.sets} sets · ${move.targetsText()}",14f,bold=true),7)
                val controls=row()
                controls.addView(action("↑",small=true){moveRoutinePosition(index,-1)}.apply{contentDescription="Move ${move.name} up";isEnabled=index>0},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(6)})
                controls.addView(action("↓",small=true){moveRoutinePosition(index,1)}.apply{contentDescription="Move ${move.name} down";isEnabled=index<editingMoves.lastIndex},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(6)})
                controls.addView(action("Remove",small=true){editingMoves=editingMoves.filterIndexed{i,_->i!=index};show()}.apply{contentDescription="Remove ${move.name}"},LinearLayout.LayoutParams(0,-2,1f))
                add(this,controls,5)
            },7)
        }
        if(store.routines().any{it.id==editingId}){
            add(body,action("Delete routine",small=true){
                confirm("Delete routine?","Saved session history will stay. An active workout retains its own plan.","Delete"){
                    saved(store.deleteRoutine(editingId)){page="home";show()}
                }
            },12)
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
        add(box,label("Sets",14f,bold=true),2);add(box,sets,3)
        val inputs=old.measures.associateWith{k->textInput(WorkoutDomain.metricLabel(k),WorkoutDomain.fmt(old.targets.getValue(k)),true).also{add(box,label(WorkoutDomain.metricLabel(k),14f,bold=true),9);add(box,it,3)}}
        add(box,label("Targets are only a plan, not recorded exercise results.",12f,true),6)
        dialog("Edit "+old.name,box,"Save exercise"){d->
            val n=sets.text.toString().toIntOrNull()
            if(n==null||n !in 1..30){sets.error="1–30 sets";return@dialog}
            val values=readValues(inputs)?:return@dialog
            if(editingMoves.sumOf{it.sets}-old.sets+n>500){sets.error="Routine limit 500 sets";return@dialog}
            editingMoves=editingMoves.mapIndexed{i,m->if(i==index)m.copy(sets=n,targets=values)else m};d.dismiss();show()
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
    /** Draw clock digits without mutating a TextView or generating window-content
     * accessibility events every second. The containing node exposes the real
     * current clock value when accessibility requests it. */
    private inner class ClockValueView(initial:String):View(this@WorkoutPlannerActivity){
        private var value=initial
        private val baseSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,24f,resources.displayMetrics)
        private val ink=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
            typeface=FitTrackUi.sans(this@WorkoutPlannerActivity,true)
            textAlign=android.graphics.Paint.Align.CENTER;textSize=baseSize;color=palette.text
        }
        init{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        fun updateValue(next:String){
            if(next==value)return
            value=next;invalidate()
        }
        override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
            ink.textSize=baseSize
            val fm=ink.fontMetrics
            val wantedWidth=kotlin.math.ceil(ink.measureText("00:00")).toInt()+dp(2)
            val wantedHeight=kotlin.math.ceil(fm.descent-fm.ascent).toInt()+dp(2)
            setMeasuredDimension(resolveSize(wantedWidth,widthMeasureSpec),resolveSize(wantedHeight,heightMeasureSpec))
        }
        override fun onDraw(canvas:android.graphics.Canvas){
            super.onDraw(canvas)
            ink.textSize=baseSize
            val available=(width-dp(2)).coerceAtLeast(1).toFloat()
            val actualWidth=ink.measureText(value)
            if(actualWidth>available)ink.textSize*=available/actualWidth
            val fm=ink.fontMetrics
            canvas.drawText(value,width/2f,height/2f-(fm.ascent+fm.descent)/2f,ink)
        }
    }
    private fun exerciseClockText(d:WorkoutDomain.Draft,now:Long=System.currentTimeMillis())=
        clock((d.exerciseTiming.elapsed(d.exerciseTiming.activeIndex,now)/1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    private fun restClockText(d:WorkoutDomain.Draft,now:Long=System.currentTimeMillis())=
        clock((d.exerciseTiming.restElapsed(d.exerciseTiming.activeIndex,now)/1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    private fun toggleExerciseRest(){
        val current=store.draft()?:return
        if(current.exerciseTiming.paused())return
        saved(store.saveDraft(current.toggleExerciseRest(System.currentTimeMillis()))){show()}
    }
    private fun toggleExercisePause(){
        val current=store.draft()?:return
        if(!current.exerciseTiming.initialized())return
        saved(store.saveDraft(current.toggleExercisePause(System.currentTimeMillis()))){show()}
    }
    private fun exerciseTimerIcon(paused:Boolean)=FrameLayout(this).apply{
        contentDescription=if(paused)"Resume exercise timer" else "Pause exercise timer"
        background=FitTrackUi.ripple(this@WorkoutPlannerActivity,android.graphics.Color.TRANSPARENT,22)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES;isFocusable=true;isClickable=true
        val glyph=object:View(this@WorkoutPlannerActivity){
            override fun onDraw(canvas:android.graphics.Canvas){
                super.onDraw(canvas);val scale=minOf(width,height)/24f
                val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{color=palette.accent}
                canvas.save();canvas.translate((width-24*scale)/2f,(height-24*scale)/2f);canvas.scale(scale,scale)
                if(paused){
                    val triangle=android.graphics.Path().apply{moveTo(8f,4f);lineTo(20f,12f);lineTo(8f,20f);close()}
                    canvas.drawPath(triangle,pen)
                }else{
                    canvas.drawRoundRect(7f,5f,10f,19f,1f,1f,pen);canvas.drawRoundRect(14f,5f,17f,19f,1f,1f,pen)
                }
                canvas.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        addView(glyph,FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
        setOnClickListener{toggleExercisePause()}
    }
    private fun changeActiveExercise(index:Int){
        val current=store.draft()?:return
        if(index !in current.plan.moves.indices||index==current.exerciseTiming.activeIndex)return
        saved(store.saveDraft(current.activateExercise(index,System.currentTimeMillis()))){show()}
    }
    private fun deleteDraftSet(moveIndex:Int,setIndex:Int){
        val current=store.draft()?:return
        val move=current.plan.moves.getOrNull(moveIndex)?:return
        if(move.sets<=1||setIndex !in 0 until move.sets)return
        val recorded=current.entries.any{it.moveIndex==moveIndex&&it.setIndex==setIndex}
        val message=if(recorded)"This removes the recorded values for this set from the active workout. Later sets move up; saved workout history stays unchanged."
            else "This removes only this planned set from the active workout. Later sets move up; saved workout history stays unchanged."
        confirm("Delete set ${setIndex+1}?",message,"Delete set"){
            val latest=store.draft()
            if(latest!=current){toast("Workout changed; please reopen the set.")}
            else saved(store.saveDraft(current.deleteSet(moveIndex,setIndex))){show()}
        }
    }
    private fun deleteSetIcon(index:Int,enabled:Boolean,onTap:()->Unit)=FrameLayout(this).apply{
        background=FitTrackUi.ripple(this@WorkoutPlannerActivity,android.graphics.Color.TRANSPARENT,22)
        contentDescription="Delete set ${index+1}";isEnabled=enabled;isFocusable=true;isClickable=enabled
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        val glyph=object:View(this@WorkoutPlannerActivity){
            override fun onDraw(canvas:android.graphics.Canvas){
                super.onDraw(canvas);val scale=minOf(width,height)/24f
                val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                    color=if(enabled)palette.missed else palette.divider;style=android.graphics.Paint.Style.STROKE
                    strokeWidth=1.7f;strokeCap=android.graphics.Paint.Cap.ROUND;strokeJoin=android.graphics.Paint.Join.ROUND
                }
                canvas.save();canvas.translate((width-24*scale)/2f,(height-24*scale)/2f);canvas.scale(scale,scale)
                val body=android.graphics.Path().apply{moveTo(6f,8f);lineTo(7.5f,21f);lineTo(16.5f,21f);lineTo(18f,8f)}
                canvas.drawPath(body,pen);canvas.drawLine(4.5f,6f,19.5f,6f,pen)
                val handle=android.graphics.Path().apply{moveTo(9f,6f);lineTo(9f,3f);lineTo(15f,3f);lineTo(15f,6f)}
                canvas.drawPath(handle,pen);canvas.drawLine(10f,11f,10.5f,17.5f,pen);canvas.drawLine(14f,11f,13.5f,17.5f,pen)
                canvas.restore()
            }
        }.apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        addView(glyph,FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER))
        if(enabled)setOnClickListener{onTap()}
    }
    private fun active(){
        var d=store.draft()?:run{page="home";home();return}
        if(!d.exerciseTiming.initialized()){
            // Upgrade a pre-exercise-timer draft without assigning old untracked time to a movement.
            val migrated=d.activateExercise(activeMove.coerceIn(0,d.plan.moves.lastIndex),System.currentTimeMillis())
            if(!store.saveDraft(migrated)){toast("Could not save the exercise timer. Existing workout data is unchanged.");page="home";home();return}
            d=migrated
        }
        activeMove=d.exerciseTiming.activeIndex
        val move=d.plan.moves[activeMove];val body=col()
        val summary=card(true)
        val line=row().apply{gravity=Gravity.TOP}
        val exercisePaused=d.exerciseTiming.paused()
        elapsedText=ClockValueView(exerciseClockText(d))
        line.addView(object:LinearLayout(this){
            override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(info)
                info.contentDescription="Exercise elapsed: "+exerciseClockText(d)
            }
        }.apply{
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(5),dp(8),dp(5),dp(8))
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES;isFocusable=true
            addView(label("EXERCISE ELAPSED",11f,true,true).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
            val clockRow=row()
            // Icon stays within the existing clock row, with a full touch target.
            clockRow.addView(elapsedText!!,LinearLayout.LayoutParams(0,dp(48),1f))
            clockRow.addView(exerciseTimerIcon(exercisePaused),LinearLayout.LayoutParams(dp(48),dp(48)))
            add(this,clockRow,4)
            add(this,label(if(exercisePaused)"Paused" else "Includes rest",11f,true).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},3)
        },LinearLayout.LayoutParams(0,-1,1f).apply{marginEnd=dp(7)})
        timerText=ClockValueView(restClockText(d))
        line.addView(object:LinearLayout(this){
            override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo){
                super.onInitializeAccessibilityNodeInfo(info)
                info.className=android.widget.Button::class.java.name
                info.contentDescription="Rest stopwatch: "+restClockText(d)+" · "+(if(d.exerciseTiming.resting())"running" else "stopped")
            }
        }.apply{
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(5),dp(8),dp(5),dp(8))
            background=FitTrackUi.ripple(this@WorkoutPlannerActivity,palette.surface,12,if(d.exerciseTiming.resting())palette.accent else palette.divider)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES;isFocusable=true;isClickable=!exercisePaused;isEnabled=!exercisePaused
            if(!exercisePaused)setOnClickListener{toggleExerciseRest()}
            addView(label("REST",11f,true,true).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
            addView(timerText!!,LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(4)})
            add(this,accent(if(exercisePaused)"RESUME EXERCISE" else if(d.exerciseTiming.resting())"STOP" else "START",11f).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if(exercisePaused)setTextColor(palette.secondaryText)
            },3)
        },LinearLayout.LayoutParams(0,-1,1f))
        summary.addView(line)
        add(summary,label("Progress · ${d.entries.size} / ${d.plan.totalSets} sets",12f,true,true),7)
        val progress=android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=d.plan.totalSets;this.progress=d.entries.size;progressTintList=android.content.res.ColorStateList.valueOf(palette.accent);contentDescription="Completed sets: ${d.entries.size} of ${d.plan.totalSets}"}
        add(summary,progress,7);add(body,summary,3)
        add(body,section(move.name),12)
        add(body,label("Exercise ${activeMove+1} / ${d.plan.moves.size} · ${WorkoutDomain.label(move.laterality)}",13f,true),3)
        if(activeMove<d.plan.moves.lastIndex)add(body,label("Up next · "+d.plan.moves[activeMove+1].name,13f,true),4)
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
                item.addView(deleteSetIcon(i,move.sets>1){deleteDraftSet(activeMove,i)},LinearLayout.LayoutParams(dp(48),dp(48)))
                add(this,item,5)
            }
            if(move.sets<30&&d.plan.totalSets<500)add(this,action("+ Add set"){saved(store.saveDraft(d.extraSet(activeMove))){show()}},6)
        },10)
        val navigation=d.navigation()
        val previous=navigation.previous?.let{index->action("Previous exercise",small=true){changeActiveExercise(index)}}
        val next=navigation.next?.let{index->action("Next exercise",small=true){changeActiveExercise(index)}}
        when{
            previous!=null&&next!=null->add(body,two(previous,next),10)
            previous!=null->add(body,previous,10)
            next!=null->add(body,next,10)
        }
        val footer=two(
            action("Discard workout",small=true){confirm("Discard this active workout?","Only this unfinished session and its sets are removed.","Discard"){saved(store.discardDraft(d.id)){page="home";show()}}},
            action("Finish workout",primary=true,small=true){finishWorkout()}
        )
        chrome(d.plan.name,body,footer,subtitle="Workout in progress")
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
        val finishAt=System.currentTimeMillis()
        val sessionTimestamp=Demo.timestampForDate(this,draft.date)
        val elapsed=(draft.reviewedDurationMs(finishAt)/60000.0).coerceAtMost(1440.0)
        val suggested=WorkoutDomain.fmt(elapsed).takeUnless{it=="0"}.orEmpty()
        val field=textInput("Workout duration (minutes)",suggested,true)
        val box=col();add(box,label("${draft.entries.size} of ${draft.plan.totalSets} planned sets recorded.",15f,bold=true),2)
        add(box,label("Only logged sets are saved. Suggested session duration excludes explicit timer pauses; review the actual duration.",14f,true),6)
        add(box,label("Duration (minutes)",14f,bold=true),8);add(box,field,4)
        dialog("Finish workout?",box,"Save workout"){dialog->
            val min=field.text.toString().trim().replace(',','.').toDoubleOrNull()
            if(min==null||!min.isFinite()||min<=0||min>1440){field.error="Enter duration between 0 and 1440 minutes";return@dialog}
            val current=store.draft()
            if(current==null||current.id!=draft.id){toast("Workout changed; reopen it");dialog.dismiss();return@dialog}
            val completed=current.finish(sessionTimestamp,min,finishAt)
            saved(store.complete(current,completed)){dialog.dismiss();sessionId=completed.id;historyDate=completed.date;page="session";show();toast("Workout saved")}
        }
    }
    private fun historySource(s:String)=label(s,11f,bold=true).apply{
        setTextColor(palette.accent);background=FitTrackUi.round(this@WorkoutPlannerActivity,palette.elevated,6)
        setPadding(dp(6),dp(3),dp(6),dp(3))
    }
    private fun historyHeader(title:String,minutes:Double,subtitle:String?,source:String?,detail:View?=null)=row().apply{
        addView(col().apply{
            addView(label(title,16f,bold=true))
            subtitle?.let{add(this,label(it,12f,true),4)}
            source?.let{addView(historySource(it),LinearLayout.LayoutParams(-2,-2).apply{topMargin=dp(5)})}
        },LinearLayout.LayoutParams(0,-2,1f))
        addView(col().apply{
            gravity=Gravity.END
            addView(label(WorkoutDomain.durationText(minutes),21f,bold=true).apply{setTextColor(palette.accent);gravity=Gravity.END})
            addView(label("Duration",10.5f,true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(-2,-2))
        },LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(8)})
        detail?.let{addView(it,LinearLayout.LayoutParams(dp(48),dp(48)))}
    }
    private fun historySetRow(entry:WorkoutDomain.SetEntry,move:WorkoutDomain.Move)=row().apply{
        background=FitTrackUi.round(this@WorkoutPlannerActivity,palette.elevated,8)
        setPadding(dp(10),dp(7),dp(10),dp(7))
        val name="Set ${entry.setIndex+1}";val actual=WorkoutDomain.setText(entry,move)
        addView(label(name,12f,true),LinearLayout.LayoutParams(-2,-2))
        addView(label(actual,14f,bold=true).apply{gravity=Gravity.END},LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(8)})
        contentDescription="$name · $actual";importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private fun historyExercise(parent:LinearLayout,move:WorkoutDomain.Move,entries:List<WorkoutDomain.SetEntry>){
        add(parent,label(move.name,15f,bold=true),9)
        if(entries.isEmpty())add(parent,label("No sets logged",12f,true),3)
        else entries.forEach{entry->add(parent,historySetRow(entry,move),4)}
    }
    private fun history(){
        val body=col()
        val today=Demo.today(this)
        val selected=(historyDate?:today).coerceAtMost(today)
        historyDate=selected
        add(body,row().apply{
            minimumHeight=dp(48);setPadding(dp(12),dp(5),dp(8),dp(5))
            background=FitTrackUi.ripple(this@WorkoutPlannerActivity,palette.surface,11,palette.divider)
            addView(FitTrackUi.icon(this@WorkoutPlannerActivity,"calendar",palette.accent),LinearLayout.LayoutParams(dp(22),dp(22)).apply{marginEnd=dp(9)})
            addView(label(selected.format(dateFormat),15f,bold=true),LinearLayout.LayoutParams(0,-2,1f))
            addView(FitTrackUi.icon(this@WorkoutPlannerActivity,"chevron",palette.secondaryText),LinearLayout.LayoutParams(dp(18),dp(18)))
            contentDescription="Select workout history date: "+selected.format(dateFormat)
            isFocusable=true;isClickable=true;setOnClickListener{
                val picker=android.app.DatePickerDialog(this@WorkoutPlannerActivity,{_,year,month,day->
                    historyDate=LocalDate.of(year,month+1,day).coerceAtMost(Demo.today(this@WorkoutPlannerActivity));show()
                },selected.year,selected.monthValue-1,selected.dayOfMonth)
                picker.datePicker.maxDate=Demo.maxPickerDate(this@WorkoutPlannerActivity);picker.show()
            }
        },3)
        val sessions=store.sessions().filter{it.date==selected}
        val sessionIds=sessions.map{it.id}.toSet()
        // A planner session already has a linked manual summary. Never list it twice.
        val manual=data.logs().filter{it.kind=="exercise"&&it.date==selected.toString()&&it.id !in sessionIds&&
            it.values["exerciseMinutes"]?.let{v->v.isFinite()&&v>0}==true}
        val cached=FitTrackSync.days(this).optJSONObject(selected.toString())
            ?.optDouble("exerciseMinutes")?.takeIf{it.isFinite()&&it>0}
        if(sessions.isEmpty()&&manual.isEmpty()&&cached==null)add(body,label("No workouts recorded on this date.",14f,true),12)
        sessions.forEach{s->
            val title=s.plan.name+" · "+s.date.format(dateFormat)
            add(body,card().apply{
                val detail=FitTrackUi.iconButton(this@WorkoutPlannerActivity,"chevron","View session: $title"){sessionId=s.id;page="session";show()}
                addView(historyHeader(s.plan.name,s.minutes,"${s.entries.size} logged sets",null,detail))
                s.plan.moves.forEachIndexed{i,move->
                    val entries=s.entries.filter{it.moveIndex==i}
                    if(entries.isNotEmpty())historyExercise(this,move,entries)
                }
            },8)
        }
        manual.forEach{log->
            add(body,card().apply{
                addView(historyHeader(log.title.ifBlank{"Workout"},log.values.getValue("exerciseMinutes"),null,"Local workout"))
            },8)
        }
        // The sync cache has a daily union-duration only, not exercise or set rows.
        // Keep it separate and never add its duration to local entries (possible overlap).
        cached?.let{minutes->
            add(body,card().apply{
                addView(historyHeader(if(demoSession)"Sample workout activity" else "Health Connect workout",minutes,null,"Synced daily duration"))
                add(this,label(if(sessions.isNotEmpty()||manual.isNotEmpty())"May overlap with local workouts. Exercise details unavailable." else "Exercise details unavailable.",11.5f,true),5)
            },8)
        }
        chrome("Workout history",body)
    }
    private fun session(){
        val s=store.session(sessionId)?:run{toast("Session no longer available");page="history";history();return}
        val body=col()
        add(body,card(true).apply{
            addView(accent("COMPLETED WORKOUT"));add(this,label(s.date.format(dateFormat),14f,true),5)
            add(this,statRow(listOf(WorkoutDomain.durationText(s.minutes) to "Duration",s.entries.size.toString() to "Logged sets",s.plan.moves.size.toString() to "Planned exercises")),12)
        },3)
        s.plan.moves.forEachIndexed{i,m->
            add(body,card().apply{
                val entries=s.entries.filter{it.moveIndex==i}
                historyExercise(this,m,entries)
            },9)
        }
        add(body,action("Delete completed session",small=true){confirm("Delete completed workout?","This removes only this session and its linked local duration record.","Delete"){saved(store.deleteSession(s.id)){page="history";show()}}},12)
        chrome(s.plan.name,body,action("Done",true){if(intent.hasExtra(EXTRA_SESSION))finish()else{page="home";show()}},subtitle="Saved session details")
    }
    companion object{const val EXTRA_SESSION="workout_session_id"}
}
