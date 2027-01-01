package com.github.f1rlefanz.cf_alarmfortimeoffice.hue

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.github.f1rlefanz.cf_alarmfortimeoffice.AlarmReceiver
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.AbgleichErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerUnlesbar
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.VorgangsErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.eigeneAlarmId
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.eigeneShiftId
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.ActionType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueLightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueTimeRange
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.TargetType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.HueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.TypLichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.AutoOffTarget
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.BatchActionResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueLightUseCaseAdvanced
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightActionResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightTargets
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Balken
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.LichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Quelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Spur
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.TagesbandEingabe
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.baender
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.inKalendertage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.time.Duration

/**
 * Licht am eigenen Wecker (Umbau Etappe 6, #294, SPEC E12): Die Lichtregeln eines eigenen Weckers
 * starten mit seinen Vorkommen - ueber die KENNUNG des Weckers, nie ueber seinen Namen.
 *
 * Die Falle: ein Vorkommen heisst „<Name> (Manuell)“. Bis #294 ordnete der `AlarmReceiver` jedes Hue
 * ueber `findDefinitionFor(reinerSchichtname(...))` zu - ein eigener Wecker „Frühdienst“ schaltete so
 * das Licht des TYPS „Frühdienst“, und die Tagesbaender zeigten es. Hier traegt der Typ Lampe 2 mit
 * 90 min Auto-Aus, der gleichnamige eigene Wecker Lampe 1 mit 30 min.
 *
 * Geprueft wird ueber `AlarmReceiver.fuehreHueAusFuerWecker` - genau die Funktion, die `onReceive`
 * im Hue-Zweig ruft -, mit dem ECHTEN [HueRuleUseCase] und, fuer den stummen Wecker und den
 * Lesefehler, eingebettet in das echte `AlarmReceiver.fuehreWeckvorgangAus`.
 */
class EigenerWeckerLichtTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val montag: LocalDate = LocalDate.of(2026, 12, 7)
    private fun ms(tag: LocalDate, stunde: Int) = tag.atTime(stunde, 0).atZone(zone).toInstant().toEpochMilli()

    // ------------------------------------------------------------------ Testdoubles

    private class Licht : IHueLightUseCaseAdvanced {
        val geschaltet = mutableListOf<String>()
        val autoAus = mutableListOf<AutoOffTarget>()

        override suspend fun scheduleBridgeAutoOff(targets: List<AutoOffTarget>, shiftName: String): Result<Int> {
            autoAus += targets
            return Result.success(targets.size)
        }

        override suspend fun executeBatchLightActions(actions: List<LightAction>): Result<BatchActionResult> {
            geschaltet += actions.map { it.targetId }
            return Result.success(BatchActionResult(actions.size, actions.size, emptyList<LightActionResult>()))
        }

        override suspend fun executeActionsWithAutoRevert(actions: List<LightAction>, revertAfter: Duration) =
            executeBatchLightActions(actions)

        override suspend fun startSunrise(
            targetId: String,
            isGroup: Boolean,
            startKelvin: Int,
            endKelvin: Int,
            endBrightness: Int,
            durationMinutes: Int
        ): Result<Unit> = Result.success(Unit)

        override suspend fun getAllLightTargets(): Result<LightTargets> = Result.success(LightTargets())
        override suspend fun executeLightAction(action: LightAction): Result<LightActionResult> =
            Result.success(LightActionResult(true, action.targetId))
        override suspend fun flashLight(lightId: String): Result<Unit> = Result.success(Unit)
    }

    private class SpeicherStore : DataStore<Preferences> {
        val zustand = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> get() = zustand
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(zustand.value).also { zustand.value = it }
    }

    private class LeererBestand : IAlarmRepository {
        override val activeAlarms: Flow<List<AlarmInfo>> = MutableStateFlow(emptyList())
        override suspend fun isPersistenceBlocked(): Boolean = false
        override suspend fun istLetzterSchreibvorgangGescheitert(): Boolean = false
        override suspend fun getAllAlarms(): Result<List<AlarmInfo>> = Result.success(emptyList())
        override suspend fun saveAlarm(alarmInfo: AlarmInfo): Result<Unit> = Result.success(Unit)
        override suspend fun deleteAlarm(alarmId: Int): Result<Unit> = Result.success(Unit)
        override suspend fun deleteAllAlarms(): Result<Unit> = Result.success(Unit)
    }

    // ------------------------------------------------------------------ Bestand

    private fun regel(id: String, lampe: String, minuten: Int = 30, helligkeit: Int = 200) = HueSchedule(
        id = id,
        name = "Licht $id",
        shiftPattern = "egal",
        timeRanges = listOf(
            HueTimeRange(
                actions = listOf(
                    HueLightAction(
                        targetType = TargetType.LIGHT,
                        targetId = lampe,
                        actionType = ActionType.TURN_ON,
                        on = true,
                        brightness = helligkeit,
                        duration = minuten
                    )
                )
            )
        )
    )

    private val config = ShiftConfig(
        definitions = listOf(
            ShiftDefinition(
                id = "f",
                name = "Frühdienst",
                keywords = listOf("F"),
                alarmTime = LocalTime.of(5, 0),
                licht = TypLicht().mitRegeln(listOf(regel("typ", "2", minuten = 90)))
            )
        )
    )

    private fun eigener(stumm: Boolean = false, regeln: List<HueSchedule> = listOf(regel("eigen", "1"))) = EigenerWecker(
        id = "0f8fad5b-d9cb-469f-a165-70867728950e",
        name = "Frühdienst",
        weckzeit = LocalTime.of(5, 0),
        datum = montag,
        stumm = stumm,
        licht = TypLicht().mitRegeln(regeln)
    )

    private val alarmId = eigeneAlarmId(eigener().id, montag)
    private val shiftId = eigeneShiftId(eigener().id, montag)
    private val weckzeit = ms(montag, 5)

    private fun hue(licht: Licht) =
        HueRuleUseCase(AltbestandFake(), licht, typLicht = TypLichtQuelle.Leser { Result.success(config) })

    /** Der Hue-Zweig wie in `onReceive`; [typ] zaehlt, ob der Weg ueber den Typnamen lief. */
    private suspend fun hueZweig(
        licht: Licht,
        typ: MutableList<String>,
        shiftName: String = "Frühdienst$MANUELLER_ALARM_SUFFIX",
        shiftId: String? = this.shiftId,
        alarmId: Int = this.alarmId,
        leseEigene: suspend () -> Result<List<EigenerWecker>> = { Result.success(listOf(eigener())) }
    ) {
        val hue = hue(licht)
        AlarmReceiver.fuehreHueAusFuerWecker(
            alarmId = alarmId,
            shiftName = shiftName,
            shiftId = shiftId,
            weckzeit = weckzeit,
            leseEigene = leseEigene,
            hue = hue,
            // Der unveraenderte Typ-Weg des Receivers: Regeln am Typ ueber den reinen Schichtnamen.
            fuehreTypRegelnAus = {
                typ += shiftName
                val definition = config.findDefinitionFor(shiftName.removeSuffix(MANUELLER_ALARM_SUFFIX)) ?: return@fuehreHueAusFuerWecker
                hue.executeRulesForAlarm(
                    com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftMatch(
                        shiftDefinition = definition,
                        calendarEvent = com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent(
                            id = "synthetic", title = definition.name,
                            startTime = montag.atTime(5, 0), endTime = montag.atTime(13, 0), calendarId = "synthetic"
                        ),
                        calculatedAlarmTime = montag.atTime(5, 0)
                    ),
                    LocalTime.of(5, 0),
                    weckzeit
                )
            },
            jetzt = weckzeit,
            zone = zone
        )
    }

    // ------------------------------------------------------------------ Weckzeit-Pfad (AlarmReceiver)

    @Test
    fun `ein eigenes Vorkommen schaltet die Regel seines Weckers, nicht die des gleichnamigen Typs`() = runTest {
        // Warmer Prozess: die Kennung kommt aus der shiftId der AlarmInfo.
        val warm = Licht()
        val typWarm = mutableListOf<String>()
        hueZweig(warm, typWarm)
        assertEquals("nur Lampe 1 des eigenen Weckers", listOf("1"), warm.geschaltet)
        assertEquals("Auto-Aus des eigenen Weckers (30 min), nicht des Typs", listOf(30), warm.autoAus.map { it.delayMinutes })
        assertTrue("der Typ-Weg ueber den Namen lief nicht", typWarm.isEmpty())

        // KALTER Prozess (Normalfall): keine AlarmInfo, die Kennung aus alarmId und Weckzeit zurueckgerechnet.
        val kalt = Licht()
        val typKalt = mutableListOf<String>()
        hueZweig(kalt, typKalt, shiftId = null)
        assertEquals(listOf("1"), kalt.geschaltet)
        assertTrue(typKalt.isEmpty())
    }

    @Test
    fun `ein stummes Vorkommen schaltet das Licht trotzdem - ohne Ton`() = runTest {
        val licht = Licht()
        val typ = mutableListOf<String>()
        var ton = 0
        val imBudget = AlarmReceiver.fuehreWeckvorgangAus(
            still = true,
            userUnlocked = true,
            starteTon = { ton++ },
            armiereNebenketten = {},
            fuehreHueAus = { hueZweig(licht, typ, leseEigene = { Result.success(listOf(eigener(stumm = true))) }) }
        )
        assertTrue(imBudget)
        assertEquals("stumm: kein Ton", 0, ton)
        assertEquals("Lichtwecker: Lampe 1 des eigenen Weckers geht an", listOf("1"), licht.geschaltet)
        assertTrue(typ.isEmpty())
    }

    @Test
    fun `ein Lesefehler laesst den Wecker klingeln - kein Licht, auch keins ueber den Namen`() = runTest {
        val faelle = listOf<suspend () -> Result<List<EigenerWecker>>>(
            { Result.failure(EigeneWeckerUnlesbar("kaputt")) },
            { throw IllegalStateException("Store wirft") }
        )
        for (shiftIdImBestand in listOf(shiftId, null)) {
            for (lesen in faelle) {
                val licht = Licht()
                val typ = mutableListOf<String>()
                var ton = 0
                val imBudget = AlarmReceiver.fuehreWeckvorgangAus(
                    still = false,
                    userUnlocked = true,
                    starteTon = { ton++ },
                    armiereNebenketten = {},
                    fuehreHueAus = { hueZweig(licht, typ, shiftId = shiftIdImBestand, leseEigene = lesen) }
                )
                assertEquals("der Wecker klingelt", 1, ton)
                assertTrue(imBudget)
                assertTrue("kein Licht", licht.geschaltet.isEmpty())
                assertTrue("kein Rueckfall auf den gleichnamigen Typ", typ.isEmpty())
            }
        }
    }

    @Test
    fun `Schicht-Wecker und manuelle Wecker laufen wie bisher, ein geloeschter eigener schaltet nichts`() = runTest {
        // Schicht-Wecker laut Bestand: Typ-Weg, die Liste wird nicht einmal gelesen.
        val schicht = Licht()
        val typ = mutableListOf<String>()
        var gelesen = 0
        hueZweig(schicht, typ, shiftName = "Frühdienst", shiftId = "event-123", alarmId = 42,
            leseEigene = { gelesen++; Result.success(listOf(eigener())) })
        assertEquals(listOf("Frühdienst"), typ)
        assertEquals(listOf("2"), schicht.geschaltet)
        assertEquals(0, gelesen)

        // Manueller Wecker im kalten Prozess: kein eigener Wecker passt zur alarmId - Typ-Weg wie bisher.
        val manuell = Licht()
        val typManuell = mutableListOf<String>()
        hueZweig(manuell, typManuell, shiftId = null, alarmId = 4711)
        assertEquals(listOf("Frühdienst$MANUELLER_ALARM_SUFFIX"), typManuell)
        assertEquals(listOf("2"), manuell.geschaltet)

        // Laut Bestand eigen, aber der Wecker ist geloescht: kein Licht, kein Rueckfall auf den Namen.
        val weg = Licht()
        val typWeg = mutableListOf<String>()
        hueZweig(weg, typWeg, leseEigene = { Result.success(emptyList()) })
        assertTrue(weg.geschaltet.isEmpty())
        assertTrue(typWeg.isEmpty())
    }

    // ------------------------------------------------------------------ Schreiben (EigeneWeckerUseCase)

    @Test
    fun `Lichtregeln schreiben - dieselbe Pruefung wie am Typ, abgelehnt wird nichts gespeichert`() = runTest {
        val store = EigeneWeckerStore(SpeicherStore()) { true }
        val abgleiche = mutableListOf<String>()
        val useCase = EigeneWeckerUseCase(
            store = store,
            abgleicher = EigeneWeckerAbgleicher { anlass -> abgleiche += anlass; AbgleichErgebnis.Ausgesetzt("Test") },
            alarmRepository = LeererBestand(),
            pausiert = { false },
            automatikAn = { true },
            vorausschauTage = { 7 },
            skipStatus = { null },
            jetzt = { ms(montag.minusDays(1), 12) },
            zone = { zone }
        )
        val ohneLicht = eigener(regeln = emptyList())
        store.hinzufuegen(ohneLicht).getOrThrow()
        fun gespeichert() = kotlinx.coroutines.runBlocking { store.lesen().getOrThrow().single() }

        // Anlegen: gespeichert, ohne Abgleich (nur das Licht aendert sich).
        assertEquals(VorgangsErgebnis.Erledigt(), useCase.lichtregelSpeichern(ohneLicht.id, regel("r1", "1")))
        assertEquals(listOf("r1"), gespeichert().licht.regeln.map { it.id })
        assertTrue("Licht verschiebt kein Vorkommen", abgleiche.isEmpty())

        // Aendern ueber dieselbe id ersetzt.
        assertEquals(VorgangsErgebnis.Erledigt(), useCase.lichtregelSpeichern(ohneLicht.id, regel("r1", "3")))
        assertEquals(listOf("3"), gespeichert().licht.regeln.flatMap { r -> r.lightActions.map { it.targetId } })

        // Abgelehnt (Helligkeit ausserhalb 0..255, Pruefung wie am Typ): nichts gespeichert, Grund sichtbar.
        val vorher = gespeichert()
        val abgelehnt = useCase.lichtregelSpeichern(ohneLicht.id, regel("r2", "1", helligkeit = 300))
        assertTrue(abgelehnt is VorgangsErgebnis.Fehler && "Brightness must be between 0 and 255" in abgelehnt.meldung)
        assertEquals(vorher, gespeichert())

        // ... auch ueber aendern() mit einem ganzen Wecker - sonst liefe die Pruefung an ihm vorbei.
        val umweg = useCase.aendern(vorher.copy(licht = vorher.licht.mitRegeln(listOf(regel("r3", "1", helligkeit = -1)))))
        assertTrue(umweg is VorgangsErgebnis.Fehler)
        assertEquals(vorher, gespeichert())

        // Hoechstzahl wie am Typ.
        (2..HueRuleUseCase.MAX_RULES_PER_SHIFT).forEach {
            assertEquals(VorgangsErgebnis.Erledigt(), useCase.lichtregelSpeichern(ohneLicht.id, regel("r$it", "1")))
        }
        val zuViele = useCase.lichtregelSpeichern(ohneLicht.id, regel("r99", "1"))
        assertTrue(zuViele is VorgangsErgebnis.Fehler && "höchstens" in zuViele.meldung)
        assertEquals(HueRuleUseCase.MAX_RULES_PER_SHIFT, gespeichert().licht.regeln.size)

        // Loeschen trifft genau die eine Regel.
        assertEquals(VorgangsErgebnis.Erledigt(), useCase.lichtregelLoeschen(ohneLicht.id, "r1"))
        assertTrue(gespeichert().licht.regeln.none { it.id == "r1" })
        assertEquals(HueRuleUseCase.MAX_RULES_PER_SHIFT - 1, gespeichert().licht.regeln.size)
    }

    // ------------------------------------------------------------------ Tagesbaender

    @Test
    fun `Tagesbaender zeigen das Licht des eigenen Weckers, nicht das des gleichnamigen Typs`() {
        val vorkommen = AlarmInfo(
            id = alarmId, shiftId = shiftId, shiftName = "Frühdienst$MANUELLER_ALARM_SUFFIX",
            triggerTime = weckzeit, formattedTime = "05:00", eventId = ""
        )
        fun lichtBalken(eigene: Quelle<List<EigenerWecker>>) = inKalendertage(
            baender(
                TagesbandEingabe(
                    typen = Quelle.Bekannt(config),
                    spannen = Quelle.Bekannt(emptyList()),
                    wecker = Quelle.Bekannt(listOf(vorkommen)),
                    licht = Quelle.Bekannt(LichtQuelle(konfiguriert = true, regeln = TypLichtQuelle(config).regeln) { _, _, _, _ -> null }),
                    zone = zone,
                    eigeneWecker = eigene
                ),
                ms(montag, 0), ms(montag.plusDays(1), 0)
            )
        ).single()

        val tag = lichtBalken(Quelle.Bekannt(listOf(eigener())))
        assertEquals("30 min des eigenen Weckers, nicht 90 des Typs",
            listOf(Balken(Spur.LICHT, 5 * 60, 5 * 60 + 30)), tag.balken.filter { it.spur == Spur.LICHT })

        assertTrue("Wecker nicht in der Liste: kein Licht, kein Rueckfall auf den Namen",
            lichtBalken(Quelle.Bekannt(emptyList())).balken.none { it.spur == Spur.LICHT })

        val unbekannt = lichtBalken(Quelle.Unbekannt)
        assertTrue("Liste unlesbar: die Licht-Spur sagt, dass sie es nicht weiss", Spur.LICHT in unbekannt.nichtLesbar)
        assertTrue(unbekannt.balken.none { it.spur == Spur.LICHT })
    }
}
