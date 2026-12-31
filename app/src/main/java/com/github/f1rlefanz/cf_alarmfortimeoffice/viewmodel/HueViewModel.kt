package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerVerwaltung
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.SHIFT_ID_PRAEFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.VorgangsErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.connection.HueBridgeConnectionManager
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.BridgeConnectionInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.DiscoveryStatus
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueBridge
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.scheduling.HueSmartScheduler
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.TypLichtSchreiben
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueBridgeUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueLightUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightTargets
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.UnresolvedRuleTarget
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueScheduleRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.passtAufSchicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.reinerSchichtname
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.ITageslichtRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtEinstellungen
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for Hue Integration: state for Bridge Setup, Light Control, and Rule Management
 */
@HiltViewModel
class HueViewModel @Inject constructor(
    private val hueBridgeUseCase: IHueBridgeUseCase,
    private val hueLightUseCase: IHueLightUseCase,
    private val hueRuleUseCase: IHueRuleUseCase,
    private val hueBridgeConnectionManager: HueBridgeConnectionManager,
    private val hueSmartScheduler: HueSmartScheduler,
    private val alarmUseCase: IAlarmUseCase,
    /** Nur als SIGNAL fuer [verfolgeTageslichtStand]; aufgeloest wird ueber [IHueRuleUseCase.tageslichtStand]. */
    private val tageslichtRepository: ITageslichtRepository,
    /**
     * Wohin die Lichtregeln EIGENER WECKER geschrieben werden (#297): ueber die Kennung des Weckers, nie ueber
     * den Namen - [IHueRuleUseCase.updateRule] ordnet ueber den Namen zu und schriebe bei einem gleichnamigen Typ
     * dorthin. Hilt liefert immer den echten; der Standard scheitert laut ([EigeneWeckerNichtVerbunden]) und ist
     * nur fuer Tests da, die das Licht eigener Wecker nicht beruehren.
     */
    private val eigeneWecker: EigeneWeckerVerwaltung = EigeneWeckerNichtVerbunden
) : ViewModel() {

    /**
     * Refresh the pre-scheduled Hue jobs (pre-alarm sunrise, auto-off) immediately after a
     * rule change. The scheduler otherwise only recalculates when the real ALARMS change, so
     * a rule edit alone wouldn't be picked up until the next alarm sync / daily planning.
     */
    private fun recalculateHueSchedule() {
        try {
            hueSmartScheduler.recalculateSchedule()
        } catch (e: Exception) {
            Logger.w(LogTags.HUE_VIEWMODEL, "Failed to trigger Hue rescheduling after rule change", e)
        }
    }
    
    private val _uiState = MutableStateFlow(HueUiState())
    val uiState: StateFlow<HueUiState> = _uiState.asStateFlow()
    
    private val _discoveryStatus = MutableStateFlow<DiscoveryStatus?>(null)
    val discoveryStatus: StateFlow<DiscoveryStatus?> = _discoveryStatus.asStateFlow()

    /**
     * One-shot user-facing messages (e.g. "Verbindung OK", "Test gesendet – ...") meant to be
     * shown as a Toast. Separate from [uiState].error, which is a persistent, dismissible
     * state used for actual error conditions rendered inline via [ErrorMessage]-style cards.
     * A SharedFlow with a small replay-free buffer means a message emitted just before the UI
     * subscribes (e.g. during a quick recomposition) is not silently lost, while still being
     * consumed exactly once by whichever screen collects it via LaunchedEffect.
     */
    private val _userMessages = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val userMessages: SharedFlow<String> = _userMessages.asSharedFlow()

    // --- Tageslicht (#140) - VOR dem init{}-Block (CLAUDE.md: sonst NPE beim ersten Start) -----

    private val _tageslichtStand = MutableStateFlow<TageslichtStand?>(null)

    /**
     * Ort und Zone fuer die Urteilszeile im Regel-Editor. `null` = noch nicht geladen (die Zeile
     * schweigt dann). Neu geladen bei jedem Fortsetzen des Editors und bei jeder Aenderung der
     * Ort-Einstellungen ([verfolgeTageslichtStand]) - auch wenn eine Standortabfrage erst schreibt,
     * nachdem der Nutzer den Ort-Bildschirm schon verlassen hat.
     */
    val tageslichtStand: StateFlow<TageslichtStand?> = _tageslichtStand.asStateFlow()

    /**
     * Der Wecker-Bestand fuer [naechsteWeckzeitFuer]. Gelesen nur, solange ein Editor ihn abonniert
     * (`WhileSubscribed`) - der Hue-Tab allein liest ihn nie.
     */
    val weckerFuerTageslicht: StateFlow<List<AlarmInfo>> = alarmUseCase.activeAlarms
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun emitUserMessage(message: String) {
        _userMessages.tryEmit(message)
    }

    /**
     * Eine Meldung, kein Fehlerzustand: die bisherige Liste bleibt ja gueltig.
     *
     * Kurz gehalten, weil ein Toast nach zwei Zeilen abschneidet - die erste Fassung endete am
     * Geraet sichtbar mit "aktualisiert werd..." und verlor damit genau die Aussage.
     */
    private val aktualisierenFehlgeschlagen =
        "Bridge nicht erreichbar – Lichter und Szenen nicht aktualisiert."

    init {
        // Start observing discovery status
        viewModelScope.launch {
            hueBridgeUseCase.getDiscoveryStatus().collect { status ->
                _discoveryStatus.value = status
                Logger.d(LogTags.HUE_VIEWMODEL, "Discovery status updated: ${status.stage}")
            }
        }

        // UX FIX (E): reactively surface bridge connection health (DISCONNECTED/ERROR) in the
        // UI instead of only reflecting it at screen-composition time. Der ConnectionManager wird
        // jetzt via Hilt injiziert (HueModule brueckt den getInstance()-Singleton) — dieselbe
        // Instanz, aber ueber den Object-Graph statt daran vorbei.
        // Der Health-Strom ist die EINZIGE reaktive Quelle: bridgeConnectionInfo wird sonst nur
        // bei Lade-/Setup-/Validate-Ereignissen gesetzt. Faellt die Bridge weg, waehrend der
        // Screen offen ist (WLAN verlassen), aendert sich ohne das hier nichts an der Anzeige.
        // Frueher haing daran ein separates Warn-Banner - das doppelte die Statuskarte Wort fuer
        // Wort. Jetzt zieht der Health-Strom die Karte selbst nach; genau ein Ort sagt es.
        viewModelScope.launch {
            hueBridgeConnectionManager.connectionStatus.collect { state ->
                val health = state.toConnectionHealth()
                _uiState.update { current ->
                    // CONNECTING (-> UNKNOWN) laesst den Zustand bewusst stehen: mitten im
                    // Verbinden auf "nicht verbunden" zu springen waere ein Flackern, keine Info.
                    // Und ohne gekoppelte Bridge (bridgeIp == null) gibt es nichts nachzuziehen -
                    // das ist der Onboarding-Fall, nicht "Verbindung verloren".
                    val info = current.bridgeConnectionInfo
                    if (health == HueConnectionHealth.UNKNOWN || info?.bridgeIp == null) {
                        current
                    } else {
                        current.copy(
                            bridgeConnectionInfo = info.copy(
                                isConnected = health == HueConnectionHealth.CONNECTED
                            )
                        )
                    }
                }
                Logger.d(LogTags.HUE_VIEWMODEL, "Connection health updated: $health")
            }
        }

        // Load initial state - but only if not connecting
        loadInitialState()
    }
    
    private fun loadInitialState() {
        viewModelScope.launch {
            try {
                // Try to get saved bridge connection info
                val result = hueBridgeUseCase.getBridgeConnectionInfo()
                if (result.isSuccess) {
                    val connectionInfo = result.getOrNull()
                    _uiState.update { it.copy(bridgeConnectionInfo = connectionInfo) }
                    Logger.d(LogTags.HUE_VIEWMODEL, "Initial bridge connection loaded: connected=${connectionInfo?.isConnected}")
                    
                    // Only refresh lights and rules if we have a valid connection
                    if (connectionInfo?.isConnected == true) {
                        refreshLightTargets()
                        refreshRules()
                    }
                }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_VIEWMODEL, "Failed to load initial state", e)
            }
        }
    }
    
    fun discoverBridges() {
        _uiState.update { it.copy(isLoading = true, error = null) }
        
        viewModelScope.launch {
            try {
                val result = hueBridgeUseCase.discoverBridges()
                
                if (result.isSuccess) {
                    val bridges = result.getOrNull() ?: emptyList()
                    _uiState.update { 
                        it.copy(
                            isLoading = false,
                            discoveredBridges = bridges,
                            error = if (bridges.isEmpty()) "Keine Bridge gefunden. Ist dein Handy im selben WLAN wie die Bridge?" else null
                        )
                    }
                    Logger.i(LogTags.HUE_VIEWMODEL, "Bridge discovery completed: ${bridges.size} bridges found")
                } else {
                    val ursache = result.exceptionOrNull()?.message
                    _uiState.update { it.copy(isLoading = false, error = SUCHE_FEHLGESCHLAGEN) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "Bridge discovery failed: $ursache")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, error = SUCHE_FEHLGESCHLAGEN) }
                Logger.e(LogTags.HUE_VIEWMODEL, "Bridge discovery exception", e)
            }
        }
    }
    
    fun setupBridge(bridge: HueBridge) {
        Logger.i(LogTags.HUE_VIEWMODEL, "Setting up bridge: ${bridge.ipAddress}")
        
        _uiState.update { it.copy(isLoading = true, error = null) }
        
        viewModelScope.launch {
            try {
                val result = hueBridgeUseCase.setupBridge(bridge)
                
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            // BUGFIX (F): clear any stale pairing error (e.g. a previous
                            // "Link button not pressed" attempt) now that the connection
                            // actually succeeded - otherwise the success card and the error
                            // banner were shown at the same time.
                            error = null,
                            bridgeConnectionInfo = BridgeConnectionInfo(
                                isConnected = true,
                                bridgeIp = bridge.ipAddress
                            )
                        )
                    }

                    // DON'T call refreshLightTargets immediately - let UI show success first
                    Logger.i(LogTags.HUE_VIEWMODEL, "Bridge setup completed successfully")
                } else {
                    val error = result.exceptionOrNull()?.message ?: EINRICHTUNG_FEHLGESCHLAGEN
                    _uiState.update { it.copy(isLoading = false, error = error) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "Bridge setup failed: $error")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, error = EINRICHTUNG_FEHLGESCHLAGEN) }
                Logger.e(LogTags.HUE_VIEWMODEL, "Bridge setup exception", e)
            }
        }
    }
    
    fun validateBridgeConnection() {
        viewModelScope.launch {
            try {
                val result = hueBridgeUseCase.validateBridgeConnection()
                val isValid = result.getOrNull() ?: false

                _uiState.update { currentState ->
                    currentState.copy(
                        // BUGFIX (F): a successful (re-)validation means the bridge is reachable
                        // again, so any stale error banner (e.g. from a previous failed pairing
                        // attempt or a transient disconnect) no longer applies.
                        error = if (isValid) null else currentState.error,
                        bridgeConnectionInfo = currentState.bridgeConnectionInfo?.copy(isConnected = isValid)
                    )
                }

                Logger.d(LogTags.HUE_VIEWMODEL, "Bridge connection validation result: $isValid")
                emitUserMessage(if (isValid) "Verbindung OK" else "Verbindung nicht erreichbar")

                // If validation successful, refresh lights and rules
                if (isValid) {
                    refreshLightTargets()
                    refreshRules()
                }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_VIEWMODEL, "Bridge validation exception", e)
                emitUserMessage("Verbindung nicht erreichbar")
            }
        }
    }
    
    // REMOVED: refreshBridgeConnectionInfo() - replaced by loadInitialState() and direct setup

    /**
     * UX FEATURE (B): "Verbindung trennen / Bridge vergessen". Clears the persisted bridge
     * connection (and TLS trust pin) and resets [HueUiState.bridgeConnectionInfo] to
     * disconnected, sending the UI back to the discovery/onboarding flow (HueTabContent
     * renders the discovery cards whenever bridgeConnectionInfo?.isConnected != true).
     * Schedule rules are intentionally kept so re-pairing doesn't require recreating them.
     */
    fun forgetBridge() {
        Logger.i(LogTags.HUE_VIEWMODEL, "Forgetting bridge connection (user requested)")

        _uiState.update { it.copy(isLoading = true, error = null) }

        viewModelScope.launch {
            try {
                val result = hueBridgeUseCase.forgetBridge()

                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            bridgeConnectionInfo = BridgeConnectionInfo(isConnected = false),
                            discoveredBridges = emptyList(),
                            lightTargets = LightTargets(),
                            // Ohne Bridge gibt es keine Aussage darueber, welche Ziele es gibt -
                            // eine stehengebliebene "unbekannt"-Markierung waere jetzt geraten.
                            unresolvedTargets = emptyList()
                        )
                    }
                    Logger.i(LogTags.HUE_VIEWMODEL, "Bridge connection forgotten successfully")
                    emitUserMessage("Bridge-Verbindung getrennt")
                } else {
                    val error = result.exceptionOrNull()?.message ?: "Trennen fehlgeschlagen"
                    _uiState.update { it.copy(isLoading = false, error = error) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "Failed to forget bridge: $error")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, error = "Trennen fehlgeschlagen. Bitte versuche es erneut.") }
                Logger.e(LogTags.HUE_VIEWMODEL, "Forget bridge exception", e)
            }
        }
    }

    /**
     * @param userInitiated true = der Nutzer hat auf ein Aktualisieren-Symbol getippt.
     *
     * Nur dann wird ein Fehlschlag auch GEMELDET. Vorher blieb er ausschliesslich im Log: Der
     * Knopf tat sichtbar nichts, die (noch korrekte) alte Liste blieb stehen, und nichts sagte
     * warum - bei nicht erreichbarer Bridge am Emulator nachgestellt. Ein Bedienelement, das
     * stumm scheitert, ist fuer den Nutzer nicht von einem defekten unterscheidbar.
     *
     * Die automatischen Aufrufe (Start, nach der Kopplung) melden bewusst NICHTS: dort erklaert
     * die Verbindungs-Karte den Zustand ohnehin, und eine Meldung beim Oeffnen waere Laerm.
     *
     * Die LISTE wird bei einem Fehlschlag nicht angetastet - "Bridge nicht erreichbar" ist keine
     * Aussage darueber, welche Lampen es gibt (siehe getAllLightTargets).
     */
    fun refreshLightTargets(userInitiated: Boolean = false) {
        viewModelScope.launch {
            try {
                val result = hueLightUseCase.getAllLightTargets()
                
                if (result.isSuccess) {
                    val lightTargets = result.getOrNull() ?: LightTargets()
                    _uiState.update { it.copy(lightTargets = lightTargets) }
                    Logger.d(LogTags.HUE_VIEWMODEL, "Light targets refreshed: ${lightTargets.lights.size} lights, ${lightTargets.groups.size} groups")
                    reconcileRuleTargets(lightTargets)
                } else {
                    Logger.w(LogTags.HUE_VIEWMODEL, "Failed to refresh light targets", result.exceptionOrNull())
                    if (userInitiated) emitUserMessage(aktualisierenFehlgeschlagen)
                }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_VIEWMODEL, "Light targets refresh exception", e)
                if (userInitiated) emitUserMessage(aktualisierenFehlgeschlagen)
            }
        }
    }
    
    /**
     * DER EINE Aufhaengepunkt des Ziel-Abgleichs: eine erfolgreiche Antwort der Bridge.
     *
     * Damit laeuft er genau dann, wenn er etwas aussagen kann - beim Oeffnen des Hue-Bereichs,
     * nach einer bestaetigten Verbindung, nach "Lichter aktualisieren". Bewusst NICHT im
     * Weckpfad: der Hue-Zweig im `AlarmReceiver` ist durch `HUE_EXECUTION_BUDGET_MS` gedeckelt, weil dahinter
     * `pendingResult.finish()` kommt.
     *
     * ist ein Regel-Editor offen, wird NICHT abgeglichen. Das Formular haelt einen Schnappschuss
     * der Regel; wuerde der Bestand darunter umgeschrieben, machte der naechste "Speichern" die
     * Zuordnung kommentarlos wieder rueckgaengig. Der Abgleich holt das nach, sobald der Editor
     * zu ist - die Markierung im Formular stammt aus dem Lauf davor.
     *
     * Ein Fehlschlag bleibt folgenlos: [uiState].unresolvedTargets wird dann NICHT angefasst,
     * damit eine misslungene Abfrage keine Regel als "unbekannt" erscheinen laesst.
     */
    private suspend fun reconcileRuleTargets(lightTargets: LightTargets) {
        if (_uiState.value.editingRule != null) {
            Logger.d(LogTags.HUE_VIEWMODEL, "Ziel-Abgleich uebersprungen: Regel-Editor offen")
            return
        }

        try {
            val result = hueRuleUseCase.reconcileTargets(lightTargets).getOrElse { error ->
                Logger.w(LogTags.HUE_VIEWMODEL, "Ziel-Abgleich fehlgeschlagen", error)
                return
            }

            _uiState.update { it.copy(unresolvedTargets = result.unresolved) }

            if (result.remapped > 0) {
                // Die Regeln im Zustand tragen noch die alten IDs - und die vorgeplanten
                // Hue-Jobs (Sonnenaufgang, Auto-Aus) ebenfalls.
                refreshRules()
                recalculateHueSchedule()
            }
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_VIEWMODEL, "Ziel-Abgleich mit Ausnahme abgebrochen", e)
        }
    }

    /**
     * "Test"-Knopf in [HueTabContent]/[HueSettingsScreen]: laesst jede bekannte Lampe blinken,
     * damit der Nutzer SIEHT, dass die App die Bridge wirklich erreicht.
     *
     * NUR LAMPEN, NIE GRUPPEN - auch wenn eine Gruppe pro PUT mehrere Lampen erreicht und
     * damit sparsamer waere. Gruppen ueberschneiden sich beliebig, untereinander UND mit den
     * Lampen: real (Bridge des Entwicklers, 15.07.2026) steckt Lampe 4 in "Wohnzimmer", in
     * "Deckenlampe" UND in "Zuhause". Jede Gruppe anzufunken hiesse also drei Alerts auf
     * derselben Lampe - und weil jedes Ziel ein eigener HTTP-PUT ist, kaemen die zeitversetzt
     * an: Aufleuchten, Pause, Blinken. Genau das war der gemeldete Fehler. Ueber die Lampen zu
     * gehen ist die einzige Ebene, auf der "jede Lampe genau einmal" strukturell stimmt, egal
     * wie die Gruppen geschnitten sind.
     */
    fun runLightTest() {
        viewModelScope.launch {
            try {
                // Die Lampenliste notfalls JETZT laden und DARAUF WARTEN.
                //
                // Hier stand mal refreshLightTargets() - das ist fire-and-forget (startet nur
                // eine Coroutine), der uiState direkt danach war deshalb immer noch leer. Genau
                // das war "der erste Klick tut nichts, der zweite blinkt": Direkt nach dem
                // Koppeln ist die Liste leer, der erste Klick stiess den Refresh an, las die
                // noch leere Liste, meldete "Keine Lampen gefunden" und blitzte nichts. Dass
                // der zweite Klick ging, war reiner Zufall des inzwischen fertigen Refreshs.
                val known = uiState.value.lightTargets
                val lights = known.lights.ifEmpty {
                    hueLightUseCase.getAllLightTargets().getOrNull()
                        ?.also { loaded -> _uiState.update { it.copy(lightTargets = loaded) } }
                        ?.lights
                        .orEmpty()
                }

                if (lights.isEmpty()) {
                    emitUserMessage("Keine Lampen gefunden")
                    return@launch
                }

                val results = lights.map { light -> hueLightUseCase.flashLight(light.id) }
                val successCount = results.count { it.isSuccess }

                if (successCount > 0) {
                    Logger.i(LogTags.HUE_VIEWMODEL, "Light test flash sent to $successCount/${lights.size} lights")
                    emitUserMessage("Test gesendet – die Lampen blinken kurz")
                } else {
                    Logger.w(LogTags.HUE_VIEWMODEL, "Light test flash failed for all ${lights.size} lights")
                    emitUserMessage("Lampen nicht erreichbar")
                }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_VIEWMODEL, "Light test exception", e)
                emitUserMessage("Lampen nicht erreichbar")
            }
        }
    }
    
    fun refreshRules() {
        viewModelScope.launch {
            try {
                val result = hueRuleUseCase.getAllRules()
                
                if (result.isSuccess) {
                    val rules = result.getOrNull() ?: emptyList()
                    _uiState.update { it.copy(scheduleRules = rules) }
                    Logger.d(LogTags.HUE_VIEWMODEL, "Schedule rules refreshed: ${rules.size} rules")
                } else {
                    Logger.w(LogTags.HUE_VIEWMODEL, "Failed to refresh rules", result.exceptionOrNull())
                }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_VIEWMODEL, "Rules refresh exception", e)
            }
        }
    }
    
    fun loadRuleForEditing(ruleId: String) {
        Logger.d(LogTags.HUE_VIEWMODEL, "Loading rule for editing: $ruleId")
        
        _uiState.update { it.copy(isLoading = true, error = null) }
        
        viewModelScope.launch {
            try {
                val result = hueRuleUseCase.getRule(ruleId)
                
                if (result.isSuccess) {
                    val rule = result.getOrNull()
                    _uiState.update { 
                        it.copy(
                            isLoading = false,
                            editingRule = rule
                        )
                    }
                    Logger.d(LogTags.HUE_VIEWMODEL, "Rule loaded for editing: ${rule?.name}")
                } else {
                    val error = result.exceptionOrNull()?.message ?: REGEL_LADEN_FEHLGESCHLAGEN
                    _uiState.update { it.copy(isLoading = false, error = error) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "Failed to load rule for editing: $error")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, error = REGEL_LADEN_FEHLGESCHLAGEN) }
                Logger.e(LogTags.HUE_VIEWMODEL, "Load rule for editing exception", e)
            }
        }
    }
    
    fun clearEditingRule() {
        _uiState.update { it.copy(editingRule = null) }
    }

    /**
     * Haelt [tageslichtStand] aktuell, solange der Aufrufer (der Editor, zwischen Resume und
     * Pause) laeuft: die erste Emission der Ort-Einstellungen laedt, jede Aenderung laedt neu.
     * `distinctUntilChanged` ist tragend - die Einstellungen haengen am ganzen `settings`-Store.
     * Ein Lesefehler des Signals wird zu einem letzten Laden, nie zu "nichts geladen".
     */
    suspend fun verfolgeTageslichtStand() {
        tageslichtRepository.einstellungen
            .distinctUntilChanged()
            .catch { e ->
                Logger.w(LogTags.HUE_VIEWMODEL, "Ort-Einstellungen nicht beobachtbar - Editor laedt einmalig", e)
                emit(TageslichtEinstellungen.LEER)
            }
            .collect { ladeTageslichtStand() }
    }

    /**
     * Laedt [tageslichtStand] neu. Wirft nie: ein Fehlschlag wird zu "kein Ort" - dieselbe
     * Richtung wie zur Laufzeit (`TageslichtQuelle.stand()`), dort laeuft die Regel dann immer,
     * und genau das sagt der Editor dann auch. Keine Koordinaten im Log.
     */
    private suspend fun ladeTageslichtStand() {
        _tageslichtStand.value = try {
            hueRuleUseCase.tageslichtStand()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.HUE_VIEWMODEL, "Tageslicht-Stand nicht lesbar - Editor zeigt 'kein Ort'", e)
            TageslichtStand.ohneOrt()
        }
    }

    /**
     * Weckzeit (Epoch-ms) des naechsten Weckers, bei dem eine Regel mit [shiftPattern] liefe;
     * `null` = keiner. Liest den zuletzt beobachteten [weckerFuerTageslicht] - wer das Ergebnis
     * anzeigt, abonniert ihn.
     */
    fun naechsteWeckzeitFuer(shiftPattern: String): Long? =
        naechsteWeckzeitFuer(weckerFuerTageslicht.value, shiftPattern, System.currentTimeMillis())

    /** Wie [naechsteWeckzeitFuer], fuer einen EIGENEN WECKER: gesucht wird ueber seine Kennung (#297), nie ueber den Namen. */
    fun naechsteWeckzeitFuerEigenen(weckerId: String): Long? =
        naechsteWeckzeitFuerEigenen(weckerFuerTageslicht.value, weckerId, System.currentTimeMillis())
    
    fun updateRule(rule: HueSchedule) = regelAktion(
        eintrittsLog = "Updating rule: ${rule.id}",
        erfolgsLog = "Rule updated successfully: ${rule.id}",
        standardFehler = "Die Regel konnte nicht geändert werden.",
        fehlerLog = "Rule update failed",
        ausnahmeLog = "Rule update exception"
    ) { hueRuleUseCase.updateRule(rule) }

    fun deleteRule(ruleId: String) = regelAktion(
        eintrittsLog = "Deleting rule: $ruleId",
        erfolgsLog = "Rule deleted successfully: $ruleId",
        standardFehler = "Die Regel konnte nicht gelöscht werden.",
        fehlerLog = "Rule deletion failed",
        ausnahmeLog = "Rule deletion exception"
    ) { hueRuleUseCase.deleteRule(ruleId) }

    /**
     * „Speichern“ im Regel-Editor (#252). [nachErfolg] laeuft erst, wenn die Regel geschrieben ist:
     * bei einem Fehlschlag bleibt der Editor offen und zeigt ihn. Immer der Upsert [IHueRuleUseCase.updateRule] (neu oder geaendert) - der Editor
     * haelt eine id je Sitzung, ein zweiter Tipp legt so keine zweite Regel an.
     */
    fun speichereRegelAmTyp(rule: HueSchedule, nachErfolg: () -> Unit) = regelAktion(
        eintrittsLog = "Saving rule at shift type: ${rule.id}",
        erfolgsLog = "Rule saved at shift type: ${rule.id}",
        standardFehler = "Die Regel konnte nicht gespeichert werden.",
        fehlerLog = "Saving rule at shift type failed",
        ausnahmeLog = "Saving rule at shift type exception",
        nachErfolg = nachErfolg
    ) { hueRuleUseCase.updateRule(rule) }

    /**
     * „Speichern“ im Regel-Editor fuer einen EIGENEN WECKER (#297, SPEC E12): schreibt die Regel an den Wecker
     * [weckerId] (Upsert ueber die Regel-id, mit derselben Pruefung wie am Typ) - nie ueber [IHueRuleUseCase], der
     * ueber den Schichtnamen zuordnet. [nachErfolg] laeuft erst, wenn sie geschrieben ist (die Liste der Wecker neu
     * laden, zur Seite zurueck); bei einem Fehlschlag bleibt der Editor offen und zeigt ihn.
     */
    fun speichereRegelAmEigenenWecker(weckerId: String, rule: HueSchedule, nachErfolg: () -> Unit) = regelAktion(
        eintrittsLog = "Saving rule at eigener Wecker: ${rule.id}",
        erfolgsLog = "Rule saved at eigener Wecker: ${rule.id}",
        standardFehler = "Die Regel konnte nicht gespeichert werden.",
        fehlerLog = "Saving rule at eigener Wecker failed",
        ausnahmeLog = "Saving rule at eigener Wecker exception",
        nachErfolg = nachErfolg
    ) { eigeneWecker.lichtregelSpeichern(weckerId, rule).alsResult() }

    /** „×“ einer Lichtregel an einem EIGENEN WECKER (#297): wie [speichereRegelAmEigenenWecker], ueber die Kennung. */
    fun entferneRegelAmEigenenWecker(weckerId: String, regelId: String, nachErfolg: () -> Unit) = regelAktion(
        eintrittsLog = "Deleting rule at eigener Wecker: $regelId",
        erfolgsLog = "Rule deleted at eigener Wecker: $regelId",
        standardFehler = "Die Regel konnte nicht gelöscht werden.",
        fehlerLog = "Deleting rule at eigener Wecker failed",
        ausnahmeLog = "Deleting rule at eigener Wecker exception",
        nachErfolg = nachErfolg
    ) { eigeneWecker.lichtregelLoeschen(weckerId, regelId).alsResult() }

    /**
     * Die Regel, die der Editor eines eigenen Weckers bearbeitet (#297). Am Typ laedt [loadRuleForEditing] sie
     * ueber [IHueRuleUseCase.getRule] - das liest nur die Typen; die Regeln eines Weckers liegen an ihm selbst, und
     * die Seite kennt sie aus der Liste.
     */
    fun bearbeiteRegel(regel: HueSchedule?) {
        if (regel == null) {
            Logger.w(LogTags.HUE_VIEWMODEL, "Rule for editing not found at eigener Wecker")
            _uiState.update { it.copy(isLoading = false, error = REGEL_LADEN_FEHLGESCHLAGEN, editingRule = null) }
        } else {
            _uiState.update { it.copy(isLoading = false, error = null, editingRule = regel) }
        }
    }

    private fun VorgangsErgebnis.alsResult(): Result<Unit> = when (this) {
        is VorgangsErgebnis.Erledigt -> Result.success(Unit)
        is VorgangsErgebnis.Fehler -> Result.failure(IllegalStateException(meldung))
    }

    /**
     * Gemeinsamer Ablauf von Speichern, Aendern und Loeschen einer Regel. Im Erfolg werden die
     * Regeln im Zustand und die vorgeplanten Hue-Jobs sofort nachgezogen, danach [nachErfolg]. Eine
     * Ausnahme zeigt nur [standardFehler]; ihre technische Meldung steht im Log, nicht in der
     * Oberflaeche.
     */
    private fun regelAktion(
        eintrittsLog: String,
        erfolgsLog: String,
        standardFehler: String,
        fehlerLog: String,
        ausnahmeLog: String,
        nachErfolg: () -> Unit = {},
        block: suspend () -> Result<*>
    ) {
        Logger.i(LogTags.HUE_VIEWMODEL, eintrittsLog)

        _uiState.update { it.copy(isLoading = true, error = null) }

        viewModelScope.launch {
            try {
                val result = block()

                if (result.isSuccess) {
                    _uiState.update { it.copy(isLoading = false) }
                    refreshRules()
                    recalculateHueSchedule()
                    Logger.i(LogTags.HUE_VIEWMODEL, erfolgsLog)
                    nachErfolg()
                } else {
                    val error = result.exceptionOrNull()?.message ?: standardFehler
                    _uiState.update { it.copy(isLoading = false, error = error) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "$fehlerLog: $error")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLoading = false, error = standardFehler) }
                Logger.e(LogTags.HUE_VIEWMODEL, ausnahmeLog, e)
            }
        }
    }
    
    fun testRuleExecution(rule: HueSchedule) {
        Logger.i(LogTags.HUE_VIEWMODEL, "Testing rule execution: ${rule.name}")
        
        viewModelScope.launch {
            try {
                // Execute the rule immediately so the user sees the real effect (incl. the
                // shortened sunrise ramp for sunrise rules).
                val result = hueRuleUseCase.executeRuleNow(rule)

                if (result.isSuccess) {
                    val exec = result.getOrNull()
                    Logger.i(LogTags.HUE_VIEWMODEL, "Rule test executed: ${exec?.successfulActions ?: 0}/${exec?.actionsExecuted ?: 0} actions")
                    if (exec != null && exec.errors.isNotEmpty()) {
                        Logger.w(LogTags.HUE_VIEWMODEL, "Rule test had errors: ${exec.errors}")
                    }
                    exec?.autoOffTestNote?.let { note -> emitUserMessage(note) }
                } else {
                    val error = result.exceptionOrNull()?.message ?: REGELTEST_FEHLGESCHLAGEN
                    _uiState.update { it.copy(error = error) }
                    Logger.w(LogTags.HUE_VIEWMODEL, "Rule test failed: $error")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(error = REGELTEST_FEHLGESCHLAGEN) }
                Logger.e(LogTags.HUE_VIEWMODEL, "Rule test exception", e)
            }
        }
    }
    
    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun setError(message: String) {
        _uiState.update { it.copy(error = message) }
    }
    
    fun clearDiscoveredBridges() {
        _uiState.update { it.copy(discoveredBridges = emptyList()) }
    }
}

/**
 * PURE: die Weckzeit des naechsten Weckers nach [jetzt], bei dem eine Regel mit [shiftPattern]
 * liefe - oder `null`.
 *
 * Gezaehlt wird, was der `AlarmReceiver` mit Hue-Regeln ausfuehrt: jeder aktive Wecker, auch ein
 * stiller (#251, „Lichtwecker“: die Stille nimmt nur Ton, Vibration und Vollbild). Die
 * Schichtzuordnung ist KEINE Nachbildung, sondern dieselbe Funktion wie
 * zur Laufzeit (`passtAufSchicht`, exakter Name ODER Universalmuster) - ueber den REINEN
 * Schichtnamen, sonst faende ein manueller Wecker ("Frühdienst (Manuell)") seine Regel nicht.
 */
internal fun naechsteWeckzeitFuer(alarme: List<AlarmInfo>, shiftPattern: String, jetzt: Long): Long? {
    if (shiftPattern.isBlank()) return null
    val muster = HueScheduleRule(name = "", shiftPattern = shiftPattern, timeRanges = emptyList())
    return alarme
        .asSequence()
        .filter { it.isActive && it.triggerTime > jetzt }
        .filter { muster.passtAufSchicht(reinerSchichtname(it.shiftName)) }
        .minOfOrNull { it.triggerTime }
}

/**
 * PURE: die Weckzeit des naechsten aktiven Vorkommens des eigenen Weckers [weckerId] nach [jetzt] - oder `null`
 * (#297). Zugeordnet wird ueber die Kennung im `shiftId` des Vorkommens (`eigeneShiftId`), nie ueber den Namen: ein
 * gleichnamiger Typ oder ein manueller Wecker traegt eine ganz andere Weckzeit. Auch ein stummer Wecker zaehlt
 * (Lichtwecker, #251).
 */
internal fun naechsteWeckzeitFuerEigenen(alarme: List<AlarmInfo>, weckerId: String, jetzt: Long): Long? {
    if (weckerId.isBlank()) return null
    val praefix = "$SHIFT_ID_PRAEFIX${weckerId}_"
    return alarme
        .asSequence()
        .filter { it.isActive && it.triggerTime > jetzt && it.shiftId.startsWith(praefix) }
        .minOfOrNull { it.triggerTime }
}

/** Der Standard des Konstruktors: nichts verbunden, jeder Vorgang scheitert laut statt still zu „gelingen“. */
internal object EigeneWeckerNichtVerbunden : EigeneWeckerVerwaltung {
    private const val MELDUNG = "Eigene Wecker sind hier nicht verbunden – es wurde nichts gespeichert."
    override suspend fun lesen(): Result<List<EigenerWecker>> =
        Result.failure(IllegalStateException(MELDUNG))
    override suspend fun anlegen(entwurf: EigenerWecker) =
        VorgangsErgebnis.Fehler(MELDUNG)
    override suspend fun aendern(wecker: EigenerWecker) =
        VorgangsErgebnis.Fehler(MELDUNG)
    override suspend fun aktivSetzen(id: String, aktiv: Boolean) = VorgangsErgebnis.Fehler(MELDUNG)
    override suspend fun loeschen(id: String) = VorgangsErgebnis.Fehler(MELDUNG)
}

/**
 * Ein nicht zuordenbares Ziel samt dem Schichttyp, der seine Regel traegt (#255). [typId] und [typName] sind
 * `null`, wenn die Konfiguration noch nicht gelesen ist oder kein Typ die Regel (mehr) traegt: die Zeile bleibt
 * dann stehen, nur nicht antippbar - ein Fehlschlag der Bridge darf nicht verschwinden.
 */
@Immutable
data class UnbekanntesZielAmTyp(
    val ziel: UnresolvedRuleTarget,
    val typId: String?,
    val typName: String?
)

/**
 * PURE: je Ziel der Typ, ueber die Regel-id - dieselbe Herleitung wie beim Schreiben
 * ([TypLichtSchreiben.traeger], auch fuer verdeckte gleichnamige Typen). Nie ueber das Schichtmuster der Regel:
 * am Typ gespeichert hat es keine Bedeutung.
 */
fun unbekannteZieleAmTyp(ziele: List<UnresolvedRuleTarget>, config: ShiftConfig?): List<UnbekanntesZielAmTyp> =
    ziele.map { ziel ->
        val typ = config?.let { c -> TypLichtSchreiben.traeger(c, ziel.ruleId)?.let { c.definitions[it] } }
        UnbekanntesZielAmTyp(ziel, typ?.id, typ?.name)
    }

/**
 * Feste Texte fuer Fehlschlaege, deren Ursache nur technisch ist. Die Ursache (oft eine
 * englische Exception-Meldung) steht nur im Log - in der Oberflaeche half sie niemandem.
 */
private const val EINRICHTUNG_FEHLGESCHLAGEN =
    "Die Einrichtung der Bridge ist fehlgeschlagen. Bitte versuche es erneut."
private const val REGEL_LADEN_FEHLGESCHLAGEN = "Die Regel konnte nicht geladen werden."
private const val REGELTEST_FEHLGESCHLAGEN = "Der Regeltest ist fehlgeschlagen."
private const val SUCHE_FEHLGESCHLAGEN =
    "Die Suche nach der Bridge ist fehlgeschlagen. Prüfe die WLAN-Verbindung und versuche es erneut."

/**
 * UI State for Hue Integration
 */
@Immutable
data class HueUiState(
    val isLoading: Boolean = false,
    val error: String? = null,

    // Bridge Management
    val bridgeConnectionInfo: BridgeConnectionInfo? = null,
    val discoveredBridges: List<HueBridge> = emptyList(),

    // Light Management
    val lightTargets: LightTargets = LightTargets(),

    // Rule Management
    val scheduleRules: List<HueSchedule> = emptyList(),
    val editingRule: HueSchedule? = null,

    /**
     * Regel-Ziele, die auf der GERADE VERBUNDENEN Bridge ins Leere zeigen (typisch nach einem
     * Konfigurations-Import oder Bridge-Tausch). Abgeleiteter Zustand, nicht persistiert: er
     * entsteht bei jedem erfolgreichen Ziel-Abgleich neu und bleibt leer, solange die Bridge
     * nichts gesagt hat - eine unerreichbare Bridge darf keine Regel als kaputt erscheinen lassen.
     */
    val unresolvedTargets: List<UnresolvedRuleTarget> = emptyList()
)

/**
 * Simplified, UI-facing view of [HueBridgeConnectionManager.ConnectionState] (UX FIX E).
 * Collapses CONNECTING into UNKNOWN.
 */
enum class HueConnectionHealth {
    UNKNOWN,
    CONNECTED,
    DISCONNECTED,
    ERROR
}

/** Maps the connection manager's internal state to the simplified UI-facing health enum. */
private fun HueBridgeConnectionManager.ConnectionState.toConnectionHealth(): HueConnectionHealth =
    when (this) {
        is HueBridgeConnectionManager.ConnectionState.CONNECTED -> HueConnectionHealth.CONNECTED
        is HueBridgeConnectionManager.ConnectionState.DISCONNECTED -> HueConnectionHealth.DISCONNECTED
        is HueBridgeConnectionManager.ConnectionState.ERROR -> HueConnectionHealth.ERROR
        is HueBridgeConnectionManager.ConnectionState.CONNECTING -> HueConnectionHealth.UNKNOWN
    }
