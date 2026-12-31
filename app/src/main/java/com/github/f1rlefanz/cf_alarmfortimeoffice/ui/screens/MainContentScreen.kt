package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.MainTab
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.ManualAlarmCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.AnlegeAusgang
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.anlegenUndWarte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.navigation.MAIN_TAB_ZIELE
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.hilfe.HilfeKnopf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.hilfe.NeuigkeitenNachUpdate
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.navigation.mainTabZiel
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.HomeTabContent
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.HueTabContent
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.SettingsTabContent
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.StatusTabContent
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.WeckerTabContent
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.weckerWirkungen
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.AlarmViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.AuthViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.CalendarViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.HueViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.MasterPauseViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.text.UIText
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.ShiftViewModel
import kotlinx.coroutines.launch

/**
 * PURE, TESTBAR: entscheidet, ob ein Auth-Fehler hier als Snackbar gehoert.
 *
 * WARUM ES DIESE PRUEFUNG BRAUCHT: `authState.errors` hat zwei Leser. Solange der Nutzer
 * ANGEMELDET ist, ist dieser Bildschirm der einzige - der LoginScreen ist dann per Definition
 * nicht komponiert, und ein Fehler beim Abmelden erreichte den Nutzer bisher nur als Banner ganz
 * oben im Einstellungen-Tab, waehrend der Abmelde-Knopf am unteren Ende derselben langen Liste
 * steht: der Nutzer sah nichts. Ist er dagegen ABGEMELDET, gehoert die Meldung dem LoginScreen
 * (dort landet er als Naechstes) - dann darf hier nichts mehr aufpoppen, sonst zeigt eine
 * gerade verschwindende Oberflaeche die Nachricht des naechsten Bildschirms.
 */
internal fun authFehlerFuerSnackbar(
    fehler: String?,
    istAngemeldet: Boolean
): String? =
    if (istAngemeldet) fehler?.takeIf { it.isNotBlank() } else null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainContentScreen(
    authViewModel: AuthViewModel,
    calendarViewModel: CalendarViewModel,
    shiftViewModel: ShiftViewModel,
    alarmViewModel: AlarmViewModel,
    hueViewModel: HueViewModel,
    selectedTab: MainTab,
    onSelectedTabChange: (MainTab) -> Unit,
    onShowShiftConfig: () -> Unit,
    onShowCalendarSelection: () -> Unit,
    onShowEventList: () -> Unit,
    onShowTypSeite: (String) -> Unit,
    onShowOhneEintragSeite: () -> Unit,
    onShowEigenerWecker: (String) -> Unit,
    onShowHueSettings: () -> Unit,
    onShowDndSettings: () -> Unit,
    onShowOrtFuerTageslicht: () -> Unit
) {
    val context = LocalContext.current
    // collectAsStateWithLifecycle, nicht collectAsState: Alles hier ist reiner Bildschirm-
    // Zustand (Tab-Inhalte, Snackbar-Fehler) - unterhalb von STARTED gibt es nichts zu
    // zeichnen, also darf das Sammeln pausieren. Wichtig fuer snoozeMinutes: der Flow ist
    // stateIn(SharingStarted.WhileSubscribed(5_000)) auf den DataStore; mit collectAsState
    // lief der Timeout nie ab, solange die Composition lebte. Der Wecker haengt NICHT daran -
    // die Schlummer-Dauer beim Feuern liest AlarmReceiver einmal pro Alarm direkt aus
    // AlarmPrefs (siehe CLAUDE.md); dieser Flow speist nur die Anzeige im Wecker-Tab.
    val authState by authViewModel.uiState.collectAsStateWithLifecycle()
    val calendarState by calendarViewModel.uiState.collectAsStateWithLifecycle()
    val shiftState by shiftViewModel.uiState.collectAsStateWithLifecycle()
    val alarmState by alarmViewModel.uiState.collectAsStateWithLifecycle()
    val skipState by alarmViewModel.skipState.collectAsStateWithLifecycle()
    val tagFreigabeState by alarmViewModel.tagFreigabeState.collectAsStateWithLifecycle()
    val manualAlarmState by alarmViewModel.manualAlarmState.collectAsStateWithLifecycle()
    val snoozeMinutes by alarmViewModel.snoozeMinutes.collectAsStateWithLifecycle()
    // Wie snoozeMinutes: reine Anzeige. Beim Feuern liest AlarmReceiver die Werte einmal
    // direkt aus AlarmPrefs - der Wecker haengt nicht an diesem Flow.
    val wecktonAnstieg by alarmViewModel.wecktonAnstieg.collectAsStateWithLifecycle()
    // EINE Sammelstelle fuer die Master-Pause, verteilt an Home, Wecker und Status - Hergang Skill cfalarm-ui-und-navigation.
    //
    // Hier oben und nicht in den Tabs: derselbe Flow wuerde sonst mehrfach abonniert, und die
    // Tab-Inhalte bleiben reine Zustandsempfaenger (testbar ohne Hilt).
    // collectAsStateWithLifecycle aus demselben Grund wie oben - der Flow ist
    // stateIn(WhileSubscribed(5_000)) auf den DataStore.
    val masterPauseViewModel: MasterPauseViewModel = hiltViewModel()
    val masterPausePaused by masterPauseViewModel.paused.collectAsStateWithLifecycle()

    // Die EIGENEN Wecker (#295): EINE Instanz fuer die Liste im Bereich Wecker und das Blatt „Ohne Schicht“.
    val eigeneWeckerViewModel: EigeneWeckerViewModel = hiltViewModel()
    val eigeneWeckerState by eigeneWeckerViewModel.uiState.collectAsStateWithLifecycle()
    // Ueberlebt das Schliessen des Blatts: die Meldung „gestellt“ kommt, nachdem es zu ist.
    val weckerScope = rememberCoroutineScope()
    // Die Liste liest beim Oeffnen des Bereichs neu: ein Import oder ein spaeter unlesbarer Bestand bliebe sonst unsichtbar.
    LaunchedEffect(selectedTab) {
        if (selectedTab == MainTab.WECKER) eigeneWeckerViewModel.laden()
    }

    val snackbarHostState = remember { SnackbarHostState() }

    // Manueller Alarm ist die Ausnahme, nicht der Normalfall -> aus der Home-Hauptflaeche in ein
    // per FAB geoeffnetes Bottom-Sheet ausgelagert (Home bleibt auf die Uebersicht fokussiert).
    // rememberSaveable (#295): Drehen, Dunkelmodus und Schriftgroesse schliessen das Blatt sonst unter dem Formular „Ohne Schicht“.
    var showManualAlarmSheet by rememberSaveable { mutableStateOf(false) }

    // FEHLER-SICHTBARKEIT: Lade-/Sync-Fehler der Kern-Pipeline nicht mehr still verschlucken -
    // in einer Wecker-App darf der Nutzer einen Leerzustand nicht faelschlich fuer die Wahrheit
    // halten. Fehler werden als Snackbar gezeigt und danach geleert (sonst blieben sie in State
    // haengen und die Snackbar liesse sich nicht erneut ausloesen).
    LaunchedEffect(calendarState.error) {
        calendarState.error?.let { msg ->
            val result = snackbarHostState.showSnackbar(
                message = msg,
                actionLabel = "Wiederholen",
                duration = SnackbarDuration.Long
            )
            if (result == SnackbarResult.ActionPerformed) {
                // MUSS ueber calendarViewModel laufen: Der Fehler kommt aus dessen
                // CalendarUiState, und nur dieses rendert Home. Der frueher hier gerufene
                // mainViewModel.forceRefreshCalendarEvents() schrieb ausschliesslich in den
                // CalendarStateHolder - eine Einbahnstrasse zum ShiftViewModel, aus der die
                // CalendarUiState nie liest. Der Retry lud also brav nach, ohne dass Home je
                // etwas davon sah, und ein erneutes Scheitern wurde dort nur geloggt statt
                // gemeldet: "Wiederholen" fuehrte zurueck in denselben stummen Zustand.
                // refreshData() aktualisiert beides - UiState UND StateHolder.
                calendarViewModel.refreshData(forceRefresh = true)
            }
            calendarViewModel.clearError()
        }
    }
    // Verwaiste Wecker nach einer Kalender-Abwahl melden sich NICHT hier, sondern als bleibende
    // Karte im Status-Tab (`VerwaisteWeckerNachAbwahlCard`) - Hergang ui-texte-und-layout.md.
    LaunchedEffect(shiftState.error) {
        shiftState.error?.let { msg ->
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Long)
            shiftViewModel.clearError()
        }
    }
    // Regel-Nachzug beim Umbenennen einer Schicht: eigener Kanal neben `error`, siehe
    // ShiftUiState.regelNachzugHinweis. Hierher kommt er, wenn die Umbenennung NICHT ueber den
    // Schicht-Editor kam, sondern ueber einen fremden Schreiber (Konfigurations-Import,
    // Ruecksicherung) - dann steht der Nutzer in den Einstellungen und nicht im
    // ShiftConfigScreen, der denselben Hinweis als bleibende Karte zeigt. Beide Screens schliessen
    // sich gegenseitig aus, es meldet also immer genau einer.
    LaunchedEffect(shiftState.regelNachzugHinweis) {
        shiftState.regelNachzugHinweis?.let { msg ->
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Long)
            shiftViewModel.clearRegelNachzugHinweis()
        }
    }
    LaunchedEffect(alarmState.error) {
        alarmState.error?.let { msg ->
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Long)
            alarmViewModel.clearError()
        }
    }
    // Auth-Fehler, waehrend der Nutzer angemeldet ist - praktisch immer ein gescheitertes
    // Abmelden. Er steht dann im Einstellungen-Tab, wo der Abmelde-Knopf ganz unten liegt; das
    // Fehler-Banner dieses Tabs sitzt aber ganz OBEN in einer langen Scroll-Liste und damit
    // ausserhalb des Bildes. Die Snackbar meldet dort, wo er wirklich hinsieht.
    // BEWUSST OHNE clearError(): das Banner im Einstellungen-Tab bleibt die nachlesbare Fassung
    // und wird vom Nutzer weggetippt. Wer hier leert, nimmt ihm die zweite Chance, es zu lesen.
    LaunchedEffect(authState.errors.error, authState.isSignedIn) {
        authFehlerFuerSnackbar(
            fehler = authState.errors.error,
            istAngemeldet = authState.isSignedIn
        )?.let { msg ->
            snackbarHostState.showSnackbar(message = msg, duration = SnackbarDuration.Long)
        }
    }

    // Die Schublade liegt HIER und nicht in MainScreen, weil die Onboarding-Gates diesen
    // Bildschirm ersetzen - waehrend eines Gates ist sie nicht komponiert (Hergang navigation.md).
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val schubladenScope = rememberCoroutineScope()
    val ziel = mainTabZiel(selectedTab)

    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            // ZWINGEND mit `drawerState` - nur diese Ueberladung behandelt Zurueck, sonst beendet
            // Zurueck auf Home bei offener Schublade die App (navigation.md).
            ModalDrawerSheet(
                drawerState = drawerState,
                // Breite begrenzen (Bildschirmbreite minus 56 dp), sonst bleibt kein Streifen zum
                // Danebentippen - Hergang ui-texte-und-layout.md.
                modifier = Modifier.width(min(360.dp, LocalConfiguration.current.screenWidthDp.dp - 56.dp)),
                // Die Compose-Wurzel in MainActivity hat die Insets bereits mit
                // safeDrawingPadding() VERBRAUCHT. Hier nichts aufschlagen - das waere die
                // doppelte Polsterung, gegen die RandloseDarstellungTest gebaut ist.
                windowInsets = WindowInsets(0, 0, 0, 0)
            ) {
                // Scrollbar, weil sechs Eintraege plus Kopf bei 320 dp und grosser Schrift
                // hoeher werden koennen als der Bildschirm.
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Spacer(modifier = Modifier.height(12.dp))
                    // Der Name der App steht jetzt hier - einmal, auf Wunsch sichtbar -
                    // statt auf jedem Bildschirm eine gepinnte Zeile zu belegen.
                    Text(
                        text = UIText.APP_TITLE,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp)
                    )
                    HorizontalDivider()
                    MAIN_TAB_ZIELE.forEach { eintrag ->
                        NavigationDrawerItem(
                            // dekorativ: das Label daneben traegt den Namen. Die alten
                            // NavigationBarItems hatten contentDescription == label und liessen
                            // TalkBack damit jedes Ziel doppelt vorlesen.
                            icon = { Icon(eintrag.icon, contentDescription = null) },
                            label = { Text(eintrag.titel) },
                            selected = eintrag.tab == selectedTab,
                            onClick = {
                                schubladenScope.launch { drawerState.close() }
                                onSelectedTabChange(eintrag.tab)
                            },
                            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                        )
                    }
                }
            }
        }
    ) {
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        // Knopf UNTER dem Text statt daneben: bei 320 dp (Fairphone mit hochgestellter
        // Anzeigegroesse) blieb neben "Wiederholen" nur eine schmale Spalte, und die
        // Fehlermeldungen brachen dort fies um (Rueckmeldung des Eigentuemers, 30.09.2026).
        snackbarHost = {
            SnackbarHost(snackbarHostState) { daten -> Snackbar(daten, actionOnNewLine = true) }
        },
        topBar = {
            TopAppBar(
                title = { Text(ziel.titel) },
                navigationIcon = {
                    IconButton(onClick = { schubladenScope.launch { drawerState.open() } }) {
                        // Nicht dekorativ: das Symbol ist der einzige Traeger dieser Aktion.
                        Icon(Icons.Filled.Menu, contentDescription = "Navigation öffnen")
                    }
                },
                actions = { HilfeKnopf(ziel.hilfe) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            // Nur im Home-Tab: manuellen Alarm als Sekundaer-Aktion anbieten.
            if (selectedTab == MainTab.HOME) {
                ExtendedFloatingActionButton(
                    onClick = { showManualAlarmSheet = true },
                    // dekorativ: der Knopftext "Manueller Alarm" daneben sagt es bereits -
                    // eine eigene Beschreibung liesse den Screenreader die Aktion doppelt lesen
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Manueller Alarm") }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            // Tab-Inhalt mit eigener Fehlerbehandlung
            when (selectedTab) {
                MainTab.HOME -> {
                    HomeTabContent(
                        calendarState = calendarState,
                        shiftState = shiftState,
                        alarmState = alarmState,
                        skipState = skipState,
                        tagFreigabeState = tagFreigabeState,
                        masterPausePaused = masterPausePaused,
                        onJetztAbgleichen = {
                            // Grund wie beim Snackbar-Retry oben.
                            calendarViewModel.refreshData(forceRefresh = true)
                        },
                        onNavigateToWecker = { onSelectedTabChange(MainTab.WECKER) },
                        onShowEventList = onShowEventList,
                        onReauthorize = {
                            authViewModel.requestCalendarAuthorization(context as? android.app.Activity)
                        },
                        // #142: wie „Zurücknehmen“ im Wecker-Tab - der Bestand muss danach neu aus
                        // dem Kalender aufgebaut werden, und forceRefresh = true ist Pflicht
                        // (refreshData(false) macht nur einen Token-Check).
                        onAusfallZuruecknehmen = { tage ->
                            alarmViewModel.freigabenZuruecknehmen(tage) {
                                calendarViewModel.refreshData(forceRefresh = true)
                            }
                        }
                    )
                }
                MainTab.WECKER -> {
                    // HIER gesammelt, nicht oben bei den uebrigen Flows: die Statuszeile je Schicht
                    // liest Hue-, Dimmer- und DND-Stand erst beim Abo (WhileSubscribed) - ein Abo
                    // aus jedem Tab hebelte das "gelesen nur bei Bedarf" aus.
                    val schichtFolgen by shiftViewModel.schichtFolgen.collectAsStateWithLifecycle()
                    val probeZustand by alarmViewModel.probeZustand.collectAsStateWithLifecycle()
                    val definitionen = shiftState.currentShiftConfig?.definitions.orEmpty()
                    val wirkungen = remember(definitionen, schichtFolgen) {
                        weckerWirkungen(definitionen, schichtFolgen)
                    }
                    // Nur hier gesammelt: der Tab ist nur im Vordergrund komponiert, die Quellen werden also nur
                    // gelesen, solange der Bereich sichtbar ist.
                    val tagesbandQuellen by shiftViewModel.tagesbandQuellen.collectAsStateWithLifecycle()
                    WeckerTabContent(
                        shiftState = shiftState,
                        alarmState = alarmState,
                        skipState = skipState,
                        tagFreigabeState = tagFreigabeState,
                        wirkungen = wirkungen,
                        tagesbandQuellen = tagesbandQuellen,
                        vorausschauTage = calendarState.vorausschauTage,
                        kalenderEintraege = calendarState.events,
                        snoozeMinutes = snoozeMinutes,
                        wecktonAnstieg = wecktonAnstieg,
                        probeZustand = probeZustand,
                        masterPausePaused = masterPausePaused,
                        onUpdateShiftConfig = shiftViewModel::updateShiftConfig,
                        // Der Tap ist der ausdrueckliche Nutzerwille - erst er schreibt.
                        onResumeMasterPause = { masterPauseViewModel.setPaused(false) },
                        onSkipNextAlarm = { ziel -> alarmViewModel.skipNextAlarm(angezeigtesZiel = ziel) },
                        // Nach „Doch wecken“ MUSS der Alarm-Bestand neu aus dem Kalender
                        // aufgebaut werden - skipNextAlarm() hat ihn geloescht. refreshData()
                        // ist der bereits erprobte Weg dorthin (inkl. Vollstaendigkeits-Sperre
                        // und Race-Guard); der Callback laeuft erst, wenn das Flag weg ist.
                        onCancelSkip = {
                            // forceRefresh = true ist PFLICHT, nicht Vorsicht: refreshData(false)
                            // macht ausschliesslich einen checkTokenValidity() und laedt weder
                            // Events noch synchronisiert es. Am Emulator gemessen (18.08.2026) -
                            // der Merker verschwand, der geloeschte Wecker kam aber nicht zurueck.
                            alarmViewModel.cancelSkip {
                                calendarViewModel.refreshData(forceRefresh = true)
                            }
                        },
                        onZeitraumFreigeben = alarmViewModel::zeitraumFreigeben,
                        // Wie bei „Doch wecken“: der Bestand muss neu aus dem Kalender aufgebaut
                        // werden, denn „Dienst fällt aus“ hat die Wecker dieses Tages geloescht.
                        // forceRefresh = true ist auch hier Pflicht - refreshData(false) macht
                        // nur einen Token-Check und laedt nichts.
                        onFreigabeZuruecknehmen = { tag ->
                            alarmViewModel.freigabeZuruecknehmen(tag) {
                                calendarViewModel.refreshData(forceRefresh = true)
                            }
                        },
                        onSnoozeMinutesChange = alarmViewModel::setSnoozeMinutes,
                        onAnstiegAktivChange = alarmViewModel::setAnstiegAktiv,
                        onAnstiegSekundenChange = alarmViewModel::setAnstiegSekunden,
                        onAnstiegStartProzentChange = alarmViewModel::setAnstiegStartProzent,
                        onProbeStart = alarmViewModel::probehoerenStarten,
                        onProbeStopp = alarmViewModel::probehoerenStoppen,
                        // Dasselbe Blatt wie der Knopf der Uebersicht (der bleibt bis Etappe 7).
                        onManuellerWecker = { showManualAlarmSheet = true },
                        eigeneWecker = eigeneWeckerState,
                        onEigenerWeckerAktiv = { id, aktiv -> eigeneWeckerViewModel.aktivSetzen(id, aktiv) },
                        onEigenerWeckerLoeschen = { id -> eigeneWeckerViewModel.loeschen(id) },
                        onEigenerWeckerOeffnen = onShowEigenerWecker,
                        onEigeneMeldungGesehen = eigeneWeckerViewModel::meldungGesehen,
                        // „Typ „<Name>“ einstellen“ im aufgeklappten Tag (#290): Zurueck fuehrt ueber die Typ-Liste
                        // in diesen Tab (returnToTab = der gewaehlte Tab), wie aus dem Hue-Tab.
                        onShowTypSeite = onShowTypSeite,
                        onShowOhneEintragSeite = onShowOhneEintragSeite
                    )
                }
                MainTab.STATUS -> {
                    StatusTabContent(
                        authState = authState,
                        calendarState = calendarState,
                        shiftState = shiftState,
                        calendarViewModel = calendarViewModel,
                        authViewModel = authViewModel,
                        onShowCalendarSelection = onShowCalendarSelection,
                        masterPausePaused = masterPausePaused,
                        // Der Tap ist der ausdrueckliche Nutzerwille - erst er schreibt.
                        onResumeMasterPause = { masterPauseViewModel.setPaused(false) }
                    )
                }
                MainTab.SETTINGS -> {
                    SettingsTabContent(
                        authViewModel = authViewModel,
                        onShowCalendarSelection = onShowCalendarSelection,
                        // Zurueck fuehrt in die Einstellungen: MainScreen reicht den aktuellen
                        // Tab als returnToTab durch.
                        onShowShiftConfig = onShowShiftConfig,
                        onShowDndSettings = onShowDndSettings,
                        onShowOrtFuerTageslicht = onShowOrtFuerTageslicht
                    )
                }
                MainTab.HUE -> {
                    HueTabContent(
                        hueViewModel = hueViewModel,
                        shiftConfig = shiftState.currentShiftConfig,
                        // Zurueck aus der Typ-Liste fuehrt in diesen Tab (returnToTab).
                        onShowShiftConfig = onShowShiftConfig,
                        onNavigateToSettings = onShowHueSettings,
                        onTypOeffnen = onShowTypSeite
                    )
                }
            }
        }
    }
    }

    // Nach einem Update einmal "Was ist neu". Hier und nicht in MainScreen: erst hinter den
    // Onboarding-Gates, damit es die Einrichtung nicht unterbricht.
    NeuigkeitenNachUpdate()

    // Bottom-Sheet fuer den manuellen Alarm (per FAB im Home-Tab bzw. per Karte „Manueller Wecker“
    // im Bereich Wecker geoeffnet).
    if (showManualAlarmSheet) {
        ModalBottomSheet(
            onDismissRequest = { showManualAlarmSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            ManualAlarmCard(
                manualAlarmState = manualAlarmState,
                onSelectDate = alarmViewModel::selectManualAlarmDate,
                onSelectShift = alarmViewModel::selectManualAlarmShift,
                onCreate = alarmViewModel::createManualAlarm,
                onDelete = alarmViewModel::deleteManualAlarm,
                onClearError = alarmViewModel::clearManualAlarmError,
                onNavigateToSettings = {
                    showManualAlarmSheet = false
                    onShowShiftConfig()
                },
                eigeneWecker = eigeneWeckerState,
                onEigenerWeckerAnlegen = { wecker ->
                    weckerScope.launch {
                        // Das Blatt bleibt offen, bis der Vorgang endet; ein Fehler steht darin (EigeneWeckerUiState.fehler).
                        val ausgang = anlegenUndWarte(
                            eigeneWeckerViewModel.uiState, wecker, eigeneWeckerViewModel::anlegen
                        )
                        if (ausgang is AnlegeAusgang.Gestellt) {
                            showManualAlarmSheet = false
                            snackbarHostState.showSnackbar(ausgang.meldung)
                        }
                    }
                },
                onEigeneMeldungGesehen = eigeneWeckerViewModel::meldungGesehen
            )
        }
    }
}
