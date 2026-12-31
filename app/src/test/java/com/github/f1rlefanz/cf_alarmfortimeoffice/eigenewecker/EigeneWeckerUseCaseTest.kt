package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmSkipState
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * #292: eigene Wecker anlegen, aendern, ein- und ausschalten, loeschen - gegen den ECHTEN Abgleich
 * und den ECHTEN Store (nur Speicher, Alarm-Bestand und „AlarmManager“ sind nachgebaut). Ein
 * gemockter Abgleicher bewiese die Ruecknahmen nicht: sie haengen daran, was der Abgleich wirklich
 * stellt und raeumt.
 *
 * [Welt.scharf] ist der AlarmManager: Kennung -> Zeit, gesetzt von „stellen“, entfernt von einem
 * gelungenen „abbrechen“. [Welt.protokoll] haelt die Reihenfolge fest (cancel vor delete, Eintrag zuletzt).
 */
class EigeneWeckerUseCaseTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val montag: LocalDate = LocalDate.of(2035, 6, 1).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
    private val jetzt: Long = millis(montag.atStartOfDay())

    private fun millis(zeit: LocalDateTime): Long = zeit.atZone(zone).toInstant().toEpochMilli()

    private val idA = "11111111-2222-4333-8444-555555555555"
    private val idB = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    private val moMiFr = EigenerWecker(
        id = idA, name = "Training", weckzeit = LocalTime.of(6, 0),
        wochentage = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
    )

    private fun vorkommenVon(w: EigenerWecker, datum: LocalDate): AlarmInfo =
        EigeneWeckerAbgleich.alsAlarm(
            w,
            EigenesVorkommen(datum, millis(datum.atTime(w.weckzeit)), eigeneAlarmId(w.id, datum), eigeneShiftId(w.id, datum)),
            zone
        )

    /** Die drei Vorkommen von [w] in der 7-Tage-Vorausschau ab Montag 00:00. */
    private fun dreiVorkommen(w: EigenerWecker) =
        listOf(montag, montag.plusDays(2), montag.plusDays(4)).map { vorkommenVon(w, it) }

    // ------------------------------------------------------------------ Testdoubles

    private class SpeicherStore(private val protokoll: MutableList<String>) : DataStore<Preferences> {
        val zustand = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> get() = zustand
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val neu = transform(zustand.value)
            zustand.value = neu
            protokoll += "store"
            return neu
        }
    }

    /** Alarm-Bestand wie `AlarmRepository`: gesperrt liefert er STILL die Leere. */
    private class Bestand(private val protokoll: MutableList<String>, private val gesperrt: () -> Boolean) : IAlarmRepository {
        private val state = MutableStateFlow<List<AlarmInfo>>(emptyList())
        val alarme: List<AlarmInfo> get() = state.value
        override val activeAlarms: Flow<List<AlarmInfo>> = state
        override suspend fun isPersistenceBlocked(): Boolean = gesperrt()
        override suspend fun istLetzterSchreibvorgangGescheitert(): Boolean = false
        override suspend fun getAllAlarms(): Result<List<AlarmInfo>> =
            Result.success(if (gesperrt()) emptyList() else state.value)
        override suspend fun saveAlarm(alarmInfo: AlarmInfo): Result<Unit> {
            protokoll += "save:${alarmInfo.id}"
            state.value = state.value.filterNot { it.id == alarmInfo.id } + alarmInfo
            return Result.success(Unit)
        }
        override suspend fun deleteAlarm(alarmId: Int): Result<Unit> {
            protokoll += "delete:$alarmId"
            state.value = state.value.filterNot { it.id == alarmId }
            return Result.success(Unit)
        }
        override suspend fun deleteAllAlarms(): Result<Unit> {
            state.value = emptyList()
            return Result.success(Unit)
        }
    }

    private inner class Welt {
        var pausiert = false
        var automatik = true
        var entsperrt = true
        var gesperrt = false
        var stellenScheitert: (AlarmInfo) -> Boolean = { false }
        var abbruchScheitert: (Int) -> Boolean = { false }
        var gelesen = mutableListOf<String>()

        val protokoll = mutableListOf<String>()
        val scharf = mutableMapOf<Int, Long>()
        val speicher = SpeicherStore(protokoll)
        val store = EigeneWeckerStore(speicher) { gelesen += "liste"; entsperrt }
        val bestand = Bestand(protokoll) { gesperrt }
        private var zaehler = 0

        val abgleich = EigeneWeckerAbgleich(
            leseWecker = { store.lesen() },
            alarme = AlarmOperationen(
                bestandGesperrt = { gesperrt },
                bestand = { bestand.getAllAlarms() },
                speichern = { bestand.saveAlarm(it) },
                stellen = { a ->
                    protokoll += "arm:${a.id}"
                    if (stellenScheitert(a)) {
                        Result.failure(IllegalStateException("abgelehnt"))
                    } else {
                        scharf[a.id] = a.triggerTime
                        Result.success(Unit)
                    }
                },
                abbrechen = { id ->
                    protokoll += "cancel:$id"
                    if (abbruchScheitert(id)) {
                        Result.failure(IllegalStateException("abgelehnt"))
                    } else {
                        scharf.remove(id)
                        Result.success(Unit)
                    }
                },
                loeschen = { bestand.deleteAlarm(it) }
            ),
            pausiert = { pausiert },
            automatikAn = { automatik },
            vorausschauTage = { 7 },
            skipStatus = { AlarmSkipState() },
            jetzt = { jetzt },
            zone = { zone }
        )

        val useCase = EigeneWeckerUseCase(
            store = store,
            abgleicher = abgleich,
            alarmRepository = bestand,
            pausiert = { gelesen += "pause"; pausiert },
            automatikAn = { gelesen += "automatik"; automatik },
            vorausschauTage = { 7 },
            skipStatus = { AlarmSkipState() },
            neueId = { "00000000-0000-4000-8000-%012d".format(++zaehler) },
            jetzt = { jetzt },
            zone = { zone }
        )

        val ersteNeueId = "00000000-0000-4000-8000-000000000001"

        /** Legt [w] direkt an und stellt ihn - der Ausgangsstand vor dem Vorgang unter Test. */
        suspend fun mit(vararg w: EigenerWecker): Welt {
            w.forEach { store.hinzufuegen(it).getOrThrow() }
            abgleich.abgleichen("Ausgangsstand")
            protokoll.clear()
            gelesen.clear()
            return this
        }

        fun eigene(): List<AlarmInfo> = bestand.alarme.filter { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }
    }

    private suspend fun Welt.liste(): List<EigenerWecker> = store.lesen().getOrThrow()

    // ------------------------------------------------------------------ Anlegen

    @Test
    fun `Anlegen stellt die Vorkommen und speichert den Wecker mit neuer Kennung`() = runTest {
        val welt = Welt()

        val ergebnis = welt.useCase.anlegen(moMiFr.copy(id = "egal", name = "  "))

        assertEquals(VorgangsErgebnis.Erledigt(), ergebnis)
        val angelegt = welt.liste().single()
        assertEquals(welt.ersteNeueId, angelegt.id)
        assertEquals("leerer Name wird zur Vorgabe", EigenerWecker.STANDARD_NAME, angelegt.name)
        val erwartet = dreiVorkommen(angelegt)
        assertEquals(erwartet.toSet(), welt.eigene().toSet())
        assertEquals(erwartet.associate { it.id to it.triggerTime }, welt.scharf)
    }

    @Test
    fun `Anlegen waehrend der Master-Pause oder bei Automatik aus legt nichts an`() = runTest {
        for ((pause, automatik, meldung) in listOf(
            Triple(true, true, EigeneWeckerUseCase.MELDUNG_PAUSE),
            Triple(false, false, EigeneWeckerUseCase.MELDUNG_AUTOMATIK)
        )) {
            val welt = Welt().apply { pausiert = pause; this.automatik = automatik }

            val ergebnis = welt.useCase.anlegen(moMiFr)

            assertEquals(VorgangsErgebnis.Fehler(meldung), ergebnis)
            assertEquals(emptyList<EigenerWecker>(), welt.liste())
            assertTrue("nichts gespeichert, nichts gestellt: ${welt.protokoll}", welt.protokoll.isEmpty())
            assertTrue(welt.scharf.isEmpty())
        }
    }

    @Test
    fun `gescheitertes Stellen nimmt den neuen Wecker vollstaendig zurueck`() = runTest {
        val mittwoch = montag.plusDays(2)
        val welt = Welt().apply { stellenScheitert = { it.shiftId.endsWith(mittwoch.toString().replace("-", "")) } }

        val ergebnis = welt.useCase.anlegen(moMiFr)

        assertTrue("Fehler sichtbar: $ergebnis", ergebnis is VorgangsErgebnis.Fehler)
        assertTrue((ergebnis as VorgangsErgebnis.Fehler).meldung.contains("nicht angelegt"))
        assertEquals("kein Eintrag", emptyList<EigenerWecker>(), welt.liste())
        assertEquals("kein Vorkommen im Bestand", emptyList<AlarmInfo>(), welt.eigene())
        assertTrue("nichts scharf: ${welt.scharf}", welt.scharf.isEmpty())

        // Montag und Freitag waren gestellt: je erst abgebrochen, dann geloescht - und der Eintrag zuletzt.
        val neu = moMiFr.copy(id = welt.ersteNeueId)
        for (v in listOf(vorkommenVon(neu, montag), vorkommenVon(neu, montag.plusDays(4)))) {
            val abbruch = welt.protokoll.lastIndexOf("cancel:${v.id}")
            assertTrue("abgebrochen: ${welt.protokoll}", abbruch >= 0)
            assertTrue("erst cancel, dann delete: ${welt.protokoll}", abbruch < welt.protokoll.lastIndexOf("delete:${v.id}"))
        }
        assertTrue(
            "der Eintrag faellt nach den Vorkommen: ${welt.protokoll}",
            welt.protokoll.lastIndexOf("store") > welt.protokoll.indexOfLast { it.startsWith("delete:") }
        )
    }

    @Test
    fun `der Fehlschlag eines ANDEREN Weckers nimmt den neuen nicht zurueck`() = runTest {
        val anderer = moMiFr.copy(id = idB, name = "Anderer", weckzeit = LocalTime.of(9, 0))
        val welt = Welt().mit(anderer)
        welt.stellenScheitert = { it.shiftId.startsWith("${SHIFT_ID_PRAEFIX}${idB}_") }

        val ergebnis = welt.useCase.anlegen(moMiFr)

        assertEquals(VorgangsErgebnis.Erledigt(), ergebnis)
        assertEquals(listOf(idB, welt.ersteNeueId), welt.liste().map { it.id })
    }

    @Test
    fun `vor der Entsperrung wird zuerst die Liste gefragt und nichts geschrieben`() = runTest {
        val welt = Welt().apply { entsperrt = false; pausiert = true }

        val ergebnis = welt.useCase.anlegen(moMiFr)

        // Die Liste ZUERST: sonst haette der Pausen-Read (CE) das stille Leer festgehalten.
        assertEquals(VorgangsErgebnis.Fehler(EigeneWeckerUseCase.MELDUNG_NICHT_ENTSPERRT), ergebnis)
        assertEquals(listOf("liste"), welt.gelesen)
        assertTrue(welt.protokoll.isEmpty())
    }

    @Test
    fun `ein unlesbarer Bestand der Liste schreibt nichts`() = runTest {
        val welt = Welt().mit(moMiFr)
        welt.speicher.zustand.value = preferencesOf(EigeneWeckerStore.KEY to "[{kaputt")

        for (vorgang in listOf<suspend () -> VorgangsErgebnis>(
            { welt.useCase.anlegen(moMiFr) },
            { welt.useCase.aendern(moMiFr.copy(name = "Neu")) },
            { welt.useCase.aktivSetzen(idA, false) },
            { welt.useCase.loeschen(idA) }
        )) {
            assertTrue(vorgang() is VorgangsErgebnis.Fehler)
        }
        assertTrue("nichts geschrieben, nichts geraeumt: ${welt.protokoll}", welt.protokoll.isEmpty())
        assertEquals(dreiVorkommen(moMiFr).toSet(), welt.eigene().toSet())
    }

    @Test
    fun `Eingaben - wiederkehrend ohne Wochentag und einmalig in der Vergangenheit werden abgewiesen`() = runTest {
        val welt = Welt().mit(moMiFr.copy(id = idB, datum = null))

        val ohneTag = welt.useCase.anlegen(moMiFr.copy(wochentage = emptySet()))
        val vergangen = welt.useCase.anlegen(
            moMiFr.copy(wochentage = emptySet(), datum = montag.minusDays(1))
        )
        val aendernVergangen = welt.useCase.aendern(
            moMiFr.copy(id = idB, wochentage = emptySet(), datum = montag.minusDays(1))
        )

        assertEquals(VorgangsErgebnis.Fehler("Bitte wähle mindestens einen Wochentag."), ohneTag)
        assertTrue(vergangen is VorgangsErgebnis.Fehler && vergangen.meldung.contains("Vergangenheit"))
        assertTrue(aendernVergangen is VorgangsErgebnis.Fehler && aendernVergangen.meldung.contains("Vergangenheit"))
        assertEquals(listOf(idB), welt.liste().map { it.id })
        assertTrue(welt.protokoll.isEmpty())
    }

    // ------------------------------------------------------------------ Aendern, Ein/Aus

    @Test
    fun `Aendern mit scheiterndem Stellen stellt den vorigen Stand wieder her`() = runTest {
        val welt = Welt().mit(moMiFr)
        val mittwochSieben = millis(montag.plusDays(2).atTime(7, 0))
        welt.stellenScheitert = { it.triggerTime == mittwochSieben }

        val ergebnis = welt.useCase.aendern(moMiFr.copy(weckzeit = LocalTime.of(7, 0)))

        assertTrue("Fehler sichtbar: $ergebnis", ergebnis is VorgangsErgebnis.Fehler)
        assertTrue((ergebnis as VorgangsErgebnis.Fehler).meldung.contains("vorige Stand"))
        assertEquals("voriger Stand gespeichert", listOf(moMiFr), welt.liste())
        val vorher = dreiVorkommen(moMiFr)
        assertEquals("voriger Stand im Bestand", vorher.toSet(), welt.eigene().toSet())
        assertEquals("und wieder scharf - zur alten Zeit", vorher.associate { it.id to it.triggerTime }, welt.scharf)
    }

    @Test
    fun `scheitert auch das Stellen des vorigen Stands, behauptet die Meldung ihn nicht`() = runTest {
        val welt = Welt().mit(moMiFr)
        val mittwoch = montag.plusDays(2).toString().replace("-", "")
        // Mittwoch laesst sich gar nicht mehr stellen - weder neu noch alt.
        welt.stellenScheitert = { it.shiftId.endsWith(mittwoch) }

        val ergebnis = welt.useCase.aendern(moMiFr.copy(weckzeit = LocalTime.of(7, 0)))

        assertTrue(ergebnis is VorgangsErgebnis.Fehler)
        val meldung = (ergebnis as VorgangsErgebnis.Fehler).meldung
        assertTrue("kein „gilt wieder“: $meldung", !meldung.contains("gilt wieder"))
        assertTrue(meldung, meldung.contains("nicht bestätigen"))
        assertEquals("gespeichert ist der vorige Stand", listOf(moMiFr), welt.liste())
    }

    @Test
    fun `Aendern und Ein-Aus gleichen sofort ab`() = runTest {
        val welt = Welt().mit(moMiFr)

        assertEquals(VorgangsErgebnis.Erledigt(), welt.useCase.aendern(moMiFr.copy(weckzeit = LocalTime.of(7, 0), stumm = true)))
        val geaendert = moMiFr.copy(weckzeit = LocalTime.of(7, 0), stumm = true)
        assertEquals(dreiVorkommen(geaendert).toSet(), welt.eigene().toSet())

        assertEquals(VorgangsErgebnis.Erledigt(), welt.useCase.aktivSetzen(idA, false))
        assertEquals(emptyList<AlarmInfo>(), welt.eigene())
        assertTrue(welt.scharf.isEmpty())
        assertEquals(false, welt.liste().single().aktiv)

        assertEquals(VorgangsErgebnis.Erledigt(), welt.useCase.aktivSetzen(idA, true))
        assertEquals(dreiVorkommen(geaendert).associate { it.id to it.triggerTime }, welt.scharf)
    }

    @Test
    fun `Aendern waehrend der Master-Pause speichert und sagt, wann gestellt wird`() = runTest {
        val welt = Welt().mit(moMiFr)
        welt.pausiert = true

        val ergebnis = welt.useCase.aendern(moMiFr.copy(name = "Lauf"))

        assertEquals(VorgangsErgebnis.Erledigt(hinweis = EigeneWeckerUseCase.HINWEIS_PAUSE), ergebnis)
        assertEquals("Lauf", welt.liste().single().name)
    }

    @Test
    fun `Ausschalten mit scheiterndem Abbruch laesst den Wecker an`() = runTest {
        val welt = Welt().mit(moMiFr)
        val fr = vorkommenVon(moMiFr, montag.plusDays(4))
        welt.abbruchScheitert = { it == fr.id }

        val ergebnis = welt.useCase.aktivSetzen(idA, false)

        assertTrue(ergebnis is VorgangsErgebnis.Fehler)
        assertEquals(listOf(moMiFr), welt.liste())
        assertEquals(dreiVorkommen(moMiFr).associate { it.id to it.triggerTime }, welt.scharf)
    }

    // ------------------------------------------------------------------ Loeschen

    @Test
    fun `Loeschen bricht jedes Vorkommen ab, loescht es und entfernt danach den Eintrag`() = runTest {
        val welt = Welt().mit(moMiFr)

        assertEquals(VorgangsErgebnis.Erledigt(), welt.useCase.loeschen(idA))

        assertEquals(emptyList<EigenerWecker>(), welt.liste())
        assertEquals(emptyList<AlarmInfo>(), welt.eigene())
        assertTrue(welt.scharf.isEmpty())
        for (v in dreiVorkommen(moMiFr)) {
            assertTrue(welt.protokoll.indexOf("cancel:${v.id}") in 0 until welt.protokoll.indexOf("delete:${v.id}"))
        }
        assertEquals("store", welt.protokoll.last())
    }

    @Test
    fun `Loeschen mit scheiterndem Abbruch laesst Wecker und Eintrag stehen`() = runTest {
        val welt = Welt().mit(moMiFr)
        val fr = vorkommenVon(moMiFr, montag.plusDays(4))
        welt.abbruchScheitert = { it == fr.id }

        val ergebnis = welt.useCase.loeschen(idA)

        assertTrue("Fehler sichtbar: $ergebnis", ergebnis is VorgangsErgebnis.Fehler)
        assertTrue((ergebnis as VorgangsErgebnis.Fehler).meldung.contains("bleibt bestehen"))
        assertEquals("Eintrag unveraendert, auch eingeschaltet", listOf(moMiFr), welt.liste())
        val alle = dreiVorkommen(moMiFr)
        assertEquals("alle Vorkommen im Bestand", alle.toSet(), welt.eigene().toSet())
        // Auch Montag und Mittwoch, die VOR dem scheiternden Freitag schon geraeumt waren.
        assertEquals("und alle wieder scharf", alle.associate { it.id to it.triggerTime }, welt.scharf)
    }

    @Test
    fun `Loeschen bei gesperrtem Alarm-Bestand entfernt den Eintrag nicht`() = runTest {
        val welt = Welt().mit(moMiFr)
        welt.gesperrt = true

        val ergebnis = welt.useCase.loeschen(idA)

        // Aus der stillen Leere „nichts uebrig“ zu lesen, liesse drei scharfe Wecker ohne Eintrag zurueck.
        assertTrue(ergebnis is VorgangsErgebnis.Fehler)
        assertEquals(listOf(moMiFr), welt.liste())
        assertEquals(dreiVorkommen(moMiFr).associate { it.id to it.triggerTime }, welt.scharf)
    }

    // ------------------------------------------------------------------ Pruefung am Bestand

    @Test
    fun `vorkommenMaengel - ueberspringen, Vorausschau-Rand und Fremdes zaehlen nicht`() {
        val alle = dreiVorkommen(moMiFr)
        val fensterEnde = jetzt + 7L * 24 * 3600 * 1000
        val skipFr = AlarmSkipState(isNextAlarmSkipped = true, skippedAlarmId = alle[2].id, skippedAlarmTriggerTime = alle[2].triggerTime)
        val fremd = alle[0].copy(id = 42, shiftId = "eigen_${idB}_20350604")
        // Hinter einer verkleinerten Vorausschau: naechster Montag steht zu Recht.
        val naechsterMo = vorkommenVon(moMiFr, montag.plusDays(7))

        assertEquals(
            emptyList<String>(),
            vorkommenMaengel(moMiFr, listOf(alle[0], alle[1], fremd, naechsterMo), skipFr, jetzt, fensterEnde, zone)
        )
        assertEquals(1, vorkommenMaengel(moMiFr, listOf(alle[0], alle[1]), AlarmSkipState(), jetzt, fensterEnde, zone).size)
        assertEquals(
            "ausgeschaltet: jedes Vorkommen ist uebrig",
            3,
            vorkommenMaengel(moMiFr.copy(aktiv = false), alle, null, jetzt, fensterEnde, zone).size
        )
        assertEquals(
            "alter Stand nach gescheitertem Ueberschreiben",
            1,
            vorkommenMaengel(moMiFr, listOf(alle[0].copy(isSilent = true), alle[1], alle[2]), null, jetzt, fensterEnde, zone).size
        )
    }
}
