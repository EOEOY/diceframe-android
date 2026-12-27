package io.github.eoeoy.diceframe

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

enum class ServerPhase {
    STOPPED,
    EXTRACTING,
    STARTING,
    READY,
    ERROR,
}

data class ServerSnapshot(
    val phase: ServerPhase = ServerPhase.STOPPED,
    val url: String = "",
    val bootstrapUrl: String = "",
    val version: String = "",
    val message: String = "",
    val errorDetail: String = "",
)

object ServerStateBus {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(ServerSnapshot) -> Unit>()

    @Volatile
    var current: ServerSnapshot = ServerSnapshot()
        private set

    fun update(snapshot: ServerSnapshot) {
        current = snapshot
        mainHandler.post {
            for (listener in listeners) {
                listener(snapshot)
            }
        }
    }

    fun subscribe(listener: (ServerSnapshot) -> Unit) {
        listeners.add(listener)
        val snap = current
        mainHandler.post { listener(snap) }
    }

    fun unsubscribe(listener: (ServerSnapshot) -> Unit) {
        listeners.remove(listener)
    }
}
