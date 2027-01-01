package com.diceframe.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import kotlin.math.abs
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

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var dragging = false
    private var dockLeft = false
    private var verticalFraction = 0.5f
    private val dim = Runnable { animate().alpha(IDLE_ALPHA).setDuration(420L) }
    private var lastArea: DockArea? = null
    private val layoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val area = dockArea()
        if (area != lastArea) {
            lastArea = area
            animate().cancel()
            x = if (dockLeft) area.left.toFloat() else area.clampX(area.right.toFloat())
            y = area.yFor(verticalFraction)
            if (!isPressed) postDim()
        }
    }

    init {
        layoutParams = LayoutParams(dp(48), dp(48), Gravity.CENTER_VERTICAL or Gravity.END)
        alpha = IDLE_ALPHA
        isFocusable = true
        isClickable = true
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

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (parent as View).addOnLayoutChangeListener(layoutListener)
    }

    override fun onDetachedFromWindow() {
        (parent as? View)?.removeOnLayoutChangeListener(layoutListener)
        removeCallbacks(dim)
        animate().cancel()
        lastArea = null
        super.onDetachedFromWindow()
    }

    private fun dockArea(): DockArea {
        // The host already applies system bars, cutout and IME to the parent's padding.
        val host = parent as View
        val gap = dp(8)
        return DockArea(
            host.paddingLeft + gap, host.width - host.paddingRight - width - gap,
            host.paddingTop + gap, host.height - host.paddingBottom - height - gap,
        )
    }

    private fun postDim() {
        removeCallbacks(dim)
        postDelayed(dim, 3000L)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(dim)
                animate().cancel()
                alpha = 0.95f
                downX = event.rawX
                downY = event.rawY
                startX = x
                startY = y
                dragging = false
                isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (abs(dx) > slop || abs(dy) > slop) dragging = true
                if (dragging) {
                    val area = dockArea()
                    x = area.clampX(startX + dx)
                    y = area.clampY(startY + dy)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                if (dragging || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    val area = dockArea()
                    val edge = area.dockX(x)
                    dockLeft = edge == area.left
                    verticalFraction = area.fractionAt(y)
                    animate().x(edge.toFloat()).setDuration(180L)
                } else {
                    performClick()
                }
                postDim()
            }
        }
        return true
    }

    private companion object {
        const val IDLE_ALPHA = 0.28f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
