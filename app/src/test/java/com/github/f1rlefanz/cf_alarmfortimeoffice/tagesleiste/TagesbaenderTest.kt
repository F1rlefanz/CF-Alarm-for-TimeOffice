package com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste

import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimWindowResolver
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.TypDimmQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.ActionType
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueLightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueTimeRange
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.TargetType
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.OhneEintragEinstellungen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufbereitschaftAbfrage
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterAbbildung
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterForm
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimWann
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.TagesleisteTexte
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Die Tagesbaender des Bereichs "Wecker" (#285): je Abnahmefall des Issues ein Test, gerechnet ueber die
 * echten Resolver. Die Dimm-Fenster entstehen ueber `DimFensterAbbildung.zuFenster` - genau so, wie die
 * Typ-Seite "Nacht davor" speichert.
 */
class TagesbaenderTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")

    private fun ms(datum: LocalDate, stunde: Int, minute: Int = 0): Long =
        datum.atTime(stunde, minute).atZone(zone).toInstant().toEpochMilli()

    private fun fenster(wann: DimWann, von: Int?, bis: Int, prozent: Int, beimWecker: Boolean) =
        DimFensterForm(wann, von, bis, prozent, beimWecker).let { TypDimmFenster(DimFensterAbbildung.zuFenster(it), it.prozent) }

    private fun typ(
        id: String,
        name: String,
        kategorie: ShiftKategorie,
        weckzeit: LocalTime,
        fenster: List<TypDimmFenster> = emptyList()
    ) = ShiftDefinition(
        id = id,
        name = name,
        keywords = listOf(name),
        alarmTime = weckzeit,
        dimmen = TypDimmen().mitFenster(fenster)
    ).mitKategorie(kategorie)

    private val ohneLicht = LichtQuelle(konfiguriert = false, regeln = emptyList()) { _, _, _, _ -> null }

    private fun eingabe(
        config: ShiftConfig,
        spannen: List<ShiftSpan>,
        wecker: List<AlarmInfo> = emptyList(),
        freieTage: Set<LocalDate> = emptySet(),
        typen: Quelle<ShiftConfig> = Quelle.Bekannt(config)
    ) = TagesbandEingabe(
        typen = typen,
        spannen = Quelle.Bekannt(spannen),
        wecker = Quelle.Bekannt(wecker),
        licht = Quelle.Bekannt(ohneLicht),
        zone = zone,
        freieTage = freieTage
    )

    private fun tage(e: TagesbandEingabe, von: LocalDate, bisAusschliesslich: LocalDate): List<Tagesband> =
        inKalendertage(baender(e, ms(von, 0), ms(bisAusschliesslich, 0)))

    // ---------------------------------------------------------------------------------------------

    private val donnerstag = LocalDate.of(2027, 1, 7)
    private val freitag = donnerstag.plusDays(1)

    /** Nachtdienst Do mit Vorschlaf "Nacht davor" 12:00 bis Wecker 19:00, Fruehdienst Fr mit "Nacht davor" 18:00 bis 05:00. */
    private fun zweiDiensttage(): Pair<ShiftConfig, List<ShiftSpan>> {
        val nacht = typ(
            "n", "Nachtdienst", ShiftKategorie.DIENST, LocalTime.of(19, 0),
            listOf(fenster(DimWann.NACHT_DAVOR, von = 12 * 60, bis = 19 * 60, prozent = 70, beimWecker = true))
        )
        val frueh = typ(
            "f", "Frühdienst", ShiftKategorie.DIENST, LocalTime.of(5, 0),
            listOf(fenster(DimWann.NACHT_DAVOR, von = 18 * 60, bis = 5 * 60, prozent = 50, beimWecker = false))
        )
        val spannen = listOf(
            ShiftSpan("Nachtdienst", ms(donnerstag, 20), ms(freitag, 7), ms(donnerstag, 19)),
            ShiftSpan("Frühdienst", ms(freitag, 6), ms(freitag, 14), ms(freitag, 5))
        )
        return ShiftConfig(definitions = listOf(nacht, frueh)) to spannen
    }

    @Test
    fun `zwei Diensttage mit Nacht-davor-Fenstern verschiedener Staerke ergeben genau einen Konflikt`() {
        val (config, spannen) = zweiDiensttage()
        val montag = donnerstag.minusDays(3)
        val b = baender(eingabe(config, spannen), ms(montag, 0), ms(montag.plusDays(7), 0))

        val text = "Dieselbe Nacht gehört zwei Tagen: Do „Nachtdienst“ (die Nacht davor) und " +
            "Fr „Frühdienst“ (die Nacht davor). Von 18:00 bis 19:00 wollen beide dimmen. " +
            "Es gilt das stärkere: „Nachtdienst“ mit 70 %."
        assertEquals(listOf(DimmKonflikt(ms(donnerstag, 18), ms(donnerstag, 19), text)), b.konflikte)

        val tag = inKalendertage(b).single { it.datum == donnerstag }
        assertEquals(listOf(KonfliktBereich(18 * 60, 19 * 60, text, beginntHier = true)), tag.konflikte)
    }

    @Test
    fun `die Dimm-Balken sind genau die Spannen des Resolvers ueber den Zeitraum - kein zweiter Rechenweg`() {
        val (config, spannen) = zweiDiensttage()
        val montag = donnerstag.minusDays(3)
        val von = ms(montag, 0)
        val bis = ms(montag.plusDays(7), 0)
        val quelle = TypDimmQuelle(config, DimOverlayPrefs.DEFAULT_WARMTH)

        val direkt = DimWindowResolver.buildRuleSpans(
            alarms = spannen.map { DimWindowResolver.AlarmSlot(it.alarmTriggerTime, it.shiftName, it.endTime) },
            horizonDays = 11,
            today = montag.minusDays(2),
            zone = zone,
            ruleForShift = quelle::fuerSchicht,
            ruleForFreeDay = quelle::fuerFreienTag,
            weckzeiten = spannen.map { it.alarmTriggerTime }.sorted()
        ).map { it.range.first to it.range.last }.filter { (a, z) -> z > von && a < bis }

        val baender = baender(eingabe(config, spannen), von, bis).stuecke
            .filter { it.spur == Spur.DIMMEN }.map { it.von to it.bis }
        assertEquals(direkt.sortedBy { it.first }, baender.sortedBy { it.first })
        assertEquals(2, baender.size)
    }

    @Test
    fun `eine Rufbereitschaft zeigt die Ruf-Abfrage ab 18 Uhr am Vortag`() {
        val samstag = LocalDate.of(2027, 1, 9)
        val ruf = typ("rb", "Rufbereitschaft", ShiftKategorie.RUFBEREITSCHAFT, LocalTime.of(6, 0))
        val spannen = listOf(ShiftSpan("Rufbereitschaft", ms(samstag, 7), ms(samstag.plusDays(1), 7), ms(samstag, 6)))
        val freitagRuf = samstag.minusDays(1)

        val tage = tage(eingabe(ShiftConfig(definitions = listOf(ruf)), spannen), freitagRuf, samstag.plusDays(2))
        val fr = tage.single { it.datum == freitagRuf }
        assertEquals(listOf(Balken(Spur.RUF_ABFRAGE, 18 * 60, 24 * 60)), fr.balken.filter { it.spur == Spur.RUF_ABFRAGE })
        assertEquals(
            listOf(Ereignis(18 * 60, Spur.RUF_ABFRAGE, "18:00", "Rufbereitschaft: Kalender wird ab jetzt stündlich geprüft")),
            fr.ereignisse
        )
        assertEquals(listOf(Balken(Spur.RUF_ABFRAGE, 0, 7 * 60)), tage.single { it.datum == samstag.plusDays(1) }.balken.filter { it.spur == Spur.RUF_ABFRAGE })

        // Gebunden an die Kette selbst: ihr erster Termin am Vortag ist der Beginn des Balkens.
        val ersterTermin = RufbereitschaftAbfrage.naechsteAbfrage(spannen, setOf("Rufbereitschaft"), ms(freitagRuf, 17, 30), zone)
        assertEquals(ms(freitagRuf, 18), ersterTermin)
    }

    @Test
    fun `ein freigegebener Tag zeigt keinen Dienst-Wecker, ein manueller bleibt`() {
        val mittwoch = LocalDate.of(2027, 1, 6)
        val frueh = typ("f", "Frühdienst", ShiftKategorie.DIENST, LocalTime.of(5, 0))
        val spannen = listOf(ShiftSpan("Frühdienst", ms(mittwoch, 6), ms(mittwoch, 14), ms(mittwoch, 5)))
        val wecker = listOf(
            AlarmInfo(id = 1, shiftId = "f", shiftName = "Frühdienst", triggerTime = ms(mittwoch, 5), formattedTime = "05:00", eventId = "ev-1"),
            AlarmInfo(id = 2, shiftId = "manual_1", shiftName = "Frühdienst (Manuell)", triggerTime = ms(mittwoch, 9), formattedTime = "09:00")
        )
        val config = ShiftConfig(definitions = listOf(frueh))

        val normal = tage(eingabe(config, spannen, wecker), mittwoch, mittwoch.plusDays(1)).single()
        assertEquals(listOf(Weckpunkt(5 * 60, false), Weckpunkt(9 * 60, false)), normal.weckpunkte)

        val frei = tage(eingabe(config, spannen, wecker, freieTage = setOf(mittwoch)), mittwoch, mittwoch.plusDays(1)).single()
        assertTrue(frei.freigegeben)
        assertEquals(listOf(Weckpunkt(9 * 60, false)), frei.weckpunkte)
        assertEquals(listOf("Wecker – Frühdienst (Manuell)"), frei.ereignisse.filter { it.spur == Spur.WECKER }.map { it.text })
        assertTrue("der Dienst findet nicht statt", frei.balken.none { it.spur == Spur.EINTRAG })
    }

    @Test
    fun `ein Tag mit Zeitumstellung hat 23 bzw 25 Stunden`() {
        val abendDanach = fenster(DimWann.ABEND_DANACH, von = 22 * 60, bis = 7 * 60, prozent = 40, beimWecker = false)
        val config = ShiftConfig(
            definitions = emptyList(),
            ohneKalendereintrag = OhneEintragEinstellungen(TypDimmen().mitFenster(listOf(abendDanach)), false)
        )

        val vor = tage(eingabe(config, emptyList()), LocalDate.of(2027, 3, 28), LocalDate.of(2027, 3, 29)).single()
        assertEquals(23 * 60, vor.minutenAmTag)
        // 00:00 bis 07:00 Wanduhr sind an diesem Tag sechs verstrichene Stunden.
        assertEquals(Balken(Spur.DIMMEN, 0, 6 * 60), vor.balken.first { it.spur == Spur.DIMMEN })
        assertEquals("07:00", vor.ereignisse.first { it.minute == 6 * 60 }.zeit)
        assertEquals(6f / 23f, vor.anteil(6 * 60), 1e-6f)

        val zurueck = tage(eingabe(config, emptyList()), LocalDate.of(2026, 10, 25), LocalDate.of(2026, 10, 26)).single()
        assertEquals(25 * 60, zurueck.minutenAmTag)
        assertEquals(Balken(Spur.DIMMEN, 0, 8 * 60), zurueck.balken.first { it.spur == Spur.DIMMEN })
        assertEquals("07:00", zurueck.ereignisse.first { it.minute == 8 * 60 }.zeit)
    }

    @Test
    fun `eine unlesbare Quelle erscheint als Gerade nicht lesbar und ihre Spuren fehlen`() {
        val mittwoch = LocalDate.of(2027, 1, 6)
        val frueh = typ(
            "f", "Frühdienst", ShiftKategorie.DIENST, LocalTime.of(5, 0),
            listOf(fenster(DimWann.NACHT_DAVOR, von = 22 * 60, bis = 5 * 60, prozent = 50, beimWecker = true))
        )
        val spannen = listOf(ShiftSpan("Frühdienst", ms(mittwoch, 6), ms(mittwoch, 14), ms(mittwoch, 5)))
        val config = ShiftConfig(definitions = listOf(frueh))

        val tag = tage(eingabe(config, spannen, typen = Quelle.Unbekannt), mittwoch, mittwoch.plusDays(1)).single()
        assertEquals(listOf(Spur.DIMMEN, Spur.NICHT_STOEREN, Spur.LICHT, Spur.RUF_ABFRAGE), tag.nichtLesbar)
        assertTrue(tag.balken.none { it.spur in tag.nichtLesbar })
        assertTrue("der Eintrag haengt nicht an der Konfiguration", tag.balken.any { it.spur == Spur.EINTRAG })
        assertEquals(
            "Gerade nicht lesbar: Dimmen, Nicht stören, Licht, Ruf-Abfrage. " +
                "Diese Spuren fehlen hier – das heißt nicht, dass dort nichts geschieht.",
            TagesleisteTexte.nichtLesbar(tag.nichtLesbar)
        )

        // Gegenprobe: gelesen gibt es die Spur.
        val gelesen = tage(eingabe(config, spannen), mittwoch, mittwoch.plusDays(1)).single()
        assertEquals(emptyList<Spur>(), gelesen.nichtLesbar)
        assertTrue(gelesen.balken.any { it.spur == Spur.DIMMEN })
    }
    @Test
    fun `Licht ohne Auto-Aus endet am Ende des Wecktags, nicht erfunden am Folgetag`() {
        val montag = LocalDate.of(2027, 1, 4)
        val frueh = typ("f", "Frühdienst", ShiftKategorie.DIENST, LocalTime.of(5, 0))
        fun regel(dauer: Int?) = HueSchedule(
            id = "r-$dauer", name = "Frühdienst", shiftPattern = "Frühdienst", enabled = true,
            timeRanges = listOf(
                HueTimeRange(listOf(HueLightAction(TargetType.GROUP, "1", actionType = ActionType.TURN_ON, on = true, duration = dauer, isGroup = true)))
            )
        )
        fun lichtTage(dauer: Int?) = inKalendertage(
            baender(
                TagesbandEingabe(
                    typen = Quelle.Bekannt(ShiftConfig(definitions = listOf(frueh))),
                    spannen = Quelle.Bekannt(listOf(ShiftSpan("Frühdienst", ms(montag, 6), ms(montag, 14), ms(montag, 5)))),
                    wecker = Quelle.Bekannt(listOf(AlarmInfo(id = 1, shiftId = "f", shiftName = "Frühdienst", triggerTime = ms(montag, 5), formattedTime = "05:00", eventId = "ev"))),
                    licht = Quelle.Bekannt(LichtQuelle(konfiguriert = true, regeln = listOf(regel(dauer))) { _, _, _, _ -> null }),
                    zone = zone
                ),
                ms(montag, 0), ms(montag.plusDays(2), 0)
            )
        )

        val offen = lichtTage(dauer = null)
        assertEquals(listOf(Balken(Spur.LICHT, 5 * 60, 24 * 60)), offen[0].balken.filter { it.spur == Spur.LICHT })
        assertEquals(listOf("Licht an"), offen[0].ereignisse.filter { it.spur == Spur.LICHT }.map { it.text })
        assertTrue("kein Licht am Folgetag", offen[1].balken.none { it.spur == Spur.LICHT })

        val mitAus = lichtTage(dauer = 30)
        assertEquals(listOf(Balken(Spur.LICHT, 5 * 60, 5 * 60 + 30)), mitAus[0].balken.filter { it.spur == Spur.LICHT })
        assertEquals(
            listOf("05:00" to "Licht an", "05:30" to "Licht aus"),
            mitAus[0].ereignisse.filter { it.spur == Spur.LICHT }.map { it.zeit to it.text }
        )
    }
}
