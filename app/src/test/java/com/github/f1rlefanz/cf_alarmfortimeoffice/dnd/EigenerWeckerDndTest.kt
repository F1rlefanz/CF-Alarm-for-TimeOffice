package com.github.f1rlefanz.cf_alarmfortimeoffice.dnd

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimAnchor
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimCorrectionNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimScheduleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimWindow
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.keineFreienTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypNichtStoeren
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.LichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Quelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Spur
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.TagesbandEingabe
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.baender
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * Umbau #293 (SPEC E7, E12): der Schalter „Nicht stoeren – Solange gedimmt wird“ eines EIGENEN Weckers
 * wirkt an den Tagen seiner Vorkommen - auch wenn KEIN Typ den Schalter an hat.
 *
 * Betreuer-Entscheidung #293 (Option A): DND liest `eigene_wecker` selbst, aber NUR fuer den Schalter;
 * die Fenster kommen ausschliesslich aus der Dimm-Zeitleiste (`TypDimmQuelle`, Herkunft
 * `SpanHerkunft.EigenerWecker`). Deshalb rechnet jeder Fall mit dem ECHTEN Dimmer und dem ECHTEN
 * [EigeneWeckerStore] auf einem Speicher im Arbeitsspeicher, DIESELBE Store-Instanz in Dimmer und DND wie
 * in Produktion. Vor der Verdrahtung kannte DND den Schalter eines eigenen Weckers nicht: (a), (c), (d),
 * die zweite Haelfte von (e) und der Tagesband-Fall sind dort rot.
 *
 * In keinem Fall hat ein Typ oder die feste Zeile „Solange gedimmt wird“ an - ausser wo (e) es ausdruecklich
 * gegenprueft. Sonst fragte DND den Dimmer ohnehin, und (c)/(d) waeren auch ohne die Verdrahtung gruen.
 */
class EigenerWeckerDndTest {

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

    /** Der eigene Wecker der Abnahme: dienstags 06:30, „Nacht davor 22:00–Wecker 30 %“, „Solange gedimmt wird“. */
    private fun dienstagsWecker(aktiv: Boolean = true, solangeGedimmt: Boolean = true) = EigenerWecker(
        id = idA,
        name = "Training",
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.TUESDAY),
        aktiv = aktiv,
        dimmen = TypDimmen().mitFenster(listOf(nachtDavor(22, 30))),
        nichtStoeren = TypNichtStoeren(solangeGedimmt = solangeGedimmt)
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

    /** Kein Typ, keine feste Zeile mit einem Schalter von „Nicht stoeren“. */
    private val ohneSchalter = ShiftConfig(definitions = emptyList())

    /** Echter Dimmer und echtes DND auf demselben Typ-Bestand, denselben Spannen und DEMSELBEN Store. */
    private fun dnd(
        eigene: EigeneWeckerStore,
        config: ShiftConfig = ohneSchalter,
        spannen: List<ShiftSpan> = emptyList()
    ): DndScheduleUseCase {
        val repo = mock<IShiftConfigRepository>()
        val prefs = mock<DimOverlayPrefs>()
        val alarme = mock<IAlarmUseCase>()
        val spanStore = mock<ShiftSpanStore>()
        val pause = mock<MasterPausePrefs>()
        runBlocking {
            whenever(repo.getCurrentShiftConfig()).thenReturn(Result.success(config))
            whenever(prefs.warmthNow()).thenReturn(40)
            // Der Alarm-Bestand ist bewusst LEER: das Fenster endet am Weckzeitpunkt des Vorkommens,
            // den die Zeitleiste auch ohne gestellten Wecker kennt.
            whenever(alarme.getAllAlarms()).thenReturn(Result.success(emptyList<AlarmInfo>()))
            whenever(spanStore.spansNow()).thenReturn(Result.success(spannen))
            whenever(pause.pausedNow()).thenReturn(false)
        }
        val dimmer = DimScheduleUseCase(
            mock<Context>(), alarme, spanStore, keineFreienTage(), repo, prefs, mock<DimCorrectionNotifier>(), pause,
            TageslichtQuelle.OHNE, eigeneWeckerStore = eigene
        )
        return DndScheduleUseCase(
            mock<Context>(), spanStore, keineFreienTage(), dimmer, mock<DndPrefs>(), pause, repo,
            eigeneWeckerStore = eigene
        )
    }

    private fun dienstTyp(name: String, solangeGedimmt: Boolean) = ShiftDefinition(
        id = name, name = name, keywords = listOf(name), alarmTime = LocalTime.of(5, 0),
        dimmen = TypDimmen().mitFenster(listOf(nachtDavor(21, 50))),
        nichtStoeren = TypNichtStoeren(solangeGedimmt = solangeGedimmt)
    )

    private fun dienst(name: String, tag: LocalDate, weckStunde: Int) = ShiftSpan(
        shiftName = name, startTime = um(tag, weckStunde + 1), endTime = um(tag, 15), alarmTriggerTime = um(tag, weckStunde)
    )

    @Test
    fun `a - kein Typ hat den Schalter, der eigene Wecker schon - Nicht stoeren Montag 22 Uhr bis Dienstag 06_30, mittwochs nicht`() = runTest {
        val fenster = dnd(storeMit(listOf(dienstagsWecker()))).fensterJetzt()

        val amDienstag = fenster.filter { tagVon(it.range.last) == dienstag }
        assertEquals(listOf(um(montag, 22)..um(dienstag, 6, 30)), amDienstag.map { it.range })
        assertTrue("folgt dem Dimmer, kein Kalendereintrag-Fenster", fenster.all { it.quelle == DndQuelle.FOLGT_DIMMER })
        assertTrue(
            "Kein Fenster endet an einem anderen Tag als einem Dienstag: $fenster",
            fenster.all { tagVon(it.range.last).dayOfWeek == DayOfWeek.TUESDAY }
        )
        assertTrue(
            "Mittwochs nichts: weder in der Nacht davor noch am Abend",
            fenster.none { tagVon(it.range.first) == mittwoch || tagVon(it.range.last) == mittwoch }
        )
    }

    @Test
    fun `b - ein inaktiver eigener Wecker schaltet nichts, und die Kette bestellt sich ab`() = runTest {
        val uc = dnd(storeMit(listOf(dienstagsWecker(aktiv = false))))

        assertEquals(emptyList<DndFenster>(), uc.fensterJetzt())
        assertNull(uc.computeNextTransition(System.currentTimeMillis()))
    }

    @Test
    fun `c - Lesefehler der eigenen Wecker - keine Fenster, aber 15-min-Retry statt Abbestellen`() = runTest {
        // Vor der Entsperrung und bei einem unlesbaren Eintrag: beides ein Fehler des Stores, nie
        // "keine eigenen Wecker" - sonst bestellte sich die Kette ab, obwohl ein Schalter an sein kann.
        val faelle = mapOf(
            "vor der Entsperrung" to storeMit(listOf(dienstagsWecker()), entsperrt = false),
            "unlesbarer Eintrag" to storeRoh("[{\"kaputt\": true}]")
        )
        for ((fall, store) in faelle) {
            val uc = dnd(store)
            val jetzt = System.currentTimeMillis()
            assertEquals(fall, emptyList<DndFenster>(), uc.fensterJetzt())
            assertEquals(fall, DndScheduleUseCase.fallbackTick(jetzt, alarmReadFailed = true, anySourceEnabled = true), uc.computeNextTransition(jetzt))
        }
    }

    @Test
    fun `d - einmaliger eigener Wecker mit Schalter jenseits des Horizonts - die Kette bestellt sich nicht ab`() = runTest {
        val spaeter = dienstagsWecker().copy(datum = heute.plusDays(60), wochentage = emptySet())
        val uc = dnd(storeMit(listOf(spaeter)))
        val jetzt = System.currentTimeMillis()

        assertEquals(emptyList<DndFenster>(), uc.fensterJetzt())
        assertEquals(DndScheduleUseCase.fallbackTick(jetzt, alarmReadFailed = false, anySourceEnabled = true), uc.computeNextTransition(jetzt))
    }

    @Test
    fun `e - Ueberschneidung mit einem Dienst - es zaehlt der Schalter des Eintrags, der die Nacht stellt`() = runTest {
        suspend fun dndAmDienstag(typSchalter: Boolean, weckStunde: Int, eigenerSchalter: Boolean) =
            dnd(
                storeMit(listOf(dienstagsWecker(solangeGedimmt = eigenerSchalter))),
                ShiftConfig(definitions = listOf(dienstTyp("F", solangeGedimmt = typSchalter))),
                listOf(dienst("F", dienstag, weckStunde))
            ).fensterJetzt().filter { tagVon(it.range.last) == dienstag }.map { it.range }

        // F weckt FRUEHER (05:00) und stellt die Nacht (bestehende Vorrangregel des Resolvers); F hat den
        // Schalter nicht -> kein "Nicht stoeren", obwohl der eigene Wecker ihn an hat.
        assertEquals(emptyList<LongRange>(), dndAmDienstag(typSchalter = false, weckStunde = 5, eigenerSchalter = true))

        // F weckt SPAETER (07:00): der eigene Wecker stellt die Nacht, sein Schalter zaehlt - seine Nacht
        // davor bis 06:30.
        assertEquals(
            listOf(um(montag, 22)..um(dienstag, 6, 30)),
            dndAmDienstag(typSchalter = false, weckStunde = 7, eigenerSchalter = true)
        )

        // Gegenprobe: der eigene Wecker stellt die Nacht OHNE Schalter - auch der Schalter von F schaltet
        // dann nichts (F dimmt in dieser Nacht nicht).
        assertEquals(emptyList<LongRange>(), dndAmDienstag(typSchalter = true, weckStunde = 7, eigenerSchalter = false))
    }

    @Test
    fun `Tagesbaender zeigen das Nicht-stoeren-Fenster eines eigenen Weckers wie der Tick`() {
        val eingabe = TagesbandEingabe(
            typen = Quelle.Bekannt(ohneSchalter),
            spannen = Quelle.Bekannt(emptyList()),
            wecker = Quelle.Bekannt(emptyList()),
            licht = Quelle.Bekannt(LichtQuelle(konfiguriert = false, regeln = emptyList()) { _, _, _, _ -> null }),
            zone = zone,
            eigeneWecker = Quelle.Bekannt(listOf(dienstagsWecker()))
        )

        val band = baender(eingabe, um(montag, 0), um(mittwoch.plusDays(1), 0))

        val nichtStoeren = band.stuecke.filter { it.spur == Spur.NICHT_STOEREN }.map { it.von..it.bis }
        assertEquals(listOf(um(montag, 22)..um(dienstag, 6, 30)), nichtStoeren)
    }
}
