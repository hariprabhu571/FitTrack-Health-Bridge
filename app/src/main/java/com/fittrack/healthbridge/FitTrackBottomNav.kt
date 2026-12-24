package com.fittrack.healthbridge

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Reusable, minimal bottom navigation for the existing native Android screens.
 * Tabs with implemented destinations are interactive; unbuilt destinations are not faked.
 */
object FitTrackBottomNav {
    private data class Destination(val label: String, val activity: Class<out Activity>)
    private val destinations = listOf(
        Destination("Home", MainActivity::class.java),
        Destination("Measure", BluetoothScanActivity::class.java),
        Destination("Progress", ProgressDashboardActivity::class.java),
        Destination("Body", BodyModelActivity::class.java),
        Destination("Tape", BodyMeasurementsActivity::class.java)
    )

    fun create(activity: Activity): LinearLayout {
        val palette = FitTrackTheme.palette(activity)
        val density = activity.resources.displayMetrics.density
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(6.dp(density), 8.dp(density), 6.dp(density), 8.dp(density))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                setStroke(1.dp(density), palette.divider)
                cornerRadius = 18f * density
            }
        }
        destinations.forEach { item ->
            val selected = activity.javaClass == item.activity
            val button = TextView(activity).apply {
                text = item.label
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) palette.accent else palette.secondaryText)
                minHeight = 48.dp(density)
                contentDescription = "Open ${item.label}"
                isSelected = selected
                setOnClickListener {
                    if (!selected) {
                        animate().scaleX(0.93f).scaleY(0.93f).setDuration(90).withEndAction {
                            activity.startActivity(Intent(activity, item.activity).apply {
                                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                            })
                            activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                        }.start()
                    }
                }
            }
            bar.addView(button, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return bar
    }

    private fun Int.dp(density: Float) = (this * density + 0.5f).toInt()
}
