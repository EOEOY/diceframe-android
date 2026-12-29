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
        applyTheme(PageThemeSnapshot(isLight = false))
    }

    fun applyPageTheme(isLight: Boolean) {
        applyTheme(PageThemeSnapshot(isLight = isLight))
    }

    fun applyTheme(snapshot: PageThemeSnapshot) {
        val colors = SheetThemePalette.resolveFloatingColors(snapshot)
        outline.setColor(colors.surface)
        outline.setStroke(dp(1), colors.border)
        icon.setColorFilter(colors.icon)
        badge.setStroke(dp(1), colors.badgeBorder)
    }

    fun showUpdateBadge(visible: Boolean) {
        updateDot.visibility = if (visible) VISIBLE else GONE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
