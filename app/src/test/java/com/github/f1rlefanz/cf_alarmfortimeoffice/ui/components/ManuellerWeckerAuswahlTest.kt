package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components

import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.ActionType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueLightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueTimeRange
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.TargetType
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypNichtStoeren
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.manuellAngebotene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/**
 * Das Blatt „Manueller Alarm“ (Umbau Etappe 6, #287, SPEC E12): WELCHE Typen das Aufklappmenü
 * anbietet. Vorher bot der Dialog jeden aktiven Nicht-Krank-Typ an, auch einen mit ausgeschaltetem
 * Wecker - sein Name stand dann im Menü, die Weckzeit daneben, und der Typ hatte laut Typ-Seite
 * gar keinen Wecker („angezeigt, wirkt nicht“).
 */
class ManuellerWeckerAuswahlTest {

    private fun typ(
        name: String,
        kategorie: ShiftKategorie,
        weckerAn: Boolean = true,
        aktiv: Boolean = true
    ): ShiftDefinition = ShiftDefinition(
        id = "id_$name",
        name = name,
        keywords = listOf(name),
        alarmTime = LocalTime.of(6, 0),
        isEnabled = aktiv,
        weckerAn = weckerAn
    ).mitKategorie(kategorie)

    private fun namen(liste: List<ShiftDefinition>) = liste.map { it.name }

    @Test
    fun `ein Urlaubstyp mit Wecker an erscheint, ein Diensttyp mit Wecker aus nicht - Ignorieren und Krank nie`() {
        val alle = listOf(
            typ("Urlaub mit Wecker", ShiftKategorie.URLAUB),
            typ("Dienst ohne Wecker", ShiftKategorie.DIENST, weckerAn = false),
            typ("Dienst mit Wecker", ShiftKategorie.DIENST),
            // Ignorieren mit eingeschaltetem Wecker (der Wert bleibt beim Kategoriewechsel stehen)
            typ("Ignoriert", ShiftKategorie.IGNORIEREN),
            typ("Krank", ShiftKategorie.KRANK),
            typ("Abgeschaltet", ShiftKategorie.FREI, aktiv = false)
        )

        assertEquals(
            listOf("Dienst mit Wecker", "Urlaub mit Wecker"),
            namen(manuellAngebotene(alle))
        )
    }

    @Test
    fun `die Kategorie ist egal - jede ausser Krank und Ignorieren erscheint, sortiert wie die Typ-Liste, dann nach Name`() {
        val alle = listOf(
            typ("Zeta", ShiftKategorie.URLAUB),
            typ("beta", ShiftKategorie.DIENST),
            typ("Ruhe", ShiftKategorie.FREI),
            typ("Fortbildung A", ShiftKategorie.FORTBILDUNG),
            typ("Alpha", ShiftKategorie.DIENST),
            typ("Ruf", ShiftKategorie.RUFBEREITSCHAFT)
        )

        assertEquals(
            "Dienst (Alpha vor beta, ohne Gross-/Kleinschreibung), Rufbereitschaft, Frei, Urlaub, Fortbildung",
            listOf("Alpha", "beta", "Ruf", "Ruhe", "Zeta", "Fortbildung A"),
            namen(manuellAngebotene(alle))
        )
    }

    // --- Texte des Blatts ---------------------------------------------------------------------

    private fun lichtRegel(an: Boolean = true) = HueSchedule(
        id = "r",
        name = "Licht",
        shiftPattern = "egal",
        enabled = an,
        timeRanges = listOf(
            HueTimeRange(
                actions = listOf(
                    HueLightAction(targetType = TargetType.LIGHT, targetId = "1", actionType = ActionType.TURN_ON, on = true)
                )
            )
        )
    )

    @Test
    fun `der Menueknopf sagt vor der Wahl Schicht waehlen und danach den Namen`() {
        assertEquals("Schicht wählen ▾", ManuellerWeckerTexte.menueKnopf(null))
        assertEquals("Frühdienst ▾", ManuellerWeckerTexte.menueKnopf(typ("Frühdienst", ShiftKategorie.DIENST)))
        assertEquals("Weckzeit: 06:00", ManuellerWeckerTexte.weckzeit(typ("Frühdienst", ShiftKategorie.DIENST)))
    }

    @Test
    fun `der Satz unter dem Banner nennt nur, was der Typ wirklich hat`() {
        val schlicht = typ("Frühdienst", ShiftKategorie.DIENST)
        assertEquals("Übernimmt die Weckzeit von „Frühdienst“.", ManuellerWeckerTexte.uebernahme(schlicht))

        val mitLicht = schlicht.copy(licht = TypLicht().mitRegeln(listOf(lichtRegel())))
        assertEquals("Übernimmt die Weckzeit und das Licht von „Frühdienst“.", ManuellerWeckerTexte.uebernahme(mitLicht))

        val ausgeschaltet = schlicht.copy(licht = TypLicht().mitRegeln(listOf(lichtRegel(an = false))))
        assertEquals(
            "Eine ausgeschaltete Lichtregel wird nicht versprochen",
            "Übernimmt die Weckzeit von „Frühdienst“.",
            ManuellerWeckerTexte.uebernahme(ausgeschaltet)
        )

        val klausel = "Dimmen und „Nicht stören“ richten sich nach dem Kalender, nicht nach diesem Wecker."
        val mitDimmen = schlicht.copy(dimmen = TypDimmen().mitFenster(listOf(TypDimmFenster())))
        val mitDnd = schlicht.copy(nichtStoeren = TypNichtStoeren(waehrendEintrag = true))
        assertTrue(ManuellerWeckerTexte.uebernahme(mitDimmen).endsWith(klausel))
        assertTrue(ManuellerWeckerTexte.uebernahme(mitDnd).endsWith(klausel))
        assertFalse("Ohne Dimmen und DND keine Klausel", ManuellerWeckerTexte.uebernahme(schlicht).contains("Dimmen"))
        assertEquals(
            "Alles zusammen, in einem Atemzug",
            "Übernimmt die Weckzeit und das Licht von „Frühdienst“. $klausel",
            ManuellerWeckerTexte.uebernahme(mitLicht.copy(dimmen = mitDimmen.dimmen))
        )
    }

    @Test
    fun `der Hinweis ohne Typ stimmt auch, wenn es Typen gibt und nur ihr Wecker aus ist`() {
        // Nicht "Noch keine Schichttypen angelegt" (so sagte es der Dialog): bei Typen mit Wecker aus
        // waere das falsch, und der Nutzer suchte nach einer Neuanlage statt nach dem Schalter.
        assertTrue(ManuellerWeckerTexte.KEIN_TYP.startsWith("Kein Schichttyp hat einen eingeschalteten Wecker."))
        assertTrue(ManuellerWeckerTexte.KEIN_TYP.contains("schalte seinen Wecker ein"))
        assertTrue(ManuellerWeckerTexte.KEIN_TYP.endsWith("in den Einstellungen unter „Schichttypen einrichten“."))
    }
}
