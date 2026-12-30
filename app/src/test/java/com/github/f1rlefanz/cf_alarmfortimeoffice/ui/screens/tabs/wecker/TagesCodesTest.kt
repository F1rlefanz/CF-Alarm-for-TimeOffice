package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Umbau E10 (#288): der Kalender-Code je Tag im Monatskalender von „Dienst fällt aus“.
 * Die Funktion ist rein: Eingabe sind die Termine, die die App geladen hat, und die Typen -
 * gelesen wird nichts, der Code ist kein gespeichertes Feld.
 */
class TagesCodesTest {

    private val tag = LocalDate.of(2027, 1, 5)

    private fun typ(
        code: String,
        kategorie: ShiftKategorie = ShiftKategorie.DIENST,
        aktiv: Boolean = true
    ) = ShiftDefinition(
        id = code, name = code, keywords = listOf(code), alarmTime = LocalTime.of(5, 30), isEnabled = aktiv
    ).mitKategorie(kategorie)

    private fun termin(titel: String, beginn: LocalDateTime, ende: LocalDateTime = beginn.plusHours(8)) =
        CalendarEvent(id = "$titel-$beginn", title = titel, startTime = beginn, endTime = ende, calendarId = "dienstplan")

    private val typen = listOf(
        typ("F"),
        typ("IMCF"),
        typ("N"),
        typ("KR", ShiftKategorie.KRANK),
        typ("TB", ShiftKategorie.IGNORIEREN),
        typ("AUS", aktiv = false)
    )

    @Test
    fun `zwei Eintraege am selben Tag stehen mit Schraegstrich in der Reihenfolge des Beginns`() {
        // Bewusst in der FALSCHEN Reihenfolge angeliefert: sortiert wird nach Beginn, nicht nach Eingang.
        val spaet = termin("IMCF", tag.atTime(13, 0))
        val frueh = termin("F", tag.atTime(6, 0))
        assertEquals(mapOf(tag to "F/IMCF"), tagesCodes(listOf(spaet, frueh), typen))
    }

    @Test
    fun `ein Eintrag ueber Mitternacht zaehlt zum Tag seines Beginns`() {
        val nacht = termin("N", tag.atTime(21, 0), tag.plusDays(1).atTime(7, 0))
        val codes = tagesCodes(listOf(nacht), typen)
        assertEquals(mapOf(tag to "N"), codes)
        assertNull(codes[tag.plusDays(1)])
    }

    @Test
    fun `ein Eintrag, den nur ein Ignorieren-Typ trifft, erscheint nicht`() {
        assertEquals(emptyMap<LocalDate, String>(), tagesCodes(listOf(termin("TB", tag.atTime(9, 0))), typen))
    }

    @Test
    fun `Ignorieren verdraengt keinen echten Treffer - F TB bleibt ein Dienst`() {
        // Die Engine wertet „F TB“ als Schicht F (#167); der Code des Tages darf es nicht anders sehen.
        assertEquals(mapOf(tag to "F TB"), tagesCodes(listOf(termin("F TB", tag.atTime(6, 0))), typen))
    }

    @Test
    fun `ein Krank-Eintrag steht im Code, ein unerkannter und ein ausgeschalteter Typ nicht`() {
        val krank = termin("KR", tag.atTime(0, 0), tag.atTime(23, 59))
        val unbekannt = termin("XYZ", tag.atTime(8, 0))
        val ausgeschaltet = termin("AUS", tag.plusDays(1).atTime(8, 0))
        assertEquals(mapOf(tag to "KR"), tagesCodes(listOf(krank, unbekannt, ausgeschaltet), typen))
    }

    @Test
    fun `je Tag ein eigener Code und Tage ohne Eintrag fehlen`() {
        val codes = tagesCodes(
            listOf(termin("F", tag.atTime(6, 0)), termin("N", tag.plusDays(2).atTime(21, 0))),
            typen
        )
        assertEquals(mapOf(tag to "F", tag.plusDays(2) to "N"), codes)
        assertEquals(emptyMap<LocalDate, String>(), tagesCodes(emptyList(), typen))
        assertEquals(emptyMap<LocalDate, String>(), tagesCodes(listOf(termin("F", tag.atTime(6, 0))), emptyList()))
    }
}
