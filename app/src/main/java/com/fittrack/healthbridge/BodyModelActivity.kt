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
  val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 30, 24, 30); setBackgroundColor(Color.rgb(13,21,31)) }
  root.addView(TextView(this).apply { text = "Interactive body view"; textSize = 25f; setTextColor(Color.WHITE) })
  root.addView(TextView(this).apply { text = "Drag to rotate · Pinch to zoom · Tap a region\nIllustrative model only; the scale cannot measure regional fat."; textSize = 14f; setTextColor(Color.LTGRAY) })
  val info = TextView(this).apply { text = "Select a body region"; textSize = 17f; setTextColor(Color.rgb(110,220,193)) }
  root.addView(BodyView(info), LinearLayout.LayoutParams(-1, 0, 1f))
  root.addView(info)
  setContentView(root)
 }
 private inner class BodyView(private val info: TextView) : View(this) {
  private val p = Paint(Paint.ANTI_ALIAS_FLAG)
  private var angle = 0.3f
  private var zoom = 1f
  private var lastX = 0f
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
  private data class Part(val name:String,val x:Float,val y:Float,val z:Float,val rx:Float,val ry:Float,val rz:Float)
  private fun project(x:Float,y:Float,z:Float): Pair<Float,Float> {
   val c=cos(angle); val s=sin(angle)
   val xx=x*c+z*s; val depth= -x*s+z*c
   val scale=height.coerceAtMost(width*1.6f)/5.8f*zoom * (3.5f/(3.5f+depth*.18f))
   return Pair(width/2f+xx*scale,height/2f+y*scale)
  }
  override fun onDraw(canvas:Canvas) {
   super.onDraw(canvas)
   val sorted=parts.sortedBy { -it.x*sin(angle)+it.z*cos(angle) }
   for (part in sorted) {
    val (x,y)=project(part.x,part.y,part.z)
    val a=project(part.x+part.rx,part.y,part.z)
    val b=project(part.x,part.y+part.ry,part.z)
    val radiusX=kotlin.math.abs(a.first-x).coerceAtLeast(5f)
    val radiusY=kotlin.math.abs(b.second-y).coerceAtLeast(5f)
    p.color=Color.rgb(43,100,113); p.style=Paint.Style.FILL
    canvas.drawOval(x-radiusX,y-radiusY,x+radiusX,y+radiusY,p)
    p.color=Color.rgb(110,220,193);p.style=Paint.Style.STROKE;p.strokeWidth=3f
    canvas.drawOval(x-radiusX,y-radiusY,x+radiusX,y+radiusY,p)
    p.style=Paint.Style.FILL
   }
  }
  override fun onTouchEvent(e:MotionEvent):Boolean {
   when(e.actionMasked) {
    MotionEvent.ACTION_DOWN -> {lastX=e.x;return true}
    MotionEvent.ACTION_POINTER_DOWN -> {if(e.pointerCount>=2) lastSpan=kotlin.math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));return true}
    MotionEvent.ACTION_MOVE -> {
     if(e.pointerCount>=2) {
      val span=kotlin.math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1))
      if(lastSpan>0f) zoom=(zoom*span/lastSpan).coerceIn(.6f,2.3f)
      lastSpan=span
     } else { angle+=(e.x-lastX)/180f;lastX=e.x }
     invalidate();return true
    }
    MotionEvent.ACTION_UP -> {
     if(kotlin.math.abs(e.x-lastX)<12f) {
      val selected=parts.minByOrNull { part ->
       val (x,y)=project(part.x,part.y,part.z)
       val dx=e.x-x;val dy=e.y-y;dx*dx+dy*dy
      }
      info.text=selected?.name?.let { "$it · illustrative region (no regional fat estimate)" } ?: "Select a body region"
     }
     lastSpan=0f;return true
    }
    MotionEvent.ACTION_POINTER_UP -> {lastSpan=0f;return true}
   }
   return true
  }
 }
}
