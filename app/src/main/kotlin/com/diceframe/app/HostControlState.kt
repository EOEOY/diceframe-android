package com.diceframe.app

private const val CONNECTION_DELAY_MS = 4_000L

/** One deadline per local startup attempt, shared across extraction and engine start. */
internal class StartupActions {
    private var deadline: Long? = null
    var showConnections = false
        private set
    var showRetry = false
        private set

    fun update(phase: ServerPhase, now: Long): Long? {
        showRetry = phase == ServerPhase.ERROR
        val remaining = when (phase) {
            ServerPhase.READY -> null
            ServerPhase.ERROR -> 0L
            else -> {
                val end = deadline ?: (now + CONNECTION_DELAY_MS).also { deadline = it }
                (end - now).coerceAtLeast(0L)
            }
        }
        if (remaining == null || showRetry) deadline = null
        showConnections = remaining == 0L
        return remaining
    }
}

/** Safe range for the top-left of the complete touch target, in parent pixels. */
internal data class DockArea(val left: Int, val right: Int, val top: Int, val bottom: Int) {
    fun clampX(x: Float) = x.coerceIn(left.toFloat(), maxOf(left, right).toFloat())
    fun clampY(y: Float) = y.coerceIn(top.toFloat(), maxOf(top, bottom).toFloat())
    fun dockX(x: Float) = if (x < (left + right) / 2f) left else maxOf(left, right)
    fun yFor(fraction: Float) = top + (bottom - top).coerceAtLeast(0) * fraction.coerceIn(0f, 1f)
    fun fractionAt(y: Float) = if (bottom > top) (clampY(y) - top) / (bottom - top) else 0.5f
}
