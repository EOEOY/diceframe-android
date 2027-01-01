package com.diceframe.app

private const val OPEN_SCRIM_ALPHA = 0.62f

// Material's slideOffset changes scale at the collapsed peek height, even with
// skipCollapsed. Use the full expanded-to-hidden distance for a continuous fade.
internal fun sheetScrimAlpha(top: Int, expandedTop: Int, hiddenTop: Int): Float {
    if (hiddenTop <= expandedTop) return 0f
    val visible = (hiddenTop - top).toFloat() / (hiddenTop - expandedTop)
    return OPEN_SCRIM_ALPHA * visible.coerceIn(0f, 1f)
}
