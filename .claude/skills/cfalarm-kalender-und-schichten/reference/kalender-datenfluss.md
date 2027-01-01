# Kalender-Datenfluss und Schicht-Aenderungen — Hergang

> Hergang zu den Kurzregeln in `CLAUDE.md` und in der `SKILL.md` daneben: welcher Bug die
> Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde.
> Jede Zeile hier hat einmal echten Schaden verhindert — im Zweifel gilt sie, nicht die Intuition.

## Inhalt

- `CalendarStateHolder` ist eine Einbahnstraße
- Laden gehört ausschließlich dem `CalendarViewModel`
- Endlosschleifen-Bremse im Kalender-`LaunchedEffect` von `MainScreen`
- Der Collector der Kalenderauswahl nimmt sich wieder auf (`retryWhen`)
- Eine unvollständige Eventliste ist KEINE Löschgrundlage — und „unvollständig" hat zwei
- Kein Fehler darf als leeres Erfolgsergebnis durchrutschen
- Ganztägige Termine gehen durch `CalendarEventConverter`
- Nachgeladen wird immer ein PRÄFIX, nie eine Seite ab Offset
- `loadEventsForSelectedCalendars()` braucht einen Generation-Counter, kein einfaches
- Neue Properties in `CalendarViewModel` (und jedem anderen ViewModel mit `init{}`-Block)
- Kein echtes Push möglich, bewusst nicht versucht
- Die Rückkehr in die App gleicht ab — und der Startpfad fragt Google, nicht den Zwischenspeicher (1.48.0)
- Rufbereitschaft: stündliche Abfrage statt Warten auf die 6h-Wartung (16.09.2026)
- Die Notification-Entscheidung lebt INNERHALB von `AlarmUseCase.syncAlarms()`, nicht bei dessen
- Der allererste Sync (z. B. nach Neuinstallation) flutet nicht
- Den letzten Kalender abwählen IST eine Löschgrundlage — ein leeres Ladeergebnis nicht
- Umbau Schichttyp: Weckzeitpunkt, „Ohne Kalendereintrag" und die Dienstzeit der Tagesleiste (eigener Abschnitt am Ende)
- Ruf-Abfrage ab dem Vorabend (Umbau Etappe 5, 1.61.0)

---

- **`CalendarStateHolder` ist eine Einbahnstraße**: `CalendarViewModel` schreibt hinein, liest nie
  daraus; einziger Leser ist `ShiftViewModel`. Wer Events lädt und nur dorthin schreibt,
  aktualisiert die `CalendarUiState` nicht — und die rendert Home.
- **Laden gehört ausschließlich dem `CalendarViewModel`** (`refreshData(forceRefresh = true)`
  aktualisiert beides und trägt Fehler in den State). Keinen zweiten Ladepfad einbauen — genau der
  hat den stummen Retry erzeugt.
- **Endlosschleifen-Bremse im Kalender-`LaunchedEffect` von `MainScreen`** (Bedingung
  `availableCalendars.isEmpty() && error == null`): automatisches Nachladen nur ohne Fehler. Sonst:
  Laden scheitert → `isLoading` false → Effect erneut → Liste leer → laden … im Sekundentakt gegen
  die Google-API (real passiert bei 401). Nicht entfernen.
- **Der Collector der Kalenderauswahl nimmt sich wieder auf (`retryWhen`).** Das `collect` lag in
  einem `try/catch`: der ERSTE Upstream-Fehler beendete es für die gesamte Prozesslaufzeit, und es
  gibt keinen zweiten Aufrufer von `initializeFromDataStore()`. Danach stand
  `_selectedCalendarIds` dauerhaft auf `emptySet()`, obwohl Kalender ausgewählt sind — für eine
  Wecker-App genau die gefährliche Leere, die diese Klasse an anderer Stelle bekämpft. Im
  Direct-Boot-Prozess (der `BootReceiver` injiziert dieses Repository) ist der Fehler garantiert:
  CE-Store nicht lesbar. Nach dem Entsperren wäre er lesbar, deshalb 10 Versuche mit wachsendem
  Abstand statt endgültigem Aus.
- **Eine unvollständige Eventliste ist KEINE Löschgrundlage — und „unvollständig" hat zwei
  Quellen.** `syncAlarms()` entfernt im Delta-Sync jeden bestehenden Alarm, dessen `eventId` in der
  übergebenen Liste fehlt; „Termin gelöscht" und „Termin fehlt in diesem Ausschnitt" sind auf der
  reinen Liste **nicht unterscheidbar**. Die zwei Quellen:
  1. **Teilerfolg**: `getCalendarEventsWithCache()` liefert bei einem Ausfall EINZELNER Kalender
     bewusst `Result.success` mit den Events der überlebenden. Für die Anzeige richtig — als
     Löschgrundlage tödlich: fällt der Dienstplan-Feed aus, während der private Kalender antwortet,
     findet KEIN Schicht-Alarm mehr seinen Treffer.
  2. **Lazy-Präfix**: der Vordergrund-Ladevorgang holt pro Kalender nur die ersten **10** Events
     (`observeCalendarSelection` → `initialPageSize = 10`), während `totalEvents` den vollen
     14-Tage-Bestand zählt. Bei mehr als zehn Schichten in 14 Tagen — für einen Schichtplan der
     Normalfall — löschte jedes App-Öffnen die spätesten Wecker samt „Schicht entfällt"-Meldung.

  Deshalb: **jeder löschende Konsument geht über `getCalendarEventsWithStatus()` und prüft
  `CalendarFetchOutcome.isComplete`** (Vorbild `previewTimelineWithStatus()` — die Unvollständigkeit
  muss über die Grenze kommen, sonst ist sie beim Leser eine ununterscheidbar kurze Liste).
  Betroffen und umgestellt: `BootReceiver` (Validierung nur bei vollständigem Abruf),
  `AlarmMaintenanceService`, `CalendarPreAlarmRefreshWorker` (der gefährlichste — er läuft **3 h vor
  der Weckzeit**) und `CalendarViewModel` (fordert bei gekürzter Anzeige die vollständige Liste
  nach, `isEventListCompleteForAlarmSync` als reine Funktion daneben).
  **Auch der `CalendarStateHolder` trägt die Vollständigkeit mit** (`eventsComplete`): sein Leser
  `ShiftViewModel.triggerAlarmCreationFromConfigUpdate()` gibt die Liste an `syncAlarms()` weiter,
  bekam aber genau das Lazy-Präfix. Das Flag steht bewusst an der GRENZE statt als Prüfung im
  einzelnen Leser — ein künftiger dritter Leser erbt die Falle sonst erneut (gleiche Überlegung wie
  beim zentralen Master-Pause-Backstop). `clearEvents()` setzt es auf `false`: leer UND „vollständig"
  wäre die gefährlichste Kombination. **Wer einen neuen `syncAlarms()`-Aufrufer ergänzt, muss diese
  Frage beantworten** — die Zwillinge sind hier zweimal übersehen worden, beide Male erst beim
  eigenen Nachlesen gefunden, nicht durch eine Prüfrunde.
  **Drei Aufrufer bleiben absichtlich auf `getCalendarEventsWithCache()`, weil sie NICHTS löschen**
  (nachgesehen, nicht vermutet — bitte nicht erneut als Befund melden): der `loadAll`-Zweig von
  `CalendarViewModel.loadEventsForSelectedCalendars()` und `startBackgroundSync()` (beide reine
  Anzeige bzw. Cache-Wärmung) sowie der Verbindungstest in
  `BootReceiver.performCalendarIntegrationRestoration()`, der ausschließlich `isSuccess` auswertet.
- **Kein Fehler darf als leeres Erfolgsergebnis durchrutschen** — für eine Wecker-App ist „leer" die
  gefährlichste Lüge, und `syncAlarms()` deutet eine leere Eventliste als „keine Schichten" und
  löscht ALLE Alarme (System, Repository, Direct-Boot-Spiegel). Vier Stellen sind deshalb festgelegt:
  `CalendarUseCase.getCalendarEventsWithCache()` wirft bei **Totalausfall** aller angefragten
  Kalender den ersten Fehler (Teilerfolg bleibt Erfolg — gleiche Abgrenzung wie
  `CalendarViewModel.resolveCalendarAuthorizationOutcome()`; für löschende Konsumenten reicht das
  aber NICHT, siehe den Punkt darüber); `CalendarPreAlarmRefreshWorker` und
  `AlarmMaintenanceService` haben zusätzlich je ein eigenes Leerlisten-Gate (zweite
  Verteidigungslinie, weil jeder künftige Aufrufer dieselbe Falle erbt);
  `CalendarSelectionRepository.getCurrentSelectedCalendarIds()` liest den **DataStore**, nicht den im
  prozess-kalten Start noch nicht hydrierten `StateFlow` (Startwert `emptySet` hieß „keine Kalender
  ausgewählt" und verbrauchte den Worker-Job endgültig). Der `StateFlow` bleibt Quelle für reaktive
  Beobachter.
- **Ganztägige Termine gehen durch `CalendarEventConverter`** (rein, testbar) und setzen
  `CalendarEvent.isAllDay`. Der `value` eines `date`-Feldes ist UTC-Mitternacht, in Europe/Berlin also
  01:00/02:00 lokal — vorher stand „Deine Schicht beginnt um 02:00" in Notification/Vollbild, das
  DND-Dienstzeit-Fenster begann um 02:00, und wegen des end-exklusiven `end.date` war das Event ~24 h
  zu lang. Der Konverter leitet den Kalendertag zonenunabhängig aus dem UTC-Wert ab und macht daraus
  lokale Tagesgrenzen (00:00 bis 23:59 des LETZTEN Tages). **`weckzeitpunkt()` (früher
  `calculateAlarmTime()`, #192) überspringt die Nachtschicht-Vortags-Heuristik bei `isAllDay`**: ein
  ganztägiger Eintrag hat keinen Schichtbeginn,
  gegen den „danach" prüfbar wäre. Ohne diesen Zusatz weckte die Standard-Spätschicht (12:30) einen
  ganzen Tag zu früh — und am Schichttag gar nicht.
- **Nachgeladen wird immer ein PRÄFIX, nie eine Seite ab Offset.** Der Erst-Ladevorgang holt PRO
  Kalender die ersten 10 Events; `getCalendarEventsLazy(alle Kalender)` schneidet dagegen aus der
  sortierten **Vereinigung**. Bei mehr als einem Kalender ist „je Kalender die ersten 10" kein Präfix
  dieser Vereinigung: die Nachlade-Seite lieferte bereits angezeigte Events erneut, während ein Block
  dazwischen fehlte. Real: dieselbe Event-Id zweimal in einer `LazyColumn` mit `key = { event.id }` →
  `IllegalArgumentException "Key … was already used"` → Absturz beim Scrollen; ohne Absturz doppelte
  Schichten auf Home. Deshalb `offset = 0, maxEvents = bereits angezeigt + limit` — das kostet nichts,
  weil `getCalendarEventsLazy()` intern ohnehin alles holt und erst danach schneidet.
  `mergeMoreEvents()` dedupliziert und sortiert zusätzlich defensiv (bei gleicher Id gewinnt die
  frische Fassung, sonst bliebe eine verschobene Schicht auf der alten Uhrzeit stehen).
  `loadMoreEvents()` **liest** die `eventLoadGeneration` nur, zieht keine eigene Nummer (Nachladen ist
  ein Anhänger, kein neuer Ladevorgang — sonst würgt es ein laufendes
  `loadEventsForSelectedCalendars()` als „überholt" ab) und setzt `isLoadingMoreEvents` auch beim
  Verwerfen zurück.
- **`loadEventsForSelectedCalendars()` braucht einen Generation-Counter, kein einfaches
  In-Flight-Flag** (anders als `loadAvailableCalendars()` direkt daneben). Zwei legitime Trigger
  (`observeCalendarSelection()`s Collector UND `refreshData(forceRefresh=true)`, z. B. der
  „Aktualisieren"-Button) dürfen beide feuern — ein Boolean-Gate würde den zweiten schlucken statt
  seine (eigentlich aktuelleren) Ergebnisse durchzulassen. `eventLoadGeneration` (`AtomicLong`)
  zieht jeder Aufruf beim Start eine Nummer; VOR JEDEM Schreiben in `_localUiState`/
  `CalendarStateHolder` — inklusive des allerersten `isLoading = true`-Writes und des
  Lazy-Loading-Resets, nicht nur der späteren Zwischen-/Endergebnisse — prüft er, ob er noch
  aktuell ist. Ein erster Fix-Versuch prüfte nur die späteren Writes und ließ einen bereits
  überholten Aufruf trotzdem `isLoading = true` setzen und Events leeren, bevor er sich selbst
  erst am Ende als überholt erkannte — das ließ die UI mit hängendem Spinner und leerer Liste
  zurück, schlimmer als der ursprüngliche Bug.
- **Neue Properties in `CalendarViewModel` (und jedem anderen ViewModel mit `init{}`-Block)
  gehören VOR den `init{}`-Block, nicht danach.** Kotlin initialisiert Property-Initializer und
  `init{}`-Blöcke strikt in Textreihenfolge. `viewModelScope.launch{}` läuft auf
  `Dispatchers.Main.immediate` — bereits auf dem Hauptthread synchron bis zum ersten echten
  Suspend-Punkt. Da `observeCalendarSelection()`s Quelle ein `StateFlow` mit sofort verfügbarem
  Wert ist, feuert `.collect{}` beim allerersten Sammeln SOFORT, noch während der eigenen
  Objekt-Konstruktion. Stand `eventLoadGeneration` textuell nach `init{}`, griff der Code beim
  allerersten App-Start auf `null` zu — `NullPointerException`, real am Fairphone reproduziert
  (05.08.2026), von keinem der 329 Unit-Tests gefangen (sie bilden dieses exakte
  Hilt-Konstruktions-Timing nicht nach). Alle 5 anderen ViewModels mit `init{}`
  (`ShiftViewModel`/`AuthViewModel`/`AlarmViewModel`/`HueViewModel`/`MainViewModel`) wurden
  geprüft und deklarieren korrekt alles vor `init{}`. In `CalendarViewModel` standen danach noch
  `isCalendarLoadingInProgress`/`lastCalendarLoadTime` hinter `init{}` — harmlos nur zufällig, weil
  ihre Initializer (`false`/`0L`) genau den JVM-Feld-Defaults entsprechen; bei einem Nicht-Default
  oder Objekt-Typ hätte der Initializer nach `init{}` überschrieben, was der synchron gestartete
  Collector schon gesetzt hat. Jetzt vor `init{}`, neben `eventLoadGeneration`.

### Schicht-Änderungs-Notification & Pre-Alarm-Refresh (seit v1.20.0)

- **Kein echtes Push möglich, bewusst nicht versucht.** Google Calendar Push (`events.watch`)
  braucht eine öffentlich erreichbare, domain-verifizierte HTTPS-Callback-URL — ein Android-Gerät im
  Hintergrund hat keine. Stattdessen: `CalendarPreAlarmRefreshScheduler` plant pro anstehendem Alarm
  (max. 14 Tage Lookahead, max. 10 Jobs — Vorbild `HueSmartScheduler`) einen WorkManager-
  `OneTimeWorkRequest` 3h vor der jeweiligen Weckzeit (`CalendarPreAlarmRefreshWorker`, `NetworkType.
  CONNECTED`), der `syncAlarms()` mit frischen Events anstößt. WorkManager statt Exact-Alarm, weil
  ein paar Minuten Verzug hier tolerierbar sind (Vorbild:
  `hue/scheduling/workers/PreAlarmHealthCheckWorker`, gleiches Muster). Reduziert die Lücke, schließt
  sie aber NICHT — eine Änderung, die erst innerhalb der letzten 3h vor dem Alarm eintrifft (wie der
  Rufbereitschafts-Abruf vom 03.08.2026, der den Sync nur zufällig rechtzeitig erreichte), bleibt
  weiterhin auf die nächste 6h-Wartung angewiesen. `reschedule()` läuft über `ZeitkettenArmierer`:
  nach Boot und Wartung (`armiereNebenketten`) und seit 1.48.0 nach jedem gelungenen Sync im
  Vordergrund (`planeNachVordergrundSync`, siehe den Abschnitt zur Rückkehr unten) — jeweils
  best-effort im eigenen try/catch.
- **Rufbereitschaft: stündliche Abfrage statt Warten auf die 6h-Wartung (16.09.2026).** Der Fall,
  der die Lücke oben real gekostet hat: Rufbereitschaft (AD1, stiller Wecker 05:00 korrekt
  gefeuert). 08:10 lief die 6h-Wartung und übersprang die Kalender-Abfrage zu Recht (Daten 6 h
  alt, Puffer > 7 Tage, nächster Wecker 59 h entfernt). 08:51 rief der Chef an und trug in
  TimeOffice einen Spätdienst ein (Weckzeit 12:30). Nächster Wartungslauf: 14:10. Der
  3h-Vorab-Worker kannte den Wecker nicht, weil es ihn noch nicht gab. Um 13:26 öffnete der
  Nutzer die App: „Skipping alarm in the past: Spätschicht". Kein Fehler in der Weckerkette —
  es fehlte eine Abfrage im Fenster 08:51–12:30, und zwar an dem Tag, an dem die App WUSSTE, dass
  ein Abruf wahrscheinlich ist. Das damalige Lade-Gate (bis 1.47) zu ändern hätte nichts
  genützt, und auch das Laden bei jedem Lauf seit 1.48.0 hilft hier nicht (08:10 lag vor dem
  Eintrag, 14:10 nach der Weckzeit); es fehlten die Läufe dazwischen. Deshalb
  `service/RufbereitschaftAbfrage`: solange eine Spanne mit `ShiftDefinition.isOnCall` läuft, jede
  volle Stunde ab Spannenbeginn (seit #272 zusätzlich ab 18:00 am Vortag) ein exakter Alarm, der den regulären Wartungslauf mit
  `forceSync = true` startet (eine Wartungsimplementierung, eigene Kette — Regeln im
  Wecker-Skill). Am 16.09. hätten 09:00, 10:00, 11:00 und 12:00 den Dienst gesehen. Rest-Lücke
  bewusst akzeptiert: ein Abruf weniger als eine Stunde vor der Weckzeit; enger als stündlich
  wäre an einem ganzen Rufbereitschaftstag ein Akku-Preis für wenig Gewinn.
  **Warum ein Flag am Schichttyp und keine Liste**: „AD1 ist Rufbereitschaft" weiß nur der Nutzer
  seiner Station. Die DND-Steuerung hatte dafür schon eine Chip-Auswahl (`dnd_oncall_shifts`);
  eine zweite daneben für die Abfrage wäre eine zweite Wahrheit und eine weitere über den NAMEN
  gebundene Liste im Umbenennungs-Nachzug gewesen. Deshalb `ShiftDefinition.isOnCall` als einzige
  Quelle, der Schalter im Schicht-Editor (mit dem WARUM im Text), die DND-Chips durch eine
  Auskunft ersetzt, die alte Liste per `RufbereitschaftMigration` übernommen (App-Start,
  6h-Wartung, Import; Marker ist der Altschlüssel selbst). Sichtbar ist die Kette in der
  Status-Karte „Hintergrunddienst" („nächste Kalender-Abfrage um HH:MM").
- **Die Notification-Entscheidung lebt INNERHALB von `AlarmUseCase.syncAlarms()`, nicht bei dessen
  vier Aufrufern.** `ShiftChangeNotifier` wird auf der Implementierung injiziert, NICHT auf
  `IAlarmUseCase` — das Interface bleibt unverändert. Wer einen fünften Aufrufer von `syncAlarms()`
  hinzufügt, bekommt die Notification automatisch, ohne selbst etwas zu tun. Alle drei
  Notifier-Aufrufe (Create/Update/Delete-Zweig) stehen in einem eigenen `try/catch` — eine
  fehlgeschlagene Notification darf die eigentlich kritische Alarm-Synchronisation niemals
  beeinträchtigen oder rückgängig machen.
- **Der allererste Sync (z. B. nach Neuinstallation) flutet nicht.** `isFirstSync =
  existingAlarms.isEmpty()` unterdrückt `notifyCreated()` gezielt nur für diesen einen Fall — jede
  danach neu erkannte Schicht (z. B. Rufbereitschaft → aktivierte Schicht) benachrichtigt normal.
  `notifyUpdated()` hat eine eigene Schwelle (Zeit-Delta ≥10min ODER Schichtname geändert), damit
  Rundungsrauschen nicht flutet.


- **Die Schicht-Änderungs-Notification feuert auch nach einer reinen DEFINITIONS-Änderung**, nicht
  nur bei einer echten Dienstplan-Änderung in TimeOffice — live ausgelöst am 14.08.2026 („AD1:
  06:30 → 05:00, Wecker angepasst"). Das ist folgerichtig (der Sync sieht eine geänderte Weckzeit
  und kann die Ursache nicht unterscheiden), aber beim Deuten von Nutzer-Meldungen wissenswert:
  eine solche Meldung heißt nicht zwingend, dass sich der Dienstplan geändert hat.

## Die Rückkehr in die App gleicht ab — und der Startpfad fragt Google (1.48.0)

**Der Befund (12.10.2026, Fairphone, Debug-Log):** Die Chefin plante am Vormittag einen S2 auf
einen Rufdienst-Tag. Er kam um 19:30 in CF-Alarm an, rund zehn Stunden später. Etwa 6,5 h davon
lagen bei TimeOffice (trägt erst beim Öffnen ein, siehe `timeoffice.md`), aber 3,5 h in CF-Alarm:
Google hatte den Dienst ab 15:52, und die App zeigte ihn bis 19:25 nicht. Zwei Ursachen:

1. **Geladen wurde nur, wenn das `CalendarViewModel` NEU entstand.** Drei Rückkehrten (16:47,
   18:18, 18:54) aus einer anderen App luden nichts; das ViewModel überlebte im Hintergrund.
2. **Jedes Öffnen schob die 6h-Wartung nach hinten** (Regeln dazu im Wecker-Skill, Termin-Merker).

**Die Regeln für 1.:**

- **Entschieden wird an EINER Stelle**: `CalendarViewModel.sollBeiRueckkehrLaden` (rein, unter
  Test). Laden, wenn der letzte Ladebeginn älter als `RUECKKEHR_FRISCH_MS` (5 min) ist ODER in der
  Zukunft liegt (Uhr zurückgestellt), ODER wenn `last_event_load_time` (jeder Lauf von
  `AlarmMaintenanceService`) neuer ist als der letzte Ladebeginn — dann zeigte die App einen
  älteren Stand als den, nach dem die Wecker schon gestellt sind. NICHT laden, wenn das ViewModel
  noch nie geladen hat: dann lädt gerade der Startpfad, und der App-Start lüde doppelt. Die 5
  Minuten verspricht die Website wörtlich (`troubleshooting.html#abgleich`); `RueckkehrAbgleichTest`
  hält beides zusammen.
- **Ausgelöst ab STARTED, nicht in `onResume`**: `onResume` feuert auch nach jedem
  Berechtigungsdialog, ohne dass die App verlassen wurde. `MainActivity.beobachteRueckkehrUndHintergrundAbruf`
  (ein `repeatOnLifecycle(STARTED)`-Block, kein `onStart`-Override mehr).
- **Solange die App offen ist, zählt jeder neue Hintergrund-Abruf** (Review 1.48.0). Die zwei
  Abgleiche nach „TimeOffice öffnen" kommen typischerweise, während der Nutzer schon wieder in
  CF-Alarm ist; sie stellten die Wecker neu, die Übersicht blieb alt. Derselbe Block beobachtet
  `AlarmMaintenanceService.beobachteLetztenTerminabruf()` und führt jeden neuen Wert durch
  dieselbe Entscheidung. Der Flow löst den Store erst beim Sammeln auf, damit ein Fehler im
  `catch` landet statt die Activity zu reißen.
- **Eine wiederhergestellte Activity greift auf das ViewModel zu** (Review 1.48.0). Sonst nur,
  wenn ihr Lazy schon initialisiert ist (auf dem Anmeldebildschirm soll kein ViewModel samt
  Token-Prüfung entstehen). Aber: Ein Konfigurationswechsel im Hintergrund (dunkles Design per
  Zeitplan, Schriftgröße) baut die Activity bei der Rückkehr neu — ihr Lazy ist leer, das
  ViewModel lebt weiter, und genau diese Rückkehr lud nichts. Nach einem Prozesstod entsteht ein
  neues ViewModel; die Rückkehr lädt dann nicht doppelt (noch nie geladen).
- **Derselbe Ladeweg**: `loadEventsForSelectedCalendars(forceRefresh = true, loadAll = false)` —
  Generation-Counter, Vollständigkeits-Sperren und Alarm-Sync inklusive. Bewusst NICHT
  `refreshData()`: das setzt die Paginierung zurück und lädt ALLE verfügbaren Kalender vor.
  `forceRefresh = true` überspringt den Lazy-Reset, die alte Liste bleibt bis zur neuen stehen.
- **Der Zwischenspeicher wird vorher verworfen — auch beim ERSTEN Abruf jedes ViewModels.** Der
  Lazy-Pfad liest `CalendarEventCache` (15 min, prozessweit) unabhängig von `forceRefresh`. Ohne
  Verwerfen hätte eine Rückkehr 5–15 min nach dem letzten Laden die alte Liste noch einmal gelesen.
  Und der Startpfad eines NEUEN ViewModels (nach „Zurück" auf der Übersicht unter Android 8–11,
  oder wenn ein Hintergrundlauf den Prozess gestartet hat) fand die Liste eines früheren Abrufs
  vor und nannte sie „Abgeglichen um <jetzt>" (Review 1.48.0). Ein eigener Merker
  (`zwischenspeicherBeimStartVerworfen`) statt `letzterLadebeginn == null`: der wird auch bei leerer
  Auswahl gestempelt. GRENZE (bewusst offen): Wechsel von Auswahl oder Vorausschau laden ohne
  Verwerfen.
- **„Abgeglichen um HH:MM"** (Karte „Kalender-Events") ist der Ladebeginn des letzten VOLLSTÄNDIG
  gelungenen Abrufs. Ein Teilerfolg erneuert ihn nicht (der fehlende Kalender ist meist der
  Dienstplan), die Abwahl des letzten Kalenders leert ihn.
- **Nach dem Sync im Vordergrund plant `ZeitkettenArmierer.planeNachVordergrundSync()`
  Pre-Alarm-Refresh und Rufbereitschafts-Abfrage neu** (Review 1.48.0) — aus `CalendarViewModel`
  und `ShiftViewModel`. Ein um 23:30 beim Zurückkehren angelegter Wecker für 04:30 bekam sonst
  keinen Vorab-Abgleich, wenn die nächste Wartung erst um 05:00 kam. Dimmer und DND bleiben
  draußen: ihr `enable()` schaltet sofort am Gerät (`applyCurrentState`), ein Blick in die App
  soll nichts umschalten; ihre Fenster zieht die nächste Wartung nach (offener Punkt im Memory).

**Verworfen:** ein zweiter Ladepfad für die Rückkehr (Einbahnstraße, Generation-Counter); die
Rückkehr an `onResume`; ein Neuladen bei JEDER Rückkehr (jeder Wechsel in TimeOffice, Kamera oder
einen Dialog wäre ein Abruf bei Google).

**Nicht versucht, offen:** ein Content-Trigger auf dem `CalendarProvider` (JobScheduler/WorkManager
`addContentUriTrigger`), der feuert, sobald die Kalender-Synchronisation des Geräts etwas ändert
— näher an einem echten Push als alles hier. Spike im Memory `project_offene_punkte`.

## Der Teilerfolg: richtig gesperrt, aber unsichtbar (v1.26.0)

Die Sperren oben sind richtig — und genau deshalb war dieser Fall so schwer zu sehen.

Sind mehrere Kalender ausgewählt (privat + TimeOffice-Dienstplan) und **einer** davon dauerhaft
unerreichbar (gelöscht, Freigabe entzogen, Feed-Quelle abgeschaltet), ist jede Eventliste
unvollständig. Alle vier `isComplete`-Sperren greifen und verhindern das Löschen. Sie verhindern
damit aber auch, dass **jemals wieder etwas angelegt** wird: `AlarmMaintenanceService`,
`CalendarPreAlarmRefreshWorker` und `BootReceiver` kehren zurück, bevor `syncAlarms()` läuft. Die
bestehenden Wecker klingeln der Reihe nach und laufen aus, nichts wächst nach — nach etwa zwei
Wochen ist der Bestand leer, ohne eine einzige Meldung.

Gefunden in der Prüfrunde vom 18.08.2026. Bis dahin stand `failedCalendars` ausschließlich im Log
und in den Sperren selbst.

**Was daraus folgt, und was ausdrücklich NICHT:**

- **In der APP ist nur der Teilerfolg neu** (die Hintergrund-Warnung meldet seit v1.43.7 auch den
  Totalausfall, siehe den nächsten Abschnitt). Fallen ALLE Kalender aus, ist das der Autorisierungsfall
  (`resolveCalendarAuthorizationOutcome()` → `calendarAuthorizationValid = false`) mit eigener,
  handlungsfähiger Meldung. `CalendarUiState.unavailableCalendarIds` bleibt dann bewusst leer —
  zwei Warnungen für dieselbe Lage sind schlechter als eine.
- **AUSSER alle FEHLEN (seit v1.43.6)** — 404 oder 403 ohne Scope-Mangel, also gelöscht oder
  nicht mehr freigegeben (`FehlschlagArt.KALENDER_FEHLT`). Dann stehen sie wie beim Teilerfolg in
  `unavailableCalendarIds` (dazu der Merker `alleKalenderFehlen`): beim Namen, soweit Google ihn
  noch kennt (ein gelöschter steht nicht mehr in der Kalenderliste, dann die Anzahl), mit „Aus
  Auswahl entfernen" und der Rückfrage, wenn danach keiner mehr bliebe; die Übersicht sagt
  „Kalender nicht gefunden". Abruf- und Kontingentgrenzen (403 `rateLimitExceeded` u. a.) zählen
  NICHT dazu — Google nennt sie vorübergehend, sie kommen als `NetworkError`
  (`istVoruebergehendeAblehnung`). Vorher hieß das
  „Autorisierung verloren", und „Kalender-Zugriff erneuern" änderte an einem gelöschten Kalender
  nichts. Ein einziger Anmelde-Fehlschlag darunter macht es wieder zum Autorisierungsfall.
- **AUSSER alle scheiterten nur an der Verbindung (seit v1.43.5).** Dann ist es
  `kalenderNichtErreichbar` („Google Kalender nicht erreichbar — die gestellten Wecker
  bleiben"), der Zugriff gilt weiter als gültig. Am 30.09.2026 am Fairphone: Flugmodus plus
  Abgleich ergab „Kalender-Autorisierung verloren", und „Kalender-Zugriff erneuern" erneuerte
  einen Zugriff, der nie weg war. Die Einstufung ist dieselbe wie in der Wartung
  (`WartungTokenFehler.istNetzursache`); ein offline gescheiterter Token-Refresh kommt deshalb
  als `AppError.NetworkError` aus `CalendarUseCase.resolveAccessToken()`. Die rote Karte hängt am
  letzten Terminabruf, NICHT am Token — nach jeder gelungenen Autorisierung lädt MainActivity
  deshalb über `AuthViewModel.kalenderZugriffErneuert` neu; ohne das blieb sie nach dem
  Erneuern stehen.
- **Die IDs, nicht die Anzahl.** „Irgendein Kalender ist nicht abrufbar" lässt sich nicht abwählen.
  `failedCalendars` ist deshalb nur noch eine abgeleitete Property von `failedCalendarIds`.
- **Der Name kann fehlen, und das ist in Ordnung.** `availableCalendars` lädt seitenweise (20 pro
  Seite); ein ausgewählter Kalender kann noch gar nicht darin stehen. Dann nennt der Text die
  Anzahl statt eines geratenen Namens. Sind zwei betroffen und nur einer auflösbar, wird KEINER
  genannt — sonst wählt der Nutzer einen ab und wundert sich, dass die Meldung bleibt.
- **Die App entfernt nie selbst.** Aus demselben Grund: „ID fehlt in `availableCalendars`" ist kein
  Beweis für „gelöscht". Eine selbsttätige Bereinigung wäre bei einer vorübergehenden Störung genau
  die „leer ist die gefährlichste Lüge"-Falle, nur auf der Auswahl statt auf den Events. Es gibt
  einen Knopf, und der gehört dem Nutzer.
- **Dieser Knopf hat seit v1.30.0 eine zweite Wirkung, und deshalb eine Rückfrage.** Trifft
  „Aus Auswahl entfernen" den LETZTEN ausgewählten Kalender, ist es keine Bereinigung mehr, sondern
  eine Abwahl — und die räumt alle kalenderbasierten Wecker der nächsten zwei Wochen samt der
  Dienstzeit-Fenster für Dimmer und DND (siehe den Abschnitt unten). Der Anlass ist dabei häufig
  vorübergehend (Server- oder Freigabestörung), also etwas, das von allein vergeht. Deshalb prüft
  `entfernenWuerdeAuswahlLeeren()` gegen die AKTUELL ausgewählten IDs (nicht gegen eine gemerkte
  Anzahl — die Liste der nicht abrufbaren stammt aus dem letzten Ladevorgang) und stellt vorher die
  Frage; der harmlose Ausweg ist der hervorgehobene Knopf, „Trotzdem entfernen" der unauffällige.
  Die Texte sind Konstanten, damit ein Test sie festhalten kann: der Text IST hier die Zusicherung —
  er muss die Folge benennen („alle Wecker der nächsten zwei Wochen", „selbst gestellte bleiben")
  und das Abwarten anbieten.
- **Vorübergehend ≠ dauerhaft.** Ein Funkloch während des Abrufs erzeugt dieselben
  `failedCalendarIds`. Die Karte zeigt das sofort (sie ist ohnehin nur sichtbar, wenn jemand
  hinsieht), die BENACHRICHTIGUNG erst, wenn dieselbe ID zwei aufeinanderfolgende Wartungsläufe
  scheitert. Eine Wecker-App, die grundlos warnt, wird stumm geschaltet — und dann fehlt auch die
  echte Warnung.
- **Der Notifier wird VOR der `isComplete`-Sperre und AUCH mit leerer Menge aufgerufen.** Stünde er
  dahinter, sähe er ausschließlich Störungen und verstummte nach der ersten nie wieder; ohne die
  leeren Läufe erführe er nie, dass sich ein Kalender erholt hat.
- **Sein Gedächtnis endet an der Gerätegrenze — auf BEIDEN Wegen.** Ein mitgereistes „schon
  gemeldet" macht aus einer nie ausgesprochenen Warnung eine erledigte und heilt nicht von selbst:
  `neuZuMelden = beharrlich − bereitsGemeldet` bleibt leer, solange die Störung anhält, und der
  abschließende `intersect` hält die ID fest. Der Konfigurations-Export nimmt die beiden Merker
  deshalb nicht mit (`ConfigBackupFilter`, v1.40.4), Googles Auto-Backup und der Gerätetransfer
  räumt `DeviceLocalFlagsGuard` beim Gerätewechsel (v1.40.5). Der Schalter daneben ist eine echte
  Einstellung und reist mit. Hergang: Skill `cfalarm-persistenz-und-auth`,
  `reference/geraetewechsel-und-export.md`.

**Am Emulator durchgemessen (18.08.2026)**, mit einer nicht existierenden Kalender-ID in der echten
Auswahl — die API antwortet darauf mit 404, also genau wie bei einem gelöschten Kalender:
Teilerfolg erzeugt (`1/2 Kalender nicht abrufbar`), die 8 bestehenden Wecker blieben unangetastet,
Karte zeigte Text und Knopf, Lauf 1 schwieg, **Lauf 2 meldete**, Lauf 3 wiederholte nicht, und nach
dem Tippen auf „Aus Auswahl entfernen" lief der Sync sofort wieder an (8 → 9 Alarme).

**Bekannte Kleinigkeit:** Die Entprellungs-Merker werden erst vom nächsten WARTUNGSLAUF geräumt,
nicht schon beim Entfernen des Kalenders. Wer denselben Kalender innerhalb dieses Fensters (max.
6 h) wieder hinzufügt, während er noch kaputt ist, bekommt keine erneute Benachrichtigung — die
Karte zeigt ihn trotzdem. Bewusst nicht behoben: der Aufwand stünde in keinem Verhältnis.

## Die Hintergrund-Warnung auch beim Totalausfall (v1.43.7)

**Die Lücke (Fairphone-Test 30.09.2026, am Code belegt):** Scheiterten ALLE ausgewählten Kalender,
kehrte `performMaintenance()` zurück, BEVOR sie `CalendarUnavailableNotifier.onFetchOutcome()`
fragte. Der Notifier sah nur Teilerfolge. Gerade der Hauptfall – der meist EINZIGE
Dienstplan-Kalender fehlt dauerhaft – blieb im Hintergrund stumm; die App zeigte es nur beim
Öffnen. Widersprach der CLAUDE.md-Regel „ein Zustand, der den Sync dauerhaft anhält, muss
sichtbar sein".

**Was jetzt gilt:**

- **Totalausfall: alle angefragten Kennungen an den Notifier**, mit derselben Entprellung (zweiter
  Lauf in Folge, einmal). Die Art (`Ausfall`) bestimmt NUR den Text, nie die Entprellung:
  `KALENDER_FEHLT` → `ALLE_NICHT_GEFUNDEN`, jede andere Nicht-Netz-Ursache (abgelehnte Anmeldung,
  abgeschnittene Liste, Unbekanntes) → `ALLE_NICHT_ABRUFBAR`. Die Einstufung (`fehlschlagArt()`,
  `istNetzbedingterFehlschlag()`) liegt seither in `calendar/KalenderFehlschlag.kt` – vorher im
  ViewModel, aus `service/` nicht importierbar.
- **Ausnahme: reine Verbindung → der Notifier wird GAR NICHT gefragt.** Ein Aufruf mit Kennungen
  meldete nach zwei Läufen „nicht abrufbar" für ein Funkloch, einer mit leerer Menge hieße „erholt"
  und räumte das Gedächtnis. Anhaltende Netzstörungen des ganzen Geräts meldet der Token-Schritt.
  **Bekannte, offene Grenze:** Der Refresh läuft über die Play-Dienste, der Abruf über das Netz der
  App. Eine Netzsperre nur für CF-Alarm oder dauerhafte 5xx/429/Kontingent-403 (alles
  `NetworkError`) bleiben deshalb still. Zwei Varianten liegen beim Eigentümer (Memory
  `project_offene_punkte` §5).
- **Mischfall entscheidet der ERSTE Fehler.** `getCalendarEventsWithStatus()` wirft beim
  Totalausfall den `AppError` des ersten gescheiterten Kalenders, `SafeExecutor` lässt ihn
  unverändert (`CalendarUseCaseFailureSemanticsTest` hält das fest). Keine Vertragsänderung.
- **Der Tipp führt frisch in den System-Status** (`EINSTIEG_KALENDER_WARNUNG`: Tab wechseln UND
  `refreshData(forceRefresh = true)`). Der bloße Start-Intent holte eine laufende App mit altem Tab
  und dem Abruf von VOR dem Ausfall nach vorn („API-Zugriff OK") – der Nutzer hielt die Warnung
  für einen Fehlalarm. Eigener Request-Code 2203.
- **Der Intent MUSS filtergleich mit dem Launcher-Intent sein** (`MainActivity.einstiegIntent()`,
  MAIN + LAUNCHER, ohne `setPackage`). Ohne das wurde der Meldungs-Intent zum Basis-Intent eines
  neuen Tasks, und jeder spätere Launcher-Start legte eine WEITERE MainActivity obendrauf
  (Emulator 30.09.2026: zwei Einträge im Task; danach eine). Die Dimmer-Meldung war genauso
  gebaut und nutzt denselben Helfer. Weitere explizite MainActivity-Intents ohne MAIN/LAUNCHER
  (AlarmClockInfo-Show-Intents, Notausgang, Pausen-Hinweis) sind älter und offen (Memory §5).
- **Zurückgenommen wird, sobald keiner der GEMELDETEN Kalender mehr scheitert** – auf drei Wegen:
  ein Abruf ohne sie (`onFetchOutcome`), ein Abgleich gegen die AUSWAHL (`gleicheAuswahlAb`, in der
  Wartung VOR jedem Ausstieg, auch vor dem Token-Schritt) und die Master-Pause (`ruhen`, beginnt
  die Entprellung neu). Der Abgleich war nötig, weil die Wartung nach einer Abwahl oft nicht bis
  zum Abruf kommt – ohne Auswahl nie, und am Token-Schritt kann sie schon vorher aussteigen (bis
  1.47 endete sie außerdem meist am inzwischen entfallenen Lade-Gate). Die Warnung „die
  bereits gestellten bleiben" stand dann auf Dauer neben geräumten Weckern. Bewusst KEIN
  `onFetchOutcome(emptySet())` dafür: das hieße „abgerufen und erholt". Bleibt eine Lücke von bis
  zu 6 h, wenn der Nutzer über das Launcher-Symbol öffnet und abwählt (der Tipp auf die Meldung
  räumt sie per autoCancel sofort).
- **Der Text ist ein Schnappschuss und muss wahr bleiben, solange er steht.** Beim Totalausfall
  hieß er erst „Google findet KEINEN ausgewählten Kalender mehr" bzw. „bei mehreren Versuchen in
  Folge keinen". Liefert danach ein anderer Kalender wieder (Teilausfall), bleibt die Meldung
  stehen – der gemeldete scheitert ja weiter – und behauptete das Falsche. Jetzt „Mindestens ein
  ausgewählter Kalender …". Die Karte der Übersicht darf „keinen" sagen: sie wird bei jedem
  Zeichnen neu berechnet. Verworfen: die Art der stehenden Meldung zu speichern und sie zu
  ersetzen – ein neuer Merker müsste in `ConfigBackupFilter` UND `DeviceLocalFlagsGuard`.
- **Kein Entfernen-Rat beim Totalausfall**: beim letzten Kalender wäre es eine Abwahl, die alle
  Wecker der nächsten zwei Wochen räumt; die App fragt dort und bietet zuerst einen anderen an.

**Am Emulator durchgemessen (30.09./01.10.2026)**, mit einer nicht existierenden Kalender-ID als
EINZIGER Auswahl: Lauf 1 still, Lauf 2 „Kalender nicht gefunden", Lauf 3 ohne Wiederholung; im
Flugmodus (Token noch gültig) keine Warnung; nach dem Zurückschreiben der echten Auswahl nahm der
Abgleich die Warnung VOR dem Abruf zurück. Wartungsläufe auf Bestellung per Zeitzonenwechsel
(Memory `env_emulator_trigger_alarm`).


## Den letzten Kalender abwählen IST eine Löschgrundlage — ein leeres Ladeergebnis nicht (v1.30.0)

Der `else`-Zweig von `observeCalendarSelection()` leerte beim Abwählen des LETZTEN Kalenders nur
Eventliste und `CalendarStateHolder` — **ohne jeden Alarm-Sync**. Das Abwählen EINES von mehreren
Kalendern räumte dessen Wecker korrekt ab (der Delta-Sync des nächsten Ladevorgangs entfernt jeden
Alarm, dessen `eventId` fehlt); beim letzten gab es diesen nächsten Ladevorgang nicht mehr. Und
danach war **kein Pfad mehr zuständig**: 6h-Wartung, `CalendarPreAlarmRefreshWorker` und der
`ShiftViewModel`-Pfad steigen bei leerer Auswahl bzw. leerer Eventliste alle VOR `syncAlarms()` aus,
und der `BootReceiver` armiert die gespeicherten Alarme sogar aktiv neu. Folge: Die Oberfläche zeigte
„kein Kalender ausgewählt" und null Termine, während das Gerät **bis zu 14 Tage weiter nach dem
entfernten Dienstplan weckte** und zu dessen Dienstzeiten dimmte. Abstellen ließ sich das nur durch
Einzellöschung jedes Weckers oder die Master-Pause.

**Warum das hier erlaubt ist, obwohl „leer" sonst die gefährlichste Lüge ist:** Diese Leere stammt
nicht aus einem Abruf, sondern aus einer ausdrücklichen Nutzeraktion. Ein gescheiterter Abruf kann
den Pfad gar nicht erreichen — er ist doppelt abgesichert:
1. `hasSeenNonEmptySelection` — es muss ein Übergang „war ausgewählt → ist es nicht mehr" sein, nicht
   der leere Startwert des noch nicht hydrierten `StateFlow`.
2. Eine Rückfrage direkt beim DataStore über `getCurrentSelectedCalendarIds()`. Sie unterscheidet
   „wirklich leer" von „nicht lesbar" (`Result.failure`) — bei Zweifel wird NICHT geräumt, und der
   Widerspruch (Oberfläche sagt „kein Kalender", Wecker stehen weiter) wird gemeldet.

Geräumt wird über `syncAlarms(emptyList(), config)` statt über eigenes Löschen: dessen Leerlisten-
Zweig ist genau der schonende — er schreibt `persistShiftSpans(emptyList())` (sonst dimmen Dimmer und
DND weiter nach dem alten Dienstplan; `syncAlarms()` ist der EINZIGE Schreiber des `ShiftSpanStore`),
räumt mit `keepManualAlarms = true` (ein manueller Wecker stammt nicht aus dem Kalender) und hält die
Löschreihenfolge ein (erst `cancelSystemAlarm()`, dann `deleteAlarm()`). Das Abwählen zieht außerdem
eine neue `eventLoadGeneration` — sonst überholt ein noch laufender Ladevorgang das Leeren und legt
Wecker aus genau den Terminen an, die der Nutzer soeben entfernt hat.

### Der dauerhafte Räumauftrag — und warum er eine Gegenfrage braucht

`NonCancellable` schützt gegen den Abbruch der Coroutine, **nicht gegen den Prozesstod** — und beim
nächsten App-Start ist die leere Auswahl der Ausgangszustand, der Übergang also nicht mehr erkennbar
(`hasSeenNonEmptySelection` ist per Konstruktion falsch). Die naheliegendste Geste, Abwählen und die
App sofort wegwischen, trifft genau dieses Fenster. Deshalb der `PendingDeselectionCleanupStore`:
gesetzt **VOR** dem Räumen (danach bliebe genau die Lücke offen, die er schließen soll), gelöscht
erst nach nachweislichem Erfolg, abgearbeitet von der 6h-Wartung (`AbwahlRaeumauftrag`) — ganz ohne
die App. Scheitert das Festhalten selbst, wird trotzdem geräumt: dann ist der Auftrag nur nicht
prozessfest, also so gut wie vorher, aber nicht schlechter.

**Die Gegenfrage ist der Kern:** Die Wartung liest die Kalenderauswahl **selbst erneut** und verwirft
einen hinfällig gewordenen Auftrag. Ohne diese Gegenfrage wird ein dauerhafter Auftrag zur veralteten
Absicht, die später Wecker löscht — genau daran ist der baugleiche Merker für das Abmelden
gescheitert: er wusste nur „ein Abmelden ist unfertig", nie „der Nutzer ist noch abgemeldet",
sperrte deshalb nach einer Neuanmeldung bei JEDEM Neustart die Wiederherstellung und ließ die
Wartung alle Wecker des neuen Kontos löschen. Er wurde deshalb ersatzlos zurückgebaut.

**Die Gegenrichtung, ebenso bewusst:** Der Auftrag wird **nicht** schon aufgelöst, sobald wieder ein
Kalender ausgewählt ist. Bis v1.29.2 geschah genau das, begründet damit, dass der Sync des folgenden
Ladevorgangs jeden verwaisten Alarm entferne. Dieser Sync läuft aber nicht in jedem Fall: er sitzt
hinter der Prüfung „Eventliste nicht leer" und steigt zusätzlich fail-safe aus, wenn die Liste nicht
nachweislich vollständig ist. Liefert der neu gewählte Kalender null Termine, passiert gar nichts —
und mit dem gelöschten Auftrag fängt es auch die Wartung nicht mehr auf. Aufgelöst wird deshalb erst,
wo es BELEGT ist: nach einem gelungenen Sync über einer nachweislich vollständigen Eventliste.

**Ausdrücklich offen gelassen:** Ist die Master-Pause aktiv, steht ohnehin kein Wecker — der Auftrag
ist dann gegenstandslos und wird gelöscht, ohne zu syncen (ein Sync während der Pause würde über den
zentralen Backstop zusätzlich einen schwebenden Snooze abbrechen, was eine Kalender-Abwahl nicht tun
soll).

## Eine feste Notification-ID für n Meldungen eines Laufs (v1.30.0)

`ShiftChangeNotifier` postete alle drei Meldungsarten unter der konstanten ID **2202**. Die Aufrufer
in `syncAlarms()` sind aber Schleifen über den GESAMTEN Bestand (`notifyDeleted` je entferntem,
`notifyUpdated`/`notifyCreated` je neuem Alarm): `notify()` mit gleicher ID ERSETZT die stehende
Meldung, von n Meldungen eines Sync-Laufs überlebte also nur die letzte — auch quer über die Arten
hinweg. Ausgerechnet „Schicht entfernt", die Meldung, die dem Nutzer den WEGFALL eines Weckers sagt,
verschwand damit am ehesten, weil ein später verarbeitetes „Neue Schicht erkannt" sie überschrieb.
Ein Dienstplanwechsel, der mehrere Tage auf einmal ändert, ist der Normalfall, nicht der Ausnahmefall.

Gelöst als **sammelnde Meldung** (Anzahl plus Einzelposten) statt pro-Alarm abgeleiteter IDs: Letztere
hätten bei einem großen Wechsel die Leiste überschwemmt und mussten gegen die übrigen vergebenen IDs
abgegrenzt werden (2002 ist der Wecker). Die Sammlung wird pro Lauf zurückgesetzt und darf über
Prozessgrenzen hinweg nicht lügen; der Notifier darf den Sync weder ausbremsen noch werfen — er läuft
mitten in der Alarm-Erzeugung.

## Offline-Anzeige der naechsten Schicht (01.10.2026)

**Was war.** Ohne Verbindung ist die Terminliste zwangslaeufig leer; die Karte „Naechste Schicht"
hiess deshalb „Keine Schicht erkannt" (der Grund darunter stimmte), und der System-Status zeigte
„Schicht-Erkennung" rot mit „Keine Schichten erkannt" - eine Aussage ueber die Erkennung, die
offline niemand pruefen konnte. Entscheidung des Eigentuemers: den letzten bekannten Stand stehen
lassen, als alt gekennzeichnet.

**Warum aus dem `ShiftSpanStore` und nicht aus gespeicherten Terminen.** `docs/privacy.html` (3.1)
sagt zu: Termininhalte nur kurzzeitig im Arbeitsspeicher, dauerhaft nur die abgeleiteten Schichten
(Name + Uhrzeit). Ein Termin-Speicher fuer die Offline-Anzeige haette das gebrochen - und die
Erklaerung ist Grundlage der OAuth-Verifizierung. Der Spannen-Bestand ist genau „Name + Uhrzeit",
liegt schon persistent vor und wird nur aus `syncAlarms()` geschrieben.

**Nur Anzeige.** `LetzterSchichtStand` wird im `ShiftViewModel` gelesen und nur von
`HomeTabContent.offlineAngezeigteSchicht()` und `StatusTabContent.schichtErkennungDetails()`
benutzt. Der `CalendarStateHolder` bekommt nichts davon; kein Sync sieht ihn.

**Der Zeitstempel heisst „Schichtliste vom", nicht „letzter Kalender-Abgleich"** (adversariale
Review 01.10.2026, vier bestaetigte Befunde): `replaceAll()` laeuft auch OHNE Abgleich (Abmelden,
Abwahl des letzten Kalenders, ein Sync nach einer Schichttyp-Aenderung ueber die Termine im
Arbeitsspeicher), und umgekehrt laufen Abgleiche, ohne dass geschrieben wird (Master-Pause und
Automatik aus steigen vor `persistShiftSpans` aus). Wahr ist in allen Zweigen nur: so alt ist die
LISTE. Eine nie geschriebene Liste (frische Installation) liefert `null` - kein erfundener Stand.

**Der Satz ueber die Wecker haengt am Zustand**: „Die gestellten Wecker bleiben" nur ohne
Master-Pause und mit eingeschalteter Automatik; sonst derselbe Zusatz wie in
`noShiftExplanation()` (hoechstens einer, die Pause hat Vorrang).

Ein Review-Befund wurde 3/3 widerlegt: „nach einem Kalenderwechsel A -> B zeigt die Karte offline
Schichten aus A" - nicht als neuen Befund melden, ohne die Widerlegung gelesen zu haben (Journal
der Review vom 01.10.2026).

**Am Emulator belegt (01.10.2026):** Offline-Kaltstart (Karte zeigt die naechste Schicht samt
Hinweis), Flugmodus waehrend die App offen ist, Rueckkehr online (normale Anzeige), 320 dp ohne
Umbruch mitten im Wort, System-Status „nicht pruefbar".

## Einstellbare Vorausschau (#51, 1.46.0)

Bis 1.45 war das Abruf-Fenster fest 14 Tage (`CalendarConstants.DEFAULT_DAYS_AHEAD`, heute nur noch
Standard- und Ersatzwert). Mit der Einstellung (7..90) entstanden zwei Fallen:

1. **Verkleinern (28 → 7) hätte Wecker gelöscht.** Die neue Liste ist für 7 Tage VOLLSTÄNDIG
   (`isComplete == true`), sagt über Tag 8..28 aber nichts. `syncAlarms()` Schritt 1, der Zweig ohne
   Schichttreffer (`clearInternalAlarms`) und `BootAlarmValidation` kannten keinen Horizont: jeder
   Wecker dahinter galt als „Termin gelöscht“ und wurde als „Schicht entfernt“ gemeldet. Abhilfe: der
   Horizont reist mit der Liste; Wecker mit Schichtbeginn (Fallback Weckzeit) `>=` Horizont bleiben,
   unberührt und ungemeldet. Die ausdrückliche Abwahl (leere Liste) räumt weiter ALLES.
2. **Vergrößern (14 → 56) hätte eine Meldungsflut erzeugt.** Der Sync-Merker rechnete den Alt-Horizont
   mit der AKTUELLEN Konstante — richtig, solange sie nur per Update wuchs, falsch für eine
   Nutzereinstellung. Heute speichert `SyncHorizonStore` das Fenster des tatsächlich verarbeiteten
   Abrufs (`last_successful_sync_window_days`); Horizont und Höchstalter (halbes Fenster) rechnen damit.

**Am Emulator belegt (02.10.2026):** 14 → 28 stellte 3 neue Wecker still („neu in den Abruf-Horizont
gerutscht“, keine Meldung); 28 → 7 behielt alle 9 Wecker, davon 6 hinter dem Horizont, `Deleted: 0`,
keine Meldung. Eingabe 5 wird mit „Mindestens 7 Tage.“ abgelehnt.

Grenzen: 7 = Hue-Vorausschau, das Merker-Höchstalter von 3,5 Tagen deckt ein Wochenende ohne Wartung;
90 = weit unter der Seiten-Notbremse (2500 Termine je Kalender), deren Auslösen den Sync anhielte.

**Akzeptierte Restlücke:** Der `tage`-Flow endet nach einem DataStore-Lesefehler mit dem Ersatzwert;
die Anzeige bleibt dann bis zum nächsten App-Start bei 14. Der Sync liest per `tageNow()` je Abruf
frisch, und ein zu kleiner Wert ist durch Punkt 1 ungefährlich (Review 02.10.2026, 2:1 widerlegt).

**Noch nicht verifiziert:** ob Dimmer/DND bei einer Vorausschau < 14 Tage die Tage jenseits des
Kalenderfensters als schichtfrei verplanen (`ShiftSpanStore` kennt nur die Schichten der Liste).

## Umbau Schichttyp: Weckzeitpunkt, „Ohne Kalendereintrag" und die Dienstzeit der Tagesleiste (Oktober/November 2026)

### Die Weckzeit-Regel als reine Funktion (#192)

`weckzeitpunkt(beginn, ganztaegig, weckzeit)` in `shift/Weckzeitpunkt.kt` (samt
`MAX_NIGHT_SHIFT_LEAD_TIME`). Der frühere `ShiftRecognitionEngine.calculateAlarmTime()` ist seit #192 nur
noch ein Ein-Zeilen-Delegat und entfällt mit #202 (KDoc in `CalendarRepository.kt` und Kommentare in
Tests nennen ihn noch; die Skills nicht mehr). **Gerechnet wird auf der Wanduhr,
auch die 12-h-Grenze** (`Duration.between` auf `LocalDateTime`, so schon vorher): am Umstellungstag
sind 18:00 → 06:00 auf der Uhr 12 h, verstrichen aber 13 h (Herbst); 17:30 → 06:00 sind auf der
Uhr 12 h 30, verstrichen 11 h 30 (Frühjahr). Echte Dauer verschöbe den Wecker an beiden Tagen um
einen Tag. Deshalb liest die Zonen-Variante `weckzeitpunkt(beginn: Instant, ganztaegig, weckzeit,
zone)` (für `ShiftSpan.startTime` der Tagesleiste) die Zone nur zum Umrechnen in Ortszeit, und die
Erkennung ruft die Ortszeit-Variante direkt — kein Umweg `LocalDateTime → Instant → LocalDateTime`,
der bei geänderter Zone keine Identität ist. Tests: `WeckzeitpunktTest` (eine Falltabelle mit
Literalen, geprüft an der Funktion UND durch die Erkennung, dazu beide Umstellungstage;
Mutationsprobe 17.10.2026: `<=` → `<` und Ganztags-Ausnahme entfernt → jeweils rot). Die Lehre für
„X ruft genau Y"-Tests steht im Skill `cfalarm-bauen-und-testen`.

### „Ohne Kalendereintrag": die Unvollständigkeit wirkt umgekehrt (#173, #177)

Für die Wecker an leeren Tagen ist eine lückenhafte Liste nicht harmlos, sondern gefährlich: sie
lässt Tage leer AUSSEHEN und stellt Wecker. Die Frage beantwortet EINE reine Funktion,
`tageOhneEintrag` (`shift/TageOhneEintrag.kt`, KDoc mit allen Festlegungen):

- leere Liste = kein Tag (die Kalender-Abwahl ruft `syncAlarms()` absichtlich mit leerer Liste auf);
- nur Tage von heute bis VOR den Tag, der das Abruf-Ende enthält (exklusiv wie
  `SyncHorizonStore.istJenseitsDesAbrufs`) — dass kein ausgewählter Kalender fehlt
  (`CalendarFetchOutcome.isComplete`), prüft der Aufrufer;
- nur Ignoriertes (`Erkennung.ignorierteTermine`) zählt nicht als Eintrag, ein noch nicht
  eingeordneter Code und ein Krank-Termin sind Einträge; ein Ende genau 00:00 deckt seinen Endtag
  nicht ab;
- `freieTage` fallen weg; der Verweistyp muss `istWaehlbareSchicht()` UND `weckerAn` sein (also
  auch Krank = kein Tag — steht nicht in der Festlegung des Betreuers, folgt aber aus „wie <Typ>":
  ein Krank-Eintrag stellt nie einen Wecker).

Die reine Funktion hat kein Gedächtnis: der Abruf beginnt bei JETZT (`timeMin = now`), ein heute
schon beendeter Termin (Nachtdienst bis 07:00, Sync um 08:00) fehlt. Diese Falle schließt der
Einbau in `syncAlarms()` über die beendeten Spannen (`heuteDurchBeendeteSpanneBelegt`, Hergang im
Skill `cfalarm-wecker-und-boot`, #175). Test: `TageOhneEintragTest` (je Festlegung ein Block;
Mutationsprobe 17.10.2026: zwölf Mutationen, jede rot).

Die Wahl selbst (`ShiftConfig.ohneKalendereintragWie`) schreibt nur `ShiftViewModel.waehleOhneEintrag()`;
gelöscht wird ein Typ nur über `ShiftViewModel.loescheSchichttyp()` (= `OhneEintragWahl.ohneTyp`), der
den Verweis im SELBEN Schreibvorgang auf „Eigene Einstellungen" zurücksetzt — ein zweiter
Schreibvorgang ließe dazwischen einen Sync einen Wecker für einen Typ stellen, den es nicht mehr
gibt. Ein Verweis ins Leere (Import, ältere Sicherung) bleibt ungefährlich: `tageOhneEintrag`
liefert dann nichts (WARN), `gewaehlterTyp()` liest ihn als „eigene", und die Wahl räumt ihn bei
„Eigene Einstellungen" ab. Krank und ausgeschaltete Typen stehen bewusst zur Wahl (SPEC E2), sie
stellen dann eben keinen Wecker (`OhneEintragWahl.weckt()`, ein Test hält es gegen
`tageOhneEintrag`). Test: `OhneEintragWahlTest` (Mutationsprobe 17.10.2026: Löschen setzt nicht
zurück + Ignorieren wählbar + Wahl setzt nichts → 8 von 16 rot).

### Die Tagesleiste der Typ-Seite: Einheit und Dienstzeit (#193)

Die Leiste „So läuft ein Tag" ist eine reine Rechnung in `tagesleiste/` (`Tagesleiste.kt`,
`Dienstzeit.kt`; die Adapter für Dimmen/DND, Licht und Quellen liegen daneben, ihre Regeln in den
Skills `cfalarm-dimmer-und-dnd`, `cfalarm-hue`, `cfalarm-persistenz-und-auth`, die Karte in
`cfalarm-ui-und-navigation`).

- **Ihre EINE Einheit sind Minuten ab 18:00 am Vortag** (0..2880 = `TAGESLEISTE_MIN`; Mustertag
  00:00 = 360, Folgetag 00:00 = 1800) — für Eingaben wie Ausgaben. Der Prototyp zählt ab
  Mitternacht des Mustertags (1440); wer von dort übersetzt, rechnet `-1080`.
- **Die Dienstzeit eines Typs ist die NÄCHSTE ANSTEHENDE Spanne aus dem `ShiftSpanStore`**
  (`endTime > jetzt`, also auch eine laufende), sonst die letzte (`dienstzeitAus`). Gelegt werden
  nur Uhrzeiten, auf der Wanduhr. Der Namensvergleich ist genau der von `RufbereitschaftAbfrage`, also
  mit dem GESPEICHERTEN Namen — ein umbenannter Entwurf hat bis zum nächsten Sync keine Spanne. Die
  Dauer ist die Wanduhr-Differenz, gedeckelt auf einen Tag; eine Wanduhr-Dauer ≤ 0 (nur eine Spanne
  in der doppelten Stunde der Rückstellung) ergibt keine Dienstzeit statt eines Absturzes an
  `require`.
- **Ein Google-Ganztagstermin steht im `ShiftSpan` als 00:00 bis 23:59 des letzten Tages**
  (`CalendarEventConverter`, siehe oben) — der Span trägt kein `isAllDay`, dieses Ende ist sein
  Fingerabdruck (`Dienstzeit.ganztaegig`). Ein zeitgebundener Termin 00:00 bis 00:00 (so stand ein
  Abrufdienst am 14.10.2026 auf dem Fairphone) ist NICHT ganztägig im Sinn von `weckzeitpunkt()`:
  bei Weckzeit 13:00 fällt sein Wecker auf den Vortag. Beide füllen den ganzen Tag (`ganzerTag`);
  die Frage an `weckzeitpunkt(ganztaegig = …)` stellt nur `ganztaegig`. Die Wecker-Anzeige
  `dienstzeitText` kennt den Fingerabdruck noch nicht und zeigt „00:00–23:59" (#203).
- **Frei, Urlaub, Fortbildung und Krank ohne Spanne gelten als ganztägig** (`wirksameDienstzeit`),
  Dienst und Rufbereitschaft ohne Spanne nicht: keine erfundene Dienstzeit, stattdessen
  `Hinweis.KEIN_TERMIN_IM_KALENDER`; der Wecker steht dann auf der Weckzeit des Mustertags. Krank
  hat nie einen Wecker, Ignorieren keine Leiste (`Tagesleiste.LEER`).
- Dimmen, „Nicht stören" und Licht kommen als fertige Bereiche herein (`DimBereich`, `DndBereich`,
  `LichtBereich`), unabhängig von `DimRule`/`HueSchedule`; die Blockposition (`dimmer.Blockposition`,
  Vorgabe mittendrin bei Dienst/Ruf, sonst einzeln) filtert nur Dimmen und „Nicht stören".
- **Das Ruf-Raster (18:00 am Vortag + k·1 h bis Beginn, dann Beginn + k·1 h bis Ende, seit #273) ist ein
  ZWEITER Rechner derselben Folge wie `RufbereitschaftAbfrage.naechsteAbfrage`**; nur der Test hält beide
  zusammen. `TagesleisteTest` ruft
  `naechsteAbfrage` wiederholt über eine Spanne ab 21:30 auf und vergleicht — bei einer Spanne ab
  voller Stunde fielen „Beginn + k·h" und „Wanduhr-Stunden" zusammen und die Probe wäre leer.
  Tests: `TagesleisteTest`, `DienstzeitTest` (Mutationsprobe 17.10.2026: 22 Mutationen, jede rot;
  „Raster bis einschließlich Ende" fiel zuerst durch, weil ein Ende von 07:00 auf keinem
  Rasterpunkt ab 21:30 liegt — seither prüft ein Test eine Spanne 22:00–06:00, deren Ende AUF dem
  Raster liegt).

## Ruf-Abfrage ab dem Vorabend (Umbau Etappe 5, 1.61.0)

- **Rufbereitschaft heißt für die Kalender-Abfrage: stündlich ab 18:00 am Vortag bis zum Ende der
  Spanne, nicht erst ab Spannenbeginn.** Hergang: Wecker-Skill, `reference/rufdienst-vorabend.md`.
  Verschränkte Raster bei Spannen außerhalb voller Stunden (zwei Ruftage ab 21:30 → halbstündlich in der
  Überlappung) folgen wörtlich aus „der früheste Kandidat gewinnt“ und sind hingenommen. (#272)

## Umbau Etappe 6 (1.62.0)

- (#288) **Der Kalender-Code je Tag ist die reine Funktion `tagesCodes(events, definitions)` (`ui/screens/tabs/wecker/TagesCodes.kt`); die Tagesbänder (#289) rechnen über dieselbe. Ein Termin zählt, wenn ihn ein AKTIVER Typ außer Ignorieren erkennt (Krank eingeschlossen) – als Einschluss, nie als Ausschluss über `istIgnorierterTermin`: „F TB“ ist mit Dienst F und Ignorieren TB eine Schicht F (#167). Der Tag ist der Kalendertag des BEGINNS (ein Nachtdienst steht nur an seinem Beginntag), mehrere Termine eines Tages stehen mit „/“ in Reihenfolge des Beginns, gleiche Titel werden nicht zusammengelegt. Es gibt kein gespeichertes Code-Feld.** Ein Tag ohne Code heißt „nichts geladen“, NICHT „frei“: `CalendarUiState.events` ist standardmäßig ein Präfix (10 Termine je Kalender, `loadAll = false`), die Codes reichen also nur so weit, wie die App geladen hat (am Emulator belegt: Codes bis zum 12.01., danach leer, Übersicht: „Es gibt weitere Termine“). Hergang: Festlegung des Betreuers zu #288 („Tage ohne geladene Einträge bleiben leer“).
