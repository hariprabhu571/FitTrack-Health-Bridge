package com.fittrack.healthbridge

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * FitTrack premium design foundation.
 * Layered graphite surfaces and ice-blue accents create consistent visual hierarchy.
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
        background = Color.rgb(8, 11, 15),
        surface = Color.rgb(17, 24, 32),
        elevated = Color.rgb(27, 37, 49),
        text = Color.rgb(249, 251, 254),
        secondaryText = Color.rgb(179, 193, 208),
        divider = Color.rgb(48, 62, 77),
        accent = Color.rgb(164, 222, 250),
        success = Color.rgb(145, 224, 182),
        missed = Color.rgb(255, 174, 180)
    ) else Palette(
        background = Color.rgb(246, 249, 252),
        surface = Color.rgb(255, 255, 255),
        elevated = Color.rgb(232, 240, 248),
        text = Color.rgb(18, 29, 41),
        secondaryText = Color.rgb(77, 93, 111),
        divider = Color.rgb(196, 208, 221),
        accent = Color.rgb(38, 86, 124),
        success = Color.rgb(23, 111, 68),
        missed = Color.rgb(167, 58, 75)
    )

    fun card(palette: Palette, radiusDp: Float, density: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(palette.surface)
            setStroke((density).toInt().coerceAtLeast(1), palette.divider)
        }

    fun fadeIn(view: View, durationMs: Long = 220L) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { view.alpha = 1f; view.translationY=0f;return }
        view.animate().cancel()
        view.alpha = .88f
        view.translationY = 6f * view.resources.displayMetrics.density
        view.animate().alpha(1f).translationY(0f).setDuration(durationMs)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    fun text(view: TextView, palette: Palette, secondary: Boolean = false) {
        view.setTextColor(if (secondary) palette.secondaryText else palette.text)
    }
}
