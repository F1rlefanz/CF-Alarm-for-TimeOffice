package com.github.f1rlefanz.cf_alarmfortimeoffice

import android.app.Activity
import android.os.Bundle
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufVortagErinnerung
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.TimeOfficeNachfassAbgleich
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger

/**
 * Das Trampolin der Rufdienst-Erinnerung (#275, SPEC E13): Tippen auf die Meldung und der Knopf
 * "TimeOffice öffnen" fuehren beide hierher. Die Activity hat keine Oberflaeche - sie oeffnet
 * TimeOffice, stellt die beiden Nachfass-Abgleiche, nimmt die Erinnerung weg und beendet sich.
 *
 * WARUM EINE ACTIVITY: Ab Android 12 darf ein Receiver oder Service, den eine Benachrichtigung
 * gestartet hat, keine Activity mehr starten ("Notification-Trampolin"). Eine Activity der eigenen
 * App, die der PendingIntent direkt startet, darf es. Deshalb KEIN Receiver- oder Service-Trampolin.
 *
 * KEIN `AppCompatActivity`: das Theme ist das Framework-Theme `Theme.Translucent.NoTitleBar`, und
 * ein AppCompat-Erbe verlangt ein AppCompat-Theme (Absturz beim Start). Auch kein Hilt: der Ablauf
 * erreicht die Pause ueber den Application-EntryPoint von [TimeOfficeNachfassAbgleich.pausiert].
 *
 * Der Ablauf selbst steht in [oeffneTimeOfficeUeberErinnerung] - als freie Funktion mit Naehten,
 * damit ein JVM-Test ihn ohne Robolectric und ohne diese Klasse laufen lassen kann.
 */
class TimeOfficeOeffnenActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        oeffneTimeOfficeUeberErinnerung(
            oeffneUndPlane = { TimeOfficeNachfassAbgleich.oeffneUndPlane(this) },
            nimmErinnerungWeg = { RufVortagErinnerung.nimmWeg(this) },
            oeffneCfAlarm = { startActivity(MainActivity.einstiegIntent(this)) },
            beende = { finish() }
        )
    }
}

/**
 * Der Ablauf der Trampolin-Activity.
 *
 * - [oeffneUndPlane] klappt: TimeOffice ist offen, die Abgleiche stehen, die Erinnerung ist weg
 *   (alles in [TimeOfficeNachfassAbgleich.oeffneUndPlane]) - hier bleibt nichts zu tun.
 * - [oeffneUndPlane] liefert `false` (kein startbares TimeOffice, Start geworfen): kein Nachfass.
 *   Die Erinnerung wird TROTZDEM weggenommen - `setAutoCancel` wirkt nur beim Tippen auf die
 *   Meldung, nicht auf den Knopf, und eine Erinnerung, deren Knopf nichts tut, bliebe stehen.
 *   Dann oeffnet [oeffneCfAlarm] die App (`MainActivity.einstiegIntent`), damit der Nutzer nicht
 *   vor einem Nichts steht - im Status-Tab steht, was mit TimeOffice los ist.
 * - [beende] steht im `finally`: eine unsichtbare, transparente Activity, die nach einer Ausnahme
 *   stehen bliebe, schluckte alle Beruehrungen des Bildschirms darunter.
 *
 * Jeder Schritt hat sein eigenes Netz: ein Fehler beim Wegnehmen darf das Oeffnen von CF-Alarm
 * nicht verhindern, und keiner darf die Activity offen lassen.
 */
internal fun oeffneTimeOfficeUeberErinnerung(
    oeffneUndPlane: () -> Boolean,
    nimmErinnerungWeg: () -> Unit,
    oeffneCfAlarm: () -> Unit,
    beende: () -> Unit
) {
    try {
        if (!oeffneUndPlane()) {
            Logger.w(LogTags.TIMEOFFICE_HEALTH, "Erinnerung: TimeOffice nicht startbar - oeffne CF-Alarm, kein Nachfass")
            try {
                nimmErinnerungWeg()
            } catch (e: Exception) {
                Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte im Rueckfall nicht weggenommen werden", e)
            }
            oeffneCfAlarm()
        }
    } catch (e: Exception) {
        Logger.e(LogTags.TIMEOFFICE_HEALTH, "Erinnerung: TimeOffice oeffnen ueber die Trampolin-Activity gescheitert", e)
    } finally {
        beende()
    }
}
