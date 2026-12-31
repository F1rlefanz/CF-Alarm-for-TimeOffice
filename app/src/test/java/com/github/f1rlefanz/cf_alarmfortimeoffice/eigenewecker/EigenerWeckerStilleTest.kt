package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.AlarmReceiver
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * #291: Ein Vorkommen eines eigenen Weckers ist still allein ueber `AlarmInfo.isSilent` - ein Typ,
 * der genauso heisst, redet nie mit (Festlegung des Betreuers). Die Kerntests in
 * `AlarmReceiverSilentGateTest` bleiben unveraendert.
 */
class EigenerWeckerStilleTest {

    private val zone = ZoneId.of("Europe/Berlin")

    private fun vorkommen(stumm: Boolean): AlarmInfo {
        val wecker = EigenerWecker(id = "w1", name = "Lichtwecker", weckzeit = LocalTime.of(6, 0),
            datum = LocalDate.of(2035, 6, 4), stumm = stumm)
        val v = EigenesVorkommen(LocalDate.of(2035, 6, 4), 0L, eigeneAlarmId("w1", LocalDate.of(2035, 6, 4)),
            eigeneShiftId("w1", LocalDate.of(2035, 6, 4)))
        return EigeneWeckerAbgleich.alsAlarm(wecker, v, zone)
    }

    /** Beide Namensformen als stumme Typen: der reine Name und der Anzeigename samt Anhaengsel. */
    private val stummeGleichnamige = listOf("Lichtwecker", "Lichtwecker$MANUELLER_ALARM_SUFFIX").map {
        ShiftDefinition(id = it, name = it, keywords = listOf("LW"), alarmTime = LocalTime.of(6, 0), isSilent = true)
    }

    @Test
    fun `eigen_ mit isSilent = true ist still`() {
        val alarm = vorkommen(stumm = true)
        assertTrue(alarm.shiftId.startsWith(SHIFT_ID_PRAEFIX))
        assertTrue(AlarmReceiver.isSilentAlarm(alarm))
    }

    @Test
    fun `ein gleichnamiger stummer Typ macht ein lautes eigen_-Vorkommen nicht still`() {
        val alarm = vorkommen(stumm = false)
        assertFalse(AlarmReceiver.isSilentAlarm(alarm, alarm.shiftName, stummeGleichnamige))
    }

    @Test
    fun `ohne AlarmInfo schlaegt ein eigen_-Vorkommen nicht nach - auch nicht beim exakt gleichnamigen Typ`() {
        // Kalter Prozess: die AlarmInfo fehlt, uebrig ist der Name aus dem Intent. Ohne die
        // Aenderung traf er den Typ „Lichtwecker (Manuell)“ und blieb stumm.
        val name = vorkommen(stumm = false).shiftName
        assertFalse(AlarmReceiver.isSilentAlarm(null, name, stummeGleichnamige))
        assertFalse(AlarmReceiver.isSilentAlarm(null, name, null))
    }
}
