/*
 * fork: název telefonu v privátní síti. Výchozí je název z nastavení
 * telefonu, na obrazovce Konexe si ho uživatel může změnit.
 */
package org.linphone.twentyone.vpn

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.text.Normalizer
import java.util.Locale

object TsNodeName {
    /** Nejdelší název, který síť přijme celý. */
    const val MAX = 63

    /**
     * Název tak, jak jde do sítě. Koordinátor písmena s diakritikou
     * zahazuje („Martinův“ → „martinv“), proto se převedou na základní.
     */
    fun forNetwork(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[\\p{Cntrl}\\s]+"), " ")
            .trim().take(MAX).trim()

    /** Bez písmene nebo číslice by v síti z názvu nic nezbylo. */
    fun isUsable(text: String): Boolean =
        forNetwork(text).any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }

    /** Název telefonu z nastavení, jinak výrobce a model. */
    fun ofPhone(context: Context): String {
        val set = try {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        } catch (_: Exception) {
            null
        }
        return if (!set.isNullOrBlank() && isUsable(set)) set.trim() else model(Build.MANUFACTURER, Build.MODEL)
    }

    fun model(manufacturer: String, model: String): String {
        val at = model.lowercase(Locale.ROOT).indexOf(manufacturer.lowercase(Locale.ROOT))
        val rest = if (at >= 0) model.substring(at + manufacturer.length).trim() else model
        return "$manufacturer $rest".trim()
    }
}
