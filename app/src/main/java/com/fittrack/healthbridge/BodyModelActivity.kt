package com.fittrack.healthbridge

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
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
    private lateinit var compare: Button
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
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        window.decorView.systemUiVisibility = if (FitTrackTheme.isDark(this)) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(16),dp(10),dp(16),dp(8))
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(FitTrackUi.iconButton(this,"back","Go back"){finish()},LinearLayout.LayoutParams(dp(48),dp(48)))
        heading.addView(label("Body view",19f).apply { gravity=Gravity.CENTER;setPadding(0,0,dp(48),0); setTypeface(null,Typeface.BOLD) },
            LinearLayout.LayoutParams(0,-2,1f))
        root.addView(heading)
        val tabs=LinearLayout(this).apply{gravity=Gravity.CENTER}
        root.addView(tabs)
        container = FrameLayout(this).apply { background=FitTrackTheme.card(palette,18f,resources.displayMetrics.density) }
        val controls=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER}
        fun control(text:String,description:String=text,run:()->Unit){
            val button=action(text,description,run)
            renderControls.add(button)
            controls.addView(button,LinearLayout.LayoutParams(dp(61),dp(48)).apply{bottomMargin=dp(4)})
        }
        control("Front"){modelView?.setAngle(0f)}
        control("Side"){modelView?.setAngle(90f)}
        control("Back"){modelView?.setAngle(180f)}
        control("Reset"){modelView?.reset()}
        control("+","Zoom in"){modelView?.adjustZoom(1.18f)}
        control("−","Zoom out"){modelView?.adjustZoom(.85f)}
        val rail=android.widget.ScrollView(this).apply{addView(controls);isVerticalScrollBarEnabled=false}
        val measures=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val list=android.widget.ScrollView(this).apply{addView(measures);visibility=View.GONE}
        fun showMetrics(active:Boolean){
            rail.visibility=if(active)View.GONE else View.VISIBLE
            list.visibility=if(active)View.VISIBLE else View.GONE
            if(active){
                measures.removeAllViews()
                HumanBodyMesh.Region.values().filter{it.key!=null}.forEach{region->
                    val cm=currentInputs.circumferences[requireNotNull(region.key)]
                    val reading=if(reference || cm==null)"—" else String.format(Locale.US,"%.1f cm",cm)
                    measures.addView(action(region.label+"   "+reading){select(region)},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(3)})
                }
            }
            val paneMargin=dp(if(active)145 else 62)
            (modelView?.layoutParams as? FrameLayout.LayoutParams)?.let{
                it.marginEnd=paneMargin;modelView?.layoutParams=it
            }
            if(::status.isInitialized) (status.layoutParams as? FrameLayout.LayoutParams)?.let{
                it.marginEnd=paneMargin;status.layoutParams=it
            }
            for(i in 0..1){
                val tab=tabs.getChildAt(i) as Button
                val on=active==(i==1)
                tab.isSelected=on
                tab.setTextColor(if(on)palette.background else palette.text)
                tab.background=FitTrackUi.ripple(this,if(on)palette.accent else palette.surface,16)
            }
        }
        tabs.addView(action("Body"){showMetrics(false)},weighted())
        tabs.addView(action("Metrics"){showMetrics(true)},weighted())
        showMetrics(false)
        refreshVisibleMetrics={ if(list.visibility==View.VISIBLE) showMetrics(true) }
        container.addView(rail,FrameLayout.LayoutParams(dp(62),-2,Gravity.END or Gravity.CENTER_VERTICAL))
        container.addView(list,FrameLayout.LayoutParams(dp(145),-2,Gravity.END or Gravity.CENTER_VERTICAL))
        status = label("Preparing offline body model…",15f,true).apply { gravity = Gravity.CENTER; setPadding(dp(14),dp(12),dp(14),dp(12)) }
        container.addView(status,FrameLayout.LayoutParams(-1,-1).apply{marginEnd=dp(62)})
        root.addView(container,LinearLayout.LayoutParams(-1,0,1f))
        val buttonRow=LinearLayout(this).apply{gravity=Gravity.CENTER}
        buttonRow.addView(action("Measurements"){startActivity(Intent(this,BodyMeasurementsActivity::class.java))},weighted())
        compare = action(nextComparisonLabel()) {
            previous=hasPreviousInputs() && !reference && !previous
            reference=if(previous)false else !reference
            updateComparisonButton()
            refreshModel()
            refreshVisibleMetrics?.invoke()
        }
        buttonRow.addView(compare,weighted())
        root.addView(buttonRow)
        info = label("Drag to rotate · Pinch to zoom · Tap a region",14f)
        info.gravity=Gravity.CENTER
        info.setPadding(dp(8),dp(6),dp(8),dp(6))
        root.addView(info)
        val detail = LinearLayout(this).apply { gravity = Gravity.CENTER }
        detail.addView(action("Select region") {
            AlertDialog.Builder(this).setTitle("Anatomical region")
                .setItems(HumanBodyMesh.Region.values().map { it.label }.toTypedArray()) { _,position ->
                    select(HumanBodyMesh.Region.values()[position])
                }.show()
        },weighted())
        detail.addView(label("Illustrative model · No regional fat measurement",12f,true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1.3f))
        root.addView(detail)
        root.addView(FitTrackBottomNav.create(this))
        FitScreen.insets(this,root)
        setContentView(root)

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
            container.addView(view,0,FrameLayout.LayoutParams(-1,-1).apply{marginEnd=dp(62)})
        } catch (_: RuntimeException) {
            showFallback("Interactive 3D is unavailable on this device.")
        }
    }

    private fun weighted()=LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(2); marginEnd=dp(2) }
    private fun label(value: String,size: Float,muted: Boolean=false) = TextView(this).apply {
        text=value; textSize=size; setTextColor(if(muted) palette.secondaryText else palette.text)
    }
    private fun action(value: String,description: String=value,click: () -> Unit)=Button(this).apply {
        backgroundTintList=null;background=FitTrackUi.ripple(this@BodyModelActivity,palette.surface,14,palette.divider);text=value; contentDescription=description; textSize=12f; isAllCaps=false
        setTextColor(palette.text); minHeight=dp(48)
        minimumWidth=0; minWidth=0; setPadding(dp(6),0,dp(6),0)
        setOnClickListener { click() }
    }

    private fun hasPreviousInputs() =
        getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE).contains("previous_time")

    private fun nextComparisonLabel() = when {
        reference -> "Your inputs"
        previous -> "Reference form"
        hasPreviousInputs() -> "Previous inputs"
        else -> "Reference form"
    }

    private fun updateComparisonButton() {
        compare.text=nextComparisonLabel()
        compare.contentDescription=compare.text
    }

    private fun readInputs(): HumanBodyMesh.Inputs {
        val tape=getSharedPreferences("fittrack_body_measurements",MODE_PRIVATE)
        val profile=getSharedPreferences("hb411_profile",MODE_PRIVATE)
        val metrics=HumanBodyMesh.Region.values().mapNotNull { region ->
            region.key?.let { key -> tape.getFloat(if(previous)"previous_"+key else key,0f).takeIf { it.isFinite() && it>0f }?.let { key to it } }
        }.toMap()
        return HumanBodyMesh.Inputs(profile.getInt("height",173).toFloat(),metrics)
    }

    private fun refreshModel() {
        currentInputs=readInputs()
        val input=if(reference) currentInputs.copy(circumferences=emptyMap()) else currentInputs
        updateInfo()
        if (unavailable || requestedInputs==input || modelView==null) return
        requestedInputs=input
        val token=++revision
        status.text="Preparing offline body model…"
        status.visibility=View.VISIBLE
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
        selected=region
        if(!unavailable) modelView?.selectRegion(region)
        updateInfo()
    }
    private fun updateInfo() {
        val region=selected
        val heading=if(reference) "Generic reference form" else if(previous)"Previous measurements" else if(currentInputs.circumferences.isEmpty())"Reference · no measurements" else "Current measurements"
        if(region==null) {
            val hint=if(unavailable)"Select a region for saved measurements" else "Drag to rotate · Pinch to zoom · Tap a region"
            info.text="$heading\n$hint"
            return
        }
        val value=region.key?.let { currentInputs.circumferences[it] }
        val measurement=when {
            region.key==null -> "No corresponding tape input"
            reference -> "Reference geometry (not a previous measurement)"
            value!=null -> String.format(Locale.getDefault(),"Saved circumference: %.1f cm",value)
            else -> "No circumference entered; generic reference shape"
        }
        info.text="${region.label} · $heading\n$measurement"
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
        if(resumed) modelView?.onPause()
        resumed=false
        super.onPause()
    }
    override fun onDestroy() {
        revision++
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
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8,8,8,8,16,0)
            setPreserveEGLContextOnPause(true)
            setRenderer(scene)
            renderMode=RENDERMODE_WHEN_DIRTY
            contentDescription="Interactive body model. Rotate by dragging; use Select region for accessible labels."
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
        fun reset() { rotationAnim?.cancel();yaw=0f; pitch=0f; zoom=1f; refresh() }
        fun adjustZoom(factor: Float) { zoom=(zoom*factor).coerceIn(.7f,2.4f); refresh() }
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
                    rotationAnim?.cancel();downX=event.x; downY=event.y; previousX=event.x; previousY=event.y; moved=false
                }
                MotionEvent.ACTION_POINTER_DOWN -> moved=true
                MotionEvent.ACTION_MOVE -> {
                    if(abs(event.x-downX)>slop || abs(event.y-downY)>slop) moved=true
                    if(event.pointerCount==1 && !scale.isInProgress && moved) {
                        yaw=(yaw+(event.x-previousX)*.32f)%360f
                        pitch=(pitch+(event.y-previousY)*.20f).coerceIn(-32f,32f)
                        refresh()
                    }
                    previousX=event.x; previousY=event.y
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val remaining=if(event.actionIndex==0) 1 else 0
                    previousX=event.getX(remaining); previousY=event.getY(remaining)
                }
                MotionEvent.ACTION_UP -> {
                    if(!moved) { performClick(); choose(scene.pick(event.x,event.y,width,height)) }
                }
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
                GLES20.glClearColor(Color.red(colors.background)/255f,Color.green(colors.background)/255f,Color.blue(colors.background)/255f,1f)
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
        }
        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val buffer=vertexBuffer ?: return
            val body=mesh ?: return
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
            buffer.position(0)
            GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,28,buffer)
            buffer.position(3)
            GLES20.glVertexAttribPointer(normal,3,GLES20.GL_FLOAT,false,28,buffer)
            buffer.position(6)
            GLES20.glVertexAttribPointer(region,1,GLES20.GL_FLOAT,false,28,buffer)
            GLES20.glEnableVertexAttribArray(position); GLES20.glEnableVertexAttribArray(normal); GLES20.glEnableVertexAttribArray(region)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,body.vertexCount)
            GLES20.glDisableVertexAttribArray(position); GLES20.glDisableVertexAttribArray(normal); GLES20.glDisableVertexAttribArray(region)
            picking=Picking(body.vertices,mvp.copyOf())
        }

        /** Orthographic screen-space triangle hit testing, frontmost region wins. */
        fun pick(x: Float,y: Float,width: Int,height: Int): HumanBodyMesh.Region? {
            val frame=picking ?: return null
            if(width<=0 || height<=0) return null
            val px=2f*x/width-1f; val py=1f-2f*y/height
            val a=frame.vertices; val m=frame.matrix
            fun component(index: Int,row: Int)=m[row]*a[index]+m[row+4]*a[index+1]+m[row+8]*a[index+2]+m[row+12]
            var depth=Float.POSITIVE_INFINITY
            var hit=-1
            for(i in a.indices step 21) {
                val ax=component(i,0); val ay=component(i,1)
                val bx=component(i+7,0); val by=component(i+7,1)
                val cx=component(i+14,0); val cy=component(i+14,1)
                if(px<minOf(ax,bx,cx) || px>maxOf(ax,bx,cx) || py<minOf(ay,by,cy) || py>maxOf(ay,by,cy)) continue
                val denom=(by-cy)*(ax-cx)+(cx-bx)*(ay-cy)
                if(abs(denom)<1e-10f) continue
                val u=((by-cy)*(px-cx)+(cx-bx)*(py-cy))/denom
                val v=((cy-ay)*(px-cx)+(ax-cx)*(py-cy))/denom
                val w=1f-u-v
                if(u<0f || v<0f || w<0f) continue
                val z=u*component(i,2)+v*component(i+7,2)+w*component(i+14,2)
                if(z<depth) { depth=z; hit=a[i+6].toInt() }
            }
            return HumanBodyMesh.Region.values().getOrNull(hit)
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
                uniform mat4 uMvp;
                uniform mat4 uModel;
                varying mediump vec3 vNormal;
                varying mediump float vRegion;
                void main() {
                    gl_Position = uMvp * vec4(aPosition,1.0);
                    vNormal = normalize((uModel * vec4(aNormal,0.0)).xyz);
                    vRegion = aRegion;
                }
            """.trimIndent())
            val f=compile(GLES20.GL_FRAGMENT_SHADER,"""
                precision mediump float;
                varying mediump vec3 vNormal;
                varying mediump float vRegion;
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
                    if(abs(vRegion-uSelected)<0.25) material = mix(material,uAccent,0.66);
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
