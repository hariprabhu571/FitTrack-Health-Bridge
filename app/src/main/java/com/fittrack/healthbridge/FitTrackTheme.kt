package com.fittrack.healthbridge

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * FitTrack minimal design foundation.
 * Neutral surfaces dominate; violet is reserved for interactive emphasis.
 * Green/red are only semantic statuses, never decorative backgrounds.
 */
object FitTrackTheme {
    private const val PREFS = "fittrack_appearance"
    private const val MODE = "theme_mode"
    const val SYSTEM = "system"
    const val DARK = "dark"
    const val LIGHT = "light"

    data class Palette(
        val background: Int, val surface: Int, val elevated: Int,
        val text: Int, val secondaryText: Int, val divider: Int,
        val accent: Int, val success: Int, val missed: Int
    )

    fun setMode(activity: Activity, mode: String) {
        require(mode in setOf(SYSTEM, DARK, LIGHT))
        activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).edit()
            .putString(MODE, mode).apply()
    }

    fun mode(activity: Activity): String =
        activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
            .getString(MODE, SYSTEM) ?: SYSTEM

    fun isDark(activity: Activity): Boolean = when (mode(activity)) {
        DARK -> true
        LIGHT -> false
        else -> activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(activity: Activity): Palette = if (isDark(activity)) Palette(
        background = Color.rgb(0, 0, 0),
        surface = Color.rgb(15, 15, 17),
        elevated = Color.rgb(25, 25, 28),
        text = Color.rgb(243, 243, 245),
        secondaryText = Color.rgb(167, 167, 174),
        divider = Color.rgb(45, 45, 50),
        accent = Color.rgb(192, 178, 225),
        success = Color.rgb(155, 198, 172),
        missed = Color.rgb(217, 157, 161)
    ) else Palette(
        background = Color.rgb(255, 255, 255),
        surface = Color.rgb(247, 247, 249),
        elevated = Color.rgb(239, 239, 242),
        text = Color.rgb(23, 23, 26),
        secondaryText = Color.rgb(103, 103, 111),
        divider = Color.rgb(221, 221, 226),
        accent = Color.rgb(126, 106, 167),
        success = Color.rgb(73, 131, 96),
        missed = Color.rgb(169, 88, 98)
    )

    fun card(palette: Palette, radiusDp: Float, density: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(palette.surface)
            setStroke((density).toInt().coerceAtLeast(1), palette.divider)
        }

    fun fadeIn(view: View, durationMs: Long = 220L) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { view.alpha = 1f; return }
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(durationMs).start()
    }

    fun text(view: TextView, palette: Palette, secondary: Boolean = false) {
        view.setTextColor(if (secondary) palette.secondaryText else palette.text)
    }
}

