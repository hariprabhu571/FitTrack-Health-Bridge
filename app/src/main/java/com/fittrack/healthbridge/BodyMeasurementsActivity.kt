package com.fittrack.healthbridge

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.text.InputType
import java.util.Locale

/** Optional, locally stored tape measurements. These are not regional fat measurements. */
class BodyMeasurementsActivity : Activity(), DemoSession {
    override val demoSession by lazy { Demo.current(baseContext) }
    override fun getSharedPreferences(name:String?,mode:Int):android.content.SharedPreferences =
        super.getSharedPreferences(Demo.file(name,demoSession),mode)

 private val prefs by lazy { getSharedPreferences("fittrack_body_measurements", MODE_PRIVATE) }
 private val fields = linkedMapOf<String, EditText>()
 private lateinit var summary: TextView

 override fun onCreate(savedInstanceState: Bundle?) {
  if(FitTrackTheme.isDark(this)) setTheme(android.R.style.Theme_Material_NoActionBar)
  super.onCreate(savedInstanceState)
  val root = LinearLayout(this).apply {
   orientation = LinearLayout.VERTICAL
   setPadding(40, 48, 40, 48)
   setBackgroundColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).background)
  }
  fun heading(value: String, size: Float, color: Int = FitTrackTheme.palette(this).text) {
   root.addView(TextView(this).apply {
    text = value; textSize = size; setTextColor(color)
    if (size >= 22f) setTypeface(null, Typeface.BOLD)
    setPadding(0, 0, 0, 22)
   })
  }
  
  heading("Circumferences · centimeters", 18f)
  val items = listOf(
   "waist" to "Waist",
   "hip" to "Hip",
   "wrist" to "Wrist",
   "neck" to "Neck",
   "chest" to "Chest",
   "upper_arm" to "Upper arm",
   "thigh" to "Thigh", "calf" to "Calf"
  )
  items.forEach { (key, label) ->
   val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
   line.addView(TextView(this).apply { text = label; textSize = 15f; setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).text) },LinearLayout.LayoutParams(0,-2,1f))
   val input = EditText(this).apply {
    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).text); setHintTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).secondaryText)
    hint = "—";contentDescription=label+" in centimeters";gravity=Gravity.CENTER;minHeight=FitTrackUi.dp(this@BodyMeasurementsActivity,48);background=FitTrackUi.round(this@BodyMeasurementsActivity,FitTrackTheme.palette(this@BodyMeasurementsActivity).elevated,12)
    val saved = prefs.getFloat(key, 0f)
    if (saved > 0f) setText(saved.toString())
   }
   fields[key] = input
   line.addView(input,LinearLayout.LayoutParams(FitTrackUi.dp(this,106),-2));line.addView(FitTrackUi.label(this,"  cm",13f,true));root.addView(line)
  }
  summary = TextView(this).apply { textSize = 16f; setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).accent); setPadding(0, 24, 0, 24) }
  root.addView(Button(this).apply { text = "Save measurements"; setOnClickListener { save() } })
  root.addView(summary)
  heading("Body map information is illustrative. A tape measure cannot identify fat in individual body regions.", 13f, FitTrackTheme.palette(this).secondaryText)
  showSummary()
  FitScreen.style(this,root)
  FitScreen.show(this,"Tape measurements",root)
 }

 private fun save() {
  val values = mutableMapOf<String, Float>()
  for ((key, field) in fields) {
   val raw = field.text.toString().trim()
   val value = raw.toFloatOrNull()
   if (raw.isNotEmpty() && (value == null || !value.isFinite() || value <= 0f || value > 300f)) {
    field.error = "Enter a valid circumference between 0 and 300 cm"
    field.requestFocus()
    return
   }
   values[key] = value ?: 0f
  }
  prefs.edit().apply {
   if(values.any{(k,v)->prefs.getFloat(k,0f)!=v} && values.keys.any{prefs.contains(it)}){values.keys.forEach{k->putFloat("previous_"+k,prefs.getFloat(k,0f))};putLong("previous_time",prefs.getLong("updated_at",0L))}
   values.forEach { (key, value) -> if (value == 0f) remove(key) else putFloat(key, value) }
   putLong("updated_at", System.currentTimeMillis())
  }.apply()
  showSummary("Saved locally. ")
 }

 private fun showSummary(prefix: String = "") {
  val waist = prefs.getFloat("waist", 0f)
  val hip = prefs.getFloat("hip", 0f)
  val ratio = if (waist > 0f && hip > 0f) String.format(Locale.US, "%.2f", waist / hip) else "Add waist and hip"
  summary.text = prefix + "Waist-to-hip ratio: " + ratio + "\nThis is a measurement ratio, not a regional body-fat reading."
 }
}
