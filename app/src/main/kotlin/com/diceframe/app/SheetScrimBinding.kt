package com.diceframe.app

import android.graphics.Color
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.view.doOnAttach
import androidx.core.view.doOnLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

private const val ENTER_DURATION_MS = 220L

/** Keep the dim layer inside the dialog so Material's last slide frame also clears it. */
internal fun BottomSheetDialog.bindSheetScrim() {
    val host = window ?: return
    host.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    host.setWindowAnimations(0)
    host.decorView.doOnAttach { decor ->
        val sheet = decor.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return@doOnAttach
        val scrim = decor.findViewById<View>(com.google.android.material.R.id.touch_outside) ?: return@doOnAttach
        sheet.setBackgroundColor(Color.TRANSPARENT)
        // Reuse Material's outside-tap target without changing its click handling.
        scrim.setBackgroundColor(Color.BLACK)
        scrim.alpha = 0f
        val motion = behavior
        val parent = sheet.parent as? View ?: return@doOnAttach
        var interruptedOffset = 0f
        fun syncScrim() {
            sheet.translationY = interruptedOffset * (parent.height - sheet.top)
            scrim.alpha = sheetScrimAlpha(sheet.y.toInt(), motion.expandedOffset, parent.height)
        }
        motion.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onSlide(bottomSheet: View, slideOffset: Float) = syncScrim()

            override fun onStateChanged(bottomSheet: View, newState: Int) {
                // A drag or immediate close takes precedence over the entrance.
                sheet.animate().cancel()
                scrim.animate().cancel()
                // A close during entry must start at the visible position, not flash fully open.
                val remaining = parent.height - sheet.top
                interruptedOffset = if (newState == BottomSheetBehavior.STATE_SETTLING && remaining > 0) {
                    sheet.translationY / remaining
                } else {
                    0f
                }
                if (newState == BottomSheetBehavior.STATE_HIDDEN) scrim.alpha = 0f else syncScrim()
            }
        })
        sheet.doOnLayout {
            if (motion.state != BottomSheetBehavior.STATE_EXPANDED) return@doOnLayout
            val easing = DecelerateInterpolator()
            sheet.translationY = (parent.height - sheet.top).toFloat()
            sheet.animate().translationY(0f).setDuration(ENTER_DURATION_MS).setInterpolator(easing)
            scrim.animate().alpha(sheetScrimAlpha(sheet.top, motion.expandedOffset, parent.height))
                .setDuration(ENTER_DURATION_MS).setInterpolator(easing)
        }
    }
}
