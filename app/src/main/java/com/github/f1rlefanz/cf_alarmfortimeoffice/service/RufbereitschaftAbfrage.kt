package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.di.qualifiers.MainDataStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.ExakteAlarme
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stuendliche Kalender-Abfrage an Rufbereitschafts-Tagen.
 *
 * Anlass: Rufbereitschaftstag 16.09.2026, Spaetdienst per Anruf eingetragen, keine Abfrage
 * dazwischen - Hergang Kalender-Skill, Abschnitt Rufbereitschaft.
 *
 * WAS DAS HIER TUT: Ab 18:00 am Vortag einer Schichtspanne mit `ShiftDefinition.isOnCall` und
 * dann, solange sie laeuft, feuert stuendlich ein exakter Alarm auf
 * [RufbereitschaftAbfrageReceiver], und der startet den ganz normalen Wartungslauf mit
 * `forceSync = true` (Kalender direkt bei Google laden, am 15-min-Zwischenspeicher vorbei, +
 * Delta-Sync). Kein zweiter Sync-Pfad, keine zweite Wartungsimplementierung - dieselbe Haltung wie
 * `WartungNetzNachholer` und `TimezoneChangeReceiver`.
 *
 * WARUM SCHON AM VORTAG (#152, SPEC E13, seit #272): Ein Rufdienst-Einsatz wird oft kurzfristig im
 * Dienstplan nachgetragen, und TimeOffice schreibt ihn erst beim Oeffnen in den Kalender - auch am
 * Abend vorher. Begann die Kette erst mit der Spanne, fand ein am Vorabend eingetragener
 * Fruehdienst-Einsatz keine Abfrage mehr vor seiner Weckzeit. Es bleibt EINE Kette: das
 * Vortagsfenster ist nur ein zweites Raster in [naechsteAbfrage], kein zweiter Alarm. Ein
 * freigegebener Ruftag hat auch kein Vortagsfenster - das erledigt `FreieTageStore.filtereSpannen`
 * in [reschedule], bevor [naechsteAbfrage] die Spanne ueberhaupt sieht.
 *
 * KEIN ZWEITER PLANER DER 6h-KETTE (Invariante aus CLAUDE.md): eigener Request-Code
 * ([REQUEST_CODE]), eigener Receiver, eigener Slot. Die 6h-Kette weiss von dieser hier nichts;
 * ihr `finally` ruft lediglich [reschedule], genau wie fuer Dimmer, DND und Pre-Alarm-Refresh.
 * [reschedule] ist der EINZIGE Planer dieser Kette und rechnet immer vom Ist-Zustand aus
 * (selbstkorrigierend wie der DND-Tick): es gibt nichts zu "nachstellen".
 *
 * WARUM EINE AENDERUNG AN DER 6h-WARTUNG NICHT GENUEGT: es fehlte nicht die Entscheidung zu
 * laden, sondern die Laeufe dazwischen. Das damalige Lade-Gate (bis 1.47) zu oeffnen haette am
 * 16.09. nichts genuetzt, und auch seit 1.48.0, da jeder Wartungslauf laedt, liegen zwischen
 * zwei Laeufen bis zu 6 h - genau diese Luecke schliesst die stuendliche Abfrage.
 *
 * WARUM EXAKTE ALARME UND KEIN WORKMANAGER-PERIODIC: Ein PeriodicWorkRequest darf im Doze um
 * Stunden verschoben werden, und genau die Stunde ist hier der Punkt. Die Vorlage ist die
 * 6h-Kette selbst (setExactAndAllowWhileIdle mit inexaktem Fallback ohne Berechtigung).
 *
 * WAS ES NICHT LEISTET: Ein Abruf, der weniger als eine Stunde vor der Weckzeit eingetragen
 * wird, kann immer noch zu spaet kommen. Google Kalender und TimeOffice melden Aenderungen nicht
 * (siehe `cfalarm-kalender-und-schichten`, "Kein echtes Push moeglich"); enger als stuendlich
 * abzufragen waere an einem ganzen Rufbereitschaftstag ein Akku-Preis fuer wenig Gewinn.
 *
 * DIE ERINNERUNG AM VORABEND (#274) haengt an dieser Kette, nicht an einer eigenen:
 * [reschedule] gleicht [RufVortagErinnerung] nach der Planung ab, [cancel] zieht sie zurueck.
 */
@Singleton
class RufbereitschaftAbfrage @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val shiftSpanStore: ShiftSpanStore,
    private val shiftConfigRepository: IShiftConfigRepository,
    private val freieTageStore: FreieTageStore,
    private val masterPausePrefs: MasterPausePrefs,
    @param:MainDataStore private val dataStore: DataStore<Preferences>,
    private val vortagErinnerung: RufVortagErinnerung
) {
    companion object {
        /** NICHT 0/8801/8802 (6h-Wartung), 7710 (Dimmer) oder 7712 (DND) - eigene Kette. */
        const val REQUEST_CODE = 8803

        val INTERVALL_MS: Long = TimeUnit.HOURS.toMillis(1)

        /**
         * Naechste geplante Abfrage (Epoch-Millis), 0 = keine. Laufzeitzustand DIESES Geraets -
         * steht deshalb in `ConfigBackupFilter` auf der Ausschlussliste. Angezeigt im Status-Tab,
         * damit die Kette eine Oberflaeche hat ("Eine Funktion ohne Bedienoberflaeche gibt es
         * fuer den Nutzer nicht").
         */
        const val KEY_NAECHSTE_ABFRAGE_NAME = "rufbereitschaft_naechste_abfrage"
        // Als LITERAL, damit die Schluessel-Inventur (Pruefrunde6BackupSchluesselInventurTest) ihn sieht.
        private val KEY_NAECHSTE_ABFRAGE = longPreferencesKey("rufbereitschaft_naechste_abfrage")

        /**
         * Ein Termin muss mindestens so weit in der Zukunft liegen. Der Tick selbst plant seinen
         * Nachfolger (ueber das `finally` der Wartung); laege "jetzt" durch Uhren-Schlupf ein paar
         * Millisekunden VOR dem gerade gefeuerten Termin, kaeme derselbe Termin noch einmal heraus
         * und der Wartungslauf liefe sofort doppelt.
         */
        val MINDEST_ABSTAND_MS: Long = TimeUnit.MINUTES.toMillis(1)

        /** Beginn des Vortagsfensters, Ortszeit (SPEC E13). */
        private val VORTAG_AB: LocalTime = LocalTime.of(18, 0)

        /**
         * REIN UND TESTBAR: der naechste Abfrage-Zeitpunkt, oder `null`, wenn keine
         * Rufbereitschafts-Spanne (mehr) ansteht.
         *
         * Je Spanne mit passendem Namen gibt es ZWEI Raster, getrennt bestimmt:
         * - **Vortagsraster:** 18:00 Ortszeit ([zone]) am Kalendertag vor dem lokalen Datum des
         *   Spannenbeginns, dann + k * [intervallMs], bis AUSSCHLIESSLICH zum Beginn. Woertlich
         *   der Vortag, auch bei einem Beginn am Abend (Beginn Mi 21:30 -> ab Di 18:00).
         * - **Raster der Spanne:** der Beginn, dann + k * [intervallMs], bis ausschliesslich zum
         *   ENDE - danach kann kein Abruf mehr kommen, den diese Spanne rechtfertigt.
         *
         * Ueber alle Kandidaten aller Spannen gewinnt der frueheste, der mehr als
         * [mindestAbstandMs] nach [now] liegt. Zwei Ruftage hintereinander ergeben so keine Luecke
         * (das Vortagsraster des zweiten faellt auf die Termine des ersten), und ein Termin kommt
         * nie doppelt, weil jeder Aufruf nur einen Zeitpunkt ECHT nach `now` liefert.
         *
         * "+ k * Intervall" auf Epoch-Millis ist dasselbe wie `ZonedDateTime.plusHours(k)`:
         * ABSOLUTE Stunden. In der Nacht der Zeitumstellung bleibt der Abstand genau 1 h, die
         * Wanduhr springt (28.03.2027: ... 01:00, 03:00 ...). Nur der ANKER 18:00 haengt an der
         * Wanduhr, deshalb die [zone] - der Aufrufer gibt dieselbe wie an `filtereSpannen`.
         *
         * "Volle Stunde ab Beginn" statt Wanduhr-Stunde im Raster der Spanne: die Spanne einer
         * ganztaegigen Rufbereitschaft beginnt um 00:00, dann ist beides gleich; bei einer Spanne
         * ab 21:30 kommt nach dem Beginn die naechste Abfrage um 22:30 statt um 22:00.
         */
        internal fun naechsteAbfrage(
            spans: List<ShiftSpan>,
            onCallNames: Set<String>,
            now: Long,
            zone: ZoneId,
            intervallMs: Long = INTERVALL_MS,
            mindestAbstandMs: Long = MINDEST_ABSTAND_MS
        ): Long? {
            val fruehestens = now + mindestAbstandMs
            return spans
                .asSequence()
                .filter { istRufSpanne(it, onCallNames) }
                .flatMap { span ->
                    sequenceOf(
                        rasterpunktNach(vortagsAnker(span.startTime, zone), span.startTime, fruehestens, intervallMs),
                        rasterpunktNach(span.startTime, span.endTime, fruehestens, intervallMs)
                    )
                }
                .filterNotNull()
                .minOrNull()
        }

        /**
         * Eine Spanne der Kette: Name eines Rufbereitschafts-Typs (EXAKT verglichen) und nicht
         * kaputt. Geteilt mit [RufVortagErinnerung.faelligerBeginn].
         */
        internal fun istRufSpanne(span: ShiftSpan, onCallNames: Set<String>): Boolean =
            span.shiftName in onCallNames && span.endTime > span.startTime

        /**
         * 18:00 Ortszeit am Kalendertag vor dem lokalen Datum von [beginn]. Die EINE
         * Vortags-Definition: Vortagsraster hier und Faelligkeit der Erinnerung
         * ([RufVortagErinnerung.faelligerBeginn]) rechnen beide damit.
         */
        internal fun vortagsAnker(beginn: Long, zone: ZoneId): Long =
            Instant.ofEpochMilli(beginn).atZone(zone).toLocalDate().minusDays(1)
                .atTime(VORTAG_AB).atZone(zone).toInstant().toEpochMilli()

        /**
         * Der erste Punkt von `anker + k * intervallMs` ECHT nach [fruehestens] (der Anker selbst,
         * wenn er schon danach liegt), oder `null`, wenn er nicht mehr vor [bisAusschliesslich] liegt.
         */
        private fun rasterpunktNach(anker: Long, bisAusschliesslich: Long, fruehestens: Long, intervallMs: Long): Long? {
            val kandidat = if (anker > fruehestens) {
                anker
            } else {
                anker + ((fruehestens - anker) / intervallMs + 1) * intervallMs
            }
            return kandidat.takeIf { it < bisAusschliesslich }
        }

        /** Fuer die Status-Karte: naechste geplante Abfrage, 0 = keine. */
        suspend fun naechsteAbfrageZeit(context: Context): Long {
            val dataStore = EntryPointAccessors
                .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
                .mainDataStore()
            return dataStore.data.first()[KEY_NAECHSTE_ABFRAGE] ?: 0L
        }

        private fun pendingIntent(context: Context) =
            PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                Intent(context, RufbereitschaftAbfrageReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }

    /**
     * Rechnet die naechste Abfrage vom Ist-Zustand neu und stellt sie (oder raeumt sie ab), und
     * gleicht danach die Erinnerung am Vorabend ab ([RufVortagErinnerung.gleicheAb]).
     * Wirft nie - alle Aufrufer stehen in einem Best-effort-Block, und ein Fehler hier darf weder
     * Wartung noch Boot-Recovery stoeren.
     */
    suspend fun reschedule() = reschedule(System.currentTimeMillis(), ZoneId.systemDefault())

    /**
     * [reschedule] mit fester Uhr und Zone (Tests). EINE Zone fuer alles: der Tag, der
     * freigegeben ist, der Vortag, an dem die Kette um 18:00 beginnt, und das Fenster der
     * Erinnerung muessen auf derselben Wanduhr liegen.
     */
    internal suspend fun reschedule(now: Long, zone: ZoneId) {
        try {
            // Master-Pause-Backstop, zentral wie bei Dimmer/DND: pausiert heisst keine Kette -
            // und keine Erinnerung.
            if (masterPausePrefs.pausedNow()) {
                raeumeAb("Master-Pause")
                return
            }

            val onCallNames = shiftConfigRepository.getCurrentShiftConfig()
                .map { config -> config.definitions.filter { it.isOnCall }.map { it.name }.toSet() }
                .getOrElse { error ->
                    // NICHT abraeumen: ein unlesbarer Konfigurations-Read sagt nichts darueber,
                    // ob heute Rufbereitschaft ist. Eine bereits gestellte Abfrage bleibt stehen.
                    Logger.w(LogTags.MAINTENANCE, "Rufbereitschafts-Abfrage: Schicht-Konfiguration nicht lesbar - Planung unveraendert", error)
                    return
                }
            if (onCallNames.isEmpty()) {
                raeumeAb("kein Rufbereitschafts-Typ")
                return
            }

            val spans = shiftSpanStore.spansNow().getOrElse { error ->
                Logger.w(LogTags.MAINTENANCE, "Rufbereitschafts-Abfrage: Schichtspannen nicht lesbar - Planung unveraendert", error)
                return
            }
            // Ein freigegebener Tag ist kein Dienst - also auch keine Rufbereitschaft. Dieselbe
            // Funktion wie bei Dimmer und DND, damit ein Tag nicht hier frei ist und dort nicht.
            // Auch die Erinnerung sieht nur diese wirksamen Spannen.
            val wirksam = FreieTageStore.filtereSpannen(spans, freieTageStore.freieTageNow(), zone)

            val next = naechsteAbfrage(wirksam, onCallNames, now, zone)
            try {
                // Bei `null` NUR die Kette abraeumen, nicht ueber cancel(): die Erinnerung
                // entscheidet der Abgleich unten (eine Spanne, die in weniger als
                // MINDEST_ABSTAND_MS beginnt, hat keinen Termin mehr, ist aber noch faellig).
                if (next == null) raeumeKetteAb() else stelle(next)
            } catch (e: Exception) {
                Logger.e(LogTags.MAINTENANCE, "❌ Rufbereitschafts-Abfrage konnte nicht geplant werden", e)
            }
            // NACH der Planung und auch, wenn sie scheiterte: die Erinnerung haengt am Zustand
            // (wirksame Spannen), nicht am AlarmManager.
            vortagErinnerung.gleicheAb(wirksam, onCallNames, now, zone)
        } catch (e: Exception) {
            Logger.e(LogTags.MAINTENANCE, "❌ Rufbereitschafts-Abfrage konnte nicht geplant werden", e)
        }
    }

    /**
     * Raeumt die Kette ab und zieht die Erinnerung am Vorabend zurueck (Master-Pause, keine
     * Rufbereitschaft). Wirft nie.
     */
    suspend fun cancel() = raeumeAb("Kette abgeraeumt")

    private suspend fun raeumeAb(grund: String) {
        raeumeKetteAb()
        try {
            vortagErinnerung.zieheZurueck(grund)
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufdienst-Erinnerung konnte nicht zurueckgezogen werden ($grund)", e)
        }
    }

    private suspend fun raeumeKetteAb() {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(pendingIntent(context))
            merkeNaechste(0L)
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Rufbereitschafts-Abfrage konnte nicht abgeraeumt werden", e)
        }
    }

    private suspend fun stelle(zeitpunkt: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        val canBeExact = ExakteAlarme.stelle(alarmManager, zeitpunkt, pi)
        if (!canBeExact) {
            Logger.w(LogTags.MAINTENANCE, "Keine Berechtigung fuer exakte Alarme - Rufbereitschafts-Abfrage laeuft ungenau")
        }
        merkeNaechste(zeitpunkt)
        Logger.business(LogTags.MAINTENANCE, "📞 Rufbereitschaft: naechste Kalender-Abfrage ${Date(zeitpunkt)} (exakt=$canBeExact)")
    }

    private suspend fun merkeNaechste(zeitpunkt: Long) {
        try {
            dataStore.edit { it[KEY_NAECHSTE_ABFRAGE] = zeitpunkt }
        } catch (e: Exception) {
            // Nur die Anzeige - die Kette selbst steht bereits im AlarmManager.
            Logger.w(LogTags.MAINTENANCE, "Rufbereitschafts-Abfrage: Anzeige-Merker nicht geschrieben", e)
        }
    }
}
