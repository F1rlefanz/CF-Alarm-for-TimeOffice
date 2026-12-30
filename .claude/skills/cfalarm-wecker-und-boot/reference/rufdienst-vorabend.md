# Rufdienst-Vorabend: Abfrage und Erinnerung ab 18 Uhr (Umbau Etappe 5, 1.61.0)

Warum es die stündliche Abfrage überhaupt gibt: Skill `cfalarm-kalender-und-schichten`,
`reference/kalender-datenfluss.md`, Abschnitt Rufbereitschaft.

**Am Emulator belegt (30.12.2026):** Ruftag am 09.01., Abfrage-Alarm auf 08.01. 18:00. **Auf keinem Gerät
belegt:** die Erinnerung selbst, ihr Knopf und „Heute Rufdienst" nach Mitternacht (am Emulator liegt kein
TimeOffice; der Knopf nur per `RufVortagErinnerungSmokeTest` mit Attrappe).

- **Die Rufbereitschafts-Kette beginnt um 18:00 am Vortag:
  `RufbereitschaftAbfrage.naechsteAbfrage(spans, onCallNames, now, zone)` kennt je Spanne zwei Raster –
  18:00 Ortszeit am Kalendertag vor dem lokalen Datum des Spannenbeginns + k·1 h (absolute Stunden,
  `ZonedDateTime.plusHours`) bis ausschließlich Beginn, danach unverändert Beginn + k·1 h bis
  ausschließlich Ende; es gewinnt der früheste Kandidat aller Spannen nach `MINDEST_ABSTAND_MS`. Es
  bleibt EINE Kette (Request-Code 8803, `reschedule()` einziger Planer, kein neuer Alarm);
  `reschedule()` liest `ZoneId.systemDefault()` einmal und gibt dieselbe Zone an
  `FreieTageStore.filtereSpannen` und `naechsteAbfrage`. Ein freigegebener Ruftag hat kein
  Vortagsfenster, weil `filtereSpannen` ihn vorher entfernt – keine eigene Prüfung bauen.** Hergang:
  #152/SPEC E13 – ein Rufdienst-Einsatz wird oft am Vorabend nachgetragen und steht erst nach dem Öffnen
  von TimeOffice im Kalender; begann die Kette mit der Spanne, fand ein am Vorabend eingetragener
  Frühdienst keine Abfrage mehr vor seiner Weckzeit (Tests `RufbereitschaftAbfrageTest`, Abschnitt
  „Vortagsfenster“, u. a. Zeitumstellung 28.03.2027 und zwei Ruftage hintereinander). (#272)
- **Die Rufdienst-Erinnerung am Vorabend (`service/RufVortagErinnerung`, Kanal `ruf_vortag_erinnerung`
  „Rufdienst-Erinnerung“, `IMPORTANCE_DEFAULT`, Notification-ID 2205, `CATEGORY_REMINDER`,
  `setTimeoutAfter(Beginn − jetzt)`) hat KEINE eigene Kette und keinen Alarm:
  `RufbereitschaftAbfrage.reschedule()` ruft nach der Planung `gleicheAb(wirksam, onCallNames, now,
  zone)` – auch wenn die Planung scheitert –, der Zweig `next == null` räumt NUR die Kette ab (nicht
  über `cancel()`), und `cancel()` ruft `zieheZurueck()`. Fällig ist sie in [18:00 am Vortag,
  Spannenbeginn) über `RufbereitschaftAbfrage.vortagsAnker` und `istRufSpanne` (geteilt, kein zweiter
  Rechenweg). Der Merker `ruf_vortag_erinnerung_gezeigt` (Beginn in Epoch-Millis, Main-DataStore) wird
  erst nach nachweislicher Zustellung gesetzt und gelöscht, sobald nichts mehr fällig ist; vor der
  ersten Entsperrung wird er weder gelesen noch geschrieben (die Benachrichtigung zurückzuziehen bleibt
  erlaubt), und ein Lesefehler heißt „unverändert“, nie „kein Merker“ (kein `readOrEmpty`).** Hergang:
  #274/SPEC E13; `RufVortagErinnerungTest` hält den Ablauf über `reschedule()`, und je eine Mutante
  (Entsperr-Gate im Zurückziehen entfernt, Merker trotz gescheiterter Zustellung, Lesefehler als „kein
  Merker“) macht genau einen Test rot. (#274)
- **Die Rufdienst-Erinnerung hat einen Aktions-Knopf „TimeOffice öffnen“; Tippen UND Knopf führen per
  `PendingIntent.getActivity` auf `TimeOfficeOeffnenActivity` (plain `android.app.Activity`,
  Framework-Theme `Theme.Translucent.NoTitleBar`, `exported=false`, `noHistory`, `excludeFromRecents`,
  leere `taskAffinity`, KEIN `screenOrientation` wegen API 26), nie auf einen Receiver oder Service – ab
  Android 12 darf ein von der Meldung gestarteter Receiver/Service keine Activity starten.** Die
  Activity ruft nur `oeffneTimeOfficeUeberErinnerung(...)` (freie `internal`-Funktion mit Nähten),
  `finish()` steht im `finally`. Alles Eigentliche liegt in
  **`TimeOfficeNachfassAbgleich.oeffneUndPlane(context): Boolean`** – dieselbe Funktion wie hinter dem
  Status-Tab-Knopf: TimeOffice öffnen (`TimeOfficeHealthHelper.createLaunchIntent`), NUR bei Erfolg
  `plane()` und die Erinnerung wegnehmen. **Die Erinnerung geht über
  `RufVortagErinnerung.nimmWeg(context)` (`cancel(NOTIFICATION_ID)`), NICHT über `zieheZurueck()`: das
  löschte den Merker, und der nächste Stundenlauf zeigte sie wieder – gegen „geöffnet heißt erledigt“.**
  `setAutoCancel(true)` wirkt nur beim Tippen auf die Meldung, nicht auf den Aktions-Knopf, deshalb
  nimmt die Activity auch im Rückfall (kein startbares TimeOffice → CF-Alarm über
  `MainActivity.einstiegIntent`, kein Nachfass) selbst weg. Die Request-Codes der Ketten bleiben
  unberührt (PendingIntent-Code 2205 = Notification-ID, kein Alarm-Slot). Hergang: #275/SPEC E13;
  `TimeOfficeNachfassAbgleichTest` (Reihenfolge und Fehlerzweige über die Nähte, dazu
  `oeffneUndPlane(context)` mit Mock-Context: Start, Alarme 8804/8805, `cancel(2205)`),
  `TimeOfficeOeffnenActivityTest`, `RufVortagErinnerungTest` (Verdrahtung); je Mutante (Wegnehmen raus,
  Planen auch ohne Öffnen, `getBroadcast`, kein Wegnehmen im Rückfall, Knopf ruft nur `plane`) ein roter
  Test. (#275)
- **Eine am Vorabend gezeigte Rufdienst-Erinnerung, die noch in der Leiste steht, heißt ab 00:00 am
  Ruftag „Heute Rufdienst“: `RufVortagErinnerung.gleicheAb` benennt sie im Zweig „Merker steht schon“
  über `aktualisiereSichtbare` still um (gleiche ID 2205, `setOnlyAlertOnce`, nur wenn
  `activeNotifications` sie noch führt und der Titel abweicht). Eine weggewischte oder angetippte
  Meldung kommt dadurch NICHT wieder, und der Merker bleibt unverändert.** Hergang: Gegenprüfung Etappe
  5 (2 von 3 Widerlegern trugen); bei einem Rufdienst ab 16:00 stand am Ruftag den halben Tag „Morgen
  Rufdienst“ in der Leiste. `aktualisiereSichtbare` selbst ist wie `zeige()` im Unit-Test durch eine
  Attrappe ersetzt. (Gegenpruefung Etappe 5 (W1))
