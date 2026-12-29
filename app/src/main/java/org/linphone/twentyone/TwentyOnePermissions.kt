/*
 * fork: o oprávnění se appka řekne souhrnně jednou (úvodní obrazovka), dál
 * až ve chvíli, kdy ho potřebuje. Kdo ho nechce, toho se při každém startu
 * neptá znovu.
 */
package org.linphone.twentyone

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import org.linphone.core.tools.Log

object TwentyOnePermissions {
    private const val PREFS_FILE = "twentyone_permissions"
    private const val KEY_INTRO_SHOWN = "intro_shown"

    /** Zamítnutí rychlejší než tohle neklepl člověk, systém okno neukázal. */
    private const val NO_DIALOG_MS = 800L

    enum class Answer {
        GRANTED,
        DENIED,

        /** Systém se už neptá, povolit jde jen v nastavení telefonu. */
        BLOCKED
    }

    fun introShown(context: Context): Boolean =
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_INTRO_SHOWN, false)

    fun setIntroShown(context: Context) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_INTRO_SHOWN, true).apply()
    }

    /**
     * Samotné shouldShowRequestPermissionRationale nestačí: vrací false i pro
     * oprávnění, o které se appka ještě nikdy neřekla.
     */
    fun answer(
        granted: Boolean,
        rationaleBefore: Boolean,
        rationaleAfter: Boolean,
        elapsedMs: Long
    ): Answer = when {
        granted -> Answer.GRANTED
        !rationaleBefore && !rationaleAfter && elapsedMs < NO_DIALOG_MS -> Answer.BLOCKED
        else -> Answer.DENIED
    }
}

/** Žádost o jedno oprávnění. Vytvořit jako vlastnost obrazovky, volat [ask]. */
class PermissionAsk(
    caller: ActivityResultCaller,
    private val permission: String,
    private val activity: () -> Activity,
    private val done: (TwentyOnePermissions.Answer) -> Unit
) {
    private var askedAt = 0L
    private var rationaleBefore = false

    private val launcher = caller.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val answer = TwentyOnePermissions.answer(
            granted,
            rationaleBefore,
            rationale(),
            SystemClock.elapsedRealtime() - askedAt
        )
        Log.i("[Permission Ask] [$permission]: [$answer]")
        done(answer)
    }

    fun ask() {
        rationaleBefore = rationale()
        askedAt = SystemClock.elapsedRealtime()
        launcher.launch(permission)
    }

    private fun rationale(): Boolean =
        ActivityCompat.shouldShowRequestPermissionRationale(activity(), permission)
}
