# Licht am Schichttyp (Umbau Etappe 4, 1.60.0)

Seit 1.60.0 stehen die Lichtregeln am Schichttyp (`ShiftDefinition.licht`); der Hue-Store hält nur noch
die Bridge und den eingefrorenen Altbestand (für einen Revert). Speicherform, Migration und
Schreibstelle der Konfiguration: Skill `cfalarm-persistenz-und-auth`, `reference/persistenz.md`.
Karte und Editor: Skill `cfalarm-ui-und-navigation`, `reference/typ-seite.md`.

## Inhalt

- Speicherform und Übernahme des Altbestands
- Ausführen: wer die Regeln liest
- Schreiben und Ziel-Abgleich
- Stummer Wecker = Lichtwecker
- Anzeigen und Hue-Bereich

## Speicherform und Übernahme des Altbestands

- **`shiftPattern` einer am Typ gespeicherten Regel hat keine Bedeutung (der Ort sagt den Typ; wer
  ausführt, setzt den Typnamen ein) und braucht deshalb KEINEN Eintrag im Umbenennungs-Nachzug;
  gespeichert wird es wortgleich.** Die feste Zeile „Ohne Kalendereintrag“ hat kein Licht (E8: ohne
  Weckzeit kein Licht). Eine Regel ohne `id` bekommt bei jedem Lesen eine neue (`generateId()`),
  `mitRegeln` schreibt sie fest – hingenommen. (#246)
- **Die heutigen Hue-Regeln kommen über die reine Funktion `TypLichtUebersetzung.uebersetze(config,
  altRegeln)` an die Typen: Regel mit Namen an den ERSTEN Typ dieses Namens (`passtAufSchicht`, id
  bleibt, kein Durchfallen auf einen zweiten gleichnamigen Typ), `UNIVERSAL_SHIFT_PATTERN` (vor dem
  Namen geprüft) als Kopie an jeden Typ außer Krank/Ignorieren mit der id `TypLichtUebersetzung.kopieId`
  = `<Länge der Alt-id>:<Alt-id>@<Typ-id>`; an einem stummen Typ kommt JEDE Regel mit `enabled = false`
  an. Die Zähler (`uebernommen`, `kopiert`, `stummAbgeschaltet`, `verwaist`, `schonBelegt`) erklären
  jede Altregel fürs Migrations-Log.** Hergang: Ohne Längenpräfix ergäben „x@y“ an „z“ und „x“ an „y@z“
  dieselbe id, und `getRule`/`deleteRule` träfen zwei Typen; am Lichtwecker (stumm, heute ohne Hue)
  ginge nach Paket E sonst Licht an (Test `TypLichtUebersetzungTest`, sechs Mutationen je rot). (#247)
- **Der Hue-Store hat keinen Kanarienvogel wie `dim_modell_migration`. Hat ein Leser `hue_settings` im
  Prozess vor dem Entsperren gelesen, liest die Licht-Migration danach still `[]` und setzt `lichtStufe`
  endgültig. Deshalb fragt jeder neue Leser des Hue-Stores im Prozessstart vorher
  `NutzerEntsperrung.istEntsperrt()`.** Hergang: Laut Messung vom 01.10.2026 (Skill Persistenz) hält
  DataStore das Leer für den ganzen Store. In #248 nur stichprobenhaft geprüft: `AlarmReceiver` liest
  Hue hinter `userUnlocked`, `HueBridgeConnectionManager` initialisiert erst nach dem Entsperren. Am
  28.11.2026 am Emulator mit PIN belegt (Lauf 2): Prozess gesperrt gestartet (`RUNNING_LOCKED`, pid
  unverändert nach dem Entsperren), `lichtStufe 0` und 5 Regeln im Store – die erste Licht-Zeile nach
  `BOOT_COMPLETED` nannte „5 Hue-Regel(n)“. Der Nachweis gilt für den Stand von #248; ein neuer
  `directBootAware`-Leser braucht ihn erneut. (#248)

## Ausführen: wer die Regeln liest

- **Die Hue-Ausführung (Weckzeit-Pfad, Vorab-Sonnenaufgang, dessen Planung, Auto-Aus) liest die
  Lichtregeln am Typ: `HueRuleUseCase.getAllRules()` baut bei JEDEM Aufruf eine `TypLichtQuelle` aus der
  STRIKT gelesenen Schicht-Konfiguration (`TypLichtQuelle.Leser`, Hilt: `HueModule` →
  `getCurrentShiftConfig()`); Lesefehler = Fehlschlag, kein Rückfall auf den Hue-Store, auch nicht bei
  `lichtStufe = 0`. Je Regel wird `shiftPattern` mit dem Typnamen ÜBERSCHRIEBEN; gleichnamige Typen: der
  erste gewinnt. Geschrieben wird seit #250 ebenfalls am Typ; nur `renameShiftPattern` schreibt noch den
  Hue-Store (Altbestand) – und seine Nachprüfung liest deshalb den Hue-Store, den sie schreibt, nicht
  `getAllRules()`.** Hergang: Die Migration (#247) lässt bei den Kopien einer allgemeinen Regel `"ALL"`
  stehen – ohne das Überschreiben feuerte jede Kopie bei jedem Wecker; die Nachprüfung über
  `getAllRules()` sähe Typnamen statt des geschriebenen Bestands (Test `TypLichtQuelleTest`, sechs Fälle
  rot gegen den alten Lesepfad). Der Kotlin-Default des neuen Konstruktor-Parameters
  (`Leser.NICHT_VERBUNDEN`) scheitert absichtlich – ein Test, der ihn vergisst, sieht einen Fehlschlag
  statt „keine Regeln“. (#249)
- **Die Testhilfe `lichtAmTyp(regeln, *schichten)` (in `TypLichtQuelleTest.kt`) hängt alte
  Regel-Fixtures über die ECHTE `TypLichtUebersetzung` an Typen; der Hue-Store der Tests bleibt leer,
  sonst bestünden sie auch mit der alten Quelle. Eine allgemeine Regel landet nur an Typen, deren Namen
  der Test nennt.** (#249)
- **Die Licht-Migration (`TypModellMigration.lichtSchritt`) plant nach einem GESCHRIEBENEN Licht-Schritt
  den Vorab-Sonnenaufgang einmal neu (`HueSmartScheduler.recalculateSchedule()` über `dagger.Lazy`,
  best-effort, `runCatching` um `get()` UND Aufruf) – nie nach Dimmen/DND allein, nie bei „schon
  erledigt“, „verschoben“ oder „gescheitert“. Armiert wird weiter nichts. Ein Fehler beim Neuplanen
  kippt den Ausgang nicht.** Hergang: Seit #249 liest die Hue-Ausführung die Regeln am Typ.
  `scheduleSunriseStarts()` räumt zuerst alle `SUNRISE_START`-Aufträge ab und liest dann
  `getAllRules()`; vor dem Licht-Schritt (`lichtStufe 0`) tragen die Typen keine Regeln. In der Wartung
  nach einem Play-Update läuft die Planung beim Prozessstart, die Migration erst nach dem Sync – ohne
  Neuplanen fehlte die Rampe bis zum nächsten Anlass (bis zu 24 h; zur Weckzeit springt das Licht ohne
  Rampe auf den Endzustand). Betreuer-Entscheidung in #249 (Option A). Beim Import plant es dadurch
  zweimal (Migration und `ConfigBackupUseCase.import`), harmlos: abräumen und `REPLACE`. Test
  `TypModellMigrationTest` (Abschnitt „Vorab-Sonnenaufgang neu planen“, zwei Fälle rot ohne den Aufruf).
  (#249)

## Schreiben und Ziel-Abgleich

- **`createRule`, `updateRule`, `deleteRule` und `reconcileTargets` schreiben am Typ über die reinen
  Funktionen `TypLichtSchreiben` in EINER Transaktion. Ziel beim Anlegen = der erste Typ mit dem Namen
  `shiftPattern` (dieselbe Funktion `wirksameTypen` wie `TypLichtQuelle`); „Alle Schichten“ wird
  abgelehnt (`GRUND_ALLE_SCHICHTEN`); `MAX_RULES_PER_SHIFT` zählt die Regeln des Typs; eine id, die
  irgendein Typ trägt, wird nicht neu angelegt. Träger einer id: erst die wirksamen, dann die verdeckten
  Typen; Löschen und Ändern treffen GENAU EINE Regel (die erste dieser id). Ändern mit anderem Typnamen
  zieht um; eine unbekannte id wird angelegt (wie der alte Upsert `updateScheduleRule`). Der
  Ziel-Abgleich läuft je Typ mit `HueTargetReconciler` (alle Typen, auch verdeckte), nur geänderte Typen
  werden neu kodiert; der Hue-Store wird nicht mehr abgeglichen (eingefroren). `renameShiftPattern`
  zieht weiter nur den Altbestand nach.** Hergang: Die alte Löschstelle (`removeAll` im Hue-Store) traf
  jede Regel mit der id; am Typ hätte das bei doppelten ids (Fremdbestand) an jedem Typ gelöscht. Die
  Kopien einer früher allgemeinen Regel tragen eigene ids (`kopieId`). Test `TypLichtSchreibenTest`
  (Mutationen „alter Weg“ und „an jedem Typ löschen“ je rot). Die Neuplanung des Vorab-Sonnenaufgangs
  bleibt beim Aufrufer (`HueViewModel.regelAktion`, Import); einen Wecker-Abgleich braucht eine
  Lichtregel nicht – `ShiftViewModel.observeExternalConfigChanges` löst ihn bei offener App trotzdem aus
  (#258). (#250)
- **Der Regel-Editor am Typ (`HueRuleConfig.typId`) nimmt als Schicht den GESPEICHERTEN Typnamen
  (`HueRuleFormState.amTyp`, nie den Entwurfsnamen), schreibt über `HueViewModel.speichereRegelAmTyp`
  (Upsert, eine id je Editor-Sitzung) und navigiert erst nach Erfolg (`navigateBackNachSpeichern`). Gibt
  es den Typ nicht (Neuanlage, gelöscht), geht er ohne Speichern zurück. Die Kurzregel „Regel speichern
  navigiert sofort weg“ gilt nur noch ohne Typ.** Hergang: Die Typ-Seite renderte `HueUiState.error` bis
  #254 nicht (seitdem zeigt ihn ihre Karte „Licht“) – „höchstens 10 Lichtregeln“ oder ein Schreibfehler
  wären unsichtbar gewesen (Test `HueRuleFormStateTest`, „Speichern landet am Typ …“). (#252)

## Stummer Wecker = Lichtwecker

- **Stummer Wecker = Lichtwecker (SPEC E8, 3.3 Punkt 5): der `AlarmReceiver` führt die Hue-Regeln auch
  beim stillen Wecker aus (`AlarmReceiver.fuehreWeckvorgangAus`: `still` nimmt nur den Ton-Dienst weg;
  Hue hinter `userUnlocked`, unter `HUE_EXECUTION_BUDGET_MS`, mit `weckzeitFuerHue`),
  `HueSmartScheduler.sonnenaufgangsKandidaten` plant den Vorab-Sonnenaufgang auch für ihn,
  `sonnenaufgangNochGedeckt` lässt ihn beim Feuern laufen (Kurzregel „derselbe aktive, nicht stille
  Wecker“ heißt jetzt „derselbe aktive Wecker“), und die Licht-Spur der Tagesleiste zeigt ihn. „beide
  Pfade gleich“ gilt weiter, jetzt mit Licht.** Hergang: Im stillen Zweig gibt es keinen
  Vordergrunddienst; den Prozess halten `goAsync()` und der PARTIAL-Wake-Lock bis zum Ende der
  Hue-Regeln. Mehr braucht es nicht, weil Rampe (Bridge-Übergang in `startSunrise`) und Auto-Aus
  (Bridge-Zeitplan `scheduleBridgeAutoOff`) auf der Bridge laufen; der handyseitige
  `followUpScope`-Timer hängt nur an der Vorschau. Test `AlarmReceiverStilleHueTest` (Mutation „alter
  Ausstieg bei still“ rot), `HueSonnenaufgangGedecktTest` („still deckt ihn“; ohne die Änderung plante
  der Planer die Rampe, und der Worker verwarf sie beim Feuern). (#251)
- **`LichtStatus.StilleSchicht` entfällt samt Text `STILLE_SCHICHT` („aus (stille Schicht)“) in
  `SchichtFolgen`: eine stille Schicht zählt ihre Hue-Regeln wie eine laute (Ersatz:
  `LichtStatus.Regeln`). Die Regel für Zwillinge: ein Filter, der „bei Stille kein Licht“ meint,
  entfällt (`WeckerTage.lichtMoeglich`/`lichtOhneEintrag` – das Licht-Kärtchen erscheint auch am Tag
  eines stummen Weckers; `HueViewModel.naechsteWeckzeitFuer` – der Regel-Editor zählt den stummen Wecker
  als nächste Weckzeit fürs Tageslicht-Urteil). Ein Filter, der „klingelt nicht“ meint, bleibt
  (`AlarmSkipUseCase.naechsterKlingelnderWecker`, `NaechsterWeckerKarte`, `Tagesliste`).** Hergang: Lauf
  1 von #251 stellte nur Receiver, Planer und Tagesleiste um; die Anzeigen hätten an einem
  Lichtwecker-Tag dann kein Licht gezeigt (oder ein späteres Tageslicht-Urteil), obwohl es kommt –
  derselbe Fehlertyp wie die Licht-Spur in #195, diesmal in Gegenrichtung. Tests `SchichtFolgenTest`,
  `WeckerTageTest` („Stumm: das Licht startet trotzdem“ fängt beide Filter, weil `lichtMoeglich` jeden
  Tag trifft), `TageslichtUrteilTest`; alle drei gegen das alte Verhalten rot. (#251)

## Anzeigen und Hue-Bereich

- **Auch die ANZEIGEN lesen das Licht am Typ: Tagesleiste (`ShiftViewModel.tagesleisteQuellen`) und
  Statuszeile je Typ (`schichtFolgen`) nehmen die Regeln aus der Naht der Laufzeit
  (`TypLichtQuelle(config).regeln`) und wählen sie wie `findApplicableRules` (`geltendeLichtRegeln`:
  `enabled`, `passtAufSchicht`, mit Ort `laeuftBeiTageslicht`; die Leiste filtert zusätzlich Regeln ohne
  schaltbares Ziel). Am Typ gibt es keine allgemeine Regel mehr: `Texte.ALLGEMEINE_REGEL` entfällt samt
  dem Wortlaut „allgemeine Regel“ (Ersatz: nur die Regeln dieses Typs; `LichtStatus.Regeln.allgemeine`
  ist immer 0). `hueStand()` und `HueStand` entfallen (Ersatz: `bridgeEingerichtet()` für den Wert, die
  Regeln aus der Konfiguration). Eine Neuanlage zeigt kein Licht, auch wenn ihr Entwurfsname einem
  anderen Typ gleicht.** Hergang: Seit #249 führt die Laufzeit nur noch die Regeln am Typ aus; die
  Anzeigen zeigten weiter den eingefrorenen Hue-Store (Test `TagesleisteQuellenTest` „Leiste und
  Laufzeit …“ gegen den echten `HueRuleUseCase`). (#253)
- **Lichtregeln gibt es in der Oberfläche nur noch am Schichttyp. `HueRuleCard`, `ShiftPatternCard`,
  `DunkelheitEtikett`, `hueShiftPatternLabel`, `isUniversalShiftPattern`, `UNIVERSAL_SHIFT_LABEL`,
  `HueViewModel.createRule`, `waehlbareSchichtNamen` und `HueRuleFormFehler.SCHICHT_FEHLT` entfallen
  (Ersatz: Karte „Licht (Hue)“ der Typ-Seite, `speichereRegelAmTyp`, `waehlbareSchichttypen`).
  `UNIVERSAL_SHIFT_PATTERN` und `passtAufSchicht` bleiben in der Laufzeit (Altbestand bis Etappe 9).**
  (#255)
- **Ein nicht zuordenbares Ziel wird dem Typ über die Regel-id zugeordnet (`unbekannteZieleAmTyp` →
  `TypLichtSchreiben.traeger`), nie über `shiftPattern` oder `uiState.scheduleRules` (die kennen
  verdeckte gleichnamige Typen nicht, und eine migrierte Kopie trägt „ALL“). Ist kein Typ bestimmbar,
  bleibt die Zeile stehen, nur nicht antippbar. Der Hue-Tab liest bei jedem Betreten Regeln und Lampen
  neu, sobald die Bridge verbunden ist – geändert wird am Typ, ohne das zeigte die Karte ein längst
  behobenes Ziel weiter.** Hergang: #255; früher führte „Regeln prüfen“ in die Liste, deren Öffnen den
  Abgleich auslöste. Die Statistik „Regeln“ zählt `getAllRules()`, also die wirksamen Typen; Regeln
  eines verdeckten Typs laufen nie und zählen nicht. (#255)
- **Ein Bridge-Aufruf, den kein Tipp ausgelöst hat (Neulesen beim Betreten des Hue-Tabs), läuft nur bei
  erteiltem lokalem Netzwerkzugriff (`braucheLokaleNetzwerkFreigabe`) und öffnet nie den Systemdialog.**
  Hergang: Der erste Stand von #255 rief `refreshLightTargets()` am Berechtigungstor vorbei;
  `LocalNetworkPermissionGateTest` kennt nur die Aufrufe hinter Knöpfen und blieb grün. (#255)
