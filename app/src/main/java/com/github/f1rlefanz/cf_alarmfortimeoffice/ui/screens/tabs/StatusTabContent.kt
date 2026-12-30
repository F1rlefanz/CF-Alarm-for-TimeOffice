package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FeedNeueinlesenStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimBedienungshilfenWunsch
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.TypModellMigration
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AuthState
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmMaintenanceService
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufbereitschaftAbfrage
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.WartungsKettenPlanung
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.LetzterSchichtStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.CompactButton
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.SettingsLinkButton
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.hilfe.HilfeThema
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.hilfe.MehrDazuKnopf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.success
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.AuthViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.CalendarUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.CalendarViewModel
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.CalendarViewModel.Companion.RUECKKEHR_FRISCH_MS
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.ShiftUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Wie lange der Bildlauf zur Bedienungshilfen-Karte dem Inhalt noch nachgefuehrt wird.
 *
 * Kein gegriffener Wert, sondern der Rahmen, in dem sich die Karten UEBER ihr setzen: sie
 * fuellen sich aus Paketabfragen und DataStore-Lesevorgaengen und koennen sich dabei auch ganz
 * ausblenden. In dieser Zeit liegt ohnehin die Pflicht-Offenlegung als Dialog ueber dem
 * Bildschirm - eine Korrektur dahinter sieht niemand. Danach gehoert der Bildlauf wieder
 * ausschliesslich dem Nutzer.
 */
private const val KARTE_NACHFUEHREN_MS = 2_000L

@Composable
fun StatusTabContent(
    authState: AuthState,
    calendarState: CalendarUiState,
    shiftState: ShiftUiState,
    calendarViewModel: CalendarViewModel,
    authViewModel: AuthViewModel,
    onShowCalendarSelection: () -> Unit,
    masterPausePaused: Boolean,
    onResumeMasterPause: () -> Unit
) {
    val context = LocalContext.current

    // EINSTIEG AUS DER DIMMER-BENACHRICHTIGUNG ("Dimmt nicht - Bedienungshilfen-Dienst ist aus").
    // Sie fuehrt bewusst hierher statt direkt in die Android-Einstellungen (Play-Pflicht-
    // Offenlegung, siehe DimCorrectionNotifier.appIntent) - dann muss dieser Bildschirm den
    // Nutzer aber auch bis zur richtigen Karte bringen: sie steht unterhalb von sechs anderen.
    val scrollState = rememberScrollState()
    // Versatz der Bedienungshilfen-Karte INNERHALB des scrollbaren Inhalts, in Pixeln.
    // -1 = noch nicht vermessen (erste Komposition).
    var dimmerKarteVersatz by remember { mutableIntStateOf(-1) }
    // Zaehler statt Boolean: jede neue Anfrage oeffnet die Offenlegung erneut, ohne dass die
    // Karte ein Zuruecksetzen zurueckmelden muesste - ein solcher Rueckkanal wuerde als
    // LaunchedEffect-Schluessel den noch laufenden Bildlauf unten mittendrin abbrechen.
    var kartenAnfragen by remember { mutableIntStateOf(0) }
    var spalteObenImFenster by remember { mutableFloatStateOf(0f) }
    // Ob die Spalte ueberhaupt schon vermessen wurde - als EIGENES Signal und nicht als
    // "spalteObenImFenster != 0f": null ist eine voellig legitime Lage, und ein Vergleich gegen
    // null wuerde genau dann ewig warten.
    var spalteVermessen by remember { mutableStateOf(false) }
    // BEWUSST HIER gelesen und nicht erst im Rueckruf unten: so haengt die Komposition daran.
    // Aendert sich einer der beiden Werte, wird die Karte neu vermessen und schreibt ihren
    // Versatz mit der dann richtigen Spaltenlage.
    val spalteOben = spalteObenImFenster
    val spalteBekannt = spalteVermessen

    LaunchedEffect(Unit) {
        // Schluessel `Unit`, nicht der Wunsch selbst: `verbrauchen()` setzt ihn sofort zurueck,
        // und ein daran haengender Effekt wuerde sich selbst abbrechen - mitten im Bildlauf.
        DimBedienungshilfenWunsch.offen.collect { offen ->
            if (!offen) return@collect
            DimBedienungshilfenWunsch.verbrauchen()
            kartenAnfragen++
            // Erst rollen, wenn die Karte vermessen ist - beim Einstieg direkt aus der
            // Benachrichtigung laeuft dieser Effekt vor dem ersten Layout-Durchgang.
            val ziel = snapshotFlow { dimmerKarteVersatz }.first { it >= 0 }
            scrollState.animateScrollTo(ziel)
            var gerollt = scrollState.value

            // NACHFUEHREN, solange sich die Karten DARUEBER noch setzen. Das Ziel war im Moment
            // der Messung richtig und ist es danach nicht mehr: ueber der Bedienungshilfen-Karte
            // stehen Karten, deren Inhalt asynchron entsteht - UnusedAppRestrictionsCard und
            // TimeOfficeHealthCard rendern zeitweise gar nichts. Faellt eine davon nachtraeglich
            // weg, rueckt die Karte im Inhalt nach OBEN, der einmal angefahrene Stand rollt zu
            // weit, und vom Titel bleibt eine Zeile ueber dem Rand stehen (Issue #68).
            //
            // Waehrend des Rollens selbst aendert sich der Versatz NICHT: die Karte wandert im
            // Fenster genau so weit nach oben, wie `scrollState.value` waechst, und beides hebt
            // sich in der Rechnung der Karte auf. Eine Aenderung heisst deshalb wirklich "der
            // Inhalt darueber ist ein anderer geworden" - nur darauf wird korrigiert.
            //
            // `scrollTo` statt `animateScrollTo`: die Korrektur soll die Karte STEHEN lassen,
            // waehrend sich der Inhalt hinter ihr sortiert. Eine Animation waere genau die
            // sichtbare Bewegung, die hier nicht sein soll.
            withTimeoutOrNull(KARTE_NACHFUEHREN_MS) {
                snapshotFlow { dimmerKarteVersatz }.collect { versatz ->
                    // Steht der Bildlauf nicht mehr dort, wo wir ihn hingesetzt haben, hat ihn
                    // der Nutzer selbst bewegt - dann gehoert ihm der Bildschirm, und
                    // Nachfuehren waere Zurueckreissen.
                    //
                    // ABER NICHT JEDER SPRUNG IST DER NUTZER: `ScrollState` zieht `value` von
                    // SELBST herunter, sobald der Inhalt kuerzer wird - sein `maxValue`-Setter
                    // klemmt den Stand auf das neue Ende. Genau das passiert hier im Regelfall,
                    // denn der ANLASS des Nachfuehrens ist eine wegfallende Karte darueber. Ohne
                    // diese Unterscheidung schaltet die Wache die Korrektur in genau dem Fall ab,
                    // fuer den sie gebaut ist. Preis der einfachen Form: wer selbst ganz nach
                    // unten rollt, steht ebenfalls auf `maxValue` und wird noch einmal
                    // nachgefuehrt - eine Bewegung, kein Dauerzustand.
                    val nochUnserStand =
                        scrollState.value == gerollt || scrollState.value == scrollState.maxValue
                    if (nochUnserStand) {
                        // Den Stand IMMER nachziehen, nicht nur beim Korrigieren: sonst bleibt
                        // der Vergleich nach einer Klemmung dauerhaft schief, und jede spaetere
                        // Korrektur faellt mit aus.
                        gerollt = scrollState.value
                        if (versatz >= 0 && versatz != gerollt) {
                            scrollState.scrollTo(versatz)
                            gerollt = scrollState.value
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                spalteObenImFenster = it.positionInRoot().y
                spalteVermessen = true
            }
            .verticalScroll(scrollState)
            .padding(SpacingConstants.PADDING_SCREEN_HORIZONTAL),
        verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE)
    ) {

        // GANZ OBEN und nicht bei der Kalender-Karte darunter: Wenn diese Karte erscheint,
        // klingeln Wecker eines Dienstplans, den der Nutzer entfernt hat - das schlaegt jeden
        // anderen Status auf diesem Bildschirm.
        VerwaisteWeckerNachAbwahlCard(
            fehlversuche = calendarState.deselectionCleanupFailures,
            onErneutVersuchen = { calendarViewModel.retryDeselectionCleanup() }
        )

        // Direkt danach und vor allen Einzel-Diagnosen: Ist alles pausiert, sind saemtliche
        // Karten darunter belanglos - selbst wenn Anmeldung, Kalender und Schichterkennung gruen
        // melden, entsteht kein einziger Wecker. Jede andere dauerhaft sync-anhaltende Ursache
        // hat hier eine Karte; diese fehlte, und sie ist die einzige, aus der die App NIE von
        // allein herauslaeuft (die 6h-Wartung ist mit abgeschaltet).
        AllesPausiertCard(
            pausiert = masterPausePaused,
            onWiederAktivieren = onResumeMasterPause
        )

        // Umbau Etappe 3/4 (#216, #248): nur, wenn die Uebernahme von Dimmen und "Nicht stoeren"
        // oder der Hue-Regeln auf die Typen in diesem Prozess gescheitert ist; Titel und Text
        // nennen den gescheiterten Schritt. Kein Zustand ohne Anzeige.
        val typMigration by TypModellMigration.stand.collectAsState()
        TypMigrationFehlgeschlagenCard(typMigration)

        // Auth Status. Bewusst OHNE Aktions-Button: "Nicht angemeldet" ist hier ein
        // architektonisch unerreichbarer Zustand - MainActivity zeigt bei !isSignedIn bereits
        // root-seitig den Login-Screen statt MainScreen/MainContentScreen (Teil davon ist dieser
        // Status-Tab). Ein Button fuer einen Zustand, der nie sichtbar wird, waere irrefuehrender
        // toter Code.
        StatusCard(
            title = "Authentifizierung",
            isOk = authState.isSignedIn,
            details = if (authState.isSignedIn) {
                "Angemeldet als ${authState.userEmail ?: "Unbekannt"}"
            } else {
                "Nicht angemeldet"
            }
        )

        // Kalender Status: drei echte, unterscheidbare Fehlerzustaende - je einer bekommt seine
        // eigene Aktion (nicht gleichzeitig moeglich, siehe Bedingungen unten). "Keine Kalender
        // verfuegbar" (leeres Google-Konto) bleibt ohne Button - nichts, wohin man von hier aus
        // springen koennte.
        //
        // Der dritte Zustand, "nicht abrufbare Kalender", ist der stillste: die Autorisierung ist
        // gueltig, aber ein Kalender - oder jeder - liefert nicht. Die Vollstaendigkeits-Sperren
        // halten dann jeden Alarm-Sync an - richtig, aber ohne diese Karte unsichtbar. Er steht
        // bewusst NACH der Autorisierungs- und der Verbindungs-Pruefung: scheitern alle an der
        // Anmeldung, gilt der Autorisierungsfall darueber, war es nur die Verbindung, "nicht
        // erreichbar" (ohne eigene Aktion, siehe unten). FEHLEN dagegen alle (geloescht, nicht
        // mehr freigegeben), gehoeren sie seit v1.43.6 hierher - dann greift vor dem Entfernen
        // die Rueckfrage, weil danach keiner mehr bliebe. Deshalb heisst der Zustand nicht
        // "Teilerfolg": er umfasst den Totalausfall.
        val nichtAbrufbareKalender = calendarState.unavailableCalendarIds.isNotEmpty()
        // Wuerde "Aus Auswahl entfernen" die Auswahl LEEREN, ist es keine Bereinigung mehr,
        // sondern eine Abwahl - mit allen Folgen. Dann wird vorher gefragt (siehe Dialog unten).
        var entfernenBestaetigen by remember { mutableStateOf(false) }
        val entfernenLeertAuswahl = entfernenWuerdeAuswahlLeeren(
            ausgewaehlt = calendarState.selectedCalendarIds,
            nichtAbrufbar = calendarState.unavailableCalendarIds
        )
        val calendarActionLabel: String?
        val onCalendarAction: (() -> Unit)?
        when {
            calendarState.kalenderZugriffVerloren -> {
                calendarActionLabel = "Neu anmelden"
                onCalendarAction = {
                    authViewModel.requestCalendarAuthorization(context as? android.app.Activity)
                }
            }
            calendarState.selectedCalendarIds.isEmpty() -> {
                calendarActionLabel = "Kalender wählen"
                onCalendarAction = onShowCalendarSelection
            }
            calendarState.kalenderZugriffUngeprueft -> {
                calendarActionLabel = null
                onCalendarAction = null
            }
            // Kein eigener Knopf: der Abgleich hat EINEN Namen an EINER Stelle, der Karte
            // "Kalender-Events" in der Übersicht - der Text unten nennt sie.
            calendarState.kalenderNichtErreichbar -> {
                calendarActionLabel = null
                onCalendarAction = null
            }
            nichtAbrufbareKalender -> {
                calendarActionLabel = "Aus Auswahl entfernen"
                onCalendarAction = {
                    if (entfernenLeertAuswahl) entfernenBestaetigen = true
                    else calendarViewModel.removeUnavailableCalendarsFromSelection()
                }
            }
            else -> {
                calendarActionLabel = null
                onCalendarAction = null
            }
        }
        StatusCard(
            title = "Kalender",
            isOk = calendarState.selectedCalendarIds.isNotEmpty() &&
                // Ungeprueft (#148) ist kein Fehler: kein rotes Icon fuer einen normalen Start -
                // der Text daneben sagt "wird geprüft", StatusCard kennt kein Neutral.
                !calendarState.kalenderZugriffVerloren &&
                !calendarState.kalenderNichtErreichbar &&
                !nichtAbrufbareKalender,
            details = when {
                calendarState.kalenderZugriffVerloren ->
                    "⚠️ Kalender-Autorisierung verloren - Bitte neu anmelden"
                calendarState.selectedCalendarIds.isEmpty() -> "Kein Kalender ausgewählt"
                // #148: vor dem ersten Abruf nichts behaupten, weder "verloren" noch "OK".
                calendarState.kalenderZugriffUngeprueft -> "Kalender-Zugriff wird geprüft …"
                calendarState.kalenderNichtErreichbar ->
                    (if (gestellteWeckerBleiben(
                            masterPausePaused,
                            shiftState.currentShiftConfig?.autoAlarmEnabled != false
                        )
                    ) {
                        "Google Kalender nicht erreichbar – die gestellten Wecker bleiben. "
                    } else {
                        "Google Kalender nicht erreichbar. "
                    }) + "Mit Netz in der Übersicht, Karte \"Kalender-Events\", auf " +
                        "\"Mit Google Kalender abgleichen\" tippen."
                nichtAbrufbareKalender -> unavailableCalendarDetails(
                    unavailableIds = calendarState.unavailableCalendarIds,
                    namesById = calendarState.availableCalendars.associate { it.id to it.name }
                )
                calendarState.availableCalendars.isEmpty() -> "Keine Kalender verfügbar"
                else -> "${calendarState.selectedCalendarIds.size} Kalender ausgewählt, API-Zugriff OK"
            },
            actionLabel = calendarActionLabel,
            onAction = onCalendarAction,
            actionEnabled = !authState.calendarOps.calendarsLoading
        )

        if (entfernenBestaetigen) {
            LetzteAuswahlEntfernenDialog(
                onAbbrechen = { entfernenBestaetigen = false },
                onKalenderWaehlen = {
                    entfernenBestaetigen = false
                    onShowCalendarSelection()
                },
                onTrotzdemEntfernen = {
                    entfernenBestaetigen = false
                    calendarViewModel.removeUnavailableCalendarsFromSelection()
                }
            )
        }

        StatusCard(
            title = "Schicht-Erkennung",
            isOk = shiftState.recognizedShifts.isNotEmpty(),
            details = schichtErkennungDetails(
                erkannt = shiftState.recognizedShifts.size,
                kalenderNichtErreichbar = calendarState.selectedCalendarIds.isNotEmpty() &&
                    calendarState.calendarAuthorizationValid == true &&
                    calendarState.kalenderNichtErreichbar,
                letzterStand = shiftState.letzterSchichtStand,
                now = System.currentTimeMillis()
            )
        )

        // Vollbild-Berechtigung: ohne sie kommt der Weck-Screen nie hoch
        NotificationsEnabledCard()

        Spacer(modifier = Modifier.height(SpacingConstants.SPACING_MEDIUM))

        FullScreenIntentCard()

        // Direkt hinter der Berechtigungs-Karte: beide sagen etwas ueber den Weck-Bildschirm.
        // Die obere beantwortet "darf er?", diese "kommt er auch durch?". Zeigt sich nur, wenn
        // die Verdraengung mehrfach in Folge gemessen wurde.
        WeckbildschirmVerdraengtCard()

        // Akku-Ausnahme: ohne sie darf Android die 6h-Wartung und die exakten Wecker-Alarme
        // im Doze/Standby einfrieren — die zweite OS-Berechtigung, an der die Hintergrund-
        // Zuverlaessigkeit haengt, direkt neben dem Vollbild-Wecker.
        BatteryOptimizationCard()

        // "App bei Nichtnutzung pausieren": am 20.07.2026 live nachgewiesen, dass dieser
        // Schalter die App per Force-Stop killt und dabei alle gesetzten Wecker-Alarme
        // loescht — unabhaengig von der Akku-Ausnahme oben (separater Mechanismus).
        UnusedAppRestrictionsCard()

        // TimeOffice-Zuverlaessigkeit: CFAlarms Alarme haengen an einem Kalender, den TimeOffice
        // (de.pradtke.timeoffice) lokal befuellt. Live am 30.07.2026 nachgewiesen: dieselben zwei
        // OS-Einschraenkungen wie oben, aber auf TimeOffice selbst, legten den Dienstplan-Sync
        // tagelang lahm. Rendert nichts, wenn TimeOffice nicht installiert ist.
        TimeOfficeHealthCard()

        // Schicht-Dimmer: laeuft der Bedienungshilfen-Dienst? Nur dann kann das Dimm-Overlay
        // ueberhaupt erscheinen. Hier neben den anderen OS-Berechtigungen ist er dauerhaft ablesbar
        // und der Dienst von einer Stelle aus aktivierbar.
        DimmerAccessibilityCard(
            // positionInRoot beider Seiten, weil der Bildlauf die Karte im Fenster verschiebt:
            // die Differenz plus der aktuelle Stand ergibt den Versatz im INHALT, und nur der
            // ist ein brauchbares Bildlaufziel.
            // ERST schreiben, wenn die Spalte vermessen ist. Beim KALTSTART aus der
            // Benachrichtigung wird die Karte vermessen, bevor die Spalte es ist; mit
            // spalteOben == 0 faellt der Versatz um die Hoehe der Kopfzeile ZU GROSS aus, und
            // weil der Effekt unten die ERSTE brauchbare Messung nimmt, rollte er die Karte
            // ueber den oberen Rand hinaus - am 05.09.2026 am Emulator gesehen: sichtbar blieb
            // ein Streifen ihrer Unterkante. Ohne dieses Gate hilft es auch nichts, dass die
            // naechste Zusammensetzung den Wert korrigiert: da ist der Bildlauf schon gelaufen.
            modifier = Modifier.onGloballyPositioned { koordinaten ->
                if (!spalteBekannt) return@onGloballyPositioned
                dimmerKarteVersatz =
                    (koordinaten.positionInRoot().y - spalteOben + scrollState.value)
                        .toInt().coerceAtLeast(0)
            },
            aktivierungsAnfragen = kartenAnfragen
        )

        // DND-Steuerung: Freigabe-Status fuer ACCESS_NOTIFICATION_POLICY, analog zur
        // Bedienungshilfen-Karte des Dimmers.
        DndPermissionCard()

        // Letzter Hintergrund-Sync (6h-Wartung: Token -> Kalender -> Wecker)
        LastSyncCard(calendarViewModel = calendarViewModel, masterPausePaused = masterPausePaused)

        // Direkt darunter, weil es dieselbe Frage beantwortet ("was hat die App zuletzt im
        // Hintergrund getan?") - und ausdruecklich als ruhige Zeile ohne Karte, Farbe oder Icon.
        FeedNeueinlesenZeile(stand = calendarState.feedNeueinlesen)

        DebugInfoCard()
        
        // Netzstatus
        CacheStatusCard()
    }
}



/**
 * Zeigt an, dass nach einer Kalender-Abwahl Wecker dieses Dienstplans stehengeblieben sind.
 *
 * Karte statt Snackbar: ein `Indefinite`-Hinweis blockiert den gemeinsamen Snackbar-Host
 * (Hergang: cfalarm-ui-und-navigation/reference/ui-texte-und-layout.md).
 *
 * SIE VERSCHWINDET VON SELBST, sobald der Zustand aufgeloest ist - geraeumt, Automatik aus,
 * Master-Pause oder wieder ein Kalender ausgewaehlt (siehe `resolveDeselectionCleanupFailure`).
 * Ein Wegtippen gibt es bewusst nicht: solange die Wecker klingeln koennen, hat die Karte etwas
 * zu sagen.
 */
@Composable
private fun VerwaisteWeckerNachAbwahlCard(
    fehlversuche: Int,
    onErneutVersuchen: () -> Unit
) {
    if (fehlversuche <= 0) return

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Error,
                    // dekorativ: der Titel daneben benennt den Zustand in Worten
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_LARGE),
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    "Wecker eines abgewählten Kalenders",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                CalendarViewModel.DESELECTION_CLEANUP_FAILED_MESSAGE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            CompactButton(
                onClick = onErneutVersuchen,
                text = CalendarViewModel.DESELECTION_CLEANUP_RETRY_ACTION,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Nutzertexte der Karte "Uebernahme gescheitert", je gescheitertem [TypModellMigration.Schritt]:
 * Dimmen und DND (#216) und das Licht (#248). Beide behaupten nur, was gilt: die alten
 * Einstellungen liegen unveraendert da (kopieren statt verschieben), und die App versucht es von
 * selbst erneut - beim naechsten Start (MainActivity) und in der Hintergrund-Wartung.
 * Ob gerade gedimmt wird bzw. das Licht schaltet, sagen sie bewusst NICHT: das haengt davon ab,
 * welche Quelle der ausgelieferte Stand liest.
 *
 * Scheitern beide Schritte, nennt die Karte den ersten ([TypModellMigration.Stand.Fehlgeschlagen]).
 * Das ist unvollstaendig, aber nicht falsch: ist die erste Ursache behoben, zeigt der naechste
 * Anlass den Licht-Fehler (Betreuer-Entscheidung #248).
 */
internal const val TYP_MIGRATION_TITEL: String = "Dimmen und „Nicht stören“ nicht übernommen"

internal const val TYP_MIGRATION_TEXT: String =
    "Deine Einstellungen für Dimmen und „Nicht stören“ konnten noch nicht zu den Schichttypen " +
        "übernommen werden. Sie bleiben unverändert gespeichert. Die App versucht es beim " +
        "nächsten Start und bei der regelmäßigen Hintergrund-Wartung von selbst erneut."

/** Licht-Fassung (#248): bei einem reinen Licht-Fehler sind Dimmen und DND uebernommen. */
internal const val TYP_MIGRATION_LICHT_TITEL: String = "Hue-Regeln nicht übernommen"

internal const val TYP_MIGRATION_LICHT_TEXT: String =
    "Deine Hue-Regeln konnten noch nicht zu den Schichttypen übernommen werden. Sie bleiben " +
        "unverändert gespeichert. Die App versucht es beim nächsten Start und bei der " +
        "regelmäßigen Hintergrund-Wartung von selbst erneut."

/**
 * Titel und Text der Karte "Uebernahme gescheitert" fuer einen [TypModellMigration.Schritt]. Das
 * `when` hat bewusst kein `else`: ein kuenftiger Schritt bekommt so einen eigenen Text, statt
 * still den eines anderen zu zeigen.
 */
internal data class TypMigrationKartentext(val titel: String, val text: String)

internal fun typMigrationKartentext(schritt: TypModellMigration.Schritt): TypMigrationKartentext = when (schritt) {
    TypModellMigration.Schritt.DIMMEN_UND_DND -> TypMigrationKartentext(TYP_MIGRATION_TITEL, TYP_MIGRATION_TEXT)
    TypModellMigration.Schritt.LICHT -> TypMigrationKartentext(TYP_MIGRATION_LICHT_TITEL, TYP_MIGRATION_LICHT_TEXT)
}

/**
 * Zeigt, dass die Typ-Modellmigration gescheitert ist, samt Grund. Ohne Knopf: der Nutzer kann
 * hier nichts ausloesen, was die App nicht ohnehin beim naechsten Anlass tut - und ein Knopf,
 * der dasselbe noch einmal scheitern laesst, waere keine Hilfe.
 */
@Composable
private fun TypMigrationFehlgeschlagenCard(stand: TypModellMigration.Stand) {
    val fehler = stand as? TypModellMigration.Stand.Fehlgeschlagen ?: return
    val kartentext = typMigrationKartentext(fehler.schritt)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Error,
                    // dekorativ: der Titel daneben benennt den Zustand in Worten
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_LARGE),
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    kartentext.titel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                kartentext.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            Text(
                "Grund: ${fehler.grund.text}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

/**
 * Nutzertexte der Master-Pause-Karte. Als Konstanten, damit ein Test genau sie festhalten kann -
 * der Text IST hier die Zusicherung: er muss die FOLGE benennen (kein Wecker klingelt) und den
 * AUSWEG, und beides ohne Fachbegriff.
 */
internal const val ALLES_PAUSIERT_TITEL: String = "Alles pausiert"

/**
 * Warum der Satz ueber die weiterlaufende Schichtanzeige darin steht: genau daran ist der Zustand
 * bisher unbemerkt geblieben. Die Schichterkennung laeuft unabhaengig weiter, Home zeigt also
 * brav die naechste Schicht - und der Nutzer schliesst daraus, der Wecker dazu stehe auch.
 */
internal const val ALLES_PAUSIERT_TEXT: String =
    "Du hast alle Hintergrunddienste pausiert. Es wird kein Wecker gestellt und keiner klingelt — " +
        "auch nicht für Schichten, die die App weiterhin anzeigt. Dimmen, \"Nicht stören\" und " +
        "die Hue-Automatik ruhen ebenfalls. Das bleibt so, bis du hier auf " +
        "\"Alles wieder aktivieren\" tippst oder in den Einstellungen den Schalter " +
        "\"Hintergrunddienste pausieren\" ausschaltest."

internal const val ALLES_PAUSIERT_AKTION: String = "Alles wieder aktivieren"

/**
 * Zeigt an, dass die Master-Pause laeuft - und hebt sie auf Wunsch gleich hier auf.
 *
 * WARUM MIT KNOPF UND NICHT NUR ALS HINWEIS: Der Nutzer kommt in diesen Tab, WEIL er sucht,
 * warum kein Wecker kommt. Ihn dann in einen anderen Tab zu schicken, ist ein unnoetiger Schritt
 * in genau dem Moment, in dem er die Antwort gefunden hat. Der Weg ueber den Schalter in den
 * Einstellungen bleibt daneben bestehen und wird im Text benannt - beide fuehren ueber dasselbe
 * `MasterPauseViewModel.setPaused(false)`.
 *
 * DIE KARTE SELBST SCHREIBT NICHTS. Sie rendert nur; erst der ausdrueckliche Tap loest
 * `resume()` aus.
 */
@Composable
private fun AllesPausiertCard(
    pausiert: Boolean,
    onWiederAktivieren: () -> Unit
) {
    if (!pausiert) return

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.PauseCircle,
                    // dekorativ: der Titel daneben benennt den Zustand in Worten
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_LARGE),
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    ALLES_PAUSIERT_TITEL,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Text(
                ALLES_PAUSIERT_TEXT,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            CompactButton(
                onClick = onWiederAktivieren,
                text = ALLES_PAUSIERT_AKTION,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Der Text der stillen Zeile "Dienstplan-Kalender zuletzt neu eingelesen" - PURE UND TESTBAR, wie
 * die `noShiftExplanation`-Familie in HomeTabContent.
 *
 * ## Was er erzaehlt, und warum ueberhaupt
 *
 * Der Dienstplan kommt aus einem ABONNIERTEN Kalender. Alle paar Tage liest Google den Feed neu
 * ein und gibt jedem Termin eine neue Kennung, ohne dass sich an Schicht oder Weckzeit etwas
 * aendert. Die App erkennt ihre Wecker daran wieder (gleiche Schicht, gleiche Weckzeit = derselbe
 * Wecker) und laesst sie unangetastet - voellig geraeuschlos, absichtlich ohne Benachrichtigung.
 * Der Nutzer hat trotzdem gefragt: "woran erkenne ich das?" Diese Zeile ist die Antwort und sonst
 * nichts.
 *
 * ## Drei Dinge muss der Satz leisten
 *
 * 1. OHNE FACHBEGRIFF. Keine "Event-ID", keine "Kennung", kein "Feed", kein "Sync" - der Nutzer
 *    ist Schichtarbeiter und kein Kalender-Entwickler. Es steht da, was passiert ist: der Kalender
 *    wurde neu eingelesen, die Wecker wurden wiedererkannt und neu zugeordnet.
 * 2. DIE FOLGE BENENNEN, und zwar die beruhigende: am Dienstplan hat sich dadurch NICHTS geaendert.
 *    Ohne diesen Halbsatz liest sich "11 Wecker neu zugeordnet" wie eine Aenderung am Dienstplan -
 *    genau die Fehldeutung, die die App an anderer Stelle schon einmal ausgeloest hat, als
 *    taeglich "Neue Schicht erkannt" fuer den jeweils neuen Randtag erschien.
 * 3. SINGULAR UND PLURAL. "1 Wecker" statt "1 Wecker*innen"-Kauderwelsch; ein falscher Plural in
 *    einer beruhigenden Zeile untergraebt genau die Ruhe, die sie stiften soll.
 *
 * Datum bewusst kurz (Tag und Monat, "22.08."): das Jahr traegt hier keine Auskunft, und der
 * Vorgang liegt naturgemaess wenige Tage zurueck.
 *
 * @return `null`, wenn es noch nie vorkam - dann gibt es auch keine Zeile.
 */
internal fun feedNeueinlesenHinweis(
    stand: FeedNeueinlesenStand?,
    zone: ZoneId = ZoneId.systemDefault()
): String? {
    if (stand == null) return null
    // Backstop gegen einen unsinnigen Stand: eine Zeile mit "0 Wecker" oder einem Datum aus dem
    // Jahr 1970 waere schlechter als gar keine. Der Store laesst so etwas gar nicht erst entstehen.
    if (stand.anzahl <= 0 || stand.zeitpunkt <= 0L) return null

    val datum = DateTimeFormatter.ofPattern("dd.MM.", Locale.GERMANY)
        .withZone(zone)
        .format(Instant.ofEpochMilli(stand.zeitpunkt))
    val wecker = if (stand.anzahl == 1) "1 Wecker" else "${stand.anzahl} Wecker"

    return "Dienstplan-Kalender zuletzt neu eingelesen: $datum, $wecker wiedererkannt und neu " +
        "zugeordnet. Am Dienstplan hat sich dadurch nichts geändert."
}

/**
 * Rendert [feedNeueinlesenHinweis] - eine ruhige Zeile, kein Ereignis.
 *
 * BEWUSST KEINE KARTE, KEIN ICON, KEINE WARNFARBE: hier ist nichts kaputt und nichts zu tun. Alle
 * uebrigen Elemente dieses Tabs melden einen Zustand, der Aufmerksamkeit braucht; diese Zeile ist
 * reine Auskunft und muss sich optisch klar davon unterscheiden, sonst sucht der Nutzer ein
 * Problem, das es nicht gibt. Aus demselben Grund gibt es dazu keine Benachrichtigung.
 */
@Composable
private fun FeedNeueinlesenZeile(stand: FeedNeueinlesenStand?) {
    val text = feedNeueinlesenHinweis(stand) ?: return

    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SpacingConstants.PADDING_CARD)
    )
}

/**
 * PURE, TESTBAR: Bliebe nach "Aus Auswahl entfernen" KEIN Kalender mehr ausgewaehlt?
 *
 * WARUM DAS EINE EIGENE FRAGE IST: Der Knopf ist als Bereinigung gedacht - "der Kalender ist weg,
 * nimm ihn aus der Auswahl". Trifft er den letzten ausgewaehlten Kalender, tut er etwas ganz
 * anderes: er loest eine Abwahl aus, und die raeumt seit v1.29.3 alle kalenderbasierten Wecker
 * samt der Dienstzeit-Fenster fuer Dimmer und "Nicht stoeren". Der Anlass
 * ist dabei haeufig voruebergehend (Server- oder Freigabestoerung), also etwas, das von allein
 * vergeht - deshalb darf dieser Fall nicht mit demselben beilaeufigen Tippen passieren wie das
 * Entfernen eines von mehreren Kalendern.
 *
 * Verglichen wird gegen die AKTUELL ausgewaehlten IDs und nicht gegen eine gemerkte Anzahl: die
 * Liste der nicht abrufbaren Kalender stammt aus dem letzten Ladevorgang, die Auswahl kann sich
 * seither geaendert haben.
 */
internal fun entfernenWuerdeAuswahlLeeren(
    ausgewaehlt: Set<String>,
    nichtAbrufbar: Set<String>
): Boolean = ausgewaehlt.isNotEmpty() &&
    nichtAbrufbar.isNotEmpty() &&
    ausgewaehlt.all { it in nichtAbrufbar }

/**
 * Nutzertexte der Rueckfrage. Als Konstanten, damit ein Test genau sie festhalten kann - der Text
 * IST hier die Zusicherung: er muss die Folge benennen und den harmlosen Weg zuerst anbieten.
 */
internal const val ENTFERNEN_LEERT_AUSWAHL_TITEL: String = "Danach wäre kein Kalender ausgewählt"

internal const val ENTFERNEN_LEERT_AUSWAHL_TEXT: String =
    "CF-Alarm hat dann keine Schichtquelle mehr: alle Wecker aus dem Kalender werden " +
        "gelöscht, und der Dimmer sowie \"Nicht stören\" schalten nicht mehr nach deinen " +
        "Dienstzeiten. Selbst gestellte Wecker bleiben.\n\n" +
        "Dass ein Kalender gerade nicht abrufbar ist, liegt oft an einer vorübergehenden Störung " +
        "oder einer entzogenen Freigabe. Dann lohnt sich Abwarten: solange du nichts entfernst, " +
        "bleiben deine bestehenden Wecker erhalten."

/** Der harmlose Weg - steht im Dialog an erster Stelle. */
internal const val ENTFERNEN_LEERT_AUSWAHL_ALTERNATIVE: String = "Anderen Kalender wählen"

internal const val ENTFERNEN_LEERT_AUSWAHL_BESTAETIGEN: String = "Trotzdem entfernen"

internal const val ENTFERNEN_LEERT_AUSWAHL_ABBRECHEN: String = "Abbrechen"

/**
 * Die Rueckfrage, bevor "Aus Auswahl entfernen" die Auswahl LEEREN wuerde - ob dabei einer oder
 * mehrere Kalender wegfallen.
 *
 * Der bestaetigende Knopf ist bewusst der unauffaellige (TextButton) und der harmlose Ausweg der
 * hervorgehobene: der Zustand, aus dem heraus getippt wird, sieht nach einem Defekt aus, ist aber
 * meistens voruebergehend.
 */
@Composable
private fun LetzteAuswahlEntfernenDialog(
    onAbbrechen: () -> Unit,
    onKalenderWaehlen: () -> Unit,
    onTrotzdemEntfernen: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onAbbrechen,
        title = { Text(ENTFERNEN_LEERT_AUSWAHL_TITEL) },
        text = { Text(ENTFERNEN_LEERT_AUSWAHL_TEXT) },
        confirmButton = {
            Button(onClick = onKalenderWaehlen) { Text(ENTFERNEN_LEERT_AUSWAHL_ALTERNATIVE) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)) {
                TextButton(onClick = onAbbrechen) { Text(ENTFERNEN_LEERT_AUSWAHL_ABBRECHEN) }
                TextButton(onClick = onTrotzdemEntfernen) {
                    Text(
                        ENTFERNEN_LEERT_AUSWAHL_BESTAETIGEN,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    )
}

/**
 * PURE, TESTBAR: formuliert die nicht abrufbaren Kalender fuer die Kalender-Karte - einen, mehrere
 * oder alle.
 *
 * Zwei Dinge muessen darin stehen, sonst ist die Meldung wertlos:
 *  - WELCHER Kalender. "Ein Kalender ist nicht abrufbar" laesst sich nicht abwaehlen. Der Name
 *    kommt aus [namesById]; die Kalenderliste ist paginiert, der Eintrag kann also fehlen - dann
 *    bleibt nur die Anzahl, und das ist ehrlicher als ein geratener Name.
 *  - Die FOLGE. Der Zustand selbst sagt dem Nutzer nichts; dass deswegen keine neuen Wecker mehr
 *    entstehen, ist die eigentliche Nachricht. Und der Zusatz "bestehende bleiben" gehoert
 *    dazu - sonst liest sich die Karte, als seien die Wecker schon weg.
 */
internal fun unavailableCalendarDetails(
    unavailableIds: Set<String>,
    namesById: Map<String, String>
): String {
    val folge = " — solange werden keine neuen Wecker angelegt (bestehende bleiben). " +
        if (unavailableIds.size == 1) {
            "Ist der Kalender dauerhaft weg, hier aus der Auswahl entfernen."
        } else {
            "Sind die Kalender dauerhaft weg, hier aus der Auswahl entfernen."
        }

    val namen = unavailableIds.mapNotNull { namesById[it] }.sorted()

    val wer = when {
        namen.size == unavailableIds.size && namen.size == 1 ->
            "⚠️ \"${namen.first()}\" ist zurzeit nicht abrufbar"
        namen.size == unavailableIds.size ->
            "⚠️ ${unavailableIds.size} Kalender sind zurzeit nicht abrufbar (${namen.joinToString(", ") { "\"$it\"" }})"
        unavailableIds.size == 1 ->
            "⚠️ Ein ausgewählter Kalender ist zurzeit nicht abrufbar"
        else ->
            "⚠️ ${unavailableIds.size} ausgewählte Kalender sind zurzeit nicht abrufbar"
    }
    return wer + folge
}

/**
 * Zeigt, ob das Geraet gerade Netz hat - mehr nicht, und das ist Absicht.
 *
 * Nur Netzstatus - die Cache-Knoepfe sind bewusst entfernt
 * (Hergang: cfalarm-ui-und-navigation/reference/ui-texte-und-layout.md).
 */
@Composable
private fun CacheStatusCard() {
    val context = LocalContext.current

    // KEIN derivedStateOf: Hier stand `remember { derivedStateOf { !isNetworkAvailable(context) } }`.
    // `derivedStateOf` invalidiert ausschliesslich, wenn ein im Block GELESENER Snapshot-State sich
    // aendert — `isNetworkAvailable()` liest aber den ConnectivityManager, keinen Snapshot-State.
    // Der Wert wurde also genau einmal berechnet und blieb fuer die gesamte Lebensdauer der
    // Composition stehen: Flugmodus an, Karte behauptet weiter "Online - Cache aktiv". In einem
    // Screen, dessen Zweck die Diagnose von "warum kam kein Wecker" ist, ist das genau in dem
    // Moment eine Falschaussage, in dem sie zaehlt.
    //
    // Bewusst der NetworkCallback statt des ON_RESUME-Musters der Nachbarkarten: Der gemeldete Fall
    // ist "Flugmodus an, WAEHREND der Tab offen ist" — ON_RESUME feuert dabei nie. Der Callback
    // deckt beides ab, deshalb bleibt es bei EINEM Mechanismus statt zwei.
    var isOffline by remember { mutableStateOf(!isNetworkAvailable(context)) }
    DisposableEffect(context) {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun refresh() {
                isOffline = !isNetworkAvailable(context)
            }

            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) = refresh()
        }
        // Der Callback ist reine Diagnose-Anzeige: schlaegt die Registrierung fehl, bleibt es beim
        // Startwert, statt den Status-Tab mitzunehmen.
        val registered = try {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            connectivityManager != null
        } catch (_: Exception) {
            false
        }
        onDispose {
            if (registered) {
                try {
                    connectivityManager?.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                    // bereits abgemeldet - nichts zu tun
                }
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isOffline) Icons.Default.CloudOff else Icons.Default.Storage,
                    // dekorativ: "Offline-Modus"/"Cache-Status" samt Erklaerzeile steht daneben
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_LARGE),
                    tint = if (isOffline)
                        MaterialTheme.colorScheme.error
                    else
                        MaterialTheme.colorScheme.success
                )
                
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (isOffline) "Keine Verbindung" else "Verbunden",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (isOffline) {
                            "Es werden gespeicherte Termine gezeigt."
                        } else {
                            "Termine können abgerufen werden."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

/**
 * PURE, TESTBAR: Zeitabstand in Worten, wie ihn die Status-Karte zeigt.
 *
 * Ausgelagert, weil dieselbe Formulierung jetzt fuer ZWEI Werte gilt (Wartungslauf und
 * Terminabruf) - zwei Kopien derselben `when`-Kette waeren die naechste Stelle, an der zwei
 * Wahrheiten auseinanderlaufen.
 *
 * Unter einer Minute "Gerade eben", sonst mit Einzahl ("Vor 1 Stunde") - bis 1.48.0 stand dort
 * nach jedem Abgleich "Vor 0 Minuten" und an den Stufengrenzen "Vor 1 Stunden".
 */
internal fun zeitAbstandInWorten(zeitpunkt: Long, jetzt: Long = System.currentTimeMillis()): String {
    if (zeitpunkt <= 0L) return "Noch nie"
    val abstand = jetzt - zeitpunkt
    return when {
        abstand < 0 -> "Unbekannt"
        abstand < TimeUnit.MINUTES.toMillis(1) -> "Gerade eben"
        abstand < TimeUnit.HOURS.toMillis(1) ->
            vorAnzahl(TimeUnit.MILLISECONDS.toMinutes(abstand), "Minute", "Minuten")
        abstand < TimeUnit.DAYS.toMillis(1) ->
            vorAnzahl(TimeUnit.MILLISECONDS.toHours(abstand), "Stunde", "Stunden")
        else ->
            vorAnzahl(TimeUnit.MILLISECONDS.toDays(abstand), "Tag", "Tagen")
    }
}

private fun vorAnzahl(anzahl: Long, einzahl: String, mehrzahl: String): String =
    "Vor $anzahl ${if (anzahl == 1L) einzahl else mehrzahl}"

/**
 * "um 14:00" fuer heute, sonst mit Datum - der Zeitpunkt liegt in der Zukunft, nie "vor X".
 * Gilt fuer BEIDE Termine der Karte "Hintergrunddienst" (Rufbereitschaft und naechster Abgleich),
 * damit sie gleich lauten.
 */
internal fun rufbereitschaftsAbfrageInWorten(
    zeitpunkt: Long,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    heute: java.time.LocalDate = java.time.LocalDate.now(zone)
): String {
    val z = java.time.Instant.ofEpochMilli(zeitpunkt).atZone(zone)
    // Geschuetztes Leerzeichen vor der Uhrzeit: bei grosser Schrift brach "um" sonst ans Zeilenende
    // und "06:53" stand allein in der naechsten Zeile.
    val uhr = z.format(DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY))
    return if (z.toLocalDate() == heute) "um\u00A0$uhr" else "am ${z.format(DateTimeFormatter.ofPattern("dd.MM.", Locale.GERMANY))} um\u00A0$uhr"
}

/** Beschriftung des 6h-Termins in der Karte "Hintergrunddienst" - die Website nennt sie gleich. */
internal const val NAECHSTER_REGELMAESSIGER_ABGLEICH = "Nächster regelmäßiger Abgleich"

/**
 * Wann CF-Alarm in den Kalender sieht - ein Satz in der Karte "Hintergrunddienst", ausfuehrlich auf
 * der Website ([HilfeThema.PROBLEME_ABGLEICH]). Die Zahlen haengen an Konstanten im Code; ein Test
 * (`WartungLaedtBeiJedemLaufTest`) gleicht sie ab, damit der Satz nicht still veraltet. "Alle 6
 * Stunden" stimmt erst, seit jeder Wartungslauf die Termine holt (1.48.0).
 *
 * "wenn du die App öffnest" NUR MIT DER SCHWELLE (Review 1.48.0): Eine Rueckkehr laedt erst, wenn
 * der letzte Blick laenger als [RUECKKEHR_FRISCH_MS] her ist - "jedes Mal" versprach einen Abgleich
 * auch nach zwei Minuten in TimeOffice, und die Website sagte es schon richtig. "Etwa 3 Stunden",
 * weil der Vorab-Abgleich ein WorkManager-Auftrag mit Netz-Bedingung ist, kein exakter Alarm.
 */
internal val ABGLEICH_RHYTHMUS_TEXT: String =
    "CF-Alarm sieht alle 6 Stunden im Hintergrund nach, an Rufbereitschafts-Tagen und ab 18 Uhr am Vortag stündlich, " +
        "etwa 3 Stunden vor jedem Wecker und wenn du die App öffnest und der letzte Blick in den " +
        "Kalender länger als ${RUECKKEHR_FRISCH_MS / 60_000} Minuten her ist."

/**
 * Der Satz unter „Rufbereitschaft: nächste Kalender-Abfrage …“ in der Karte „Hintergrunddienst“
 * (#276, SPEC E13). Die Abfrage beginnt 18:00 am Vortag ([RufbereitschaftAbfrage]-Vortagsraster, #272),
 * die Erinnerung kommt mit diesem ersten Tick ([RufVortagErinnerung], #274) - „Solange sie läuft“
 * allein stimmte seit #272 nicht mehr. Ein Test (`RufVortagTexteTest`) haelt die Zeitangaben fest.
 */
internal val RUF_ABFRAGE_HINTERGRUND_TEXT: String =
    "Ab 18 Uhr am Vortag einer Rufbereitschaft und solange sie läuft, wird stündlich nachgesehen, " +
        "ob TimeOffice einen Dienst nachgetragen hat. Um 18 Uhr erinnert dich CF-Alarm daran, " +
        "TimeOffice kurz zu öffnen."

/**
 * @param masterPausePaused KEIN Default (Anzeigepfad, Skill cfalarm-ui-und-navigation): waehrend
 *   der Pause gibt es keinen Abgleich im Hintergrund, und die Karte darf keinen ankuendigen.
 */
@Composable
private fun LastSyncCard(calendarViewModel: CalendarViewModel, masterPausePaused: Boolean) {
    val context = LocalContext.current
    var lastMaintenanceTime by remember { mutableLongStateOf(0L) }
    var letzterTerminabruf by remember { mutableStateOf(0L) }
    var naechsteRufbereitschaftsAbfrage by remember { mutableLongStateOf(0L) }
    var naechsterRegulaererLauf by remember { mutableLongStateOf(0L) }
    // Als ZUSTAND und nicht bei jeder Komposition neu gelesen: aendert sich keiner der Werte oben,
    // setzt sich die Karte sonst nie neu zusammen - "vor 5 Minuten" bliebe stehen, und ein
    // verstrichener "naechster" Termin verschwaende nicht.
    var jetzt by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            lastMaintenanceTime = AlarmMaintenanceService.getLastMaintenanceTime(context)
            letzterTerminabruf = AlarmMaintenanceService.getLastEventLoadTime(context)
            naechsteRufbereitschaftsAbfrage = RufbereitschaftAbfrage.naechsteAbfrageZeit(context)
            naechsterRegulaererLauf = AlarmMaintenanceService.naechsterRegulaererLauf(context)
            jetzt = System.currentTimeMillis()
            kotlinx.coroutines.delay(30_000)
        }
    }

    // Nur ein BEVORSTEHENDER Termin wird genannt - fehlt er oder ist er vorbei, entfaellt die
    // Zeile (WartungsKettenPlanung.anzeigeTermin). Waehrend der Master-Pause ebenso: cancelNext()
    // vergisst den Termin zwar, aber das Oeffnen der App stellt die Kette auch dann (der Lauf
    // steigt sofort aus und kappt sie wieder) - angekuendigt wird er trotzdem nicht.
    val naechsterAbgleich = if (masterPausePaused) {
        null
    } else {
        WartungsKettenPlanung.anzeigeTermin(
            gemerkterTermin = naechsterRegulaererLauf.takeIf { it > 0L },
            jetzt = jetzt
        )
    }

    val timeSinceLastMaintenance = if (lastMaintenanceTime > 0) {
        jetzt - lastMaintenanceTime
    } else {
        -1L
    }

    val terminabrufText = zeitAbstandInWorten(letzterTerminabruf, jetzt)

    // Dieselbe Formulierung wie beim Terminabruf (#132, G1-05) - nur "noch nie" heisst hier
    // ausfuehrlicher, weil es um einen Lauf geht, nicht um einen Abruf.
    val lastMaintenanceText =
        if (lastMaintenanceTime == 0L) "Noch nie ausgeführt" else zeitAbstandInWorten(lastMaintenanceTime, jetzt)

    val statusColor = when {
        lastMaintenanceTime == 0L -> MaterialTheme.colorScheme.tertiary
        timeSinceLastMaintenance < TimeUnit.HOURS.toMillis(12) -> MaterialTheme.colorScheme.primary
        timeSinceLastMaintenance < TimeUnit.HOURS.toMillis(24) -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SpacingConstants.PADDING_CARD),
            horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Refresh,
                // dekorativ: "Letzter Sync" und der Abstand in Worten stehen daneben, die
                // Warnung bei >24h zusaetzlich als eigener Text
                contentDescription = null,
                modifier = Modifier.size(SpacingConstants.ICON_SIZE_STANDARD),
                tint = statusColor
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Hintergrunddienst",
                    style = MaterialTheme.typography.titleMedium
                )

                // Zwei Werte: KEY_LAST_MAINTENANCE stempelt auch Laeufe, die vor dem Abruf
                // aussteigen (keine Auswahl, kein Netz, Token), und den Sync im Vordergrund; bis
                // 1.47 auch die, die das Lade-Gate uebersprang (Hergang:
                // cfalarm-ui-und-navigation/reference/ui-texte-und-layout.md).
                Text(
                    "Zuletzt nachgesehen: $lastMaintenanceText",
                    style = MaterialTheme.typography.bodyMedium,
                    color = statusColor
                )
                Text(
                    "Auch wenn dabei nichts zu tun war.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(SpacingConstants.SPACING_SMALL))
                Text(
                    "Termine zuletzt abgerufen: $terminabrufText",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Wann der Dienst zuletzt wirklich Termine aus dem Google Kalender geholt hat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // Die 6h-Kette bekommt hier ihre Oberflaeche: WANN sie das naechste Mal laeuft.
                // Seit das Oeffnen der App den Termin nicht mehr verschiebt, steht hier ein Wert,
                // auf den man sich verlassen kann. Formulierung wie die Rufbereitschafts-Zeile
                // darunter ("um 20:17", morgen mit Datum).
                //
                // "REGELMAESSIGER", nicht bloss "naechster" (Review 1.48.0): die Zeile kennt nur den
                // 6h-Lauf. An einem Rufbereitschafts-Tag stand sonst "Nächster Abgleich um 02:00"
                // direkt ueber "nächste Kalender-Abfrage um 21:00", und nach "TimeOffice öffnen"
                // kommen zwei Abgleiche, die diese Zeile ebenfalls nicht nennt.
                if (naechsterAbgleich != null) {
                    Spacer(Modifier.height(SpacingConstants.SPACING_SMALL))
                    Text(
                        "$NAECHSTER_REGELMAESSIGER_ABGLEICH " +
                            rufbereitschaftsAbfrageInWorten(naechsterAbgleich),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                // Die stuendliche Rufbereitschafts-Abfrage braucht eine Oberflaeche: hier steht,
                // DASS sie laeuft und wann sie das naechste Mal nachsieht. Ohne diese Zeile waere
                // "Rufbereitschaft" am Schichttyp ein Schalter, dessen Wirkung niemand ablesen kann.
                // Sie laeuft ab 18:00 am Vortag (VORTAG_AB, #272) und erinnert dann an TimeOffice
                // (RufVortagErinnerung, #274) - der Satz darunter nennt beides.
                if (naechsteRufbereitschaftsAbfrage > 0L) {
                    Spacer(Modifier.height(SpacingConstants.SPACING_SMALL))
                    Text(
                        "Rufbereitschaft: nächste Kalender-Abfrage " +
                            rufbereitschaftsAbfrageInWorten(naechsteRufbereitschaftsAbfrage),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        RUF_ABFRAGE_HINTERGRUND_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // Der Rhythmus in EINEM Satz, weil die Frage "wann sieht die App eigentlich nach?"
                // sonst nur aus vier verstreuten Mechanismen zu erschliessen ist. Jede Angabe hat
                // ihre Quelle: 6 h = WartungsKettenPlanung.INTERVALL_STUNDEN (geladen wird seit
                // 1.48.0 bei jedem Lauf), stuendlich = RufbereitschaftAbfrage.INTERVALL_MS (an
                // Rufbereitschafts-Tagen und ab VORTAG_AB = 18:00 am Vortag, #272), 3 h =
                // CalendarPreAlarmRefreshScheduler (die naechsten Wecker, Netz vorausgesetzt; nach
                // jedem Sync neu geplant, auch im Vordergrund), Oeffnen = CalendarViewModel beim
                // Zurueckkehren (RUECKKEHR_FRISCH_MS seit dem letzten Abruf). Waehrend
                // der Master-Pause gilt davon nichts - dann entfaellt der Satz; die Karte "Alles
                // pausiert" oben sagt es.
                if (!masterPausePaused) {
                    Spacer(Modifier.height(SpacingConstants.SPACING_SMALL))
                    Text(
                        ABGLEICH_RHYTHMUS_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MehrDazuKnopf(HilfeThema.PROBLEME_ABGLEICH)
                }
                if (timeSinceLastMaintenance > TimeUnit.HOURS.toMillis(24)) {
                    Text(
                        "⚠️ Langer Zeitraum - bitte prüfen",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(SpacingConstants.SPACING_SMALL))
                    SettingsLinkButton(
                        onClick = { calendarViewModel.refreshData(forceRefresh = true) },
                        text = "Jetzt synchronisieren"
                    )
                }
            }
        }
    }
}

@Composable
private fun DebugInfoCard() {
    val context = LocalContext.current
    var showEmailSuccess by remember { mutableStateOf(false) }
    var showEmailError by remember { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var deleteResultMessage by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Text(
                "Debug-Informationen",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            
            Text(
                "Was steht im Protokoll?",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Die App schreibt jeden Tag eine eigene Protokolldatei und behält sie 8 Tage, damit eine ganze Woche nachvollziehbar bleibt. Ältere Dateien löscht sie von selbst. Beim Senden werden alle vorhandenen Dateien angehängt.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Hinweis: Die Logs enthalten Diagnosedaten (Gerätemodell, App-Version, Zeitstempel, App-Ereignisse). Beim Senden öffnet sich der Teilen-Dialog – vorausgefüllt als E-Mail an cfischer@csj.de, oder du wählst eine andere App.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            
            com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogEmailUtil.getLogFileInfo(context)?.let { info ->
                HorizontalDivider()
                Text(
                    "Log-Datei:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    info,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            
            Button(
                onClick = {
                    val result = com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogEmailUtil.sendLogFileViaEmail(context)
                    if (result.isSuccess) {
                        showEmailSuccess = true
                    } else {
                        showEmailError = result.exceptionOrNull()?.message ?: "Unbekannter Fehler"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogEmailUtil.hasLogFile(context)
            ) {
                Icon(
                    imageVector = Icons.Default.Storage,
                    // dekorativ: die Knopfbeschriftung daneben sagt es bereits
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_MEDIUM)
                )
                Spacer(modifier = Modifier.width(SpacingConstants.SPACING_SMALL))
                Text("Logs an Entwickler senden")
            }
            
            if (showEmailSuccess) {
                Text(
                    "✅ E-Mail-App geöffnet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(3000)
                    showEmailSuccess = false
                }
            }

            showEmailError?.let { error ->
                Text(
                    "❌ $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(5000)
                    showEmailError = null
                }
            }

            // Button zum manuellen Aufraeumen - bewusst NICHT an den Versand oben gekoppelt
            // (siehe LogEmailUtil.deleteOldLogs-Doku): die heutige Datei bleibt garantiert
            // erhalten, unabhaengig davon, wann am Tag getippt wird.
            OutlinedButton(
                onClick = { showDeleteConfirm = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    // dekorativ: die Knopfbeschriftung daneben sagt es bereits
                    contentDescription = null,
                    modifier = Modifier.size(SpacingConstants.ICON_SIZE_MEDIUM)
                )
                Spacer(modifier = Modifier.width(SpacingConstants.SPACING_SMALL))
                Text("Alte Logs löschen")
            }

            deleteResultMessage?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(3000)
                    deleteResultMessage = null
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Alte Logs löschen?") },
            text = {
                Text("Löscht alle Log-Dateien außer der von heute. Die heutige, noch aktive Datei bleibt erhalten.")
            },
            confirmButton = {
                TextButton(onClick = {
                    val deleted = com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogEmailUtil.deleteOldLogs(context)
                    deleteResultMessage = "🗑️ $deleted Datei(en) gelöscht"
                    showDeleteConfirm = false
                }) {
                    Text("Löschen")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Abbrechen")
                }
            }
        )
    }
}

private fun isNetworkAvailable(context: Context): Boolean {
    val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    val activeNetwork = connectivityManager.activeNetwork ?: return false
    val networkCapabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false

    return networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/**
 * PURE, TESTBAR: Text der Karte "Schicht-Erkennung".
 *
 * Offline ist die Terminliste leer, und "Keine Schichten erkannt" waere eine Aussage ueber die
 * Erkennung, die niemand pruefen konnte - die Ursache steht schon in der Karte "Kalender" darueber.
 * Genannt wird deshalb, was die letzte Schichtliste wusste, und von wann sie ist (Zeitstempel mit
 * Bezug - es ist der Zeitpunkt der Liste, nicht eines Abgleichs, siehe [LetzterSchichtStand.stand]).
 * Der Zustand bleibt trotzdem NICHT gruen: geprueft ist offline nichts.
 */
internal fun schichtErkennungDetails(
    erkannt: Int,
    kalenderNichtErreichbar: Boolean,
    letzterStand: LetzterSchichtStand?,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault()
): String = when {
    erkannt > 0 -> "$erkannt Schichten erkannt"
    kalenderNichtErreichbar && letzterStand != null -> {
        val kommende = letzterStand.spans.count { it.startTime > now }
        val wann = letzterStand.stand?.let {
            " vom " + DateTimeFormatter.ofPattern(DateTimeFormats.STANDARD_DATETIME)
                .format(Instant.ofEpochMilli(it).atZone(zone))
        } ?: ""
        val bekannt = when (kommende) {
            0 -> "war keine kommende Schicht"
            1 -> "war 1 kommende Schicht"
            else -> "waren $kommende kommende Schichten"
        }
        "Ohne Verbindung nicht prüfbar. In der Schichtliste$wann $bekannt bekannt."
    }
    else -> "Keine Schichten erkannt"
}
