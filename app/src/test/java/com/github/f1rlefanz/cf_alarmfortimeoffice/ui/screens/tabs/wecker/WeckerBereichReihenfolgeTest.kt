package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Umbau Etappe 6 (#284, SPEC E10): der Bereich „Wecker“ zeigt von oben Manueller Wecker → Dienst
 * fällt aus → Wie der Wecker klingt → Automatische Alarme → Gestellte Wecker.
 *
 * Die Reihenfolge ist [WECKER_BEREICHE], und genau diese Liste rendert `WeckerTabContent` - der Test
 * hält also die Reihenfolge, die der Nutzer sieht, nicht eine Nebenrechnung. Vorher stand
 * „Gestellte Wecker“ ganz oben und „Automatik“ ganz unten.
 */
class WeckerBereichReihenfolgeTest {

    @Test
    fun `die Karten stehen von oben in der Reihenfolge der Spec`() {
        assertEquals(
            listOf(
                "Manueller Wecker",
                "Dienst fällt aus",
                "Wie der Wecker klingt",
                "Automatische Alarme",
                "Gestellte Wecker"
            ),
            WECKER_BEREICHE.map { it.titel }
        )
    }

    @Test
    fun `jeder Bereich steht genau einmal in der Liste`() {
        // Ein vergessener oder doppelter Eintrag liesse eine Karte verschwinden bzw. doppelt erscheinen.
        assertEquals(WeckerBereich.entries.toSet(), WECKER_BEREICHE.toSet())
        assertEquals(WeckerBereich.entries.size, WECKER_BEREICHE.size)
    }

    @Test
    fun `die Karte Automatische Alarme sagt, was der Schalter tut - ein Abschnitt Automatik gibt es nicht mehr`() {
        assertEquals("Wecker nach Dienstplan stellen", WeckerBereich.AUTOMATISCHE_ALARME.untertitel)
        assertEquals(emptyList<WeckerBereich>(), WECKER_BEREICHE.filter { it.titel == "Automatik" })
    }

    @Test
    fun `die Untertitel der Kopfkarten wie im Prototyp, der Listenabschnitt hat keinen`() {
        assertEquals("Unabhängig vom Dienstplan", WeckerBereich.MANUELLER_WECKER.untertitel)
        assertEquals(
            "Einen oder mehrere Tage freigeben – kein Dienst-Wecker, eigene Wecker bleiben",
            WeckerBereich.DIENST_FAELLT_AUS.untertitel
        )
        assertEquals("Schlummern, sanftes Lauterwerden, Probehören", WeckerBereich.KLANG.untertitel)
        assertNull(WeckerBereich.GESTELLTE_WECKER.untertitel)
    }

    @Test
    fun `die runden Knoepfe sagen, was sie tun - der Lautsprecher wird waehrend der Probe zu Stopp`() {
        assertEquals("Manuellen Wecker stellen", MANUELLER_WECKER_KNOPF)
        assertEquals("Tage auswählen: Dienst fällt aus", DIENST_FAELLT_AUS_KNOPF)
        assertEquals("Probehören", probeKnopfBeschreibung(laeuft = false))
        assertEquals("Stopp", probeKnopfBeschreibung(laeuft = true))
    }
}
