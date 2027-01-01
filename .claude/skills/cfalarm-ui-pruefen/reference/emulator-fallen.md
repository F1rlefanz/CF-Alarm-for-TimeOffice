# UI-Prüfung am Emulator — Fallen und Belege aus den Etappen 1 bis 3

> Hergang zu den Regeln der `SKILL.md` daneben. Gesammelt aus den Abnahmen der Pakete #170–#197
> (Oktober/November 2026). Jede Falle hat mindestens eine Abnahme Zeit oder ein Scheinergebnis gekostet.

## Inhalt

- `pruefe_texte.py` richtig füttern
- Tippen und Wischen
- Windows-Python aus Git Bash
- Zustände ohne neue Typen prüfen
- Nachweise, die nicht im Dump stehen
- Der Bewerter
- Die Abnahme als Skript
- Etappe 3: Dimm-Karten, „Nicht stören", Dimm-Dienst
- Aus Umbau Etappe 4 und 5

## `pruefe_texte.py` richtig füttern

- **Es scrollt bei JEDEM Lauf nur NACH UNTEN und liest ab der aktuellen Position.** Vor jedem Lauf —
  auch dem zweiten — mit drei Wischern nach oben an den Anfang; sonst „fehlt" alles, was oberhalb
  liegt (#170: bei 320 dp „NICHT BESTANDEN", ab Anfang BESTANDEN; #190: der Banner).
- **Ein Seitentitel gehört nicht in die geordnete Erwartung:** die Kopfzeile („Neuer Typ") steht im
  Dump je nach Scrollstand VOR oder NACH dem unteren Knopf. Titel einzeln belegen (#190).
- **Zwei erwartete Texte im SELBEN Knoten** (z. B. „Dieser Eintrag wird übergangen." und „Ohne
  Kalendereintrag" im Ignorieren-Kasten) meldet es als „Reihenfolge"-Befund, weil es jeden Text in
  einem eigenen, späteren Knoten sucht — nur den ersten als erwartet eintragen, den zweiten per Dump
  belegen (#189).
- **Mit `-I` aufgerufen schreibt es seine Befundmeldung in cp1252** (Gedankenstrich = Byte 0x96): ein
  Aufrufer mit `text=True` und UTF-8 stirbt im Reader-Thread mit `UnicodeDecodeError` und bekommt
  `None` — das sieht wie ein Befund aus („EXIT 1"), ist aber nur Kodierung. Mit
  `encoding='cp1252', errors='replace'` lesen (#197).
- **Wer selbst auswertet, nimmt einen XML-Parser.** uiautomator quotet einen Text, der `"` enthält, mit
  einfachen Anführungszeichen (`text='… ("FD" …)'`); eine Regex `text="([^"]*)"` überspringt diese
  Knoten still — Warnung und Muster-Hinweis „fehlten", obwohl sie auf dem Bildschirm standen
  (#188). Emoji stehen im Dump als `&#128295;` (#156). `pruefe_texte.py` liest mit `ElementTree`.

## Tippen und Wischen

- **Vor jedem Tipp neu `uiautomator dump`en, nie Koordinaten der vorigen Ansicht nehmen.** Ein Dialog,
  dessen Inhalt beim Tipp wächst, verschiebt seine Zeilen: ein Tipp auf „Eigene Einstellungen" mit
  den Koordinaten VOR dem Wachsen traf „Wie Frühschicht" (#177). Ebenso „Verwerfen" rechts im
  Dialog (#188) und der Kategorie-Dialog bei 420 dpi, in dem „Ignorieren" unter dem Rand lag (#189).
- **Ein Dialog mit scrollbarer Liste braucht Wischen IM Dialog**, bevor die unteren Zeilen antippbar
  sind bzw. im Dump stehen (Krank, Ignorieren bei 320 dp; #176, #188).
- **Nie per Teiltreffer tippen.** `tap "Erstellen"` traf den Banner („… erst mit „Erstellen".")
  statt des Knopfs (#190); auf „Ohne Kalendereintrag" traf ein Teiltreffer auf „kein Wecker" eine
  Auswahlzeile, und diese Wahl speichert sofort (#156). Knöpfe mit gleichlautendem Text im Fließtext
  über die Position aus dem Dump.
- **Nach jedem Bildschirm prüfen, wo man steht** (#156, #176): auf der kurzen Ignorieren-Seite fing ein
  Textfeld den Fokus, `input swipe` über der offenen Tastatur wurde zu Wischtippen („GT", „ty" im
  Entwurf), `BACK` schloss nur die Tastatur oder öffnete die Rückfrage, und alle folgenden Prüfungen
  liefen auf der falschen Seite — das sah wie ein App-Fehler aus. Wischgesten von oben ziehen die
  Benachrichtigungsleiste herunter, sobald die App nicht im Vordergrund ist; Zurück ohne offenen
  Dialog führt Schicht für Schicht bis zur Übersicht. Am Anfang eines Skripts `am start` und
  `cmd statusbar collapse`.
- **Zurück bei offener Tastatur schließt nur die Tastatur** (auch nach `input text`); die Rückfrage
  kommt erst beim zweiten. Zurück ohne Änderung fragt nicht — auch nicht, wenn die Änderung
  zurückgetippt wurde (#190, #197).
- **Schalter:** im Dump ohne Text; getippt wird auf seine x-Position (≈ 930 bei 1080 px) in Höhe der
  Textzeile, nicht auf den Zeilentitel (der schaltet bei „Schichtdefinition aktiviert" nicht).
  `checked` bzw. `enabled="false"` im Dump belegen den Zustand (#189, #156). Eine gewählte
  Radio-Zeile (`selectable(selected = true)`) steht nicht als `clickable`, die ungewählten schon (#191).

## Windows-Python aus Git Bash

- **Text per Befehlszeile an Windows-Python verliert Umlaute und Anführungszeichen** („„Frühschicht"
  öffnen" kam als `�Fr�hschicht� �ffnen` an). Nur ASCII-Teilstrings suchen — und prüfen, auf
  WELCHER Seite man steht: `ffnen` traf auf der Typ-Liste den Hilfeknopf „Anleitung im Browser
  öffnen", weil die Suche am vorigen Fehler nicht abbrach (#191).
- **Pfade:** `--datei` als `$(cygpath -w …)` übergeben; `/tmp/…` löst Windows-Python nicht auf (#170).
  Weitere Fallen (`MSYS_NO_PATHCONV`, `python -I`): Skill `cfalarm-bauen-und-testen`.

## Zustände ohne neue Typen prüfen

- **Sonderfall-Kästen (Rufbereitschaft, Krank, Ignorieren) im ENTWURF prüfen:** auf der Typ-Seite eines
  Dienst-Typs die Kategorie wechseln, nichts speichern, danach Zurück → „Verwerfen" (#189). Der
  Entwurf übersteht `wm density 540` und `cmd uimode night yes`, der gespeicherte Typ bleibt
  unberührt (danach in der Liste noch „Frühschicht · Alarm: 05:30").
- **Einen Test-Typ entfernen:** Zeile suchen (Liste wischen), „Löschen", im Dialog „Löschen"; danach
  steht der Code wieder unter „Im Kalender gefunden" (#190).

## Nachweise, die nicht im Dump stehen

- **Die Tagesleiste ist ein Canvas.** Belegt wird ihr Rechnen über die Ereignisliste darunter: im
  Entwurf „Wecker an diesem Tag" ausschalten → „05:30 · Wecker – Frühschicht" verschwindet sofort,
  „06:00 Frühschicht beginnt" bleibt; danach Zurück → „Verwerfen" (#197).
- **„Wecker an einem Tag ohne Eintrag"** (#177): Termine des Zeitraums über
  `adb shell content query --uri content://com.android.calendar/instances/when/<von_ms>/<bis_ms>
  --projection title:begin:end:allDay` (nur der in der App gewählte Kalender zählt), die App-Wecker
  aus `adb shell dumpsys alarm` (Tag `…ENHANCED_ALARM_<id>`, Zeile `origWhen=`) vor der Wahl, mit der
  Wahl und nach dem Zurücknehmen vergleichen. Beleg #177: 2 Wecker → 5 (neu genau die Tage ohne
  Termin) → wieder 2. **`dumpsys alarm | grep -c ENHANCED_ALARM` zählt Zeilen, nicht Wecker**
  (6 → 9 → 8 für dieselben Wecker, #191): `origWhen=` je Tag vergleichen.

## Der Bewerter

- **Er bekommt die „Festlegungen des Betreuers" des Issues im Wortlaut** zu Screenshot, Prototyp-Stelle
  und SPEC-Abschnitt. Ohne sie wertete er Krank mit 11/16 „nicht bestanden", weil die Wecker-Karte
  fehlt — SPEC E2 sagt „jede Kategorie kann alles", das Issue legt fest, dass Krank und Ignorieren
  bis Etappe 6 keinen Wecker-Block haben. Ebenso je ein Abzug für jeden Textwahrheits-Wortlaut
  („Stellt … einen Wecker" statt „Klingelt"). Nach dem Nachreichen: 16/16 in allen vier Kategorien
  (#189).
- **Beide Werte gehören in den Abschlusskommentar** (erst 14/11/15/14, dann 16/16/16/16), sonst sieht
  die Neuwertung nach Schönrechnen aus. Er darf weiter Abzüge zeigen: der Aus-Zustand der
  Material-Schalter (1,34:1 auf Weiß, Theme `Outline`) läuft als #200 für die ganze App.
- **Er misst, statt zu schätzen:** den Umbruch der Leisten-Achse bei 320 dp fand er durch Pixelmessung
  im PNG (#197).

## Die Abnahme als Skript

**Ein Bash-Aufruf je Bildschirmzustand** (navigieren, `pruefe_texte.py`, Screenshots, `density`/`night`
im `finally` zurück), nicht Einzel-Taps. Lauf 1 von #197 verbrauchte ~25 seiner 81 Turns mit
Einzel-Taps und endete mitten in der Abnahme; sein Log hielt die Ergebnisse nur als Prosa fest („B3r
BESTANDEN"), und ein Folgelauf musste die Abnahme neu fahren, weil das Issue die AUSGABE verlangt.

## Etappe 3: Dimm-Karten, „Nicht stören", Dimm-Dienst

- **Gerätezustand bleibt über Bash-Aufrufe hinweg stehen** (#221): Dichte, Dunkelmodus und Schrift
  gehören dem Gerät, nicht dem Aufruf. Jedes Zustands-Skript setzt ihn am Anfang selbst und gibt
  `wm density` aus, nicht nur am Ende zurück. Hergang: ein Aufruf endete ohne Zurücksetzen auf
  320 dp, die folgenden „Normalbreite"-Bilder samt Textprüfung liefen schmal; erst der Bewerter sah
  es an der Höhe der App-Leiste.
- **Ein Feld rechts neben einer zweizeiligen Beschriftung** (#221): `pruefe_texte.py` sortiert nach
  Oberkante und liest deshalb den WERT vor der Unterzeile. Die Erwartungsdatei folgt der Geometrie,
  die Pflichttexte bleiben, wie sie in `BILDSCHIRME.md` stehen. Auf der Dimm-Karte: „Bis" · „07:00" ·
  „am Tag selbst" · „40" · „Mit %". Migrierte Typen starten mit „Dimmen an diesem Tag" aus, „+
  Weiteres Fenster" ist dann gesperrt.
- **Den Zugriff auf „Nicht stören" umschalten** (#222):
  `adb shell cmd notification disallow_dnd <paket>` / `allow_dnd <paket>`, die Rückgabe im `trap`; die Seite liest den Zugriff beim nächsten
  `am start` neu. `settings get secure enabled_notification_policy_access_packages` liefert auf API
  37 `null`, obwohl der Zugriff erteilt ist (Emulator, 27.11.2026) — taugt nicht als Beleg.
- **Ob ein Knopf gesperrt ist, steht nicht am Text-Knoten darin** (#222): der trägt
  `enabled="true"` auch bei gesperrtem Knopf. Am Schalter (`checkable`) bzw. am Bild ablesen.
- **Ein Dimm-Fenster ohne „Wann" lässt sich in der Oberfläche nicht anlegen** (#224). Für die Abnahme
  `files/datastore/shift_prefs.preferences_pb` bei angehaltener App per `run-as` sichern, den
  JSON-Wert `shift_config` ersetzen und danach das Original zurückkopieren.
- **Den Dimm-Dienst erst NACH dem letzten `am force-stop` einschalten** (#225):
  `settings put secure enabled_accessibility_services <paket>/<paket>.dimmer.DimAccessibilityService`
  und `accessibility_enabled 1`. `force-stop` nimmt den Dienst wieder aus der Liste (die Zeile stand
  danach weiter auf „Nicht erlaubt"). Das Overlay ab API 34 über `dumpsys SurfaceFlinger --list`
  belegen: die hängende Ebene sind die Zeilen `CFAlarmDimLayer` mit `parentId=` (vorher 0, an 2,
  abgehängt 1). Ein Fenster `TYPE_ACCESSIBILITY_OVERLAY` gibt es dort nicht.

## Aus Umbau Etappe 4 und 5

- **Einen Store-Zustand, den die Oberfläche nicht anlegen kann, stellt man am schnellsten mit einem
  LÄNGENGLEICHEN Byte-Tausch in der gesicherten `preferences_pb` her** (`"lichtStufe":1` → `0`, erstes
  `[` der Regel-Liste → `X` für undekodierbares JSON): die Protobuf-Längen bleiben gültig, der
  `corruptionHandler` greift nicht, und es braucht keinen Encoder. Zurück immer aus der Sicherung, nie
  durch Rücktausch. Hergang: In #248 so den reinen Licht-Fehler erzwungen. Zwei Fallen dabei:
  `MSYS_NO_PATHCONV=1` lässt `adb install` an einem `/c/…`-Pfad scheitern (`cygpath -w`), und für einen
  gesperrten Prozessstart den Prozess mit `am kill` statt `am force-stop` beenden (sonst `stopped=true`,
  kein Boot-Broadcast). (#248)
- **Der Titel einer Schalterzeile (etwa „Stummer Wecker“) legt den Schalter beim Tippen nicht um. Den
  Schalter über `checkable="true"` in der Höhe der Zeile suchen, antippen und danach `checked` lesen.**
  Hergang: Im ersten Lauf von #251 lief die Textprüfung mit ausgeschaltetem Schalter und war damit kein
  Beleg für „Stummer Wecker an“. Bei 320 dp und Schrift 1,3 ist die Seite in Pixeln deutlich länger; ein
  Scroll-Helfer mit 12 Schritten à 500 px erreichte die Karte „Wecker“ nicht. (#251)
- **Ein Abnahmeskript über mehrere Zustände läuft im HINTERGRUND oder mit `timeout: 600000` (und `python
  -u`): der 120-s-Standard bricht es ab (Exit 124), und ein abgeschossener Prozess setzt den
  Gerätezustand nicht zurück. Die App startet es mit `am force-stop` plus `am start … -f 0x10008000`
  (neuer, geleerter Task) und wartet dann auf „Navigation öffnen“. Ein Hilfsmodul braucht den
  `__main__`-Wächter. `pruefe_texte.py` läuft einmal bei Standarddichte; 320 dp und Dunkelmodus belegen
  Screenshot und Dump.** Hergang: Lauf 1 von #253 verlor an genau diesen Punkten rund 35 Turns und
  endete an der Turn-Grenze: ohne geleerten Task zeigte die App kurz die alte Seite, und das importierte
  Hilfsskript lief beim Import mit. Lauf 2 fuhr die ganze Abnahme mit einem Hintergrund-Aufruf. (#253)
- **Einen Zustand „Bridge eingerichtet“ ohne Bridge stellt man her, indem man bei angehaltener App an
  `hue_settings.preferences_pb` zwei Map-Einträge anhängt (`hue_bridge_ip` = 192.0.2.1, nicht
  erreichbar, `hue_username`); vorher sichern, danach die Sicherung zurückkopieren und den Gleichstand
  vergleichen. Ein Textanker zum Scrollen muss EXAKT sein, wenn er als Teilstring in einem Hinweis
  weiter oben steht („Wecker an diesem Tag“). Ein Hilfsskript, das ein anderes importiert, braucht den
  `__main__`-Wächter.** Hergang: In #254 stoppte der Scroll am Hinweis „… schaltest du „Wecker an diesem
  Tag“ aus“, und ein Import führte einen Ablauf samt Tipps ein zweites Mal aus. (#254)
- **Den Zustand „Bridge verbunden“ stellt man ohne echte Bridge mit einer HTTPS-Attrappe auf dem PC her:
  V1-Antworten (`/config` mit `bridgeid`, `/lights`, `/groups`, `/scenes`) auf 127.0.0.1:443 mit einem
  selbstsignierten RSA-2048-Zertifikat, im angehaltenen Emulator `hue_bridge_ip` = 10.0.2.2 und
  `hue_username` an `hue_settings.preferences_pb` angehängt. Vorher auch `shift_prefs.preferences_pb`
  sichern (der Ziel-Abgleich schreibt dorthin), danach beide zurückspielen und vergleichen. `adb
  exec-in` wartet nicht auf das Ende des Schreibens: Rücklesen in einer Schleife. Nach `wm density`
  einige Sekunden warten und prüfen, ob die Schublade wirklich offen ist.** Hergang: In #255 so alle
  verbundenen Zustände geprüft (auch ohne Regeln: `licht.regeln` im gesicherten Store leeren); die
  Attrappe bekam nur GET-Anfragen, keine echte Lampe war beteiligt. (#255)
- **Dass eine Karte auf der Typ-Seite FEHLT, belegt man mit Texten, die nur in der Karte stehen (Dimmen:
  „Bildschirm dimmen“, „Nicht stören“: „Solange gedimmt wird“), nie mit dem Namen einer Spur. Und ein
  Abnahmeskript, das länger als ein Werkzeug-Aufruf läuft (rund 10 min), gehört in den Hintergrund oder
  in Phasen: ein Abbruch am Zeitlimit beendet Python ohne `finally`, Stores und Anzeige bleiben
  verstellt.** Hergang: In #255 meldete `!Nicht stören` einen Fehlbefund (die Tagesleiste führt die Spur
  auch bei Krank), und der erste Krank-Lauf brach mitten im Entfernen ab. (#255)
- **Gibt es am Emulator keinen Ruf-Typ, stellt man im ENTWURF eines Dienst-Typs mit Kalenderspanne
  (Frühschicht) die Kategorie auf Rufbereitschaft (Kategorie-Dialog → „Rufbereitschaft“), prüft Leiste
  und Ereignisliste und verlässt die Seite mit Zurück → „Verwerfen“ – nichts wird gespeichert, ein Blick
  in die Typ-Seite danach belegt „Dienst“. In Git Bash mit `MSYS_NO_PATHCONV=1` bekommt Windows-Python
  den Pfad `/c/…` unverändert und findet die Datei nicht: Skriptpfade als `C:/…` schreiben.** Hergang:
  #273; der erste Screenshot-Lauf wischte wegen des Pfads nicht und lieferte sechs gleiche Bilder.
  (#273)
- **Zwei Werkzeug-Fallen, beide als App-Befund missverstehbar.** (1) `pruefe_texte.py` erreicht mit
  `--seiten 8` die Typ-Seite bei 320 dp nicht bis zum Ende (157 gelesene Texte; mit `--seiten 16` waren
  es 211 und der Lauf bestand; „fehlt: Solange gedimmt wird“ und „Endet spätestens um steht vor …“ waren
  das Werkzeug, nicht die App) – für lange Seiten `--seiten 16`. (2) Nach einem Dichtewechsel verschiebt
  sich eine Listenzeile: ein Tipp auf die Koordinate vom anderen Lauf trifft nichts, und
  `pruefe_texte.py` prüft dann still die Liste statt der Zielseite (erkennbar an Texten der VORIGEN
  Seite im „Gelesen“-Block, hier „Noch kein Typ in dieser Kategorie.“). Das Tippziel jedes Mal per
  `uiautomator dump` suchen und erst dann tippen, mit Wischen bis zum Fund. Außerdem: Python-Skripte
  unter Windows sehen `/tmp` aus Git Bash nicht (anderer Pfad), Skripte und Erwartungsdateien in ein
  Verzeichnis unter `%TEMP%` legen; und die Arbeitskopie hat CRLF – ein Ersetzen per Skript mit `\n` im
  Suchtext findet nichts. (#276)

## Umbau Etappe 6 (1.62.0)

- (#287) **`pruefe_texte.py` sortiert nach Oberkante und liest deshalb auch neben einer EINZEILIGEN Beschriftung den höheren Knopf vor ihr („Schicht wählen ▾“ vor „Schicht:“, „Nachtschicht ▾“ vor „Schicht:“): die Erwartungsdatei folgt der Geometrie, die Pflichttexte aus BILDSCHIRME.md bleiben. Ein `ModalBottomSheet` wird nur mit `--seiten 1` gelesen (Wischen zieht das Blatt).** Hergang: Der erste Lauf meldete NICHT BESTANDEN, obwohl die Texte stimmten - die Datei stand in der Reihenfolge der Spec statt der des Dumps.
- (#288) **Ein Dialog mit `rememberSaveable`-Zustand überlebt Dichte- und Dunkelmodus-Wechsel OFFEN (Auswahl und Monat bleiben, am Emulator belegt): ein Abnahmeskript prüft zuerst, ob der Dialog schon steht (`Freigeben` im Dump), und schließt ihn mit „Abbrechen“, bevor es eine Tippfolge „Beginn, Ende“ spielt, sonst hängt es am Zustand des vorigen Laufs.** Hergang: Die erste Tippfolge am Emulator lief auf dem Zustand des Vorlaufs. Der Zustand „heute“ (Ring um den Tag) ist nur an einem Tag belegbar, der nicht gewählt ist – also ohne Vorauswahl; ein 31-Tage-Zeitraum braucht Beginn UND Ende in verschiedenen Monaten. Dazu: ein Compose-`TextButton` mit `enabled = false` meldet im uiautomator-Dump `enabled="true"` am Text-Knoten (schon vermerkt) – der gesperrte „Freigeben“ ist nur im Screenshot (grau) belegbar.
- (#289) **Einen freigegebenen Tag zeigt der Emulator ohne Fixture so: den runden Knopf der Karte „Dienst fällt aus“ antippen, im Monatskalender den Tag wählen, „Freigeben“, Karte lesen; zurück geht es über „Zurücknehmen“ in der AUFGEKLAPPTEN Tageskarte (seit #290, das Blatt des Tages gibt es nicht mehr); der Wecker ist nach dem Abgleich nach rund 8 s zurück (am Emulator belegt).** Das Skript prüft im `finally` immer, ob „Zurücknehmen“ noch dasteht. Dazu: der Canvas des Bandes steht im Dump als `content-desc` „Tagesband von 0 bis 24 Uhr“ (`BAND_BESCHREIBUNG`), die Achse als die Texte „6“, „12“, „18“ – die Balken selbst sind nur im Screenshot belegbar.
- (#295) **Nach einem Konfigurationswechsel (Dichte, Dunkelmodus) prüfen, ob ein Blatt oder Dialog noch offen ist, bevor man weitertippt:** ein nur `remember`-ter Offen-Zustand schließt es, und das Skript tippt dann ins Leere. Auf einem frisch installierten Emulator fehlt die Anmeldung (`Mit Google anmelden` zeigt das eingerichtete Konto; danach Benachrichtigung „Allow“, Kalender wählen, die zwei Akku-Gates „Später“). Compose-Schalter zeigen `checked` im uiautomator-Dump nicht zuverlässig.
- (#297) **„Bridge eingerichtet“ am Emulator ohne Bridge: gibt es noch kein `hue_settings.preferences_pb` (nie eine Bridge gekoppelt), liest `run-as … cat` nichts. Schreiben mit `adb exec-in run-as <paket> sh -c 'cat > files/datastore/hue_settings.preferences_pb'` (stdin über `adb shell` kommt nicht an), die Länge per `exec-out` gegenlesen (über `adb shell` kämen CRs dazu); zurücksetzen heißt die Datei LÖSCHEN, wenn sie vorher fehlte. Zwei Map-Einträge (`hue_bridge_ip`, `hue_username`) genügen für „+ Lichtregel hinzufügen“; Lampen gibt es dann nicht – für eine SPEICHERBARE Regel braucht es die HTTPS-Attrappe (nächster Punkt).** Am Rechner hängt oft auch das Fairphone: jeder adb-Aufruf mit `-s emulator-5554`, installiert wird mit `assembleDebug` + `adb -s … install -r`. (#297)
- (#297) **Die HTTPS-Attrappe (`mock_bridge.py` aus #255, V1-Antworten auf 127.0.0.1:443, im Emulator `hue_bridge_ip` = 10.0.2.2) liefert dem Regel-Editor nur dann Gruppen und Lampen, wenn der lokale Netzwerkzugriff erteilt ist: `adb -s emulator-5554 shell pm grant <paket> android.permission.ACCESS_LOCAL_NETWORK` (danach `pm revoke`; vorher stand er auf `granted=false`). Symptom ohne ihn: „Keine Gruppen gefunden. Lege zuerst in der Hue-App Räume oder Zonen an.“ im Editor und ein LEERES `mock.log` – die App hat die Attrappe nie angefragt. Der erste Abruf beim Öffnen des Editors läuft ohne Tipp und bleibt dann still; ein Tipp auf „Lichter aktualisieren“ lädt nach. Das selbstsignierte Zertifikat der Attrappe lief nach 2 Tagen ab (`openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=attrappe`, mit `MSYS_NO_PATHCONV=1`). Ziele zeigt die Karte zuerst als Reiter „Gruppen“: in der Abnahme eine Gruppe wählen, nicht eine Lampe. Einen eigenen Wecker für die Abnahme legt man nicht über die Oberfläche an, sondern setzt bei angehaltener App den Schlüssel `eigene_wecker` im `settings`-Store (JSON-Liste, `weckzeit` als „06:30“, `wochentage` als Enum-Namen; nach der Abnahme die gesicherte Datei zurückspielen).** Nach „Speichern“ im Editor steht die Seite NICHT am Anfang: dort auf ihren Titel warten, nicht auf „Name:“ (Lauf 3 und 4 scheiterten an beidem; ein Wartetext muss im aktuellen Bildausschnitt stehen). Ein Bewerter, dem die Bilder der Regelzeile bei 320 dp und im Dunkelmodus fehlen, wertet nur vorläufig (#297: 14/16, danach nachgereicht): vor dem Screenshot per `finde(...)` bis zur Karte scrollen, nicht bei `nach_oben()` aufnehmen. (#297)
