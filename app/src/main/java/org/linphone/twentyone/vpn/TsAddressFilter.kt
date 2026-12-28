/*
 * fork: které adresy telefonu se smějí dostat ke koordinátorovi. Jádro tunelu
 * mu hlásí adresy všech rozhraní; veřejná adresa wifi nebo mobilních dat
 * (typicky IPv6) by tak i se zapnutou cizí VPN prozradila skutečné připojení.
 */
package org.linphone.twentyone.vpn

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

object TsAddressFilter {
    /** [hide] = veřejné adresy se jádru nedávají; [vpnInterface] = rozhraní
     *  cizí VPN, jehož adresa je adresou VPN, a hlásit se smí. */
    data class Rule(val hide: Boolean, val vpnInterface: String? = null) {
        fun hides(iface: String, address: InetAddress): Boolean =
            hide && iface != vpnInterface && isPublic(address)
    }

    /**
     * @param foreignVpn výchozí síť appky je cizí VPN; null = zatím nevím
     * @param blocked systém appce síť zakázal. Skrývá se i tehdy: při blokaci
     *   mimo VPN by si jádro seznam s veřejnou adresou připravilo, dokud se
     *   VPN přepojuje, a odeslalo ho hned po jejím návratu.
     */
    fun rule(foreignVpn: Boolean?, blocked: Boolean, vpnInterface: String?): Rule =
        Rule(foreignVpn != false || blocked, vpnInterface.takeIf { foreignVpn == true })

    /** Adresa, podle které jde poznat připojení z internetu. Domácí adresy,
     *  adresy operátora za překladem (100.64/10) a adresy tunelu to nejsou. */
    fun isPublic(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isAnyLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val b = address.address
        val b0 = b[0].toInt() and 0xff
        if (address is Inet6Address) return b0 and 0xe0 == 0x20 // 2000::/3
        if (address !is Inet4Address) return false
        val b1 = b[1].toInt() and 0xff
        return !address.isSiteLocalAddress && // 10/8, 172.16/12, 192.168/16
            b0 != 0 && b0 < 240 &&
            !(b0 == 100 && b1 in 64..127) &&
            !(b0 == 192 && b1 == 0 && b[2].toInt() == 0) // 192.0.0.0/24 (překlad IPv6)
    }
}
