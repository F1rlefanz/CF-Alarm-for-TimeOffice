package com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.keineFreienTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Umbau #293 (SPEC E6, E12, Abschnitt 4): die Dimm-Fenster eines EIGENEN Weckers wirken an den Tagen
 * seiner Vorkommen - ueber dieselbe Quelle wie die Fenster am Typ ([TypDimmQuelle]) und durch die
 * bestehende Auswahl des Resolvers.
 *
 * Gerechnet wird mit dem ECHTEN [DimScheduleUseCase] und dem ECHTEN [EigeneWeckerStore] auf einem
 * Speicher im Arbeitsspeicher - nur so zeigt sich, dass Lesen, Quelle, Zeitleiste und Resolver
 * zusammenpassen. Vor #293 kannte der Dimmer keine eigenen Wecker: jeder Fall mit Fenster ist dort rot.
 *
 * Der Dimmer rechnet ab heute in der Systemzeitzone und blendet Verstrichenes aus; die Tage liegen
 * deshalb in der Zukunft ([dienstag] = der naechste Dienstag mindestens zwei Tage voraus).
 */
class EigenerWeckerDimmenTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val heute: LocalDate = LocalDate.now(zone)
    private val dienstag: LocalDate = heute.plusDays(2).with(TemporalAdjusters.nextOrSame(DayOfWeek.TUESDAY))
    private val montag: LocalDate = dienstag.minusDays(1)
    private val mittwoch: LocalDate = dienstag.plusDays(1)

    private val idA = "11111111-2222-4333-8444-555555555555"

    private fun um(tag: LocalDate, stunde: Int, minute: Int = 0): Long =
        tag.atTime(LocalTime.of(stunde, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun tagVon(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /** „Nacht davor, Von [von] Uhr, schon beim Wecker enden (spaetestens 08:00)“ - so schreibt es `DimFensterAbbildung`. */
    private fun nachtDavor(von: Int, staerke: Int) = TypDimmFenster(
        DimWindow(
            startAnchor = DimAnchor.CLOCK, startClockMinutes = von * 60,
            endAnchor = DimAnchor.ALARM_SONST_CLOCK, endClockMinutes = 8 * 60,
            startAmVorabend = true
        ),
        staerke = staerke
    )

    /** Der eigene Wecker der Abnahme: dienstags 06:30, „Nacht davor 22:00–Wecker 30 %“. */
    private fun dienstagsWecker(aktiv: Boolean = true) = EigenerWecker(
        id = idA,
        name = "Training",
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.TUESDAY),
        aktiv = aktiv,
        dimmen = TypDimmen().mitFenster(listOf(nachtDavor(22, 30)))
    )

    private class SpeicherStore(initial: Preferences) : DataStore<Preferences> {
        private val zustand = MutableStateFlow(initial)
        override val data: Flow<Preferences> get() = zustand
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(zustand.value).also { zustand.value = it }
    }

    private fun storeMit(wecker: List<EigenerWecker>, entsperrt: Boolean = true) =
        storeRoh(EigeneWeckerFormat.schreibe(wecker), entsperrt)

    private fun storeRoh(roh: String, entsperrt: Boolean = true) =
        EigeneWeckerStore(SpeicherStore(mutablePreferencesOf(EigeneWeckerStore.KEY to roh)), { entsperrt })

    private fun dimmer(
        config: ShiftConfig = ShiftConfig(definitions = emptyList()),
        spannen: List<ShiftSpan> = emptyList(),
        eigene: EigeneWeckerStore? = EigeneWeckerStore(SpeicherStore(emptyPreferences()), { true })
    ): DimScheduleUseCase {
        val repo = mock<IShiftConfigRepository>()
        val prefs = mock<DimOverlayPrefs>()
        val alarme = mock<IAlarmUseCase>()
        val spanStore = mock<ShiftSpanStore>()
        runBlocking {
            whenever(repo.getCurrentShiftConfig()).thenReturn(Result.success(config))
            whenever(prefs.warmthNow()).thenReturn(40)
            // Der Alarm-Bestand ist bewusst LEER: die Weckzeit des Vorkommens muss die Zeitleiste
            // auch dann kennen, wenn der Wecker (noch) nicht gestellt oder schon verstrichen ist.
            whenever(alarme.getAllAlarms()).thenReturn(Result.success(emptyList<AlarmInfo>()))
            whenever(spanStore.spansNow()).thenReturn(Result.success(spannen))
        }
        return DimScheduleUseCase(
            mock<Context>(), alarme, spanStore, keineFreienTage(), repo, prefs, mock<DimCorrectionNotifier>(),
            mock<MasterPausePrefs>(), TageslichtQuelle.OHNE, eigeneWeckerStore = eigene
        )
    }

    private fun dienstTyp(name: String, dimmen: TypDimmen) = ShiftDefinition(
        id = name, name = name, keywords = listOf(name), alarmTime = LocalTime.of(5, 0), dimmen = dimmen
    )

    private fun dienst(name: String, tag: LocalDate, weckStunde: Int) = ShiftSpan(
        shiftName = name, startTime = um(tag, weckStunde + 1), endTime = um(tag, 15), alarmTriggerTime = um(tag, weckStunde)
    )

    @Test
    fun `Dienstag 06_30 mit Nacht davor 22 Uhr dimmt Montag 22 Uhr bis Dienstag 06_30 - mittwochs nicht`() = runTest {
        val vorschau = dimmer(eigene = storeMit(listOf(dienstagsWecker()))).previewTimelineWithStatus()

        assertFalse(vorschau.alarmReadFailed)
        // Jeder Dienstag im Horizont (14 Tage) traegt seine Nacht davor - und NUR die.
        val erwartet = vorschau.intervals.map { it.range }.filter { tagVon(it.last) == dienstag }
        assertEquals(listOf(um(montag, 22)..um(dienstag, 6, 30)), erwartet)
        assertEquals(30, vorschau.intervals.first { it.range == erwartet.single() }.strength)
        assertTrue(
            "Kein Fenster endet an einem anderen Tag als einem Dienstag: ${vorschau.intervals}",
            vorschau.intervals.all { tagVon(it.range.last).dayOfWeek == DayOfWeek.TUESDAY }
        )
        assertTrue(
            "Mittwochs nichts: weder in der Nacht davor noch am Abend",
            vorschau.intervals.none { tagVon(it.range.first) == mittwoch || tagVon(it.range.last) == mittwoch }
        )
    }

    @Test
    fun `Ein inaktiver eigener Wecker dimmt nicht`() = runTest {
        val vorschau = dimmer(eigene = storeMit(listOf(dienstagsWecker(aktiv = false)))).previewTimelineWithStatus()

        assertFalse(vorschau.alarmReadFailed)
        assertEquals(emptyList<DimWindowResolver.ResolvedInterval>(), vorschau.intervals)
    }

    @Test
    fun `Lesefehler der eigenen Wecker - kein leeres Ergebnis als Erfolg, sondern Retry wie bei der Konfiguration`() = runTest {
        // Vor der Entsperrung und bei einem unlesbaren Eintrag: beides ein Fehler des Stores.
        val nichtEntsperrt = dimmer(eigene = storeMit(listOf(dienstagsWecker()), entsperrt = false)).previewTimelineWithStatus()
        assertTrue("vor der Entsperrung: Lesefehler, nicht 'keine eigenen Wecker'", nichtEntsperrt.alarmReadFailed)
        assertEquals(emptyList<DimWindowResolver.ResolvedInterval>(), nichtEntsperrt.intervals)

        val unlesbar = dimmer(eigene = storeRoh("[{\"kaputt\": true}]")).previewTimelineWithStatus()
        assertTrue("unlesbarer Eintrag: Lesefehler, nicht 'keine eigenen Wecker'", unlesbar.alarmReadFailed)
        assertEquals(emptyList<DimWindowResolver.ResolvedInterval>(), unlesbar.intervals)
    }

    @Test
    fun `Ueberschneidung mit einem Diensttyp - es gilt die bestehende Vorrangregel, der frueher weckende Eintrag`() = runTest {
        // Dienst F dienstags mit Wecker 05:00 und „Nacht davor 21:00–Wecker 50 %“.
        val f = dienstTyp("F", TypDimmen().mitFenster(listOf(nachtDavor(21, 50))))
        val config = ShiftConfig(definitions = listOf(f))

        // F weckt FRUEHER (05:00) als der eigene Wecker (06:30): F stellt die Regel des Tages, das
        // Fenster des eigenen Weckers wirkt an diesem Tag nicht (nicht additiv).
        val frueh = dimmer(config, listOf(dienst("F", dienstag, 5)), storeMit(listOf(dienstagsWecker())))
            .previewTimelineWithStatus().intervals.filter { tagVon(it.range.last) == dienstag }
        assertEquals(listOf(um(montag, 21)..um(dienstag, 5)), frueh.map { it.range })
        assertEquals(listOf(50), frueh.map { it.strength })

        // F weckt SPAETER (07:00): der eigene Wecker stellt die Regel - seine Nacht davor, bis 06:30.
        val spaet = dimmer(config, listOf(dienst("F", dienstag, 7)), storeMit(listOf(dienstagsWecker())))
            .previewTimelineWithStatus().intervals.filter { tagVon(it.range.last) == dienstag }
        assertEquals(listOf(um(montag, 22)..um(dienstag, 6, 30)), spaet.map { it.range })
        assertEquals(listOf(30), spaet.map { it.strength })

        // Ein Diensttyp OHNE Fenster unterdrueckt seinen Tag weiterhin ganz - auch das Fenster des
        // eigenen Weckers (bestehende Regel: Unterdrueckung gewinnt, im Zweifel hell).
        val ohneFenster = ShiftConfig(definitions = listOf(dienstTyp("F", TypDimmen(an = false))))
        val unterdrueckt = dimmer(ohneFenster, listOf(dienst("F", dienstag, 7)), storeMit(listOf(dienstagsWecker())))
            .previewTimelineWithStatus().intervals.filter { tagVon(it.range.last) == dienstag }
        assertEquals(emptyList<LongRange>(), unterdrueckt.map { it.range })
    }

    @Test
    fun `Ein eigener Wecker ohne Fenster nimmt nicht teil - er unterdrueckt den Dienst seines Tages nicht`() = runTest {
        val f = dienstTyp("F", TypDimmen().mitFenster(listOf(nachtDavor(21, 50))))
        // Weckt FRUEHER als F, hat aber kein Dimmen: als leere Regel schaltete er sonst das Dimmen des
        // ganzen Tages ab.
        val ohneDimmen = dienstagsWecker().copy(weckzeit = LocalTime.of(4, 0), dimmen = TypDimmen(an = false))
        val tag = dimmer(ShiftConfig(definitions = listOf(f)), listOf(dienst("F", dienstag, 5)), storeMit(listOf(ohneDimmen)))
            .previewTimelineWithStatus().intervals.filter { tagVon(it.range.last) == dienstag }

        // Das F-Fenster wirkt unveraendert. (Es endet am F-Wecker 05:00: der Alarm-Bestand ist hier leer,
        // und ein Wecker ohne Fenster traegt nichts zur Zeitleiste bei - gestellt stuende er dort.)
        assertEquals(listOf(um(montag, 21)..um(dienstag, 5)), tag.map { it.range })
        assertEquals(listOf(50), tag.map { it.strength })
    }

    @Test
    fun `Nach jedem Vorgang an einem eigenen Wecker werden Dimmer und Nicht stoeren neu armiert - auch nach einem gescheiterten`() = runTest {
        // Weckzeit, Wochentage, Aktiv-Schalter und Dimm-Einstellung verschieben Fenstergrenzen: ohne das
        // Nacharmieren wirkte eine Aenderung erst mit dem naechsten Tick (bis zu 6 h spaeter). Der Store
        // ist hier GESPERRT (vor der Entsperrung) - jeder Vorgang scheitert, und auch dann wird armiert
        // (eine Ruecknahme schreibt ebenfalls).
        val anlaesse = mutableListOf<String>()
        val verwaltung = EigeneWeckerUseCase(
            store = storeMit(emptyList(), entsperrt = false),
            abgleicher = EigeneWeckerAbgleicher.KEINER,
            alarmRepository = mock<IAlarmRepository>(),
            pausiert = { false },
            automatikAn = { true },
            vorausschauTage = { 7 },
            skipStatus = { null },
            nacharmieren = { anlaesse += it }
        )

        verwaltung.anlegen(dienstagsWecker())
        verwaltung.aendern(dienstagsWecker())
        verwaltung.aktivSetzen(idA, aktiv = false)
        verwaltung.loeschen(idA)

        assertEquals(List(4) { "EIGENER_WECKER" }, anlaesse)
    }
}
