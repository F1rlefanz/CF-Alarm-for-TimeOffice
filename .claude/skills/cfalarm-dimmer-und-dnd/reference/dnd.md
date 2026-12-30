# DND-Steuerung (Nicht stoeren) — Hergang

> Hergang zu den Kurzregeln in `CLAUDE.md` und in der `SKILL.md` daneben: welcher Bug die
> Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde.
> Jede Zeile hier hat einmal echten Schaden verhindert — im Zweifel gilt sie, nicht die Intuition.
>
> **Stand seit #218 (Etappe 3, 1.59.0):** Die beiden Fenster-Trigger und der Ruf-Cutoff sind
> Schalter AM TYP (`DndTypSchalter`, `TypNichtStoeren`); die globalen Schalter `DndPrefs.Toggles`
> und `onCallCutoffMinutes` liest `DndScheduleUseCase` nicht mehr. Wo unten von ihnen die Rede ist,
> beschreibt das den Stand davor — das Prinzip (zwei Trigger, ein Klipp-Schritt) gilt weiter, nur je
> Typ. Hergang des Umbaus: `reference/typ-fenster.md`.

## Inhalt

- Zwei Fenster-Trigger plus ein Klipp-Modifikator, kein Regel-Editor
- Rufbereitschaft-Cutoff (`DndOnCallCutoffResolver`, seit v1.20.0) klippt statt eine eigene
- Ein geaendertes Dimm-Fenster muss die DND-Kette mitziehen — an JEDER Setter-Stelle
- Modus 1 dupliziert KEINE Fenster-Logik
- Das `…WithStatus` ist kein Luxus: der Lesefehler muss über die Dimmer-DND-Grenze kommen
- Modus 2 braucht `AlarmInfo.shiftStartTime`
- Ein Alarm ist ein Weckzeitpunkt, eine `ShiftSpan` ist ein DIENST — die Dienstzeit-Fenster
- `ShiftSpan.alarmTriggerTime` ist NICHT redundant
- Verstrichene Weckzeit ist KEINE entfernte Schicht
- `AutomaticZenRule`, nicht rohes `NotificationManager.setInterruptionFilter()`
- Nur ab API 30 (Android 11)
- Policy ist vollständig Nutzer-konfigurierbar (`DndPrefs.Policy`), NICHTS hart codiert
- `ensureZenRule()` aktualisiert eine bereits registrierte Regel bei JEDEM Tick mit
- Der DND-Zustand gehört ins eigene Log — Androids Zen-Protokoll wird geflutet
- Mehrere gleichzeitig aktive Zen-Regeln kombinieren sich vermutlich „freizügigste gewinnt" pro
- Eigener Request-Code `REQ_DND_TICK = 7712`
- `DndScheduleUseCase.CONDITION_ID` ist `by lazy`
- `ensureZenRule()` prüft `Build.VERSION.SDK_INT` direkt
- Am Fairphone 6 (Android 16) verifiziert (28.07.2026)
- Logcat-Fallstrick beim Debuggen, kein Bug

---

- **Zwei Fenster-Trigger plus ein Klipp-Modifikator, kein Regel-Editor.** `dnd/DndScheduleUseCase`
  kennt zwei unabhängig schaltbare Fenster-Quellen (`DndPrefs.Toggles`): „Schlaf-Fenster folgt dem
  Dimmer" und „Während der Dienstzeit". Kein `DndRule`-Modell — ein früherer, adversarial geprüfter
  Entwurf mit vollem Regel-Editor wurde zugunsten dieser einfacheren, tatsächlich angefragten Lösung
  verworfen. Der On-Call-Cutoff (siehe eigener Punkt unten) ist bewusst KEINE dritte Fenster-Quelle,
  sondern ein Klipp-Schritt, der auf das Ergebnis der beiden Quellen angewendet wird.
- **Rufbereitschaft-Cutoff (`DndOnCallCutoffResolver`, seit v1.20.0) klippt statt eine eigene
  Fensterlogik/Policy zu duplizieren.** Der Nutzer markiert bestimmte Schichten als On-Call —
  seit dem Umbau vom 16.09.2026 per `ShiftDefinition.isOnCall` im Schicht-Editor (bis dahin die DND-eigene
  Namensliste `DndPrefs.onCallShifts`, per `RufbereitschaftMigration` übernommen; dieselbe Quelle
  steuert die stündliche Kalender-Abfrage, Hergang im Kalender-Skill); an einem so erkannten Tag wird JEDES aus den beiden
  bestehenden Quellen berechnete Fenster auf eine feste, konfigurierbare Uhrzeit
  (`DndPrefs.onCallCutoffMinutes`, Default 05:00) gekappt — unabhängig davon, welche Quelle das
  Fenster erzeugt hat. **Keine separate Policy für On-Call-Nächte:** dieselbe `AutomaticZenRule`
  gilt bis zum Cutoff unverändert (z. B. bleiben Anrufe geblockt, falls das die normale Policy so
  vorsieht — bewusste Nutzer-Entscheidung, kein Versehen). Zwei beim ersten Bau selbst adversarial
  gefundene und gefixte Fallen: (1) Der Cutoff-Tag darf NICHT unconditional der Kalendertag von
  `shiftStartTime` sein — bei abends beginnenden On-Call-Schichten (z. B. 21:00) läge die
  Cutoff-Uhrzeit (z. B. 05:00) sonst VOR Schichtbeginn und klippt die falsche, unbeteiligte Vornacht
  statt der eigentlichen On-Call-Nacht; der Tag muss auf den Folgetag rollen, sobald die Schicht
  ab/nach der Cutoff-Uhrzeit desselben Tages beginnt. (2) Der Cutoff-Zeitpunkt muss über
  `LocalTime.atZone()` als echte Wanduhrzeit aufgelöst werden, NICHT als Mitternacht-Instant plus
  fixer Minuten-Millis-Offset — sonst landet er an einem DST-Vorspringen-Tag eine Stunde zu spät.
  `DndOnCallCutoffResolverTest` hält beide Fälle fest.
- **Ein geaendertes Dimm-Fenster muss die DND-Kette mitziehen — an JEDER Setter-Stelle, nicht nur
  an der, wo es zuerst auffiel.** Weil Modus 1 keine eigene Fensterquelle hat (siehe naechster
  Punkt), ist jede Verschiebung der Dimm-Fenster zugleich eine Verschiebung der DND-Fenster. Die
  Regel war seit dem Umbenennungs-Nachzug im Code ausformuliert (`ShiftViewModel`: „umgekehrt zieht
  ein geaendertes Dimm-Fenster die DND-Kette sehr wohl mit") — **umgesetzt war sie aber nur dort
  und im Konfigurations-Import.** Acht Setter in `DimmerViewModel`/`DimmerRulesViewModel` riefen
  ausschliesslich `dimSchedule.enable()`; `DndScheduleUseCase` war in beiden ViewModels nicht
  einmal injiziert. **Am Fairphone 6 real gemessen (23.08.2026):** Der Nutzer stellte um 09:59 um
  (Regeln AN, Nacht-Standard AUS). Der Dimmer rechnete sofort neu und schaltete ab
  (`Naechster Dimm-Wechsel geplant: 22:00`), danach kam **keine einzige `CFAlarm.Dnd`-Zeile mehr**,
  und `settings get global zen_mode` lieferte weiterhin `1` — „Nicht stoeren" blieb bis zum
  naechsten eigenen DND-Tick um 12:30 stehen, knapp drei Stunden ohne Grund. Die Selbstheilung
  kommt spaetestens mit der 6h-Wartung; in einer Rufbereitschaftsnacht sind drei Stunden aber genau
  die verlorenen Anrufe, gegen die der On-Call-Cutoff ueberhaupt gebaut wurde. Seit v1.32.1 haben
  beide ViewModels einen Nachzug; seit v1.34.3 liegt er als `ZeitkettenArmierer` an EINER Stelle, die alle fuenf frueheren Kopien abloest.
  Drei Dinge daran sind tragend: **Reihenfolge Dimmer → DND** (DND liest die Dimm-Zeitleiste LIVE;
  `dataStore.edit {}` kehrt erst nach persistiertem Write zurueck, das DND-`enable()` sieht den
  neuen Stand also nur in dieser Reihenfolge), **`withContext(NonCancellable)`** (die Setter haengen
  am `viewModelScope` — verlaesst der Nutzer die App direkt nach dem Toggle, entsteht sonst wieder
  genau der gemeldete Zustand; dieselbe Falle wie bei der frueheren Slider-Entprellung), und **je
  ein eigenes `runCatching`** (ein Fehlschlag der einen Kette darf die andere nicht mitreissen).
  **Die Abgrenzung gehoert dazu und ist keine Sparsamkeit:** reine DARSTELLUNGS-Setter
  (Verdunkelung/Waerme) rufen weiterhin nur `dimSchedule.enable()` —
  „Nicht stoeren" kennt nur die Fenster einer Zeitleiste, nicht ihre Farbe, und ein DND-`enable()`
  waere dort eine komplette zusaetzliche Fensterberechnung ohne jede Wirkung. `DimmerDndNachzugTest`
  haelt beide Richtungen fest (neun Faelle mit `inOrder`), `DimmerViewModelRenderSettersTest` die
  Gegenprobe `verify(dndSchedule, never()).enable()`. **Am Emulator nachgemessen (24.08.2026):**
  Wellness-Toggle → `17:37:28.033 Dimmer`, `17:37:28.046 Dnd`; Verdunkelungs-Regler → nur die
  Dimmer-Zeile. Wer einen neuen fensterrelevanten Setter ergaenzt, traegt ihn in beide Tests ein.
- **Modus 1 dupliziert KEINE Fenster-Logik.** Er ruft `DimScheduleUseCase.previewTimelineWithStatus()`
  direkt auf (seiteneffektfrei) statt eine eigene Kopie der Dimmer-Fensterberechnung zu pflegen.
  Einbahnstraße wie `CalendarStateHolder`: `dnd/` liest von `dimmer/`, nie umgekehrt — der Dimmer
  bleibt unverändert und unwissend von DND. Wer hier eine eigene, „ähnliche" Fensterberechnung für DND
  einbaut, öffnet genau das Drift-Risiko (zwei Quellen der Wahrheit für „ist gerade Nacht"), vor dem
  die adversariale Kritikrunde gewarnt hat.
- **Das `…WithStatus` ist kein Luxus: der Lesefehler muss über die Dimmer-DND-Grenze kommen.** Nach
  einem transienten Lesefehler des Alarm-Bestands blieb DND-Modus 1 bis zu 6 h ohne „Nicht stören",
  obwohl der Dimmer sich planmäßig nach 15 min erholte und die Nacht dimmte: der Fehler passiert
  INNERHALB von `DimScheduleUseCase.computeWindows()` und kam bei DND als ununterscheidbar leere
  Fensterliste an, sein eigenes `alarmReadFailed` blieb `false` (der eigene Spannen-Zweig — bis
  v1.25.1 `getAllAlarms()`, seither `shiftSpanStore.spansNow()` — wird bei nur-Modus-1 nie
  betreten) und `fallbackTick()` plante den 6-Stunden-Keep-alive statt des 15-Minuten-Retry. Wer
  den Status wieder wegoptimiert, holt genau das zurück.
- **Modus 2 braucht `AlarmInfo.shiftStartTime`**, nicht `triggerTime` (Weckzeit, meist vor
  Schichtbeginn wegen Anfahrt) und nicht nur `shiftEndTime`. Gesetzt in
  `AlarmUseCase.createAlarmFromShiftMatch` aus `shiftMatch.calendarEvent.startTime` — exakt
  daneben, wo `shiftEndTime` aus `calendarEvent.endTime` gesetzt wird.
- **Ein Alarm ist ein Weckzeitpunkt, eine `ShiftSpan` ist ein DIENST — die Dienstzeit-Fenster
  kommen seit v1.25.2 aus `ShiftSpanStore`, NICHT mehr aus dem Alarm-Bestand.** Der überlebt die
  Weckzeit nicht, und das ist richtig so: `AlarmRepository` verwirft abgelaufene Alarme in BEIDEN
  Ladepfaden und lehnt das Speichern eines vergangenen Alarms ab — ein abgelaufener Alarm wäre
  genau die verwaiste, armierte Leiche, gegen die die übrigen Zusicherungen geschrieben sind. Bis
  v1.25.1 hing `DndShiftSpanResolver` aber genau daran: der erste `syncAlarms()` nach dem
  Klingeln räumte den Alarm, und mit ihm das Fenster der Schicht, die GERADE LÄUFT. Am Emulator
  gemessen (14.08.2026): 20.08. 08:00, mitten in der Frühschicht (Termin 06:00–14:12, Alarm
  05:30 bereits gefeuert) → `zen_mode=0`, Regel `STATE_FALSE`; nach dem Fix `zen_mode=1`,
  `STATE_TRUE`. Drei Dinge gehören zusammen: die Spannen werden in `syncAlarms()` **vor** dem
  Vergangenheits-Filter geschrieben (genau die Schichten, die der Alarm-Bestand nicht mehr
  hergibt), **auch in den beiden Leer-Zweigen** („keine Events" / „keine passende Schicht" —
  ohne das hält eine alte Spanne DND dauerhaft an, während die App „kein Dienst" anzeigt), und
  der Schreibvorgang ist **nicht-fatal gekapselt** (ein Nebenschauplatz darf den Alarm-Sync nie
  abbrechen). Eine Spanne kennt bewusst **kein `isActive` und kein „übersprungen"**: ein
  deaktivierter oder übersprungener Wecker ändert nichts daran, dass der Dienst stattfindet.
- **`ShiftSpan.alarmTriggerTime` ist NICHT redundant.** `DimWindowResolver` leitet den
  **Kalendertag** eines Slots aus der Weckzeit ab (`buildRuleSpans`,
  `Instant.ofEpochMilli(a.triggerTime)`). Wer die Spanne ohne diesen Wert baut und einen
  Platzhalter einsetzt, datiert den Slot auf 1970 und zerstört die Tagesverankerung ALLER
  Dimm-Fenster — dieselbe Fehlerklasse, die schon einmal falsche Dimm-Nächte erzeugt hat. Der
  Dimmer zieht seine Regel-Slots deshalb aus den Spannen; der Alarm-Bestand speist nur noch die
  flachere Weckzeit-Zeitleiste (die auch manuelle Wecker kennt). Bis v1.33.0 lief zusätzlich die
  **Wellness**-Quelle über den Alarm-Bestand — sie dimmte VOR der Weckzeit, ihr Fenster war nach
  dem Klingeln ohnehin vorbei; seit dem Ein-Modell (v1.34.0) gibt es sie nicht mehr.
- **Verstrichene Weckzeit ist KEINE entfernte Schicht.** Der Löschzweig des Delta-Syncs meldete
  jeden Schichtmorgen „Schicht entfernt" für den Dienst, den der Nutzer gerade antrat — beide
  Fälle landen im selben Zweig (`!newAlarmsMap.containsKey(eventId)`), aber nur einer ist eine
  Änderung des Dienstplans. `expiredEventIds` trennte sie (seit der Paarung ein `SyncKandidat` ohne
  Alarm, `ohneWecker = VERSTRICHEN`; Skill `cfalarm-wecker-und-boot`): der Alarm wird weiterhin gecancelt und
  gelöscht (in dieser Reihenfolge), nur `notifyDeleted()` unterbleibt und das Log sagt „Weckzeit
  verstrichen, Termin läuft weiter". `AlarmUseCaseDeltaSyncTest` hält BEIDE Richtungen fest —
  der Regressionswächter für die echte Löschmeldung ist der wichtigere Teil.
- **`AutomaticZenRule`, nicht rohes `NotificationManager.setInterruptionFilter()`.** Der
  rohe Filter überschreibt kommentarlos das manuelle DND des Nutzers und jede fremde
  Automatisierung (Bixby/Tasker/System-Zeitplan) — kein Owner-Konzept, letzter Schreiber gewinnt.
  Die selbst registrierte Zen-Regel (eigene, rule-scoped `ZenPolicy`) erscheint stattdessen
  sichtbar unter Einstellungen → Ton → Nicht stören → Zeitpläne und koexistiert sauber.
- **Nur ab API 30 (Android 11).** Der 7-arg-`AutomaticZenRule`-Konstruktor mit
  `configurationActivity`-Ownership (kein `ConditionProviderService` nötig) existiert erst ab
  API 30; darunter bietet `DndPermissionHelper.isFeatureSupported()`/`DndScheduleUseCase.isSupported()`
  das Feature bewusst gar nicht an, statt einen zweiten Ownership-Pfad zu pflegen.
- **Policy ist vollständig Nutzer-konfigurierbar (`DndPrefs.Policy`), NICHTS hart codiert.**
  `buildAutomaticZenRule()` liest `prefs.policyNow()` und baut die `ZenPolicy` daraus — keine
  Kategorie ist im Code fest verdrahtet. **Vorfall, der zu dieser Entscheidung führte (28.07.2026):**
  ein erster Entwurf setzte `allowMedia(false)` und `allowAlarms(false)` hart, "um konsequent zu
  sein" — das schaltete live einen laufenden Podcast stumm und ließ sich vom Nutzer nicht mal mehr
  manuell zurückregeln (`allowMedia` wirkt auf die Medien-Audiospur, nicht nur auf Töne). Seither:
  Defaults `blockCalls`/`blockMessages`/`blockConversations`/`blockReminders`/`blockEvents` = `true`
  (das ist der eigentliche Zweck von „Nicht stören"), `blockSystem`/`blockMedia`/`blockAlarms` =
  `false` (unberührt, bis der Nutzer es explizit anschaltet). `allowRepeatCallers` bleibt eigene
  Nutzer-Option (Default an) — wiederholte Anrufer (Notfall) kommen durch, wenn `blockCalls` aktiv
  ist. Der Wecker selbst ist von `blockAlarms` unabhängig: `AlarmSoundService.setBypassDnd(true)`
  umgeht JEDE DND-Konfiguration, auch die eigene — `blockAlarms` betrifft nur FREMDE Wecker-Apps.
- **`ensureZenRule()` aktualisiert eine bereits registrierte Regel bei JEDEM Tick mit
  `updateAutomaticZenRule()`**, nicht nur bei der Erstregistrierung. Sonst wirkt eine
  Policy-Änderung des Nutzers erst nach einer Neuinstallation, weil die einmal registrierte Regel
  ihre alte `ZenPolicy` sonst dauerhaft behält — exakt der Fehler, der beim ersten Bau übersehen
  wurde (siehe Vorfall oben: die Regel hätte den Fix sonst erst nach Deinstallation bekommen).
- **Mehrere gleichzeitig aktive Zen-Regeln kombinieren sich vermutlich „freizügigste gewinnt" pro
  Kategorie** — beobachtet am 28.07.2026: während unsere Regel UND ein bereits vorhandener,
  fremder System-/Hersteller-Modus ("Schlafenszeit", 22–6 Uhr) gleichzeitig aktiv waren, blieben
  Anrufe/Klingelton hörbar (der andere Modus erlaubte sie, das gewann), aber Medien wurden stumm
  (nur unsere Regel hatte dazu überhaupt eine Meinung). Nicht durch eigenen Code behebbar — unsere
  Regel kann eine Kategorie nicht zuverlässiger blockieren, als es die am wenigsten strenge
  gleichzeitig aktive fremde Regel erlaubt. **"Koppeln mit Schlafenszeit" bewusst NICHT gebaut
  (29.07.2026, AOSP-Quellcode-verifiziert, geräteunabhängig):** Apps können laut Android-API nur
  EIGENE `AutomaticZenRule`s lesen/steuern (`getAutomaticZenRules()` ist auf das aufrufende Package
  beschränkt) — ein fremder/System-Modus kann weder ausgelesen noch direkt geschaltet werden. Nicht
  erneut aufrollen ohne neuen Anlass.
- **Systemweites dunkles Design: über `UiModeManager` gesperrt, über eine eigene Zen-Regel
  vorgesehen (28.12.2026, #278; noch nicht gebaut).** `UiModeManager.setNightMode()` verlangt
  `android.permission.MODIFY_DAY_NIGHT_MODE` (`protectionLevel="signature|privileged|role"`, dazu
  `@hide`, siehe `core/res/AndroidManifest.xml` im AOSP-Quellcode), und `setApplicationNightMode()`
  wirkt nur auf die eigene App. Daraus stand hier bis zum 28.12.2026, der Theme-Wechsel sei
  „unerreichbar" — das übersah `ZenDeviceEffects.setShouldUseNightMode(true)` an einer
  `AutomaticZenRule` (öffentlich ab API 35, nur der „Nicht stören"-Zugriff nötig). Im AOSP-Quellcode
  gelesen (Entwicklungsstand), **nicht** mit einer App-Regel am Gerät gemessen:
  - Der Wechsel kommt sofort nur bei Nutzeraktion, Bildschirm aus oder Sperre, sonst beim nächsten
    Bildschirm-Aus (`DefaultDeviceEffectsApplier.updateOrScheduleNightMode`). Am Gerät gesehen ist
    das nur für den EINGEBAUTEN Zeitplan des dunklen Designs: Startzeit erreicht, Bildschirm an, es
    blieb hell.
  - Mit `INTERRUPTION_FILTER_ALL` geht die Regel nicht in die gemeinsame Policy ein, schaltet also
    nichts stumm. Die Effekte aller aktiven Regeln werden dagegen vereinigt
    (`ZenModeHelper.updateAndApplyConsolidatedPolicyAndDeviceEffects`).
  - Deshalb eine ZWEITE Regel, nicht der Effekt an der DND-Regel: deren Fenster sind andere (auch
    während des Kalendereintrags, ohne den Weckzeit-Nachlauf).
  - Endet das Fenster zur Weckzeit, baut der Designwechsel `AlarmFullScreenActivity` neu auf — vor
    dem Einbau am Gerät prüfen.

  Nachtlicht und „Extra dunkel" sind dagegen verworfen: `WRITE_SECURE_SETTINGS` gibt es nur per ADB,
  der Dimmer kann beides selbst, und die gesetzte Einstellung überlebte den Prozess.
- **Eigener Request-Code `REQ_DND_TICK = 7712`**, eigene rollierende Exact-Alarm-Kette
  (`DndScheduleReceiver`) — bewusst NICHT mit dem Dimmer-Tick (`REQ_TICK = 7710`,
  `DimScheduleUseCase`) oder der 6h-Wartung (Code 0) zusammengelegt. Zwei fachlich unabhängige
  Features, unabhängig deaktivierbar; ein Bug in einem darf nicht das andere mitreißen.
- **`DndScheduleUseCase.CONDITION_ID` ist `by lazy`.** Eager ausgewertet scheiterte `Uri.parse()` im
  Unit-Test-JVM bereits bei der Companion-Initialisierung und riss über die dauerhaft gescheiterte
  Klassen-Initialisierung auch fremde Tests mit, die die Klasse nur mocken wollten. Produktionsverhalten
  unverändert.
- **`ensureZenRule()` prüft `Build.VERSION.SDK_INT` direkt**, nicht nur über `isSupported()` –
  Lint verfolgt die Absicherung für `@RequiresApi`-Aufrufe (`buildAutomaticZenRule()`) nur bei
  einem lokalen, direkten SDK_INT-Vergleich zuverlässig durch mehrere Funktionsebenen.
- **Am Fairphone 6 (Android 16) verifiziert (28.07.2026):** Die Zen-Regel registriert sich echt,
  erscheint unter Einstellungen → Ton → Nicht stören → Zeitpläne mit funktionierendem
  `configurationActivity`-Link, `setAutomaticZenRuleState()` wird korrekt aufgerufen und der
  Zustand korrekt berechnet (`ZEN_MODE change value` je nach aktivem Fenster). **Zweiter Lauf
  (29.07.2026) nach dem Policy-Fix:** `adb shell dumpsys notification --noredact` zeigt die
  tatsächlich registrierte Regel mit `alarms=allow, media=allow, calls=disallow, messages=disallow,
  repeatCallers=allow` — exakt die neuen Defaults, `updateAutomaticZenRule()` nachweislich beim
  Tick aufgerufen. **Dritter Lauf (14.08.2026, Emulator): beide zuvor offenen Punkte belegt.**
  „Während der Dienstzeit" mit echten Kalenderzeiten: am AD1-Tag um 04:00 `zen_mode=1`/
  `STATE_TRUE`, um 05:30 `zen_mode=0`/`STATE_FALSE` — der Rufbereitschaft-Cutoff kappt, obwohl
  der Termin bis 24:00 läuft und der Alarm noch steht. Und die Anrufer-Ausnahme
  (`allowRepeatCallers`) per simuliertem Anruf (`adb emu gsm call`): erster Anruf
  `SKIP_RINGING (Inaudible: isVolumeOverZero=true, shouldRingForContact=false)` im
  Telecom-Log — also von UNSERER Regel unterdrückt, nicht von der Lautstärke —, der
  Wiederholungsanruf derselben Nummer 34 s später `START_RINGER` + `START_VIBRATOR`.
  Einschränkung: simulierte Telefonie, aber die Entscheidung fällt in Androids
  `matchesCallFilter` gegen die registrierte Regel, also im identischen Codepfad.
- **Logcat-Fallstrick beim Debuggen, kein Bug:** `W/System.err` mit `java.lang.Exception: Stack
  trace` + `Thread.dumpStack()` rund um `setAutomaticZenRuleState()` ist Androids eigenes internes
  Aufruf-Tracing für Zen-Änderungen — sieht wie ein Crash aus, ist keiner. Der direkt folgende
  `V/Settings: ZEN_MODE change value to X` sowie der eigene Erfolgs-Log bestätigen den echten
  Aufrufausgang.


## Verifikationsregel: einen alarmabgeleiteten Trigger IMMER nach dem Klingeln messen

Die Zusicherung „Die Dienstzeit-Fenster kommen aus `ShiftSpanStore`, nicht aus dem Alarm-Bestand"
stammt aus einem Nachweis, der **unvollständig war und deshalb einen echten Bug durchgelassen**
hat — das ist der lehrreiche Teil, nicht der Fix.

Geprüft worden war nur ein AD1-Tag, an dem der Wecker noch NICHT gefeuert hatte; dort sah alles
richtig aus. Am 20.08. um 08:00, mitten in der Frühschicht (Termin 06:00–14:12, Wecker 05:30
bereits gelaufen), war „Nicht stören" AUS: `zen_mode=0`, Regel `STATE_FALSE`. Ursache: die
Fenster kamen aus dem Alarm-Bestand, und ein Alarm überlebt seine Weckzeit nicht. Der Code war
seit v1.18.0 unverändert und hatte mehrere Code-Sweeps überstanden — im Code sah die Kopplung
plausibel aus. Aufgefallen ist sie erst beim Messen zum richtigen Zeitpunkt.

**Regel daraus:** Jeden Trigger, der aus dem Alarm-Bestand abgeleitet ist, mindestens einmal NACH
dem Feuern des Alarms messen — vorher misst man nur den halben Tag. Und: eine Code-Prüfrunde
ersetzt die Geräteverifikation nicht; das ist inzwischen der dritte Beleg dafür.

## Der DND-Zustand gehört ins eigene Log — Androids Zen-Protokoll wird geflutet

Seit **1.39.6** (05.09.2026). Betrifft `DndDiagnostik` und `DndScheduleUseCase.applyCurrentState`.

**Der Anlass war eine Frage, die sich nicht beantworten ließ.** Am Morgen des 05.09.2026 lief auf
dem Fairphone der Frühschicht-Wecker (05:30). Für den Dimmer war der Fall in einer Zeile geklärt —
`Dimmen aus - Grund=KEIN_FENSTER_TROTZ_REGELN` (seit #217 heißt der Grund
`KEIN_FENSTER_TROTZ_TYP_FENSTERN`), also endete das Dimmen mit der Weckzeit statt erst
um 06:00, genau wie der Anker `ALARM_SONST_CLOCK` es soll. Für DND stand im Datei-Log des ganzen
Tages **nur viermal** `Naechster DND-Wechsel geplant: …`. Ob „Nicht stören" um 05:30 tatsächlich
ausging, war daraus nicht zu lesen, nur zu erschließen: aus der Lage der Grenzen (05:30 → 06:00 →
14:12 → 22:00) und aus `lastActivation=2026-09-05T04:00:00Z` der Zen-Regel, also 06:00 Ortszeit.
Der Eigentümer bestätigte, dass es gepasst hat — aber eine Bestätigung aus dem Gedächtnis ist
kein Beleg, und beim nächsten Mal ist es vielleicht keine Bestätigung, sondern eine Beschwerde.

**Warum Androids eigenes Protokoll nicht einspringt.** `dumpsys notification` führt ein „Zen Log"
aus zwei Unterlogs mit je **100 Plätzen** — das ist keine Messung, sondern AOSP-Konstante
(`ZenLog.java`: `SIZE = Build.IS_DEBUGGABLE ? 200 : 100`, dazu je ein `LocalLog` für
`STATE_CHANGES` und `INTERCEPTION_EVENTS`). Ein Debug-Build verdoppelt nur auf ~66 Minuten und
hilft für eine Frage vom Vortag also auch nicht. Nur eines davon beantwortet „war die Regel an oder aus":
**State Changes** — und genau das flutet Googles Digital Wellbeing
(`com.google.android.apps.wellbeing`, Regel „Schlafenszeit") **im Minutentakt** mit
`config: setAzrState … (ORIGIN_APP) no changes`, auf seiner eigenen Regel, die dabei
`enabled=FALSE, state=STATE_FALSE, disabledOrigin=3` ist und seit `lastActivation=2026-07-28` nicht
mehr lief. Drei Einträge pro Minute gegen 100 Plätze — der Abschnitt reichte in der Nachmessung vom
05.09.2026 von 14:49:43 bis 15:20:46, also **31 Minuten**. Die halbe Stunde ist damit keine
FP6-Eigenheit, sondern ausgerechnet.

Dass es drei Einträge je Aufruf sind, erklärt `ZenModeHelper.setConfigLocked`: bei unveränderter
Konfiguration kehrt es NICHT früh zurück, sondern überspringt nur `dispatchOnConfigChanged()` und
die Policy-Anwendung und ruft weiterhin `evaluateZenModeLocked(...)`, das seinerseits
`set_zen_mode` protokolliert. Das „no changes" beschreibt die Config, nicht den Aufwand.

**Das Geschwister-Unterlog `Interception Events` ist NICHT betroffen.** In derselben Messung reichte
es von 04.09. 23:00 bis 05.09. 13:43 zurück — knapp 15 Stunden, inklusive des Weckers dieses Morgens
(`05:01:01 … com.google.android.deskclock`). Die Aussage „`dumpsys notification` reicht nur eine
halbe Stunde zurück" wäre also zu breit und würde ein brauchbares Werkzeug wegwerfen: unbrauchbar
ist es für *war die Regel an*, brauchbar bleibt es für *welche Benachrichtigung wurde unterdrückt*.

**Schaden für uns: keiner, nachgeprüft.** Wellbeing ändert den Zen-Zustand nicht (`no changes`, DND
blieb aus) und fasst unsere Regel nicht an — von den 100 Einträgen des Fensters trug kein einziger
unsere Regel-ID. Die Kosten trägt das Gerät: `dumpsys batterystats --charged` zählte über 2 d 5 h
**1340** Wakeups auf `…wellbeing.action.TASK_MANAGER_URGENT_ALARM` gegen **16** für unsere gesamte
App (Wartung, beide Ticks, Wecker). Dass genau dieser Alarm die Zen-Zeilen schreibt, ist nicht
bewiesen — der Takt passt, mehr nicht. Abstellen lässt sich nichts davon; es heißt nur, dass eigenes
Protokollieren nicht optional war.

**Und es ist nirgends dokumentiert.** Weder `setAzrState` im Minutentakt noch der Alarm-Tag
`TASK_MANAGER_URGENT_ALARM` liefern öffentlich einen Treffer — kein Issue, kein Bugreport. Es gibt
nur die allgemeine Foren-Folklore „Digital Wellbeing zieht Akku, schalt es ab". Wer hier später
nach einer Quelle sucht, findet keine: diese Notiz IST die Quelle. Und weil niemand es gemeldet
hat, ist auch nicht damit zu rechnen, dass es verschwindet.

**Was jetzt passiert.** `applyCurrentState()` schreibt nach dem erfolgreichen
`setAutomaticZenRuleState` eine Zeile:

```
🔕 Ruhezeit AN - Fenster 22:00-05:30 (folgt dem Dimmer)
🔕 Ruhezeit AN - Fenster 06:00-14:12 (Dienstzeit)
🔔 Ruhezeit AUS - ausserhalb aller 17 Fenster
```

**Auf WARN, und das ist der Punkt** — Release-Logs tragen nur WARN und höher, und diese Frage
stellt sich ausschließlich hinterher. Dieselbe Abwägung wie beim Vorwecken und bei
`visibilitySnapshot()`. Ein gewöhnlicher Tag kostet vier Zeilen, weil die Zeile über die zuletzt
protokollierte **entprellt** ist; ohne das schriebe jeder Keep-alive-Tick (6 h), jeder Retry
(15 min) und jeder ViewModel-Setter dieselbe Aussage erneut. Der Merker lebt bewusst nur im
Speicher: nach einem Prozesstod wiederholt sich die Zeile einmal — für eine Log-Zeile im
CE-Storage zu lesen und zu schreiben wäre der schlechtere Tausch.

**Die Herkunft eines Fensters (`DndQuelle`) ist reine Diagnose.** DND bleibt binär, jede aktive
Quelle genügt; wer aus der Herkunft eine Vorrang-Regel baut, ändert das Verhalten. Sie überlebt den
Rufbereitschaft-Cutoff nur deshalb, weil `DndOnCallCutoffResolver.clip()` **1:1 und
reihenfolgetreu** abbildet (es kürzt, teilt nicht, fasst nicht zusammen) — deshalb steht im Code
eine Größenprüfung als Wächter: wer `clip()` später teilen lässt, fällt auf die ungeklippten
Fenster zurück, statt Herkunft und Zeit zu vertauschen.

**Am Gerät verifiziert** (05.09.2026, FP6, echte Konfiguration): erster Aufruf nach dem
App-Ersetzen schrieb `W … 🔔 Ruhezeit AUS - ausserhalb aller 17 Fenster`, der zweite vier Sekunden
später nur noch `D … unveraendert: …`. Beide Hälften — die Zeile und ihre Entprellung — damit
belegt, nicht nur unit-getestet.
