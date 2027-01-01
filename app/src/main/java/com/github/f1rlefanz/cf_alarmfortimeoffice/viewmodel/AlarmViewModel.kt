package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.AlarmPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.ProbeZustand
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.WecktonAnstieg
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.WecktonProbe
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.error.ErrorHandler
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreigabeQuellen
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreigabeZurueckgenommenException
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.TagFreigabeUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.OhneEintragWahl
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.istWaehlbareSchicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.state.AppErrorState
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.SkipRolledBackException
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IShiftUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.ManualAlarmSnapshot
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class AlarmUiState(
    val isLoading: Boolean = false,
    val activeAlarms: List<AlarmInfo> = emptyList(),
    val hasActiveAlarms: Boolean = false,
    /**
     * Der naechste Eintrag, der wirklich klingelt (Anzeigetext) - `null`, wenn keiner ansteht. Ein
     * STILLER Eintrag zaehlt nie: die App bleibt zu seiner Zeit per Konstruktion stumm
     * (AlarmReceiver startet bei `isSilent` weder Ton noch Vibration noch Vollbild). Gezeigt
     * werden stille Eintraege trotzdem - gekennzeichnet, nicht versteckt - in der Karte "Nächster
     * Wecker" (Zaehlung) und in der Tagesliste ("Still").
     *
     * Es ist das ZIEL von „Nicht wecken“: `AlarmSkipUseCase.skipNextAlarm()` waehlt nach derselben
     * Regel (`AlarmSkipUseCase.naechsterKlingelnderWecker`) wie die Tagesliste ihren „nächsten“.
     * Gelesen wird der Text nur noch im Log der Ziel-Nachrechnung; die Oberflaeche nimmt
     * [nextRingingAlarmTriggerTime].
     */
    val nextRingingAlarmTime: String? = null,
    /**
     * Weckzeitpunkt (Epoch-Millis) desselben Weckers wie [nextRingingAlarmTime] - `null`, wenn
     * keiner ansteht. Vergleichswert der Ziel-Nachrechnung in [AlarmViewModel.skipNextAlarm] und
     * Quelle der Uebersicht ("Nächster Wecker").
     */
    val nextRingingAlarmTriggerTime: Long? = null,
    val error: String? = null
)

data class AlarmSkipUiState(
    val isNextAlarmSkipped: Boolean = false,
    val skippedAlarmId: Int? = null,
    /**
     * Weckzeitpunkt (Epoch-Millis) des uebersprungenen Weckers, `null` ohne aktiven Skip.
     *
     * Die Tagesliste braucht ihn fuer die Zeile „weckt diesmal nicht“ mit „Doch wecken“: der
     * uebersprungene Wecker ist im Bestand GELOESCHT, sein Tag kommt also allein von hier. Ohne
     * diesen Wert verschwaende „Doch wecken“, sobald der uebersprungene der einzige Wecker war -
     * dieselbe Falle wie bis v1.26.2, nur in der neuen Liste.
     */
    val skippedAlarmTriggerTime: Long? = null,
    val isLoading: Boolean = false,
    /**
     * Nutzertext zum Ausgang des letzten Skip-Vorgangs, sofern er NICHT einfach aufging:
     *
     * - „Doch wecken“: der uebersprungene MANUELLE Wecker kam nicht zurueck (Weckzeit verstrichen,
     *   gesicherter Stand unlesbar, Speichern/Stellen fehlgeschlagen).
     * - „Nicht wecken“: der Vorgang musste mitten drin zurueckgenommen werden, weil sich der
     *   Alarm nicht loeschen liess (siehe `SkipRolledBackException`); ausserdem die Ablehnung,
     *   wenn der angezeigte Wecker schon vorbei ist (`ueberspringenZielVerstrichenHinweis`).
     *
     * Ohne diesen Text waere der schlechteste Fall stumm: der Nutzer drueckt einen Knopf, die
     * Oberflaeche zeigt danach keinen Skip mehr - und keinen Wecker. Wird beim naechsten
     * „Nicht wecken“ bzw. „Doch wecken“ wieder geleert.
     */
    val restoreNotice: String? = null,
    /**
     * Der uebersprungene Wecker hatte keinen Termin (`AlarmSkipState.uebersprungenerOhneTermin`,
     * #309), `false` ohne aktiven Skip. Die Tagesliste markiert dann keinen Kalender-Wecker
     * derselben Minute als „weckt diesmal nicht“ - Gate und Backstop stellen ihn ja.
     */
    val skippedAlarmOhneTermin: Boolean = false
)

/**
 * Zustand von „Dienst fällt aus“ (intern: Tag freigeben) - die Geste fuer "an diesem Tag findet
 * der Dienst NICHT statt".
 *
 * **Abgrenzung zu [AlarmSkipUiState], und warum es beide gibt.** Ueberspringen schaltet den
 * naechsten WECKER ab und laesst den Dienst bestehen; "Nicht stoeren" und der Schicht-Dimmer
 * richten sich weiter nach der Schicht. Eine Freigabe streicht den DIENST: kein Wecker, kein
 * "Nicht stoeren", und der Abend verhaelt sich wie an jedem freien Tag. Genau diese Luecke hat am
 * 24.08.2026 zugeschlagen - der Nutzer hatte frei, uebersprang den Wecker, und "Nicht stoeren"
 * ging punktgenau zum Schichtbeginn an.
 *
 * [hinweis] hat dieselbe Rolle wie `AlarmSkipUiState.restoreNotice`: der schlechteste Fall darf
 * nicht stumm sein. `error` zeigt die Oberflaeche nirgends an.
 *
 * #142: [quellen] traegt Hand-Freigaben und Kalender-Krank-Tage GETRENNT - die Anzeige muss
 * sagen koennen, ob „Zurücknehmen“ einen Tag wirklich zurueckbringt (nur Hand) oder ob er laut
 * Kalender frei bleibt.
 */
data class TagFreigabeUiState(
    val quellen: FreigabeQuellen = FreigabeQuellen.LEER,
    val isLoading: Boolean = false,
    val hinweis: String? = null,
    /**
     * #142: gesetzt, wenn [hinweis] eine ERFOLGSmeldung ist - der letzte freigegebene Tag. Ein
     * Erfolg gilt nur, solange sein Zeitraum laeuft, und er ist keine Warnung
     * ([sichtbarerFreigabeHinweis]); `null` = Fehlertext (oder kein Hinweis).
     */
    val hinweisErfolgBis: LocalDate? = null
)

/**
 * State für manuelle Alarm-Erstellung nach Schichttausch
 */
data class ManualAlarmUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val selectedShift: ShiftDefinition? = null,
    val availableShifts: List<ShiftDefinition> = emptyList(),
    val calculatedAlarmTime: String? = null,
    val hasActiveManualAlarm: Boolean = false,
    val activeManualAlarm: AlarmInfo? = null,
    val isCreating: Boolean = false,
    val isDeleting: Boolean = false,
    val error: AppErrorState? = null
)

/**
 * Die Typen, die das Blatt „Manueller Alarm“ im Aufklappmenü anbietet (Umbau Etappe 6, #287,
 * SPEC E12): jeder, dessen Wecker an ist - gleich welcher Kategorie (E2: sie sortiert nur) -,
 * sortiert wie die Typ-Liste (Kategorie in der Reihenfolge der SPEC, dann Name).
 *
 * Das Pruefwort ist [OhneEintragWahl.weckt] (`weckerAn && istWaehlbareSchicht`), dieselbe Frage wie
 * bei den Tagen ohne Kalendereintrag: ein Typ, der dort keinen Wecker stellt, steht auch hier nicht
 * zur Wahl. Damit fallen aus, ohne dass es hier steht: ausgeschaltete Typen, Krank (keine
 * Weckzeit, #142) und Ignorieren (uebergangen, #167). Die gespeicherte Reihenfolge der Typen bleibt
 * unberuehrt - sortiert wird nur diese Liste (die Erkennung nimmt den ersten Treffer).
 */
internal fun manuellAngebotene(definitions: List<ShiftDefinition>): List<ShiftDefinition> =
    definitions
        .filter { OhneEintragWahl.weckt(it) }
        .sortedWith(
            compareBy<ShiftDefinition> { it.kategorie.ordinal }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )

/**
 * AlarmViewModel - Anzeige und Verwaltung der Alarme, inklusive manueller Wecker.
 */
@HiltViewModel
class AlarmViewModel @Inject constructor(
    private val alarmUseCase: IAlarmUseCase,
    private val alarmSkipUseCase: IAlarmSkipUseCase,
    private val shiftUseCase: IShiftUseCase,
    private val errorHandler: ErrorHandler,
    private val masterPausePrefs: MasterPausePrefs,
    private val alarmPrefs: AlarmPrefs,
    /**
     * NUR fuer die Dauerhaftigkeits-Nachfrage nach dem Speichern eines MANUELLEN Weckers
     * ([createManualAlarm]) - siehe die Begruendung dort. `IAlarmUseCase` reicht die Frage nicht
     * durch, und `AlarmRepository.saveAlarm()` darf sie aus gutem Grund nicht in seinem `Result`
     * beantworten (das wuerde den Kalender-Sync verschlechtern, Begruendung ebenfalls dort).
     * Ein Repository-Interface direkt im ViewModel ist im Projekt etabliert (AuthViewModel,
     * CalendarViewModel, MainViewModel halten es genauso).
     */
    private val alarmRepository: IAlarmRepository,
    /** „Dienst fällt aus“ - siehe [TagFreigabeUiState] fuer die Abgrenzung zu „Nicht wecken“. */
    private val tagFreigabeUseCase: TagFreigabeUseCase,
    /**
     * Ein manueller Wecker verschiebt das Ende eines Dimm-Fensters „bis zur Weckzeit, spaetestens
     * um X" - ohne Nachzug blieb der naechste Dimm-Wechsel auf der alten Uhrzeit-Grenze stehen
     * (Emulator, 13.10.2026: Wecker 05:30 angelegt, Wechsel weiter 07:00). Siehe [createManualAlarm].
     */
    private val zeitkettenArmierer: ZeitkettenArmierer,
    /**
     * „Probehören“ - ein Prozess-Singleton, NICHT an diesen `viewModelScope` gebunden (Lehre der
     * Dimmer-Vorschau). Das ViewModel reicht nur durch; gestoppt wird von der Oberflaeche bei
     * ON_STOP und vom Singleton selbst nach Ablauf.
     */
    private val wecktonProbe: WecktonProbe
) : ViewModel() {

    private val _uiState = MutableStateFlow(AlarmUiState())
    val uiState: StateFlow<AlarmUiState> = _uiState.asStateFlow()

    /** Konfigurierte Schlummer-Dauer in Minuten (Default siehe [AlarmPrefs.DEFAULT_SNOOZE_MINUTES]). */
    val snoozeMinutes: StateFlow<Int> =
        alarmPrefs.snoozeMinutes
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlarmPrefs.DEFAULT_SNOOZE_MINUTES)

    /**
     * Der eingestellte sanfte Weckton-Anstieg - nur fuer die ANZEIGE im Wecker-Tab.
     *
     * Der Wecker haengt nicht daran: beim Feuern liest [com.github.f1rlefanz.cf_alarmfortimeoffice.AlarmReceiver]
     * die Werte einmal direkt aus [AlarmPrefs] (gleiche Aufteilung wie bei [snoozeMinutes]).
     */
    val wecktonAnstieg: StateFlow<WecktonAnstieg> =
        alarmPrefs.wecktonAnstieg
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WecktonAnstieg.AUS)

    private val _skipState = MutableStateFlow(AlarmSkipUiState())
    val skipState: StateFlow<AlarmSkipUiState> = _skipState.asStateFlow()

    private val _manualAlarmState = MutableStateFlow(ManualAlarmUiState())
    val manualAlarmState: StateFlow<ManualAlarmUiState> = _manualAlarmState.asStateFlow()

    /**
     * Laeuft gerade ein Skip-Vorgang ("Ueberspringen" oder "Aufheben")?
     *
     * DIE EINZIGE Wiedereintrittssperre der beiden Knoepfe. Ihr `isLoading` reicht dafuer NICHT:
     * die Wiederaufnahme-Schleife in [observeSkipStatus] loest den Ladezustand, sobald der
     * Skip-Flow endet - und der endet nach fuenf vergeblichen Leseversuchen endgueltig, also
     * moeglicherweise mitten in einem laufenden Vorgang. Beide Knoepfe waeren damit wieder
     * bedienbar, waehrend noch geschrieben wird: der zweite Lauf faende denselben, noch nicht
     * geloeschten Alarm, cancelte dessen Systemalarm ein zweites Mal, und scheiterte einer von
     * beiden, raeumte dessen Ruecknahme den Merker weg, den der andere gerade gesetzt hat.
     * Endstand: kein Merker, kein Systemalarm - ein stumm geloeschter Wecker.
     *
     * Nur vom Main-Dispatcher aus angefasst (beide Aufrufer setzen sie VOR `launch`, damit auch
     * zwei Druecker vor dem ersten Coroutine-Start nicht durchrutschen), deshalb genuegt ein
     * schlichtes Feld ohne Synchronisierung.
     */
    private var skipVorgangLaeuft = false

    /** Ein Probe-Start, dessen Read noch laeuft - [probehoerenStoppen] verwirft ihn. */
    private var probeStartAusstehend: Job? = null

    /**
     * SINGLE SOURCE OF TRUTH: Shared upstream for active alarms.
     *
     * Zuvor wurde alarmUseCase.activeAlarms zweimal unabhängig collected
     * (observeAlarmStatus + observeManualAlarms), was den kalten Upstream-Flow
     * doppelt subscribt hat. Dieser geteilte Flow fan-out an beide Beobachter,
     * sodass der Upstream nur noch EINMAL aktiv ist. distinctUntilChanged bleibt
     * hier erhalten – identisch zum vorherigen Verhalten beider Collectoren.
     */
    private val sharedActiveAlarms: SharedFlow<List<AlarmInfo>> =
        alarmUseCase.activeAlarms
            .distinctUntilChanged()
            .shareIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                replay = 1
            )

    /**
     * MUSS VOR dem `init{}`-Block stehen. Kotlin initialisiert Properties in Deklarations-
     * reihenfolge; ein `init{}`, das eine spaeter deklarierte Property anfasst, liest `null` und
     * wirft beim ersten App-Start - kein Unit-Test faengt das.
     */
    private val _tagFreigabeState = MutableStateFlow(TagFreigabeUiState())
    val tagFreigabeState: StateFlow<TagFreigabeUiState> = _tagFreigabeState.asStateFlow()

    init {
        observeAlarmStatus()
        observeSkipStatus()
        observeFreieTage()
        observeAvailableShifts()
        observeManualAlarms()
        // CLEANUP: Clean expired alarms on startup
        cleanupExpiredAlarmsOnStartup()
    }

    /**
     * CLEANUP: Remove expired alarms when ViewModel starts
     */
    private fun cleanupExpiredAlarmsOnStartup() {
        viewModelScope.launch {
            try {
                Logger.d(LogTags.ALARM, "Startup cleanup: checking for expired alarms")

                // Get all alarms and check for expired ones
                alarmUseCase.getAllAlarms().onSuccess { allAlarms ->
                    val currentTime = System.currentTimeMillis()
                    val expiredAlarms = allAlarms.filter { it.triggerTime <= currentTime }

                    if (expiredAlarms.isNotEmpty()) {
                        Logger.w(
                            LogTags.ALARM,
                            "Found ${expiredAlarms.size} expired alarms on startup, cleaning up"
                        )
                        // Delete each expired alarm
                        expiredAlarms.forEach { alarm ->
                            alarmUseCase.deleteAlarm(alarm.id)
                        }
                    } else {
                        Logger.d(LogTags.ALARM, "No expired alarms found on startup")
                    }
                }
            } catch (e: Exception) {
                Logger.e(LogTags.ALARM, "Error during startup cleanup", e)
            }
        }
    }

    private fun observeAlarmStatus() {
        viewModelScope.launch {
            try {
                sharedActiveAlarms
                    .collect { alarms ->
                        // FIXED: Only consider future alarms for "next alarm" calculation
                        val currentTime = System.currentTimeMillis()

                        _uiState.value = uebernehmeAlarmAnzeige(_uiState.value, alarms)

                        // CLEANUP: Log expired alarms for debugging
                        val expiredAlarms = alarms.filter { it.triggerTime <= currentTime }
                        if (expiredAlarms.isNotEmpty()) {
                            Logger.w(
                                LogTags.ALARM,
                                "Found ${expiredAlarms.size} expired alarms: ${expiredAlarms.map { it.formattedTime }}"
                            )
                        }
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Rethrow for proper structured concurrency
                throw e
            } catch (e: Exception) {
                Logger.e(LogTags.ALARM, "Error observing alarm status", e)
                _uiState.value = _uiState.value.copy(
                    error = errorHandler.getErrorMessage(e)
                )
            }
        }
    }

    /**
     * Schreibt Bestand UND die daraus abgeleitete Wecker-Anzeige in einem Zug in den Zustand.
     *
     * Der aktuell uebersprungene Alarm ist ausgenommen. Im Normalfall ist er ohnehin geloescht,
     * aber genau darauf ist kein Verlass: `AlarmSkipUseCase.skipNextAlarm()` schluckt einen
     * fehlgeschlagenen `deleteAlarm()` bewusst (der Skip soll daran nicht scheitern), und
     * `AlarmUseCase.scheduleSystemAlarm()` fuehrt aus demselben Grund einen Skip-Backstop.
     * Bleibt ein Eintrag zurueck, ist er NICHT armiert - als "Nächster Alarm" angekuendigt
     * waere er eine Anzeige, die nicht eintritt.
     *
     * Eine stille Schicht ist nie der naechste KLINGELNDE Wecker - siehe
     * [AlarmUiState.nextRingingAlarmTime].
     */
    private fun uebernehmeAlarmAnzeige(
        bisher: AlarmUiState,
        alarms: List<AlarmInfo>
    ): AlarmUiState {
        val skippedAlarmId = _skipState.value.takeIf { it.isNextAlarmSkipped }?.skippedAlarmId
        val anzeige = berechneWeckerAnzeige(alarms, skippedAlarmId, System.currentTimeMillis())
        return bisher.copy(
            activeAlarms = alarms, // Show all alarms for debugging
            hasActiveAlarms = alarms.isNotEmpty(),
            nextRingingAlarmTime = anzeige.naechsterKlingelnder,
            nextRingingAlarmTriggerTime = anzeige.naechsterKlingelnderZeitpunkt
        )
    }

    /**
     * Uebernimmt einen Skip-Zustand in die Oberflaeche und loest dabei IMMER den Ladezustand.
     *
     * Der Ladezustand ist der Grund, warum es diese Stelle gibt: "Ueberspringen" und "Aufheben"
     * sind beide auf `!isLoading` geschaltet. Wer ihn nur in der Flow-Emission zuruecksetzt,
     * sperrt beide Knoepfe fuer den Rest der Prozesslaufzeit, sobald der Flow einmal endet -
     * und `skipStatusFlow` endet nach fuenf vergeblichen Leseversuchen bewusst endgueltig
     * (Begruendung in `AlarmSkipRepository`).
     */
    // `ohneTermin` bewusst OHNE Default: ein vergessenes Argument liefe still als „hatte einen
    // Termin“ durch, und die Liste zeigte eine klingelnde Schicht als „weckt diesmal nicht“.
    private fun applySkipState(
        isNextAlarmSkipped: Boolean,
        skippedAlarmId: Int?,
        skippedAlarmTriggerTime: Long?,
        ohneTermin: Boolean
    ) {
        _skipState.value = _skipState.value.copy(
            isNextAlarmSkipped = isNextAlarmSkipped,
            skippedAlarmId = skippedAlarmId,
            // 0 ist im Speicher "unbekannt" - fuer die Anzeige dasselbe wie kein Wert.
            skippedAlarmTriggerTime = skippedAlarmTriggerTime?.takeIf { isNextAlarmSkipped && it > 0L },
            skippedAlarmOhneTermin = isNextAlarmSkipped && ohneTermin,
            isLoading = false
        )
        // "Naechster Alarm" haengt auch am Skip-Zustand: bleibt der uebersprungene Eintrag
        // ausnahmsweise im Bestand stehen (siehe uebernehmeAlarmAnzeige), ist er NICHT armiert und
        // darf nicht als naechster Wecker angekuendigt werden. Beide Flows koennen in beliebiger
        // Reihenfolge emittieren, deshalb wird hier nachgerechnet. Und zwar der GANZE Block:
        // faellt der uebersprungene Eintrag weg, aendert sich auch, ob der naechste Eintrag stumm
        // ist und wann der naechste klingelnde Wecker kommt.
        _uiState.value = uebernehmeAlarmAnzeige(_uiState.value, _uiState.value.activeAlarms)
    }

    /**
     * WIEDERAUFNAHME STATT ENDGUELTIGEM AUS - dieselbe Antwort wie in
     * `CalendarSelectionRepository`, aus demselben Grund: diese Funktion laeuft genau einmal aus
     * `init{}`, es gibt keinen zweiten Aufrufer. Endete der Flow (fuenf vergebliche Leseversuche,
     * danach bewusst ohne Ersatzwert), stand die Skip-Anzeige bis zum Prozessende still - und
     * schlimmer: ein zwischenzeitliches `skipNextAlarm()` liess `isLoading` auf `true` zurueck,
     * womit "Ueberspringen" UND "Aufheben" dauerhaft ausgegraut blieben. Der Nutzer kam an einen
     * uebersprungenen Wecker nicht mehr heran.
     *
     * Deshalb: Ladezustand beim Ende des Flows loesen und begrenzt neu abonnieren. Der Zaehler
     * wird bewusst NICHT bei einer Emission zurueckgesetzt - ein Flow, der emittiert UND
     * abschliesst, drehte sonst endlos durch diese Schleife. Die Obergrenze ist verkraftbar,
     * weil die Bedienbarkeit ohnehin nicht mehr am Flow allein haengt (siehe [applySkipState]).
     */
    private fun observeSkipStatus() {
        viewModelScope.launch {
            var versuch = 0
            while (true) {
                try {
                    alarmSkipUseCase.skipStatusFlow
                        .catch { error ->
                            Logger.e(LogTags.ALARM_SKIP, "Error observing skip state", error)
                        }
                        .collect { skipState ->
                            applySkipState(
                                skipState.isNextAlarmSkipped,
                                skipState.skippedAlarmId,
                                skipState.skippedAlarmTriggerTime,
                                // Dieselbe Ableitung wie das Gate (Merkmal ODER Alt-Schnappschuss).
                                ohneTermin = skipState.uebersprungenerOhneTermin
                            )
                        }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Rethrow for proper structured concurrency
                    throw e
                } catch (e: Exception) {
                    Logger.e(LogTags.ALARM_SKIP, "Error in skip status observation", e)
                }

                // Hier steht der Flow still - normal endet er nie. Den Spinner sofort loesen,
                // damit die Knoepfe bedienbar bleiben; der zuletzt bekannte Skip-Zustand bleibt
                // bewusst stehen (kein Signal ist besser als ein falsches).
                //
                // NICHT waehrend eines laufenden Skip-Vorgangs: der Spinner ist dann keine
                // Altlast, sondern die Anzeige eines Schreibvorgangs, der noch laeuft (siehe
                // [skipVorgangLaeuft]). Er wird ohnehin von jedem Ausgang des Vorgangs geloest.
                if (!skipVorgangLaeuft) {
                    _skipState.value = _skipState.value.copy(isLoading = false)
                }

                if (versuch >= SKIP_OBSERVE_RESUBSCRIBE_ATTEMPTS) {
                    Logger.e(
                        LogTags.ALARM_SKIP,
                        "❌ Skip-Zustand auch nach $versuch neuen Anlaeufen nicht beobachtbar - " +
                            "die Anzeige bleibt auf ihrem letzten Stand; Ueberspringen und " +
                            "Aufheben funktionieren weiter"
                    )
                    return@launch
                }
                versuch++
                Logger.w(
                    LogTags.ALARM_SKIP,
                    "⚠️ Skip-Zustand endete - neuer Anlauf $versuch/$SKIP_OBSERVE_RESUBSCRIBE_ATTEMPTS " +
                        "in ${SKIP_OBSERVE_RESUBSCRIBE_DELAY_MS / 1000}s"
                )
                delay(SKIP_OBSERVE_RESUBSCRIBE_DELAY_MS)
            }
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    /** Setzt die Schlummer-Dauer (Minuten), geklemmt auf die Grenzen aus [AlarmPrefs]. */
    fun setSnoozeMinutes(minutes: Int) {
        viewModelScope.launch {
            alarmPrefs.setSnoozeMinutes(
                minutes.coerceIn(AlarmPrefs.MIN_SNOOZE_MINUTES, AlarmPrefs.MAX_SNOOZE_MINUTES)
            )
        }
    }

    // ---- Probehoeren ---------------------------------------------------------------------

    /**
     * Zustand der Probe. Ein GETTER, kein Initializer: beim Bauen des ViewModels wird die Probe
     * nicht angefasst - sie ist strikt lazy, und so bleibt sie es auch hier.
     */
    val probeZustand: StateFlow<ProbeZustand> get() = wecktonProbe.zustand

    /**
     * Spielt den Weckton mit dem GESPEICHERTEN Anstieg an - frisch gelesen statt aus
     * [wecktonAnstieg], dessen Startwert vor der ersten Emission "aus" ist. `viewModelScope`
     * laeuft auf dem Main-Thread, wie es [WecktonProbe.start] verlangt; die Probe selbst haengt
     * danach nicht mehr an diesem Scope.
     *
     * DER LESEVORGANG IST ABBRECHBAR ([probeStartAusstehend]): Der Stopp aus der Oberflaeche
     * (ON_STOP, Tabwechsel) laeuft synchron, der Start erst nach dem suspendierenden Read. Kam
     * der Stopp dazwischen, lief er ins Leere - die Probe war ja noch aus -, und der Read startete
     * danach einen Weckton im Hintergrund, ohne Stopp-Knopf (Review #139).
     */
    fun probehoerenStarten() {
        probeStartAusstehend?.cancel()
        probeStartAusstehend = viewModelScope.launch {
            val anstieg = alarmPrefs.wecktonAnstiegNow()
            ensureActive()
            wecktonProbe.start(anstieg)
        }
    }

    fun probehoerenStoppen() {
        probeStartAusstehend?.cancel()
        probeStartAusstehend = null
        wecktonProbe.stop()
    }

    // ---- Sanfter Weckton-Anstieg ---------------------------------------------------------
    // Geklemmt wird in AlarmPrefs (beim Schreiben UND beim Lesen) - hier bewusst kein zweiter
    // Katalog von Grenzen, der mit dem ersten auseinanderlaufen kann.

    fun setAnstiegAktiv(aktiv: Boolean) {
        viewModelScope.launch { alarmPrefs.setAnstiegAktiv(aktiv) }
    }

    fun setAnstiegSekunden(sekunden: Int) {
        viewModelScope.launch { alarmPrefs.setAnstiegSekunden(sekunden) }
    }

    fun setAnstiegStartProzent(prozent: Int) {
        viewModelScope.launch { alarmPrefs.setAnstiegStartProzent(prozent) }
    }

    /**
     * Beobachtet die freigegebenen Tage, #142: beide Quellen getrennt.
     */
    private fun observeFreieTage() {
        viewModelScope.launch {
            var versuch = 0
            while (true) {
                try {
                    tagFreigabeUseCase.freigabeQuellen.collect { quellen ->
                        _tagFreigabeState.update { it.copy(quellen = quellen) }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(LogTags.ALARM, "Freigegebene Tage: Beobachtung fehlgeschlagen", e)
                }

                // WIEDERAUFNAHME STATT ENDGUELTIGEM AUS - dieselbe Antwort wie bei
                // [observeSkipStatus], und hier aus einem noch haerteren Grund: der `.catch` im
                // FreieTageStore emittiert EINMAL und beendet den Flow danach. Bliebe es dabei,
                // fror die Liste der freigegebenen Tage fuer die Restlaufzeit auf dem letzten
                // (im Fehlerfall leeren) Stand ein - und weil der ganze Abschnitt daran haengt,
                // waere mit ihm der einzige Weg zurueck verschwunden, waehrend die Freigabe
                // ueber `freieTageNow()` weiterhin jeden Wecker dieses Tages unterdrueckt.
                // Genau die Kombination, die "ein Zustand, der den Alarm-Sync anhaelt, muss
                // sichtbar sein" verbietet.
                if (versuch >= SKIP_OBSERVE_RESUBSCRIBE_ATTEMPTS) {
                    Logger.e(
                        LogTags.ALARM,
                        "❌ Freigegebene Tage: Beobachtung endgueltig beendet - die Liste bleibt stehen"
                    )
                    break
                }
                versuch++
                Logger.w(
                    LogTags.ALARM,
                    "⚠️ Freigegebene Tage: Beobachtung endete - neuer Anlauf " +
                        "$versuch/$SKIP_OBSERVE_RESUBSCRIBE_ATTEMPTS in " +
                        "${SKIP_OBSERVE_RESUBSCRIBE_DELAY_MS / 1000}s"
                )
                delay(SKIP_OBSERVE_RESUBSCRIBE_DELAY_MS)
            }
        }
    }

    /**
     * Gibt einen Kalendertag frei: die Wecker dieses Tages werden geloescht und entstehen nicht
     * neu, "Nicht stoeren" und der Schicht-Dimmer behandeln ihn wie jeden anderen freien Tag.
     *
     * Die Wiedereintrittssperre wird mit dem Ueberspringen GETEILT ([skipVorgangLaeuft]), und das
     * ist Absicht: beide Vorgaenge cancellen und loeschen Wecker. Liefen sie gleichzeitig, faende
     * der zweite denselben, noch nicht geloeschten Eintrag - genau die Verschraenkung, gegen die
     * die Sperre geschrieben ist.
     */
    fun tagFreigeben(datum: LocalDate) = zeitraumFreigeben(datum, datum)

    /**
     * #142: gibt [von] bis [bis] frei (ein Tag: von == bis). Die Sperre ist dieselbe wie bei
     * [tagFreigeben] und beim Ueberspringen ([skipVorgangLaeuft]).
     *
     * Ein Teilerfolg ist ein eigener Fall: die Tage bis zum gescheiterten BLEIBEN frei
     * (Eigentuemer-Entscheidung), und der Hinweis sagt genau das ([freigabeHinweis]).
     */
    fun zeitraumFreigeben(von: LocalDate, bis: LocalDate) {
        if (skipVorgangLaeuft) {
            Logger.w(LogTags.ALARM, "⏳ Freigabe ignoriert - es laeuft bereits ein Wecker-Vorgang")
            return
        }
        skipVorgangLaeuft = true
        viewModelScope.launch {
            try {
                _tagFreigabeState.update { it.copy(isLoading = true, hinweis = null, hinweisErfolgBis = null) }
                val ergebnis = tagFreigabeUseCase.freigebenZeitraum(von, bis)
                val fehler = ergebnis.fehler
                if (fehler == null) {
                    Logger.business(
                        LogTags.ALARM,
                        "✅ Dienst faellt aus: $von bis $bis (${ergebnis.geloeschteWecker} Wecker entfernt)"
                    )
                } else {
                    Logger.e(
                        LogTags.ALARM,
                        "❌ Dienst faellt aus $von bis $bis: nur bis ${ergebnis.freigegebenBis} freigegeben",
                        fehler
                    )
                }
                val wiederherstellung = when (fehler) {
                    null -> null
                    // NICHT ABBRECHBAR - gleiche Begruendung wie beim abgebrochenen
                    // Ueberspringen: die Wecker sind bereits gecancelt, ihre Eintraege aber noch
                    // im Bestand. Stirbt der viewModelScope hier, bleibt genau der sichtbare,
                    // stumme Wecker zurueck.
                    is FreigabeZurueckgenommenException -> withContext(NonCancellable) {
                        stelleNachAbgebrochenerFreigabeWiederHer(fehler)
                    }
                    else -> Wiederherstellung.NichtsGeaendert
                }
                // Der gescheiterte Tag: die Ausnahme kennt ihn; sonst (z. B. gesperrte
                // Persistenz) ist es der Tag nach dem letzten gelungenen.
                val fehlerTag = (fehler as? FreigabeZurueckgenommenException)?.datum
                    ?: if (fehler != null) (ergebnis.freigegebenBis?.plusDays(1) ?: von) else null
                val hinweis = freigabeHinweis(
                    von = von,
                    bis = bis,
                    freigegebenBis = ergebnis.freigegebenBis,
                    geloeschteWecker = ergebnis.geloeschteWecker,
                    ueberspringenAufgehoben = ergebnis.ueberspringenAufgehoben,
                    fehlerTag = fehlerTag,
                    wiederherstellung = wiederherstellung
                )
                _tagFreigabeState.update {
                    it.copy(
                        isLoading = false,
                        hinweis = hinweis,
                        hinweisErfolgBis = if (fehler == null && hinweis != null) bis else null
                    )
                }
            } finally {
                skipVorgangLaeuft = false
            }
        }
    }

    /** Nimmt die Freigabe eines Tages zurueck - siehe [freigabenZuruecknehmen]. */
    fun freigabeZuruecknehmen(datum: LocalDate, onFreigabeAufgehoben: () -> Unit) =
        freigabenZuruecknehmen(setOf(datum), onFreigabeAufgehoben)

    /**
     * Nimmt Freigaben zurueck. [onFreigabeAufgehoben] laeuft ERST DANACH und stoesst den
     * Wiederaufbau aus dem Kalenderstand an - dieselbe Reihenfolge wie bei [cancelSkip]: ein Sync
     * davor liefe noch gegen das Gate und baute gar nichts auf.
     *
     * #142: nur HAND-Freigaben; ein Tag, der laut Kalender krankgemeldet ist, bleibt frei. Mehrere
     * Tage (Ausfall-Karte der Uebersicht) in einem Vorgang.
     */
    fun freigabenZuruecknehmen(tage: Set<LocalDate>, onFreigabeAufgehoben: () -> Unit) {
        if (skipVorgangLaeuft) {
            Logger.w(LogTags.ALARM, "⏳ Ruecknahme ignoriert - es laeuft bereits ein Wecker-Vorgang")
            return
        }
        skipVorgangLaeuft = true
        viewModelScope.launch {
            try {
                _tagFreigabeState.update { it.copy(isLoading = true, hinweis = null, hinweisErfolgBis = null) }
                tagFreigabeUseCase.zuruecknehmenTage(tage)
                    .onSuccess {
                        Logger.business(LogTags.ALARM, "✅ Freigabe zurueckgenommen: ${tage.sorted()}")
                        _tagFreigabeState.update { it.copy(isLoading = false) }
                        onFreigabeAufgehoben()
                    }
                    .onFailure { fehler ->
                        Logger.e(LogTags.ALARM, "❌ Ruecknahme der Freigabe fehlgeschlagen", fehler)
                        _tagFreigabeState.update {
                            it.copy(
                                isLoading = false,
                                hinweis = "„Zurücknehmen“ hat nicht geklappt – der Dienst fällt weiter aus, und es wird kein Wecker gestellt. Bitte noch einmal versuchen."
                            )
                        }
                    }
            } finally {
                skipVorgangLaeuft = false
            }
        }
    }

    /**
     * Behebt den Zwischenzustand einer abgebrochenen Freigabe: die Systemalarme des Tages sind
     * gecancelt, ihre Eintraege liegen noch im Bestand - sichtbare, stumme Wecker. Der UseCase
     * kann sie nicht selbst wieder stellen (`AlarmUseCase` haengt fuer sein Gate bereits an ihm,
     * die Gegenrichtung waere ein DI-Zyklus), also tut es diese Stelle.
     *
     * Jeder Rueckgabewert beschreibt nur, was wirklich passiert ist - den Text dazu baut
     * [freigabeHinweis] (#142).
     */
    private suspend fun stelleNachAbgebrochenerFreigabeWiederHer(
        fehler: FreigabeZurueckgenommenException
    ): Wiederherstellung {
        if (!fehler.freigabeZurueckgenommen) {
            // Markierung steht noch: jedes Re-Arming weist der Backstop in scheduleSystemAlarm()
            // ab. Die Wecker kommen zurueck, sobald die Freigabe weg ist - versprechen laesst
            // sich das dem Nutzer aber nicht.
            Logger.e(
                LogTags.ALARM,
                "❌ Freigabe fuer ${fehler.datum} abgebrochen, Markierung liess sich nicht raeumen - kein Re-Arming"
            )
            return Wiederherstellung.MarkierungStehtNoch
        }

        // #142, Review S6: ist der Tag ZUGLEICH laut Kalender krankgemeldet, bleibt er nach der
        // Ruecknahme der Hand-Markierung trotzdem frei - der Backstop in scheduleSystemAlarm()
        // weist jedes Re-Arming ab, und "klingeln wie geplant" waere gelogen. Also gar nicht erst
        // versuchen; die liegengebliebenen Eintraege raeumt das Gate im naechsten Sync (cancel,
        // dann delete). Ein Lesefehler zaehlt als "nicht krank": dann laeuft das bisherige
        // Re-Arming, und dessen Bilanz sagt ehrlich, was gestellt wurde.
        val kalenderKrank = try {
            fehler.datum in tagFreigabeUseCase.freigabeQuellenNow().kalender
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "⚠️ Freigabe-Quellen nicht lesbar - Re-Arming wie bisher", e)
            false
        }
        if (kalenderKrank) {
            Logger.w(
                LogTags.ALARM,
                "⚠️ Freigabe fuer ${fehler.datum} abgebrochen, Tag laut Kalender krank - kein Re-Arming"
            )
            return Wiederherstellung.KalenderKrank
        }

        // EIN FEHLENDER EINTRAG IST EIN MISSLUNGENER, KEIN UEBERGANGENER. `alarmIds` traegt ALLE
        // Wecker des Tages, auch die, die vor dem Fehlschlag bereits erfolgreich geloescht wurden -
        // deren Systemalarme sind gecancelt und ihre Eintraege weg. Wer sie per `mapNotNull` still
        // aus der Bilanz fallen laesst, meldet "klingeln wie geplant" fuer Wecker, die es nicht
        // mehr gibt: gecancelt, aus Bestand und Direct-Boot-Spiegel entfernt, und die Anzeige
        // verspricht Ruhe. Dieselbe Falle faengt `stelleNachAbgebrochenemSkipWiederHer()` mit
        // seinem `if (alarm == null)`-Zweig ab. Ein Lesefehler des Bestands zaehlt aus demselben
        // Grund als Fehlschlag und nicht als "nichts zu tun".
        val bestandGelesen = alarmUseCase.getAllAlarms()
        val bestand = bestandGelesen.getOrNull().orEmpty()
        var misslungen = if (bestandGelesen.isFailure) fehler.alarmIds.size else 0
        if (bestandGelesen.isSuccess) {
            val jetzt = System.currentTimeMillis()
            for (id in fehler.alarmIds) {
                val alarm = bestand.find { it.id == id }
                // Eine verstrichene Weckzeit hat nichts mehr zu stellen. Seit G5-05 meldet
                // scheduleSystemAlarm() sie als Fehlschlag - gezaehlt als "steht nicht mehr"
                // waere das falsch: dieser Wecker hatte seinen Morgen schon.
                if (alarm != null && alarm.triggerTime <= jetzt) continue
                if (alarm == null || alarmUseCase.scheduleSystemAlarm(alarm).isFailure) {
                    misslungen++
                }
            }
        }
        return if (misslungen == 0) {
            Logger.business(LogTags.ALARM, "✅ Abgebrochene Freigabe zurueckgenommen - Wecker wieder armiert")
            Wiederherstellung.KlingelnWieGeplant
        } else {
            Logger.e(
                LogTags.ALARM,
                "❌ Abgebrochene Freigabe: $misslungen Wecker konnten nicht wieder gestellt werden"
            )
            Wiederherstellung.Misslungen(misslungen)
        }
    }

    /**
     * „Nicht wecken“: schaltet den naechsten klingelnden Wecker einmal ab.
     *
     * @param angezeigtesZiel Weckzeitpunkt des Weckers, an dessen Zeile getippt wurde. Die
     *   Tagesliste rechnet mit ihrer eigenen Uhr; nur dieser Wert sagt, was der Nutzer GESEHEN hat.
     *   `null` = der Wecker aus [AlarmUiState.nextRingingAlarmTriggerTime].
     */
    fun skipNextAlarm(angezeigtesZiel: Long? = null) {
        // Zweiter Druck auf einen noch laufenden Vorgang: nichts tun. Der zweite Lauf faende
        // denselben, noch nicht geloeschten Alarm - Begruendung an [skipVorgangLaeuft].
        if (skipVorgangLaeuft) {
            Logger.w(
                LogTags.ALARM_SKIP,
                "⏳ Nicht wecken ignoriert - es laeuft bereits ein Skip-Vorgang"
            )
            return
        }
        // DAS ZIEL MUSS NOCH DER ANGEZEIGTE WECKER SEIN (Review 1.48.0): Die Zeile mit dem Knopf
        // nennt die Uhrzeit, berechnet aber nur, wenn Bestand oder Skip-Zustand sich aendern -
        // einen Zeit-Ticker gibt es nicht. Klingelt der genannte Wecker und wird beendet, steht er
        // bis zum naechsten Sync im Bestand und in der Liste, waehrend skipNextAlarm() im UseCase
        // zum Tippzeitpunkt neu waehlt: es traefe den Wecker von MORGEN, den die Zeile nie genannt
        // hat. Deshalb hier mit der Uhr von jetzt nachrechnen; weicht das Ziel ab, wird die
        // Anzeige erneuert und NICHTS abgeschaltet.
        val angezeigt = _uiState.value
        val genannt = angezeigtesZiel ?: angezeigt.nextRingingAlarmTriggerTime
        val frisch = uebernehmeAlarmAnzeige(angezeigt, angezeigt.activeAlarms)
        // Per Konstruktion das Ziel, das der UseCase gleich waehlt (dieselbe Auswahlfunktion,
        // dieselbe Grundmenge) - Quelle fuer den Tag der Zeile „weckt diesmal nicht“.
        val ziel = frisch.nextRingingAlarmTriggerTime
        if (ziel != genannt) {
            Logger.w(
                LogTags.ALARM_SKIP,
                "⏭️ Ueberspringen abgelehnt - der angezeigte Wecker (${angezeigt.nextRingingAlarmTime}) " +
                    "ist nicht mehr der naechste klingelnde; Anzeige erneuert"
            )
            _uiState.value = frisch
            _skipState.update {
                it.copy(restoreNotice = ueberspringenZielVerstrichenHinweis(frisch.nextRingingAlarmTriggerTime != null))
            }
            return
        }
        skipVorgangLaeuft = true
        viewModelScope.launch {
            try {
                // restoreNotice gehoert zum VORIGEN Aufheben-Vorgang - beim neuen Ueberspringen weg.
                _skipState.value = _skipState.value.copy(isLoading = true, restoreNotice = null)

                alarmSkipUseCase.skipNextAlarm()
                    .onSuccess { result ->
                        Logger.business(
                            LogTags.ALARM_SKIP,
                            "✅ Next alarm skip activated: ${result.alarmName}"
                        )
                        // Den gerade BESTAETIGT geschriebenen Zustand selbst uebernehmen, statt auf
                        // die naechste Emission zu warten: der Flow kann geendet sein, und dann bliebe
                        // der Spinner ewig stehen - samt gesperrtem „Doch wecken“ (siehe
                        // [applySkipState]). Eine Vermutung ist das nicht, das Schreiben ist durch.
                        applySkipState(
                            isNextAlarmSkipped = true,
                            skippedAlarmId = result.alarmId,
                            skippedAlarmTriggerTime = ziel,
                            // #309: `AlarmSkipResult` traegt das Merkmal nicht. Diese Uebernahme
                            // laeuft oft NACH der Flow-Emission, und danach emittiert nichts mehr -
                            // ein pauschales `false` bliebe also stehen. Deshalb aus dem Wecker
                            // abgeleitet, der vor dem Aufruf angezeigt war: dieselbe Grundmenge wie
                            // die Auswahl im UseCase, gefunden ueber die BESTAETIGTE id statt einer
                            // neuen Auswahl. Nicht gefunden heisst `false`: im Zweifel zeigt die
                            // Liste einen Wecker zu viel als „weckt diesmal nicht“, nie einen stumm
                            // bleibenden als „Weckt“.
                            ohneTermin = angezeigt.activeAlarms
                                .firstOrNull { it.id == result.alarmId }
                                ?.eventId?.isEmpty() ?: false
                        )
                    }
                    .onFailure { error ->
                        Logger.e(LogTags.ALARM_SKIP, "❌ Failed to skip next alarm", error)
                        // Ein halb durchgefuehrtes Ueberspringen muss der Nutzer SEHEN: restoreNotice
                        // ist der einzige Kanal, den die Oberflaeche zeigt (und zwar auch dann, wenn
                        // es gerade weder aktiven Alarm noch aktives Ueberspringen gibt).
                        //
                        // DER TEXT ENTSTEHT VOR DER ZUWEISUNG, und die laeuft ueber `update {}`:
                        // stelleNachAbgebrochenemSkipWiederHer() suspendiert (DataStore-Lesen und
                        // AlarmManager), und genau in dieser Zeit traegt der Collector aus
                        // observeSkipStatus() den vom UseCase bereits geraeumten Merker in den Zustand.
                        // Stand der Aufruf als Argument in einem `copy()` auf `_skipState.value`, war
                        // der Empfaenger schon VOR der Suspendierung gelesen - die Zuweisung machte die
                        // Emission wieder rueckgaengig. Die Oberflaeche zeigte danach "Nächster Alarm
                        // wird übersprungen" samt "Aufheben" fuer ein Ueberspringen, das es nicht mehr
                        // gibt, und blendete den gerade wieder armierten Wecker ueber skippedAlarmId
                        // aus "Nächster Alarm" aus.
                        val hinweis = if (error is SkipRolledBackException) {
                            // NICHT ABBRECHBAR - dieselbe Begruendung wie bei pause()/resume()
                            // der Master-Pause: hier wird ein Zustand HERGESTELLT, nicht bloss
                            // gelesen. Der UseCase haelt seine eigenen Schritte bereits per
                            // withContext(NonCancellable) zusammen und liefert die Ruecknahme
                            // danach als Ergebnis - der Systemalarm ist zu diesem Zeitpunkt
                            // gecancelt, der Eintrag aber noch im Bestand. Ist der
                            // viewModelScope inzwischen tot (Activity endgueltig beendet,
                            // ViewModel geraeumt), starb das Re-Armieren am ersten
                            // Suspensionspunkt - zurueck blieb der sichtbare, stumme Wecker.
                            // Ein Nachholer traegt das nicht zuverlaessig: syncAlarms() re-armt
                            // nur kalenderbasierte Alarme, ein MANUELLER Wecker (den der Sync
                            // per keepManualAlarms nur schont) bliebe bis zum naechsten
                            // Neustart stumm.
                            withContext(NonCancellable) {
                                stelleNachAbgebrochenemSkipWiederHer(error)
                            }
                        } else {
                            "„Nicht wecken“ hat nicht geklappt – am Wecker hat sich nichts " +
                                "geändert. Bitte noch einmal versuchen."
                        }
                        _skipState.update {
                            it.copy(
                                isLoading = false,
                                restoreNotice = hinweis
                            )
                        }
                    }
            } finally {
                // Auch bei Abbruch (ViewModel wird geraeumt) freigeben - sonst bliebe die Sperre
                // fuer die Restlaufzeit der Instanz haengen und beide Knoepfe waeren tot.
                skipVorgangLaeuft = false
            }
        }
    }

    /**
     * Behebt den Zwischenzustand, den ein abgebrochenes Ueberspringen hinterlaesst, und sagt dem
     * Nutzer, was nun gilt.
     *
     * Der Ausgangspunkt ist die schlimmste Klasse ueberhaupt: der Wecker steht sichtbar in der
     * Liste, sein Systemalarm ist aber schon gecancelt - ein stummer Wecker mit Anzeige. Der
     * UseCase kann ihn nicht selbst wieder stellen (`AlarmUseCase` haengt fuer den Skip-Backstop
     * bereits an ihm, die Gegenrichtung waere ein DI-Zyklus), deshalb tut es diese Stelle.
     *
     * Jeder Rueckgabetext beschreibt nur, was wirklich passiert ist - "klingelt wie geplant" darf
     * hier ausschliesslich stehen, wenn das Armieren tatsaechlich gelungen ist.
     */
    private suspend fun stelleNachAbgebrochenemSkipWiederHer(fehler: SkipRolledBackException): String {
        if (!fehler.skipFlagCleared) {
            // Merker noch gesetzt: ein Re-Arming wuerde der Skip-Backstop in
            // scheduleSystemAlarm() abweisen. Der Wecker kommt trotzdem zurueck - spaetestens
            // beim naechsten Neustart armiert der BootReceiver ihn ungefiltert -, aber
            // versprechen laesst sich das dem Nutzer nicht.
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Skip fuer Alarm ${fehler.alarmId} abgebrochen, Merker liess sich nicht raeumen - kein Re-Arming moeglich"
            )
            return "„Nicht wecken“ hat nicht geklappt und ließ sich nicht sauber zurücknehmen. " +
                "Bitte in der Liste im Bereich „Wecker“ prüfen, ob der Wecker noch steht."
        }

        val alarm = alarmUseCase.getAllAlarms().getOrNull()?.find { it.id == fehler.alarmId }
        if (alarm == null) {
            Logger.w(
                LogTags.ALARM_SKIP,
                "⚠️ Abgebrochener Skip: Alarm ${fehler.alarmId} ist nicht mehr im Bestand - kein Re-Arming"
            )
            return "„Nicht wecken“ hat nicht geklappt. Der Wecker ist nicht mehr in der Liste – " +
                "bitte im Bereich „Wecker“ prüfen und gegebenenfalls neu stellen."
        }

        val armiert = alarmUseCase.scheduleSystemAlarm(alarm)
        return if (armiert.isSuccess) {
            Logger.business(
                LogTags.ALARM_SKIP,
                "✅ Abgebrochener Skip zurueckgenommen - Alarm ${alarm.id} wieder armiert"
            )
            "„Nicht wecken“ hat nicht geklappt und wurde zurückgenommen. Der Wecker um " +
                "${alarm.formattedTime} klingelt wie geplant."
        } else {
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Abgebrochener Skip: Alarm ${alarm.id} konnte nicht wieder armiert werden",
                armiert.exceptionOrNull()
            )
            "„Nicht wecken“ hat nicht geklappt. Der Wecker um ${alarm.formattedTime} konnte " +
                "nicht wieder gestellt werden – bitte im Bereich „Wecker“ prüfen."
        }
    }

    /**
     * Hebt das Ueberspringen auf UND stellt den Alarm wieder her.
     *
     * [onSkipCleared] laeuft ERST NACH dem erfolgreichen Loeschen des Flags und stoesst den
     * Wiederaufbau aus dem Kalenderstand an - die Reihenfolge ist tragend, ein Sync vor dem
     * Loeschen wuerde am Skip-Gate in syncAlarms() haengenbleiben und den Alarm sofort wieder
     * verwerfen.
     *
     * WARUM ES DEN WIEDERAUFBAU BRAUCHT: skipNextAlarm() loescht den Alarm hart - System-Alarm
     * gecancelt UND AlarmInfo aus dem Repository entfernt (SKIP-IMMEDIATE-UX, damit er sofort aus
     * der Statusleiste verschwindet). cancelSkip() raeumte bis v1.26.2 nur das Flag weg und stellte
     * nichts wieder her: "Ueberspringen" war damit unumkehrbar, obwohl die Oberflaeche ein
     * "Aufheben" anbietet. Fuer eine Wecker-App heisst das ein stillschweigend geloeschter Wecker.
     *
     * Der Wiederaufbau geht bewusst ueber den regulaeren Kalender-Sync statt ueber einen
     * gesicherten AlarmInfo-Schnappschuss: der Kalenderstand ist die Wahrheit, aus der alle Alarme
     * entstehen. Hat sich die Schicht inzwischen verschoben, kommt die AKTUELLE Weckzeit zurueck,
     * nicht die alte - dieselbe Konsistenz wie beim Wiedereinschalten der automatischen Alarme.
     *
     * MANUELLE WECKER GEHEN DIESEN WEG NICHT: sie haben kein Kalender-Event, aus dem der Sync sie
     * rekonstruieren koennte. Fuer sie sichert das Ueberspringen einen vollstaendigen
     * [ManualAlarmSnapshot] im Skip-Zustand; [restoreSkippedManualAlarm] baut ihn daraus wieder
     * auf - siehe dort. Geloescht werden beim Ueberspringen weiterhin BEIDE Alarmarten, damit
     * kein uebersprungener Eintrag im Bestand liegenbleibt, den der Direct-Boot-Spiegel oder die
     * Hue-Tagesplanung ungefiltert weiterverwenden.
     */
    fun cancelSkip(onSkipCleared: () -> Unit = {}) {
        // Dieselbe Wiedereintrittssperre wie beim Ueberspringen: waehrend hier Merker,
        // Schnappschuss und Wecker auseinandergefaedelt werden, darf kein zweiter Vorgang
        // denselben Stand anfassen (Begruendung an [skipVorgangLaeuft]). Besonders hier: ein
        // Aufheben mitten in einem laufenden Ueberspringen raeumte den Merker weg, den jenes
        // gerade setzt - Endstand waere ein geloeschter Wecker ohne Merker und ohne Systemalarm.
        if (skipVorgangLaeuft) {
            Logger.w(
                LogTags.ALARM_SKIP,
                "⏳ Aufheben ignoriert - es laeuft bereits ein Skip-Vorgang"
            )
            return
        }
        skipVorgangLaeuft = true
        viewModelScope.launch {
            try {
                // Den Skip-Zustand VOR dem Aufheben lesen: cancelSkip() raeumt die ganze
                // Schluesselgruppe ab, danach ist der gesicherte manuelle Wecker weg.
                //
                // KEINE stille Degradierung auf null: ein Lesefehler ist etwas ANDERES als "es gab
                // keinen gesicherten Wecker". Wuerden beide gleich behandelt, raeumte "Aufheben" das
                // Flag weg und der manuelle Wecker verschwaende wortlos - der Nutzer haette einen
                // Wecker, den die Oberflaeche nicht mehr als uebersprungen zeigt und den niemand
                // stellt. Der Fehler wird deshalb bis zur Oberflaeche durchgereicht (restoreNotice).
                //
                // isLoading traegt hier zweierlei: den Spinner im „Doch wecken“-Knopf und - zusammen
                // mit [skipVorgangLaeuft] - dessen Sperre, solange geschrieben wird.
                _skipState.value = _skipState.value.copy(restoreNotice = null, isLoading = true)

                val status = alarmSkipUseCase.getSkipStatus()
                if (status.isFailure) {
                    // NICHT aufheben. Der Skip-Zustand traegt den gesicherten manuellen Wecker, und
                    // cancelSkip() raeumt die ganze Schluesselgruppe ab - wer hier weitermacht,
                    // vernichtet einen Wecker, den er nicht einmal lesen konnte. Ein Lesefehler ist
                    // typischerweise voruebergehend; der Skip bleibt bestehen und der naechste Versuch
                    // hat wieder alles. Andere Wecker kostet das nichts: das Skip-Gate ist auf
                    // skippedAlarmId gemuenzt (AlarmUseCase.istUebersprungen: Kennung bzw.
                    // Weckzeitpunkt) und betrifft nur diesen einen.
                    Logger.e(
                        LogTags.ALARM_SKIP,
                        "❌ Skip-Zustand beim Aufheben nicht lesbar - Aufheben abgebrochen, damit ein " +
                            "gesicherter manueller Wecker nicht mit abgeraeumt wird",
                        status.exceptionOrNull()
                    )
                    _skipState.value = _skipState.value.copy(
                        restoreNotice = "Der gespeicherte Stand ließ sich gerade nicht lesen – „Doch wecken“ " +
                            "wurde deshalb NICHT ausgeführt, damit nichts verloren geht. " +
                            "Bitte gleich noch einmal versuchen."
                    )
                    return@launch
                }

                val skipStatus = status.getOrThrow()
                val entschluesselt =
                    if (!skipStatus.isNextAlarmSkipped) {
                        Result.success(null)
                    } else {
                        ManualAlarmSnapshot.decode(skipStatus.skippedManualAlarm)
                    }
                val manualAlarm = entschluesselt.getOrNull()

                // VOR dem Aufheben pruefen, ob der gesicherte manuelle Wecker ueberhaupt zurueckkann.
                // Der Grund fuer diese Reihenfolge: cancelSkip() loescht Flag UND Schnappschuss in
                // einem Zug. Wer erst aufhebt und dann feststellt, dass gerade eine Master-Pause laeuft,
                // hat den Wecker endgueltig verloren - obwohl das Hindernis in einer Stunde weg sein
                // kann. Deshalb: bei einem BEHEBBAREN Hindernis bleibt alles, wie es ist, und der
                // Nutzer erfaehrt, was zu tun ist.
                if (manualAlarm != null) {
                    val hindernis = behebbaresRestoreHindernis(manualAlarm)
                    if (hindernis != null) {
                        Logger.w(
                            LogTags.ALARM_SKIP,
                            "⏸️ Aufheben abgebrochen - manueller Wecker ${manualAlarm.id} koennte jetzt " +
                                "nicht zurueckkehren; Skip und Schnappschuss bleiben erhalten"
                        )
                        _skipState.value = _skipState.value.copy(restoreNotice = hindernis)
                        return@launch
                    }
                }

                alarmSkipUseCase.cancelSkip()
                    .onSuccess {
                        Logger.business(
                            LogTags.ALARM_SKIP,
                            "✅ Skip cancelled by user - Wiederaufbau aus dem Kalenderstand wird angestossen"
                        )
                        // Das Loeschen des Merkers ist bestaetigt - also selbst uebernehmen, statt auf
                        // die naechste Emission zu warten. Ist der Flow geendet, zeigte die
                        // Oberflaeche sonst weiter „weckt diesmal nicht“ samt „Doch wecken“ fuer ein
                        // Ueberspringen, das es nicht mehr gibt.
                        applySkipState(
                            isNextAlarmSkipped = false,
                            skippedAlarmId = null,
                            skippedAlarmTriggerTime = null,
                            ohneTermin = false
                        )
                        // Erst der manuelle Zweig (braucht das bereits geloeschte Flag, sonst weist
                        // der Skip-Backstop in scheduleSystemAlarm() das Re-Arming ab), dann der
                        // kalenderbasierte Wiederaufbau des Aufrufers.
                        if (entschluesselt.isFailure) {
                            // Anders als ein Lesefehler oben ist ein kaputter Schnappschuss DAUERHAFT
                            // kaputt - ihn zu behalten wuerde das Aufheben fuer immer blockieren.
                            // Also aufheben, aber sagen, was verloren ist.
                            Logger.e(
                                LogTags.ALARM_SKIP,
                                "❌ Gesicherter manueller Wecker nicht entschluesselbar - er ist verloren",
                                entschluesselt.exceptionOrNull()
                            )
                            _skipState.value = _skipState.value.copy(
                                restoreNotice = "„Nicht wecken“ ist zurückgenommen, aber der gesicherte " +
                                    "Stand war beschädigt. Falls es ein manuell gestellter Wecker war, " +
                                    "bitte im Bereich „Wecker“ über „Manueller Wecker“ neu anlegen."
                            )
                        } else {
                            restoreSkippedManualAlarm(manualAlarm)
                        }
                        onSkipCleared()
                        // State wird automatisch über skipStatusFlow aktualisiert
                    }
                    .onFailure { error ->
                        Logger.e(LogTags.ALARM_SKIP, "❌ Failed to cancel skip", error)
                    }
            } finally {
                skipVorgangLaeuft = false
                // Der Ladezustand gehoert an dieselbe Klammer wie die Sperre - sonst bliebe der
                // Spinner an einem der frueh abbrechenden Zweige stehen.
                _skipState.update { it.copy(isLoading = false) }
            }
        }
    }

    /**
     * Nennt das Hindernis, das eine Wiederherstellung JETZT unmoeglich macht, aber SPAETER von
     * selbst oder durch den Nutzer verschwindet - oder null, wenn nichts im Weg steht.
     *
     * Warum das VOR dem Aufheben geprueft wird, steht in [cancelSkip]: Flag und Schnappschuss
     * fallen gemeinsam, ein zu frueh aufgehobener Skip kostet den Wecker endgueltig.
     *
     * Endgueltige Hindernisse gehoeren NICHT hierher: eine verstrichene Weckzeit wird nicht mehr
     * gueltig, und ein beschaedigter Schnappschuss repariert sich nicht. Die bleiben in
     * [restoreSkippedManualAlarm] bzw. in [cancelSkip] - sonst liesse sich das Ueberspringen nie
     * wieder aufheben.
     */
    private suspend fun behebbaresRestoreHindernis(alarm: AlarmInfo): String? {
        // Dieselben zwei Abschaltungen wie beim Anlegen: Wiederherstellen heisst einen Wecker
        // anlegen und stellen - genau das, was createManualAlarm() waehrend der Master-Pause und
        // bei ausgeschalteten "Automatischen Alarmen" verweigert. Ohne dieselben Gates entstuende
        // hier ein Wecker, den der naechste syncAlarms()-Lauf ohne Rueckmeldung wieder wegraeumt.
        if (masterPausePrefs.pausedNow()) {
            return "Der manuelle Wecker für ${alarm.formattedTime}, den du mit „Nicht wecken“ abgeschaltet hast, " +
                "kann gerade nicht zurückkehren: die Hintergrunddienste sind pausiert. " +
                "„Nicht wecken“ bleibt so lange bestehen – bitte zuerst die Master-Pause beenden " +
                "und dann erneut auf „Doch wecken“ tippen."
        }

        // KEIN `getOrNull() ?: true`: ein nicht lesbarer Konfigurationsstand ist etwas anderes
        // als "Automatische Alarme sind an". Wer beides gleich behandelt, laesst den Waechter
        // gruenes Licht geben, cancelSkip() raeumt Flag UND Schnappschuss ab - und wenn die
        // Abschaltung doch aktiv war, loescht der naechste syncAlarms()-Lauf den gerade
        // wiederhergestellten Wecker wortlos. Ein Lesefehler ist genau das BEHEBBARE Hindernis,
        // fuer das es diese Funktion gibt.
        val konfiguration = shiftUseCase.getCurrentShiftConfig()
        if (konfiguration.isFailure) {
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Schicht-Konfiguration beim Aufheben nicht lesbar - Aufheben zurueckgestellt",
                konfiguration.exceptionOrNull()
            )
            return "Der manuelle Wecker für ${alarm.formattedTime}, den du mit „Nicht wecken“ abgeschaltet hast, " +
                "kann gerade nicht zurückkehren: die Einstellungen ließen sich nicht lesen. " +
                "„Nicht wecken“ bleibt bestehen, damit nichts verloren geht – bitte gleich noch " +
                "einmal versuchen."
        }
        val autoAlarmEnabled = konfiguration.getOrThrow().autoAlarmEnabled
        if (!autoAlarmEnabled) {
            return "Der manuelle Wecker für ${alarm.formattedTime}, den du mit „Nicht wecken“ abgeschaltet hast, " +
                "kann gerade nicht zurückkehren: „Automatische Alarme“ ist ausgeschaltet, und " +
                "solange das so ist, werden ALLE Wecker gelöscht. „Nicht wecken“ bleibt so lange " +
                "bestehen – bitte zuerst einschalten und dann erneut auf „Doch wecken“ tippen."
        }

        // ES GIBT NUR EINEN MANUELLEN WECKER. Zwischen Ueberspringen und Aufheben ist dieser
        // Platz frei (der uebersprungene wurde geloescht), der Nutzer kann in der Zwischenzeit
        // also einen neuen anlegen - createManualAlarm() findet dann keinen bestehenden zum
        // Ersetzen. Wuerde der gesicherte danach einfach zurueckgeschrieben, gaebe es ZWEI:
        // die Karte zeigt nur einen, der "Loeschen"-Knopf trifft nur den gezeigten, und
        // syncAlarms() schont manuelle Alarme ausdruecklich - der andere waere ein armierter
        // Wecker ohne Bedienoberflaeche. Der zuletzt vom Nutzer angelegte gewinnt.
        //
        // AUCH HIER KEIN getOrNull(): ein nicht lesbarer Alarm-Bestand wuerde zu "es gibt keinen
        // anderen manuellen Wecker" degradieren - dieselbe stille Degradierung, die den
        // Schnappschuss vernichtet, den diese Funktion schuetzen soll. Ein Lesefehler ist
        // voruebergehend und damit behebbar; der Skip bleibt so lange stehen.
        val bestand = alarmUseCase.getAllAlarms()
        if (bestand.isFailure) {
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Alarm-Bestand beim Aufheben nicht lesbar - Aufheben zurueckgestellt",
                bestand.exceptionOrNull()
            )
            return "Der manuelle Wecker für ${alarm.formattedTime}, den du mit „Nicht wecken“ abgeschaltet hast, " +
                "kann gerade nicht zurückkehren: die gespeicherten Wecker ließen sich nicht " +
                "lesen. „Nicht wecken“ bleibt bestehen, damit nichts verloren geht – bitte gleich " +
                "noch einmal versuchen."
        }
        val bestehenderManueller = bestand.getOrThrow()
            .firstOrNull { ManualAlarmConstants.isManualAlarm(it) && it.id != alarm.id }
        if (bestehenderManueller != null) {
            // KEIN "einfach neu anlegen" mehr in diesem Text: die ID eines manuellen Weckers ist
            // ein reiner Hash aus Datum und Schicht, der Neuanlegeweg trifft also exakt den noch
            // stehenden Skip-Merker. Dass er trotzdem funktioniert, stellt createManualAlarm()
            // sicher (es hebt einen kollidierenden Skip auf) - empfohlen wird hier aber der
            // Weg, der Schnappschuss und Wecker sauber zusammenfuehrt.
            return "Der manuelle Wecker für ${alarm.formattedTime}, den du mit „Nicht wecken“ " +
                "abgeschaltet hast, kann nicht zurückkehren, solange ein anderer manueller Wecker " +
                "(${bestehenderManueller.formattedTime}) gestellt ist – es kann immer nur einen " +
                "geben. „Nicht wecken“ bleibt bestehen: bitte den anderen löschen und dann " +
                "erneut auf „Doch wecken“ tippen."
        }

        return null
    }

    /**
     * Nimmt einen gerade angelegten, aber nicht armierbaren Alarm zurueck — die einzige Stelle
     * dafuer, weil beide Aufrufer denselben Fehlerfall haben.
     *
     * @see nimmAlarmZurueck fuer den Ablauf, der ohne `NonCancellable` kaputt ging.
     */
    private suspend fun nimmAlarmZurueckUeberUseCase(alarmId: Int, logTag: String): Unit =
        nimmAlarmZurueck(
            alarmId = alarmId,
            logTag = logTag,
            cancelSystemAlarm = { alarmUseCase.cancelSystemAlarm(it) },
            deleteAlarm = { alarmUseCase.deleteAlarm(it) }
        )

    /**
     * Baut einen uebersprungenen MANUELLEN Wecker aus seinem Schnappschuss wieder auf.
     *
     * Nur er braucht das: kalenderbasierte Alarme entstehen beim naechsten Sync von selbst neu
     * (fuer sie ist [alarm] null), ein von Hand gestellter aus keiner Quelle.
     *
     * REIHENFOLGE: erst speichern, dann armieren - ein armierter Wecker ohne Repository-Eintrag
     * waere weder sichtbar noch abbrechbar. Beide Schritte melden ihren Fehlschlag dem Nutzer,
     * statt in einem Log zu verschwinden.
     *
     * Ist die Weckzeit inzwischen verstrichen, wird NICHTS angelegt und NICHTS armiert - ein
     * Wecker in der Vergangenheit klingelt nicht, und ein stumm im Bestand liegender Eintrag
     * waere genau die Luege, die eine Wecker-App nicht erzaehlen darf. Eine "Schicht
     * entfernt"-Meldung entsteht dabei nicht - eine verstrichene Weckzeit ist keine entfernte
     * Schicht.
     *
     * Scheitert das Armieren, wird der gerade gespeicherte Eintrag wieder zurueckgenommen - die
     * Begruendung steht an der Stelle selbst.
     *
     * Die BEHEBBAREN Hindernisse (Master-Pause, "Automatische Alarme" aus, ein zweiter manueller
     * Wecker) sind hier bewusst NICHT mehr geprueft: sie gehoeren nach
     * [behebbaresRestoreHindernis] und damit VOR das Aufheben des Skips, weil sonst Flag und
     * Schnappschuss schon weg waeren, wenn das Hindernis auffaellt.
     */
    private suspend fun restoreSkippedManualAlarm(alarm: AlarmInfo?) {
        if (alarm == null) return

        if (alarm.triggerTime <= System.currentTimeMillis()) {
            Logger.w(
                LogTags.ALARM_SKIP,
                "⏰ Manueller Wecker ${alarm.id} nicht wiederherstellbar - Weckzeit ${alarm.formattedTime} verstrichen"
            )
            _skipState.value = _skipState.value.copy(
                restoreNotice = "Der manuelle Wecker für ${alarm.formattedTime} wurde nicht wieder " +
                    "gestellt: seine Weckzeit ist inzwischen verstrichen. " +
                    "Bitte bei Bedarf einen neuen manuellen Wecker anlegen."
            )
            return
        }

        val saved = alarmUseCase.saveAlarm(alarm)
        if (saved.isFailure) {
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Manueller Wecker ${alarm.id} liess sich nicht wiederherstellen",
                saved.exceptionOrNull()
            )
            _skipState.value = _skipState.value.copy(
                restoreNotice = "Der manuelle Wecker für ${alarm.formattedTime} konnte nicht " +
                    "wiederhergestellt werden. Bitte im Bereich „Wecker“ über „Manueller Wecker“ neu anlegen."
            )
            return
        }

        val armed = alarmUseCase.scheduleSystemAlarm(alarm)
        if (armed.isFailure) {
            Logger.e(
                LogTags.ALARM_SKIP,
                "❌ Manueller Wecker ${alarm.id} wiederhergestellt, aber nicht stellbar - wird zurueckgenommen",
                armed.exceptionOrNull()
            )
            // ZURUECKROLLEN, nicht liegenlassen. Sonst bliebe ein Eintrag im Bestand UND im
            // Direct-Boot-Spiegel, den nie ein System-Alarm traegt: ein manueller Wecker wird
            // genau einmal armiert (syncAlarms() re-armiert nur Kalenderalarme, keepManualAlarms
            // SCHONT ihn bloss), es kaeme also kein Nachholer. Die Statuszeile wuerde ihn
            // trotzdem als "Naechster Alarm" ankuendigen - ein stummer Wecker mit Anzeige ist
            // die gefaehrlichste Variante.
            // Reihenfolge wie ueberall: erst cancelSystemAlarm(), dann deleteAlarm().
            nimmAlarmZurueckUeberUseCase(alarm.id, LogTags.ALARM_SKIP)

            _skipState.value = _skipState.value.copy(
                restoreNotice = "Der manuelle Wecker für ${alarm.formattedTime} ließ sich nicht " +
                    "mehr stellen und wurde deshalb NICHT wieder in die Liste aufgenommen – so " +
                    "kündigt keine Anzeige einen Wecker an, der stumm bliebe. Bitte im " +
                    "Bereich „Wecker“ über „Manueller Wecker“ neu anlegen."
            )
            return
        }

        Logger.business(
            LogTags.ALARM_SKIP,
            "✅ Manueller Wecker ${alarm.id} nach 'Aufheben' wiederhergestellt und gestellt (${alarm.formattedTime})"
        )
    }

    private companion object {
        /** Neue Anlaeufe fuer [observeSkipStatus], nachdem der Skip-Flow geendet ist. */
        const val SKIP_OBSERVE_RESUBSCRIBE_ATTEMPTS = 3
        const val SKIP_OBSERVE_RESUBSCRIBE_DELAY_MS = 30_000L
    }

    /**
     * Manual Alarm Constants - simplified approach using existing patterns
     */
    object ManualAlarmConstants {
        const val MANUAL_ALARM_PREFIX = "MANUAL_"
        const val MANUAL_SHIFT_ID_PREFIX = "manual_"

        fun createManualAlarmId(date: LocalDate, shiftId: String): Int {
            // ID-BILDUNG, kein Anzeige-Format: der String geht ueber hashCode() in die Alarm-ID
            val dateString = date.format(DateTimeFormatter.ofPattern(DateTimeFormats.ID_DATE_COMPACT))
            return "$MANUAL_ALARM_PREFIX$dateString$shiftId".hashCode()
        }

        fun createManualShiftId(originalShiftId: String, date: LocalDate): String {
            val dateString = date.format(DateTimeFormatter.ofPattern(DateTimeFormats.ID_DATE_COMPACT))
            return "$MANUAL_SHIFT_ID_PREFIX${originalShiftId}_$dateString"
        }

        fun isManualAlarm(alarmInfo: AlarmInfo): Boolean {
            return alarmInfo.shiftId.startsWith(MANUAL_SHIFT_ID_PREFIX)
        }
    }

    /**
     * Haelt die Schichtauswahl des MANUELLEN Weckers am reaktiven Konfigurations-Flow.
     *
     * WELCHER FEHLER: die Liste wurde genau einmal aus `init{}` per Schnappschuss geladen
     * (`getCurrentShiftConfig()`) und mitsamt den kompletten `ShiftDefinition`-Objekten in den
     * Zustand gelegt. Der `AlarmViewModel` haengt an der Activity und ueberlebt Tabwechsel,
     * Unterscreens und Rotation - die Liste stand damit bis zum naechsten App-Start still. Wer die
     * Weckzeit eines Schichttyps aenderte (05:00 -> 04:15) und danach OHNE App-Neustart einen
     * manuellen Wecker fuer genau diese Schicht anlegte, bekam die ALTE Zeit angelegt, und die
     * Karte bestaetigte sie ausdruecklich ("Weckzeit: 05:00"). Ein frisch angelegter Schichttyp
     * fehlte in der Auswahl komplett, ein geloeschter wurde weiter angeboten. Der Kalender-Sync
     * repariert das nicht: er schont manuelle Alarme (`keepManualAlarms`).
     *
     * Regel: reaktiv statt Einmal-Snapshot - eine Schicht-Umbenennung/-Neuanlage ohne App-Neustart
     * muss sofort sichtbar werden. Dieses ViewModel war das einzige mit Einmal-Read.
     *
     * Der Flow degradiert bei unlesbarer Konfiguration bewusst auf die Standardwerte und wirft
     * nicht (`ShiftConfigRepository.shiftConfig`) - der frueher hier eingebaute
     * Default-Fallback-Zweig ist damit hinfaellig und ersatzlos entfallen. Das `catch` bleibt
     * trotzdem: es faengt Fehler aus dem Collector-Rumpf, und ein Abbruch dieser Sammlung wuerde
     * die Auswahl wieder einfrieren.
     */
    private fun observeAvailableShifts() {
        viewModelScope.launch {
            try {
                shiftUseCase.shiftConfig
                    .collect { shiftConfig ->
                        uebernehmeSchichtdefinitionen(manuellAngebotene(shiftConfig.definitions))
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(LogTags.ALARM, "Schicht-Definitionen fuer den manuellen Wecker nicht lesbar", e)
                _manualAlarmState.value = _manualAlarmState.value.copy(
                    error = AppErrorState.validationError("Fehler beim Laden: ${e.message}")
                )
            }
        }
    }

    /**
     * Zieht die Auswahl auf eine neue Definitionsliste nach - ueber die stabile `id`, nicht ueber
     * die Position.
     *
     * DIE FALLE beim Reaktiv-Machen: der alte Code setzte bei jedem Laden
     * `selectedShift = availableShifts.firstOrNull()`. Bei jeder Aenderung an IRGENDEINER
     * Definition waere die Auswahl des Nutzers auf die erste Schicht zurueckgesprungen - und weil
     * die Karte die berechnete Weckzeit direkt daneben zeigt, haette dort still die Zeit einer
     * ANDEREN Schicht gestanden. Deshalb:
     *
     * - Auswahl weiterhin vorhanden -> dasselbe `id`, aber das FRISCHE Objekt (neue Weckzeit).
     * - Noch keine Auswahl getroffen -> KEINE. Das Blatt (B4m) zeigt vor der Wahl "Schicht waehlen"
     *   und sperrt "Alarm erstellen"; bis #287 stand hier die erste verfuegbare Schicht als
     *   Vorbelegung, und die Karte nannte eine Weckzeit, die der Nutzer nie angetippt hatte.
     * - Auswahl weggefallen (geloescht oder ausgeschaltet) -> KEINE stille Ersatzwahl, sondern
     *   Auswahl leeren und es sagen. Ein lautlos ausgetauschter Schichttyp waere eine Weckzeit,
     *   die der Nutzer nie gewaehlt hat; ohne Auswahl ist der Anlegen-Knopf ohnehin gesperrt.
     */
    private fun uebernehmeSchichtdefinitionen(verfuegbar: List<ShiftDefinition>) {
        val bisher = _manualAlarmState.value
        val bisherigeAuswahl = bisher.selectedShift
        val nachgezogen = bisherigeAuswahl?.let { alt -> verfuegbar.firstOrNull { it.id == alt.id } }
        val weggefallen = if (nachgezogen == null) bisherigeAuswahl else null

        _manualAlarmState.value = bisher.copy(
            availableShifts = verfuegbar,
            selectedShift = nachgezogen,
            error = if (weggefallen != null) {
                AppErrorState.validationError(
                    "Der gewählte Schichttyp „${weggefallen.name}“ steht nicht mehr zur " +
                        "Verfügung – bitte einen anderen auswählen."
                )
            } else {
                bisher.error
            }
        )

        // Weckzeit IMMER nachrechnen: sie steht in der Karte und stammt jetzt aus dem frischen
        // Definitionsobjekt. Ohne diesen Aufruf bliebe der alte Text stehen.
        updateCalculatedAlarmTime()

        Logger.business(
            LogTags.ALARM,
            "Schicht-Definitionen fuer manuellen Wecker aktualisiert: ${verfuegbar.size} verfuegbar" +
                (if (weggefallen != null) ", bisherige Auswahl entfallen" else "")
        )
    }

    private fun observeManualAlarms() {
        viewModelScope.launch {
            try {
                sharedActiveAlarms
                    .collect { alarms ->
                        // Filter für manuelle Alarme
                        val manualAlarms = alarms.filter { ManualAlarmConstants.isManualAlarm(it) }
                        val activeManualAlarm = manualAlarms.firstOrNull() // Nur einer zur Zeit

                        _manualAlarmState.value = _manualAlarmState.value.copy(
                            hasActiveManualAlarm = activeManualAlarm != null,
                            activeManualAlarm = activeManualAlarm
                        )
                    }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Rethrow for proper structured concurrency
                throw e
            } catch (e: Exception) {
                Logger.e(LogTags.ALARM, "Error observing manual alarms", e)
            }
        }
    }

    fun selectManualAlarmDate(date: LocalDate) {
        _manualAlarmState.value = _manualAlarmState.value.copy(selectedDate = date)
        updateCalculatedAlarmTime()
    }

    fun selectManualAlarmShift(shift: ShiftDefinition) {
        _manualAlarmState.value = _manualAlarmState.value.copy(selectedShift = shift)
        updateCalculatedAlarmTime()
    }

    private fun updateCalculatedAlarmTime() {
        val state = _manualAlarmState.value
        val selectedShift = state.selectedShift
        val selectedDate = state.selectedDate

        if (selectedShift != null) {
            // Nutzer-konfigurierte Weckzeit, ohne Versatz
            val alarmDateTime = selectedDate.atTime(selectedShift.alarmTime)

            val formattedTime = alarmDateTime.format(
                DateTimeFormatter.ofPattern(DateTimeFormats.STANDARD_DATETIME)
            )

            _manualAlarmState.value = _manualAlarmState.value.copy(
                calculatedAlarmTime = formattedTime
            )
        } else {
            Logger.w(LogTags.ALARM, "⚠️ NO SHIFT selected for alarm calculation")
            _manualAlarmState.value = _manualAlarmState.value.copy(
                calculatedAlarmTime = null
            )
        }
    }

    fun createManualAlarm() {
        viewModelScope.launch {
            val state = _manualAlarmState.value
            val selectedShift = state.selectedShift
            val selectedDate = state.selectedDate

            if (masterPausePrefs.pausedNow()) {
                _manualAlarmState.value = state.copy(
                    error = AppErrorState.validationError(
                        "Hintergrunddienste sind pausiert – bitte zuerst die Master-Pause beenden"
                    )
                )
                return@launch
            }

            // DIE ZWEITE ABSCHALTUNG: "Automatische Alarme" im Wecker-Tab.
            //
            // Sie ist eine ECHTE, sofortige Pause (CLAUDE.md): `syncAlarms()` raeumt in diesem
            // Zustand ALLE Alarme ab, ausdruecklich auch manuelle - das ist so entschieden und
            // testlich festgeschrieben. Genau deshalb darf hier keiner mehr entstehen: der Nutzer
            // bekaeme eine Erfolgsmeldung fuer einen Wecker, den der naechste `syncAlarms()`-Lauf
            // (jeder App-Start, jede 6h-Wartung) ohne jede Rueckmeldung wieder cancelt und loescht.
            // "Ich habe einen Wecker gestellt und er ist stillschweigend verschwunden" ist fuer
            // eine Wecker-App der schlechteste denkbare Ausgang. Bei der Master-Pause daneben ist
            // dieser Widerspruch schon geschlossen; hier fehlte er.
            val frischeKonfiguration = shiftUseCase.getCurrentShiftConfig().getOrNull()
            val autoAlarmEnabled = frischeKonfiguration?.autoAlarmEnabled ?: true
            if (!autoAlarmEnabled) {
                _manualAlarmState.value = state.copy(
                    error = AppErrorState.validationError(
                        "„Automatische Alarme“ ist im Bereich „Wecker“ ausgeschaltet – solange das so " +
                            "ist, werden ALLE Wecker gelöscht, auch manuell gestellte. Bitte " +
                            "zuerst dort einschalten."
                    )
                )
                return@launch
            }

            if (selectedShift == null) {
                _manualAlarmState.value = state.copy(
                    error = AppErrorState.validationError("Bitte wähle eine Schicht aus.")
                )
                return@launch
            }

            // DIE ARMIERTE ZEIT KOMMT AUS DER FRISCH GELESENEN DEFINITION, nicht aus dem
            // Zustandsobjekt. Die Liste haengt zwar seit observeAvailableShifts() am reaktiven
            // Flow, aber genau hier entsteht die Zeit, die spaeter klingelt - und zwischen der
            // letzten Emission und diesem Moment liegen mehrere suspendierende Aufrufe. Ein
            // gescheiterter Konfigurations-Read (`null`) degradiert bewusst NICHT auf "geht nicht",
            // sondern auf das bekannte Objekt: im Zweifel wecken, so wie der autoAlarmEnabled-Check
            // darueber.
            val schicht = if (frischeKonfiguration != null) {
                val gefunden = frischeKonfiguration.definitions
                    // #142/#171: inzwischen zum Krankmeldungs- oder Ignorieren-Typ geworden = nicht mehr verfuegbar.
                    .firstOrNull { it.id == selectedShift.id && it.istWaehlbareSchicht() }
                if (gefunden == null) {
                    // Die Definition ist weg oder ausgeschaltet. Nicht mit dem alten Objekt
                    // weitermachen: der Wecker traege eine shiftId, die es nicht mehr gibt, und
                    // eine Weckzeit, die niemand mehr pflegt.
                    _manualAlarmState.value = state.copy(
                        error = AppErrorState.validationError(
                            "Der Schichttyp „${selectedShift.name}“ steht nicht mehr zur " +
                                "Verfügung – es wurde kein Wecker gestellt."
                        )
                    )
                    return@launch
                }
                if (gefunden.alarmTime != selectedShift.alarmTime) {
                    Logger.w(
                        LogTags.ALARM,
                        "Manueller Wecker: Weckzeit der Definition ${gefunden.id} hat sich seit der " +
                            "Auswahl geaendert (${selectedShift.alarmTime} -> ${gefunden.alarmTime}) - " +
                            "es gilt die frisch gelesene"
                    )
                }
                gefunden
            } else {
                Logger.w(
                    LogTags.ALARM,
                    "Manueller Wecker: Schicht-Konfiguration nicht lesbar - es gilt die zuletzt " +
                        "angezeigte Definition ${selectedShift.id}"
                )
                selectedShift
            }

            _manualAlarmState.value = state.copy(isCreating = true, error = null)

            try {
                // Nutzer-konfigurierte Weckzeit, ohne Versatz
                val alarmDateTime = selectedDate.atTime(schicht.alarmTime)
                val alarmTimeMillis = alarmDateTime
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()

                // Prüfe ob in der Zukunft
                if (alarmTimeMillis <= System.currentTimeMillis()) {
                    _manualAlarmState.value = state.copy(
                        isCreating = false,
                        error = AppErrorState.validationError("Alarm-Zeit muss in der Zukunft liegen")
                    )
                    return@launch
                }

                // Master-Pause erneut pruefen: die suspend-Kette bis hierhin (delete/save/schedule
                // folgen noch) kann Master-Pause ueberholen, die zwischenzeitlich (z.B. auf einem
                // anderen Tab) aktiviert wurde. Anders als AlarmUseCase.syncAlarms() hat dieser
                // manuelle Erstellungspfad keinen zentralen Backstop - der einmalige Check ganz
                // oben deckt nur den Start der Coroutine ab, nicht den tatsaechlichen Persistenz-
                // /Scheduling-Moment.
                if (masterPausePrefs.pausedNow()) {
                    _manualAlarmState.value = _manualAlarmState.value.copy(
                        isCreating = false,
                        error = AppErrorState.validationError(
                            "Hintergrunddienste sind pausiert – bitte zuerst die Master-Pause beenden"
                        )
                    )
                    return@launch
                }

                // Lösche vorherigen manuellen Alarm (nur einer zur Zeit)
                state.activeManualAlarm?.let { existingAlarm ->
                    alarmUseCase.deleteAlarm(existingAlarm.id)
                }

                // Erstelle AlarmInfo
                val manualAlarmId =
                    ManualAlarmConstants.createManualAlarmId(selectedDate, schicht.id)
                val manualShiftId =
                    ManualAlarmConstants.createManualShiftId(schicht.id, selectedDate)

                // SKIP-KOLLISION AUFLOESEN, BEVOR gespeichert wird.
                //
                // Die ID eines manuellen Weckers ist ein reiner Hash aus Datum und Schicht. Wer
                // denselben Wecker nach dem Ueberspringen noch einmal anlegt - und genau dazu hat
                // die App beim blockierten "Aufheben" auch geraten - trifft damit exakt die ID im
                // Skip-Merker. Der Backstop in scheduleSystemAlarm() weist ihn dann ab, waehrend
                // Eintrag und Karte ihn als gestellt zeigen: stummer Wecker MIT Anzeige. Der
                // Merker laeuft zeitbasiert erst NACH der Weckzeit ab, ein Nachholer existiert
                // nicht (syncAlarms schont manuelle Alarme nur, es armiert sie nicht neu).
                //
                // Wer denselben Wecker neu anlegt, will ihn - also ist das Aufheben des
                // Ueberspringens die richtige Antwort, keine Fehlermeldung. Der Schnappschuss darf
                // dabei mitfallen: er beschreibt genau den Wecker, der hier gerade neu entsteht.
                //
                // Ein nicht lesbarer Skip-Zustand blockiert das Anlegen NICHT (im Zweifel wecken) -
                // dagegen steht die Ruecknahme weiter unten, falls der Backstop doch greift.
                val kollidierenderSkip = alarmSkipUseCase.getSkipStatus().getOrNull()
                    ?.takeIf { it.isNextAlarmSkipped && it.skippedAlarmId == manualAlarmId }
                if (kollidierenderSkip != null) {
                    val aufgehoben = alarmSkipUseCase.cancelSkip()
                    if (aufgehoben.isFailure) {
                        // Nicht weitermachen: der Merker steht noch, der Wecker wuerde gespeichert
                        // und angezeigt, aber nie armiert.
                        Logger.e(
                            LogTags.ALARM_SKIP,
                            "❌ Kollidierendes Ueberspringen fuer Alarm $manualAlarmId liess sich " +
                                "nicht aufheben - manueller Wecker wird NICHT angelegt",
                            aufgehoben.exceptionOrNull()
                        )
                        _manualAlarmState.value = _manualAlarmState.value.copy(
                            isCreating = false,
                            error = AppErrorState.validationError(
                                "Für diesen Wecker gilt gerade „Nicht wecken“, und das ließ " +
                                    "sich nicht zurücknehmen. Er wurde deshalb NICHT gestellt – " +
                                    "bitte gleich noch einmal versuchen."
                            )
                        )
                        return@launch
                    }
                    Logger.business(
                        LogTags.ALARM_SKIP,
                        "↩️ Ueberspringen fuer Alarm $manualAlarmId aufgehoben - derselbe Wecker " +
                            "wird gerade neu angelegt"
                    )
                }

                val alarmInfo = AlarmInfo(
                    id = manualAlarmId,
                    shiftId = manualShiftId,
                    shiftName = "${schicht.name}$MANUELLER_ALARM_SUFFIX",
                    triggerTime = alarmTimeMillis,
                    formattedTime = alarmDateTime.format(
                        DateTimeFormatter.ofPattern(DateTimeFormats.STANDARD_DATETIME)
                    )
                )

                // Speichere Alarm
                alarmUseCase.saveAlarm(alarmInfo)
                    .onSuccess {
                        // Schedule System Alarm
                        alarmUseCase.scheduleSystemAlarm(alarmInfo)
                            .onSuccess {
                                // DAUERHAFTIGKEIT NACHFRAGEN - dasselbe Muster wie
                                // `loescheDauerhaftMitNachfassen()` (DauerhaftesLoeschen.kt).
                                //
                                // `saveAlarm()` meldet auch dann Erfolg, wenn nur der
                                // Arbeitsspeicher beschrieben wurde - und zwar aus ZWEI Gruenden:
                                // bei gesperrter Persistenz (gescheiterter Init-Load, oder ein
                                // Read vor der ersten Entsperrung, der still "leer" lieferte)
                                // kehrt `persistToDataStore()` ohne zu schreiben und ohne zu
                                // werfen zurueck, und wirft der Schreibweg selbst (voller
                                // Speicher, IOException, beschaedigte Datei), faengt es das
                                // ebenfalls.
                                //
                                // DESHALB WERDEN HIER ZWEI SIGNALE GEFRAGT, und die Veroderung
                                // steht bewusst AN DIESER STELLE statt im Repository: sie ist die
                                // Frage DIESER Anzeige ("ueberlebt der Wecker einen Neustart?"),
                                // nicht die Frage der uebrigen Aufrufer. `isPersistenceBlocked()`
                                // bedeutet "der Bestand ist unlesbar" und entscheidet anderswo
                                // darueber, ob geraeumt werden DARF - waere der Schreibfehler
                                // dort mit hineinverodert, uebersprungen die Master-Pause und
                                // "Automatische Alarme aus" die `cancelSystemAlarm`-Schleife und
                                // liessen armierte, unabbrechbare System-Alarme zurueck.
                                // Der Wecker ist dann zwar armiert und klingelt in
                                // diesem Prozess - aber er steht weder in der Preferences-Datei
                                // noch im Direct-Boot-Spiegel. Nach Prozesstod oder Neustart ist
                                // er spurlos weg, und fuer einen MANUELLEN Wecker endgueltig:
                                // kein Kalender-Sync kann ihn rekonstruieren.
                                //
                                // Bewusst KEINE Ruecknahme: der Wecker funktioniert hier und
                                // jetzt, ihn zu loeschen waere schlechter als ihn zu behalten.
                                // Aber er darf sich nicht als normal angelegt ausgeben.
                                // KEIN runCatching: das faengt Throwable und damit auch die
                                // CancellationException, die `isPersistenceBlocked()` bewusst
                                // weiterwirft (sie sagt nichts ueber den Bestand aus, nur ueber
                                // die abgeraeumte Coroutine).
                                // Beide Antworten festhalten, nicht nur ihre Veroderung: nur so
                                // kann das WARN unten sagen, WELCHE der zwei Lagen vorlag.
                                var bestandUnlesbar = false
                                var schreibfehler = false
                                val nurImArbeitsspeicher = try {
                                    bestandUnlesbar = alarmRepository.isPersistenceBlocked()
                                    schreibfehler =
                                        alarmRepository.istLetzterSchreibvorgangGescheitert()
                                    bestandUnlesbar || schreibfehler
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logger.w(
                                        LogTags.ALARM,
                                        "Dauerhaftigkeit des manuellen Weckers nicht pruefbar",
                                        e
                                    )
                                    false // im Zweifel nicht beunruhigen - der Wecker steht
                                }
                                _manualAlarmState.value = _manualAlarmState.value.copy(
                                    isCreating = false,
                                    error = if (nurImArbeitsspeicher) {
                                        AppErrorState.validationError(
                                            "Der Wecker ist gestellt und klingelt – aber er ließ " +
                                                "sich nicht dauerhaft speichern. Startet das " +
                                                "Handy neu oder beendet das System die App, ist " +
                                                "er weg. Bitte prüfen, ob noch Speicherplatz " +
                                                "frei ist, dann die App einmal vollständig " +
                                                "schließen, neu öffnen und den Wecker erneut " +
                                                "stellen."
                                        )
                                    } else {
                                        null
                                    }
                                )
                                if (nurImArbeitsspeicher) {
                                    Logger.w(
                                        LogTags.ALARM,
                                        // Beide Lagen benennen, statt eine zu behaupten: das Log
                                        // ist die einzige Spur, an der sich hinterher
                                        // unterscheiden laesst, ob der Bestand unlesbar war oder
                                        // der Speicher voll.
                                        "⚠️ Manueller Wecker ${alarmInfo.id} liegt NUR im " +
                                            "Arbeitsspeicher (kein Direct-Boot-Spiegel) - " +
                                            "Bestand unlesbar: $bestandUnlesbar, letzter " +
                                            "Schreibvorgang gescheitert: $schreibfehler"
                                    )
                                }
                                Logger.business(
                                    LogTags.ALARM,
                                    "✅ Manual alarm created: ${schicht.name} for $selectedDate"
                                )
                                // Dimmer und DND nachziehen: die neue Weckzeit kann ein laufendes
                                // Nacht-Fenster frueher beenden. Eine ausdrueckliche Handlung des
                                // Nutzers - anders als ein blosser Blick in die App darf sie den
                                // Zustand sofort anwenden (vgl. planeNachVordergrundSync).
                                zeitkettenArmierer.armiere("MANUELLER WECKER")
                            }
                            .onFailure { error ->
                                // ZURUECKROLLEN, nicht liegenlassen - dieselbe Begruendung wie in
                                // restoreSkippedManualAlarm(): ein Eintrag im Bestand (und im
                                // Direct-Boot-Spiegel), den kein System-Alarm traegt, ist ein
                                // stummer Wecker MIT Anzeige. Ein manueller Wecker wird genau
                                // einmal armiert, syncAlarms() schont ihn nur - es kaeme also
                                // kein Nachholer, waehrend die Karte "Manueller Alarm aktiv" mit
                                // Uhrzeit zeigt.
                                // Reihenfolge wie ueberall: erst cancelSystemAlarm(), dann
                                // deleteAlarm().
                                nimmAlarmZurueckUeberUseCase(alarmInfo.id, LogTags.ALARM)

                                _manualAlarmState.value = _manualAlarmState.value.copy(
                                    isCreating = false,
                                    error = AppErrorState.networkError(
                                        "Der Wecker ließ sich nicht stellen und wurde deshalb " +
                                            "NICHT in die Liste aufgenommen – so kündigt keine " +
                                            "Anzeige einen Wecker an, der stumm bliebe. Bitte " +
                                            "erneut versuchen. (${error.message ?: "unbekannter Fehler"})"
                                    )
                                )
                                Logger.e(LogTags.ALARM, "❌ Failed to schedule manual alarm", error)
                            }
                    }
                    .onFailure { error ->
                        _manualAlarmState.value = _manualAlarmState.value.copy(
                            isCreating = false,
                            error = AppErrorState.validationError(
                                error.message ?: "Fehler beim Speichern des Alarms"
                            )
                        )
                        Logger.e(LogTags.ALARM, "❌ Failed to save manual alarm", error)
                    }

            } catch (e: Exception) {
                _manualAlarmState.value = _manualAlarmState.value.copy(
                    isCreating = false,
                    error = AppErrorState.validationError(
                        e.message ?: "Unbekannter Fehler beim Erstellen des Alarms"
                    )
                )
                Logger.e(LogTags.ALARM, "❌ Exception creating manual alarm", e)
            }
        }
    }

    fun deleteManualAlarm() {
        viewModelScope.launch {
            val activeAlarm = _manualAlarmState.value.activeManualAlarm
            if (activeAlarm == null) {
                Logger.w(LogTags.ALARM, "No active manual alarm to delete")
                return@launch
            }

            _manualAlarmState.value = _manualAlarmState.value.copy(isDeleting = true, error = null)

            try {
                alarmUseCase.deleteAlarm(activeAlarm.id)
                    .onSuccess {
                        _manualAlarmState.value = _manualAlarmState.value.copy(isDeleting = false)
                        Logger.business(
                            LogTags.ALARM,
                            "✅ Manual alarm deleted: ${activeAlarm.shiftName}"
                        )
                        // Gegenstueck zu createManualAlarm: das Fenster endet nicht mehr an
                        // dieser Weckzeit, sondern an der naechsten oder der Uhrzeit-Grenze.
                        zeitkettenArmierer.armiere("MANUELLER WECKER")
                    }
                    .onFailure { error ->
                        _manualAlarmState.value = _manualAlarmState.value.copy(
                            isDeleting = false,
                            error = AppErrorState.validationError(
                                error.message ?: "Fehler beim Löschen des Alarms"
                            )
                        )
                        Logger.e(LogTags.ALARM, "❌ Failed to delete manual alarm", error)
                    }
            } catch (e: Exception) {
                _manualAlarmState.value = _manualAlarmState.value.copy(
                    isDeleting = false,
                    error = AppErrorState.validationError(
                        e.message ?: "Unbekannter Fehler beim Löschen des Alarms"
                    )
                )
                Logger.e(LogTags.ALARM, "❌ Exception deleting manual alarm", e)
            }
        }
    }

    fun clearManualAlarmError() {
        _manualAlarmState.value = _manualAlarmState.value.copy(error = null)
    }
}

/**
 * Was die App ueber den naechsten Wecker sagen darf - siehe [berechneWeckerAnzeige]. Seit #139
 * nur noch der naechste KLINGELNDE Wecker; die Felder fuer den naechsten EINTRAG samt
 * Stumm-Kennzeichen und Zaehler sind mit der Karte "Alarm-Status" entfallen.
 */
internal data class WeckerAnzeige(
    val naechsterKlingelnder: String?,
    /** Weckzeitpunkt von [naechsterKlingelnder] - das Ziel von „Nicht wecken“. */
    val naechsterKlingelnderZeitpunkt: Long? = null
)

/**
 * Leitet aus dem Alarm-Bestand ab, was die Karte behaupten darf — bewusst als Top-Level-Funktion,
 * damit sie ohne ViewModel pruefbar ist.
 *
 * WELCHE ANZEIGE WAR FALSCH: "Nächster Alarm: 05:30" stand fuer den fruehesten Eintrag in der
 * Zukunft, egal ob er klingelt. Eine STILLE Schicht (Rufbereitschaft; `AlarmInfo.isSilent`) ist
 * aber genau der Fall, in dem die App zur angezeigten Zeit per Konstruktion stumm bleibt: der
 * `AlarmReceiver` stoesst bei `isSilent` weder Ton noch Vibration noch Vollbild ueberhaupt an
 * (das Licht folgt seit #251 trotzdem, ein Wecker ist es nicht). Wer die Zeile las und darauf vertraute, verschlief - ohne Icon, ohne Text,
 * ohne abweichende Faerbung. Dasselbe galt fuer "N aktive Alarme": bei genau einer stillen Schicht
 * stand dort in Gruen "1 aktive Alarme", obwohl kein einziger klingelt. Das Projekt hat denselben
 * Fehlertyp fuer `isEnabled` bereits behandelt (ShiftConfigScreen: "EINE ANGEZEIGTE WECKZEIT, DIE
 * NIE GESTELLT WIRD, IST DIE GEFAEHRLICHSTE ANZEIGE, DIE EINE WECKER-APP HABEN KANN") - nur eben
 * nicht in der Karte, die den naechsten Wecker behauptet.
 *
 * WARUM KENNZEICHNEN UND NICHT FILTERN: der stille Eintrag ist der Zeitanker fuer Dimmer und DND,
 * der Nutzer muss ihn weiterhin sehen. Seit #139 tun das die Karte "Nächster Wecker" (sie zaehlt
 * stille Eintraege, wenn kein klingelnder ansteht) und die Tagesliste ("Still"); diese Funktion
 * nennt nur noch den naechsten ECHTEN Wecker.
 *
 * [WeckerAnzeige.naechsterKlingelnder] ist zugleich das ZIEL von „Nicht wecken“ und wird deshalb NICHT hier
 * nachgebaut, sondern ueber `AlarmSkipUseCase.naechsterKlingelnderWecker` gerechnet - dieselbe
 * Funktion, mit der `skipNextAlarm()` waehlt. Bis 1.47.1 nahm das Ueberspringen den naechsten
 * EINTRAG, auch einen stillen: die Karte nannte den 05:30-Wecker, der Knopf haette den stillen
 * 05:00-Eintrag geloescht (Hergang an der Funktion).
 *
 * @param jetzt Vergleichszeitpunkt (Epoch-Millis) - als Parameter, damit der Test ihn setzen kann.
 */
internal fun berechneWeckerAnzeige(
    alarms: List<AlarmInfo>,
    skippedAlarmId: Int?,
    jetzt: Long
): WeckerAnzeige {
    val anstehend = anstehendeOhneUebersprungenen(alarms, skippedAlarmId, jetzt)
    val klingelnder = AlarmSkipUseCase.naechsterKlingelnderWecker(anstehend, jetzt)
    return WeckerAnzeige(
        naechsterKlingelnder = klingelnder?.formattedTime,
        naechsterKlingelnderZeitpunkt = klingelnder?.triggerTime
    )
}

/** Die Grundmenge von [berechneWeckerAnzeige]: anstehend, ohne den uebersprungenen Eintrag. */
private fun anstehendeOhneUebersprungenen(alarms: List<AlarmInfo>, skippedAlarmId: Int?, jetzt: Long) =
    alarms.filter { it.triggerTime > jetzt && it.id != skippedAlarmId }

/**
 * Weckzeitpunkt des naechsten klingelnden Weckers zur Uhr [jetzt] - DIESELBE Grundmenge und
 * DIESELBE Auswahl wie [berechneWeckerAnzeige] (und damit wie das Ziel von `skipNextAlarm`).
 *
 * Fuer Anzeigen, die einen gespeicherten [AlarmUiState.nextRingingAlarmTriggerTime] als verstrichen
 * erkennen: der Wert wird nur bei einer Emission von Bestand oder Skip-Zustand neu berechnet,
 * einen Zeit-Ticker gibt es nicht. Ein geklingelter Wecker steht bis zum naechsten Sync im
 * Bestand - ohne Nachwahl nannte die Uebersicht um 07:00 noch "Heute 05:30".
 */
internal fun naechsterKlingelnderZeitpunkt(alarms: List<AlarmInfo>, skippedAlarmId: Int?, jetzt: Long): Long? =
    AlarmSkipUseCase.naechsterKlingelnderWecker(anstehendeOhneUebersprungenen(alarms, skippedAlarmId, jetzt), jetzt)
        ?.triggerTime

/**
 * Hinweis, wenn „Nicht wecken“ abgelehnt wurde, weil der in der Zeile genannte Wecker schon vorbei
 * ist (siehe `AlarmViewModel.skipNextAlarm`). Er sagt zuerst, dass NICHTS abgeschaltet wurde -
 * der Nutzer muss nicht raten, ob sein Wecker morgen klingelt.
 *
 * @param weitererWecker steht nach dem Erneuern noch ein klingelnder Wecker an?
 */
internal fun ueberspringenZielVerstrichenHinweis(weitererWecker: Boolean): String =
    "Der angezeigte Wecker ist schon vorbei – abgeschaltet wurde nichts. " +
        if (weitererWecker) {
            "Die Liste zeigt jetzt den nächsten Wecker; tippe dort noch einmal auf „Nicht wecken“, " +
                "wenn er nicht wecken soll."
        } else {
            "Es steht kein weiterer klingelnder Wecker an."
        }

/**
 * Die kompensierende Ruecknahme eines Alarms, der gespeichert, aber nicht armiert werden konnte —
 * bewusst als Top-Level-Funktion, damit sie ohne ViewModel pruefbar ist.
 *
 * WELCHER ABLAUF GING KAPUTT: Die Ruecknahme stand als blankes `runCatching { ... }` direkt im
 * `viewModelScope`. `SafeExecutor.safeExecute` wirft `CancellationException` ausdruecklich WEITER
 * (statt sie in ein `Result.failure` zu verwandeln), und `runCatching` faengt `Throwable` — also
 * auch genau diese. Verlaesst der Nutzer die App in dem Moment, in dem das Stellen scheitert
 * (Activity wird abgeraeumt, `viewModelScope` gecancelt), warf `cancelSystemAlarm()` am ersten
 * Suspensionspunkt, `runCatching` schluckte es, und dieselbe Zeile darunter schluckte auch das
 * `deleteAlarm()`. Zurueck blieb der Alarm im Repository UND im Direct-Boot-Spiegel, ohne dass je
 * ein System-Alarm dazu existierte: ein manueller Wecker wird genau einmal armiert (`syncAlarms()`
 * SCHONT ihn per `keepManualAlarms` nur, es armiert ihn nicht nach), ein Nachholer kommt also
 * nicht. Die Karte haette "Manueller Alarm aktiv" mit Uhrzeit gezeigt, waehrend der Fehlertext
 * zusichert, der Wecker sei NICHT aufgenommen worden — der stumme Wecker MIT Anzeige, gegen den
 * diese Ruecknahme ueberhaupt existiert.
 *
 * Deshalb `withContext(NonCancellable)`: eine Ruecknahme STELLT einen Zustand HER, genau wie
 * `MasterPauseUseCase.pause()` oder das Aufraeumen der Dimm-Vorschau. Die Reihenfolge bleibt die
 * projektweite: erst `cancelSystemAlarm()`, dann `deleteAlarm()`.
 */
internal suspend fun nimmAlarmZurueck(
    alarmId: Int,
    logTag: String,
    cancelSystemAlarm: suspend (Int) -> Result<Unit>,
    deleteAlarm: suspend (Int) -> Result<Unit>
) {
    withContext(NonCancellable) {
        // Beide Aufrufe liefern ein Result - ein darin gemeldeter Fehlschlag ist kein Wurf und
        // lief frueher an `runCatching` vorbei, ohne je im Log zu landen. Das runCatching bleibt
        // fuer den unerwarteten Wurf; ein gemeldeter Fehlschlag haelt das Loeschen nicht auf.
        (runCatching { cancelSystemAlarm(alarmId) }.getOrElse { Result.failure(it) })
            .onFailure { Logger.e(logTag, "Ruecknahme: cancelSystemAlarm fehlgeschlagen", it) }
        (runCatching { deleteAlarm(alarmId) }.getOrElse { Result.failure(it) })
            .onFailure { Logger.e(logTag, "Ruecknahme: deleteAlarm fehlgeschlagen", it) }
    }
}
