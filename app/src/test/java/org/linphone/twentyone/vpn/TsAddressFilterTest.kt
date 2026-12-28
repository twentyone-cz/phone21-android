/* fork: testy toho, které adresy telefonu se hlásí koordinátorovi. */
package org.linphone.twentyone.vpn

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TsAddressFilterTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    private val home = listOf("192.168.1.5", "fe80::1", "fd00::5", "2a00:1028::5")
    private fun shown(rule: TsAddressFilter.Rule, iface: String, addresses: List<String>) =
        addresses.filterNot { rule.hides(iface, ip(it)) }

    @Test
    fun publicAddresses() {
        listOf("2a00:1028::5", "2001:db8::1", "203.0.113.7", "100.63.0.1", "100.128.0.1", "172.32.0.1", "192.0.1.1").forEach {
            assertTrue(it, TsAddressFilter.isPublic(ip(it)))
        }
        listOf(
            "192.168.1.5", "10.2.0.2", "172.16.0.1", "100.64.0.4", "100.127.255.1", "192.0.0.4", "127.0.0.1",
            "169.254.1.1", "0.0.0.0", "224.0.0.1", "255.255.255.255", "::1", "::", "fe80::1", "fd7a:115c:a1e0::4", "ff02::1"
        ).forEach {
            assertFalse(it, TsAddressFilter.isPublic(ip(it)))
        }
    }

    @Test
    fun withoutVpnEverythingIsReported() {
        val rule = TsAddressFilter.rule(foreignVpn = false, blocked = false, vpnInterface = "wlan0")
        assertEquals(home, shown(rule, "wlan0", home))
    }

    @Test
    fun foreignVpnHidesPublicAddressesOfOtherInterfaces() {
        val rule = TsAddressFilter.rule(foreignVpn = true, blocked = false, vpnInterface = "tun0")
        assertEquals(listOf("192.168.1.5", "fe80::1", "fd00::5"), shown(rule, "wlan0", home))
        assertEquals(emptyList<String>(), shown(rule, "rmnet0", listOf("2a00::7", "203.0.113.7")))
        // adresa samotné VPN skutečné připojení neprozrazuje
        assertEquals(listOf("10.2.0.2", "2a0d::9"), shown(rule, "tun0", listOf("10.2.0.2", "2a0d::9")))
    }

    @Test
    fun unknownVpnInterfaceHidesOnAllOfThem() {
        val rule = TsAddressFilter.rule(foreignVpn = true, blocked = false, vpnInterface = null)
        assertEquals(listOf("10.2.0.2"), shown(rule, "tun0", listOf("10.2.0.2", "2a0d::9")))
    }

    @Test
    fun blockedOrUnknownNetworkHidesToo() {
        // VPN se přepojuje: výchozí síť je wifi, systém ji appce zakázal
        val reconnecting = TsAddressFilter.rule(foreignVpn = false, blocked = true, vpnInterface = "wlan0")
        assertFalse(shown(reconnecting, "wlan0", home).contains("2a00:1028::5"))
        val unknown = TsAddressFilter.rule(foreignVpn = null, blocked = false, vpnInterface = "wlan0")
        assertFalse(shown(unknown, "wlan0", home).contains("2a00:1028::5"))
    }
}
