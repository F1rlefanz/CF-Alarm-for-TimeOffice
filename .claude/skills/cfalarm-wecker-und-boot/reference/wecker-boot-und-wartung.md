# Wecker, Vollbild, Snooze, Boot und 6h-Wartung — Hergang

> Hergang zu den Kurzregeln in `CLAUDE.md` und in der `SKILL.md` daneben: welcher Bug die
> Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde.
> Jede Zeile hier hat einmal echten Schaden verhindert — im Zweifel gilt sie, nicht die Intuition.

## Inhalt

- Zwei Scopes rufen bewusst NIE `.cancel()`
- `WakeLockManager`/`IWakeLockManager` sind ENTFERNT
- Eine Instanz besitzt den Wecker
- `AlarmSoundService`: `stopSelf(startId)` und `START_REDELIVER_INTENT`
- Vollbild: Dismiss und Snooze teilen eine Einweg-Sperre (`OneShotAlarmHandoff.claim()`, am Anfang
- `AlarmFullScreenActivity` braucht `onNewIntent()` mit `setIntent()`
- `visibilitySnapshot()` ist Diagnostik, die im Release-Log landen MUSS
- Alle drei `setAlarmClock()`-Aufrufstellen behandeln eine entzogene Exact-Alarm-Berechtigung gleich
- Ein schwebender Snooze ist abbrechbar (`cancelSnooze`/`cancelAllSnoozes`) — aber nur auf
- Blockierte Benachrichtigungen sind ein WECKER OHNE OBERFLAECHE — und das muss sowohl sichtbar
- Löschen heißt IMMER: erst `cancelSystemAlarm()`, dann `deleteAlarm()`
- Der `isPersistenceBlocked()`-Wächter in `clearInternalAlarms()` unterscheidet, WARUM geräumt
- Ein manueller Alarm lässt sich nicht anlegen, während „Automatische Alarme" aus ist
- Der Snooze-Merker ist serialisiert (`snoozeRegistryLock`) und schreibt mit `commit()`
- Die datengetriebenen Räumzweige von `syncAlarms()` schonen MANUELLE Alarme
- `clearInternalAlarms()` fragt ZUERST `alarmRepository.isPersistenceBlocked()` und scheitert
- Die Hue-Regelausführung im `AlarmReceiver` ist gedeckelt (`withTimeoutOrNull`,
- Kein `startActivity()` aus dem AlarmReceiver
- `_alarmActive = true` VOR `startForeground()`
- Snooze braucht `snoozeAlarmAction(id)`
- Ein schwebender Snooze muss einen Reboot überleben
- NICHTS am Application-Graphen darf WorkManager (oder CE-Storage) beim BAUEN anfassen
- Ein Funkloch ist kein Anmeldeproblem (Einstufung, Entprellung, Netz-Nachholung)
- Kein `getSharedPreferences()` und kein CE-Zugriff in einem Property-Initializer einer Klasse am
- Schlummer-Dauer (`AlarmPrefs`, seit v1.22.0) ist konfigurierbar, aber EINE Quelle für beide
- `AlarmMaintenanceService`: `stopSelf(startId)`, niemals blankes `stopSelf()`
- Die 6h-Wartungskette hat GENAU einen Planer: `scheduleNext()`, auf genau einem Request-Code
- Ein Eintritt in den Hauptbereich behält den gemerkten Termin der Kette
- Dieser `finally`-Block läuft in `withContext(NonCancellable)` und fängt den
- Die 6h-Wartung MUSS Änderungen und Streichungen sehen können — die Sync-Entscheidung
- `BootReceiver` liest die Kalenderauswahl über den DataStore und entscheidet nicht auf einem
- `TimezoneChangeReceiver` startet die Wartung mit `forceSync=true`
- Schlummern, Runde 8: der aufgegebene Armierungsversuch, der unterscheidbare Fehlschlag und der
  Instanzzustand des Vollbilds (eigener Abschnitt unten)
- Das "Nächsten Alarm überspringen"-Flag läuft zeitbasiert ab, nicht per ID-Match
- Der Delta-Sync hat pro Event ein eigenes `try/catch`, das `CancellationException` weiterwirft
- Stille Schicht (`ShiftDefinition.isSilent`/`AlarmInfo.isSilent`, seit v1.20.0) ist KEIN Ersatz
- „Deine Schicht beginnt um" (Notification + Vollbild) muss `AlarmInfo.shiftStartTime` zeigen,
- `ShiftConfig.autoAlarmEnabled = false` ist eine ECHTE, sofortige Pause
- `AlarmMaintenanceService.start()` fängt den abgelehnten Vordergrund-Start selbst — nicht die
- Die zwei Abgleiche nach „TimeOffice öffnen" (Slots 8804/8805) sind EINMALIG und kein zweiter
- Treffer ohne Wecker und Wecker ohne Termin (Umbau Schichttyp, Etappe 1; eigener Abschnitt unten)
- Stummer Wecker startet das Licht (Umbau Etappe 4, 1.60.0)

---

- **Zwei Scopes rufen bewusst NIE `.cancel()`** — beide sind seit v1.24.0 an Ort und Stelle
  begründet, weil jede Prüfrunde sie erneut als „vergessenes Aufräumen" gemeldet hat:
  `AlarmReceiver.receiverScope` (das System erzeugt pro Broadcast eine frische Receiver-Instanz,
  und die Arbeit MUSS `onReceive()` überleben — dafür steht `goAsync()` darüber; ein `cancel()`
  würde Ton-Start, Skip-Prüfung und Hue-Regeln mitten im Lauf abschneiden) und
  `CalendarSelectionRepository.repositoryScope` (`@Singleton` mit Prozess-Lebensdauer; ein
  `cancel()` wäre endgültig und legte den `retryWhen`-Collector still, der die einzige
  Verteidigung gegen den Direct-Boot-Fall ist — dieselbe Fehlerklasse wie
  `HueBridgeConnectionManager.cleanup()`). Gegenstück: `HueLightUseCase.followUpScope` ist
  ebenfalls Absicht, dort wäre ein `.cancel()` die Regression.

- **`WakeLockManager`/`IWakeLockManager` sind ENTFERNT** (v1.23.1, Klasse + Interface + der ungenutzte
  Konstruktor-Parameter von `AlarmManagerService` + zwei Provider in `ServiceModule`). Sie hatten
  keinen Aufrufer; die Wake-Locks des echten Weckvorgangs liegen direkt in `AlarmReceiver` (PARTIAL,
  um den Broadcast zu überleben) und `AlarmFullScreenActivity` (SCREEN_BRIGHT). Wer einem
  Wake-Lock-Verdacht nachgeht, muss DORT suchen — vorher stand hier eine Klasse, die wie der
  zuständige Ort aussah und am Laufzeitverhalten nichts änderte.
- **Eine Instanz besitzt den Wecker**: `AlarmSoundService` hält Ton, Vibration, Audio-Fokus und
  die einzige **Wecker**-Notification (ID 2002). Channel **stumm**, aber `IMPORTANCE_HIGH` (Pflicht
  für Full-Screen-Intent). Der `AlarmReceiver` darf **keine eigene Wecker-Notification** posten
  (die frühere ID 2001 brachte über ihren Channel einen zweiten Klingelton mit). Ausdrücklich
  ausgenommen: die stille Skip-Bestätigung `AlarmReceiver.showSkipNotification()` (eigener
  `SKIP_CHANNEL_ID`, `IMPORTANCE_LOW`, ID 9999, `setTimeoutAfter`) — kein Ton, kein Vollbild.
- **`AlarmSoundService`: `stopSelf(startId)` und `START_REDELIVER_INTENT`.** Blankes `stopSelf()`
  räumt bei zwei überlappenden Alarmen den gerade gestarteten mit ab; `START_STICKY` startet den
  Service mit `intent == null` neu, und daraus kann der `else`-Zweig nichts wiederherstellen — ein
  stummer Zombie-Service, während das Log wie ein funktionierender Wecker aussieht. Der Weckton
  probiert außerdem **alle** Ringtone-Kandidaten der Reihe nach und loggt einen Totalausfall laut
  (Direct Boot kann MediaStore-URIs unauflösbar machen).
- **Vollbild: Dismiss und Snooze teilen eine Einweg-Sperre (`OneShotAlarmHandoff.claim()`, am Anfang
  BEIDER Handler).** Belegt aus dem Gerätelog (05.08.2026): „dismissed" und „snoozed" 24 ms
  auseinander, beide Handler komplett durchgelaufen — Compose gibt jedem gleichzeitigen Zeiger seinen
  eigenen Klick, und die zwei bildschirmbreiten Knöpfe liegen 12 dp übereinander; „Alarm stoppen"
  plante also zusätzlich einen Schlummer-Wecker. Der Notausgang `stopAndClose()` fragt die Sperre
  bewusst NICHT (sonst blockiert sie den Fehlerpfad des Snooze). `AlarmFullScreenHandoffTest`.
  Seit Runde 8 gehört die Sperre dem **Weckvorgang**, nicht der Activity-Instanz (`var
  alarmHandoff`, zurückgesetzt nur bei einer ANDEREN Alarm-Kennung) — Hergang im Abschnitt
  „Schlummern (Runde 8)".
- **`AlarmFullScreenActivity` braucht `onNewIntent()` mit `setIntent()`.** `launchMode="singleTask"`
  liefert eine zweite Zustellung desselben Full-Screen-Intents als `onNewIntent`, nicht als
  `onCreate` — ohne Überschreiben las `snoozeAlarm()` Schicht/ID/Snooze-Dauer aus dem VORHERIGEN Alarm.
  **`setIntent()` allein reicht nicht:** aus dem Intent abgeleitete Werte gehören immer frisch
  gelesen, ERARBEITETER Zustand (Schlummer-Fehlerhinweis, Einweg-Sperre) dagegen nur verworfen,
  wenn wirklich ein anderer Weckvorgang zugestellt wird — siehe Abschnitt „Schlummern (Runde 8)".
- **`visibilitySnapshot()` ist Diagnostik, die im Release-Log landen MUSS.** Sie protokolliert
  `interactive`/`display`/`keyguardLocked`/`deviceSecure`/`wakeLockHeld` an `onCreate`/`onStart`/
  `onStop` und bei jedem Fensterfokus-Wechsel — stoppt die Activity, während der Wecker läuft, als
  **WARN** (Release-Logs enthalten nur WARN+). Das verschwindende Vollbild (05.08.2026, `STOPPED`
  276 ms nach `initialized`, Wecker klingelte 11 s weiter) ließ sich aus dem Log nicht von
  „Bildschirm aus" unterscheiden und ist am Emulator in drei Läufen nicht reproduzierbar — deshalb
  bewusst kein Fix ins Blaue. Auf DEBUG herunterstufen macht den nächsten Vorfall wieder unauswertbar.
- **Alle drei `setAlarmClock()`-Aufrufstellen behandeln eine entzogene Exact-Alarm-Berechtigung gleich
  (`AlarmManagerService.setExactOrInexact`): try/catch + inexakter Fallback.** `setAlarmClock()` ist
  NICHT davon ausgenommen (der alte KDoc behauptete das) und wirft auf API 31/32 ohne
  `SCHEDULE_EXACT_ALARM` eine `SecurityException` — ungefangen aus dem Notification-Snooze-Button riss
  das den ganzen Prozess mit. Ein verzögerter Wecker schlägt keinen Wecker; der Schicht-Wecker fiel
  vorher komplett aus, während UI und Repository „Alarme aktiv" zeigten.
  `requestExactAlarmPermission()` gehört NICHT in diesen Pfad — aus 6h-Wartung/Worker kann der
  Systemdialog wegen Background-Activity-Start gar nicht erscheinen.
- **Nicht gestellt heißt `Result.failure`, auch wenn es gewollt war (seit v1.43.6, Befund G5-05).**
  `AlarmManagerService` fängt jeden Fehler beim Stellen/Abbrechen und legt ihn nur ins
  `AlarmStatus`; `AlarmUseCase.scheduleSystemAlarm()`/`cancelSystemAlarm()` verwarfen das bis
  v1.43.5 und meldeten IMMER Erfolg. Folgen: ein manueller Wecker stand „aktiv" in der Liste, ohne
  dass im AlarmManager etwas lag (die vorhandene Rücknahme griff nie), und der Neustart zählte ihn
  als wiederhergestellt. Jetzt: `systemAlarmSet = false` → `WeckerNichtArmiertException` (auch für
  verstrichene Weckzeit und „Automatik aus" — im AlarmManager steht dann ebenso nichts);
  `AlarmStatus.fehlgeschlagen` → `WeckerNichtAbgebrochenException`, und `deleteAlarm()` löscht den
  Eintrag dann NICHT (erst cancel, dann delete). Im Delta-Sync bleibt bei abgelehntem Abbruch der
  Eintrag stehen, das Event zählt als übersprungen, der nächste Sync versucht es erneut.
  **Bewusst unverändert:** `clearInternalAlarms()`, Überspringen und Tag-Freigabe rufen
  `alarmManagerService.cancelSystemAlarm()` direkt und werten den Status nicht aus. Ein Abbruch des
  EIGENEN PendingIntents lehnt der AlarmManager praktisch nie ab (geloggt wird es als ERROR); die
  drei ausdrücklichen Nutzer-Aktionen daran scheitern zu lassen, stünde in keinem Verhältnis.
  Aus demselben Grund erbt die Rücknahme eines nie gestellten manuellen Weckers
  (`nimmAlarmZurueck`) die Weigerung von `deleteAlarm()`: lehnt der AlarmManager sogar den Abbruch
  ab (praktisch nur, wenn der `system_server` stirbt), bleibt der Eintrag stehen — geloggt als
  ERROR, seit v1.43.6 auch dann, wenn der Fehlschlag als `Result` statt als Wurf kommt.
- **Ein schwebender Snooze ist abbrechbar (`cancelSnooze`/`cancelAllSnoozes`) — aber nur auf
  ausdrücklichen Nutzer-Willen.** `cancelSystemAlarm()` baut ausschließlich `enhancedAlarmAction` und
  trifft den eigenen Snooze-Slot nie; ein Snooze lief dadurch durch Master-Pause, „Automatische Alarme
  aus" und `deleteAllAlarms` hindurch. Dazu ein Merker der Snooze-IDs im device-protected Storage
  (sonst sind sie nirgends persistiert). Bewusst NICHT in datengetriebenen Aufräumzweigen und nicht an
  `deleteAlarm(id)`: dort räumt der `BootReceiver` abgelaufene Alarme weg — und der Ursprungsalarm
  eines schwebenden Snooze IST abgelaufen.
- **Blockierte Benachrichtigungen sind ein WECKER OHNE OBERFLAECHE — und das muss sowohl sichtbar
  als auch im Log auswertbar sein.** Sind Benachrichtigungen fuer die App aus, laeuft
  `AlarmSoundService` weiter (Ton, Vibration), aber seine Notification wird unterdrueckt UND der
  Full-Screen-Intent abgelehnt: kein Weck-Bildschirm, keine Stopp-/Schlummer-Knoepfe, einziger
  Ausweg „App beenden" in den Systemeinstellungen. Am Emulator im echten Zustand gesehen
  (11.08.2026). Der Zustand entsteht ohne Zutun, wenn der Nutzer die EINMALIGE Abfrage ablehnt
  (`MainActivity.checkNotificationPermission()`, `LaunchedEffect` beim ersten Erreichen des
  Hauptbereichs) oder die Berechtigung spaeter entzieht — danach fragt die App nie wieder. Deshalb
  zwei Dinge: die Status-Karte `NotificationsEnabledCard` steht **VOR** `FullScreenIntentCard`
  (ohne Benachrichtigungen ist deren Aussage bedeutungslos) und fuehrt per
  `ACTION_APP_NOTIFICATION_SETTINGS` in die Einstellung — die Laufzeit-Abfrage zeigt Android nach
  einer Ablehnung gar nicht mehr; und `AlarmSoundService` loggt direkt nach `startForeground()` ein
  **WARN** (Release-Logs enthalten nur WARN+), sonst ist der Fall im Log von einem funktionierenden
  Wecker nicht zu unterscheiden.
- **Löschen heißt IMMER: erst `cancelSystemAlarm()`, dann `deleteAlarm()`.** Der Delta-Sync tat es
  umgekehrt — und damit gab es ein Fenster, in dem der Alarm im AlarmManager noch armiert war, aber
  weder Repository noch Direct-Boot-Spiegel ihn kannten. ALLE Cancel-Wege der App iterieren über den
  Repository-Bestand; es gibt keinen zweiten Anker. Bricht die Sequenz dort ab (Prozess-Tod,
  DataStore-Fehler), ist der Wecker unsichtbar UND unabbrechbar — er feuert bis zum nächsten
  Geräte-Neustart, und ein Handy läuft Wochen.
- **Der `isPersistenceBlocked()`-Wächter in `clearInternalAlarms()` unterscheidet, WARUM geräumt
  wird.** Im datengetriebenen Zweig wird nichts angefasst und laut gescheitert (Räumen ohne
  Cancellen ist die gefährliche Kombination). Bei einer AUSDRÜCKLICHEN Abschaltung (Master-Pause,
  „Automatische Alarme aus") laufen dagegen die zwei Schritte weiter, die den unlesbaren Bestand
  gar nicht brauchen: `cancelAllSnoozes()` (eigener Merker im Device-Protected-Storage) und
  `deleteAllAlarms()` (die dokumentierte `force`-Ausnahme — ohne sie re-armt der
  Direct-Boot-Restore genau die Alarme, die gerade abgeschaltet wurden). Der erste Wurf des
  Wächters stand vor allem und machte damit einen schwebenden Snooze wieder unkündbar: die App
  zeigte „pausiert", während der Schlummer-Alarm scharf blieb.
- **Ein manueller Alarm lässt sich nicht anlegen, während „Automatische Alarme" aus ist.** Der
  Schalter ist eine echte Pause, die ALLE Alarme räumt — auch manuelle (so entschieden, testlich
  festgeschrieben). Ohne die Ablehnung bekam der Nutzer eine Erfolgsmeldung für einen Wecker, den der
  nächste `syncAlarms()`-Lauf ohne Rückmeldung wieder löscht. Bei der Master-Pause war dieser
  Widerspruch längst geschlossen, beim Schwester-Schalter nicht.
- **Der Snooze-Merker ist serialisiert (`snoozeRegistryLock`) und schreibt mit `commit()`.** Drei
  unabhängige Read-Modify-Write-Pfade (Vormerken, Vergessen, Writeback des Boot-Restores) sind bei
  jedem Boot nebenläufig erreichbar; ein verlorener Eintrag heißt: der Snooze ist im AlarmManager
  scharf, aber die App kennt ihn nicht mehr — weder abbrechbar noch nach einem Reboot
  wiederherstellbar. `apply()` schreibt asynchron und verlöre denselben Eintrag bei einem
  Prozess-Tod unmittelbar danach. `armSnooze()` gibt seinen Erfolg zurück, und
  `restorePendingSnoozes()` zählt ECHTE Erfolge — vorher behauptete das Boot-Log eine
  Wiederherstellung, die nicht stattgefunden hatte. **Der Rückgabewert muss auch am
  Nutzer-Pfad ausgewertet werden**; `scheduleSnooze()` verwarf ihn bis Runde 8 (Abschnitt
  „Schlummern (Runde 8)").
- **Die datengetriebenen Räumzweige von `syncAlarms()` schonen MANUELLE Alarme**
  (`clearInternalAlarms(keepManualAlarms = true)` bei „keine Events" und „keine passende Schicht").
  Der Delta-Sync tat das immer (`eventId.isNotEmpty()`), die beiden Abkürzungs-Zweige davor
  umgingen die Zusicherung komplett und riefen ein pauschales `clearInternalAlarms()`. Ausgerechnet
  der manuelle Alarm ist der EINZIGE, der sich nicht aus dem Kalender rekonstruieren lässt: er kam
  nie wieder, und im Log stand „No matching shifts found - clearing all alarms", was wie
  Normalbetrieb klingt. Realer Ablauf: Urlaubswoche ohne Schicht-Treffer, Wecker für einen
  Arzttermin von Hand gestellt, App geöffnet — Wecker weg. **Ausdrückliche** Abschaltungen
  (Master-Pause, „Automatische Alarme aus", `deleteAllAlarms`) räumen weiter ALLES: dort will der
  Nutzer Stille, und der Direct-Boot-Spiegel muss wirklich leer werden. Drei Tests halten beide
  Seiten fest.
- **`clearInternalAlarms()` fragt ZUERST `alarmRepository.isPersistenceBlocked()` und scheitert
  laut.** Der Kommentar dort sicherte „lieber laut scheitern als leeren" zu, konnte das aber nicht
  halten: nach einem gescheiterten Init-Load steht der Cache auf einer leeren Liste, und
  `getAllAlarms()` gibt genau die als **Erfolg** heraus (die Sperre wurde nur intern vermerkt).
  `getOrThrow()` warf also nie, die Cancel-Schleife lief ins Leere — und `deleteAllAlarms()` leerte
  Store UND Spiegel trotzdem, weil es bewusst mit `force = true` schreibt. Genau die Kombination,
  die der Kommentar ausschließen sollte: verwaiste, armierte System-Alarme, die niemand mehr
  abbrechen kann (bei aktiver Master-Pause klingelt der Wecker dann trotz Pause).
- **Die Hue-Regelausführung im `AlarmReceiver` ist gedeckelt (`withTimeoutOrNull`,
  `HUE_EXECUTION_BUDGET_MS = 45_000L`), weil `pendingResult.finish()` erst danach kommt.**
  Der Deckel lag zunächst bei 20 s — das war zu knapp und hob die Invariante des Bridge-Auto-Aus
  auf: `executeRulesForAlarm()` schaltet erst in der Regel-Schleife alle Lampen ein und legt den
  Auto-Aus-Zeitplan ERST DANACH an; schneidet der Deckel dazwischen, ist das Licht an und es gibt
  keinen Mechanismus mehr, der es ausschaltet. Allein der Batch-Timeout EINER Regel ist 30 s.
  (Diese Datei behauptete bis 17.08.2026 weiterhin 20 s — der Code stand da längst auf 45 s.)
  Der Hue-Pfad hat keine Gesamtschranke:
  `executeRulesForAlarm()` läuft über ALLE passenden Regeln (je 30 s Batch-Timeout), danach folgt
  `scheduleBridgeAutoOff()` ganz ohne Timeout (GET + n DELETEs + ein POST pro Ziel, je 10 s
  OkHttp). Zwei Regeln und eine nicht antwortende Bridge (Handy nicht im Heim-WLAN — der Normalfall
  auf Reisen) reichen über das Broadcast-Fenster hinaus, und dann darf das System den Prozess
  abwürgen. Der Wecker selbst hängt nicht daran: Ton, Vibration und Vollbild laufen über den bereits
  gestarteten `AlarmSoundService`. Licht, das nicht angeht, ist hinnehmbar; ein abgewürgter Prozess
  nicht.
- **Kein `startActivity()` aus dem AlarmReceiver**: AlarmManager-Broadcasts stehen nicht auf der
  Exemption-Liste für Background-Activity-Starts. Einziger Weg: `setFullScreenIntent()`.
- **`_alarmActive = true` VOR `startForeground()`** — sonst schließt sich das Vollbild sofort.
- **Snooze braucht `snoozeAlarmAction(id)`**, nicht `enhancedAlarmAction(id)` — sonst bricht der
  Maintenance-Sync den Snooze ab.
- **Ein schwebender Snooze muss einen Reboot überleben** (`AlarmManagerService.
  restorePendingSnoozes()`, aufgerufen im `BootReceiver` direkt nach dem Direct-Boot-Restore der
  regulären Alarme, seit v1.23.0). AlarmManager verliert beim Neustart ALLE Alarme; der
  Ursprungsalarm ist zu dem Zeitpunkt bereits gefeuert und aus dem Repository geräumt, es gibt also
  keinen zweiten Anker. Bis v1.23.0 stand der Snooze in KEINEM der beiden Wiederherstellungs-Pfade:
  wer schlummerte und dessen Gerät in den Minuten danach neu startete, wurde nie wieder geweckt.
  Der Merker (`pending_snoozes`, DEVICE-PROTECTED, existierte schon für den Cancel-Weg) trägt
  seither auch Schichtname und Schichtbeginn — sonst zeigte das Vollbild nach einem Reboot
  „Deine Schicht beginnt um" ohne Zeit. **Der zweiteilige Altbestand (`id|triggerTime`) MUSS
  lesbar bleiben**: er ist die einzige Spur eines Snooze, der über die Aktualisierung hinweg
  läuft — gälte er als kaputt, wäre er weder wiederherstellbar noch abbrechbar. **Beide Anlässe
  armieren über dasselbe `armSnooze()`**: der PendingIntent muss bis aufs Zeichen identisch sein
  (requestCode = alarmId, `snoozeAlarmAction`), sonst trifft ein späterer Abbruch den
  wiederhergestellten Snooze nicht mehr — und ein nicht abbrechbarer Snooze klingelt mitten in
  einer gerade eingeschalteten Pause. Der Aufruf steht bewusst hinter demselben
  Master-Pause-Gate wie die Alarme (`directBootAlarmStore.isPausedNow()`, nicht der CE-Store).
- **NICHTS am Application-Graphen darf WorkManager (oder CE-Storage) beim BAUEN anfassen.** Der
  Hilt-Graph der Application wird in JEDEM Prozessstart aufgebaut — auch in dem, den das System VOR
  der ersten Entsperrung für den `directBootAware` `BootReceiver` startet. Dort ist WorkManager
  NICHT initialisiert: seine Initialisierung hängt am `androidx.startup.InitializationProvider`, und
  ContentProvider ohne `directBootAware` werden vor dem Entsperren gar nicht instanziiert —
  `WorkManager.getInstance()` wirft „WorkManager is not initialized properly". Am Emulator
  reproduziert (11.08.2026): `CFAlarmApplication` injizierte `MasterPauseUseCase` direkt, der zieht
  über seinen Konstruktor `HueSmartScheduler`, und dessen `initialize()` rief eager
  `WorkManager.getInstance()`. Der Wurf schlug aus der Feld-Injektion nach oben durch, der Prozess
  starb mit „Unable to create application" — und damit lief der Direct-Boot-Restore der Alarme UND
  der schwebenden Snoozes NIE. Die Wecker kamen erst zurück, nachdem der Nutzer das Gerät entsperrt
  hatte; startet das Gerät nachts neu und niemand entsperrt es, gibt es keinen Wecker. Zwei
  Maßnahmen, beide nötig: `MasterPauseUseCase` hängt als **`dagger.Lazy`** am Feld (Konstruktion
  erst nach erkanntem Gerätewechsel, was einen erfolgreichen CE-Read voraussetzt), und
  `HueSmartScheduler` löst WorkManager erst **beim Gebrauch** auf (Getter statt `lateinit`-Feld) und
  überspringt sich mit WARN, wenn er nicht verfügbar ist. **Kein Unit-Test kann das fangen** (auch
  `ColdStartSmokeTest` nicht: er läuft im entsperrten Prozess) — die Prüfung ist ein echter
  `adb reboot` mit gefülltem Direct-Boot-Spiegel: `python tools/geraet/pruefe_direct_boot.py`
  (nur Emulator, verweigert jedes andere Ziel).
- **Kein `getSharedPreferences()` und kein CE-Zugriff in einem Property-Initializer einer Klasse am
  Application-Graphen** (`BackgroundServiceManager`, `HueBridgePinningStore`: beide `by lazy`). Der
  Zugriff selbst ist harmlos, der ZEITPUNKT ist es nicht. Wer daraus wieder einen sofortigen
  Initializer macht, baut einen Absturz, den weder ein Unit-Test noch ein Emulator ohne
  Bildschirmsperre zeigt.
- **Schlummer-Dauer (`AlarmPrefs`, seit v1.22.0) ist konfigurierbar, aber EINE Quelle für beide
  Ausloeser** (Vollbild-Button, Notification-Button) — nicht zwei getrennte Werte. Gelöst NICHT
  durch einen DataStore-Read in einem der beiden Ausloeser selbst: `AlarmSoundService.
  onStartCommand()`s `ACTION_SNOOZE_ALARM`-Zweig und `AlarmFullScreenActivity.snoozeAlarm()` sind
  beide bewusst synchron (Notausgang-Charakter, siehe Snooze-Bug-Historie oben). Stattdessen liest
  `AlarmReceiver` (bereits in einer Coroutine, `receiverScope.launch`) den Wert EINMAL pro
  Alarm-Feuern aus `AlarmPrefs` und reicht ihn als Intent-Extra (`AlarmSoundService.
  EXTRA_SNOOZE_MINUTES`) an beide Ausloeser durch — die lesen dort synchron aus dem Intent.
  **Dieser Read in `AlarmReceiver.startAlarmSoundService()` MUSS hinter `userUnlocked` gegated
  sein**, genau wie der Skip- und Silent-Check direkt daneben: `AlarmPrefs` liegt im
  `@MainDataStore` (CE-Storage), das vor der ersten Entsperrung nicht lesbar ist. Real am
  Fairphone reproduziert (05.08.2026): der erste Wurf dieses Features hatte den Read ungegatet —
  auf Direct Boot hätte das den Wecker komplett stumm gelassen (Exception im try/catch
  verschluckt, `startForegroundService()` nie erreicht), das exakte Gegenteil dessen, wofür
  `directBootAware="true"` existiert.
- **`AlarmMaintenanceService`: `stopSelf(startId)`, niemals blankes `stopSelf()`.** Zwei
  überlappende Starts teilen sich `serviceScope`; der Erste, der fertig wird, löst sonst
  `onDestroy()` → `scope.cancel()` aus und reißt den anderen mitten in der Arbeit ab.
- **Die 6h-Wartungskette hat GENAU einen Planer: `scheduleNext()`, auf genau einem Request-Code.**
  Es gab mal einen zweiten (`scheduleNextAlarm()`, Code 9999 statt 0). Verschiedene Request-Codes
  = verschiedene PendingIntents = zwei unabhängige Alarme; da der `finally`-Block von
  `onStartCommand` ohnehin immer `scheduleNext()` ruft, liefen dauerhaft zwei Wartungszyklen alle
  6h im Millisekunden-Abstand. Wer einen Lauf „sicherheitshalber" selbst nachplant, baut das
  wieder ein — der `finally`-Block deckt jeden Pfad ab.
- **Ein Eintritt in den Hauptbereich behält den gemerkten Termin der Kette
  (`scheduleNext(context, frueherenTerminBehalten = true)`, seit 1.48.0).** `MainScreen` stellt die
  Kette an drei Stellen (LaunchedEffect beim Eintritt in den Hauptbereich, `finishOnboarding`,
  `GateSchritt.Fertig`), damit eine von Android gelöschte Kette repariert wird. Der Kommentar dort
  nannte das „idempotent" — das stimmte nur für die ANZAHL (ein Request-Code, ein PendingIntent,
  ein zweiter Aufruf ersetzt den ersten), nicht für den ZEITPUNKT: bis 1.47.1 stellte jeder Aufruf
  auf jetzt + 6 h, und wer oft nachsah, schob den fälligen Lauf vor sich her. **Am Fairphone belegt
  (12.10.2026):** der 20:17-Lauf kam nie, die nächste Wartung stand auf 01:29:36.811 =
  Wiedereintritt 19:29:36 + 6 h. Seither merkt sich `scheduleNext()` den gestellten Termin
  (`WartungsKettenTermin`), und NUR diese drei Aufrufer stellen einen gemerkten Termin in
  (jetzt + `BEHALTEN_MINDESTVORLAUF_MS`, jetzt + 6 h] neu, ohne ihn zu verschieben
  (`WartungsKettenPlanung.zielTermin`). Außerhalb des Fensters gilt jetzt + 6 h: ein vergangener
  Termin heißt, der Lauf läuft gerade (sein `finally` plant ohnehin neu) oder die Kette ist tot;
  einer weiter als 6 h voraus entsteht nur nach dem Zurückstellen der Uhr. Der Mindestvorlauf ist
  bewusst EINE SEKUNDE, nicht die Minute aus `RufbereitschaftAbfrage.MINDEST_ABSTAND_MS`: jeder
  Termin, der durchfällt, rückt auf jetzt + 6 h — also genau der alte Fehler; die Sekunde trennt
  nur den Termin ab, der gerade feuert. Der Wachhund rechnet vom ZIEL, nicht von jetzt, sonst läge
  er bis zu 6 h hinter dem Lauf, den er absichern soll. Alle übrigen Aufrufer (Wartungs-`finally`,
  `BootReceiver`, Master-Pause `resume()`, Wachhund) planen unverändert ab jetzt + 6 h. Es bleibt
  EIN Planer auf EINEM Slot — das Behalten ändert den Zeitpunkt, nicht die Zahl der Alarme.
  **Der Merker liegt in DEVICE-PROTECTED SharedPreferences (`wartung_kette.xml`)**, weil
  `scheduleNext()` auch aus dem `BootReceiver` vor der ersten Entsperrung läuft — ein CE-DataStore
  lieferte dort still „leer" und hielte das für den ganzen Prozess fest (Skill
  `cfalarm-persistenz-und-auth`); synchron, weil `scheduleNext()` synchron ist; eigene Datei, und
  kein Zugriff in einem Property-Initializer. Gemerkt wird ERST NACH dem Stellen (ein Merker ohne
  gestellten Alarm verwiese auf einen Lauf, den es nicht gibt), vergessen in `cancelNext()` (sonst
  stünde während der Master-Pause ein „Nächster Abgleich im Hintergrund" in der Status-Karte, der
  nie kommt). Jeder Zugriff wirft nie: Lesefehler = kein Termin = jetzt + 6 h, und die JVM-Tests
  fahren `scheduleNext()`/`cancelNext()` mit einem gemockten Context, dessen
  `createDeviceProtectedStorageContext()` null liefert. Die Datei liegt außerhalb der Backup-Domain
  `sharedpref` (wie `direct_boot_alarms.xml`) und reist nicht auf ein neues Gerät — ein fremder
  Termin wäre dort falsch. Festgehalten von `WartungsKettenZielterminTest` und
  `WartungsKettenTerminTest`.
- **Dieser `finally`-Block läuft in `withContext(NonCancellable)` und fängt den
  Master-Pause-Read.** Vorher stand der suspendierende `pausedNow()`-Read als erste Anweisung darin:
  in einer gecancelten Coroutine (`onDestroy()` → `serviceScope.cancel()`) warf er sofort, wodurch
  WEDER `scheduleNext()` NOCH `stopSelf(startId)` liefen — Request-Code 0 ist der einzige Slot, die
  rollierende Kette war damit bis zum nächsten Boot tot. Ebenfalls im `finally`: Dimmer-, DND- und
  Pre-Alarm-Refresh-Reschedule. Sie standen im tiefsten Erfolgszweig hinter fünf Returns, also
  gerade bei den häufigsten Läufen unerreichbar; bei Master-Pause wird abgeschaltet statt geplant.
- **Die 6h-Wartung MUSS Änderungen und Streichungen sehen können — die Sync-Entscheidung
  liegt als reines `MaintenanceLoadDecision` daneben.** Zwei Gates standen vor dem Delta-Sync, der
  Update/Delete als einziger Ort beherrscht: Events wurden nur geladen, wenn der letzte Alarm < 7
  Tage entfernt lag (bei einem 14 Tage gepflegten Dienstplan praktisch nie), und danach brach die
  Wartung ab, sobald es keine Schicht OHNE bestehenden Alarm gab — ein verschobenes Event behält
  seine Event-ID, ein gestrichenes erzeugt gar keinen Match. Folge real am 30.07.2026 (~4 Tage
  unbemerkt): Wecker zur alten Zeit bzw. für eine Schicht, die es nicht mehr gab. Danach lud sie
  bis 1.47 bei Puffer < 7 Tage ODER letzter echter Kalender-Abfrage ≥ 12 h ODER nächster Alarm
  ≤ 48 h (`shouldLoadEvents`). **Seit 1.48.0 lädt sie bei JEDEM Lauf**: das Gate sparte nur den
  events.list-Aufruf (das Netz war für das Token ohnehin schon da), ließ die App in freien Wochen
  aber bis zu 12 h nicht in den Kalender sehen. Sie synchronisiert **immer**, sobald Events
  vorliegen (die Schichterkennung davor meldet nur noch einen Konfigurationsdefekt und loggt die
  Zahl). `forceSync` heißt seither nur noch „direkt bei Google, am 15-min-Zwischenspeicher
  vorbei". Eigener Frische-Stempel `last_event_load_time` (Anzeige „Termine zuletzt abgerufen") —
  `last_maintenance_time` wird auch aus dem Vordergrund und nach einem Räumauftrag gestempelt (bis
  1.47 auch im Skip-Zweig des Gates). Die Leerlisten-Sperre bleibt. Festgehalten von
  `WartungLaedtBeiJedemLaufTest`.
- **`BootReceiver` liest die Kalenderauswahl über den DataStore und entscheidet nicht auf einem
  veralteten Snapshot.** Beim Boot ist der `StateFlow` noch nicht hydriert; und die
  Validierungs-/Löschschleife konnte einen vom parallel laufenden Wartungslauf gerade korrigierten
  Wecker wieder löschen, ohne ihn neu anzulegen (`BootAlarmValidation`). Außerdem setzt der Receiver
  **vor** der langen Recovery einen Wartungs-Anker (Foreground-Service, `forceSync=true`):
  `performCompleteSystemRecovery` läuft ohne `goAsync` in einem eigenen Scope und sitzt zuerst 5 s
  ab — in der Zeit ist der Prozess als „empty process" abschießbar, womit 6h-Kette, Sync und
  Dimmer-/DND-Planung lautlos ausfielen. Bei aktiver Master-Pause wird kein Anker gestartet
  (synchron über den Direct-Boot-Spiegel geprüft, weil `MasterPausePrefs` im CE-Storage nur
  suspendierend lesbar ist). Der `ACTION_PACKAGE_REPLACED`-Zweig ist entfernt: der Manifest-Filter
  kann ihn nicht zustellen (bräuchte `<data scheme="package"/>`, was die drei URI-losen Actions
  aussperren würde) — `MY_PACKAGE_REPLACED` deckt den echten Update-Fall ab.
- **`TimezoneChangeReceiver` startet die Wartung mit `forceSync=true`.** Ohne das Flag kehrte der
  angestoßene Lauf bis 1.47 im Normalbetrieb am Lade-Gate zurück, ohne den Kalender anzufassen —
  der Receiver war wirkungslos. Seit 1.48.0 lädt jeder Lauf; das Flag bleibt trotzdem Pflicht,
  weil ein Treffer im 15-min-Zwischenspeicher die Wanduhrzeiten der alten Zone hielte. Ein bloßes
  Re-Arming wäre kein Ersatz: es rechnet die gespeicherten Millis mit
  derselben Zone hin und zurück. **Am Gerät belegt (14.08.2026):** der Emulator zog eine
  stehengebliebene Uhr nach (GMT → Europe/Berlin), der Receiver feuerte („Zeitzonen-Wechsel erkannt
  - erzwinge Wartungslauf"), und alle Weckzeiten wurden NEU BERECHNET — `triggerTime` −2 h bei
  unveränderter Wanduhrzeit 05:30. Die Weckzeit ist eine Wanduhrzeit auf dem Kalendertag; ein
  Re-Arming hätte 07:30 ergeben.
- **Das "Nächsten Alarm überspringen"-Flag läuft zeitbasiert ab, nicht per ID-Match.**
  `AlarmSkipUseCase.skipNextAlarm()` löscht den System-Alarm SOFORT (SKIP-IMMEDIATE-UX) — damit
  feuert er nie wieder, und der eigentlich vorgesehene Rücksetz-Pfad
  (`checkAndProcessSkip()` via `AlarmReceiver.onReceive()`) ist für genau diesen Alarm für immer
  unerreichbar. Real beobachtet (26.07.–30.07.2026, ~4 Tage): das Flag blieb hängen, die Karte
  zeigte dauerhaft "Aufheben"/bräunliches Icon, bis der Nutzer manuell aufhob — obwohl der
  eigentliche Wecker in der Zwischenzeit korrekt (normal) geklingelt hatte. Auch ein
  ID-Mismatch in `checkAndProcessSkip()` (ein *anderer* Alarm feuert) räumt das Flag nicht auf
  (`ALARM_EXECUTED`-Zweig ruft bewusst kein `clearSkipStatus()`). Fix seit v1.18.2:
  `AlarmSkipState.skippedAlarmTriggerTime` speichert die ursprüngliche Weckzeit;
  `AlarmSkipUseCase.clearExpiredSkip()` setzt das Flag automatisch zurück, sobald diese Zeit
  verstrichen ist. Aufgehängt an `AlarmUseCase.syncAlarms()` — dem einzigen Einstiegspunkt der
  Event→Alarm-Pipeline (Vordergrund-Sync beim App-Öffnen UND 6h-Wartung) — bewusst kein neuer
  Scheduler. Wer den Ablauf wieder auf reines ID-Matching zurückbaut, holt sich den Bug zurück.
  **Zusätzlich braucht das Flag ein Gate in `syncAlarms()` UND einen Backstop in
  `scheduleSystemAlarm()`** (dem einzigen Weg in den `AlarmManager`, u. a. Boot-Restore): der
  übersprungene Alarm ist aus dem Repository gelöscht, sein Event galt damit für den nächsten Sync als
  NEU — System-Alarm wieder scharf plus falsche „Neue Schicht erkannt"-Notification.
- **Der Delta-Sync hat pro Event ein eigenes `try/catch`, das `CancellationException` weiterwirft.**
  Ohne das brach ein einzelner abgelehnter Alarm (verstrichene Weckzeit) über `getOrThrow()` den
  GESAMTEN Sync ab und ließ den Rest der unsortierten Map ungesetzt; wird die Cancellation dagegen als
  Event-Fehler verbucht, meldet die Abschlusszeile „complete" mit unvollständiger Liste. Die
  Abschlusszeile sagt jetzt, wenn Events übersprungen wurden.
- **Stille Schicht (`ShiftDefinition.isSilent`/`AlarmInfo.isSilent`, seit v1.20.0) ist KEIN Ersatz
  für eine optionale `alarmTime`.** `alarmTime` bleibt bewusst ein nicht-nullables Pflichtfeld — sie
  ist der Zeit-Anker, den DND/Dimmer/Feature A (Rufbereitschaft-Cutoff) weiterhin brauchen. Eine
  echte Nullable-`alarmTime` hätte `ShiftRecognitionEngine`/`AlarmUseCase`/`AlarmManagerService`/
  `ShiftMatch` durchzogen UND Feature A die Datengrundlage entzogen (kein Alarm = kein Eintrag in
  `getAllAlarms()` = kein Cutoff-Anker). Das Flag gated stattdessen NUR die Wecker-AUSLÖSUNG:
  `AlarmReceiver.isSilentAlarm()` (reine, testbare Funktion) prüft `alarmInfo?.isSilent == true` und
  überspringt bei Treffer per frühem `return@launch` — noch VOR dem Wake-Lock — sowohl
  `AlarmSoundService`-Start (Ton/Vibration/Vollbild) als auch `executeHueRulesForAlarm()`. Der
  Broadcast selbst feuert normal weiter, die `AlarmInfo` bleibt normal in `getAllAlarms()` — DND/
  Dimmer/Feature A sind davon unberührt. **Fail-safe wie der Skip-Check daneben:** schlägt der
  `AlarmInfo`-Lookup fehl (z. B. Direct Boot vor Entsperrung), gilt der Alarm NICHT als still — im
  Zweifel wecken statt versehentlich stumm bleiben. **Offene Lücke (Review 14.10.2026):** der
  Lookup fehlt auch im ENTSPERRTEN, kalt gestarteten Prozess (über Nacht beendet, Neustart) —
  `AlarmRepository` filtert beim Laden `triggerTime > jetzt`, und der gerade feuernde Wecker ist
  verstrichen. Eine stille Schicht klingelt dann. Die Hue-Weckzeit (#140) kommt deshalb aus dem
  Intent-Extra `EXTRA_TRIGGER_TIME`; für `isSilent` gibt es (noch) kein solches Extra.
- **„Deine Schicht beginnt um" (Notification + Vollbild) muss `AlarmInfo.shiftStartTime` zeigen,
  NICHT `triggerTime`/die Weckzeit** (Fix v1.20.1, Extra dafür heißt seither
  `AlarmReceiver.EXTRA_SHIFT_START_TIME`, Schlüssel `"shift_start_time_formatted"`). Real
  beobachtet: bei S2 (Weckzeit 14:30, Kalender-Schichtbeginn z. B. 14:48) zeigte die Anzeige die
  Weckzeit. Die eigentliche Falle lag NICHT in der Erstplanung (`AlarmManagerService.
  createEnhancedAlarmIntent()`, liest korrekt `ShiftMatch.calendarEvent.startTime`), sondern im
  weit häufiger durchlaufenen Re-Arming-Pfad `AlarmUseCase.scheduleSystemAlarm(alarmInfo)` — jeder
  der drei `syncAlarms()`-Zweige (neu/geändert/unverändert-re-armen) läuft darüber, also praktisch
  jeder App-Start, jede 6h-Wartung, jeder Boot. Diese Funktion baute bis dahin eine SYNTHETISCHE
  `CalendarEvent.startTime` direkt aus `alarmInfo.triggerTime` (der Weckzeit) — obwohl `AlarmInfo.
  shiftStartTime` (Epoch-Millis des echten Schichtbeginns, seit dem Rufbereitschaft-Cutoff-Feature
  vorhanden) bereits verfügbar war. Nur ein Live-Test am Emulator (Alarm über `cmd alarm set-time`
  wirklich feuern lassen, nicht nur Code-Review) hat das aufgedeckt — der ansonsten korrekt
  aussehende Fix an `createEnhancedAlarmIntent()` allein hätte den Bug NICHT behoben, weil dieser
  Pfad in der Praxis kaum greift. Snooze und Direct-Boot-Restore reichen denselben Wert unverändert
  durch (Schichtbeginn ändert sich durchs Schlummern nicht). **Unbekannter Schichtbeginn
  (`shiftStartTime <= 0`: manueller Wecker, Tag ohne Kalendereintrag) heißt leeres
  `EXTRA_SHIFT_START_TIME`, der Satz entfällt (#183, 17.10.2026).** `scheduleSystemAlarm` lässt
  `startTime` des Ersatz-Termins weiter auf die Weckzeit fallen (`AlarmUseCaseDeltaSyncTest` hält
  das fest), markiert den Fall aber in `calendarId`
  (`AlarmManagerService.KALENDER_ID_OHNE_SCHICHTBEGINN`); `schichtbeginnText()` macht daraus `""`,
  wie `AlarmRepository.formatShiftStartTime()` für den Direct-Boot-Spiegel. Hergang: bis dahin
  formatierte `createEnhancedAlarmIntent` `calendarEvent.startTime` ungeprüft — jeder manuelle
  Wecker zeigte „Deine Schicht beginnt um <Weckzeit>", seit #175 auch jeder laute Wecker „wie F" an
  einem Tag ohne Eintrag. **Falle:** `setAlarmFromShiftMatch(shiftMatch, autoAlarmEnabled, alarmId)`
  ist in 11 Testdateien mit `any(), any(), any()` gemockt; ein vierter Parameter mit Default bräche
  sie (Kotlin ruft `…$default`, Mockito sieht vier Argumente und drei Matcher), eine Überladung
  ließe die Mocks `null` liefern — deshalb reist die Information im `ShiftMatch`. Verworfen:
  `startTime == calculatedAlarmTime` als Signal, es verschluckte einen echten Schichtbeginn genau
  auf der Weckzeit. Test: `SchichtbeginnImWeckerTest` (ohne Markierung rot mit
  `expected:<[]> but was:<[04.06.2035 05:30]>`, 17.10.2026).
- **`ShiftConfig.autoAlarmEnabled = false` ist eine ECHTE, sofortige Pause** (seit v1.21.0,
  Wecker-Tab): `AlarmUseCase.syncAlarms()` ruft in diesem Zweig `clearInternalAlarms()` (cancelt
  System-Alarme + räumt Repository + Direct-Boot-Spiegel), nicht nur ein stilles `return
  emptyList()`. Wer diesen Aufruf entfernt, macht den Schalter wieder zur Attrappe, die nur
  *neue* Alarme verhindert, aber bestehende weiterlaufen lässt — das war der ursprüngliche,
  gemeldete Zustand. `ShiftViewModel.triggerAlarmCreationFromConfigUpdate()` ruft bei
  `!autoAlarmEnabled` zusätzlich direkt `alarmUseCase.deleteAllAlarms()`, unabhängig vom
  `CalendarStateHolder`-Cache-Zustand — sonst wirkt „Ausschalten" nicht, wenn gerade keine
  Kalender-Events geladen sind (realer Fall direkt nach App-Start).
- **`AlarmMaintenanceService.start()` fängt den abgelehnten Vordergrund-Start selbst — nicht die
  Aufrufer.** `startForegroundService()` wirft ab Android 12 eine
  `ForegroundServiceStartNotAllowedException`, wenn die App im Hintergrund ist und der Anlass nicht
  auf Androids Ausnahmeliste steht; **`ACTION_TIMEZONE_CHANGED` steht dort NICHT.** Von sechs
  Aufrufstellen fing genau eine nicht (`TimezoneChangeReceiver`), und eine Exception aus
  `onReceive()` reißt den Prozess mit — ausgefallen wäre damit genau die Neuberechnung, für die
  dieser Receiver als einzige Verteidigungslinie existiert. Der Fang steht deshalb in `start()`
  selbst (deckt jeden künftigen Aufrufer ab, gleiche Überlegung wie der Master-Pause-Backstop) plus
  ein Nachhol-Alarm auf **eigenem** Request-Code (`WartungsKettenPlanung.NACHHOL_REQUEST_CODE`,
  +10 s). Eigener Code, weil Code 0 der einzige Slot der rollierenden 6h-Kette ist; der
  Nachhol-Alarm plant sich nicht selbst nach, ist also kein zweiter Planer. Dazu reicht
  `AlarmMaintenanceBroadcastReceiver` das `forceSync`-Extra weiter — ohne das nähme der
  nachgeholte Lauf womöglich einen Treffer aus dem 15-min-Zwischenspeicher (nach einem
  Zeitzonenwechsel mit den Zeiten der alten Zone); bis 1.47 lief er ohne Erzwingen sogar am
  Lade-Gate wirkungslos zurück.
- **Nur ein EXAKTER Alarm ist ein erlaubter Anlass — der Nachholversuch ist deshalb gedeckelt.**
  Hier stand bis Prüfrunde 6 „das Feuern eines Alarms IST ein erlaubter Anlass"; das ist zu
  weit. Androids Ausnahme gilt für exakte Alarme (dieselbe Grenze, die den Weck-Notausgang im
  `AlarmReceiver` erzwingt). Ein ohne `SCHEDULE_EXACT_ALARM` **inexakt** gestellter Nachholversuch
  wird beim Feuern also erneut abgewiesen und stellt sich selbst wieder — eine endlose
  RTC_WAKEUP-Schleife im 10-Sekunden- bzw. Doze-Takt, aus „Wartung steht still" wird „Wartung steht
  still UND der Akku ist leer". `WartungsKettenPlanung.darfNachholen()` lässt deshalb nur nachholen,
  was exakt gestellt werden kann, und höchstens `MAX_NACHHOLVERSUCHE` mal (Zähler im Intent).
- **Der Wiederanlauf-Wachhund (Slot 8802) zieht die Kette wieder auf — er erzwingt keinen Lauf.**
  Er ist bewusst inexakt gestellt (sonst löschte ihn der Entzug von SCHEDULE_EXACT_ALARM mit) und
  darf aus demselben Grund keinen Vordergrunddienst starten. Seine erste Fassung tat genau das und
  nichts sonst: der Start wurde abgewiesen, `scheduleNext()` (das im `finally` des Dienstlaufs
  steht) lief nie, der Slot war nach einmaligem Feuern verbraucht — die Kette blieb tot, also genau
  der Zustand, gegen den er gebaut wurde. Deshalb ruft `AlarmMaintenanceBroadcastReceiver` beim
  Wachhund-Broadcast (Extra `EXTRA_WACHHUND`) zuerst `scheduleNext()` — reine AlarmManager-Arbeit,
  aus dem Hintergrund immer erlaubt — und prüft davor den Master-Pause-Spiegel, damit ein im selben
  Moment abgeschickter Wachhund eine frische Pause nicht aushebelt. Den sofortigen Wiederanlauf im
  Vordergrund leistet die Exact-Alarm-Statuskarte, nicht der Wachhund.
- **Die zwei Abgleiche nach „TimeOffice öffnen" (Slots 8804/8805) sind EINMALIG und kein zweiter
  Planer der Kette** (`service/TimeOfficeNachfassAbgleich`, seit 1.48.0). Anlass (12.10.2026, am
  Fairphone belegt): TimeOffice trägt einen geänderten Dienstplan erst in den Google-Kalender ein,
  wenn man die App ÖFFNET — Meldung 09:24, TimeOffice geöffnet 15:50:28, Hochladen 15:51:06, bei
  Google 15:52. Wer TimeOffice über den Knopf in der Karte „TimeOffice-Zuverlässigkeit" öffnet,
  bekommt deshalb zwei Abgleiche hinterher: nach 3 min (der gemessene Fall plus
  Fingerabdruck-Abfrage) und nach 10 min (langsames Hochladen). Ihr Empfänger
  `TimeOfficeNachfassReceiver` startet NUR `AlarmMaintenanceService.start(forceSync = true)` —
  keine zweite Wartungsimplementierung, dieselbe Haltung wie Rufbereitschafts-Abfrage,
  Netz-Nachholung und `TimezoneChangeReceiver`. Eigene Slots aus demselben Grund wie beim
  Nachhol-Alarm (8801): auf Code 0 ersetzten sie den geplanten nächsten regulären Lauf. Sie planen
  sich nicht selbst nach; dass jeder dieser Läufe in seinem `finally` die Kette auf jetzt + 6 h
  stellt, ist der gewohnte Gang nach jedem Lauf. Ein zweiter Druck stellt dieselben zwei Slots neu
  (`FLAG_UPDATE_CURRENT` auf festem Code) — die Abgleiche rücken nach hinten, sie stapeln sich
  nicht. **Master-Pause:** `plane()` fragt den Device-Protected-Spiegel (synchron, aus einem
  Knopf-Handler ohne Coroutine) und stellt während der Pause nichts; dieselbe Funktion
  (`pausiert()`) entscheidet, ob die Karte „Danach gleicht CF-Alarm … ab" verspricht.
  `MasterPauseUseCase.pause()` räumt beide über `abbrechen()` ab (Zwilling von #131/G11-14 bei der
  Rufbereitschafts-Abfrage: sonst startete bis zu 10 min nach dem Pausieren ein Wartungslauf samt
  Vordergrund-Benachrichtigung); `resume()` stellt sie bewusst NICHT neu — sie hängen an einem
  Knopfdruck, es gibt keinen Ist-Zustand, aus dem sie sich neu rechnen ließen. `abbrechen()` baut
  denselben PendingIntent wie `plane()` (gemeinsamer Bau, Rückgabetyp bewusst nicht
  ausgeschrieben — mit `: PendingIntent` liefe es im Unit-Test-Modus still ins catch). **Was es
  nicht leistet:** ohne Exact-Alarm-Berechtigung (API 31/32 entziehbar) wird ungenau gestellt, und
  ein ungenauer Alarm darf beim Feuern keinen Vordergrunddienst starten — die beiden Abgleiche
  entfallen dann faktisch. Kein WorkManager aus demselben Grund (Vordergrund-Start aus einem Worker
  wird ab Android 12 abgelehnt). Festgehalten von `TimeOfficeNachfassAbgleichTest` (Abstände,
  Slots, Kollision mit 0/8801/8802/8803) und `MasterPauseUseCaseTest` (Abräumen in `pause()`).


- **Full-Screen-Intent bei ENTSPERRTEM Gerät ist KEIN Bug.** Die Doku sagt: „While the user is
  using the device, the system UI might display a heads-up notification instead of launching your
  full-screen intent." Das Vollbild ist für das GESPERRTE Gerät gedacht — ein Test mit entsperrtem
  Handy in der Hand beweist nichts. Seit Android 14 entzieht der Play Store zusätzlich
  `USE_FULL_SCREEN_INTENT`, wenn er die App nicht als Wecker-App einstuft; dafür gibt es die
  Status-Karte mit `canUseFullScreenIntent()`.

## Notification-Kanäle: warum eine Anhebung eine neue ID braucht (19.08.2026, Runde 7)

Der Weckerkanal `alarm_sound_service` wurde von der Ersteinführung bis v1.9.7 mit
`IMPORTANCE_LOW` angelegt. Commit `74f1f08` hob ihn auf `IMPORTANCE_HIGH` und ergänzte
`setBypassDnd(true)` sowie `lockscreenVisibility = VISIBILITY_PUBLIC` — **unter derselben ID**.
Aus der SDK-Quelle (`NotificationManager.createNotificationChannel`, KDoc):

> The importance of an existing channel will only be changed if the new importance is **lower**
> than the current value […] All other fields are ignored for channels that already exist.

Und für den naheliegenden Ausweg „löschen und neu anlegen" gilt im selben Dokument: ein
gelöschter Kanal wird bei Wiederanlage unter derselben ID *un-deleted with all of the same
settings it had before*. Deshalb ist der einzige tragfähige Weg eine **versionierte ID**
(`alarm_sound_service_v2`) plus einmaliges `deleteNotificationChannel()` der alten, damit in den
Systemeinstellungen kein toter Zwilling stehenbleibt.

**Warum es sieben Prüfrunden überlebt hat:** ein frisch installiertes Gerät zeigt den Fehler nie,
und ein Emulator nach `clear_app_data` ebenso wenig. Sichtbar wird er ausschließlich auf einer
Installation, die den Kanal schon vor der Anhebung angelegt hatte — also genau auf dem Gerät des
Nutzers. Die Frage, die ihn gefunden hat, lautete: *„Was passiert bei einem Update auf einer
Installation, die es schon gibt?"*

**Unversioniert und damit derselben Falle ausgesetzt, falls dort je etwas angehoben wird:**
`alarm_notausgang` (`AlarmReceiver`), `alarm_maintenance` und `alarm_maintenance_alerts`
(`AlarmMaintenanceService`), `calendar_unavailable_alerts` (`CalendarUnavailableNotifier`),
`shift_change_alerts` (`ShiftChangeNotifier`). Heute unschädlich, weil sie nie angehoben wurden.

**Und der Text daneben darf keinen Stufennamen behaupten.** Die Reparaturanweisung der
Status-Karte nannte erst „Standard oder höher", dann „Hoch" — beides schickte den Nutzer auf
`IMPORTANCE_DEFAULT`, den dieselbe Karte als zu niedrig verwirft; in der deutschen Liste von
Android 8/9 heißt „Hoch" genau diesen Wert, auf neueren Versionen gibt es den Eintrag gar nicht.
Der Text beschreibt seither die **Wirkung** („die oberste Stufe, bei der die Meldung auf dem
Bildschirm eingeblendet wird"), abgeleitet aus demselben Prädikat, das auch urteilt.

## Schlummern (Runde 8, 20.08.2026): aufgegebener Versuch, ehrlicher Fehlschlag, Instanzzustand

**Der aufgegebene Armierungsversuch.** `SchlummerEntscheidung.armiere()` (Top-Level-Objekt in
`AlarmManagerService.kt`, Android-frei testbar) plant erst (`plane`) und merkt danach vor
(`merke` → `rememberPendingSnooze`, schreibt in `AlarmPrefs`, also CE-Storage). Warf NUR das
Vormerken, meldete die Funktion `FEHLGESCHLAGEN` und ließ den Alarm stehen — scharf im
AlarmManager, während beide Aufrufer (Vollbild und Notification) dem Nutzer ausdrücklich sagen
„Es ist KEIN weiterer Weckruf geplant — stelle dir bitte selbst einen". Ohne Merker — laut
eigenem KDoc „die einzige Spur" — erreichte ihn danach weder die Master-Pause noch
`deleteAllAlarms()` noch das Abmelden: er feuert später unerwartet und ist durch nichts mehr
abzuräumen. **Der Kommentar an dieser Stelle BENANNTE die Gefahr und nahm sie in Kauf** — genau
der Fall, für den die Regel aus Runde 7 gilt: ein Kommentar, der die Gefahr benennt, ist kein
Schutz. Jetzt räumt `gibAuf()` zurück, BEVOR der Fehlschlag gemeldet wird (dieselbe Regel wie
beim Löschen von Alarmen, nur rückwärts angewandt).

**Warum der Rückbau drei unterscheidbare Ausgänge hat** (`RueckbauErgebnis.ABGERAEUMT /
MISSLUNGEN / BEWUSST_BEHALTEN`) und als Funktion hereingereicht wird: `restorePendingSnoozes()`
benutzt DIESELBE `armiere()`. Dort ist der Merkereintrag die **Vorlage** des Laufs, nicht sein
Ergebnis — `merke` zieht ihn nur nach. Ein Rückbau, der dort abbräche, löschte über
`forgetPendingSnooze()` die einzige Spur, aus der der Schlummer nach jedem weiteren Neustart
wieder auftauchen könnte: aus einem Schreibfehler würde ein endgültig verlorener Weckruf.
Deshalb bleibt dort alles stehen, und `MELDUNG_ALARM_BLEIBT` klingt bewusst harmloser als
`MELDUNG_RUECKBAU_FEHLER` — sonst schickt die Zeile „durch nichts mehr abzuräumen" eine spätere
Fehlersuche in die falsche Richtung. Alles außer `ABGERAEUMT` führt zu `FEHLGESCHLAGEN_UNKLAR`;
dessen Nutzertext verspricht NICHTS (weder „kein Weckruf" noch „es klingelt") und sagt nur die
Wirkung plus den Ausweg.

**Ein gescheitertes Schlummern muss unterscheidbar sein.** `armSnooze()` liefert bewusst einen
Boolean — `scheduleSnooze()` verwarf ihn. Im Vollbild kam dazu, dass ZUERST der Ton gestoppt und
erst danach geplant wurde, umgekehrt zum Schwesterpfad im `AlarmSoundService`, der genau diese
Reihenfolge begründet. Der Bildschirm schloss sich bei Fehlschlag exakt wie bei Erfolg: kein
Systemalarm, kein Merker, keine Rückmeldung, und der Nutzer legt sich hin. Reihenfolge jetzt
angeglichen (erst planen, dann Ton stoppen), das Ergebnis wird ausgewertet, und die Activity
bleibt im Fehlerfall offen. **Der TITEL gehört zum Ergebnis, nicht zur Renderstelle**
(`TITEL_PAUSE` / `TITEL_FEHLER` / `TITEL_UNKLAR`): ein gemeinsamer Titel „Kein Schlummer-Wecker
gestellt" stand auch über `HINWEIS_UNKLAR` und holte die Lüge eine Zeile höher zurück — am
Sperrbildschirm ist der Titel im eingeklappten Zustand die einzige vollständig gelesene Zeile.
Jeder Titel nennt deshalb kurz die WIRKUNG, nicht die Ursache.

**Instanzzustand des Vollbilds.** Bis Runde 8 endete `snoozeAlarm()` immer in `finish()`, die
Activity überlebte keinen Schlummerversuch — mit dem neuen Fehlerpfad bleibt sie offen, und
`onNewIntent()` setzte daraufhin bei JEDER Zustellung `schlummerHinweis` und die Einweg-Sperre
zurück. Die Wecker-Notification trägt denselben PendingIntent aber auch als `setContentIntent()`:
ein Tipp auf die laufende Benachrichtigung ist DERSELBE Wecker und löschte den Hinweis „kein
weiterer Weckruf". Unterschieden wird jetzt über die Alarm-Kennung (`Weckvorgang.istAnderer`);
**bei fehlender Kennung gilt „derselbe Vorgang"**, weil nur der umgekehrte Irrtum einen Wecker
kostet: hält man einen neuen Wecker fälschlich für denselben, steht eine überflüssige Warnung
über einem laut klingelnden Wecker, den man weiterhin stoppen kann.

## Ein Funkloch ist kein Anmeldeproblem (09.09.2026, v1.40.3)

**Was der Nutzer sah.** Eine Benachrichtigung: „Anmeldung erforderlich — Dein Kalender kann nicht
synchronisiert werden. Bitte öffne die App und melde dich an." Es gab nichts anzumelden. Die App
war angemeldet, blieb angemeldet, und sechs Stunden später synchronisierte sie anstandslos weiter.

**Was das Gerätelog zeigte** (Fairphone 6, `debug_logs_2026-09-09.txt`, Zeilen 1737–1899):

```
11:48:12.933  🔄 Token expired, attempting refresh...      (Token lief 06:48 ab)
11:48:29.874  Old token cleared                            (clearToken hing 17 s)
11:48:29.918  E/Token: Google Play Services refresh failed
              java.io.IOException: NetworkError
                at GoogleAuthUtil.getToken(...)
                at OAuth2TokenManager.refreshViaGooglePlayServices(OAuth2TokenManager.kt:311)
11:48:29.921  E/Maintenance: Token refresh failed, aborting maintenance
11:48:30.968  D/Network: Network capabilities changed - hasInternet: false
17:48:37.377  🔐 Token encrypted and saved ... rotations=282
17:48:38.266  ✅ Maintenance completed: 4 alarms in sync
```

Die Zeile eine Sekunde nach dem Fehlschlag ist der Beleg: das Gerät hatte kein Netz. Über neun
Tage Log war das der **einzige** solche Abbruch — kein beharrlicher Defekt, ein Aussetzer.

**Der Fehler im Code** war eine Zeile Bequemlichkeit: `performMaintenance` behandelte **jedes**
`isFailure` von `getValidToken()` gleich. Dabei unterscheidet `TokenException` die Fälle längst.
Es ist genau dieselbe Sorte Fehldiagnose, die zwei Bildschirmseiten weiter unten schon einmal
behoben wurde — dort steht seither, ein unlesbarer Kalenderauswahl-Read sei „KEINE
Konfigurations-Meldung, die Auswahl ist nur unlesbar". Auf der Kalenderseite war die Lehre
gezogen, auf der Token-Seite nicht.

**Warum eine falsche Handlungsaufforderung teuer ist und nicht bloß unschön:** sie verbraucht
Glaubwürdigkeit. Wer zweimal vergeblich die App geöffnet und nichts vorgefunden hat, öffnet sie
beim dritten Mal nicht mehr — und beim dritten Mal ist der Zugriff dann wirklich entzogen.

### Die Einstufung folgt dem Vertrag von GoogleAuthUtil

> **Seit Oktober 2026 holt die App das Token über den AuthorizationClient**, der diesen Vertrag
> nicht hat (keine `IOException`, ein Funkloch kommt als `hasResolution`). `AutorisierungsEinstufung`
> stellt ihn her und setzt für jeden vorübergehenden Fehlschlag eine `IOException` in die Kette —
> `WartungTokenFehler` blieb deshalb unverändert. Hergang im Auth-Skill (`auth-und-token.md`,
> Abschnitt AuthorizationClient).

`WartungTokenFehler.einstufe()` rät nicht, sondern liest die zugesicherte Semantik ab:
`IOException` heißt bei `GoogleAuthUtil` ausdrücklich „vorübergehend, später erneut versuchen",
`GoogleAuthException` heißt „endgültig, ohne Zutun des Nutzers wird das nichts". Entscheidend ist
deshalb die **Ursache** eines `RefreshFailed`, nicht sein Typ.

Damit das überhaupt entscheidbar ist, musste `TokenException.RefreshFailed` erst eine `cause`
bekommen: bis v1.40.2 wurde nur `e.message` in den Text übernommen und die Ursache verworfen. Ein
Funkloch war danach von einem entzogenen Zugriff nicht mehr zu unterscheiden — die Information war
zum Zeitpunkt der Entscheidung schlicht weg.

Das `when` über die versiegelte `TokenException` ist **exhaustiv**: ein künftiger Subtyp lässt die
Stelle nicht mehr übersetzen, statt still in einen Default zu fallen. Die Ursachenkette wird
durchlaufen (`refresh()` wickelt seinen eigenen Fehlschlag noch einmal ein, die `IOException`
liegt dann zwei Ebenen tief) und gegen eine im Kreis zeigende `cause`-Kette abgesichert.

**Die Richtung im Zweifel:** Alles, was keine `TokenException` ist, gilt als VORÜBERGEHEND. Eine
unbekannte Ursache rechtfertigt keine Behauptung über die Anmeldung; sichtbar wird sie über die
Entprellung trotzdem. Auch `StorageFailed` ist vorübergehend — Tink oder DataStore sind kaputt,
und eine Neuanmeldung repariert daran nichts.

### „Vorübergehend" heißt entprellt, nicht stumm

Die gefährliche Gegenrichtung wäre, den Netzfall einfach still zu schlucken: Ein Zustand, der den
Alarm-Sync dauerhaft anhält, muss sichtbar sein, sonst versiegen die Wecker lautlos — dieselbe
Überlegung wie beim `CalendarUnavailableNotifier`, und die Entprellung ist bewusst dieselbe.
Gemeldet wird ab dem **zweiten** Fehlschlag in Folge, und dann mit einem Text, der nichts
Falsches behauptet („Kalender-Synchronisation gestört"). Ein `bereitsGemeldet`-Merker verhindert,
dass sich dieselbe Störung alle sechs Stunden erneut meldet; ein gültiges Token setzt beides
zurück.

**Der Text nennt bewusst keine Dauer.** „Seit Stunden" wäre naheliegend und wäre falsch: dank der
Netz-Nachholung unten können zwei Fehlschläge in Folge auch wenige Minuten auseinanderliegen.

**Das Zurücksetzen hängt am TOKEN, nicht am Gesamterfolg des Laufs.** Der Zähler zählt
Token-Fehlschläge, und die Wartung steigt danach noch an mehreren Stellen regulär aus (keine
Kalender ausgewählt, Abruf gescheitert, unvollständig oder leer; bis 1.47 auch das Lade-Gate). Am
Ende des Laufs aufgehängt bliebe die Entprellung nach einem
übersprungenen Lauf fälschlich scharf.

**Der Merker gehört nicht in den Konfigurations-Export** (`ConfigBackupFilter.RUNTIME_KEYS`). Die
gefährliche Richtung ist das importierte „wurde schon gemeldet": ein frisches Gerät hielte seine
erste echte Störung für bereits ausgesprochen und bliebe still, während die Synchronisation steht.

**Die Meldung wird wieder eingesammelt, wenn die Ursache weg ist** - eine Stoerungsmeldung ueber
einer funktionierenden App ist dieselbe Sorte Unwahrheit wie die falsche Anmeldeaufforderung.
Aber NUR, wenn `bereitsGemeldet` stand: die Notification-ID 1002 teilen sich alle
Handlungs-Meldungen des Dienstes (auch „Keine Kalender ausgewaehlt" und „Schicht-Konfiguration
nicht lesbar"), blindes Abraeumen loeschte womoeglich eine fremde, weiterhin zutreffende Meldung.
Stand der Merker dagegen, war die letzte Meldung nachweislich unsere - jeder Lauf der laufenden
Serie ist in Schritt 1 ausgestiegen und kam an keiner anderen Meldestelle vorbei.

### Nachgeholt wird, sobald wieder Netz da ist — nicht nach einem geratenen Abstand

Der abgebrochene Lauf hinterließ bis v1.40.2 sechs Stunden Funkstille: `MAX_NACHHOLVERSUCHE`
greift nur bei einem abgelehnten **Vordergrund-Start**, nicht bei einem inhaltlich gescheiterten
Lauf. Ein fester Nachholabstand rät ins Blaue — er ist entweder zu kurz (weckt das Gerät im
Funkloch immer wieder ohne Aussicht auf Erfolg) oder zu lang.

Die Bedingung, auf die es ankommt, kennt das System bereits: `NetworkType.CONNECTED`. WorkManager
hält sie in seiner eigenen Datenbank vor, also über **Prozesstod und Neustart hinweg** — ein
`ConnectivityManager`-Callback im laufenden Prozess könnte das nicht, denn der Prozess einer
Wecker-App ist zwischen zwei Wartungsläufen regelmäßig gar nicht da. Dasselbe Muster fährt
`CalendarPreAlarmRefreshScheduler` schon.

**Das ist kein zweiter Planer der 6h-Kette** (die Invariante gilt weiter): ein einmaliger Auftrag,
der sich nicht selbst nachstellt und keinen AlarmManager-Slot belegt. Er startet denselben
Wartungslauf, den auch `TimezoneChangeReceiver` anstößt; dessen `finally` zieht die Kette
anschließend regulär weiter. `forceSync = true` holt die Termine direkt bei Google, am
15-min-Zwischenspeicher vorbei, wie die anderen Anlass-Läufe. Bis 1.47 war es Pflicht: der
ausgefallene Lauf hatte den Frische-Stempel nicht gesetzt, der Puffer der bestehenden Wecker
reichte meist noch weit, und ohne Zwang hätte das damalige Lade-Gate ausgerechnet den
Nachholversuch an der Kalender-Abfrage vorbeigeführt. Seit 1.48.0 lädt jeder Lauf.

**Der Vordergrund-Start aus einem Worker heraus wird abgelehnt** (Android 12+; nur das Feuern
eines *exakten* Alarms steht auf der Ausnahmeliste, ein WorkManager-Auftrag nicht).
`AlarmMaintenanceService.start()` fängt das seit jeher selbst ab und holt per exaktem Alarm ~10 s
später nach. Dieser Rückfallpfad wird deshalb bewusst benutzt statt umgangen — und deshalb geht
die Nachholung über den Service statt direkt auf `syncAlarms`: es soll EINE
Wartungsimplementierung geben.

**Der Deckel (`MAX_NETZ_NACHHOLVERSUCHE = 3`) ist nicht optional.** Die Nachholung hängt an
„Netz verfügbar", und ein Anschluss ohne echten Internetzugang (Hotel-WLAN vor dem Login, Captive
Portal) erfüllt diese Bedingung dauerhaft. Jeder Lauf scheiterte dann erneut mit `IOException`,
forderte sofort die nächste Nachholung an und weckte das Gerät im Minutentakt — exakt der Fehler,
gegen den `WartungsKettenPlanung.darfNachholen` existiert, nur an anderer Stelle. Angefordert wird
außerdem nur bei **nachgewiesener** Netzursache; sonst wartete der Auftrag auf eine Bedingung, die
längst erfüllt ist, liefe sofort und scheiterte an derselben Ursache.

### Am Emulator nachgestellt (09.09.2026)

Flugmodus an, Uhr per `cmd alarm set-time` über den Token-Ablauf hinaus gestellt (ohne Root
möglich, `auto_time` vorher auf 0 — sonst holt NTP die Uhr zurück, sobald das Netz wiederkommt,
und der Versuch löst sich in Luft auf).

| Was | Beleg aus dem Gerätelog |
|---|---|
| 1. Fehlschlag | `W/Maintenance: Token voruebergehend nicht erneuerbar … (Art=VORUEBERGEHEND, 1. Fehlschlag in Folge)` — **keine** Benachrichtigung |
| 2. Fehlschlag | dieselbe Zeile mit „2. Fehlschlag in Folge", dazu `android.title=String (Kalender-Synchronisation gestört)` in `dumpsys notification` — **nicht** „Anmeldung erforderlich" |
| Ursache korrekt durchgereicht | `TokenException$RefreshFailed: Google refresh failed: NetworkError` als `cause` im WARN |
| Netz zurück | `20:48:19.421 Network capabilities changed - hasInternet: true` → `20:48:19.464 🌐 WARTUNG: Netz wieder da - Nachholung startet` — **43 ms** |
| Nachholung greift durch | `Maintenance service started (erzwungener Lauf)` → `✅ WARTUNG: Stoerungsserie beendet` → `✅ Maintenance completed: 3 alarms in sync in 631ms` |
| Meldung wird eingesammelt | nach dem geglückten Lauf zählt `dumpsys notification` **0** Treffer auf „Kalender-Synchronisation gestört" |

Zwei Fallen, die beim Nachstellen Zeit gekostet haben und beim nächsten Mal Zeit sparen:

- **Ein Zeitsprung schreibt in eine andere Logdatei.** Springt die Uhr auf den Folgetag und danach
  (per NTP) zurück, verteilt sich EIN Versuch auf `debug_logs_<beide Tage>.txt`. Ein „das ist nicht
  im Log" heißt hier erst einmal nur: nicht in dieser Datei.
- **`dumpsys jobscheduler` bricht mitten im Dump ab** („Failed to write while dumping service
  jobscheduler: Broken pipe"), wenn die Ausgabe durch eine Pipe läuft. Ein fehlender Job in einem
  so abgeschnittenen Dump ist kein Befund — gezielt greppen statt filtern und blättern.
- **Ein großer Zeitsprung lässt regulären Lauf UND Wiederanlauf-Wachhund gemeinsam fällig werden**;
  jede Zeile steht dann doppelt im Log. Das ist der `ServiceRunTracker`-Fall, kein Doppel-Planer.

- **`BootAlarmValidation.beurteile` kennt seit #51 den Abruf-Horizont.** Fehlt die Kennung UND liegt
  der Schichtbeginn `>=` Horizont, lautet das Urteil `JENSEITS_DES_ABRUFS`: wiederherstellen, nichts
  löschen, nichts melden. Ohne das räumte ein Neustart nach einer verkleinerten Vorausschau alle
  Wecker hinter dem neuen Fenster ab — dieselbe Regel wie `syncAlarms()` Schritt 1.

## Treffer ohne Wecker und Wecker ohne Termin (Umbau Schichttyp, Etappe 1, Oktober 2026)

Der Umbau machte zwei neue Fälle möglich: einen erkannten Termin, der keinen Wecker bekommt, und
einen Wecker, zu dem es keinen Termin gibt. Beide laufen durch die Paarung von `syncAlarms()`
(`SyncKandidat`, Paarung erst über Kennung, dann über Weckzeit + Schicht) — der Grund, warum ein
Kandidat keinen Alarm hat, steht in `SyncKandidat.ohneWecker` (`OhneWecker`), nur fürs Log.

- **Wecker aus am Typ (#168).** Ein Typ mit `weckerAn = false` ist erkannt, aber ohne Wecker: sein
  Treffer wird `SyncKandidat` mit `neuerAlarm = null`, `ohneWecker = WECKER_AUS` — wie einer mit
  verstrichener Weckzeit. Schritt 1 räumt einen gepaarten Wecker ab (Cancel vor Delete), OHNE
  „Schicht entfernt"; Spannen und Krank-Logik sehen den Treffer weiter. `weckerAn` ist nicht
  `isEnabled` (das schaltet die Erkennung und mit ihr die Spanne ab). Den Treffer stattdessen aus
  den Kandidaten wegzulassen — der Weg, den `isEnabled = false` nimmt — fände den gestellten Wecker
  in der Paarung nicht, und Schritt 1 meldete ihn als entfernte Schicht. Festlegung des Betreuers
  in #168. Test: `WeckerAusAmTypSyncTest` (auch Paarungsrunde (b) bei gleichzeitig neuer
  Feed-Kennung). **Hingenommen:** aus → an meldet über `notifyCreated` „Neue Schicht erkannt", wie
  ein wieder aktivierter Typ — es gibt keinen Merker, warum der Wecker fehlte.
- **Ein Dienst übernimmt die Rufbereitschaft (#172).** Steht am selben Tag wie eine Rufbereitschaft
  ein Treffer der Kategorie Dienst (der nachgetragene Einsatz), wird der Ruf-Treffer `SyncKandidat`
  ohne Alarm (`RUF_UEBERNOMMEN`) — derselbe Weg wie „Wecker aus". Die Ruf-SPANNE bleibt in
  `persistShiftSpans`, denn aus ihr lesen `RufbereitschaftAbfrage` und `DndOnCallCutoffResolver`.
  Die Frage stellt EINE reine Funktion, `uebernommeneRufTermine` (`shift/RufUebernahme.kt`); **der
  Tag ist das Datum des Termin-BEGINNS, nicht der Weckzeit** (beim Nachtdienst fallen sie
  auseinander; ganztägig = sein Datum). Nur Kategorie Dienst übernimmt, unabhängig von `weckerAn`
  und verstrichener Weckzeit des Dienstes: der Tag folgt dem Dienst-Typ. Den Treffer stattdessen
  aus `shiftMatches` zu entfernen, nähme die Spanne mit — stündliche Abfrage und das DND-Ende 05:00
  fielen an genau dem Tag weg, an dem der Chef angerufen hat. Festlegung des Betreuers in #172
  (SPEC E3). Tests: `RufUebernahmeTest`, `RufUebernahmeSyncTest` (auch Paarungsrunde (b)).
  **Hingenommen wie bei #168:** wird der Einsatz gestrichen, meldet der Sync den Dienst-Wecker zu
  Recht als entfernt und den zurückkehrenden Ruf-Wecker als „Neue Schicht erkannt".
- **Wecker an einem Tag ohne Kalendereintrag (#175).** Ein Wecker „wie <Typ>" ist ein
  `SyncKandidat` mit der Kennung `ohne-eintrag:<Datum>` (`AlarmUseCase.OHNE_EINTRAG_PRAEFIX`, Test
  `istOhneEintragWecker()`), `shiftStartTime = 0`, Name, `shiftId` und `isSilent` vom Verweistyp,
  alles deterministisch. Welche Tage es sind, sagt `tageOhneEintrag` (Kalender-Skill
  `cfalarm-kalender-und-schichten`). Er läuft durch den normalen Delta-Pfad (Cancel vor Delete,
  Freigabe-Gate, Skip-Anker, Leerlisten-Räumung — die Kennung ist NICHT leer), meldet aber NIE
  `notifyCreated`/`notifyUpdated`/`notifyDeleted` und zählt nicht in der Krankmeldung. **Er nimmt
  an Paarungsrunde (b) auf KEINER Seite teil:** sonst übernähme ein echter Termin desselben Typs
  auf einem bisher leeren Tag (gleiche Weckzeit, gleiche Schicht) den synthetischen Wecker still,
  und die neue Schicht meldete sich nie. Keine Schichtspanne. Der Zweig `shiftMatches.isEmpty()`
  greift nur, wenn auch keine leeren Tage anstehen. **Heute** fällt weg, wenn eine schon BEENDETE
  Spanne aus dem `ShiftSpanStore` (Stand VOR dem Schreiben dieses Laufs) heute berührt
  (`heuteDurchBeendeteSpanneBelegt`), oder wenn die Spannen unlesbar sind. Hier ist „im Zweifel
  wecken" die falsche Richtung: der Abruf beginnt bei jetzt, nach einem Nachtdienst bis 07:00 sähe
  heute leer aus, und der Verweistyp klingelte nach dem Dienst. **Bekannte Restlücke:** ein heute
  beendeter, noch nicht eingeordneter Code hat keine Spanne. Test: `OhneEintragSyncTest`.
- **Die Boot-Validierung urteilt nicht über diese Wecker (#182).** `BootReceiver.performAlarmRecovery`
  stellt sie über `scheduleSystemAlarm` wieder her; ob der Tag noch leer ist, entscheidet allein
  `syncAlarms()`. Die Frisch-Nachlese (`BootAlarmValidation.snapshotStillCurrent`) gilt weiter: anders
  als manuelle Wecker gehören sie dem Sync, der parallele Wartungs-Anker räumt sie ab, sobald der Tag
  einen Termin hat, und ohne Nachlese armierte die Recovery den gerade gelöschten Eintrag aus ihrem
  alten Snapshot (System-Alarm ohne Repository-Eintrag). Ihr `eventChecksum` ist immer leer, die
  Nachlese fragt also nur „steht er noch im Bestand?". Hergang: die Kennung steht nie in
  `currentEventMap` und ihr Weckpunkt nie in `ermittleWeckpunkte()`, also urteilte `beurteile()` bei
  jedem Neustart mit vollständigem Abruf `LOESCHEN_TERMIN_WEG`. Test: `BootAlarmOhneEintragTest` (in
  `BootAlarmValidationTest.kt`, ganzer `performAlarmRecovery`-Ablauf; Mutationsprobe 17.10.2026:
  Zweig abgeschaltet → Behalten-Test rot, „am ganzen Validierungsblock vorbei" → Nachlese-Test rot).
- **Im Wecker-Tab ist so ein Wecker KEIN Dienst** (Gegenprüfung Etappe 1): `baueWeckerTage` nimmt
  `AlarmUseCase.istOhneEintragWecker` aus `schichtenDesTages`. Er hat keine Spanne, Dimmen,
  „Nicht stören" und die Rufbereitschafts-Abfrage des Typs treten nicht ein; nur das Licht hängt am
  Wecker und bleibt als Kärtchen. Test: `WeckerTageTest` „Tag ohne Eintrag nennt keinen Dienst …"
  (vor dem Fix rot).
- **Lehre aus allen vier:** wer einen weiteren Wecker ohne Termin oder einen Treffer ohne Wecker
  einführt, prüft ihn gegen jeden Löschzweig, der über Kennung oder Weckpunkt mit der
  Kalenderlesung vergleicht (Delta-Sync UND Boot-Validierung), gegen die Meldungen von
  `syncAlarms()` und gegen jede Anzeige, die aus `shiftName` auf Typ-Wirkungen schließt.

## Stummer Wecker startet das Licht (Umbau Etappe 4, 1.60.0)

- **„Stille Schicht gated NUR die Wecker-AUSLÖSUNG“ heißt seit #251: Ton, Vibration, Vollbild und
  Wecker-Notification bleiben aus, das Licht nicht. Die Neubewertung von Dimmer/DND nach dem Wecker
  (`ZeitkettenArmierer.armiere("WECKER AUSGELOEST")`) bleibt beim stillen Wecker weiter aus.** Hergang:
  Das Issue ändert nur das Licht; der stille Wecker beendet das Dimm-Fenster über seine Schichtspanne
  (Kommentar an `GeklingelteWeckzeiten.merke`). Die Verzweigung steckt jetzt in der reinen Funktion
  `fuehreWeckvorgangAus` mit Lambdas (Muster `starteWeckerMitNotausgang`) und ist damit erstmals ohne
  Android-Kontext getestet. (#251)
