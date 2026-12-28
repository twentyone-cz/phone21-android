/*
 * fork: Android strana libtailscale (rozhraní AppContext). Předloha:
 * tailscale-android App.kt (BSD-3-Clause), zúžená na to, co potřebujeme —
 * bez MDM, Taildropu, hardware attestace a odesílání logů.
 */
package org.linphone.twentyone.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject
import org.linphone.core.tools.Log

class TsAppContext(private val context: Context) : libtailscale.AppContext {
    companion object {
        private const val TAG = "[Tunnel Context]"
        private const val PREFS_FILE = "twentyone_tunnel"
        private const val DEFAULT_MTU = 1500

        /** Odmítnuté vázání socketu se do deníku píše jednou za proces. */
        @Volatile
        private var bindRefusalLogged = false

        /** Šifrované předvolby (klíč v Keystore) — pro tajné hodnoty
         *  (stav jádra tunelu, identity relé). */
        fun openEncrypted(context: Context, file: String): android.content.SharedPreferences {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                context,
                file,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }

    @Volatile
    var defaultNetwork: Network? = null

    @Volatile
    var platformDnsConfig: String = ""

    /** Které adresy se jádru (a přes něj koordinátorovi) nedávají. */
    @Volatile
    var addressRule: () -> TsAddressFilter.Rule = { TsAddressFilter.Rule(hide = true) }

    private val prefs by lazy { openEncrypted(context, PREFS_FILE) }

    override fun log(tag: String, logLine: String) {
        Log.i("$TAG [$tag] $logLine")
    }

    override fun encryptToPref(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun decryptFromPref(key: String): String? {
        return prefs.getString(key, null)
    }

    override fun getStateStoreKeysJSON(): String {
        val prefix = "statestore-"
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
        return JSONArray(keys).toString()
    }

    override fun getOSVersion(): String = Build.VERSION.RELEASE

    override fun getSDKInt(): Long = Build.VERSION.SDK_INT.toLong()

    /** Název telefonu v síti (TsManager: vlastní, nebo název telefonu). */
    @Volatile
    var nodeName: () -> String = { TsNodeName.forNetwork(TsNodeName.ofPhone(context)) }

    private val modelAnswered = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Knihovna se ptá nejdřív jednou při startu na MODEL a pak pokaždé na
     * název (libtailscale/backend.go, runBackend). Model si drží do konce
     * procesu, takže by v něm po změně názvu zůstal ten původní; dostane
     * proto jen obecný údaj.
     */
    override fun getDeviceName(): String =
        if (modelAnswered.compareAndSet(false, true)) "Android" else nodeName()

    override fun getInstallSource(): String = ""

    override fun shouldUseGoogleDNSFallback(): Boolean = false

    override fun isChromeOS(): Boolean {
        return context.packageManager.hasSystemFeature("android.hardware.type.pc")
    }

    override fun isClientLoggingEnabled(): Boolean = false

    override fun getPlatformDNSConfig(): String = platformDnsConfig

    /** Vlastnosti výchozí sítě, ze které jádro právě bere DNS (TsManager). */
    @Volatile
    var systemNetwork: () -> LinkProperties? = { null }

    /** Co výčet rozhraní naposledy viděl (Diagnostika, deník). */
    @Volatile
    var interfaceView: TsReachability.IfaceView? = null
        private set

    /** Volá se při změně toho, jestli appka síť vidí, nebo jejích chyb. */
    @Volatile
    var onInterfaceView: (TsReachability.IfaceView) -> Unit = {}

    override fun getInterfacesAsJson(): String {
        val out = JSONArray()
        val seen = ArrayList<TsReachability.Iface>()
        val rule = addressRule()
        var hidden = 0
        // Chyby se nezahazují: bez rozhraní s adresou jádro usoudí, že telefon
        // nemá síť, a přihlášení bez hlášky čeká.
        val errors = ArrayList<String>()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
        } catch (e: Exception) {
            Log.e("$TAG Failed to list network interfaces: $e")
            errors.add("výčet: ${TsReachability.shortError(e)}")
            emptyList()
        }
        for (nif in interfaces) {
            val name = nif.name ?: continue
            // každý údaj zvlášť: chyba jednoho (rozhraní zrovna mizí) nesmí
            // vzít celé rozhraní i s adresou
            fun <T> read(what: String, fallback: T, block: () -> T): T = try {
                block()
            } catch (e: Exception) {
                errors.add("$name $what: ${TsReachability.shortError(e)}")
                fallback
            }
            val all = read("adresy", emptyList()) {
                nif.interfaceAddresses.mapNotNull { ia ->
                    ia.address?.let { it to ia.networkPrefixLength.toInt() }
                }
            }
            val addresses = all.filterNot { rule.hides(name, it.first) }
            hidden += all.size - addresses.size
            val iface = TsReachability.Iface(
                name,
                up = read("stav", all.isNotEmpty()) { nif.isUp },
                loopback = read("smyčka", name == "lo") { nif.isLoopback },
                addresses = addresses.map { it.first }
            )
            val multicast = read("multicast", false) { nif.supportsMulticast() }
            val pointToPoint = read("typ", false) { nif.isPointToPoint }
            val mtu = read("mtu", DEFAULT_MTU) { nif.mtu }
            seen.add(iface)
            out.put(interfaceJson(iface, nif.index, mtu, multicast, pointToPoint, addresses))
        }
        var view = TsReachability.summarize(seen, errors, hidden = hidden)
        if (!view.sees) {
            // Výčet síť nevidí, ale systém appce výchozí síť dal: adresu
            // vzít z ní. Bez ní by jádro čekalo, dokud se něco nezmění.
            systemInterface(rule)?.let { (iface, json) ->
                out.put(json)
                seen.add(iface)
                view = TsReachability.summarize(seen, errors, fromSystem = true, hidden = hidden)
            }
        }
        val before = interfaceView
        interfaceView = view
        if (before == null || before.sees != view.sees || before.errors != view.errors ||
            before.fromSystem != view.fromSystem || (before.hidden > 0) != (view.hidden > 0)
        ) {
            try {
                onInterfaceView(view)
            } catch (e: Exception) {
                Log.w("$TAG Failed to report interfaces: $e")
            }
        }
        return out.toString()
    }

    private fun interfaceJson(
        iface: TsReachability.Iface,
        index: Int,
        mtu: Int,
        multicast: Boolean,
        pointToPoint: Boolean,
        addresses: List<Pair<InetAddress, Int>>
    ): JSONObject {
        val addrs = JSONArray()
        for ((address, prefix) in addresses) {
            val host = address.hostAddress ?: continue
            addrs.put(JSONObject().put("ip", host).put("prefixLen", prefix))
        }
        return JSONObject()
            .put("name", iface.name)
            .put("index", index)
            .put("mtu", mtu)
            .put("up", iface.up)
            .put("broadcast", multicast)
            .put("loopback", iface.loopback)
            .put("pointToPoint", pointToPoint)
            .put("multicast", multicast)
            .put("addrs", addrs)
    }

    /** Rozhraní výchozí sítě podle systému, má-li použitelnou adresu. */
    private fun systemInterface(rule: TsAddressFilter.Rule): Pair<TsReachability.Iface, JSONObject>? {
        val lp = systemNetwork() ?: return null
        val name = lp.interfaceName ?: return null
        val addresses = lp.linkAddresses.mapNotNull { la -> la.address?.let { it to la.prefixLength } }
            .filterNot { rule.hides(name, it.first) }
        if (addresses.none { TsReachability.isUsable(it.first) }) return null
        val iface = TsReachability.Iface(name, up = true, loopback = false, addresses = addresses.map { it.first })
        val index = try {
            android.system.Os.if_nametoindex(name)
        } catch (_: Exception) {
            0
        }
        val mtu = if (Build.VERSION.SDK_INT >= 29 && lp.mtu > 0) lp.mtu else DEFAULT_MTU
        return iface to interfaceJson(iface, index, mtu, multicast = false, pointToPoint = false, addresses = addresses)
    }

    // Systémové politiky (MDM) nepoužíváme — Go strana čeká výjimku u nenastaveného klíče.
    override fun getSyspolicyStringValue(key: String): String = throw NoSuchKeyException()

    override fun getSyspolicyBooleanValue(key: String): Boolean = throw NoSuchKeyException()

    override fun getSyspolicyStringArrayJSONValue(key: String): String = throw NoSuchKeyException()

    override fun hardwareAttestationKeySupported(): Boolean = false

    override fun hardwareAttestationKeyCreate(): String = throw UnsupportedOperationException()

    override fun hardwareAttestationKeyRelease(id: String) = throw UnsupportedOperationException()

    override fun hardwareAttestationKeyPublic(id: String): ByteArray =
        throw UnsupportedOperationException()

    override fun hardwareAttestationKeySign(id: String, data: ByteArray): ByteArray =
        throw UnsupportedOperationException()

    override fun hardwareAttestationKeyLoad(id: String) = throw UnsupportedOperationException()

    override fun bindSocketToNetwork(fd: Int): Boolean {
        // Bez systémové VPN by vázání na síť bez VPN znamenalo obejít VPN,
        // kterou uživatel v telefonu má (vnitřní tunel smí jen výchozí sítí
        // appky). Knihovna ve vnitřním režimu vázat nemá; tohle je pojistka.
        if (!TsVpnService.isRunning() &&
            TsModeController.modeInUse() != TsModeController.Mode.SYSTEM
        ) {
            if (!bindRefusalLogged) {
                bindRefusalLogged = true
                org.linphone.twentyone.TwentyOneDiag.log(
                    "P21-TUN", "pokus o vázání socketu mimo VPN ve vnitřním režimu odmítnut")
            }
            return false
        }
        // Záložní volba sítě nesmí sáhnout po tunelu samotném: při běžícím
        // tunelu je activeNetwork typicky právě on a řídicí sokety jádra
        // by se zacyklily do vlastního rozhraní.
        val net = defaultNetwork ?: run {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.activeNetwork?.takeIf { candidate ->
                cm.getNetworkCapabilities(candidate)
                    ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) != true
            }
        } ?: return false
        return try {
            ParcelFileDescriptor.fromFd(fd).use { pfd -> net.bindSocket(pfd.fileDescriptor) }
            true
        } catch (e: Exception) {
            Log.w("$TAG Failed to bind socket [$fd] to network: $e")
            false
        }
    }

    override fun getUserCACertsPEM(): ByteArray {
        return try {
            val ks = java.security.KeyStore.getInstance("AndroidCAStore")
            ks.load(null)
            val sb = StringBuilder()
            for (alias in ks.aliases()) {
                if (!alias.startsWith("user:")) continue
                val cert = ks.getCertificate(alias) ?: continue
                val encoded = android.util.Base64.encodeToString(
                    cert.encoded,
                    android.util.Base64.NO_WRAP
                )
                sb.append("-----BEGIN CERTIFICATE-----\n")
                encoded.chunked(64).forEach { sb.append(it).append('\n') }
                sb.append("-----END CERTIFICATE-----\n")
            }
            sb.toString().toByteArray(Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w("$TAG Failed to read user CA certificates: $e")
            ByteArray(0)
        }
    }

    // Text zprávy MUSÍ být doslova "no such key" — Go strana knihovny ho
    // porovnává řetězcově (syspolicy_handler.go), jiná zpráva se počítá
    // jako skutečná chyba, ne jako "klíč není nastaven".
    class NoSuchKeyException : Exception("no such key")
}
