// Modified by satosamo on 2026-12-17 for Deskflow Wi-Fi.
package com.itesaurabh.deskflowclient

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Connection state on the main thread. Each socket thread posts through its own
 * Session so that delayed updates cannot overwrite a disconnect or a newer connection.
 *
 * This replaces the callbacks the activity used to register on the service: the state outlives the
 * activity either way, and reading it directly means nothing to subscribe to or leak.
 */
object ClientState {

    enum class Phase { Idle, Connecting, Connected }

    private var active: Session? = null

    var status by mutableStateOf("Not connected")
        private set

    var phase by mutableStateOf(Phase.Idle)
        private set

    /** The server's fingerprint, while it is waiting on a trust decision. */
    var untrustedFingerprint by mutableStateOf<String?>(null)
        private set

    fun begin(): Session {
        report("Connecting", Phase.Connecting)
        return Session().also { active = it }
    }

    fun disconnect() {
        active = null
        untrusted(null)
        report("Disconnected", Phase.Idle)
    }

    class Session {
        fun report(text: String, phase: Phase? = null) {
            if (active === this) ClientState.report(text, phase)
        }

        fun untrusted(fingerprint: String) {
            if (active === this) ClientState.untrusted(fingerprint)
        }
    }

    fun report(text: String, newPhase: Phase? = null) {
        status = text
        if (newPhase != null) phase = newPhase
    }

    fun untrusted(fingerprint: String?) {
        untrustedFingerprint = fingerprint
    }
}
