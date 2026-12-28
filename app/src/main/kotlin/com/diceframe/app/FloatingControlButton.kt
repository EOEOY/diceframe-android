package com.diceframe.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

internal class FloatingControlButton(context: Context) : FrameLayout(context) {
    private val outline = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val badge = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#EF4444"))
    }
    private val icon = ImageView(context).apply {
        setImageResource(R.drawable.ic_settings_gear)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }
    private val updateDot = View(context).apply {
        visibility = GONE
        background = badge
    }

    init {
        background = outline
        elevation = dp(4).toFloat()
        addView(icon, LayoutParams(dp(22), dp(22), Gravity.CENTER))
        addView(updateDot, LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(4)
            marginEnd = dp(4)
        })
        applyPageTheme(isLight = false)
    }

    fun applyPageTheme(isLight: Boolean) {
        val colors = if (isLight) LIGHT else DARK
        outline.setColor(colors.surface)
        outline.setStroke(dp(1), colors.border)
        icon.setColorFilter(colors.icon)
        badge.setStroke(dp(1), colors.badgeBorder)
    }

    fun showUpdateBadge(visible: Boolean) {
        updateDot.visibility = if (visible) VISIBLE else GONE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private data class Palette(val surface: Int, val border: Int, val icon: Int, val badgeBorder: Int)

    private companion object {
        val DARK = Palette(
            surface = Color.parseColor("#CC1B1611"),
            border = Color.parseColor("#88D8AD52"),
            icon = Color.parseColor("#D8AD52"),
            badgeBorder = Color.parseColor("#181410"),
        )
        val LIGHT = Palette(
            surface = Color.parseColor("#F2FFF9EE"),
            border = Color.parseColor("#A677451B"),
            icon = Color.parseColor("#694211"),
            badgeBorder = Color.parseColor("#FFF9EE"),
        )
    }
}
