# Navigation und Zurueck-Verhalten — Hergang

> Hergang zu den Kurzregeln in `CLAUDE.md` und in der `SKILL.md` daneben: welcher Bug die
> Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde.
> Jede Zeile hier hat einmal echten Schaden verhindert — im Zweifel gilt sie, nicht die Intuition.

## Inhalt

- Zurueck, BackHandler und die Onboarding-Gates
- Navigationsschublade statt unterer Leiste (v1.38.0)
- Gate-Kette als reine Funktion, „Später“ führt weiter (#132, 1.46.0)
- Der Dimmer-Bereich entfällt (#226, Etappe 3)
- Unterscreens der Typ-Seite (Umbau Etappe 4, 1.60.0)
- Trampolin der Rufdienst-Erinnerung (Umbau Etappe 5, 1.61.0)

- **Zurueck gehoert dem `BackHandler` in `MainScreen`.** Die App navigiert ueber einen eigenen
  `NavigationState`, nicht ueber Navigation-Compose — es gibt **keinen Backstack**, der Zurueck
  von allein behandelt. Ohne Handler landet jeder Druck beim Activity-Default und **beendet die
  App**: aus „Kalender-Events" sprang der Nutzer auf den Android-Homescreen (am Fairphone 6
  gemeldet, 15.07.2026). Wer einen neuen `NavigationState` ergaenzt, muss ihn dort mitbedenken —
  der `else`-Zweig faengt jeden Unterscreen ab, die Sonderfaelle stehen davor. **VIER Gates sind
  nicht optional:** `BatteryExemption`, `UnusedAppRestrictions` und `TimeOfficeHealthCheck` muessen
  wie „Spaeter" wirken, also ihr jeweiliges Dismissed-Flag schreiben
  (über `ueberspringe(gate)` → `schreibeUebersprungen()`, früher `dismissBatteryPrompt()` bzw. `UnusedAppRestrictionsHelper.setDismissed`/
  `TimeOfficeHealthHelper.setPromptDismissed`) — sonst schickt `handleAuthenticationSuccess()` den
  Nutzer sofort zurueck und Zurueck sieht wirkungslos aus; `OEMWarning` muss wie „Verstanden" die
  Wartungskette anstossen (`finishOnboarding()`), sonst steht ein Nutzer ohne 6h-Wartung da.
  Dazu ein `MainContent`-Zweig: auf einem Nicht-Home-Tab fuehrt Zurueck auf HOME
  (Android-Konvention fuer Bottom-Navigation). Auf dem Home-Tab bleibt der Handler bewusst **aus**
  — dort ist Zurueck wirklich „App verlassen", und der Systemdefault kann das inkl.
  Predictive-Back besser.
- **„Später" beim Akku-Gate heißt ERLEDIGT, nicht abgebrochen.** Die Gate-Kette in
  `handleAuthenticationSuccess()` geht weiter, sobald das Akku-Gate **aufgelöst** ist —
  Ausnahme erteilt ODER vom Nutzer abgelehnt (`GateLage.akkuGateErledigt` (früher `batteryGateResolved`)). Vorher verlangten die Zweige
  3 und 4 beide `hasBatteryExemption`: wer „Später" tippte (ein ausdrücklich vorgesehener,
  persistierter Weg), fiel aus JEDEM Zweig heraus — Zweig 2 durch das Dismissed-Flag, Zweig 3/4
  durch die fehlende Ausnahme —, und `setzeGateKetteFort()` (früher `proceedPastGates()`) erreicht diesen Nutzer nie wieder. Der
  Schritt „App bei Nichtnutzung pausieren" wurde ihm damit NIE angeboten, obwohl genau dieser
  Schalter am 20.07.2026 die App force-gestoppt und dabei alle AlarmManager-Alarme gelöscht hat.
  Der Kurzschluss in `MainScreen` (spart den Async-Call, solange das Gate noch offen ist) rechnet
  mit demselben `GateLage.akkuGateErledigt` (früher `batteryGateResolved`). Eine Ablehnung des Akku-Gates ist eine Aussage über die
  Akku-Ausnahme, keine über die davon unabhängigen Gates dahinter.
- **System-Back und screen-eigener Rückweg müssen für denselben Einstieg zum selben Ziel führen.** Seit
  #255 hat der Regel-Editor nur noch EINEN Einstieg (`navigateToTypLichtregel(herkunft)`) und trägt sein
  Ziel als Pflichtfeld `zurueckZu: TypSeite`. Hergang: Mit zwei Einstiegen (Hue-Tab, Hue-Einstellungen)
  gingen vor v1.22.0 beide Rückwege von verschiedenen festen Zielen aus; danach unterschied sie das
  Flag `cameFromSettingsList` (am Fairphone belegt 05.08.2026), das mit #255 entfallen ist.

## Navigationsschublade statt unterer Leiste (v1.38.0)

- **Sechs Ziele passen nicht in eine `NavigationBar`.** Material 3 sieht dort drei bis fuenf vor.
  Auf dem Geraet des Eigentuemers (hochgestellte Anzeigegroesse: Dichte 558 statt 480 bei
  `font_scale = 1.0`, aus 1116 px werden 320 dp) blieben **53,3 dp pro Fach**, waehrend die
  aktive Pille hinter dem Symbol im Standard **64 dp** breit ist. Sie war damit breiter als ihr
  eigenes Fach: das erste Element wurde links angeschnitten, benachbarte Pillen ueberschnitten
  sich, die Beschriftungen kuerzten zu "Dimm..." und "Einste...". Auf einem gewoehnlichen
  411-dp-Geraet faellt das kaum auf - **320 dp ist die reale untere Grenze, nicht 360.**
  Die Tabs nach OBEN zu verschieben loest das nicht: sechs Reiter sind auch oben sechs, und die
  Hauptnavigation verliesse den Daumenbereich. Die Ursache ist die Anzahl, nicht die Position.

- **Die Schublade gehoert in `MainContentScreen`, NICHT in `MainScreen` oder `MainActivity`.**
  Die vier Onboarding-Gates sind Zweige DESSELBEN `when` wie `MainContentScreen` - sie ersetzen
  ihn, sie liegen nicht darueber. Nur deshalb existiert die Schublade waehrend eines Gates gar
  nicht. Eine Ebene hoeher liesse sich per Wischgeste mitten aus einem Gate herausnavigieren,
  ohne dessen Dismissed-Flag zu schreiben; `handleAuthenticationSuccess()` wuerfe den Nutzer
  beim naechsten Durchlauf zurueck - dauerhaft. **Am Geraet ist das nicht pruefbar:** am
  Emulator waren am 01.09.2026 alle Gate-Bedingungen erfuellt, es liess sich keines
  provozieren. Deshalb haelt `SchubladeErreichbarkeitTest` die Platzierung mechanisch fest.

- **Es MUSS `ModalDrawerSheet(drawerState = ...)` sein, nicht die parameterlose Ueberladung.**
  In Material3 1.4.0 (`NavigationDrawer.kt`) enthaelt `ModalNavigationDrawer` selbst **keinen**
  Back-Handler (Z. 332) - es schliesst nur bei Scrim-Klick und Wischen. Den
  `PredictiveBackHandler(enabled = drawerState.isOpen)` registriert ausschliesslich die
  Ueberladung mit `drawerState` (Z. 633 -> `DrawerPredictiveBackHandler` Z. 643 -> Z. 955); die
  parameterlose (Z. 590) uebergibt `drawerPredictiveBackState = null`. **Ein einziger Parameter
  entscheidet, ob die App sich beendet:** auf dem Home-Tab ist der `BackHandler` in `MainScreen`
  bewusst aus (`enabled = !onHomeTab`), ein Zurueck bei offener Schublade traefe dort sonst den
  Systemdefault. Am Emulator verifiziert (01.09.2026): mit der richtigen Ueberladung schliesst
  Zurueck die Schublade, die App bleibt im Vordergrund - der bestehende `BackHandler` brauchte
  **keine** Aenderung.

- **Die Kopfzeile klappt ein (`enterAlwaysScrollBehavior`) statt zu scrollen oder zu stehen.**
  Drei Moeglichkeiten standen zur Wahl: mitscrollen (dann scrollt der Hamburger weg, und weit
  unten in einer langen Liste bliebe nur die Randwischgeste - die bei Gestennavigation mit dem
  System-Zurueck konkurriert), fest stehen (kostet dauerhaft Platz), oder einklappen. Der
  Eigentuemer hat die dritte gewaehlt. Die Kopplung sitzt als
  `Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)` am `Scaffold` und wirkt dadurch
  fuer alle sechs Tabs - auch fuer die beiden mit `LazyColumn` (Dimmen, Hue), am Geraet geprueft.

- **Ein Name je Bereich, aus einer Liste.** Vorher gab es drei Quellen: die Beschriftung in der
  Leiste, die Ueberschrift im Tab-Inhalt und die Reihenfolge des `MainTab`-Enums - und sie
  wichen voneinander ab ("Home" gegen "Uebersicht", "Dimmen" gegen "Schicht-Dimmer"). Seit
  v1.38.0 traegt `ui/navigation/MainTabZiele.kt` beides. Das Enum bleibt unangetastet: es ist
  das Rueckweg-Gedaechtnis von 13 `NavigationState`-Zustaenden und geht die Darstellung nichts
  an. `MainTabZieleTest` haelt fest, dass jeder Enum-Wert genau einmal vorkommt - ein
  vergessener siebter Bereich waere sonst schlicht unerreichbar.

- **Keine Direkteinstiege aus der Schublade zum Hue-Regel-Editor.** Er gehört zu einem Typ und verlangt
  die Typ-Seite als Rückweg (`zurueckZu`). Die Schublade enthaelt genau die Bereiche aus `MainTab`
  (seit #226 fuenf).

## Gate-Kette als reine Funktion, „Später“ führt weiter (#132, 1.46.0)

**Schritt 1, verhaltensgleich.** Der Rückweg aus den damals zwei Regel-Editoren (`HueRuleConfig`, der
inzwischen entfallene `DimmerRuleConfig`) stand dreimal im Code (BackHandler, zwei Screen-Lambdas, `navigateBackToMain()`) — die Falle von v1.22.0 in neuer Form.
Heute löst nur `navigateBackFrom(state)` auf; Screens übergeben den GERENDERTEN Zustand, damit ein
zweiter Tipp auf Speichern zum selben Ziel führt. Die Gate-Entscheidung liegt in
`naechsterGateSchritt(GateLage, GateEinstieg)`; gelesen wird lazy in Kettenreihenfolge in
`leseGateLage()`. Wer einen Einstieg ein weiteres Feld befragen lässt, muss es dort auch lesen, sonst
sieht die Funktion den Neutralwert. `ueberspringe(GateSchritt.Ueberspringbar)` ist ein erschöpfendes
`when`: ein viertes überspringbares Gate zwingt den Compiler, sein Dismissed-Flag zu ergänzen.

**Schritt 2, Verhaltensänderung.** Bis 1.45 führte „Später“/Zurück nach Home; der Gate-Effekt hängt
nur an Anmeldung und Kalendern, also kam pro App-Start höchstens EIN Gate. Der OEM-Hinweis war nur
über den aktiven Weg erreichbar und blieb nach „Später“ für immer aus; nach erneuter Kalenderauswahl
kam das Akku-Gate trotz „Später“ wieder. Heute setzt `GateEinstieg.SPAETER_*` die Kette sofort fort.
Das Flag wird VORHER abgewartet geschrieben, weil der automatische Weg es liest. Schleifenfreiheit
hängt bewusst NICHT am Flag: `SPAETER_*` schaut in der festen Reihenfolge Kalender → Akku → Unused →
TimeOffice → OEM nur nach vorne. Der OEM-Merker-Write fängt Schreibfehler selbst (Review 3:0: eine
IOException hätte die App sonst bei jedem Start abstürzen lassen).

**Am Emulator belegt (02.10.2026):** Neukunden-Durchlauf mit `pm clear`: „Später“ beim Akku → sofort
Unused-Gate; Zurück dort → Home, 6h-Kette gestellt. Damit das Unused-Gate offen ist, muss die
Ausnahme auf Uid- UND Paketebene stehen: `cmd appops set --uid <pkg> AUTO_REVOKE_PERMISSIONS_IF_UNUSED
allow` (der Uid-Modus hat Vorrang). TimeOffice-Gate erscheint nur, wenn TimeOffice installiert ist.

## Der Dimmer-Bereich entfällt (#226, Etappe 3, 1.59.0)

- **`MainTab.DIMMER` entfällt**, mit ihm die Zustände `DimmerSettings`, `DimmerRuleConfig` und
  `DimmerPreview` samt Aktionen und `navigateTo…`-Funktionen. Das Menü zeigt „Übersicht", „Wecker",
  „Philips Hue", „System-Status", „Einstellungen" (SPEC 3.7, Test `MainTabZieleTest`). Dimm-Fenster
  stellt man allein auf der Typ-Seite ein, die Geräte-Werte (Verdunkelung, Farbwärme, Vorschau,
  Bedienungshilfe) unter Einstellungen.
- **Die Rückweg-Regeln** (`zurueckZu`, `sitzung`, `editorFormularSchluessel`) gelten nur
  noch für `HueRuleConfig`. `OrtFuerTageslicht` hat zwei Einstiege (Einstellungen, Hue-Regel-Editor).
- **Ein gespeicherter Reiter existiert nicht**: nach Prozesstod startet die App auf der Übersicht —
  es gibt also keinen alten Reiterwert `DIMMER`, der nach dem Update ins Leere zeigen könnte.
- `HilfeThema.ANLEITUNG_DIMMER` ging mit den Bildschirmen.

## Unterscreens der Typ-Seite (Umbau Etappe 4, 1.60.0)

- **Ein Unterscreen der Typ-Seite hält deren ungespeicherten Entwurf: `NavigationState.TypSeite` trägt
  eine `sitzung`, `MainScreen` legt die Seite unter `SaveableStateProvider(typEntwurfSchluessel())`, der
  Unterscreen trägt den Herkunftszustand (`zurueckZu`) und reicht den Schlüssel durch
  (`typEntwurfSchluessel()`, auch über `OrtFuerTageslicht`), geräumt wird nur über
  `verworfeneAblagen()`. `imTypBereich` ist jetzt die Funktion `NavigationState.imTypBereich()` in
  `NavigationState.kt` und folgt dem Schlüssel (betrifft die Kurzregel „Ein neuer `NavigationState` hat
  FÜNF Stellen“).** Hergang: Der `rememberSaveable`-Entwurf endet mit der Komposition. Der Schlüssel ist
  eine Sitzung statt der Typ-id, weil die Ablage einen Prozess-Neustart übersteht und eine id den alten
  Entwurf wiederbelebte. Test `NavigationViewModelTest` („Rueckweg aus dem Editor am Typ …“, Mutationen
  am Rückweg-Zweig und am Schlüssel je rot). (#252)
- **`cameFromSettingsList` entfällt samt `NavigateToHueRuleConfig` und `navigateToHueRuleConfig`
  (Ersatz: `navigateToTypLichtregel(herkunft)`, der einzige Weg in den Regel-Editor):
  `NavigationState.HueRuleConfig` trägt `zurueckZu: TypSeite` als Pflichtfeld, `typId` ist daraus
  abgeleitet, `returnToTab` gibt es dort nicht mehr; der Rückweg führt immer zu dieser Typ-Seite
  (aufgelöst weiter nur in `navigateBackFrom()`).** Hergang: #255 nimmt dem Hue-Bereich „Neue Regel“ und
  die Regel-Liste; Test `NavigationViewModelTest` „kein Navigationsweg fuehrt in einen Editor ohne Typ“
  (per Reflection, gegen den Stand davor rot). (#255)

## Trampolin der Rufdienst-Erinnerung (Umbau Etappe 5, 1.61.0)

- **Die Kurzregel „Eine Benachrichtigung öffnet die App NUR über `MainActivity.einstiegIntent()`“ hat
  eine bewusste Ausnahme: die Rufdienst-Erinnerung (`service/RufVortagErinnerung`) zeigt mit Tippen und
  Knopf auf das Trampolin `TimeOfficeOeffnenActivity`; erst deren Rückfall öffnet CF-Alarm – und tut es
  über `einstiegIntent`.** `EinstiegIntentTest` bleibt dafür grün (er sucht `Intent(…,
  MainActivity::class.java)` und `getLaunchIntentForPackage` mit einem eigenen Paket). Die Beschriftung
  „TimeOffice öffnen“ hat EINE Quelle, `RufVortagErinnerung.AKTION_OEFFNEN` (in `service/`, weil dort
  kein `ui.`-Import erlaubt ist); die UI-Konstante `TIMEOFFICE_OEFFNEN` in `StatusPermissionCards.kt`
  zeigt darauf. Der Status-Tab-Knopf ruft nur noch `TimeOfficeNachfassAbgleich.oeffneUndPlane(context)`
  und nimmt damit die Erinnerung weg; die Karte „TimeOffice-Zuverlässigkeit“ erscheint am Emulator ohne
  TimeOffice gar nicht (Status-Tab sonst unverändert, am 26.12.2026 belegt). **Fairphone-Nachsicht
  (nicht am Emulator belegbar, weil dort kein TimeOffice liegt): Erinnerung → Knopf öffnet TimeOffice,
  Erinnerung weg, Abgleich nach 3 und 10 min.** Hergang: #275. (#275)
