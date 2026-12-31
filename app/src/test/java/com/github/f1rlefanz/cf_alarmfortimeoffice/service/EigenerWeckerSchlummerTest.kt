package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #314: der Helfer, mit dem `EigeneWeckerUseCase` beim Loeschen und Ausschalten den schwebenden
 * Schlummer eines eigenen Weckers abbricht ([AlarmManagerService.cancelSnoozesWo]). Geprueft ist der
 * reine Teil - die Auswahl [AlarmManagerService.snoozesWo] und was [SchlummerAbbruch] dem Aufrufer
 * sagt. Lesen der SharedPreferences und der AlarmManager-Cancel sind Android-Raender; den ganzen Ablauf
 * mit Eintraegen, wie `armSnooze` sie schreibt, haelt `EigeneWeckerUseCaseTest` fest.
 */
class EigenerWeckerSchlummerTest {

    private val jetzt = 1_800_000_000_000L

    @Test
    fun `die Auswahl nimmt nur schwebende Eintraege, die der Aufrufer meint - jede Kennung einmal`() {
        val merker = setOf(
            AlarmManagerService.encodeSnoozeEntry(1, jetzt + 60_000L, "Spät (Manuell)", "", jetzt - 60_000L),
            AlarmManagerService.encodeSnoozeEntry(2, jetzt + 60_000L, "Spät", "", jetzt - 60_000L),
            // Schon gefeuert: sein Abbruch waere ein Leerlauf.
            AlarmManagerService.encodeSnoozeEntry(3, jetzt - 1L, "Spät (Manuell)", "", jetzt - 600_000L),
            // Dieselbe Kennung zweimal (Altbestand neben neuem Eintrag) - ein Abbruch genuegt.
            AlarmManagerService.encodeSnoozeEntry(1, jetzt + 120_000L, "Spät (Manuell)", "", jetzt - 60_000L),
            "kaputt"
        )

        assertEquals(listOf(1), AlarmManagerService.snoozesWo(merker, jetzt) { it.id == 1 || it.id == 3 })
        assertEquals(emptyList<Int>(), AlarmManagerService.snoozesWo(merker, jetzt) { false })
    }

    @Test
    fun `ein unlesbarer Merker oder ein abgelehnter Abbruch ist nicht vollstaendig`() {
        assertTrue("nichts gefunden ist kein Fehlschlag", SchlummerAbbruch.NICHTS.vollstaendig)
        assertTrue(SchlummerAbbruch(abgebrochen = 2, gescheitert = 0, merkerUnlesbar = false).vollstaendig)
        assertFalse(
            "sonst meldete das Loeschen still Erfolg fuer einen Wecker, der noch klingeln kann",
            SchlummerAbbruch(abgebrochen = 0, gescheitert = 0, merkerUnlesbar = true).vollstaendig
        )
        assertFalse(SchlummerAbbruch(abgebrochen = 1, gescheitert = 1, merkerUnlesbar = false).vollstaendig)
    }
}
