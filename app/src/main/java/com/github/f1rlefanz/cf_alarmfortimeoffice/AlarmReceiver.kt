package com.github.f1rlefanz.cf_alarmfortimeoffice

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.AlarmPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.GeklingelteWeckzeiten
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.WecktonAnstieg
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.SHIFT_ID_PRAEFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.eigeneAlarmId
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmManagerService
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmSoundService
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.reinerSchichtname
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftMatch
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IShiftUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.SkipProcessResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.NutzerEntsperrung
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject

/**
 * ROLLE: Entscheiden, ob geweckt wird - nicht, WIE geweckt wird.
 *
 * Der Receiver prueft den Skip-Status, startet den [AlarmSoundService] und stoesst die
 * Hue-Regeln an. Ton, Vibration, Audio-Fokus, Notification und Full-Screen-Intent gehoeren
 * vollstaendig dem Service. Der Receiver postet im Normalfall bewusst KEINE eigene Notification
 * (das war die Quelle des zweiten Klingeltons) und startet die Activity NICHT direkt (das ist seit
 * Android 10 kein erlaubter Background-Activity-Start und wird stillschweigend verworfen).
 *
 * ZWEI dokumentierte Ausnahmen von "keine eigene Notification": die stille Skip-Bestaetigung
 * (ID 9999) und der WECK-NOTAUSGANG (ID 2003, siehe [posteWeckNotausgang]). Letzterer greift nur,
 * wenn das System den Vordergrund-Start des [AlarmSoundService] abgelehnt hat - dann gibt es
 * keinen Wecker-Besitzer, den man doppeln koennte, und ohne ihn bliebe der Wecker komplett stumm.
 */
@AndroidEntryPoint
class AlarmReceiver : BroadcastReceiver() {

    @Inject lateinit var skipUseCase: IAlarmSkipUseCase
    @Inject lateinit var hueRuleUseCase: IHueRuleUseCase
    @Inject lateinit var shiftUseCase: IShiftUseCase
    @Inject lateinit var alarmUseCase: IAlarmUseCase
    @Inject lateinit var alarmPrefs: AlarmPrefs
    /** Lazy: erst beim Gebrauch aufgeloest, nur bei entsperrtem Speicher (siehe Aufrufstelle). */
    @Inject lateinit var zeitkettenArmierer: dagger.Lazy<ZeitkettenArmierer>
    /** Lazy und nur bei entsperrtem Speicher gelesen - CE-DataStore (siehe Aufrufstelle). */
    @Inject lateinit var freieTageStore: dagger.Lazy<FreieTageStore>
    /** Lazy und nur im entsperrten Hue-Zweig gelesen - CE-DataStore (#294, siehe [hueZiel]). */
    @Inject lateinit var eigeneWeckerStore: dagger.Lazy<EigeneWeckerStore>

    companion object {
        /**
         * Gesamtbudget fuer die Hue-Regelausfuehrung innerhalb des Broadcast-Fensters.
         *
         * WARUM NICHT KLEINER: `executeRulesForAlarm()` schaltet erst in der Regel-Schleife alle
         * Lampen ein und legt das Auto-Aus als Bridge-Zeitplan ERST DANACH an. Schneidet der Deckel
         * dazwischen, ist das Licht an und es gibt keinen Mechanismus mehr, der es ausschaltet -
         * Skill cfalarm-hue begruendet das ersatzlose Entfernen des `AutoOffWorker` genau damit, dass
         * "ging das Licht an, war die Bridge erreichbar und der Zeitplan entsteht". Ein zu knappes
         * Budget hebt diese Invariante auf. 20 s waren zu knapp: allein der Batch-Timeout einer
         * einzigen Regel ist 30 s.
         *
         * WARUM NICHT GROESSER: ein Hintergrund-Broadcast hat 60 s, danach protokolliert das System
         * ein ANR und darf den Prozess abwuergen - und `pendingResult.finish()` kommt erst nach
         * diesem Aufruf.
         *
         * 45 s ist der Kompromiss: genug fuer eine Regel samt Auto-Aus und in der Praxis fuer zwei,
         * mit Luft bis zur Broadcast-Grenze. RESTRISIKO, bewusst akzeptiert: bei sehr vielen Regeln
         * und einer nicht antwortenden Bridge kann der Schnitt weiterhin zwischen "an" und
         * "Auto-Aus" fallen; dann bleibt das Licht an und der Nutzer braucht die Hue-App. Die
         * saubere Loesung waere, die Hue-Ausfuehrung in den `AlarmSoundService` zu verlegen (ein
         * Vordergrunddienst hat kein Broadcast-Fenster) (Umbau am Weckpfad) - fuer den stummen
         * Wecker (#251) braeuchte sie dann einen eigenen Dienst, denn der Ton-Dienst startet dort nicht.
         */
        internal const val HUE_EXECUTION_BUDGET_MS = 45_000L
        const val EXTRA_SHIFT_NAME = "shift_name"

        /**
         * Was ein Weckvorgang nach Skip-, Freigabe- und Stille-Pruefung TUT, in dieser Reihenfolge:
         * Ton-Dienst, Neubewertung von Dimmer/DND, Hue-Regeln. Reine Funktion mit Lambdas (Muster
         * [starteWeckerMitNotausgang]), damit die Verzweigung ohne Android-Kontext pruefbar ist;
         * `onReceive` ruft genau diese Funktion.
         *
         * STUMMER WECKER = LICHTWECKER (#251, SPEC E8 und 3.3 Punkt 5): [still] nimmt NUR den
         * Ton-Dienst weg - Ton, Vibration, Vollbild und die Wecker-Notification gehoeren dem
         * [AlarmSoundService], und der startet nicht. Die Hue-Regeln laufen wie im lauten Zweig:
         * hinter [userUnlocked] (Netz + CE/Hue-Storage), unter demselben [HUE_EXECUTION_BUDGET_MS]
         * (weil `pendingResult.finish()` erst danach kommt), mit derselben Weckzeit
         * ([weckzeitFuerHue], Sache des Aufrufers). Bis #251 stieg `onReceive` bei `isSilent` vor
         * beidem aus. Wach haelt den Prozess im stillen Zweig dasselbe wie im lauten bis zum Ende
         * der Hue-Regeln: `goAsync()` und der PARTIAL-Wake-Lock in `onReceive`. Danach braucht es
         * nichts mehr - Rampe (Bridge-Uebergang) und Auto-Aus (Bridge-Zeitplan) laufen auf der Bridge.
         *
         * Die Neubewertung von Dimmer/DND ([armiereNebenketten]) bleibt dem lauten Zweig vorbehalten,
         * wie vor #251: eine stille Schicht beendet das Dimm-Fenster ueber ihre Schichtspanne
         * (Kommentar an `GeklingelteWeckzeiten.merke` in `onReceive`), und #251 aendert nur das Licht.
         *
         * @return `false`, wenn das Hue-Budget abgelaufen ist; sonst `true` (auch ohne Hue-Lauf).
         */
        internal suspend fun fuehreWeckvorgangAus(
            still: Boolean,
            userUnlocked: Boolean,
            starteTon: suspend () -> Unit,
            armiereNebenketten: suspend () -> Unit,
            fuehreHueAus: suspend () -> Unit
        ): Boolean {
            if (!still) starteTon()
            if (!userUnlocked) return true
            if (!still) armiereNebenketten()
            val hueDone = withTimeoutOrNull(HUE_EXECUTION_BUDGET_MS) {
                fuehreHueAus()
                true
            }
            return hueDone != null
        }

        /**
         * STILLE SCHICHT: true, wenn dieser Alarm keinen Ton/Vibration/Vollbild ausloesen darf
         * (ShiftDefinition.isSilent, uebernommen in AlarmInfo.isSilent); das Licht folgt ihm seit
         * #251 trotzdem ([fuehreWeckvorgangAus], "Lichtwecker"). Reine Funktion,
         * damit die eigentliche Gate-Entscheidung ohne Android-Kontext testbar ist - der
         * umgebende onReceive-Fluss bleibt wegen goAsync()/Hilt Android-gebunden und ungetestet
         * (gleiche Konvention wie AlarmSoundService).
         *
         * Erste Quelle ist der Bestand. Fehlt die AlarmInfo, weil der Wecker den Prozess KALT
         * gestartet hat (ueber Nacht beendet - der Normalfall): `AlarmRepository` laedt frisch und
         * wirft dabei den gerade verstrichenen Wecker weg (`triggerTime > jetzt`, Lockern ist
         * verworfen, Skill Dimmer). Dann gilt die AKTUELLE Schichtdefinition zum mitgelieferten
         * Schichtnamen - dieselbe Quelle, aus der `AlarmInfo.isSilent` beim Anlegen stammt.
         * Bewusst KEIN eigenes Intent-Extra "still": das koennte veralten, und nach Ruecknahme von
         * "still" bliebe ein Wecker stumm, der klingeln soll - die falsche Richtung.
         * Der Vergleich ist EXAKT: ein manueller Wecker heisst "... (Manuell)" und trifft so nie
         * eine Definition; eine inzwischen umbenannte Schicht trifft auch keine.
         *
         * Der Name ist KEINE Identitaet: die UI laesst gleichnamige Definitionen zu, und die
         * Erkennung ordnet ueber Keywords zu, nicht ueber den Namen. Deshalb EINSTIMMIGKEIT statt
         * Erstbester - still nur, wenn ALLE gleichnamigen still sind. Sonst kann der Wecker aus
         * der lauten entstanden sein, und eine stille (ggf. deaktivierte) davor machte ihn stumm.
         *
         * Fail-safe wie der Skip-Check daneben: nichts gefunden, Lesefehler, Direct Boot vor
         * Entsperrung ([definitionen] = null) - der Alarm gilt NICHT als still. Im Zweifel
         * wecken statt versehentlich stumm bleiben.
         *
         * WECKER OHNE SCHICHT (#291): manuelle Wecker und die Vorkommen eigener Wecker (`eigen_...`)
         * tragen [MANUELLER_ALARM_SUFFIX] und schlagen NIE nach - auch nicht, wenn ein Typ
         * zufaellig genau so heisst. Ein eigener Wecker hat keinen Typ; still ist er allein ueber
         * `AlarmInfo.isSilent`. Fehlt die AlarmInfo (kalter Prozess), klingelt er also - hingenommen
         * (Festlegung #291), die sichere Richtung.
         */
        fun isSilentAlarm(
            alarmInfo: AlarmInfo?,
            schichtName: String? = null,
            definitionen: List<ShiftDefinition>? = null
        ): Boolean =
            if (alarmInfo != null) {
                alarmInfo.isSilent
            } else if (schichtName?.endsWith(MANUELLER_ALARM_SUFFIX) == true) {
                false
            } else {
                val treffer = if (schichtName == null) emptyList() else definitionen.orEmpty().filter { it.name == schichtName }
                treffer.isNotEmpty() && treffer.all { it.isSilent }
            }

        /**
         * Welche Weckzeit die Tageslicht-Bedingung der Hue-Regeln (#140) zu sehen bekommt. Reine
         * Funktion aus demselben Grund wie [isSilentAlarm].
         *
         * Beim SCHLUMMERN die erste Weckzeit aus dem Snooze-Merker: derselbe Wecktag, also dieselbe
         * Entscheidung wie beim ersten Klingeln - sonst ginge nach 10 min Schlummern ploetzlich kein
         * Licht mehr an, weil inzwischen die Sonne aufgegangen ist. Fehlt sie dort (Merker aus einer
         * aelteren Version), bewusst KEIN Rueckgriff auf [alarmTrigger]: `null` heisst "kein
         * Filter", im Zweifel Licht.
         *
         * Dass beide Wege DIESELBE Zeit sehen, haengt an [zuMerkendeWeckzeit]: der Merker, aus dem
         * der Snooze-Eintrag seine Weckzeit erbt, bekommt die GEPLANTE Weckzeit, nicht "jetzt" -
         * sonst entschiede ein verspaetet (inexakt) zugestellter Wecker, dessen Verspaetung ueber
         * den Hell-Zeitpunkt reicht, beim Schlummern anders als beim ersten Klingeln.
         */
        internal fun weckzeitFuerHue(istSnooze: Boolean, snoozeWeckzeit: Long?, alarmTrigger: Long?): Long? =
            if (istSnooze) snoozeWeckzeit else alarmTrigger

        /** Wessen Lichtregeln ein Weckvorgang ausfuehrt (#294) - siehe [hueZiel]. */
        internal sealed interface HueZiel {
            /** Wie bisher: die Regeln am Typ, zugeordnet ueber den reinen Schichtnamen. */
            data object Schicht : HueZiel

            /** Das Vorkommen eines eigenen Weckers: dessen Regeln, bestimmt ueber seine Kennung. */
            data class Eigener(val wecker: EigenerWecker) : HueZiel

            /** Kein Licht. [warnen] = ein Lesefehler (WARN, landet im Release-Log), sonst nur Debug. */
            data class KeinLicht(val grund: String, val warnen: Boolean) : HueZiel
        }

        /**
         * LICHT AM EIGENEN WECKER (#294, SPEC E12): Wessen Lichtregeln dieser Weckvorgang ausfuehrt.
         * Reine Funktion mit Lambda (Muster [isSilentAlarm]), damit die Zuordnung ohne Android pruefbar ist.
         *
         * Ein eigener Wecker wird ueber seine KENNUNG bestimmt, NIE ueber den Namen: sein Vorkommen heisst
         * „<Name> (Manuell)“, und bis #294 fand `findDefinitionFor(reinerSchichtname(...))` so einen
         * gleichnamigen Typ und schaltete DESSEN Licht. Zwei Quellen fuer die Kennung, weil der Intent keine
         * `shiftId` traegt (`AlarmManagerService` liegt ausserhalb des Pakets):
         * 1. [shiftId] aus der `AlarmInfo` des Bestands (`eigen_<id>_<yyyyMMdd>`), wenn sie da ist.
         * 2. KALTER PROZESS (der Normalfall, siehe [isSilentAlarm]): der Bestand hat den gerade klingelnden
         *    Wecker beim Laden verworfen, [shiftId] ist `null`. Dann wird die Kennung aus [alarmId]
         *    zurueckgerechnet: `eigeneAlarmId(id, datum)` haengt allein an Kennung und Datum. Das Datum
         *    kommt aus der geplanten [weckzeit] (beim Schlummern die erste), je einen Tag Rand fuer einen
         *    Zonenwechsel zwischen Stellen und Klingeln; ohne Weckzeit heute und gestern.
         *
         * Die Liste wird nur gelesen, wenn das Vorkommen eigen sein KANN: [shiftId] beginnt mit `eigen_`,
         * oder sie fehlt und der Name endet auf [MANUELLER_ALARM_SUFFIX]. Ein Schicht-Wecker laeuft
         * wortgleich wie bisher, ohne den Store anzufassen.
         *
         * Ausgaenge, wenn eigen moeglich:
         * - Liste unlesbar (Festlegung des Betreuers: kein Licht, WARN, der Wecker klingelt trotzdem):
         *   [HueZiel.KeinLicht] - auch fuer einen kalt gestarteten MANUELLEN Wecker, denn ohne Liste ist er
         *   von einem eigenen nicht zu unterscheiden, und der Name darf nie entscheiden. Hingenommen: ein
         *   Doppelfehler (kalter Prozess UND unlesbare Liste).
         * - Kennung gefunden: [HueZiel.Eigener]. Laut Bestand eigen, aber der Wecker ist weg (geloescht):
         *   [HueZiel.KeinLicht], kein Rueckfall auf den Namen.
         * - Sonst (kalter Prozess, kein eigener Wecker passt): ein manueller Wecker, [HueZiel.Schicht].
         *   Bekannte Luecke (#314): ein eigener Wecker, der WAEHREND seines Schlummerns geloescht wurde,
         *   ist hier von einem manuellen nicht zu unterscheiden (sein Schlummer bleibt beim Loeschen scharf).
         */
        internal suspend fun hueZiel(
            alarmId: Int,
            shiftName: String,
            shiftId: String?,
            weckzeit: Long?,
            jetzt: Long,
            zone: ZoneId,
            leseEigene: suspend () -> Result<List<EigenerWecker>>
        ): HueZiel {
            val eigenLautBestand = shiftId?.startsWith(SHIFT_ID_PRAEFIX)
            if (eigenLautBestand == false || (eigenLautBestand == null && !shiftName.endsWith(MANUELLER_ALARM_SUFFIX))) {
                return HueZiel.Schicht
            }
            val liste = try {
                leseEigene()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (e: Exception) {
                Result.failure(e)
            }.getOrElse {
                return HueZiel.KeinLicht("eigene Wecker nicht lesbar (${it.javaClass.simpleName})", warnen = true)
            }
            val treffer = if (shiftId != null) {
                liste.firstOrNull { shiftId.startsWith("$SHIFT_ID_PRAEFIX${it.id}_") }
            } else {
                val tag = Instant.ofEpochMilli(weckzeit ?: jetzt).atZone(zone).toLocalDate()
                val tage: List<LocalDate> =
                    if (weckzeit != null) listOf(tag, tag.minusDays(1), tag.plusDays(1)) else listOf(tag, tag.minusDays(1))
                liste.firstOrNull { w -> tage.any { eigeneAlarmId(w.id, it) == alarmId } }
            }
            return when {
                treffer != null -> HueZiel.Eigener(treffer)
                shiftId != null -> HueZiel.KeinLicht("kein eigener Wecker mehr zu $shiftId", warnen = false)
                else -> HueZiel.Schicht
            }
        }

        /**
         * Die Hue-Ausfuehrung eines Weckvorgangs (#294): [hueZiel] entscheidet, dann laufen die Regeln am
         * Typ ([fuehreTypRegelnAus], der Weg wie bisher) ODER die des eigenen Weckers
         * ([IHueRuleUseCase.executeRulesForEigenenWecker]) ODER keine. Genau diese Funktion ruft
         * `onReceive` - innerhalb von [fuehreWeckvorgangAus], also hinter `userUnlocked`, unter
         * [HUE_EXECUTION_BUDGET_MS] und auch beim stummen Wecker (Lichtwecker, #251). Wirft nur
         * `CancellationException`: ein Fehler hier darf den Weckvorgang nie beruehren.
         */
        internal suspend fun fuehreHueAusFuerWecker(
            alarmId: Int,
            shiftName: String,
            shiftId: String?,
            weckzeit: Long?,
            leseEigene: suspend () -> Result<List<EigenerWecker>>,
            hue: IHueRuleUseCase,
            fuehreTypRegelnAus: suspend () -> Unit,
            jetzt: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault()
        ) {
            try {
                when (val ziel = hueZiel(alarmId, shiftName, shiftId, weckzeit, jetzt, zone, leseEigene)) {
                    HueZiel.Schicht -> fuehreTypRegelnAus()
                    is HueZiel.KeinLicht -> if (ziel.warnen) {
                        Logger.w(LogTags.ALARM_RECEIVER, "🎨⚠️ HUE: Alarm $alarmId - ${ziel.grund}: kein Licht, der Wecker klingelt davon unberuehrt")
                    } else {
                        Logger.d(LogTags.ALARM_RECEIVER, "🎨💡 HUE: Alarm $alarmId - ${ziel.grund} (kein Licht)")
                    }
                    is HueZiel.Eigener -> {
                        Logger.business(LogTags.ALARM_RECEIVER, "🎨 Starting Hue rule execution for eigener Wecker ${ziel.wecker.id}")
                        hue.executeRulesForEigenenWecker(ziel.wecker, weckzeit)
                            .onSuccess { r ->
                                Logger.business(
                                    LogTags.ALARM_RECEIVER,
                                    "🎨 Eigener Wecker ${ziel.wecker.id}: ${r.rulesExecuted} Regel(n), ${r.successfulActions}/${r.actionsExecuted} Aktionen erfolgreich"
                                )
                                if (r.errors.isNotEmpty()) Logger.w(LogTags.ALARM_RECEIVER, "🎨⚠️ Some Hue actions failed: ${r.errors}")
                            }
                            .onFailure { Logger.w(LogTags.ALARM_RECEIVER, "🎨❌ Hue rule execution failed (eigener Wecker ${ziel.wecker.id})", it) }
                    }
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (e: Exception) {
                Logger.e(LogTags.ALARM_RECEIVER, "🎨❌ Critical error in Hue integration", e)
            }
        }

        /**
         * Die GEPLANTE Weckzeit dieses Weckers, fuer die Tageslicht-Bedingung (#140). Reine Funktion
         * aus demselben Grund wie [isSilentAlarm].
         *
         * Erste Quelle ist das Intent-Extra [EXTRA_TRIGGER_TIME], NICHT der Alarm-Bestand: startet
         * der Wecker den Prozess kalt (ueber Nacht beendet, Neustart - der Normalfall), laedt
         * `AlarmRepository` den Bestand frisch und wirft dabei alles Verstrichene weg
         * (`triggerTime > jetzt`). Der gerade klingelnde Wecker ist im Moment des Feuerns
         * verstrichen, `alarmInfo` also null - die Bedingung lief dann still ins Leere (Review
         * #140). Der Bestand bleibt Rueckfall fuer einen PendingIntent, der vor dem Update armiert
         * wurde und das Extra noch nicht traegt; fehlt beides: null = kein Filter, im Zweifel Licht.
         *
         * @param extraWert `intent.getLongExtra(EXTRA_TRIGGER_TIME, -1L)`; <= 0 heisst "fehlt".
         */
        internal fun geplanteWeckzeit(extraWert: Long, ausBestand: Long?): Long? =
            extraWert.takeIf { it > 0L } ?: ausBestand

        /**
         * Welcher Zeitpunkt in [GeklingelteWeckzeiten] gemerkt wird - reine Funktion aus demselben
         * Grund wie [isSilentAlarm].
         *
         * Die GEPLANTE Weckzeit aus [EXTRA_TRIGGER_TIME], nicht die Klingelzeit: aus dem Merker erbt
         * der Snooze-Eintrag seine Weckzeit (`AlarmManagerService.weckzeitFuerEintrag`), und die
         * muss beim Schlummern dieselbe Tageslicht-Entscheidung tragen wie das erste Klingeln
         * ([weckzeitFuerHue]). Exakt zugestellt ist das dieselbe Minute wie bisher; nur ein
         * verspaeteter (inexakter) Wecker merkt jetzt seine Weckzeit statt der Verspaetung - das ist
         * auch fuer die anderen Leser die richtige Groesse (Dimm-Fenster-Ende wie bei den
         * Schichtspannen, Tagesanker "Dienst faellt aus" = die Weckzeit). Das Extra liegt im Intent,
         * gilt also auch im Direct Boot.
         *
         * Rueckfall "jetzt" (das bisherige Verhalten) fuer einen Schlummer-Broadcast (traegt das
         * Extra nicht) oder einen alten PendingIntent ohne Extra, und fuer einen Wert in der
         * Zukunft: der Merker zaehlt nur Weckzeiten bis jetzt als geklingelt.
         */
        internal fun zuMerkendeWeckzeit(extraWert: Long, jetzt: Long): Long =
            extraWert.takeIf { it in 1L..jetzt } ?: jetzt

        /**
         * MUSS "shift_start_time_formatted" heissen - AlarmManagerService schreibt unter genau
         * diesem Schluessel. Wert ist der SCHICHTBEGINN, NICHT die Weckzeit; Hergang Skill
         * cfalarm-wecker-und-boot.
         */
        const val EXTRA_SHIFT_START_TIME = "shift_start_time_formatted"
        const val EXTRA_ALARM_ID = "alarm_id"

        /**
         * Die GEPLANTE Weckzeit (Epoch-ms) am Wecker-PendingIntent - Begruendung an
         * [geplanteWeckzeit]. Ein Extra aendert `filterEquals` nicht: Abbrechen und Ersetzen
         * treffen denselben PendingIntent wie zuvor.
         */
        const val EXTRA_TRIGGER_TIME = "trigger_time"

        private const val SKIP_CHANNEL_ID = "skip_channel"
        private const val WAKE_LOCK_TAG = "CFAlarm:WakeLock"
        private const val WAKE_LOCK_TIMEOUT = 60000L // 1 Minute

        /**
         * Channel und ID des WECK-NOTAUSGANGS — bewusst getrennt von Channel und ID (2002) des
         * [AlarmSoundService].
         *
         * Die Invariante "eine Instanz besitzt den Wecker" bleibt damit unangetastet: dieser
         * Channel wird NUR bespielt, wenn der Vordergrund-Start des Dienstes nachweislich
         * abgelehnt wurde — es gibt in diesem Moment also gar keinen Besitzer, den man doppeln
         * koennte. Genau deshalb darf (und muss) er im Gegensatz zum stummen Service-Channel
         * einen eigenen Ton tragen.
         */
        private const val NOTAUSGANG_CHANNEL_ID = "alarm_notausgang"
        private const val NOTAUSGANG_NOTIFICATION_ID = 2003

        /** Offset gegen [AlarmSoundService]s eigenen Vollbild-PendingIntent (dort: requestCode = alarmId). */
        private const val NOTAUSGANG_REQUEST_CODE_OFFSET = 20000

        internal const val MELDUNG_DIENST_ABGELEHNT =
            "⚠️ WECKER: Vordergrund-Start des AlarmSoundService abgelehnt - Ton, Vibration und " +
                "die Wecker-Notification koennen so nicht laufen. Notausgang greift: " +
                "Weckton-Benachrichtigung direkt aus dem Receiver."

        internal const val MELDUNG_NOTAUSGANG_GESCHEITERT =
            "❌ WECKER: auch der Notausgang scheiterte - dieser Wecker bleibt stumm."

        /**
         * Startet den Weckton-Dienst und faellt bei Ablehnung auf den Notausgang zurueck.
         *
         * WELCHER ABLAUF GING KAPUTT: Wird ein Wecker inexakt gestellt (das tut
         * `AlarmManagerService.setExactOrInexact()`, wenn auf API 31/32 die Berechtigung
         * "Alarme & Erinnerungen" fehlt), traegt sein Feuern NICHT die Vordergrunddienst-Freigabe,
         * die exakte Alarme mitbringen: die AlarmManager-Doku sagt den Satz "Alarms scheduled via
         * this API will be allowed to start a foreground service even if the app is in the
         * background" ausdruecklich nur bei `setAlarmClock` und `setExactAndAllowWhileIdle`, nicht
         * bei `setAndAllowWhileIdle` — und diese Datei haelt dieselbe Grenze in
         * `AlarmMaintenanceService.start()` bereits als geltend fest. `startForegroundService()`
         * wirft dann eine `ForegroundServiceStartNotAllowedException`. Vorher wurde die nur
         * geloggt: der Wecker war damit nicht "um Minuten verzoegert", sondern vollstaendig stumm —
         * kein Ton, keine Vibration, keine Benachrichtigung, kein Vollbild. Der Aufrufer loggte
         * unmittelbar danach trotzdem "triggered successfully".
         *
         * Der Notausgang ist eine Benachrichtigung mit eigenem Weckton. Eine Benachrichtigung
         * unterliegt den Vordergrunddienst-Startbeschraenkungen NICHT — sie ist der einzige
         * Weckweg, der in diesem Zustand ueberhaupt noch offensteht (Details und die bewusst
         * offene Restluecke an [posteWeckNotausgang]).
         *
         * Reine Funktion ohne Android-Typen, damit die Verzweigung pruefbar bleibt; die beiden
         * Seiteneffekte kommen als Lambda herein.
         *
         * @return true, wenn der Vordergrunddienst wirklich gestartet wurde.
         */
        internal fun starteWeckerMitNotausgang(
            starteDienst: () -> Unit,
            notausgang: () -> Unit,
            melde: (String, Throwable?) -> Unit
        ): Boolean {
            try {
                starteDienst()
                return true
            } catch (e: Exception) {
                melde(MELDUNG_DIENST_ABGELEHNT, e)
            }

            // Eigenes try/catch: der Notausgang ist der letzte Weckweg, aber sein Scheitern darf
            // nicht als Exception aus onReceive() herauslaufen - das reisst den Prozess mit und
            // verhindert auch noch pendingResult.finish().
            try {
                notausgang()
            } catch (e: Exception) {
                melde(MELDUNG_NOTAUSGANG_GESCHEITERT, e)
            }
            return false
        }
    }

    // Coroutine Scope für die asynchrone onReceive-Verarbeitung (goAsync)
    //
    // KEIN `.cancel()` — und das ist Absicht, kein vergessenes Aufräumen (die Frage kam in
    // mehreren Prüfrunden auf). Zwei Gründe:
    //  1. Das System erzeugt für JEDEN Broadcast eine FRISCHE Receiver-Instanz und gibt sie
    //     danach frei. Der Scope lebt also ohnehin nur so lange wie diese eine Zustellung; es
    //     sammelt sich nichts über mehrere Alarme hinweg an.
    //  2. Die Arbeit MUSS `onReceive()` überleben — genau dafür steht `goAsync()` darüber. Ein
    //     `cancel()` am Ende von `onReceive()` würde Ton-Start, Skip-Prüfung und Hue-Regeln
    //     mitten im Lauf abschneiden, also den Wecker abwürgen.
    // Das Ende der Verarbeitung markiert `pendingResult.finish()` im finally, nicht der Scope.
    private val receiverScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    override fun onReceive(context: Context, intent: Intent) {
        val alarmId = intent.getIntExtra(EXTRA_ALARM_ID, -1)
        val shiftName = intent.getStringExtra(EXTRA_SHIFT_NAME) ?: "Schicht"

        // ANR-SCHUTZ: goAsync() statt runBlocking auf dem Main-Thread.
        // Die gesamte Verarbeitung (Skip-Check, Alarm-Start, Hue-Regeln) läuft asynchron
        // auf einem Background-Dispatcher; pendingResult.finish() wird im finally garantiert.
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                // DIRECT BOOT: Vor der ersten Entsperrung ist der Skip-Status (CE-DataStore) nicht
                // lesbar - dann NICHT blockieren, sondern klingeln (lieber wecken als still skippen).
                val userUnlocked = NutzerEntsperrung.istEntsperrt(context, LogTags.ALARM_RECEIVER) // im Zweifel wecken

                // CRITICAL: Skip-Check VOR Alarm-Trigger (nur bei entsperrtem Storage)
                if (userUnlocked) {
                    try {
                        Logger.business(
                            LogTags.ALARM_RECEIVER,
                            "🔍 SKIP-CHECK: Checking skip status for alarm $alarmId ($shiftName)"
                        )

                        val skipResult = skipUseCase.checkAndProcessSkip(alarmId)

                        when (skipResult.getOrNull()) {
                            SkipProcessResult.ALARM_SKIPPED -> {
                                Logger.business(
                                    LogTags.ALARM_RECEIVER,
                                    "⏭️ SKIP-SUCCESS: Alarm $alarmId ($shiftName) SKIPPED by user"
                                )
                                showSkipNotification(context, shiftName)
                                return@launch // EARLY RETURN: Alarm nicht ausführen
                            }

                            SkipProcessResult.ALARM_EXECUTED -> {
                                Logger.business(
                                    LogTags.ALARM_RECEIVER,
                                    "✅ SKIP-CHECK: Alarm $alarmId ($shiftName) will execute normally"
                                )
                            }

                            null -> {
                                Logger.w(
                                    LogTags.ALARM_RECEIVER,
                                    "⚠️ SKIP-CHECK: Check failed, executing alarm $alarmId normally"
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Logger.e(
                            LogTags.ALARM_RECEIVER,
                            "❌ SKIP-CHECK: Error during skip check for alarm $alarmId, executing alarm normally",
                            e
                        )
                    }
                } else {
                    Logger.business(
                        LogTags.ALARM_RECEIVER,
                        "🔐 DIRECT BOOT: Nutzer noch nicht entsperrt - Skip-Check uebersprungen, Alarm $alarmId klingelt"
                    )
                }

                // FREIGEGEBENER TAG, BACKSTOP FUER DEN SNOOZE. "Dienst faellt aus" bricht den
                // schwebenden Snooze des Tages selbst ab (`TagFreigabeUseCase`, Schritt 2b) - stirbt
                // der Prozess aber zwischen Markierung und Abbruch, liegt er noch scharf, und kein
                // Sync raeumt Snoozes weg. Dieselbe Lage wie bei den Weckern: Gate UND Backstop.
                // Nur bei entsperrtem Speicher (FreieTageStore ist CE); jeder Fehler = klingeln.
                if (userUnlocked && intent.action == AlarmManagerService.snoozeAlarmAction(alarmId)) {
                    val freigegeben = try {
                        val eintrag = AlarmManagerService.snoozeEintrag(context, alarmId)
                        eintrag != null && AlarmManagerService.gehoertSnoozeZuFreiemTag(
                            eintrag,
                            freieTageStore.get().freieTageNow(),
                            ZoneId.systemDefault()
                        )
                    } catch (e: Exception) {
                        Logger.e(
                            LogTags.ALARM_RECEIVER,
                            "❌ FREIGABE-CHECK: Snooze $alarmId nicht pruefbar - klingelt sicherheitshalber",
                            e
                        )
                        false
                    }
                    if (freigegeben) {
                        Logger.business(
                            LogTags.ALARM_RECEIVER,
                            "🚫 FREIGABE: Snooze $alarmId ($shiftName) gehoert zu einem freigegebenen Tag - klingelt nicht"
                        )
                        // Nur noch der Merker: der Alarm selbst ist gerade gefeuert.
                        AlarmManagerService.cancelSnooze(context, alarmId)
                        return@launch
                    }
                }

                Logger.business(LogTags.ALARM_RECEIVER, "📱 ALARM TRIGGERED! Shift: $shiftName")

                // Erst NACH der Skip-Pruefung: ein uebersprungener Wecker darf kein Dimm-Fenster
                // beenden (siehe GeklingelteWeckzeiten). Bewusst VOR der Stille-Pruefung - eine
                // stille Schicht beendet das Fenster ueber ihre Schichtspanne ohnehin, beide Quellen
                // sagen also dasselbe. Device-Protected, also auch im Direct Boot.
                // Die GEPLANTE Weckzeit, nicht "jetzt" - Begruendung an [zuMerkendeWeckzeit].
                GeklingelteWeckzeiten.merke(
                    context,
                    zuMerkendeWeckzeit(intent.getLongExtra(EXTRA_TRIGGER_TIME, -1L), System.currentTimeMillis())
                )

                // STUMMER WECKER (#251, "Lichtwecker"): Ton, Vibration, Vollbild und Wecker-Notification
                // bleiben aus, wenn diese Schicht als still markiert ist - die Wecker-Instanz
                // (AlarmSoundService) wird nicht angestossen. Das Licht (Hue) folgt der Weckzeit
                // trotzdem, siehe [fuehreWeckvorgangAus]. Der Zeit-Anker selbst (dieser Broadcast)
                // feuert normal weiter - DND/Dimmer und die AlarmInfo in getAllAlarms() sind davon
                // unberuehrt.
                // Die AlarmInfo ist unten nur noch Rueckfall fuer die Hue-Weckzeit (#140), siehe
                // [geplanteWeckzeit]. Im kalt gestarteten Prozess fehlt sie hier (der Bestand wirft
                // den gerade verstrichenen Wecker beim Laden weg) - die Stille-Pruefung faellt dann
                // auf die aktuelle Schichtdefinition zurueck (siehe [isSilentAlarm]).
                var alarmInfo: AlarmInfo? = null
                var still = false
                if (userUnlocked) {
                    alarmInfo = try {
                        alarmUseCase.getAllAlarms().getOrNull()?.find { it.id == alarmId }
                    } catch (e: Exception) {
                        Logger.w(
                            LogTags.ALARM_RECEIVER,
                            "⚠️ SILENT-CHECK: Konnte AlarmInfo fuer $alarmId nicht laden, wecke sicherheitshalber normal",
                            e
                        )
                        null
                    }

                    // Kalter Prozess: Bestand kennt den Wecker nicht mehr -> aktuelle Definition
                    // (siehe [isSilentAlarm]). Gelesen nur, wenn noetig; Fehler = nicht still.
                    val definitionen = if (alarmInfo == null) {
                        try {
                            shiftUseCase.getCurrentShiftConfig().getOrNull()?.definitions
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (e: Exception) {
                            Logger.w(LogTags.ALARM_RECEIVER, "⚠️ SILENT-CHECK: Schichtdefinitionen nicht lesbar, wecke normal", e)
                            null
                        }
                    } else {
                        null
                    }

                    still = isSilentAlarm(alarmInfo, shiftName, definitionen)
                    if (still) {
                        Logger.business(
                            LogTags.ALARM_RECEIVER,
                            "🔕 STUMMER WECKER: Alarm $alarmId ($shiftName) ist als still markiert - " +
                                "kein Ton/Vibration/Vollbild, das Licht (Hue) folgt der Weckzeit"
                        )
                    }
                }

                // Wake Lock: haelt das Geraet wach, bis Ton-Start und Hue-Regeln durch sind - im
                // stillen Zweig genauso, dort traegt kein Vordergrunddienst den Prozess, nur
                // goAsync() (bis pendingResult.finish()) und dieser Wake-Lock.
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                val wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    WAKE_LOCK_TAG
                ).apply {
                    acquire(WAKE_LOCK_TIMEOUT)
                }

                try {
                    val shiftStartTime = intent.getStringExtra(EXTRA_SHIFT_START_TIME).orEmpty()

                    val hueImBudget = fuehreWeckvorgangAus(
                        still = still,
                        userUnlocked = userUnlocked,
                        starteTon = {
                            // Einziger Einstiegspunkt fuer Ton und Sichtbarkeit - keine eigene Notification,
                            // kein startActivity (Klassen-KDoc); Ausnahme Notausgang 2003.
                            val dienstLaeuft = startAlarmSoundService(
                                context, shiftName, shiftStartTime, alarmId, userUnlocked
                            )

                            // Erfolgsmeldung nur bei tatsaechlich gestartetem Dienst, siehe [starteWeckerMitNotausgang].
                            if (dienstLaeuft) {
                                Logger.business(
                                    LogTags.ALARM_RECEIVER,
                                    "✅ Alarm $alarmId for $shiftName triggered successfully!"
                                )
                            } else {
                                Logger.w(
                                    LogTags.ALARM_RECEIVER,
                                    "⚠️ Alarm $alarmId for $shiftName: Weckton-Dienst kam nicht hoch - " +
                                        "es weckt nur der Notausgang"
                                )
                            }
                        },
                        armiereNebenketten = {
                            // DIMMER/DND NACH DEM MERKEN NEU BEWERTEN (Review 13.10.2026): Der Dimm-Tick an
                            // der Weckzeit und dieser Broadcast feuern im selben Augenblick. Rechnete der
                            // Tick, nachdem der verstrichene Wecker aus dem Bestand gefallen ist, aber BEVOR
                            // merke() geschrieben hat, oeffnete er die Nacht bis zur Uhrzeit-Grenze und
                            // plante den naechsten Wechsel erst dort. Erst NACH dem Weckton-Start - der
                            // Wecker wartet auf nichts hiervon. Nur entsperrt (Dimmer und DND lesen
                            // CE-Speicher) und nur im lauten Zweig - siehe [fuehreWeckvorgangAus].
                            try {
                                zeitkettenArmierer.get().armiere("WECKER AUSGELOEST")
                            } catch (e: Exception) {
                                Logger.w(LogTags.ALARM_RECEIVER, "Dimmer/DND nach dem Wecker nicht neu bewertet", e)
                            }
                        },
                        fuehreHueAus = {
                            // 🎨 HUE: Laeuft NACH dem Ton-Start, damit ein langsamer Netzwerkaufruf Sound und
                            // Full-Screen-Intent nicht verzoegert; beim stillen Wecker ist es der ganze
                            // Weckvorgang. Tageslicht-Bedingung (#140): Weckzeit dieses Weckvorgangs. Der
                            // Snooze-Merker ist CE-Storage - deshalb nur im entsperrten Zweig (dafuer sorgt
                            // [fuehreWeckvorgangAus]). Jeder Fehler = kein Filter (im Zweifel Licht).
                            val istSnooze = intent.action == AlarmManagerService.snoozeAlarmAction(alarmId)
                            val hueWeckzeit = try {
                                weckzeitFuerHue(
                                    istSnooze = istSnooze,
                                    snoozeWeckzeit = if (istSnooze) AlarmManagerService.snoozeEintrag(context, alarmId)?.weckzeit else null,
                                    alarmTrigger = geplanteWeckzeit(
                                        extraWert = intent.getLongExtra(EXTRA_TRIGGER_TIME, -1L),
                                        ausBestand = alarmInfo?.triggerTime
                                    )
                                )
                            } catch (e: Exception) {
                                Logger.w(LogTags.ALARM_RECEIVER, "⚠️ HUE: Weckzeit fuer die Tageslicht-Bedingung nicht lesbar - kein Filter", e)
                                null
                            }
                            // Wessen Regeln - Typ oder eigener Wecker (ueber die Kennung, #294): [hueZiel].
                            fuehreHueAusFuerWecker(
                                alarmId = alarmId,
                                shiftName = shiftName,
                                shiftId = alarmInfo?.shiftId,
                                weckzeit = hueWeckzeit,
                                leseEigene = { eigeneWeckerStore.get().lesen() },
                                hue = hueRuleUseCase,
                                fuehreTypRegelnAus = { executeHueRulesForAlarm(shiftName, hueWeckzeit) }
                            )
                        }
                    )
                    if (!hueImBudget) {
                        Logger.w(
                            LogTags.ALARM_RECEIVER,
                            "⚠️ HUE: Regelausfuehrung nach ${HUE_EXECUTION_BUDGET_MS / 1000}s " +
                                "abgebrochen (Bridge nicht erreichbar?) - Ton und Vollbild sind " +
                                "davon unberuehrt (AlarmSoundService). ACHTUNG: faellt der " +
                                "Abbruch zwischen Einschalten und Auto-Aus-Zeitplan, bleibt das " +
                                "Licht an und muss von Hand ausgeschaltet werden."
                        )
                    }

                } catch (e: Exception) {
                    Logger.e(LogTags.ALARM_RECEIVER, "❌ Error handling alarm", e)
                } finally {
                    if (wakeLock.isHeld) {
                        wakeLock.release()
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showSkipNotification(context: Context, shiftName: String) {
        try {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            // Channel MUSS vor dem Posten existieren: seit Android 8 verwirft der
            // NotificationManager stillschweigend jede Notification auf einem unbekannten
            // Channel. Frueher wurde hier auf "skip_channel" gepostet, ohne ihn je anzulegen -
            // die Skip-Bestaetigung war damit unsichtbar.
            notificationManager.createNotificationChannel(
                android.app.NotificationChannel(
                    SKIP_CHANNEL_ID,
                    // Nur Name und Beschreibung geaendert (#139, „Nicht wecken“ statt
                    // "Überspringen") - die uebernimmt Android beim erneuten Anlegen; die
                    // Wichtigkeit und damit die Kanal-ID bleiben unangetastet.
                    "Bestätigung „Nicht wecken“",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Bestätigung, dass ein Wecker nach „Nicht wecken“ wie gewünscht still geblieben ist"
                }
            )

            val notification = NotificationCompat.Builder(context, SKIP_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
                .setContentTitle("Nicht geweckt")
                .setContentText("Dein $shiftName-Wecker hat wie gewünscht nicht geweckt")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setTimeoutAfter(30000) // 30 Sekunden
                .build()

            notificationManager.notify(9999, notification)
            Logger.business(LogTags.ALARM_RECEIVER, "✅ Skip notification shown")
        } catch (e: Exception) {
            Logger.e(LogTags.ALARM_RECEIVER, "Error showing skip notification", e)
        }
    }

    /**
     * 🎨 HUE INTEGRATION: Execute matching light rules for alarm
     *
     * Creates a synthetic ShiftMatch from available alarm data and executes
     * any applicable Hue rules configured for this shift pattern.
     *
     * @param weckzeit Epoch-ms fuer die Tageslicht-Bedingung (#140), siehe [weckzeitFuerHue];
     *   `null` = kein Filter.
     */
    private suspend fun executeHueRulesForAlarm(shiftName: String, weckzeit: Long?) {
        try {
            Logger.business(
                LogTags.ALARM_RECEIVER,
                "🎨 Starting Hue rule execution for shift: $shiftName"
            )

            // Läuft als suspend-Aufruf in der onReceive-Coroutine (kein runBlocking mehr)
            try {
                // Try to find matching shift definition using injected shiftUseCase
                val shiftConfigResult = shiftUseCase.getCurrentShiftConfig()

                if (shiftConfigResult.isSuccess) {
                    val shiftConfig = shiftConfigResult.getOrNull()
                    // Gestaffelt nach Genauigkeit - siehe ShiftConfig.findDefinitionFor().
                    // Ein unscharfes find{} stand mal hier und hat die Regeln fast jeder
                    // Schicht auf "Spaetschicht" umgebogen.
                    // ZUGEORDNET wird ueber den REINEN Schichtnamen: ein von Hand angelegter
                    // Wecker heisst "Fruehschicht (Manuell)", und findDefinitionFor findet dazu
                    // nichts. Am Emulator gemessen (27.08.2026): der Wecker klingelte normal, die
                    // Hue-Regel derselben Schicht lief nicht, und im Log stand nur ein
                    // unauffaelliges "No shift definition found" - ein stiller Ausfall genau der
                    // Art, die diese App nicht haben darf. ANGEZEIGT wird weiter `shiftName`.
                    val zuordnungsName = reinerSchichtname(shiftName)
                    val matchingShiftDef = shiftConfig?.findDefinitionFor(zuordnungsName)

                    if (matchingShiftDef != null) {
                        // Create synthetic ShiftMatch for Hue rules
                        val syntheticShiftMatch = createSyntheticShiftMatch(
                            shiftDefinition = matchingShiftDef,
                            shiftName = zuordnungsName
                        )

                        // Execute Hue rules for this shift using injected hueRuleUseCase
                        val currentTime = LocalTime.now()
                        val executionResult = hueRuleUseCase.executeRulesForAlarm(
                            shift = syntheticShiftMatch,
                            alarmTime = currentTime,
                            weckzeit = weckzeit
                        )

                        if (executionResult.isSuccess) {
                            val result = executionResult.getOrNull()
                            if (result != null && result.rulesExecuted > 0) {
                                Logger.business(
                                    LogTags.ALARM_RECEIVER,
                                    "🎨✅ Hue rules executed successfully: ${result.rulesExecuted} rules, " +
                                            "${result.successfulActions}/${result.actionsExecuted} actions successful"
                                )

                                if (result.errors.isNotEmpty()) {
                                    Logger.w(
                                        LogTags.ALARM_RECEIVER,
                                        "🎨⚠️ Some Hue actions failed: ${result.errors}"
                                    )
                                }
                            } else {
                                Logger.d(
                                    LogTags.ALARM_RECEIVER,
                                    "🎨💡 No Hue rules configured for shift: $shiftName"
                                )
                            }
                        } else {
                            Logger.w(
                                LogTags.ALARM_RECEIVER,
                                "🎨❌ Hue rule execution failed",
                                executionResult.exceptionOrNull()
                            )
                        }
                    } else {
                        Logger.d(
                            LogTags.ALARM_RECEIVER,
                            "🎨💡 No shift definition found for: $zuordnungsName (skipping Hue rules)"
                        )
                    }
                } else {
                    Logger.w(
                        LogTags.ALARM_RECEIVER,
                        "🎨⚠️ Could not load shift configuration for Hue rules",
                        shiftConfigResult.exceptionOrNull()
                    )
                }

            } catch (e: Exception) {
                Logger.e(LogTags.ALARM_RECEIVER, "🎨❌ Exception during Hue rule execution", e)
            }

        } catch (e: Exception) {
            // Don't let Hue errors crash the alarm
            Logger.e(LogTags.ALARM_RECEIVER, "🎨❌ Critical error in Hue integration", e)
        }
    }

    /**
     * Creates a synthetic ShiftMatch from available alarm data
     *
     * Since the AlarmReceiver doesn't have access to the original ShiftMatch,
     * we reconstruct the essential information needed for Hue rule execution.
     */
    private fun createSyntheticShiftMatch(
        shiftDefinition: ShiftDefinition,
        shiftName: String
    ): ShiftMatch {
        val now = LocalDateTime.now()

        // Create synthetic calendar event
        val syntheticCalendarEvent = CalendarEvent(
            id = "synthetic_$shiftName",
            title = shiftName,
            startTime = now,
            endTime = now.plusHours(8), // Assume 8-hour shift
            calendarId = "synthetic",
            isAllDay = false
        )

        // Calculate synthetic alarm time (now, since the alarm just triggered)
        val calculatedAlarmTime = now

        return ShiftMatch(
            shiftDefinition = shiftDefinition,
            calendarEvent = syntheticCalendarEvent,
            calculatedAlarmTime = calculatedAlarmTime
        )
    }

    /**
     * Starts AlarmSoundService to handle audio playback independently
     *
     * SUSPEND: liest [alarmPrefs] EINMAL hier - der einzige Ort, der die konfigurierte
     * Schlummer-Dauer UND den Weckton-Anstieg aus dem DataStore holt. Beide Snooze-Ausloeser
     * (Vollbild-Button, Notification-Button) bleiben synchron und lesen den Wert stattdessen aus
     * dem Intent-Extra [AlarmSoundService.EXTRA_SNOOZE_MINUTES], das hier gesetzt wird; fuer den
     * Anstieg gilt dasselbe ueber [AlarmSoundService.EXTRA_ANSTIEG_AKTIV] und seine beiden
     * Nachbarn. Der einzige Aufrufer laeuft bereits in receiverScope.launch, also ist der
     * suspend-Read hier sicher.
     *
     * DIRECT BOOT: liest [alarmPrefs] nur bei [userUnlocked] - CE-Storage; ungegatet bliebe der
     * Wecker nach einem Reboot vor der ersten Entsperrung stumm (Skill cfalarm-wecker-und-boot).
     *
     * Fuer den Anstieg ist das Ueberspringen zusaetzlich die inhaltlich richtige Entscheidung: er
     * entfaellt dann, der Wecker startet sofort in voller Lautstaerke. Nach einem Neustart ohne
     * Entsperrung ist ein leiser Anlauf das Letzte, was jemand gebrauchen kann.
     *
     * @return true, wenn der Vordergrunddienst wirklich gestartet wurde; false, wenn nur der
     *   Notausgang greift (siehe [starteWeckerMitNotausgang]).
     */
    private suspend fun startAlarmSoundService(
        context: Context,
        shiftName: String,
        shiftStartTime: String,
        alarmId: Int,
        userUnlocked: Boolean
    ): Boolean {
        // Eigenes try/catch um den DataStore-Read: ein Lesefehler darf nicht den ganzen Weckvorgang
        // kosten. Vorher lag er im selben try wie der Dienst-Start - warf er, wurde nur geloggt und
        // startForegroundService() nie erreicht.
        val snoozeMinutes = if (userUnlocked) {
            try {
                alarmPrefs.snoozeMinutesNow()
            } catch (e: Exception) {
                Logger.w(
                    LogTags.ALARM_RECEIVER,
                    "⚠️ Schlummer-Dauer nicht lesbar - Wecker laeuft mit dem Standardwert weiter",
                    e
                )
                AlarmPrefs.DEFAULT_SNOOZE_MINUTES
            }
        } else {
            AlarmPrefs.DEFAULT_SNOOZE_MINUTES
        }

        // Eigenes try/catch aus demselben Grund wie oben: ein Lesefehler kostet den Anstieg,
        // nicht den Wecker. Degradiert wird auf WecktonAnstieg.AUS - volle Lautstaerke.
        val anstieg = if (userUnlocked) {
            try {
                alarmPrefs.wecktonAnstiegNow()
            } catch (e: Exception) {
                Logger.w(
                    LogTags.ALARM_RECEIVER,
                    "⚠️ Weckton-Anstieg nicht lesbar - Wecker startet sofort in voller Lautstaerke",
                    e
                )
                WecktonAnstieg.AUS
            }
        } else {
            WecktonAnstieg.AUS
        }

        val serviceIntent = Intent(context, AlarmSoundService::class.java).apply {
            action = AlarmSoundService.ACTION_START_ALARM
            putExtra(AlarmSoundService.EXTRA_SHIFT_NAME, shiftName)
            putExtra(AlarmSoundService.EXTRA_SHIFT_START_TIME, shiftStartTime)
            putExtra(AlarmSoundService.EXTRA_ALARM_ID, alarmId)
            putExtra(AlarmSoundService.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
            putExtra(AlarmSoundService.EXTRA_ANSTIEG_AKTIV, anstieg.aktiv)
            putExtra(AlarmSoundService.EXTRA_ANSTIEG_SEKUNDEN, anstieg.sekunden)
            putExtra(AlarmSoundService.EXTRA_ANSTIEG_START_PROZENT, anstieg.startProzent)
        }

        val gestartet = starteWeckerMitNotausgang(
            // minSdk = 26, startForegroundService ist immer verfuegbar.
            starteDienst = { context.startForegroundService(serviceIntent) },
            notausgang = { posteWeckNotausgang(context, shiftName, shiftStartTime, alarmId) },
            melde = { text, fehler -> Logger.w(LogTags.ALARM_RECEIVER, text, fehler) }
        )

        if (gestartet) {
            Logger.business(
                LogTags.ALARM_RECEIVER,
                "✅ AlarmSoundService started as foreground service (API ${Build.VERSION.SDK_INT})"
            )
        }
        return gestartet
    }

    /**
     * DER NOTAUSGANG: weckt ohne Vordergrunddienst.
     *
     * Warum das kein zweiter Wecker-Besitzer ist: diese Funktion laeuft ausschliesslich, nachdem
     * [starteWeckerMitNotausgang] den Vordergrund-Start als abgelehnt gesehen hat - der
     * [AlarmSoundService] laeuft in diesem Moment nachweislich NICHT, es gibt also nichts zu
     * doppeln. Eigener Channel, eigene ID (2003), damit der Dienst seinen Slot 2002 unveraendert
     * behaelt, falls er auf einem anderen Weg doch noch hochkommt.
     *
     * BEWUSST OHNE FULL-SCREEN-INTENT AUF [AlarmFullScreenActivity], und das ist kein Versehen:
     * die Activity beobachtet `AlarmSoundService.alarmActive` und schliesst sich, sobald der Wert
     * false ist (observeAlarmState dort). Genau das ist er hier - der Dienst
     * ist ja nicht gestartet. Ein Full-Screen-Intent haette den Weck-Bildschirm also aufblitzen
     * und im selben Moment wieder verschwinden lassen; ein Vollbild, das sich selbst schliesst,
     * ist der Fehler, den dieses Projekt schon einmal tagelang gesucht hat. Es bleibt die
     * Heads-up-Benachrichtigung auf einem IMPORTANCE_HIGH-Channel mit Weckton (USAGE_ALARM,
     * kommt damit auch durch "Nicht stoeren") und Vibration - laut, sichtbar auf dem
     * Sperrbildschirm, und ohne den Ausschalt-Knopf zu verlieren.
     *
     * BEWUSST OHNE FLAG_INSISTENT (Dauerklingeln): abschalten liesse sich das nur ueber genau
     * diese Benachrichtigung, und der Nutzer sucht den Ausschalter im Weck-Bildschirm. Ein
     * Wecker, den man nicht ausbekommt, ist schlimmer als einer, der einmal laut wird.
     *
     * RESTLUECKE, bewusst und benannt: der Weck-BILDSCHIRM kommt in diesem Zweig nicht. Ihn hier
     * ebenfalls hochzuziehen, hiesse den "Wecker laeuft"-Zustand ohne den Dienst herstellen zu
     * koennen - ein Umbau an [AlarmSoundService]/[AlarmFullScreenActivity], nicht an dieser Datei.
     */
    private fun posteWeckNotausgang(
        context: Context,
        shiftName: String,
        shiftStartTime: String,
        alarmId: Int
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Channel MUSS vor dem Posten existieren (siehe showSkipNotification), und er MUSS
        // IMPORTANCE_HIGH tragen: nur dann Heads-up, Ton durch Nicht-stoeren und Sichtbarkeit am
        // Sperrbildschirm - einen Full-Screen-Intent hat der Notausgang bewusst nicht, siehe KDoc.
        notificationManager.createNotificationChannel(
            android.app.NotificationChannel(
                NOTAUSGANG_CHANNEL_ID,
                "Wecker-Notausgang",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description =
                    "Weckt, wenn der Weckton-Dienst vom System nicht gestartet werden durfte"
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
                setBypassDnd(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )

        val oeffneApp = PendingIntent.getActivity(
            context,
            // Eigener Slot: AlarmSoundService benutzt fuer seinen Vollbild-PendingIntent
            // requestCode = alarmId. Derselbe Code plus FLAG_UPDATE_CURRENT wuerde dessen Intent
            // ueberschreiben, sobald der Dienst spaeter doch noch startet.
            alarmId + NOTAUSGANG_REQUEST_CODE_OFFSET,
            MainActivity.einstiegIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Leere Uhrzeit sauber abfangen statt "Deine Schicht beginnt um " anzuzeigen - gleiche
        // Behandlung wie in AlarmSoundService.
        val text = if (shiftStartTime.isBlank()) {
            context.getString(R.string.alarm_notification_text_no_time)
        } else {
            context.getString(R.string.alarm_notification_text, shiftStartTime)
        }

        val notification = NotificationCompat.Builder(context, NOTAUSGANG_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(context.getString(R.string.alarm_notification_title, shiftName))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(oeffneApp)
            .build()

        notificationManager.notify(NOTAUSGANG_NOTIFICATION_ID, notification)

        // WARN, damit die Zeile im Release-Log steht (dort landet nur WARN+): ohne sie waere
        // spaeter nicht unterscheidbar, ob der Wecker gar nicht feuerte oder ob er feuerte und
        // nur der Vordergrunddienst abgelehnt wurde.
        Logger.w(
            LogTags.ALARM_RECEIVER,
            "⚠️ WECKER: Notausgang gestellt (Weckton-Benachrichtigung) fuer Alarm " +
                "$alarmId/$shiftName - kein Dauerton und kein Weck-Bildschirm, weil der " +
                "AlarmSoundService nicht starten durfte"
        )
    }
}
