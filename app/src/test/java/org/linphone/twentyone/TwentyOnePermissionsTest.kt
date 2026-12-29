package org.linphone.twentyone

import org.junit.Assert.assertEquals
import org.junit.Test
import org.linphone.twentyone.TwentyOnePermissions.Answer

class TwentyOnePermissionsTest {
    private fun answer(granted: Boolean, before: Boolean, after: Boolean, ms: Long) =
        TwentyOnePermissions.answer(granted, before, after, ms)

    @Test
    fun grantedWins() {
        assertEquals(Answer.GRANTED, answer(true, false, false, 10))
        assertEquals(Answer.GRANTED, answer(true, true, false, 5000))
    }

    /** Přeskočil úvod: první skutečná žádost okno ukáže a odmítnutí
     *  nesmí člověka vyhodit do nastavení telefonu. */
    @Test
    fun firstRefusalStaysInApp() {
        assertEquals(Answer.DENIED, answer(false, false, true, 3000))
        assertEquals(Answer.DENIED, answer(false, false, true, 100))
    }

    /** Okno zavřené bez odpovědi: systém se příště zeptá znovu. */
    @Test
    fun dismissedDialogIsNotBlocked() {
        assertEquals(Answer.DENIED, answer(false, false, false, 3000))
    }

    @Test
    fun secondRefusalStaysInApp() {
        assertEquals(Answer.DENIED, answer(false, true, false, 100))
    }

    @Test
    fun systemRefusalWithoutDialogIsBlocked() {
        assertEquals(Answer.BLOCKED, answer(false, false, false, 100))
    }
}
