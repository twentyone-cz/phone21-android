/* fork: testy návratu volací knihovny po síti zakázané systémem. */
package org.linphone.twentyone.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SipNetworkRecheckTest {
    private var reachable = false
    private var updates = 0
    private var refreshes = 0
    private val log = mutableListOf<String>()
    private val waiting = ArrayDeque<Pair<Long, () -> Unit>>()

    /** Od kolikátého dotazu systém vrací povolenou síť. */
    private var allowedFrom = 1

    private val recheck = SipNetworkRecheck(
        reachable = { reachable },
        update = { if (++updates >= allowedFrom) reachable = true },
        refresh = { refreshes++ },
        later = { delay, block -> waiting.addLast(delay to block) },
        log = { log += it }
    )

    private fun runAll(): List<Long> {
        val delays = mutableListOf<Long>()
        while (waiting.isNotEmpty()) {
            val (delay, block) = waiting.removeFirst()
            delays += delay
            block()
        }
        return delays
    }

    @Test
    fun allowedNetworkIsReportedToTheLibraryAtOnce() {
        recheck.onBlocked()
        recheck.onAllowed()
        assertEquals(1, updates)
        assertTrue(reachable)
        runAll()
        assertEquals(1, updates)
        assertEquals(0, refreshes)
        assertEquals(1, log.size)
    }

    @Test
    fun lateSystemAnswerIsRetried() {
        allowedFrom = 3
        recheck.onBlocked()
        recheck.onAllowed()
        assertEquals(listOf(1_000L, 3_000L, 8_000L), runAll())
        assertEquals(3, updates)
        assertTrue(reachable)
    }

    @Test
    fun retriesEnd() {
        allowedFrom = Int.MAX_VALUE
        recheck.onAllowed()
        runAll()
        assertEquals(SipNetworkRecheck.DELAYS_MS.size, updates)
        assertEquals(1, log.size)
    }

    @Test
    fun newBlockStopsRetries() {
        allowedFrom = Int.MAX_VALUE
        recheck.onAllowed()
        recheck.onBlocked()
        runAll()
        assertEquals(1, updates)
        assertTrue(log.isEmpty())
    }

    @Test
    fun outageTheLibraryMissedOnlyRefreshesRegistration() {
        reachable = true
        recheck.onBlocked()
        recheck.onAllowed()
        assertEquals(0, updates)
        assertEquals(1, refreshes)
        assertTrue(waiting.isEmpty())
    }

    @Test
    fun periodicCheckRepairsOnlyWhenThePathIsUp() {
        recheck.periodic(ready = false)
        assertEquals(0, updates)
        recheck.onBlocked()
        recheck.periodic(ready = true)
        assertEquals(0, updates)
        recheck.onAllowed()
        runAll()
        log.clear()
        updates = 0
        reachable = false
        recheck.periodic(ready = true)
        runAll()
        assertEquals(1, updates)
        assertEquals(1, log.size)
        recheck.periodic(ready = true)
        assertEquals(1, updates)
    }

    @Test
    fun blockEndedWhileTheLibraryWasDownDoesNotStick() {
        recheck.onBlocked()
        recheck.onAllowed(active = false)
        assertEquals(0, updates)
        assertEquals(0, refreshes)
        recheck.periodic(ready = true)
        assertEquals(1, updates)
    }

    @Test
    fun periodicCheckIsSilentWithoutNetwork() {
        allowedFrom = Int.MAX_VALUE
        repeat(5) {
            recheck.periodic(ready = true)
            runAll()
        }
        assertEquals(5, updates)
        assertTrue(log.isEmpty())
    }
}
