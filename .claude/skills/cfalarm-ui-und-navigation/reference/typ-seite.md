# Umbau Schichttyp: Typ-Liste, Typ-Seite, Einordnen, „Ohne Kalendereintrag" — Hergang

> Hergang zu den Kurzregeln im Abschnitt „Umbau Schichttyp" der `SKILL.md` daneben: welcher Befund
> die Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde. Stand:
> Etappe 3 abgeschlossen (1.59.0). Die Datenseite (Kategorie, Ignorieren, Auswahllisten,
> Einordnen-Logik, `tageOhneEintrag`) steht im Skill `cfalarm-kalender-und-schichten`.

## Inhalt

- Navigation: Gate-`BackHandler`, fünf Stellen je Zustand, Dialog statt Zustand (#187, #188, #191)
- Der Entwurf der Typ-Seite (#187)
- Neuanlage über die Typ-Seite (#190)
- „Ohne Kalendereintrag" als eigene Seite (#177, #191)
- Die Schichttypen-Liste (#170)
- Einordnen: „Im Kalender gefunden, noch nicht eingeordnet" (#176)
- Karte „Typ" (#188)
- Karte „Wecker" und Sonderfall-Kasten (#174, #189)
- Karte „So läuft ein Tag" (#197, Gegenprüfung Etappe 2)
- Textwahrheit statt Prototyp-Wortlaut — und die vorgemerkten Satztausche
- Layout-Funde
- Etappe 3: die Zeile der Typ-Liste (#220)
- Etappe 3: Dimmen und „Nicht stören" im Entwurf der Typ-Seite (#221, #222, #224)
- Etappe 3: „Weitere Optionen" (#224, #238)
- Etappe 3: die feste Zeile schreibt sofort (#223, #238)
- Etappe 3: Geräte-Einstellungen und Menü (#225, #226)
- Licht am Typ und Hue-Bereich (Umbau Etappe 4, 1.60.0)
- Ruf-Abfrage auf der Leiste ab 18 Uhr am Vortag (Umbau Etappe 5, 1.61.0)

## Navigation: Gate-`BackHandler`, fünf Stellen je Zustand, Dialog statt Zustand (#187, #188, #191)

- **Die Typ-Seite (`ui/screens/typ/TypSeite.kt`) gatet nur.** `BackHandler(enabled = geaendert) {
  rueckfrageOffen = true }`: solange es ungespeicherte Änderungen gibt, fängt er Zurück ab und fragt
  („Änderungen verwerfen?"); ohne Änderungen ist er aus, und der unveränderte `BackHandler` in
  `MainScreen` löst über `navigateBackFrom(state)` auf. Zurück-Pfeil, „Verwerfen" und „Speichern"
  gehen über dasselbe `onZurueck`. Das Ziel steht nur in `rueckwegZiel`:
  `TypSeite(definitionId, returnToTab)` → `ShiftConfig(returnToTab)`. Am Emulator belegt
  (17.10.2026): Taste und Pfeil ohne Änderung → Liste; mit Änderung → Rückfrage, „Weiter
  bearbeiten" bleibt, „Verwerfen" → Liste, erneutes Öffnen zeigt den gespeicherten Stand.
- **`rueckwegZiel` hat ein `else -> MainTab.HOME`.** Ein neuer `NavigationState` ohne eigenen Zweig
  kompiliert und landet still auf der Übersicht — die einzige der Stellen, die kein Compiler fängt;
  es fängt sie nur `NavigationViewModelTest` („Zurueck aus der Typ-Seite …", am 17.10.2026 rot
  belegt: Zweig auf `MainContent(HOME)` umgelenkt → 2 von 35 Tests rot). Seit #191 sind es FÜNF
  Stellen: Zustand, Aktion, `rueckwegZiel`, Zweig in `MainScreen` und `NavigationState.imTypBereich()` (seit #252 in `NavigationState.kt`)
  (sonst springt der Scroll-Stand der Typ-Liste beim Öffnen der Seite nach oben). Ein Test, der den
  `rueckwegZiel`-Zweig prüft, nimmt einen Tab ungleich der Vorgabe (WECKER), sonst fiele das
  Fehlen nicht auf.
- **Kategorie-Wahl und Einordnen sind `Dialog`e** (`KategorieWahlDialog`, `EinordnenDialog`): ein
  eigenes Fenster, Zurück schließt ihn, bevor ein `BackHandler` etwas erfährt (am Emulator belegt:
  nach Zurück steht `MainActivity` oben und die Liste ist offen). Ein eigener `NavigationState` hätte
  `rueckwegZiel` und den Gate-Handler der Seite mitbedenken müssen.
- **Zurück aus „„<Name>" öffnen" (feste Seite) führt in die Typ-Liste, nicht zurück zur festen
  Seite:** „öffnen" ist `navigateToTypSeite(id, returnToTab)`, eine gewöhnliche Typ-Seite; ein
  Rückweg zur festen Seite bräuchte ein Feld im `TypSeite`-Zustand (wie `zurueckZu` beim
  Regel-Editor) und wurde bewusst nicht gebaut — der Dialog davor schloss sich beim Öffnen
  ebenso. Tests: `NavigationViewModelTest` („Zurueck aus der festen Seite …", „Typ oeffnen von der
  festen Seite …").

## Der Entwurf der Typ-Seite (#187)

- **EIN Wert mit `Saver`** (`TypEntwurf.alsSpeicherListe()`), Ausgangsstand beim Öffnen eingefroren.
  Jede Config-Emission — auch die eigene nach dem Speichern, auch fremde Schreiber wie
  `observeExternalConfigChanges` — liefert ein neues `ShiftDefinition`-Objekt und setzte einen
  darauf gekeyten Entwurf zurück. „Geändert" heißt `ausgang != entwurf` (zurückgetippt = nichts zu
  verwerfen).
- **Speichern** über `TypSeiteSpeicherung` höchstens einmal (Doppeltipp), auf den GERADE
  gespeicherten Typ (`speichernIn`), und ein fehlender Typ wird nie angehängt (`TYP_FEHLT`; der
  frühere Dialog tat das bei der Neuanlage).
- **Ein Eingabe-Callback ist eine Umformung** (`aendere { it.copy(...) }`): zwei Eingaben im selben
  Frame überschrieben sich sonst mit einem veralteten Stand.
- Am Emulator belegt: der Entwurf samt offener Rückfrage übersteht `cmd uimode night yes` und
  `wm density 540`. Tests: `TypSeiteEntwurfTest`.

## Neuanlage über die Typ-Seite (#190)

Es gibt keinen Schicht-Dialog mehr. „+" in der Liste und „Oder als neuer Typ" im Einordnen-Dialog
rufen `NavigationViewModel.navigateToNeuerTyp(vorlage, fundCode, tab)`; die Vorlage (ein NICHT
gespeicherter `ShiftDefinition`, `definitionId = vorlage.id`) und der Fund-Code reisen im
`NavigationState.TypSeite` (`vorlage`, `fundCode`), in keinem zweiten Speicher.

- **Geschrieben wird NUR mit „Erstellen"** über `TypSeiteSpeicherung.erstelle`: mit Fund-Code über
  `ShiftViewModel.legeTypAusCodeAn` (räumt den Code bei anderen Typen ab, stellt `isEnabled` zurück),
  sonst hinten angehängt über `updateShiftConfig`; höchstens einmal für BEIDE Wege. `speichernIn`/
  `TYP_FEHLT` bleibt, wie es war — die Neuanlage ist ein eigener Zweig, kein aufgeweichter.
- Im Neuanlage-Modus gibt es kein „verschwunden" (der Typ steht nie in der Konfiguration), keinen
  Umbenennungs-Hinweis (`bestehenderName = null`), den Titel „Neuer Typ" (bei „+" wäre
  `definition.name` leer) und „Erstellen" aktiv OHNE Änderung (die Vorlage aus dem Fund ist schon
  ein gültiger Typ; beim „+" bleibt er bis Name und Muster stehen gesperrt). Die leere Vorlage des
  „+" ist `ShiftEditFormular.leererTyp()`; `TypEntwurf.aus(leer) == TypEntwurf.aus(null)` hält ein Test.
- **Banner, Textwahrheit statt Prototyp:** „Neuer Typ aus dem Kalender-Code X als „Kat". Alles
  darunter ist eine Voreinstellung … Angelegt ist der Typ erst mit „Erstellen"." — NICHT „Neu
  angelegt" (Issue und Prototyp): der Prototyp legt sofort an, die App erst mit dem Knopf, und die
  Rückfrage („Dieser Typ ist noch nicht angelegt …") stünde sonst im Widerspruch. Er nennt die
  GERADE gewählte Kategorie, verspricht kein Dimmen und kein Licht (Festlegung des Betreuers) und
  erscheint nur mit Fund-Code. Die Rückfrage der Neuanlage nennt, wo der Code bleibt.
- Tests: `TypSeiteNeuanlageTest`, drei Ablaufszenarien in `EinordnenAblaufTest`, zwei in
  `NavigationViewModelTest` (Mutationsprobe 17.10.2026, fünf Mutationen, jede rot: `erstelle`
  ignoriert den Fund-Code · ohne Einmal-Sperre · `NavigateToNeuerTyp` verliert die Vorlage · Banner
  sagt „Neu angelegt" · `isEnabled` aus dem Entwurf geht verloren).

## „Ohne Kalendereintrag" als eigene Seite (#177, #191)

- **Eigene Seite** (`NavigationState.OhneEintragSeite(returnToTab)`, Composable `OhneEintragSeite` in
  `ui/screens/typ/TypSeite.kt`, Inhalt in `OhneEintragAbschnitt.kt`), keine `TypSeite` mit
  Sonderkennung: die feste Zeile ist kein Eintrag in `definitions` — eine `TypSeite` mit Kennung
  ließe die `verschwunden`-Prüfung sofort feuern und brächte Entwurf, „Speichern" und den
  Verwerfen-`BackHandler` mit, die hier nichts zu tun haben.
- **Die Wahl schreibt beim Tippen** (`ShiftViewModel.waehleOhneEintrag`, genau ein Aufruf je Tipp —
  `OhneEintragAbschnittLogik.tippe`), Festlegung des Betreuers. Gelöscht wird ein Typ nur über
  `ShiftViewModel.loescheSchichttyp()` (Hergang zur Ein-Schreibvorgang-Regel: Kalender-Skill).
- Die Seite hat keine Tagesleiste und keinen Wecker-Abschnitt; seit Etappe 3 trägt sie bei „Eigene
  Einstellungen" die Karten Dimmen und „Nicht stören" (#223, Abschnitt unten). Der Kasten nimmt den Warnton des
  Neuanlage-Banners (hell Schrift #4D2E00, dunkel `tonPaar(WARNUNG)`), nicht `kategorieFarben(KRANK)`.
- **Textwahrheit:** „Eigene Einstellungen" sagt „Kein Wecker an diesen Tagen." (Prototyp: „Wecker,
  Dimmen usw. direkt hier einstellen" — die Oberfläche gibt es erst am Typ); „kein Wecker" steht in
  der Zeile und an Typen, die an leeren Tagen keinen stellen (`OhneEintragWahl.weckt()`); die
  Erklärung der festen Zeile sagt, dass bei einer ganz leeren Kalender-Vorausschau kein Wecker kommt
  (Leerlisten-Sperren #173/#175).
- Tests: `OhneEintragAbschnittTest` (Mutationsprobe, fünf Mutationen, jede rot: „öffnen" nimmt den
  ersten statt des gewählten Typs · `tippe` schreibt zweimal · Wahl bietet Ignorieren an · „Eigene
  Einstellungen" nie gehakt · kein Zweig in `rueckwegZiel`). Am Emulator belegt (17.10.2026): Tipp auf
  „Wie Frühschicht (F)" → Kasten + Knopf, Zurück von „öffnen" → Typ-Seite → Liste → Einstellungen,
  nie Übersicht; Wahl zurück auf „Eigene Einstellungen" → Liste zeigt „kein Wecker".

## Die Schichttypen-Liste (#170)

- **Nur in der Anzeige gruppiert** (`schichttypBloecke`): die Erkennung nimmt den ersten Treffer in
  Listenreihenfolge, eine alphabetisch oder nach Kategorie sortierte Speicherung hätte stumm
  geändert, welcher Wecker gilt. Der Code einer Zeile ist das erste nicht leere Muster
  (`listenCode()`), ohne Muster steht „–". Test: `SchichttypGruppenTest`.
- **Die Kurzform eines Typs mit `weckerAn = false` nennt kein Licht**: Hue-Regeln laufen nur zu einem
  Alarm (`AlarmReceiver` → `executeRulesForAlarm`, `HueSmartScheduler` liest nur Alarme), SPEC E8.
  Dimmen und „Nicht stören" bleiben. Seit #220 baut die Zeile ihre Abschnitte in `kurzform()` über
  `kurzAbschnitte(dimmen, mitLicht = definition.weckerAn)` (privat, `viewmodel/SchichtFolgen.kt`);
  das frühere `alsTextOhneLicht()` hat dadurch keinen Aufrufer mehr (nur noch einen KDoc-Verweis) und
  ist in #228 zum Entfernen vorgemerkt.
- **Papierkorb in der Namenszeile:** Marke links UND Papierkorb als eigene Spalte rechts ließen der
  Textspalte bei 320 dp 146 statt 208 dp, und die mit geschützten Leerzeichen gebauten Abschnitte
  der Statuszeile (`SchichtFolgen.alsText`, „Dimmen: allgemeine Regel") brachen mitten im Wort.
  Gemessen am uiautomator-Dump (gleiche Daten, Dichte 540: 145,8 → 199,7 dp). Aufgefallen ist es
  dem unabhängigen Prüfer durch Rechnen; belegt hat es erst der Dump.

## Einordnen: „Im Kalender gefunden, noch nicht eingeordnet" (#176)

- Ersetzt die frühere Vorschlagskarte und ihren Zuordnungs-Dialog. Einordnen läuft in
  `EinordnenDialog`, drei Schreibwege, alle über `updateShiftConfig()` (Datenseite:
  Kalender-Skill). Die Fund-Zeile nennt „N× im Kalender, zuerst am TT.MM." — bewusst kein „in den
  nächsten Wochen" (die Vorausschau ist eine Einstellung, die Liste kann ein Ausschnitt sein).
- **Website zieht mit:** `tools/doku/pruefe_hilfe.py` verlangt jeden „…"-Begriff der Website-Seiten in
  `app/src/main`; das Entfernen der alten Karte machte die Schleuse rot, die Website wurde in einem
  eigenen `docs(website)`-Commit nachgezogen. `app_texte()` liest auch KDoc — ein Verweis auf den
  alten Text im Kommentar hätte die Prüfung still bestanden.
- Die Kategorie-Marken (`kategorieFarben`, `CodeMarke`, `SonderfallMarke`, `KategorieMarke`) liegen
  seit #186 `internal` in `ui/theme/KategorieMarken.kt`, geteilt von Liste, Dialogen und Typ-Seite.
- Test: `EinordnenAblaufTest` (gehört zu, neuer Urlaub-Typ erst nach dem Speichern ohne Wecker,
  Ignorieren leert den Fund, Muster im Editor entfernt, doppeltes Speichern).

## Karte „Typ" (#188)

Name, Muster und Kategorie (`ui/screens/typ/TypAbschnitt.kt`), zustandslos: Entwurf und der Text im
„+"-Feld gehören `TypSeiteFormular`, die Rechnung steht in `TypAbschnittLogik` (reine Funktionen
`TypEntwurf -> TypEntwurf`). Vier Festlegungen, die man nicht neu erfinden soll:

1. **Der Text im „+"-Feld zählt beim Speichern mit** (`TypAbschnittLogik.mitEingabe` → `kandidat`, von
   „geändert", „speicherbar" und `speichere` gelesen): getippter, nicht mit „+" bestätigter Text ging
   sonst stumm verloren. Ein Duplikat oder ein leeres Feld ändert nichts.
2. **Ein Typ ohne Muster trägt den Platzhalter `listOf("")`** (`TypEntwurf.aus`); Chips zeigen nur
   Nicht-Leeres, „+" ersetzt den Platzhalter, × auf das letzte Muster stellt ihn wieder her — sonst ist
   „hinzugefügt und gleich wieder entfernt" für `hatAenderungen` eine Änderung, und die Seite fragt
   ohne Grund. × entfernt nach WORTLAUT (das erste gleiche), nicht nach Index: der Index der
   sichtbaren Chips stimmt mit dem der Liste nicht überein, solange der Platzhalter dort steht.
3. **Duplikat = `trim()` + `equals(ignoreCase = true)`**, derselbe Maßstab wie die Erkennung. Bei
   Ablehnung bleibt der Text stehen, „Dieses Muster gibt es schon." erklärt warum.
4. **Die Ein-Buchstaben-Warnung steht einmal unter der Chip-Reihe** (ihr Text hängt nur an Kategorie
   und Wecker-Schalter; `musterWarnung` prüft Chips UND das „+"-Feld).

**`KEIN_MUSTER` rechnet mit demselben Stand wie der Knopf** (`TypAbschnittLogik.fehltMuster` = Chips
MIT dem Text im „+"-Feld): der unabhängige Prüfer fand die Meldung zunächst am Entwurf OHNE Feld — sie
stand rot da, während „Speichern" aktiv war (Typ mit Muster F, ×, „FD" ins Feld). Der Muster-Hinweis
nennt die Beschriftung des Namensfelds wortgleich (`ShiftDefinitionTexte.musterHinweis(namensfeld)`).
Tests: `TypAbschnittTest` (Mutationsprobe 17.10.2026, jede Mutation rot: × schneidet ab dem Muster
ab · Duplikat unterscheidet Groß/klein · Platzhalter nicht wiederhergestellt · Kategoriewechsel
setzt Weckzeit zurück bzw. löscht Muster · `mitEingabe` verschluckt das Feld · `fehltMuster` nur am
Entwurf · `aktiviertHinweis` ignoriert Krank).

## Karte „Wecker" und Sonderfall-Kasten (#174, #189)

- **Reihenfolge der Seite:** Karte „Typ" → Kasten → Karte „Wecker" (Prototyp 328–357). Karte
  `ui/screens/typ/WeckerAbschnitt.kt` (Rechnung `WeckerAbschnittLogik`), Kasten `SonderfallKasten.kt`.
- **Was ein Kasten sagt, entscheidet `ShiftDefinitionTexte.sonderfall(kategorie, code, erkannt)`.** Bei
  Krank und Ignorieren gibt es keine Karte „Wecker" (`zeigtWeckerKarte` =
  `ShiftEditFormular.zeigtWeckerBlock`): beide ergeben nie einen Wecker (#142, #167), der Kasten trägt
  dort den Hinweis, was der Typ stattdessen tut. Die Werte bleiben im Typ stehen (E2), ein Wechsel
  zurück zu Dienst bringt sie wieder. Ein ausgeschalteter Typ (`erkannt = false`) hat KEINEN Kasten:
  „wird übergangen" widerspräche dem Schalter „Schichtdefinition aktiviert" einen Absatz darüber.
- **Bei „Wecker aus"** bleiben Weckzeit und „Stummer Wecker" sichtbar, ausgegraut und gesperrt; ein
  kaputtes Feld sperrt das Speichern dann nicht (`zeitZumSpeichern`: bisherige Zeit, sonst 06:00 —
  nie 00:00; `weckzeitFehler` ist nur bei Wecker an ein Fehler).
- **Weckzeit bleibt ein Textfeld, keine Zeitwahl:** `TypEntwurf.weckzeitText` ist bewusst Text („06:"
  ist ein gültiger Zwischenstand); Saver, `speicherbar` und `zeitZumSpeichern` rechnen darauf.
- **Die Ein-Buchstaben-Warnung richtet sich nach Kategorie UND Wecker-Schalter**
  (`einBuchstabeWarnung(muster, kategorie, weckerAn)`): nur ein Typ, der wirklich einen Wecker stellt,
  bekommt „weckt dich dann an freien Tagen", Krank behält seinen Text, Ignorieren und „Wecker aus"
  bekommen `EIN_BUCHSTABE_OHNE_WECKER`. Der Aktiviert-Hinweis hat bei Ignorieren einen eigenen Text
  (`IGNORIEREN_AKTIVIERT_HINWEIS`): der allgemeine verwies auf „Wecker an diesem Tag", den es dort
  nicht gibt. Beides fand der unabhängige Prüfer — daher die Regel, jeden Text unter einem Feld
  gegen ALLE Kategorien zu prüfen, in denen das Feld sichtbar ist.
- **Farben:** hell steht im Kasten die Schrift des Prototyps (`.besonders` #3B1F52, `.banner` #4D2E00),
  nicht das Etiketten-Paar (`tonPaar(WARNUNG)` hatte #8A5300: 5,4:1 statt 10,5:1 und sichtbar orange
  statt dunkelbraun); dunkel gilt das Paar.
- **Bekannte Dublette:** `TypAbschnitt.kt` zeigt unter „Kategorie" weiter `RUFBEREITSCHAFT_HINWEIS`,
  der Ruf-Kasten begründet die stündliche Prüfung noch einmal (#199).
- Tests: `WeckerAbschnittTest`, `ShiftDefinitionTexteTest` (Mutationsprobe 17.10.2026, neun
  Mutationen, jede rot), `ShiftEditFormularTest`.

## Karte „So läuft ein Tag" (#197, Gegenprüfung Etappe 2)

`ui/screens/typ/TagesleisteKarte.kt`, zustandslos; Rechnung in `TagesleisteKarteLogik.rechne`. Nur
Verdrahtung der Adapter aus `tagesleiste/` (#193–#196, Regeln in den Skills Kalender, Dimmer/DND,
Hue, Persistenz); es gibt dort keine zweite Fenster-, Licht- oder Dienstzeit-Logik.

1. **Gemischte Eingabe:** Weckzeit, „Wecker an", stumm und Kategorie kommen aus dem ENTWURF (die
   Leiste rechnet sofort mit), seit #221/#222 auch Dimmen und „Nicht stören"
   (`TagesleisteKarteLogik.einstellungenAus(config, gespeicherterName, dimmenEntwurf,
   nichtStoerenEntwurf)`, auch für die feste Zeile, wenn sie „wie <dieser Typ>" ist). Hue-Regeln und
   Schichtspannen hängen am GESPEICHERTEN Namen (`gespeicherterName`) — mit dem Entwurfsnamen
   verschwände das Licht, sobald jemand ein Zeichen im Namen ändert.
2. **`tagesleisteQuellen == null` heißt „noch nicht gelesen"** und zeigt „Die Leiste wird gelesen …";
   ein Lesefehler einer Quelle macht NUR ihre Spur unbekannt („Gerade nicht lesbar: …"); sind die
   Spannen unlesbar, wird gar nicht gerechnet (kein erfundener Normaltag).
3. **Der Titel hat nie leere Anführungszeichen:** `anzeigeName` = gespeicherter Name, bei der
   Neuanlage der getippte, sonst „Neuer Typ" (am Emulator gefunden: `So läuft ein Tag „"`).
4. **„Ändere unten den Wecker – die Leiste rechnet sofort mit." steht nur, wo darunter die Karte
   „Wecker" steht** (`WeckerAbschnittLogik.zeigtWeckerKarte`).
5. **Der Link „Im Bereich „Wecker" über die ganze Woche ansehen" verlässt die Seite wie Zurück** und
   fragt bei ungespeicherten Änderungen mit demselben Gate (`rueckfrageZiel` wählt nur Text und
   Ziel); Ziel ist `navigateToMainWithTab(MainTab.WECKER)`, kein neuer `NavigationState`.
6. **Ein Hinweis der Leiste nennt bei einem noch nicht angelegten Typ den TYP als Ursache, nie den
   Kalender** (`TagesleisteAnzeige.typNochNichtAngelegt`, `TagesleisteTexte.leistenHinweis`): „Im
   Kalender steht noch kein Termin dieses Typs" stand bei der Neuanlage direkt unter dem Banner „…
   aus dem Kalender-Code N". Der Prüfer fand es; die Tests der Karte hatten es als Soll festgeschrieben.
7. **Die Leiste zeigt nur, was zur Laufzeit passiert** (Gegenprüfung Etappe 2, drei Prüfer
   unabhängig): ein ausgeschalteter Typ hat keinen Ablauf (vorher Weckpunkt, Dimmen und Licht für
   einen Typ, den `ShiftRecognitionEngine` nicht erkennt — und danach der Kalender als Ursache).
   Vierter Befund: `hellUm` und `tageslicht` hatten Vorgabewerte und wurden nie übergeben, die Leiste
   behauptete „Licht an" an Morgen, an denen die Regel entfällt. **Ein Vorgabewert „keine
   Einschränkung" an einem Adapter fällt keinem Test auf, solange kein Test den Aufrufer mit
   gesetztem Wert prüft.**

Die Blockposition (Chips bei Dienst und Rufbereitschaft) gehört der Seite wie das „+"-Feld und wird
nie gespeichert; `jetztMs` und Zone sind beim Öffnen eingefroren. **Farben:** `LeistenFarben` hell =
`FARBE` des Prototyps, dunkel aufgehellt (Test: Kontrast ≥ 3:1 zur Leiste) — eine Farbe je Spur, nicht
„Farbe heißt Zustand": die gilt für Etiketten, hier nennen Legende und Ereignisliste jede Spur beim
Namen. **Achse und Legende** sind `Layout` bzw. `FlowRow`: bei 320 dp brechen sie um, statt sich zu
überdecken. Der Umbruch-Fallback der Achse sprang bei 320 dp an, obwohl alle Beschriftungen Platz
hatten (engste Lücke 13,25 px < 4 dp = 13,5 px bei Dichte 540), und die Zeitangabe stand bis zu 64 px
neben ihrer Linie — Mindestlücke jetzt 2 dp. Der Bewerter fand es durch Pixelmessung im PNG; ein
Urteil nach Augenmaß hätte es übersehen. Tests: `TagesleisteKarteTest` (Mutationsprobe 05.11.2026,
zwölf Mutationen in einer eigenen Worktree-Kopie, jede rot).

## Textwahrheit statt Prototyp-Wortlaut — und die vorgemerkten Satztausche

Gegen den Code geprüft, Festlegungen des Betreuers in den Issues. **Vorgemerkte Sätze
tauscht, wer die Etappe baut** — sonst lügt der Text in die andere Richtung. Etappe 4 (Licht) ist
getauscht, bis auf den Kasten „Ohne Kalendereintrag".

- **„Stummer Wecker"** sagt seit #251 „Kein Ton, keine Vibration, kein Vollbild. Licht, Dimmer und
  „Nicht stören" richten sich trotzdem nach der Weckzeit – ein Lichtwecker." (vorher: Lichtregel startet
  nicht).
- **Kasten „Ohne Kalendereintrag"** sagt seit #223 „Wecker, Dimmen und „Nicht stören" kommen dann
  vom Typ „X"." (Prototyp: dazu Licht; der Text nennt es Stand
  30.12.2026 noch nicht). Der Satz zu freigegebenen Tagen
  in `OhneEintragTexte.ERKLAERUNG` nennt bewusst nur Dimmen und „Nicht stören": `tageOhneEintrag`
  stellt an freigegebenen Tagen keinen Wecker „wie <Typ>".
- **Einordnen-Hinweis** (`EinordnenTexte.KATEGORIE_HINWEIS`) nennt seit #256 auch Licht, wie die Vorlage
  (SPEC 3.2); `SchichttypTexteTest` hält den vollen Wortlaut.
- **Ruf-Kasten:** übernimmt ein nachgetragener Dienst den Tag, entfällt nur der WECKER des Rufs (#172);
  seine Spanne bleibt. Der Prototyp sagt „dessen Wecker und Einstellungen" — Dimmer und DND des
  Ruf-Typs wirken heute weiter, deshalb nur „die Wecker-Einstellung dieses Dienstes".
- **Krank-Kasten:** „der Dienst-Wecker entfällt" ja, „es gilt das hier Eingestellte" nein (Krank hat
  bis Etappe 6 keinen Wecker-Block). **Ignorieren-Kasten:** „sonst nichts im Kalender → gilt ‚Ohne
  Kalendereintrag'" und „schlägt X nicht mehr vor" stimmen; X ist das erste SICHTBARE Muster.
- **„Wecker an diesem Tag"** sagt „Stellt … einen Wecker", nicht „Klingelt" — ob er klingelt, regelt
  der Stumm-Schalter. Der Hinweis unter „Schichtdefinition aktiviert" nennt für „kein Wecker,
  Zeitfenster trotzdem" diesen Schalter (seit #168 bleibt die Spanne), nicht mehr „Stille Schicht".
- **Reset-Rückfrage und Stumm-Symbol** heißen „Stummer Wecker" und nennen Kategorien, „Wecker an
  diesem Tag" und die Wahl bei „Ohne Kalendereintrag" (`resetToDefaultsPreservingAutoAlarm` setzt
  sie zurück). Tests: `SchichttypTexteTest`.
- Der Bewerter zieht für jeden solchen Wortlaut einen Punkt ab, solange er die Festlegungen nicht
  kennt (Skill `cfalarm-ui-pruefen`).

## Layout-Funde

- **Auch ein leerer Platzhalter-`Scaffold { }` muss seinen `padding`-Parameter benutzen**
  (`Box(Modifier.padding(paddingValues))`): Lint `UnusedMaterial3ScaffoldPaddingParameter` ist ein
  Fehler, die Schleuse blockiert (`lintDebug`).
- **Eine Seite mit Textfeldern in einer `LazyColumn` braucht keinen eigenen `imePadding()`**: das
  Fenster schrumpft, der Speichern-Knopf bleibt über der Tastatur (Emulator 17.10.2026, geprüft mit
  `input text` im dritten Musterfeld).
- **Wer den Text eines `AlertDialog` verlängert, prüft ihn bei 320 dp UND Schrift 1,3** (#220); ein
  langer Text braucht `Modifier.verticalScroll(rememberScrollState())` im `text`-Slot. Die
  Reset-Rückfrage der Typ-Liste endete dort nach der Erweiterung mitten im Satz („… „Automatische
  Alarme" im"), „Das lässt sich nicht rückgängig machen." war unerreichbar. Die Knöpfe bleiben dabei
  sichtbar, und bei Schrift 1,0 passt der Text — ohne diese Prüfung fällt es nicht auf (Emulator,
  27.11.2026).
- **Ein `OutlinedButton`, der einen WERT zeigt (Uhrzeit), bekommt Fläche und Textfarbe ausdrücklich**
  (#221, `ZeitKnopf` in `ui/screens/dimmer/DimTimeControls.kt` mit `containerColor`/`contentColor`).
  Mit den Material-Vorgaben stand „22:00" grau mit blassem Rand da und sah am Emulator gesperrt aus,
  vom wirklich gesperrten Zustand kaum zu unterscheiden.
- **Ein bildschirmfüllender `Dialog`** (#224, „Weitere Optionen") braucht
  `DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)` und setzt die
  Symbolfarbe der Systemleisten am Dialogfenster selbst — mit den Vorgaben lagen Status- und
  Navigationsleiste grau abgedunkelt neben dem Blatt (Emulator, 27.11.2026). Mit
  `decorFitsSystemWindows = false` braucht die Liste darin `consumeWindowInsets(padding)` plus
  `imePadding()` (Befund des Prüfers).

## Etappe 3: die Zeile der Typ-Liste (#220)

- **Die Kurzform ist EINE Zeile:** `kurzform(definition, folgen, dimmKurz)` (`viewmodel/SchichtFolgen.kt`)
  setzt den Dimm-Text an die Stelle von „Dimmen: …"; die Zeile der Liste ruft
  `listenKurzform(definition, folgen)` (`ShiftConfigScreen.kt`) = `kurzform(…, dimmKurzform(definition))`.
  `alsText()` bleibt für `Tagesliste.kt` — „Dimmen: N Fenster" steht NUR dort. `dimmKurzform` bleibt in
  `ui.`, weil `viewmodel/` kein `ui.` importiert; ihr Wortlaut kommt aus `DimFensterAbbildung.kurzform`
  (#215), nie nachgebaut.
- **Reihenfolge:** `kein Wecker` · Dimm-Text · `Licht: …` (nur mit Wecker) · `Nicht stören: …`. Ohne
  gelesene Folgen steht nur, was die Definition allein sagt (Dimm-Text, „kein Wecker"). Dimm-Texte
  der Liste: „dimmt 20:00–Wecker" / „dimmt nach Dienst" / „N Dimm-Fenster" / „Dimmen aus"; Krank,
  Ignorieren, ein ausgeschalteter Typ und ein Typ ohne Fenster: nichts.
- **Hergang:** Lauf 1 stellte die Dimm-Kurzform als eigene Zeile über die Statuszeile, deren Abschnitt
  „Dimmen: …" blieb — jede Zeile sagte es doppelt, und alle sieben Tests der Kurzform waren grün, weil
  keiner die ganze Zeile prüfte. `TypListeKurzformTest` geht deshalb durch `listenKurzform` und prüft
  den ganzen Text samt `assertFalse(contains("Dimmen:"))`.

## Etappe 3: Dimmen und „Nicht stören" im Entwurf der Typ-Seite (#221, #222, #224)

Was der Entwurf vom Dimmen trägt und wann er schreibt (`DimmenEntwurf`, `null` = unberührt, die
Farbwärme): Skill `cfalarm-persistenz-und-auth`, `reference/persistenz.md`. Hier steht, was die Seite
damit tut.

- **Ein unberührter Teil folgt dem Gespeicherten** (#221, `TypSeiteEntwurf.nachgezogen`,
  `LaunchedEffect(definition.dimmen)`; Schalter und Fenster je für sich) — das ergänzt „Ausgangsstand
  wird beim Öffnen eingefroren". **Hergang:** `TypModellMigration` läuft bei jedem
  `MainActivity.onCreate` (Drehen, Dunkelmodus) und in der Wartung. Schrieb sie unter der offenen Seite
  Fenster, verglich `DimmenEntwurf.anwenden()` den Stand vom Öffnen mit dem neuen, hielt die nie
  angefasste Karte für geändert, und „Speichern" löschte die Fenster (Befund des Prüfers;
  `TypEntwurfDimmenTest`, vorher drei rot). „Nicht stören" (#222), das die Migration ebenfalls
  schreibt, zieht genauso nach — und so jedes weitere Feld, das ein Hintergrund-Schreiber ändern kann.
- **Dimmen und „Nicht stören" reisen als EIN JSON-Element an achter Stelle des Bundles** (#222,
  `EntwurfTeile`, beide Teile einzeln `null` = gespeicherter Stand); ein weiteres strukturiertes Feld
  kommt dort hinein, nicht als neunte Stelle. Mit `listOfNotNull` rückte eine neunte Stelle nach,
  sobald der Dimm-Teil fehlt; `TypEntwurfDimmenTest` hält die Länge 8 samt „unlesbar verwirft den
  ganzen Entwurf".
- **Die Tagesleiste bekommt jeden Teil des Entwurfs als Parameter von
  `TagesleisteKarteLogik.einstellungenAus`** (Dimmen, „Nicht stören"; `null` = gespeicherter Stand),
  nie als vorab veränderte `TagesleisteQuellen`. Der erste Bau von #222 legte den Entwurf in die
  Quellen: bei der Neuanlage gibt es dort keinen Typ zum Ersetzen, die Spur „Nicht stören" blieb bis
  „Erstellen" leer (Befund des Prüfers; Test „die Neuanlage zeigt Nicht stoeren aus dem Entwurf").
- **Hinweise:** „Nach dem Dienst" und „Nacht davor" mit Von < Bis erzeugen an „Ohne Kalendereintrag"
  kein Fenster; die Typ-Seite weist darauf hin (#221; Kodierung im Dimmer-Skill,
  `reference/typ-fenster.md`).

## Etappe 3: „Weitere Optionen" (#224, #238)

- **Ein bildschirmfüllender `Dialog` der Typ-Seite auf demselben Entwurf** — kein `NavigationState`;
  der Offen-Zustand liegt `rememberSaveable` in `TypSeiteFormular`, weil die Karte ein Listenelement
  ist. Dialog-Eigenschaften und Insets: Layout-Funde oben.
- **Was nur dort einstellbar ist und die Aussage der Karte ändert, steht auch auf der Karte**
  (`DimmenAbschnittLogik.blattHinweis`): ein Nachlauf (Titel und Schalter sagen sonst „bis Wecker")
  und der Weg zu einem Fenster ohne „Wann". Befund der Prüfer zu #224.
- **An der festen Zeile (#238)** gibt es das Blatt nur bei „Eigene Einstellungen", und jede Änderung
  schreibt sofort (nächster Abschnitt). Ein Regler, dessen Wert sofort gespeichert werden kann, gibt
  ihn erst mit `onValueChangeFinished` weiter (Zwischenstand lokal in der Composable):
  `onValueChange` feuert bei jedem Zwischenwert, und dort ist jeder Schreibaufruf ein Speichern samt
  Alarm-Abgleich. Gemessen am Emulator (28.11.2026): ein Zug von 12 auf 71 % = eine
  `SINGLETON-SAVE`-Zeile.

## Etappe 3: die feste Zeile schreibt sofort (#223, #238)

- **Die Seite „Ohne Kalendereintrag" schreibt JEDE Änderung sofort**, nicht nur die Wahl: die Karten
  reichen eine UMFORMUNG an `ShiftViewModel.aendereOhneEintrag`, gerechnet wird auf
  `ShiftUiState.ohneEintragStand` (beauftragt, noch nicht gespeichert), nie auf
  `currentShiftConfig`, und armiert wird gegen den Vorgänger-AUFTRAG, nicht gegen den gespeicherten
  Stand. Sonst überschrieb die zweite Änderung vor dem Ende des Speicherns die erste
  (`OhneEintragEinstellungenTest`, vor der Korrektur drei Fälle rot). **Falle im Test:** ein Mock, der
  beim Speichern nicht unterbricht (`doReturn` statt `doSuspendableAnswer`), zeigt den
  Vorgänger-Fehler nicht.
- **Die Kurzform der festen Zeile** nennt bei „Eigene Einstellungen" die Dimm-Kurzform (ohne Wecker),
  mit geschützten Leerzeichen wie in den Typ-Zeilen — sonst bricht „dimmt | 22:00–07:00" bei 320 dp.
- Wie Dimm- und DND-Karte dort ihre Werte bekommen (`OhneEintragAbschnittLogik`): Dimmer-Skill.

## Etappe 3: Geräte-Einstellungen und Menü (#225, #226)

- **Die Play-Pflicht-Offenlegung gibt es einmal:**
  `BedienungshilfeOffenlegung(offen: MutableState<Boolean>, eingeschaltetNichtVerbunden)` in
  `StatusPermissionCards.kt`, gerufen von der Karte im System-Status und der Zeile „Bedienungshilfe"
  in den Einstellungen; nur sie ruft `openAccessibilitySettings`. Sie schließt sich selbst über den
  übergebenen Zustand — so bleibt `DimBedienungshilfenWunschTest` („Sprung hängt am Bestätigen")
  unverändert gültig.
- **Ein Sammelhinweis über mehreren Schaltern („Eingeschaltet = bleibt stumm") wird gegen JEDEN
  Schalter der Liste geprüft**, auch gegen bedingt sichtbare Unteroptionen mit umgekehrter Polung. Der
  erste Satz galt für „Wiederholte Anrufer durchlassen" gerade nicht (Befund des Prüfers; Test
  `GeraeteDimmenNichtStoerenTest`).
- **Der Dimmer-Bereich ist weg (#226):** Menü und Rückwege im Abschnitt Navigation der `SKILL.md`
  und in `reference/navigation.md`.

## Licht am Typ und Hue-Bereich (Umbau Etappe 4, 1.60.0)

- **Die Karte „Licht (Hue)“ der Typ-Seite (`ui/screens/typ/LichtAbschnitt.kt`) liest die Regeln am
  GESPEICHERTEN Typ und schreibt sofort über `HueViewModel` (`updateRule`, `deleteRule`) - nie über den
  Entwurf. Der Schalter speichert `LichtAbschnittLogik.geschaltet` (`enabled` UND `shiftPattern` =
  gespeicherter Typname): ohne den Namen lehnt `TypLichtSchreiben` eine migrierte Kopie ("ALL") ab oder
  zieht die Regel an einen anderen Typ. Bedienbar ist eine Zeile nur, wenn
  `TypLichtSchreiben.zielTyp`/`traeger` genau diesen Typ treffen (verdeckter gleichnamiger Typ: gesperrt
  mit Grund). Die Typ-Seite zeigt `HueUiState.error` in der Karte; `MainScreen` räumt ihn beim Betreten
  und Verlassen der Seite. `LichtAbschnittLogik.HOECHSTZAHL` spiegelt das private `MAX_RULES_PER_SHIFT`
  (Test legt am echten Use-Case bis zur Grenze an).** **Die Rückfrage „Verwerfen?“ nennt schon
  Gespeichertes (`TypSeiteTexte.mitLichtHinweis`), und der Name eines Schalters trägt kein Zustandswort
  (an/aus sagt TalkBack selbst).** Hergang: #254, Test `LichtAbschnittTest`, drei Mutationen je rot.
  (#254)
- `rueckfrageZurWoche` entfällt (Ersatz: `rueckfrageZiel` vom Typ `VerlassenNach` in `TypSeite.kt`): die
  Rückfrage „Verwerfen?“ kennt drei Ziele - Typ-Liste, Bereich „Wecker“ und Bereich „Philips Hue“.
  Hergang: Die Karte „Licht“ führt ohne Bridge in den Hue-Bereich und verlässt die Seite damit wie der
  Wecker-Link (`reference/typ-seite.md`, Absatz zum Gate). (#254)
- **Die Typ-Seite zeigt die Karte „Licht (Hue)“ bei Krank und Ignorieren nur, wenn der GESPEICHERTE Typ
  Lichtregeln trägt (nie bei der Neuanlage): ausgegraut, nicht schaltbar, ohne „+“, „×“ möglich, eigener
  Fuß `LichtFuss.KATEGORIE_WECKT_NICHT`. Ob die Karte steht und ob die Seite die Bridge-Ziele abfragt,
  sagt EIN Prädikat `LichtAbschnittLogik.zeigtAbschnitt(kategorie, definition, neu)` (Kategorie aus dem
  Entwurf). Dimmen und „Nicht stören“ bleiben dort ausgeblendet.** Hergang: Mit der Regel-Liste fiel der
  einzige Ort für solche Regeln (Migration, Kategoriewechsel) weg; gezählt und in der Warnkarte genannt
  waren sie weiter (Betreuer-Entscheidung Runde 2, Test `LichtAbschnittTest`). (#255)
- **Einordnen-Hinweis (`EinordnenTexte.KATEGORIE_HINWEIS`), Untertitel von „Schichttypen einrichten“
  (`SCHICHTTYPEN_UNTERTITEL` in `SettingsTabContent.kt`) und die Urlaub-Beschreibung stehen jetzt wie in
  der Vorlage (mit „Licht“ bzw. „und Dimmer“); `SchichttypTexteTest` hält alle drei im vollen
  Wortlaut.** Hergang: Seit Etappe 3 steht das Dimmen am Typ, seit #254 das Licht; die Urlaub-Zeile kam
  als Nachtrag ins Issue (#230). (#256)

## Ruf-Abfrage auf der Leiste ab 18 Uhr am Vortag (Umbau Etappe 5, 1.61.0)

- **Die Tagesleiste zeigt die Ruf-Abfrage ab 18:00 am Vortag: `tagesleiste()` legt bei Rufbereitschaft
  mit Dienstzeit den Balken „Ruf-Abfrage“ von Minute 0 (`VORTAG_BEGINN_MIN`, der linke Rand) bis zum
  Ende der Dienstzeit; `rufAbfragen` ist das Vortagsraster (0, 60 … bis ausschließlich Beginn) plus das
  Raster ab Beginn – dieselbe Folge wie `RufbereitschaftAbfrage.naechsteAbfrage` (#272), und
  `TagesleisteTest` hält beide gegeneinander (`folgeDerKette` startet vor 18:00 am Vortag). Ereignisse
  bei Minute 0 („Vortag 18:00“): „Rufbereitschaft: Kalender wird ab jetzt stündlich geprüft“ (ersetzt
  das An-Ereignis am Beginn) und „Erinnerung: TimeOffice kurz öffnen“; „Stündliche Prüfung endet“
  bleibt. Ohne Dienstzeit und bei anderen Kategorien gibt es weder Spur noch Erinnerung.** Bewusste
  Abweichung vom Prototyp (`Main.dc.html` Zeile 919 zeichnet die Spur nur über die Spanne; SPEC E13).
  Hergang: #273, Test `TagesleisteTest` („Rufbereitschaft fragt ab 18 Uhr am Vortag ab …“, ohne die
  Änderung rot: Balken ab 780 statt 0, keine Erinnerung); die Literale der Tests „das Ruf-Raster gleicht
  der Folge aus naechsteAbfrage“ (38 statt 10 Punkte) und „das Ende selbst gehoert nicht mehr zum
  Raster“ (0..2100 statt 1680..2100) änderten sich bewusst, weil die Leiste jetzt die Vortagstermine
  zeigt. (#273)
