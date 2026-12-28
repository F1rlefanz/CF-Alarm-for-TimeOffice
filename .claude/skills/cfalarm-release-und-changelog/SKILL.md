---
name: cfalarm-release-und-changelog
description: Release-Ablauf der CFAlarm-Wecker-App - Versionsbump in app/build.gradle.kts, Changelog-Eintrag in CHANGELOG.md und Erzeugen der oeffentlichen Seite docs/changelog.html per Generator. CHANGELOG.md ist die Quelle; der Bereich zwischen den Markern in changelog.html wird ueberschrieben und darf nie von Hand editiert werden. Zu verwenden beim Bumpen von versionCode oder versionName, beim Schreiben eines Changelog-Eintrags, beim Vorbereiten oder Ausliefern eines Release, und wenn die oeffentliche Changelog-Seite nicht mehr zum Markdown passt.
---

# Release und Changelog

`CHANGELOG.md` im Repo-Root ist seit 17.08.2026 die **Quelle**; `docs/changelog.html` (GitHub
Pages, öffentlich) wird daraus erzeugt. Vorher war das HTML handgeschrieben — jeder Release war
HTML-Handarbeit ohne Quelle daneben.

## Ablauf

**1. Divergenz prüfen.** `git fetch`, Stand gegen `origin/main` — mehrere Sessions (lokal **und**
Cloud auf `claude/*`-Branches) pushen unabhängig nach `main`.

**2. Versionsbump** in `app/build.gradle.kts` (`versionCode`, `versionName`), **nur auf `main`**,
nie auf einem Feature-Branch. `versionCode` muss höher sein als der **höchste je vergebene** — nicht
nur höher als der eigene Basisstand, weil Cloud-Sessions ebenfalls Nummern vergeben.
Patch = Fix, Minor = Feature, Major nur nach Rücksprache.

**3. Changelog-Eintrag — NUR in `CHANGELOG.md`**, neuer Block ganz oben unter dem Vorspann:

```markdown
## 🆕 Version 1.26.0 (Aktuell – interne Alpha)

**Stand:** August 2026

_Eine kursive Zusammenfassung in einem Satz._

### 🐛 Behoben

- **Kurzfassung:** Erklärung in Nutzersprache.
```

Der Klammerzusatz wird zu `<small>(…)</small>`. Beim Release **das `🆕` und den Zusatz
„(Aktuell – interne Alpha)" der bisher obersten Version wegnehmen** und der neuen geben.
Rubriken-Emoji wie gehabt: `🐛 Behoben`, `✨ Neu`, `🎨 Feinschliff`, `🔧 Unter der Haube`,
`🔒 Sicherheit`. (`🧰 Für Tester` steht nur noch in alten Einträgen.)

**Sprache: Endnutzer, nicht Entwickler.** Was hätte der Nutzer gemerkt, was ist jetzt anders — keine
Klassennamen, keine Commit-Prosa. Die 55 bestehenden Einträge sind die Vorlage.

**4. Generator laufen lassen** (Python 3, nur Standardbibliothek):

```bash
python tools/changelog/build_changelog.py            # schreibt docs/changelog.html
python tools/changelog/build_changelog.py --pruefen  # exit 1, wenn Seite != Markdown
```

`CHANGELOG.md` und `docs/changelog.html` **zusammen** committen.

**5. Build und Tests**: `./gradlew testDebugUnitTest lintDebug assembleDebug`; `assembleRelease`
braucht Netz (R8 an). Die CI baut den Release-Pfad ebenfalls.

**6. Merge, Push, Branches aufräumen.** Der Push nach `main` **ist** die Auslieferung: seit
`.github/workflows/veroeffentlichen.yml` existiert, lädt jeder Push auf `main`, der den
`versionCode` erhöht, von allein in den **internen** Play-Track. Ein Push ohne Bump löst nichts
aus, und `app/build.gradle.kts` ist der einzige Pfad, der den Workflow überhaupt startet.

Bis zum 01.09.2026 stand hier „der Play-Upload bleibt manuell". Das gilt nicht mehr — heißt aber
**nicht**, dass die Messlatte gefallen wäre: automatisch beliefert wird ausschließlich der interne
Track. Der Produktions-Track bleibt Handarbeit, und zwar mit Absicht — grüne Tests plus grüner Build
haben in diesem Projekt schon einen Crash beim Start durchgelassen (05.08.2026). Der interne Track
ist die Stelle, an der so etwas auffällt, bevor es jemanden weckt. Die Begründung steht ausführlich
im Kopf von `veroeffentlichen.yml`.

## Warum der interne Play-Track bleibt, obwohl es nur einen Nutzer gibt

Am 28.12.2026 geprüft: Einziger Nutzer ist der Eigentümer. Empfehlung war, höchstens aus der
Öffentlichkeit zu gehen und den internen Track zu behalten. Ein Umstieg auf direkt installierte
APKs kostet:

- **Die Lieferkette:** `veroeffentlichen.yml` und `sammel-release.yml` enden im Play-Upload.
- **Eine Neuinstallation:** Play-Signatur- und Upload-Schlüssel sind verschieden (beide stehen in
  `docs/.well-known/assetlinks.json`). Eine selbst signierte APK lässt sich nicht über die
  Play-Fassung installieren; bis zur Neueinrichtung gibt es keine Wecker.
- **Den Dimmer:** Ab Android 13 sperrt Android Bedienungshilfen direkt installierter Apps, bis man
  „Eingeschränkte Einstellungen zulassen“ wählt.

**Unabhängig vom Store:** Das OAuth-Projekt in der Google Cloud Console nicht auf „Testing“
zurückstellen — dort laufen Refresh-Tokens nach 7 Tagen ab, und der Kalender-Abgleich bliebe stehen.
Datenschutzseite und Startseite unter `docs/` bleiben wegen der OAuth-Verifizierung online.

## Sammel-Release: Wartung liefert sich selbst aus

`sammel-release.yml` läuft täglich um 09:00 UTC. Es schließt die Lücke, dass Dependabot **nie**
`app/build.gradle.kts` anfasst und seine Arbeit deshalb unausgeliefert in `main` lag, bis zufällig
ein Mensch eine Version baute.

Der Ablauf, in dieser Reihenfolge: **prüfen → Rauchtest → bumpen und pushen → ausliefern.**

**Zwei Fragen, in dieser Reihenfolge.** Erst: *ändert der Commit überhaupt die App?* Wer nur an
`.github/`, `tools/`, `docs/`, `.claude/`, den Testquellen (`app/src/test/`, `app/src/androidTest/`,
seit 15.10.2026) oder einer `*.md` arbeitet, liefert eine bit-gleiche APK
aus — eine Aktualisierung, hinter der nichts steht. Solche Commits zählen nicht.
`gradle/libs.versions.toml`, `gradle.properties` und `settings.gradle.kts` zählen dagegen **sehr
wohl**: sie sehen nach Bauwerk aus, bestimmen aber, was in der APK landet — dort arbeitet
Dependabot.

**Dann erst die Grenze, und sie ist der Kern.** Ausgeliefert wird nur, wenn **alle**
unausgelieferten Commits Wartung sind (`chore(deps)`, `chore(ci)` und die zugehörigen
Dependabot-Merge-Commits). `chore(aufraeumen)` gehörte nur dazu, solange der Torwächter jeden
Aufräum-PR selbst gebaut, getestet und widerlegt hat — mit den Aufräumrunden am 29.09.2026
eingestellt. Ein einziger inhaltlicher Commit hält die Automatik an — der gehört in
einen Changelog-Eintrag, den ein Mensch in Nutzersprache schreibt, und er gehört vor dem Ausliefern
angesehen. Die Entscheidung trifft `tools/release/sammel_release.py`, sie ist mit Tests belegt
und läuft in `ci.yml` bei jedem Push mit. **Wer diese Liste erweitert, liefert Ungeprüftes
auf den Wecker des Eigentümers aus** — insbesondere darf `chore(release)` nie hinein, das wäre eine Schleife.

**Der Rauchtest ist der einzige Schritt im ganzen Repo, der die App AUSFÜHRT.** `ci.yml` baut,
testet und lintet — startet sie aber nie, und genau dieser blinde Fleck hat am 05.08.2026
zugeschlagen. Er installiert die Debug-APK auf einem Emulator, startet `MainActivity`, wartet 15 s
und prüft dreierlei: läuft der Prozess noch, steht ein `FATAL EXCEPTION` im Log (fängt den
Prozess, der sich nach dem Absturz neu startet und deshalb oben lebendig aussieht), und ist die
Activity im Vordergrund.

**Warum der Bump NACH dem Rauchtest kommt:** ein gepushter Bump, der es nicht in den Store
schafft, macht den nächsten Lauf blind — das Werkzeug hält den Bump-Commit dann für einen
erfolgten Release und sieht die Wartung als ausgeliefert an. Scheitert die Auslieferung trotzdem,
wird der Lauf **rot**; dann `veroeffentlichen.yml` von Hand nachstoßen, **nicht neu bumpen**.

**Warum `workflow_call` und kein zweiter Push-Auslöser:** ein Push mit dem Standard-`GITHUB_TOKEN`
löst bewusst keine Workflows aus. Der Bump-Push würde `veroeffentlichen.yml` also nie starten;
deshalb ruft das Sammel-Release es direkt auf und übergibt `ref: main`, weil `github.sha` noch auf
den Stand vor dem Bump zeigt.

## Nicht verhandelbar

- **`docs/changelog.html` nie von Hand editieren.** Der Bereich zwischen
  `<!-- CHANGELOG:BEGIN -->` und `<!-- CHANGELOG:END -->` wird beim nächsten Lauf komplett
  überschrieben — die Handänderung wäre weg. Alles außerhalb der Marker bleibt unangetastet, dort
  darf von Hand gearbeitet werden.
- **Das Original ist die Wahrheit, nicht die Prüfung.** Weicht etwas ab, wird die Konvertierung
  korrigiert, niemals das Prüfskript weichgespült.
- **Kein `mappingFile:` am Upload-Schritt** (#54): AGP bettet die Mapping-Datei selbst ins Bundle
  ein, Play lehnt eine zweite ab. `tools/release/r8_kennzahlen.py` bricht vor dem Upload ab, wenn sie
  fehlt; `test_r8_kennzahlen.py` sichert, dass kein aktives `mappingFile:` dazukommt.

## Verifikation der Umstellung selbst

Einmalig am 17.08.2026 gegen die handgeschriebene Originalseite (`git show 0f8bd81:docs/changelog.html`)
geprüft: **55 Versionskarten, 65.995 Textzeichen, textgleich.** Das Prüfskript dafür
(`tools/changelog/pruefe_treue.py`) hat seinen Zweck erfüllt und ist am 01.10.2026 entfernt
(#77); es liegt in der Git-Historie.

Dass `CHANGELOG.md` und die erzeugte Seite zusammenpassen, prüft laufend
`build_changelog.py --pruefen` — in `ci.yml`, `sammel-release.yml`, `veroeffentlichen.yml` und
in der Schleuse.
