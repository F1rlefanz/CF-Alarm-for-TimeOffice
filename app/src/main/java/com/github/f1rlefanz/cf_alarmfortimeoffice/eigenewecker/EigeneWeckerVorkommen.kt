package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Ein Vorkommen eines eigenen Weckers: an [datum] um [weckzeitpunkt] (Epoch-Millis).
 *
 * @property alarmId deterministisch aus Praefix [ALARM_ID_PRAEFIX], Datum und Kennung - wie
 *   `ManualAlarmConstants.createManualAlarmId`, aber mit eigenem Praefix, damit ein eigener Wecker
 *   nie die Kennung eines manuellen bekommt.
 * @property shiftId `eigen_<id>_<yyyyMMdd>` ([SHIFT_ID_PRAEFIX]).
 */
data class EigenesVorkommen(
    val datum: LocalDate,
    val weckzeitpunkt: Long,
    val alarmId: Int,
    val shiftId: String
)

const val ALARM_ID_PRAEFIX = "EIGEN_"
const val SHIFT_ID_PRAEFIX = "eigen_"

/** ID-BILDUNG, kein Anzeige-Format: festgeschrieben, der Text geht in Kennungen ein. */
private val ID_DATUM: DateTimeFormatter = DateTimeFormatter.ofPattern(DateTimeFormats.ID_DATE_COMPACT)

/**
 * REINE FUNKTION: die Vorkommen von [wecker] mit Weckzeitpunkt im halboffenen Fenster
 * [[von], [bis]), nach Weckzeitpunkt sortiert.
 *
 * „IN DER ZUKUNFT“ (Festlegung des Betreuers fuer den einmaligen Wecker) ist der Fensteranfang: wer
 * Wecker stellt, gibt `von = jetzt`. Eine Funktion ohne Uhr kann „jetzt“ nicht selbst wissen, und
 * ein zweiter Zeitparameter neben [von] haette zwei Anfaenge, die sich widersprechen koennen.
 * Damit gilt dieselbe Grenze fuer beide Formen: ein Vorkommen genau um [von] zaehlt, eines davor nicht.
 *
 * - `aktiv = false` -> keine.
 * - Einmalig -> hoechstens eines, an [EigenerWecker.datum].
 * - Wiederkehrend -> jeder Tag in [EigenerWecker.wochentage].
 * - Sommerzeit: siehe [weckzeitpunkt].
 */
fun vorkommen(wecker: EigenerWecker, von: Instant, bis: Instant, zone: ZoneId): List<EigenesVorkommen> {
    if (!wecker.aktiv || !von.isBefore(bis)) return emptyList()

    val tage: Sequence<LocalDate> = wecker.datum?.let { sequenceOf(it) } ?: run {
        // Ein Tag Rand auf jeder Seite, damit am Fensterrand kein Tag fehlt (Umstellungsnaechte);
        // gefiltert wird ohnehin am Zeitpunkt.
        val erster = von.atZone(zone).toLocalDate().minusDays(1)
        val letzter = bis.atZone(zone).toLocalDate().plusDays(1)
        generateSequence(erster) { it.plusDays(1) }
            .takeWhile { !it.isAfter(letzter) }
            .filter { it.dayOfWeek in wecker.wochentage }
    }

    return tage
        .map { datum -> datum to weckzeitpunkt(datum, wecker.weckzeit, zone) }
        .filter { (_, zeitpunkt) -> !zeitpunkt.isBefore(von) && zeitpunkt.isBefore(bis) }
        .map { (datum, zeitpunkt) ->
            EigenesVorkommen(
                datum = datum,
                weckzeitpunkt = zeitpunkt.toEpochMilli(),
                alarmId = eigeneAlarmId(wecker.id, datum),
                shiftId = eigeneShiftId(wecker.id, datum)
            )
        }
        .sortedBy { it.weckzeitpunkt }
        .toList()
}

/**
 * Der Weckzeitpunkt von [weckzeit] an [datum] in [zone].
 *
 * - **Nicht existierende Uhrzeit** (Fruehjahr, 02:30 in Europe/Berlin): die erste gueltige danach,
 *   also der Umstellungszeitpunkt (03:00). `ZonedDateTime.of` allein schoebe um die Lueckenlaenge
 *   weiter (03:30) - eine halbe Stunde zu spaet geweckt.
 * - **Doppelte Uhrzeit** (Herbst, 02:30 gibt es zweimal): die fruehere (Sommerzeit-Offset).
 */
fun weckzeitpunkt(datum: LocalDate, weckzeit: LocalTime, zone: ZoneId): Instant {
    val lokal = datum.atTime(weckzeit)
    val uebergang = zone.rules.getTransition(lokal)
    return if (uebergang != null && uebergang.isGap) uebergang.instant
    else lokal.atZone(zone).toInstant() // bei Ueberlappung: der fruehere Offset
}

fun eigeneAlarmId(id: String, datum: LocalDate): Int =
    "$ALARM_ID_PRAEFIX${datum.format(ID_DATUM)}$id".hashCode()

fun eigeneShiftId(id: String, datum: LocalDate): String =
    "$SHIFT_ID_PRAEFIX${id}_${datum.format(ID_DATUM)}"
