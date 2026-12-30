# Geraetewechsel und Konfigurations-Datei — Hergang

> Hergang zu den Kurzregeln in `CLAUDE.md` und in der `SKILL.md` daneben: welcher Bug die
> Regel erzwungen hat, welche Messung sie belegt, welche Alternative verworfen wurde.
> Jede Zeile hier hat einmal echten Schaden verhindert — im Zweifel gilt sie, nicht die Intuition.

## Inhalt

- `DeviceLocalFlagsGuard`: warum ein Waechter und keine Backup-Regel
- Eine mitgesicherte Master-Pause wird ueber `resume()` aufgehoben, nicht durch Loeschen
- Der Konfigurations-Export entscheidet durch AUSSCHLUSS, in BEIDE Richtungen
- Der Toggle reist mit, das Gedaechtnis bleibt: „schon gemeldet"-Merker gehoeren nie in den Export
- Der Export ist nur EINER der beiden Wege - Auto-Backup und Geraetetransfer sieht der Filter nie
- Am Geraet nachgestellt: wie man einen bestimmten Store-Zustand am Emulator herstellt
- Der Import lehnt eine LEERE Definitionsliste ab
- Der erwartete TYP kommt vom SCHLUESSEL, nicht aus der Datei
- Der Schluessel-Filter sagt nichts ueber den WERT (Bereichspruefung, plus Klemme im Lesepfad)
- Unlesbare Regelwerke werden beim Import BENANNT abgelehnt
- `ShiftConfig.withCodeAssignedTo()` macht DREI Dinge zusammen
- Merker der Rufdienst-Erinnerung (1.61.0)

---

- **`DeviceLocalFlagsGuard` (erster Schritt in `initializeApp()`, best-effort) setzt beim erkannten
  Gerätewechsel gerätelokale Flags zurück.** Der `settings`-Store liegt richtigerweise im
  Android-Backup, enthält aber auch vier „schon abgelehnt"-Markierungen
  (`battery_prompt_dismissed`, `unused_app_restrictions_dismissed`,
  `timeoffice_health_prompt_dismissed`, `oem_hint_shown_<OEM>`). Nach einem Restore fragte die App auf dem neuen
  Gerät nie wieder nach Akku-Ausnahme und „Pause bei Nichtnutzung" — genau die zwei Einstellungen,
  die in diesem Projekt nachweislich Wecker verschluckt haben. **Ein selektiver Ausschluss einzelner
  Schlüssel ist unmöglich: ein Preferences-Store ist EINE Datei** — deshalb ein Wächter über
  `Build.FINGERPRINT` statt einer Backup-Regel. Zurücksetzen ist harmlos, die Hinweise erscheinen nur,
  wenn die Einstellung real fehlt; ein unerwartet klingelnder Wecker ist deutlich harmloser als ein
  unerwartet stummer. **Bewusste Grenze:** fehlt der Marker (Erstinstallation oder Bestandsinstall
  von vor dieser Version), wird NICHT zurückgesetzt — sonst verliert ein laufender Install seine
  Abweisungen. Die beiden Backup-Regel-Dateien müssen inhaltlich identisch bleiben, sonst sichert
  dasselbe Gerät je nach Android-Version Unterschiedliches. **Seit v1.40.5 hält der Wächter eine
  ZWEITE Gruppe:** `calendar_unavailable_notified` und `calendar_unavailable_last_failed` — der
  Bullet weiter unten erklärt, warum ein Filter dafür nicht reicht.
- **Eine mitgesicherte Master-Pause wird über `MasterPauseUseCase.resume()` aufgehoben, NICHT indem
  `DeviceLocalFlagsGuard` den Schlüssel löscht** — deshalb steht `master_pause_enabled` bewusst
  NICHT in `DEVICE_LOCAL_KEY_PATTERNS`, und `resetIfDeviceChanged()` gibt stattdessen `Boolean`
  zurück, damit `initializeApp()` `resume()` rufen kann. Eine Pause ist mehr als das
  DataStore-Flag: `pause()` schreibt zusätzlich den Device-Protected-Spiegel (den der
  `BootReceiver` VOR der ersten Entsperrung liest), löscht die Alarme und reißt 6h-Wartung,
  Dimmer-Tick, DND-Tick, Hue-Planung und Pre-Alarm-Refresh ab. Wer nur den Schlüssel entfernt,
  hinterlässt eine App, die „nicht pausiert" ANZEIGT, deren Boot-Wiederherstellung aber dauerhaft
  gesperrt bleibt und deren Hintergrundketten nie wieder anlaufen — die gefährlichere Variante des
  Bugs, den der Wächter beheben soll. (Der erste Wurf machte genau das; `master_pause_until`
  existiert im Code überhaupt nicht — ein erfundener Schlüssel, der in zwei Produktivdateien, zwei
  Tests und dieser Datei stand. `MasterPausePrefs` kennt nur `master_pause_enabled`.)
- **Der Konfigurations-Export (Settings-Tab → „Konfiguration" → „Exportieren"/„Importieren")
  entscheidet durch AUSSCHLUSS, nicht durch Aufzählen.** Die Stores werden generisch exportiert,
  `ConfigBackupFilter` nimmt heraus, was nicht mit darf — damit ist eine neue Einstellung automatisch
  dabei statt beim nächsten Feature stillschweigend zu fehlen. Drei Ausschlussgründe:
  **Laufzeitzustand** (`active_alarms`, Skip-Marker, Dimmer-Render- und -Korrekturzustand,
  Wartungs-Zeitstempel und vor allem `master_pause_enabled` — ein importierter Pausenzustand lässt
  den Wecker STUMM, und niemand sucht die Ursache in einer Importdatei), **Gerätebezug/Zugangsdaten**
  (Hue-Bridge-Username und -IP, die von diesem Gerät registrierte Zen-Regel-ID, Tokens, Anmeldung,
  die kontogebundene Kalenderauswahl, der Marker des `DeviceLocalFlagsGuard`, `shift_config` — das
  geht bewusst über das typisierte Repository) und **gerätelokale Onboarding-Markierungen** (dieselbe
  Liste wie der Wächter, eine Quelle statt zweier Kataloge). **Der Filter gilt in BEIDE Richtungen:**
  beim Import wird jeder Schlüssel erneut geprüft, eine handbearbeitete oder ältere Datei kann nichts
  einschleusen; abgelehnte Schlüssel werden dem Nutzer BENANNT. `exclusionReason()` ist der EINE Ort
  der Entscheidung, `isExportable()` leitet sich davon ab. **Die Ausschlussliste ist aus einer
  Inventur ALLER `*PreferencesKey("…")` im Baum abgeleitet, nicht aus den Schlüsseln einiger Pakete:**
  der erste Wurf war lückenhaft, der erste echte Export enthielt genau drei Schlüssel und ALLE DREI
  gehörten nicht hinein — darunter `active_alarms`. Wer eine neue Laufzeitgröße einführt, trägt sie
  hier ein; ein Test hält jede Kategorie fest.
- **Ein „schon gemeldet"-Merker gehört nie in den Export — das ist die wiederkehrende Falle, nicht
  ein Einzelfall.** Zweimal innerhalb einer Version aufgetreten: `wartung_token_stoerung_gemeldet`
  (v1.40.3, beim Anlegen gleich richtig einsortiert) und `calendar_unavailable_notified` (v1.40.4,
  seit v1.26.x exportierbar und niemandem aufgefallen). Beide Male dieselbe Mechanik: die
  Meldelogik rechnet „was ist neu zu melden = was ist beharrlich − was ist schon gemeldet", also
  macht ein importierter Merker aus einer nie ausgesprochenen Warnung eine erledigte. Die Folge ist
  in beiden Fällen genau der Zustand, gegen den die Meldung gebaut wurde: bei der Kalender-Warnung
  versiegen die Wecker, weil die Vollständigkeits-Sperren zwar das Löschen, damit aber auch jedes
  Anlegen verhindern — und niemand erfährt davon. **Dass die Kalenderauswahl selbst nicht
  exportiert wird, entschärft nichts**: bei gleichem Google-Konto (Neuinstallation, zweites Gerät
  desselben Nutzers — der Normalfall für diese Datei) sind es dieselben Kalender-IDs. Der
  Nebenschlüssel `calendar_unavailable_last_failed` wäre für sich harmlos (es würde FRÜHER gewarnt),
  gehört aber zum selben Gedächtnis; ein halb mitgenommenes wäre schwerer zu durchschauen als ein
  ganz oder gar nicht. Der Schalter daneben (`calendar_unavailable_notification_enabled`) ist eine
  echte Einstellung und bleibt exportierbar. **Merkregel für neue Meldelogik: der Toggle reist mit,
  das Gedächtnis bleibt.** Gemessen, nicht hergeleitet: `KalenderWarnungMerkerExportTest` schlug
  gegen den unveränderten Filter fehl, in beiden Richtungen (Export nahm den Merker mit, Import
  schrieb ihn). Warum als Rundtrip über die vier reinen Funktionen und nicht über
  `ConfigBackupUseCase.export()`: dessen Export-/Importmethoden brauchen einen echten DataStore und
  den halben Hilt-Graphen, die Entscheidung fällt aber vollständig in `isExportable`,
  `toStoredValue`, `exclusionReason` und `applyValue` — das sind die echten Bausteine, keine
  Nachbildung. Ein VOLLSTÄNDIGER Test am Gerät wäre nur mit dem Google-Konto des Nutzers und einem
  künstlich über zwei Wartungsläufe hinweg unerreichbaren Kalender zu haben — für den Restore-Weg
  gibt es aber einen gleichwertigen, siehe den vorletzten Bullet.
- **Der Export ist nur EINER der beiden Wege, und den zweiten sieht der Filter per Konstruktion
  nie** (Issue #84, v1.40.5). `backup_rules.xml` und `data_extraction_rules.xml` sichern
  `<include domain="file" path="datastore"/>`, also den KOMPLETTEN `settings`-Store — mit allen
  drei `calendar_unavailable_*`-Schlüsseln. Googles Auto-Backup und der Gerätetransfer wandern
  damit an `ConfigBackupFilter` vorbei: der Filter ist Code im Export-/Importpfad, das Backup eine
  Dateikopie. **Die Backup-Regeln stellten genau diese Frage selbst und beantworteten sie falsch:**
  sie ordneten die Laufzeit-Spiegel im selben Store als harmlos ein („werden beim nächsten
  `syncAlarms()`/`applyCurrentState()` neu abgeleitet") und kannten als Ausnahme nur die
  Master-Pause. **Der „schon gemeldet"-Merker ist die zweite Ausnahme — und die unangenehmere: er
  heilt nicht, er hält sich selbst am Leben.** `entscheideBenachrichtigung()` schreibt ihn als
  `(bereitsGemeldet + neuZuMelden) intersect jetztGescheitert` fort. Scheitert der mitgewanderte
  Kalender auf dem neuen Gerät NICHT, fällt seine ID beim ersten Lauf per `intersect` heraus —
  selbstheilend. Scheitert er DOCH, also genau im Schadensfall, ist
  `neuZuMelden = beharrlich − bereitsGemeldet` bei JEDEM Lauf leer, es wird nichts gemeldet, und
  derselbe `intersect` hält die ID fest. Dauerhaft und lautlos, solange die Störung anhält.
  `wartung_token_stoerung_gemeldet` hat dasselbe Muster, aber nicht dasselbe Problem: `auth_prefs`
  ist vom Backup ausgenommen, der Nutzer meldet sich neu an, und der erste gültige Token setzt den
  Merker über `zuruecksetzenFallsNoetig()` zurück. **Die Antwort ist `DeviceLocalFlagsGuard`**, der
  Mechanismus, der für genau diesen Fall gebaut wurde; Löschen ist die harmlose Richtung
  (schlimmstenfalls eine zweimal gezeigte Warnung), also die, die `CalendarUnavailablePrefs` für
  sich beansprucht. Die beiden Einträge stehen dort EXAKT und nicht als Präfix
  `calendar_unavailable*`: der dritte Schlüssel derselben Klasse ist die echte Einstellung, und ein
  Präfix setzte eine abgeschaltete Meldung bei jedem Gerätewechsel auf den Default `true` zurück.
  **Dass beide Schlüssel jetzt in `RUNTIME_KEYS` UND beim Wächter stehen, ist keine zu bereinigende
  Dopplung**, sondern zwei verschiedene Wege — wer einen Eintrag streicht, öffnet genau einen davon
  wieder. Weil `RUNTIME_KEYS` in `exclusionReason()` zuerst geprüft wird, behält der Merker beim
  Import die zutreffende Begründung „Laufzeitzustand"; die Reihenfolge dieser Zweige ist damit Teil
  der Aussage an den Nutzer und in `KalenderWarnungMerkerExportTest` festgehalten.
- **Am Gerät nachgestellt, nicht nur hergeleitet** (Emulator, 10.09.2026) — und der Weg lohnt sich
  zu merken, weil er für JEDEN Fall taugt, in dem ein bestimmter Store-Zustand gebraucht wird und
  die Oberfläche ihn nicht herstellen kann. `settings.preferences_pb` per
  `adb exec-out run-as <pkg> cat …` ziehen (`adb shell cat` verfälscht die Bytes: jedes `
` wird
  zu `
`), das Preferences-Protobuf in Python umschreiben — die Struktur ist simpel genug
  dafür: oben `repeated` Feld 1, je Eintrag `string key = 1` und `Value value = 2`, im `Value`
  Feld 1 = bool, 5 = string, 6 = StringSet —, per `adb push` nach `/data/local/tmp` und von dort
  mit `run-as <pkg> cp` an seinen Platz. Eingespielt wurden ein fremder
  `device_local_flags_marker` („Gerät A"), beide Merker auf `{dienstplan@example.com}` und
  `calendar_unavailable_notification_enabled` auf `false`. Nach dem Kaltstart stand im Log
  „GERAETEWECHSEL erkannt - geraetelokale Merker zurueckgesetzt (2:
  calendar_unavailable_last_failed, calendar_unavailable_notified)", und der zurückgelesene Store
  hatte GENAU diese beiden Schlüssel weniger, den Schalter unverändert auf `false` und alle
  übrigen 18 Werte (Dimm-Regeln, `active_alarms`, Schichtspannen) unangetastet.
- **Der Import lehnt eine LEERE Definitionsliste ab.** kotlinx.serialization füllt ein fehlendes
  `definitions`-Feld stillschweigend mit `emptyList()`; aus „Datei unvollständig oder von Hand
  verstümmelt" würde lautlos „keine Schichten" — und das ist der dokumentierte Weg zu NULL ALARMEN
  (Save → Cache-Invalidierung → `observeExternalConfigChanges()` → `syncAlarms()` erkennt nichts →
  kalenderbasierte Alarme weg), während der Import „Erfolg: 0 Schichtdefinitionen" meldet. Dieselbe
  Überlegung wie `structuralRejection` für die beiden JSON-Regelwerke, nur für den wertvollsten Teil.
- **Der erwartete TYP eines importierten Wertes kommt vom SCHLÜSSEL, nicht aus der Datei**
  (`ConfigBackupUseCase.typeMismatch`). Vorher prüfte `applyValue` nur, ob sich der Wert in den
  BEHAUPTETEN Typ parsen lässt — damit entschied eine fremde Datei über den DataStore-Typ. Ein
  falsch typisierter Wert ist schlimmer als ein fehlender: er liegt reboot-fest in der
  `preferences_pb`, und der nächste Lesezugriff scheitert mit einer ClassCastException, BEVOR ein
  `?:`-Default oder `coerceIn` greifen kann (`snooze_minutes` als String → `AlarmPrefs` wirft bei
  jedem Alarm-Feuern, der `AlarmReceiver` verschluckt es, der Wecker bleibt stumm). Erwartung aus
  dem lokalen Bestand, sonst aus einer kleinen Liste bekannter Zahlen-Schlüssel; ein lokal
  unbekannter Schlüssel behält den Typ der Datei (bei einem Schlüssel aus einer neueren Version ist
  das die einzige Information, und er kann keinen bestehenden Leser beschädigen).
- **Der Schlüssel-Filter sagt nichts über den WERT.** Eine Exportdatei ist Text: von Hand
  bearbeitbar, aus einer älteren Version, unterwegs beschädigt. Zwei Zahlen sind deshalb
  zusätzlich bereichsgeprüft (`ConfigBackupFilter.rangeRejection`, bewusst nur diese zwei):
  `snooze_minutes` ≤ 0 legt den Schlummer-Alarm in die VERGANGENHEIT — er feuert sofort wieder und
  der Wecker lässt sich nicht mehr wegdrücken; `dnd_oncall_cutoff_min` außerhalb `0..1439` lässt
  `DndOnCallCutoffResolver`s `LocalTime.ofSecondOfDay()` werfen und tötet den DND-Tick bei jedem
  Lauf. **Beide sind zusätzlich im LESEPFAD geklemmt** (`AlarmPrefs`, `DndPrefs`) — genau wie
  `DimOverlayPrefs` es überall tut: das Android-Backup ist ein zweiter Weg, auf dem so ein Wert
  ankommt, und den sieht der Import nie.
- **Unlesbare Regelwerke werden beim Import BENANNT abgelehnt**
  (`ConfigBackupUseCase.structuralRejection` für `dim_rules`/`hue_schedule_rules`) — obwohl beide
  Leser einen kaputten Wert bereits abfangen. Genau dieser Rückfall auf „leere Liste" ist das
  Problem: der Import meldete Erfolg, und der Nutzer sah eine leere Regelliste ohne Grund. Der
  Import ist der letzte Ort, an dem das noch sagbar ist.
- **`ShiftConfig.withCodeAssignedTo()` (heute „Im Kalender gefunden" → Einordnen, früher
  Kürzel-Vorschlagskarte; Regeln im Skill `cfalarm-kalender-und-schichten`) macht DREI Dinge zusammen, weil
  jedes einzeln wirkungslos wäre:** Muster ergänzen, **Zieldefinition aktivieren** (die
  `ShiftRecognitionEngine` beachtet seit v1.23.0 nur aktivierte Definitionen — eine Zuordnung an
  eine ausgeschaltete Schicht wäre ein garantierter Nichts-passiert-Klick; der Fund zählt seit
  v1.29.2 auch ausgeschaltete Definitionen als Zuordnung, „Gehört zu" bietet sie aber weiter an) und das
  Kürzel **bei allen anderen Definitionen entfernen** (zwei Besitzer hieße: `findDefinitionFor`
  nimmt den ersten Treffer, und die LISTENREIHENFOLGE entscheidet still über die Weckzeit). Reine
  Funktion im Modell, damit alle drei Fallen testbar festgehalten sind.

- **Restore-Schlüssel (#55):** reist bewusst mit (E2E-verschlüsselt im Google-Backup bzw. Transfer).
  Der Merker `restore_key_angelegt` liegt in `auth_prefs` und reist NICHT mit (Export:
  `DEVICE_OR_SECRET_KEYS`) — mitgereist hieße er auf dem neuen Gerät „schon erledigt“, und dort
  entstünde nie ein eigener Schlüssel. Der Abmelde-Vermerk liegt in `noBackupFilesDir`.
- **`kalender_vorausschau_tage` (#51)** ist Nutzerkonfiguration und reist mit; der Import prüft 7..90.
  `last_successful_sync_window_days` ist Laufzeitzustand (`RUNTIME_KEYS`): ein fremdes Fenster neben
  dem eigenen Zeitpunkt behauptete einen Abruf, den es nie gab.
- **Neue Felder am Schichttyp müssen vom Vorgänger lesbar bleiben (#166, Umbau Schichttyp).** SPEC 4
  „Kopieren, nicht verschieben": ein zurückgenommener Stand muss lesen, was der neue schrieb. Darum
  hat jedes neue Feld an `ShiftDefinition`/`ShiftConfig` einen Default und wird gegen eine
  testlokale Kopie der Vorgänger-Klassen geprüft (`AltDecoderKompatibilitaetTest`). Eine Aufzählung
  wird als Text gespeichert (`ShiftDefinition.kategorieGespeichert`), nie als kotlinx-Enum:
  `ShiftConfigRepository.json` hat `ignoreUnknownKeys`, aber kein `coerceInputValues`, ein
  unbekannter Enum-Wert (spätere Version, dann Revert) machte die GANZE Konfiguration `Broken`.
  `formatVersion` der Sicherung bleibt 1 (`ConfigBackup.CURRENT_FORMAT_VERSION`), sonst lehnt die
  Vorversion jede neue Datei ab. **Zweite Falle, seit #174 behoben:** der alte Schicht-Dialog baute
  beim Speichern ein NEUES `ShiftDefinition(...)`, jedes neue Feld fiel dort still auf den Default;
  heute geht das Speichern vom bestehenden Typ aus (`copy`, dann `mitKategorie`, in
  `ui/screens/typ/TypFormular.kt`), und ein künftiges Feld (Etappe 3: Dimm-Fenster, DND) bleibt ohne
  Zutun erhalten — solange niemand wieder einen neuen Konstruktoraufruf baut.
- **Lücke im Inventurtest:** `Pruefrunde6BackupSchluesselInventurTest` findet nur Schlüssel als
  Text-Literal; über `const` deklarierte rutschen durch. Bei neuen Schlüsseln die Entscheidung
  trotzdem treffen.

## Merker der Rufdienst-Erinnerung (1.61.0)

- **`ruf_vortag_erinnerung_gezeigt` ist ein „schon gemeldet“-Merker und steht in `ConfigBackupFilter`
  (Export und Import). Den zweiten Weg (Auto-Backup/Gerätetransfer) schließt bewusst KEIN Eintrag in
  `DeviceLocalFlagsGuard`, wie bei `rufbereitschaft_naechste_abfrage`: der Merker löscht sich selbst,
  sobald kein Fenster mehr fällig ist, und kann höchstens die Erinnerung für die eine Spanne
  unterdrücken, deren Vorabend-Fenster während der Übertragung offen war.** Hergang: #274, Festlegung
  des Betreuers „wie `rufbereitschaft_naechste_abfrage`“; `DeviceLocalFlagsGuard` lag außerhalb des
  Pakets. (#274)
