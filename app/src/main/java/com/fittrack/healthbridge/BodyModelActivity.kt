package com.fittrack.healthbridge

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.ColorFilter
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
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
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
    private lateinit var info: TextView
    private lateinit var status: TextView
    private lateinit var comparisonTabs: List<Button>
    private lateinit var keyMeasurements: LinearLayout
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
    private var revision = 0
    private var resumed = false
    private var unavailable = false
    private val palette get() = FitTrackTheme.palette(this)
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        if(FitTrackTheme.isDark(this))setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        root=ui.col()
        ui.editorialHeader(root,"Body View","Body measurements overview · Illustrative model, not body scan.")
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

        // The approved composition: full interactive mesh at left, compact live key data at right.
        val composition=ui.row().apply{gravity=Gravity.TOP}
        val modelColumn=ui.col().apply{gravity=Gravity.CENTER_HORIZONTAL}
        container=FrameLayout(this)
        container.addView(ui.floorGlow(),FrameLayout.LayoutParams(-1,dp(30),Gravity.BOTTOM))
        val modelHeight=if(resources.configuration.screenWidthDp<350)310 else 340
        modelColumn.addView(container,LinearLayout.LayoutParams(-1,dp(modelHeight)))
        status=label("Preparing offline body model…",12f,true).apply{
            gravity=Gravity.CENTER;setPadding(dp(5),dp(8),dp(5),dp(8))
        }
        container.addView(status,FrameLayout.LayoutParams(-1,-1))
        // Single-line TextView.setSingleLine resets its minimum-height mode to one line.
        // Keep the reference caption typography, but explicitly reserve its clickable height.
        val largeCaption=resources.configuration.fontScale>1.15f ||
            (getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        val captionHeight=if(largeCaption)48 else 24
        val caption=label("Illustrative model, not body scan.",8.8f,true).apply{
            gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if(!largeCaption){setPadding(0,dp(6),0,0);textScaleX=.9f}
            if(largeCaption)maxLines=2 else setSingleLine(true)
            minHeight=dp(captionHeight)
            contentDescription="Select region";isClickable=true;isFocusable=true;setOnClickListener{showRegions()}
        }
        modelColumn.addView(caption,LinearLayout.LayoutParams(-1,dp(captionHeight)))
        composition.addView(modelColumn,LinearLayout.LayoutParams(0,-2,.39f).apply{marginEnd=dp(7)})
        val right=ui.col()
        keyMeasurements=ui.card(12,12).apply{setPadding(dp(12),dp(10),dp(12),dp(4))}
        ui.add(right,keyMeasurements)
        detailCard=ui.card(12,10).apply{visibility=View.GONE}
        info=label("",14f).apply { setTypeface(null,Typeface.BOLD); accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.add(detailCard,info)
        editButton=action("Edit tape value"){if(editorOpen)closeEditor() else openEditor()}.apply{visibility=View.GONE}
        historyButton=action("History"){showRegionHistory()}.apply{visibility=View.GONE}
        val selectionActions=ui.row()
        selectionActions.addView(editButton,weighted())
        selectionActions.addView(historyButton,weighted())
        ui.add(detailCard,selectionActions,6)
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
        ui.add(detailCard,action("Done","Clear selection"){select(null)},5)
        ui.add(right,detailCard)
        ratioCard=ui.card(12,12).apply{
            // The approved demo's extra sample target caption fits the same reference panel.
            val vertical=if(Demo.enabled(this@BodyModelActivity))12 else 16
            setPadding(dp(12),dp(vertical),dp(12),dp(vertical))
        }
        ui.add(right,ratioCard,8)
        composition.addView(right,LinearLayout.LayoutParams(0,-2,.61f).apply{topMargin=dp(11)})
        ui.add(root,composition,8)

        val orientation=ui.row().apply{
            background=FitTrackUi.round(this@BodyModelActivity,palette.surface,14,palette.divider)
            setPadding(dp(6),dp(3),dp(6),dp(3))
        }
        val compactOrientation=resources.configuration.screenWidthDp>=360 &&
            resources.configuration.fontScale<=1.12f &&
            !(getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        fun orientationButton(value:String,angle:Float){
            val control=action(value){modelView?.setAngle(angle);showAngle(angle)}
            control.textSize=11.5f;control.compoundDrawablePadding=dp(3)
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
        datesCard=ui.card(14,9).apply{
            setPadding(dp(20),dp(9),dp(20),dp(9))
            contentDescription="Measurements";isClickable=true;isFocusable=true
            setOnClickListener{closeEditor();startActivity(Intent(this@BodyModelActivity,BodyMeasurementsActivity::class.java))}
        }
        ui.add(root,datesCard,10)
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
            val scene=ModelRenderer(palette,::showFallback)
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
        backgroundTintList=null;stateListAnimator=null;elevation=0f;background=FitTrackUi.ripple(this@BodyModelActivity,palette.surface,14,palette.divider);text=value; contentDescription=description; textSize=12f; typeface=FitTrackUi.sans(this@BodyModelActivity,true);isAllCaps=false
        setTextColor(palette.text); minHeight=dp(48)
        minimumWidth=0; minWidth=0; setPadding(dp(6),0,dp(6),0)
        setOnClickListener { click() }
    }

    private fun hasPreviousInputs() =
        tapePrefs.contains("previous_time")

    private fun applyComparison(showPrevious:Boolean,showReference:Boolean){
        closeEditor()
        previous=showPrevious
        reference=showReference
        updateComparisonButton()
        refreshModel()
        refreshTables()
    }

    private fun updateComparisonButton() {
        comparisonTabs.forEachIndexed{index,tab->
            val selectedTab=when{reference->index==2;previous->index==1;else->index==0}
            tab.isSelected=selectedTab
            tab.isEnabled=index!=1||hasPreviousInputs()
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
        if(!::keyMeasurements.isInitialized)return
        val selectedSnapshot=TapeHistory.current(tapePrefs,previous)
        val shown=(previewInputs?:currentInputs).circumferences
        val values=if(reference)emptyMap() else shown
        val earlier=if(reference)null else previousSnapshotFor(selectedSnapshot)
        val prior=earlier?.values.orEmpty()
        keyMeasurements.removeAllViews()
        val compactHeader=resources.configuration.screenWidthDp>=360 && resources.configuration.fontScale<=1.12f &&
            !(getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        val header=ui.row().apply{
            if(compactHeader)gravity=Gravity.TOP
            minimumHeight=dp(if(resources.configuration.fontScale>1.15f)46 else 42);contentDescription="Whole body data";isClickable=true;isFocusable=true
            setOnClickListener{showWholeBodyData()}
        }
        header.addView(ui.referenceIcon("tape_reel",if(FitTrackTheme.isDark(this))Color.rgb(177,158,245) else Color.rgb(116,94,177)),LinearLayout.LayoutParams(dp(27),dp(27)).apply{marginEnd=dp(13);if(compactHeader)topMargin=dp(3)})
        val heading=ui.col().apply{if(compactHeader)setPadding(0,dp(1),0,0)}
        ui.add(heading,label("Key Measurements",12.7f).apply{
            typeface=if(compactHeader)Typeface.create(FitTrackUi.sans(this@BodyModelActivity,false),600,false) else FitTrackUi.sans(this@BodyModelActivity,true)
        })
        ui.add(heading,label(when{reference->"Generic reference form";previous->"Previous measurements · vs. prior";else->"Circumference · Current vs. Previous"},9f,true).apply{
            if(resources.configuration.fontScale<=1.15f){
                maxLines=1
                setAutoSizeTextTypeUniformWithConfiguration(8,9,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        },2)
        header.addView(heading,LinearLayout.LayoutParams(0,-2,1f))
        ui.add(keyMeasurements,header)
        for(region in listOf(HumanBodyMesh.Region.CHEST,HumanBodyMesh.Region.WAIST,HumanBodyMesh.Region.HIP,HumanBodyMesh.Region.UPPER_ARM,HumanBodyMesh.Region.THIGH)){
            val key=requireNotNull(region.key);val v=values[key]
            ui.line(keyMeasurements)
            val row=ui.row().apply{
                minimumHeight=dp(if(resources.configuration.fontScale>1.15f)48 else 39);isClickable=true;isFocusable=true
                contentDescription=region.label+" "+(v?.let{formatCm(it)}?:"Not recorded")
                background=FitTrackUi.ripple(this@BodyModelActivity,Color.TRANSPARENT,4)
                setOnClickListener{select(region)}
            }
            row.addView(label(if(region==HumanBodyMesh.Region.UPPER_ARM)"Upper Arm" else region.label,12f).apply{maxLines=2},LinearLayout.LayoutParams(0,-2,1.03f))
            row.addView(label("",16f).apply{
                val measurement=v?.let{formatCm(it)}?:"—"
                text=SpannableString(measurement).apply{if(measurement.endsWith(" cm"))setSpan(RelativeSizeSpan(.76f),measurement.length-3,measurement.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
                typeface=FitTrackUi.sans(this@BodyModelActivity,true);gravity=Gravity.END
                if(compactHeader)textScaleX=1f
            },LinearLayout.LayoutParams(0,-2,1.04f))
            row.addView(label(ui.delta(v,prior[key]),10f,true).apply{
                gravity=Gravity.END;setPadding(dp(2),0,0,0)
                if(Demo.enabled(this@BodyModelActivity)&&BodyReferenceFixture.isSampleDecrease(key,v,prior[key]))
                    setTextColor(palette.success)
            },LinearLayout.LayoutParams(0,-2,.94f))
            ui.add(keyMeasurements,row)
        }
        ratioCard.removeAllViews()
        val ratio=ui.ratio(values);val earlierRatio=ui.ratio(prior)
        val ratioRow=ui.row().apply{gravity=Gravity.TOP}
        val leftRatio=ui.col().apply{setPadding(0,dp(if(compactHeader)0 else 3),0,0)}
        ui.add(leftRatio,label("Waist-to-Hip Ratio",10.6f,true).apply{
            if(resources.configuration.fontScale<=1.15f){maxLines=1;setAutoSizeTextTypeUniformWithConfiguration(9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)}
        })
        val score=ui.row()
        score.addView(label(ui.number(ratio,2),21f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true)})
        score.addView(label(ui.delta(ratio,earlierRatio,"",2),11f,true).apply{
            setPadding(dp(5),0,0,0)
            if(Demo.enabled(this@BodyModelActivity)&&BodyReferenceFixture.isSampleDecrease("ratio",ratio,earlierRatio))
                setTextColor(palette.success)
        })
        ui.add(leftRatio,score,3)
        ratioRow.addView(leftRatio,ui.weight(1.20f))
        ui.divider(ratioRow,44)
        val priorRatio=ui.col().apply{if(compactHeader)setPadding(dp(2),0,0,0)}
        val demo=Demo.enabled(this)
        ui.add(priorRatio,label(if(demo)"Reference (Demo)" else if(reference)"Reference form" else "Previous set",10.6f,true).apply{
            if(resources.configuration.fontScale<=1.15f){
                maxLines=1
                setAutoSizeTextTypeUniformWithConfiguration(8,10,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        })
        ui.add(priorRatio,label(ui.number(if(demo)BodyReferenceFixture.ratioTarget else earlierRatio,2),15f).apply{typeface=FitTrackUi.sans(this@BodyModelActivity,true)},3)
        if(demo)ui.add(priorRatio,label("Target ≤ "+ui.number(BodyReferenceFixture.ratioTarget,2),10f,true),2)
        ratioRow.addView(priorRatio,ui.weight(.82f));ui.add(ratioCard,ratioRow)
        datesCard.removeAllViews()
        val dateRow=ui.row()
        fun dateCell(title:String,value:String,icon:String):LinearLayout=ui.row().apply{
            addView(FitTrackUi.icon(this@BodyModelActivity,icon,palette.secondaryText),LinearLayout.LayoutParams(dp(23),dp(23)).apply{marginEnd=dp(if(compactHeader){if(icon=="calendar")9 else 16}else 7)})
            val col=ui.col()
            ui.add(col,label(title,11f,true))
            ui.add(col,label(value,12.3f).apply{typeface=Typeface.create(FitTrackUi.sans(this@BodyModelActivity,false),500,false);if(compactHeader&&icon=="calendar")textScaleX=1.05f},3)
            addView(col,LinearLayout.LayoutParams(0,-2,1f))
        }
        dateRow.addView(dateCell("Measurement Set",if(reference)"Generic form" else ui.dateWithWeekday(selectedSnapshot.timestamp),"calendar"),ui.weight(if(compactHeader)1.05f else 1.08f))
        ui.divider(dateRow,38)
        dateRow.addView(dateCell("vs. Previous",earlier?.let{ui.dateWithWeekday(it.timestamp)}?:"Not recorded","sync"),ui.weight(if(compactHeader).95f else .92f))
        ui.add(datesCard,dateRow)
    }

    private fun readInputs(): HumanBodyMesh.Inputs {
        val profile=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val metrics=TapeHistory.current(tapePrefs,previous).values
        return HumanBodyMesh.Inputs(profile.getInt("height",173).toFloat(),metrics)
    }

    private fun refreshModel() {
        currentInputs=readInputs()
        val input=if(reference) currentInputs.copy(circumferences=emptyMap()) else previewInputs ?: currentInputs
        updateInfo()
        requestMesh(input)
    }

    private fun requestMesh(input:HumanBodyMesh.Inputs, showLoading:Boolean=true) {
        if (unavailable || requestedInputs==input || modelView==null) return
        requestedInputs=input
        val token=++revision
        status.text="Preparing offline body model…"
        status.visibility=if(showLoading) View.VISIBLE else View.GONE
        Thread {
            try {
                val mesh=HumanBodyMesh.build(input)
                runOnUiThread {
                    if (isDestroyed || token!=revision || unavailable) return@runOnUiThread
                    modelView?.updateMesh(mesh)
                    status.visibility=View.GONE
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if(!isDestroyed && token==revision) showFallback("The 3D model could not be prepared.")
                }
            }
        }.start()
    }

    private fun showFallback(message: String) {
        runOnUiThread {
            if(isDestroyed) return@runOnUiThread
            unavailable=true
            modelView?.visibility=View.GONE
            renderControls.forEach { it.isEnabled=false }
            status.text="$message\nYou can still select regions to view your saved measurements."
            status.visibility=View.VISIBLE
            updateInfo()
        }
    }

    private fun select(region: HumanBodyMesh.Region?) {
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
        val heading=if(reference) "Generic reference form" else if(previous)"Previous measurements" else if(currentInputs.circumferences.isEmpty())"Reference · no measurements" else "Current measurements"
        editButton.visibility=if(region?.key!=null && !previous && !reference) View.VISIBLE else View.GONE
        editButton.text=if(editorOpen) "Close editor" else "Edit tape value"
        editButton.contentDescription=editButton.text
        historyButton.visibility=if(region?.key!=null) View.VISIBLE else View.GONE
        keyMeasurements.visibility=if(region==null&&!unavailable)View.VISIBLE else View.GONE
        detailCard.visibility=if(region!=null||unavailable)View.VISIBLE else View.GONE
        if(region==null) {
            val hint=if(unavailable)"Select a region for saved measurements" else "Drag to rotate · Pinch to zoom · Tap a region"
            info.text="$heading\n$hint"
            return
        }
        val value=region.key?.let { (previewInputs?:currentInputs).circumferences[it] }
        val measurement=when {
            region.key==null -> "No corresponding tape input"
            reference -> "Reference geometry (not a previous measurement)"
            previewInputs!=null -> value?.let { "Preview · "+formatCm(it) } ?: "Preview · No circumference"
            value!=null -> {
                val saved=TapeHistory.current(tapePrefs,previous)
                val firstRecorded=region.key?.let { key ->
                    TapeHistory.regionReadings(TapeHistory.read(tapePrefs).filter{it.timestamp<=saved.timestamp},key)
                        .firstOrNull()?.takeIf { it.values[key]==value }?.timestamp
                }?:saved.timestamp
                "Saved circumference: "+formatCm(value)+" · "+dateText(firstRecorded)
            }
            else -> "No circumference entered; generic reference shape"
        }
        val prior=if(!reference&&!previous&&previewInputs==null&&value!=null)
            region.key?.let { key -> TapeHistory.regionReadings(TapeHistory.read(tapePrefs),key).getOrNull(1)?.values?.get(key) } else null
        val comparison=prior?.let {
            val delta=value!!-it
            if(delta==0f) " · unchanged" else String.format(Locale.US," · %+.1f cm",delta)
        }.orEmpty()
        info.text="${region.label} · $heading\n$measurement$comparison"
    }

    private fun showRegions() {
        val values=HumanBodyMesh.Region.values()
        val dialog=AlertDialog.Builder(this).setTitle("Anatomical region")
            .setItems(values.map { region ->
                region.label
            }.toTypedArray()) { _,position -> select(values[position]) }.show()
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
        super.onDestroy()
    }

    private inner class ModelView(
        private val scene: ModelRenderer,
        private val choose: (HumanBodyMesh.Region?) -> Unit
    ) : GLSurfaceView(this@BodyModelActivity) {
        private var yaw=0f
        private var pitch=0f
        private var zoom=1f
        private var downX=0f; private var downY=0f
        private var previousX=0f; private var previousY=0f
        private var moved=false
        private val slop=ViewConfiguration.get(context).scaledTouchSlop
        private val scale=ScaleGestureDetector(context,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                moved=true
                adjustZoom(detector.scaleFactor)
                return true
            }
        })
        init {
            // Compose the real model above the native curved page backdrop; no rectangular opaque fill.
            setZOrderOnTop(true)
            holder.setFormat(PixelFormat.TRANSLUCENT)
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8,8,8,8,16,0)
            setPreserveEGLContextOnPause(true)
            setRenderer(scene)
            renderMode=RENDERMODE_WHEN_DIRTY
            contentDescription="Interactive body model. Rotate by dragging. Drag to rotate · Pinch to zoom · Tap a region. Use Select region for accessible labels."
            isClickable=true
        }
        private fun refresh() {
            val y=yaw; val p=pitch; val z=zoom
            queueEvent { scene.yaw=y; scene.pitch=p; scene.zoom=z }
            requestRender()
        }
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
        fun reset() { rotationAnim?.cancel();yaw=0f; pitch=0f; zoom=1f; refresh();zoomLabel.text="100%";showAngle(0f) }
        fun adjustZoom(factor: Float) { zoom=(zoom*factor).coerceIn(.7f,2.4f); refresh();zoomLabel.text="${(zoom*100f).toInt()}%" }
        fun updateMesh(mesh: HumanBodyMesh.Mesh) { queueEvent { scene.updateMesh(mesh) }; requestRender() }
        fun selectRegion(region: HumanBodyMesh.Region?) {
            queueEvent { scene.selected=region?.ordinal?.toFloat() ?: -100f }
            requestRender()
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            scale.onTouchEvent(event)
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    rotationAnim?.cancel();downX=event.x; downY=event.y; previousX=event.x; previousY=event.y; moved=false
                }
                MotionEvent.ACTION_POINTER_DOWN -> moved=true
                MotionEvent.ACTION_MOVE -> {
                    if(abs(event.x-downX)>slop || abs(event.y-downY)>slop) moved=true
                    if(event.pointerCount==1 && !scale.isInProgress && moved) {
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
                    if(!moved) { performClick(); choose(scene.pick(event.x,event.y,width,height)) }
                }
                MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
    }

    private class ModelRenderer(
        private val colors: FitTrackTheme.Palette,
        private val error: (String) -> Unit
    ) : GLSurfaceView.Renderer {
        private var program=0
        private var viewportWidth=1; private var viewportHeight=1
        private var vertexBuffer: FloatBuffer?=null
        private var clothingBuffer: FloatBuffer?=null
        private var mesh: HumanBodyMesh.Mesh?=null
        var yaw=0f; var pitch=0f; var zoom=1f; var selected=-100f
        private val projection=FloatArray(16); private val model=FloatArray(16); private val mvp=FloatArray(16)
        private data class Picking(val vertices: FloatArray,val matrix: FloatArray)
        @Volatile private var picking: Picking?=null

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
            vertexBuffer=ByteBuffer.allocateDirect(value.vertices.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(value.vertices); position(0)
            }
            clothingBuffer=ByteBuffer.allocateDirect(value.clothing.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply{
                put(value.clothing); position(0)
            }
        }
        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val buffer=vertexBuffer ?: return
            val body=mesh ?: return
            val cloth=clothingBuffer ?: return
            if(program==0) return
            val aspect=viewportWidth.toFloat()/viewportHeight
            val yExtent=maxOf(.995f,.40f/aspect)/zoom
            val xExtent=yExtent*aspect
            Matrix.orthoM(projection,0,-xExtent,xExtent,-yExtent,yExtent,.1f,10f)
            Matrix.setIdentityM(model,0)
            Matrix.translateM(model,0,0f,0f,-3f)
            Matrix.rotateM(model,0,pitch,1f,0f,0f)
            Matrix.rotateM(model,0,yaw,0f,1f,0f)
            Matrix.multiplyMM(mvp,0,projection,0,model,0)
            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"uMvp"),1,false,mvp,0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"uModel"),1,false,model,0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program,"uSelected"),selected)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(program,"uAccent"),Color.red(colors.accent)/255f,Color.green(colors.accent)/255f,Color.blue(colors.accent)/255f)
            val position=GLES20.glGetAttribLocation(program,"aPosition")
            val normal=GLES20.glGetAttribLocation(program,"aNormal")
            val region=GLES20.glGetAttribLocation(program,"aRegion")
            val clothing=GLES20.glGetAttribLocation(program,"aClothing")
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
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,body.vertexCount)
            GLES20.glDisableVertexAttribArray(clothing)
            GLES20.glDisableVertexAttribArray(position); GLES20.glDisableVertexAttribArray(normal); GLES20.glDisableVertexAttribArray(region)
            picking=Picking(body.vertices,mvp.copyOf())
        }

        /** Orthographic screen-space triangle hit testing, frontmost region wins. */
        fun pick(x: Float,y: Float,width: Int,height: Int): HumanBodyMesh.Region? {
            val frame=picking ?: return null
            return HumanBodyMesh.pickRegion(frame.vertices,frame.matrix,x,y,width,height)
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
                uniform mat4 uMvp;
                uniform mat4 uModel;
                varying mediump vec3 vNormal;
                varying mediump float vRegion;
                varying mediump float vClothing;
                void main() {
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
                uniform float uSelected;
                uniform vec3 uAccent;
                void main() {
                    vec3 n = normalize(vNormal);
                    float key = max(dot(n,normalize(vec3(-0.5,0.75,1.0))),0.0);
                    float fill = max(dot(n,normalize(vec3(0.8,-0.1,0.4))),0.0);
                    float rim = pow(1.0-abs(n.z),2.0)*0.10;
                    float spec=pow(max(dot(n,normalize(vec3(-0.32,0.45,1.0))),0.0),18.0);
                    float shade = 0.31 + key*0.52 + fill*0.19 + rim + spec*0.028;
                    vec3 material = vec3(0.86,0.865,0.89);
                    float covered = smoothstep(0.0,1.0,vClothing);
                    // Opaque graphite fitted trunks, not an anatomical/fat overlay.
                    material = mix(material,vec3(0.22,0.25,0.31),covered);
                    if(abs(vRegion-uSelected)<0.25) material = mix(material,uAccent,0.62);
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
