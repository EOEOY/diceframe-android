package com.diceframe.app

import android.app.Activity
import android.content.res.ColorStateList
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible

/** Local startup only. Connection actions never own or restart the engine. */
internal class StartupOverlay(
    private val activity: Activity,
    private val onRetry: () -> Unit,
    private val onScan: () -> Unit,
    private val onRemote: () -> Unit,
) : ScrollView(activity) {
    private val actions = StartupActions()
    private var pendingTheme = PageThemeSnapshot()
    private var appliedTheme: PageThemeSnapshot? = null
    private var snapshot = ServerSnapshot()
    private val reveal = Runnable { updateActions() }
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    private val title = TextView(activity).apply {
        setText(R.string.app_name)
        textSize = 26f
        gravity = Gravity.CENTER
    }
    private val status = TextView(activity).apply {
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(0, dp(10), 0, dp(18))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val progress = ProgressBar(activity)
    private val details = TextView(activity).apply {
        textSize = 13f
        setTextIsSelectable(true)
        setPadding(dp(12), dp(12), dp(12), dp(12))
    }
    private val buttons = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private lateinit var retry: TextView
    private lateinit var scan: TextView
    private lateinit var remote: TextView

    init {
        isFillViewport = true
        addView(body)
        body.addView(title)
        body.addView(status)
        body.addView(progress, dp(32), dp(32))
        body.addView(buttons, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        body.addView(details, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(16) })
        applyTheme(pendingTheme)
        render(snapshot)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Leave the docked gear clear of actions on either edge. Limit line length on tablets.
        val gutter = maxOf(dp(58), (MeasureSpec.getSize(widthMeasureSpec) - dp(360)) / 2)
        body.setPadding(gutter, dp(24), gutter, dp(24))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun applyTheme(theme: PageThemeSnapshot) {
        pendingTheme = theme
        if (!isVisible || appliedTheme == theme) return
        appliedTheme = theme
        val colors = SheetThemePalette.resolveSheetColors(theme)
        setBackgroundColor(SheetThemePalette.parseHexColor(theme.bgHex) ?: colors.inputBg)
        title.setTextColor(colors.accentText)
        status.setTextColor(colors.secondaryText)
        progress.indeterminateTintList = ColorStateList.valueOf(colors.accentText)
        details.setTextColor(colors.dangerText)
        details.setBackgroundColor(colors.surface)
        buttons.removeAllViews()
        retry = SheetUiKit.buildPrimaryButton(activity, "", false, colors, onRetry)
        scan = SheetUiKit.buildAccentOutlineButton(activity, "", colors, onScan)
        remote = SheetUiKit.buildSecondaryButton(activity, "", colors, onRemote)
        for (button in listOf(retry, scan, remote)) {
            button.minHeight = dp(48)
            buttons.addView(button, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) })
        }
        refreshLabels()
        buttons.isVisible = actions.showConnections
        retry.isVisible = actions.showRetry
    }

    fun refreshLabels() {
        retry.text = HostStrings.t("retry_start")
        scan.text = HostStrings.t("startup_scan")
        remote.text = HostStrings.t("cc_tile_remote")
        status.text = snapshot.message.ifBlank { HostStrings.t("starting_engine") }
    }

    fun render(next: ServerSnapshot) {
        snapshot = next
        isVisible = true
        applyTheme(pendingTheme)
        progress.isVisible = next.phase != ServerPhase.ERROR
        details.text = next.errorDetail
        details.isVisible = !progress.isVisible && next.errorDetail.isNotBlank()
        refreshLabels()
        updateActions()
    }

    private fun updateActions() {
        removeCallbacks(reveal)
        if (!isVisible) return
        val delay = actions.update(snapshot.phase, SystemClock.uptimeMillis())
        buttons.isVisible = actions.showConnections
        retry.isVisible = actions.showRetry
        if (delay != null && delay > 0 && isAttachedToWindow) postDelayed(reveal, delay)
    }

    fun hide() {
        removeCallbacks(reveal)
        actions.update(ServerPhase.READY, SystemClock.uptimeMillis())
        isVisible = false
        scrollTo(0, 0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateActions()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(reveal)
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = SheetUiKit.dp(activity, value)
}
