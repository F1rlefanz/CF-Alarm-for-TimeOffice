package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreigabeQuellen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.KonfliktBereich
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Tagesband
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.SkipLage
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerEintrag
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerTag
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.baueWeckerTage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Der Kopf einer Tageskarte im Bereich „Wecker“ (Umbau #289, Prototyp `woche`): Code-Chip, Name, die Achse des
 * Bandes und der Konflikttext. Die Karte ist Compose und nicht renderbar; was sie sagt, steht in diesen reinen
 * Funktionen.
 */
class TagesbandKopfTest {

    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")

    private fun ms(text: String): Long = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()

    private val jetzt = ms("2026-10-14T12:00")

    private fun typ(id: String, name: String, kategorie: ShiftKategorie) = ShiftDefinition(
        id = id,
        name = name,
        keywords = listOf(name),
        alarmTime = LocalTime.of(5, 0)
    ).mitKategorie(kategorie)

    private val config = ShiftConfig(
        definitions = listOf(
            typ("f", "Frühdienst", ShiftKategorie.DIENST),
            typ("frei", "Frei", ShiftKategorie.FREI)
        )
    )

    private fun alarm(id: Int, zeit: String, name: String = "Frühdienst", eventId: String = "event_$id") = AlarmInfo(
        id = id,
        shiftId = "shift_$id",
        shiftName = name,
        triggerTime = ms(zeit),
        formattedTime = zeit.substringAfter('T'),
        eventId = eventId
    )

    private fun tage(
        alarme: List<AlarmInfo> = emptyList(),
        hand: Set<LocalDate> = emptySet(),
        kalender: Set<LocalDate> = emptySet(),
        spannen: List<ShiftSpan> = emptyList()
    ): List<WeckerTag> = baueWeckerTage(
        alarme, spannen, FreigabeQuellen(hand = hand, kalender = kalender), SkipLage.KEIN, emptyList(), jetzt, berlin, emptyMap()
    )

    @Test
    fun `ein freigegebener Tag nennt den ausfallenden Dienst und dass er sich wie ohne Eintrag verhaelt`() {
        val tag = LocalDate.of(2026, 10, 15)
        val liste = tage(alarme = listOf(alarm(1, "2026-10-15T05:00")), hand = setOf(tag))
        val kopf = tagesbandKopf(liste.single(), "F", config)
        assertEquals("Dienst fällt aus (Frühdienst) – wie ohne Eintrag", kopf.name)
        // Die feste Zeile hat keine Kategorie: gestrichelter Chip, der Code des ausgefallenen Dienstes bleibt stehen.
        assertNull(kopf.kategorie)
        assertEquals("F", kopf.code)
    }

    @Test
    fun `ein freigegebener Tag ohne bekannten Dienst erfindet keinen Typ`() {
        val tag = LocalDate.of(2026, 10, 16)
        val kopf = tagesbandKopf(tage(hand = setOf(tag)).single(), null, config)
        assertEquals("Dienst fällt aus – wie ohne Eintrag", kopf.name)
        assertEquals(KEIN_CODE, kopf.code)
    }

    @Test
    fun `der Dienst eines freigegebenen Tages kommt auch ohne Wecker aus der Spanne`() {
        val tag = LocalDate.of(2026, 10, 15)
        val spanne = ShiftSpan("Frühdienst", ms("2026-10-15T06:00"), ms("2026-10-15T14:00"), ms("2026-10-15T05:00"))
        val kopf = tagesbandKopf(tage(hand = setOf(tag), spannen = listOf(spanne)).single(), "F", config)
        assertEquals("Dienst fällt aus (Frühdienst) – wie ohne Eintrag", kopf.name)
    }

    @Test
    fun `ein Tag ohne Eintrag mit wie Frei sagt es und ist die feste Zeile`() {
        val liste = tage(alarme = listOf(alarm(2, "2026-10-16T08:00", name = "Frei", eventId = AlarmUseCase.ohneEintragKennung(LocalDate.of(2026, 10, 16)))))
        val kopf = tagesbandKopf(liste.single(), null, config)
        assertEquals("Nichts eingetragen – verhält sich wie Frei", kopf.name)
        assertNull(kopf.kategorie)
        // Kein Termin, kein Code: „–“, nie ein erfundener.
        assertEquals("–", kopf.code)
    }

    @Test
    fun `ein Diensttag zeigt den Typ in der Farbe seiner Kategorie, ein Tag ohne geladenen Termin den Strich`() {
        val liste = tage(alarme = listOf(alarm(1, "2026-10-15T05:00")))
        assertEquals(TagesbandKopf("IMCF", ShiftKategorie.DIENST, "Frühdienst"), tagesbandKopf(liste.single(), "IMCF", config))
        // Termin jenseits des geladenen Teils (#302): der Chip sagt „–“, der Name nennt den Typ trotzdem.
        assertEquals(TagesbandKopf("–", ShiftKategorie.DIENST, "Frühdienst"), tagesbandKopf(liste.single(), null, config))
    }

    @Test
    fun `Nicht wecken bleibt am Wecker mit dem Weckzeitpunkt als Anker`() {
        val liste = tage(alarme = listOf(alarm(1, "2026-10-15T05:00")))
        val wecker = liste.single().eintraege.single() as WeckerEintrag.Wecker
        assertTrue(wecker.nichtWeckenMoeglich)
        // Der Knopf reicht diesen Weckzeitpunkt weiter (`onNichtWecken(wecker.triggerTime)`): er ist das Ziel, das der Nutzer sah.
        assertEquals(ms("2026-10-15T05:00"), wecker.triggerTime)
    }

    @Test
    fun `die Achse steht an der Uhrzeit, auch an Tagen mit Zeitumstellung`() {
        fun band(datum: LocalDate, minuten: Int) = Tagesband(datum, minuten, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false)
        // Normaler Tag: Viertel der Breite.
        assertEquals(listOf(6 to 0.25f, 12 to 0.5f, 18 to 0.75f), achsenAnteile(band(LocalDate.of(2026, 10, 14), 1440), berlin))
        // 29.03.2026: 23 Stunden - 06:00 liegt nach 5 verstrichenen Stunden (300 von 1380 Minuten).
        val fruehjahr = achsenAnteile(band(LocalDate.of(2026, 3, 29), 1380), berlin)
        assertEquals(300f / 1380f, fruehjahr[0].second, 1e-6f)
        assertEquals(660f / 1380f, fruehjahr[1].second, 1e-6f)
        // 25.10.2026: 25 Stunden - 06:00 liegt nach 7 verstrichenen Stunden (420 von 1500 Minuten).
        val herbst = achsenAnteile(band(LocalDate.of(2026, 10, 25), 1500), berlin)
        assertEquals(420f / 1500f, herbst[0].second, 1e-6f)
    }

    @Test
    fun `ein freigegebener Tag nennt keinen eigenen Wecker als ausfallenden Dienst`() {
        val tag = LocalDate.of(2026, 10, 15)
        val eigener = alarm(3, "2026-10-15T08:00", name = "Spätdienst" + MANUELLER_ALARM_SUFFIX, eventId = "")
            .copy(shiftId = "manual_3")
        val mitDienst = tage(alarme = listOf(alarm(1, "2026-10-15T05:00"), eigener), hand = setOf(tag))
        assertEquals("Dienst fällt aus (Frühdienst) – wie ohne Eintrag", tagesbandKopf(mitDienst.single(), "F", config).name)
        // Ohne Dienst am Tag bleibt nur der eigene Wecker: kein ausfallender Dienst, kein erfundener Typ.
        val nurEigener = tage(alarme = listOf(eigener), hand = setOf(tag))
        assertEquals("Dienst fällt aus – wie ohne Eintrag", tagesbandKopf(nurEigener.single(), null, config).name)
        // Und ein Tag NUR mit eigenem Wecker bekommt weder Typname noch Dienstfarbe.
        assertEquals(TagesbandKopf("–", null, null), tagesbandKopf(tage(alarme = listOf(eigener)).single(), null, config))
    }

    /** Ein Band mit Konflikten; `true` = der Konflikt beginnt an diesem Tag. */
    private fun band(datum: LocalDate, vararg konflikte: Pair<String, Boolean>) = Tagesband(
        datum, 1440, emptyList(), emptyList(), konflikte.map { KonfliktBereich(0, 60, it.first, beginntHier = it.second) },
        emptyList(), emptyList(), false
    )

    @Test
    fun `der Konfliktsatz steht am Beginn-Tag, oder am ersten angezeigten, wenn der Beginn-Tag fehlt`() {
        val so = LocalDate.of(2026, 10, 18)
        val mo = so.plusDays(1)
        val satz = "Dieselbe Nacht gehört zwei Tagen: So … und Mo …."
        // Der Beginn-Tag (So) steht nicht in der Liste: der Satz gehoert an den Montag, nicht ins Leere.
        assertEquals(mapOf(mo to satz), konfliktTexte(listOf(mo), mapOf(mo to band(mo, satz to false))))
        // Stehen beide Tage da, steht er nur am Beginn-Tag.
        assertEquals(
            mapOf(so to satz),
            konfliktTexte(listOf(so, mo), mapOf(so to band(so, satz to true), mo to band(mo, satz to false)))
        )
        // Ohne Konflikt gibt es keinen Eintrag.
        assertTrue(konfliktTexte(listOf(mo), mapOf(mo to band(mo))).isEmpty())
    }

    @Test
    fun `derselbe Satz an zwei getrennten Konflikttagen steht an beiden`() {
        val di = LocalDate.of(2026, 10, 20)
        val do_ = di.plusDays(2)
        // `tagesKonflikte` nennt weder Tag noch Uhrzeit: zwei Konflikte mit demselben Wortlaut, zwei Rahmen, zwei Saetze.
        val satz = "Zwei Einträge am selben Tag wollen verschieden dimmen: „A“ und „B“."
        val ergebnis = konfliktTexte(
            listOf(di, do_),
            mapOf(di to band(di, satz to true), do_ to band(do_, satz to true))
        )
        assertEquals(mapOf(di to satz, do_ to satz), ergebnis)
    }
}
