package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueScheduleRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.UnresolvedReason
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.UnresolvedRuleTarget
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.GateEinstieg
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.GateLage
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.GateSchritt
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.MainTab
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.NavigationAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.NavigationState
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.editorFormularSchluessel
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.eigenerWeckerEntwurfSchluessel
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.imTypBereich
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.naechsterGateSchritt
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.typEntwurfSchluessel
import com.github.f1rlefanz.cf_alarmfortimeoffice.navigation.verworfeneAblagen
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.BatteryOptimizationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/**
 * NavigationViewModel hat keine injizierten Dependencies (kein Context/DataStore) - reine,
 * direkt testbare State-Machine-Logik. Deckt drei Bereiche ab:
 *  - handleNavigationAction(): jede NavigationAction erzeugt den erwarteten NavigationState,
 *    inkl. NavigateBackToMain, das den returnToTab aus dem jeweiligen Ausgangszustand liest.
 *  - handleAuthenticationSuccess(): Ende-zu-Ende mit der reinen Gate-Entscheidung
 *    (naechsterGateSchritt mit GateEinstieg.AUTO, siehe autoSchritt) - nur EIN Gate pro Aufruf
 *    (Reihenfolge: CalendarSelection -> BatteryExemption -> UnusedAppRestrictions ->
 *    TimeOfficeHealthCheck -> OEMWarning), und nur solange der aktuelle Zustand MainContent ist (kein
 *    Wegnavigieren aus einem bereits offenen Screen). Die Entscheidung selbst fuer ALLE
 *    Einstiege prueft OnboardingGatesTest.
 *  - navigateBackFrom()/navigateBackToMain(): der Rueckweg aus den Regel-Editoren.
 */
class NavigationViewModelTest {

    private fun newViewModel() = NavigationViewModel()

    /**
     * Die fuenf Groessen, die handleAuthenticationSuccess() frueher einzeln bekam - jetzt ueber
     * dieselbe reine Entscheidung, die MainScreen auf dem automatischen Weg nimmt. Die Namen
     * bleiben, damit die Regressionsfaelle unten wortgleich lesbar sind.
     */
    private fun autoSchritt(
        hasSelectedCalendars: Boolean,
        hasBatteryExemption: Boolean,
        batteryPromptDismissed: Boolean,
        needsUnusedAppRestrictionsPrompt: Boolean,
        needsTimeOfficeHealthPrompt: Boolean
    ): GateSchritt = naechsterGateSchritt(
        GateLage(
            kalenderGewaehlt = hasSelectedCalendars,
            akkuAusnahme = hasBatteryExemption,
            akkuAbgelehnt = batteryPromptDismissed,
            unusedNoetig = needsUnusedAppRestrictionsPrompt,
            timeOfficeNoetig = needsTimeOfficeHealthPrompt
        ),
        GateEinstieg.AUTO
    )

    // ---- handleNavigationAction --------------------------------------------------------

    @Test
    fun `NavigateToCalendarSelection setzt CalendarSelection mit korrektem returnToTab`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToCalendarSelection(MainTab.STATUS))
        assertEquals(NavigationState.CalendarSelection(MainTab.STATUS), vm.navigationState.value)
    }

    @Test
    fun `Schichttypen aus den Einstellungen fuehren per Zurueck wieder zu den Einstellungen`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToShiftConfig(MainTab.SETTINGS))
        assertEquals(NavigationState.ShiftConfig(MainTab.SETTINGS), vm.navigationState.value)
        vm.navigateBackToMain()
        assertEquals(NavigationState.MainContent(MainTab.SETTINGS), vm.navigationState.value)
    }

    @Test
    fun `NavigateToShiftConfig setzt ShiftConfig`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToShiftConfig(MainTab.WECKER))
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `NavigateToTimeOfficeHealthCheck setzt TimeOfficeHealthCheck`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToTimeOfficeHealthCheck(MainTab.HOME))
        assertEquals(NavigationState.TimeOfficeHealthCheck(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `NavigateToOEMWarning setzt OEMWarning mit oemType und returnToTab`() {
        val vm = newViewModel()
        vm.handleNavigationAction(
            NavigationAction.NavigateToOEMWarning(BatteryOptimizationHelper.OEMType.XIAOMI, MainTab.SETTINGS)
        )
        assertEquals(
            NavigationState.OEMWarning(BatteryOptimizationHelper.OEMType.XIAOMI, MainTab.SETTINGS),
            vm.navigationState.value
        )
    }

    @Test
    fun `NavigateBackToMain aus TimeOfficeHealthCheck kehrt zum gespeicherten returnToTab zurueck`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToTimeOfficeHealthCheck(MainTab.STATUS))
        vm.handleNavigationAction(NavigationAction.NavigateBackToMain)
        assertEquals(NavigationState.MainContent(MainTab.STATUS), vm.navigationState.value)
    }

    @Test
    fun `NavigateBackToMain ohne bekannten returnToTab faellt auf HOME zurueck`() {
        val vm = newViewModel()
        // MainContent selbst hat keinen returnToTab-Zweig im when -> else-Fallback greift.
        vm.handleNavigationAction(NavigationAction.NavigateBackToMain)
        assertEquals(NavigationState.MainContent(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `ChangeTab wechselt den Tab wenn im MainContent`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.ChangeTab(MainTab.HUE))
        assertEquals(NavigationState.MainContent(MainTab.HUE), vm.navigationState.value)
    }

    @Test
    fun `ChangeTab wird ignoriert wenn nicht im MainContent`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToShiftConfig(MainTab.WECKER))
        vm.handleNavigationAction(NavigationAction.ChangeTab(MainTab.HUE))
        // Bleibt im ShiftConfig-Screen, der Tab-Wechsel-Versuch aendert nichts.
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    // ---- handleAuthenticationSuccess: Gate-Reihenfolge & Exklusivitaet -------------------

    @Test
    fun `keine Kalender ausgewaehlt fuehrt zu CalendarSelection`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = false,
            hasBatteryExemption = false,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = false
        ))
        assertEquals(NavigationState.CalendarSelection(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Kalender vorhanden aber keine Akku-Ausnahme und nicht dismissed fuehrt zu BatteryExemption`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = false
        ))
        assertEquals(NavigationState.BatteryExemption(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Akku-Prompt dismissed unterdrueckt BatteryExemption-Zweig`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,
            batteryPromptDismissed = true,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = false
        ))
        // Kein Zweig trifft, weil hier auch die beiden nachfolgenden Gates nichts wollen ->
        // Zustand bleibt unveraendert MainContent(HOME).
        assertEquals(NavigationState.MainContent(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Akku-Prompt dismissed OHNE Ausnahme laesst die nachfolgenden Gates trotzdem feuern`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,   // Ausnahme NICHT erteilt
            batteryPromptDismissed = true, // ...aber mit "Spaeter" erledigt
            needsUnusedAppRestrictionsPrompt = true,
            needsTimeOfficeHealthPrompt = false
        ))
        // REGRESSION: Zweig 3 und 4 verlangten frueher beide hasBatteryExemption. Wer "Spaeter"
        // tippte, fiel damit aus JEDEM Zweig heraus (Zweig 2 durch das Dismissed-Flag, Zweig 3/4
        // durch die fehlende Ausnahme) - der Schritt "App bei Nichtnutzung pausieren" wurde ihm
        // NIE angeboten, obwohl genau dieser Android-Schalter die App am 20.07.2026 nachweislich
        // force-gestoppt und dabei alle AlarmManager-Alarme geloescht hat. Das Akku-Gate
        // abzulehnen ist eine Aussage ueber die Akku-Ausnahme, keine ueber die unabhaengigen
        // Gates dahinter.
        assertEquals(NavigationState.UnusedAppRestrictions(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Akku-Prompt dismissed OHNE Ausnahme laesst auch das TimeOffice-Gate feuern`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,
            batteryPromptDismissed = true,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = true
        ))
        assertEquals(NavigationState.TimeOfficeHealthCheck(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `offenes Akku-Gate hat weiterhin Vorrang vor den nachfolgenden Gates`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,
            batteryPromptDismissed = false, // noch NICHT erledigt
            needsUnusedAppRestrictionsPrompt = true,
            needsTimeOfficeHealthPrompt = true
        ))
        // Die Kette bleibt eine Kette: solange das Akku-Gate offen ist, kommt es zuerst.
        assertEquals(NavigationState.BatteryExemption(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Batterie ok aber Unused-App-Restrictions noetig fuehrt zu UnusedAppRestrictions`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = true,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = true,
            needsTimeOfficeHealthPrompt = true
        ))
        // UnusedAppRestrictions-Zweig kommt VOR dem TimeOffice-Zweig - obwohl beide Flags true
        // sind, darf nur der erste feuern.
        assertEquals(NavigationState.UnusedAppRestrictions(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `alle frueheren Gates erledigt und TimeOffice-Check noetig fuehrt zu TimeOfficeHealthCheck`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = true,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = true
        ))
        assertEquals(NavigationState.TimeOfficeHealthCheck(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Bestandsnutzer der frueheren Gates schon vor dem Feature durchlaufen hat erreicht TimeOfficeHealthCheck`() {
        // Regression fuer den gemeldeten Bug: ein Nutzer, der Battery+UnusedAppRestrictions
        // schon lange erledigt hat, muss trotzdem ueber handleAuthenticationSuccess() (nicht nur
        // proceedPastGates()) den TimeOffice-Check erreichen.
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = true,
            batteryPromptDismissed = true,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = true
        ))
        assertEquals(NavigationState.TimeOfficeHealthCheck(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `alle Gates erledigt fuehrt zu keiner Auto-Navigation`() {
        val vm = newViewModel()
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = true,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = false
        ))
        assertEquals(NavigationState.MainContent(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `Auto-Navigation greift nicht wenn bereits in einem Unterscreen`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToShiftConfig(MainTab.WECKER))
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = true,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = true
        ))
        // isMainContent()-Guard in jedem Zweig verhindert das Wegnavigieren aus einem bereits
        // offenen Screen (z.B. waehrend der Nutzer manuell im ShiftConfig ist).
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `TimeOffice-Gate feuert nicht, solange das Akku-Gate noch offen ist`() {
        val vm = newViewModel()
        // Diese Pruefung hielt frueher das GEGENTEIL fest ("loest nichts aus" bei
        // batteryPromptDismissed = true) und schrieb damit einen Fehler als gewollt fest. Ihre
        // Begruendung war nachweislich falsch: MainScreen berechnete needsTimeOfficeHealthPrompt
        // nie mit einer Akku-Bedingung, lieferte genau diese Kombination also sehr wohl - und
        // dann fiel der Nutzer aus jedem Zweig heraus. Richtig ist die Kette: nur ein OFFENES
        // Akku-Gate hat Vorrang, ein mit "Spaeter" erledigtes nicht (siehe die Tests oben).
        vm.handleAuthenticationSuccess(autoSchritt(
            hasSelectedCalendars = true,
            hasBatteryExemption = false,
            batteryPromptDismissed = false,
            needsUnusedAppRestrictionsPrompt = false,
            needsTimeOfficeHealthPrompt = true
        ))
        assertEquals(NavigationState.BatteryExemption(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `handleAuthenticationSuccess ignoriert Fertig und Nichts und meldet keine Navigation`() {
        val vm = newViewModel()
        assertFalse(vm.handleAuthenticationSuccess(GateSchritt.Fertig))
        assertFalse(vm.handleAuthenticationSuccess(GateSchritt.Nichts))
        assertEquals(NavigationState.MainContent(MainTab.HOME), vm.navigationState.value)
    }

    @Test
    fun `alle Gates erledigt und OEM-Hinweis faellig fuehrt auf dem automatischen Weg zum OEM-Screen`() {
        // Issue #132, Schritt 2: vorher gab es den OEM-Hinweis nur auf den aktiven Wegen - wer
        // ein Gate mit "Spaeter" verlassen hatte, sah ihn nie. Der Rueckgabewert sagt MainScreen,
        // dass es den "gezeigt"-Merker jetzt schreiben darf.
        val vm = newViewModel()
        val schritt = naechsterGateSchritt(
            GateLage(akkuAbgelehnt = true, oemFaellig = BatteryOptimizationHelper.OEMType.XIAOMI),
            GateEinstieg.AUTO
        )
        assertTrue(vm.handleAuthenticationSuccess(schritt))
        assertEquals(
            NavigationState.OEMWarning(BatteryOptimizationHelper.OEMType.XIAOMI, MainTab.HOME),
            vm.navigationState.value
        )
    }

    @Test
    fun `OEM-Hinweis wird aus einem offenen Unterscreen nicht angesteuert und meldet keine Navigation`() {
        // Sonst schriebe MainScreen den "gezeigt"-Merker fuer einen Hinweis, den niemand sah -
        // und er kaeme nie wieder.
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToShiftConfig(MainTab.WECKER))
        assertFalse(vm.handleAuthenticationSuccess(GateSchritt.Oem(BatteryOptimizationHelper.OEMType.XIAOMI)))
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `handleAuthenticationSuccess meldet eine Gate-Navigation mit true`() {
        val vm = newViewModel()
        assertTrue(vm.handleAuthenticationSuccess(GateSchritt.Unused))
        assertEquals(NavigationState.UnusedAppRestrictions(MainTab.HOME), vm.navigationState.value)
    }

    // ---- Typ-Seite (Umbau #187) ---------------------------------------------------------

    /** Die Typ-Seite ohne ihre sitzung (#252: bei jedem Oeffnen neu, eigener Test unten). */
    private fun ohneSitzung(state: NavigationState) = (state as NavigationState.TypSeite).copy(sitzung = 0)

    @Test
    fun `NavigateToTypSeite setzt TypSeite mit id und Herkunftstab`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToTypSeite("typ-1", MainTab.WECKER))
        assertEquals(NavigationState.TypSeite("typ-1", MainTab.WECKER), ohneSitzung(vm.navigationState.value))
    }

    @Test
    fun `Zurueck aus der Typ-Seite fuehrt zur Typ-Liste und von dort zum Tab - nie still auf HOME`() {
        // Ohne den Zweig in rueckwegZiel faellt TypSeite in den else-Zweig und landet auf HOME;
        // der Compiler meldet das nicht. Die Kette prueft beide Stufen mit einem Tab, der NICHT
        // der Default ist (SETTINGS ist Default der Typ-Seite, WECKER nicht).
        val vm = newViewModel()
        vm.navigateToShiftConfig(MainTab.WECKER)
        vm.navigateToTypSeite("typ-1", MainTab.WECKER)

        vm.navigateBackToMain()
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)

        vm.navigateBackToMain()
        assertEquals(NavigationState.MainContent(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `navigateBackFrom mit dem gerenderten TypSeite-Zustand ist idempotent`() {
        // BackHandler, Zurueck-Pfeil, Speichern und "Verwerfen" rufen alle navigateBackFrom(state)
        // mit dem GERENDERTEN Zustand: ein zweiter Tipp springt nicht von der Liste weiter nach Main.
        val vm = newViewModel()
        vm.navigateToTypSeite("typ-1", MainTab.STATUS)
        val gerendert = vm.navigationState.value
        vm.navigateBackFrom(gerendert)
        vm.navigateBackFrom(gerendert)
        assertEquals(NavigationState.ShiftConfig(MainTab.STATUS), vm.navigationState.value)
    }

    // ---- Neuanlage ueber die Typ-Seite (Umbau #190) -------------------------------------------

    private val vorlage = ShiftDefinition(id = "neu-1", name = "AD1", keywords = listOf("AD1"), alarmTime = LocalTime.of(6, 0))

    @Test
    fun `NavigateToNeuerTyp traegt Vorlage, Fund-Code und Herkunftstab - id ist die der Vorlage`() {
        // Die Vorlage reist im NavigationState und nirgends sonst (Festlegung des Betreuers).
        val vm = newViewModel()
        vm.navigateToNeuerTyp(vorlage, "AD1", MainTab.WECKER)
        assertEquals(NavigationState.TypSeite("neu-1", MainTab.WECKER, vorlage, "AD1"), ohneSitzung(vm.navigationState.value))

        // Das „+“ der Liste hat keinen Fund-Code.
        vm.navigateToNeuerTyp(vorlage, fromTab = MainTab.WECKER)
        assertEquals(null, (vm.navigationState.value as NavigationState.TypSeite).fundCode)
    }

    @Test
    fun `Zurueck aus einer Neuanlage fuehrt zur Typ-Liste - nicht auf HOME und nicht in einen Typ`() {
        val vm = newViewModel()
        vm.navigateToShiftConfig(MainTab.WECKER)
        vm.navigateToNeuerTyp(vorlage, "AD1", MainTab.WECKER)

        vm.navigateBackFrom(vm.navigationState.value)

        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    // ---- Die feste Zeile „Ohne Kalendereintrag“ als Seite (Umbau #191) ---------------------------

    @Test
    fun `NavigateToOhneEintragSeite setzt die Seite der festen Zeile mit dem Herkunftstab`() {
        val vm = newViewModel()
        vm.handleNavigationAction(NavigationAction.NavigateToOhneEintragSeite(MainTab.WECKER))
        assertEquals(NavigationState.OhneEintragSeite(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `Zurueck aus der festen Seite fuehrt zur Typ-Liste und von dort zum Tab - nie auf die Uebersicht`() {
        // Ohne den Zweig in rueckwegZiel faellt der neue Zustand in den else-Zweig und landet auf HOME;
        // der Compiler meldet das nicht. WECKER ist nicht der Default (SETTINGS), HOME ist die Falle.
        val vm = newViewModel()
        vm.navigateToShiftConfig(MainTab.WECKER)
        vm.navigateToOhneEintragSeite(MainTab.WECKER)

        vm.navigateBackFrom(vm.navigationState.value)
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)

        vm.navigateBackFrom(vm.navigationState.value)
        assertEquals(NavigationState.MainContent(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `Typ oeffnen von der festen Seite zeigt dessen Typ-Seite, Zurueck fuehrt zur Liste - nicht zur Uebersicht`() {
        // „<Name> oeffnen“ ist navigateToTypSeite mit der id des gewaehlten Typs, aus dem Tab der Seite.
        // Der Rueckweg ist der einer gewoehnlichen Typ-Seite: Liste, nicht die feste Seite, nicht HOME.
        val vm = newViewModel()
        vm.navigateToOhneEintragSeite(MainTab.WECKER)

        vm.navigateToTypSeite("fruehschicht", MainTab.WECKER)
        assertEquals(NavigationState.TypSeite("fruehschicht", MainTab.WECKER), ohneSitzung(vm.navigationState.value))

        vm.navigateBackFrom(vm.navigationState.value)
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `navigateBackFrom mit dem gerenderten Zustand der festen Seite ist idempotent`() {
        val vm = newViewModel()
        vm.navigateToOhneEintragSeite(MainTab.STATUS)
        val gerendert = vm.navigationState.value
        vm.navigateBackFrom(gerendert)
        vm.navigateBackFrom(gerendert)
        assertEquals(NavigationState.ShiftConfig(MainTab.STATUS), vm.navigationState.value)
    }

    // ---- Seite „Eigener Wecker“ (Umbau Etappe 6, #296) ------------------------------------------

    @Test
    fun `Zurueck aus der Seite Eigener Wecker fuehrt in den Bereich Wecker - nie still auf HOME`() {
        // Ohne den ausdruecklichen Zweig in rueckwegZiel faellt der neue Zustand in den else-Zweig und
        // landet auf HOME; der Compiler meldet das nicht. WECKER ist hier auch der Herkunfts-Tab.
        val vm = newViewModel()
        vm.navigateToMainWithTab(MainTab.WECKER)
        vm.navigateToEigenerWecker("wecker-1", MainTab.WECKER)

        val seite = vm.navigationState.value as NavigationState.EigenerWeckerSeite
        assertEquals("wecker-1", seite.weckerId)
        assertEquals(MainTab.WECKER, seite.returnToTab)

        vm.navigateBackFrom(seite)
        assertEquals(NavigationState.MainContent(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `Zurueck aus der Seite Eigener Wecker folgt dem Herkunfts-Tab und ist idempotent`() {
        val vm = newViewModel()
        vm.navigateToEigenerWecker("wecker-1", MainTab.STATUS)
        val gerendert = vm.navigationState.value
        vm.navigateBackFrom(gerendert)
        vm.navigateBackFrom(gerendert)
        assertEquals(NavigationState.MainContent(MainTab.STATUS), vm.navigationState.value)
    }

    @Test
    fun `jedes Oeffnen der Seite Eigener Wecker bekommt eine eigene Sitzung`() {
        val vm = newViewModel()
        vm.navigateToEigenerWecker("wecker-1")
        val erste = (vm.navigationState.value as NavigationState.EigenerWeckerSeite).sitzung
        vm.navigateBackFrom(vm.navigationState.value)
        vm.navigateToEigenerWecker("wecker-1")
        val zweite = (vm.navigationState.value as NavigationState.EigenerWeckerSeite).sitzung
        assertTrue(zweite > erste)
    }

    @Test
    fun `die Seite Eigener Wecker gehoert nicht zum Typ-Bereich - die Typ-Liste behaelt ihren Scroll-Stand nicht`() {
        val vm = newViewModel()
        vm.navigateToEigenerWecker("wecker-1")
        assertFalse(vm.navigationState.value.imTypBereich())
    }

    // ---- Regel-Editor am Typ (Umbau #252) --------------------------------------------------------

    /** Von der Typ-Liste (Tab WECKER, nicht der Default) auf die Typ-Seite „typ-x“. */
    private fun aufDerTypSeite(vm: NavigationViewModel): NavigationState.TypSeite {
        vm.navigateToShiftConfig(MainTab.WECKER)
        vm.navigateToTypSeite("typ-x", MainTab.WECKER)
        return vm.navigationState.value as NavigationState.TypSeite
    }

    @Test
    fun `Rueckweg aus dem Editor am Typ traegt die Typ-Seite samt Entwurfsschluessel - auch ueber Ort fuer Tageslicht`() {
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        val entwurf = checkNotNull(seite.typEntwurfSchluessel())

        vm.navigateToTypLichtregel(seite)
        val editor = vm.navigationState.value as NavigationState.HueRuleConfig
        assertEquals("typ-x", editor.typId)
        assertEquals(seite, editor.zurueckZu)
        assertEquals(entwurf, editor.typEntwurfSchluessel())
        assertTrue(editor.imTypBereich())
        assertEquals(emptyList<String>(), verworfeneAblagen(seite, editor))

        // Ausflug zum Ort: Entwurf der Seite UND Formular des Editors bleiben liegen.
        vm.navigateToOrtFuerTageslicht(editor)
        val ort = vm.navigationState.value
        assertEquals(entwurf, ort.typEntwurfSchluessel())
        assertTrue(ort.imTypBereich())
        assertEquals(emptyList<String>(), verworfeneAblagen(editor, ort))

        vm.navigateBackFrom(ort)
        assertEquals(editor, vm.navigationState.value)
        assertEquals(emptyList<String>(), verworfeneAblagen(ort, editor))

        vm.navigateBackFrom(editor)
        assertEquals(seite, vm.navigationState.value)
        // Verworfen wird nur das Formular des Editors, nie der Entwurf der Seite.
        assertEquals(listOf(editor.editorFormularSchluessel()), verworfeneAblagen(editor, seite))

        // Erst das Verlassen der Seite raeumt den Entwurf; Zurueck landet in der Liste.
        vm.navigateBackFrom(seite)
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
        assertEquals(listOf(entwurf), verworfeneAblagen(seite, vm.navigationState.value))
    }

    @Test
    fun `navigateBackToMain nimmt aus dem Editor am Typ denselben Rueckweg`() {
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(seite, ruleId = "r1")
        assertEquals("r1", (vm.navigationState.value as NavigationState.HueRuleConfig).ruleId)

        vm.navigateBackToMain()

        assertEquals(seite, vm.navigationState.value)
    }

    @Test
    fun `jedes frische Oeffnen bekommt eigene Schluessel fuer Typ-Seite und Editor`() {
        val vm = newViewModel()
        val erste = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(erste)
        val ersterEditor = vm.navigationState.value.editorFormularSchluessel()
        vm.navigateBackToMain()
        vm.navigateToTypLichtregel(erste)
        assertNotEquals(ersterEditor, vm.navigationState.value.editorFormularSchluessel())
        vm.navigateBackToMain()
        vm.navigateBackToMain()

        val zweite = aufDerTypSeite(vm)
        assertNotEquals(erste.typEntwurfSchluessel(), zweite.typEntwurfSchluessel())

        // Auch die Neuanlage desselben Typs:
        vm.navigateToNeuerTyp(vorlage, fromTab = MainTab.WECKER)
        val neuAngelegt = vm.navigationState.value.typEntwurfSchluessel()
        vm.navigateToNeuerTyp(vorlage, fromTab = MainTab.WECKER)
        assertNotEquals(neuAngelegt, vm.navigationState.value.typEntwurfSchluessel())
    }

    @Test
    fun `den Editor am Typ auf anderem Weg verlassen raeumt Formular und Entwurf`() {
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(seite)
        val editor = vm.navigationState.value
        val hueTab = NavigationState.MainContent(MainTab.HUE)

        assertEquals(
            listOf(editor.editorFormularSchluessel(), seite.typEntwurfSchluessel()),
            verworfeneAblagen(editor, hueTab)
        )
        assertFalse(hueTab.imTypBereich())
    }

    @Test
    fun `zweites Speichern nach bereits erfolgtem Rueckweg fuehrt wieder zum selben Ziel`() {
        // Die Screen-Lambdas uebergeben den GERENDERTEN Zustand. Ein zweiter Tipp, nachdem der
        // Zustand schon auf der Typ-Seite steht, darf nicht von dort weiter in die Liste springen.
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(seite, ruleId = "r1")
        val gerendert = vm.navigationState.value

        vm.navigateBackFrom(gerendert)
        vm.navigateBackFrom(gerendert)

        assertEquals(seite, vm.navigationState.value)
    }

    @Test
    fun `ein spaetes Speichern holt niemanden auf die Typ-Seite zurueck`() {
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(seite)
        val editor = vm.navigationState.value

        // Wird der Editor noch angezeigt, fuehrt das Speichern zur Typ-Seite ...
        vm.navigateBackNachSpeichern(editor)
        assertEquals(seite, vm.navigationState.value)

        // ... ist der Nutzer inzwischen weiter, bleibt er dort.
        vm.navigateBackFrom(seite)
        vm.navigateBackNachSpeichern(editor)
        assertEquals(NavigationState.ShiftConfig(MainTab.WECKER), vm.navigationState.value)
    }

    // ---- Kein Editor ohne Typ, Ziele fuehren zum Typ (Umbau #255) ------------------------------

    @Test
    fun `kein Navigationsweg fuehrt in einen Editor ohne Typ`() {
        // Per Reflection, damit der Test auch gegen den Stand davor uebersetzt und dort rot ist.
        val editorAktionen = NavigationAction::class.java.declaredClasses
            .map { it.simpleName }
            .filter { it.contains("HueRuleConfig") || it.contains("Lichtregel") }
        assertEquals(listOf("NavigateToTypLichtregel"), editorAktionen)
        assertEquals(
            emptyList<String>(),
            NavigationViewModel::class.java.declaredMethods.map { it.name }
                .filter { it.startsWith("navigateToHueRuleConfig") }
        )
        // Auch der Zustand kennt keine Herkunft neben der Typ-Seite.
        val felder = NavigationState.HueRuleConfig::class.java.declaredFields.map { it.name }
        assertFalse("cameFromSettingsList" in felder)
        assertFalse("returnToTab" in felder)
    }

    private fun lichtTyp(id: String, name: String, vararg regeln: HueScheduleRule) =
        ShiftDefinition(id = id, name = name, keywords = listOf(name), alarmTime = LocalTime.of(5, 30))
            .let { it.copy(licht = it.licht.mitRegeln(regeln.toList())) }

    private fun lichtRegel(id: String, muster: String) =
        HueScheduleRule(id = id, name = "R $id", shiftPattern = muster, timeRanges = emptyList())

    private fun unbekannt(regelId: String) = UnresolvedRuleTarget(
        ruleId = regelId, ruleName = "R $regelId", targetId = "99", targetName = "Flur",
        isGroup = false, reason = UnresolvedReason.NOT_FOUND
    )

    @Test
    fun `Tippen auf ein nicht zuordenbares Ziel oeffnet die Typ-Seite des Typs, der die Regel traegt`() {
        val config = ShiftConfig(
            definitions = listOf(
                lichtTyp("frueh", "Früh", lichtRegel("r-frueh", "Früh")),
                // Kopie einer frueher allgemeinen Regel: ihr gespeichertes Muster sagt nichts ueber den Typ.
                lichtTyp("spaet", "Spät", lichtRegel("3:alt@spaet", "ALL")),
                // Vom gleichnamigen ersten Typ verdeckt - traegt die Regel trotzdem.
                lichtTyp("frueh-2", "Früh", lichtRegel("r-verdeckt", "Früh"))
            )
        )
        val ziele = unbekannteZieleAmTyp(
            listOf(unbekannt("3:alt@spaet"), unbekannt("r-verdeckt"), unbekannt("r-frueh")), config
        )
        assertEquals(listOf("spaet", "frueh-2", "frueh"), ziele.map { it.typId })
        assertEquals(listOf("Spät", "Früh", "Früh"), ziele.map { it.typName })

        // Der Tipp: Typ-Seite aus dem Hue-Bereich, Zurueck ueber die Typ-Liste in den Hue-Bereich.
        val vm = newViewModel()
        vm.navigateToMainWithTab(MainTab.HUE)
        vm.navigateToTypSeite(checkNotNull(ziele.first().typId), MainTab.HUE)
        assertEquals(NavigationState.TypSeite("spaet", MainTab.HUE), ohneSitzung(vm.navigationState.value))
        vm.navigateBackToMain()
        vm.navigateBackToMain()
        assertEquals(NavigationState.MainContent(MainTab.HUE), vm.navigationState.value)
    }

    @Test
    fun `ein Ziel ohne bestimmbaren Typ bleibt stehen, aber ohne Typ zum Antippen`() {
        val config = ShiftConfig(definitions = listOf(lichtTyp("frueh", "Früh", lichtRegel("r-frueh", "Früh"))))
        val ziele = listOf(unbekannt("gibt-es-nicht"))
        assertEquals(listOf<String?>(null), unbekannteZieleAmTyp(ziele, config).map { it.typId })
        // Konfiguration noch nicht gelesen: nichts verschwindet.
        assertEquals(ziele, unbekannteZieleAmTyp(ziele, null).map { it.ziel })
    }

    // ---- Regel-Editor am eigenen Wecker (Umbau Etappe 6, #297) -----------------------------------

    /** Aus dem Bereich Wecker (Tab WECKER) auf die Seite des eigenen Weckers „wecker-1“. */
    private fun aufDerSeiteDesEigenenWeckers(vm: NavigationViewModel): NavigationState.EigenerWeckerSeite {
        vm.navigateToMainWithTab(MainTab.WECKER)
        vm.navigateToEigenerWecker("wecker-1", MainTab.WECKER)
        return vm.navigationState.value as NavigationState.EigenerWeckerSeite
    }

    @Test
    fun `Editor am eigenen Wecker kehrt zu dessen Seite zurueck - samt Entwurfsschluessel, auch ueber Ort fuer Tageslicht`() {
        val vm = newViewModel()
        val seite = aufDerSeiteDesEigenenWeckers(vm)
        val entwurf = checkNotNull(seite.eigenerWeckerEntwurfSchluessel())

        vm.navigateToTypLichtregel(seite, ruleId = "r1")
        val editor = vm.navigationState.value as NavigationState.HueRuleConfig
        // Der Editor gehoert dem Wecker, nicht einem Typ.
        assertEquals("wecker-1", editor.weckerId)
        assertEquals(null, editor.typId)
        assertEquals("r1", editor.ruleId)
        assertEquals(seite, editor.zurueckZu)
        assertEquals(entwurf, editor.eigenerWeckerEntwurfSchluessel())
        // Ein Wecker ist kein Typ: die Typ-Liste behaelt ihren Scroll-Stand nicht, es gibt keinen Typ-Entwurf.
        assertFalse(editor.imTypBereich())
        assertEquals(null, editor.typEntwurfSchluessel())
        // Beim Oeffnen des Editors bleibt der Entwurf der Seite liegen.
        assertEquals(emptyList<String>(), verworfeneAblagen(seite, editor))

        // Ausflug zum Ort: Entwurf der Seite UND Formular des Editors bleiben liegen.
        vm.navigateToOrtFuerTageslicht(editor)
        val ort = vm.navigationState.value
        assertEquals(entwurf, ort.eigenerWeckerEntwurfSchluessel())
        assertFalse(ort.imTypBereich())
        assertEquals(emptyList<String>(), verworfeneAblagen(editor, ort))

        vm.navigateBackFrom(ort)
        assertEquals(editor, vm.navigationState.value)

        // Zurueck UND Speichern fuehren auf DIESELBE Seite (gleiche sitzung): nur so findet MainScreen den Entwurf.
        vm.navigateBackFrom(editor)
        assertEquals(seite, vm.navigationState.value)
        // Verworfen wird nur das Formular des Editors, nie der Entwurf der Seite.
        assertEquals(listOf(editor.editorFormularSchluessel()), verworfeneAblagen(editor, seite))

        // Erst das Verlassen der Seite raeumt den Entwurf; Zurueck landet im Bereich Wecker.
        vm.navigateBackFrom(seite)
        assertEquals(NavigationState.MainContent(MainTab.WECKER), vm.navigationState.value)
        assertEquals(listOf(entwurf), verworfeneAblagen(seite, vm.navigationState.value))
    }

    @Test
    fun `Speichern im Editor am eigenen Wecker fuehrt zu dessen Seite und holt niemanden spaet zurueck`() {
        val vm = newViewModel()
        val seite = aufDerSeiteDesEigenenWeckers(vm)
        vm.navigateToTypLichtregel(seite)
        val editor = vm.navigationState.value

        vm.navigateBackNachSpeichern(editor)
        assertEquals(seite, vm.navigationState.value)

        // Ist der Nutzer inzwischen weiter, bleibt er dort - das Ergebnis eines spaeten Schreibens holt ihn nicht zurueck.
        vm.navigateBackFrom(seite)
        vm.navigateBackNachSpeichern(editor)
        assertEquals(NavigationState.MainContent(MainTab.WECKER), vm.navigationState.value)
    }

    @Test
    fun `den Editor am eigenen Wecker auf anderem Weg verlassen raeumt Formular und Entwurf`() {
        val vm = newViewModel()
        val seite = aufDerSeiteDesEigenenWeckers(vm)
        vm.navigateToTypLichtregel(seite)
        val editor = vm.navigationState.value
        val hueTab = NavigationState.MainContent(MainTab.HUE)

        assertEquals(
            listOf(editor.editorFormularSchluessel(), seite.eigenerWeckerEntwurfSchluessel()),
            verworfeneAblagen(editor, hueTab)
        )
    }

    @Test
    fun `jedes frische Oeffnen des Editors am eigenen Wecker bekommt eigene Schluessel`() {
        val vm = newViewModel()
        val seite = aufDerSeiteDesEigenenWeckers(vm)
        vm.navigateToTypLichtregel(seite)
        val ersterEditor = vm.navigationState.value.editorFormularSchluessel()
        vm.navigateBackToMain()
        assertEquals(seite, vm.navigationState.value)
        vm.navigateToTypLichtregel(seite)
        assertNotEquals(ersterEditor, vm.navigationState.value.editorFormularSchluessel())
        // Dieselbe Seite, derselbe Entwurf - nur das Formular ist neu.
        assertEquals(seite.eigenerWeckerEntwurfSchluessel(), vm.navigationState.value.eigenerWeckerEntwurfSchluessel())
    }

    @Test
    fun `der Rueckweg aus dem Editor am Typ bleibt unveraendert - kein Wecker im Spiel`() {
        val vm = newViewModel()
        val seite = aufDerTypSeite(vm)
        vm.navigateToTypLichtregel(seite, ruleId = "r1")
        val editor = vm.navigationState.value as NavigationState.HueRuleConfig

        assertEquals("typ-x", editor.typId)
        assertEquals(null, editor.weckerId)
        // Der Typ-Entwurf wird getragen, ein Wecker-Entwurf gibt es hier nicht.
        assertEquals(seite.typEntwurfSchluessel(), editor.typEntwurfSchluessel())
        assertEquals(null, editor.eigenerWeckerEntwurfSchluessel())
        assertTrue(editor.imTypBereich())
        vm.navigateBackFrom(editor)
        assertEquals(seite, vm.navigationState.value)
    }

    @Test
    fun `navigationState startet als MainContent HOME`() {
        val vm = newViewModel()
        assertTrue(vm.navigationState.value is NavigationState.MainContent)
        assertEquals(MainTab.HOME, (vm.navigationState.value as NavigationState.MainContent).selectedTab)
    }
}
