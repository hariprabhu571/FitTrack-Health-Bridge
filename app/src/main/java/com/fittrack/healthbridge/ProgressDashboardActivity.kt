package com.fittrack.healthbridge

import android.app.Activity
import android.os.Bundle
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** Local-only overview; reads existing HB-411 history without altering its storage format. */
class ProgressDashboardActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

 private data class Entry(val date: String, val weight: Float, val bmi: Float?, val fat: Float?, val muscle: Float?, val water: Float?, val protein: Float?)
 private val ink get() = FitTrackTheme.palette(this).text
 private val muted get() = FitTrackTheme.palette(this).secondaryText
 private val accent get() = FitTrackTheme.palette(this).accent

 override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }
 override fun onResume() { super.onResume(); render() }

 private fun history(): List<Entry> {
  val raw = getSharedPreferences("hb411_history", MODE_PRIVATE).getString("records", "").orEmpty()
  fun value(line: String, pattern: String): Float? = Regex(pattern).find(line)?.groupValues?.get(1)?.toFloatOrNull()
  return raw.lineSequence().mapNotNull { line ->
   val weight = value(line, """\|\s*([0-9.]+) kg""") ?: return@mapNotNull null
   Entry(line.take(19), weight, value(line, """BMI ([0-9.]+)"""), value(line, """Fat ([0-9.]+)%"""),
    value(line, """Muscle ([0-9.]+)%"""), value(line, """Water ([0-9.]+)%"""), value(line, """Protein ([0-9.]+)%"""))
  }.toList()
 }
 private fun render() {
  val entries = history()
  val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 48); setBackgroundColor(FitTrackTheme.palette(this@ProgressDashboardActivity).background) }
  fun label(t: String, size: Float, color: Int = ink) {
   root.addView(FitTrackUi.label(this,t,if(size<16f)size+1.5f else size, color==muted,size>=21f).apply { setTextColor(color);setPadding(0,0,0,FitTrackUi.dp(this@ProgressDashboardActivity,9));setLineSpacing(0f,1.1f) })
  }
  
  label("Private, on-device measurements", 14f, muted)
  val goals = getSharedPreferences("fittrack_goals", MODE_PRIVATE)
  val target = goals.getFloat("target", 0f)
  val start = goals.getFloat("start", 0f)
  val goalInput = android.widget.EditText(this).apply { hint = "Target weight (kg)"; setHintTextColor(muted); setTextColor(ink); inputType = 8194; if(target > 0) setText(target.toString()) }
  root.addView(goalInput)
  root.addView(Button(this).apply { text = "Save weight goal"; setOnClickListener { val v = goalInput.text.toString().toFloatOrNull(); if(v == null || !v.isFinite() || v !in 25f..350f) { goalInput.error = "Enter a valid target"; return@setOnClickListener }; goals.edit().putFloat("target",v).putFloat("start",entries.firstOrNull()?.weight ?: 0f).apply(); render() } })
  if (entries.isEmpty()) {
   label("No completed HB-411 measurements saved yet. Capture a stable measurement to unlock your trends.", 17f)
  } else {
   val latest = entries.first()
   label(String.format(Locale.US, "%.2f kg", latest.weight), 38f, accent)
   label("Latest measurement · " + latest.date, 14f, muted)
   if (entries.size > 1) label(String.format(Locale.US, "%+.2f kg since oldest saved reading", latest.weight - entries.last().weight), 17f)
   if(target > 0f) {
    label(String.format(Locale.US,"Goal %.1f kg · %.1f kg remaining",target,kotlin.math.abs(latest.weight-target)),17f)
    if(start > 0f && start != target) {
     val progress = ((latest.weight-start)/(target-start)*100).coerceIn(0f,100f).toInt()
     root.addView(android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=100; setProgress(progress,true) })
     label("$progress% of goal journey",15f,accent)
    }
   }
   val recent = entries.take(7)
   label(String.format(Locale.US,"Recent %d readings average: %.2f kg",recent.size,recent.map { it.weight }.average()),16f)
   if(entries.size > 1) label(String.format(Locale.US,"Change since previous: %+.2f kg",latest.weight-entries[1].weight),16f)
   val metrics = listOf("BMI" to latest.bmi, "Body fat %" to latest.fat, "Muscle %" to latest.muscle, "Water %" to latest.water, "Protein %" to latest.protein)
   metrics.forEach { (name, value) -> if (value != null) label("$name  ·  " + String.format(Locale.US, "%.1f", value), 17f) }
   label("Weight trend", 21f)
   root.addView(TrendView(entries.asReversed().map { it.weight }).apply { minimumHeight = FitTrackUi.dp(this@ProgressDashboardActivity,160) })
   label("Body fat trend", 21f)
   val fat = entries.asReversed().mapNotNull { it.fat }
   if (fat.isNotEmpty()) root.addView(TrendView(fat).apply { minimumHeight = FitTrackUi.dp(this@ProgressDashboardActivity,160) }) else label("Not available", 15f, muted)
   label("Showing ${entries.size} locally saved measurements. Body composition values are algorithmic estimates.", 13f, muted)
  }
  root.addView(Button(this).apply { text = "Body measurements"; setOnClickListener { startActivity(Intent(this@ProgressDashboardActivity, BodyMeasurementsActivity::class.java)) } })
  root.addView(Button(this).apply { text = "Measure with HB-411"; setOnClickListener { startActivity(Intent(this@ProgressDashboardActivity, BluetoothScanActivity::class.java)) } })
  root.addView(Button(this).apply { text = "Explore body model"; setOnClickListener { startActivity(Intent(this@ProgressDashboardActivity, BodyModelActivity::class.java)) } })
  FitScreen.style(this,root);FitScreen.show(this,"Your progress",root)
  root.alpha = 0f; root.animate().alpha(1f).setDuration(280).start()
 }
 private inner class TrendView(private val points: List<Float>) : View(this) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  override fun onDraw(canvas: Canvas) {
   super.onDraw(canvas)
   val left = 16f; val right = width - 16f; val top = 28f; val bottom = height - 36f
   if (right <= left || bottom <= top || points.isEmpty()) return
   val min = (points.minOrNull() ?: 0f) - 1f
   val max = (points.maxOrNull() ?: 0f) + 1f
   paint.color = FitTrackTheme.palette(this@ProgressDashboardActivity).divider; paint.strokeWidth = 2f
   for (i in 0..3) { val y = top + (bottom - top) * i / 3f; canvas.drawLine(left, y, right, y, paint) }
   fun x(i: Int) = if (points.size == 1) (left + right) / 2f else left + (right - left) * i / (points.size - 1)
   fun y(v: Float) = bottom - (v - min) / (max - min) * (bottom - top)
   paint.color = accent; paint.strokeWidth = 5f; paint.strokeCap = Paint.Cap.ROUND
   for (i in 1 until points.size) canvas.drawLine(x(i-1), y(points[i-1]), x(i), y(points[i]), paint)
   for (i in points.indices) canvas.drawCircle(x(i), y(points[i]), 6f, paint)
  }
 }
}
