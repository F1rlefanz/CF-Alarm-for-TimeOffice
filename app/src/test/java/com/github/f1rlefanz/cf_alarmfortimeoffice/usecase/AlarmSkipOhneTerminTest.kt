package com.github.f1rlefanz.cf_alarmfortimeoffice.usecase

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeFeedNeueinlesenStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeKalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FakeSyncHorizonStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KrankmeldungNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.ShiftChangeNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.backup.ConfigBackupFilter
import com.github.f1rlefanz.cf_alarmfortimeoffice.data.AlarmSkipPreferences
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.keineFreienTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.AlarmSkipRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmManagerService
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftRecognitionEngine
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * #309: „Nicht wecken“ auf einem Wecker OHNE Termin (eigener oder manueller) darf keine Schicht zur
 * selben Minute stumm schalten.
 *
 * DER HERGANG: `AlarmUseCase.istUebersprungen` erkennt einen uebersprungenen Wecker auch am
 * WECKZEITPUNKT (Kriterium b), weil der Feed Kennungen rotiert. Die Ausnahme fuer Wecker ohne
 * Termin hing nur am Schnappschuss `skippedManualAlarm`, und den hat ein eigener Wecker (`eigen_…`)
 * nicht. Nach „Nicht wecken“ auf ihm galt jeder Kalender-Wecker derselben Minute als
 * uebersprungen: das Sync-Gate stellte ihn nicht, der Backstop wies ihn ab, die Tagesliste zeigte
 * ihn als „weckt diesmal nicht“ (Anzeige: `WeckerTageTest`).
 *
 * WARUM DIE GANZE KETTE ECHT LAEUFT: Die Testdoubles der anderen Skip-Tests kennen nur die
 * Fassung von `setNextAlarmSkipped` ohne Merkmal; ihre Default-Methode verschluckt es. Hier
 * laufen deshalb das echte `AlarmSkipUseCase.skipNextAlarm`, das echte `AlarmSkipRepository`
 * auf einem DataStore im Speicher und das echte `AlarmUseCase` (Gate in `syncAlarms`, Backstop in
 * `scheduleSystemAlarm`). Nur so faellt auf, wenn eine Stelle der Leitung das Merkmal verliert.
 */
class AlarmSkipOhneTerminTest {

    // --- Fakes --------------------------------------------------------------------------------

    /** Derselbe Speicher-Store wie in `Pruefrunde6SkipStatusFlowTest`. */
    private class FakeDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        private val flow = MutableStateFlow(initial)
        override val data: Flow<Preferences> = flow
        val current: Preferences get() = flow.value
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = transform(flow.value)
            flow.value = updated
            return updated
        }
    }

    private class FakeAlarmRepository(initial: List<AlarmInfo> = emptyList()) : IAlarmRepository {
        override suspend fun isPersistenceBlocked(): Boolean = false
        override suspend fun istLetzterSchreibvorgangGescheitert(): Boolean = false
        private val state = MutableStateFlow(initial)
        override val activeAlarms: Flow<List<AlarmInfo>> = state
        val current: List<AlarmInfo> get() = state.value

        override suspend fun saveAlarm(alarmInfo: AlarmInfo): Result<Unit> {
            state.value = state.value.filterNot { it.id == alarmInfo.id } + alarmInfo
            return Result.success(Unit)
        }

        override suspend fun getAllAlarms(): Result<List<AlarmInfo>> = Result.success(state.value)

        override suspend fun deleteAlarm(alarmId: Int): Result<Unit> {
            state.value = state.value.filterNot { it.id == alarmId }
            return Result.success(Unit)
        }

        override suspend fun deleteAllAlarms(): Result<Unit> {
            state.value = emptyList()
            return Result.success(Unit)
        }
    }

    private class FakeShiftConfigRepository(private val config: ShiftConfig) : IShiftConfigRepository {
        override val shiftConfig: Flow<ShiftConfig> = flowOf(config)
        override suspend fun saveShiftConfig(config: ShiftConfig): Result<Unit> = Result.success(Unit)
        override suspend fun getCurrentShiftConfig(): Result<ShiftConfig> = Result.success(config)
    }

    private class FakeShiftChangeNotifier : ShiftChangeNotifier(mock(), mock()) {
        override suspend fun notifyCreated(new: AlarmInfo) = Unit
        override suspend fun notifyUpdated(old: AlarmInfo, new: AlarmInfo) = Unit
        override suspend fun notifyDeleted(old: AlarmInfo) = Unit
    }

    // --- Fixtures -----------------------------------------------------------------------------

    private val fruehSchicht = ShiftDefinition(
        id = "early",
        name = "Frueh",
        keywords = listOf("F"),
        alarmTime = LocalTime.of(5, 30)
    )

    private val config = ShiftConfig(autoAlarmEnabled = true, definitions = listOf(fruehSchicht))

    /** Weit in der Zukunft, damit jede Weckzeit sicher noch aussteht. */
    private fun event(id: String, day: Int) = CalendarEvent(
        id = id,
        title = "F",
        startTime = LocalDateTime.of(2035, 6, day, 6, 0),
        endTime = LocalDateTime.of(2035, 6, day, 14, 0),
        calendarId = "test"
    )

    /** Die Weckzeit, die die Engine fuer [event] mit der 05:30-Definition ausrechnet. */
    private fun weckzeit(day: Int): Long =
        LocalDateTime.of(2035, 6, day, 5, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Ein eigener Wecker wie aus `EigeneWeckerStore` (#286): kein Termin, Kennung `eigen_…`. */
    private fun eigenerWecker(day: Int) = AlarmInfo(
        id = "EIGEN_203506${"%02d".format(day)}1".hashCode(),
        shiftId = "eigen_1_203506${"%02d".format(day)}",
        shiftName = "Eigener Wecker",
        triggerTime = weckzeit(day),
        formattedTime = "05:30",
        eventId = ""
    )

    /** Ein Kalender-Wecker, wie der Sync ihn baut. */
    private fun kalenderWecker(id: Int, eventId: String, day: Int) = AlarmInfo(
        id = id,
        shiftId = "early",
        shiftName = "Frueh",
        triggerTime = weckzeit(day),
        formattedTime = "05:30",
        eventId = eventId
    )

    private fun mockManager(): AlarmManagerService {
        val m = mock<AlarmManagerService>()
        val status = AlarmManagerService.AlarmStatus(
            systemAlarmSet = true,
            canScheduleExactAlarms = true,
            alarmStatusMessage = null
        )
        whenever(m.setAlarmFromShiftMatch(any(), any(), any())).thenReturn(status)
        whenever(m.cancelSystemAlarm(any())).thenReturn(status)
        return m
    }

    /** Die echte Kette: Skip-Repository auf [store], Skip-UseCase und AlarmUseCase auf [alarme]. */
    private class Kette(
        val store: FakeDataStore,
        val alarme: FakeAlarmRepository,
        val manager: AlarmManagerService,
        val skipRepo: AlarmSkipRepository,
        val skip: AlarmSkipUseCase,
        val alarm: AlarmUseCase
    )

    private fun kette(bestand: List<AlarmInfo>, store: FakeDataStore = FakeDataStore()): Kette {
        val alarme = FakeAlarmRepository(bestand)
        val manager = mockManager()
        val skipRepo = AlarmSkipRepository(store)
        val skip = AlarmSkipUseCase(skipRepo, alarme, manager)
        val alarm = AlarmUseCase(
            alarme,
            manager,
            FakeShiftConfigRepository(config),
            ShiftRecognitionEngine(FakeShiftConfigRepository(config)),
            skip,
            FakeShiftChangeNotifier(),
            mock<MasterPausePrefs>().also {
                kotlinx.coroutines.runBlocking { whenever(it.pausedNow()).thenReturn(false) }
            },
            mock<ShiftSpanStore>(),
            FakeSyncHorizonStore(),
            FakeFeedNeueinlesenStore(),
            keineFreienTage(),
            FakeKalenderVorausschauPrefs(FakeKalenderVorausschauPrefs.UEBER_ALLE_TESTDATEN_TAGE),
            dagger.Lazy { mock<ZeitkettenArmierer>() },
            mock<KrankmeldungNotifier>()
        )
        return Kette(store, alarme, manager, skipRepo, skip, alarm)
    }

    private suspend fun Kette.zustand() = skipRepo.getSkipStatus().getOrThrow()

    // --- Der Befund ---------------------------------------------------------------------------

    @Test
    fun `Nicht wecken auf einem eigenen Wecker - die Schicht zur selben Minute wird gestellt`() = runTest {
        val k = kette(listOf(eigenerWecker(day = 1)))

        assertTrue(k.skip.skipNextAlarm().isSuccess)
        assertTrue("Das Merkmal muss gespeichert sein", k.zustand().skippedAlarmOhneTermin)
        assertTrue(k.zustand().isNextAlarmSkipped)

        // Sync-Gate: die Schicht desselben Morgens um dieselbe Minute
        val ergebnis = k.alarm.syncAlarms(listOf(event("ev-1", day = 1)), config)

        assertTrue(ergebnis.isSuccess)
        val schicht = k.alarme.current.find { it.eventId == "ev-1" }
        assertNotNull("Das Gate darf die Schicht nicht als uebersprungen verwerfen", schicht)
        assertEquals(weckzeit(1), schicht!!.triggerTime)
        verify(k.manager).setAlarmFromShiftMatch(any(), any(), any())
    }

    @Test
    fun `Nicht wecken auf einem eigenen Wecker - der Backstop stellt die Schicht zur selben Minute`() = runTest {
        val k = kette(listOf(eigenerWecker(day = 1)))
        assertTrue(k.skip.skipNextAlarm().isSuccess)

        val ergebnis = k.alarm.scheduleSystemAlarm(kalenderWecker(id = 5555, eventId = "ev-1", day = 1))

        assertTrue(
            "Der Backstop darf die Schicht nicht abweisen: ${ergebnis.exceptionOrNull()}",
            ergebnis.isSuccess
        )
        verify(k.manager).setAlarmFromShiftMatch(any(), any(), any())
    }

    @Test
    fun `der eigene Wecker selbst bleibt uebersprungen`() = runTest {
        // Gegenprobe: das Merkmal nimmt nur das Weckzeit-Kriterium weg, nicht die Kennung.
        val eigen = eigenerWecker(day = 1)
        val k = kette(listOf(eigen))
        assertTrue(k.skip.skipNextAlarm().isSuccess)

        val ergebnis = k.alarm.scheduleSystemAlarm(eigen)

        assertTrue(ergebnis.exceptionOrNull() is SkippedAlarmNotArmedException)
    }

    // --- Was bleiben muss, wie es ist -------------------------------------------------------

    @Test
    fun `Kennungsrotation eines uebersprungenen Kalender-Weckers - er bleibt uebersprungen`() = runTest {
        val k = kette(listOf(kalenderWecker(id = 900, eventId = "alt-1", day = 1)))
        assertTrue(k.skip.skipNextAlarm().isSuccess)
        assertFalse(k.zustand().skippedAlarmOhneTermin)
        assertNull(
            "Ein Kalender-Skip schreibt den Schluessel nicht",
            k.store.current[AlarmSkipPreferences.SKIPPED_ALARM_OHNE_TERMIN]
        )

        // Der Feed hat rotiert: neue Kennung, also neue id, gleiche Weckzeit.
        assertTrue(k.alarm.syncAlarms(listOf(event("neu-1", day = 1)), config).isSuccess)
        assertNull(
            "Das Gate muss den rotierten Wecker am Weckzeitpunkt erkennen",
            k.alarme.current.find { it.triggerTime == weckzeit(1) }
        )
        val backstop = k.alarm.scheduleSystemAlarm(kalenderWecker(id = 12345, eventId = "neu-1", day = 1))
        assertTrue(backstop.exceptionOrNull() is SkippedAlarmNotArmedException)
        verify(k.manager, never()).setAlarmFromShiftMatch(any(), any(), any())
    }

    @Test
    fun `ein Kalender-Skip nach einem Skip ohne Termin laesst das Merkmal nicht stehen`() = runTest {
        // Erst der eigene Wecker (Tag 1), danach ist der Kalender-Wecker (Tag 2) der naechste.
        val k = kette(listOf(eigenerWecker(day = 1), kalenderWecker(id = 902, eventId = "alt-2", day = 2)))
        assertTrue(k.skip.skipNextAlarm().isSuccess)
        assertTrue(k.zustand().skippedAlarmOhneTermin)

        assertTrue(k.skip.skipNextAlarm().isSuccess)

        assertEquals(902, k.zustand().skippedAlarmId)
        assertFalse("Das Merkmal des vorigen Skips darf nicht stehen bleiben", k.zustand().skippedAlarmOhneTermin)
        assertNull(k.store.current[AlarmSkipPreferences.SKIPPED_ALARM_OHNE_TERMIN])
        // Und damit wirkt der Weckzeit-Anker wieder: der rotierte Kalender-Wecker bleibt stumm.
        val backstop = k.alarm.scheduleSystemAlarm(kalenderWecker(id = 12346, eventId = "neu-2", day = 2))
        assertTrue(backstop.exceptionOrNull() is SkippedAlarmNotArmedException)
    }

    @Test
    fun `clearSkipStatus entfernt das Merkmal`() = runTest {
        val k = kette(listOf(eigenerWecker(day = 1)))
        assertTrue(k.skip.skipNextAlarm().isSuccess)
        assertEquals(true, k.store.current[AlarmSkipPreferences.SKIPPED_ALARM_OHNE_TERMIN])

        assertTrue(k.skipRepo.clearSkipStatus().isSuccess)

        assertNull(k.store.current[AlarmSkipPreferences.SKIPPED_ALARM_OHNE_TERMIN])
        assertFalse(k.zustand().skippedAlarmOhneTermin)
        assertFalse(k.zustand().isNextAlarmSkipped)
    }

    @Test
    fun `Alt-Zustand ohne den Schluessel - ein Kalender-Skip erkennt die Rotation wie bisher`() = runTest {
        // So schreibt eine Version vor #309 einen Skip auf einen Kalender-Wecker.
        val alt = FakeDataStore(
            mutablePreferencesOf(
                AlarmSkipPreferences.IS_NEXT_ALARM_SKIPPED to true,
                AlarmSkipPreferences.SKIPPED_ALARM_ID to 900,
                AlarmSkipPreferences.SKIPPED_ALARM_TRIGGER_TIME to weckzeit(1)
            )
        )
        val k = kette(emptyList(), alt)
        assertFalse(k.zustand().skippedAlarmOhneTermin)

        val backstop = k.alarm.scheduleSystemAlarm(kalenderWecker(id = 12345, eventId = "neu-1", day = 1))

        assertTrue(backstop.exceptionOrNull() is SkippedAlarmNotArmedException)
    }

    @Test
    fun `Alt-Zustand ohne den Schluessel - ein manueller Skip laesst die Schicht wie bisher stehen`() = runTest {
        // Vor #309 trug allein der Schnappschuss die Ausnahme - und das muss er weiter tun.
        val alt = FakeDataStore(
            mutablePreferencesOf(
                AlarmSkipPreferences.IS_NEXT_ALARM_SKIPPED to true,
                AlarmSkipPreferences.SKIPPED_ALARM_ID to 777,
                AlarmSkipPreferences.SKIPPED_ALARM_TRIGGER_TIME to weckzeit(1),
                AlarmSkipPreferences.SKIPPED_MANUAL_ALARM to "{\"schnappschuss\":true}"
            )
        )
        val k = kette(emptyList(), alt)
        assertFalse(k.zustand().skippedAlarmOhneTermin)
        assertTrue(k.zustand().uebersprungenerOhneTermin)

        val backstop = k.alarm.scheduleSystemAlarm(kalenderWecker(id = 5555, eventId = "ev-1", day = 1))

        assertTrue(backstop.isSuccess)
    }

    // --- Export ---------------------------------------------------------------------------------

    @Test
    fun `das Merkmal ist Laufzeitzustand und reist nicht im Export mit`() {
        // Wie `skipped_manual_alarm` beschreibt es genau einen Skip DIESES Geraets.
        assertFalse(ConfigBackupFilter.isExportable(AlarmSkipPreferences.SKIPPED_ALARM_OHNE_TERMIN.name))
    }
}
