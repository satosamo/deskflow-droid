package com.itesaurabh.deskflowclient

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClientStateTest {
    @After
    fun reset() = ClientState.disconnect()

    @Test
    fun cancellingDuringRetryEnablesConnectWithoutAnotherSocketCallback() {
        val session = ClientState.begin()
        session.report("reconnecting in 3s", ClientState.Phase.Connecting)
        ClientState.disconnect()
        assertEquals(ClientState.Phase.Idle, ClientState.phase)
        session.report("connecting", ClientState.Phase.Connecting)
        assertEquals(ClientState.Phase.Idle, ClientState.phase)
    }

    @Test
    fun lateCallbacksCannotReplaceANewConnection() {
        val old = ClientState.begin()
        ClientState.disconnect()
        val current = ClientState.begin()
        current.report("connected", ClientState.Phase.Connected)
        old.report("disconnected", ClientState.Phase.Idle)
        old.untrusted("old fingerprint")
        assertEquals(ClientState.Phase.Connected, ClientState.phase)
        assertEquals("connected", ClientState.status)
        assertNull(ClientState.untrustedFingerprint)
    }
}
