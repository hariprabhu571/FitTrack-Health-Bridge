package com.fittrack.healthbridge

import android.app.Activity
import android.os.Bundle
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

/** Offline interactive projected 3D silhouette. Illustration, not a body scan. */
class BodyModelActivity : Activity() {
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 30, 24, 30); setBackgroundColor(FitTrackTheme.palette(this@BodyModelActivity).background) }
  root.addView(TextView(this).apply { text = "Interactive body view"; textSize = 25f; setTextColor(FitTrackTheme.palette(this@BodyModelActivity).text) })
  root.addView(TextView(this).apply { text = "Drag to rotate · Pinch to zoom · Tap a region\nIllustrative model only; the scale cannot measure regional fat."; textSize = 14f; setTextColor(FitTrackTheme.palette(this@BodyModelActivity).secondaryText) })
  val info = TextView(this).apply { text = "Select a body region"; textSize = 17f; setTextColor(FitTrackTheme.palette(this@BodyModelActivity).accent) }
  root.addView(BodyView(info), LinearLayout.LayoutParams(-1, 0, 1f))
  root.addView(info)
  root.addView(FitTrackBottomNav.create(this))
  setContentView(root)
 }
 private data class Part(val name:String,val x:Float,val y:Float,val z:Float,val rx:Float,val ry:Float,val rz:Float)
 private inner class BodyView(private val info: TextView) : View(this) {
  private val p = Paint(Paint.ANTI_ALIAS_FLAG)
  private var angle = 0.3f
  private var zoom = 1f
  private var lastX = 0f
  private var downX = 0f
  private var downY = 0f
  private var moved = false
  private var selectedName: String? = null
  private var lastSpan = 0f
  private val parts = listOf(
   Part("Head", 0f, -2.1f, 0f, .35f,.42f,.34f),
   Part("Torso", 0f, -.95f, 0f, .67f,1.0f,.35f),
   Part("Pelvis", 0f, .08f, 0f, .53f,.42f,.38f),
   Part("Left arm", -.83f,-.78f,0f,.22f,.83f,.23f),
   Part("Right arm", .83f,-.78f,0f,.22f,.83f,.23f),
   Part("Left leg", -.28f,1.28f,0f,.25f,.96f,.28f),
   Part("Right leg", .28f,1.28f,0f,.25f,.96f,.28f)
  )
  private fun project(x:Float,y:Float,z:Float): Pair<Float,Float> {
   val c=cos(angle); val s=sin(angle)
   val xx=x*c+z*s; val depth= -x*s+z*c
   val scale=height.toFloat().coerceAtMost(width*1.6f)/5.8f*zoom * (3.5f/(3.5f+depth*.18f))
   return Pair(width/2f+xx*scale,height/2f+y*scale)
  }
  override fun onDraw(canvas:Canvas) {
   super.onDraw(canvas)
   val sorted=parts.sortedBy { -it.x*sin(angle)+it.z*cos(angle) }
   for (part in sorted) {
    val (x,y)=project(part.x,part.y,part.z)
    val a=project(part.x+part.rx,part.y,part.z)
    val b=project(part.x,part.y+part.ry,part.z)
    val zEdge=project(part.x,part.y,part.z+part.rz)
    val radiusX=kotlin.math.hypot(a.first-x,zEdge.first-x).coerceAtLeast(5f)
    val radiusY=kotlin.math.abs(b.second-y).coerceAtLeast(5f)
    p.color=if(part.name==selectedName) FitTrackTheme.palette(this@BodyModelActivity).accent else FitTrackTheme.palette(this@BodyModelActivity).elevated; p.style=Paint.Style.FILL
    p.shader=android.graphics.RadialGradient(x-radiusX*.3f,y-radiusY*.25f,maxOf(radiusX,radiusY),p.color,FitTrackTheme.palette(this@BodyModelActivity).surface,android.graphics.Shader.TileMode.CLAMP)
    canvas.drawOval(x-radiusX,y-radiusY,x+radiusX,y+radiusY,p)
    p.shader=null
    p.color=FitTrackTheme.palette(this@BodyModelActivity).accent;p.style=Paint.Style.STROKE;p.strokeWidth=3f
    canvas.drawOval(x-radiusX,y-radiusY,x+radiusX,y+radiusY,p)
    p.style=Paint.Style.FILL
   }
  }
  override fun onTouchEvent(e:MotionEvent):Boolean {
   when(e.actionMasked) {
    MotionEvent.ACTION_DOWN -> {lastX=e.x;downX=e.x;downY=e.y;moved=false;return true}
    MotionEvent.ACTION_POINTER_DOWN -> {moved=true;if(e.pointerCount>=2) lastSpan=kotlin.math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));return true}
    MotionEvent.ACTION_MOVE -> {
     if(kotlin.math.hypot(e.x-downX,e.y-downY)>12f) moved=true
     if(e.pointerCount>=2) {
      val span=kotlin.math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1))
      if(lastSpan>0f) zoom=(zoom*span/lastSpan).coerceIn(.6f,2.3f)
      lastSpan=span
     } else { angle+=(e.x-lastX)/180f;lastX=e.x }
     invalidate();return true
    }
    MotionEvent.ACTION_UP -> {
     if(!moved) {
      val selected=parts.minByOrNull { part ->
       val (x,y)=project(part.x,part.y,part.z)
       val dx=e.x-x;val dy=e.y-y;dx*dx+dy*dy
      }
      selectedName=selected?.name
      val prefs=getSharedPreferences("fittrack_body_measurements", MODE_PRIVATE)
      val keys=when(selectedName) { "Torso" -> listOf("chest","waist"); "Pelvis" -> listOf("hip"); "Left arm","Right arm" -> listOf("upper_arm","wrist"); "Left leg","Right leg" -> listOf("thigh"); else -> emptyList() }
      val measurements=keys.mapNotNull { key -> prefs.getFloat(key,0f).takeIf { it>0f }?.let { "$key: $it cm" } }.joinToString("\n")
      info.text="${selectedName ?: "Region"} · illustrative, not regional fat\n$measurements"
      invalidate()
     }
     lastSpan=0f;return true
    }
    MotionEvent.ACTION_POINTER_UP -> {lastSpan=0f;return true}
   }
   return true
  }
 }
}
