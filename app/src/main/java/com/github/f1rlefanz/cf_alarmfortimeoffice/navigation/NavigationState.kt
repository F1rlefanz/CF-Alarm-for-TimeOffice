package com.github.f1rlefanz.cf_alarmfortimeoffice.navigation

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.BatteryOptimizationHelper

/**
 * Navigation State für die Main App
 * Ersetzt primitive Boolean-Navigation durch typisierte sealed classes
 */
sealed class NavigationState {

    // Haupt-Screens
    data class MainContent(val selectedTab: MainTab = MainTab.HOME) : NavigationState()
    data class CalendarSelection(val returnToTab: MainTab = MainTab.HOME) : NavigationState()
    data class ShiftConfig(val returnToTab: MainTab = MainTab.WECKER) : NavigationState()
    data class EventList(val returnToTab: MainTab = MainTab.HOME) : NavigationState()

    /**
     * Die Typ-Seite (Umbau, SPEC 3.3): ein Schichttyp als eigener Bildschirm, erreichbar nur aus
     * [ShiftConfig]. Zurueck fuehrt dorthin (NavigationViewModel.rueckwegZiel), mit demselben
     * [returnToTab] - nicht auf die Uebersicht. [definitionId] ist die stabile id des Typs, nie sein
     * Name (der ist frei aenderbar). Der Entwurf liegt im Bildschirm, nicht hier.
     *
     * NEUANLAGE (#190): [vorlage] ist ein noch NICHT gespeicherter Typ, [definitionId] ist dann
     * `vorlage.id`. Die Vorlage reist hier und in keinem zweiten Speicher; gespeichert wird erst mit
     * „Erstellen“ auf der Seite. [fundCode] ist der Kalender-Code aus „Im Kalender gefunden“, aus dem
     * die Vorlage entstand (`null` beim „+“ der Liste): er bestimmt Banner und Schreibweg.
     *
     * [sitzung] (#252): Schluessel, unter dem MainScreen den ungespeicherten Entwurf haelt
     * ([typEntwurfSchluessel]). Jedes frische Oeffnen bekommt vom NavigationViewModel eine neue; der
     * Ausflug in den Regel-Editor kehrt mit DERSELBEN zurueck, der Entwurf bleibt.
     */
    data class TypSeite(
        val definitionId: String,
        val returnToTab: MainTab = MainTab.SETTINGS,
        val vorlage: ShiftDefinition? = null,
        val fundCode: String? = null,
        val sitzung: Long = 0
    ) : NavigationState()

    /**
     * Die Typ-Seite der festen Zeile „Ohne Kalendereintrag“ (#191, SPEC E5/3.3 Punkt 2), erreichbar nur
     * aus [ShiftConfig]. Ein eigener Zustand statt einer [TypSeite] mit Kennung: die feste Zeile ist kein
     * Eintrag in `definitions`, hat also keine `id`, keinen Entwurf und kein „Speichern“ - ihre Wahl
     * schreibt beim Tippen. Zurueck fuehrt in die Typ-Liste (NavigationViewModel.rueckwegZiel).
     */
    data class OhneEintragSeite(val returnToTab: MainTab = MainTab.SETTINGS) : NavigationState()

    /**
     * Die Seite eines eigenen Weckers (Umbau Etappe 6, #296): Name, Termin, Weckzeit, „Bildschirm dimmen“ und
     * „Nicht stoeren“ eines Weckers OHNE Schicht, erreichbar aus der Liste im Bereich Wecker. Zurueck fuehrt
     * dorthin zurueck ([returnToTab], Standard WECKER) - ausdruecklich in `rueckwegZiel`, nicht ueber `else`.
     * [weckerId] ist die stabile Kennung des Weckers, nie sein Name.
     *
     * [sitzung] wie an der [TypSeite]: Schluessel, unter dem MainScreen den ungespeicherten Entwurf haelt
     * ([eigenerWeckerEntwurfSchluessel]); jedes frische Oeffnen bekommt vom NavigationViewModel eine neue.
     * Gehoert NICHT zum Typ-Bereich ([imTypBereich]): die Typ-Liste ist hier nicht im Spiel.
     */
    data class EigenerWeckerSeite(
        val weckerId: String,
        val returnToTab: MainTab = MainTab.WECKER,
        val sitzung: Long = 0
    ) : NavigationState()

    // Onboarding-Screens
    data class BatteryExemption(val returnToTab: MainTab = MainTab.HOME) : NavigationState()
    data class UnusedAppRestrictions(val returnToTab: MainTab = MainTab.HOME) : NavigationState()
    data class TimeOfficeHealthCheck(val returnToTab: MainTab = MainTab.HOME) : NavigationState()
    data class OEMWarning(
        val oemType: BatteryOptimizationHelper.OEMType,
        val returnToTab: MainTab = MainTab.HOME
    ) : NavigationState()

    // Hue-Screens
    // Der Regel-Editor oeffnet nur von einer Typ-Seite (#252, #255, SPEC E8): [zurueckZu] ist genau
    // diese Seite samt sitzung. Dorthin fuehren Zurueck und Speichern, und ihr Entwurf bleibt solange
    // abgelegt. Gesetzt nur von NavigationAction.NavigateToTypLichtregel. Aufgeloest wird der Rueckweg
    // an genau EINER Stelle, NavigationViewModel.navigateBackFrom().
    //
    // sitzung (#140): Schluessel des SaveableStateProvider in MainScreen. Jedes frische Oeffnen
    // bekommt vom NavigationViewModel eine neue (frisches Formular); der Umweg ueber
    // OrtFuerTageslicht kehrt mit DERSELBEN zurueck (Eingabe bleibt). Siehe editorFormularSchluessel.
    data class HueRuleConfig(
        val zurueckZu: TypSeite,
        val ruleId: String? = null,
        val sitzung: Long = 0
    ) : NavigationState() {
        /** Der Typ, an dem die Regel haengt: der der Seite, aus der der Editor kam. */
        val typId: String get() = zurueckZu.definitionId
    }
    data class HueSettings(val returnToTab: MainTab = MainTab.HUE) : NavigationState()

    // DND-Screen (kein eigener Bottom-Tab, erreichbar ueber Settings)
    data class DndSettings(val returnToTab: MainTab = MainTab.SETTINGS) : NavigationState()

    /** Ort fuer Tageslicht - zwei Einstiege (Einstellungen, Hue-Regel-Editor). Der Rueckweg traegt
     *  den GENAUEN Herkunftszustand: aus
     *  dem Editor fuehrt Zurueck in DENSELBEN Editor, samt `sitzung` - nur so findet MainScreen
     *  dessen ungespeichertes Formular wieder. */
    data class OrtFuerTageslicht(
        val zurueckZu: NavigationState = MainContent(MainTab.SETTINGS)
    ) : NavigationState()
}

/**
 * Schluessel, unter dem MainScreen das Formular des Regel-Editors im SaveableStateHolder
 * ablegt - oder `null`, wenn [this] kein Editor ist. Der Ort-Bildschirm traegt den Schluessel
 * des Editors, aus dem er geoeffnet wurde: solange der Nutzer dort ist, gehoert das Formular
 * noch zur laufenden Bearbeitung.
 */
fun NavigationState.editorFormularSchluessel(): String? = when (this) {
    is NavigationState.HueRuleConfig -> "hue-$sitzung"
    is NavigationState.OrtFuerTageslicht -> zurueckZu.editorFormularSchluessel()
    else -> null
}

/**
 * Der Formular-Schluessel, den der Wechsel [vorher] -> [jetzt] endgueltig verwaist, oder `null`.
 * Verwaist ist er, sobald der neue Zustand nicht mehr zu derselben Bearbeitung gehoert: Editor
 * -> Liste/Tab, Ort -> irgendwo anders als zurueck in seinen Editor, oder ein frisch geoeffneter
 * Editor (neue sitzung). Der Umweg Editor -> Ort -> Editor behaelt ihn.
 */
fun verworfenesEditorFormular(vorher: NavigationState?, jetzt: NavigationState): String? {
    val alt = vorher?.editorFormularSchluessel() ?: return null
    return if (alt == jetzt.editorFormularSchluessel()) null else alt
}

/**
 * Schluessel, unter dem MainScreen den ungespeicherten Entwurf der Typ-Seite ablegt - oder `null`,
 * wenn zu [this] keine Typ-Seite gehoert. Der Regel-Editor am Typ und der Ort-Bildschirm daraus
 * tragen den Schluessel der Seite, aus der sie kamen (#252): solange der Nutzer dort ist, wird der
 * Entwurf noch gebraucht.
 */
fun NavigationState.typEntwurfSchluessel(): String? = when (this) {
    is NavigationState.TypSeite -> "typ-$sitzung"
    is NavigationState.HueRuleConfig -> zurueckZu.typEntwurfSchluessel()
    is NavigationState.OrtFuerTageslicht -> zurueckZu.typEntwurfSchluessel()
    else -> null
}

/**
 * Schluessel, unter dem MainScreen den ungespeicherten Entwurf der Seite eines eigenen Weckers ablegt (#296) -
 * oder `null`. Bewusst NICHT in [typEntwurfSchluessel]: sonst waere die Seite ueber [imTypBereich] Teil des
 * Typ-Bereichs.
 */
fun NavigationState.eigenerWeckerEntwurfSchluessel(): String? =
    (this as? NavigationState.EigenerWeckerSeite)?.let { "eigener-wecker-${it.sitzung}" }

/**
 * Alles, was der Wechsel [vorher] -> [jetzt] in der Ablage endgueltig verwaist: das Formular des
 * Regel-Editors ([verworfenesEditorFormular]), der Entwurf der Typ-Seite und der der Seite eines
 * eigenen Weckers.
 */
fun verworfeneAblagen(vorher: NavigationState?, jetzt: NavigationState): List<String> = listOfNotNull(
    verworfenesEditorFormular(vorher, jetzt),
    vorher?.typEntwurfSchluessel()?.takeIf { it != jetzt.typEntwurfSchluessel() },
    vorher?.eigenerWeckerEntwurfSchluessel()?.takeIf { it != jetzt.eigenerWeckerEntwurfSchluessel() }
)

/**
 * Gehoert [this] zum Typ-Bereich - Liste, Typ-Seiten und die Ausfluege aus ihnen (Regel-Editor am
 * Typ, Ort daraus)? Solange bleibt der Scroll-Stand der Typ-Liste erhalten.
 */
fun NavigationState.imTypBereich(): Boolean =
    this is NavigationState.ShiftConfig ||
        this is NavigationState.OhneEintragSeite ||
        typEntwurfSchluessel() != null

enum class MainTab {
    HOME, WECKER, STATUS, SETTINGS, HUE
}

fun NavigationState.isMainContent(): Boolean = this is NavigationState.MainContent
fun NavigationState.asMainContent(): NavigationState.MainContent? = this as? NavigationState.MainContent

/**
 * Navigation Actions für State-Änderungen
 */
sealed class NavigationAction {
    data class NavigateToCalendarSelection(val fromTab: MainTab = MainTab.HOME) : NavigationAction()
    data class NavigateToShiftConfig(val fromTab: MainTab = MainTab.SETTINGS) : NavigationAction()
    data class NavigateToEventList(val fromTab: MainTab = MainTab.HOME) : NavigationAction()
    data class NavigateToTypSeite(
        val definitionId: String,
        val fromTab: MainTab = MainTab.SETTINGS
    ) : NavigationAction()
    /** Die Typ-Seite fuer einen noch nicht gespeicherten Typ (#190); [fundCode] siehe [NavigationState.TypSeite]. */
    data class NavigateToNeuerTyp(
        val vorlage: ShiftDefinition,
        val fundCode: String? = null,
        val fromTab: MainTab = MainTab.SETTINGS
    ) : NavigationAction()

    /** Die Seite der festen Zeile „Ohne Kalendereintrag“ (#191). */
    data class NavigateToOhneEintragSeite(val fromTab: MainTab = MainTab.SETTINGS) : NavigationAction()

    /**
     * Der Regel-Editor fuer den Typ der Seite [herkunft] (#252, SPEC 3.3 Punkt 8); [ruleId] `null`
     * heisst neue Regel. [herkunft] ist der GERENDERTE Zustand der Typ-Seite.
     */
    data class NavigateToTypLichtregel(
        val herkunft: NavigationState.TypSeite,
        val ruleId: String? = null
    ) : NavigationAction()

    /** Die Seite des eigenen Weckers [weckerId] (#296), aus der Liste im Bereich Wecker. */
    data class NavigateToEigenerWecker(
        val weckerId: String,
        val fromTab: MainTab = MainTab.WECKER
    ) : NavigationAction()

    // Onboarding Navigation Actions
    data class NavigateToBatteryExemption(val fromTab: MainTab = MainTab.HOME) : NavigationAction()
    data class NavigateToUnusedAppRestrictions(val fromTab: MainTab = MainTab.HOME) : NavigationAction()
    data class NavigateToTimeOfficeHealthCheck(val fromTab: MainTab = MainTab.HOME) : NavigationAction()
    data class NavigateToOEMWarning(
        val oemType: BatteryOptimizationHelper.OEMType,
        val fromTab: MainTab = MainTab.HOME
    ) : NavigationAction()
    
    // Hue Navigation Actions
    data class NavigateToHueSettings(val fromTab: MainTab = MainTab.HUE) : NavigationAction()

    // DND Navigation Action
    data class NavigateToDndSettings(val fromTab: MainTab = MainTab.SETTINGS) : NavigationAction()

    // Ort fuer Tageslicht (#140): zurueckZu ist der genaue Herkunftszustand
    data class NavigateToOrtFuerTageslicht(val zurueckZu: NavigationState) : NavigationAction()

    object NavigateBackToMain : NavigationAction()
    data class NavigateToMainWithTab(val tab: MainTab) : NavigationAction()
    data class ChangeTab(val tab: MainTab) : NavigationAction()
}
