package com.github.f1rlefanz.cf_alarmfortimeoffice.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.MainActivity
import com.github.f1rlefanz.cf_alarmfortimeoffice.R
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.CalendarUnavailableNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.DirectBootAlarmStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.auth.manager.OAuth2TokenManager
import com.github.f1rlefanz.cf_alarmfortimeoffice.auth.manager.TokenException
import com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.FehlschlagArt
import com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.fehlschlagArt
import com.github.f1rlefanz.cf_alarmfortimeoffice.data.CalendarSelectionRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.di.qualifiers.MainDataStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftRecognitionEngine
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.ICalendarUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IShiftUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.ExakteAlarme
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.SimpleFileTree
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Hilt EntryPoint that lets [AlarmMaintenanceService.getLastMaintenanceTime] (a static/companion
 * helper called from Compose UI, e.g. SettingsTabContent, without an AlarmMaintenanceService
 * instance) reach the Hilt-managed [MainDataStore]. Same pattern as HueSmartSchedulerEntryPoint /
 * HueBridgeConnectionManagerEntryPoint.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AlarmMaintenanceEntryPoint {
    @MainDataStore
    fun mainDataStore(): DataStore<Preferences>

    /**
     * Der Device-Protected-Spiegel der Master-Pause — synchron lesbar und damit der einzige Weg,
     * den Pausenzustand in einem `onReceive()` zu pruefen (`MasterPausePrefs` liegt im
     * CE-Storage und ist nur suspendierend lesbar). Gebraucht vom
     * [AlarmMaintenanceBroadcastReceiver], wenn der Wiederanlauf-Wachhund feuert.
     */
    fun directBootAlarmStore(): DirectBootAlarmStore
}

/**
 * Der offene Raeumauftrag nach einer Kalender-Abwahl — die Entscheidung, was damit zu geschehen
 * ist. Android-frei und als eigenes Top-Level-Objekt, aus demselben Grund wie
 * [MaintenanceLoadDecision]: pruefbar ohne eine `android.app.Service`-Ableitung.
 *
 * WOFUER DAS DA IST: `CalendarViewModel` haelt den Auftrag im
 * [com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.PendingDeselectionCleanupStore] fest, BEVOR
 * es raeumt. Stirbt der Prozess dazwischen (App weggewischt, Force-Stop) oder scheitert das
 * Raeumen, bleibt der Auftrag liegen — und die App wird ihn von allein nie wieder anfassen, weil
 * die Auswahl beim naechsten Start von Anfang an leer ist und der Uebergangs-Merker deshalb nicht
 * mehr greift. Die 6h-Wartung ist der Hintergrundpfad, der ohnehin laeuft; hier gehoert er hin.
 *
 * Die Master-Pause pruefen die Aufrufer VORHER — waehrend der Pause steht ohnehin kein Wecker,
 * und ein Sync wuerde ueber den zentralen Backstop zusaetzlich einen schwebenden Snooze
 * abbrechen.
 */
internal object AbwahlRaeumauftrag {

    /** Was nach dem Durchgang mit dem dauerhaften Merker zu geschehen ist. */
    enum class Merker {
        /** Nichts anfassen: der Auftrag ist weiterhin offen (oder es gab nie einen). */
        BEHALTEN,

        /** Erledigt oder hinfaellig — der Merker darf weg. */
        LOESCHEN
    }

    data class Ergebnis(val geraeumt: Boolean, val merker: Merker)

    /**
     * @param auftragOffen liegt ein Auftrag vor? Ein LESEFEHLER des Merkers ist hier `false` mit
     *   [Merker.BEHALTEN] beim Aufrufer — er darf nie als "kein Auftrag" WEGGESCHRIEBEN werden.
     * @param auswahlIstLeer die LESBAR ermittelte Kalenderauswahl ist leer. Ist sie nicht lesbar,
     *   ruft der Aufrufer diese Funktion gar nicht erst auf: "nicht lesbar" ist keine Abwahl.
     * @param shiftConfigLesen `null` = Konfiguration nicht lesbar. Dann wird NICHT geraeumt
     *   (fail-safe, wie ueberall sonst: ein Defekt im Konfigurations-Store darf keine Wecker
     *   kosten) und der Auftrag bleibt fuer den naechsten Lauf offen.
     * @param raeumen fuehrt `syncAlarms(emptyList(), config)` aus und meldet den Erfolg. Genau
     *   dieser Weg schont manuelle Wecker (`keepManualAlarms`) und schreibt zugleich die
     *   Schichtspannen leer, sonst dimmten Dimmer und DND weiter nach dem alten Dienstplan.
     */
    suspend fun abarbeiten(
        auftragOffen: Boolean,
        auswahlIstLeer: Boolean,
        shiftConfigLesen: suspend () -> com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig?,
        raeumen: suspend (com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig) -> Boolean
    ): Ergebnis {
        if (!auftragOffen) return Ergebnis(geraeumt = false, merker = Merker.BEHALTEN)

        // Es ist wieder ein Kalender ausgewaehlt: der naechste Delta-Sync deckt die Wecker ab,
        // der Auftrag ist hinfaellig. Hier zu raeumen waere sogar falsch - es wuerde die Wecker
        // des neu gewaehlten Dienstplans loeschen.
        if (!auswahlIstLeer) return Ergebnis(geraeumt = false, merker = Merker.LOESCHEN)

        val config = shiftConfigLesen()
            ?: return Ergebnis(geraeumt = false, merker = Merker.BEHALTEN)

        // Ohne Automatik gibt es keine kalenderbasierten Wecker mehr (das Abschalten selbst raeumt
        // sie). `syncAlarms()` naehme in diesem Zweig einen anderen Weg und loeschte auch MANUELLE
        // Wecker - die haben mit dem Kalender nichts zu tun und ueberleben eine Abwahl.
        if (!config.autoAlarmEnabled) return Ergebnis(geraeumt = false, merker = Merker.LOESCHEN)

        return if (raeumen(config)) {
            Ergebnis(geraeumt = true, merker = Merker.LOESCHEN)
        } else {
            // Gescheitert: der Auftrag bleibt offen, der naechste Lauf versucht es erneut.
            Ergebnis(geraeumt = false, merker = Merker.BEHALTEN)
        }
    }
}

/**
 * Reine, Android-freie Entscheidungslogik der 6h-Wartung — bewusst als eigenes Top-Level-Objekt
 * (nicht im Companion von [AlarmMaintenanceService]), damit Unit-Tests sie ohne das Laden einer
 * `android.app.Service`-Ableitung pruefen koennen.
 *
 * GELADEN WIRD BEI JEDEM LAUF (seit 1.48.0). Bis dahin stand hier `shouldLoadEvents`: die
 * Kalender-Abfrage nur bei Puffer < 7 Tage, letzter Abfrage >= 12 h oder naechstem Wecker <= 48 h.
 * Gespart hat das nur den events.list-Aufruf selbst, ein paar Kilobyte - der Token-Schritt davor
 * geht ohnehin bei fast jedem Lauf uebers Netz, das Geraet ist dann schon wach und online. Dafuer
 * sah die App in freien Wochen bis zu 12 h nicht in den Kalender, und "alle 6 Stunden" liess sich
 * dem Nutzer nicht ehrlich sagen. Die Leerlisten-Sperre unten und alle Vollstaendigkeits-Sperren
 * in [AlarmMaintenanceService.performMaintenance] bleiben unveraendert.
 */
internal object MaintenanceLoadDecision {

    /**
     * Entscheidet, ob nach einem Ladevorgang synchronisiert wird.
     *
     * Bewusst NUR an "es liegen ueberhaupt Events vor" gehaengt, NICHT an "es gibt neue
     * Schichten": der Delta-Sync in `AlarmUseCase.syncAlarms()` ist idempotent und beherrscht als
     * einziger Ort auch UPDATE (Schicht verschoben, Event-ID unveraendert) und DELETE (Schicht
     * gestrichen/Krankschreibung). Frueher brach die Wartung bei `newShifts.isEmpty()` ab — genau
     * die beiden Faelle, fuer die der Delta-Sync gebaut wurde, erreichten ihn damit NIE.
     *
     * Die Leerlisten-Sperre ist Pflicht und kein Detail: ein gescheiterter Abruf kann heute
     * `success(emptyList())` liefern, und eine leere Eventliste ist fuer `syncAlarms()` das Signal
     * "alle Alarme loeschen". Fuer eine Wecker-App ist "leer" die gefaehrlichste Luege (gleiche
     * Fail-safe-Logik wie in `BootReceiver.performAlarmRecovery`: lieber ein veralteter Wecker als
     * gar keiner).
     */
    fun shouldSyncAfterLoad(loadedEventCount: Int): Boolean = loadedEventCount > 0
}

/**
 * Die Slots und Zeitpunkte der 6h-Wartungskette — Android-frei und als eigenes Top-Level-Objekt,
 * aus demselben Grund wie [MaintenanceLoadDecision]: pruefbar ohne das Laden einer
 * `android.app.Service`-Ableitung.
 */
internal object WartungsKettenPlanung {

    /**
     * Request-Code der 6h-Wartungskette. EINE Kette, EIN Slot — siehe
     * [AlarmMaintenanceService.scheduleNext].
     *
     * 0 ist der Wert, den BootReceiver, BackgroundServiceManager und MainScreen schon immer
     * benutzt haben; die zweite Kette lief auf 9999 und ist weg.
     */
    const val REGULAER_REQUEST_CODE = 0

    /**
     * EIGENER Slot fuer den Nachhol-Alarm aus [AlarmMaintenanceService.start], bewusst NICHT
     * [REGULAER_REQUEST_CODE].
     *
     * Das ist kein zweiter Planer der 6h-Kette (die Invariante dazu in CLAUDE.md gilt weiter):
     * dieser Alarm ist EINMALIG, plant sich nicht selbst nach und traegt deshalb einen eigenen
     * Code, damit er den einzigen Slot der rollierenden Kette nicht ueberschreibt. Wuerde er
     * Code 0 benutzen, ersetzte er den geplanten naechsten Wartungslauf - der Nachhol-Versuch
     * wuerde die Kette also um Stunden nach vorn ziehen und damit still veraendern.
     */
    const val NACHHOL_REQUEST_CODE = 8801

    /**
     * EIGENER Slot fuer den Wiederanlauf-Wachhund — er haelt die Kette am Leben, wenn dem Geraet
     * ihr einziger Alarm unter den Haenden geloescht wurde.
     *
     * WELCHER ABLAUF GING KAPUTT: Entzieht der Nutzer auf API 31/32 die Berechtigung
     * "Alarme & Erinnerungen" (dort haengt sie an SCHEDULE_EXACT_ALARM und ist jederzeit
     * entziehbar; ab API 33 traegt die App USE_EXACT_ALARM und der Fall existiert nicht), dann
     * loescht das System laut AlarmManager-Doku ALLE mit setExact, setExactAndAllowWhileIdle und
     * setAlarmClock gestellten Alarme — also auch den EINEN auf [REGULAER_REQUEST_CODE], an dem
     * die gesamte Kette haengt. Einen Broadcast gibt es dabei nicht ("This broadcast will *not* be
     * sent when the user revokes the permission"), und alle Aufrufer von
     * [AlarmMaintenanceService.start]/[AlarmMaintenanceService.scheduleNext] setzen Boot,
     * Zeitzonenwechsel oder ein Oeffnen der App voraus. Ohne diesen Wachhund war die Wartung bis
     * zum naechsten Neustart tot: keine neuen Wecker, kein Kalender-Sync, kein Dimmer-/DND-Tick —
     * und nichts davon sichtbar.
     *
     * WARUM DAS KEIN ZWEITER PLANER IST (die CLAUDE.md-Invariante gilt weiter): der Wachhund wird
     * ausschliesslich in [AlarmMaintenanceService.scheduleNext] gestellt, liegt IMMER
     * [WACHHUND_KARENZ_MINUTEN] HINTER dem regulaeren Lauf und wird von jedem erfolgreichen Lauf
     * mitverschoben. Feuert der regulaere Alarm, ist der Wachhund laengst wieder in der Zukunft,
     * bevor er drankaeme — zwei parallele Zyklen koennen so nicht entstehen. Er feuert nur, wenn
     * der regulaere Alarm gar nicht mehr da ist.
     *
     * WARUM INEXAKT GESTELLT: genau darum. `setAndAllowWhileIdle` steht NICHT auf der Loeschliste
     * des Berechtigungsentzugs — ein exakt gestellter Wachhund waere mit demselben Handgriff
     * mitgeloescht worden und damit wertlos.
     *
     * WAS ER LEISTET UND WAS NICHT (hier stand vorher zu viel): Ein inexakt gestellter Alarm
     * traegt beim Feuern KEINE Vordergrunddienst-Startfreigabe — nur ein EXAKTER Alarm steht auf
     * Androids Ausnahmeliste (dieselbe Grenze begruendet den Weck-Notausgang in `AlarmReceiver`
     * und den Fallback in `AlarmManagerService`). Im Zielzustand des Wachhunds ist die
     * Exact-Alarm-Berechtigung aber gerade entzogen. Sein Feuern kann den Wartungslauf also NICHT
     * erzwingen; abgewiesen wuerde er mit `ForegroundServiceStartNotAllowedException`.
     *
     * Was er tut, ist das, was aus dem Hintergrund immer erlaubt ist: er zieht die Kette wieder
     * auf ([AlarmMaintenanceService.scheduleNext] ist reine AlarmManager-Arbeit). Damit ist der
     * Slot kein Einweg-Slot mehr, und in dem Moment, in dem die Berechtigung zurueckkommt, stellt
     * derselbe Weg wieder EXAKTE Alarme — und deren Feuern darf den Dienst dann auch starten. Den
     * sofortigen Wiederanlauf im Vordergrund leistet die Statuskarte
     * (`ui/screens/tabs/StatusPermissionCards.kt`), nicht dieser Wachhund.
     */
    const val WACHHUND_REQUEST_CODE = 8802

    const val INTERVALL_STUNDEN = 6L

    /**
     * Abstand des Wachhunds zum regulaeren Lauf.
     *
     * Nicht kleiner: ein normaler Wartungslauf (Token-Refresh -> Kalender -> Alarme) muss fertig
     * werden und in seinem `finally` [AlarmMaintenanceService.scheduleNext] erreicht haben, bevor
     * der Wachhund drankaeme — sonst startet er den Service ein zweites Mal.
     */
    const val WACHHUND_KARENZ_MINUTEN = 30L

    /**
     * Die beiden Zeitpunkte EINER Runde. Faellt der Abstand auf null, feuert der Wachhund zusammen
     * mit dem regulaeren Lauf und erzeugt genau die zwei parallelen Zyklen, gegen die die
     * Ein-Planer-Invariante existiert.
     */
    data class Zeitpunkte(val regulaer: Long, val wiederanlauf: Long)

    /**
     * Wie weit ein gemerkter Termin mindestens in der Zukunft liegen muss, um behalten zu werden.
     *
     * BEWUSST WINZIG, und das ist die Entscheidung: Jeder Termin, der hier durchfaellt, wird durch
     * jetzt + 6 h ERSETZT - innerhalb dieses Fensters vor dem faelligen Lauf schiebt das Oeffnen
     * der App ihn also doch wieder weg, genau der Fehler, gegen den [zielTermin] existiert. Die
     * Minute aus `RufbereitschaftAbfrage.MINDEST_ABSTAND_MS` passt hier NICHT: dort plant ein
     * Tick seinen eigenen Nachfolger, hier plant der Lauf im `finally` ohnehin jetzt + 6 h.
     * Die eine Sekunde trennt nur den Termin ab, der in diesem Augenblick feuert; ihn noch einmal
     * zu stellen, liesse ihn ein zweites Mal starten (harmlos dank [ServiceRunTracker], aber
     * unnoetig).
     */
    const val BEHALTEN_MINDESTVORLAUF_MS = 1_000L

    /**
     * REIN UND TESTBAR: der Termin, auf den der regulaere Lauf gestellt wird.
     *
     * Ohne [frueherenTerminBehalten] (alle Aufrufer ausser den drei Eintritten in `MainScreen`)
     * immer jetzt + [INTERVALL_STUNDEN] - unveraendert. Mit: der [gemerkterTermin], solange er in
     * (jetzt + [BEHALTEN_MINDESTVORLAUF_MS], jetzt + 6 h] liegt. Dann wird er zwar NEU gestellt,
     * aber nicht verschoben - das repariert eine Kette, die Android unter der Hand geloescht hat,
     * ohne den naechsten Lauf wegzuschieben.
     *
     * Ausserhalb des Fensters gilt wieder jetzt + 6 h: ein VERGANGENER Termin heisst, der Lauf
     * laeuft gerade (sein `finally` plant ohnehin neu) oder die Kette ist tot; ein Termin weiter
     * als 6 h voraus kann nur nach einem Zurueckstellen der Uhr entstehen.
     */
    fun zielTermin(jetzt: Long, gemerkterTermin: Long?, frueherenTerminBehalten: Boolean): Long {
        val regulaer = jetzt + TimeUnit.HOURS.toMillis(INTERVALL_STUNDEN)
        if (!frueherenTerminBehalten || gemerkterTermin == null) return regulaer
        val imFenster = gemerkterTermin > jetzt + BEHALTEN_MINDESTVORLAUF_MS && gemerkterTermin <= regulaer
        return if (imFenster) gemerkterTermin else regulaer
    }

    /**
     * Regulaerer Lauf und Wachhund EINER Runde. Der Wachhund rechnet vom ZIEL, nicht von jetzt:
     * bleibt der Termin stehen, muss er ihm folgen - sonst laege er bis zu 6 h hinter dem Lauf, den
     * er absichern soll.
     */
    fun zeitpunkte(
        jetzt: Long,
        gemerkterTermin: Long? = null,
        frueherenTerminBehalten: Boolean = false
    ): Zeitpunkte {
        val regulaer = zielTermin(jetzt, gemerkterTermin, frueherenTerminBehalten)
        return Zeitpunkte(
            regulaer = regulaer,
            wiederanlauf = regulaer + TimeUnit.MINUTES.toMillis(WACHHUND_KARENZ_MINUTEN)
        )
    }

    /**
     * Fuer die Status-Karte: der gemerkte Termin, wenn er noch bevorsteht - sonst `null`, und die
     * Zeile entfaellt. Ein vergangener Termin ist kein "naechster" Abgleich mehr; ob die Kette
     * dann laeuft, sagt "Zuletzt nachgesehen" darueber, nichts wird erfunden.
     */
    fun anzeigeTermin(gemerkterTermin: Long?, jetzt: Long): Long? =
        gemerkterTermin?.takeIf { it > jetzt }

    /** Obergrenze fuer die Nachholversuche aus [AlarmMaintenanceService.start]. */
    const val MAX_NACHHOLVERSUCHE = 2

    /**
     * Darf ein abgelehnter Vordergrund-Start per Alarm nachgeholt werden?
     *
     * WELCHER ABLAUF OHNE DIESE BREMSE ENTSTAND: Der Nachholversuch war der Rueckfallpfad von
     * [AlarmMaintenanceService.start] und wurde OHNE Zaehler und OHNE Bedingung gestellt — bei
     * fehlender Exact-Alarm-Berechtigung eben inexakt. Nur traegt ein inexakt gestellter Alarm
     * beim Feuern KEINE Vordergrunddienst-Startfreigabe (siehe [WACHHUND_REQUEST_CODE]). Der
     * nachgeholte Start wurde also erneut abgewiesen, stellte den naechsten Nachholversuch, wurde
     * abgewiesen ... — eine sich selbst erhaltende RTC_WAKEUP-Schleife, die das Geraet dauerhaft
     * weckt, ohne je Erfolg zu haben. Aus "Wartung steht still" wurde "Wartung steht still UND
     * der Akku laeuft leer".
     *
     * Deshalb zwei Bedingungen: nachgeholt wird nur, was EXAKT gestellt werden kann (nur das
     * traegt die Freigabe) — und hoechstens [MAX_NACHHOLVERSUCHE] Mal, falls der Start aus einem
     * anderen Grund dauerhaft scheitert. Ohne Berechtigung ist die Wartung fuer diesen Anlass
     * verloren; zurueck kommt sie ueber den Wachhund und die Statuskarte, nicht ueber Wecken im
     * 10-Sekunden-Takt.
     */
    fun darfNachholen(bisherigeVersuche: Int, kannExakteAlarme: Boolean): Boolean =
        kannExakteAlarme && bisherigeVersuche < MAX_NACHHOLVERSUCHE
}

/**
 * Wie reagiert die Wartung auf einen fehlgeschlagenen [OAuth2TokenManager.getValidToken]?
 *
 * WELCHER ABLAUF DAS ERZWUNGEN HAT: Bis v1.40.2 behandelte `performMaintenance` JEDES
 * `isFailure` gleich und poste "Anmeldung erforderlich - bitte oeffne die App und melde dich an".
 * Am 09.09.2026 um 11:48 war die Ursache am Geraet nachweislich ein Funkloch: GoogleAuthUtil warf
 * `java.io.IOException: NetworkError`, eine Sekunde spaeter meldete der Netzbeobachter
 * `hasInternet: false`, und der naechste regulaere Lauf um 17:48 rotierte den Token anstandslos.
 * Der Nutzer wurde also aufgefordert, ein Anmeldeproblem zu beheben, das es nie gab - dieselbe
 * Sorte Fehldiagnose, gegen die weiter unten schon der Kalenderauswahl-Read abgesichert ist
 * ("KEINE Konfigurations-Meldung, die Auswahl ist nur unlesbar").
 *
 * DIE EINSTUFUNG FOLGT DEM VERTRAG VON GoogleAuthUtil, nicht einem Bauchgefuehl: dort heisst
 * `IOException` ausdruecklich "voruebergehend, spaeter erneut versuchen" und `GoogleAuthException`
 * "endgueltig, ohne Zutun des Nutzers wird das nichts". Deshalb entscheidet die URSACHE eines
 * [TokenException.RefreshFailed] und nicht sein Typ. Seit dem Umstieg auf den AuthorizationClient
 * (Oktober 2026), der diesen Vertrag nicht hat, stellt ihn
 * [com.github.f1rlefanz.cf_alarmfortimeoffice.auth.manager.AutorisierungsEinstufung] her - inkl.
 * der Falle, dass GMS ein Funkloch als "Zustimmung noetig" meldet.
 *
 * WARUM "VORUEBERGEHEND" TROTZDEM NICHT STILL BLEIBT: Ein Zustand, der den Alarm-Sync dauerhaft
 * anhaelt, muss sichtbar sein - sonst versiegen die Wecker lautlos. Gemeldet wird deshalb ab dem
 * [SCHWELLE_VORUEBERGEHEND]. Fehlschlag in Folge, und dann mit einem Text, der nichts Falsches
 * behauptet. Genau die Entprellung, die `CalendarUnavailableNotifier` fuer unerreichbare Kalender
 * schon faehrt.
 *
 * Android-frei und damit ohne Emulator pruefbar (wie [MaintenanceLoadDecision]) - Tests in
 * `WartungTokenFehlerTest`.
 */
internal object WartungTokenFehler {

    /** Ab dem wievielten Fehlschlag in Folge eine voruebergehende Stoerung gemeldet wird. */
    const val SCHWELLE_VORUEBERGEHEND = 2

    /**
     * Wie oft eine Netz-Nachholung angefordert werden darf, bevor nur noch die regulaere
     * 6h-Kette uebrig bleibt.
     *
     * OHNE DIESEN DECKEL entstuende eine enge Schleife: die Nachholung haengt an der Bedingung
     * "Netz verfuegbar", und ein Anschluss ohne echten Internetzugang (Hotel-WLAN vor dem Login,
     * Captive Portal) erfuellt sie dauerhaft. Jeder Lauf scheiterte dann erneut mit IOException,
     * forderte sofort die naechste Nachholung an und weckte das Geraet im Minutentakt - derselbe
     * Fehler, gegen den [WartungsKettenPlanung.darfNachholen] existiert, nur an anderer Stelle.
     */
    const val MAX_NETZ_NACHHOLVERSUCHE = 3

    /** Wie ernst ist der Fehlschlag - muss der Nutzer sich anmelden, oder war es ein Aussetzer? */
    enum class Art { ANMELDUNG, VORUEBERGEHEND }

    data class Meldung(val titel: String, val text: String)

    /**
     * @param meldung was zu posten ist, oder `null` fuer "diesmal nur ins Log".
     * @param netzNachholen ob eine Wartung angefordert werden soll, sobald wieder Netz da ist.
     */
    data class Entscheidung(
        val art: Art,
        val meldung: Meldung?,
        val neuerZaehler: Int,
        val neuBereitsGemeldet: Boolean,
        val netzNachholen: Boolean
    )

    private val ANMELDUNG_MELDUNG = Meldung(
        titel = "Anmeldung erforderlich",
        text = "Dein Kalender kann nicht synchronisiert werden. Bitte öffne die App und melde dich an."
    )

    /**
     * Der Text behauptet bewusst KEINE Dauer ("seit Stunden"): dank der Netz-Nachholung koennen
     * zwei Fehlschlaege in Folge auch wenige Minuten auseinanderliegen.
     */
    private val STOERUNG_MELDUNG = Meldung(
        titel = "Kalender-Synchronisation gestört",
        text = "CF-Alarm konnte den Kalender bei mehreren Versuchen in Folge nicht abrufen — " +
            "meist liegt das an der Netzverbindung. Bereits gestellte Wecker bleiben; neue " +
            "Dienstplan-Änderungen kommen erst an, wenn die Verbindung wieder steht."
    )

    /**
     * Exhaustives `when` ueber die versiegelte [TokenException]: ein kuenftiger Subtyp laesst
     * diese Stelle nicht mehr uebersetzen, statt still in einen Default zu fallen.
     *
     * Alles, was keine [TokenException] ist, gilt als VORUEBERGEHEND. Das ist die vorsichtigere
     * Richtung: eine unbekannte Ursache rechtfertigt keine Behauptung ueber die Anmeldung, und
     * sichtbar wird sie ueber die Entprellung trotzdem.
     */
    fun einstufe(fehler: Throwable?): Art = when (fehler) {
        is TokenException.NoTokenAvailable,
        is TokenException.AuthorizationExpired,
        is TokenException.AuthorizationFailed,
        is TokenException.ConsentRequired,
        is TokenException.SecurityViolation,
        is TokenException.PendingAuthorization,
        is TokenException.NoActivityContext -> Art.ANMELDUNG

        // Speicher kaputt (Tink/DataStore) - eine Neuanmeldung repariert daran nichts.
        is TokenException.StorageFailed -> Art.VORUEBERGEHEND

        is TokenException.RefreshFailed ->
            if (istNetzursache(fehler)) Art.VORUEBERGEHEND else Art.ANMELDUNG

        else -> Art.VORUEBERGEHEND
    }

    /**
     * Steckt irgendwo im Ursachenpfad eine [java.io.IOException]?
     *
     * Die Kette wird durchlaufen, weil `refresh()` seinen eigenen Fehlschlag noch einmal in ein
     * [TokenException.RefreshFailed] wickelt - die IOException liegt dann zwei Ebenen tief. Der
     * `gesehen`-Merker schuetzt vor einer im Kreis zeigenden `cause`-Kette (bei fremden
     * Bibliotheken nicht auszuschliessen, und eine Endlosschleife im Wartungslauf waere teuer).
     */
    fun istNetzursache(fehler: Throwable?): Boolean {
        val gesehen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var aktuell = fehler
        while (aktuell != null && gesehen.add(aktuell)) {
            if (aktuell is IOException) return true
            aktuell = aktuell.cause
        }
        return false
    }

    /**
     * @param zaehlerVorher Fehlschlaege in Folge VOR diesem Lauf.
     * @param bereitsGemeldet ob fuer die laufende Stoerungsserie schon gemeldet wurde - verhindert,
     *   dass dieselbe Stoerung alle sechs Stunden erneut klingelt.
     */
    fun entscheide(fehler: Throwable?, zaehlerVorher: Int, bereitsGemeldet: Boolean): Entscheidung {
        val art = einstufe(fehler)
        val neuerZaehler = zaehlerVorher + 1

        // Ein echter Anmeldefall meldet SOFORT und bei jedem Lauf: er ist kein Aussetzer, und
        // ohne Zutun des Nutzers bleibt es dabei. Verhalten unveraendert gegenueber v1.40.2.
        if (art == Art.ANMELDUNG) {
            return Entscheidung(
                art = art,
                meldung = ANMELDUNG_MELDUNG,
                neuerZaehler = neuerZaehler,
                neuBereitsGemeldet = true,
                netzNachholen = false
            )
        }

        val meldenFaellig = neuerZaehler >= SCHWELLE_VORUEBERGEHEND && !bereitsGemeldet
        return Entscheidung(
            art = art,
            meldung = if (meldenFaellig) STOERUNG_MELDUNG else null,
            neuerZaehler = neuerZaehler,
            neuBereitsGemeldet = bereitsGemeldet || meldenFaellig,
            // Nur bei echter Netzursache - sonst wartet die Nachholung auf eine Bedingung, die
            // laengst erfuellt ist, und liefe sofort in denselben Fehler.
            netzNachholen = istNetzursache(fehler) && neuerZaehler <= MAX_NETZ_NACHHOLVERSUCHE
        )
    }
}

/**
 * Zaehlt die gleichzeitig laufenden Zyklen eines Service, der pro `onStartCommand` eine Coroutine
 * auf einem GETEILTEN Scope startet, und sagt, WANN mit WELCHER startId abgeraeumt werden darf.
 *
 * WARUM ES DAS GIBT: `stopSelf(startId)` stoppt genau dann, wenn `startId` der zuletzt vergebene
 * ist. Das schuetzt nur den Fall "der FRUEHERE Lauf wird zuerst fertig". Wird der SPAETERE zuerst
 * fertig — etwa weil ein erzwungener Lauf (Zeitzone, Boot, Master-Pause-resume, Re-Login) im Netz
 * haengt, waehrend ein spaeter gestarteter schnell fertig wird (Master-Pause, gescheitertes Token,
 * Treffer im Termin-Zwischenspeicher; bis 1.47 vor allem das inzwischen entfallene Lade-Gate mit
 * "Puffer reicht") —
 * traf sein `stopSelf` den aktuellsten startId, Android zerstoerte den Service, `onDestroy` cancelte
 * den geteilten Scope und riss den noch laufenden frueheren Lauf mitten in `syncAlarms()` ab.
 * Zwischen `deleteAlarm()` und dem folgenden `saveAlarm()`/`scheduleSystemAlarm()` abgeschnitten
 * heisst: fuer diese Schicht existiert bis zum naechsten Wartungslauf KEIN Wecker — und gemeldet
 * haette es niemand, weil der andere Lauf erfolgreich loggte.
 *
 * Deshalb raeumt erst der ZULETZT endende Lauf ab, und zwar mit dem HOECHSTEN bis dahin gesehenen
 * startId (dem, den Android als "letzten Start" kennt).
 *
 * Bewusst ein eigenes, Android-freies Top-Level-Objekt (wie [MaintenanceLoadDecision]), damit
 * Unit-Tests es ohne das Laden einer `android.app.Service`-Ableitung pruefen koennen. Es wird auch
 * vom `DimNotificationService` benutzt, der exakt dasselbe Muster faehrt.
 *
 * Thread-Sicherheit: `onStart` kommt vom Main-Thread (onStartCommand), `onFinish` aus beliebigen
 * Coroutine-Threads. Zaehler und startId muessen GEMEINSAM konsistent sein (zwei Atomics reichen
 * nicht), deshalb ein Monitor statt `AtomicInteger`.
 */
internal class ServiceRunTracker {

    private val lock = Any()
    private var activeRuns = 0
    private var latestStartId = 0

    /** Meldet einen begonnenen Lauf an. Auf dem Main-Thread aufzurufen (onStartCommand). */
    fun onStart(startId: Int) = synchronized(lock) {
        activeRuns++
        // max() statt blindem Zuweisen: Android vergibt startIds aufsteigend, aber der Vergleich
        // macht die Invariante explizit — abgeraeumt wird mit dem hoechsten je gesehenen Start.
        if (startId > latestStartId) latestStartId = startId
    }

    /**
     * Meldet einen beendeten Lauf ab — MUSS aus einem `finally` kommen, damit auch der
     * Ausnahme- und der Abbruchpfad den Zaehler senken. Ein dauerhaft haengender Lauf haelt den
     * Service offen; das ist unveraendert zur Lage vor dieser Klasse (auch `stopSelf` stand schon
     * immer im `finally`) und wird von Androids eigenem Foreground-Service-Timeout gedeckelt.
     *
     * @return die startId fuer `stopSelf(...)`, oder `null`, wenn noch ein Lauf arbeitet.
     */
    fun onFinish(): Int? = synchronized(lock) {
        if (activeRuns > 0) activeRuns--
        if (activeRuns == 0) latestStartId else null
    }

    /** Nur fuer Tests/Diagnose: Anzahl der aktuell laufenden Zyklen. */
    fun activeRunCount(): Int = synchronized(lock) { activeRuns }
}

/**
 * Kurzlebiger Vordergrunddienst der 6h-Wartungskette, ausgeloest per exaktem Alarm; einziger
 * Planer ist [scheduleNext]. Ablauf: [performMaintenance], Leerlisten-Sperre: [MaintenanceLoadDecision].
 */
@AndroidEntryPoint
class AlarmMaintenanceService : Service() {

    @Inject lateinit var tokenManager: OAuth2TokenManager
    @Inject lateinit var alarmUseCase: IAlarmUseCase
    @Inject lateinit var calendarUseCase: ICalendarUseCase
    @Inject lateinit var shiftUseCase: IShiftUseCase
    @Inject lateinit var calendarSelectionRepository: CalendarSelectionRepository
    @Inject lateinit var shiftRecognitionEngine: ShiftRecognitionEngine
    @Inject @MainDataStore lateinit var mainDataStore: DataStore<Preferences>

    @Inject
    lateinit var dimmerModellMigration:
        com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimmerModellMigration

    @Inject
    lateinit var zeitkettenArmierer: com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer

    @Inject
    lateinit var masterPausePrefs: com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs

    @Inject
    lateinit var calendarUnavailableNotifier: CalendarUnavailableNotifier

    @Inject
    lateinit var freieTageStore: com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore

    @Inject
    lateinit var pendingDeselectionCleanupStore:
        com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.PendingDeselectionCleanupStore

    @Inject lateinit var wartungStoerungPrefs: WartungStoerungPrefs

    /**
     * #291: Setter-Injektion mit Default statt `lateinit` - die Tests, die diesen Dienst per
     * `AlarmMaintenanceService().apply { ... }` bauen, bleiben so unveraendert.
     */
    @set:Inject
    var eigeneWeckerAbgleich: com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher =
        com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher.KEINER

    @Inject lateinit var wartungNetzNachholer: WartungNetzNachholer

    @Inject
    lateinit var rufbereitschaftMigration:
        com.github.f1rlefanz.cf_alarmfortimeoffice.shift.RufbereitschaftMigration

    @Inject
    lateinit var typModellMigration: com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.TypModellMigration

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Siehe [ServiceRunTracker]: erst der zuletzt endende Zyklus darf den Service abraeumen. */
    private val runTracker = ServiceRunTracker()

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "alarm_maintenance"
        private const val NOTIFICATION_ID = 1001

        /**
         * Die EINE Kennung aller Handlungs-Meldungen dieses Dienstes (Anmeldung, keine Kalender,
         * Schicht-Konfiguration, Synchronisation gestoert). Sie teilen sie sich bewusst - es soll
         * immer nur die aktuellste dieser Meldungen stehen. Wer sie abraeumt, muss deshalb wissen,
         * dass er die eigene abraeumt (siehe [quittiereTokenErfolg]).
         */
        internal const val ACTION_REQUIRED_NOTIFICATION_ID = 1002

        // Slots, Intervall und Karenz der Kette liegen in WartungsKettenPlanung - Android-frei und
        // damit pruefbar. Der Wachhund-Slot dort traegt die Begruendung, warum es ihn gibt.

        /** Kurz, aber nicht sofort: der Wurf kommt aus dem Hintergrund, ein Alarm darf das. */
        private const val CATCHUP_DELAY_MS = 10_000L

        /**
         * Erzwingt die Kalender-Abfrage DIREKT bei Google, am Zwischenspeicher der Termine
         * vorbei (`forceRefresh`, Gueltigkeit 15 min). Geladen und synchronisiert wird seit 1.48.0
         * bei jedem Lauf; das Flag entscheidet nur noch, ob ein Treffer von eben genuegt. Gesetzt
         * u. a. vom [TimezoneChangeReceiver] und vom Boot-Pfad - Anlaesse, bei denen ein
         * Treffer wertlos waere (er haelt die Wanduhr-Zeiten der alten Zone).
         */
        const val EXTRA_FORCE_SYNC = "force_sync"

        /**
         * Zaehler der bereits unternommenen Nachholversuche — reist im Intent des Nachhol-Alarms
         * mit, damit [WartungsKettenPlanung.darfNachholen] eine Obergrenze durchsetzen kann. Ohne
         * ihn haette ein dauerhaft abgelehnter Vordergrund-Start sich selbst endlos nachgestellt.
         */
        const val EXTRA_NACHHOLVERSUCHE = "nachholversuche"

        /**
         * Markiert den Broadcast des Wiederanlauf-Wachhunds. Nur er zieht die Kette im Empfaenger
         * selbst wieder auf — der regulaere Lauf tut das in seinem eigenen `finally`.
         */
        const val EXTRA_WACHHUND = "wachhund"

        private val KEY_LAST_MAINTENANCE = longPreferencesKey("last_maintenance_time")

        /**
         * Zeitpunkt der letzten ECHTEN, erfolgreichen und nicht-leeren Kalender-Abfrage DIESES
         * Dienstes - angezeigt als "Termine zuletzt abgerufen" im Status-Tab.
         *
         * Bewusst ein EIGENER Schluessel und nicht [KEY_LAST_MAINTENANCE]: der wird auch aus dem
         * Vordergrund-Sync und nach einem Raeumauftrag gestempelt und sagt deshalb nichts darueber,
         * wann der Hintergrund zuletzt Termine geholt hat. (Bis 1.47 stempelte ihn ausserdem der
         * Skip-Zweig des inzwischen entfallenen Lade-Gates.)
         */
        private val KEY_LAST_EVENT_LOAD = longPreferencesKey("last_event_load_time")

        /**
         * Gets the timestamp of the last successful maintenance.
         *
         * Suspends to read the @MainDataStore (resolved via Hilt EntryPoint, since this is a
         * static helper called without a Service instance - e.g. from SettingsTabContent's
         * LaunchedEffect). Callers must invoke this from a coroutine.
         */
        suspend fun getLastMaintenanceTime(context: Context): Long {
            val dataStore = EntryPointAccessors
                .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
                .mainDataStore()
            return dataStore.data.first()[KEY_LAST_MAINTENANCE] ?: 0L
        }

        /**
         * Zeitpunkt der letzten ECHTEN Kalender-Abfrage im Hintergrund - fuer die Anzeige im
         * Status-Tab.
         *
         * WARUM ES DIESEN ZWEITEN LESER BRAUCHT: [getLastMaintenanceTime] beantwortet die Frage
         * "wann wurde zuletzt abgeglichen" und wird auch aus dem Vordergrund und nach einem
         * Raeumauftrag gestempelt (bis 1.47 ausserdem, wenn der Lauf das Laden UEBERSPRANG). Als
         * Auskunft "wann hat der Hintergrund zuletzt Termine geholt" taugt er deshalb nicht.
         * Genau dafuer existiert [KEY_LAST_EVENT_LOAD].
         */
        suspend fun getLastEventLoadTime(context: Context): Long {
            val dataStore = EntryPointAccessors
                .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
                .mainDataStore()
            return dataStore.data.first()[KEY_LAST_EVENT_LOAD] ?: 0L
        }

        /**
         * Derselbe Zeitstempel wie [getLastEventLoadTime] als Flow - fuer `MainActivity`, die
         * damit merkt, dass ein Hintergrundlauf (Nachfass nach "TimeOffice öffnen",
         * Rufbereitschafts-Abfrage, 6h-Lauf) WAEHREND die App offen ist neue Termine geholt hat.
         * Der erste Wert ist der aktuelle Stand. Nur Lesen; geschrieben wird allein hier im Dienst.
         * Der Store wird erst beim Sammeln aufgeloest: so landet auch ein Fehler dabei beim
         * `catch` des Sammlers, statt schon beim Bauen des Flows zu werfen.
         */
        fun beobachteLetztenTerminabruf(context: Context): Flow<Long> = flow {
            emitAll(
                EntryPointAccessors
                    .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
                    .mainDataStore()
                    .data
                    .map { it[KEY_LAST_EVENT_LOAD] ?: 0L }
            )
        }.distinctUntilChanged()

        /**
         * Stamps "now" as the last sync time.
         *
         * Wird zusätzlich aus dem VORDERGRUND-Sync (CalendarViewModel → syncAlarms) aufgerufen,
         * damit "Letzter Sync" den tatsächlich letzten Sync widerspiegelt und nicht nur den
         * 6h-Hintergrundlauf. Ein alter Wert bleibt damit das ehrliche Signal "seit X nichts
         * synchronisiert" (weder Vordergrund noch Hintergrund).
         */
        suspend fun recordSyncTime(context: Context) {
            val dataStore = EntryPointAccessors
                .fromApplication(context.applicationContext, AlarmMaintenanceEntryPoint::class.java)
                .mainDataStore()
            dataStore.edit { it[KEY_LAST_MAINTENANCE] = System.currentTimeMillis() }
        }

        /**
         * Startet den Wartungslauf. FAENGT den abgelehnten Vordergrund-Start HIER, nicht bei den
         * Aufrufern: `ACTION_TIMEZONE_CHANGED` ist nicht von Androids Hintergrund-Startverbot
         * ausgenommen, und eine Exception aus `onReceive()` reisst den Prozess mit. Nachgeholt wird
         * nur per EXAKTEM Alarm (ein inexakter traegt die Freigabe nicht), gedeckelt durch
         * [WartungsKettenPlanung.darfNachholen]. Hergang: Skill cfalarm-wecker-und-boot.
         *
         * @param forceSync holt die Termine am Zwischenspeicher vorbei direkt bei Google (siehe
         *   [EXTRA_FORCE_SYNC]). Geladen und synchronisiert wird auch ohne das Flag bei jedem
         *   Lauf. Default false — die regulaere 6h-Kette setzt es nicht.
         * @param nachholVersuche wie viele Nachholversuche dieser Anlass schon hinter sich hat.
         *   Setzt nur der [AlarmMaintenanceBroadcastReceiver] aus dem Intent des Nachhol-Alarms.
         */
        fun start(context: Context, forceSync: Boolean = false, nachholVersuche: Int = 0) {
            val intent = Intent(context, AlarmMaintenanceService::class.java)
                .putExtra(EXTRA_FORCE_SYNC, forceSync)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Logger.w(
                    LogTags.MAINTENANCE,
                    "⚠️ WARTUNG: Vordergrund-Start abgelehnt (App im Hintergrund, Anlass nicht " +
                        "ausgenommen) - Nachholversuch wird geprueft",
                    e
                )
                scheduleCatchUp(context, forceSync, nachholVersuche)
            }
        }

        /**
         * Nachhol-Alarm fuer [start] — gedeckelt, siehe [WartungsKettenPlanung.darfNachholen].
         *
         * Selbst wieder in try/catch: eine entzogene Exact-Alarm-Berechtigung darf aus dem
         * Fehlerpfad keinen zweiten Absturz machen.
         */
        private fun scheduleCatchUp(context: Context, forceSync: Boolean, bisherigeVersuche: Int) {
            try {
                val alarmManager = context.getSystemService(ALARM_SERVICE) as AlarmManager
                val canBeExact = ExakteAlarme.erlaubt(alarmManager)

                // NUR exakt und nur gedeckelt. Ein inexakt gestellter Nachholversuch traegt beim
                // Feuern keine Vordergrunddienst-Startfreigabe und wuerde sich selbst endlos
                // nachstellen - die Begruendung steht vollstaendig an darfNachholen().
                if (!WartungsKettenPlanung.darfNachholen(bisherigeVersuche, canBeExact)) {
                    Logger.w(
                        LogTags.MAINTENANCE,
                        "⚠️ WARTUNG: kein Nachholversuch (Versuche=$bisherigeVersuche, " +
                            "exakteAlarme=$canBeExact) - dieser Anlass faellt aus. Zurueck kommt " +
                            "die Kette ueber den Wiederanlauf-Wachhund bzw. die Statuskarte."
                    )
                    return
                }

                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    WartungsKettenPlanung.NACHHOL_REQUEST_CODE,
                    Intent(context, AlarmMaintenanceBroadcastReceiver::class.java)
                        .putExtra(EXTRA_FORCE_SYNC, forceSync)
                        .putExtra(EXTRA_NACHHOLVERSUCHE, bisherigeVersuche + 1),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val triggerAt = System.currentTimeMillis() + CATCHUP_DELAY_MS
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
                Logger.w(
                    LogTags.MAINTENANCE,
                    "⚠️ WARTUNG: Nachholversuch ${bisherigeVersuche + 1}/" +
                        "${WartungsKettenPlanung.MAX_NACHHOLVERSUCHE} in ${CATCHUP_DELAY_MS / 1000}s geplant"
                )
            } catch (e: Exception) {
                Logger.e(LogTags.MAINTENANCE, "❌ WARTUNG: auch der Nachhol-Alarm scheiterte", e)
            }
        }

        /**
         * Stellt den naechsten Wartungslauf — der EINZIGE Planer der Kette (ein zweiter auf
         * Request-Code 9999 lief frueher parallel; Hergang: Skill cfalarm-wecker-und-boot).
         * canScheduleExactAlarms() wird geprueft, weil setExactAndAllowWhileIdle() ohne die
         * Berechtigung wirft (API 31/32). Stellt auch den Wachhund [armiereWiederanlauf] - bleibt
         * EIN Planer, siehe [WartungsKettenPlanung.WACHHUND_REQUEST_CODE].
         *
         * @param frueherenTerminBehalten `true` NUR fuer die Eintritte in den Hauptbereich
         *   (`MainScreen`): ein gemerkter Termin in den naechsten 6 h bleibt stehen und wird nur
         *   neu gestellt, statt auf jetzt + 6 h zu ruecken - sonst schob jedes Oeffnen der App den
         *   faelligen Lauf weg. Alle anderen Aufrufer (Wartungs-`finally`, Boot, Master-Pause
         *   `resume()`, Wachhund) planen bewusst ab jetzt. Regel: [WartungsKettenPlanung.zielTermin].
         */
        fun scheduleNext(context: Context, frueherenTerminBehalten: Boolean = false) {
            val alarmManager = context.getSystemService(ALARM_SERVICE) as AlarmManager

            // Gelesen wird nur, wer behalten will - der Default-Weg braucht den Merker nicht.
            val gemerkt = if (frueherenTerminBehalten) WartungsKettenTermin.lies(context) else null
            val zeitpunkte = WartungsKettenPlanung.zeitpunkte(
                jetzt = System.currentTimeMillis(),
                gemerkterTermin = gemerkt,
                frueherenTerminBehalten = frueherenTerminBehalten
            )
            val behalten = gemerkt != null && zeitpunkte.regulaer == gemerkt
            val pendingIntent = wartungsPendingIntent(context, WartungsKettenPlanung.REGULAER_REQUEST_CODE)

            // Hier bewusst nur die Frage ueber ExakteAlarme, das Stellen direkt: `wartungsPendingIntent`
            // liefert einen Plattform-Typ, und die Charakterisierungstests (JVM, Android-Stubs)
            // laufen mit einem null-PendingIntent durch die echte Kette.
            if (ExakteAlarme.erlaubt(alarmManager)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, zeitpunkte.regulaer, pendingIntent)
            } else {
                Logger.w(
                    LogTags.MAINTENANCE,
                    "Keine Berechtigung fuer exakte Alarme - Wartung laeuft ungenau (setAndAllowWhileIdle)"
                )
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, zeitpunkte.regulaer, pendingIntent)
            }

            armiereWiederanlauf(context, alarmManager, zeitpunkte.wiederanlauf)

            // ERST NACH dem Stellen: ein Merker ohne gestellten Alarm verwiese auf einen Lauf, den
            // es nicht gibt. Wirft nie (siehe WartungsKettenTermin).
            WartungsKettenTermin.merke(context, zeitpunkte.regulaer)

            Logger.business(
                LogTags.MAINTENANCE,
                "⏰ Next maintenance scheduled for ${Date(zeitpunkte.regulaer)} " +
                    "(${if (behalten) "Termin behalten" else "ab jetzt geplant"}, " +
                    "Wiederanlauf-Wachhund ${Date(zeitpunkte.wiederanlauf)})"
            )
        }

        /**
         * Fuer die Status-Karte: der gemerkte Termin des naechsten regulaeren Laufs, 0 = keiner
         * (noch nie gestellt, Master-Pause, nicht lesbar). Synchrone SharedPreferences, deshalb
         * vom Main-Thread weg gelesen.
         */
        suspend fun naechsterRegulaererLauf(context: Context): Long =
            withContext(Dispatchers.IO) { WartungsKettenTermin.lies(context) ?: 0L }

        /**
         * EINE Stelle fuer den PendingIntent der Kette. Setzen und Abbrechen MUESSEN denselben
         * Request-Code, dieselbe Ziel-Komponente und dieselben Flags benutzen, sonst trifft
         * `alarmManager.cancel()` einen zweiten, unabhaengigen PendingIntent statt des gesetzten
         * Alarms — und die Master-Pause haette die Kette nur scheinbar gekappt.
         *
         * Das EXTRA gehoert bewusst nicht zu dieser Aufzaehlung: `Intent.filterEquals()` (und
         * damit das Zuordnen eines PendingIntent) vergleicht Action, Daten, Typ, Paket, Komponente
         * und Kategorien — nicht die Extras. Der Wachhund-Marker unterscheidet die beiden Alarme
         * also NICHT; das leistet allein der Request-Code. Er reist nur mit, damit der Empfaenger
         * weiss, wer ihn geweckt hat.
         */
        /*
         * KEIN expliziter Rueckgabetyp - der inferierte PLATTFORMTYP ist hier Absicht, und die
         * Zeile darf nicht "aufgeraeumt" werden. Mit `: PendingIntent` erzeugt Kotlin eine
         * Intrinsics-Null-Pruefung; im Unit-Test-Modus (isReturnDefaultValues -> die statische
         * Android-Methode liefert null) wirft die. Der Wurf lief in MasterPauseUseCase.pause() in
         * das per-Abhaengigkeit-try/catch und verschluckte dort BEIDE cancel()-Aufrufe der
         * Wartungskette: der Test sah "null Interaktionen" statt einer falschen Anzahl, also genau
         * die Zusicherung nicht mehr, die die Master-Pause traegt. Am Geraet ist es folgenlos
         * (getBroadcast liefert mit FLAG_UPDATE_CURRENT nie null), im Test verdeckt es alles.
         * `: PendingIntent?` ist keine Alternative - AlarmManager.cancel/setExact* sind @NonNull.
         */
        private fun wartungsPendingIntent(
            context: Context,
            requestCode: Int,
            istWachhund: Boolean = false
        ) =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, AlarmMaintenanceBroadcastReceiver::class.java)
                    .putExtra(EXTRA_WACHHUND, istWachhund),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /**
         * Stellt den Wiederanlauf-Wachhund — siehe [WartungsKettenPlanung.WACHHUND_REQUEST_CODE] fuer den
         * Ablauf, der ohne ihn kaputt ging.
         *
         * Bewusst IMMER inexakt, auch wenn die Berechtigung gerade da ist: exakt gestellt waere
         * er beim Entzug mitgeloescht worden und damit genau in dem Fall weg, fuer den er
         * existiert. Der Wurf wird gefangen: der Wachhund ist eine Zusatzsicherung, sein
         * Scheitern darf den regulaeren Lauf oben nicht mit umreissen.
         */
        private fun armiereWiederanlauf(
            context: Context,
            alarmManager: AlarmManager,
            triggerAt: Long
        ) {
            try {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    wartungsPendingIntent(
                        context,
                        WartungsKettenPlanung.WACHHUND_REQUEST_CODE,
                        istWachhund = true
                    )
                )
            } catch (e: Exception) {
                Logger.w(
                    LogTags.MAINTENANCE,
                    "⚠️ WARTUNG: Wiederanlauf-Wachhund konnte nicht gestellt werden - ein " +
                        "Berechtigungsentzug bliebe bis zum naechsten Neustart unbemerkt",
                    e
                )
            }
        }

        /**
         * Kappt die 6h-Wartungskette (Master-Pause).
         *
         * Baut denselben Intent/PendingIntent wie [scheduleNext] (gleicher Request-Code
         * [WartungsKettenPlanung.REGULAER_REQUEST_CODE], gleiche Flags) — das ist Pflicht, damit
         * alarmManager.cancel() wirklich den Alarm trifft, den scheduleNext zuletzt gesetzt hat,
         * statt einen zweiten, unabhaengigen PendingIntent zu erzeugen.
         */
        fun cancelNext(context: Context) {
            val alarmManager = context.getSystemService(ALARM_SERVICE) as AlarmManager

            alarmManager.cancel(wartungsPendingIntent(context, WartungsKettenPlanung.REGULAER_REQUEST_CODE))

            // Der Wachhund MUSS mit weg: er startet die Kette aus sich heraus neu, und ein
            // Wiederanlauf trotz Master-Pause waere genau der Zustand, den pause() herstellen
            // soll. Vergisst man ihn, kaeme die pausierte Wartung 30 Minuten spaeter von selbst
            // zurueck.
            alarmManager.cancel(
                wartungsPendingIntent(
                    context,
                    WartungsKettenPlanung.WACHHUND_REQUEST_CODE,
                    istWachhund = true
                )
            )

            // Und der gemerkte Termin mit: sonst stuende im Status-Tab waehrend der Pause ein
            // "Naechster Abgleich im Hintergrund", der nie kommt. Nach den beiden cancel(), damit
            // ein Fehler hier das Kappen nicht verhindert (wirft ohnehin nie).
            WartungsKettenTermin.vergiss(context)

            Logger.business(
                LogTags.MAINTENANCE,
                "⏸️ Wartungskette pausiert (Master-Pause aktiv) - regulaerer Lauf und " +
                    "Wiederanlauf-Wachhund abgebrochen"
            )
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
    
    override fun onCreate() {
        super.onCreate()
        Logger.d(LogTags.MAINTENANCE, "AlarmMaintenanceService created")
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val forceSync = intent?.getBooleanExtra(EXTRA_FORCE_SYNC, false) == true
        Logger.business(
            LogTags.MAINTENANCE,
            "🔧 Maintenance service started${if (forceSync) " (erzwungener Lauf)" else ""}"
        )

        // Create notification and start foreground
        val notification = createNotification()
        startForeground(NOTIFICATION_ID, notification)

        // VOR dem launch und auf dem Main-Thread: sonst koennte ein bereits laufender Zyklus
        // zwischen startForeground() und dem Anmelden dieses Laufs fertig werden, den Zaehler auf
        // 0 sehen und den Service abraeumen, waehrend dieser Start schon quittiert ist.
        runTracker.onStart(startId)

        // Perform maintenance in background
        serviceScope.launch {
            try {
                performMaintenance(forceSync)
            } catch (e: Exception) {
                Logger.e(LogTags.MAINTENANCE, "Maintenance failed with exception", e)
            } finally {
                // withContext(NonCancellable): der Abschluss MUSS auch nach einer Cancellation laufen -
                // sonst laufen weder scheduleNext() noch stopSelf(startId), und die Kette ist bis
                // zum naechsten Boot tot (Skill cfalarm-wecker-und-boot).
                withContext(NonCancellable) {
                    // Eigenes try/catch um den DataStore-Read: ist @MainDataStore gerade nicht
                    // lesbar (IOException, korrupte Datei), darf das die Neuplanung nicht
                    // verhindern. Im Zweifel NICHT pausiert annehmen - ein ueberfluessiger
                    // Wartungslauf ist harmlos, eine abgerissene Kette ist der teuerste,
                    // weil unsichtbare Ausfall.
                    val paused = try {
                        masterPausePrefs.pausedNow()
                    } catch (e: Exception) {
                        Logger.w(
                            LogTags.MAINTENANCE,
                            "Master-Pause-Status nicht lesbar - Kette wird sicherheitshalber weitergeplant",
                            e
                        )
                        false
                    }

                    try {
                        // Master-Pause: Kette kappen statt neu zu planen, wenn der Nutzer pausiert hat.
                        if (paused) {
                            cancelNext(applicationContext)
                        } else {
                            scheduleNext(applicationContext)
                        }
                    } catch (e: Exception) {
                        Logger.e(LogTags.MAINTENANCE, "Neuplanung der Wartungskette fehlgeschlagen", e)
                    }

                    // Dimmer/DND/Pre-Alarm-Refresh hier im finally, weil nur er jeden Pfad abdeckt.
                    rescheduleSideChannels(paused)

                    // Abraeumen erst, wenn KEIN Zyklus mehr arbeitet - siehe [ServiceRunTracker];
                    // stopSelf immer mit startId, nie blank.
                    runTracker.onFinish()?.let { stopSelf(it) }
                }
            }
        }

        // Don't restart if killed by system
        return START_NOT_STICKY
    }

    /**
     * Dimmer-, DND- und Pre-Alarm-Refresh-Planung auffrischen (Best-effort).
     *
     * Jeder Block hat sein EIGENES try/catch: keiner der drei darf den jeweils anderen oder die
     * Wartungskette beeintraechtigen. Wirft daher nie - Aufrufer im finally-Block verlassen sich
     * darauf, dass danach noch stopSelf(startId) erreicht wird.
     *
     * Bei aktiver Master-Pause wird abgeschaltet statt neu geplant (gleiches Muster wie
     * `BootReceiver`); `disable()` ruehrt laut Invariante keine persistierten Toggles an.
     */
    private suspend fun rescheduleSideChannels(paused: Boolean) {
        // EINMALIGE DIMMER-MODELLMIGRATION, zweiter Anlass neben MainActivity.onCreate.
        //
        // WARUM SIE HIER STEHEN MUSS: `dim_enabled` ist ein NEUER Schluessel mit Default `false`;
        // solange die Migration nicht lief, liefert computeWindows() eine leere Fensterliste. Wer
        // die App nur zum Wecken benutzt und sie nach einem Play-Auto-Update tagelang nicht
        // oeffnet, haette ab der ersten Nacht danach gar kein Dimmen mehr - und bei DND-Modus 1
        // faellt das Nachtfenster von "Nicht stoeren" gleich mit weg. Der Wartungslauf ist die
        // einzige Kette, die diesen Nutzer trotzdem alle 6 h erreicht.
        //
        // VOR den beiden Bloecken unten, damit derselbe Lauf gleich mit den neuen Fenstergrenzen
        // plant. Die Migration armiert die DIMM-Kette selbst; die DND-Kette kann sie nicht
        // anfassen (`dnd/` liest von `dimmer/`, nie umgekehrt) - hier folgt sie ohnehin direkt.
        // Der Marker macht jeden weiteren Aufruf zum No-op, das Entsperrungs-Gate steckt in der
        // Migration selbst. Eigenes try/catch wie bei den drei Bloecken unten.
        try {
            dimmerModellMigration.migriereEinmalig()
        } catch (e: Exception) {
            Logger.w(LogTags.DIMMER, "Wartung: Dimmer-Modellmigration fehlgeschlagen", e)
        }

        // Gleicher zweiter Anlass fuer die Uebernahme der alten Rufbereitschaft-Auswahl ins
        // Schicht-Flag - VOR den Bloecken unten, damit DND-Cutoff und Rufbereitschafts-Abfrage
        // gleich mit dem uebernommenen Flag planen. Idempotent ueber die Existenz des Altschluessels.
        try {
            rufbereitschaftMigration.migriereEinmalig()
        } catch (e: Exception) {
            Logger.w(LogTags.SHIFT_CONFIG, "Wartung: Rufbereitschaft-Migration fehlgeschlagen", e)
        }

        // UMBAU ETAPPE 3 (#216): derselbe zweite Anlass fuer die Uebernahme von Dimmen und "Nicht
        // stoeren" auf die Typen - NACH den beiden Migrationen oben (sie prueft das selbst), VOR
        // den Nebenketten. Wer die App nach dem Update nicht oeffnet, erreicht sie nur hier.
        try {
            typModellMigration.migriereEinmalig()
        } catch (e: Exception) {
            Logger.w(LogTags.DIMMER, "Wartung: Typ-Modellmigration fehlgeschlagen", e)
        }

        // Die Nebenketten (Dimmer, DND, Pre-Alarm-Refresh, Rufbereitschafts-Abfrage) - Master-Pause
        // raeumt statt zu planen. Die Rufbereitschafts-Abfrage liest die Schichtspannen, die
        // syncAlarms() gerade geschrieben hat, deshalb NACH dem Sync; und hier im finally, damit auch
        // ein uebersprungener oder gescheiterter Lauf sie weiterzieht - dieser Lauf IST an einem
        // Rufbereitschaftstag der stuendliche Tick. Siehe ZeitkettenArmierer.armiereNebenketten.
        zeitkettenArmierer.armiereNebenketten(anlass = "Wartung", pausiert = paused)
    }
    
    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        Logger.d(LogTags.MAINTENANCE, "AlarmMaintenanceService destroyed")
    }
    
    /**
     * Saves the current time as last maintenance timestamp in @MainDataStore.
     * Instance method (not companion) since the service already has the injected
     * mainDataStore available - no need to re-resolve it via EntryPoint.
     */
    private suspend fun saveMaintenanceTime() {
        mainDataStore.edit { prefs ->
            prefs[KEY_LAST_MAINTENANCE] = System.currentTimeMillis()
        }
    }

    /**
     * Stempelt den Zeitpunkt einer erfolgreichen, vollstaendigen und nicht-leeren
     * Kalender-Abfrage - angezeigt als "Termine zuletzt abgerufen" und gelesen von
     * [getLastEventLoadTime].
     */
    private suspend fun saveEventLoadTime() {
        mainDataStore.edit { prefs ->
            prefs[KEY_LAST_EVENT_LOAD] = System.currentTimeMillis()
        }
    }

    /**
     * Arbeitet einen offenen Raeumauftrag nach einer Kalender-Abwahl ab — siehe
     * [AbwahlRaeumauftrag] fuer das Warum.
     *
     * EIGENER try/catch um alles: dieser Schritt ist ein Nachzuegler, nicht die Aufgabe der
     * Wartung. Faellt er aus, muss der Rest (Token, Kalender, Sync) trotzdem laufen.
     */
    private suspend fun arbeiteOffenenRaeumauftragAb() {
        try {
            val offenSeit = pendingDeselectionCleanupStore.pendingSince().getOrElse { error ->
                // NICHT als "kein Auftrag" deuten und schon gar nicht loeschen: dann faellt der
                // Auftrag stillschweigend unter den Tisch und die verwaisten Wecker klingeln
                // weiter. Der naechste Lauf versucht es erneut.
                Logger.w(
                    LogTags.MAINTENANCE,
                    "Offener Raeumauftrag nicht lesbar - bleibt fuer den naechsten Lauf stehen",
                    error
                )
                return
            } ?: return

            // Die Auswahl kommt aus dem SPEICHER, und ein Lesefehler ist keine Abwahl - dann wird
            // nichts geraeumt und der Auftrag bleibt offen. Gleiche Unterscheidung wie unten in
            // STEP 3 und im CalendarViewModel.
            val auswahl = calendarSelectionRepository.getCurrentSelectedCalendarIds()
                .getOrElse { error ->
                    Logger.w(
                        LogTags.MAINTENANCE,
                        "Raeumauftrag vertagt: Kalenderauswahl nicht lesbar (kein Beleg fuer eine Abwahl)",
                        error
                    )
                    return
                }

            val alterStunden = TimeUnit.MILLISECONDS.toHours(System.currentTimeMillis() - offenSeit)
            Logger.business(
                LogTags.MAINTENANCE,
                "🗑️ ABWAHL: offener Raeumauftrag gefunden (seit ${alterStunden}h) - wird abgearbeitet"
            )

            val ergebnis = AbwahlRaeumauftrag.abarbeiten(
                auftragOffen = true,
                auswahlIstLeer = auswahl.isEmpty(),
                shiftConfigLesen = { shiftUseCase.getCurrentShiftConfig().getOrNull() },
                raeumen = { config ->
                    alarmUseCase.syncAlarms(emptyList(), config)
                        .onSuccess { verbleibend ->
                            Logger.business(
                                LogTags.MAINTENANCE,
                                "✅ ABWAHL: nachtraeglich aufgeraeumt - ${verbleibend.size} Wecker " +
                                    "verbleiben (manuelle)"
                            )
                        }
                        .onFailure { e ->
                            Logger.e(
                                LogTags.MAINTENANCE,
                                "❌ ABWAHL: nachtraegliches Aufraeumen fehlgeschlagen - Auftrag bleibt offen",
                                e
                            )
                        }
                        .isSuccess
                }
            )

            if (ergebnis.merker == AbwahlRaeumauftrag.Merker.LOESCHEN) {
                pendingDeselectionCleanupStore.clearIfPending()
                if (!ergebnis.geraeumt) {
                    Logger.business(
                        LogTags.MAINTENANCE,
                        "ABWAHL: Raeumauftrag hinfaellig (wieder ein Kalender ausgewaehlt oder " +
                            "Automatik aus) - verworfen"
                    )
                }
            }

            if (ergebnis.geraeumt) saveMaintenanceTime()
        } catch (e: CancellationException) {
            // Ein Abbruch der Wartung ist kein Fehlschlag des Auftrags - er muss durchschlagen.
            throw e
        } catch (e: Exception) {
            Logger.e(
                LogTags.MAINTENANCE,
                "Raeumauftrag konnte nicht abgearbeitet werden - Wartung laeuft weiter",
                e
            )
        }
    }

    /**
     * Ein fehlgeschlagener Token-Abruf ist NICHT gleich ein Anmeldeproblem. Einstufung,
     * Entprellung und Deckel liegen in [WartungTokenFehler] (Android-frei und dort getestet),
     * hier steht nur die Ausfuehrung.
     *
     * Das Gedaechtnis bekommt eigene try/catch-Klammern: ein unlesbarer oder nicht beschreibbarer
     * Merker darf die MELDUNG nicht verhindern - das waere die teurere Richtung. Bei einem
     * Lesefehler wird deshalb mit dem Default weitergerechnet und ein Schreibfehler nur geloggt.
     */
    private suspend fun behandleTokenFehlschlag(fehler: Throwable?) {
        val zustand = try {
            wartungStoerungPrefs.zustandNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Stoerungs-Merker nicht lesbar - es wird mit dem Default gerechnet", e)
            WartungStoerungPrefs.Zustand()
        }

        val entscheidung = WartungTokenFehler.entscheide(
            fehler = fehler,
            zaehlerVorher = zustand.zaehler,
            bereitsGemeldet = zustand.bereitsGemeldet
        )

        // Das Log-Level folgt der Einstufung: ein Funkloch ist kein Fehler der App. Auffindbar
        // bleiben muss es trotzdem, deshalb WARN und nicht DEBUG - Release-Logs fuehren WARN+,
        // und ohne diese Zeile waere ein spaeterer Vorfall nicht mehr rekonstruierbar.
        val lage = "Art=${entscheidung.art}, ${entscheidung.neuerZaehler}. Fehlschlag in Folge"
        if (entscheidung.art == WartungTokenFehler.Art.ANMELDUNG) {
            Logger.e(LogTags.MAINTENANCE, "Token nicht verfuegbar, Wartung abgebrochen ($lage)", fehler)
        } else {
            Logger.w(
                LogTags.MAINTENANCE,
                "Token voruebergehend nicht erneuerbar, Wartung abgebrochen ($lage)",
                fehler
            )
        }

        entscheidung.meldung?.let { showActionRequiredNotification(it.titel, it.text) }

        if (entscheidung.netzNachholen) wartungNetzNachholer.merkeVor()

        try {
            wartungStoerungPrefs.setZustand(
                zaehler = entscheidung.neuerZaehler,
                bereitsGemeldet = entscheidung.neuBereitsGemeldet
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Stoerungs-Merker nicht schreibbar - die Entprellung beginnt von vorn", e)
        }
    }

    /**
     * Gegenstueck zu [behandleTokenFehlschlag]: ein gueltiges Token beendet die Stoerungsserie.
     *
     * Das Zuruecksetzen haengt am TOKEN, nicht am Gesamterfolg des Laufs - der Zaehler zaehlt
     * Token-Fehlschlaege, und die Wartung steigt danach noch an mehreren Stellen regulaer aus
     * (keine Kalender ausgewaehlt, unvollstaendige oder leere Terminliste, Automatik aus). Waere
     * er an das Ende des Laufs gebunden, bliebe die Entprellung nach einem solchen Lauf
     * faelschlich scharf.
     */
    private suspend fun quittiereTokenErfolg() {
        try {
            val vorher = wartungStoerungPrefs.zuruecksetzenFallsNoetig()
            if (vorher != null) {
                Logger.business(
                    LogTags.MAINTENANCE,
                    "✅ WARTUNG: Stoerungsserie beendet - Token wieder gueltig"
                )
                // DIE MELDUNG WIRD WIEDER EINGESAMMELT - eine Stoerungsmeldung ueber einer
                // funktionierenden App ist dieselbe Sorte Unwahrheit wie die falsche
                // Anmeldeaufforderung, gegen die dieser ganze Pfad existiert.
                //
                // NUR bei `bereitsGemeldet`, und das ist die tragende Bedingung: die ID 1002
                // teilen sich ALLE Meldungen dieses Dienstes, auch "Keine Kalender ausgewaehlt"
                // und "Schicht-Konfiguration nicht lesbar". Blind abzuraeumen koennte eine fremde,
                // weiterhin zutreffende Meldung loeschen. Stand der Merker dagegen auf true, dann
                // war die letzte Meldung nachweislich unsere: jeder Lauf der laufenden Serie ist
                // in Schritt 1 ausgestiegen und kam an keiner anderen Meldestelle vorbei.
                if (vorher.bereitsGemeldet) {
                    runCatching {
                        getSystemService(NotificationManager::class.java)
                            .cancel(ACTION_REQUIRED_NOTIFICATION_ID)
                    }.onFailure {
                        Logger.w(LogTags.MAINTENANCE, "Stoerungsmeldung konnte nicht zurueckgenommen werden", it)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Stoerungs-Merker konnte nicht zurueckgesetzt werden", e)
        }

        // Ausserhalb des try: eine wartende Nachholung ist auch dann gegenstandslos, wenn der
        // Merker gerade nicht schreibbar war. verwirf() faengt selbst.
        wartungNetzNachholer.verwirf()
    }

    /**
     * Uebergibt der Kalender-Warnung, welche Kalender in DIESEM Lauf gescheitert sind - eine leere
     * Menge heisst fuer sie "erholt". Das ist der EINZIGE Weg, auf dem der Nutzer von einem
     * dauerhaft fehlenden Kalender erfaehrt, ohne die App zu oeffnen - und genau das ist der
     * Fehlerfall: die App laeuft ja scheinbar, waehrend die Wecker einer nach dem anderen
     * auslaufen.
     */
    private suspend fun meldeKalenderWarnung(
        gescheitert: Set<String>,
        ausfall: CalendarUnavailableNotifier.Ausfall
    ) = kalenderWarnung { onFetchOutcome(gescheitert, ausfall) }

    /** Jeder Aufruf der Kalender-Warnung aus der Wartung - gefangen, siehe unten. */
    private suspend fun kalenderWarnung(aufruf: suspend CalendarUnavailableNotifier.() -> Unit) {
        try {
            calendarUnavailableNotifier.aufruf()
        } catch (e: CancellationException) {
            // KEIN runCatching hier: das faengt Throwable und damit auch die CancellationException,
            // was der Projekt-Invariante "eine Cancellation laeuft weiter" widerspricht. Wird die
            // Wartung abgebrochen, muss der Abbruch durchschlagen und nicht als "Benachrichtigung
            // fehlgeschlagen" weggeloggt werden.
            throw e
        } catch (e: Exception) {
            // Die Wartungskette darf an einer Benachrichtigung NIEMALS scheitern - sie ist
            // Diagnostik, der Sync darunter ist die eigentliche Aufgabe.
            Logger.e(LogTags.MAINTENANCE, "Kalender-Warnung fehlgeschlagen - Wartung laeuft weiter", e)
        }
    }

    /**
     * Ein Wartungslauf: Aufraeumen (Logs, freie Tage), Master-Pause, Raeumauftrag, Token,
     * Kalender (bei JEDEM Lauf), Fail-safe-Sperren, Delta-Sync.
     *
     * @param forceSync holt die Termine am Zwischenspeicher vorbei - siehe [EXTRA_FORCE_SYNC].
     */
    @VisibleForTesting
    internal suspend fun performMaintenance(forceSync: Boolean) {
        val startTime = System.currentTimeMillis()
        Logger.business(LogTags.MAINTENANCE, "🔧 Starting maintenance cycle")

        // STEP 0: LOG RETENTION - Kaltstart allein ist nicht zuverlaessig genug fuer einen
        // lange laufenden Prozess (SimpleFileTree.init{} feuert dann nie erneut). Eigener
        // try/catch, damit ein Fehler hier niemals die eigentliche Wartung abbricht.
        try {
            applicationContext.getExternalFilesDir(null)?.let { SimpleFileTree.cleanupOldLogs(it) }
        } catch (e: Exception) {
            Logger.w(LogTags.FILE_SYSTEM, "Log-Bereinigung uebersprungen", e)
        }

        // STEP 0b: ABGELAUFENE TAGES-FREIGABEN. Ebenfalls VOR dem Master-Pause-Gate, aus
        // demselben Grund wie STEP 0: dahinter steigt die Wartung mehrfach frueh aus (Pause,
        // Token-Refresh, keine Kalenderauswahl, Abruf gescheitert), und ein Datums-Aufraeumen
        // braucht weder Netz noch Token.
        // Anders als die Schichtspannen kann sich dieser Speicher nicht beim Schreiben selbst
        // aufraeumen - geschrieben wird nur, wenn der Nutzer einen Tag anfasst.
        try {
            freieTageStore.aufraeumen(LocalDate.now())
        } catch (e: Exception) {
            Logger.w(LogTags.SHIFT, "Aufraeumen der freigegebenen Tage uebersprungen", e)
        }

        // MASTER-PAUSE: gesamte Wartung ueberspringen, wenn der Nutzer pausiert hat.
        if (masterPausePrefs.pausedNow()) {
            Logger.business(LogTags.MAINTENANCE, "Wartung uebersprungen (Master-Pause aktiv)")
            // pause() hat die Wecker geloescht - eine stehende Kalender-Warnung ("die bereits
            // gestellten bleiben") waere jetzt falsch.
            kalenderWarnung { ruhen() }
            return
        }

        // STEP 0a: OFFENER RAEUMAUFTRAG nach einer Kalender-Abwahl.
        //
        // GANZ VORNE, und das ist die tragende Entscheidung: weiter unten steigt die Wartung
        // aus, bevor sie zum Sync kommt - beim fehlgeschlagenen Token-Refresh und, nach einer
        // Abwahl der Normalfall, bei leerer Kalenderauswahl ("Keine Kalender ausgewaehlt").
        // (Bis 1.47 kam der Skip-Zweig des Lade-Gates dazu: die verwaisten Wecker reichten so
        // weit wie die Vorausschau, der Puffer war reichlich.) Stuende dieser Schritt dahinter,
        // waere er in genau der Lage blind, fuer die es ihn gibt. Ein Token braucht er ohnehin
        // nicht - geraeumt wird ohne jede Netzabfrage.
        arbeiteOffenenRaeumauftragAb()

        // STEP 0b: Kalender-Warnung gegen die AUSWAHL abgleichen - ebenfalls vor jedem Ausstieg
        // und ohne Netz. Nach einer Abwahl kaeme die Wartung sonst nie bis zum Abruf (keine
        // Auswahl), und eine Warnung ueber den entfernten Kalender stuende auf Dauer. Unlesbare
        // Auswahl: nichts abgleichen, der Abruf unten entscheidet.
        calendarSelectionRepository.getCurrentSelectedCalendarIds().onSuccess { auswahl ->
            kalenderWarnung { gleicheAuswahlAb(auswahl) }
        }

        // STEP 0c: EIGENE WECKER (#291) - UNABHAENGIG VOM KALENDER, deshalb vor jedem Ausstieg
        // darunter (Token gescheitert, keine Auswahl, Abruf gescheitert, leere oder unvollstaendige
        // Liste). Hinter dem Pause-Gate; seine eigenen Gates prueft der Abgleich selbst. Er wirft
        // nie - das try/catch schuetzt die Wartung trotzdem vor einem kuenftigen Wurf.
        try {
            eigeneWeckerAbgleich.abgleichen("6h-Wartung")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.MAINTENANCE, "Abgleich der eigenen Wecker fehlgeschlagen", e)
        }

        // STEP 1: TOKEN REFRESH
        Logger.d(LogTags.MAINTENANCE, "Step 1: Token refresh")
        val tokenResult = tokenManager.getValidToken()
        
        if (tokenResult.isFailure) {
            behandleTokenFehlschlag(tokenResult.exceptionOrNull())
            return
        }

        quittiereTokenErfolg()
        Logger.d(LogTags.MAINTENANCE, "✅ Token valid")

        // STEP 2 (Lade-Gate) ENTFALLEN seit 1.48.0: Die Termine werden bei JEDEM Lauf geholt.
        // Bis 1.47 stand hier ein "Health Check", der nur unter drei Bedingungen lud (Puffer
        // < 7 Tage, letzte Abfrage >= 12 h, naechster Wecker <= 48 h) und sonst mit "buffer
        // sufficient" zurueckkehrte - gespart wurde nur die Abfrage selbst, das Netz war fuer das
        // Token eben schon da. Begruendung an MaintenanceLoadDecision. Die Sperren unten bleiben.

        // STEP 3: EVENT LOADING
        Logger.d(LogTags.MAINTENANCE, "Step 3: Loading events")
        
        // getOrElse statt getOrNull ?: emptySet(): "Lesefehler" und "nichts ausgewaehlt" sind zwei
        // verschiedene Aussagen, und seit getCurrentSelectedCalendarIds() den DataStore liest
        // (statt den StateFlow-Wert) kann der Read wirklich scheitern (IOException, gerade
        // greifender ReplaceFileCorruptionHandler). Als leere Menge gedeutet endete der Lauf mit
        // der Notification "Keine Kalender ausgewaehlt" - eine Fehldiagnose, die den Nutzer in
        // eine App schickt, in der seine Kalender korrekt angehakt sind, waehrend im Log kein
        // Lesefehler stand. Gleiche Unterscheidung wie im CalendarPreAlarmRefreshWorker.
        val selectedCalendars = calendarSelectionRepository.getCurrentSelectedCalendarIds()
            .getOrElse { error ->
                Logger.e(
                    LogTags.MAINTENANCE,
                    "Kalenderauswahl nicht lesbar - Wartungslauf uebersprungen (KEINE Konfigurations-Meldung, die Auswahl ist nur unlesbar)",
                    error
                )
                return
            }

        if (selectedCalendars.isEmpty()) {
            Logger.w(LogTags.MAINTENANCE, "No calendars selected, skipping")
            showActionRequiredNotification(
                title = "Keine Kalender ausgewählt",
                message = "Es wurden keine Kalender für die Synchronisation ausgewählt. Bitte öffne die App und wähle die gewünschten Kalender aus."
            )
            return
        }
        
        // forceRefresh nur beim erzwungenen Lauf: der Cache haelt CalendarEvents als
        // LocalDateTime, also in der Zone, die beim Abruf galt. Nach einem Zeitzonen-Wechsel waere
        // ein Cache-Treffer wertlos (dieselben falschen Wanduhr-Zeiten) - genau deshalb muss der
        // erzwungene Lauf wirklich an die API. Im Normalbetrieb bleibt es beim Cache: der gilt nur
        // 15 Minuten (CalendarEventCache.TTL_MINUTES), ein Treffer heisst also, die App hat eben
        // erst selbst abgerufen - der regulaere Lauf alle 6 h geht praktisch immer an die API.
        val eventsResult = calendarUseCase.getCalendarEventsWithStatus(
            calendarIds = selectedCalendars,
            forceRefresh = forceSync
        )

        if (eventsResult.isFailure) {
            val fehler = eventsResult.exceptionOrNull()
            // TOTALAUSFALL - alle ausgewaehlten Kalender gescheitert; die gescheiterten Kennungen
            // SIND also die angefragten. Bis v1.43.6 stieg die Wartung hier aus, ohne die Warnung
            // zu fragen: sie sah nur Teilerfolge, und der haeufigste Fall - der EINZIGE Kalender,
            // der Dienstplan-Feed, fehlt dauerhaft - liess die Wecker im Hintergrund lautlos
            // versiegen.
            //
            // AUSGENOMMEN ist nur die Verbindung: ein Funkloch belegt nichts ueber den Kalender,
            // und die Warnung sagt "nicht abrufbar". Sie wird dann gar nicht erst gefragt - eine
            // leere Menge hiesse fuer sie "erholt" und raeumte ihr Gedaechtnis. Faellt das Netz des
            // GANZEN Geraets aus, meldet das der Token-Schritt ("Kalender-Synchronisation
            // gestoert"): das Token lebt eine Stunde, ein 6h-Lauf muss es fast immer erneuern.
            //
            // GRENZE, bekannt und nicht geschlossen (Review 30.09.2026): Die Erneuerung laeuft ueber
            // die Play-Dienste, der Abruf ueber das Netz der App. Sperrt jemand nur CF-Alarm
            // (Firewall-App, Netzschalter je App) oder antwortet Google dauerhaft mit 5xx, 429 oder
            // Kontingent-403 (auch das kommt aus CalendarRepository als NetworkError), gelingt
            // Schritt 1 in jedem Lauf - dann meldet weder er noch diese Warnung etwas.
            //
            // Nur die ERSTE Ursache ist bekannt (CalendarUseCase.getCalendarEventsWithStatus wirft
            // sie). Scheitern mehrere Kalender verschieden, entscheidet sie - schlimmstenfalls
            // meldet sich ein fehlender Kalender einen Lauf spaeter, wenn zuerst ein Funkloch kam.
            val ausfall = when (fehlschlagArt(fehler)) {
                FehlschlagArt.NETZ -> null
                FehlschlagArt.KALENDER_FEHLT -> CalendarUnavailableNotifier.Ausfall.ALLE_NICHT_GEFUNDEN
                // "Anmeldung" heisst in der Einstufung "alles uebrige" - also ausdruecklich auch
                // eine abgeschnittene Terminliste oder Unbekanntes. Nur ein 401/Scope-Mangel
                // verwirft das Token (CalendarUseCase.invalidateTokenIfRejectedByGoogle), sodass
                // der naechste Lauf im Token-Schritt "Anmeldung erforderlich" meldet; alles andere
                // laesst es stehen und kaeme Lauf fuer Lauf still bis hierher.
                FehlschlagArt.ANMELDUNG -> CalendarUnavailableNotifier.Ausfall.ALLE_NICHT_ABRUFBAR
            }
            if (ausfall == null) {
                Logger.w(
                    LogTags.MAINTENANCE,
                    "Kalender nicht erreichbar (Verbindung) - Sync uebersprungen, keine Kalender-Warnung",
                    fehler
                )
            } else {
                Logger.e(
                    LogTags.MAINTENANCE,
                    "Kein ausgewaehlter Kalender abrufbar ($ausfall) - Sync uebersprungen",
                    fehler
                )
                meldeKalenderWarnung(selectedCalendars, ausfall)
            }
            return
        }

        val fetchOutcome = eventsResult.getOrThrow()
        val events = fetchOutcome.events
        Logger.d(LogTags.MAINTENANCE, "Loaded ${events.size} events")

        // AUCH BEI LEERER MENGE aufrufen, und ZWINGEND VOR der isComplete-Sperre unten: die
        // Entprellung braucht jeden Lauf, um "beharrlich" von "Aussetzer" zu unterscheiden - und
        // sie muss ausserdem mitbekommen, wenn sich ein Kalender wieder erholt hat. Stuende der
        // Aufruf hinter dem `return`, saehe der Notifier ausschliesslich Stoerungen und wuerde
        // nach der ersten nie wieder verstummen.
        meldeKalenderWarnung(fetchOutcome.failedCalendarIds, CalendarUnavailableNotifier.Ausfall.EINZELNE)

        // FAIL-SAFE, zweiter Teil: NICHT synchronisieren, wenn nur ein TEIL der Kalender
        // geantwortet hat. Ein Teilerfolg ist bewusst Result.success (siehe
        // getCalendarEventsWithStatus) - aber der Delta-Sync unten loescht jeden Alarm, dessen
        // eventId in der uebergebenen Liste fehlt. Ist der Dienstplan-Feed gerade der
        // ausgefallene Kalender, waeren das ALLE Schicht-Wecker, und die Loeschung trifft
        // Repository, AlarmManager und Direct-Boot-Spiegel gleichzeitig. Dieselbe Ueberlegung
        // wie bei der Leerlisten-Sperre direkt darunter und bei BootReceiver: lieber ein
        // veralteter Wecker als gar keiner. Auch hier bewusst KEIN Zeitstempel: "Termine zuletzt
        // abgerufen" soll nur einen Abruf nennen, aus dem auch synchronisiert werden konnte.
        if (!fetchOutcome.isComplete) {
            Logger.w(
                LogTags.MAINTENANCE,
                "${fetchOutcome.failedCalendars}/${fetchOutcome.requestedCalendars} Kalender nicht " +
                    "abrufbar - Sync uebersprungen (fail-safe, bestehende Alarme bleiben)"
            )
            return
        }

        // FAIL-SAFE: leere Eventliste NICHT synchronisieren. syncAlarms() versteht "keine Events"
        // als "alle Alarme loeschen" - und ein gescheiterter Abruf kann als success(emptyList())
        // zurueckkommen. Lieber ein veralteter Wecker als gar keiner (gleiche Logik wie
        // BootReceiver.performAlarmRecovery). Auch NICHT stempeln - aus demselben Grund wie bei
        // der Teilerfolg-Sperre darueber.
        if (!MaintenanceLoadDecision.shouldSyncAfterLoad(events.size)) {
            Logger.w(
                LogTags.MAINTENANCE,
                "Kalender-Abfrage lieferte 0 Events - Sync uebersprungen (fail-safe, bestehende Alarme bleiben)"
            )
            return
        }

        saveEventLoadTime()

        // STEP 4: SHIFT RECOGNITION (nur Diagnose)
        Logger.d(LogTags.MAINTENANCE, "Step 4: Shift recognition")

        // getAllMatchingShifts() wirft bei defekter Schicht-Konfiguration (getOrThrow in
        // ShiftRecognitionEngine.performRecognition). Ungefangen landete das im generischen catch
        // von onStartCommand ("Maintenance failed with exception"): der Nutzer bekam KEINEN
        // Hinweis, waehrend alle 6h jede Dienstplan-Aenderung (auch Streichung/Krankschreibung)
        // unbemerkt liegen blieb - in Release-Builds (nur WARN+) rueckwirkend kaum
        // rekonstruierbar. Deshalb hier als das behandeln, was es ist: ein Konfigurationsdefekt,
        // der den Nutzer erreichen muss. Bestehende Alarme bleiben bewusst stehen (kein Sync,
        // kein saveMaintenanceTime) - lieber ein veralteter Wecker als gar keiner.
        val shiftMatches = try {
            shiftRecognitionEngine.getAllMatchingShifts(events)
        } catch (e: CancellationException) {
            // Cancellation ist kein Konfigurationsdefekt (Service wird gestoppt) - weiterwerfen,
            // damit der finally-Block in onStartCommand die Kette regulaer neu plant.
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.MAINTENANCE, "Schicht-Erkennung fehlgeschlagen - Konfiguration nicht lesbar", e)
            showActionRequiredNotification(
                title = "Schicht-Konfiguration nicht lesbar",
                message = "Deine Schichtdefinitionen konnten nicht gelesen werden. Bitte öffne die App und prüfe die Schicht-Einstellungen — bis dahin werden keine Dienstplan-Änderungen mehr übernommen."
            )
            return
        }

        // NUR LOGGING - kein Abbruch. Frueher stand hier ein Early-Return bei "keine NEUEN
        // Schichten": damit erreichten geaenderte (gleiche Event-ID, neue Zeit) und gestrichene
        // Schichten den Delta-Sync NIE, obwohl genau er Update/Delete beherrscht. Siehe
        // MaintenanceLoadDecision.shouldSyncAfterLoad. Die eigens dafuer berechnete Liste
        // "neue Schichten" diente danach nur noch dieser Zeile und ist entfallen (#130, G5-16);
        // der Erkennungsaufruf oben bleibt - er meldet eine defekte Schicht-Konfiguration.
        Logger.d(
            LogTags.MAINTENANCE,
            "${shiftMatches.size} Schichten erkannt (Sync laeuft unabhaengig davon - erkennt auch Aenderungen/Streichungen)"
        )

        // STEP 5: ALARM CREATION
        Logger.d(LogTags.MAINTENANCE, "Step 5: Alarm creation")
        
        // "Konfiguration nicht lesbar" und "Auto-Alarm aus" bewusst getrennt: der frueher
        // gemeinsame Zweig (shiftConfig?.autoAlarmEnabled != true) loggte bei einem echten Defekt
        // "Auto-alarm disabled, skipping" - die falsche Diagnose fuer den teureren der beiden
        // Faelle, und die einzige Spur im Log.
        val shiftConfigResult = shiftUseCase.getCurrentShiftConfig()
        val shiftConfig = shiftConfigResult.getOrNull()

        if (shiftConfig == null) {
            Logger.e(
                LogTags.MAINTENANCE,
                "Schicht-Konfiguration nicht lesbar - Sync uebersprungen (bestehende Alarme bleiben)",
                shiftConfigResult.exceptionOrNull()
            )
            showActionRequiredNotification(
                title = "Schicht-Konfiguration nicht lesbar",
                message = "Deine Schichtdefinitionen konnten nicht gelesen werden. Bitte öffne die App und prüfe die Schicht-Einstellungen — bis dahin werden keine Dienstplan-Änderungen mehr übernommen."
            )
            return
        }

        if (!shiftConfig.autoAlarmEnabled) {
            Logger.d(LogTags.MAINTENANCE, "Auto-alarm disabled, skipping")
            return
        }
        
        // Delta-Sync erwartet den VOLLSTAENDIGEN Soll-Zustand. Nur die neu erkannten Schichten
        // zu uebergeben wuerde alle bereits geplanten Wecker loeschen, deren Event nicht in der
        // Teilliste steht (syncAlarms entfernt Alarme ohne passendes Event).
        // syncAlarms armiert die System-Alarme selbst - kein zusaetzliches scheduleSystemAlarm
        // (sonst Doppel-Planung).
        // Der Abruf-Horizont reist mit der Liste (#51): Wecker dahinter bleiben, statt als
        // "Schicht entfernt" zu gelten, wenn der Nutzer die Vorausschau verkleinert hat.
        val syncResult = alarmUseCase.syncAlarms(events, shiftConfig, fetchOutcome.horizontEnde)

        if (syncResult.isSuccess) {
            val syncedAlarms = syncResult.getOrThrow()
            val duration = System.currentTimeMillis() - startTime
            Logger.business(
                LogTags.MAINTENANCE,
                "✅ Maintenance completed: ${syncedAlarms.size} alarms in sync in ${duration}ms"
            )
            saveMaintenanceTime()
        } else {
            Logger.e(LogTags.MAINTENANCE, "Alarm sync failed", syncResult.exceptionOrNull())
        }
    }
    
    private fun createNotification(): Notification {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            "Alarm-Wartung",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Hintergrund-Synchronisation der Wecker"
            setShowBadge(false)
        }
        
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(channel)
        
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("CF Alarm Wartung")
            .setContentText("Wecker werden aktualisiert...")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSound(null)
            .setVibrate(null)
            .build()
    }
    
    private fun showActionRequiredNotification(title: String, message: String) {
        val notificationManager = getSystemService(NotificationManager::class.java)
        
        val channelId = "alarm_maintenance_alerts"
        val channel = NotificationChannel(
            channelId,
            "Wartungshinweise",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Wichtige Hinweise zur Wecker-Synchronisation"
            setShowBadge(true)
        }
        notificationManager.createNotificationChannel(channel)
        
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            MainActivity.einstiegIntent(applicationContext),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(message)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
            
        notificationManager.notify(ACTION_REQUIRED_NOTIFICATION_ID, notification)
    }
}
