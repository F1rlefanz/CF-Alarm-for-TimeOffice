package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.di.state.CalendarStateHolder
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimRuleRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.dnd.DndPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.error.ErrorHandler
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.repository.interfaces.HueConfiguration
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.repository.interfaces.IHueConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.HueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypNichtStoeren
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Quelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Spur
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Tagesband
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterAbbildung
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterForm
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimWann
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.TagesleisteTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IShiftUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Die Tagesbaender des Bereichs „Wecker“ bekommen die Liste der eigenen Wecker (Umbau #311).
 *
 * Gerechnet wird seit #293 (`TagesbandEingabe.eigeneWecker`); hier geht es um die QUELLE: der Weg
 * `EigeneWeckerStore` -> `ShiftViewModel.tagesbandQuellen` -> `TagesbandQuellen.alsEingabe` ->
 * `baenderFuerTage`. Die reine `baender()`-Rechnung war vorher schon gruen und beweist hier nichts -
 * ohne die Verdrahtung bekamen die Baender immer die Standard-Liste (leer), und alle drei Faelle unten
 * waeren rot.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TagesbandEigeneWeckerTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val montag = LocalDate.of(2027, 1, 11)
    private val dienstag = montag.plusDays(1)
    private val mittwoch = dienstag.plusDays(1)

    private fun ms(tag: LocalDate, stunde: Int, minute: Int = 0): Long =
        tag.atTime(stunde, minute).atZone(zone).toInstant().toEpochMilli()

    private fun fenster(wann: DimWann, von: Int, bis: Int, prozent: Int, beimWecker: Boolean) =
        DimFensterForm(wann, von, bis, prozent, beimWecker).let { TypDimmFenster(DimFensterAbbildung.zuFenster(it), it.prozent) }

    /** Der eigene Wecker der Abnahme: dienstags 06:30, „Nacht davor 22:00 bis Wecker, 30 %“, „Solange gedimmt wird“. */
    private fun training(aktiv: Boolean = true) = EigenerWecker(
        id = "11111111-2222-4333-8444-555555555555",
        name = "Training",
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.TUESDAY),
        aktiv = aktiv,
        dimmen = TypDimmen().mitFenster(listOf(fenster(DimWann.NACHT_DAVOR, 22 * 60, 8 * 60, 30, beimWecker = true))),
        nichtStoeren = TypNichtStoeren(solangeGedimmt = true)
    )

    /** Ein Typ mit „Abend danach 20:00 bis 02:00, 50 %“ - ueberlappt die Nacht des eigenen Weckers ab 22:00. */
    private val spaetdienst = ShiftDefinition(
        id = "spaet", name = "Spätdienst", keywords = listOf("Spätdienst"), alarmTime = LocalTime.of(14, 0),
        dimmen = TypDimmen().mitFenster(listOf(fenster(DimWann.ABEND_DANACH, 20 * 60, 2 * 60, 50, beimWecker = false)))
    ).mitKategorie(ShiftKategorie.DIENST)

    private val spaetSpanne = ShiftSpan("Spätdienst", ms(montag, 15), ms(montag, 23), ms(montag, 14))

    /** Ein Speicher-DataStore, der seine Lesungen zaehlt (eine Lesung = ein Zugriff auf `data`). */
    private class ZaehlenderStore(initial: Preferences) : DataStore<Preferences> {
        private val zustand = MutableStateFlow(initial)
        var lesungen = 0
        override val data: Flow<Preferences> get() { lesungen++; return zustand }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(zustand.value).also { zustand.value = it }
    }

    private class Welt(val store: EigeneWeckerStore, val speicher: ZaehlenderStore) {
        /** Der Alarm-Bestand als Ausloeser: jeder neue Wert laesst `tagesbandQuellen` neu lesen. */
        val bestand = MutableSharedFlow<List<AlarmInfo>>(replay = 1).also { it.tryEmit(emptyList()) }
        lateinit var vm: ShiftViewModel
    }

    private fun welt(
        eigene: List<EigenerWecker> = emptyList(),
        roh: String? = null,
        entsperrt: Boolean = true,
        config: ShiftConfig = ShiftConfig(definitions = emptyList()),
        spannen: List<ShiftSpan> = emptyList()
    ): Welt {
        val anfang = roh ?: EigeneWeckerFormat.schreibe(eigene)
        val speicher = ZaehlenderStore(mutablePreferencesOf(EigeneWeckerStore.KEY to anfang))
        val w = Welt(EigeneWeckerStore(speicher, { entsperrt }), speicher)

        val shiftUseCase = mock<IShiftUseCase>()
        whenever(shiftUseCase.shiftConfig).thenReturn(MutableStateFlow(config))
        shiftUseCase.stub {
            onBlocking { getCurrentShiftConfig() } doAnswer { Result.success(config) }
            on { saveShiftConfig(any()) } doReturn Result.success(Unit)
            on { recognizeShiftsInEvents(any()) } doReturn Result.success(emptyList())
        }
        val alarmUseCase = mock<IAlarmUseCase>()
        whenever(alarmUseCase.activeAlarms).thenReturn(w.bestand)
        alarmUseCase.stub { onBlocking { getAllAlarms() } doReturn Result.success(emptyList<AlarmInfo>()) }
        val overlay = mock<DimOverlayPrefs>()
        whenever(overlay.warmth).thenReturn(flowOf(40))
        val hue = mock<IHueConfigRepository>()
        whenever(hue.getConfiguration()).thenReturn(flowOf(HueConfiguration()))
        hue.stub { onBlocking { bridgeEingerichtetOderFehler() } doReturn Result.success(false) }
        val spanStore = mock<ShiftSpanStore>()
        spanStore.stub { onBlocking { spansNow() } doReturn Result.success(spannen) }

        w.vm = ShiftViewModel(
            shiftUseCase = shiftUseCase,
            alarmUseCase = alarmUseCase,
            calendarStateHolder = CalendarStateHolder(),
            errorHandler = mock<ErrorHandler>(),
            dimRuleUseCase = dagger.Lazy { DimRuleUseCase(mock<DimRuleRepository>()) },
            hueRuleUseCase = dagger.Lazy { mock<HueRuleUseCase>() },
            armierer = mock<ZeitkettenArmierer>(),
            dndPrefs = dagger.Lazy { mock<DndPrefs>() },
            shiftSpanStore = dagger.Lazy { spanStore },
            dimOverlayPrefs = dagger.Lazy { overlay },
            hueConfigRepository = dagger.Lazy { hue },
            eigeneWeckerStore = w.store
        )
        return w
    }

    private fun TestScope.lese(w: Welt): TagesbandQuellen {
        backgroundScope.launch { w.vm.tagesbandQuellen.collect { } }
        runCurrent()
        advanceUntilIdle()
        val stand = w.vm.tagesbandQuellen.value
        assertNotNull("Nach dem Lesen muss ein Stand vorliegen", stand)
        return stand!!
    }

    /** Der Weg der Oberflaeche: `alsEingabe` wie in `WeckerTabContent`, dann die Baender der drei Tage. */
    private fun baender(q: TagesbandQuellen): Map<LocalDate, Tagesband> =
        baenderFuerTage(listOf(montag, dienstag, mittwoch), q.alsEingabe(zone, emptySet(), emptyList()))

    private fun Tagesband.dimmen() = balken.filter { it.spur == Spur.DIMMEN }.map { it.vonMin to it.bisMin }

    @Test
    fun `ein eigener Wecker mit Nacht davor erscheint als Dimm-Abschnitt im Band seines Tages`() = runTest(dispatcher) {
        val q = lese(welt(eigene = listOf(training())))
        assertEquals(Quelle.Bekannt(listOf(training())), q.eigeneWecker)

        val tage = baender(q)

        // Dienstag 06:30 weckt, die Nacht davor beginnt Montag 22:00 und laeuft bis zum Wecker.
        assertEquals(listOf(22 * 60 to 24 * 60), tage.getValue(montag).dimmen())
        assertEquals(listOf(0 to 6 * 60 + 30), tage.getValue(dienstag).dimmen())
        assertEquals(emptyList<Pair<Int, Int>>(), tage.getValue(mittwoch).dimmen())
        assertTrue(
            "Der Beginn nennt den Wecker beim Namen",
            tage.getValue(montag).ereignisse.any { it.text == "Dimmen beginnt – 30 % (Training)" }
        )
        // „Solange gedimmt wird“ folgt demselben Fenster.
        assertEquals(
            listOf(22 * 60 to 24 * 60),
            tage.getValue(montag).balken.filter { it.spur == Spur.NICHT_STOEREN }.map { it.vonMin to it.bisMin }
        )
        assertTrue("Nichts ist unlesbar", tage.values.all { it.nichtLesbar.isEmpty() })
    }

    @Test
    fun `ueberschneidet sich der eigene Wecker mit einem Typ, steht der Konflikt mit dem Namen des Weckers da`() = runTest(dispatcher) {
        val q = lese(
            welt(
                eigene = listOf(training()),
                config = ShiftConfig(definitions = listOf(spaetdienst)),
                spannen = listOf(spaetSpanne)
            )
        )

        val konflikt = baender(q).getValue(montag).konflikte.single()

        assertEquals("Der Konflikt beginnt, wo die Nacht des Weckers beginnt", 22 * 60, konflikt.vonMin)
        assertTrue(konflikt.text, "„Training“" in konflikt.text && "„Spätdienst“" in konflikt.text)
        assertTrue(konflikt.text, "Es gilt das stärkere: „Spätdienst“ mit 50 %." in konflikt.text)
    }

    @Test
    fun `ein unlesbarer Store ergibt Gerade nicht lesbar fuer Dimmen und Nicht stoeren - nie ein leeres Band`() = runTest(dispatcher) {
        // Beide Formen des Lesefehlers: ein kaputter Eintrag und der Store vor der ersten Entsperrung.
        val faelle = listOf(
            "kaputter Eintrag" to welt(
                roh = "{das ist keine Liste", config = ShiftConfig(definitions = listOf(spaetdienst)), spannen = listOf(spaetSpanne)
            ),
            "vor der Entsperrung" to welt(
                eigene = listOf(training()), entsperrt = false,
                config = ShiftConfig(definitions = listOf(spaetdienst)), spannen = listOf(spaetSpanne)
            )
        )
        for ((fall, w) in faelle) {
            val q = lese(w)
            assertEquals(fall, Quelle.Unbekannt, q.eigeneWecker)

            val montagsBand = baender(q).getValue(montag)

            assertTrue(fall, Spur.DIMMEN in montagsBand.nichtLesbar && Spur.NICHT_STOEREN in montagsBand.nichtLesbar)
            assertTrue(
                "$fall: der Satz kommt aus derselben Funktion wie bei der Tagesleiste",
                TagesleisteTexte.nichtLesbar(montagsBand.nichtLesbar).startsWith("Gerade nicht lesbar: ")
            )
            assertEquals("$fall: kein Dimm-Balken, der „kein Dimmen“ behauptete", emptyList<Pair<Int, Int>>(), montagsBand.dimmen())
            // Der Dienst bleibt im Band: nur die Spuren, die an der Quelle haengen, fallen aus.
            assertTrue(fall, montagsBand.balken.any { it.spur == Spur.EINTRAG })
            assertTrue(fall, Spur.EINTRAG !in montagsBand.nichtLesbar)
        }
    }

    @Test
    fun `der Store wird erst beim Abo gelesen, und der Bestandswechsel einer Anlage liest ihn neu`() = runTest(dispatcher) {
        val w = welt()
        runCurrent()
        assertEquals("Das Bauen des ViewModels fasst den Store nicht an", 0, w.speicher.lesungen)

        val vorher = lese(w)
        assertEquals(Quelle.Bekannt(emptyList<EigenerWecker>()), vorher.eigeneWecker)
        assertEquals(emptyList<Pair<Int, Int>>(), baender(vorher).getValue(dienstag).dimmen())

        // Wie `EigeneWeckerUseCase.anlegen`: erst der Store, dann der Abgleich, der den Bestand aendert.
        w.store.hinzufuegen(training()).getOrThrow()
        w.bestand.tryEmit(emptyList())
        advanceUntilIdle()

        val nachher = w.vm.tagesbandQuellen.value!!
        assertEquals(Quelle.Bekannt(listOf(training())), nachher.eigeneWecker)
        assertEquals(listOf(0 to 6 * 60 + 30), baender(nachher).getValue(dienstag).dimmen())

        // Ausschalten (aktivSetzen / Loeschen schreiben den Eintrag zuerst ausgeschaltet): kein Dimmen mehr.
        w.store.aendern(training(aktiv = false)).getOrThrow()
        w.bestand.tryEmit(emptyList())
        advanceUntilIdle()

        assertEquals(emptyList<Pair<Int, Int>>(), baender(w.vm.tagesbandQuellen.value!!).getValue(dienstag).dimmen())
    }

    @Test
    fun `nur Dimmen und Nicht stoeren geaendert, Bestand gleich - die Baender rechnen sofort mit dem neuen Stand`() = runTest(dispatcher) {
        // #317: die Seite „Eigener Wecker“ speichert bei gleicher Weckzeit nur Dimmen und „Nicht stören“.
        // Der Alarm-Bestand aendert sich dabei nicht; frueher las erst der naechste Bestandswechsel neu.
        val w = welt(eigene = listOf(training()))
        val vorher = baender(lese(w)).getValue(montag)
        // Vorbedingung: das alte Fenster (Nacht davor ab 22:00, „Solange gedimmt wird“) steht im Band.
        assertEquals(listOf(22 * 60 to 24 * 60), vorher.dimmen())
        assertEquals(listOf(22 * 60 to 24 * 60), vorher.balken.filter { it.spur == Spur.NICHT_STOEREN }.map { it.vonMin to it.bisMin })

        // Wie `EigeneWeckerViewModel.aendern`: gleiche Weckzeit, Dimmen ab 23:00 mit 60 %, „Nicht stören“ aus.
        // Bewusst KEIN `w.bestand.tryEmit` - genau das unterscheidet diesen Fall vom Fall darueber.
        val geaendert = training().copy(
            dimmen = TypDimmen().mitFenster(listOf(fenster(DimWann.NACHT_DAVOR, 23 * 60, 8 * 60, 60, beimWecker = true))),
            nichtStoeren = TypNichtStoeren()
        )
        w.store.aendern(geaendert).getOrThrow()
        advanceUntilIdle()

        val nachher = w.vm.tagesbandQuellen.value!!
        assertEquals(Quelle.Bekannt(listOf(geaendert)), nachher.eigeneWecker)
        val montagsBand = baender(nachher).getValue(montag)
        assertEquals(listOf(23 * 60 to 24 * 60), montagsBand.dimmen())
        assertTrue(
            "Der Beginn nennt die neue Staerke",
            montagsBand.ereignisse.any { it.text == "Dimmen beginnt – 60 % (Training)" }
        )
        assertEquals(
            "„Nicht stören“ ist aus - kein Balken mehr",
            emptyList<Pair<Int, Int>>(),
            montagsBand.balken.filter { it.spur == Spur.NICHT_STOEREN }.map { it.vonMin to it.bisMin }
        )
    }

    @Test
    fun `am Store vorbei geschrieben gibt es kein Signal - der naechste Bestandswechsel holt es nach`() = runTest(dispatcher) {
        // Bewusst gelassen (#317): wer den Schluessel am Store vorbei schreibt (etwa der Konfigurations-Import),
        // loest das Signal nicht aus. Der ZWEITE Ausloeser, der Alarm-Bestand, liest dann neu - ohne ihn
        // bliebe der alte Stand bis zum naechsten Abo stehen.
        val w = welt(eigene = listOf(training()))
        assertEquals(listOf(0 to 6 * 60 + 30), baender(lese(w)).getValue(dienstag).dimmen())

        w.speicher.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[EigeneWeckerStore.KEY] = EigeneWeckerFormat.schreibe(listOf(training(aktiv = false)))
            }
        }
        advanceUntilIdle()
        assertEquals("Ohne Signal noch der alte Stand", Quelle.Bekannt(listOf(training())), w.vm.tagesbandQuellen.value!!.eigeneWecker)

        w.bestand.tryEmit(emptyList())
        advanceUntilIdle()

        val nachher = w.vm.tagesbandQuellen.value!!
        assertEquals(Quelle.Bekannt(listOf(training(aktiv = false))), nachher.eigeneWecker)
        assertEquals(emptyList<Pair<Int, Int>>(), baender(nachher).getValue(dienstag).dimmen())
    }
}
