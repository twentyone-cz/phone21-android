/* fork: testy názvu telefonu v privátní síti. */
package org.linphone.twentyone.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TsNodeNameTest {
    @Test
    fun diacriticsBecomePlainLetters() {
        assertEquals("Martinuv telefon", TsNodeName.forNetwork("Martinův telefon"))
        assertEquals("Zlutoucky kun", TsNodeName.forNetwork("Žluťoučký kůň"))
        assertEquals("mobil-2", TsNodeName.forNetwork("mobil-2"))
    }

    @Test
    fun whitespaceAndLengthAreTidied() {
        assertEquals("muj telefon", TsNodeName.forNetwork("  můj\n\t telefon  "))
        assertEquals(TsNodeName.MAX, TsNodeName.forNetwork("ů".repeat(200)).length)
        assertEquals("", TsNodeName.forNetwork("   "))
    }

    @Test
    fun nameNeedsLetterOrDigit() {
        listOf("telefon", "ž", "7", "📱 mobil").forEach { assertTrue(it, TsNodeName.isUsable(it)) }
        listOf("", "  ", "---", "📱", "電話").forEach { assertFalse(it, TsNodeName.isUsable(it)) }
    }

    @Test
    fun modelDoesNotRepeatManufacturer() {
        assertEquals("Google Pixel 8", TsNodeName.model("Google", "Pixel 8"))
        assertEquals("Nokia 3.4", TsNodeName.model("Nokia", "Nokia 3.4"))
    }
}
