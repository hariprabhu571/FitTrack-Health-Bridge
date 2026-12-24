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
class BodyMeasurementsActivity : Activity() {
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
  heading("Body measurements", 27f)
  heading("Track your measurements over time. All values stay on this phone.", 14f, FitTrackTheme.palette(this).secondaryText)
  val items = listOf(
   "waist" to "Waist circumference (cm)",
   "hip" to "Hip circumference (cm)",
   "wrist" to "Wrist circumference (cm)",
   "neck" to "Neck circumference (cm)",
   "chest" to "Chest circumference (cm)",
   "upper_arm" to "Upper arm circumference (cm)",
   "thigh" to "Thigh circumference (cm)"
  )
  items.forEach { (key, label) ->
   root.addView(TextView(this).apply { text = label; textSize = 15f; setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).text) })
   val input = EditText(this).apply {
    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).text); setHintTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).secondaryText)
    hint = "Optional"
    val saved = prefs.getFloat(key, 0f)
    if (saved > 0f) setText(saved.toString())
   }
   fields[key] = input
   root.addView(input)
  }
  summary = TextView(this).apply { textSize = 16f; setTextColor(FitTrackTheme.palette(this@BodyMeasurementsActivity).accent); setPadding(0, 24, 0, 24) }
  root.addView(Button(this).apply { text = "Save measurements"; setOnClickListener { save() } })
  root.addView(summary)
  heading("Body map information is illustrative. A tape measure cannot identify fat in individual body regions.", 13f, FitTrackTheme.palette(this).secondaryText)
  showSummary()
  root.addView(FitTrackBottomNav.create(this))
  setContentView(ScrollView(this).apply { addView(root) })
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

