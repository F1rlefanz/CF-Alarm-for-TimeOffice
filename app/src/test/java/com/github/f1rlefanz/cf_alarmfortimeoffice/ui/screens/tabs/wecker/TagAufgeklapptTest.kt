package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Ereignis
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Spur
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Tagesband
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.FreigabeArt
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.TagesSchicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * Was ein aufgeklappter Tag im Bereich „Wecker“ zeigt (Umbau #290, Prototyp `woche`: `d.offen`, Zeilen 492-499).
 * Die Karte ist Compose und nicht renderbar; was sie sagt und in welcher Reihenfolge, steht in diesen reinen
 * Funktionen, und das Composable liest nur sie.
 */
class TagAufgeklapptTest {

    private val datum = LocalDate.of(2026, 10, 15)

    private fun typ(id: String, name: String) = ShiftDefinition(
        id = id,
        name = name,
        keywords = listOf(name),
        alarmTime = LocalTime.of(5, 0)
    ).mitKategorie(ShiftKategorie.DIENST)

    private val config = ShiftConfig(definitions = listOf(typ("f", "Frühdienst"), typ("s", "Spätdienst")))

    private fun schicht(name: String) = TagesSchicht(name, 0L, 0L)

    private fun tag(freigabe: FreigabeArt? = null, vararg dienste: String) = WeckerTag(
        datum = datum,
        freigabe = freigabe,
        eintraege = emptyList(),
        schichten = dienste.map(::schicht),
        kaertchen = emptyList()
    )

    private fun band(vararg ereignisse: Ereignis) = Tagesband(
        datum = datum,
        minutenAmTag = 1440,
        balken = emptyList(),
        weckpunkte = emptyList(),
        konflikte = emptyList(),
        ereignisse = ereignisse.toList(),
        nichtLesbar = emptyList(),
        freigegeben = false
    )

    // ---- Zurücknehmen ---------------------------------------------------------------------------------------------

    @Test
    fun `ein freigegebener Tag zeigt Zuruecknehmen - Dienst findet doch statt, ein normaler nicht`() {
        val frei = tagAufgeklappt(tag(FreigabeArt.HAND, "Frühdienst"), band(), config)
        assertEquals("Zurücknehmen – Dienst findet doch statt", frei.zuruecknehmen)

        val normal = tagAufgeklappt(tag(null, "Frühdienst"), band(), config)
        assertNull("Ein Tag ohne Freigabe hat nichts zurueckzunehmen", normal.zuruecknehmen)
    }

    @Test
    fun `nur vom Kalender freigegeben gibt es keine Zeile - den Kalender-Schluessel schreibt allein der Sync`() {
        val krank = tagAufgeklappt(tag(FreigabeArt.KALENDER, "Frühdienst"), band(), config)
        assertNull(krank.zuruecknehmen)
        // Statt der Zeile steht, warum - die Saetze wandern von der zugeklappten Karte hierher.
        assertEquals(listOf(KRANK_KALENDER_KURZ, KRANK_KALENDER_ZURUECK), krank.erklaerungen)
    }

    @Test
    fun `mit beiden Quellen nimmt die Zeile nur die eigene Freigabe zurueck und sagt es`() {
        val beide = tagAufgeklappt(tag(FreigabeArt.BEIDE, "Frühdienst"), band(), config)
        // „Dienst findet doch statt“ stuende hier falsch: laut Kalender bleibt der Tag frei.
        assertEquals("Zurücknehmen – nur deine Freigabe", beide.zuruecknehmen)
        assertFalse(beide.zuruecknehmen!!.contains("findet doch statt"))
        assertEquals(listOf(BEIDE_KNOPF_HINWEIS), beide.erklaerungen)
    }

    // ---- Ereignisse -----------------------------------------------------------------------------------------------

    @Test
    fun `ein Tag ohne Ereignisse sagt An diesem Tag passiert nichts`() {
        val leer = tagAufgeklappt(tag(null, "Frühdienst"), band(), config)
        assertTrue(leer.keineEreignisse)
        assertEquals("An diesem Tag passiert nichts.", KEINE_EREIGNISSE)
    }

    @Test
    fun `die Ereignisse des Bandes stehen in seiner Reihenfolge, dann ist es nicht leer`() {
        val dimmen = Ereignis(300, Spur.DIMMEN, "05:00", "Dimmen endet")
        val wecker = Ereignis(330, Spur.WECKER, "05:30", "Wecker – Frühdienst")
        val a = tagAufgeklappt(tag(null, "Frühdienst"), band(dimmen, wecker), config)
        assertEquals(listOf(dimmen, wecker), a.ereignisse)
        assertFalse(a.keineEreignisse)
    }

    @Test
    fun `ohne Band ist nichts gerechnet - weder eine Liste noch die Behauptung, es passiere nichts`() {
        // Quellen noch nicht gelesen, Pause oder Automatik aus: „nichts“ waere ungeprueft und koennte falsch sein.
        val a = tagAufgeklappt(tag(null, "Frühdienst"), null, config)
        assertNull(a.ereignisse)
        assertFalse(a.keineEreignisse)
    }

    @Test
    fun `war eine Spur unlesbar, steht nicht An diesem Tag passiert nichts`() {
        // Prueferbefund #290: ein leeres Band mit unlesbarer Quelle ist nicht „es passiert nichts“.
        val unlesbar = band().copy(nichtLesbar = listOf(Spur.DIMMEN))
        val a = tagAufgeklappt(tag(FreigabeArt.HAND, "Frühdienst"), unlesbar, config)
        assertTrue(a.ereignisse!!.isEmpty())
        assertFalse(a.keineEreignisse)
    }

    // ---- Typ-Link -------------------------------------------------------------------------------------------------

    @Test
    fun `der Link nennt den Typ des Tages`() {
        val links = tagAufgeklappt(tag(null, "Frühdienst"), band(), config).typLinks
        assertEquals(listOf(TypLink("Frühdienst", "f")), links)
        assertEquals("Typ „Frühdienst“ einstellen", links.single().text)
    }

    @Test
    fun `zwei Typen am Tag geben je Typ einen Link, jeder Typ nur einmal`() {
        val links = tagAufgeklappt(tag(null, "Frühdienst", "Spätdienst", "Frühdienst"), band(), config).typLinks
        assertEquals(listOf(TypLink("Frühdienst", "f"), TypLink("Spätdienst", "s")), links)
    }

    @Test
    fun `ein freigegebener Tag und ein Tag ohne Eintrag fuehren zur festen Zeile Ohne Kalendereintrag`() {
        val feste = TypLink("Ohne Kalendereintrag", null)
        // Der ausfallende Dienst bekommt KEINEN Link: der Tag verhaelt sich wie ohne Eintrag.
        assertEquals(listOf(feste), tagAufgeklappt(tag(FreigabeArt.HAND, "Frühdienst"), band(), config).typLinks)
        assertEquals(listOf(feste), tagAufgeklappt(tag(FreigabeArt.KALENDER, "Frühdienst"), band(), config).typLinks)
        assertEquals(listOf(feste), tagAufgeklappt(tag(null), band(), config).typLinks)
        assertEquals("Typ „Ohne Kalendereintrag“ einstellen", feste.text)
    }

    @Test
    fun `ein eigener Wecker ist kein Dienst des Tages - der Link bleibt die feste Zeile`() {
        val nurEigener = tag(null, "Frühdienst$MANUELLER_ALARM_SUFFIX")
        assertEquals(listOf(TypLink("Ohne Kalendereintrag", null)), tagAufgeklappt(nurEigener, band(), config).typLinks)
        // Neben einem echten Dienst zaehlt nur dieser.
        val beides = tag(null, "Spätdienst", "Frühdienst$MANUELLER_ALARM_SUFFIX")
        assertEquals(listOf(TypLink("Spätdienst", "s")), tagAufgeklappt(beides, band(), config).typLinks)
    }

    @Test
    fun `ein Dienst ohne auffindbaren Typ bekommt keinen Link statt eines falschen`() {
        assertTrue(tagAufgeklappt(tag(null, "Gibt es nicht"), band(), config).typLinks.isEmpty())
        // Konfiguration noch nicht gelesen: ebenso.
        assertTrue(tagAufgeklappt(tag(null, "Frühdienst"), band(), null).typLinks.isEmpty())
    }
}
