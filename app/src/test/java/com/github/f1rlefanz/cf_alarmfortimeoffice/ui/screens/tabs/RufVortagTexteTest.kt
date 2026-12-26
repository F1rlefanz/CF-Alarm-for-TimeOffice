package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufbereitschaftAbfrage
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.ShiftConfigTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.DIENST_FAELLT_AUS_ERKLAERUNG
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.RUFBEREITSCHAFT_BESCHREIBUNG
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.ShiftDefinitionTexte
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Etappe 5 (#276, SPEC E13): Kein Text behauptet mehr, die stuendliche Abfrage laufe nur, solange
 * eine Rufbereitschaft laeuft. Die Abfrage beginnt um 18:00 am Vortag ([RufbereitschaftAbfrage],
 * #272) und die Erinnerung „TimeOffice kurz oeffnen“ kommt um 18:00 ([RufVortagErinnerung], #274);
 * „Dienst faellt aus“ nimmt beides weg (`FreieTageStore.filtereSpannen`, #275).
 *
 * Jeder Test haelt EINEN Ort fest, an dem die App den Nutzer ueber diese Abfrage unterrichtet:
 * Status-Tab (Rhythmus-Satz und Karte „Hintergrunddienst“), Typ-Seite (Kategorie-Hinweis und
 * Sonderfall-Kasten), Wecker-Bereich (Kaertchen-Erklaerung und „Dienst faellt aus“) und das Symbol
 * der Schichttypen-Liste.
 */
class RufVortagTexteTest {

    private val vortag = "ab 18 Uhr am Vortag"

    @Test
    fun `Die Uhrzeit im Text ist die Uhrzeit, ab der die Abfrage im Code beginnt`() {
        // Der Text nennt 18 Uhr am Vortag; steht im Code etwas anderes, luegt jeder Satz unten.
        val zone = ZoneId.of("Europe/Berlin")
        val beginn = ZonedDateTime.of(2027, 3, 10, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val anker = Instant.ofEpochMilli(RufbereitschaftAbfrage.vortagsAnker(beginn, zone)).atZone(zone)
        assertEquals(LocalDate.of(2027, 3, 9), anker.toLocalDate())
        assertEquals(LocalTime.of(18, 0), anker.toLocalTime())
    }

    @Test
    fun `Der Rhythmus-Satz im Status-Tab nennt die stuendliche Abfrage ab 18 Uhr am Vortag`() {
        assertTrue(ABGLEICH_RHYTHMUS_TEXT, ABGLEICH_RHYTHMUS_TEXT.contains("und $vortag stündlich"))
    }

    @Test
    fun `Die Karte Hintergrunddienst nennt Abfrage ab 18 Uhr am Vortag und die Erinnerung`() {
        val satz = RUF_ABFRAGE_HINTERGRUND_TEXT
        assertTrue(satz, satz.contains("Ab 18 Uhr am Vortag"))
        assertTrue(satz, satz.contains("stündlich nachgesehen"))
        assertTrue(satz, satz.contains("erinnert dich CF-Alarm daran, TimeOffice kurz zu öffnen"))
        assertFalse("Die Abfrage laeuft nicht nur, solange die Rufbereitschaft laeuft", satz.startsWith("Solange"))
    }

    @Test
    fun `Der Sonderfall-Kasten Rufbereitschaft nennt Abfrage ab 18 Uhr am Vortag und die Erinnerung`() {
        val kasten = ShiftDefinitionTexte.sonderfall(ShiftKategorie.RUFBEREITSCHAFT, "RB", erkannt = true)!!
        val text = kasten.absaetze.joinToString("\n")
        assertTrue(text, text.contains("schon $vortag stündlich"))
        assertTrue(text, text.contains("erinnert sie dich daran, TimeOffice kurz zu öffnen"))
    }

    @Test
    fun `Der Kategorie-Hinweis Rufbereitschaft nennt Abfrage ab 18 Uhr am Vortag und die Erinnerung`() {
        val text = ShiftDefinitionTexte.RUFBEREITSCHAFT_HINWEIS
        assertTrue(text, text.contains(vortag))
        assertTrue(text, text.contains("erinnert dich um 18 Uhr daran, TimeOffice kurz zu öffnen"))
    }

    @Test
    fun `Das Kaertchen im Wecker-Bereich und das Symbol der Typ-Liste nennen den Vortag`() {
        assertTrue(RUFBEREITSCHAFT_BESCHREIBUNG, RUFBEREITSCHAFT_BESCHREIBUNG.contains("– schon $vortag"))
        assertTrue(ShiftConfigTexte.RUF_SYMBOL, ShiftConfigTexte.RUF_SYMBOL.contains("Kalender wird $vortag stündlich abgefragt"))
    }

    @Test
    fun `Dienst faellt aus sagt, dass Abfrage und Erinnerung entfallen`() {
        val text = DIENST_FAELLT_AUS_ERKLAERUNG
        assertTrue(text, text.contains("Die stündliche Rufdienst-Abfrage und die Erinnerung am Vortag entfallen."))
        assertFalse("Der alte Satz nannte nur die Abfrage", text.contains("Rufdienst-Abfrage entfällt"))
    }
}
