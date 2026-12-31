package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.f1rlefanz.cf_alarmfortimeoffice.R
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueRuleModus
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueScheduleRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.eigeneLichtRegeln
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.eigenerwecker.EigenerWeckerSeiteLogik
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.eigenerwecker.SeitenStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.ErrorMessage
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.LoadingScreen
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.SimpleBackTopAppBar
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.hue.rememberLocalNetworkPermissionGate
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.AutoOffCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.autoAusUrteilText
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.RuleBasicInfoCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.ManuellCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.RuleModeCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.SonnenaufgangCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.RulePreviewCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.SceneSelectionCard
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.hue.cards.tageslichtUrteilText
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tageslicht.TageslichtKarte
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.OrtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.HueViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.ShiftViewModel
import kotlinx.coroutines.launch

/**
 * Die einzige netzbeduerftige Aktion dieses Bildschirms: "Regel testen" schaltet echte Lampen.
 * Enum statt Lambda, damit die Absicht einen Activity-Neuaufbau waehrend des offenen
 * Berechtigungsdialogs ueberlebt - siehe [rememberLocalNetworkPermissionGate].
 */
internal enum class HueRuleConfigNetzAktion { RULE_TEST }

/**
 * Wem die Regel gehoert, die der Editor bearbeitet (SPEC E8 und E12): einem Schichttyp (#252) oder einem eigenen
 * Wecker (#297). Der Editor selbst ist EINER ([RegelEditor]); nur was am Ziel haengt, steht hier: das
 * Ausgangsformular, woher eine bestehende Regel kommt, wohin sie geschrieben wird und welcher Wecker der naechste
 * ist. Ein Wecker wird immer ueber seine KENNUNG angesprochen, nie ueber den Namen.
 */
internal sealed interface RegelEditorZiel {
    /** Was im Formular als „Schicht“ steht - nie eine Eingabe, nur der Ort (der Typname bzw. der Weckername). */
    val schichtName: String

    /**
     * Kann ein Sonnenaufgang VOR dem Wecker starten? Am Typ ja (die Vorab-Rampe plant nach dem Schichtnamen). Am
     * eigenen Wecker nein: sie kennt ihn nicht (#313), das Licht fuhre erst zur Weckzeit, ohne Rampe, auf den
     * Endzustand - der Text „startet N Minuten frueher“ waere falsch. Dort laeuft die Rampe ab der Weckzeit.
     */
    val vorabRampeMoeglich: Boolean

    /**
     * So wird das Formular GELESEN - von der Anzeige, dem Tageslicht-Urteil, der Vorschau, dem Test und dem
     * Speichern: die Schicht ist der Ort, und was am Ziel nicht moeglich ist, ist erzwungen. Das gilt auch fuer ein
     * geladenes oder importiertes Formular (dessen `startBeforeAlarm` am Wecker `true` sein kann), nie nur fuer
     * das Anfangsformular.
     */
    fun gelesen(form: HueRuleFormState): HueRuleFormState {
        val amOrt = form.copy(shiftPattern = schichtName)
        return if (vorabRampeMoeglich) amOrt else amOrt.copy(sunrise = amOrt.sunrise.copy(startBeforeAlarm = false))
    }

    /** Das Formular der Vorschau: ein Wecker ohne Schicht bekommt dort keine Zeile „Bei <Name>-Schicht:“. */
    fun fuerVorschau(form: HueRuleFormState): HueRuleFormState

    fun anfangsFormular(neueRegel: Boolean): HueRuleFormState

    /** Laedt die zu bearbeitende Regel [ruleId] in den Zustand des [hueViewModel]. */
    fun ladeRegel(hueViewModel: HueViewModel, ruleId: String)

    fun speichere(hueViewModel: HueViewModel, regel: HueScheduleRule, nachErfolg: () -> Unit)

    /** Weckzeit des naechsten Weckers, bei dem die Regel liefe; `null` = keiner. */
    fun naechsteWeckzeit(hueViewModel: HueViewModel, form: HueRuleFormState): Long?

    /** Ein Schichttyp: die Regeln stehen an `ShiftDefinition.licht`, geschrieben wird ueber den Typnamen. */
    data class Typ(val typ: ShiftDefinition) : RegelEditorZiel {
        override val schichtName: String get() = typ.name
        override val vorabRampeMoeglich: Boolean get() = true
        override fun fuerVorschau(form: HueRuleFormState) = form
        override fun anfangsFormular(neueRegel: Boolean) = anfangsFormular(typ, neueRegel)
        override fun ladeRegel(hueViewModel: HueViewModel, ruleId: String) = hueViewModel.loadRuleForEditing(ruleId)
        override fun speichere(hueViewModel: HueViewModel, regel: HueScheduleRule, nachErfolg: () -> Unit) =
            hueViewModel.speichereRegelAmTyp(regel, nachErfolg)
        override fun naechsteWeckzeit(hueViewModel: HueViewModel, form: HueRuleFormState) =
            hueViewModel.naechsteWeckzeitFuer(form.shiftPattern)
    }

    /**
     * Ein eigener Wecker (#297): die Regeln stehen an `EigenerWecker.licht` und kommen aus der Liste, die die Seite
     * kennt - [HueViewModel.loadRuleForEditing] liest nur die Typen. Eine NEUE Regel ist immer „Licht an zum
     * Wecker“: die Vorbelegung „Sonnenaufgang 30 min vor Wecker“ des Typs gaelte hier nicht, die Vorab-Rampe kennt
     * eigene Wecker nicht (#313). Aus demselben Grund ist [vorabRampeMoeglich] hier `false` (Betreuer-Entscheidung
     * zu #297): ein Sonnenaufgang startet zur Weckzeit; sobald #313 die Rampe baut, fallen Sperre und Zwang.
     */
    data class Wecker(val wecker: EigenerWecker) : RegelEditorZiel {
        override val schichtName: String get() = wecker.name
        override val vorabRampeMoeglich: Boolean get() = false
        override fun fuerVorschau(form: HueRuleFormState) = form.copy(shiftPattern = "")
        override fun anfangsFormular(neueRegel: Boolean): HueRuleFormState {
            // Ueber [gelesen]: auch das leere Formular hat `startBeforeAlarm = false` (der Standard waere `true`).
            val leer = gelesen(HueRuleFormState())
            return if (neueRegel) leer.copy(name = VORBELEGUNG_LICHT_AN, modus = HueRuleModus.MANUELL, on = true) else leer
        }
        override fun ladeRegel(hueViewModel: HueViewModel, ruleId: String) =
            hueViewModel.bearbeiteRegel(eigeneLichtRegeln(wecker).firstOrNull { it.id == ruleId })
        override fun speichere(hueViewModel: HueViewModel, regel: HueScheduleRule, nachErfolg: () -> Unit) =
            hueViewModel.speichereRegelAmEigenenWecker(wecker.id, regel, nachErfolg)
        override fun naechsteWeckzeit(hueViewModel: HueViewModel, form: HueRuleFormState) =
            hueViewModel.naechsteWeckzeitFuerEigenen(wecker.id)
    }
}

/** Name jeder neuen Regel eines eigenen Weckers - derselbe Wortlaut wie fuer jede weitere Regel am Typ. */
private const val VORBELEGUNG_LICHT_AN = "Licht an zum Wecker"

/**
 * Hue Regel-Konfiguration am Schichttyp [typId] (Umbau #252/#255, SPEC E8): der Editor gilt immer dem
 * gespeicherten Typ - keine Schicht-Auswahl, die Vorschau nennt den Typ, und er schliesst erst, wenn die Regel
 * geschrieben ist. Gibt es den Typ nicht (geloescht, noch nicht angelegt), geht es ohne Speichern zurueck.
 * Der Editor fuer einen eigenen Wecker ist [HueRuleConfigScreenEigenerWecker]; beide sind [RegelEditor].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HueRuleConfigScreen(
    ruleId: String?,
    typId: String,
    hueViewModel: HueViewModel,
    shiftViewModel: ShiftViewModel,
    onNavigateBack: () -> Unit,
    onSaveComplete: () -> Unit,
    // Fuehrt zum Bildschirm "Standort" (#140).
    onOrtAendern: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shiftState by shiftViewModel.uiState.collectAsStateWithLifecycle()

    // Der GESPEICHERTE Typ (#252), nicht der Entwurf der Typ-Seite.
    val typ = shiftState.currentShiftConfig?.definitions?.firstOrNull { it.id == typId }
    if (typ == null) {
        // Erst eine GELESENE Konfiguration sagt, dass es den Typ nicht gibt.
        val verschwunden = shiftState.currentShiftConfig != null
        val zurueckAktuell by rememberUpdatedState(onNavigateBack)
        LaunchedEffect(verschwunden) {
            if (verschwunden) {
                Logger.w(LogTags.UI, "Regel-Editor: Typ $typId nicht vorhanden -> zurueck ohne Speichern")
                zurueckAktuell()
            }
        }
        // Nichts zu bearbeiten: der Pfeil bleibt, damit niemand auf einer leeren Seite festsitzt.
        Scaffold(topBar = { SimpleBackTopAppBar(title = "", onNavigateBack = onNavigateBack) }) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues))
        }
        return
    }
    RegelEditor(ruleId, RegelEditorZiel.Typ(typ), hueViewModel, onNavigateBack, onSaveComplete, onOrtAendern, modifier)
}

/**
 * Hue Regel-Konfiguration am EIGENEN WECKER [weckerId] (#297, SPEC E12): derselbe Editor wie am Typ, die Regel
 * wird aber an den Wecker geschrieben (ueber seine Kennung) und der Rueckweg fuehrt auf seine Seite. [zustand] ist
 * die Liste der eigenen Wecker; solange sie nicht gelesen ist oder den Wecker nicht kennt, gibt es nichts zu
 * bearbeiten - ist er gelesen und weg (geloescht, Import), geht es ohne Speichern zurueck.
 */
@Composable
internal fun HueRuleConfigScreenEigenerWecker(
    ruleId: String?,
    weckerId: String,
    zustand: EigeneWeckerUiState,
    hueViewModel: HueViewModel,
    onNavigateBack: () -> Unit,
    onSaveComplete: () -> Unit,
    onOrtAendern: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stand = EigenerWeckerSeiteLogik.stand(zustand.liste, weckerId)
    if (stand !is SeitenStand.Da) {
        val verschwunden = stand == SeitenStand.Verschwunden
        val zurueckAktuell by rememberUpdatedState(onNavigateBack)
        LaunchedEffect(verschwunden) {
            if (verschwunden) {
                Logger.w(LogTags.UI, "Regel-Editor: Wecker $weckerId nicht vorhanden -> zurueck ohne Speichern")
                zurueckAktuell()
            }
        }
        Scaffold(topBar = { SimpleBackTopAppBar(title = "", onNavigateBack = onNavigateBack) }) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues))
        }
        return
    }
    RegelEditor(ruleId, RegelEditorZiel.Wecker(stand.wecker), hueViewModel, onNavigateBack, onSaveComplete, onOrtAendern, modifier)
}

/**
 * Der Editor: Verdrahtung des Formulars. Der gesamte Formularzustand liegt in EINEM [HueRuleFormState] (siehe
 * dort, warum das kein Selbstzweck ist), der Umbau von und zu einer Regel in dessen reinen Funktionen
 * `toRule`/`toFormState`/`validate`. Die Karten liegen im Unterpaket `cards/`, geteilte Hilfen in
 * `HueRuleConfigHelpers.kt`. Welche Karten sichtbar sind, entscheidet allein [HueRuleFormState.modus] - die drei
 * Betriebsarten schliessen sich aus, und der Umschalter dafuer ist die [RuleModeCard].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegelEditor(
    ruleId: String?,
    ziel: RegelEditorZiel,
    hueViewModel: HueViewModel,
    onNavigateBack: () -> Unit,
    onSaveComplete: () -> Unit,
    onOrtAendern: () -> Unit,
    modifier: Modifier
) {
    val uiState by hueViewModel.uiState.collectAsStateWithLifecycle()
    val toastContext = LocalContext.current

    // Surfaces one-shot messages from the ViewModel (e.g. the "Auto-Aus verkürzt" hint after
    // "Regel testen") as a Toast.
    LaunchedEffect(hueViewModel) {
        hueViewModel.userMessages.collect { message ->
            Toast.makeText(toastContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    // DER gesamte Formularzustand, in einem einzigen rememberSaveable.
    //
    // rememberSaveable und NICHT remember: MainActivity ist weder auf eine Orientierung
    // festgenagelt (kein screenOrientation) noch faengt sie Konfigurationswechsel ab (kein
    // configChanges) - jede Rotation zerstoert die Activity und baut sie neu auf. Mit `remember`
    // waeren alle Eingaben kommentarlos weg, sobald das Geraet beim Tippen gedreht oder abgelegt
    // wird - ebenso bei Prozesstod im Hintergrund und bei "Aktivitaeten nicht behalten".
    var form by rememberSaveable(stateSaver = HueRuleFormStateSaver) {
        // Die Vorbelegung am Typ ist der STARTWERT, kein Effekt: nach Drehen oder der Rueckkehr
        // vom Standort bleibt die Eingabe.
        mutableStateOf(ziel.anfangsFormular(neueRegel = ruleId == null))
    }
    // So lesen Anzeige, Vorschau, Tageslicht, Test und Speichern das Formular (Regeln: RegelEditorZiel.gelesen).
    fun gelesen(): HueRuleFormState = ziel.gelesen(form)
    val angezeigt = gelesen()
    // EINE id je Editor-Sitzung: ein zweiter Tipp auf "Speichern" legt keine zweite Regel an.
    val neueRegelId = rememberSaveable { HueScheduleRule.generateId() }
    val listenZustand = rememberLazyListState()
    // Bei einem Fehlschlag bleibt der Editor offen - die Meldung steht oben in der Liste.
    LaunchedEffect(uiState.error) {
        if (uiState.error != null) listenZustand.animateScrollToItem(0)
    }

    // Merkt sich, fuer welche Regel das Formular schon einmal aus der gespeicherten Regel gefuellt
    // wurde - und muss deshalb selbst saveable sein. Ohne diesen Waechter waere das
    // rememberSaveable oben wirkungslos: Nach einer Rotation laedt LaunchedEffect(ruleId) die
    // Regel erneut, und der LaunchedEffect(uiState.editingRule) darunter wuerde die gerade
    // wiederhergestellten, ungespeicherten Eingaben mit den ALTEN Werten ueberschreiben.
    var initializedForRuleId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(ruleId) {
        if (ruleId != null) ziel.ladeRegel(hueViewModel, ruleId) else hueViewModel.clearEditingRule()
    }

    // Ziele laden, wenn der Bildschirm oeffnet (nur, wenn noch nichts da ist).
    LaunchedEffect(Unit) {
        val ziele = uiState.lightTargets
        if (ziele.lights.isEmpty() && ziele.groups.isEmpty() && ziele.scenes.isEmpty()) {
            hueViewModel.refreshLightTargets()
        }
    }

    LaunchedEffect(uiState.editingRule) {
        uiState.editingRule?.let { rule ->
            if (initializedForRuleId == rule.id) return@LaunchedEffect
            initializedForRuleId = rule.id
            form = rule.toFormState()
        }
    }

    DisposableEffect(Unit) {
        onDispose { hueViewModel.clearEditingRule() }
    }

    // Tageslicht (#140): Ort beim Oeffnen, bei jedem Fortsetzen UND bei jeder Aenderung neu lesen,
    // solange der Editor sichtbar ist - er kann sich auf dem Ort-Bildschirm, in den Einstellungen
    // oder durch eine noch laufende Standortabfrage (schreibt evtl. erst nach dem Zurueck)
    // geaendert haben. Der Wecker-Bestand wird nur gelesen, solange dieser Editor ihn abonniert.
    val tageslichtScope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        val beobachtung = tageslichtScope.launch { hueViewModel.verfolgeTageslichtStand() }
        onPauseOrDispose { beobachtung.cancel() }
    }
    val tageslichtStand by hueViewModel.tageslichtStand.collectAsStateWithLifecycle()
    val wecker by hueViewModel.weckerFuerTageslicht.collectAsStateWithLifecycle()
    // tageslichtStand als Schluessel: er wird bei jedem Fortsetzen neu geladen, damit rechnet auch
    // "jetzt" neu - sonst nennte die Zeile nach langer Pause einen schon verstrichenen Wecker.
    val naechsteWeckzeit = remember(wecker, angezeigt.shiftPattern, tageslichtStand) {
        ziel.naechsteWeckzeit(hueViewModel, angezeigt)
    }
    // EINMAL hergeleitet, an Tageslicht-Karte und Zusammenfassung gereicht.
    val tageslichtZeile = tageslichtUrteil(naechsteWeckzeit, tageslichtStand, form.hellAb)
        ?.let { tageslichtUrteilText(it) }
    val ortText = ortBeschreibung(tageslichtStand)
    // #143: Zeile fuer "Auto-Aus spaetestens bei Tageslicht", gleiche Weckzeit wie oben.
    // Ueber `angezeigt`, nicht `form`: die Rampendauer in der Rechnung haengt an `startBeforeAlarm`.
    val autoAusZeile = angezeigt.autoAusUrteil(naechsteWeckzeit, tageslichtStand)?.let { autoAusUrteilText(it) }

    fun baueRegel(id: String): HueScheduleRule = gelesen().toRule(
        id = id,
        lightNames = uiState.lightTargets.lights.associate { it.id to it.name },
        groupNames = uiState.lightTargets.groups.associate { it.id to it.name },
        // Rueckfall: siehe toRule(@param storedNames)
        storedNames = uiState.editingRule?.lightActions
            ?.mapNotNull { action -> action.targetName?.let { action.targetId to it } }
            ?.toMap()
            .orEmpty()
    )

    // Der Regeltest schaltet echte Lampen und braucht deshalb ab Android 17 den lokalen
    // Netzwerkzugriff. Ohne dieses Tor scheiterte er mit einer generischen Netzwerkmeldung, ohne
    // dass je der Systemdialog erschien. Die Testregel wird bewusst ERST HIER gebaut, aus dem
    // aktuellen Formularzustand: Der ist rememberSaveable, ueberlebt also den Activity-Neuaufbau
    // waehrend des Dialogs - eine vorher gebaute Regel waere danach weg.
    // Vor dem Tor aufgeloest: der Rueckfallname wird im Callback gebraucht, und dort ist
    // stringResource nicht erlaubt.
    val testRegelName = stringResource(R.string.hue_preview_test_rule_name)

    val gate = rememberLocalNetworkPermissionGate<HueRuleConfigNetzAktion>(
        onMessage = { hueViewModel.setError(it) }
    ) { _, _ ->
        val testRule = baueRegel("test_${System.currentTimeMillis()}")
            .copy(name = form.name.ifBlank { testRegelName })
        hueViewModel.testRuleExecution(testRule)
    }

    // Nur die nicht zuordenbaren Ziele DIESER Regel. Bei einer neuen Regel gibt es keine.
    val unresolvedFuerRegel = if (ruleId == null) emptyList()
    else uiState.unresolvedTargets.filter { it.ruleId == ruleId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(if (ruleId != null) R.string.hue_editor_title_edit else R.string.hue_editor_title_new),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.hue_back))
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            if (gelesen().validate().isNotEmpty()) {
                                form = form.copy(showValidationErrors = true)
                            } else {
                                // Zurueck erst nach dem Schreiben, ein Fehlschlag bleibt hier stehen.
                                ziel.speichere(hueViewModel, baueRegel(ruleId ?: neueRegelId), onSaveComplete)
                            }
                        }
                    ) {
                        Text(stringResource(R.string.hue_save), fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            state = listenZustand,
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            uiState.error?.let { error ->
                item {
                    ErrorMessage(message = error, onDismiss = { hueViewModel.clearError() })
                }
            }

            item {
                RuleBasicInfoCard(
                    ruleName = form.name,
                    onRuleNameChange = { form = form.copy(name = it) },
                    isEnabled = form.enabled,
                    onEnabledChange = { form = form.copy(enabled = it) },
                    showValidationErrors = form.showValidationErrors
                )
            }

            // Direkt oben: die Bedingung gehoert zum "Wann", nicht zum "Was".
            item {
                TageslichtKarte(
                    wahl = form.hellAb,
                    onWahl = { form = form.copy(hellAb = it) },
                    ortText = ortText,
                    naechster = tageslichtZeile,
                    onOrtAendern = onOrtAendern
                )
            }

            item {
                RuleModeCard(
                    modus = form.modus,
                    onModusChange = { form = form.copy(modus = it) }
                )
            }

            // Ab hier haengt alles am Modus. Die drei Betriebsarten schliessen sich aus - eine
            // Szene bringt Helligkeit und Farbe selbst mit, eine Rampe erzeugt sie ueber die
            // Zeit, manuell stellt sie der Nutzer ein. Deshalb steht immer genau EIN Zielblock
            // da, statt Karten zu entkernen oder Felder auszugrauen.
            when (form.modus) {
                HueRuleModus.SZENE -> item {
                    SceneSelectionCard(
                        lightTargets = uiState.lightTargets,
                        ausgewaehlt = form.szenen,
                        onAuswahlChange = { form = form.copy(szenen = it) },
                        onRefreshTargets = { hueViewModel.refreshLightTargets(userInitiated = true) },
                        showValidationErrors = form.showValidationErrors,
                        unresolvedTargets = unresolvedFuerRegel
                    )
                }

                HueRuleModus.MANUELL -> item {
                    ManuellCard(
                        lightTargets = uiState.lightTargets,
                        selectedLightIds = form.selectedLightIds,
                        selectedGroupIds = form.selectedGroupIds,
                        onLightSelectionChange = { form = form.copy(selectedLightIds = it) },
                        onGroupSelectionChange = { form = form.copy(selectedGroupIds = it) },
                        onRefreshTargets = { hueViewModel.refreshLightTargets(userInitiated = true) },
                        showValidationErrors = form.showValidationErrors,
                        unresolvedTargets = unresolvedFuerRegel,
                        targetOn = form.on,
                        targetBrightness = form.brightness,
                        colorMode = form.colorMode,
                        colorKelvin = form.colorKelvin,
                        colorPreset = form.colorPreset,
                        onTargetOnChange = { form = form.copy(on = it) },
                        onTargetBrightnessChange = { form = form.copy(brightness = it) },
                        onColorModeChange = { form = form.copy(colorMode = it) },
                        onColorKelvinChange = { form = form.copy(colorKelvin = it) },
                        onColorPresetChange = { form = form.copy(colorPreset = it) }
                    )
                }

                HueRuleModus.SONNENAUFGANG -> item {
                    SonnenaufgangCard(
                        lightTargets = uiState.lightTargets,
                        selectedLightIds = form.selectedLightIds,
                        selectedGroupIds = form.selectedGroupIds,
                        onLightSelectionChange = { form = form.copy(selectedLightIds = it) },
                        onGroupSelectionChange = { form = form.copy(selectedGroupIds = it) },
                        onRefreshTargets = { hueViewModel.refreshLightTargets(userInitiated = true) },
                        showValidationErrors = form.showValidationErrors,
                        unresolvedTargets = unresolvedFuerRegel,
                        sunrise = angezeigt.sunrise,
                        vorabRampeMoeglich = ziel.vorabRampeMoeglich,
                        onDurationChange = { form = form.copy(sunrise = form.sunrise.copy(durationMinutes = it)) },
                        onStartKelvinChange = { form = form.copy(sunrise = form.sunrise.copy(startKelvin = it)) },
                        onEndKelvinChange = { form = form.copy(sunrise = form.sunrise.copy(endKelvin = it)) },
                        onEndBrightnessChange = { form = form.copy(sunrise = form.sunrise.copy(endBrightness = it)) },
                        onStartBeforeAlarmChange = { form = form.copy(sunrise = form.sunrise.copy(startBeforeAlarm = it)) }
                    )
                }
            }

            // Auto-Aus ist querschnittlich: es betrifft, was auch immer die Lichter angeschaltet
            // hat - die manuelle Aktion, die Rampe ODER die Szene. Deshalb eine eigene Karte
            // hinter allen dreien. Nur sichtbar, wenn die Regel ueberhaupt etwas anschaltet;
            // bei einer reinen Ausschalt-Regel gibt es nichts nachzuschalten.
            if (form.schaltetEin) {
                item {
                    AutoOffCard(
                        autoOffEnabled = form.autoOffEnabled,
                        autoOffMinutes = form.autoOffMinutes,
                        sunriseActive = form.modus == HueRuleModus.SONNENAUFGANG,
                        // Bei einer Szene trifft das Aus den GANZEN Raum, nicht nur die Lampen
                        // der Szene - es gibt keinen Gegenbefehl zu einer Szene, die einzige
                        // ehrliche Ruecknahme ist "Raum aus". Das muss dabeistehen.
                        szenenRaeume = form.szenen.map { it.groupName }
                            .takeIf { form.modus == HueRuleModus.SZENE }
                            .orEmpty(),
                        ausBeiHell = form.ausBeiHell,
                        ohneOrt = tageslichtStand?.let { it.ort == null },
                        ausBeiHellBeispiel = autoAusZeile,
                        onAutoOffEnabledChange = { form = form.copy(autoOffEnabled = it) },
                        onAutoOffMinutesChange = { form = form.copy(autoOffMinutes = it) },
                        onAusBeiHellChange = { form = form.copy(ausBeiHell = it) },
                        onOrtEinstellen = onOrtAendern
                    )
                }
            }

            item {
                RulePreviewCard(
                    form = ziel.fuerVorschau(angezeigt),
                    tageslichtZeile = tageslichtZeile,
                    onTestRule = { gate(HueRuleConfigNetzAktion.RULE_TEST) }
                )
            }
        }

        if (uiState.isLoading) {
            LoadingScreen()
        }
    }
}

/**
 * Welche Ort-Stufe gerade gilt, als kurzer Text fuer die Tageslicht-Karte; `null` = kein Ort (die
 * Karte zeigt dann "Kein Ort eingestellt – die Regel läuft immer", wie es die Laufzeit auch tut).
 *
 * Solange der Stand noch laedt, ein Auslassungszeichen statt `null`: sonst blitzte fuer einen
 * Moment der rote Kein-Ort-Hinweis auf, der nicht stimmt.
 *
 * PLZ-Stufe: [com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.Ort] traegt die Postleitzahl
 * nicht, nur den Regionsnamen - deshalb "Region München" statt "Postleitzahl 80 · München".
 */
@Composable
private fun ortBeschreibung(stand: TageslichtStand?): String? {
    if (stand == null) return "…"
    val ort = stand.ort ?: return null
    val name = ort.bezeichnung?.takeIf { it.isNotBlank() }
    return when (ort.quelle) {
        OrtQuelle.STANDORT -> stringResource(R.string.tageslicht_quelle_standort)
        OrtQuelle.PLZ -> name?.let { stringResource(R.string.tageslicht_plz_region, it) }
            ?: stringResource(R.string.tageslicht_plz)
        OrtQuelle.ZEITZONE -> name?.let { stringResource(R.string.tageslicht_quelle_zeitzone, stand.zone.id, it) }
            ?: (stringResource(R.string.tageslicht_stufe_zeitzone) + " " + stand.zone.id)
    }
}
