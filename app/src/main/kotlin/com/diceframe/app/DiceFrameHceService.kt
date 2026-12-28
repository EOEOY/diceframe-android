package com.diceframe.app

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import java.util.concurrent.atomic.AtomicReference

/**
 * Host Card Emulation (HCE) service for offline Android-to-Android NFC tap-to-share
 * (replaces deprecated Android Beam).
 *
 * Security invariant: completely silent (`SW_NOT_FOUND`) unless the user has explicitly
 * opened an active DiceFrame NFC share session (60s TTL, cleared immediately on close
 * or Activity pause).
 */
class DiceFrameHceService : HostApduService() {

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null) return NfcProtocol.SW_NOT_FOUND
        val session = activeSession.get()
        if (session == null || session.isExpired()) {
            activeSession.set(null)
            return NfcProtocol.SW_NOT_FOUND
        }
        val result = NfcProtocol.processApdu(session, commandApdu)
        if (result.completedTransfer) {
            onTransferCompletedListener.get()?.invoke(session.label)
        }
        return result.response
    }

    override fun onDeactivated(reason: Int) {
        // Reader moved away; keep session active until TTL or explicit stop so user can retry tap
    }

    companion object {
        private val activeSession = AtomicReference<HceShareSession?>(null)
        private val onTransferCompletedListener = AtomicReference<((label: String) -> Unit)?>(null)

        fun setSession(session: HceShareSession, onCompleted: ((label: String) -> Unit)? = null) {
            activeSession.set(session)
            onTransferCompletedListener.set(onCompleted)
        }

        fun clearSession() {
            activeSession.set(null)
            onTransferCompletedListener.set(null)
        }

        fun hasActiveSession(): Boolean {
            val s = activeSession.get() ?: return false
            if (s.isExpired()) {
                activeSession.set(null)
                return false
            }
            return true
        }
    }
}
