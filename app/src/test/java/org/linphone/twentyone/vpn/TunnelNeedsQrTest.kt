package org.linphone.twentyone.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelNeedsQrTest {
    private fun needsQr(
        state: TsManager.State = TsManager.State.RUNNING,
        paused: Boolean = false,
        noSlot: Boolean = false,
        hasAccount: Boolean? = false
    ) = TwentyOneTunnelFragment.needsQr(state, paused, noSlot, hasAccount)

    @Test
    fun inNetworkWithoutAccount() = assertTrue(needsQr())

    @Test
    fun accountOrUnknownKeepsNormalState() {
        assertFalse(needsQr(hasAccount = true))
        assertFalse(needsQr(hasAccount = null))
    }

    /** Pozastavení, chybějící místo pro VPN a odhlášení mají vlastní větu. */
    @Test
    fun otherProblemsGoFirst() {
        assertFalse(needsQr(paused = true))
        assertFalse(needsQr(noSlot = true))
        assertFalse(needsQr(state = TsManager.State.NEEDS_LOGIN))
        assertFalse(needsQr(state = TsManager.State.STARTING))
    }
}
