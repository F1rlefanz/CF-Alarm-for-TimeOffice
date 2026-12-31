package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.eigenerwecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerVerwaltung
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.VorgangsErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.eigeneShiftId
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.lichtMangel
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.connection.HueBridgeConnectionManager
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.BridgeConnectionInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.DiscoveryStatus
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.ActionType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueLightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueRuleModus
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueTimeRange
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.SunriseConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.TargetType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.modus
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.scheduling.HueSmartScheduler
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.HueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueBridgeUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueLightUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.ITageslichtRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.HueRuleFormState
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.RegelEditorZiel
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.toFormState
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.toRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.BridgeStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtAbschnittLogik
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtFuss
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerListe
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.HueViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.naechsteWeckzeitFuerEigenen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Umbau #297 (SPEC E8, E12; BILDSCHIRME B4s): „Licht (Hue)“ auf der Seite eines eigenen Weckers.
 *
 * Gemessen wird, was die Seite und der Editor wirklich benutzen - nicht eine Nachbildung: [RegelEditorZiel] (woher der
 * Editor die Regel holt und wohin er sie schreibt), [WeckerLichtWege] (die Schreibwege der Karte), die Karte
 * [LichtAbschnittLogik.karteEigenerWecker] und das [HueViewModel]. Geschrieben wird in einen In-Memory-Ersatz der
 * Wecker-Verwaltung ([Verwaltung]); die Pruefung der Regel selbst (`lichtMangel`) gehoert zu #294.
 */
@OptIn(ExperimentalCoroutinesApi::class) // Dispatchers.setMain/resetMain, advanceUntilIdle
class EigenerWeckerLichtTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val weckerId = "11111111-2222-4333-8444-555555555555"

    private fun wecker(licht: TypLicht = TypLicht(), name: String = "Training") = EigenerWecker(
        id = weckerId,
        name = name,
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.TUESDAY),
        licht = licht
    )

    private fun regel(id: String, name: String = "Licht $id", an: Boolean = true) =
        HueSchedule(id = id, name = name, shiftPattern = "", timeRanges = emptyList(), enabled = an)

    /** Wie `EigeneWeckerUseCase`: Upsert ueber die Regel-id, `shiftPattern` = Weckername; `aendern` ersetzt ALLES. */
    private class Verwaltung(var bestand: List<EigenerWecker>) : EigeneWeckerVerwaltung {
        var lichtFehler: String? = null
        val lichtAufrufe = mutableListOf<String>()

        override suspend fun lesen() = Result.success(bestand)
        override suspend fun anlegen(entwurf: EigenerWecker) = VorgangsErgebnis.Erledigt()
        override suspend fun aktivSetzen(id: String, aktiv: Boolean) = VorgangsErgebnis.Erledigt()
        override suspend fun loeschen(id: String) = VorgangsErgebnis.Erledigt()

        override suspend fun aendern(wecker: EigenerWecker): VorgangsErgebnis {
            bestand = bestand.map { if (it.id == wecker.id) wecker else it }
            return VorgangsErgebnis.Erledigt()
        }

        override suspend fun lichtregelSpeichern(weckerId: String, regel: HueSchedule): VorgangsErgebnis {
            lichtAufrufe += "speichern $weckerId ${regel.id}"
            lichtFehler?.let { return VorgangsErgebnis.Fehler(it) }
            val vorher = bestand.firstOrNull { it.id == weckerId } ?: return VorgangsErgebnis.Fehler("weg")
            val neu = regel.copy(shiftPattern = vorher.name)
            val alt = vorher.licht.regeln
            val regeln = if (alt.any { it.id == neu.id }) alt.map { if (it.id == neu.id) neu else it } else alt + neu
            bestand = bestand.map { if (it.id == weckerId) it.copy(licht = it.licht.mitRegeln(regeln)) else it }
            return VorgangsErgebnis.Erledigt()
        }

        override suspend fun lichtregelLoeschen(weckerId: String, regelId: String): VorgangsErgebnis {
            lichtAufrufe += "loeschen $weckerId $regelId"
            lichtFehler?.let { return VorgangsErgebnis.Fehler(it) }
            val vorher = bestand.firstOrNull { it.id == weckerId } ?: return VorgangsErgebnis.Fehler("weg")
            val regeln = vorher.licht.regeln.filterNot { it.id == regelId }
            bestand = bestand.map { if (it.id == weckerId) it.copy(licht = it.licht.mitRegeln(regeln)) else it }
            return VorgangsErgebnis.Erledigt()
        }
    }

    private class Fixture(val hue: HueViewModel, val ruleUseCase: IHueRuleUseCase, val verwaltung: Verwaltung)

    private fun fixture(vararg bestand: EigenerWecker): Fixture {
        val bridgeUseCase = mock<IHueBridgeUseCase>()
        whenever(bridgeUseCase.getDiscoveryStatus()).thenReturn(emptyFlow<DiscoveryStatus>())
        bridgeUseCase.stub { on { getBridgeConnectionInfo() } doReturn Result.success(BridgeConnectionInfo(isConnected = false)) }
        val connectionManager = mock<HueBridgeConnectionManager>()
        whenever(connectionManager.connectionStatus).thenReturn(
            MutableStateFlow<HueBridgeConnectionManager.ConnectionState>(HueBridgeConnectionManager.ConnectionState.DISCONNECTED)
        )
        val ruleUseCase = mock<IHueRuleUseCase>()
        ruleUseCase.stub {
            on { getAllRules() } doReturn Result.success(emptyList())
            on { updateRule(any()) } doReturn Result.success(regel("typ"))
            on { deleteRule(any()) } doReturn Result.success(Unit)
        }
        val verwaltung = Verwaltung(bestand.toList())
        val hue = HueViewModel(
            hueBridgeUseCase = bridgeUseCase,
            hueLightUseCase = mock<IHueLightUseCase>(),
            hueRuleUseCase = ruleUseCase,
            hueBridgeConnectionManager = connectionManager,
            hueSmartScheduler = mock<HueSmartScheduler>(),
            alarmUseCase = mock<IAlarmUseCase> { on { activeAlarms } doReturn MutableStateFlow(emptyList<AlarmInfo>()) },
            tageslichtRepository = mock<ITageslichtRepository>(),
            eigeneWecker = verwaltung
        )
        return Fixture(hue, ruleUseCase, verwaltung)
    }

    // ---- Der Editor schreibt an den Wecker (Abnahme: „speichert die Regel an diesem Wecker“) ----------------

    @Test
    fun `Speichern im Editor am eigenen Wecker schreibt ueber die Kennung - nie ueber den Typ`() = runTest {
        val f = fixture(wecker())
        var zurueck = 0

        RegelEditorZiel.Wecker(wecker()).speichere(f.hue, regel("r1"), nachErfolg = { zurueck++ })
        advanceUntilIdle()

        assertEquals(listOf("speichern $weckerId r1"), f.verwaltung.lichtAufrufe)
        assertEquals(listOf("r1"), f.verwaltung.bestand.single().licht.regeln.map { it.id })
        // Der Typ-Weg (Name -> erster Typ dieses Namens) wird nicht beruehrt: ein gleichnamiger Typ bekaeme die Regel.
        verify(f.ruleUseCase, never()).updateRule(any())
        assertEquals("zurueck erst nach dem Schreiben, genau einmal", 1, zurueck)
        assertNull(f.hue.uiState.value.error)
    }

    @Test
    fun `ein abgelehntes Speichern haelt den Editor offen und zeigt den Grund`() = runTest {
        val f = fixture(wecker())
        f.verwaltung.lichtFehler = "Die Lichtregel wurde nicht gespeichert: Name fehlt"
        var zurueck = 0

        RegelEditorZiel.Wecker(wecker()).speichere(f.hue, regel("r1"), nachErfolg = { zurueck++ })
        advanceUntilIdle()

        assertEquals("kein Rueckweg bei einem Fehlschlag", 0, zurueck)
        assertEquals("Die Lichtregel wurde nicht gespeichert: Name fehlt", f.hue.uiState.value.error)
        assertTrue(f.verwaltung.bestand.single().licht.regeln.isEmpty())
    }

    @Test
    fun `am Typ schreibt der Editor weiter ueber den Typnamen und nicht an einen Wecker`() = runTest {
        val f = fixture(wecker())
        var zurueck = 0
        val typ = ShiftDefinition(id = "typ-1", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))

        RegelEditorZiel.Typ(typ).speichere(f.hue, regel("r1"), nachErfolg = { zurueck++ })
        advanceUntilIdle()

        verify(f.ruleUseCase).updateRule(any())
        assertEquals(emptyList<String>(), f.verwaltung.lichtAufrufe)
        assertEquals(1, zurueck)
    }

    // ---- Der Editor holt die Regel aus dem Wecker, nicht aus den Typen -------------------------------

    @Test
    fun `Bearbeiten laedt die Regel aus dem Wecker - die Typen kennen sie nicht`() = runTest {
        val w = wecker(TypLicht().mitRegeln(listOf(regel("r1", name = "Rampe"), regel("r2"))))
        val f = fixture(w)

        RegelEditorZiel.Wecker(w).ladeRegel(f.hue, "r2")

        assertEquals("r2", f.hue.uiState.value.editingRule?.id)
        // Ein Formular zur Regel hat den Weckernamen als „Schicht“ - wie die Laufzeit (`eigeneLichtRegeln`).
        assertEquals("Training", f.hue.uiState.value.editingRule?.shiftPattern)
        verify(f.ruleUseCase, never()).getRule(any())
    }

    @Test
    fun `eine Regel, die der Wecker nicht traegt, ist ein sichtbarer Fehler - kein leeres Formular`() = runTest {
        val w = wecker(TypLicht().mitRegeln(listOf(regel("r1"))))
        val f = fixture(w)

        RegelEditorZiel.Wecker(w).ladeRegel(f.hue, "gibt-es-nicht")

        assertNull(f.hue.uiState.value.editingRule)
        assertNotNull(f.hue.uiState.value.error)
    }

    @Test
    fun `die erste neue Regel eines Weckers ist Licht an zum Wecker - kein Sonnenaufgang vor dem Wecker`() {
        // Die Vorab-Rampe kennt eigene Wecker nicht (#313): „30 min vor Wecker“ wuerde etwas versprechen, das nicht laeuft.
        val leer = RegelEditorZiel.Wecker(wecker()).anfangsFormular(neueRegel = true)
        assertEquals("Licht an zum Wecker", leer.name)
        assertEquals(HueRuleModus.MANUELL, leer.modus)
        assertTrue(leer.on)
        assertEquals("Training", leer.shiftPattern)

        // Am Typ bleibt die erste Regel der Sonnenaufgang (unveraendert).
        val typ = ShiftDefinition(id = "typ-1", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))
        assertEquals(HueRuleModus.SONNENAUFGANG, RegelEditorZiel.Typ(typ).anfangsFormular(neueRegel = true).modus)
    }

    @Test
    fun `die Vorschau nennt keine Schicht fuer einen Wecker - am Typ bleibt sie`() {
        val form = HueRuleFormState(shiftPattern = "Training")
        assertEquals("", RegelEditorZiel.Wecker(wecker()).fuerVorschau(form).shiftPattern)
        val typ = ShiftDefinition(id = "typ-1", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))
        assertEquals("Training", RegelEditorZiel.Typ(typ).fuerVorschau(form).shiftPattern)
    }

    // ---- Der naechste Wecker fuer das Tageslicht-Urteil: ueber die Kennung ---------------------------------

    @Test
    fun `der naechste Wecker wird ueber die Kennung gefunden - ein gleichnamiger Typ zaehlt nicht`() {
        fun alarm(shiftId: String, name: String, zeit: Long, aktiv: Boolean = true) =
            AlarmInfo(
                id = shiftId.hashCode(), shiftId = shiftId, shiftName = name, triggerTime = zeit,
                formattedTime = "", isActive = aktiv
            )
        val tag = LocalDate.of(2027, 1, 5)
        val alarme = listOf(
            alarm("typ-training", "Training", zeit = 1_500),
            alarm(eigeneShiftId("99999999-2222-4333-8444-555555555555", tag), "Training (Manuell)", zeit = 1_200),
            alarm(eigeneShiftId(weckerId, tag.plusDays(7)), "Training (Manuell)", zeit = 3_000),
            alarm(eigeneShiftId(weckerId, tag), "Training (Manuell)", zeit = 2_000),
            alarm(eigeneShiftId(weckerId, tag.minusDays(7)), "Training (Manuell)", zeit = 100),
            alarm(eigeneShiftId(weckerId, tag.plusDays(1)), "Training (Manuell)", zeit = 2_500, aktiv = false)
        )
        // 100 liegt vor „jetzt“, 2500 ist nicht aktiv, 1200 gehoert einem anderen Wecker, 1500 einem Typ.
        assertEquals(2_000L, naechsteWeckzeitFuerEigenen(alarme, weckerId, jetzt = 500))
        assertNull(naechsteWeckzeitFuerEigenen(alarme, weckerId, jetzt = 5_000))
        assertNull(naechsteWeckzeitFuerEigenen(alarme, "", jetzt = 0))
    }

    // ---- Die Karte „Licht (Hue)“ ------------------------------------------------------------------------

    @Test
    fun `die Karte zeigt die Regeln des Weckers, jede bedienbar und entfernbar, mit + Lichtregel hinzufuegen`() {
        val w = wecker(TypLicht().mitRegeln(listOf(regel("r1"), regel("r2", an = false))))

        val karte = LichtAbschnittLogik.karteEigenerWecker(w, BridgeStand.EINGERICHTET, emptyList())

        assertEquals(listOf("r1", "r2"), karte.zeilen.map { it.regel.id })
        assertTrue(karte.zeilen.all { it.bedienbar && it.entfernbar })
        assertFalse(karte.ausgegraut)
        assertEquals(LichtFuss.HINZU, karte.fuss)
    }

    @Test
    fun `ohne eingerichtete Bridge steht der Hinweis wie am Typ - kein Hinzufuegen`() {
        val w = wecker(TypLicht().mitRegeln(listOf(regel("r1"))))
        assertEquals(LichtFuss.OHNE_BRIDGE, LichtAbschnittLogik.karteEigenerWecker(w, BridgeStand.NICHT_EINGERICHTET, emptyList()).fuss)
        assertEquals(LichtFuss.BRIDGE_NICHT_LESBAR, LichtAbschnittLogik.karteEigenerWecker(w, BridgeStand.NICHT_LESBAR, emptyList()).fuss)
        assertEquals(LichtFuss.WIRD_GELESEN, LichtAbschnittLogik.karteEigenerWecker(w, BridgeStand.WIRD_GELESEN, emptyList()).fuss)
        // Die Regeln stehen trotzdem da: sie lassen sich entfernen, auch wenn die Bridge fehlt.
        assertEquals(1, LichtAbschnittLogik.karteEigenerWecker(w, BridgeStand.NICHT_EINGERICHTET, emptyList()).zeilen.size)
    }

    @Test
    fun `an der Hoechstzahl ist Hinzufuegen gesperrt und der Satz nennt den Wecker - wortgleich zur Ablehnung`() {
        val voll = wecker(TypLicht().mitRegeln((1..LichtAbschnittLogik.HOECHSTZAHL).map { regel("r$it") }))
        assertEquals(LichtFuss.HOECHSTZAHL, LichtAbschnittLogik.karteEigenerWecker(voll, BridgeStand.EINGERICHTET, emptyList()).fuss)

        // Dieselbe Zahl und derselbe Wortlaut wie die Ablehnung beim Speichern (#294): echte `lichtMangel`-Antwort.
        assertEquals(HueRuleUseCase.MAX_RULES_PER_SHIFT, LichtAbschnittLogik.HOECHSTZAHL)
        val gueltig = (1..HueRuleUseCase.MAX_RULES_PER_SHIFT + 1).map { gueltigeRegel("g$it") }
        assertEquals(
            EigenerWeckerSeiteTexte.hoechstzahl(HueRuleUseCase.MAX_RULES_PER_SHIFT),
            lichtMangel(TypLicht(), TypLicht().mitRegeln(gueltig))
        )
    }

    /** Eine Regel, die `pruefeRegel` besteht (Name, Schicht, ein Ziel). */
    private fun gueltigeRegel(id: String) = regel(id).copy(
        shiftPattern = "Training",
        timeRanges = listOf(
            HueTimeRange(
                actions = listOf(
                    HueLightAction(targetType = TargetType.LIGHT, targetId = "1", actionType = ActionType.TURN_ON, on = true)
                )
            )
        )
    )

    // ---- Die Seite rechnet „Speichern“ aus der Liste: nach einer Lichtregel muss sie frisch sein --------------

    @Test
    fun `Name aendern, Regel anlegen, zurueck, Speichern - die neue Regel bleibt erhalten`() = runTest {
        val f = fixture(wecker())
        val eigene = EigeneWeckerViewModel(f.verwaltung)
        advanceUntilIdle()
        fun gespeichert() = (eigene.uiState.value.liste as EigeneWeckerListe.Geladen).wecker.single()

        // Die Seite ist offen, der Nutzer aendert den Namen (Entwurf, noch nicht gespeichert) ...
        val entwurf = EigenerWeckerEntwurf.aus(gespeichert()).let {
            it.copy(kopf = it.kopf.copy(name = "Neuer Name"))
        }
        // ... legt im Editor eine Regel an (die Seite laedt danach die Liste neu) ...
        val wege = WeckerLichtWege(f.hue, weckerId) { eigene.laden() }
        var zurueck = 0
        RegelEditorZiel.Wecker(gespeichert()).speichere(f.hue, regel("r1"), wege.nachEditor { zurueck++ })
        advanceUntilIdle()
        assertEquals(1, zurueck)
        assertEquals(listOf("r1"), gespeichert().licht.regeln.map { it.id })

        // ... und tippt „Speichern“: der Name ist neu, die Regel ist nicht verloren.
        val ausgang = EigenerWeckerSeiteLogik.speichern(gespeichert(), entwurf, eigene.uiState, eigene::aendern)
        advanceUntilIdle()

        assertTrue(ausgang is SeitenAusgang.Erledigt)
        val ende = f.verwaltung.bestand.single()
        assertEquals("Neuer Name", ende.name)
        assertEquals(listOf("r1"), ende.licht.regeln.map { it.id })
    }

    @Test
    fun `Schalter und Entfernen laufen ueber dieselben Wege und laden danach neu`() = runTest {
        val f = fixture(wecker(TypLicht().mitRegeln(listOf(regel("r1"), regel("r2")))))
        val eigene = EigeneWeckerViewModel(f.verwaltung)
        advanceUntilIdle()
        val wege = WeckerLichtWege(f.hue, weckerId) { eigene.laden() }
        fun regeln() = (eigene.uiState.value.liste as EigeneWeckerListe.Geladen).wecker.single().licht.regeln

        wege.speichere(regeln().first { it.id == "r1" }.copy(enabled = false))
        advanceUntilIdle()
        assertEquals(listOf(false, true), regeln().map { it.enabled })

        wege.entferne("r2")
        advanceUntilIdle()
        assertEquals(listOf("r1"), regeln().map { it.id })
        assertEquals(listOf("speichern $weckerId r1", "loeschen $weckerId r2"), f.verwaltung.lichtAufrufe)
        verify(f.ruleUseCase, never()).deleteRule(any())
    }

    // ---- Der Standard des Konstruktors scheitert laut ---------------------------------------------------

    @Test
    fun `ohne verbundene Wecker-Verwaltung scheitert das Speichern sichtbar statt still zu gelingen`() = runTest {
        val bridgeUseCase = mock<IHueBridgeUseCase>()
        whenever(bridgeUseCase.getDiscoveryStatus()).thenReturn(emptyFlow<DiscoveryStatus>())
        bridgeUseCase.stub { on { getBridgeConnectionInfo() } doReturn Result.success(BridgeConnectionInfo(isConnected = false)) }
        val connectionManager = mock<HueBridgeConnectionManager>()
        whenever(connectionManager.connectionStatus).thenReturn(
            MutableStateFlow<HueBridgeConnectionManager.ConnectionState>(HueBridgeConnectionManager.ConnectionState.DISCONNECTED)
        )
        val hue = HueViewModel(
            hueBridgeUseCase = bridgeUseCase,
            hueLightUseCase = mock<IHueLightUseCase>(),
            hueRuleUseCase = mock<IHueRuleUseCase> { on { getAllRules() } doReturn Result.success(emptyList()) },
            hueBridgeConnectionManager = connectionManager,
            hueSmartScheduler = mock<HueSmartScheduler>(),
            alarmUseCase = mock<IAlarmUseCase> { on { activeAlarms } doReturn MutableStateFlow(emptyList<AlarmInfo>()) },
            tageslichtRepository = mock<ITageslichtRepository>()
        )
        var zurueck = 0

        hue.speichereRegelAmEigenenWecker(weckerId, regel("r1")) { zurueck++ }
        advanceUntilIdle()

        assertEquals(0, zurueck)
        assertNotNull(hue.uiState.value.error)
    }

    // ---- Sonnenaufgang am eigenen Wecker: die Rampe startet zur Weckzeit (Betreuer-Entscheidung zu #297) --------

    private fun typ() = ShiftDefinition(id = "typ-1", name = "Frueh", keywords = listOf("F"), alarmTime = LocalTime.of(5, 30))

    /** Eine gespeicherte Sonnenaufgangs-Regel mit [vorDemWecker] - wie ein Import oder der Standard des Formulars sie traegt. */
    private fun sonnenaufgangsRegel(id: String, vorDemWecker: Boolean) = HueSchedule(
        id = id,
        name = "Rampe",
        shiftPattern = "Training",
        timeRanges = listOf(
            HueTimeRange(
                listOf(HueLightAction(targetType = TargetType.LIGHT, targetId = "1", targetName = "Flur", actionType = ActionType.TURN_ON, on = true))
            )
        ),
        sunrise = SunriseConfig(enabled = true, durationMinutes = 20, startBeforeAlarm = vorDemWecker)
    )

    /** Der Weg der Karte „Speichern“ im Editor: Formular LESEN ([RegelEditorZiel.gelesen]), zur Regel bauen, schreiben. */
    private fun baueWieDerEditor(ziel: RegelEditorZiel, form: HueRuleFormState) = ziel.gelesen(form).toRule(
        id = "r-sonne",
        lightNames = mapOf("1" to "Flur"),
        groupNames = emptyMap(),
        storedNames = emptyMap()
    )

    @Test
    fun `ein Sonnenaufgang am eigenen Wecker wird mit Start zur Weckzeit gespeichert - auch wenn das Formular vor dem Wecker trug`() = runTest {
        val f = fixture(wecker())
        // Beides kommt am Wecker vor: der Standard eines frischen Formulars UND eine geladene/importierte Regel.
        val formulare = mapOf(
            "Standard des Formulars (Moduswechsel)" to Pair(
                HueRuleFormState(name = "Rampe", modus = HueRuleModus.SONNENAUFGANG, selectedLightIds = setOf("1")), 15
            ),
            "geladene Regel mit vor dem Wecker" to Pair(sonnenaufgangsRegel("r-alt", vorDemWecker = true).toFormState(), 20)
        )
        for ((fall, formUndDauer) in formulare) {
            val (form, dauer) = formUndDauer
            assertTrue("Ausgangslage: $fall traegt true", form.sunrise.startBeforeAlarm)

            val regel = baueWieDerEditor(RegelEditorZiel.Wecker(wecker()), form)
            RegelEditorZiel.Wecker(wecker()).speichere(f.hue, regel, nachErfolg = {})
            advanceUntilIdle()

            val gespeichert = f.verwaltung.bestand.single().licht.regeln.single { it.id == "r-sonne" }
            assertEquals("$fall: Sonnenaufgang bleibt einer", HueRuleModus.SONNENAUFGANG, gespeichert.modus)
            assertFalse("$fall: am Wecker startet die Rampe zur Weckzeit", gespeichert.sunrise!!.startBeforeAlarm)
            assertEquals("$fall: die uebrigen Werte bleiben", dauer, gespeichert.sunrise.durationMinutes)
        }
    }

    @Test
    fun `am eigenen Wecker ist die Wahl vor dem Wecker nirgends moeglich - Anfangsformular, Anzeige, Speichern`() {
        val ziel = RegelEditorZiel.Wecker(wecker())
        assertFalse(ziel.vorabRampeMoeglich)
        // Anfangsformular: neue wie bestehende Regel, auch nach einem Wechsel in den Modus Sonnenaufgang.
        for (neu in listOf(true, false)) {
            assertFalse(ziel.anfangsFormular(neueRegel = neu).sunrise.startBeforeAlarm)
            assertFalse(ziel.gelesen(ziel.anfangsFormular(neueRegel = neu).copy(modus = HueRuleModus.SONNENAUFGANG)).sunrise.startBeforeAlarm)
        }
        // Die Anzeige und die Regel lesen dasselbe: ein Formular mit true wird nie als true gelesen.
        assertFalse(ziel.gelesen(HueRuleFormState(sunrise = SunriseConfig(startBeforeAlarm = true))).sunrise.startBeforeAlarm)
        // Nur dieser eine Wert wird erzwungen; Ort und alles andere bleiben, wie sie sind.
        val gelesen = ziel.gelesen(HueRuleFormState(name = "x", sunrise = SunriseConfig(durationMinutes = 42, startBeforeAlarm = true)))
        assertEquals("Training", gelesen.shiftPattern)
        assertEquals("x", gelesen.name)
        assertEquals(42, gelesen.sunrise.durationMinutes)
    }

    @Test
    fun `am Typ bleibt der Wert vor dem Wecker erhalten`() = runTest {
        val f = fixture(wecker())
        val ziel = RegelEditorZiel.Typ(typ())
        assertTrue(ziel.vorabRampeMoeglich)
        val form = HueRuleFormState(name = "Rampe", modus = HueRuleModus.SONNENAUFGANG, selectedLightIds = setOf("1"))
        assertTrue(form.sunrise.startBeforeAlarm)
        assertFalse("auch eine gespeicherte Regel mit false bleibt false", ziel.gelesen(sonnenaufgangsRegel("r", vorDemWecker = false).toFormState()).sunrise.startBeforeAlarm)

        ziel.speichere(f.hue, baueWieDerEditor(ziel, form), nachErfolg = {})
        advanceUntilIdle()

        val geschrieben = argumentCaptor<HueSchedule>()
        verify(f.ruleUseCase).updateRule(geschrieben.capture())
        assertTrue("am Typ bleibt die Rampe vor dem Wecker", geschrieben.firstValue.sunrise!!.startBeforeAlarm)
        assertEquals("Frueh", geschrieben.firstValue.shiftPattern)
    }
}
