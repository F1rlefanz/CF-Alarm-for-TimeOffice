package com.github.f1rlefanz.cf_alarmfortimeoffice.hue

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
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.reinerSchichtname
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftMatch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.time.Duration

/**
 * Startet das Licht eines Typs mit seinem MANUELLEN Wecker? (Umbau Etappe 6, #287, #153 Teil 1)
 *
 * Ein manueller Wecker eines Typs heisst "<Typ> (Manuell)". Der `AlarmReceiver` ordnet ihn der
 * Hue-Ausfuehrung ueber `reinerSchichtname` zu (`executeHueRulesForAlarm`: `findDefinitionFor(
 * reinerSchichtname(shiftName))`, dann ein synthetisches `ShiftMatch` mit der gefundenen Definition,
 * dann `HueRuleUseCase.executeRulesForAlarm`). Die Funktion im Receiver ist privat und an Android
 * gebunden - dieser Test geht deshalb dieselben DREI Schritte mit den echten Bausteinen nach (Muster
 * `TypLichtQuelleTest`). Wer den Weg im Receiver aendert, aendert auch [wieDerReceiver].
 *
 * Das Blatt "Manueller Alarm" verspricht "Übernimmt die Weckzeit und das Licht von „<Typ>“" nur, weil
 * dieser Test es belegt (`ManuellerWeckerTexte.uebernahme`).
 */
class ManuellerWeckerLichtTest {

    private class Licht : IHueLightUseCaseAdvanced {
        val geschaltet = mutableListOf<LightAction>()

        override suspend fun scheduleBridgeAutoOff(targets: List<AutoOffTarget>, shiftName: String): Result<Int> =
            Result.success(targets.size)

        override suspend fun executeBatchLightActions(actions: List<LightAction>): Result<BatchActionResult> {
            geschaltet += actions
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

    private fun regel(id: String, lampe: String) = HueSchedule(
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
                        brightness = 200,
                        duration = 30
                    )
                )
            )
        )
    )

    // Wie im echten Bestand: der Name ist lang, das Muster ein Kuerzel aus dem Kalender ("F"). Nur so
    // zeigt sich, was "(Manuell)" anrichtet - ein Muster, das dem Namen gleicht, fände ihn per Teiltreffer
    // (Stufe 3 in `findDefinitionFor`) auch MIT Suffix.
    private fun typ(id: String, name: String, muster: String, lampe: String, still: Boolean = false) = ShiftDefinition(
        id = id,
        name = name,
        keywords = listOf(muster),
        alarmTime = LocalTime.of(5, 30),
        isSilent = still,
        licht = TypLicht().mitRegeln(listOf(regel("r_$id", lampe)))
    )

    private val config = ShiftConfig(
        definitions = listOf(
            typ("f", "Frühdienst", muster = "F", lampe = "1"),
            typ("n", "Nachtdienst", muster = "N", lampe = "2"),
            // Ein stummer Typ: sein Licht laeuft am Wecker mit (Lichtwecker, #251)
            typ("l", "Lichtwecker", muster = "L", lampe = "3", still = true)
        )
    )

    /** Die drei Schritte aus `AlarmReceiver.executeHueRulesForAlarm` - siehe Klassenkopf. */
    private suspend fun wieDerReceiver(alarmName: String, licht: Licht): Boolean {
        val zuordnungsName = reinerSchichtname(alarmName)
        val definition = config.findDefinitionFor(zuordnungsName) ?: return false
        val start = LocalDateTime.of(2026, 12, 1, 6, 0)
        val schicht = ShiftMatch(
            shiftDefinition = definition,
            calendarEvent = CalendarEvent(
                id = "synthetic_$zuordnungsName",
                title = zuordnungsName,
                startTime = start,
                endTime = start.plusHours(8),
                calendarId = "synthetic"
            ),
            calculatedAlarmTime = start
        )
        HueRuleUseCase(AltbestandFake(), licht, typLicht = TypLichtQuelle.Leser { Result.success(config) })
            .executeRulesForAlarm(schicht, LocalTime.of(5, 30))
            .getOrThrow()
        return true
    }

    @Test
    fun `der manuelle Wecker eines Typs startet dessen Licht - und nur das`() = runTest {
        val licht = Licht()

        val zugeordnet = wieDerReceiver("Frühdienst$MANUELLER_ALARM_SUFFIX", licht)

        assertEquals("Der Name mit Suffix findet seinen Typ", true, zugeordnet)
        assertEquals("Nur die Lampe des Typs, nicht die des anderen", listOf("1"), licht.geschaltet.map { it.targetId })
    }

    @Test
    fun `auch das Licht eines stummen Typs startet mit seinem manuellen Wecker`() = runTest {
        val licht = Licht()

        wieDerReceiver("Lichtwecker$MANUELLER_ALARM_SUFFIX", licht)

        assertEquals(listOf("3"), licht.geschaltet.map { it.targetId })
    }

    @Test
    fun `Kontrolle - ohne reinerSchichtname findet der Name mit Suffix keinen Typ`() {
        // Genau diese Luecke hat reinerSchichtname geschlossen (Emulator 27.08.2026): "Frühdienst
        // (Manuell)" trifft weder den Namen noch das Kuerzel "F" (zu kurz fuer einen Teiltreffer).
        // Ohne die Zuordnung ueber den reinen Namen faellt der Test oben, nicht nur dieser.
        assertNull(config.findDefinitionFor("Frühdienst$MANUELLER_ALARM_SUFFIX"))
        assertNotNull(config.findDefinitionFor(reinerSchichtname("Frühdienst$MANUELLER_ALARM_SUFFIX")))
    }
}
