package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Die Zeitrechnung der stuendlichen Rufbereitschafts-Abfrage.
 *
 * DER VORFALL, gegen den sie gebaut ist (16.09.2026): Rufbereitschaft den ganzen Tag, um 08:51 ein
 * nachgetragener Spaetdienst mit Weckzeit 12:30, die 6h-Wartung lief um 08:10 und 14:10 - der
 * Wecker blieb stumm. Mit stuendlicher Abfrage haetten 09:00, 10:00, 11:00 und 12:00 den Dienst
 * gesehen. Die Tests unten halten genau diesen Tag fest.
 *
 * SEIT #272 (Umbau Etappe 5, SPEC E13) beginnt die Kette schon um 18:00 am Vortag. Ab da haengt
 * die Rechnung an der Wanduhr - deshalb bekommt jeder Aufruf die Zone ausdruecklich (Berlin), nie
 * die der Maschine.
 */
class RufbereitschaftAbfrageTest {

    private val h = TimeUnit.HOURS.toMillis(1)
    private val min = TimeUnit.MINUTES.toMillis(1)
    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")

    // 16.09.2026 00:00 Europe/Berlin (= 15.09. 22:00 UTC), der Tag des Vorfalls.
    private val tag0 = 1_789_509_600_000L

    private fun ms(t: LocalDateTime): Long = t.atZone(berlin).toInstant().toEpochMilli()

    private fun naechste(spans: List<ShiftSpan>, now: Long, name: String = "AD"): Long? =
        RufbereitschaftAbfrage.naechsteAbfrage(spans, setOf(name), now, berlin)

    /** Die Folge der Kette: jeder Termin plant vom gerade gefeuerten aus den naechsten. */
    private fun folge(spans: List<ShiftSpan>, ab: Long, name: String = "AD"): List<Long> {
        val termine = mutableListOf<Long>()
        var jetzt = ab
        while (true) {
            val n = naechste(spans, jetzt, name) ?: break
            termine += n
            jetzt = n
        }
        return termine
    }

    private fun ganztags(name: String = "Abrufdienst") = ShiftSpan(
        shiftName = name, startTime = tag0, endTime = tag0 + 24 * h, alarmTriggerTime = tag0 + 5 * h
    )

    @Test
    fun `der reale Tag - um 08 51 ist die naechste Abfrage 09 00`() {
        val now = tag0 + 8 * h + 51 * min

        val next = RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), now, berlin)

        assertEquals(tag0 + 9 * h, next)
    }

    @Test
    fun `nach dem Tick um 09 00 ist die naechste 10 00 - nie derselbe Termin noch einmal`() {
        // Der Tick plant seinen Nachfolger im finally der Wartung. Liegt "jetzt" ein paar
        // Millisekunden VOR dem gerade gefeuerten Termin (Uhren-Schlupf), darf nicht 09:00 wieder
        // herauskommen - das waere ein sofortiger zweiter Wartungslauf.
        val kurzVor = tag0 + 9 * h - 5
        val kurzNach = tag0 + 9 * h + 400

        assertEquals(tag0 + 10 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), kurzVor, berlin))
        assertEquals(tag0 + 10 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), kurzNach, berlin))
    }

    @Test
    fun `ohne Rufbereitschafts-Schicht gibt es keine Abfrage`() {
        val now = tag0 + 8 * h

        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), emptySet(), now, berlin))
        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags("Spaetschicht")), setOf("Abrufdienst"), now, berlin))
    }

    @Test
    fun `der Name wird EXAKT verglichen - wie der DND-Cutoff`() {
        val now = tag0 + 8 * h

        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags("abrufdienst")), setOf("Abrufdienst"), now, berlin))
    }

    @Test
    fun `vor Beginn laeuft das Vortagsraster, nach seinem letzten Termin ist der Beginn der naechste`() {
        // Bis #272 hiess dieser Test "vor Beginn der Spanne ist der Beginn selbst der erste
        // Termin" und erwartete um 18:00 die 21:00. Seit E13 laeuft ab 18:00 am Vortag das
        // Vortagsraster - um 18:00 ist der naechste Termin 19:00 (bewusste Verhaltensaenderung).
        val abends = ShiftSpan("Bereitschaft", tag0 + 21 * h, tag0 + 30 * h, tag0 + 20 * h)

        assertEquals(tag0 + 19 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(abends), setOf("Bereitschaft"), tag0 + 18 * h, berlin))
        assertEquals(tag0 + 21 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(abends), setOf("Bereitschaft"), tag0 + 20 * h + 30 * min, berlin))
    }

    @Test
    fun `das Raster laeuft ab Spannenbeginn, nicht ab Wanduhr-Stunde`() {
        val abends = ShiftSpan("Bereitschaft", tag0 + 21 * h + 30 * min, tag0 + 30 * h, tag0 + 20 * h)

        val next = RufbereitschaftAbfrage.naechsteAbfrage(listOf(abends), setOf("Bereitschaft"), tag0 + 21 * h + 45 * min, berlin)

        assertEquals(tag0 + 22 * h + 30 * min, next)
    }

    @Test
    fun `nach dem Ende der Spanne kommt nichts mehr`() {
        // Letzter Rasterpunkt einer Ganztagesspanne ist 23:00; 24:00 ist das Ende und zaehlt nicht.
        assertEquals(tag0 + 23 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), tag0 + 22 * h + 30 * min, berlin))
        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), tag0 + 23 * h + 30 * min, berlin))
        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(ganztags()), setOf("Abrufdienst"), tag0 + 30 * h, berlin))
    }

    @Test
    fun `ueber mehrere Spannen gewinnt der frueheste Termin`() {
        val heute = ganztags()
        val morgen = ShiftSpan("Abrufdienst", tag0 + 24 * h, tag0 + 48 * h, tag0 + 29 * h)

        val next = RufbereitschaftAbfrage.naechsteAbfrage(listOf(morgen, heute), setOf("Abrufdienst"), tag0 + 10 * h, berlin)

        assertEquals(tag0 + 11 * h, next)
    }

    @Test
    fun `eine Spanne innerhalb des Mindestabstands rutscht auf den naechsten Rasterpunkt`() {
        val gleich = ShiftSpan("Bereitschaft", tag0 + 10 * h, tag0 + 20 * h, tag0 + 9 * h)
        val now = tag0 + 10 * h - 10_000 // 10 s vor Beginn

        assertEquals(tag0 + 11 * h, RufbereitschaftAbfrage.naechsteAbfrage(listOf(gleich), setOf("Bereitschaft"), now, berlin))
    }

    @Test
    fun `eine kaputte Spanne mit Ende vor Beginn wird ignoriert`() {
        val kaputt = ShiftSpan("Abrufdienst", tag0 + 5 * h, tag0 + 2 * h, tag0)

        assertNull(RufbereitschaftAbfrage.naechsteAbfrage(listOf(kaputt), setOf("Abrufdienst"), tag0, berlin))
    }

    // ── Vortagsfenster ab 18:00 (#272, SPEC E13) ───────────────────────────────────────────────

    private val rufMorgen = ShiftSpan(
        "AD",
        startTime = ms(LocalDateTime.of(2027, 1, 13, 7, 0)),
        endTime = ms(LocalDateTime.of(2027, 1, 14, 7, 0)),
        alarmTriggerTime = ms(LocalDateTime.of(2027, 1, 13, 6, 0))
    )

    @Test
    fun `Rufdienst morgen 07 00 - die Abfrage beginnt heute um 18 00`() {
        val heute = LocalDate.of(2027, 1, 12)
        val morgen = heute.plusDays(1)

        assertEquals(ms(heute.atTime(18, 0)), naechste(listOf(rufMorgen), ms(heute.atTime(17, 0))))
        assertEquals(ms(heute.atTime(19, 0)), naechste(listOf(rufMorgen), ms(heute.atTime(18, 0, 30))))
        // Der Beginn selbst kommt aus dem Raster der Spanne, nicht doppelt aus dem Vortagsraster.
        assertEquals(ms(morgen.atTime(7, 0)), naechste(listOf(rufMorgen), ms(morgen.atTime(6, 30))))
        assertEquals(ms(morgen.atTime(8, 0)), naechste(listOf(rufMorgen), ms(morgen.atTime(7, 0))))
    }

    @Test
    fun `ganztaegige Spanne ab 00 00 - Vortag 18 00 bis 23 00, dann 00 00 und weiter stuendlich`() {
        val tag = LocalDate.of(2027, 1, 13)
        // So steht ein Google-Ganztagstermin im ShiftSpan: 00:00 bis 23:59.
        val ganztags = ShiftSpan("AD", ms(tag.atStartOfDay()), ms(tag.atTime(23, 59)), ms(tag.atTime(5, 0)))

        val termine = folge(listOf(ganztags), ms(tag.minusDays(1).atTime(17, 0)))

        val erwartet = (0 until 30).map { ms(tag.minusDays(1).atTime(18, 0)) + it * h }
        assertEquals(erwartet, termine)
        assertEquals(LocalTime.of(23, 0), lokal(termine[5]).toLocalTime())
        assertEquals(tag.atStartOfDay(), lokal(termine[6]))
    }

    @Test
    fun `Beginn 21 30 - Vortagsraster auf vollen Stunden ab Vortag 18 00, dann 21 30, 22 30`() {
        // Beginn Mi 21:30 -> Vortag ist Di, also ab Di 18:00 (Festlegung des Betreuers: woertlich
        // der Kalendertag vor dem Beginn, auch bei einem Beginn am Abend).
        val mi = LocalDate.of(2027, 1, 13)
        val spanne = ShiftSpan("AD", ms(mi.atTime(21, 30)), ms(mi.plusDays(1).atTime(7, 0)), ms(mi.atTime(20, 30)))

        val termine = folge(listOf(spanne), ms(mi.minusDays(1).atTime(17, 0)))

        val vortag = (0 until 28).map { ms(mi.minusDays(1).atTime(18, 0)) + it * h } // Di 18:00 ... Mi 21:00
        val ab = (0 until 10).map { ms(mi.atTime(21, 30)) + it * h }                  // Mi 21:30 ... Do 06:30
        assertEquals(vortag + ab, termine)
        assertEquals(mi.atTime(21, 0), lokal(termine[27]))
        assertEquals(mi.atTime(21, 30), lokal(termine[28]))
        assertEquals(mi.atTime(22, 30), lokal(termine[29]))
    }

    @Test
    fun `zwei Ruftage hintereinander - keine Luecke, kein Termin doppelt`() {
        val tag2 = rufMorgen.copy(
            startTime = rufMorgen.endTime,
            endTime = ms(LocalDateTime.of(2027, 1, 15, 7, 0)),
            alarmTriggerTime = ms(LocalDateTime.of(2027, 1, 14, 6, 0))
        )

        val termine = folge(listOf(tag2, rufMorgen), ms(LocalDateTime.of(2027, 1, 12, 17, 0)))

        // Di 18:00 bis ausschliesslich Fr 07:00, ohne Unterbrechung: 61 Termine.
        val erwartet = (0 until 61).map { ms(LocalDateTime.of(2027, 1, 12, 18, 0)) + it * h }
        assertEquals(erwartet, termine)
        assertEquals(termine.size, termine.toSet().size)
        assertTrue(termine.zipWithNext().all { (a, b) -> b - a == h })
    }

    @Test
    fun `Nacht mit Zeitumstellung - erster Termin 18 00 Ortszeit, Abstand immer genau 1 h`() {
        // 28.03.2027: um 02:00 springt die Uhr auf 03:00. Die Kette zaehlt ABSOLUTE Stunden ab
        // 18:00 Ortszeit (ZonedDateTime.plusHours), die Wanduhr ueberspringt also 02:00.
        val beginn = ZonedDateTime.of(LocalDateTime.of(2027, 3, 28, 7, 0), berlin)
        val spanne = ShiftSpan(
            "AD", beginn.toInstant().toEpochMilli(), beginn.plusHours(8).toInstant().toEpochMilli(),
            beginn.minusHours(1).toInstant().toEpochMilli()
        )

        val termine = folge(listOf(spanne), ms(LocalDateTime.of(2027, 3, 27, 17, 0)))

        val vortagAnker = ZonedDateTime.of(LocalDateTime.of(2027, 3, 27, 18, 0), berlin)
        val vortag = generateSequence(vortagAnker) { it.plusHours(1) }
            .takeWhile { it.isBefore(beginn) }
            .map { it.toInstant().toEpochMilli() }
            .toList()
        assertEquals(12, vortag.size) // 18..01 Uhr (8) + 03..06 Uhr (4), keine 02:00
        assertEquals(vortag + (0 until 8).map { beginn.toInstant().toEpochMilli() + it * h }, termine)
        assertEquals(LocalDateTime.of(2027, 3, 27, 18, 0), lokal(termine.first()))
        assertTrue(termine.zipWithNext().all { (a, b) -> b - a == h })
        assertTrue(termine.none { lokal(it).hour == 2 })
    }

    @Test
    fun `freigegebener Ruftag - keine Vortagstermine`() {
        // Die Freigabe wirkt ueber FreieTageStore.filtereSpannen VOR naechsteAbfrage (wie in
        // reschedule) - naechsteAbfrage selbst kennt keine Freigaben.
        val heute = LocalDate.of(2027, 1, 12)
        val now = ms(heute.atTime(17, 0))

        // Gegenprobe: ohne Freigabe fragt die Kette ab heute 18:00 ab.
        assertEquals(ms(heute.atTime(18, 0)), naechste(FreieTageStore.filtereSpannen(listOf(rufMorgen), emptySet(), berlin), now))
        // Der Ruftag (Tag der Weckzeit) ist freigegeben: auch am Vortag keine Abfrage.
        assertNull(naechste(FreieTageStore.filtereSpannen(listOf(rufMorgen), setOf(heute.plusDays(1)), berlin), now))
        // Freigegeben ist nur der Vortag selbst: die Rufbereitschaft morgen steht, also bleibt es bei 18:00.
        assertEquals(ms(heute.atTime(18, 0)), naechste(FreieTageStore.filtereSpannen(listOf(rufMorgen), setOf(heute), berlin), now))
    }

    private fun lokal(epochMs: Long): LocalDateTime =
        java.time.Instant.ofEpochMilli(epochMs).atZone(berlin).toLocalDateTime()
}
