package com.github.f1rlefanz.cf_alarmfortimeoffice.usecase

import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FeedNeueinlesenStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.SHIFT_ID_PRAEFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KrankmeldungNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.ShiftChangeNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.SyncHorizonStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.error.SafeExecutor
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.KrankAnker
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.KrankTageAenderung
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmSkipState
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.trifftUebersprungenenWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmManagerService
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftMatch
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftRecognitionEngine
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.TagOhneEintrag
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.tageOhneEintrag
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.uebernommeneRufTermine
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.AlarmConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.CalendarConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Meldet dem Aufrufer, dass [AlarmUseCase.scheduleSystemAlarm] den Alarm NICHT armiert hat, weil
 * er als "naechsten Alarm ueberspringen" markiert ist.
 *
 * WARUM EIN FEHLER UND KEIN ERFOLG: Der Skip-Backstop kehrte frueher einfach zurueck, der Aufrufer
 * bekam `Result.success(Unit)` - "abgewiesen" sah aus wie "armiert". Wer daraufhin eine
 * Erfolgsmeldung anzeigt, behauptet einen Wecker, den es im AlarmManager nicht gibt. Genau das ist
 * ueber die manuellen Wecker passiert, deren ID ein reiner Hash aus Datum und Schicht ist.
 *
 * Aufrufer, die ein Re-Arming ueber den GESAMTEN Bestand fahren (BootReceiver, Delta-Sync), werten
 * das Ergebnis entweder gar nicht aus oder haben ein vorgelagertes Skip-Gate - fuer sie aendert
 * sich nichts ausser einem ehrlicheren Log.
 */
class SkippedAlarmNotArmedException(
    val alarmId: Int,
    val shiftName: String
) : Exception(
    "Alarm $alarmId ($shiftName) ist als uebersprungen markiert und wurde deshalb nicht gestellt"
)

/**
 * Meldet dem Aufrufer, dass [AlarmUseCase.scheduleSystemAlarm] den Alarm NICHT armiert hat, weil
 * sein Kalendertag vom Nutzer freigegeben ist ("Tag freigeben").
 *
 * Eigene Klasse statt eines Flags an [SkippedAlarmNotArmedException]: die beiden Faelle sind fuer
 * den Nutzer verschiedene Aussagen ("du hast diesen einen Weckruf ausgelassen" gegen "an diesem
 * Tag hast du frei"), und die Oberflaeche beschriftet sie unterschiedlich. Ein gemeinsamer Typ
 * haette die Unterscheidung genau dort verloren, wo sie gebraucht wird.
 */
class FreigegebenerTagNichtArmiertException(
    val alarmId: Int,
    val shiftName: String
) : Exception(
    "Alarm $alarmId ($shiftName) faellt auf einen freigegebenen Tag und wurde deshalb nicht gestellt"
)

/**
 * Meldet dem Aufrufer, dass [AlarmUseCase.scheduleSystemAlarm] den Alarm NICHT in den AlarmManager
 * gelegt hat - weil der das Stellen abgelehnt hat, oder weil es nichts zu stellen gab (Weckzeit
 * verstrichen, "Automatische Alarme" aus). Die beiden Backstops oben haben eigene Klassen.
 *
 * WARUM (Befund G5-05): `AlarmManagerService.setAlarmFromShiftMatch` faengt jeden Fehler und
 * meldet ihn nur im [AlarmManagerService.AlarmStatus]; das verwarf diese Funktion, und jeder
 * Aufrufer sah Erfolg. Ein manueller Wecker stand danach als "aktiv" in der Liste, ohne dass im
 * AlarmManager etwas lag, und der Neustart zaehlte ihn als wiederhergestellt. Die Aufrufer werten
 * das Ergebnis laengst aus (Ruecknahme, Zaehler, "nicht armiert"-Log) - fuer die Backstops. Jetzt
 * erreicht sie auch der echte Fehlschlag.
 */
class WeckerNichtArmiertException(
    val alarmId: Int,
    val shiftName: String,
    grund: String?
) : Exception("Alarm $alarmId ($shiftName) wurde nicht gestellt: ${grund ?: "ohne Angabe"}")

/**
 * Meldet dem Aufrufer, dass [AlarmUseCase.cancelSystemAlarm] den System-Alarm NICHT abbrechen
 * konnte. Dann darf sein Eintrag nicht geloescht werden - sonst steht ein scharfer Wecker im
 * AlarmManager, den weder Liste noch Direct-Boot-Spiegel kennen ("erst cancel, dann delete").
 */
class WeckerNichtAbgebrochenException(
    val alarmId: Int,
    grund: String?
) : Exception("Alarm $alarmId wurde nicht abgebrochen: ${grund ?: "ohne Angabe"}")

/** UseCase für alle Alarm-bezogenen Operationen. */
@Singleton
class AlarmUseCase @Inject constructor(
    private val alarmRepository: IAlarmRepository,
    private val alarmManagerService: AlarmManagerService,
    private val shiftConfigRepository: IShiftConfigRepository,
    private val shiftRecognitionEngine: ShiftRecognitionEngine,
    private val alarmSkipUseCase: IAlarmSkipUseCase,
    // ShiftChangeNotifier, MasterPausePrefs, ShiftSpanStore, SyncHorizonStore, FeedNeueinlesenStore,
    // FreieTageStore, ZeitkettenArmierer und KrankmeldungNotifier haengen an der Implementierung,
    // damit jeder syncAlarms()-Aufrufer sie erbt, ohne das Interface zu aendern.
    private val shiftChangeNotifier: ShiftChangeNotifier,
    private val masterPausePrefs: MasterPausePrefs,
    private val shiftSpanStore: ShiftSpanStore,
    private val syncHorizonStore: SyncHorizonStore,
    private val feedNeueinlesenStore: FeedNeueinlesenStore,
    private val freieTageStore: FreieTageStore,
    // Nur fuer den Rueckfall, wenn ein Aufrufer den Abruf-Horizont nicht mitliefert
    // (syncAlarms(..., abrufHorizontEnde = null)). Gelesen wird erst im Sync, nie beim Bau -
    // dieser UseCase haengt auch am Direct-Boot-Graphen (BootReceiver).
    private val kalenderVorausschauPrefs: KalenderVorausschauPrefs,
    // #142 (Review M3): Die Kalender-Krank-Menge aendert Dimmer/DND/Rufbereitschaft eines Tages,
    // ohne dass sich eine Schichtspanne aendert - der Vordergrund-Nachzug (planeNachVordergrundSync)
    // und der CalendarPreAlarmRefreshWorker zoegen dann nicht nach. Lazy, weil ZeitkettenArmierer ->
    // DimScheduleUseCase -> IAlarmUseCase einen Zyklus bildet; beim Bau des Graphen wird dadurch
    // nichts konstruiert (Direct Boot: kein WorkManager-/CE-Zugriff beim Bauen).
    private val zeitkettenArmierer: dagger.Lazy<ZeitkettenArmierer>,
    // #142: meldet neu erkannte Krank-Tage. Der Konstruktor nimmt nur den Context - Direct-Boot-sicher.
    private val krankmeldungNotifier: KrankmeldungNotifier,
    // #291: stellt und raeumt die eigenen Wecker, gerufen in syncAlarms() nach den Gates. Default
    // nur fuer die Tests, die diesen UseCase bauen; Hilt bindet den echten Abgleich (UseCaseModule).
    private val eigeneWeckerAbgleich: EigeneWeckerAbgleicher = EigeneWeckerAbgleicher.KEINER
) : IAlarmUseCase {

    companion object {
        private const val MS_PRO_TAG = 24L * 60L * 60L * 1000L

        /**
         * Der Schichtbeginn eines bestehenden Alarms - die Groesse, nach der die Kalender-Abfrage
         * filtert (timeMin/timeMax), nicht die Weckzeit. `shiftStartTime <= 0` heisst "unbekannt"
         * (wie in [scheduleSystemAlarm]); dann die Weckzeit - sie liegt VOR dem Beginn, gilt also
         * eher als "gelesen" als zu spaet.
         */
        internal fun schichtBeginnVon(alarm: AlarmInfo): Long =
            alarm.shiftStartTime.takeIf { it > 0 } ?: alarm.triggerTime

        /**
         * Umbau E5 (#175): Kennungs-Praefix der Wecker, die „Ohne Kalendereintrag“ wie <Typ> an einem
         * leeren Tag stellt. Kein Termin traegt diese Kennung (Google-Kennungen bestehen aus
         * Kleinbuchstaben und Ziffern, ohne Doppelpunkt), und sie ist NICHT leer - leer heisst
         * „manueller Wecker“. Dadurch gelten Freigabe-Gate, Skip-Anker, `keepManualAlarms` und die
         * Leerlisten-Raeumung fuer diese Wecker genau wie fuer Kalender-Wecker.
         */
        internal const val OHNE_EINTRAG_PRAEFIX = "ohne-eintrag:"

        /** Die stabile Kennung des Ohne-Eintrag-Weckers an [datum] - ueber Syncs hinweg dieselbe. */
        internal fun ohneEintragKennung(datum: LocalDate): String = OHNE_EINTRAG_PRAEFIX + datum

        /** Stellt [alarm] einen leeren Tag „wie <Typ>“ (#175)? Solche Wecker sind keine Schicht. */
        internal fun istOhneEintragWecker(alarm: AlarmInfo): Boolean =
            alarm.eventId.startsWith(OHNE_EINTRAG_PRAEFIX)

        /**
         * #175: Hat HEUTE ein schon BEENDETER Dienst stattgefunden? Der Abruf beginnt bei jetzt
         * (`timeMin = now`), ein heute beendeter Termin fehlt in der Liste - nach dem Nachtdienst
         * bis 07:00 saehe heute leer aus, und eine spaetere Weckzeit des Verweistyps klingelte
         * nach dem Dienst. Die Spannen erinnern sich daran (`ShiftSpanStore.mische` behaelt
         * beendete). Nur beendete zaehlen: alles Laufende und Kommende steht in der Liste selbst,
         * eine dort gestrichene Spanne darf heute nicht weiter belegen. Ein Ende genau um 00:00
         * deckt seinen Endtag nicht ab (wie `rohKrankTage` und `tageOhneEintrag`).
         */
        internal fun heuteDurchBeendeteSpanneBelegt(
            spans: List<ShiftSpan>,
            heute: LocalDate,
            jetzt: Long,
            zone: ZoneId
        ): Boolean = spans.any { spanne ->
            if (spanne.endTime > jetzt) return@any false
            val erster = tagVon(spanne.startTime, zone)
            val ende = Instant.ofEpochMilli(spanne.endTime).atZone(zone)
            val letzter = if (ende.toLocalTime() == LocalTime.MIDNIGHT) ende.toLocalDate().minusDays(1) else ende.toLocalDate()
            heute >= erster && heute <= maxOf(letzter, erster)
        }

        /**
         * Ist [alarm] der Wecker, den der Nutzer ueberspringen wollte?
         *
         * ZWEI KRITERIEN, UND DAS ZWEITE IST DAS TRAGENDE:
         *  (a) gleiche `AlarmInfo.id` - das bisherige Verhalten. Bleibt drin, damit ein Merker,
         *      der VOR dieser Aenderung gesetzt wurde, weiter greift, und weil ein manuell
         *      gestellter Wecker seine id aus Datum und Schicht ableitet (stabil).
         *  (b) gleicher WECKZEITPUNKT. Der Grund: `AlarmSkipUseCase.skipNextAlarm()` LOESCHT den
         *      Eintrag aus dem Repository - "immer, fuer jede Alarmart". Beim naechsten Sync gibt
         *      es also gar keinen bestehenden Alarm, den die Paarung wiedererkennen koennte; hat
         *      der abonnierte Feed inzwischen neue Kennungen vergeben, baut der Sync den Wecker
         *      mit einer NEUEN id aus der neuen Kennung neu auf. Ein reiner id-Vergleich griffe
         *      dann ins Leere - der Nutzer drueckt abends "Ueberspringen", der Feed rotiert
         *      nachts, und am freien Morgen klingelt der Wecker doch. Genau das ist am Geraet
         *      belegt (11 Wecker in einem Lauf mit neuen Kennungen). Die id ist historienabhaengig,
         *      der Weckzeitpunkt ist der stabile Anker.
         *
         * WAS NICHT GEPRUEFT WIRD, UND WARUM NICHT: die Schicht. [AlarmSkipState] traegt sie nicht
         * (nur id, Weckzeitpunkt und - bei manuellen Weckern - einen Schnappschuss), und sie hier
         * nachzureichen hiesse, das Zustandsmodell samt Persistenz zu erweitern. Das Restrisiko
         * ist ein ZWEITER kalenderbasierter Wecker auf dieselbe Millisekunde: der bliebe
         * mit-uebersprungen. Es ist eng begrenzt (genau ein Weckzeitpunkt, und der Merker laeuft
         * mit ihm zeitbasiert ab, siehe `clearExpiredSkip`) und praktisch nur bei einer Doppelung
         * im Feed erreichbar - beide Wecker meinten dann denselben Moment.
         *
         * WECKER OHNE TERMIN NEHMEN AM KRITERIUM (b) NICHT TEIL, auf BEIDEN Seiten. Sie sind von
         * der Kennungsrotation gar nicht betroffen, ihre id ist stabil. Ein von Hand auf dieselbe
         * Minute gestellter Wecker (`eventId.isEmpty()`) soll durch das Ueberspringen einer Schicht
         * nicht stumm werden - und umgekehrt eine Schicht nicht durch das Ueberspringen eines
         * eigenen oder manuellen Weckers ([AlarmSkipState.uebersprungenerOhneTermin], #309: bis
         * dahin hing das nur am Schnappschuss, den ein `eigen_`-Wecker nicht hat). Die Regel selbst
         * steht in [trifftUebersprungenenWecker], dieselbe liest die Tagesliste.
         *
         * `null` oder ein nicht gesetztes Flag heisst NICHT uebersprungen - fail-safe, im Zweifel
         * wecken. Der Lesefehler wird von den Aufrufern zu `null` degradiert (getOrNull), bewusst
         * in diese Richtung.
         */
        internal fun istUebersprungen(skipState: AlarmSkipState?, alarm: AlarmInfo): Boolean {
            if (skipState == null || !skipState.isNextAlarmSkipped) return false
            // BEIDE Seiten muessen fuer (b) kalenderbasiert sein. `uebersprungenerOhneTermin` ist
            // das Merkmal aus #309 ODER - fuer einen Alt-Skip ohne den Schluessel - der
            // Schnappschuss eines manuellen Weckers.
            return trifftUebersprungenenWecker(
                uebersprungeneId = skipState.skippedAlarmId,
                uebersprungeneWeckzeit = skipState.skippedAlarmTriggerTime,
                uebersprungenerOhneTermin = skipState.uebersprungenerOhneTermin,
                alarm = alarm
            )
        }

        /**
         * Faellt [alarm] auf einen Tag, den der Nutzer freigegeben hat?
         *
         * **Anker ist die WECKZEIT**, dieselbe Wahl wie in `FreieTageStore.tagVon` fuer die
         * Schichtspannen und in `TagFreigabeUseCase.gehoertZuTag` fuer das Abraeumen. Drei
         * Stellen, ein Anker - laufen sie auseinander, gibt es einen halb freigegebenen Tag, an
         * dem der Wecker weg ist, "Nicht stoeren" aber laeuft (oder umgekehrt).
         *
         * Eine leere Menge heisst NICHT freigegeben - fail-safe, im Zweifel wecken. Der
         * Lesefehler wird bereits im `FreieTageStore` in diese Richtung degradiert.
         */
        internal fun istTagFreigegeben(
            freieTage: Set<LocalDate>,
            alarm: AlarmInfo,
            zone: ZoneId
        ): Boolean {
            if (freieTage.isEmpty()) return false
            // MANUELLE WECKER NEHMEN NICHT TEIL (`eventId.isEmpty()`), und das ist keine Feinheit.
            // Eine Freigabe sagt "der DIENST faellt aus" - sie sagt nichts ueber einen Wecker, den
            // der Nutzer sich selbst gestellt hat (Zahnarzt, Zug, Abholung). Zwei Folgen haengen
            // daran, beide schwer: `TagFreigabeUseCase` wuerde ihn loeschen, und ein geloeschter
            // manueller Wecker kommt NIE zurueck (`syncAlarms` schont ihn nur, es rekonstruiert
            // ihn nicht - genau deshalb sichert `AlarmSkipUseCase` fuer ihn einen Schnappschuss).
            // Und dieser Backstop wuerde das Anlegen eines neuen manuellen Weckers an einem
            // freigegebenen Tag abweisen. Dieselbe Ausnahme trifft `istUebersprungen` fuer sein
            // zweites Kriterium, aus derselben Ueberlegung.
            if (alarm.eventId.isEmpty()) return false
            return Instant.ofEpochMilli(alarm.triggerTime).atZone(zone).toLocalDate() in freieTage
        }

        /** #142: Ein Krank-Termin, der laenger als ein Jahr dauert, ist ein Datenfehler. */
        private const val MAX_KRANK_TAGE_JE_TERMIN = 366L

        /**
         * #142: alle Kalendertage der Krank-Termine.
         *
         * Ende 00:00 eines ZEITGEBUNDENEN Termins zaehlt den Folgetag NICHT (Review S3) - "bis
         * Mitternacht" meint den Tag davor, sonst klaute die Krankmeldung den naechsten Dienst.
         * Ganztaegige Termine enden ohnehin um 23:59 des letzten Tages (CalendarEventConverter).
         * Gedeckelt je Termin: ein fehlerhaft endloser Termin darf den Sync nicht aufhalten.
         */
        internal fun rohKrankTage(krankTermine: List<CalendarEvent>): Set<LocalDate> {
            val tage = mutableSetOf<LocalDate>()
            for (termin in krankTermine) {
                val erster = termin.startTime.toLocalDate()
                var letzter = termin.endTime.toLocalDate()
                if (!termin.isAllDay && termin.endTime.toLocalTime() == LocalTime.MIDNIGHT) {
                    letzter = letzter.minusDays(1)
                }
                letzter = maxOf(letzter, erster)
                val deckel = erster.plusDays(MAX_KRANK_TAGE_JE_TERMIN - 1)
                if (letzter > deckel) letzter = deckel
                var tag = erster
                while (tag <= letzter) {
                    tage += tag
                    tag = tag.plusDays(1)
                }
            }
            return tage
        }

        /**
         * #142 (Review M1): Weckzeit-Anker. Der Freigabe-Anker ist ueberall die WECKZEIT
         * ([istTagFreigegeben]); eine Schicht, deren Termin an einem Krank-Tag BEGINNT, gibt deshalb
         * auch den Tag ihrer Weckzeit frei - sonst klingelte der Wecker einer Schicht um 00:30
         * (Weckzeit 23:30 am Vortag) trotz Krankmeldung. Restrisiko wie bei Hand-Freigaben
         * (Datumsgranularitaet): eine ANDERE Schicht mit Weckzeit an diesem Vortag faellt mit weg.
         *
         * ZWEI Quellen fuer den Anker, und die zweite ist der Hauptfall: TimeOffice ERSETZT die
         * Schicht durch "K" - der Schichttermin ist dann kein Treffer mehr. Ohne den BESTAND (der
         * Wecker kennt seinen Schichtbeginn) fehlte der Vortag in der Menge: Schritt 1 meldete den
         * geraeumten Wecker als "Schicht entfernt", und die Krankmeldung zaehlte ihn nicht.
         * Manuelle Wecker nehmen nicht teil (`eventId` leer), ebenso einer ohne bekannten
         * Schichtbeginn - von ihm ist nicht zu sagen, an welchem Tag sein Dienst beginnt.
         *
         * Zurueck kommen die Anker MIT ihrer Quelle ([KrankAnker]): der Store merkt sie sich
         * ([FreieTageStore.KEY_KRANK_ANKER_NAME]). Die Quelle "Bestand" verbraucht sich naemlich
         * durch genau die Loeschung, die sie ausloest - ohne Gedaechtnis fiele der Vortag beim
         * naechsten Sync wieder heraus. Anker am Krank-Tag selbst (Schicht beginnt am Tag ihrer
         * Weckzeit) sind keine: der Tag steht ohnehin in [rohTage].
         */
        internal fun weckzeitAnker(
            rohTage: Set<LocalDate>,
            schichtTreffer: List<ShiftMatch>,
            bestand: List<AlarmInfo>,
            zone: ZoneId
        ): Set<KrankAnker> =
            (
                schichtTreffer
                    .filter { it.calendarEvent.startTime.toLocalDate() in rohTage }
                    .map { KrankAnker(it.calculatedAlarmTime.toLocalDate(), it.calendarEvent.startTime.toLocalDate()) } +
                    bestand
                        .filter {
                            it.eventId.isNotEmpty() && it.shiftStartTime > 0 &&
                                tagVon(it.shiftStartTime, zone) in rohTage
                        }
                        .map { KrankAnker(tagVon(it.triggerTime, zone), tagVon(it.shiftStartTime, zone)) }
                )
                .filter { it.anker != it.quelle }
                .toSet()

        private fun tagVon(millis: Long, zone: ZoneId): LocalDate =
            Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

        /**
         * #142: die Enden der ZEITGEBUNDENEN Krank-Termine - der Store merkt sie sich, damit ein heute
         * schon beendeter Termin heute nicht als geloescht gilt (der Abruf beginnt bei jetzt).
         * Ende 00:00 braucht das nicht: der Termin ist bis zum Ende seines letzten Tages sichtbar.
         */
        internal fun zeitgebundeneEnden(krankTermine: List<CalendarEvent>): Set<LocalDateTime> =
            krankTermine
                .filter { !it.isAllDay && it.endTime.toLocalTime() != LocalTime.MIDNIGHT }
                .map { it.endTime }
                .toSet()

        /**
         * #142 (Review S1): Was ist zu melden? Nur NEU hinzugekommene Krank-Tage ab heute, an denen
         * ein Kalender-Wecker im Bestand stand oder ein Schichttreffer lag - ein Krank-Termin an
         * einem ohnehin freien Tag ist keine Nachricht wert. Ohnehin frei heisst auch: von Hand
         * freigegeben ([hand]) - dort ist kein Wecker mehr, der entfallen koennte.
         *
         * Gezaehlt werden die Wecker des BESTANDS (Spec: "Zahl der entfallenden Wecker"); liegt nur
         * ein Schichttreffer vor (Wecker noch nicht angelegt), sagt der Text "kein Wecker aus dem
         * Dienstplan". Manuelle Wecker (leere `eventId`) zaehlen nicht - sie bleiben.
         *
         * Die TAGE im Text sind die laut Kalender krankgemeldeten ([rohTage]), nicht die
         * Weckzeit-Anker: die Nachtschicht Di 00:30 entfaellt mit ihrem Wecker Mo 23:30, aber
         * krankgemeldet ist der Dienstag - "Krankmeldung erkannt: Mo – Di" behauptete einen
         * Krank-Tag, den der Kalender nicht kennt.
         *
         * @return `null` = nichts zu melden.
         */
        internal fun krankMeldungFuer(
            hinzu: Set<LocalDate>,
            heute: LocalDate,
            bestand: List<AlarmInfo>,
            schichtTreffer: List<ShiftMatch>,
            jetzt: Long,
            zone: ZoneId,
            hand: Set<LocalDate>,
            rohTage: Set<LocalDate>
        ): KrankMeldungInhalt? {
            val neu = hinzu.filter { it >= heute && it !in hand }.toSet()
            if (neu.isEmpty()) return null
            // #175: ein Ohne-Eintrag-Wecker zaehlt nicht - sein Tag war vorher leer, also ohnehin frei.
            val entfallend = bestand.filter {
                it.eventId.isNotEmpty() && !istOhneEintragWecker(it) &&
                    it.triggerTime > jetzt && tagVon(it.triggerTime, zone) in neu
            }
            val betroffeneTreffer = schichtTreffer.filter { it.calculatedAlarmTime.toLocalDate() in neu }
            if (entfallend.isEmpty() && betroffeneTreffer.isEmpty()) return null
            // Ein Anker-Tag steht fuer den Krank-Tag, an dem seine Schicht BEGINNT.
            val krankTage = (neu intersect rohTage) +
                entfallend.map { tagVon(schichtBeginnVon(it), zone) }.filter { it in rohTage } +
                betroffeneTreffer.map { it.calendarEvent.startTime.toLocalDate() }.filter { it in rohTage }
            return KrankMeldungInhalt(
                // Leer nur, wenn kein Wecker auf einen Krank-Tag zurueckfuehrt - dann die
                // freigegebenen Tage selbst, nie eine Meldung ohne Tag.
                tage = krankTage.filter { it >= heute }.ifEmpty { neu }.sorted(),
                // EIN Eintrag JE WECKER, bewusst ohne distinct(): drei Fruehdienste um 04:45 sind
                // drei entfallende Wecker, nicht "der Wecker um 04:45" (der Text zaehlt die Liste).
                weckzeiten = entfallend
                    .sortedBy { it.triggerTime }
                    .map { Instant.ofEpochMilli(it.triggerTime).atZone(zone).toLocalTime().withSecond(0).withNano(0) }
            )
        }
    }

    /** #142: Inhalt einer Krankmeldung - die Tage und die Uhrzeiten der entfallenden Wecker. */
    internal data class KrankMeldungInhalt(val tage: List<LocalDate>, val weckzeiten: List<LocalTime>)

    /**
     * #142: im Lock ermittelt, NACH dem Lock ausgefuehrt ([fuehreKrankNachlaufAus]) - die
     * Neben-Ketten lesen den Bestand und duerfen nie unter [alarmSyncMutex] laufen.
     */
    private data class KrankNachlauf(val aenderung: KrankTageAenderung, val meldung: KrankMeldungInhalt?)
    
    override val activeAlarms: Flow<List<AlarmInfo>> = 
        alarmRepository.activeAlarms
            .distinctUntilChanged { old, new -> 
                old.size == new.size && old.zip(new).all { (a, b) -> a.id == b.id && a.triggerTime == b.triggerTime }
            }
    
    /**
     * ORCHESTRATOR: Einziger Einstiegspunkt der Event→Alarm-Pipeline.
     *
     * Delta-Synchronisation statt "alles löschen + neu erstellen":
     * ✅ Erkennt gelöschte Events → löscht nur diese Alarme
     * ✅ Erkennt geänderte Events → aktualisiert nur diese Alarme
     * ✅ Erkennt neue Events → erstellt nur diese Alarme
     * ✅ Unveränderte Events → System-Alarm wird idempotent re-armed (Aufrufer schedulen nicht mehr selbst)
     *
     * Nebenläufigkeit: Ein einziger [alarmSyncMutex] serialisiert ALLE mutierenden
     * Set-Operationen (Sync, deleteAll, deleteAlarm). Ersetzt den früheren
     * check-then-act-`@Volatile`-Boolean (P1) samt "Skip → leere Liste", das der
     * Maintenance-Service als "nichts zu tun" fehldeutete.
     */
    private val alarmSyncMutex = Mutex()

    /**
     * #142: die Wanduhr der Krank-Logik (heute, "schon vorbei", Meldung). Nur fuer Tests
     * austauschbar - ein heute schon beendeter zeitgebundener Krank-Termin ist ohne sie nicht
     * end-to-end pruefbar. Bewusst kein Konstruktor-Parameter: Hilt kennt keine Kotlin-Defaults.
     */
    internal var uhr: () -> LocalDateTime = { LocalDateTime.now() }

    override suspend fun syncAlarms(
        events: List<CalendarEvent>,
        shiftConfig: ShiftConfig,
        abrufHorizontEnde: Long?
    ): Result<List<AlarmInfo>> {
      // #142 (Review M3): gesetzt INNERHALB des Locks, ausgefuehrt DANACH - die Neben-Ketten lesen
      // den Bestand und duerfen nie unter alarmSyncMutex laufen.
      var krankNachlauf: KrankNachlauf? = null
      var syncErfolgreich = false
      // #142: der Nachlauf steht im finally und laeuft NonCancellable. Der Kalender-Schluessel ist
      // zu diesem Zeitpunkt schon geschrieben; endete der Lauf hier (App verlassen, Scope weg),
      // saehe der naechste Sync keine Aenderung mehr - Dimmer, DND und Rufbereitschaft blieben bis
      // zum naechsten Tick auf dem alten Plan.
      try {
      return withContext(Dispatchers.IO) {
        // Serialisiert konkurrierende Aufrufer, statt den zweiten mit leerer Liste abzuweisen.
        alarmSyncMutex.withLock {
            // Selbstheilung fuer das "Naechsten Alarm ueberspringen"-Flag: der eigentlich
            // vorgesehene Rueckmeldepfad (AlarmReceiver -> checkAndProcessSkip) ist fuer den
            // uebersprungenen Alarm strukturell unerreichbar, da dessen System-Alarm beim
            // Ueberspringen sofort geloescht wird und darum nie feuert. syncAlarms() ist der
            // einzige Einstiegspunkt der Event-Alarm-Pipeline (Vordergrund-Sync + 6h-Wartung) und
            // damit der richtige Ort, ein laengst verstrichenes Flag automatisch zu loeschen.
            alarmSkipUseCase.clearExpiredSkip()

            SafeExecutor.safeExecute("AlarmUseCase.syncAlarms") {
                // So frueh wie moeglich gelesen: dieser Zeitpunkt wird am Ende eines
                // VOLLSTAENDIGEN Laufs als neuer Bezugspunkt festgehalten und beschreibt, bis
                // wohin das Abruf-Fenster reichte (siehe SyncHorizonStore). Je frueher, desto
                // naeher liegt er am tatsaechlichen Abruf.
                val syncStartedAt = System.currentTimeMillis()

                // Master-Pause: zentraler Backstop, NICHT nur an den (aktuell fuenf) bekannten
                // Aufrufstellen (BootReceiver, AlarmMaintenanceService, CalendarViewModel,
                // ShiftViewModel, CalendarPreAlarmRefreshWorker) einzeln gaten. syncAlarms() ist
                // laut Klassenkommentar oben der "einzige Einstiegspunkt der Event→Alarm-Pipeline" -
                // am Fairphone real reproduziert: CalendarViewModel.createAlarmsFromLoadedEvents()
                // war beim ersten Bau dieses Features nicht gegated und hat nach einem Reboot mit
                // aktiver Master-Pause beim naechsten App-Start lautlos wieder 5 Alarme angelegt.
                // Ein Gate pro Aufrufer ist fehleranfaellig (genau das ist damit passiert); dieser
                // eine Gate an der gemeinsamen Stelle faengt JEDEN aktuellen UND kuenftigen Aufrufer.
                // #142: die beiden Frueh-Ausstiege (Pause, Automatik aus) lassen den Kalender-
                // Krank-Schluessel UNANGETASTET - die Pause dominiert ohnehin, und nach dem Fortsetzen
                // schreibt der erste Sync den Stand neu.
                if (masterPausePrefs.pausedNow()) {
                    Logger.business(LogTags.ALARM, "⏸️ SYNC: Master-Pause aktiv - Alarme werden geraeumt, keine neuen erstellt")
                    // Ausdruecklicher Nutzer-Wille -> auch ein schwebender Snooze muss weg
                    // (siehe alsoCancelPendingSnoozes).
                    clearInternalAlarms(alsoCancelPendingSnoozes = true)
                    return@safeExecute emptyList()
                }

                if (!shiftConfig.autoAlarmEnabled) {
                    Logger.d(LogTags.ALARM, "Auto-alarm disabled, not creating alarms")
                    clearInternalAlarms(alsoCancelPendingSnoozes = true)
                    return@safeExecute emptyList()
                }

                // #291: die eigenen Wecker - NACH den beiden Gates, VOR jedem Kalender-Abbruch
                // (leere Liste, gesperrter Bestand, keine Schicht): sie haengen an keinem Termin.
                // Laeuft unter alarmSyncMutex; der Abgleich nimmt ihn nie selbst (siehe
                // AlarmOperationen) und wirft nie. Der Delta-Sync danach schont seine Vorkommen
                // (eventId leer).
                eigeneWeckerAbgleich.abgleichen("Sync")
                
                if (events.isEmpty()) {
                    Logger.business(LogTags.ALARM, "✅ SYNC: No calendar events found - clearing calendar alarms")
                    // Keine Events → kalenderbasierte Alarme weg, manuelle bleiben (siehe
                    // keepManualAlarms). Zurueckgegeben wird der VERBLIEBENE Bestand, nicht
                    // emptyList: der Aufrufer protokolliert die Zahl, und "0" waere hier unwahr.
                    persistShiftSpans(emptyList())
                    // #142: Dieser Zweig liegt VOR horizontEnde. Die leere Liste ist die
                    // ausdrueckliche Kalender-Abwahl (kein Aufrufer reicht eine unvollstaendige
                    // durch) - also auch jeden Kalender-Krank-Tag ab heute raeumen.
                    schreibeKalenderKrank(emptySet(), uhr().toLocalDate(), horizontTag = null, emptySet(), emptySet())
                        ?.let { krankNachlauf = KrankNachlauf(it, meldung = null) }
                    return@safeExecute clearInternalAlarms(keepManualAlarms = true)
                }
                
                Logger.business(LogTags.ALARM, "🔄 SYNC: Starting intelligent alarm synchronization for ${events.size} events")
                
                // Ein nicht lesbarer Bestand ist keine leere Liste - und `getAllAlarms()` sagt
                // einem das NICHT: es liefert immer `Result.success(_activeAlarms.value)`, im
                // Notfall eben die Leere. Der einzige ehrliche Zeuge ist `isPersistenceBlocked()`
                // (dieselbe Frage stellt `clearInternalAlarms()`, aus demselben Grund). Ein
                // `getOrThrow()` allein waere hier Theater gewesen.
                //
                // WARUM DAS SEIT DER ID-UEBERNAHME KRITISCH IST: Frueher war
                // `id = eventId.hashCode()` eine reine Funktion des Events - ein auf leerem
                // Bestand neu angelegter Alarm ueberschrieb den gespeicherten Eintrag punktgenau,
                // der Lesefehler heilte sich selbst. Jetzt ist die id historienabhaengig (sie
                // wandert vom gepaarten Vorgaenger mit). Derselbe Lesefehler erzeugt damit einen
                // ZWEITEN Eintrag mit eigener id und einen zweiten armierten Systemwecker: der
                // Wecker feuert doppelt, und der naechste Sync raeumt den Waisen mit einer sachlich
                // falschen "Schicht entfernt"-Meldung ab.
                //
                // Das ist die Hausregel "kein Fehler darf als leeres Erfolgsergebnis
                // durchrutschen" - fuer eine Wecker-App ist "leer" die gefaehrlichste Luege.
                if (alarmRepository.isPersistenceBlocked()) {
                    Logger.w(
                        LogTags.ALARM,
                        "⛔ SYNC abgebrochen: der Alarm-Bestand ist in diesem Prozess nicht lesbar. " +
                            "Auf der erfundenen Leere weiterzurechnen wuerde jede Schicht neu anlegen " +
                            "und - seit die id vom gepaarten Vorgaenger mitwandert - einen ZWEITEN " +
                            "armierten Wecker pro Schicht erzeugen."
                    )
                    throw IllegalStateException(
                        "Alarm-Bestand nicht lesbar - Sync abgebrochen, bestehende Wecker bleiben unangetastet"
                    )
                }
                val existingAlarms = alarmRepository.getAllAlarms().getOrThrow()
                // Feature B: die allererste Befuellung (z.B. nach Neuinstallation/komplettem
                // Zuruecksetzen) soll nicht fuer jeden neuen Alarm eine "Neue Schicht erkannt"-Flut
                // ausloesen - siehe notifyCreated-Aufruf unten.
                // #291: die eigenen Vorkommen zaehlen NICHT mit - der Abgleich oben stellt sie vor
                // diesem Read, und ein Bestand aus nur ihnen ist fuer den Kalender ein erster Lauf
                // (auch fuer ersterKrankLauf). Manuelle Wecker zaehlen weiter wie bisher.
                val isFirstSync = existingAlarms.none { !it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }

                // Bis wohin reichte das Abruf-Fenster beim LETZTEN vollstaendigen Sync? Alles, was
                // dahinter beginnt, ist erst jetzt ueberhaupt sichtbar geworden - der wandernde
                // Abruf-Horizont (oder eine vergroesserte Vorausschau), keine Dienstplan-Aenderung.
                // Der Alarm dafuer wird trotzdem ganz
                // normal angelegt und gestellt; NUR die Meldung unterbleibt.
                //
                // getOrNull() fasst hier zwei Faelle zusammen, und das ist Absicht: "es gab noch
                // keinen Sync" und "der Merker ist nicht lesbar" fuehren beide zu null und damit zu
                // MELDEN (istHorizontEintritt gibt fuer null false zurueck). Eine ueberfluessige
                // Meldung ist laestig, eine verschwiegene echte Aenderung kostet Vertrauen - die
                // Richtung ist bewusst so gewaehlt und im SyncHorizonStore begruendet. Den
                // Unterschied haelt der Store selbst im Log fest.
                val horizontGelesen = syncHorizonStore.letzterVollstaendigerSync()
                val letzterVollstaendigerSync = horizontGelesen.getOrNull()
                // #142: "allererster Lauf" fuer die Krankmeldung - leerer Bestand ALLEIN reicht
                // nicht: eine lange Krankschreibung leert ihn auch, und dann verschluckte die
                // Heuristik jede weitere Krankmeldung samt Vormerkung. Erst wenn auch noch nie ein
                // vollstaendiger Sync lief, ist es eine Neuinstallation. Ein LESEFEHLER des Merkers
                // zaehlt als "nicht erster" - lieber eine Meldung zu viel (wie beim Horizont).
                val ersterKrankLauf = isFirstSync && horizontGelesen.isSuccess && letzterVollstaendigerSync == null

                // Bis wohin hat die uebergebene Liste den Kalender UEBERHAUPT gelesen (#51)? Ein
                // Wecker dahinter ist "nicht gelesen", nicht "Termin geloescht" - siehe
                // SyncHorizonStore.istJenseitsDesAbrufs. Der Horizont reist mit der Liste; fehlt er
                // (alter oder kuenftiger Aufrufer ohne ihn), gilt Sync-Beginn + aktuelle
                // Einstellung - dieselbe Rechnung, die das Repository beim Abruf anstellt. Erst
                // HIER gelesen: die Frueh-Ausstiege oben brauchen ihn nicht, und die leere Liste
                // (ausdrueckliche Kalender-Abwahl) raeumt bewusst ALLES.
                val horizontEnde = abrufHorizontEnde
                    ?: (syncStartedAt + kalenderVorausschauPrefs.tageNow() * MS_PRO_TAG)

                // #142: EIN Erkennungslauf, EIN Stand fuer Schicht- und Krank-Treffer. Zwei getrennte
                // Aufrufe koennten eine Cache-Invalidierung dazwischen sehen - dann
                // stuende ein Termin in beiden Listen oder in keiner.
                val erkennung = shiftRecognitionEngine.erkenne(events)
                val shiftMatches = erkennung.schichten

                // #142: Krank-Tage aus dem Kalender schreiben - VOR dem Zweig "keine
                // Schichttreffer" (ein Kalender mit NUR Krank-Terminen muss die Tage trotzdem
                // freigeben) und vor den Spannen und dem Gate.
                val zone = ZoneId.systemDefault()
                val jetztKrank = uhr()
                val heute = jetztKrank.toLocalDate()
                val rohTage = rohKrankTage(erkennung.krankTermine)
                // Anker auch ueber den Bestand: ersetzt TimeOffice die Nachtschicht durch "K",
                // kennt nur noch der gestellte Wecker seinen Schichtbeginn. Der Store merkt sich
                // die Anker - der naechste Lauf sieht den hier geloeschten Wecker nicht mehr.
                val anker = weckzeitAnker(rohTage, shiftMatches, existingAlarms, zone)
                val krankTage = rohTage + anker.map { it.anker }
                // Der Tag, der horizontEnde enthaelt, gilt als NICHT gelesen (Review S2, analog
                // SyncHorizonStore.istJenseitsDesAbrufs) - Tage ab dort bleiben, wie sie waren.
                val horizontTag = Instant.ofEpochMilli(horizontEnde).atZone(zone).toLocalDate()
                // NonCancellable vom Schreiben bis zum Vormerken der Meldung: endete der Lauf
                // dazwischen, stuende der Tag im Schluessel, und keine Meldung kaeme je (der Diff
                // kommt nur einmal vorbei).
                val freigaben = withContext(NonCancellable) {
                    val aenderung = schreibeKalenderKrank(
                        krankTage, heute, horizontTag, zeitgebundeneEnden(erkennung.krankTermine), anker
                    )
                    // #142: ab hier gilt "frei = Hand + Kalender(neu)" fuer den Rest des Laufs - EIN
                    // Lesevorgang NACH dem Schreiben. Derselbe Store, den der Backstop in
                    // scheduleSystemAlarm liest: scheiterte das Schreiben, sehen beide den ALTEN
                    // Stand und bleiben sich einig (sonst wiese der Backstop ab, was das Gate
                    // durchlaesst).
                    val gelesen = freieTageStore.freigabeQuellenNow()
                    if (aenderung != null) {
                        // Der allererste Sync meldet nicht - wie notifyCreated, sonst flutet eine
                        // Neuinstallation mit laengst bekannten Krankmeldungen. Die noch offenen
                        // Tage eines frueheren, gescheiterten oder abgebrochenen Laufs laufen mit
                        // durch - steht ihr Wecker noch im Bestand, nennt die Meldung ihn.
                        val meldung = if (ersterKrankLauf) {
                            null
                        } else {
                            krankMeldungFuer(
                                aenderung.hinzu + freieTageStore.offeneKrankMeldungNow(heute),
                                heute, existingAlarms, shiftMatches,
                                jetztKrank.atZone(zone).toInstant().toEpochMilli(), zone,
                                hand = gelesen.hand,
                                rohTage = rohTage
                            )
                        }
                        meldung?.let { merkeKrankMeldungVor(it.tage) }
                        krankNachlauf = KrankNachlauf(aenderung, meldung)
                    }
                    gelesen
                }

                // Umbau E5 (#175): leere Tage, an denen „Ohne Kalendereintrag“ wie <Typ> weckt. VOR
                // dem Zweig ohne Schichttreffer - ein Kalender mit nur ignorierten oder noch nicht
                // eingeordneten Terminen hat trotzdem leere Tage. Die leere Liste kommt hier nicht
                // an (Zweig oben), und vollstaendig ist die Liste, weil jeder Aufrufer das fuer die
                // Loeschregel ohnehin pruefen muss (`CalendarFetchOutcome.isComplete`).
                val ohneEintragTage = bestimmeOhneEintragTage(
                    events, erkennung.ignorierteTermine, shiftConfig, freigaben.alle, jetztKrank, horizontEnde, zone
                )

                if (shiftMatches.isEmpty() && ohneEintragTage.isEmpty()) {
                    Logger.business(LogTags.ALARM, "✅ SYNC: No matching shifts found - clearing calendar alarms")
                    persistShiftSpans(emptyList())
                    // Auch dieser datengetriebene Raeumzweig schont, was hinter dem Abruf liegt:
                    // nach einer verkleinerten Vorausschau sind ein paar schichtfreie Tage im
                    // kleinen Fenster sonst genug, um alle Wecker dahinter lautlos zu loeschen.
                    return@safeExecute clearInternalAlarms(
                        keepManualAlarms = true,
                        behalteAbHorizont = horizontEnde
                    )
                }

                // Schichtspannen VOR dem Vergangenheits-Filter unten schreiben - genau die
                // Schichten, die der Alarm-Bestand nach dem Klingeln nicht mehr hergibt, sind hier
                // noch vollstaendig da. Siehe ShiftSpanStore fuer das Warum.
                persistShiftSpans(
                    shiftMatches.map { match ->
                        ShiftSpan(
                            shiftName = match.shiftDefinition.name,
                            startTime = match.calendarEvent.startTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                            endTime = match.calendarEvent.endTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                            alarmTriggerTime = match.calculatedAlarmTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        )
                    }
                )

                // Build checksum map for events
                val eventChecksumMap = events.associate { event ->
                    event.id to calculateEventChecksum(event)
                }
                
                // Kandidaten der aktuellen Kalenderlesung - pro erkannter Schicht einer.
                // ABSICHTLICH AUCH DIE ABGELAUFENEN (neuerAlarm = null): sie werden fuer die
                // Paarung unten gebraucht. Sonst gilt ein Termin, dessen Weckzeit heute frueh
                // verstrichen ist, als "entfernt", sobald der Feed ihm eine neue Kennung gegeben
                // hat - und der Nutzer bekaeme eine "Schicht entfernt"-Meldung fuer den Dienst,
                // den er gerade antritt.
                val kandidaten = mutableListOf<SyncKandidat>()
                val now = LocalDateTime.now()
                // Umbau E3 (#172): Ruf-Termine, an deren Tag ein Dienst steht (der nachgetragene
                // Einsatz). EINMAL ueber alle Treffer gerechnet - die Frage betrifft zwei Termine.
                val rufUebernommen = uebernommeneRufTermine(shiftMatches)

                for (shiftMatch in shiftMatches) {
                    try {
                        val eventId = shiftMatch.calendarEvent.id
                        val triggerTime = shiftMatch.calculatedAlarmTime
                            .atZone(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli()

                        // Umbau E2 „Wecker aus“ am Typ (#168): erkannt (die Spanne oben ist
                        // geschrieben), aber kein Wecker. Gefuehrt wie ein abgelaufener Kandidat:
                        // ueber die Paarung raeumt Schritt 1 einen schon gestellten Wecker ab, erst
                        // Cancel, dann Delete, und meldet KEINE entfernte Schicht - der Termin steht
                        // ja noch im Kalender. Vor der Vergangenheits-Pruefung, damit das Log den
                        // Grund nennt. Manuelle Wecker nehmen an der Paarung nie teil, sie bleiben.
                        if (!shiftMatch.shiftDefinition.weckerAn) {
                            Logger.d(LogTags.ALARM, "🔕 SYNC: Wecker am Typ aus, kein Wecker fuer ${shiftMatch.shiftDefinition.name}")
                            kandidaten += SyncKandidat(
                                eventId = eventId,
                                triggerTime = triggerTime,
                                shiftId = shiftMatch.shiftDefinition.id,
                                neuerAlarm = null,
                                ohneWecker = OhneWecker.WECKER_AUS
                            )
                            continue
                        }

                        // Umbau E3 (#172): ein Dienst am selben Tag uebernimmt die Rufbereitschaft.
                        // Derselbe Weg wie „Wecker aus“: Kandidat ohne Alarm, ein gestellter
                        // Ruf-Wecker geht ueber die Paarung (Cancel vor Delete) OHNE „Schicht
                        // entfernt“. Die Spanne oben bleibt - Ruf-Abfrage und DND-Ende lesen sie.
                        // Faellt der Einsatz weg, fehlt der Termin in der Menge, und der naechste
                        // Lauf stellt den Ruf-Wecker wieder.
                        if (eventId in rufUebernommen) {
                            Logger.d(LogTags.ALARM, "📟 SYNC: Dienst am selben Tag uebernimmt, kein Wecker fuer ${shiftMatch.shiftDefinition.name}")
                            kandidaten += SyncKandidat(
                                eventId = eventId,
                                triggerTime = triggerTime,
                                shiftId = shiftMatch.shiftDefinition.id,
                                neuerAlarm = null,
                                ohneWecker = OhneWecker.RUF_UEBERNOMMEN
                            )
                            continue
                        }

                        if (shiftMatch.calculatedAlarmTime.isBefore(now)) {
                            Logger.w(LogTags.ALARM, "⏰ SYNC: Skipping alarm in the past: ${shiftMatch.shiftDefinition.name}")
                            kandidaten += SyncKandidat(
                                eventId = eventId,
                                triggerTime = triggerTime,
                                shiftId = shiftMatch.shiftDefinition.id,
                                neuerAlarm = null,
                                ohneWecker = OhneWecker.VERSTRICHEN
                            )
                            continue
                        }

                        val checksum = eventChecksumMap[eventId] ?: ""
                        kandidaten += SyncKandidat(
                            eventId = eventId,
                            triggerTime = triggerTime,
                            shiftId = shiftMatch.shiftDefinition.id,
                            neuerAlarm = createAlarmFromShiftMatch(shiftMatch, eventId, checksum)
                        )
                    } catch (e: Exception) {
                        Logger.e(LogTags.ALARM, "❌ SYNC: Error processing shift: ${shiftMatch.shiftDefinition.name}", e)
                    }
                }

                // Umbau E5 (#175): je leerem Tag ein Kandidat mit der stabilen Kennung des Datums.
                // Alles daran ist aus Datum und Verweistyp bestimmt - sonst wuerde aus „unveraendert,
                // re-armen“ bei jedem Lauf ein Abbrechen und Neustellen. Kein Schichtbeginn (0):
                // es gibt keinen Termin, also auch keinen Dienst, der beginnt. Der Name ist der des
                // Verweistyps, damit die Stille-Pruefung im AlarmReceiver ihn findet.
                for (tag in ohneEintragTage) {
                    val kennung = ohneEintragKennung(tag.datum)
                    val triggerTime = tag.weckzeit.atZone(zone).toInstant().toEpochMilli()
                    kandidaten += SyncKandidat(
                        eventId = kennung,
                        triggerTime = triggerTime,
                        shiftId = tag.typ.id,
                        neuerAlarm = AlarmInfo(
                            id = kennung.hashCode(),
                            shiftId = tag.typ.id,
                            shiftName = tag.typ.name,
                            triggerTime = triggerTime,
                            formattedTime = formatAlarmTime(triggerTime),
                            eventId = kennung,
                            eventChecksum = "",
                            isSilent = tag.typ.isSilent
                        )
                    )
                }

                // Zwei Treffer auf dieselbe Event-ID lassen sich nicht getrennt behandeln - wie
                // bisher (`newAlarmsMap[eventId] = alarmInfo`) gewinnt der letzte.
                val eindeutigeKandidaten = kandidaten.associateBy { it.eventId }.values.toList()

                // ERST PAAREN, DANN ENTSCHEIDEN. Die Paarung MUSS vor dem Loeschzweig stehen:
                // sonst loescht Schritt 1 genau die Wecker, die Schritt 2 wiedererkennen wuerde.
                // Siehe [paareBestehendeAlarme] fuer das Warum und die Reihenfolge.
                val paarung = paareBestehendeAlarme(existingAlarms, eindeutigeKandidaten)
                val kandidatJeEventId = eindeutigeKandidaten.associateBy { it.eventId }
                val kandidatJeAlarmId: Map<Int, SyncKandidat> = paarung.entries.associate { (eventId, alarm) ->
                    alarm.id to kandidatJeEventId.getValue(eventId)
                }

                // Step 1: Alarme loeschen, fuer die es keinen Kandidaten mehr gibt
                var deletedCount = 0
                // Zaehlt ab hier - auch ein in Schritt 1 nicht abgebrochener Wecker macht den
                // Sync unvollstaendig (und den Bezugspunkt unten nicht fortschreibbar).
                var skippedCount = 0
                // Wecker HINTER dem Abruf-Horizont: unberuehrt behalten und unten in den
                // zurueckgegebenen Bestand aufgenommen - sie stehen ja weiter im Repository.
                val jenseitsDesAbrufs = mutableListOf<AlarmInfo>()
                for (existingAlarm in existingAlarms) {
                    // Manuelle Alarme (leere eventId) bleiben unberuehrt - sie sind die einzigen,
                    // die sich nicht aus dem Kalender rekonstruieren lassen.
                    if (existingAlarm.eventId.isEmpty()) continue

                    val kandidat = kandidatJeAlarmId[existingAlarm.id]
                    if (kandidat?.neuerAlarm != null) {
                        // Gepaart UND weiterhin in der Zukunft: dieser Alarm wird in Schritt 2
                        // weiterverwendet - ggf. nur mit neuer Kalender-Kennung. Nichts loeschen,
                        // nichts cancellen, nichts melden.
                        continue
                    }

                    // NICHT GELESEN IST NICHT GELOESCHT (#51). Ohne Kandidat UND hinter dem
                    // Abruf-Horizont: die Liste konnte diesen Termin gar nicht enthalten. Das
                    // passiert, sobald der Nutzer die Vorausschau verkleinert (28 -> 7 Tage) -
                    // `isComplete` ist dann wahr, die Liste aber nur fuer 7 Tage. Ohne diese
                    // Sperre wurden alle Wecker der Tage 8..28 als "Schicht entfernt" geloescht
                    // und gemeldet. Behalten, nicht melden, nicht abbrechen: rueckt der Tag ins
                    // Fenster, entscheidet der Sync dort wie gewohnt.
                    if (kandidat == null &&
                        SyncHorizonStore.istJenseitsDesAbrufs(schichtBeginnVon(existingAlarm), horizontEnde)
                    ) {
                        Logger.d(
                            LogTags.ALARM,
                            "🔭 SYNC: ${existingAlarm.shiftName} liegt hinter dem Abruf-Horizont - Wecker bleibt (nicht gelesen != geloescht)"
                        )
                        jenseitsDesAbrufs += existingAlarm
                        continue
                    }

                    // DREI verschiedene Gruende, hier zu landen - und nur EINER davon ist eine
                    // entfernte Schicht:
                    //  1. Der Termin ist wirklich aus dem Kalender verschwunden (keine Paarung).
                    //  2. Der Termin laeuft weiter, nur die WECKZEIT ist verstrichen (der Wecker
                    //     hat heute frueh geklingelt) - erkennbar daran, dass die Paarung einen
                    //     Kandidaten OHNE neuen Alarm gefunden hat.
                    //  3. Der Termin steht weiter im Kalender, aber sein Typ hat den Wecker aus
                    //     (#168) - ebenfalls ein Kandidat ohne neuen Alarm.
                    //  4. Eine Rufbereitschaft, an deren Tag ein Dienst steht (#172) - auch das ein
                    //     Kandidat ohne neuen Alarm; den Tag weckt der Dienst.
                    // In 2. bis 4. wird der Alarm trotzdem geraeumt - er gehoert nicht (mehr) in
                    // den Bestand -, aber der Termin ist nicht verschwunden, also gibt es dafuer
                    // keine „Schicht entfernt“-Meldung. Die Schichtspanne bleibt davon unberuehrt
                    // erhalten, damit Dimmer und "Nicht stoeren" die Schicht weiter kennen.
                    val terminBesteht = kandidat != null
                    // #175: ein Ohne-Eintrag-Wecker ohne Kandidat - der Tag hat jetzt einen Eintrag,
                    // ist freigegeben, oder der Verweis ist weg. Keine Schicht, also keine Meldung.
                    val ohneEintrag = istOhneEintragWecker(existingAlarm)
                    if (ohneEintrag) {
                        Logger.business(LogTags.ALARM, "📭 SYNC: Tag ist nicht mehr ohne Kalendereintrag, Wecker geht: ${existingAlarm.shiftName} (eventId: ${existingAlarm.eventId})")
                    } else when (kandidat?.ohneWecker) {
                        OhneWecker.WECKER_AUS ->
                            Logger.business(LogTags.ALARM, "🔕 SYNC: Wecker am Typ ausgeschaltet, Termin bleibt: ${existingAlarm.shiftName} (eventId: ${existingAlarm.eventId})")
                        OhneWecker.RUF_UEBERNOMMEN ->
                            Logger.business(LogTags.ALARM, "📟 SYNC: Dienst am selben Tag uebernimmt die Rufbereitschaft, Ruf-Wecker geht: ${existingAlarm.shiftName} (eventId: ${existingAlarm.eventId})")
                        OhneWecker.VERSTRICHEN, null ->
                            if (terminBesteht) {
                                Logger.business(LogTags.ALARM, "⌛ SYNC: Weckzeit verstrichen, Termin laeuft weiter: ${existingAlarm.shiftName} (eventId: ${existingAlarm.eventId})")
                            } else {
                                Logger.business(LogTags.ALARM, "🗑️ SYNC: Deleting alarm for deleted event: ${existingAlarm.shiftName} (eventId: ${existingAlarm.eventId})")
                            }
                    }
                    // ERST cancellen, DANN loeschen - sonst bleibt ein unabbrechbarer Waise
                    // (Skill cfalarm-wecker-und-boot, reference/wecker-boot-und-wartung.md).
                    // Lehnt der AlarmManager den Abbruch ab, bleibt der Eintrag - aus demselben
                    // Grund (G5-05); der naechste Sync versucht es erneut.
                    val abbruch = alarmManagerService.cancelSystemAlarm(existingAlarm.id)
                    if (abbruch.fehlgeschlagen) {
                        skippedCount++
                        Logger.e(
                            LogTags.ALARM,
                            "❌ SYNC: Wecker ${existingAlarm.id} (${existingAlarm.shiftName}) liess sich nicht " +
                                "abbrechen - Eintrag bleibt, naechster Sync versucht es erneut: ${abbruch.alarmStatusMessage}"
                        )
                        continue
                    }
                    alarmRepository.deleteAlarm(existingAlarm.id).getOrThrow()
                    deletedCount++
                    // Feature B: eigenes try/catch - eine fehlgeschlagene Notification darf die
                    // eigentlich kritische Alarm-Loeschung nie mit rueckgaengig machen.
                    // #142 (Review S1): TimeOffice ersetzt bei Krankheit die Schicht durch "K" - der
                    // Schichttermin verschwindet. Das ist eine Krankmeldung (eigene Meldung ueber
                    // KrankmeldungNotifier), keine entfernte Schicht. Gefragt wird die KALENDER-Menge,
                    // nicht die Vereinigung: eine Hand-Freigabe aendert den Dienstplan nicht, ein dann
                    // verschwundener Termin ist weiterhin eine echte Aenderung.
                    val krankTag = !terminBesteht && istKalenderKrankTag(existingAlarm, freigaben.kalender, zone)
                    if (krankTag) {
                        Logger.business(LogTags.ALARM, "🤒 SYNC: Wecker an Krank-Tag entfernt - keine Meldung 'Schicht entfernt'")
                    }
                    if (!terminBesteht && !krankTag && !ohneEintrag) {
                        try {
                            shiftChangeNotifier.notifyDeleted(existingAlarm)
                        } catch (e: Exception) {
                            Logger.w(LogTags.ALARM, "Schicht-Aenderungs-Notification (Delete) fehlgeschlagen", e)
                        }
                    }
                }

                // Step 2: Update changed alarms & create new ones
                var updatedCount = 0
                var createdCount = 0
                // Wecker, die eine neue Kalender-Kennung bekommen haben (Paarung ueber
                // Weckzeit+Schicht) - unabhaengig davon, ob daneben noch etwas Echtes anders war.
                // Muss sichtbar bleiben - siehe die WARN-Zeile unten.
                var neueKennungCount = 0
                // Siehe die Erhoehungsstelle: zaehlt NUR die wirklich folgenlosen Uebernahmen.
                var stilleUebernahmeCount = 0
                val resultAlarms = mutableListOf<AlarmInfo>()

                // "Naechsten Alarm ueberspringen": EINMAL pro Sync lesen. Fail-safe wie der
                // Silent-/Skip-Check im AlarmReceiver - schlaegt der Lesevorgang fehl (getOrNull =
                // null), gilt NICHTS als uebersprungen und der Alarm wird ganz normal gestellt.
                // Im Zweifel wecken.
                val skipState = alarmSkipUseCase.getSkipStatus().getOrNull()

                // "Tag freigeben": ebenfalls EINMAL pro Sync gelesen (oben, nach dem Schreiben der
                // Krank-Tage). Der Store degradiert einen Lesefehler bereits auf die leere Menge
                // ("kein Tag freigegeben") - dieselbe fail-safe Richtung wie beim Ueberspringen: im
                // Zweifel wecken. #142: die VEREINIGUNG beider Quellen - dieselbe Wahrheit wie der
                // Backstop in scheduleSystemAlarm (freieTageNow()). Gate und Backstop muessen sich
                // einig sein.
                val freieTage = freigaben.alle
                var freigegebenCount = 0

                for (kandidat in eindeutigeKandidaten) {
                  // Abgelaufene Kandidaten hat Schritt 1 bereits abschliessend behandelt.
                  val frischerAlarm = kandidat.neuerAlarm ?: continue
                  val eventId = kandidat.eventId
                  // Pro Event ein eigenes try/catch: ein einzelner abgelehnter Alarm (z.B.
                  // AlarmRepository.saveAlarm lehnt eine inzwischen verstrichene Weckzeit ab, weil
                  // `now` einmal oben gelesen wurde und die DataStore-Schreibvorgaenge der vorherigen
                  // Events Zeit gekostet haben) hat sonst den GESAMTEN Delta-Sync abgebrochen: der
                  // schon geloeschte Alarm blieb geloescht und alle noch nicht abgearbeiteten
                  // Eintraege der (unsortierten) Map wurden weder erstellt noch re-armed.
                  try {
                    val existingAlarm = paarung[eventId]

                    // DIE `AlarmInfo.id` DES BESTEHENDEN ALARMS WIRD BEIBEHALTEN.
                    //
                    // `createAlarmFromShiftMatch` leitet die id aus `calendarEvent.id.hashCode()`
                    // ab. Der Dienstplan kommt aber aus einem ABONNIERTEN Kalender (TimeOffice-ICS):
                    // Google liest den Feed alle paar Tage neu ein und vergibt dabei ALLEN Terminen
                    // neue Event-IDs, ohne dass sich an Schicht oder Weckzeit irgendetwas aendert
                    // (am Fairphone belegt: 11 Alarme geloescht und 11 neu angelegt in EINEM Lauf,
                    // Schnittmenge der Event-IDs vorher/nachher = null).
                    //
                    // An der id haengen der Request-Code des System-Alarms, der Direct-Boot-Spiegel,
                    // die Notification-ID und der Skip-Merker. Eine neue id waere also genau die
                    // Unruhe, die hier abgestellt werden soll: alle Systemwecker abbrechen und neu
                    // stellen (stirbt der kurzlebige Wartungs-Service mitten in der Sequenz, fehlen
                    // Wecker), und ein uebersprungener Wecker verliert seinen Bezug.
                    //
                    // Gilt auch fuer die Paarung ueber die Event-ID: der bestehende Alarm kann aus
                    // einem frueheren Kennungswechsel eine id tragen, die NICHT dem Hash seiner
                    // jetzigen eventId entspricht. Wuerde hier der Hash gewinnen, finge die
                    // ID-Wanderung beim naechsten Lauf von vorne an.
                    val newAlarm = if (existingAlarm != null) {
                        frischerAlarm.copy(id = existingAlarm.id)
                    } else {
                        frischerAlarm
                    }
                    // Nur die Kennung hat gewechselt - Weckzeit und Schicht sind laut Paarung
                    // gleich (siehe [paareBestehendeAlarme]).
                    val nurNeueKennung = existingAlarm != null && existingAlarm.eventId != newAlarm.eventId

                    // SKIP-IMMEDIATE-UX: Der uebersprungene Alarm darf hier NICHT wieder auftauchen.
                    // AlarmSkipUseCase.skipNextAlarm() cancelt den System-Alarm sofort und loescht den
                    // Alarm aus dem Repository - fuer den naechsten Sync sah dessen Kalender-Event
                    // damit wie ein NEUES Event aus: System-Alarm wieder scharf UND eine falsche
                    // "Neue Schicht erkannt"-Notification, obwohl der Nutzer den Wecker gerade
                    // abgeschaltet hatte. Das Flag laeuft weiterhin ZEITBASIERT ab
                    // (clearExpiredSkip oben), nicht ueber diesen Zweig.
                    //
                    // DIE ERKENNUNG DARF NICHT AN DER id ALLEIN HAENGEN - siehe [istUebersprungen].
                    // Weil skipNextAlarm() den Eintrag LOESCHT, gibt es beim naechsten Sync gar
                    // keinen bestehenden Alarm zum Paaren; nach einem Kennungswechsel traegt der
                    // neu gebaute Alarm also eine neue id, und ein reiner id-Vergleich griffe ins
                    // Leere. Der Weckzeitpunkt ist der stabile Anker.
                    if (istUebersprungen(skipState, newAlarm)) {
                        Logger.business(
                            LogTags.ALARM,
                            "⏭️ SYNC: Uebersprungener Alarm wird nicht neu gestellt: ${newAlarm.shiftName} " +
                                "(id=${newAlarm.id}, Weckzeit=${newAlarm.formattedTime})"
                        )
                        continue
                    }

                    // TAG FREIGEGEBEN: der Dienst faellt an diesem Kalendertag aus, also entsteht
                    // hier kein Wecker - und ein bereits bestehender muss WEG.
                    //
                    // Unterschied zum Skip-Zweig darueber, und er ist der Grund fuer die vier
                    // Zeilen mehr: beim Ueberspringen hat `skipNextAlarm()` den Eintrag schon
                    // geloescht, hier kann er noch stehen (die Freigabe kann fuer einen Tag
                    // gesetzt worden sein, dessen Wecker erst spaeter aus dem Kalender entsteht,
                    // oder das Loeschen in `TagFreigabeUseCase` ist einem Sync in die Quere
                    // gekommen). Ein liegengebliebener Eintrag ist nicht harmlos: der
                    // Direct-Boot-Spiegel armiert jeden Zukunfts-Eintrag nach einem Neustart
                    // ungefiltert wieder, und die Hue-Tagesplanung liest den Bestand ebenfalls
                    // ohne Filter - der freigegebene Morgen bekaeme Wecker UND Licht.
                    //
                    // ERST cancellen, DANN loeschen - wie an jeder anderen Loeschstelle.
                    // KEINE "Schicht entfernt"-Meldung: der Dienstplan hat sich nicht geaendert,
                    // der Nutzer hat den Tag selbst freigegeben. Eine Meldung waere hier dieselbe
                    // Fehlklasse wie die verstrichene Weckzeit in Schritt 1.
                    if (istTagFreigegeben(freieTage, newAlarm, zone)) {
                        if (existingAlarm != null) {
                            brichAbOderWirf(existingAlarm.id)
                            alarmRepository.deleteAlarm(existingAlarm.id).getOrThrow()
                        }
                        freigegebenCount++
                        Logger.business(
                            LogTags.ALARM,
                            "🏖️ SYNC: Tag freigegeben - kein Wecker: ${newAlarm.shiftName} " +
                                "(Weckzeit=${newAlarm.formattedTime})"
                        )
                        continue
                    }

                    if (existingAlarm != null) {
                        // VERGLEICHSBASIS FUER "hat sich etwas geaendert?".
                        //
                        // Die stille Uebernahme deckt GENAU zwei Felder ab, und zwar als
                        // ausdrueckliche Positivliste, nicht als "alles ausser dem, was ich hier
                        // aufzaehle": die Kalender-Kennung selbst und die daraus mitgezogene
                        // Pruefsumme. Ein kuenftig ergaenztes AlarmInfo-Feld faellt damit NICHT
                        // automatisch unter die Stille - es bleibt im Vergleich und schlaegt als
                        // Aenderung durch, bis jemand bewusst entscheidet, es hier aufzunehmen.
                        //
                        // eventChecksum gehoert dazu, weil sie aus Titel und Zeiten des Termins
                        // gerechnet wird: alles daran, was den Wecker betrifft, steht ohnehin
                        // einzeln im AlarmInfo (shiftName, triggerTime, shiftStartTime,
                        // shiftEndTime). Weicht NUR die Pruefsumme ab, hat sich am Wecker nichts
                        // geaendert - dafuer saemtliche Systemwecker abzubrechen und neu zu
                        // stellen waere genau die Unruhe, gegen die die Paarung gebaut ist.
                        //
                        // ALLES UEBRIGE WIRD WEITER VERGLICHEN. Frueher stand `nurNeueKennung` als
                        // erster Zweig VOR diesem Vergleich und verschluckte damit jede weitere
                        // Abweichung - faellt eine Umbenennung mit einem Feed-Neueinlesen zusammen,
                        // verschwand sie lautlos und wurde auch spaeter nie gemeldet, obwohl der
                        // ShiftChangeNotifier eine Namensaenderung ausdruecklich als meldepflichtig
                        // fuehrt. Was meldepflichtig ist, entscheidet weiterhin der Notifier.
                        val vergleichsbasis = if (nurNeueKennung) {
                            existingAlarm.copy(
                                eventId = newAlarm.eventId,
                                eventChecksum = newAlarm.eventChecksum
                            )
                        } else {
                            existingAlarm
                        }

                        if (vergleichsbasis == newAlarm && nurNeueKennung) {
                            // STILL UEBERNEHMEN: kein Loeschen, kein Neuanlegen, kein cancel+neu,
                            // keine Meldung. Fuer den Nutzer hat sich nichts geaendert - derselbe
                            // Dienst zur selben Weckzeit, der Kalender hat ihm nur eine neue
                            // Kennung gegeben.
                            //
                            // saveAlarm() ueberschreibt den Datensatz mit derselben id an Ort und
                            // Stelle (AlarmRepository.saveAlarm: indexOfFirst { it.id == ... }),
                            // deshalb braucht es hier KEIN deleteAlarm() davor - und genau deshalb
                            // auch kein cancelSystemAlarm().
                            //
                            // Das scheduleSystemAlarm() darunter ist das IDEMPOTENTE Re-Armen aus
                            // dem Unveraendert-Zweig (gleicher Request-Code, gleiche Weckzeit,
                            // FLAG_UPDATE_CURRENT) - es ersetzt die Extras des bestehenden
                            // PendingIntents, statt den Wecker abzubrechen und neu zu stellen.
                            Logger.d(
                                LogTags.ALARM,
                                "🔀 SYNC: Neue Kalender-Kennung fuer ${newAlarm.shiftName} " +
                                    "(id=${newAlarm.id}, ${existingAlarm.eventId} -> ${newAlarm.eventId}) - " +
                                    "Weckzeit und Schicht unveraendert"
                            )
                            alarmRepository.saveAlarm(newAlarm).getOrThrow()
                            scheduleSystemAlarm(newAlarm).getOrThrow()
                            resultAlarms.add(newAlarm)
                            neueKennungCount++
                            // ZWEITER Zaehler, und er zaehlt WENIGER: nur die Faelle, in denen sich
                            // ausser der Kalender-Kennung wirklich NICHTS geaendert hat. Genau die
                            // - und nur die - darf die Statuszeile im Status-Tab mit dem Satz
                            // "Am Dienstplan hat sich dadurch nichts geaendert" zusammenfassen.
                            // `neueKennungCount` taugt dafuer nicht: er zaehlt weiter unten auch
                            // den Fall "Kennungswechsel UND echte Aenderung zugleich" mit, und die
                            // Zeile wuerde dann einer "Schicht geaendert"-Meldung widersprechen,
                            // die der Nutzer gerade ernst nehmen soll.
                            stilleUebernahmeCount++
                        } else if (vergleichsbasis != newAlarm) {
                            // Alarm exists - check if anything about it changed. Voller Vergleich statt
                            // nur eventChecksum/triggerTime: sonst bleibt newAlarm (frisch aus der
                            // aktuellen ShiftDefinition berechnet, z.B. isSilent/shiftName) unpersistiert,
                            // wenn sich nur ein reines ShiftDefinition-Feld aendert, aber das zugrunde
                            // liegende Kalender-Event gleich bleibt (Checksum+Weckzeit identisch).
                            // Alarm-Daten geaendert -> aktualisieren
                            Logger.business(LogTags.ALARM, "🔄 SYNC: Updating changed alarm: ${newAlarm.shiftName} (eventId: $eventId)")
                            // Kennungswechsel UND echte Aenderung zugleich (Feed neu eingelesen und
                            // der Chef hat etwas umbenannt/verschoben): zaehlt fuer die WARN-Zeile
                            // unten mit, sonst untertreibt die Feed-Diagnose ausgerechnet dann,
                            // wenn zwei Dinge gleichzeitig passieren.
                            if (nurNeueKennung) neueKennungCount++

                            // Delete old - ERST cancellen, DANN loeschen, sonst bleibt ein
                            // unabbrechbarer Waise (Skill cfalarm-wecker-und-boot,
                            // reference/wecker-boot-und-wartung.md).
                            brichAbOderWirf(existingAlarm.id)
                            alarmRepository.deleteAlarm(existingAlarm.id).getOrThrow()

                            // Create new with updated data
                            alarmRepository.saveAlarm(newAlarm).getOrThrow()
                            scheduleSystemAlarm(newAlarm).getOrThrow()
                            resultAlarms.add(newAlarm)
                            updatedCount++
                            // Feature B: eigenes try/catch - eine fehlgeschlagene Notification darf
                            // die eigentlich kritische Alarm-Aktualisierung nie beeintraechtigen.
                            // Die Schwelle (>=10min Delta ODER Namensaenderung) entscheidet
                            // ShiftChangeNotifier.notifyUpdated selbst (siehe exceedsThreshold).
                            // #175: ein Ohne-Eintrag-Wecker ist keine Schicht - eine geaenderte
                            // Weckzeit des Verweistyps meldet sich nicht als „Schicht geaendert“.
                            if (!istOhneEintragWecker(newAlarm)) {
                                try {
                                    shiftChangeNotifier.notifyUpdated(existingAlarm, newAlarm)
                                } catch (e: Exception) {
                                    Logger.w(LogTags.ALARM, "Schicht-Aenderungs-Notification (Update) fehlgeschlagen", e)
                                }
                            }
                        } else {
                            // Wirklich unveraendert - System-Alarm idempotent re-armen, damit der
                            // Aufrufer nicht mehr selbst schedulen muss (kein Doppel-Scheduling).
                            Logger.d(LogTags.ALARM, "✅ SYNC: Alarm unchanged, re-arming system alarm: ${existingAlarm.shiftName}")
                            scheduleSystemAlarm(existingAlarm).getOrThrow()
                            resultAlarms.add(existingAlarm)
                        }
                    } else {
                        // New event -> create alarm
                        Logger.business(LogTags.ALARM, "➕ SYNC: Creating alarm for new event: ${newAlarm.shiftName} (eventId: $eventId)")
                        alarmRepository.saveAlarm(newAlarm).getOrThrow()
                        scheduleSystemAlarm(newAlarm).getOrThrow()
                        resultAlarms.add(newAlarm)
                        createdCount++
                        // DREI Gruende, einen neu erstellten Alarm NICHT zu melden:
                        //  1. isFirstSync - erster Sync ueberhaupt (existingAlarms war leer), sonst
                        //     flutet jede Neuinstallation.
                        //  2. Horizont-Eintritt - der Termin ist lediglich neu in das taeglich
                        //     wandernde Abruf-Fenster gerutscht (oder die Vorausschau wurde
                        //     vergroessert) und war beim letzten Sync noch gar
                        //     nicht abrufbar. Das ist keine Aenderung des Dienstplans, sondern ein
                        //     Artefakt der Abfrage. Genau das hat dem Nutzer tagelang jeden Morgen
                        //     "Neue Schicht erkannt" fuer den jeweils neuen Randtag gezeigt (siehe
                        //     SyncHorizonStore). Eine Schicht INNERHALB des bereits abgedeckten
                        //     Zeitraums bleibt eine echte Aenderung und wird weiterhin gemeldet.
                        //
                        // Verglichen wird der SCHICHTBEGINN, denn danach filtert die Kalender-
                        // Abfrage (timeMin/timeMax), nicht nach der Weckzeit. shiftStartTime <= 0
                        // heisst "unbekannt" (wie in scheduleSystemAlarm) - dann die Weckzeit.
                        //  3. #175: ein Ohne-Eintrag-Wecker - keine Schicht, und das Setzen des
                        //     Verweises darf nicht 14 Meldungen auf einmal ausloesen.
                        if (!isFirstSync && !istOhneEintragWecker(newAlarm)) {
                            val schichtBeginn = newAlarm.shiftStartTime.takeIf { it > 0 } ?: newAlarm.triggerTime
                            // syncStartedAt statt "jetzt": innerhalb EINES Laufs muss dieselbe
                            // Frage fuer alle Events denselben Bezugszeitpunkt haben - sonst
                            // entscheidet ein Lauf, der die Altersgrenze des Merkers gerade
                            // ueberschreitet, fuer die ersten Events anders als fuer die letzten.
                            if (SyncHorizonStore.istHorizontEintritt(
                                    letzterVollstaendigerSync,
                                    schichtBeginn,
                                    syncStartedAt
                                )
                            ) {
                                Logger.business(
                                    LogTags.ALARM,
                                    "🗓️ SYNC: ${newAlarm.shiftName} ist neu in den Abruf-Horizont " +
                                        "gerutscht - Wecker gestellt, aber keine Aenderungsmeldung"
                                )
                            } else {
                                // Eigenes try/catch - eine fehlgeschlagene Notification darf die
                                // eigentlich kritische Alarm-Erstellung nie beeintraechtigen.
                                try {
                                    shiftChangeNotifier.notifyCreated(newAlarm)
                                } catch (e: Exception) {
                                    Logger.w(LogTags.ALARM, "Schicht-Aenderungs-Notification (Create) fehlgeschlagen", e)
                                }
                            }
                        }
                    }
                  } catch (e: CancellationException) {
                    // MUSS VOR dem generischen catch stehen: CancellationException ist eine
                    // Exception, aber KEIN Event-Fehler. Wird syncAlarms() gecancelt (z.B.
                    // AlarmMaintenanceService.onDestroy() -> serviceScope.cancel(), oder ein
                    // beendeter viewModelScope), wirft ab diesem Moment JEDER suspendierende
                    // Aufruf im Schleifenkoerper sofort - ohne dieses Weiterwerfen lief die
                    // Schleife stur bis zum Ende, loggte pro Event einen "uebersprungen"-Fehler
                    // und meldete anschliessend "complete" mit einer unvollstaendigen Liste.
                    // Der Aufrufer stempelte darauf saveMaintenanceTime() und die Statusanzeige
                    // behauptete einen erfolgreichen Sync, obwohl gar nichts geschrieben wurde.
                    throw e
                  } catch (e: Exception) {
                    // Nur DIESES Event ist gescheitert - der Rest des Delta-Syncs laeuft weiter.
                    skippedCount++
                    Logger.e(
                        LogTags.ALARM,
                        "❌ SYNC: Alarm fuer Event $eventId (${frischerAlarm.shiftName}) uebersprungen - Rest des Syncs laeuft weiter",
                        e
                    )
                  }
                }

                // SICHTBAR BLEIBEN: ein neu eingelesener Feed vergibt allen Terminen neue Kennungen.
                // Die Wecker bleiben davon unberuehrt (genau dafuer ist die Paarung da) und der
                // Nutzer bekommt keine Meldung - aber ein DEFEKTER Feed saehe von aussen genauso
                // aus. WARN, damit die Zeile auch im Release-Log landet: ohne sie verschwindet ein
                // Feed-Defekt lautlos, und beim naechsten Mal sucht niemand mehr danach.
                if (neueKennungCount > 0) {
                    Logger.w(
                        LogTags.ALARM,
                        "🔀 SYNC: $neueKennungCount Wecker haben eine neue Kalender-Kennung bekommen " +
                            "(Kalender-Feed neu eingelesen) - ihre Wecker-Identitaet (id) bleibt " +
                            "erhalten. Ob daneben etwas Echtes anders war, sagen die Update-Zeilen " +
                            "darueber; ohne solche gab es weder ein Neustellen noch eine Meldung"
                    )
                    // ... und dieselbe Beobachtung als stille Auskunft in den Status-Tab. NUR in
                    // diesem Zweig, also nur wenn es wirklich vorkam: ein Lauf ohne
                    // Kennungswechsel darf den letzten Stand nicht auf "0 Wecker" ueberschreiben
                    // (siehe FeedNeueinlesenStore).
                    persistFeedNeueinlesen(stilleUebernahmeCount, syncStartedAt)
                }

                // Die hinter dem Abruf-Horizont behaltenen Wecker gehoeren zum Bestand - wer die
                // Rueckgabe zaehlt oder anzeigt, soll sie sehen.
                resultAlarms.addAll(jenseitsDesAbrufs)

                // "complete" nur, wenn wirklich alles durchlief - sonst behauptet die Abschlusszeile
                // einen vollstaendigen Sync, den es nicht gab (die einzelnen Fehlerzeilen darueber
                // sind in Release-Builds zwar sichtbar, aber leicht zu uebersehen).
                Logger.business(
                    LogTags.ALARM,
                    (if (skippedCount == 0) {
                        "✅ SYNC: Intelligent synchronization complete - "
                    } else {
                        "⚠️ SYNC: Intelligent synchronization UNVOLLSTAENDIG ($skippedCount Event(s) uebersprungen) - "
                    }) +
                    "Created: $createdCount, Updated: $updatedCount, Deleted: $deletedCount, " +
                    "Freigegeben: $freigegebenCount, Ohne-Eintrag-Tage: ${ohneEintragTage.size}, " +
                    "Krank-Tage(Kalender): +${krankNachlauf?.aenderung?.hinzu?.size ?: 0}/" +
                    "-${krankNachlauf?.aenderung?.weg?.size ?: 0}, " +
                    "Neue-Kennung: $neueKennungCount, Hinter-Abruf-Horizont: ${jenseitsDesAbrufs.size}, " +
                    "Total: ${resultAlarms.size} alarms"
                )

                // Bezugspunkt NUR nach einem vollstaendigen Lauf fortschreiben. Wurde auch nur ein
                // Event uebersprungen (oder hat die Schleife per Exception/Cancellation
                // abgebrochen - dann kommt der Code hier gar nicht an), bleibt der alte Wert
                // stehen. Der Merker ist eine BEHAUPTUNG ("bis hierhin haben wir alles gesehen und
                // verarbeitet"), und die darf ein unfertiger Lauf nicht aufstellen: sonst gilt ein
                // Horizont als abgearbeitet, dessen Events nie verarbeitet wurden.
                //
                // Die Folge eines stehen gebliebenen Merkers ist ein FRUEHERER Vergleichspunkt,
                // also eher "Horizont-Eintritt" - genau dieselbe Lage wie "die App war eine Woche
                // nicht dran", die laut Anforderung still bleiben soll. Sie bleibt eng begrenzt,
                // weil der naechste vollstaendige Lauf sie sofort aufloest.
                //
                // Fortgeschrieben wird das Fenster der verarbeiteten LISTE, nicht die aktuelle
                // Einstellung (SyncHorizonStore, Klassenkommentar).
                if (skippedCount == 0) {
                    persistSyncHorizon(
                        syncStartedAt,
                        SyncHorizonStore.fensterTageFuer(syncStartedAt, horizontEnde)
                    )
                }

                resultAlarms
            }
        }
      }.also { syncErfolgreich = it.isSuccess }
      } finally {
          krankNachlauf?.let { nachlauf ->
              withContext(NonCancellable) { fuehreKrankNachlaufAus(nachlauf, syncErfolgreich) }
          }
      }
    }

    /**
     * Calculate event checksum for change detection
     */
    private fun calculateEventChecksum(event: CalendarEvent): String {
        // Simple checksum: hash of critical fields
        val data = "${event.startTime.toEpochSecond(java.time.ZoneOffset.UTC)}" +
                   "${event.endTime.toEpochSecond(java.time.ZoneOffset.UTC)}" +
                   event.title
        return data.hashCode().toString()
    }
    
    override suspend fun saveAlarm(alarmInfo: AlarmInfo): Result<Unit> = 
        alarmRepository.saveAlarm(alarmInfo)
    
    
    /**
     * Internes Clearing (System-Alarme + Repository). Kein eigener Guard: läuft immer
     * unter [alarmSyncMutex] (aufgerufen aus [syncAlarms], [deleteAllAlarms], Legacy-Pfad).
     *
     * @param alsoCancelPendingSnoozes NUR bei ausdruecklichem Nutzer-Willen (Master-Pause,
     *   "Automatische Alarme aus", [deleteAllAlarms]) - nie in datengetriebenen Zweigen, sonst
     *   raeumt ein leerer Kalenderlauf einen schwebenden Schlummer ab und der Nutzer wird nie
     *   wieder geweckt (Skill cfalarm-wecker-und-boot, reference/wecker-boot-und-wartung.md).
     * @param keepManualAlarms Manuelle Alarme (leere `eventId`) NICHT anfassen. Pflicht in den
     *   DATENGETRIEBENEN Zweigen ("keine Events" / "keine passende Schicht"): dort geht es um
     *   Kalenderinhalte, und ein manuell gestellter Wecker hat damit nichts zu tun. Der
     *   Delta-Pfad direkt darunter schont sie ausdruecklich (`eventId.isNotEmpty()`) und
     *   `CalendarViewModel` sichert es im Kommentar zu - die beiden Abkuerzungs-Zweige umgingen
     *   diese Zusicherung komplett und loeschten sie mit. Ausgerechnet der manuelle Alarm ist der
     *   EINZIGE, der sich nicht aus dem Kalender rekonstruieren laesst: er kam nie wieder, und im
     *   Log stand "No matching shifts found - clearing all alarms", was wie Normalbetrieb klingt.
     *   `false` bleibt richtig fuer die AUSDRUECKLICHEN Abschaltungen (Master-Pause,
     *   "Automatische Alarme aus", [deleteAllAlarms]): dort will der Nutzer Stille, und der
     *   Direct-Boot-Spiegel muss wirklich leer werden.
     * @param behalteAbHorizont Kalenderalarme, deren Schichtbeginn AB diesem Zeitpunkt liegt
     *   (hinter dem Abruf-Horizont), ebenfalls NICHT anfassen - nur im datengetriebenen Zweig
     *   "keine passende Schicht", siehe [SyncHorizonStore.istJenseitsDesAbrufs]. `null` = alle
     *   Kalenderalarme raeumen (ausdrueckliche Abschaltungen und die leere Liste der Abwahl).
     */
    private suspend fun clearInternalAlarms(
        alsoCancelPendingSnoozes: Boolean = false,
        keepManualAlarms: Boolean = false,
        behalteAbHorizont: Long? = null
    ): List<AlarmInfo> {
        Logger.d(LogTags.ALARM, "🧹 INTERNAL-CLEAR: Fast internal clearing (system + repository)")

        // Step 1: Cancel system alarms - ueber getAllAlarms() (wartet auf den Init-Load), nicht
        // activeAlarms.first() (Startwert leer); getOrThrow: lieber laut scheitern als leeren.
        // ZUERST die Sperre pruefen: nach gescheitertem Init-Load liefert getAllAlarms() die Leere
        // als Erfolg. Sie heisst NUR "Bestand unlesbar", nie "Schreibfehler" (Skill
        // cfalarm-persistenz-und-auth, reference/persistenz.md).
        // Wer hier eine weitere Bedingung ergaenzen will, muss zuerst beantworten, ob sie den
        // Bestand UNLESBAR macht.
        if (alarmRepository.isPersistenceBlocked()) {
            // GESPERRT - aber die Reaktion haengt davon ab, WARUM geraeumt wird.
            //
            // Der erste Wurf dieses Waechters stand vor ALLEM und blockierte damit auch die zwei
            // Schritte, die den unlesbaren Bestand gar nicht brauchen: `cancelAllSnoozes()` liest
            // seinen eigenen Merker im Device-Protected-Storage, und `deleteAllAlarms()` ist die
            // ausdrueckliche, dokumentierte Ausnahme von der Sperre (`force = true`) - ohne sie
            // re-armt der Direct-Boot-Restore genau die Alarme, die gerade abgeschaltet wurden.
            // Ergebnis war: die Master-Pause zeigte "pausiert", waehrend ein schwebender
            // Schlummer-Alarm scharf blieb - genau der Bug, gegen den `cancelAllSnoozes()` gebaut
            // wurde.
            if (keepManualAlarms) {
                // Datengetriebener Zweig ("keine Events" / "keine passende Schicht"): hier ist
                // Raeumen ohne Cancellen die gefaehrliche Kombination. Nichts anfassen, laut
                // scheitern - bestehende Alarme bleiben gesetzt.
                throw IllegalStateException(
                    "Alarm-Bestand ist in diesem Prozess nicht lesbar (Persistenz gesperrt) - es " +
                        "wird NICHT geraeumt. Sonst blieben armierte System-Alarme zurueck, die " +
                        "niemand mehr abbrechen kann. Rohdaten liegen als active_alarms_broken."
                )
            }

            // Ausdrueckliche Abschaltung (Master-Pause, "Automatische Alarme aus",
            // deleteAllAlarms): der Nutzer will Stille. Das Beste, was ohne Bestandsliste geht -
            // und deutlich besser als gar nichts.
            Logger.w(
                LogTags.ALARM,
                "⚠️ INTERNAL-CLEAR: Bestand nicht lesbar (Persistenz gesperrt). Schwebende Snoozes " +
                    "und der Direct-Boot-Spiegel werden trotzdem geraeumt - einzelne bereits " +
                    "armierte System-Alarme lassen sich ohne die Liste NICHT abbrechen und feuern " +
                    "bis zum naechsten Neustart. Rohdaten liegen als active_alarms_broken."
            )
            if (alsoCancelPendingSnoozes) {
                alarmManagerService.cancelAllSnoozes()
            }
            alarmRepository.deleteAllAlarms().getOrThrow()
            return emptyList()
        }

        val activeAlarmsList = alarmRepository.getAllAlarms().getOrThrow()
        val (kept, toRemove) = if (keepManualAlarms) {
            activeAlarmsList.partition {
                it.eventId.isEmpty() ||
                    SyncHorizonStore.istJenseitsDesAbrufs(schichtBeginnVon(it), behalteAbHorizont)
            }
        } else {
            emptyList<AlarmInfo>() to activeAlarmsList
        }
        for (alarm in toRemove) {
            alarmManagerService.cancelSystemAlarm(alarm.id)
        }

        // Step 2: Schwebende Snooze-Alarme - eigener Slot, eigener Cancel-Weg. cancelSystemAlarm()
        // erreicht sie strukturell nicht, ein bereits gestellter Snooze lief deshalb bisher durch
        // JEDE App-seitige Abschaltung hindurch und klingelte mitten in der Pause.
        if (alsoCancelPendingSnoozes) {
            alarmManagerService.cancelAllSnoozes()
        }

        // Step 3: Clear repository
        if (kept.isEmpty()) {
            alarmRepository.deleteAllAlarms().getOrThrow()
        } else {
            // Einzeln loeschen, damit die manuellen Alarme im Repository UND im
            // Direct-Boot-Spiegel stehen bleiben - deleteAllAlarms() leert beides.
            for (alarm in toRemove) {
                alarmRepository.deleteAlarm(alarm.id).getOrThrow()
            }
            Logger.business(
                LogTags.ALARM,
                "🛟 INTERNAL-CLEAR: ${kept.size} Alarm(e) bleiben erhalten (manuell oder hinter " +
                    "dem Abruf-Horizont), ${toRemove.size} kalenderbasierte entfernt"
            )
        }

        Logger.d(LogTags.ALARM, "✅ INTERNAL-CLEAR: Fast clearing completed")
        return kept
    }

    override suspend fun deleteAlarm(alarmId: Int): Result<Unit> =
        SafeExecutor.safeExecute("AlarmUseCase.deleteAlarm") {
            // Serialisiert gegen syncAlarms/deleteAllAlarms über denselben Mutex.
            alarmSyncMutex.withLock {
                Logger.d(LogTags.ALARM, "🧹 ATOMIC-SINGLE: Deleting single alarm ID=$alarmId")

                // Cancel system alarm first, then repository
                cancelSystemAlarm(alarmId).getOrThrow()
                alarmRepository.deleteAlarm(alarmId).getOrThrow()

                Logger.d(LogTags.ALARM, "✅ ATOMIC-SINGLE: Alarm $alarmId deleted successfully")
            }
        }

    override suspend fun deleteAllAlarms(): Result<Unit> =
        SafeExecutor.safeExecute("AlarmUseCase.deleteAllAlarms") {
            // Serialisiert gegen syncAlarms/deleteAlarm über denselben Mutex.
            alarmSyncMutex.withLock {
                // "Alles loeschen" ist immer ausdruecklicher Nutzer-Wille (Master-Pause,
                // Wecker-Tab-Schalter) - ein schwebender Snooze muss dabei mit weg.
                clearInternalAlarms(alsoCancelPendingSnoozes = true)
            }
        }
    
    override suspend fun scheduleSystemAlarm(alarmInfo: AlarmInfo): Result<Unit> {
        // Zentraler Backstop fuer "Naechsten Alarm ueberspringen": diese Funktion ist der EINZIGE
        // Weg, auf dem ein Alarm (neu, geaendert, unveraendert-re-armed, Boot-Restore) im
        // AlarmManager landet. Ein Gate pro Aufrufer waere genauso fehleranfaellig wie beim
        // Master-Pause-Backstop in syncAlarms() - BootReceiver re-armt z.B. alle gespeicherten
        // Alarme direkt hierueber.
        // Fail-safe: schlaegt der Lesevorgang fehl (getOrNull = null), gilt der Alarm als NICHT
        // uebersprungen und wird gestellt. Im Zweifel wecken.
        //
        // WARUM DER BACKSTOP AUSSERHALB VON safeExecute STEHT UND EINEN FEHLER MELDET:
        // Frueher verliess er den Block per `return@safeExecute` und lieferte damit
        // `Result.success(Unit)` - "abgewiesen" war fuer den Aufrufer nicht von "armiert" zu
        // unterscheiden. Das kostete real einen Wecker: die ID eines manuellen Weckers ist ein
        // reiner Hash aus Datum und Schicht, wer denselben Wecker nach dem Ueberspringen neu
        // anlegt, trifft exakt den Skip-Merker. Der Eintrag wurde gespeichert, die Karte meldete
        // "Manueller Alarm aktiv" mit Uhrzeit - im AlarmManager stand nichts. Ein stummer Wecker
        // MIT Anzeige ist die gefaehrlichste Variante, also muss der Aufrufer das sehen koennen.
        // Der Skip-Merker selbst bleibt unangetastet: er laeuft weiterhin ZEITBASIERT ab.
        //
        // Erkennung ueber [istUebersprungen] - DIESELBE wie das Gate in syncAlarms(). Beide
        // muessen denselben Wecker erkennen, sonst haelt nur die Haelfte: das Gate liesse ihn
        // durch und dieser Backstop wuerde ihn abweisen (oder umgekehrt), und der Nutzer bekaeme
        // je nach Weg einen stummen oder einen doch klingelnden Wecker.
        val skipState = alarmSkipUseCase.getSkipStatus().getOrNull()
        if (istUebersprungen(skipState, alarmInfo)) {
            Logger.business(
                LogTags.ALARM,
                "⏭️ SCHEDULE: Alarm ${alarmInfo.id} (${alarmInfo.shiftName}, ${alarmInfo.formattedTime}) " +
                    "ist als uebersprungen markiert - kein System-Alarm"
            )
            return Result.failure(SkippedAlarmNotArmedException(alarmInfo.id, alarmInfo.shiftName))
        }

        // Derselbe Backstop fuer "Tag freigeben", aus demselben Grund und mit derselben
        // Erkennung wie das Gate in syncAlarms() ([istTagFreigegeben]). Er ist hier nicht
        // doppelt gemoppelt: der BootReceiver re-armt nach einem Neustart JEDEN gespeicherten
        // Zukunfts-Eintrag direkt ueber diese Funktion, und der TimezoneChangeReceiver rechnet
        // ebenso ueber sie neu. Ohne diese Zeilen kaeme ein Wecker, den `TagFreigabeUseCase`
        // gerade geloescht hat, ueber einen dieser Wege zurueck, bevor der naechste Sync laeuft.
        //
        // Der Fehler wird gemeldet statt still geschluckt - identische Begruendung wie oben:
        // "abgewiesen" darf fuer den Aufrufer nicht wie "armiert" aussehen.
        val freieTage = freieTageStore.freieTageNow()
        if (istTagFreigegeben(freieTage, alarmInfo, ZoneId.systemDefault())) {
            Logger.business(
                LogTags.ALARM,
                "🏖️ SCHEDULE: Alarm ${alarmInfo.id} (${alarmInfo.shiftName}, ${alarmInfo.formattedTime}) " +
                    "faellt auf einen freigegebenen Tag - kein System-Alarm"
            )
            return Result.failure(FreigegebenerTagNichtArmiertException(alarmInfo.id, alarmInfo.shiftName))
        }

        return SafeExecutor.safeExecute("AlarmUseCase.scheduleSystemAlarm") {
            // Create dummy ShiftMatch for AlarmManagerService compatibility
            val shiftDefinition = ShiftDefinition(
                id = alarmInfo.shiftId,
                name = alarmInfo.shiftName,
                keywords = listOf(),
                alarmTime = LocalTime.of(AlarmConstants.DEFAULT_ALARM_HOUR, AlarmConstants.DEFAULT_ALARM_MINUTE), // Default
                isEnabled = true
            )

            // shiftStartTime (echter Kalender-Schichtbeginn) statt triggerTime (Weckzeit) fuer
            // die synthetische CalendarEvent.startTime - sonst zeigt "Deine Schicht beginnt um"
            // nach JEDEM Re-Arming (Sync/Boot/Maintenance - der eigentliche, staendig genutzte
            // Weg ueber diese Funktion, nicht die einmalige Erstplanung) wieder die Weckzeit
            // statt des Schichtbeginns. 0 = unbekannt (manueller Wecker, Tag ohne Kalendereintrag):
            // startTime faellt dann auf die Weckzeit zurueck, und calendarId traegt die Markierung
            // KALENDER_ID_OHNE_SCHICHTBEGINN - der Weckbildschirm laesst den Satz damit weg, statt
            // die Weckzeit als Schichtbeginn zu behaupten (#183, siehe schichtbeginnText).
            val schichtbeginnBekannt = alarmInfo.shiftStartTime > 0
            val shiftStartMillis = if (schichtbeginnBekannt) alarmInfo.shiftStartTime else alarmInfo.triggerTime
            val shiftEndMillis = alarmInfo.shiftEndTime.takeIf { it > 0 }
                ?: (alarmInfo.triggerTime + CalendarConstants.DEFAULT_EVENT_DURATION_MS)

            val calendarEvent = CalendarEvent(
                id = alarmInfo.id.toString(), // Convert Int to String
                title = alarmInfo.shiftName,
                startTime = LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(shiftStartMillis),
                    ZoneId.systemDefault()
                ),
                endTime = LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(shiftEndMillis),
                    ZoneId.systemDefault()
                ),
                calendarId = if (schichtbeginnBekannt) "" else AlarmManagerService.KALENDER_ID_OHNE_SCHICHTBEGINN
            )

            val shiftMatch = ShiftMatch(
                shiftDefinition = shiftDefinition,
                calendarEvent = calendarEvent,
                calculatedAlarmTime = LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(alarmInfo.triggerTime),
                    ZoneId.systemDefault()
                )
            )
            
            val config = shiftConfigRepository.getCurrentShiftConfig().getOrThrow()
            alarmManagerService.setAlarmFromShiftMatch(shiftMatch, config.autoAlarmEnabled, alarmInfo.id)
        }.fold(
            // NICHT GESTELLT IST KEIN ERFOLG (G5-05) - auch nicht, wenn es gewollt war (Weckzeit
            // verstrichen, Automatik aus): im AlarmManager steht dann nichts, und nur das zaehlt
            // fuer die Aufrufer. Siehe [WeckerNichtArmiertException].
            onSuccess = { status ->
                if (status.systemAlarmSet) {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        WeckerNichtArmiertException(alarmInfo.id, alarmInfo.shiftName, status.alarmStatusMessage)
                    )
                }
            },
            onFailure = { Result.failure(it) }
        )
    }

    override suspend fun cancelSystemAlarm(alarmId: Int): Result<Unit> =
        SafeExecutor.safeExecute("AlarmUseCase.cancelSystemAlarm") {
            alarmManagerService.cancelSystemAlarm(alarmId)
        }.fold(
            // Ein abgelehnter Abbruch ist keiner (G5-05) - deleteAlarm() bricht daran ab, bevor
            // es den Eintrag loescht. Siehe [WeckerNichtAbgebrochenException].
            onSuccess = { status ->
                if (status.fehlgeschlagen) {
                    Result.failure(WeckerNichtAbgebrochenException(alarmId, status.alarmStatusMessage))
                } else {
                    Result.success(Unit)
                }
            },
            onFailure = { Result.failure(it) }
        )

    /**
     * Bricht den System-Alarm im Delta-Sync ab und WIRFT, wenn der AlarmManager ablehnt - dann darf
     * der Eintrag nicht weg, sonst bleibt ein scharfer Wecker, den niemand mehr kennt. Der Wurf
     * landet im try/catch des jeweiligen Events: dieses Event gilt als uebersprungen, der naechste
     * Sync versucht es erneut, der Rest laeuft weiter (G5-05).
     */
    private fun brichAbOderWirf(alarmId: Int) {
        val status = alarmManagerService.cancelSystemAlarm(alarmId)
        if (status.fehlgeschlagen) {
            throw WeckerNichtAbgebrochenException(alarmId, status.alarmStatusMessage)
        }
    }
    
    override suspend fun getAllAlarms(): Result<List<AlarmInfo>> = 
        alarmRepository.getAllAlarms()
    
    /**
     * #175: die leeren Tage dieses Laufs ([tageOhneEintrag]), ohne HEUTE, wenn heute schon ein Dienst
     * zu Ende gegangen ist ([heuteDurchBeendeteSpanneBelegt]). Gelesen wird der Spannen-Stand VOR dem
     * Schreiben dieses Laufs - er traegt die beendeten Spannen noch. Ist er nicht lesbar, faellt
     * HEUTE weg (WARN), die uebrigen Tage bleiben: hier ist „im Zweifel wecken“ die falsche
     * Richtung, der Schaden waere ein Wecker nach dem Nachtdienst. Die Kehrseite - ein leerer Tag
     * heute ohne Wecker - holt der naechste lesbare Lauf nach, solange die Weckzeit nicht vorbei ist.
     */
    private suspend fun bestimmeOhneEintragTage(
        events: List<CalendarEvent>,
        ignorierteTermine: List<CalendarEvent>,
        config: ShiftConfig,
        freieTage: Set<LocalDate>,
        jetzt: LocalDateTime,
        horizontEnde: Long,
        zone: ZoneId
    ): List<TagOhneEintrag> {
        val tage = tageOhneEintrag(
            events, ignorierteTermine, config, freieTage, jetzt,
            Instant.ofEpochMilli(horizontEnde).atZone(zone).toLocalDateTime()
        )
        val heute = jetzt.toLocalDate()
        if (tage.none { it.datum == heute }) return tage
        val heuteBelegt = shiftSpanStore.spansNow().fold(
            onSuccess = { heuteDurchBeendeteSpanneBelegt(it, heute, jetzt.atZone(zone).toInstant().toEpochMilli(), zone) },
            onFailure = { e ->
                Logger.w(LogTags.ALARM, "📭 SYNC: Schichtspannen nicht lesbar - heute kein Wecker ohne Kalendereintrag", e)
                true
            }
        )
        if (!heuteBelegt) return tage
        Logger.business(LogTags.ALARM, "📭 SYNC: Heute ist schon ein Dienst zu Ende gegangen - heute kein Wecker ohne Kalendereintrag")
        return tage.filterNot { it.datum == heute }
    }

    /**
     * Schreibt den Schichtspannen-Bestand ([ShiftSpanStore]) - die Quelle, aus der Dimmer und
     * "Nicht stoeren" ihre Dienstzeit-Fenster beziehen, seit klar ist, dass der Alarm-Bestand die
     * Weckzeit nicht ueberlebt.
     *
     * **Eigenes try/catch, bewusst nicht-fatal.** Dieselbe Haltung wie bei den drei
     * [ShiftChangeNotifier]-Aufrufen: ein fehlgeschlagener Nebenschauplatz darf die eigentlich
     * kritische Alarm-Synchronisation niemals abbrechen oder rueckgaengig machen. Im
     * Fehlerfall behalten Dimmer/DND ihren letzten bekannten Stand - schlechter als frisch, aber
     * unendlich besser als ein ausgefallener Wecker.
     *
     * [CancellationException] wird weitergeworfen: sie ist kein Schreibfehler, sondern die Ansage,
     * dass die umgebende Coroutine endet.
     */
    private suspend fun persistShiftSpans(spans: List<ShiftSpan>) {
        try {
            shiftSpanStore.replaceAll(spans)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Schichtspannen konnten nicht gespeichert werden - Dimmer/DND behalten den letzten Stand", e)
        }
    }

    /**
     * #142: schreibt die Kalender-Krank-Tage ([FreieTageStore.setzeKalenderKrankTage]).
     *
     * **Bewusst nicht-fatal** wie [persistShiftSpans]: scheitert der Schreibvorgang, bleibt der
     * alte Kalender-Stand stehen. Gate UND Backstop lesen denselben Store und bleiben sich damit
     * einig - ein Abbruch des ganzen Syncs waere schlechter als ein Krank-Tag, der einen Lauf
     * spaeter greift. WARN, damit es im Release-Log steht.
     *
     * @return die Aenderung, oder `null` = nicht geschrieben -> keine Meldung, kein Nachzug.
     */
    private suspend fun schreibeKalenderKrank(
        neu: Set<LocalDate>,
        heute: LocalDate,
        horizontTag: LocalDate?,
        zeitgebundeneEnden: Set<LocalDateTime>,
        anker: Set<KrankAnker>
    ): KrankTageAenderung? =
        try {
            freieTageStore.setzeKalenderKrankTage(neu, heute, horizontTag, zeitgebundeneEnden, uhr(), anker)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Krank-Tage aus dem Kalender konnten nicht gespeichert werden - der alte Stand bleibt", e)
            null
        }

    /** #142: Liegt die Weckzeit dieses KALENDER-Weckers auf einem Krank-Tag laut Kalender? */
    private fun istKalenderKrankTag(alarm: AlarmInfo, kalender: Set<LocalDate>, zone: ZoneId): Boolean =
        alarm.eventId.isNotEmpty() &&
            Instant.ofEpochMilli(alarm.triggerTime).atZone(zone).toLocalDate() in kalender

    /**
     * #142: merkt die Tage einer Krankmeldung vor ([FreieTageStore.vormerkenKrankMeldung]).
     * Nicht-fatal: scheitert es, traegt der [KrankNachlauf] die Meldung dieses Laufs trotzdem.
     */
    private suspend fun merkeKrankMeldungVor(tage: List<LocalDate>) {
        try {
            freieTageStore.vormerkenKrankMeldung(tage.toSet())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Krankmeldung konnte nicht vorgemerkt werden - nur dieser Lauf meldet", e)
        }
    }

    /**
     * #142: laeuft NACH dem Lock, im finally und NonCancellable. Die Neben-Ketten (Dimmer, DND,
     * Rufbereitschaft) nur, wenn sich die Kalender-Menge geaendert hat - auch nach einem
     * gescheiterten oder abgebrochenen Lauf, denn der Schluessel IST geschrieben. `armiere()` faengt
     * jede Kette einzeln.
     *
     * Die Meldung nur nach einem ERFOLGREICHEN Sync (sonst behauptete sie ein Entfallen, das
     * vielleicht nicht geschah) - und dann ALLE vorgemerkten Tage, nicht nur die dieses Laufs: der
     * Diff kommt nur einmal vorbei, ein Lauf, der danach scheiterte oder endete, haette die Meldung
     * sonst fuer immer verschluckt. Ein nachgemeldeter Tag kann seinen Wecker schon verloren haben
     * - dann sagt der Text "kein Wecker aus dem Dienstplan", was stimmt. Jeder Schritt mit eigenem
     * try/catch, [CancellationException] wird weitergeworfen.
     */
    private suspend fun fuehreKrankNachlaufAus(nachlauf: KrankNachlauf, syncErfolgreich: Boolean) {
        if (nachlauf.aenderung.geaendert) {
            try {
                zeitkettenArmierer.get().armiere("KRANK")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(LogTags.ALARM, "⚠️ KRANK: Neben-Ketten nicht neu armiert", e)
            }
        }
        if (!syncErfolgreich) return
        try {
            val offen = freieTageStore.offeneKrankMeldungNow(uhr().toLocalDate())
            val tage = (offen + nachlauf.meldung?.tage.orEmpty()).sorted()
            if (tage.isEmpty()) return
            // Quittiert wird NUR eine zugestellte Meldung - sonst verschwaende der Wecker ohne
            // Nachricht, obwohl die Vormerkung genau das verhindern soll. Bleibt die Zustellung
            // gesperrt, raeumt aufraeumen() den Tag weg, sobald er vorbei ist.
            if (krankmeldungNotifier.melde(tage, nachlauf.meldung?.weckzeiten.orEmpty())) {
                freieTageStore.quittiereKrankMeldung(tage.toSet())
            } else {
                Logger.w(LogTags.ALARM, "⚠️ Krankmeldung nicht zugestellt - bleibt vorgemerkt, der naechste Sync meldet nach")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Krankmeldung-Benachrichtigung fehlgeschlagen - der naechste Sync meldet nach", e)
        }
    }

    /**
     * Schreibt den Bezugspunkt fuer die Horizont-Unterscheidung fort ([SyncHorizonStore]).
     *
     * **Eigenes try/catch, bewusst nicht-fatal** - dieselbe Haltung wie bei [persistShiftSpans] und
     * den [ShiftChangeNotifier]-Aufrufen: ein Nebenschauplatz darf die kritische
     * Alarm-Synchronisation nie abbrechen oder rueckgaengig machen. Scheitert das Schreiben, bleibt
     * der alte Bezugspunkt stehen; Folge ist hoechstens eine ueberfluessige Meldung beim naechsten
     * Randtag - nie eine verschwiegene Aenderung.
     *
     * [CancellationException] wird weitergeworfen (kein Schreibfehler, sondern das Ende der
     * umgebenden Coroutine).
     */
    private suspend fun persistSyncHorizon(syncStartedAt: Long, fensterTage: Int) {
        try {
            syncHorizonStore.merkeVollstaendigenSync(syncStartedAt, fensterTage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Sync-Horizont konnte nicht fortgeschrieben werden", e)
        }
    }

    /**
     * Haelt fest, dass der Kalender-Feed neu eingelesen wurde ([FeedNeueinlesenStore]) - die
     * Grundlage der stillen Statuszeile.
     *
     * **Eigenes try/catch, bewusst nicht-fatal** - dieselbe Haltung wie bei [persistShiftSpans],
     * [persistSyncHorizon] und den [ShiftChangeNotifier]-Aufrufen: ein Nebenschauplatz darf die
     * kritische Alarm-Synchronisation nie abbrechen oder rueckgaengig machen. Scheitert das
     * Schreiben, fehlt hoechstens eine Auskunftszeile; die Wecker sind davon voellig unberuehrt,
     * und die WARN-Zeile darueber steht ohnehin im Log.
     *
     * [CancellationException] wird weitergeworfen (kein Schreibfehler, sondern das Ende der
     * umgebenden Coroutine).
     */
    private suspend fun persistFeedNeueinlesen(anzahl: Int, syncStartedAt: Long) {
        try {
            feedNeueinlesenStore.merkeNeueinlesen(anzahl, syncStartedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "Merker 'Kalender neu eingelesen' konnte nicht geschrieben werden", e)
        }
    }

    /**
     * Ein Termin der AKTUELLEN Kalenderlesung, so wie ihn der Delta-Sync braucht.
     *
     * [neuerAlarm] ist `null`, wenn der Termin besteht, aber keinen Wecker bekommt: seine Weckzeit
     * ist bereits verstrichen, sein Typ hat den Wecker aus (#168), oder ein Dienst am selben Tag
     * uebernimmt die Rufbereitschaft (#172) - der Grund steht in [ohneWecker]. Solche
     * Kandidaten werden trotzdem gefuehrt, weil die Paarung sie braucht: sonst gilt ein Termin,
     * dessen Wecker heute frueh geklingelt hat oder ausgeschaltet wurde, als "aus dem Kalender
     * entfernt" - mit der Meldung "Schicht entfernt" fuer eine Schicht, die noch im Kalender steht.
     */
    private data class SyncKandidat(
        val eventId: String,
        val triggerTime: Long,
        val shiftId: String,
        val neuerAlarm: AlarmInfo?,
        /** Nur fuer das Log: WARUM `neuerAlarm == null` ist. `null` bei einem Kandidaten mit Alarm. */
        val ohneWecker: OhneWecker? = null
    )

    /** Warum ein bestehender Termin keinen Wecker bekommt - siehe [SyncKandidat.ohneWecker]. */
    private enum class OhneWecker {
        /** Die Weckzeit ist verstrichen, der Termin laeuft weiter. */
        VERSTRICHEN,

        /** Der Typ hat den Wecker aus (#168). */
        WECKER_AUS,

        /** Ein Dienst am selben Tag uebernimmt die Rufbereitschaft (#172). */
        RUF_UEBERNOMMEN
    }

    /**
     * Ordnet jedem Kandidaten der aktuellen Lesung hoechstens EINEN bestehenden Alarm zu.
     *
     * WARUM ES DIESE FUNKTION GIBT: `AlarmInfo.id` wird aus `calendarEvent.id.hashCode()`
     * abgeleitet, und der Delta-Sync paarte bisher ausschliesslich ueber `eventId`. Der Dienstplan
     * kommt aber aus einem ABONNIERTEN Kalender (TimeOffice-ICS-Feed): Google liest den alle paar
     * Tage neu ein und vergibt dabei ALLEN Terminen neue Event-IDs. Am Geraet belegt (neun Tage
     * Datei-Log): am 17.08. "Created 9 / Deleted 8", am 20.08. "Created 11 / Deleted 11", die
     * Schnittmenge der Event-IDs vorher/nachher jeweils LEER - bei voellig unveraenderten
     * Schichten, Namen und Weckzeiten. Folge waren 11 falsche "Schicht entfernt"- und 11 falsche
     * "Neue Schicht erkannt"-Meldungen in EINEM Lauf, und - schwerer - ein Abbrechen und
     * Neustellen saemtlicher Systemwecker: stirbt der kurzlebige Wartungs-Service mitten in dieser
     * Sequenz (Low-Memory-Kill, Akku leer), fehlen Wecker.
     *
     * REIHENFOLGE, UND WARUM SIE ZWEI GETRENNTE RUNDEN BRAUCHT:
     *  (a) gleiche Kalender-Kennung (`eventId`) - das bisherige Verhalten, unveraendert.
     *  (b) sonst gleiche Weckzeit UND gleiche Schicht - "derselbe Wecker, neue Kennung".
     *
     * Runde (a) MUSS komplett durchlaufen, bevor Runde (b) beginnt. Sonst koennte ein frueher
     * einsortierter Kandidat ueber (b) genau den Alarm greifen, den ein spaeterer Kandidat exakt
     * ueber seine Kennung getroffen haette - und die Kennungs-Zuordnung, die eindeutig IST, waere
     * einer blossen Aehnlichkeit geopfert.
     *
     * Jeder bestehende Alarm wird HOECHSTENS EINMAL vergeben (`offen.remove`). Liegen zwei gleiche
     * Schichten mit gleicher Weckzeit im Bestand (Doppelung im Feed), bekommt jeder Kandidat einen
     * eigenen - keiner geht verloren, keiner wird doppelt gepaart.
     *
     * MANUELLE ALARME (leere `eventId`) NEHMEN NIE TEIL. Sie sind die einzigen, die sich nicht aus
     * dem Kalender rekonstruieren lassen; ein Kalender-Termin darf sie sich nicht aneignen.
     *
     * @return Kandidaten-`eventId` -> bestehender Alarm.
     */
    private fun paareBestehendeAlarme(
        existingAlarms: List<AlarmInfo>,
        kandidaten: List<SyncKandidat>
    ): Map<String, AlarmInfo> {
        val offen = existingAlarms.filter { it.eventId.isNotEmpty() }.toMutableList()
        val ergebnis = mutableMapOf<String, AlarmInfo>()

        // Runde (a): gleiche Kalender-Kennung.
        for (kandidat in kandidaten) {
            val treffer = offen.firstOrNull { it.eventId == kandidat.eventId } ?: continue
            offen.remove(treffer)
            ergebnis[kandidat.eventId] = treffer
        }

        // Runde (b): gleiche Weckzeit UND gleiche Schicht.
        // Kandidaten mit einem noch bevorstehenden Wecker zuerst: haetten ein abgelaufener und ein
        // lebender Kandidat dieselbe Weckzeit und dieselbe Schicht, waere es Verschwendung, den
        // einzigen passenden Alarm an den abgelaufenen zu geben (der ihn nur abraeumen wuerde),
        // waehrend der lebende ihn neu anlegen muesste. `sortedBy` ist stabil, die uebrige
        // Reihenfolge bleibt also die der Schichterkennung.
        //
        // Ohne-Eintrag-Wecker (#175) nehmen an Runde (b) auf KEINER Seite teil: ihre Kennung ist
        // das Datum und wechselt nie, Runde (a) findet sie immer. Bekommt ein leerer Tag einen
        // Termin desselben Typs, haetten beide dieselbe Weckzeit und Schicht - die Paarung machte
        // daraus eine stille Uebernahme, und die neue Schicht meldete sich nie.
        val nochOffeneKandidaten = kandidaten
            .filter { it.eventId !in ergebnis && !it.eventId.startsWith(OHNE_EINTRAG_PRAEFIX) }
            .sortedBy { if (it.neuerAlarm != null) 0 else 1 }
        for (kandidat in nochOffeneKandidaten) {
            val treffer = offen.firstOrNull {
                !istOhneEintragWecker(it) &&
                    it.triggerTime == kandidat.triggerTime && it.shiftId == kandidat.shiftId
            } ?: continue
            offen.remove(treffer)
            ergebnis[kandidat.eventId] = treffer
        }

        return ergebnis
    }

    private fun createAlarmFromShiftMatch(shiftMatch: ShiftMatch, eventId: String, eventChecksum: String): AlarmInfo {
        val alarmTime = shiftMatch.calculatedAlarmTime
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        
        return AlarmInfo(
            id = shiftMatch.calendarEvent.id.hashCode(), // Convert String ID to Int
            shiftId = shiftMatch.shiftDefinition.id,
            shiftName = shiftMatch.shiftDefinition.name,
            triggerTime = alarmTime,
            formattedTime = formatAlarmTime(alarmTime),
            eventId = eventId,
            eventChecksum = eventChecksum,
            shiftEndTime = shiftMatch.calendarEvent.endTime
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli(),
            shiftStartTime = shiftMatch.calendarEvent.startTime
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli(),
            isSilent = shiftMatch.shiftDefinition.isSilent
        )
    }
    
    /**
     * Formatiert Alarm-Zeit für Anzeige (AlarmInfo.formattedTime)
     */
    fun formatAlarmTime(timeInMillis: Long): String {
        val instant = java.time.Instant.ofEpochMilli(timeInMillis)
        val localDateTime = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
        return DateTimeFormatter.ofPattern(DateTimeFormats.STANDARD_DATETIME).format(localDateTime)
    }
    
}
