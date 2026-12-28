/* fork: testy zkoušky spojení, výčtu rozhraní a hlášky o přihlášení. */
package org.linphone.twentyone.vpn

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TsReachabilityTest {
    private val fast = TsReachability.Limits(resolve = 300, connect = 300, answer = 300)
    private val local = { _: String -> listOf(InetAddress.getByName("127.0.0.1")) }

    private fun ip(text: String) = InetAddress.getByName(text)
    private fun iface(name: String, vararg a: String, up: Boolean = true, lo: Boolean = false) =
        TsReachability.Iface(name, up, lo, a.map(::ip))

    /** Server na smyčce, který každému spojení odpoví [reply] (null = mlčí). */
    private fun withServer(reply: String?, block: (Int) -> Unit) {
        ServerSocket(0, 5, ip("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val s = server.accept()
                        if (reply != null) {
                            s.getInputStream().bufferedReader().readLine()
                            s.getOutputStream().write(reply.toByteArray())
                            s.close()
                        }
                    }
                } catch (_: Exception) {
                }
            }
            block(server.localPort)
        }
    }

    @Test
    fun usableAddressesMatchTunnelCore() {
        listOf("192.168.1.5", "10.2.0.2", "100.64.0.4", "2a00::1", "fd00::1").forEach {
            assertTrue(it, TsReachability.isUsable(ip(it)))
        }
        listOf("127.0.0.1", "169.254.1.1", "0.0.0.0", "::1", "fe80::1", "fd7a:115c:a1e0::4").forEach {
            assertFalse(it, TsReachability.isUsable(ip(it)))
        }
    }

    @Test
    fun summaryCountsOnlyInterfacesTheCoreWouldUse() {
        val view = TsReachability.summarize(
            listOf(
                iface("lo", "127.0.0.1", lo = true),
                iface("wlan0", "fe80::1", "192.168.1.5"),
                iface("tun0", "10.2.0.2"),
                iface("rmnet0", "10.9.9.9", up = false),
                iface("dummy0", "fe80::2")
            )
        )
        assertEquals(listOf("wlan0", "tun0"), view.usable)
        assertEquals("rozhraní 5, s adresou 2 (wlan0, tun0)", view.text())
        val none = TsReachability.summarize(emptyList(), listOf("výčet: SocketException x"))
        assertFalse(none.sees)
        assertEquals("rozhraní 0, s adresou 0, chyby: výčet: SocketException x", none.text())
        val hidden = TsReachability.summarize(listOf(iface("tun0", "10.2.0.2")), hidden = 2)
        assertEquals("rozhraní 1, s adresou 1 (tun0), veřejné adresy, které se nehlásí: 2", hidden.text())
    }

    @Test
    fun probeReportsAnswer() = withServer("HTTP/1.1 200 OK\r\n\r\n") { port ->
        val r = TsReachability.probe("http://coord.test:$port", local, { Socket() }, fast)
        assertTrue(r.text, r.ok)
        assertTrue(r.text, r.text.contains("odpověď HTTP 200"))
    }

    @Test
    fun probeReportsRefusingServer() = withServer("HTTP/1.1 403 Forbidden\r\n\r\n") { port ->
        val r = TsReachability.probe("http://coord.test:$port", local, { Socket() }, fast)
        assertFalse(r.ok)
        assertTrue(r.text, r.text.contains("HTTP 403"))
    }

    @Test
    fun probeReportsHangingServer() = withServer(null) { port ->
        val r = TsReachability.probe("http://coord.test:$port", local, { Socket() }, fast)
        assertFalse(r.ok)
        assertTrue(r.text, r.text.contains("spojení IPv4 ") && r.text.contains("čekání na odpověď selhalo"))
        val tls = TsReachability.probe("https://coord.test:$port", local, { Socket() }, fast)
        assertFalse(tls.ok)
        assertTrue(tls.text, tls.text.contains("šifrování selhalo"))
    }

    @Test
    fun probeReportsRefusedConnection() {
        val port = ServerSocket(0).use { it.localPort }
        val r = TsReachability.probe("http://coord.test:$port", local, { Socket() }, fast)
        assertFalse(r.ok)
        assertTrue(r.text, r.text.contains("spojení IPv4 selhalo"))
    }

    @Test
    fun probeReportsNameResolution() {
        val none = TsReachability.probe("https://coord.test", { throw UnknownHostException("coord.test") }, { Socket() }, fast)
        assertFalse(none.ok)
        assertEquals("překlad adresy selhalo: UnknownHostException coord.test", none.text)
        val started = System.nanoTime()
        val hang = TsReachability.probe("https://coord.test", { Thread.sleep(5_000); emptyList() }, { Socket() }, fast)
        assertFalse(hang.ok)
        assertTrue(hang.text, hang.text.contains("překlad adresy selhalo: SocketTimeoutException"))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
    }

    @Test
    fun errorsCarryNoAddresses() {
        val android = java.net.ConnectException(
            "failed to connect to coord.test/203.0.113.7 (port 443) from /2a00:1028::5 (port 41822) after 5000ms: " +
                "isConnected failed: ECONNREFUSED (Connection refused)")
        val text = TsReachability.shortError(android)
        assertFalse(text, text.contains("203.0.113.7") || text.contains("2a00") || text.contains("1028"))
        assertTrue(text, text.startsWith("ConnectException failed to connect to coord.test/…"))
        assertTrue(text, text.contains("ECONNREFUSED"))
        val core = "read tcp 10.2.0.2:41000->203.0.113.7:443: i/o timeout; [fe80::1%wlan0]:80"
        assertEquals("read tcp …:41000->…:443: i/o timeout; […]:80", TsReachability.withoutAddresses(core))
        assertEquals("rozhraní 3: chyba", TsReachability.withoutAddresses("rozhraní 3: chyba"))
    }

    private val ok = TsReachability.Probe(true, "odpověď HTTP 200")
    private val bad = TsReachability.Probe(false, "spojení IPv4 selhalo")

    @Test
    fun linkWaitingInBrowserIsNotAnError() {
        val r = TsLoginReport.afterTimeout(false, true, "NEEDS_LOGIN", emptyList(), "síť", null)
        assertEquals("P21-TUN", r.code)
        assertFalse(r.failed)
    }

    @Test
    fun keylessFailureNeverBlamesTheKey() {
        for (probe in listOf(ok, bad, null)) {
            val r = TsLoginReport.afterTimeout(false, false, "NEEDS_LOGIN", emptyList(), "síť", probe)
            assertEquals("P21-E8", r.code)
            assertTrue(r.failed)
            assertFalse(r.diary, r.diary.contains("klíč"))
            assertTrue(r.diary, r.diary.contains("jádro žádnou chybu nehlásí"))
        }
    }

    @Test
    fun failureCarriesCoreErrorNetworkAndProbe() {
        val r = TsLoginReport.afterTimeout(
            true, false, "NEEDS_LOGIN", listOf("last login error: fetch control key"), "rozhraní 3", bad)
        assertTrue(r.diary, r.diary.contains("klíč z QR"))
        assertTrue(r.diary, r.diary.contains("fetch control key"))
        assertTrue(r.diary, r.diary.contains("rozhraní 3"))
        assertTrue(r.diary, r.diary.contains("spojení IPv4 selhalo"))
    }

    @Test
    fun registrationLinkNeverReachesTheDiary() {
        val r = TsLoginReport.afterTimeout(
            false, false, "NEEDS_LOGIN", listOf("visit https://coord.test/register/hskey-authreq-abc123"), "síť", ok)
        assertFalse(r.diary, r.diary.contains("abc123"))
    }
}
