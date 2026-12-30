---
name: cfalarm-bauen-und-testen
description: "Build-, Emulator- und Testverfahren der CFAlarm-Wecker-App: welche Gradle-Tasks Netz brauchen und welche nicht offline laufen, warum der Konfigurations-Cache Deprecation-Warnungen verschluckt, wie bei zwei angesteckten Geraeten gezielt nur der Emulator getroffen wird statt zusaetzlich das produktive Handy, warum ein Emulator ohne Bildschirmsperre keinen brauchbaren Direct-Boot-Test erlaubt, warum gruene Unit-Tests kein Startbeweis sind, und welches Log-Level wo landet (Logger.business auf INFO mit PII nur im Debug-Datei-Log, Release-Logs nur WARN+). Zu verwenden vor dem Bauen, Installieren, Instrumentieren oder Verifizieren am Geraet, bei Gradle- oder Lint-Auffaelligkeiten, beim Planen einer Geraeteverifikation, bei Fragen zu Log-Level, Datei-Log, Logcat-Auswertung oder PII im Log, und bevor Testergebnisse als Beleg behauptet werden."
---

# Bauen, Emulator und Geraetetests

Unten stehen die **Kurzregeln** dieses Bereichs — was gilt, und was bei Bruch passiert.
Die wecker-kritische Teilmenge davon steht zusätzlich in `CLAUDE.md` (dort immer geladen, als
Sicherheitsnetz für den Fall, dass dieser Skill nicht anspringt); **alles Übrige steht
ausschließlich hier.** **Reicht die Kurzregel nicht, oder willst du eine davon ändern oder
umgehen: lies vorher die Hergang-Datei.** Dort steht, welcher Bug die Regel erzwungen hat — ohne
das baut man dieselbe Falle in neuer Form nach.

## Hergang und Belege

- `reference/umgebung-und-tests.md` — Gradle-Eigenheiten, Emulator-Verfahren, Smoke-Tests, Logging

---

## Kurzregeln

- **Gradle UND der Emulator sind erreichbar.** `--offline` nutzen (Cache ist warm), außer bei
  `assembleRelease`/`connectedDebugAndroidTest`. Selbst bauen, installieren, messen, A/B-testen statt
  nur durch Inspektion zu verifizieren. `emulator`-Binary:
  `C:\Users\Christoph\AppData\Local\Android\Sdk\emulator\emulator.exe`.
- **Die Arbeitskopie lügt bei Zeilenenden.** Windows checkt CRLF aus, in Git liegt LF, und der
  Linux-CI-Runner sieht LF. Ein Werkzeug, das Dateiinhalt byteweise vergleicht oder erzeugt, kann
  deshalb lokal grün und in der CI rot sein — genau so am 17.08.2026 passiert: der
  Changelog-Generator hatte `ZEILENENDE = "\r\n"` fest verdrahtet, die CI war drei Commits lang
  rot, und lokal lief `--pruefen` sauber durch. **Für alles Format-Empfindliche gegen
  `git show HEAD:<datei>` testen, nicht gegen die Arbeitskopie** — das ist die Form, die der
  Runner bekommt. Und: plattformabhängige Werte gehören nicht in eine Konstante, sondern werden
  aus dem vorgefundenen Inhalt abgeleitet.
- **„Warnungen plötzlich weg" ist kein Fortschritt** — der Konfigurations-Cache
  (`org.gradle.configuration-cache=true`) verschluckt sie. Nach Änderungen an
  `build.gradle.kts`/`gradle.properties` sind sie wieder da.
- **Built-in Kotlin ist migriert** (v1.24.x): `kotlin.android`-Plugin raus, `builtInKotlin=true`,
  `newDsl=true`; ein enger Bypass bleibt (`android.disallowKotlinSourceSets=false`, wegen KSP).
  Wer die Flags anfasst, misst nach, statt dieser Zeile zu glauben.
- **Debug-Build schreibt VERBOSE ins Datei-Log; Release-Logs enthalten nur WARN+** → für Diagnose
  immer einen Debug-Build verlangen. Ausnahme: die Vollbild-Sichtbarkeits-Diagnostik loggt WARN.
- **Die CI baut auch den Release-Pfad** (`lintVitalRelease` + `assembleRelease`) — dort sitzt mit R8
  das Risiko. Ohne Keystore-Secret entsteht eine unsignierte APK (Absicht, nicht auslieferbar).
- **Grüne Unit-Tests sind kein Startbeweis.** Dafür gibt es `ColdStartSmokeTest` (drei Fälle, echter
  Hilt-Graph) und `AlarmFullScreenSmokeTest` (startet über den SERVICE-Zustand, nicht als nackte
  Activity — sonst misst er nur, wie schnell sich die Activity beendet; spielt echten Weckton).
  Ersetzt trotzdem keinen Gerätetest.
- **Agenten committen nicht selbst in einen gemeinsamen Baum** — entweder committet der Orchestrator
  einmal am Ende, oder jeder Agent bekommt einen eigenen `git worktree`.
- **Der Direct-Boot-Test ist ein Befehl, kein Ritual**: `python tools/geraet/pruefe_direct_boot.py`.
  Er prüft Vorbedingungen, rebootet, wartet auf `RUNNING_LOCKED`, zählt die wieder armierten
  Wecker und wertet das Boot-Log aus. **Er verweigert jedes Ziel, das nicht `emulator-*` heißt** —
  er rebootet, und auf dem Fairphone wäre das der echte Wecker des Nutzers; einen
  Umgehungsschalter gibt es bewusst nicht. Am 17.08.2026 hat er beim ERSTEN Lauf einen echten
  Befund geliefert (CE-Zugriff in `BackgroundServiceManager` vor der Entsperrung, ERROR mit
  Stacktrace im Release-Log). Er zählt NUR den Abschnitt „N pending alarms“ von `dumpsys alarm` —
  bis 01.10.2026 zählte er auch „Removal history“ mit und meldete abgebrochene Wecker als
  „fehlend“. **Was er NICHT sieht:** ob der Prozess nach dem Entsperren seine CE-Stores richtig
  liest — dafür nach dem Entsperren das Log prüfen (Skill `cfalarm-persistenz-und-auth`).
- **Ein Emulator OHNE Bildschirmsperre kann Direct Boot NICHT prüfen** — ohne Credential gilt der
  Nutzer beim `LOCKED_BOOT_COMPLETED` schon als entsperrt, die Exception bleibt aus und der Test
  belegt nichts. Deshalb bricht das Skript ohne gesetzte Sperre ab. Testdaten VORHER schreiben
  (`run-as` kommt nur entsperrt an das CE-Verzeichnis).
- **Nicht jede Meldung im gesperrten Boot-Log ist ein Defekt.** `WorkManager is not initialized`
  (WARN) ist die vorgesehene Degradation — `HueSmartScheduler` löst ihn erst beim Gebrauch auf und
  überspringt sich. CE-Datei-/DataStore-Zugriffe auf WARN sind vor der Entsperrung erwartbar.
  **Tödlich ist genau eines: `Unable to create application`** — dann stirbt der Prozess, und der
  Restore läuft nie. Das Skript trennt beides; wer die Hinweise zu Fehlschlägen macht, baut einen
  Wächter, der bei jedem Lauf schreit und deshalb ignoriert wird.
- **`Logger.business()` loggt auf INFO** → PII (E-Mail, Kalendertitel) landet in Debug-Builds im
  Datei-Log. Bewusst; Release-Logs enthalten nur WARN+.
- **`res/mipmap-anydpi-v26` bleibt**, obwohl Lint den Qualifier bei `minSdk 26` als überflüssig
  meldet: der Umzug tauscht einen kosmetischen Hinweis gegen zwei `IconXmlAndPng`-Warnungen
  (gemessen, nicht vermutet). Der verbleibende Hinweis ist Absicht.
- Debug-SHA-1 ist in der Google Cloud Console eingetragen. Getestet wird auf einem echten Gerät
  **und** einem Emulator; Logcat-Auszüge kommen vom Nutzer.
- **R8 benennt seit 1.46.0 um (#54).** Stacktraces zeigen `a.b.c(SourceFile:412)`. Rückübersetzen mit
  der mapping.txt DESSELBEN Builds (eingebettet im AAB, CI-Artefakt 90 Tage; zuordnen über „Version:“
  in `last_crash.txt`): `java -cp <builder-9.5.3.jar> com.android.tools.r8.retrace.Retrace mapping.txt
  last_crash.txt` (JAR unter `~/.gradle/caches/modules-2/files-2.1/com.android.tools.build/builder/`).
- **Nach Bibliotheks- oder AGP-Updates auch `bundleRelease` bauen, nicht nur `assembleRelease`.** Compose 1.13
  (Kotlin 2.4) bringt Modulnamen mit Doppelpunkt; AGP 9.4.0 scheiterte daran NUR in `buildReleasePreBundle`
  („Entry name contains invalid characters“, #283, 30.12.2026). Ein `packaging`-Exclude auf `*.kotlin_module`
  hilft nicht (R8 erzeugt die Dateien neu, gemessen); behoben mit AGP 9.5.3. Nach einem AGP-Wechsel im
  laufenden Daemon kann „OutOfMemoryError: Metaspace“ kommen: einmal mit frischem Daemon wiederholen.
- **Kennzahlen lokal:** `python tools/release/r8_kennzahlen.py app/build/outputs/bundle/release/app-release.aab`
  (Play-Sicht: Obfuskation/Optimierung/Shrinking je ≥ 25 % ab 10 MB DEX). 1.46.0: 77,8/77,3/77,8 %, 9,2 MB.
- **Release-Rauchtest: Bildschirm AUSLESEN, nicht nur „Prozess lebt“ prüfen.** Ein Tap-Rundgang über die
  Schublade lief am 02.10.2026 „grün“, während die ganze Zeit ein Onboarding-Gate davor lag. In Git Bash
  dabei `MSYS_NO_PATHCONV=1` setzen, sonst wird `/sdcard/...` zu einem Windows-Pfad.
- **„Activity class … does not exist“ / „No activities found“ nach einem Emulator-Boot** heißt fast
  immer: Nutzer noch `RUNNING_LOCKED` (PIN 1234). Erst entsperren, dann installieren und starten.
- **Mutationsproben laufen als Skript, unter Windows mit `gradlew.bat` über den VOLLEN Pfad**
  (`os.path.abspath`), das alte Ergebnis-XML vorher gelöscht — `./gradlew` über `cmd.exe`/
  `shell=True` scheitert still, und das alte XML liest sich wie „alles grün“. Läuft parallel ein
  Prüfer im Baum, mutiert man in einem zweiten Worktree. Ein „X ruft genau Y“-Test prüft gegen
  LITERALE, nie `x() == y()` — sonst ändern sich beide Seiten mit. Hergang: `reference/umgebung-und-tests.md`.
- **`internal` verziert den JVM-Namen** (`performAlarmRecovery$app`): eine per Reflection geholte
  private Funktion „für Tests“ auf `internal` zu stellen, macht den Reflection-Test rot (#182).
- **Ein `adb install -r` startet über `MY_PACKAGE_REPLACED` die Wartung, und die führt Migrationen
  schon VOR dem ersten Öffnen aus** (#216). Wer einen Migrationsfehler am Emulator erzwingen will,
  ändert den Store erst NACH dem Install (App per `am force-stop` anhalten, dann umschreiben).
- **Gerätetest OHNE Verlust der App-Anmeldung** (#275): `assembleDebug assembleDebugAndroidTest`, beide per
  `adb install -r`, dann `adb shell am instrument -w -e class <Klasse> <Paket>.test/androidx.test.runner.AndroidJUnitRunner`.
- **Code, der einen `PendingIntent` baut, ist im JVM-Test nur mit `mockConstruction(Intent)` PLUS
  `mockStatic(PendingIntent)` prüfbar** (Vorlage `mitDimmTick` in `DimScheduleUseCaseTest.kt`, #217):
  `Intent.setAction()` liefert im Android-Stub `null`, und Kotlin wirft „setAction(...) must not be null“.
