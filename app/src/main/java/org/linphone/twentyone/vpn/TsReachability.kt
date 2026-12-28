/*
 * fork: co telefon vidí ze sítě a jestli se dostane ke koordinátorovi.
 *
 * Jádro tunelu při potížích mlčí: když nevidí žádné rozhraní s adresou,
 * přihlášení bez hlášky čeká, a visící spojení se v jeho hlášeních neobjeví
 * ani po minutě (změřeno 2026-12-28). Z deníku pak nešlo poznat, jestli se
 * appka ke koordinátorovi vůbec dostala. Tady jsou čisté funkce bez Androidu,
 * ať jdou testovat na JVM.
 */
package org.linphone.twentyone.vpn

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object TsReachability {

    /** Rozhraní telefonu tak, jak ho appka předává jádru. */
    data class Iface(
        val name: String,
        val up: Boolean,
        val loopback: Boolean,
        val addresses: List<InetAddress>
    )

    /** Výsledek výčtu rozhraní. [fromSystem] = výčet síť neviděl a adresa
     *  se vzala z výchozí sítě systému. */
    data class IfaceView(
        val total: Int,
        val usable: List<String>,
        val errors: List<String> = emptyList(),
        val fromSystem: Boolean = false,
        /** Kolik veřejných adres se jádru nedalo ([TsAddressFilter]). */
        val hidden: Int = 0
    ) {
        val sees: Boolean get() = usable.isNotEmpty()

        fun text(): String = buildString {
            append("rozhraní ").append(total).append(", s adresou ").append(usable.size)
            if (usable.isNotEmpty()) append(" (").append(usable.joinToString(", ")).append(")")
            if (fromSystem) append(", adresa vzata z výchozí sítě systému")
            if (hidden > 0) append(", veřejné adresy, které se nehlásí: ").append(hidden)
            if (errors.isNotEmpty()) append(", chyby: ").append(errors.joinToString("; "))
        }
    }

    /** Stejné měřítko jako jádro tunelu (netmon isUsableV4 / isUsableV6):
     *  bez jediné takové adresy nemá za to, že telefon má síť, a čeká. */
    fun isUsable(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress) return false
        if (address is Inet4Address) return true
        if (address !is Inet6Address) return false
        val b = address.address
        val first = b[0].toInt() and 0xff
        if (first and 0xe0 == 0x20) return true // 2000::/3
        // soukromé fc00::/7 kromě rozsahu tunelu fd7a:115c:a1e0::/48
        val tunnel = intArrayOf(0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0)
        return first and 0xfe == 0xfc && !tunnel.indices.all { (b[it].toInt() and 0xff) == tunnel[it] }
    }

    fun summarize(
        ifaces: List<Iface>,
        errors: List<String> = emptyList(),
        fromSystem: Boolean = false,
        hidden: Int = 0
    ): IfaceView = IfaceView(
        ifaces.size,
        ifaces.filter { it.up && !it.loopback && it.addresses.any(::isUsable) }.map { it.name },
        errors.distinct().take(5),
        fromSystem,
        hidden
    )

    data class Probe(val ok: Boolean, val text: String)

    /** Lhůty zkoušky spojení (ms); celek je i v nejhorším případě konečný. */
    data class Limits(val resolve: Long = 10_000, val connect: Int = 5_000, val answer: Int = 8_000)

    /**
     * Zkouška cesty ke koordinátorovi krok po kroku: překlad adresy, spojení,
     * šifrování, odpověď. Neposílá nic o telefonu (jen veřejný dotaz na klíč
     * serveru). Blokuje — nevolat z hlavního vlákna ani z plánovače stavu.
     */
    fun probe(
        controlUrl: String,
        resolve: (String) -> List<InetAddress>,
        newSocket: () -> Socket,
        limits: Limits = Limits()
    ): Probe {
        val done = StringBuilder()
        fun add(text: String) {
            if (done.isNotEmpty()) done.append("; ")
            done.append(text)
        }
        fun failed(step: String, e: Throwable): Probe {
            add("$step selhalo: ${shortError(e)}")
            return Probe(false, done.toString())
        }
        fun ms(since: Long) = "${(System.nanoTime() - since) / 1_000_000} ms"

        val url = try {
            URL(controlUrl)
        } catch (e: Exception) {
            return failed("čtení adresy", e)
        }
        val tls = url.protocol == "https"
        val port = if (url.port > 0) url.port else url.defaultPort

        var t = System.nanoTime()
        val addresses = try {
            withLimit(limits.resolve) { resolve(url.host) }
        } catch (e: Throwable) {
            return failed("překlad adresy", e)
        }
        if (addresses.isEmpty()) return failed("překlad adresy", java.net.UnknownHostException("žádná adresa"))
        val v4 = addresses.firstOrNull { it is Inet4Address }
        val v6 = addresses.firstOrNull { it is Inet6Address }
        add("překlad adresy ${ms(t)} (${listOfNotNull(v4?.let { "IPv4" }, v6?.let { "IPv6" }).joinToString("+")})")

        var socket: Socket? = null
        try {
            for (address in listOfNotNull(v4, v6)) {
                val family = if (address is Inet4Address) "IPv4" else "IPv6"
                t = System.nanoTime()
                val s = newSocket()
                try {
                    s.connect(InetSocketAddress(address, port), limits.connect)
                    add("spojení $family ${ms(t)}")
                    socket = s
                    break
                } catch (e: Exception) {
                    try { s.close() } catch (_: Exception) { }
                    add("spojení $family selhalo: ${shortError(e)}")
                }
            }
            var s = socket ?: return Probe(false, done.toString())
            s.soTimeout = limits.answer
            if (tls) {
                t = System.nanoTime()
                try {
                    val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(s, url.host, port, true) as SSLSocket
                    socket = secure
                    secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    secure.startHandshake()
                    s = secure
                    add("šifrování ${ms(t)}")
                } catch (e: Exception) {
                    return failed("šifrování", e)
                }
            }
            t = System.nanoTime()
            return try {
                s.getOutputStream().apply {
                    write("GET /key?v=130 HTTP/1.1\r\nHost: ${url.host}\r\nConnection: close\r\n\r\n".toByteArray())
                    flush()
                }
                val line = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine()
                    ?: throw java.io.EOFException("spojení zavřeno bez odpovědi")
                val code = line.split(' ').getOrNull(1)?.toIntOrNull()
                add(if (code != null) "odpověď HTTP $code ${ms(t)}" else "nečekaná odpověď")
                Probe(code == 200, done.toString())
            } catch (e: Exception) {
                failed("čekání na odpověď", e)
            }
        } finally {
            try { socket?.close() } catch (_: Exception) { }
        }
    }

    /** Překlad adresy se přerušit nedá, proto vlastní vlákno a lhůta. */
    private fun <T> withLimit(limitMs: Long, block: () -> T): T {
        val task = FutureTask(Callable { block() })
        Thread(task, "p21-resolve").apply { isDaemon = true }.start()
        try {
            return task.get(limitMs, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            task.cancel(true)
            throw java.net.SocketTimeoutException("bez odpovědi ${limitMs / 1000} s")
        }
    }

    fun shortError(e: Throwable): String =
        withoutAddresses("${e.javaClass.simpleName} ${e.message.orEmpty()}").trim().replace('\n', ' ').take(160)

    private val v4Re = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    // osm skupin, nebo zkrácený zápis s „::“ — samotné „:443:“ ani čas to není
    private const val G = "[0-9a-fA-F]{1,4}"
    private val v6Re = Regex("(?<![0-9A-Za-z:])(?:(?:$G:){7}$G|(?:$G(?::$G)*)?::(?:$G(?::$G)*)?)(?:%\\w+)?")

    /** Hlášky systému i jádra nesou IP adresy telefonu a serveru; deník se
     *  posílá dál, takže v něm být nemají. */
    fun withoutAddresses(text: String): String = text.replace(v4Re, "…").replace(v6Re, "…")
}

/** Výsledek přihlášení po lhůtě: co do deníku a co na obrazovku. */
object TsLoginReport {
    data class Report(val code: String, val diary: String, val failed: Boolean)

    private val linkRe = Regex("""/register/[^\s"']+""")

    /**
     * [withKey] = klíč z QR, [linkArrived] = přišel přihlašovací odkaz,
     * [health] = hlášení jádra, [net] = co appka vidí ze sítě,
     * [probe] = zkouška cesty ke koordinátorovi (null = nedělala se).
     */
    fun afterTimeout(
        withKey: Boolean,
        linkArrived: Boolean,
        state: String,
        health: List<String>,
        net: String,
        probe: TsReachability.Probe?
    ): Report {
        if (!withKey && linkArrived) {
            // odkaz je v prohlížeči: člověk se jen ještě nepřihlásil
            return Report(
                "P21-TUN",
                "přihlašovací odkaz přišel, v prohlížeči zatím nepotvrzeno (stav=$state)",
                failed = false
            )
        }
        val text = StringBuilder("přihlášení do 30 s neproběhlo (stav=").append(state).append(") — ")
        text.append(
            when {
                withKey && probe?.ok == true -> "koordinátor odpovídá, klíč z QR ale nepřijal nebo přihlášení ještě běží"
                withKey -> "klíč z QR se nejspíš nedostal ke koordinátorovi"
                probe?.ok == true -> "koordinátor odpovídá, přihlašovací odkaz ale nepřišel"
                else -> "přihlašovací odkaz nepřišel"
            }
        )
        if (health.isNotEmpty()) {
            text.append("; jádro hlásí: ")
                .append(health.joinToString(" | ") {
                    TsReachability.withoutAddresses(it.replace(linkRe, "/register/…")).replace('\n', ' ').take(300)
                })
        } else {
            text.append("; jádro žádnou chybu nehlásí")
        }
        text.append("; ").append(net)
        if (probe != null) text.append("; koordinátor: ").append(probe.text)
        return Report("P21-E8", text.toString(), failed = true)
    }
}
