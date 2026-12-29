/*
 * fork: volací knihovna a síť zakázaná systémem.
 *
 * Knihovna 5.5.13 zjišťuje, jestli je síť, jen když se síť objeví nebo
 * zmizí. Když ji systém appce zakáže (VPN s blokací spadne nebo ji uživatel
 * vypne, úspora baterie nebo dat), knihovna uvidí nedostupnou síť, ale
 * povolení už nezachytí: na wifi zůstane odhlášená, dokud se síť nezmění.
 * Telefon pak nezvoní, i když tunel dávno běží (naměřeno 2026-12-29:
 * povoleno 12:40:59, registrace až po přepnutí wifi ve 12:57:44).
 */
package org.linphone.twentyone.vpn

import android.content.Context
import android.os.PowerManager
import androidx.annotation.WorkerThread
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.core.GlobalState
import org.linphone.core.tools.AndroidPlatformHelper
import org.linphone.core.tools.Log
import org.linphone.twentyone.TwentyOneDiag

/**
 * Rozhodování bez Androidu, ať jde testovat na JVM. Všechno na jednom vlákně
 * (vlákno jádra).
 *
 * @param reachable vidí volací knihovna síť?
 * @param update ať se knihovna na síť podívá znovu (sama se pak přihlásí)
 * @param refresh obnovit přihlášení, když knihovna výpadek vůbec nezachytila
 */
class SipNetworkRecheck(
    private val reachable: () -> Boolean,
    private val update: () -> Unit,
    private val refresh: () -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val log: (String) -> Unit
) {
    companion object {
        /** Odstup kontroly po každém pokusu. Systém hlásí povolení o chvilku
         *  dřív, než ho sám vrací na dotaz, první pokus tak může být brzy. */
        val DELAYS_MS = longArrayOf(1_000, 3_000, 8_000)
    }

    private var run = 0
    private var blocked = false

    fun onBlocked() {
        blocked = true
        run++
    }

    /** @param active jádro volací knihovny běží; když ne, síť si zjistí samo
     *  při startu a stačí zapamatovat, že zákaz skončil. */
    fun onAllowed(active: Boolean = true) {
        blocked = false
        val current = ++run
        if (!active) return
        if (reachable()) {
            refresh()
            return
        }
        attempt(current, 0)
    }

    private fun attempt(current: Int, index: Int) {
        update()
        later(DELAYS_MS[index]) {
            if (current != run) return@later
            when {
                reachable() -> log("volací knihovna po povolení sítě zase běží (pokus ${index + 1})")
                index + 1 < DELAYS_MS.size -> attempt(current, index + 1)
                else -> log("volací knihovna síť po povolení nevidí ani po ${index + 1} pokusech")
            }
        }
    }

    /** Pravidelná kontrola: cesta k miniserveru stojí ([ready]), a knihovna
     *  přesto tvrdí, že síť není. Bez úspěchu mlčí — bez sítě by jinak
     *  psala do deníku pořád dokola. */
    fun periodic(ready: Boolean) {
        if (!ready || blocked || reachable()) return
        val current = run
        update()
        later(DELAYS_MS[0]) {
            if (current == run && reachable()) {
                log("volací knihovna neviděla síť, i když tunel běží — srovnáno")
            }
        }
    }
}

object TsSipNetwork {
    private const val TAG = "[Tunnel SIP Network]"

    /** Na jak dlouho nejvýš udržet telefon vzhůru, ať přihlášení doběhne
     *  i se zhasnutým displejem. Tunel se po změně sítě probírá až kolem
     *  20 s a relé žádost miniserveru opakuje 32 s. */
    private const val AWAKE_MS = 40_000L

    private val recheck = SipNetworkRecheck(
        reachable = { coreContext.core.isNetworkReachable },
        update = {
            if (AndroidPlatformHelper.isReady()) {
                AndroidPlatformHelper.instance().updateNetworkReachability()
            }
        },
        refresh = { coreContext.core.refreshRegisters() },
        later = { delay, block -> coreContext.postOnCoreThreadDelayed({ block() }, delay) },
        log = { TwentyOneDiag.log("P21-NET", it) }
    )

    /** Systém appce síť zakázal nebo povolil (z libovolného vlákna). */
    fun onBlockedChanged(context: Context, blocked: Boolean) {
        if (!blocked) stayAwake(context)
        coreContext.postOnCoreThread { core ->
            if (blocked) recheck.onBlocked() else recheck.onAllowed(core.globalState == GlobalState.On)
        }
    }

    @WorkerThread
    fun periodic(ready: Boolean) {
        if (coreContext.core.globalState == GlobalState.On) recheck.periodic(ready)
    }

    /** Jeden zámek po celou dobu běhu: zahozený by systém uvolnil hned, jak
     *  by ho uklidil z paměti. */
    private var wakeLock: PowerManager.WakeLock? = null

    @Synchronized
    private fun stayAwake(context: Context) {
        try {
            val lock = wakeLock ?: (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Phone21:sip-network")
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            lock.acquire(AWAKE_MS)
        } catch (e: Exception) {
            Log.w("$TAG Failed to keep the device awake: $e")
        }
    }
}
