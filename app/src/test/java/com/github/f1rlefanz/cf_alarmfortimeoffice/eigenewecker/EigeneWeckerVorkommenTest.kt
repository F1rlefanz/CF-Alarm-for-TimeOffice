package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Die Vorkommen eines eigenen Weckers (#286): welche Weckzeitpunkte der spaetere Abgleich (#291)
 * stellen wird. Zeitzone fest Europe/Berlin, damit die Sommerzeit-Faelle echte Umstellungen treffen.
 */
class EigeneWeckerVorkommenTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val id = "3f2b8c1e-5d4a-4e6f-9a7b-1c2d3e4f5a6b"

    private fun um(datum: LocalDate, zeit: String): Instant =
        datum.atTime(LocalTime.parse(zeit)).atZone(zone).toInstant()

    private fun einmalig(datum: LocalDate, zeit: String = "06:30", aktiv: Boolean = true) =
        EigenerWecker(id = id, weckzeit = LocalTime.parse(zeit), datum = datum, aktiv = aktiv)

    private fun wiederkehrend(vararg tage: DayOfWeek, zeit: String = "06:30", aktiv: Boolean = true) =
        EigenerWecker(id = id, weckzeit = LocalTime.parse(zeit), wochentage = tage.toSet(), aktiv = aktiv)

    // Mittwoch, 30.12.2026, 12:00 - "jetzt"
    private val heute = LocalDate.of(2026, 12, 30)
    private val jetzt = um(heute, "12:00")
    private val inZweiWochen = jetzt.plusSeconds(14 * 24 * 3600L)

    @Test
    fun `einmalig gestern ergibt kein Vorkommen`() {
        assertEquals(emptyList<EigenesVorkommen>(), vorkommen(einmalig(heute.minusDays(1)), jetzt, inZweiWochen, zone))
    }

    @Test
    fun `einmalig heute zaehlt nur, wenn die Weckzeit nicht vor dem Fensteranfang liegt`() {
        // 06:30 ist um 12:00 schon vorbei, 18:00 noch nicht; genau 12:00 zaehlt (halboffen [von, bis)).
        assertEquals(0, vorkommen(einmalig(heute, "06:30"), jetzt, inZweiWochen, zone).size)
        assertEquals(1, vorkommen(einmalig(heute, "18:00"), jetzt, inZweiWochen, zone).size)
        assertEquals(1, vorkommen(einmalig(heute, "12:00"), jetzt, inZweiWochen, zone).size)
        // ... und am Ende: ein Vorkommen genau um `bis` liegt ausserhalb.
        assertEquals(0, vorkommen(einmalig(heute, "18:00"), jetzt, um(heute, "18:00"), zone).size)
    }

    @Test
    fun `einmalig morgen ergibt genau ein Vorkommen mit Datum, Zeitpunkt und Kennungen`() {
        val morgen = heute.plusDays(1)
        val ergebnis = vorkommen(einmalig(morgen), jetzt, inZweiWochen, zone)

        assertEquals(1, ergebnis.size)
        val v = ergebnis.single()
        assertEquals(morgen, v.datum)
        assertEquals(um(morgen, "06:30").toEpochMilli(), v.weckzeitpunkt)
        assertEquals("eigen_${id}_20261231", v.shiftId)
        assertEquals("EIGEN_20261231$id".hashCode(), v.alarmId)
    }

    @Test
    fun `einmalig ausserhalb des Fensters ergibt keines`() {
        assertEquals(0, vorkommen(einmalig(heute.plusDays(20)), jetzt, inZweiWochen, zone).size)
    }

    @Test
    fun `Mo Mi Fr ueber zwei Wochen ergibt sechs Vorkommen an genau diesen Tagen`() {
        val montag = LocalDate.of(2027, 1, 4)
        val von = um(montag, "00:00")
        val bis = um(montag.plusDays(14), "00:00")

        val ergebnis = vorkommen(
            wiederkehrend(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), von, bis, zone
        )

        assertEquals(6, ergebnis.size)
        assertEquals(
            listOf(4, 6, 8, 11, 13, 15).map { LocalDate.of(2027, 1, it) },
            ergebnis.map { it.datum }
        )
        ergebnis.forEach { assertEquals(um(it.datum, "06:30").toEpochMilli(), it.weckzeitpunkt) }
        // Jeder Tag hat seine eigene Kennung - sonst ersetzte ein Wecker den naechsten.
        assertEquals(6, ergebnis.map { it.alarmId }.toSet().size)
        assertEquals(6, ergebnis.map { it.shiftId }.toSet().size)
    }

    @Test
    fun `inaktiv ergibt keine Vorkommen, einmalig wie wiederkehrend`() {
        assertEquals(0, vorkommen(einmalig(heute.plusDays(1), aktiv = false), jetzt, inZweiWochen, zone).size)
        assertEquals(0, vorkommen(wiederkehrend(*DayOfWeek.values(), aktiv = false), jetzt, inZweiWochen, zone).size)
    }

    @Test
    fun `02 30 am Tag der Umstellung auf Sommerzeit wird 03 00`() {
        // 28.03.2027: in Berlin springt die Uhr von 02:00 auf 03:00, 02:30 gibt es nicht.
        val umstellung = LocalDate.of(2027, 3, 28)
        val von = um(umstellung, "00:00")
        val bis = um(umstellung.plusDays(1), "00:00")

        val v = vorkommen(einmalig(umstellung, "02:30"), von, bis, zone).single()

        val erwartet = LocalDateTime.of(2027, 3, 28, 3, 0).atOffset(ZoneOffset.ofHours(2)).toInstant()
        assertEquals(erwartet.toEpochMilli(), v.weckzeitpunkt)
        assertEquals(LocalTime.of(3, 0), Instant.ofEpochMilli(v.weckzeitpunkt).atZone(zone).toLocalTime())
    }

    @Test
    fun `02 30 am Tag der Umstellung auf Winterzeit nimmt das fruehere Vorkommen`() {
        // 31.10.2027: 02:30 gibt es zweimal (+02:00, dann +01:00); gemeint ist das erste.
        val umstellung = LocalDate.of(2027, 10, 31)
        val von = um(umstellung, "00:00")
        val bis = um(umstellung.plusDays(1), "00:00")

        val v = vorkommen(wiederkehrend(DayOfWeek.SUNDAY, zeit = "02:30"), von, bis, zone).single()

        val frueher = LocalDateTime.of(2027, 10, 31, 2, 30).atOffset(ZoneOffset.ofHours(2)).toInstant()
        assertEquals(frueher.toEpochMilli(), v.weckzeitpunkt)
    }

    @Test
    fun `eigene Kennungen kollidieren nicht mit dem Praefix des manuellen Weckers`() {
        val datum = heute.plusDays(1)
        val v = vorkommen(einmalig(datum), jetzt, inZweiWochen, zone).single()
        // createManualAlarmId bildet "MANUAL_<yyyyMMdd><shiftId>" - mit derselben Kennung darf nicht
        // dieselbe Alarm-ID herauskommen.
        assertNotEquals("MANUAL_20261231$id".hashCode(), v.alarmId)
        assertTrue(v.shiftId.startsWith(SHIFT_ID_PRAEFIX))
    }

    @Test
    fun `leeres oder verkehrtes Fenster ergibt keine Vorkommen`() {
        val w = wiederkehrend(*DayOfWeek.values())
        assertEquals(0, vorkommen(w, jetzt, jetzt, zone).size)
        assertEquals(0, vorkommen(w, inZweiWochen, jetzt, zone).size)
    }
}
