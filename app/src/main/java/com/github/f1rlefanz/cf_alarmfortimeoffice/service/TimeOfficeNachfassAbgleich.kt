package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.ExakteAlarme
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.TimeOfficeHealthHelper
import dagger.hilt.android.EntryPointAccessors
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Zwei einmalige Kalender-Abgleiche, nachdem der Nutzer ueber den Knopf "TimeOffice öffnen" (Karte
 * "TimeOffice-Zuverlässigkeit" im Status-Tab oder Aktions-Knopf der Rufdienst-Erinnerung, #275)
 * TimeOffice geoeffnet hat. Beide Wege laufen ueber [oeffneUndPlane].
 *
 * ANLASS (Befund 12.10.2026, am Fairphone belegt): TimeOffice traegt einen geaenderten Dienstplan
 * erst in den Google-Kalender ein, wenn man die App OEFFNET - seine Meldung "Dienstplanänderung"
 * allein schreibt nichts. Am Tag des Befunds: Meldung 09:24, TimeOffice geoeffnet 15:50:28,
 * Android laedt 15:51:06 hoch, bei Google angelegt 15:52. CF-Alarm liest den Kalender ueber die
 * Google-API, sieht die Aenderung also erst NACH diesem Hochladen. Wer TimeOffice aus CF-Alarm
 * heraus oeffnet, bekommt deshalb zwei Abgleiche hinterher: nach [ERSTER_ABSTAND_MS] (der
 * gemessene Fall, gut zwei Minuten bis Google, plus Fingerabdruck-Abfrage) und nach
 * [ZWEITER_ABSTAND_MS] (langsames Hochladen, laenger in TimeOffice geblieben). Ein stilles
 * Anstossen von TimeOffice im Hintergrund gibt es nicht: die App hat nach aussen nur ihre
 * Startseite, und Android verbietet das Oeffnen einer fremden App aus dem Hintergrund.
 *
 * WAS DAS HIER TUT: zwei exakte Alarme auf [TimeOfficeNachfassReceiver], und der startet den
 * ganz normalen Wartungslauf mit `forceSync = true`. Kein zweiter Sync-Pfad, keine zweite
 * Wartungsimplementierung - dieselbe Haltung wie `RufbereitschaftAbfrage`,
 * `WartungNetzNachholer` und `TimezoneChangeReceiver`.
 *
 * KEIN ZWEITER PLANER DER 6h-KETTE (Invariante aus CLAUDE.md): beide Alarme sind EINMALIG,
 * planen sich nicht selbst nach und tragen EIGENE Request-Codes ([REQUEST_CODE_ERSTER],
 * [REQUEST_CODE_ZWEITER]) - derselbe Grund wie bei `WartungsKettenPlanung.NACHHOL_REQUEST_CODE`:
 * auf Code 0 ersetzten sie den geplanten naechsten Wartungslauf. Dass jeder dieser Laeufe in
 * seinem `finally` die 6h-Kette auf jetzt + 6 h stellt, ist der gewohnte Gang nach jedem Lauf
 * (wie bei der Rufbereitschafts-Abfrage): eben wurde nachgesehen.
 *
 * Ein ZWEITER Druck auf den Knopf stellt dieselben zwei Slots neu (`FLAG_UPDATE_CURRENT` auf
 * festem Code, `AlarmManager` ersetzt einen Alarm mit gleichem PendingIntent) - die Abgleiche
 * ruecken nach hinten, sie stapeln sich nicht.
 *
 * MASTER-PAUSE: waehrend der Pause wird nichts geplant ([plane] fragt den Device-Protected-
 * Spiegel, synchron wie `BootReceiver` und der Wachhund im `AlarmMaintenanceBroadcastReceiver`).
 * Beginnt die Pause erst NACH dem Druck, raeumt `MasterPauseUseCase.pause()` beide Slots ueber
 * [abbrechen] ab - Zwilling der Rufbereitschafts-Abfrage (#131, G11-14): ein Alarm, den `pause()`
 * nicht kennt, startete mitten in der Pause den Wartungs-Vordergrunddienst samt Benachrichtigung,
 * obwohl die App "pausiert" zeigt, und erst der Lauf selbst stieg am Pausen-Gate aus. Dieses Gate
 * (erste inhaltliche Pruefung des Wartungslaufs) bleibt das zweite Netz, falls das Abraeumen
 * scheitert. `resume()` stellt die beiden NICHT neu: sie sind einmalig und gehoeren zu einem
 * Knopfdruck, nicht zu einer Kette - anders als die Rufbereitschafts-Abfrage hat hier nichts
 * einen Ist-Zustand, aus dem sie sich neu rechnen liessen.
 *
 * WAS ES NICHT LEISTET: Ohne die Berechtigung fuer exakte Alarme (nur API 31/32 entziehbar) wird
 * ungenau gestellt, und ein ungenauer Alarm traegt beim Feuern keine Freigabe fuer den
 * Vordergrund-Start - `AlarmMaintenanceService.start()` faengt die Ablehnung, holt aber nur
 * exakt nach. Dann entfallen diese beiden Abgleiche; die Karte "Alarme & Erinnerungen" steht in
 * dem Fall ohnehin rot. Der Abgleich beim Zurueckkehren in die App bleibt davon unberuehrt.
 * Kein WorkManager: ein Vordergrund-Start aus einem Worker wird ab Android 12 abgelehnt.
 */
object TimeOfficeNachfassAbgleich {

    /**
     * NICHT 0/8801/8802 (6h-Wartung), 8803 (Rufbereitschafts-Abfrage), 7710 (Dimmer) oder 7712
     * (DND) - eigene Slots, siehe Klassenkommentar.
     */
    const val REQUEST_CODE_ERSTER = 8804
    const val REQUEST_CODE_ZWEITER = 8805

    val ERSTER_ABSTAND_MS: Long = TimeUnit.MINUTES.toMillis(3)
    val ZWEITER_ABSTAND_MS: Long = TimeUnit.MINUTES.toMillis(10)

    /** Ein einmaliger Abgleich: auf welchem Slot er steht und wann er feuert. */
    internal data class Termin(val requestCode: Int, val zeitpunkt: Long)

    /**
     * REIN UND TESTBAR: die beiden Abgleiche nach einem Druck um [jetzt], frueherer zuerst.
     *
     * Fester Slot je Abstand - das macht den wiederholten Druck zu einem Ersetzen statt einem
     * Stapeln (siehe Klassenkommentar).
     */
    internal fun termine(jetzt: Long): List<Termin> = listOf(
        Termin(REQUEST_CODE_ERSTER, jetzt + ERSTER_ABSTAND_MS),
        Termin(REQUEST_CODE_ZWEITER, jetzt + ZWEITER_ABSTAND_MS)
    )

    /**
     * "TimeOffice öffnen und nachfassen" - die EINE Funktion hinter dem Knopf im Status-Tab und
     * hinter der Trampolin-Activity der Rufdienst-Erinnerung (#275), damit beide gleich ablaufen:
     * erst TimeOffice oeffnen (Intent aus [TimeOfficeHealthHelper.createLaunchIntent]); NUR bei
     * Erfolg [plane] und die Erinnerung wegnehmen.
     *
     * Die Erinnerung geht ueber [RufVortagErinnerung.nimmWeg], NICHT ueber `zieheZurueck()`: das
     * loeschte den Merker, und der naechste Stundenlauf zeigte sie wieder - gegen "geoeffnet heisst
     * erledigt". Auch ohne gezeigte Erinnerung harmlos (cancel einer nicht vorhandenen Meldung).
     *
     * @return `true` nur, wenn TimeOffice geoeffnet wurde. `false` heisst: kein startbares TimeOffice
     * oder der Start warf - dann ist nichts geplant und nichts weggenommen. Wirft nie.
     */
    fun oeffneUndPlane(context: Context): Boolean = oeffneUndPlane(
        oeffne = {
            val intent = TimeOfficeHealthHelper.createLaunchIntent(context)
            if (intent == null) {
                false
            } else {
                context.startActivity(intent)
                true
            }
        },
        plane = { plane(context) },
        nimmErinnerungWeg = { RufVortagErinnerung.nimmWeg(context) }
    )

    /**
     * Wie [oeffneUndPlane], mit eingespeisten Schritten fuer den Unit-Test (Muster
     * [plane]`(context, istPausiert)`). Reihenfolge ist der Vertrag: oeffnen, DANN planen, DANN
     * wegnehmen - ging TimeOffice nicht auf, gibt es nichts nachzufassen und nichts wegzunehmen.
     */
    internal fun oeffneUndPlane(
        oeffne: () -> Boolean,
        plane: () -> Unit,
        nimmErinnerungWeg: () -> Unit
    ): Boolean {
        val geoeffnet = try {
            oeffne()
        } catch (e: Exception) {
            Logger.e(LogTags.TIMEOFFICE_HEALTH, "Failed to launch TimeOffice", e)
            false
        }
        if (!geoeffnet) return false
        // plane() wirft selbst nie - und selbst ein Wurf darf das Wegnehmen nicht verhindern:
        // TimeOffice IST aufgegangen, die Erinnerung ist erledigt.
        try {
            plane()
        } catch (e: Exception) {
            Logger.e(LogTags.MAINTENANCE, "TimeOffice-Nachfass konnte nicht geplant werden", e)
        }
        try {
            nimmErinnerungWeg()
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nach dem Oeffnen nicht weggenommen werden", e)
        }
        return true
    }

    /**
     * Stellt beide Abgleiche ab jetzt - ausser waehrend der Master-Pause. Wirft nie: der Aufrufer
     * ist ein Knopf-Handler, und ein Fehler hier darf weder ihn noch das Oeffnen von TimeOffice
     * stoeren.
     */
    fun plane(context: Context) = plane(context, istPausiert = { pausiert(context) })

    /**
     * Wie [plane], mit eingespeister Pausen-Abfrage - der echte Spiegel geht ueber einen
     * Hilt-EntryPoint, den ein Unit-Test nicht hat. Auch die Abfrage liegt im try: wirft sie,
     * wird nichts geplant und nichts geworfen.
     */
    internal fun plane(context: Context, istPausiert: () -> Boolean) {
        try {
            if (istPausiert()) {
                Logger.business(
                    LogTags.MAINTENANCE,
                    "⏸️ TimeOffice-Nachfass: Master-Pause aktiv - kein Abgleich geplant"
                )
                return
            }

            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            for (termin in termine(System.currentTimeMillis())) {
                val exakt = ExakteAlarme.stelle(
                    alarmManager,
                    termin.zeitpunkt,
                    pendingIntent(context, termin.requestCode)
                )
                if (!exakt) {
                    Logger.w(
                        LogTags.MAINTENANCE,
                        "Keine Berechtigung fuer exakte Alarme - TimeOffice-Nachfass ${Date(termin.zeitpunkt)} " +
                            "laeuft ungenau und darf den Wartungslauf beim Feuern nicht starten"
                    )
                }
                Logger.business(
                    LogTags.MAINTENANCE,
                    "🔁 TimeOffice-Nachfass: Abgleich ${Date(termin.zeitpunkt)} geplant (exakt=$exakt)"
                )
            }
        } catch (e: Exception) {
            Logger.e(LogTags.MAINTENANCE, "❌ TimeOffice-Nachfass konnte nicht geplant werden", e)
        }
    }

    /**
     * Raeumt beide Slots ab - fuer `MasterPauseUseCase.pause()`. Ungegatet wie `disable()` bei
     * Dimmer und DND: ein Abraeumen muss immer durchkommen. Derselbe PendingIntent wie in [plane]
     * (gemeinsamer [pendingIntent]-Bau: gleiche Komponente, gleicher Code, gleiche Flags) - Pflicht,
     * sonst traefe `cancel()` einen zweiten, unabhaengigen PendingIntent statt des gestellten
     * Alarms. Wirft nie: der Aufrufer ist ein Schritt der Pause, und die darf nicht zerreissen.
     */
    fun abbrechen(context: Context) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            for (requestCode in listOf(REQUEST_CODE_ERSTER, REQUEST_CODE_ZWEITER)) {
                alarmManager.cancel(pendingIntent(context, requestCode))
            }
            Logger.business(LogTags.MAINTENANCE, "⏸️ TimeOffice-Nachfass: beide Abgleiche abgeraeumt")
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "TimeOffice-Nachfass konnte nicht abgeraeumt werden", e)
        }
    }

    /**
     * Unterbleibt die Planung wegen der Master-Pause? Der Device-Protected-Spiegel - synchron
     * lesbar, also aus einem Knopf-Handler heraus ohne Coroutine. Bei einem Lesefehler "nicht
     * pausiert": ein ueberfluessiger Abgleich ist harmlos (der Wartungslauf hat seinen eigenen
     * Pausen-Backstop).
     *
     * Auch die Karte fragt GENAU DIESE Funktion, bevor sie "Nach „TimeOffice öffnen“ gleicht
     * CF-Alarm … ab" verspricht (`timeOfficeNachfassSatz`) - so koennen Text und Planung nicht
     * auseinanderlaufen. Ebenso fragt sie die Berechtigung fuer exakte Alarme (siehe
     * Klassenkommentar, WAS ES NICHT LEISTET).
     */
    internal fun pausiert(context: Context): Boolean = try {
        EntryPointAccessors
            .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
            .directBootAlarmStore()
            .isPausedNow()
    } catch (e: Exception) {
        Logger.w(LogTags.MAINTENANCE, "Pausen-Spiegel nicht lesbar - TimeOffice-Nachfass wird trotzdem geplant", e)
        false
    }

    /**
     * Der gemeinsame Bau fuer [plane] und [abbrechen]. Rueckgabetyp bewusst NICHT ausgeschrieben
     * (wie `RufbereitschaftAbfrage` und `AlarmMaintenanceService.wartungsPendingIntent`): mit
     * `: PendingIntent` setzte Kotlin eine Null-Pruefung dahinter, und im Unit-Test-Modus
     * (`getBroadcast()` liefert null) liefe [abbrechen] still ins catch - `MasterPauseUseCaseTest`
     * zaehlte dann die Nachfass-Cancels nicht mehr. Am Geraet ist das Ergebnis ohne
     * `FLAG_NO_CREATE` nie null.
     */
    private fun pendingIntent(context: Context, requestCode: Int) =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, TimeOfficeNachfassReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
