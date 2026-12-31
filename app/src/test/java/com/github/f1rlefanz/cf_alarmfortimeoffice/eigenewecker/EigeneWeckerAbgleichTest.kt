package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeFeedNeueinlesenStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeKalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeSyncHorizonStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KrankmeldungNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.ShiftChangeNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.auth.manager.OAuth2TokenManager
import com.github.f1rlefanz.cf_alarmfortimeoffice.auth.manager.TokenException
import com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.PendingDeselectionCleanupStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.data.CalendarSelectionRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.keineFreienTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmSkipState
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.AlarmSkipRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmMaintenanceService
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmManagerService
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.WartungNetzNachholer
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.WartungStoerungPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftRecognitionEngine
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.AlarmSkipResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.SkipProcessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * #291: der EINE Abgleich der eigenen Wecker - stellen, raeumen, Gates, Skip, Verstrichenes,
 * Ruecknahme, Wettlauf mit der Pause; dazu die Anlaesse `syncAlarms()` (echt, mit echtem
 * Abgleich ueber den Hilt-Konstruktor - ein Rueckgriff auf den Sync-Mutex verklemmte dort) und
 * die 6h-Wartung beim Token-Fehler.
 */
class EigeneWeckerAbgleichTest {

    // ------------------------------------------------------------------ Testdoubles

    /** Bestand mit Protokoll - fuer „erst abbrechen, dann loeschen“ und „nichts angefasst“. */
    private class Bestand(initial: List<AlarmInfo> = emptyList()) : IAlarmRepository {
        val protokoll = mutableListOf<String>()
        private val state = MutableStateFlow(initial)
        val alarme: List<AlarmInfo> get() = state.value
        override val activeAlarms: Flow<List<AlarmInfo>> = state
        override suspend fun isPersistenceBlocked(): Boolean = false
        override suspend fun istLetzterSchreibvorgangGescheitert(): Boolean = false
        override suspend fun getAllAlarms(): Result<List<AlarmInfo>> = Result.success(state.value)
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
            protokoll += "deleteAll"
            state.value = emptyList()
            return Result.success(Unit)
        }
    }

    private val zone = ZoneId.of("Europe/Berlin")
    private val montag: LocalDate = LocalDate.of(2035, 6, 1).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
    private val jetzt: Long = millis(montag.atStartOfDay())

    private fun millis(zeit: LocalDateTime): Long = zeit.atZone(zone).toInstant().toEpochMilli()

    private val moMiFr = EigenerWecker(
        id = "w-mo-mi-fr", name = "Training", weckzeit = LocalTime.of(6, 0),
        wochentage = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
    )

    private fun vorkommenVon(w: EigenerWecker, datum: LocalDate): AlarmInfo =
        EigeneWeckerAbgleich.alsAlarm(
            w,
            EigenesVorkommen(datum, millis(datum.atTime(w.weckzeit)), eigeneAlarmId(w.id, datum), eigeneShiftId(w.id, datum)),
            zone
        )

    private class Lauf(
        val bestand: Bestand,
        val abgleich: EigeneWeckerAbgleich,
        val gelesenNachListe: MutableList<String>
    )

    /**
     * Baut den Abgleich ueber den internen Konstruktor. [stellenScheitert]: diese Kennungen weist
     * „stellen“ ab; [abbruchScheitert]: diese weist „abbrechen“ ab.
     */
    private fun lauf(
        liste: Result<List<EigenerWecker>> = Result.success(listOf(moMiFr)),
        bestand: Bestand = Bestand(),
        pausiert: () -> Boolean = { false },
        automatik: () -> Boolean = { true },
        skip: AlarmSkipState? = AlarmSkipState(),
        tage: Int = 7,
        stellenScheitert: Set<Int> = emptySet(),
        abbruchScheitert: Set<Int> = emptySet()
    ): Lauf {
        val gelesen = mutableListOf<String>()
        val abgleich = EigeneWeckerAbgleich(
            leseWecker = { gelesen += "liste"; liste },
            alarme = AlarmOperationen(
                bestandGesperrt = { false },
                bestand = { bestand.getAllAlarms() },
                speichern = { bestand.saveAlarm(it) },
                stellen = { a ->
                    bestand.protokoll += "arm:${a.id}"
                    if (a.id in stellenScheitert) Result.failure(IllegalStateException("abgelehnt")) else Result.success(Unit)
                },
                abbrechen = { id ->
                    bestand.protokoll += "cancel:$id"
                    if (id in abbruchScheitert) Result.failure(IllegalStateException("abgelehnt")) else Result.success(Unit)
                },
                loeschen = { bestand.deleteAlarm(it) }
            ),
            pausiert = { gelesen += "pause"; pausiert() },
            automatikAn = { automatik() },
            vorausschauTage = { tage },
            skipStatus = { skip },
            jetzt = { jetzt },
            zone = { zone }
        )
        return Lauf(bestand, abgleich, gelesen)
    }

    private val mo get() = vorkommenVon(moMiFr, montag)
    private val mi get() = vorkommenVon(moMiFr, montag.plusDays(2))
    private val fr get() = vorkommenVon(moMiFr, montag.plusDays(4))

    // ------------------------------------------------------------------ Stellen

    @Test
    fun `Mo-Mi-Fr stellt die Vorkommen der Vorausschau als Wecker ohne Termin`() = runTest {
        val l = lauf()

        val ergebnis = l.abgleich.abgleichen("Test")

        assertEquals(AbgleichErgebnis.Abgeglichen(gestellt = 3, geraeumt = 0, uebersprungen = emptyList()), ergebnis)
        assertEquals(listOf(mo, mi, fr), l.bestand.alarme.sortedBy { it.triggerTime })
        assertEquals(
            listOf("save:${mo.id}", "arm:${mo.id}", "save:${mi.id}", "arm:${mi.id}", "save:${fr.id}", "arm:${fr.id}"),
            l.bestand.protokoll
        )
        // Die Form, an der alle Raeumzweige ihn schonen und die Freigabe ihn ausnimmt.
        l.bestand.alarme.forEach {
            assertEquals("", it.eventId)
            assertTrue(it.shiftId.startsWith(SHIFT_ID_PRAEFIX))
            assertEquals("Training$MANUELLER_ALARM_SUFFIX", it.shiftName)
            assertEquals(0L, it.shiftStartTime)
            assertEquals(0L, it.shiftEndTime)
        }
        // Der naechste Montag 06:00 liegt hinter sieben Tagen Vorausschau.
        assertFalse(l.bestand.alarme.any { it.id == eigeneAlarmId(moMiFr.id, montag.plusDays(7)) })
    }

    @Test
    fun `ein geaendertes Vorkommen wird ueberschrieben, nicht geraeumt - stumm wird uebernommen`() = runTest {
        val alt = mo.copy(triggerTime = mo.triggerTime + 3_600_000L)
        val l = lauf(
            liste = Result.success(listOf(moMiFr.copy(stumm = true))),
            bestand = Bestand(listOf(alt))
        )

        l.abgleich.abgleichen("Test")

        assertFalse("nichts geraeumt: ${l.bestand.protokoll}", l.bestand.protokoll.any { it.startsWith("cancel") })
        val neu = l.bestand.alarme.single { it.id == mo.id }
        assertEquals(mo.triggerTime, neu.triggerTime)
        assertTrue(neu.isSilent)
    }

    // ------------------------------------------------------------------ Raeumen

    @Test
    fun `ein geaendertes Vorkommen hinter einer verkleinerten Vorausschau wird ueberschrieben, nicht stehen gelassen`() = runTest {
        // Gestellt bei grosser Vorausschau (Montag in zwei Wochen, 06:00 laut), jetzt 7 Tage - und
        // der Wecker ist auf 05:00 und stumm geaendert. Gleiche Kennung (Datum + Wecker-id).
        val alt = vorkommenVon(moMiFr, montag.plusDays(14))
        val geaendert = moMiFr.copy(weckzeit = LocalTime.of(5, 0), stumm = true)
        val l = lauf(liste = Result.success(listOf(geaendert)), bestand = Bestand(listOf(alt)), tage = 7)

        l.abgleich.abgleichen("Test")

        val erwartet = vorkommenVon(geaendert, montag.plusDays(14))
        assertEquals(alt.id, erwartet.id)
        assertEquals("der alte Stand ist ersetzt", erwartet, l.bestand.alarme.single { it.id == alt.id })
        assertTrue("und neu armiert: ${l.bestand.protokoll}", "arm:${alt.id}" in l.bestand.protokoll)
        // Was hinter der Vorausschau NICHT im Bestand steht, wird weiterhin nicht gestellt (Mi/Fr der zweiten Woche).
        val zweiteWoche = listOf(montag.plusDays(9), montag.plusDays(11)).map { vorkommenVon(geaendert, it).id }
        assertTrue(l.bestand.alarme.none { it.id in zweiteWoche })
    }

    @Test
    fun `Loeschen raeumt jedes kuenftige Vorkommen - erst cancel, dann delete`() = runTest {
        val l = lauf(liste = Result.success(emptyList()), bestand = Bestand(listOf(mo, mi, fr)))

        val ergebnis = l.abgleich.abgleichen("Test")

        assertEquals(AbgleichErgebnis.Abgeglichen(0, 3, emptyList()), ergebnis)
        assertTrue(l.bestand.alarme.isEmpty())
        for (a in listOf(mo, mi, fr)) {
            val cancel = l.bestand.protokoll.indexOf("cancel:${a.id}")
            val delete = l.bestand.protokoll.indexOf("delete:${a.id}")
            assertTrue("erst cancel, dann delete: ${l.bestand.protokoll}", cancel in 0 until delete)
        }
    }

    @Test
    fun `scheitert cancel, bleibt der Eintrag`() = runTest {
        val l = lauf(liste = Result.success(emptyList()), bestand = Bestand(listOf(mi)), abbruchScheitert = setOf(mi.id))

        val ergebnis = l.abgleich.abgleichen("Test") as AbgleichErgebnis.Abgeglichen

        assertEquals(0, ergebnis.geraeumt)
        assertEquals(listOf(mi), l.bestand.alarme)
        assertFalse(l.bestand.protokoll.contains("delete:${mi.id}"))
    }

    @Test
    fun `inaktiv und ein anderer Wochentag raeumen genau die Vorkommen, die nicht mehr dazugehoeren`() = runTest {
        // Mittwoch faellt weg (nur noch Mo/Fr); ein zweiter, inaktiver Wecker verliert alles.
        val inaktiv = EigenerWecker(id = "w-aus", name = "Aus", weckzeit = LocalTime.of(7, 0), datum = montag.plusDays(1), aktiv = false)
        val inaktivAlt = vorkommenVon(inaktiv.copy(aktiv = true), montag.plusDays(1))
        val l = lauf(
            liste = Result.success(listOf(moMiFr.copy(wochentage = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)), inaktiv)),
            bestand = Bestand(listOf(mo, mi, fr, inaktivAlt))
        )

        l.abgleich.abgleichen("Test")

        assertEquals(setOf(mo.id, fr.id), l.bestand.alarme.map { it.id }.toSet())
        assertTrue(l.bestand.protokoll.contains("cancel:${mi.id}"))
        assertTrue(l.bestand.protokoll.contains("cancel:${inaktivAlt.id}"))
    }

    @Test
    fun `ein gerade klingelndes Vorkommen wird nicht gecancelt`() = runTest {
        // Weckzeit erreicht (genau jetzt) und eben verstrichen (schlummert): beide gehoeren dem
        // Aufraeumen verstrichener Wecker, auch wenn ihr Wecker inzwischen geloescht ist.
        val klingelt = mo.copy(id = 4711, triggerTime = jetzt)
        val schlummert = mo.copy(id = 4712, triggerTime = jetzt - 5 * 60_000L)
        val l = lauf(liste = Result.success(emptyList()), bestand = Bestand(listOf(klingelt, schlummert)))

        l.abgleich.abgleichen("Test")

        assertEquals(emptyList<String>(), l.bestand.protokoll)
        assertEquals(listOf(klingelt, schlummert), l.bestand.alarme)
    }

    @Test
    fun `fremde Wecker ohne eigen_-Kennung fasst der Abgleich nie an`() = runTest {
        val manuell = AlarmInfo(id = 1, shiftId = "manual_x", shiftName = "F$MANUELLER_ALARM_SUFFIX",
            triggerTime = jetzt + 3_600_000L, formattedTime = "")
        val kalender = AlarmInfo(id = 2, shiftId = "early", shiftName = "Frueh", triggerTime = jetzt + 7_200_000L,
            formattedTime = "", eventId = "evt")
        val l = lauf(liste = Result.success(emptyList()), bestand = Bestand(listOf(manuell, kalender)))

        l.abgleich.abgleichen("Test")

        assertEquals(emptyList<String>(), l.bestand.protokoll)
    }

    // ------------------------------------------------------------------ Gates

    @Test
    fun `Master-Pause, Automatik aus, vor der Entsperrung und Lesefehler stellen nichts und raeumen nichts`() = runTest {
        // Je Lage: ein zu stellender Wecker UND ein zu raeumendes Vorkommen - nichts davon geschieht.
        val veraltet = vorkommenVon(moMiFr.copy(id = "geloescht"), montag.plusDays(1))
        val lagen = mapOf(
            "Master-Pause" to lauf(bestand = Bestand(listOf(veraltet)), pausiert = { true }),
            "Automatik aus" to lauf(bestand = Bestand(listOf(veraltet)), automatik = { false }),
            "vor der Entsperrung" to lauf(liste = Result.failure(EigeneWeckerNichtEntsperrt()), bestand = Bestand(listOf(veraltet))),
            "Lesefehler" to lauf(liste = Result.failure(EigeneWeckerUnlesbar("kaputt")), bestand = Bestand(listOf(veraltet))),
            "Konfiguration unlesbar" to lauf(bestand = Bestand(listOf(veraltet)), automatik = { throw IOException("weg") })
        )
        for ((lage, l) in lagen) {
            val ergebnis = l.abgleich.abgleichen("Test")
            assertTrue("$lage: $ergebnis", ergebnis is AbgleichErgebnis.Ausgesetzt)
            assertEquals("$lage: nichts angefasst", emptyList<String>(), l.bestand.protokoll)
            assertEquals("$lage: Bestand unveraendert", listOf(veraltet), l.bestand.alarme)
        }
        // Vor der Entsperrung liest der Abgleich NICHTS weiter (kein CE-Read der Pause danach).
        assertEquals(listOf("liste"), lagen.getValue("vor der Entsperrung").gelesenNachListe)
        assertTrue((lagen.getValue("Lesefehler").abgleich.abgleichen("Test") as AbgleichErgebnis.Ausgesetzt).warnen)
    }

    @Test
    fun `ein uebersprungenes Vorkommen kommt nicht wieder`() = runTest {
        // „Nicht wecken“ hat den Mittwoch abgeschaltet und geloescht (AlarmSkipUseCase).
        val l = lauf(skip = AlarmSkipState(isNextAlarmSkipped = true, skippedAlarmId = mi.id, skippedAlarmTriggerTime = mi.triggerTime))

        val ergebnis = l.abgleich.abgleichen("Test") as AbgleichErgebnis.Abgeglichen

        assertEquals(setOf(mo.id, fr.id), l.bestand.alarme.map { it.id }.toSet())
        assertFalse(l.bestand.protokoll.any { it.endsWith(":${mi.id}") })
        assertEquals(1, ergebnis.uebersprungen.size)
    }

    @Test
    fun `scheitert das Armieren, bleibt nichts Scharfes und kein Eintrag`() = runTest {
        val l = lauf(stellenScheitert = setOf(mi.id))

        l.abgleich.abgleichen("Test")

        assertEquals(setOf(mo.id, fr.id), l.bestand.alarme.map { it.id }.toSet())
        val arm = l.bestand.protokoll.indexOf("arm:${mi.id}")
        val cancel = l.bestand.protokoll.indexOf("cancel:${mi.id}")
        val delete = l.bestand.protokoll.indexOf("delete:${mi.id}")
        assertTrue("Ruecknahme erst cancel, dann delete: ${l.bestand.protokoll}", arm in 0 until cancel && cancel < delete)
    }

    @Test
    fun `wird waehrend des Abgleichs pausiert, nimmt er das Gestellte zurueck`() = runTest {
        var lesungen = 0
        val l = lauf(pausiert = { lesungen++ > 0 })

        val ergebnis = l.abgleich.abgleichen("Test")

        assertTrue(ergebnis is AbgleichErgebnis.Ausgesetzt)
        assertTrue("alles zurueckgenommen: ${l.bestand.alarme}", l.bestand.alarme.isEmpty())
    }

    // ------------------------------------------------------------------ Anlass syncAlarms()

    private class FakeShiftConfigRepository(private val config: ShiftConfig) : IShiftConfigRepository {
        override val shiftConfig: Flow<ShiftConfig> = flowOf(config)
        override suspend fun saveShiftConfig(config: ShiftConfig): Result<Unit> = Result.success(Unit)
        override suspend fun getCurrentShiftConfig(): Result<ShiftConfig> = Result.success(config)
    }

    private class KeinSkip : IAlarmSkipUseCase {
        override suspend fun skipNextAlarm(): Result<AlarmSkipResult> = Result.failure(UnsupportedOperationException())
        override suspend fun cancelSkip(): Result<Unit> = Result.success(Unit)
        override suspend fun checkAndProcessSkip(alarmId: Int): Result<SkipProcessResult> =
            Result.success(SkipProcessResult.ALARM_EXECUTED)
        override suspend fun getSkipStatus(): Result<AlarmSkipState> = Result.success(AlarmSkipState())
        override suspend fun clearExpiredSkip(): Result<Boolean> = Result.success(false)
        override val skipStatusFlow: Flow<AlarmSkipState> = flowOf(AlarmSkipState())
    }

    private class SpeicherDataStore : DataStore<Preferences> {
        /** `true`: jedes Schreiben scheitert (fuer „Doch wecken“, wenn das Raeumen misslingt). */
        var schreibenScheitert = false
        private val flow = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = flow
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (schreibenScheitert) throw IOException("Schreiben abgelehnt")
            return transform(flow.value).also { flow.value = it }
        }
    }

    private fun manager(protokoll: MutableList<String>): AlarmManagerService {
        val m = mock<AlarmManagerService>()
        val ok = AlarmManagerService.AlarmStatus(systemAlarmSet = true, canScheduleExactAlarms = true, alarmStatusMessage = null)
        whenever(m.setAlarmFromShiftMatch(any(), any(), any())).thenAnswer { protokoll += "arm:${it.arguments[2]}"; ok }
        whenever(m.cancelSystemAlarm(any())).thenAnswer { protokoll += "cancel:${it.arguments[0]}"; ok }
        return m
    }

    @Test
    fun `syncAlarms gleicht ab und schont die Vorkommen - leere Liste, keine passende Schicht, Events-Lauf`() = runTest {
        val frueh = ShiftDefinition(id = "early", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))
        val config = ShiftConfig(autoAlarmEnabled = true, definitions = listOf(frueh))
        val taeglich = EigenerWecker(id = EigenerWecker.neueId(), name = "Eigen", weckzeit = LocalTime.of(6, 15),
            wochentage = DayOfWeek.entries.toSet())
        val store = EigeneWeckerStore(SpeicherDataStore()) { true }
        store.hinzufuegen(taeglich).getOrThrow()

        // Ein Vorkommen eines inzwischen geloeschten Weckers, kuenftig - muss geraeumt werden,
        // und zwar OHNE den Sync-Mutex (sonst haengt dieser Test bis zum Timeout).
        val morgen = LocalDate.now().plusDays(2)
        val veraltet = EigeneWeckerAbgleich.alsAlarm(
            taeglich.copy(id = "geloescht"),
            EigenesVorkommen(morgen, morgen.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                eigeneAlarmId("geloescht", morgen), eigeneShiftId("geloescht", morgen)),
            ZoneId.systemDefault()
        )
        val bestand = Bestand(listOf(veraltet))
        val pause = mock<MasterPausePrefs>().also { whenever(it.pausedNow()).thenReturn(false) }
        val vorausschau = FakeKalenderVorausschauPrefs(28)
        lateinit var useCase: AlarmUseCase
        val abgleich = EigeneWeckerAbgleich(store, bestand, dagger.Lazy<IAlarmUseCase> { useCase }, KeinSkip(),
            pause, FakeShiftConfigRepository(config), vorausschau)
        useCase = AlarmUseCase(
            bestand, manager(bestand.protokoll), FakeShiftConfigRepository(config),
            ShiftRecognitionEngine(FakeShiftConfigRepository(config)), KeinSkip(), mock<ShiftChangeNotifier>(), pause,
            ShiftSpanStore(SpeicherDataStore()), FakeSyncHorizonStore(), FakeFeedNeueinlesenStore(), keineFreienTage(),
            vorausschau, dagger.Lazy { mock<ZeitkettenArmierer>() }, mock<KrankmeldungNotifier>(),
            eigeneWeckerAbgleich = abgleich
        )
        val tag = LocalDate.now().plusDays(3)
        val laeufe = mapOf(
            "leere Liste" to emptyList(),
            "keine passende Schicht" to listOf(CalendarEvent(id = "x", title = "XYZ", startTime = tag.atTime(6, 0), endTime = tag.atTime(14, 0), calendarId = "k")),
            "Events-Lauf" to listOf(CalendarEvent(id = "f", title = "F", startTime = tag.atTime(6, 0), endTime = tag.atTime(14, 0), calendarId = "k"))
        )

        for ((lauf, events) in laeufe) {
            // Echte Zeit: in virtueller Zeit liefe die Grenze sofort ab, waehrend der Sync auf Dispatchers.IO wartet.
            withContext(Dispatchers.Default) { withTimeout(10_000) { useCase.syncAlarms(events, config, null).getOrThrow() } }

            val eigene = bestand.alarme.filter { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }
            assertTrue("$lauf: 27 bis 28 Vorkommen gestellt und geschont, war ${eigene.size}", eigene.size in 27..28)
            assertTrue("$lauf: alle gehoeren zum taeglichen Wecker", eigene.all { it.shiftId.startsWith("$SHIFT_ID_PRAEFIX${taeglich.id}_") })
            eigene.forEach { assertTrue("$lauf: ${it.id} armiert", bestand.protokoll.contains("arm:${it.id}")) }
        }
        val cancel = bestand.protokoll.indexOf("cancel:${veraltet.id}")
        val delete = bestand.protokoll.indexOf("delete:${veraltet.id}")
        assertTrue("veraltet: erst cancel, dann delete: ${bestand.protokoll}", cancel in 0 until delete)
        assertTrue("der Events-Lauf hat auch den Kalender-Wecker gestellt", bestand.alarme.any { it.eventId == "f" })
    }

    // ------------------------------------------------------------------ Ablauf: Skip, „Doch wecken“, erster Lauf

    /**
     * Die ECHTE Kette: Skip-Repository auf einem Speicher-Store, `AlarmSkipUseCase`, `AlarmUseCase`
     * und der Abgleich ueber seinen `@Inject`-Konstruktor - kein `KeinSkip`, denn dessen Fassung
     * von `setNextAlarmSkipped` verschluckt das Merkmal „ohne Termin“ (#309). [abgleichAufrufe]
     * zaehlt, wie oft `cancelSkip()` den Abgleich ruft.
     */
    private class Kette(
        val bestand: Bestand,
        val skipStore: SpeicherDataStore,
        val skipRepo: AlarmSkipRepository,
        val skip: AlarmSkipUseCase,
        val abgleich: EigeneWeckerAbgleich,
        val alarm: AlarmUseCase,
        val notifier: ShiftChangeNotifier,
        val abgleichAufrufe: MutableList<String>
    )

    private val fruehUmHalbSechs = ShiftDefinition(id = "early", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))
    private val fruehConfig = ShiftConfig(autoAlarmEnabled = true, definitions = listOf(fruehUmHalbSechs))

    /** In drei Tagen - und der eigene Wecker NUR an diesem Wochentag, damit sein Vorkommen der frueheste Wecker ist. */
    private val schichtTag: LocalDate = LocalDate.now().plusDays(3)
    private val eigenAmSchichtTag = EigenerWecker(id = EigenerWecker.neueId(), name = "Eigen", weckzeit = LocalTime.of(5, 30),
        wochentage = setOf(schichtTag.dayOfWeek))
    private val fruehDienst = CalendarEvent(id = "f", title = "F", startTime = schichtTag.atTime(6, 0),
        endTime = schichtTag.atTime(14, 0), calendarId = "k")

    private suspend fun kette(wecker: List<EigenerWecker>, bestand: Bestand = Bestand()): Kette {
        val store = EigeneWeckerStore(SpeicherDataStore()) { true }
        wecker.forEach { store.hinzufuegen(it).getOrThrow() }
        val skipStore = SpeicherDataStore()
        val skipRepo = AlarmSkipRepository(skipStore)
        val manager = manager(bestand.protokoll)
        val pause = mock<MasterPausePrefs>().also { whenever(it.pausedNow()).thenReturn(false) }
        // 7 Tage: genau EIN Vorkommen (am Schichttag), die naechste Woche liegt dahinter.
        val vorausschau = FakeKalenderVorausschauPrefs(7)
        val notifier = mock<ShiftChangeNotifier>()
        val aufrufe = mutableListOf<String>()
        lateinit var abgleich: EigeneWeckerAbgleich
        lateinit var useCase: AlarmUseCase
        val skip = AlarmSkipUseCase(skipRepo, bestand, manager,
            dagger.Lazy { EigeneWeckerAbgleicher { anlass -> aufrufe += anlass; abgleich.abgleichen(anlass) } })
        abgleich = EigeneWeckerAbgleich(store, bestand, dagger.Lazy<IAlarmUseCase> { useCase }, skip,
            pause, FakeShiftConfigRepository(fruehConfig), vorausschau)
        useCase = AlarmUseCase(
            bestand, manager, FakeShiftConfigRepository(fruehConfig),
            ShiftRecognitionEngine(FakeShiftConfigRepository(fruehConfig)), skip, notifier, pause,
            ShiftSpanStore(SpeicherDataStore()), FakeSyncHorizonStore(), FakeFeedNeueinlesenStore(), keineFreienTage(),
            vorausschau, dagger.Lazy { mock<ZeitkettenArmierer>() }, mock<KrankmeldungNotifier>(),
            eigeneWeckerAbgleich = abgleich
        )
        return Kette(bestand, skipStore, skipRepo, skip, abgleich, useCase, notifier, aufrufe)
    }

    /** Echte Zeit: in virtueller Zeit liefe die Grenze sofort ab, waehrend der Sync auf Dispatchers.IO wartet. */
    private suspend fun Kette.sync(events: List<CalendarEvent>) =
        withContext(Dispatchers.Default) { withTimeout(10_000) { alarm.syncAlarms(events, fruehConfig, null).getOrThrow() } }

    private val Kette.vorkommen: List<AlarmInfo> get() = bestand.alarme.filter { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }

    @Test
    fun `Ablauf - Nicht wecken auf dem Vorkommen, danach syncAlarms - die Schicht zur gleichen Minute ist gestellt`() = runTest {
        val k = kette(listOf(eigenAmSchichtTag))
        k.sync(listOf(fruehDienst))
        val vorkommen = k.vorkommen.single()
        val schicht = k.bestand.alarme.single { it.eventId == "f" }
        assertEquals("Vorkommen und Schicht zur gleichen Minute", vorkommen.triggerTime, schicht.triggerTime)

        assertTrue(k.skip.skipNextAlarm().isSuccess)
        val zustand = k.skipRepo.getSkipStatus().getOrThrow()
        assertEquals("„Nicht wecken“ trifft das Vorkommen, nicht die Schicht", vorkommen.id, zustand.skippedAlarmId)
        assertTrue("skipNextAlarm setzt das Merkmal aus #309 fuer ein eigen_-Vorkommen", zustand.skippedAlarmOhneTermin)

        val ab = k.bestand.protokoll.size
        k.sync(listOf(fruehDienst))
        val danach = k.bestand.protokoll.drop(ab)

        assertTrue("die Schicht steht", k.bestand.alarme.any { it.id == schicht.id })
        assertTrue("und ist NACH dem Skip neu armiert (Gate laesst sie durch): $danach", "arm:${schicht.id}" in danach)
        assertTrue("das uebersprungene Vorkommen bleibt weg", k.vorkommen.isEmpty())
        assertFalse("und wird nicht armiert: $danach", "arm:${vorkommen.id}" in danach)
    }

    @Test
    fun `Ablauf - Doch wecken bei unlesbarem Kalender stellt das Vorkommen sofort, ein gescheitertes Raeumen gleicht nicht ab`() = runTest {
        // Kalender nicht lesbar: es laeuft KEIN syncAlarms() - nur Abgleiche und der Skip.
        val k = kette(listOf(eigenAmSchichtTag))
        k.abgleich.abgleichen("Wartung")
        val vorkommen = k.vorkommen.single()
        assertTrue(k.skip.skipNextAlarm().isSuccess)
        assertTrue(k.vorkommen.isEmpty())
        k.abgleich.abgleichen("Wartung")
        assertTrue("ein Abgleich stellt das uebersprungene Vorkommen nicht", k.vorkommen.isEmpty())

        // Raeumen scheitert: Fehler zurueck, kein Abgleich, der Skip bleibt.
        k.skipStore.schreibenScheitert = true
        assertTrue(k.skip.cancelSkip().isFailure)
        assertTrue("kein Abgleich nach gescheitertem Raeumen: ${k.abgleichAufrufe}", k.abgleichAufrufe.isEmpty())
        assertTrue(k.skipRepo.getSkipStatus().getOrThrow().isNextAlarmSkipped)

        // Raeumen gelingt: das Vorkommen steht sofort wieder, ohne Sync.
        k.skipStore.schreibenScheitert = false
        val ab = k.bestand.protokoll.size
        assertTrue(k.skip.cancelSkip().isSuccess)

        assertEquals(listOf("Doch wecken"), k.abgleichAufrufe)
        assertEquals("das Vorkommen ist wieder im Bestand", listOf(vorkommen), k.vorkommen)
        assertTrue("und armiert: ${k.bestand.protokoll.drop(ab)}", "arm:${vorkommen.id}" in k.bestand.protokoll.drop(ab))
    }

    @Test
    fun `Ablauf - nur eigene Vorkommen im Bestand - isFirstSync bleibt wahr, ein manueller Wecker zaehlt weiter`() = runTest {
        // Der Abgleich in syncAlarms() stellt das Vorkommen VOR dem Bestands-Read.
        val k = kette(listOf(eigenAmSchichtTag))
        k.sync(listOf(fruehDienst))
        assertEquals(1, k.vorkommen.size)
        assertTrue("die Schicht ist angelegt", k.bestand.alarme.any { it.eventId == "f" })
        verify(k.notifier, never()).notifyCreated(any())

        // Gegenprobe: ein manueller Wecker im Bestand - kein erster Lauf, die neue Schicht wird gemeldet.
        val manuell = AlarmInfo(id = 4711, shiftId = "manual_1", shiftName = "Hand$MANUELLER_ALARM_SUFFIX",
            triggerTime = millis(schichtTag.plusDays(1).atTime(7, 0)), formattedTime = "07:00", eventId = "")
        val g = kette(listOf(eigenAmSchichtTag), Bestand(listOf(manuell)))
        g.sync(listOf(fruehDienst))
        assertTrue(g.bestand.alarme.any { it.eventId == "f" })
        verify(g.notifier, times(1)).notifyCreated(any())
    }

    // ------------------------------------------------------------------ Anlass 6h-Wartung

    private fun wartung(pausiert: Boolean, aufrufe: MutableList<String>): AlarmMaintenanceService =
        AlarmMaintenanceService().apply {
            freieTageStore = mock<FreieTageStore>()
            masterPausePrefs = mock<MasterPausePrefs> { on { pausedNow() } doReturn pausiert }
            pendingDeselectionCleanupStore = mock<PendingDeselectionCleanupStore> {
                on { pendingSince() } doReturn Result.success(null)
            }
            tokenManager = mock<OAuth2TokenManager> {
                on { getValidToken() } doReturn Result.failure(TokenException.RefreshFailed("weg", IOException("offline")))
            }
            wartungStoerungPrefs = mock<WartungStoerungPrefs> { on { zustandNow() } doReturn WartungStoerungPrefs.Zustand() }
            wartungNetzNachholer = mock<WartungNetzNachholer>()
            alarmUseCase = mock<IAlarmUseCase> { on { getAllAlarms() } doReturn Result.success(emptyList()) }
            mainDataStore = mock<DataStore<Preferences>> { on { data } doReturn flowOf(emptyPreferences()) }
            calendarSelectionRepository = mock<CalendarSelectionRepository> {
                on { getCurrentSelectedCalendarIds() } doReturn Result.success(setOf("dienstplan"))
            }
            calendarUnavailableNotifier = mock()
            eigeneWeckerAbgleich = EigeneWeckerAbgleicher { anlass ->
                aufrufe += anlass
                AbgleichErgebnis.Abgeglichen(0, 0, emptyList())
            }
        }

    @Test
    fun `die 6h-Wartung ruft den Abgleich auch bei Auth-Fehler - unter Master-Pause nicht`() = runTest {
        val aufrufe = mutableListOf<String>()
        wartung(pausiert = false, aufrufe).performMaintenance(forceSync = true)
        assertEquals(listOf("6h-Wartung"), aufrufe)

        val pausiert = mutableListOf<String>()
        wartung(pausiert = true, pausiert).performMaintenance(forceSync = true)
        assertEquals(emptyList<String>(), pausiert)
    }
}
