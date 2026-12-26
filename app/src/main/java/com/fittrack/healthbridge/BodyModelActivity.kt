package com.fittrack.healthbridge

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.ColorFilter
import android.graphics.SurfaceTexture
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.HandlerThread
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.TextureView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import java.io.File
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

/**
 * Real on-device triangle geometry and depth-tested OpenGL ES lighting.
 * Displays a generic reference body deformed by optional circumference inputs.
 */
class BodyModelActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)


    private lateinit var root: LinearLayout
    private lateinit var container: FrameLayout
    private lateinit var hotspots: BodyHotspots
    private lateinit var info: TextView
    private lateinit var detailMode: TextView
    private lateinit var detailValue: TextView
    private lateinit var detailMeta: TextView
    private lateinit var detailChange: TextView
    private lateinit var muscleLabels: LinearLayout
    private lateinit var status: TextView
    private lateinit var comparisonTabs: List<Button>
    private lateinit var ratioCard: LinearLayout
    private lateinit var datesCard: LinearLayout
    private lateinit var zoomLabel: Button
    private var angleButtons=mutableMapOf<Float,Button>()
    private val ui by lazy{BodyPageUi(this)}
    private lateinit var detailCard: LinearLayout
    private lateinit var editRow: LinearLayout
    private lateinit var historyButton: Button
    private lateinit var editButton: Button
    private lateinit var editor: EditText
    private var editorOpen=false
    private var editorBinding=false
    private var previewInputs: HumanBodyMesh.Inputs?=null
    private val previewHandler=Handler(Looper.getMainLooper())
    private var pendingPreview: Runnable?=null
    private val tapePrefs by lazy { getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE) }
    private var modelView: ModelView? = null
    private val renderControls = mutableListOf<Button>()
    private var renderer: ModelRenderer? = null
    private var selected: HumanBodyMesh.Region? = null
    private var reference = false
    private var previous=false
    private var currentInputs = HumanBodyMesh.Inputs()
    private var refreshVisibleMetrics: (() -> Unit)? = null
    private var requestedInputs: HumanBodyMesh.Inputs? = null
    @Volatile private var revision = 0
    // Serialized to avoid allocating multiple high-resolution meshes during
    // rapid preview edits. Superseded jobs never load/queue a mesh.
    private val meshExecutor=Executors.newSingleThreadExecutor()
    private val privateModelStore by lazy {
        PrivateBodyModelStore(File(noBackupFilesDir,"fittrack-artist-v1.ftab.gz"))
    }
    private var activeArtist:PrivateArtistBody?=null
    private var importingModel=false
    private val bodyModelImportRequest=4731
    private var resumed = false
    private var unavailable = false
    private val palette get() = FitTrackTheme.palette(this)
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this))setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        root=ui.col()
        ui.editorialHeader(root,"Body View","")
        if((root.getChildAt(root.childCount-1) as? TextView)?.text?.isEmpty()==true)root.removeViewAt(root.childCount-1)
        val segment=ui.row().apply{
            background=InsetDrawable(FitTrackUi.round(this@BodyModelActivity,palette.surface,14,palette.divider),0,dp(7),0,0)
            setPadding(dp(11),0,dp(9),0)
        }
        val currentTab=action("Current","Your inputs"){applyComparison(false,false)}
        val previousTab=action("Previous","Previous inputs"){if(hasPreviousInputs())applyComparison(true,false)}
        val referenceTab=action("Reference","Reference form"){applyComparison(false,true)}
        comparisonTabs=listOf(currentTab,previousTab,referenceTab)
        comparisonTabs.forEachIndexed{index,tab->
            // Match the joined reference capsules without shrinking their semantic hit areas.
            tab.setPadding(dp(6),dp(5),dp(6),0)
            segment.addView(tab,weighted().apply{
                height=dp(48);marginStart=if(index==0)0 else dp(1);marginEnd=0
            })
        }
        ui.add(root,segment,7)

        // Taller full-body sculpt; Reference adds an adaptive anatomical label overview.
        val modelColumn=ui.col().apply{gravity=Gravity.CENTER_HORIZONTAL}
        container=FrameLayout(this)
        container.addView(ui.floorGlow(),FrameLayout.LayoutParams(-1,dp(30),Gravity.BOTTOM))
        val modelHeight=if(resources.configuration.screenWidthDp<350)540 else 585
        modelColumn.addView(container,LinearLayout.LayoutParams(-1,dp(modelHeight)))
        status=label("Preparing offline body model…",12f,true).apply{
            gravity=Gravity.CENTER;setPadding(dp(5),dp(8),dp(5),dp(8))
        }
        hotspots=BodyHotspots()
        container.addView(hotspots,FrameLayout.LayoutParams(-1,-1))
        container.addView(status,FrameLayout.LayoutParams(-1,-1))
        val selectAreas=action("Select areas","Select areas"){showRegions()}.apply{
            textSize=14f
        }
        modelColumn.addView(selectAreas,LinearLayout.LayoutParams(-1,dp(48)).apply{
            topMargin=dp(4);marginStart=dp(2);marginEnd=dp(2)
        })
        ui.add(root,modelColumn,8)
        detailCard=ui.card(12,10).apply{visibility=View.GONE}
        info=label("",18f).apply { typeface=FitTrackUi.sans(this@BodyModelActivity,true); accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE }
        detailMode=label("",12f,true)
        detailValue=label("",27f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true)}
        detailMeta=label("",12f,true)
        detailChange=label("",12f).apply{setTextColor(palette.accent)}
        muscleLabels=ui.col()
        ui.add(detailCard,info)
        ui.add(detailCard,detailMode,2)
        ui.add(detailCard,detailValue,7)
        ui.add(detailCard,detailMeta,2)
        ui.add(detailCard,detailChange,3)
        ui.add(detailCard,muscleLabels,6)
        editButton=action("Edit","Edit tape value"){if(editorOpen)closeEditor() else openEditor()}.apply{visibility=View.GONE}
        historyButton=action("History"){showRegionHistory()}.apply{visibility=View.GONE}
        val doneButton=action("Done","Clear selection"){select(null)}
        val selectionActions=ui.row()
        listOf(editButton,historyButton,doneButton).forEach{button->
            button.minHeight=dp(44);button.textSize=12.5f
            selectionActions.addView(button,weighted().apply{height=dp(44)})
        }
        ui.add(detailCard,selectionActions,8)
        editRow=ui.col().apply{visibility=View.GONE}
        editor=EditText(this).apply{
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint="cm";setTextColor(palette.text);setHintTextColor(palette.secondaryText)
            background=FitTrackUi.round(this@BodyModelActivity,palette.elevated,10,palette.accent)
            minHeight=dp(48);textSize=17f;gravity=Gravity.CENTER;setSingleLine(true)
            contentDescription="Selected region in centimeters"
            addTextChangedListener(object:TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    if(!editorBinding && editorOpen)previewEdit()
                }
                override fun afterTextChanged(s:Editable?){}
            })
        }
        val inputRow=ui.row()
        inputRow.addView(editor,LinearLayout.LayoutParams(0,-2,1f))
        inputRow.addView(label(" cm",12f,true))
        ui.add(editRow,inputRow,4)
        val editActions=ui.row()
        editActions.addView(action("Save"){saveEdit()},weighted())
        editActions.addView(action("Cancel"){closeEditor()},weighted())
        ui.add(editRow,editActions,4)
        ui.add(detailCard,editRow)
        ui.add(detailCard,label("No regional fat measurement",11f,true),8)
        ratioCard=ui.card(12,12).apply{
            // The approved demo's extra sample target caption fits the same reference panel.
            val vertical=if(Demo.enabled(this@BodyModelActivity))12 else 16
            setPadding(dp(12),dp(vertical),dp(12),dp(vertical))
        }

        val orientation=ui.row().apply{
            background=FitTrackUi.round(this@BodyModelActivity,palette.surface,14,palette.divider)
            setPadding(dp(6),dp(3),dp(6),dp(3))
        }
        val compactOrientation=resources.configuration.screenWidthDp>=360 &&
            resources.configuration.fontScale<=1.12f &&
            !(getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        fun orientationButton(value:String,angle:Float){
            val control=action(value){modelView?.setAngle(angle);showAngle(angle)}
            control.textSize=12.5f;control.compoundDrawablePadding=dp(3)
            if(compactOrientation)control.typeface=Typeface.create(FitTrackUi.sans(this,false),600,false)
            control.setPadding(dp(if(compactOrientation)12 else 6),0,dp(3),0)
            angleButtons[angle]=control;renderControls.add(control)
            orientation.addView(control,weighted().apply{
                height=dp(48)
                weight=if(!compactOrientation)1.20f else if(angle==0f)1.48f else 1.35f
            })
        }
        orientationButton("Front",0f);orientationButton("Side",90f);orientationButton("Back",180f)
        orientation.addView(View(this).apply{setBackgroundColor(palette.divider)},LinearLayout.LayoutParams(dp(1),dp(30)).apply{marginStart=dp(3);marginEnd=dp(3)})
        val minus=action("−","Zoom out"){modelView?.adjustZoom(.85f)}
        val plus=action("+","Zoom in"){modelView?.adjustZoom(1.18f)}
        zoomLabel=action("100%","Reset"){modelView?.reset();showAngle(0f)}
        minus.textSize=18f;plus.textSize=18f
        minus.background=InsetDrawable(FitTrackUi.ripple(this,palette.surface,26,palette.secondaryText),dp(4),dp(10),dp(4),dp(10))
        plus.background=InsetDrawable(FitTrackUi.ripple(this,palette.surface,26,palette.secondaryText),dp(4),dp(10),dp(4),dp(10))
        zoomLabel.background=FitTrackUi.ripple(this,Color.TRANSPARENT,10)
        listOf(minus,zoomLabel,plus).forEachIndexed{index,v->
            v.setPadding(0,0,0,0);renderControls.add(v)
            orientation.addView(v,weighted().apply{
                height=dp(48);weight=if(index==1){if(compactOrientation).85f else .91f}else{if(compactOrientation).67f else .72f}
            })
        }
        ui.add(root,orientation,8)
        ui.add(root,detailCard,8)
        datesCard=ui.card(14,9).apply{
            setPadding(dp(20),dp(9),dp(20),dp(9))
            contentDescription="Measurements";isClickable=true;isFocusable=true
            setOnClickListener{closeEditor();startActivity(Intent(this@BodyModelActivity,BodyMeasurementsActivity::class.java))}
        }
        ui.add(root,datesCard,10)
        ui.add(root,ratioCard,8)
        refreshVisibleMetrics={refreshTables()}
        root.setPadding(0,0,0,dp(12))
        ui.shell(root)
        showAngle(0f)

        val manager=getSystemService(ACTIVITY_SERVICE) as ActivityManager
        if (manager.deviceConfigurationInfo.reqGlEsVersion < 0x20000) {
            showFallback("This device does not support interactive 3D graphics.")
            return
        }
        try {
            val scene=ModelRenderer(palette,::showFallback){positions->runOnUiThread{if(!isDestroyed&&!unavailable)hotspots.updateAnchors(positions)}}
            renderer=scene
            val view=ModelView(scene,::select)
            modelView=view
            container.addView(view,0,FrameLayout.LayoutParams(-1,-1))
        } catch (_: RuntimeException) {
            showFallback("Interactive 3D is unavailable on this device.")
        }
    }

    private fun weighted()=LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(2); marginEnd=dp(2) }
    private fun label(value: String,size: Float,muted: Boolean=false) = FitTrackUi.label(this,value,size,muted)
    private fun action(value: String,description: String=value,click: () -> Unit)=Button(this).apply {
        backgroundTintList=null;stateListAnimator=null;elevation=0f;background=FitTrackUi.ripple(this@BodyModelActivity,palette.surface,14,palette.divider);text=value; contentDescription=description; textSize=13.5f; typeface=FitTrackUi.sans(this@BodyModelActivity,true);isAllCaps=false
        setTextColor(palette.text); minHeight=dp(48)
        minimumWidth=0; minWidth=0; setPadding(dp(6),0,dp(6),0)
        setOnClickListener { click() }
    }

    private fun hasPreviousInputs() =
        tapePrefs.contains("previous_time")

    private fun applyComparison(showPrevious:Boolean,showReference:Boolean){
        if(showReference&&adultReference()==null){showReferenceInfo();return}
        closeEditor()
        previous=showPrevious
        reference=showReference
        modelView?.refreshComparison()
        updateComparisonButton()
        refreshModel()
        refreshTables()
    }

    private fun showModelCredits(){
        AlertDialog.Builder(this).setTitle("Model credits").setMessage(
            (if(activeArtist!=null)"Body shape: privately imported, user-provided artist model. Stored only on this device, excluded from backup.\n\n"
                else "Body shape: CC0 MakeHuman reference surface.\n\n")+
            "Muscle atlas: human-muscle-rig © 2026 Robin Neubauer, licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). Adapted from BodyParts3D, © The Database Center for Life Science licensed under CC Attribution 4.0 International (https://dbarchive.biosciencedbc.jp/en/bodyparts3d/).\n\n"+
            "Source: https://github.com/robin38n/human-muscle-rig/releases/tag/v1.1.1. FitTrack adapted the static lite mesh's coordinate scale, palette, region mapping and compact binary format. This is an illustrative adult male anatomical reference; not personal measurements."
        ).setNeutralButton("Import body model"){_,_->pickPrivateBodyModel()}
            .setPositiveButton("Done",null).show().also{FitScreen.tint(this,it)}
    }

    private fun adultReference():AdultBodyReference?{
        val profile=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        return AdultBodyReference.from(profile.getInt("age",0),profile.getInt("height",0).toFloat())
    }

    private fun referenceEstimate():ReferenceAnthropometry.Result?{
        val profile=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        return ReferenceAnthropometry.estimate(profile.getInt("age",0),profile.getInt("height",0).toFloat(),profile.getInt("sex",-1))
    }

    // Extra survey dimensions are display only: they never enter the tape
    // circumference schema or the sculpt's morph input.
    private fun referenceKey(region:HumanBodyMesh.Region):String?=region.key?:when(region){
        HumanBodyMesh.Region.SHOULDERS->"shoulders"
        HumanBodyMesh.Region.BACK->"back"
        HumanBodyMesh.Region.FOREARM->"forearm"
        HumanBodyMesh.Region.HAND->"hand"
        HumanBodyMesh.Region.FOOT->"foot"
        else->null
    }
    private fun referenceDimension(region:HumanBodyMesh.Region):String=when(region){
        HumanBodyMesh.Region.SHOULDERS->"Shoulder circumference"
        HumanBodyMesh.Region.BACK->"Back width (interscye)"
        HumanBodyMesh.Region.FOREARM->"Forearm circumference (flexed)"
        HumanBodyMesh.Region.HAND->"Hand length"
        HumanBodyMesh.Region.FOOT->"Foot length"
        HumanBodyMesh.Region.UPPER_ARM->"Upper arm circumference (flexed)"
        else->region.label+" circumference"
    }

    private fun referencePerimeters():Map<String,Float>{
        if(!reference)return emptyMap()
        return referenceEstimate()?.perimeters().orEmpty()
    }

    private fun showReferenceInfo(){
        val adult=adultReference()
        val message=if(adult==null)
            "Reference comparison requires profile age 20 or older and a recorded height. Set these in Profile."
        else String.format(Locale.US,
            "BMI 22 comparison: %.1f kg, using your recorded height. CDC adult healthy BMI category is 18.5 to less than 25 (%.1f to less than %.1f kg at this height).\n\nReference values are estimated from measured ANSUR II U.S. Army participants using profile age, height, sex and BMI 22 comparison weight, not your current weight. Upper arm is flexed, chest is measured with a deep breath, waist at the navel. Estimates are population comparisons, not prescribed goals; tape technique and body composition vary. Current and Previous use your saved tape readings.",
            adult.comparisonKg,adult.healthyLowerKg,adult.healthyUpperExclusiveKg)
        AlertDialog.Builder(this).setTitle("About Reference").setMessage(message)
            .setPositiveButton("Done",null).show().also{FitScreen.tint(this,it)}
    }

    /** Explicit user import via the system file picker. No storage permission,
     * outgoing request, tape-history write or public asset is involved. */
    @Suppress("DEPRECATION")
    private fun pickPrivateBodyModel(){
        if(importingModel)return
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
        }
        try{startActivityForResult(intent,bodyModelImportRequest)}
        catch(_:android.content.ActivityNotFoundException){
            Toast.makeText(this,"File picker unavailable",Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Activity file picker callback")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=bodyModelImportRequest||resultCode!=RESULT_OK||importingModel)return
        val uri=data?.data?:return
        importingModel=true
        status.text="Importing offline body model…";status.visibility=View.VISIBLE
        meshExecutor.execute {
            val imported=runCatching{
                requireNotNull(contentResolver.openInputStream(uri)).use{privateModelStore.install(it)}
            }
            runOnUiThread{
                if(isDestroyed)return@runOnUiThread
                importingModel=false
                if(imported.isSuccess){
                    // The validated pack is remembered in noBackupFilesDir across restarts.
                    requestedInputs=null
                    Toast.makeText(this,"Body model imported",Toast.LENGTH_SHORT).show()
                    refreshModel()
                }else{
                    status.visibility=View.GONE
                    Toast.makeText(this,"Could not import body model. Previous model kept.",Toast.LENGTH_LONG).show()
                    requestedInputs=null;refreshModel()
                }
            }
        }
    }

    private fun updateComparisonButton() {
        comparisonTabs.forEachIndexed{index,tab->
            val selectedTab=when{reference->index==2;previous->index==1;else->index==0}
            tab.isSelected=selectedTab
            tab.isEnabled=when(index){1->hasPreviousInputs();2->adultReference()!=null;else->true}
            if(index==2)tab.contentDescription=if(tab.isEnabled)"Reference form" else "Reference form unavailable: adult age and height required"
            tab.setTextColor(if(selectedTab)palette.background else palette.text)
            tab.background=controlPill(selectedTab,14,14,6,true)
            tab.alpha=if(tab.isEnabled)1f else .55f
        }
    }

    private fun showAngle(angle:Float?){
        angleButtons.forEach{(value,tab)->
            val on=value==angle
            tab.isSelected=on
            tab.setTextColor(if(on)palette.background else palette.text)
            tab.background=controlPill(on,7,9)
            val compact=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f &&
                !(getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
            val icon=BodyDirectionIcon(if(on)palette.background else palette.text,value).apply{
                val size=dp(if(compact)14 else 16);setBounds(0,0,size,size)
            }
            tab.setCompoundDrawables(icon,null,null,null)
            // The newly assigned inset drawable resets the old padding. Restore it after.
            if(compact)tab.setPadding(dp(if(value==0f)13 else 9),0,dp(5),0)
        }
    }

    /** Reference-height visible capsules within full-height interaction targets. */
    private fun controlPill(selected:Boolean,topInset:Int,radius:Int,bottomInset:Int=topInset,comparison:Boolean=false):Drawable {
        val fill=if(selected && FitTrackTheme.isDark(this)) GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,if(comparison)
                intArrayOf(Color.rgb(158,194,250),Color.rgb(171,180,246))
                else intArrayOf(Color.rgb(143,208,249),Color.rgb(157,218,251))
        ).apply{cornerRadius=dp(radius).toFloat();setStroke(dp(1),palette.divider)}
        else FitTrackUi.round(this,if(selected)palette.accent else palette.surface,radius,palette.divider)
        val ripple=RippleDrawable(ColorStateList.valueOf((palette.accent and 0xffffff) or 0x26000000),fill,null)
        return InsetDrawable(ripple,0,dp(topInset),0,dp(bottomInset))
    }

    /** Small original orientation icon; no artwork or measurements are embedded in it. */
    private class BodyDirectionIcon(private val color:Int,private val angle:Float):Drawable(){
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            this.color=this@BodyDirectionIcon.color;style=Paint.Style.STROKE;strokeWidth=1.55f
            strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
        }
        override fun draw(canvas:Canvas){
            canvas.save();canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
            canvas.scale(bounds.width()/24f,bounds.height()/24f)
            canvas.drawCircle(12f,4.5f,3f,pen)
            val path=Path().apply{
                if(angle==90f){
                    moveTo(12f,8f);lineTo(9f,10f);lineTo(9f,16f);lineTo(11f,17f);lineTo(11f,23f)
                    moveTo(12f,8f);lineTo(15f,10f);lineTo(14f,17f);lineTo(14f,23f)
                }else{
                    moveTo(8f,23f);lineTo(8f,15f);lineTo(5f,14f);lineTo(7f,9f)
                    lineTo(17f,9f);lineTo(19f,14f);lineTo(16f,15f);lineTo(16f,23f)
                    moveTo(12f,16f);lineTo(12f,23f)
                    if(angle==180f){moveTo(12f,10f);lineTo(12f,14f)}
                }
            }
            canvas.drawPath(path,pen);canvas.restore()
        }
        override fun setAlpha(alpha:Int){pen.alpha=alpha;invalidateSelf()}
        override fun setColorFilter(filter:ColorFilter?){pen.colorFilter=filter;invalidateSelf()}
        @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
    }

    private fun previousSnapshotFor(snapshot:TapeSnapshot):TapeSnapshot? =
        TapeHistory.read(tapePrefs).firstOrNull{it.timestamp<snapshot.timestamp}

    private fun refreshTables(){
        if(!::datesCard.isInitialized)return
        val selectedSnapshot=TapeHistory.current(tapePrefs,previous)
        val shown=(previewInputs?:currentInputs).circumferences
        val values=if(reference)referencePerimeters() else shown
        val earlier=if(reference)null else previousSnapshotFor(selectedSnapshot)
        val prior=earlier?.values.orEmpty()
        val compactHeader=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f &&
            !(getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        ratioCard.removeAllViews()
        val ratio=ui.ratio(values);val earlierRatio=ui.ratio(prior)
        val ratioRow=ui.row().apply{gravity=Gravity.TOP}
        val leftRatio=ui.col().apply{setPadding(0,dp(if(compactHeader)0 else 3),0,0)}
        ui.add(leftRatio,label(if(reference&&values.isNotEmpty())"Reference waist-to-hip" else "Waist-to-Hip Ratio",12f,true).apply{
            maxLines=2
        })
        val score=ui.row()
        score.addView(label(ui.number(ratio,2),21f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true)})
        score.addView(label(ui.delta(ratio,earlierRatio,"",2),12.5f,true).apply{
            setPadding(dp(5),0,0,0)
            if(Demo.enabled(this@BodyModelActivity)&&BodyReferenceFixture.isSampleDecrease("ratio",ratio,earlierRatio))
                setTextColor(palette.success)
        })
        ui.add(leftRatio,score,3)
        ratioRow.addView(leftRatio,ui.weight(1.20f))
        ui.divider(ratioRow,44)
        val priorRatio=ui.col()
        val demo=Demo.enabled(this)
        ui.add(priorRatio,label(if(reference&&values.isNotEmpty())"Model estimate" else if(demo)"Reference (Demo)" else if(reference)"Reference form" else "Previous set",12f,true).apply{
            if(resources.configuration.fontScale<=1.15f){
                maxLines=2
            }
        })
        if(reference&&values.isNotEmpty())ui.add(priorRatio,label("Reference form",15f,true),3)
        else {
            ui.add(priorRatio,label(ui.number(if(demo)BodyReferenceFixture.ratioTarget else earlierRatio,2),15f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true)},3)
            if(demo)ui.add(priorRatio,label("Target ≤ "+ui.number(BodyReferenceFixture.ratioTarget,2),11.5f,true),2)
        }
        ratioRow.addView(priorRatio,ui.weight(.82f));ui.add(ratioCard,ratioRow)
        datesCard.removeAllViews()
        val dateRow=ui.row()
        fun dateCell(title:String,value:String,icon:String):LinearLayout=ui.row().apply{
            addView(FitTrackUi.icon(this@BodyModelActivity,icon,palette.secondaryText),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginEnd=dp(if(compactHeader){if(icon=="calendar")9 else 16}else 7)})
            val col=ui.col()
            ui.add(col,label(title,12.5f,true))
            ui.add(col,label(value,13.5f).apply{typeface=Typeface.create(FitTrackUi.sans(this@BodyModelActivity,false),500,false);if(compactHeader&&icon=="calendar")textScaleX=1.05f},3)
            addView(col,LinearLayout.LayoutParams(0,-2,1f))
        }
        val adult=if(reference)adultReference()else null
        if(adult!=null){
            dateRow.addView(dateCell("Reference weight",String.format(Locale.US,"%.1f kg",adult.comparisonKg),"calendar"),ui.weight(if(compactHeader)1.05f else 1.08f))
            ui.divider(dateRow,38)
            dateRow.addView(dateCell("BMI 22 comparison","Info  ⓘ","sync").apply{
                contentDescription="About Reference";isClickable=true;isFocusable=true;setOnClickListener{showReferenceInfo()}
            },ui.weight(if(compactHeader).95f else .92f))
        }else{
            dateRow.addView(dateCell("Measurement Set",if(reference)"Generic form" else ui.dateWithWeekday(selectedSnapshot.timestamp),"calendar"),ui.weight(if(compactHeader)1.05f else 1.08f))
            ui.divider(dateRow,38)
            dateRow.addView(dateCell("vs. Previous",earlier?.let{ui.dateWithWeekday(it.timestamp)}?:"Not recorded","sync"),ui.weight(if(compactHeader).95f else .92f))
        }
        ui.add(datesCard,dateRow)
    }

    private fun readInputs(): HumanBodyMesh.Inputs {
        val profile=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val metrics=TapeHistory.current(tapePrefs,previous).values
        return HumanBodyMesh.Inputs(profile.getInt("height",173).toFloat(),metrics)
    }

    private fun refreshModel() {
        currentInputs=readInputs()
        val input=if(reference) currentInputs.copy(circumferences=referencePerimeters(),referenceForm=true) else previewInputs ?: currentInputs
        updateInfo()
        requestMesh(input)
    }

    private fun requestMesh(input:HumanBodyMesh.Inputs, showLoading:Boolean=true) {
        if (unavailable || importingModel || requestedInputs==input || modelView==null) return
        requestedInputs=input
        val token=++revision
        status.text="Preparing offline body model…"
        status.visibility=if(showLoading) View.VISIBLE else View.GONE
        meshExecutor.execute {
            if(token!=revision)return@execute
            try {
                val candidate=privateModelStore.load()
                // A missing, corrupted, or unsupported private model does not
                // disable the existing on-device body view or tape measurement UI.
                val artistMesh=candidate?.let{runCatching{it.build(input)}.getOrNull()}
                val artist=candidate?.takeIf{artistMesh!=null}
                val mesh=artistMesh?:HumanBodyMesh.build(input)
                runOnUiThread {
                    if (isDestroyed || token!=revision || unavailable || importingModel) return@runOnUiThread
                    val changed=(activeArtist!=null)!=(artist!=null)
                    activeArtist=artist
                    if(artist==null&&(selected==HumanBodyMesh.Region.SHOULDERS||selected==HumanBodyMesh.Region.BACK))select(null)
                    modelView?.updateMesh(mesh)
                    if(changed)modelView?.selectRegion(selected)
                    modelView?.contentDescription=when{
                        artist!=null->"Interactive body model. Rotate by dragging horizontally. Private sculpt. Drag horizontally to rotate · Pinch to zoom · Tap a region. Use Select areas for accessible labels."
                        else->"Interactive body model. Rotate by dragging horizontally. Drag horizontally to rotate · Pinch to zoom · Tap a region. Use Select areas for accessible labels."
                    }
                    updateInfo();refreshVisibleMetrics?.invoke()
                    status.visibility=View.GONE
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if(!isDestroyed && token==revision && !importingModel){
                        showFallback("The 3D model could not be prepared.")
                    }
                }
            }
        }
    }

    private fun showFallback(message: String) {
        runOnUiThread {
            if(isDestroyed) return@runOnUiThread
            unavailable=true
            modelView?.visibility=View.GONE
            hotspots.visibility=View.GONE
            renderControls.forEach { it.isEnabled=false }
            status.text="$message\nYou can still select regions to view your saved measurements."
            status.visibility=View.VISIBLE
            updateInfo()
        }
    }

    private fun select(requested: HumanBodyMesh.Region?) {
        // The head remains geometry for the silhouette, never a selectable area.
        val region=requested?.takeUnless{it==HumanBodyMesh.Region.HEAD}
        if(selected!=region && editorOpen)closeEditor()
        selected=region
        if(!unavailable) modelView?.selectRegion(region)
        updateInfo()
        if(::info.isInitialized && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            info.animate().cancel();info.alpha=.72f;info.animate().alpha(1f).setDuration(170).start()
        }
    }

    private fun formatCm(value:Float) = String.format(Locale.US,"%.1f cm",value)
    private fun dateText(timestamp:Long):String {
        if(timestamp<=0L)return "Date unavailable"
        return SimpleDateFormat("dd MMM yyyy · hh:mm a",Locale.getDefault()).format(Date(timestamp))
    }

    private fun updateInfo() {
        val region=selected
        val heading=if(reference) "Reference" else if(previous)"Previous measurements" else if(currentInputs.circumferences.isEmpty())"Current · no measurements" else "Current measurements"
        editButton.visibility=if(region?.key!=null && !previous && !reference) View.VISIBLE else View.GONE
        editButton.text=if(editorOpen) "Close" else "Edit"
        editButton.contentDescription=if(editorOpen)"Close editor" else "Edit tape value"
        historyButton.visibility=if(region?.key!=null&&!reference) View.VISIBLE else View.GONE
        if(::hotspots.isInitialized)hotspots.showSelection(region)
        detailCard.visibility=if(region!=null||unavailable)View.VISIBLE else View.GONE
        info.text=region?.label?:heading
        detailMode.text=if(region==null)"Select a region for saved measurements" else heading
        detailValue.visibility=View.GONE
        detailMeta.visibility=View.GONE
        detailChange.visibility=View.GONE
        muscleLabels.removeAllViews()
        muscleLabels.visibility=View.GONE
        if(region==null)return
        val value=region.key?.let { (previewInputs?:currentInputs).circumferences[it] }?.takeIf{it.isFinite()&&it>0f}
        fun primary(text:String,description:String=text){
            detailValue.text=text
            detailValue.contentDescription=description
            detailValue.visibility=View.VISIBLE
        }
        fun meta(text:String){
            detailMeta.text=text
            detailMeta.visibility=View.VISIBLE
        }
        fun change(text:String){
            detailChange.text=text
            detailChange.visibility=View.VISIBLE
        }
        when {
            reference -> {
                val estimate=referenceKey(region)?.let{referenceEstimate()?.estimates?.get(it)}
                if(estimate!=null){
                    val formatted=formatCm(estimate.cm)
                    primary(formatted,"Reference estimate: "+formatted)
                    meta(referenceDimension(region)+" · Reference estimate")
                    change("Typical survey band "+formatCm(estimate.lowCm)+"–"+formatCm(estimate.highCm))
                } else meta("Reference estimate unavailable for this profile or region")
            }
            region.key==null -> meta("No corresponding tape input")
            previewInputs!=null -> {
                if(value!=null)primary(formatCm(value),"Preview · "+formatCm(value))
                meta(if(value!=null)"Preview only" else "Preview · No circumference")
            }
            value!=null -> {
                val saved=TapeHistory.current(tapePrefs,previous)
                val firstRecorded=TapeHistory.regionReadings(TapeHistory.read(tapePrefs).filter{it.timestamp<=saved.timestamp},region.key)
                    .firstOrNull()?.takeIf { it.values[region.key]==value }?.timestamp ?:saved.timestamp
                primary(formatCm(value),"Saved circumference: "+formatCm(value))
                meta("Saved circumference · "+dateText(firstRecorded))
                previousRegionValue(region)?.let{prior->
                    val delta=value-prior
                    change(if(delta==0f)"Unchanged from previous" else String.format(Locale.US,"%+.1f cm from previous",delta))
                }
            }
            else -> meta("No circumference entered; generic reference shape")
        }
        activeArtist?.subgroupLabels(region)?.takeIf{it.isNotEmpty()}?.let{names->
            muscleLabels.visibility=View.VISIBLE
            ui.add(muscleLabels,label("Muscle areas",11f,true))
            val colors=intArrayOf(0xffb06861.toInt(),0xff668cba.toInt(),0xffb39452.toInt(),0xff52aba3.toInt(),0xff9975bf.toInt(),0xff80a85e.toInt(),0xffc27847.toInt())
            names.chunked(2).forEachIndexed{rowIndex,pair->
                val row=ui.row()
                pair.forEachIndexed{column,name->
                    val index=rowIndex*2+column
                    val item=ui.row().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(3),dp(4),dp(3))}
                    item.addView(View(this).apply{background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(colors[index])}},
                        LinearLayout.LayoutParams(dp(8),dp(8)).apply{marginEnd=dp(5)})
                    item.addView(label(name,11.5f).apply{
                        contentDescription=name+" ("+PrivateArtistBody.subgroupPaletteNames[index]+")"
                    },LinearLayout.LayoutParams(0,-2,1f))
                    row.addView(item,LinearLayout.LayoutParams(0,-2,1f))
                }
                if(pair.size==1)row.addView(View(this),LinearLayout.LayoutParams(0,0,1f))
                ui.add(muscleLabels,row,2)
            }
        }
    }

    private fun previousRegionValue(region:HumanBodyMesh.Region):Float?{
        if(reference||previewInputs!=null)return null
        val key=region.key?:return null
        val snapshot=TapeHistory.current(tapePrefs,previous)
        val readings=TapeHistory.regionReadings(TapeHistory.read(tapePrefs).filter{it.timestamp<=snapshot.timestamp},key)
        return readings.getOrNull(1)?.values?.get(key)?.takeIf{it.isFinite()&&it>0f}
    }

    private data class HotspotValue(val value:String,val change:String)
    private fun hotspotValue(region:HumanBodyMesh.Region):HotspotValue{
        if(reference){
            val estimate=referenceKey(region)?.let{referenceEstimate()?.estimates?.get(it)?.cm}
            return if(estimate!=null)HotspotValue(formatCm(estimate),when(region){
                HumanBodyMesh.Region.BACK->"Reference width"
                HumanBodyMesh.Region.HAND,HumanBodyMesh.Region.FOOT->"Reference length"
                HumanBodyMesh.Region.UPPER_ARM,HumanBodyMesh.Region.FOREARM->"Reference estimate · flexed"
                else->"Reference estimate"
            })
                else HotspotValue("—","Reference form")
        }
        if(region.key==null)return HotspotValue("—","No tape input")
        val value=region.key?.let{(previewInputs?:currentInputs).circumferences[it]}?.takeIf{it.isFinite()&&it>0f}
        if(value==null)return HotspotValue("—","Not recorded")
        if(previewInputs!=null)return HotspotValue(formatCm(value),"Preview only")
        val prior=previousRegionValue(region)
        val change=prior?.let{100.0*(value-it)/it}?.takeIf{it.isFinite()}
        return HotspotValue(formatCm(value),change?.let{String.format(Locale.US,"%+.1f%%",it)}?:"No previous reading")
    }

    /** Native labels are anchored to the actual displayed mesh projection.
     * Current/Previous stay uncluttered. Reference overview shows every area.
     * Non-marker gestures pass through to the real model for touch rotation/pinch/pick. */
    private inner class BodyHotspots:FrameLayout(this@BodyModelActivity){
        private val regions=HumanBodyMesh.Region.values().filter{it!=HumanBodyMesh.Region.HEAD}
        private val preferredLeft=setOf(HumanBodyMesh.Region.HEAD,HumanBodyMesh.Region.SHOULDERS,
            HumanBodyMesh.Region.CHEST,HumanBodyMesh.Region.WAIST,HumanBodyMesh.Region.HIP,
            HumanBodyMesh.Region.THIGH,HumanBodyMesh.Region.FOOT)
        private val buttons=mutableMapOf<HumanBodyMesh.Region,TextView>()
        private val markerLeft=mutableMapOf<HumanBodyMesh.Region,Boolean>()
        private var anchors:Map<HumanBodyMesh.Region,PointF> = emptyMap()
        private var chosen:HumanBodyMesh.Region?=null
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        private val callout=ui.col().apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(5),dp(8),dp(5))
            background=FitTrackTheme.card(palette,11f,resources.displayMetrics.density)
            isClickable=true;isFocusable=true;setOnClickListener{select(null)}
            visibility=View.INVISIBLE
        }
        private val calloutName=label("",12f,true)
        private val calloutNumber=label("",23f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true);maxLines=1
            if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(14,23,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        private val calloutChange=label("",12f,true).apply{setTextColor(palette.accent)}
        private fun hScale(value:Int)=dp((value*resources.configuration.fontScale.coerceAtLeast(1f)).toInt())
        init{
            setWillNotDraw(false);clipChildren=true;clipToPadding=true
            regions.forEach{region->
                val button=label(region.label,12f).apply{
                    typeface=FitTrackUi.sans(this@BodyModelActivity,true);gravity=Gravity.CENTER
                    includeFontPadding=false;maxLines=2;setPadding(dp(3),dp(2),dp(3),dp(2))
                    if(android.os.Build.VERSION.SDK_INT>=26)setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    background=FitTrackUi.ripple(this@BodyModelActivity,palette.surface,12,palette.divider)
                    contentDescription=region.label+" reference label";isClickable=true;isFocusable=true
                    setOnClickListener{select(region)};visibility=View.INVISIBLE
                }
                buttons[region]=button
                addView(button,FrameLayout.LayoutParams(dp(84),hScale(46),Gravity.TOP or Gravity.LEFT))
            }
            callout.addView(calloutName,LinearLayout.LayoutParams(-1,-2))
            callout.addView(calloutNumber,LinearLayout.LayoutParams(-1,hScale(32)))
            callout.addView(calloutChange,LinearLayout.LayoutParams(-1,-2))
            addView(callout,FrameLayout.LayoutParams(dp(118),hScale(90),Gravity.TOP or Gravity.LEFT))
        }
        fun updateAnchors(values:Map<HumanBodyMesh.Region,PointF>){anchors=values;layoutMarkers()}
        fun showSelection(region:HumanBodyMesh.Region?){
            val old=chosen
            chosen=region
            if(reference){
                val estimates=referenceEstimate()?.estimates.orEmpty()
                buttons.forEach{(area,button)->
                    val cm=referenceKey(area)?.let{estimates[it]?.cm}?.takeIf{it.isFinite()&&it>0f}
                    button.text=area.label+(cm?.let{"\n"+formatCm(it)}?:"")
                    button.contentDescription=area.label+" reference label"+(cm?.let{" · "+formatCm(it)}?:"")
                }
            }
            chosen?.let{
                val value=hotspotValue(it)
                calloutName.text=it.label;calloutNumber.text=value.value;calloutChange.text=value.change
                calloutNumber.visibility=if(value.value=="—")View.GONE else View.VISIBLE
                callout.contentDescription=it.label+" selected measurement · "+value.value+" · "+value.change+" · Clear selection"
            }
            layoutMarkers()
            if(old!=chosen&&chosen!=null&&android.animation.ValueAnimator.areAnimatorsEnabled()){
                callout.animate().cancel();callout.alpha=.25f;callout.translationZ=dp(2).toFloat()
                callout.animate().alpha(1f).setDuration(180).start()
            }
        }
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);layoutMarkers()}
        private fun layoutMarkers(){
            if(width<=0||height<=0)return
            val current=chosen
            // Close-up intentionally hides the overview labels; Reset/Clear
            // restores all selectable areas in Reference. Current and Previous never show
            // unselected labels or arrows.
            val wanted=when{current!=null->listOf(current);reference->regions;else->emptyList()}
            val visible=wanted.filter{r->anchors[r]?.let{it.x in 0f..1f&&it.y in 0f..1f}==true}
            buttons.forEach{(region,v)->v.visibility=if(region in visible&&current!=region)View.VISIBLE else View.INVISIBLE}
            callout.visibility=if(current!=null&&current in visible)View.VISIBLE else View.INVISIBLE
            markerLeft.clear()
            // Split by actual projected x (limbs switch sides as body rotates),
            // then evenly balance columns with stable anatomical tie-breakers.
            val leftSet=if(visible.size==1){
                val r=visible.first();val x=anchors.getValue(r).x
                if(x<.44f||(x<=.56f&&r in preferredLeft))setOf(r)else emptySet()
            } else visible.sortedWith(compareBy<HumanBodyMesh.Region>{
                anchors.getValue(it).x+(if(it in preferredLeft)-.055f else .055f)
            }.thenBy{it.ordinal}).take((visible.size+1)/2).toSet()
            val margin=dp(3)
            val gap=dp(4)
            for(left in listOf(true,false)){
                val side=visible.filter{(it in leftSet)==left}.sortedBy{anchors.getValue(it).y}
                if(side.isEmpty())continue
                val available=(height-2*margin-gap*(side.size-1)).coerceAtLeast(side.size)
                val cap=available/side.size
                val heights=side.map{if(it==current)minOf(hScale(if(calloutNumber.visibility==View.VISIBLE)90 else 65),cap)
                    else minOf(hScale(46),cap)}
                var nextY=margin.toFloat()
                side.forEachIndexed{index,region->
                    val view=if(region==current)callout else buttons.getValue(region)
                    val boxWidth=if(region==current)minOf(dp(118),width/3)
                        else minOf(dp(84),(width*.24f).toInt().coerceAtLeast(dp(60)))
                    val boxHeight=heights[index]
                    val params=view.layoutParams as FrameLayout.LayoutParams
                    if(params.width!=boxWidth||params.height!=boxHeight){
                        params.width=boxWidth;params.height=boxHeight;view.layoutParams=params
                    }
                    // Reserve all remaining boxes before positioning this one,
                    // so even dense side/back anchors cannot overlap or clip.
                    val remaining=heights.drop(index+1).sum()+gap*(side.size-index-1)
                    val lastY=(height-margin-boxHeight-remaining).toFloat().coerceAtLeast(nextY)
                    val top=(anchors.getValue(region).y*height-boxHeight/2f).coerceIn(nextY,lastY)
                    view.translationX=if(left)margin.toFloat() else (width-boxWidth-margin).toFloat()
                    view.translationY=top
                    markerLeft[region]=left
                    nextY=top+boxHeight+gap
                }
            }
            invalidate()
        }
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val current=chosen
            for((region,left) in markerLeft){
                val box=if(region==current)callout else buttons[region]?:continue
                if(box.visibility!=View.VISIBLE)continue
                val target=anchors[region]?:continue
                val boxWidth=box.layoutParams.width
                val boxHeight=box.layoutParams.height
                val endX=box.translationX+(if(left)boxWidth else 0)
                val endY=box.translationY+boxHeight/2f
                val x=target.x*width;val y=target.y*height
                val elbow=endX+(if(left)dp(9) else -dp(9))
                pen.color=if(region==current)palette.accent else palette.secondaryText
                pen.style=Paint.Style.STROKE;pen.strokeWidth=dp(if(region==current)2 else 1).toFloat();pen.strokeCap=Paint.Cap.ROUND
                canvas.drawLine(endX,endY,elbow,endY,pen);canvas.drawLine(elbow,endY,x,y,pen)
                pen.style=Paint.Style.FILL
                canvas.drawCircle(x,y,dp(if(region==current)4 else 3).toFloat(),pen)
            }
        }
    }

    private fun showRegions() {
        val values=HumanBodyMesh.Region.values().filter{it!=HumanBodyMesh.Region.HEAD}
        val dialog=AlertDialog.Builder(this).setTitle("Select areas")
            .setItems(values.map{it.label}.toTypedArray()){_,position->select(values[position])}
            // Keep import and full legal attribution discoverable without
            // exposing an old atlas mode or permanent credits footer.
            .setNeutralButton("Model options"){_,_->showModelCredits()}
            .setPositiveButton("Import body model"){_,_->pickPrivateBodyModel()}
            .show()
        FitScreen.tint(this,dialog)
    }

    private fun openEditor() {
        val key=selected?.key?:return
        if(previous||reference)return
        editorOpen=true
        editorBinding=true
        editor.contentDescription="${selected?.label} in centimeters"
        editor.setText(currentInputs.circumferences[key]?.toString().orEmpty())
        editorBinding=false
        editRow.visibility=View.VISIBLE
        editor.clearFocus()
        updateInfo()
    }

    private fun stopPreviewTask() {
        pendingPreview?.let{previewHandler.removeCallbacks(it)}
        pendingPreview=null
    }

    private fun closeEditor() {
        stopPreviewTask()
        val hadEditor=editorOpen || previewInputs!=null
        editorOpen=false;previewInputs=null
        if(::editRow.isInitialized)editRow.visibility=View.GONE
        if(::editor.isInitialized)editor.clearFocus()
        if(hadEditor) {
            val imm=getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(editor.windowToken,0)
            refreshModel()
            refreshVisibleMetrics?.invoke()
        }
    }

    private fun editValue():Float? {
        val raw=editor.text.toString().trim().replace(',','.')
        if(raw.isEmpty())return 0f
        return raw.toFloatOrNull()?.takeIf{it.isFinite() && it>0f && it<=300f}
    }

    private fun editedValues(value:Float):Map<String,Float> {
        val key=selected?.key?:return currentInputs.circumferences
        return currentInputs.circumferences.toMutableMap().apply{
            if(value==0f)remove(key) else put(key,value)
        }
    }

    /** Debounced unsaved preview, never mutates history or switches the demo store. */
    private fun previewEdit() {
        stopPreviewTask()
        val value=editValue()
        if(value==null){
            editor.error="Use a value between 0 and 300 cm"
            previewInputs=null
            refreshModel()
            refreshVisibleMetrics?.invoke()
            return
        }
        editor.error=null
        val input=currentInputs.copy(circumferences=editedValues(value))
        previewInputs=input
        updateInfo()
        pendingPreview=Runnable {
            if(editorOpen && previewInputs==input && !isDestroyed) {
                requestMesh(input,false)
                refreshVisibleMetrics?.invoke()
            }
        }.also{previewHandler.postDelayed(it,180L)}
    }

    private fun saveEdit() {
        if(selected?.key==null || previous || reference)return
        val value=editValue()
        if(value==null){editor.error="Use a value between 0 and 300 cm";return}
        val saved=TapeHistory.save(tapePrefs,editedValues(value),Demo.now(this))
        closeEditor()
        updateComparisonButton()
        refreshModel()
        refreshVisibleMetrics?.invoke()
        Toast.makeText(this,if(saved)"Tape measurement saved" else "No changes",Toast.LENGTH_SHORT).show()
    }

    private fun showRegionHistory() {
        val region=selected?:return
        val key=region.key?:return
        val entries=TapeHistory.regionReadings(TapeHistory.read(tapePrefs),key)
        val rows=entries.mapIndexed{index,entry->
            val value=entry.values.getValue(key)
            val prior=entries.getOrNull(index+1)?.values?.get(key)
            val change=prior?.let{String.format(Locale.US," · %+.1f cm",value-it)}.orEmpty()
            "${formatCm(value)}$change\n${dateText(entry.timestamp)}"
        }
        showDataDialog(region.label+" · Tape history",
            "Saved tape measurements only. Regional body-fat percentage is not measured by the scale.",rows)
    }

    private fun showWholeBodyData() {
        val readings=ScaleHistory.read(this)
        val rows=ScaleHistory.units.keys.mapNotNull { key ->
            val c=compareSaved(readings,key,null)?:return@mapNotNull null
            "$key   ${c.display(c.value)}\n${c.latest.timestamp}"+(c.change()?.let{" · $it"}?:"")
        }
        val tape=TapeHistory.current(tapePrefs)
        val waist=tape.values["waist"]; val hip=tape.values["hip"]
        val ratio=if(waist!=null && hip!=null)listOf(
            String.format(Locale.US,"Waist-to-hip ratio   %.2f",waist/hip)+"\n"+dateText(tape.timestamp)) else emptyList()
        val tapeRows=HumanBodyMesh.Region.values().mapNotNull{region->
            val key=region.key?:return@mapNotNull null
            val v=tape.values[key]?:return@mapNotNull null
            val readings=TapeHistory.regionReadings(TapeHistory.read(tapePrefs),key)
            val previous=readings.getOrNull(1)?.values?.get(key)
            region.label+"   "+formatCm(v)+" · "+ui.delta(v,previous)+"\n"+dateText(readings.firstOrNull()?.timestamp?:tape.timestamp)
        }
        showDataDialog("Whole body data",
            "Tape values recorded locally. Latest scale composition values are whole-body estimates, not regional measurements.",tapeRows+ratio+rows)
    }

    private fun showDataDialog(title:String,description:String,entries:List<String>) {
        val body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(18),dp(10),dp(18),dp(10))
            addView(label(description,13f,true).apply{setPadding(0,0,0,dp(10))})
            if(entries.isEmpty())addView(label("No saved readings",15f))
            entries.forEach{entry->
                addView(label(entry,15f).apply{
                    background=FitTrackTheme.card(palette,13f,resources.displayMetrics.density)
                    setPadding(dp(12),dp(10),dp(12),dp(10))
                },LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(6)})
            }
        }
        val scroll=ScrollView(this).apply {addView(body);isVerticalScrollBarEnabled=true}
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(scroll).setPositiveButton("Close",null).show()
        FitScreen.tint(this,dialog)
    }

    override fun onResume() {
        super.onResume()
        resumed=true
        modelView?.onResume()
        if(previous && !hasPreviousInputs()) previous=false
        if(reference&&adultReference()==null){reference=false;requestedInputs=null}
        updateComparisonButton()
        refreshModel()
        refreshVisibleMetrics?.invoke()
    }
    override fun onPause() {
        if(editorOpen)closeEditor()
        if(resumed) modelView?.onPause()
        resumed=false
        super.onPause()
    }
    override fun onDestroy() {
        revision++
        stopPreviewTask()
        meshExecutor.shutdownNow()
        modelView?.dispose()
        super.onDestroy()
    }

    private inner class ModelView(
        private val scene: ModelRenderer,
        private val choose: (HumanBodyMesh.Region?) -> Unit
    ) : TextureView(this@BodyModelActivity), TextureView.SurfaceTextureListener {
        // SurfaceView punches a separate compositor hole into the window, which
        // can appear opaque black on some devices even with alpha EGL buffers.
        // TextureView instead composites the RGBA image with the native parent.
        private val worker=HandlerThread("FitTrackBodyGL").apply{start()}
        private val gl=Handler(worker.looper)
        private var eglDisplay=EGL14.EGL_NO_DISPLAY
        private var eglContext=EGL14.EGL_NO_CONTEXT
        private var eglSurface=EGL14.EGL_NO_SURFACE
        private var paused=true
        @Volatile private var closed=false
        private val draw=Runnable{
            if(!paused&&!closed&&eglSurface!=EGL14.EGL_NO_SURFACE){
                scene.onDrawFrame(null)
                if(!EGL14.eglSwapBuffers(eglDisplay,eglSurface)) {
                    runOnUiThread{if(!isDestroyed)showFallback("Unable to display the offline 3D model.")}
                }
            }
        }
        private fun queueEvent(run:()->Unit){if(!closed)gl.post(run)}
        private fun requestRender(){if(!closed){gl.removeCallbacks(draw);gl.post(draw)}}
        fun onResume(){queueEvent{paused=false};requestRender()}
        fun onPause(){queueEvent{paused=true};gl.removeCallbacks(draw)}
        fun dispose(){
            if(closed)return
            closed=true
            gl.removeCallbacks(draw)
            gl.post{releaseEgl();worker.quitSafely()}
        }
        private fun releaseEgl(){
            if(eglDisplay!=EGL14.EGL_NO_DISPLAY){
                EGL14.eglMakeCurrent(eglDisplay,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
                if(eglSurface!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(eglDisplay,eglSurface)
                if(eglContext!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(eglDisplay,eglContext)
                EGL14.eglTerminate(eglDisplay);EGL14.eglReleaseThread()
            }
            eglDisplay=EGL14.EGL_NO_DISPLAY
            eglSurface=EGL14.EGL_NO_SURFACE
            eglContext=EGL14.EGL_NO_CONTEXT
        }
        private fun createEgl(surface:SurfaceTexture,w:Int,h:Int){
            releaseEgl()
            try{
                eglDisplay=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                check(eglDisplay!=EGL14.EGL_NO_DISPLAY)
                check(EGL14.eglInitialize(eglDisplay,IntArray(1),0,IntArray(1),0))
                val attributes=intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,
                    EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_DEPTH_SIZE,16,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,EGL14.EGL_NONE)
                val configs=arrayOfNulls<android.opengl.EGLConfig>(1)
                val count=IntArray(1)
                check(EGL14.eglChooseConfig(eglDisplay,attributes,0,configs,0,1,count,0)&&count[0]>0)
                val config=requireNotNull(configs[0])
                eglContext=EGL14.eglCreateContext(eglDisplay,config,EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
                check(eglContext!=EGL14.EGL_NO_CONTEXT)
                eglSurface=EGL14.eglCreateWindowSurface(eglDisplay,config,surface,intArrayOf(EGL14.EGL_NONE),0)
                check(eglSurface!=EGL14.EGL_NO_SURFACE)
                check(EGL14.eglMakeCurrent(eglDisplay,eglSurface,eglSurface,eglContext))
                scene.onSurfaceCreated(null,null)
                scene.onSurfaceChanged(null,w,h)
                if(!paused)draw.run()
            }catch(_:Exception){
                releaseEgl()
                runOnUiThread{if(!isDestroyed)showFallback("Unable to initialize the offline 3D renderer.")}
            }
        }
        override fun onSurfaceTextureAvailable(surface:SurfaceTexture,width:Int,height:Int){
            queueEvent{createEgl(surface,width,height)}
        }
        override fun onSurfaceTextureSizeChanged(surface:SurfaceTexture,width:Int,height:Int){
            queueEvent{if(eglSurface!=EGL14.EGL_NO_SURFACE)scene.onSurfaceChanged(null,width,height)};requestRender()
        }
        override fun onSurfaceTextureDestroyed(surface:SurfaceTexture):Boolean{
            if(closed)return true
            queueEvent{releaseEgl();surface.release()}
            return false // The GL worker releases after its last use.
        }
        override fun onSurfaceTextureUpdated(surface:SurfaceTexture){}
        private var yaw=0f
        private var pitch=0f
        private var zoom=1f
        private var zoomBeforeSelection:Float?=null
        private var focusRegion:HumanBodyMesh.Region?=null
        private var downX=0f; private var downY=0f
        private var previousX=0f; private var previousY=0f
        private var moved=false
        // Model claims horizontal drags and multi-touch only; a vertical swipe
        // remains available to the surrounding page scroll.
        private var horizontalDrag=false
        private var multiTouch=false
        private val slop=ViewConfiguration.get(context).scaledTouchSlop
        private val scale=ScaleGestureDetector(context,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                moved=true
                adjustZoom(detector.scaleFactor)
                return true
            }
        })
        init {
            isOpaque=false
            surfaceTextureListener=this
            contentDescription="Interactive body model. Rotate by dragging horizontally. Drag horizontally to rotate · Pinch to zoom · Tap a region. Use Select areas for accessible labels."
            isClickable=true
        }
        private fun refresh() {
            val y=yaw; val p=pitch; val z=zoom;val focus=focusRegion
            val referenceOverview=reference&&focus==null
            queueEvent { scene.yaw=y; scene.pitch=p; scene.zoom=z;scene.focus=focus;scene.referenceOverview=referenceOverview }
            requestRender()
        }
        fun refreshComparison(){refresh()}
        private var rotationAnim:android.animation.ValueAnimator?=null
        fun setAngle(value:Float){
            rotationAnim?.cancel()
            pitch=0f
            if(!android.animation.ValueAnimator.areAnimatorsEnabled()){yaw=value;refresh();return}
            val turn=((value-yaw+540f)%360f)-180f
            rotationAnim=android.animation.ValueAnimator.ofFloat(yaw,yaw+turn).apply{
                duration=240;addUpdateListener{yaw=it.animatedValue as Float;refresh()};start()
            }
        }
        fun reset() { rotationAnim?.cancel();choose(null);yaw=0f; pitch=0f; zoom=1f;refresh();zoomLabel.text="100%";showAngle(0f) }
        fun adjustZoom(factor: Float) { zoom=(zoom*factor).coerceIn(.7f,5f); refresh();zoomLabel.text="${(zoom*100f).toInt()}%" }
        fun updateMesh(mesh: HumanBodyMesh.Mesh) { queueEvent { scene.updateMesh(mesh) }; requestRender() }
        fun selectRegion(region: HumanBodyMesh.Region?) {
            val next=region
            val old=focusRegion
            if(next!=null&&old!=next){
                if(old==null)zoomBeforeSelection=zoom
                zoom=when(next){
                    HumanBodyMesh.Region.HEAD,HumanBodyMesh.Region.NECK,HumanBodyMesh.Region.WRIST,
                    HumanBodyMesh.Region.HAND,HumanBodyMesh.Region.FOOT->4.2f
                    HumanBodyMesh.Region.SHOULDERS,HumanBodyMesh.Region.CHEST,HumanBodyMesh.Region.BACK->3f
                    else->3.3f
                }
            }
            if(old!=null&&next==null){zoom=zoomBeforeSelection?:1f;zoomBeforeSelection=null}
            focusRegion=next
            zoomLabel.text="${(zoom*100f).toInt()}%"
            queueEvent { scene.selected=region?.ordinal?.toFloat() ?: -100f }
            refresh()
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            scale.onTouchEvent(event)
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    rotationAnim?.cancel();downX=event.x; downY=event.y; previousX=event.x; previousY=event.y
                    moved=false;horizontalDrag=false;multiTouch=false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    moved=true;multiTouch=true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx=abs(event.x-downX);val dy=abs(event.y-downY)
                    if(!moved&&(dx>slop||dy>slop)){
                        moved=true
                        horizontalDrag=dx>dy
                        parent?.requestDisallowInterceptTouchEvent(horizontalDrag)
                    }
                    if(event.pointerCount==1 && !scale.isInProgress && horizontalDrag && !multiTouch) {
                        yaw=(yaw+(event.x-previousX)*.32f)%360f
                        pitch=(pitch+(event.y-previousY)*.20f).coerceIn(-32f,32f)
                        showAngle(null);refresh()
                    }
                    previousX=event.x; previousY=event.y
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val remaining=if(event.actionIndex==0) 1 else 0
                    previousX=event.getX(remaining); previousY=event.getY(remaining)
                }
                MotionEvent.ACTION_UP -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if(!moved) {
                        performClick()
                        val hit=scene.pick(event.x,event.y,width,height)
                        val angle=((yaw%360f)+360f)%360f
                        choose(if(activeArtist==null&&hit==HumanBodyMesh.Region.CHEST&&angle in 135f..225f)
                            HumanBodyMesh.Region.BACK else hit)
                    }
                }
                MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
    }

    private class ModelRenderer(
        private val colors: FitTrackTheme.Palette,
        private val error: (String) -> Unit,
        private val projectedMarkers:(Map<HumanBodyMesh.Region,PointF>)->Unit
    ) : GLSurfaceView.Renderer {
        private var program=0
        private var viewportWidth=1; private var viewportHeight=1
        private var vertexBuffer: FloatBuffer?=null
        private var clothingBuffer: FloatBuffer?=null
        private var atlasColorBuffer:FloatBuffer?=null
        private var subgroupBuffer:FloatBuffer?=null
        private var sculptTintBuffer:ByteBuffer?=null
        private var waistTintBuffer:ByteBuffer?=null
        private var seamlessContour=false
        private var mesh: HumanBodyMesh.Mesh?=null
        var yaw=0f; var pitch=0f; var zoom=1f; var selected=-100f
        private val projection=FloatArray(16); private val model=FloatArray(16); private val mvp=FloatArray(16)
        private data class Picking(val vertices: FloatArray,val matrix: FloatArray)
        @Volatile private var picking: Picking?=null
        private var markerPositions:Map<HumanBodyMesh.Region,FloatArray> = emptyMap()
        var focus:HumanBodyMesh.Region?=null
        var referenceOverview=false

        override fun onSurfaceCreated(gl: GL10?,config: EGLConfig?) {
            try {
                program=linkProgram()
                GLES20.glEnable(GLES20.GL_DEPTH_TEST)
                GLES20.glDisable(GLES20.GL_CULL_FACE)
                GLES20.glClearColor(0f,0f,0f,0f)
            } catch (_: RuntimeException) { program=0; error("Unable to initialize the offline 3D renderer.") }
        }
        override fun onSurfaceChanged(gl: GL10?,width: Int,height: Int) {
            viewportWidth=width.coerceAtLeast(1); viewportHeight=height.coerceAtLeast(1)
            GLES20.glViewport(0,0,viewportWidth,viewportHeight)
        }
        fun updateMesh(value: HumanBodyMesh.Mesh) {
            mesh=value
            markerPositions=HumanBodyMesh.hotspotAnchors(value.vertices,true).toMutableMap().apply{
                // Older bundled topology lacks dedicated shoulders/back IDs.
                // Derive those landmarks from real upper-arm and posterior
                // chest vertices only; no fixed screen-space points.
                fun missingAnchor(target:HumanBodyMesh.Region,from:HumanBodyMesh.Region,
                    include:(Float,Float,Float)->Boolean){
                    if(containsKey(target))return
                    val sum=FloatArray(3);var count=0
                    for(i in value.vertices.indices step 7){
                        if(value.vertices[i+6].toInt()!=from.ordinal)continue
                        val x=value.vertices[i];val y=value.vertices[i+1];val z=value.vertices[i+2]
                        if(!include(x,y,z)||!x.isFinite()||!y.isFinite()||!z.isFinite())continue
                        sum[0]+=x;sum[1]+=y;sum[2]+=z;count++
                    }
                    if(count>0)put(target,floatArrayOf(sum[0]/count,sum[1]/count,sum[2]/count,1f))
                }
                missingAnchor(HumanBodyMesh.Region.SHOULDERS,HumanBodyMesh.Region.UPPER_ARM){x,y,_->x>0f&&y>.45f}
                missingAnchor(HumanBodyMesh.Region.BACK,HumanBodyMesh.Region.CHEST){_,_,z->z<0f}
            }
            vertexBuffer=fillBuffer(vertexBuffer,value.vertices)
            clothingBuffer=fillBuffer(clothingBuffer,value.clothing)
            atlasColorBuffer=value.atlasColors?.let{fillBuffer(atlasColorBuffer,it)}
            subgroupBuffer=value.subgroups?.let{fillBuffer(subgroupBuffer,it)}
            seamlessContour=value.seamlessTints!=null
            sculptTintBuffer=(value.seamlessTints?:value.sculptTints)?.let{rgba->
                val tint=sculptTintBuffer?.takeIf{it.capacity()>=rgba.size}?:ByteBuffer.allocateDirect(rgba.size)
                tint.clear();tint.put(rgba);tint.flip();tint
            }
            waistTintBuffer=(if(seamlessContour)null else value.waistTints)?.let{rgba->
                val tint=waistTintBuffer?.takeIf{it.capacity()>=rgba.size}?:ByteBuffer.allocateDirect(rgba.size)
                tint.clear();tint.put(rgba);tint.flip();tint
            }
        }
        private fun fillBuffer(existing:FloatBuffer?,values:FloatArray):FloatBuffer {
            val buffer=existing?.takeIf{it.capacity()>=values.size}
                ?:ByteBuffer.allocateDirect(values.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buffer.clear();buffer.put(values);buffer.flip()
            return buffer
        }
        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val buffer=vertexBuffer ?: return
            val body=mesh ?: return
            val cloth=clothingBuffer ?: return
            if(program==0) return
            val aspect=viewportWidth.toFloat()/viewportHeight
            // Preserve proportions while leaving modest gutters for the
            // full-body reference labels. Selected close-ups use the whole viewport.
            val yExtent=maxOf(.995f,.40f/aspect)*(if(referenceOverview)1.13f else 1f)/zoom
            val xExtent=yExtent*aspect
            Matrix.orthoM(projection,0,-xExtent,xExtent,-yExtent,yExtent,.1f,10f)
            Matrix.setIdentityM(model,0)
            Matrix.translateM(model,0,0f,0f,-3f)
            Matrix.rotateM(model,0,pitch,1f,0f,0f)
            Matrix.rotateM(model,0,yaw,0f,1f,0f)
            focus?.let{markerPositions[it]}?.let{anchor->
                val point=FloatArray(4)
                Matrix.multiplyMV(point,0,model,0,anchor,0)
                model[12]-=point[0];model[13]-=point[1]
            }
            Matrix.multiplyMM(mvp,0,projection,0,model,0)
            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"uMvp"),1,false,mvp,0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"uModel"),1,false,model,0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uSelected"),selected)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uAtlas"),if(atlasColorBuffer!=null)1f else 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uSculpt"),if(subgroupBuffer!=null)1f else 0f)
            val waistContour=!seamlessContour&&selected==HumanBodyMesh.Region.WAIST.ordinal.toFloat()&&waistTintBuffer!=null
            val activeTint=if(waistContour)waistTintBuffer else sculptTintBuffer
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uWaistContour"),if(waistContour)1f else 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uSeamlessContour"),if(seamlessContour)1f else 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uSmoothContour"),if(activeTint!=null)1f else 0f)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(program,"uAccent"),Color.red(colors.accent)/255f,Color.green(colors.accent)/255f,Color.blue(colors.accent)/255f)
            val position=GLES20.glGetAttribLocation(program,"aPosition")
            val normal=GLES20.glGetAttribLocation(program,"aNormal")
            val region=GLES20.glGetAttribLocation(program,"aRegion")
            val clothing=GLES20.glGetAttribLocation(program,"aClothing")
            val atlasColor=GLES20.glGetAttribLocation(program,"aAtlasColor")
            val subgroup=GLES20.glGetAttribLocation(program,"aSubgroup")
            val sculptTint=GLES20.glGetAttribLocation(program,"aSculptTint")
            buffer.position(0)
            GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,28,buffer)
            buffer.position(3)
            GLES20.glVertexAttribPointer(normal,3,GLES20.GL_FLOAT,false,28,buffer)
            buffer.position(6)
            GLES20.glVertexAttribPointer(region,1,GLES20.GL_FLOAT,false,28,buffer)
            GLES20.glEnableVertexAttribArray(position); GLES20.glEnableVertexAttribArray(normal); GLES20.glEnableVertexAttribArray(region)
            cloth.position(0)
            GLES20.glVertexAttribPointer(clothing,1,GLES20.GL_FLOAT,false,4,cloth)
            GLES20.glEnableVertexAttribArray(clothing)
            atlasColorBuffer?.let{rgb->
                rgb.position(0);GLES20.glVertexAttribPointer(atlasColor,3,GLES20.GL_FLOAT,false,12,rgb);GLES20.glEnableVertexAttribArray(atlasColor)
            }?:run{GLES20.glDisableVertexAttribArray(atlasColor);GLES20.glVertexAttrib3f(atlasColor,0f,0f,0f)}
            subgroupBuffer?.let{groups->
                groups.position(0);GLES20.glVertexAttribPointer(subgroup,1,GLES20.GL_FLOAT,false,4,groups);GLES20.glEnableVertexAttribArray(subgroup)
            }?:run{GLES20.glDisableVertexAttribArray(subgroup);GLES20.glVertexAttrib1f(subgroup,0f)}
            activeTint?.let{tint->
                tint.position(0);GLES20.glVertexAttribPointer(sculptTint,4,GLES20.GL_UNSIGNED_BYTE,true,4,tint);GLES20.glEnableVertexAttribArray(sculptTint)
            }?:run{GLES20.glDisableVertexAttribArray(sculptTint);GLES20.glVertexAttrib4f(sculptTint,0f,0f,0f,1f)}
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,body.vertexCount)
            GLES20.glDisableVertexAttribArray(sculptTint)
            GLES20.glDisableVertexAttribArray(subgroup)
            GLES20.glDisableVertexAttribArray(atlasColor)
            GLES20.glDisableVertexAttribArray(clothing)
            GLES20.glDisableVertexAttribArray(position); GLES20.glDisableVertexAttribArray(normal); GLES20.glDisableVertexAttribArray(region)
            picking=Picking(body.vertices,mvp.copyOf())
            val points=markerPositions.mapValues{(_,position)->
                val clip=FloatArray(4)
                Matrix.multiplyMV(clip,0,mvp,0,position,0)
                PointF((clip[0]/clip[3]+1f)/2f,(1f-clip[1]/clip[3])/2f)
            }
            projectedMarkers(points)
        }

        /** Orthographic screen-space triangle hit testing, frontmost region wins. */
        fun pick(x: Float,y: Float,width: Int,height: Int): HumanBodyMesh.Region? {
            val frame=picking ?: return null
            return HumanBodyMesh.pickRegion(frame.vertices,frame.matrix,x,y,width,height)
                ?.takeUnless{it==HumanBodyMesh.Region.HEAD}
        }

        private fun compile(type: Int,source: String): Int {
            val shader=GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader,source); GLES20.glCompileShader(shader)
            val result=IntArray(1); GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,result,0)
            if(result[0]==0) { GLES20.glDeleteShader(shader); throw IllegalStateException("Shader compile failed") }
            return shader
        }
        private fun linkProgram(): Int {
            val v=compile(GLES20.GL_VERTEX_SHADER,"""
                attribute vec3 aPosition;
                attribute vec3 aNormal;
                attribute float aRegion;
                attribute float aClothing;
                attribute vec3 aAtlasColor;
                attribute float aSubgroup;
                attribute vec4 aSculptTint;
                uniform mat4 uMvp;
                uniform mat4 uModel;
                varying mediump vec3 vNormal;
                varying mediump float vRegion;
                varying mediump float vClothing;
                varying mediump vec3 vLocal;
                varying mediump vec3 vAtlasColor;
                varying mediump float vSubgroup;
                varying mediump vec4 vSculptTint;
                void main() {
                    vAtlasColor=aAtlasColor;
                    vSubgroup=aSubgroup;
                    vSculptTint=aSculptTint;
                    vLocal = aPosition;
                    gl_Position = uMvp * vec4(aPosition,1.0);
                    vNormal = normalize((uModel * vec4(aNormal,0.0)).xyz);
                    vRegion = aRegion;
                    vClothing = aClothing;
                }
            """.trimIndent())
            val f=compile(GLES20.GL_FRAGMENT_SHADER,"""
                precision mediump float;
                varying mediump vec3 vNormal;
                varying mediump float vRegion;
                varying mediump float vClothing;
                varying mediump vec3 vLocal;
                varying mediump vec3 vAtlasColor;
                varying mediump float vSubgroup;
                varying mediump vec4 vSculptTint;
                uniform float uAtlas;
                uniform float uSculpt;
                uniform float uSmoothContour;
                uniform float uWaistContour;
                uniform float uSeamlessContour;
                uniform float uSelected;
                uniform vec3 uAccent;
                float area(vec2 p,vec2 center,vec2 radii) {
                    vec2 q=(p-center)/radii;
                    return 1.0-smoothstep(0.45,1.0,dot(q,q));
                }
                void main() {
                    vec3 n = normalize(vNormal);
                    float key = max(dot(n,normalize(vec3(-0.5,0.75,1.0))),0.0);
                    float fill = max(dot(n,normalize(vec3(0.8,-0.1,0.4))),0.0);
                    float rim = pow(1.0-abs(n.z),2.0)*0.10;
                    float spec=pow(max(dot(n,normalize(vec3(-0.32,0.45,1.0))),0.0),18.0);
                    float shade = 0.31 + key*0.52 + fill*0.19 + rim + spec*0.028;
                    vec3 material = vec3(0.79,0.76,0.74);
                    // Schematic superficial group locations on the existing CC0
                    // reference surface. Not a segmented anatomy atlas or scan.
                    vec2 p=vec2(abs(vLocal.x),vLocal.y);
                    float front=smoothstep(-0.015,0.045,vLocal.z);
                    float pec=area(p,vec2(.095,.493),vec2(.085,.105));
                    float abs1=area(p,vec2(.041,.375),vec2(.037,.053));
                    float abs2=area(p,vec2(.041,.271),vec2(.037,.048));
                    float oblique=area(p,vec2(.125,.280),vec2(.060,.135));
                    float backLat=area(p,vec2(.12,.450),vec2(.10,.19));
                    float trap=area(p,vec2(.055,.570),vec2(.065,.13));
                    float deltoid=area(p,vec2(.236,.505),vec2(.078,.105));
                    float arm=area(p,vec2(.279,.312),vec2(.052,.153));
                    float calf=area(p,vec2(.126,-.575),vec2(.074,.165));
                    float trunkGuide=mix(max(backLat,trap),max(pec,max(abs1,max(abs2,oblique))),front);
                    float guide=max(trunkGuide,max(deltoid,max(arm,calf)))*.52;
                    material=mix(material,vec3(.62,.30,.29),guide);
                    if(uAtlas>0.5)material=vAtlasColor;
                    float covered = smoothstep(0.0,1.0,vClothing);
                    // Opaque graphite fitted trunks, not an anatomical/fat overlay.
                    material = mix(material,vec3(0.22,0.25,0.31),covered);
                    if(uSculpt>0.5) {
                        // Real artist geometry; no schematic global muscle mask.
                        // The clay-like surface uses richer directional contrast
                        // and a subtle real-normal highlight; it remains a neutral
                        // educational sculpt and no texture is synthesized.
                        float sculptKey=pow(max(dot(n,normalize(vec3(-.28,.80,1.0))),0.0),1.20);
                        float sculptFill=max(dot(n,normalize(vec3(.75,-.22,.65))),0.0);
                        float sculptSpec=pow(max(dot(n,normalize(vec3(-.25,.40,1.0))),0.0),15.0);
                        float sculptRim=pow(1.0-abs(n.z),2.0);
                        // Fine, bounded clay-surface grain in model coordinates; no image or baked scan.
                        float grain=sin(vLocal.x*743.0+vLocal.y*319.0)*sin(vLocal.y*691.0-vLocal.z*471.0)*sin(vLocal.z*557.0+vLocal.x*263.0);
                        shade=.145+.78*sculptKey+.14*sculptFill+.065*sculptSpec+.095*sculptRim;
                        shade*=1.0+.012*grain;
                        material=vec3(.72,.73,.76);
                        if(uSeamlessContour>0.5){
                            // Mesh-space adjacent colors share full interior coverage.
                            // Only the selected region exterior is feathered to neutral.
                            if(abs(vRegion-uSelected)<0.25)material=mix(material,vSculptTint.rgb,.82*vSculptTint.a);
                        }else if(uWaistContour>0.5){
                            // Adjacent triangles share the same reference vertex
                            // value. This avoids hard face-ID boundaries and the
                            // opaque rectangular fill of the previous waist.
                            float alpha=smoothstep(.01,.99,vSculptTint.a);
                            float edge=smoothstep(.12,.48,alpha)*(1.0-smoothstep(.48,.90,alpha));
                            vec3 tint=mix(vSculptTint.rgb,vec3(.96,.93,.92),.34*edge);
                            material=mix(material,tint,.78*alpha)+vSculptTint.rgb*(.072*edge);
                        }else if(abs(vRegion-uSelected)<0.25){
                            vec3 tint=vec3(.40,.57,.59);
                            if(abs(vSubgroup-1.0)<.25)tint=vec3(.69,.41,.38);
                            else if(abs(vSubgroup-2.0)<.25)tint=vec3(.40,.55,.73);
                            else if(abs(vSubgroup-3.0)<.25)tint=vec3(.70,.58,.32);
                            else if(abs(vSubgroup-4.0)<.25)tint=vec3(.32,.67,.64);
                            else if(abs(vSubgroup-5.0)<.25)tint=vec3(.60,.46,.75);
                            else if(abs(vSubgroup-6.0)<.25)tint=vec3(.50,.66,.37);
                            else if(abs(vSubgroup-7.0)<.25)tint=vec3(.76,.47,.28);
                            if(uSmoothContour>0.5)material=mix(material,vSculptTint.rgb,.80*smoothstep(0.08,0.86,vSculptTint.a));
                            else material=mix(material,tint,.76);
                        }
                    }else if(abs(vRegion-uSelected)<0.25)material=mix(material,uAccent,.62);
                    gl_FragColor = vec4(material*shade,1.0);
                }
            """.trimIndent())
            val p=GLES20.glCreateProgram()
            GLES20.glAttachShader(p,v); GLES20.glAttachShader(p,f); GLES20.glLinkProgram(p)
            val result=IntArray(1); GLES20.glGetProgramiv(p,GLES20.GL_LINK_STATUS,result,0)
            GLES20.glDeleteShader(v); GLES20.glDeleteShader(f)
            if(result[0]==0) { GLES20.glDeleteProgram(p); throw IllegalStateException("Shader link failed") }
            return p
        }
    }
}

