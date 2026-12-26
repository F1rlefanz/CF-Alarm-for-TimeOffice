package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.R
import com.github.f1rlefanz.cf_alarmfortimeoffice.TimeOfficeOeffnenActivity
import com.github.f1rlefanz.cf_alarmfortimeoffice.di.qualifiers.MainDataStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.NotificationDeliverability
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.NutzerEntsperrung
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.TimeOfficeHealthHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Die Erinnerung „Morgen Rufdienst – TimeOffice kurz öffnen“ am Vorabend eines Rufdienstes
 * (#152, SPEC E13, Paket #274).
 *
 * WARUM: Ein Rufdienst-Einsatz wird oft kurzfristig im Dienstplan nachgetragen, und TimeOffice
 * schreibt ihn erst beim Oeffnen in den Kalender. Die stuendliche Abfrage ([RufbereitschaftAbfrage])
 * kann nur finden, was schon im Kalender steht - die Erinnerung bittet darum, TimeOffice zu oeffnen.
 *
 * KEINE ZWEITE KETTE, KEIN EIGENER ALARM: Die Erinnerung leitet sich aus dem Zustand der Ruf-Kette
 * ab. [RufbereitschaftAbfrage.reschedule] ruft nach der Planung [gleicheAb] (zeigen oder
 * zurueckziehen), [RufbereitschaftAbfrage.cancel] ruft [zieheZurueck]. Damit gelten Master-Pause
 * (Backstop in `reschedule()`, `pause()` ruft `cancel()`), Freigabe (`filtereSpannen` vor dem
 * Abgleich) und eine entfallene Ruf-Spanne ohne eigene Pruefung. Den 18:00-Zeitpunkt liefert der
 * erste Termin des Vortagsrasters: sein Tick startet den Wartungslauf, dessen `finally` ruft
 * `reschedule()`.
 *
 * DER MERKER [KEY_GEZEIGT] („gezeigt fuer die Spanne mit Beginn X“, Epoch-Millis): weggewischt
 * bleibt weggewischt - ist er fuer die faellige Spanne gesetzt, wird nicht erneut gezeigt. Er wird
 * erst gesetzt, wenn die Meldung nachweislich abgesetzt ist (Lehre aus
 * `CalendarUnavailableNotifierZustellungTest`: ein blockierter Kanal mit gesetztem Merker hiesse
 * „nie“), und geloescht, sobald kein Fenster mehr faellig ist. So erinnert ein Fortsetzen nach der
 * Pause oder eine zurueckgenommene Freigabe im Fenster erneut. Laufzeitzustand DIESES Geraets:
 * steht in `ConfigBackupFilter` auf der Ausschlussliste.
 *
 * VOR DER ERSTEN ENTSPERRUNG wird der Merker weder gelesen noch geschrieben und nichts gezeigt: ein
 * CE-Read liefert dann still leere Preferences und vergiftet den ganzen `@MainDataStore` fuer den
 * Prozess (Persistenz-Skill). Die Benachrichtigung zurueckzuziehen ist jederzeit erlaubt.
 *
 * „Von Hand geoeffnet“ wird NICHT erkannt (Betreuer-Entscheidung in #159): dafuer gaebe es kein
 * Signal ohne die Sonderberechtigung Nutzungszugriff. Die Erinnerung verschwindet, wenn TimeOffice
 * ueber SIE geoeffnet wird (Tippen oder Knopf [AKTION_OEFFNEN], beide ueber
 * [TimeOfficeOeffnenActivity], #275) oder ueber den Knopf im Status-Tab, beim Wegwischen und
 * spaetestens mit Beginn, Freigabe oder Pause - [zeige] setzt zusaetzlich
 * `setTimeoutAfter(Beginn - jetzt)` als Netz, falls kein Lauf mehr kommt. Der Merker bleibt dabei
 * gesetzt ([nimmWeg]): geoeffnet heisst erledigt, die Erinnerung kommt nicht wieder.
 *
 * Konstruktor nimmt nur Context und DataStore und liest nichts (die Klasse haengt ueber
 * [RufbereitschaftAbfrage] am Application-Graphen, der auch im Direct-Boot-Prozess gebaut wird).
 * [zeige], [nimmZurueck], [entsperrt] und [timeOfficeStartbar] sind `open`, damit Tests mitzaehlen
 * koennen (Muster `KrankmeldungNotifier`).
 */
@Singleton
open class RufVortagErinnerung @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:MainDataStore private val dataStore: DataStore<Preferences>
) {
    companion object {
        /** NEUE Kanal-ID - eine Erinnerung am Vorabend, kein Wecker. */
        const val CHANNEL_ID = "ruf_vortag_erinnerung"
        const val KANAL_NAME = "Rufdienst-Erinnerung"

        /** Ton, kein Vollbild. Wer sie anhebt, braucht eine NEUE Kanal-ID (Pflichtregel). */
        const val KANAL_WICHTIGKEIT = NotificationManager.IMPORTANCE_DEFAULT

        /**
         * 2202-2204 sind belegt (Schichtwechsel, Kalender-Warnung, Krankmeldung). Zugleich der
         * Request-Code des PendingIntents: PendingIntents vergleichen sich ohne Extras.
         */
        const val NOTIFICATION_ID = 2205

        const val TITEL_MORGEN = "Morgen Rufdienst"
        const val TITEL_HEUTE = "Heute Rufdienst"
        const val TEXT = "TimeOffice kurz öffnen, damit ein nachgetragener Einsatz in den Kalender kommt."

        /**
         * Beschriftung des Aktions-Knopfs - dieselbe wie der Knopf im Status-Tab
         * (`TIMEOFFICE_OEFFNEN` zeigt auf diese Konstante: ein Vorgang, ein Name). Liegt hier, weil
         * `service/` nichts aus `ui/` importieren darf.
         */
        const val AKTION_OEFFNEN = "TimeOffice öffnen"

        /**
         * Nimmt die Erinnerung weg - und NUR die Meldung: der Merker [KEY_GEZEIGT] bleibt gesetzt,
         * sonst zeigte der naechste Stundenlauf sie wieder (SPEC E13: sie verschwindet, sobald
         * TimeOffice geoeffnet wurde). Fuer [zieheZurueck] (Merker mit weg) ist das der falsche Weg.
         *
         * Die EINE Stelle dafuer: die Trampolin-Activity, der Knopf im Status-Tab (ueber
         * [TimeOfficeNachfassAbgleich.oeffneUndPlane]) und [nimmZurueck]. `setAutoCancel` wirkt nur
         * beim Tippen auf die Meldung, nicht auf den Aktions-Knopf - dort muss jemand wegnehmen.
         * Wirft nie.
         */
        fun nimmWeg(context: Context) {
            try {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            } catch (e: Exception) {
                Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nicht weggenommen werden", e)
            }
        }

        /**
         * Tippen auf die Meldung UND der Knopf [AKTION_OEFFNEN] fuehren auf DIESELBE Activity: die
         * Trampolin-Activity oeffnet TimeOffice, stellt die Nachfass-Abgleiche und nimmt die
         * Meldung weg. Eine Activity, kein Broadcast und kein Service: ab Android 12 darf ein
         * Receiver/Service, den eine Benachrichtigung startet, keine Activity mehr starten.
         *
         * `FLAG_ACTIVITY_NEW_TASK`: die Activity hat eine eigene leere `taskAffinity`. Bewusst
         * OHNE Verkettung (`Intent(...).addFlags(...)`): ein Unit-Test mit `mockConstruction` sieht
         * sonst die `null` der Stub-Methode.
         */
        internal fun oeffnenPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, TimeOfficeOeffnenActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /**
         * Der Bau der Meldung ohne das Absetzen - so sieht ein Test, WORAUF Tippen und Knopf
         * zeigen. [oeffnen] ist beides: `contentIntent` und die Aktion.
         */
        internal fun baueMeldung(
            context: Context,
            titel: String,
            text: String,
            timeoutMs: Long,
            oeffnen: PendingIntent
        ): NotificationCompat.Builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(titel)
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setTimeoutAfter(timeoutMs)
            .setAutoCancel(true)
            .setContentIntent(oeffnen)
            .addAction(0, AKTION_OEFFNEN, oeffnen)

        /** Laufzeitzustand DIESES Geraets - in `ConfigBackupFilter` ausgeschlossen. */
        const val KEY_GEZEIGT_NAME = "ruf_vortag_erinnerung_gezeigt"
        // Als LITERAL, damit die Schluessel-Inventur (Pruefrunde6BackupSchluesselInventurTest) ihn sieht.
        private val KEY_GEZEIGT = longPreferencesKey("ruf_vortag_erinnerung_gezeigt")

        /**
         * REIN UND TESTBAR: der Beginn der Ruf-Spanne, fuer die die Erinnerung jetzt faellig ist,
         * oder `null`. Faellig heisst: [now] liegt in [18:00 am Vortag, Spannenbeginn) - mit
         * DERSELBEN Vortags-Definition wie das Vortagsraster der Kette
         * ([RufbereitschaftAbfrage.vortagsAnker], kein zweiter Rechenweg) und demselben
         * Spannen-Filter ([RufbereitschaftAbfrage.istRufSpanne]).
         *
         * [spans] sind die WIRKSAMEN Spannen (nach `FreieTageStore.filtereSpannen`): ein
         * freigegebener Ruftag kommt hier gar nicht erst an. Sind mehrere Fenster offen, gilt die
         * Spanne, die zuerst beginnt.
         */
        internal fun faelligerBeginn(
            spans: List<ShiftSpan>,
            onCallNames: Set<String>,
            now: Long,
            zone: ZoneId
        ): Long? = spans
            .asSequence()
            .filter { RufbereitschaftAbfrage.istRufSpanne(it, onCallNames) }
            .filter { now >= RufbereitschaftAbfrage.vortagsAnker(it.startTime, zone) && now < it.startTime }
            .minOfOrNull { it.startTime }

        /**
         * REIN UND TESTBAR: „Heute Rufdienst“, wenn [now] schon am Kalendertag des Spannenbeginns
         * liegt (nach 00:00), sonst „Morgen Rufdienst“.
         */
        internal fun titel(now: Long, beginn: Long, zone: ZoneId): String {
            val heute = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val tagDesBeginns = Instant.ofEpochMilli(beginn).atZone(zone).toLocalDate()
            return if (heute == tagDesBeginns) TITEL_HEUTE else TITEL_MORGEN
        }
    }

    /**
     * Zeigt die Erinnerung, wenn sie faellig ist und fuer diese Spanne noch nicht gezeigt wurde -
     * oder zieht sie zurueck, wenn kein Fenster faellig ist. Wirft nie (ausser Abbruch).
     *
     * Wird nur mit LESBAREN Spannen und Konfiguration aufgerufen: bei einem Lesefehler kehrt
     * `reschedule()` vorher zurueck, Erinnerung und Merker bleiben unveraendert.
     */
    open suspend fun gleicheAb(wirksam: List<ShiftSpan>, onCallNames: Set<String>, now: Long, zone: ZoneId) {
        val beginn = faelligerBeginn(wirksam, onCallNames, now, zone)
        if (beginn == null) {
            zieheZurueck("kein Vortagsfenster offen")
            return
        }
        try {
            if (!entsperrt()) {
                Logger.i(LogTags.MAINTENANCE, "Rufdienst-Erinnerung uebersprungen: vor der ersten Entsperrung (Merker nicht lesbar)")
                return
            }
            // Bewusst KEIN readOrEmpty: ein Lesefehler als "kein Merker" gedeutet, zeigte die
            // Erinnerung bei jedem Lauf neu. Ein Fehler hier heisst "unveraendert" (catch unten).
            val gezeigtFuer = dataStore.data.first()[KEY_GEZEIGT]
            if (gezeigtFuer == beginn) {
                // Am Ruftag selbst stimmt das am Vorabend gepostete "Morgen" nicht mehr. Nur eine
                // NOCH SICHTBARE Meldung wird still umbenannt; weggewischt bleibt weggewischt, und
                // der Merker bleibt, wie er ist (Gegenpruefung Etappe 5, W1).
                val titel = titel(now, beginn, zone)
                if (titel == TITEL_HEUTE && aktualisiereSichtbare(titel, TEXT, timeoutMs = beginn - now)) {
                    Logger.i(LogTags.MAINTENANCE, "Rufdienst-Erinnerung am Ruftag umbenannt: $titel (Beginn ${Date(beginn)})")
                } else {
                    Logger.i(LogTags.MAINTENANCE, "Rufdienst-Erinnerung uebersprungen: fuer den Beginn ${Date(beginn)} schon gezeigt")
                }
                return
            }
            if (!timeOfficeStartbar()) {
                Logger.i(LogTags.MAINTENANCE, "Rufdienst-Erinnerung uebersprungen: TimeOffice ist nicht startbar")
                return
            }
            val titel = titel(now, beginn, zone)
            if (!zeige(titel, TEXT, timeoutMs = beginn - now)) return
            Logger.business(LogTags.MAINTENANCE, "📞 Rufdienst-Erinnerung gezeigt: $titel (Beginn ${Date(beginn)})")
            try {
                dataStore.edit { it[KEY_GEZEIGT] = beginn }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Folge: der naechste Lauf zeigt sie noch einmal - lieber doppelt als nie.
                Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung: Merker nicht geschrieben", e)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung: Abgleich gescheitert - Erinnerung und Merker unveraendert", e)
        }
    }

    /**
     * Zieht die Erinnerung zurueck (jederzeit erlaubt) und loescht den Merker - letzteres nur nach
     * der ersten Entsperrung. Geloggt wird nur, wenn ein Merker stand: sonst schriebe jeder
     * Wartungslauf ohne Rufbereitschaft eine Zeile. Wirft nie (ausser Abbruch).
     */
    open suspend fun zieheZurueck(grund: String) {
        try {
            nimmZurueck()
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nicht zurueckgezogen werden", e)
        }
        if (!entsperrt()) return
        try {
            val gezeigtFuer = dataStore.data.first()[KEY_GEZEIGT] ?: return
            dataStore.edit { it.remove(KEY_GEZEIGT) }
            Logger.business(LogTags.MAINTENANCE, "📞 Rufdienst-Erinnerung zurueckgezogen ($grund), Merker fuer Beginn ${Date(gezeigtFuer)} geloescht")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung: Merker nicht geloescht ($grund)", e)
        }
    }

    /** Ist CE-Storage lesbar? Die EINE Stelle dafuer ist [NutzerEntsperrung]. */
    protected open fun entsperrt(): Boolean = NutzerEntsperrung.istEntsperrt(context, LogTags.MAINTENANCE)

    /** Ohne startbares TimeOffice ist die Bitte sinnlos - dann keine Erinnerung. */
    protected open fun timeOfficeStartbar(): Boolean = TimeOfficeHealthHelper.createLaunchIntent(context) != null

    /** @return `true` nur, wenn die Meldung nachweislich abgesetzt wurde. */
    protected open fun zeige(titel: String, text: String, timeoutMs: Long): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, KANAL_NAME, KANAL_WICHTIGKEIT).apply {
                description = "Am Vorabend eines Rufdienstes: TimeOffice kurz öffnen, damit ein " +
                    "nachgetragener Einsatz in den Kalender kommt"
            }
        )

        // Erst NACH dem Anlegen pruefen - beim allerersten Mal gaebe es den Kanal sonst noch nicht.
        val zustellbarkeit = NotificationDeliverability.bestimme(context, CHANNEL_ID)
        if (!zustellbarkeit.erreicht) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung uebersprungen: nicht zustellbar ($zustellbarkeit)")
            return false
        }

        // Tippen und Knopf "TimeOffice öffnen": beide ueber die Trampolin-Activity (siehe
        // oeffnenPendingIntent). Ist TimeOffice dann nicht startbar, oeffnet sie CF-Alarm.
        val notification = baueMeldung(context, titel, text, timeoutMs, oeffnenPendingIntent(context)).build()

        // notify() kann werfen (Kontingent, defekter Zustand) - das darf die Kette nie erreichen.
        return try {
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nicht gepostet werden: ${e.message}")
            false
        }
    }

    /**
     * Benennt eine NOCH SICHTBARE Erinnerung still um (gleiche ID, kein zweiter Ton) - eine
     * weggewischte oder angetippte bleibt weg. @return `true` nur, wenn sie neu abgesetzt wurde.
     */
    protected open fun aktualisiereSichtbare(titel: String, text: String, timeoutMs: Long): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return try {
            val sichtbar = manager.activeNotifications.firstOrNull { it.id == NOTIFICATION_ID } ?: return false
            val bisher = sichtbar.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            if (bisher == titel) return false
            val notification = baueMeldung(context, titel, text, timeoutMs, oeffnenPendingIntent(context))
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nicht umbenannt werden: ${e.message}")
            false
        }
    }

    protected open fun nimmZurueck() = nimmWeg(context)
}
