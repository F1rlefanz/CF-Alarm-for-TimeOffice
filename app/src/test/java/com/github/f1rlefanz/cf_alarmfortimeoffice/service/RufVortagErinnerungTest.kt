package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Die Erinnerung „Morgen Rufdienst – TimeOffice kurz öffnen“ um 18:00 am Vortag (#274, SPEC E13).
 *
 * Zwei Ebenen: die reinen Funktionen (Faelligkeit, Titel, Kanal) und der ganze Ablauf ueber
 * [RufbereitschaftAbfrage.reschedule] - denn die Erinnerung hat KEINE eigene Kette, sie leitet
 * sich aus dem Zustand ab, den `reschedule()` ohnehin liest (Pause, Freigabe, Spannen).
 *
 * Der Merker wird im Test ueber [RufVortagErinnerung.KEY_GEZEIGT_NAME] gelesen, also ueber den
 * Namen, den auch `ConfigBackupFilter` ausschliesst: wichen Literal und Name voneinander ab,
 * faende der Test den Merker nicht.
 */
class RufVortagErinnerungTest {

    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")
    private fun ms(t: LocalDateTime): Long = t.atZone(berlin).toInstant().toEpochMilli()

    private val di = LocalDate.of(2027, 1, 12)
    private val mi = di.plusDays(1)

    /** Rufdienst Mi 07:00 bis Do 07:00, Weckzeit Mi 06:00. */
    private val rufMittwoch = ShiftSpan(
        "AD",
        startTime = ms(mi.atTime(7, 0)),
        endTime = ms(mi.plusDays(1).atTime(7, 0)),
        alarmTriggerTime = ms(mi.atTime(6, 0))
    )
    private val ruf = setOf("AD")

    private fun faellig(spans: List<ShiftSpan>, jetzt: LocalDateTime): Long? =
        RufVortagErinnerung.faelligerBeginn(spans, ruf, ms(jetzt), berlin)

    // ── Reine Funktionen ──────────────────────────────────────────────────────────────────────

    @Test
    fun `Faelligkeit - 17 59 nein, 18 00 ja, bis kurz vor Beginn ja, ab Beginn nein`() {
        assertNull(faellig(listOf(rufMittwoch), di.atTime(17, 59)))
        assertEquals(rufMittwoch.startTime, faellig(listOf(rufMittwoch), di.atTime(18, 0)))
        assertEquals(rufMittwoch.startTime, faellig(listOf(rufMittwoch), mi.atTime(6, 59)))
        assertNull(faellig(listOf(rufMittwoch), mi.atTime(7, 0)))
        assertNull(faellig(listOf(rufMittwoch), mi.atTime(12, 0)))
        // Kein Ruf-Typ: nie faellig (derselbe Spannen-Filter wie die Kette, Name exakt).
        assertNull(RufVortagErinnerung.faelligerBeginn(listOf(rufMittwoch), setOf("ad"), ms(di.atTime(18, 0)), berlin))
    }

    @Test
    fun `freigegebener Ruftag ist nicht faellig - die Freigabe wirkt ueber filtereSpannen`() {
        val jetzt = di.atTime(19, 0)

        assertEquals(rufMittwoch.startTime, faellig(FreieTageStore.filtereSpannen(listOf(rufMittwoch), emptySet(), berlin), jetzt))
        assertNull(faellig(FreieTageStore.filtereSpannen(listOf(rufMittwoch), setOf(mi), berlin), jetzt))
    }

    @Test
    fun `zwei Ruftage hintereinander - am Abend des ersten ist der zweite faellig`() {
        val rufDonnerstag = rufMittwoch.copy(
            startTime = rufMittwoch.endTime,
            endTime = ms(mi.plusDays(2).atTime(7, 0)),
            alarmTriggerTime = ms(mi.plusDays(1).atTime(6, 0))
        )
        val beide = listOf(rufDonnerstag, rufMittwoch)

        assertEquals(rufMittwoch.startTime, faellig(beide, di.atTime(18, 0)))
        // Mit Beginn des ersten ist dessen Fenster zu, das des zweiten noch nicht offen.
        assertNull(faellig(beide, mi.atTime(7, 0)))
        assertNull(faellig(beide, mi.atTime(17, 59)))
        assertEquals(rufDonnerstag.startTime, faellig(beide, mi.atTime(18, 0)))
        assertNull(faellig(beide, mi.plusDays(1).atTime(7, 0)))
    }

    @Test
    fun `Titel - Morgen am Vorabend, Heute nach Mitternacht am Tag des Beginns`() {
        val beginn = rufMittwoch.startTime

        assertEquals("Morgen Rufdienst", RufVortagErinnerung.titel(ms(di.atTime(18, 0)), beginn, berlin))
        assertEquals("Morgen Rufdienst", RufVortagErinnerung.titel(ms(di.atTime(23, 59)), beginn, berlin))
        assertEquals("Heute Rufdienst", RufVortagErinnerung.titel(ms(mi.atTime(0, 0)), beginn, berlin))
        assertEquals("Heute Rufdienst", RufVortagErinnerung.titel(ms(mi.atTime(6, 30)), beginn, berlin))
    }

    @Test
    fun `Kanal - eigene ID, Wichtigkeit Standard, Kennung 2205, Text ohne Versprechen`() {
        assertEquals("ruf_vortag_erinnerung", RufVortagErinnerung.CHANNEL_ID)
        assertEquals("Rufdienst-Erinnerung", RufVortagErinnerung.KANAL_NAME)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, RufVortagErinnerung.KANAL_WICHTIGKEIT)
        assertEquals(3, RufVortagErinnerung.KANAL_WICHTIGKEIT) // kein HIGH (4): kein Wecker
        assertEquals(2205, RufVortagErinnerung.NOTIFICATION_ID)
        assertEquals(
            "TimeOffice kurz öffnen, damit ein nachgetragener Einsatz in den Kalender kommt.",
            RufVortagErinnerung.TEXT
        )
    }

    // ── Der ganze Ablauf ueber reschedule() ───────────────────────────────────────────────────

    @Test
    fun `reschedule zeigt die Erinnerung ab 18 Uhr genau einmal - danach nicht wieder`() = ablauf {
        lauf(di.atTime(17, 59))
        assertEquals(0, erinnerung.gezeigt.size)

        lauf(di.atTime(18, 0, 30))
        assertEquals(listOf("Morgen Rufdienst"), erinnerung.gezeigt.map { it.first })
        assertEquals(rufMittwoch.startTime - ms(di.atTime(18, 0, 30)), erinnerung.gezeigt.single().second)
        assertEquals(rufMittwoch.startTime, merker())
        // Die Kette laeuft daneben unveraendert weiter (Kontrolle: der Abgleich ersetzt nichts).
        verify(alarmManager, atLeastOnce()).setExactAndAllowWhileIdle(any(), any(), anyOrNull())

        // Die stuendlichen Laeufe danach - auch nach dem Wegwischen (Merker steht) - zeigen nichts.
        lauf(di.atTime(19, 0, 30))
        lauf(di.atTime(23, 0, 30))
        lauf(mi.atTime(6, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
    }

    @Test
    fun `ein Merker fuer eine ANDERE Spanne haelt die Erinnerung nicht auf`() = ablauf {
        setzeMerker(rufMittwoch.startTime)
        lauf(di.atTime(18, 0, 30))
        assertEquals(0, erinnerung.gezeigt.size)

        setzeMerker(rufMittwoch.startTime - 24 * STUNDE)
        lauf(di.atTime(19, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
        assertEquals(rufMittwoch.startTime, merker())
    }

    @Test
    fun `mit Beginn des Rufdienstes zurueckgezogen und Merker geloescht`() = ablauf {
        lauf(di.atTime(18, 0, 30))
        assertEquals(rufMittwoch.startTime, merker())

        lauf(mi.atTime(7, 0, 30))

        assertEquals(1, erinnerung.zurueckgezogen)
        assertNull(merker())
        assertEquals(1, erinnerung.gezeigt.size)
    }

    @Test
    fun `Pause zieht zurueck und loescht den Merker - Fortsetzen erinnert erneut`() = ablauf {
        lauf(di.atTime(18, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)

        // Der Backstop in reschedule() ...
        pausiert = true
        lauf(di.atTime(19, 0, 30))
        assertEquals(1, erinnerung.zurueckgezogen)
        assertNull(merker())

        // ... und der direkte Weg, den MasterPauseUseCase.pause() nimmt.
        pausiert = false
        lauf(di.atTime(20, 0, 30))
        assertEquals(2, erinnerung.gezeigt.size)
        abfrage.cancel()
        assertEquals(2, erinnerung.zurueckgezogen)
        assertNull(merker())

        // resume() ruft reschedule(): im Fenster kommt die Erinnerung wieder.
        lauf(di.atTime(21, 0, 30))
        assertEquals(3, erinnerung.gezeigt.size)
    }

    @Test
    fun `Freigabe zieht zurueck und loescht den Merker - Zuruecknehmen erinnert erneut`() = ablauf {
        lauf(di.atTime(18, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)

        freieTage = setOf(mi)
        lauf(di.atTime(18, 30))
        assertEquals(1, erinnerung.zurueckgezogen)
        assertNull(merker())
        verify(alarmManager, atLeastOnce()).cancel(anyOrNull<PendingIntent>()) // auch die Kette ist weg

        freieTage = emptySet()
        lauf(di.atTime(19, 0, 30))
        assertEquals(2, erinnerung.gezeigt.size)
    }

    @Test
    fun `vor der ersten Entsperrung - nichts gezeigt, Merker weder gelesen noch geschrieben noch geloescht`() = ablauf {
        erinnerung.istEntsperrt = false

        lauf(di.atTime(18, 0, 30))
        assertEquals(0, erinnerung.gezeigt.size)
        assertEquals(0, ds.lesezugriffe)

        // Der Abraeum-Pfad (Pause, gesperrt leere Spannen) darf die Benachrichtigung zurueckziehen,
        // aber den Merker nicht anfassen - sonst kaeme die Erinnerung nach jedem Neustart wieder.
        setzeMerker(rufMittwoch.startTime)
        val leseVorher = ds.lesezugriffe
        pausiert = true
        lauf(di.atTime(19, 0, 30))
        pausiert = false
        spans = Result.success(emptyList())
        lauf(di.atTime(20, 0, 30))
        assertEquals(2, erinnerung.zurueckgezogen)
        assertEquals(leseVorher, ds.lesezugriffe)
        assertEquals(rufMittwoch.startTime, merker())

        // Gegenprobe: entsperrt, Merker weg, Spanne da - jetzt wird gezeigt.
        erinnerung.istEntsperrt = true
        spans = Result.success(listOf(rufMittwoch))
        ds.edit { it.remove(longPreferencesKey(RufVortagErinnerung.KEY_GEZEIGT_NAME)) }
        lauf(di.atTime(21, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
    }

    @Test
    fun `Lesefehler - Erinnerung und Merker bleiben unveraendert`() = ablauf {
        lauf(di.atTime(18, 0, 30))
        assertEquals(rufMittwoch.startTime, merker())

        // Nach Beginn wuerde sonst zurueckgezogen - mit unlesbarer Konfiguration oder Spannen nicht.
        konfig = Result.failure(IllegalStateException("Konfiguration unlesbar"))
        lauf(mi.atTime(7, 0, 30))
        konfig = Result.success(rufKonfig)
        spans = Result.failure(IOException("Spannen unlesbar"))
        lauf(mi.atTime(8, 0, 30))
        assertEquals(0, erinnerung.zurueckgezogen)
        assertEquals(rufMittwoch.startTime, merker())

        // Gegenprobe: lesbar -> zurueckgezogen.
        spans = Result.success(listOf(rufMittwoch))
        lauf(mi.atTime(9, 0, 30))
        assertEquals(1, erinnerung.zurueckgezogen)
        assertNull(merker())
    }

    @Test
    fun `unlesbarer Merker - nichts gezeigt, statt bei jedem Lauf neu`() = ablauf {
        ds.lesefehler = true
        lauf(di.atTime(18, 0, 30))
        assertEquals(0, erinnerung.gezeigt.size)

        ds.lesefehler = false
        lauf(di.atTime(19, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
    }

    @Test
    fun `ohne startbares TimeOffice keine Erinnerung - die Abfrage laeuft trotzdem`() = ablauf {
        erinnerung.timeOfficeStartbar = false
        lauf(di.atTime(18, 0, 30))
        assertEquals(0, erinnerung.gezeigt.size)
        assertNull(merker())
        verify(alarmManager, atLeastOnce()).setExactAndAllowWhileIdle(any(), any(), anyOrNull())

        erinnerung.timeOfficeStartbar = true
        lauf(di.atTime(19, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
    }

    @Test
    fun `nicht zustellbar - kein Merker, der naechste Lauf holt sie nach`() = ablauf {
        erinnerung.zustellbar = false
        lauf(di.atTime(18, 0, 30))
        assertNull(merker())

        erinnerung.zustellbar = true
        lauf(di.atTime(19, 0, 30))
        assertEquals(1, erinnerung.gezeigt.size)
        assertEquals(rufMittwoch.startTime, merker())
    }

    @Test
    fun `ohne Ruf-Typ in der Konfiguration wird zurueckgezogen und die Kette nicht gestellt`() = ablauf {
        lauf(di.atTime(18, 0, 30))
        clearInvocations(alarmManager)

        konfig = Result.success(ShiftConfig(definitions = listOf(rufDefinition.copy(isOnCall = false))))
        lauf(di.atTime(19, 0, 30))

        assertEquals(1, erinnerung.zurueckgezogen)
        assertNull(merker())
        verify(alarmManager, never()).setExactAndAllowWhileIdle(any(), any(), anyOrNull())
    }

    // ── Aufbau ────────────────────────────────────────────────────────────────────────────────

    private val rufDefinition = ShiftDefinition(
        id = "ad", name = "AD", keywords = listOf("AD"), alarmTime = LocalTime.of(6, 0), isOnCall = true
    )
    private val rufKonfig = ShiftConfig(definitions = listOf(rufDefinition))

    /** In-Memory-DataStore, der Lesezugriffe zaehlt und auf Wunsch beim Lesen scheitert. */
    private class ZaehlenderDataStore : DataStore<Preferences> {
        private val stand = MutableStateFlow(emptyPreferences())
        var lesezugriffe = 0
        var lesefehler = false
        override val data: Flow<Preferences>
            get() {
                lesezugriffe++
                return if (lesefehler) flow { throw IOException("DataStore unlesbar") } else stand
            }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val neu = transform(stand.value)
            stand.value = neu
            return neu
        }

        fun aktuell(): Preferences = stand.value
    }

    /** Zaehlt statt zu posten; Entsperrung, TimeOffice und Zustellbarkeit sind schaltbar. */
    private class TestErinnerung(ds: DataStore<Preferences>) : RufVortagErinnerung(mock(), ds) {
        var istEntsperrt = true
        var timeOfficeStartbar = true
        var zustellbar = true
        val gezeigt = mutableListOf<Pair<String, Long>>()
        var zurueckgezogen = 0

        override fun entsperrt() = istEntsperrt
        override fun timeOfficeStartbar() = timeOfficeStartbar
        override fun zeige(titel: String, text: String, timeoutMs: Long): Boolean {
            if (!zustellbar) return false
            gezeigt += titel to timeoutMs
            return true
        }

        override fun nimmZurueck() {
            zurueckgezogen++
        }
    }

    /**
     * Die Eingaben von reschedule() sind schaltbar. `Result` wird bei jeder Aenderung per
     * `thenReturn` NEU gestubbt: `thenAnswer { result }` auf einer suspend-Funktion verpackt ein
     * `Result` doppelt (gemessen: `getOrThrow()` lieferte `Success(...)`), `thenReturn` nicht.
     */
    private inner class Fixture {
        val ds = ZaehlenderDataStore()
        val erinnerung = TestErinnerung(ds)
        val alarmManager = mock<AlarmManager>()
        private val masterPause = mock<MasterPausePrefs>()
        private val konfigRepo = mock<IShiftConfigRepository>()
        private val spanStore = mock<ShiftSpanStore>()
        private val freieTageStore = mock<FreieTageStore>()

        var pausiert = false
            set(wert) { field = wert; runBlocking { whenever(masterPause.pausedNow()).thenReturn(wert) } }
        var konfig: Result<ShiftConfig> = Result.success(rufKonfig)
            set(wert) { field = wert; runBlocking { whenever(konfigRepo.getCurrentShiftConfig()).thenReturn(wert) } }
        var spans: Result<List<ShiftSpan>> = Result.success(listOf(rufMittwoch))
            set(wert) { field = wert; runBlocking { whenever(spanStore.spansNow()).thenReturn(wert) } }
        var freieTage: Set<LocalDate> = emptySet()
            set(wert) { field = wert; runBlocking { whenever(freieTageStore.freieTageNow()).thenReturn(wert) } }
        val abfrage: RufbereitschaftAbfrage

        init {
            // Die Setter laufen beim Initialisieren nicht - einmal von Hand.
            pausiert = pausiert
            konfig = konfig
            spans = spans
            freieTage = freieTage
            val context = mock<Context>()
            whenever(context.getSystemService(Context.ALARM_SERVICE)).thenReturn(alarmManager)
            abfrage = RufbereitschaftAbfrage(context, spanStore, konfigRepo, freieTageStore, masterPause, ds, erinnerung)
        }

        suspend fun lauf(jetzt: LocalDateTime) = abfrage.reschedule(ms(jetzt), berlin)

        fun merker(): Long? = ds.aktuell()[longPreferencesKey(RufVortagErinnerung.KEY_GEZEIGT_NAME)]

        suspend fun setzeMerker(beginn: Long) {
            ds.edit { it[longPreferencesKey(RufVortagErinnerung.KEY_GEZEIGT_NAME)] = beginn }
        }
    }

    /**
     * Ein Ablauf mit echtem PendingIntent-Ersatz: im Unit-Test-Modus liefert getBroadcast() sonst
     * null, `ExakteAlarme.stelle` wirft auf dem Nicht-null-Parameter, und die Planung scheiterte
     * still - dann pruefte der Test nicht den Weg, den das Geraet nimmt.
     */
    private fun ablauf(block: suspend Fixture.() -> Unit) {
        Mockito.mockStatic(PendingIntent::class.java).use { statisch ->
            val pi = mock<PendingIntent>()
            statisch.`when`<PendingIntent> {
                PendingIntent.getBroadcast(anyOrNull(), anyInt(), anyOrNull(), anyInt())
            }.thenReturn(pi)
            runTest { Fixture().block() }
        }
    }

    private companion object {
        const val STUNDE = 60 * 60 * 1000L
    }
}
