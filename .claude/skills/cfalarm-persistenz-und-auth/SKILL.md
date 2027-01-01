---
name: cfalarm-persistenz-und-auth
description: "Zusicherungen fuer DataStore-Persistenz, OAuth2-Token-Rotation, Fehlerklassifizierung sowie Geraetewechsel und Konfigurations-Export/Import der CFAlarm-Wecker-App. Kernregel: eine stille Degradierung auf 'leer' oder 'Default' darf nie zur Schreibwahrheit werden, und die Richtung der Degradation ist je Store bewusst gewaehlt. Zu verwenden bei Arbeit an AlarmRepository, ShiftConfigRepository, DimOverlayPrefs, MasterPausePrefs, DataStoreTokenRepository, EncryptedDataStoreFactory, OAuth2TokenManager, AuthUseCase, SafeExecutor, DeviceLocalFlagsGuard oder ConfigBackupFilter — und immer dann, wenn Daten nach einem Lesefehler verschwinden, ein Re-Login erzwungen wird, ein Import fremde Werte einschleust oder ein DataStore nicht mehr beschreibbar ist."
---

# Persistenz, Auth und Konfigurations-Datei

Unten stehen die **Kurzregeln** dieses Bereichs — was gilt, und was bei Bruch passiert.
Die wecker-kritische Teilmenge davon steht zusätzlich in `CLAUDE.md` (dort immer geladen, als
Sicherheitsnetz für den Fall, dass dieser Skill nicht anspringt); **alles Übrige steht
ausschließlich hier.** **Reicht die Kurzregel nicht, oder willst du eine davon ändern oder
umgehen: lies vorher die Hergang-Datei.** Dort steht, welcher Bug die Regel erzwungen hat — ohne
das baut man dieselbe Falle in neuer Form nach.

## Hergang und Belege

- `reference/persistenz.md` — DataStore-Degradation, Direct-Boot-Spiegel, Reihenfolge von catch und map,
  Speicherform und Migration der Typ-Einstellungen (Umbau Etappe 3 und 4)
- `reference/auth-und-token.md` — Token-Rotation, Verlust-Signal, Abmelden
- `reference/fehlerbehandlung.md` — SafeExecutor, CancellationException, Fehlerklassifizierung
- `reference/geraetewechsel-und-export.md` — DeviceLocalFlagsGuard, Export/Import-Filter
- `reference/pflichtregeln-aus-claude-md.md` — die Pflichtregeln aus der CLAUDE.md im vollen Wortlaut, mit Begründung

---

## Kurzregeln

- **Die REIHENFOLGE von `.catch` und `.map` in einem Preferences-Flow ist tragend.** `.catch` gehört
  **hinter** das `.map` und muss zusätzlich den Cache invalidieren — sonst wird „Store nicht lesbar"
  von „noch nie konfiguriert" ununterscheidbar und die Standardkonfiguration gilt als Erfolg.
- **Stille Degradierung darf nie zur Schreibwahrheit werden.** DataStore liest vor jedem Write erneut.
  - **`AlarmRepository`**: unlesbar/undekodierbar → Persistenz für diesen Prozess sperren, Roh-JSON
    unter `active_alarms_broken` sichern. Bereit-Signal (`CompletableDeferred`) + gemeinsamer Mutex
    für alle Ganzlisten-Schreibpfade. `clearInternalAlarms` liest über `getAllAlarms()`.
    `deleteAllAlarms()` räumt bewusst trotzdem (force).
- **`eigene_wecker` (`EigeneWeckerStore`) liest STRIKT** (#286): fehlender Schlüssel = leer, jeder andere
  Zweifel = `EigeneWeckerUnlesbar`, nie eine kürzere Liste; vor der Entsperrung wird der Store nicht
  angefasst. Der Abgleich räumt nach dieser Liste. Hergang: `reference/persistenz.md`, Etappe 6.
- **`isPersistenceBlocked()` bedeutet NUR „der Alarm-Bestand ist in diesem Prozess nicht lesbar“.**
  Ein gescheiterter SCHREIBvorgang hat sein eigenes Signal (`istLetzterSchreibvorgangGescheitert()`),
  und die beiden dürfen nie verodert werden: `clearInternalAlarms()` liest das erste als „unlesbar“
  und überspringt dann die `cancelSystemAlarm()`-Schleife — nach einem Schreibfehler wäre das
  „Räumen ohne Cancellen“. Anzeigen fragt beide, Räumen fragt ausschließlich `isPersistenceBlocked()`.
  Allgemein: **ein bestehendes Signal um eine zweite Bedeutung erweitern heißt, JEDE Leserstelle
  einzeln daraufhin anzusehen** — im Zweifel ein eigenes Signal.
- **`saveAlarm()` darf einen nur im Arbeitsspeicher liegenden Wecker nicht als Erfolg verschweigen.**
  `Result.failure` ist bewusst NICHT die Antwort (siehe Hergang); stattdessen WARN im Release-Log,
  der getrennte Schreibfehler-Merker, und wer Dauerhaftigkeit braucht, fragt NACH dem Speichern nach.
  - **`EncryptedPreferencesSerializer.readFrom()`** wirft weiter, statt `defaultValue` zu liefern —
    und deutet den Fehler **nicht** als `CorruptionException` um. `writeTo()` schreibt einen leeren
    Zustand als 0-Byte-Datei.
  - **`DimRuleRepository`**: `coerceInputValues` gilt für die ANZEIGE, `editRules()` liest **strikt**;
    `upsert`/`delete` als Read-Modify-Write INNERHALB einer `dataStore.edit{}`-Transaktion.
  - **Die Quellen der Tagesleiste** (`ShiftViewModel.tagesleisteQuellen`,
    `tagesleiste/TagesleisteQuellen.kt`, #196) führen jeden Lesefehler als `Quelle.Unbekannt`, nie
    als leere Liste — JE QUELLE EINZELN VOR dem `combine` (`fehlerAlsUnbekannt`, `alsQuelle`); `null`
    heißt nur „noch nicht gelesen". Ein einziger Fang HINTER dem `combine` (wie `schichtFolgen` mit
    `emit(emptyMap())`) ließe bei einem Fehler alle Spuren zugleich ausfallen. `alsQuelle` wirft
    `CancellationException` weiter (`getScheduleRules()` verpackt sie in `Result.failure`).
    **Dimmen und „Nicht stören" liest sie seit #219 über `IShiftUseCase.getCurrentShiftConfig()`**
    (ein `Result`, neu gelesen bei jedem neuen `currentShiftConfig`), nie über den Flow
    `shiftConfig`, der auf Standardwerte degradiert; ein Lesefehler macht BEIDE Spuren unbekannt.
- **Ein CE-DataStore-Read VOR der ersten Entsperrung wirft NICHT — er liefert still leere
  Preferences.** Deshalb fragt `AlarmRepository` VOR dem Read den `UserManager`, akzeptiert bei
  gesperrtem Nutzer KEIN Ergebnis und lädt beim ersten Zugriff nach dem Entsperren nach —
  aufgehängt an `awaitInitialLoad()` **und** `onStart` am `activeAlarms`-Flow.
- **Und DataStore HÄLT dieses Leer im Speicher — für den GANZEN Store, für den ganzen Prozess.**
  Es reicht EIN fremder Leser im gesperrten Prozess, und nach dem Entsperren liest JEDER Nutzer
  desselben Stores „leer“: am 01.10.2026 gemessen (Emulator mit PIN, Stacktrace per
  vorübergehendem Wrapper am `@MainDataStore`): `HueBridgeConnectionManager.initialize()` fragte
  in seiner Gesundheitsschleife `MasterPausePrefs.pausedNow()`; danach meldete `AlarmRepository`
  „kein Bestand gespeichert“ (manuelle Wecker verloren), „letzte Kalender-Abfrage: nie“, und
  `hue_settings` las sich ebenso leer. **Steckte schon in 1.45.0.** Seit 1.45.1 initialisiert der
  Hue-Manager erst nach dem Entsperren (`CFAlarmApplication.runDeviceLocalStartupChecks()`).
  **Wer im Prozessstart einen CE-Store liest, fragt VORHER `NutzerEntsperrung.istEntsperrt()`** —
  und prüft es mit `pruefe_direct_boot.py`, danach entsperren und im Log „Nachgeladen N alarms“
  suchen, nicht „kein Bestand gespeichert“.
- **Der Direct-Boot-Spiegel wird bei JEDEM erfolgreichen Load abgeglichen** (`saveAll` ist idempotent).
- **Die Reads der Onboarding-/Gate-Kette gehen über `readOrEmpty()`** und degradieren auf „NICHT
  abgelehnt" — im Zweifel wird der Hinweis GEZEIGT.
- **Bei der Master-Pause ist die RICHTUNG der Degradation die Entscheidung**: auf `false` = NICHT
  pausiert. Ein fälschlich klingelnder Wecker ist abstellbar, ein stummer fällt beim Verschlafen auf.
  Der Fehler wird geloggt.
- **`DimOverlayPrefs` schützt alle Lese-Flows über EINEN gemeinsamen `safeData`-Quell-Flow**;
  Degradation heißt `overlayOn = false` — **im Zweifel NICHT verdunkeln**.
- **`TinkEncryptionException` wird als `CorruptionException` übersetzt** (nur die fängt DataStores
  Selbstheilung) — eine Neuanmeldung ist besser als ein dauerhaft schreib-toter Token-Store.

## Geraetewechsel und Konfigurations-Datei — Kurzregeln

- **`DeviceLocalFlagsGuard` setzt beim erkannten Gerätewechsel gerätelokale Merker zurück**
  (`Build.FINGERPRINT`). Ein selektiver Backup-Ausschluss ist unmöglich — ein Preferences-Store ist
  EINE Datei. Fehlt der Marker, wird NICHT zurückgesetzt. Die beiden Backup-Regel-Dateien müssen
  inhaltlich identisch bleiben. **Er hält zwei Gruppen:** die vier Onboarding-Abweisungen und das
  „schon gemeldet"-Gedächtnis der Kalender-Warnung. Die Kalender-Einträge stehen EXAKT und nicht
  als Präfix — `calendar_unavailable_notification_enabled` ist die echte Einstellung und reist mit.
- **Eine mitgesicherte Master-Pause wird über `resume()` aufgehoben, NICHT durch Löschen des
  Schlüssels** — `master_pause_enabled` steht deshalb bewusst NICHT in `DEVICE_LOCAL_KEY_PATTERNS`.
- **Der Konfigurations-Export entscheidet durch AUSSCHLUSS, nicht durch Aufzählen**
  (`ConfigBackupFilter`, `exclusionReason()` ist der EINE Ort). Drei Ausschlussgründe:
  Laufzeitzustand, Gerätebezug/Zugangsdaten, gerätelokale Onboarding-Markierungen. **Der Filter gilt
  in BEIDE Richtungen**, abgelehnte Schlüssel werden BENANNT. Die Liste stammt aus einer Inventur
  ALLER `*PreferencesKey("…")` im Baum.
- **Der Toggle reist mit, das Gedächtnis bleibt — und der Export ist nur EINER der beiden Wege.**
  Ein „schon gemeldet"-Merker gehört NIE in den Export: Meldelogik rechnet
  `neu zu melden = beharrlich − bereits gemeldet`, ein importierter Merker macht daraus eine
  erledigte Warnung, die nie ausgesprochen wurde. Zweimal aufgetreten
  (`wartung_token_stoerung_gemeldet`, `calendar_unavailable_notified`); die Ein/Aus-Einstellung
  daneben ist davon nicht betroffen. **Der zweite Weg ist Googles Auto-Backup/Gerätetransfer**, der
  den ganzen `settings`-Store als Datei mitnimmt und den Filter per Konstruktion nie sieht — dagegen
  hilft nur `DeviceLocalFlagsGuard`. Wer eine neue Meldelogik baut, beantwortet BEIDE Wege.
- **Der Import lehnt eine LEERE Definitionsliste ab** (kotlinx.serialization füllt still `emptyList()`).
- **Der erwartete TYP kommt vom SCHLÜSSEL, nicht aus der Datei** — ein falsch typisierter Wert liegt
  reboot-fest und wirft bei jedem Lesen, bevor ein Default greifen kann.
- **Der Schlüssel-Filter sagt nichts über den WERT**: `snooze_minutes` und `dnd_oncall_cutoff_min`
  sind zusätzlich bereichsgeprüft — **und zusätzlich im LESEPFAD geklemmt** (Android-Backup ist ein
  zweiter Weg, den der Import nie sieht).
- **Unlesbare Regelwerke werden beim Import BENANNT abgelehnt**, statt still auf „leere Liste" zu fallen.
- **Ein neues Feld an `ShiftDefinition`/`ShiftConfig` hat einen Default und wird gegen eine
  testlokale Kopie der Vorgänger-Klassen geprüft (`AltDecoderKompatibilitaetTest`); eine Aufzählung
  wird als TEXT gespeichert, nie als kotlinx-Enum** (#166). `ShiftConfigRepository.json` hat kein
  `coerceInputValues`: ein unbekannter Enum-Wert (spätere Version, dann Revert) machte die GANZE
  Konfiguration `Broken`. `formatVersion` der Sicherung bleibt 1, sonst lehnt die Vorversion jede
  neue Datei ab. Gespeichert wird ein Typ vom bestehenden aus (`copy`), nie über einen neuen
  `ShiftDefinition(...)`-Aufruf — der ließe jedes künftige Feld still auf den Default fallen.
- **Die Dimm-Fenster am Typ liegen ROH und werden beim Lesen gedeutet** (#213,
  `TypDimmen.fensterGespeichert: List<JsonElement>`): Leser nehmen `fenster`, Schreiber
  `mitFenster(...)`, nie `copy(fensterGespeichert = ...)`. `DimWindow` trägt kotlinx-Enums; ein
  unbekannter Anker machte sonst die ganze Konfiguration `Broken` — so bleibt das undeutbare Fenster
  wortgleich gespeichert und dimmt nur nicht.
- **`ShiftConfig.modellStufe` ist der Migrations-Marker, und er liegt bewusst IM JSON** (ein Revert
  verliert ihn mit den neuen Feldern, die Migration läuft dann erneut). Wer eine `ShiftConfig` neu
  baut statt per `copy()`, übernimmt ihn — „Auf Standardwerte zurücksetzen" geht über
  `ShiftConfig.aufStandardZurueckgesetzt()`.
- **Eine Migration liest den Altbestand über STRIKTE Lese-Stellen** (`regelnOderFehler()`,
  `dimmenAnOderFehler()`, `altbestandOderFehler()`), nie über die Anzeige-Flows (`rules`,
  `safeData`), die auf leer bzw. aus degradieren — sonst wird ein unlesbarer Bestand als „keine
  Regeln" an jeden Typ geschrieben und der Marker gesetzt.
- **Eine Migration in Felder, die die Oberfläche schon VOR ihr beschreiben kann, übersetzt nur, was
  noch dem Standard entspricht — je Einstellungs-OBJEKT, nicht je Feld** (#234: `TypDimmen`,
  `TypNichtStoeren` samt Ruf-Cutoff, an der festen Zeile ihr Dimmen und „Solange gedimmt wird"). Bei
  leerem Altbestand (`Altbestand.istLeer`) setzt sie nur die Stufe.
- **Ein Entwurf trägt von einem strukturierten Teil nur, was die Seite zeigt, und `null` heißt
  „unberührt, es gilt das Gespeicherte"** (#221/#224: `DimmenEntwurf(an, fenster, farbwaerme)`):
  angewendet wird auf den GERADE gespeicherten Typ, Fenster werden nur neu kodiert, wenn sie sich
  unterscheiden, die Farbwärme nur geschrieben, wenn das Blatt sie geändert hat. Ein unlesbarer
  Teil im Bundle verwirft den ganzen Entwurf.

## Auth — Kurzregeln

- **Kein `getOrElse { emptyList() }` auf Auth-behafteten Ergebnissen.**
- **GMS-Token-Cache liegt außerhalb des App-Speichers** — nur `clearToken()` der Play-Dienste räumt
  ihn ab (seit Oktober 2026 über den AuthorizationClient; EIN Cache für beide Wege).
- **Token kommen über den AuthorizationClient, und `hasResolution` ist OFFLINE kein Anmeldefall.**
  GMS meldet ein Funkloch nach geleertem Cache als ERFOLG mit `hasResolution = true` — dieselbe Form
  wie eine entzogene Zustimmung. Die Einstufung (`AutorisierungsEinstufung`, reine Funktion) sagt:
  ohne validiertes Netz ist nichts endgültig; Statuscodes 7/8/14/15/16/17/19/20–22, Timeout und
  IOException sind vorübergehend. Im Hintergrund kostet eine Resolution das Token erst, wenn das Netz
  VOR und NACH dem Aufruf validiert war UND ein zweiter Abruf 5 s später sie bestätigt. Vorübergehend wird als `IOException` in die Kette gesetzt — daran hängen
  `WartungTokenFehler`, `AuthUseCase` und `CalendarUseCase`. Offline startet `authorize()` keinen
  Zustimmungsdialog. Scheitert das Leeren des Caches vor dem Refresh, wird NICHT abgerufen.
- **`auth_prefs` braucht `corruptionHandler` UND `.catch{}`**; Degradation auf „nicht angemeldet".
- **`onResult` gehört `OAuth2TokenManager.authorize()`** — es feuert auf jedem Weg genau einmal.
- **`observeTokenLoss()` nimmt nur das NEGATIVE Signal**; `drop(1)` ist Pflicht.
- **`signOutInProgress` nicht wegoptimieren** — `isSignedIn` allein reicht nicht.
- **Abmelden heißt: nichts bleibt zurück** (Auth-Daten UND Token inkl. GMS-Cache) — und
  „nichts“ schließt die gestellten Wecker ein: `AuthViewModel.signOut()` räumt sie in BEIDEN
  Zweigen weg (`stopScheduledWorkForSignOut()`).
- **Reihenfolge: erst abmelden, dann aufräumen** — umgekehrt entsteht „angemeldet, aber alle Wecker
  weg“, und der Rückbau dagegen ist dreimal gescheitert. Nicht wieder umdrehen.
- **Der ganze Block ab dem Verwerfen des Tokens liegt in EINEM `withContext(NonCancellable)`** —
  das Leeren des GMS-Caches blockiert (gedeckelt auf 20 s, `PlayDiensteKalenderAutorisierung`).
- **Ein Failure aus `signOut()` heißt „Token weg, Auth-Daten noch da“**, nicht „nichts passiert“ —
  der Aufrufer behandelt den Fehlerzweig wie den Erfolgszweig.
- **Prozesstod im Abmelde-Fenster ist eine BEWUSST offene Lücke** (dauerhafter Merker nach Messung
  verworfen) — nicht als neuen Bug melden.
- **Eine frische Neu-Autorisierung ist KEIN Kettenbruch** (`isLegitimateSuccessorOf`: identisch,
  direkt rotiert, oder per `authorize()` geholt). Der Diebstahls-Zweig bleibt für ältere Tokens.
- **`refresh()` prüft den NEUEN Token gegen die ID des ALTEN**
  (`storedToken.validateRotation(currentToken.rotationId)`) — die vertauschte Variante schlägt bei
  jeder legitimen gleichzeitigen Rotation fehl und erzwingt einen Re-Login.
- **`DataStoreTokenRepository.observe()` nutzt `retryWhen`, und der Fehlerfall emittiert NICHTS** —
  kein Signal statt falschem Signal.
- **Der Restore-Schlüssel (#55) gehört zu „Abmelden heißt: nichts bleibt zurück“.** Er ist KEIN
  Anmeldenachweis, nur der Hinweis „dieses Konto“ (E-Mail in `user.id`); Kalenderzugriff gibt weiter
  allein `authorize()`. Abmelden setzt ZUERST einen gerätelokalen Vermerk (`noBackupFilesDir`, unlesbar
  = gesetzt) und löscht dann den Schlüssel; solange der Vermerk steht, wird nicht gelesen, und das
  Löschen wird beim Start nachgeholt. Lesen nur abgemeldet, 5 s gedeckelt, jeder Fehler = normaler
  Login. Merker `restore_key_angelegt` in `auth_prefs` (reist nicht mit). Hergang `reference/auth-und-token.md`.

## Fehlerbehandlung — Kurzregeln

- **`SafeExecutor.safeExecute()` wirft `CancellationException` WEITER**, statt sie in einen `AppError`
  zu verpacken — sonst laufen nachgelagerte `catch (e: CancellationException)`-Zweige ins Leere.
- **„Kein Token vorhanden" landet als `UnknownError` im Log — und das umzubiegen wäre ein Fehler.**
  Eine Abbildung auf `AuthenticationError` würde `invalidateTokenIfRejectedByGoogle()` (nur für 401
  gedacht) ohne Anlass den GMS-Cache leeren lassen. Das Verhalten selbst ist korrekt.

- **Wer einen TEIL der Schicht-Konfiguration ändert, nimmt `updateShiftConfig(transform)`** (#250): eine
  Transaktion, strikt dekodiert, gesperrt oder unlesbar = Fehlschlag ohne Schreiben. Lesen, Kopieren,
  Speichern überschreibt einen gleichzeitigen Schreiber (noch so: `ShiftUseCase`, `TypModellMigration`,
  #259). Schreiber VERWERFEN den Lese-Cache, sie setzen ihn nie; `edit` veröffentlicht, bevor es
  zurückkehrt (#264).
- **`TypModellMigration` hat zwei unabhängige Schritte** (Dimmen/DND `modellStufe`, Licht `lichtStufe`).
  Eine Übersetzung bekommt ihren Altbestand STRIKT gelesen: eine zu „leer" degradierte Störung setzte
  die Stufe endgültig. Beim Import gilt die Reihenfolge Werte → Migration → Ziel-Abgleich → Hue-Planung.

## Tageslicht-Ort (#140) — Kurzregeln

- **Gelesen wird der Ort NUR ueber `TageslichtQuelle.stand()`** (`TageslichtRepository`), und das
  fragt VOR jedem Lesen `NutzerEntsperrung.istEntsperrt()`; gesperrt = `TageslichtStand.ohneOrt()`.
  Land und PLZ liegen im `@MainDataStore` — ein fremder Leser im gesperrten Prozess vergiftete den
  ganzen Store (siehe oben).
- **Die Koordinaten liegen in einer EIGENEN SharedPreferences-Datei `tageslicht_standort.xml`**,
  nur auf 0,1° gerundet (Typ `Int`, Zehntelgrad), aus allen Backup-Bloecken ausgeschlossen und
  nicht im Export. Grund: einzelne DataStore-Schluessel lassen sich nicht vom Android-Backup
  ausnehmen. Land + PLZ reisen dagegen mit (Export und Backup).
- **Die PLZ-Tabellen erzeugt `tools/tageslicht/baue_plz_tabelle.py` aus GeoNames (CC BY 4.0)** —
  Assets nicht von Hand bearbeiten, Zips nicht committen; Lizenz in `licenses/`. Regionsname =
  Ort mit den MEISTEN PLZ der Region, nicht der naechste am Schwerpunkt (der liegt oft in einem Dorf:
  "93" hiess am Fairphone "Altenthann" statt "Regensburg", 1.52.1).
- **Ein Standort, der nicht zur Zeitzone passt, wird NUR gemeldet, nie verworfen** (#144,
  `tageslicht/StandortZeitzone`): Hinweis auf dem Ort-Bildschirm, wenn der mittlere Sonnenmittag
  mehr als 2 h von 12:00 STANDARDzeit abweicht. Gerechnet mit dem Standard-Offset, nicht dem
  aktuellen — sonst bekaeme die spanische Westkueste im Sommer den Hinweis zu Unrecht. Am Emulator
  liess sich kein Fremd-Fix einspeisen (`emu geo fix` und Test-Provider blieben bei Muenchen); belegt
  ist der Hinweis umgekehrt: Standort Muenchen, Zone `cmd alarm set-timezone America/Los_Angeles`.
