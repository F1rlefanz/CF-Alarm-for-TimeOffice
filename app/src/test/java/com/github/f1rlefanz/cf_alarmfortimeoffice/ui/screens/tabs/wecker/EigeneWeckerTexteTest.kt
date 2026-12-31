package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.schichtZeile
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerListe
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Das Blatt „Manueller Alarm“ mit „Ohne Schicht“ und die Liste der eigenen Wecker (Umbau Etappe 6,
 * #295, BILDSCHIRME B4e). Eine Compose-Oberflaeche laesst sich in diesem Modul nicht rendern; geprueft
 * werden die Saetze und Entscheidungen, die sie zeigt - und der Weg, auf dem das Blatt erfaehrt, ob das
 * Anlegen gelang.
 */
class EigeneWeckerTexteTest {

    private fun wecker(
        wochentage: Set<DayOfWeek> = setOf(DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY, DayOfWeek.MONDAY),
        datum: LocalDate? = null,
        name: String = EigenerWecker.STANDARD_NAME,
        weckzeit: LocalTime = LocalTime.of(6, 30)
    ) = EigenerWecker(
        id = "11111111-2222-3333-4444-555555555555",
        name = name,
        weckzeit = weckzeit,
        datum = datum,
        wochentage = if (datum != null) emptySet() else wochentage
    )

    private fun entwurf(einmalig: Boolean, tage: Set<DayOfWeek> = emptySet()) = OhneSchichtEntwurf(
        name = EigenerWecker.STANDARD_NAME,
        einmalig = einmalig,
        datum = LocalDate.of(2027, 1, 5),
        wochentage = tage,
        minuten = 6 * 60 + 30,
        stumm = false
    )

    // --- Das Blatt -----------------------------------------------------------------------------

    @Test
    fun `Alarm erstellen ist bei Wiederkehrend ohne Wochentag gesperrt, mit einem Tag und bei Einmalig nicht`() {
        assertFalse("wiederkehrend ohne Tag", entwurf(einmalig = false).vollstaendig)
        assertTrue("wiederkehrend mit einem Tag", entwurf(einmalig = false, tage = setOf(DayOfWeek.MONDAY)).vollstaendig)
        assertTrue("einmalig braucht keinen Tag", entwurf(einmalig = true).vollstaendig)
    }

    @Test
    fun `ein Tipp auf einen Wochentag schaltet genau diesen Tag um`() {
        val mo = entwurf(einmalig = false).mitTag(DayOfWeek.MONDAY)
        assertEquals(setOf(DayOfWeek.MONDAY), mo.wochentage)
        val moMi = mo.mitTag(DayOfWeek.WEDNESDAY)
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), moMi.wochentage)
        assertEquals(setOf(DayOfWeek.WEDNESDAY), moMi.mitTag(DayOfWeek.MONDAY).wochentage)
    }

    @Test
    fun `das Blatt nennt ohne Schicht Name, Einmalig, Wiederkehrend und Weckzeit im Wortlaut der Festlegung`() {
        assertEquals("Name:", EigeneWeckerTexte.NAME)
        assertEquals("Einmalig", EigeneWeckerTexte.EINMALIG)
        assertEquals("Wiederkehrend", EigeneWeckerTexte.WIEDERKEHREND)
        assertEquals("Weckzeit:", EigeneWeckerTexte.WECKZEIT)
        assertEquals("Datum:", EigeneWeckerTexte.DATUM)
        assertEquals("Alarm erstellen", EigeneWeckerTexte.ERSTELLEN)
        // Die Wochentage Mo bis So in dieser Reihenfolge - fest, nicht aus den Sprachdaten.
        assertEquals(
            listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"),
            EigeneWeckerTexte.WOCHENTAGE.map { it.second }
        )
        assertEquals(DayOfWeek.entries, EigeneWeckerTexte.WOCHENTAGE.map { it.first })
    }

    @Test
    fun `der Menuepunkt heisst Ohne Schicht, vor der Wahl steht weiter Schicht waehlen`() {
        assertEquals("Ohne Schicht – eigene Einstellungen", EigeneWeckerTexte.MENUE_OHNE_SCHICHT)
        assertEquals("Ohne Schicht – eigene Einstellungen ▾", EigeneWeckerTexte.menueKnopf(ohneSchicht = true, gewaehlt = null))
        assertEquals("Schicht wählen ▾", EigeneWeckerTexte.menueKnopf(ohneSchicht = false, gewaehlt = null))
    }

    @Test
    fun `der Entwurf wird zum Wecker, den der Speicher annimmt - einmalig mit Datum, wiederkehrend mit Tagen`() {
        val einmalig = entwurf(einmalig = true, tage = setOf(DayOfWeek.MONDAY)).alsWecker()
        assertEquals(LocalDate.of(2027, 1, 5), einmalig.datum)
        assertTrue("ein einmaliger Wecker traegt keine Wochentage", einmalig.wochentage.isEmpty())
        assertNull(EigeneWeckerFormat.mangel(einmalig))

        val wiederkehrend = entwurf(einmalig = false, tage = setOf(DayOfWeek.MONDAY)).alsWecker()
        assertNull(wiederkehrend.datum)
        assertEquals(setOf(DayOfWeek.MONDAY), wiederkehrend.wochentage)
        assertEquals(LocalTime.of(6, 30), wiederkehrend.weckzeit)
        assertNull(EigeneWeckerFormat.mangel(wiederkehrend))
    }

    @Test
    fun `der Entwurf ueberlebt das Speichern und Wiederherstellen unveraendert`() {
        val vorher = OhneSchichtEntwurf(
            name = "Sport", einmalig = false, datum = LocalDate.of(2027, 3, 1),
            wochentage = setOf(DayOfWeek.TUESDAY, DayOfWeek.SUNDAY), minuten = 5 * 60 + 15, stumm = true
        )
        assertEquals(vorher, OhneSchichtEntwurf.ausListe(vorher.alsListe()))
    }

    @Test
    fun `die Vorgabe waehlt heute, solange 06 30 bevorsteht, sonst morgen`() {
        val vormittag = LocalDateTime.of(2026, 12, 31, 5, 0)
        val nachmittag = LocalDateTime.of(2026, 12, 31, 14, 0)
        assertEquals(LocalDate.of(2026, 12, 31), OhneSchichtEntwurf.neu(vormittag).datum)
        assertEquals(LocalDate.of(2027, 1, 1), OhneSchichtEntwurf.neu(nachmittag).datum)
        assertEquals("Eigener Wecker", OhneSchichtEntwurf.neu(nachmittag).name)
        assertTrue(OhneSchichtEntwurf.neu(nachmittag).einmalig)
    }

    // --- Die Tage-Zeile und die Meldung --------------------------------------------------------

    @Test
    fun `die Tage-Zeile heisst Mo Mi Fr bzw einmalig Di 05 01 - in Wochenreihenfolge, nicht in Speicherreihenfolge`() {
        // Das Set ist absichtlich anders angeordnet: die Zeile sortiert Mo bis So.
        assertEquals("Mo, Mi, Fr", EigeneWeckerTexte.tageText(wecker()))
        assertEquals("einmalig Di 05.01.", EigeneWeckerTexte.tageText(wecker(datum = LocalDate.of(2027, 1, 5))))
        assertEquals("06:30 · Mo, Mi, Fr", EigeneWeckerTexte.zeitUndTage(wecker()))
    }

    @Test
    fun `nach dem Stellen steht Eigener Wecker gestellt mit Tagen und Weckzeit`() {
        assertEquals("Eigener Wecker gestellt: Mo, Mi, Fr 06:30", EigeneWeckerTexte.gestellt(wecker()))
        assertEquals(
            "Eigener Wecker gestellt: einmalig Di 05.01. 05:15",
            EigeneWeckerTexte.gestellt(wecker(datum = LocalDate.of(2027, 1, 5), weckzeit = LocalTime.of(5, 15)))
        )
    }

    @Test
    fun `ein eigener Wecker traegt von dir gestellt auch in der Karte Naechster Wecker`() {
        fun info(shiftId: String) = AlarmInfo(
            id = 1, shiftId = shiftId, shiftName = "Eigener Wecker$MANUELLER_ALARM_SUFFIX",
            triggerTime = 1_000_000L, formattedTime = "06:30", eventId = ""
        )
        val zone = ZoneId.of("Europe/Berlin")
        assertTrue(schichtZeile(info("eigen_x_20261015"), zone)!!.contains("von\u00A0dir\u00A0gestellt"))
        assertTrue(schichtZeile(info("manual_x_20261015"), zone)!!.contains("von\u00A0dir\u00A0gestellt"))
        assertFalse(schichtZeile(info("shift_x"), zone)!!.contains("von\u00A0dir\u00A0gestellt"))
    }

    // --- Die Liste: unlesbar ist nicht leer ----------------------------------------------------

    @Test
    fun `unlesbar zeigt den Satz, eine leere Liste und die Zustaende davor zeigen ihn nicht`() {
        val unlesbar = EigeneWeckerTexte.listenAnzeige(EigeneWeckerListe.Unlesbar("kaputt"))
        assertEquals("Eigene Wecker nicht lesbar – sie werden gerade nicht gestellt.", unlesbar.satz)
        assertTrue(unlesbar.zeilen.isEmpty())

        // Muster #305: unlesbar darf nie als leer erscheinen - umgekehrt darf leer keinen Satz tragen.
        val leer = EigeneWeckerTexte.listenAnzeige(EigeneWeckerListe.Geladen(emptyList()))
        assertNull(leer.satz)
        assertTrue(leer.zeilen.isEmpty())

        // Vor der ersten Entsperrung gibt es keinen solchen Satz, waehrend des Ladens auch nicht.
        assertNull(EigeneWeckerTexte.listenAnzeige(EigeneWeckerListe.VorDerEntsperrung).satz)
        assertNull(EigeneWeckerTexte.listenAnzeige(EigeneWeckerListe.Laedt).satz)
    }

    @Test
    fun `eine gelesene Liste zeigt ihre Wecker in der gespeicherten Reihenfolge ohne Satz`() {
        val a = wecker(name = "A")
        val b = wecker(name = "B")
        val anzeige = EigeneWeckerTexte.listenAnzeige(EigeneWeckerListe.Geladen(listOf(b, a)))
        assertNull(anzeige.satz)
        assertEquals(listOf("B", "A"), anzeige.zeilen.map { it.name })
        assertEquals("„A“ löschen?", EigeneWeckerTexte.loeschenFrage(a))
    }

    // --- Wie das Blatt erfaehrt, ob das Anlegen gelang -----------------------------------------

    @Test
    fun `ein abgewiesener Start meldet Abgewiesen und wartet nicht`() = runBlocking {
        val zustand = MutableStateFlow(EigeneWeckerUiState(vorgangLaeuft = true))
        val ausgang = anlegenUndWarte(zustand, wecker()) { false }
        assertEquals(AnlegeAusgang.Abgewiesen, ausgang)
    }

    @Test
    fun `solange der Vorgang laeuft, wartet das Blatt - ein Fehler am Ende bleibt ein Fehler`() = runBlocking {
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        val ausgang = withTimeout(5_000) {
            anlegenUndWarte(zustand, wecker()) { _ ->
                zustand.value = EigeneWeckerUiState(vorgangLaeuft = true)
                launch {
                    delay(50)
                    zustand.value = EigeneWeckerUiState(vorgangLaeuft = false, fehler = "Alles ist pausiert.")
                }
                true
            }
        }
        assertEquals(AnlegeAusgang.Fehler("Alles ist pausiert."), ausgang)
    }

    @Test
    fun `ohne Fehler am Ende heisst es gestellt - auch wenn der Vorgang schon vorbei ist`() = runBlocking {
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        val ausgang = withTimeout(5_000) {
            anlegenUndWarte(zustand, wecker()) { _ ->
                zustand.value = EigeneWeckerUiState(vorgangLaeuft = false)
                true
            }
        }
        assertEquals(AnlegeAusgang.Gestellt("Eigener Wecker gestellt: Mo, Mi, Fr 06:30"), ausgang)
    }

    @Test
    fun `ein Hinweis ersetzt gestellt - er sagt, dass der Wecker erst spaeter gestellt wird`() = runBlocking {
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        val ausgang = withTimeout(5_000) {
            anlegenUndWarte(zustand, wecker()) { _ ->
                zustand.value = EigeneWeckerUiState(hinweis = "Gestellt wird, sobald die Master-Pause endet.")
                true
            }
        }
        assertEquals(AnlegeAusgang.Gestellt("Gestellt wird, sobald die Master-Pause endet."), ausgang)
    }
}
