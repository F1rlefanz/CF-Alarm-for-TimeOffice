package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.GeklingelteWeckzeiten
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.ProbeZustand
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.WecktonAnstieg
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Tagesband
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.rememberWeckerStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.DIENST_FAELLT_AUS_KNOPF
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.DienstFaelltAusDialog
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.KlangKarte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.KopfKarte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.ListenUeberschrift
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.EigeneWeckerKarteInhalt
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.MANUELLER_WECKER_KNOPF
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.RundKnopf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.TagKarte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.TagesAktionen
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.WECKER_BEREICHE
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.WeckerBereich
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.WeckerZustand
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.alsSkipLage
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.konfliktTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.leerzustandText
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.nichtWeckenHinweis
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.tagAufgeklappt
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.tagesCodes
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.spannenFuerTagesliste
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.tagesbandKopf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.weckerZustand
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.zustandsHinweisText
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.warning
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.AlarmSkipUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.AlarmUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.SchichtWirkung
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.ShiftUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.TagFreigabeUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.TagesbandQuellen
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerTag
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.baenderFuerTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.baueWeckerTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.sichtbarerFreigabeHinweis
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Beschreibung des Schalters im Normalfall - beschreibt, was ein Umlegen wirklich tut. */
internal const val AUTO_ALARM_BESCHREIBUNG_NORMAL: String =
    "Deaktivieren löscht sofort alle bereits gesetzten Wecker. Aktivieren erstellt sie aus dem " +
        "letzten bekannten Kalenderstand neu."

/**
 * Beschreibung waehrend der Master-Pause.
 *
 * WARUM SIE SEIN MUSS: Der Satz oben ist in diesem Zustand schlicht FALSCH - geloescht sind die
 * Wecker laengst, und "Aktivieren erstellt sie neu" verspricht etwas, das der Master-Pause-
 * Backstop in `syncAlarms()` sofort abweist. Der Schalter selbst steht dabei weiter auf AN
 * (die Pause ruehrt `autoAlarmEnabled` bewusst nicht an), behauptet also von sich aus das
 * Gegenteil der Lage. Deshalb: Ursache, Folge und der Weg zurueck - und der Schalter wird
 * gesperrt (siehe [autoAlarmSchalterBedienbar]), damit hier kein Zustand bedienbar aussieht,
 * der gerade keine Wirkung hat.
 */
internal const val AUTO_ALARM_BESCHREIBUNG_PAUSIERT: String =
    "Ohne Wirkung, solange alles pausiert ist: es sind bereits alle Wecker gelöscht, und es wird " +
        "keiner neu gestellt."

/** PURE, TESTBAR: welcher der beiden Beschreibungstexte unter dem Schalter steht. */
internal fun autoAlarmBeschreibung(masterPausePaused: Boolean): String =
    if (masterPausePaused) AUTO_ALARM_BESCHREIBUNG_PAUSIERT else AUTO_ALARM_BESCHREIBUNG_NORMAL

/**
 * PURE, TESTBAR: darf der Schalter "Automatische Alarme" bedient werden?
 *
 * Zwei voneinander unabhaengige Gruende, ihn zu sperren - und in BEIDEN Faellen steht das WARUM
 * daneben (Beschreibungstext bzw. der Ladezustand), sonst waere es nur ein toter Schalter:
 *  - `shiftConfigGeladen == false`: kurzes Fenster beim Kaltstart, der Tap wuerde wortlos
 *    verpuffen (`onUpdateShiftConfig` wird nie erreicht).
 *  - `masterPausePaused == true`: der Schalter haette keine sichtbare Wirkung.
 */
internal fun autoAlarmSchalterBedienbar(
    shiftConfigGeladen: Boolean,
    masterPausePaused: Boolean
): Boolean = shiftConfigGeladen && !masterPausePaused

/**
 * Der Bereich „Wecker“ (Issue #139, Umbau Etappe 6 / #284).
 *
 * REIHENFOLGE: Zustandshinweis (hoechstens einer) und Meldungen, dann die Bereiche in der
 * Reihenfolge von [WECKER_BEREICHE]: Karte „Manueller Wecker“ -> „Dienst fällt aus“ -> „Wie der
 * Wecker klingt“ -> „Automatische Alarme“ -> Abschnitt „Gestellte Wecker“. Zuerst stehen die Dinge,
 * die man TUT (je ein runder Knopf), zuletzt die Liste dessen, was gestellt ist. Die Schichttypen
 * sind Einrichtung und stehen seit #139 in den Einstellungen.
 *
 * Die Liste ist eine `Column` mit `key(datum)` statt einer `LazyColumn`: sie steht in einer
 * scrollenden Spalte (eine `LazyColumn` darin bekaeme unendliche Hoehe), und mehr als die Tage der
 * Kalender-Vorausschau werden es nie.
 *
 * @param masterPausePaused bewusst OHNE Default (Anzeigepfad, Skill cfalarm-ui-und-navigation).
 * @param wirkungen Schichtname -> Wirkung, aus `ShiftViewModel.schichtFolgen` (siehe
 *   `weckerWirkungen`).
 */
@Composable
fun WeckerTabContent(
    shiftState: ShiftUiState,
    alarmState: AlarmUiState,
    skipState: AlarmSkipUiState,
    tagFreigabeState: TagFreigabeUiState,
    wirkungen: Map<String, SchichtWirkung>,
    /**
     * Die Quellen der Tagesbänder (`ShiftViewModel.tagesbandQuellen`); `null` = noch nicht gelesen. Bewusst OHNE Default:
     * ein vergessener Aufrufer zeigte still „keine Bänder“.
     */
    tagesbandQuellen: TagesbandQuellen?,
    vorausschauTage: Int,
    /** Die Termine, die die App geladen hat - nur gelesen, für die Codes in „Dienst fällt aus“. */
    kalenderEintraege: List<CalendarEvent>,
    snoozeMinutes: Int,
    wecktonAnstieg: WecktonAnstieg,
    probeZustand: ProbeZustand,
    masterPausePaused: Boolean,
    onUpdateShiftConfig: (ShiftConfig) -> Unit,
    onResumeMasterPause: () -> Unit,
    /** „Nicht wecken“ - mit dem Weckzeitpunkt der Zeile, die der Nutzer gesehen hat. */
    onSkipNextAlarm: (angezeigtesZiel: Long) -> Unit,
    /** „Doch wecken“. */
    onCancelSkip: () -> Unit,
    /** #142 „Dienst fällt aus“ für einen Zeitraum - auch für einen einzelnen Tag (der Monatskalender, #288). */
    onZeitraumFreigeben: (von: LocalDate, bis: LocalDate) -> Unit,
    /** „Zurücknehmen“. */
    onFreigabeZuruecknehmen: (LocalDate) -> Unit,
    onSnoozeMinutesChange: (Int) -> Unit,
    onAnstiegAktivChange: (Boolean) -> Unit,
    onAnstiegSekundenChange: (Int) -> Unit,
    onAnstiegStartProzentChange: (Int) -> Unit,
    onProbeStart: () -> Unit,
    onProbeStopp: () -> Unit,
    /** Der runde Knopf der Karte „Manueller Wecker“: dasselbe Blatt wie „Manueller Alarm“ der Übersicht. */
    onManuellerWecker: () -> Unit,
    /**
     * Die eigenen Wecker (#295): die Liste in der Karte „Manueller Wecker“. Bewusst OHNE Default (Anzeigepfad): ein
     * vergessener Aufrufer zeigte still „keine eigenen Wecker“ - auch bei unlesbarem Bestand.
     */
    eigeneWecker: EigeneWeckerUiState,
    onEigenerWeckerAktiv: (id: String, aktiv: Boolean) -> Unit,
    onEigenerWeckerLoeschen: (id: String) -> Unit,
    /** Tipp auf eine Zeile der Liste: die Seite des Weckers (#296). Ohne Default (Anzeigepfad). */
    onEigenerWeckerOeffnen: (id: String) -> Unit,
    onEigeneMeldungGesehen: () -> Unit,
    /**
     * „Typ „<Name>“ einstellen" im aufgeklappten Tag (#290): die Typ-Seite dieses Typs. Zurück führt über die Typ-Liste
     * in diesen Bereich (`returnToTab`, wie aus dem Hue-Bereich).
     */
    onShowTypSeite: (typId: String) -> Unit,
    /** Dasselbe für die feste Zeile „Ohne Kalendereintrag“ (freigegebener Tag, Tag ohne Eintrag). */
    onShowOhneEintragSeite: () -> Unit
) {
    val zone = ZoneId.systemDefault()
    val skipLage = skipState.alsSkipLage()
    // Die Liste rechnet bei jeder Aenderung ihrer Eingaben neu - mit der Uhr von DIESEM Moment.
    // Einen Ticker gibt es nicht. Ein Wecker, der klingelt und beendet wird, aendert den Bestand
    // nicht; deshalb zwei weitere Schluessel:
    // - nextRingingAlarmTriggerTime: lehnt AlarmViewModel.skipNextAlarm() ein veraltetes Ziel ab,
    //   erneuert es genau dieses Feld (der Bestand bleibt derselbe). Ohne den Schluessel blieb die
    //   Zeile mit „Nicht wecken“ am verstrichenen Wecker stehen, jeder Tipp wurde erneut abgelehnt,
    //   und der Hinweis „Die Liste zeigt jetzt den nächsten Wecker“ stimmte nicht.
    // - rememberWeckerStand(): wer nach dem Wecken in die App zurueckkehrt, sieht frisch
    //   gerechnet; dazu EIN Tick nach der naechsten Weckzeit bzw. dem Ende eines Schlummerns, und
    //   der Snooze-Merker fuer die Zeile „schlummert“.
    // Was dazwischen veralten kann, faengt die Ziel-Nachrechnung in skipNextAlarm() ab (die Zeile
    // reicht ihren Weckzeitpunkt mit).
    val stand = rememberWeckerStand(alarmState.activeAlarms, alarmState.nextRingingAlarmTriggerTime)
    val config = shiftState.currentShiftConfig
    val zustand = weckerZustand(masterPausePaused, config?.autoAlarmEnabled)
    // Die Dienste aus dem Schichtspannen-Bestand - dieselbe Quelle wie die Karte „Nächste
    // Schicht“ offline (`ShiftViewModel` liest ihn bei jeder Kalender-Emission, nur im
    // Vordergrund). Ohne sie verlor ein Tag nach „Nicht wecken“ und nach dem Klingeln seinen Dienst.
    val spannen = spannenFuerTagesliste(zustand, shiftState.letzterSchichtStand)
    val tage = remember(
        alarmState.activeAlarms,
        spannen,
        alarmState.nextRingingAlarmTriggerTime,
        // #142: beide Quellen, nicht nur ihre Vereinigung - das Etikett haengt an der Quelle.
        tagFreigabeState.quellen,
        skipLage,
        wirkungen,
        stand
    ) {
        baueWeckerTage(
            alarme = alarmState.activeAlarms,
            spannen = spannen,
            freigaben = tagFreigabeState.quellen,
            skip = skipLage,
            schlummern = stand.schlummern,
            jetzt = maxOf(stand.jetzt, System.currentTimeMillis()),
            zone = zone,
            wirkungen = wirkungen
        )
    }
    val heute = LocalDate.now(zone)
    // Die Tagesbaender (#289): EIN Lauf ueber alle Tage der Liste, abseits des Hauptthreads (Resolver und
    // Lichtrechnung). Solange nichts gerechnet ist - Quellen noch nicht gelesen, Rechnung laeuft - steht KEIN Band
    // (nie ein leeres, das „es passiert nichts“ behauptete). Bei Pause oder ausgeschalteter Automatik auch keins:
    // dort wirkt weder Dimmer noch „Nicht stören“ (Backstops), und die Rechnung kennt diese Zustaende nicht.
    val context = LocalContext.current
    val geklingelteWeckzeiten = remember(stand, alarmState.activeAlarms) { GeklingelteWeckzeiten.lies(context) }
    val baender by produceState<Map<LocalDate, Tagesband>?>(
        initialValue = null,
        tagesbandQuellen, tage, tagFreigabeState.quellen, geklingelteWeckzeiten, zustand
    ) {
        value = if (tagesbandQuellen == null || zustand != null) {
            null
        } else {
            val eingabe = tagesbandQuellen.alsEingabe(zone, tagFreigabeState.quellen.alle, geklingelteWeckzeiten)
            withContext(Dispatchers.Default) { baenderFuerTage(tage.map { it.datum }, eingabe) }
        }
    }
    // Der Kalender-Code je Tag (#288): ein Tag ohne geladenen Termin hat keinen („nichts geladen“, nicht „frei“).
    val definitionen = config?.definitions.orEmpty()
    val codes = remember(kalenderEintraege, definitionen) { tagesCodes(kalenderEintraege, definitionen) }
    // Beide Vorgaenge teilen sich im ViewModel EINE Wiedereintrittssperre (`skipVorgangLaeuft`):
    // waehrend einer laeuft, kehrt jeder Tap wortlos zurueck. Also sind waehrenddessen ALLE
    // Knoepfe gesperrt, nicht nur der des laufenden Vorgangs.
    val gesperrt = skipState.isLoading || tagFreigabeState.isLoading
    // #142: der Zeitraum-Dialog - offen oder zu; er ueberlebt das Drehen. Er oeffnet immer leer (der erste Tipp ist der
    // Beginn): einen Beginn vorzuwaehlen gab es nur ueber „Mehrere Tage …“ im Blatt des Tages, das seit #290 entfallen ist.
    var zeitraumOffen by rememberSaveable { mutableStateOf(false) }
    val aktionen = TagesAktionen(
        gesperrt = gesperrt,
        skipLaeuft = skipState.isLoading,
        onNichtWecken = onSkipNextAlarm,
        onDochWecken = onCancelSkip,
        onZuruecknehmen = onFreigabeZuruecknehmen
    )

    // Der aufgeklappte Tag als Epochentag (#290): ein LocalDate laesst sich nicht im Bundle sichern, und der Epochentag
    // ueberlebt Drehen und Dunkelmodus. Hoechstens EIN Tag ist offen, anfangs keiner.
    var offenerTag by rememberSaveable { mutableStateOf<Long?>(null) }
    // Es gibt KEINEN Aufraeumer fuer einen Tag, der aus der Liste verschwindet: waehrend eines Abgleichs fehlt ein Tag
    // kurz (Wecker geloescht, neu gestellt), und ein Aufraeumer schloss dann die Karte unter dem Finger - ebenso direkt
    // nach dem Drehen, solange die Liste noch leer ist. Ein veralteter Epochentag trifft keine Karte und schadet nicht.

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(SpacingConstants.PADDING_SCREEN_HORIZONTAL),
        verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_MEDIUM)
    ) {
        zustand?.let {
            ZustandsHinweis(
                zustand = it,
                onHandlung = when (it) {
                    WeckerZustand.MASTER_PAUSE -> onResumeMasterPause
                    // Der Hinweis entsteht nur bei geladener Konfiguration (weckerZustand).
                    WeckerZustand.AUTOMATIK_AUS -> {
                        { if (config != null) onUpdateShiftConfig(config.copy(autoAlarmEnabled = true)) }
                    }
                }
            )
        }

        // Ausgang des letzten Vorgangs, sofern er nicht einfach aufging. Steht AUSSERHALB der
        // Liste: nach einem „Nicht wecken“ oder „Dienst fällt aus“ kann es den Tag, an dem
        // getippt wurde, nicht mehr geben - die Meldung verschwaende mit ihm.
        skipState.restoreNotice?.let { meldung ->
            Text(
                meldung,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.warning
            )
        }
        // #142: eine Erfolgsmeldung ist keine Warnung und gilt nur, solange ihr Zeitraum laeuft.
        sichtbarerFreigabeHinweis(
            tagFreigabeState.hinweis,
            tagFreigabeState.hinweisErfolgBis,
            LocalDate.now(),
            aufUebersicht = false
        )?.let { meldung ->
            Text(
                meldung,
                style = MaterialTheme.typography.bodyMedium,
                color = if (tagFreigabeState.hinweisErfolgBis != null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.warning
                }
            )
        }

        // Die Reihenfolge ist die Liste, nicht dieser Block: wer umsortiert, aendert WECKER_BEREICHE.
        WECKER_BEREICHE.forEach { bereich ->
            key(bereich) {
                when (bereich) {
                    WeckerBereich.MANUELLER_WECKER -> KopfKarte(
                        bereich = bereich,
                        bedienung = {
                            RundKnopf(
                                symbol = Icons.Filled.AlarmAdd,
                                beschreibung = MANUELLER_WECKER_KNOPF,
                                onClick = onManuellerWecker
                            )
                        }
                    ) {
                        EigeneWeckerKarteInhalt(
                            zustand = eigeneWecker,
                            onAktiv = onEigenerWeckerAktiv,
                            onLoeschen = onEigenerWeckerLoeschen,
                            onOeffnen = onEigenerWeckerOeffnen,
                            onMeldungGesehen = onEigeneMeldungGesehen
                        )
                    }
                    WeckerBereich.DIENST_FAELLT_AUS -> KopfKarte(
                        bereich = bereich,
                        bedienung = {
                            // Oeffnet den Zeitraum-Dialog ohne Beginn (der erste Tipp ist der Beginn);
                            // gesperrt wie jeder Knopf der Karten, solange ein Vorgang laeuft (siehe
                            // `gesperrt`). Auch ein einzelner Tag wird hier freigegeben.
                            RundKnopf(
                                symbol = Icons.Filled.EventBusy,
                                beschreibung = DIENST_FAELLT_AUS_KNOPF,
                                onClick = { zeitraumOffen = true },
                                enabled = !gesperrt
                            )
                        }
                    )
                    WeckerBereich.KLANG -> KlangKarte(
                        snoozeMinutes = snoozeMinutes,
                        wecktonAnstieg = wecktonAnstieg,
                        probeZustand = probeZustand,
                        onSnoozeMinutesChange = onSnoozeMinutesChange,
                        onAnstiegAktivChange = onAnstiegAktivChange,
                        onAnstiegSekundenChange = onAnstiegSekundenChange,
                        onAnstiegStartProzentChange = onAnstiegStartProzentChange,
                        onProbeStart = onProbeStart,
                        onProbeStopp = onProbeStopp
                    )
                    WeckerBereich.AUTOMATISCHE_ALARME -> AutomatikKarte(
                        shiftState = shiftState,
                        masterPausePaused = masterPausePaused,
                        onUpdateShiftConfig = onUpdateShiftConfig
                    )
                    WeckerBereich.GESTELLTE_WECKER -> GestellteWecker(
                        tage = tage,
                        heute = heute,
                        aktionen = aktionen,
                        zustand = zustand,
                        config = config,
                        codes = codes,
                        baender = baender,
                        vorausschauTage = vorausschauTage,
                        offenerTag = offenerTag,
                        onUmschalten = { tag ->
                            val epochentag = tag.toEpochDay()
                            offenerTag = if (offenerTag == epochentag) null else epochentag
                        },
                        onShowTypSeite = onShowTypSeite,
                        onShowOhneEintragSeite = onShowOhneEintragSeite
                    )
                }
            }
        }
    }

    if (zeitraumOffen) {
        DienstFaelltAusDialog(
            beginn = null,
            heute = heute,
            codes = codes,
            onFreigeben = { von, bis ->
                zeitraumOffen = false
                onZeitraumFreigeben(von, bis)
            },
            onAbbrechen = { zeitraumOffen = false }
        )
    }
}

/**
 * Ein Zustand, der die App dauerhaft nicht wecken laesst, steht OBEN - dort, wo der Nutzer
 * nachsieht, nicht nur an seinem Schalter weiter unten. Mit Handlung, damit der Weg zurueck nicht
 * erst gesucht werden muss. Additiv gezeigt (Rand + Farbe), nie per `surfaceVariant`.
 */
@Composable
private fun ZustandsHinweis(zustand: WeckerZustand, onHandlung: () -> Unit) {
    val text = zustandsHinweisText(zustand)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.warning)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            Text(
                text.titel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.warning
            )
            Text(text.text, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onHandlung) { Text(text.handlung) }
        }
    }
}

/**
 * Der Abschnitt „Gestellte Wecker“: die Liste der Tage (Leerzustand sagt, WARUM sie leer ist) und
 * darunter der Satz zu „Nicht wecken“, nur in dem Zustand, den er beschreibt.
 */
@Composable
private fun GestellteWecker(
    tage: List<WeckerTag>,
    heute: LocalDate,
    aktionen: TagesAktionen,
    zustand: WeckerZustand?,
    config: ShiftConfig?,
    codes: Map<LocalDate, String>,
    baender: Map<LocalDate, Tagesband>?,
    vorausschauTage: Int,
    offenerTag: Long?,
    onUmschalten: (LocalDate) -> Unit,
    onShowTypSeite: (typId: String) -> Unit,
    onShowOhneEintragSeite: () -> Unit
) {
    ListenUeberschrift(WeckerBereich.GESTELLTE_WECKER.titel)
    val konflikte = remember(tage, baender) { baender?.let { konfliktTexte(tage.map { t -> t.datum }, it) }.orEmpty() }

    if (tage.isEmpty()) {
        Text(
            leerzustandText(zustand, vorausschauTage),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        tage.forEach { tag ->
            key(tag.datum) {
                TagKarte(
                    tag = tag,
                    heute = heute,
                    kopf = tagesbandKopf(tag, codes[tag.datum], config),
                    band = baender?.get(tag.datum),
                    konflikt = konflikte[tag.datum],
                    aufgeklappt = tagAufgeklappt(tag, baender?.get(tag.datum), config),
                    offen = offenerTag == tag.datum.toEpochDay(),
                    aktionen = aktionen,
                    onUmschalten = { onUmschalten(tag.datum) },
                    onTypOeffnen = { typId -> if (typId != null) onShowTypSeite(typId) else onShowOhneEintragSeite() }
                )
            }
        }
    }

    nichtWeckenHinweis(tage)?.let { satz ->
        Text(
            satz,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Die Karte „Automatische Alarme“: Titel, Untertitel „Wecker nach Dienstplan stellen“ und der
 * Schalter rechts, darunter die Beschreibung - mit beiden Sperrgruenden.
 */
@Composable
private fun AutomatikKarte(
    shiftState: ShiftUiState,
    masterPausePaused: Boolean,
    onUpdateShiftConfig: (ShiftConfig) -> Unit
) {
    KopfKarte(
        bereich = WeckerBereich.AUTOMATISCHE_ALARME,
        bedienung = {
            Switch(
                checked = shiftState.currentShiftConfig?.autoAlarmEnabled ?: false,
                onCheckedChange = { enabled ->
                    shiftState.currentShiftConfig?.let { config ->
                        onUpdateShiftConfig(config.copy(autoAlarmEnabled = enabled))
                    }
                },
                // Zwei Sperrgruende, beide mit sichtbarer Begruendung daneben - siehe
                // autoAlarmSchalterBedienbar().
                enabled = autoAlarmSchalterBedienbar(
                    shiftConfigGeladen = shiftState.currentShiftConfig != null,
                    masterPausePaused = masterPausePaused
                )
            )
        }
    ) {
        Text(
            autoAlarmBeschreibung(masterPausePaused),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = SpacingConstants.SPACING_SMALL)
        )
    }
}
