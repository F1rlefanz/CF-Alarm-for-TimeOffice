package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessAlarm
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.state.AppErrorState
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.SCHICHTTYPEN_ORT
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.EigeneWeckerTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.InhaltUndBedienung
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.OhneSchichtEntwurf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.OhneSchichtFormular
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.ManualAlarmUiState
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Das Blatt „Manueller Alarm“ (Umbau Etappe 6, #287, BILDSCHIRME B4m): Datum, EIN Aufklappmenü
 * „Schicht wählen ▾“ mit den Typen, deren Wecker an ist ([manuellAngebotene]), das Banner
 * „Weckzeit: HH:mm“ samt einem Satz, was der Wecker vom Typ übernimmt, und „Alarm erstellen“.
 * Das Blatt öffnet `MainContentScreen` als `ModalBottomSheet`; solange ein manueller Wecker
 * besteht, zeigt es stattdessen ihn mit „Löschen“.
 *
 * #295 (BILDSCHIRME B4e): der letzte Punkt des Menüs ist „Ohne Schicht – eigene Einstellungen“ - dann
 * zeigt das Blatt statt des Schicht-Zweigs das Formular für einen EIGENEN Wecker ([OhneSchichtFormular]).
 * Dessen Meldungen kommen aus [eigeneWecker], nicht aus [manualAlarmState]. **Solange ein manueller Wecker
 * mit Schicht besteht, bleibt es beim Aktiv-Zweig** (Festlegung des Betreuers: „wie in #287“) - dort gibt
 * es kein Menü, also auch kein „Ohne Schicht“ (Issue „spaeter“, Hergang im Abschlusskommentar von #295).
 */
@Composable
fun ManualAlarmCard(
    manualAlarmState: ManualAlarmUiState,
    onSelectDate: (LocalDate) -> Unit,
    onSelectShift: (ShiftDefinition) -> Unit,
    onCreate: () -> Unit,
    onDelete: () -> Unit,
    onClearError: () -> Unit,
    onNavigateToSettings: () -> Unit,
    eigeneWecker: EigeneWeckerUiState,
    onEigenerWeckerAnlegen: (EigenerWecker) -> Unit,
    onEigeneMeldungGesehen: () -> Unit
) {
    var showDatePicker by remember { mutableStateOf(false) }
    // „Ohne Schicht“ ist keine Schicht-Wahl, sondern eine eigene Art Wecker; beide Werte ueberleben Drehen und Dunkelmodus.
    var ohneSchicht by rememberSaveable { mutableStateOf(false) }
    var entwurf by rememberSaveable(stateSaver = OhneSchichtEntwurf.Saver) {
        mutableStateOf(OhneSchichtEntwurf.neu(LocalDateTime.now()))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            // Scrollbar und mit der Tastatur: das Formular „Ohne Schicht“ ist bei 320 dp und grosser Schrift hoeher
            // als der Bildschirm, und der Knopf darunter muss erreichbar bleiben.
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (manualAlarmState.hasActiveManualAlarm) Icons.Default.CheckCircle
                    else Icons.Default.AlarmAdd,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.primary,
                    // dekorativ: der Text daneben sagt denselben Zustand bereits
                    // ("Manueller Alarm aktiv" vs. "Manueller Alarm")
                    contentDescription = null
                )
                
                Text(
                    text = if (manualAlarmState.hasActiveManualAlarm) 
                        "Manueller Alarm aktiv" 
                    else "Manueller Alarm",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            
            if (manualAlarmState.hasActiveManualAlarm) {
                manualAlarmState.activeManualAlarm?.let { alarm ->
                    HorizontalDivider()
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = alarm.shiftName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Alarm: ${alarm.formattedTime}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        
                        Button(
                            onClick = onDelete,
                            enabled = !manualAlarmState.isDeleting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        ) {
                            if (manualAlarmState.isDeleting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("Löschen")
                            }
                        }
                    }
                }

                // AUCH HIER, nicht nur im Anlege-Zweig: die beiden wichtigsten Meldungen der Karte
                // entstehen GENAU in diesem Zustand. Der Hinweis "gestellt, aber nicht dauerhaft
                // gespeichert" wird gesetzt, nachdem der Wecker im Bestand liegt - die Karte zeigte
                // daneben unbeirrt "Manueller Alarm aktiv" mit Uhrzeit, und die Warnung war
                // unsichtbar. Dasselbe galt fuer einen fehlgeschlagenen Loeschversuch: der Wecker
                // bleibt bestehen, der Knopf federt zurueck, und niemand sagte warum.
                manualAlarmState.error?.let { error ->
                    ManualAlarmFehlerHinweis(error = error, onClearError = onClearError)
                }
            } else {
                HorizontalDivider()

                if (!ohneSchicht) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Datum:",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )

                        OutlinedButton(
                            onClick = { showDatePicker = true }
                        ) {
                            Icon(
                                Icons.Default.DateRange,
                                modifier = Modifier.size(16.dp),
                                // dekorativ: der Knopftext daneben nennt bereits das gewaehlte Datum
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(formatDate(manualAlarmState.selectedDate))
                        }
                    }
                }

                SchichtMenue(
                    angebotene = manualAlarmState.availableShifts,
                    gewaehlt = manualAlarmState.selectedShift,
                    ohneSchicht = ohneSchicht,
                    onSelectShift = { typ ->
                        ohneSchicht = false
                        onSelectShift(typ)
                    },
                    onOhneSchicht = { ohneSchicht = true }
                )

                if (ohneSchicht) {
                    OhneSchichtFormular(
                        entwurf = entwurf,
                        aendere = { umformung -> entwurf = umformung(entwurf) },
                        vorgangLaeuft = eigeneWecker.vorgangLaeuft,
                        onErstellen = { onEigenerWeckerAnlegen(entwurf.alsWecker()) },
                        meldung = {
                            // Die Meldungen des EIGENEN Vorgangs (Pause, Automatik aus, Lesefehler, gescheitertes Stellen).
                            eigeneWecker.fehler?.let { fehler ->
                                ManualAlarmFehlerHinweis(
                                    error = AppErrorState.validationError(fehler),
                                    onClearError = onEigeneMeldungGesehen
                                )
                            }
                        }
                    )
                } else {
                    manualAlarmState.selectedShift?.let { typ ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.AccessAlarm,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    // dekorativ: "Weckzeit: …" steht direkt daneben
                                    contentDescription = null
                                )
                                Text(
                                    text = ManuellerWeckerTexte.weckzeit(typ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                        Text(
                            text = ManuellerWeckerTexte.uebernahme(typ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (manualAlarmState.availableShifts.isEmpty()) {
                        KeinTypHinweis(onNavigateToSettings = onNavigateToSettings)
                    }

                    manualAlarmState.error?.let { error ->
                        ManualAlarmFehlerHinweis(error = error, onClearError = onClearError)
                    }

                    Button(
                        onClick = onCreate,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = manualAlarmState.selectedShift != null &&
                                 manualAlarmState.calculatedAlarmTime != null &&
                                 !manualAlarmState.isCreating
                    ) {
                        if (manualAlarmState.isCreating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Erstelle...")
                        } else {
                            Icon(
                                Icons.Default.AlarmAdd,
                                modifier = Modifier.size(16.dp),
                                // dekorativ: "Alarm erstellen" steht als Knopftext daneben
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Alarm erstellen")
                        }
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        DatePickerDialog(
            selectedDate = manualAlarmState.selectedDate,
            onDateSelected = { 
                onSelectDate(it)
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false }
        )
    }
}

/** Waagrechtes Innenpolster des Menueknopfs ueber die volle Breite, siehe [SchichtMenue]. */
private val BREIT_POLSTER = PaddingValues(
    horizontal = 12.dp,
    vertical = ButtonDefaults.ContentPadding.calculateTopPadding()
)

/**
 * Die Zeile „Schicht:“ mit dem EINEN Aufklappmenü (Prototyp `manuell.menue`): vor der Wahl
 * „Schicht wählen ▾“, danach „<Name> ▾“. Der Text steht links und der Knopf rechts, unter 270 dp
 * untereinander ([InhaltUndBedienung]) - ein langer Typname bricht sonst mitten im Wort.
 * Ohne angebotenen Typ ist der Knopf gesperrt; [KeinTypHinweis] sagt dann, was zu tun ist.
 */
@Composable
private fun SchichtMenue(
    angebotene: List<ShiftDefinition>,
    gewaehlt: ShiftDefinition?,
    ohneSchicht: Boolean,
    onSelectShift: (ShiftDefinition) -> Unit,
    onOhneSchicht: () -> Unit
) {
    var offen by remember { mutableStateOf(false) }

    val beschriftung: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            text = "Schicht:",
            modifier = modifier,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
    // [breit]: der Knopf fuellt die Zeile - bei „Ohne Schicht“ (langer Name), sonst quetschte `weight(1f)` die
    // Beschriftung auf Buchstabenbreite („S-c-h-i-c-h-t:“ bei 320 dp, Emulator 31.12.2026).
    // Breit auch mit kleinerem Polster: mit 24 dp je Seite stand bei 320 dp das „▾“ allein in Zeile zwei (Textknoten
    // 136 statt 68 px, Emulator 01.01.2027, UI-Bewertung B4e). Bei Schrift 1,3 reicht auch das nicht - dort haelt
    // der ausgeglichene Umbruch das „▾“ bei seinem Wort.
    val knopfUndMenue: @Composable (Boolean) -> Unit = { breit ->
        val breite = if (breit) Modifier.fillMaxWidth() else Modifier
        Box(modifier = breite) {
            // Immer bedienbar: „Ohne Schicht“ gibt es auch dann, wenn kein Typ einen Wecker hat.
            OutlinedButton(
                onClick = { offen = true },
                modifier = breite.semantics { role = Role.DropdownList },
                contentPadding = if (breit) BREIT_POLSTER else ButtonDefaults.ContentPadding
            ) {
                Text(
                    text = EigeneWeckerTexte.menueKnopf(ohneSchicht, gewaehlt),
                    style = if (breit) {
                        LocalTextStyle.current.copy(
                            lineBreak = LineBreak(
                                strategy = LineBreak.Strategy.Balanced,
                                strictness = LineBreak.Strictness.Default,
                                wordBreak = LineBreak.WordBreak.Default
                            )
                        )
                    } else {
                        LocalTextStyle.current
                    }
                )
            }
            DropdownMenu(expanded = offen, onDismissRequest = { offen = false }) {
                angebotene.forEach { typ ->
                    DropdownMenuItem(
                        text = { Text(typ.name) },
                        trailingIcon = if (!ohneSchicht && typ.id == gewaehlt?.id) {
                            { Icon(Icons.Default.Check, contentDescription = "Ausgewählt") }
                        } else {
                            null
                        },
                        onClick = {
                            onSelectShift(typ)
                            offen = false
                        }
                    )
                }
                // Der LETZTE Punkt (Festlegung des Betreuers zu #295).
                DropdownMenuItem(
                    text = { Text(EigeneWeckerTexte.MENUE_OHNE_SCHICHT) },
                    trailingIcon = if (ohneSchicht) {
                        { Icon(Icons.Default.Check, contentDescription = "Ausgewählt") }
                    } else {
                        null
                    },
                    onClick = {
                        onOhneSchicht()
                        offen = false
                    }
                )
            }
        }
    }

    if (ohneSchicht) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            beschriftung(Modifier)
            knopfUndMenue(true)
        }
    } else {
        InhaltUndBedienung(inhalt = { modifier -> beschriftung(modifier) }) { knopfUndMenue(false) }
    }
}

/** Kein Typ mit Wecker an: der Hinweis und der bestehende Weg in die Einstellungen. */
@Composable
private fun KeinTypHinweis(onNavigateToSettings: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = ManuellerWeckerTexte.KEIN_TYP,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(onClick = onNavigateToSettings) {
            Text(ManuellerWeckerTexte.ZU_EINSTELLUNGEN)
        }
    }
}

/**
 * Die Texte des Blatts als reine Funktionen: eine Compose-Oberfläche lässt sich in diesem Modul
 * nicht rendern, aber was sie SAGT, schon prüfen (`ManuellerWeckerAuswahlTest`).
 */
internal object ManuellerWeckerTexte {
    const val SCHICHT_WAEHLEN = "Schicht wählen"

    /** Gilt auch, wenn es Typen gibt, aber keiner einen eingeschalteten Wecker hat. */
    const val KEIN_TYP =
        "Kein Schichttyp hat einen eingeschalteten Wecker. Lege einen Typ an oder schalte seinen " +
            "Wecker ein – das geht $SCHICHTTYPEN_ORT."

    const val ZU_EINSTELLUNGEN = "Zu Einstellungen"

    fun menueKnopf(gewaehlt: ShiftDefinition?): String = "${gewaehlt?.name ?: SCHICHT_WAEHLEN} ▾"

    fun weckzeit(typ: ShiftDefinition): String = "Weckzeit: ${typ.getAlarmTimeFormatted()}"

    /**
     * EIN Satz unter dem Banner: was der manuelle Wecker vom Typ übernimmt - und nur, was belegt ist.
     *
     * - Die Weckzeit immer.
     * - Das Licht, wenn der Typ eine eingeschaltete Lichtregel trägt: der `AlarmReceiver` ordnet
     *   „<Typ> (Manuell)“ über `reinerSchichtname` dem Typ zu (`ManuellerWeckerLichtTest`).
     * - Dimmen und „Nicht stören“ NICHT: beides rechnet über Kalendereinträge (Dienstzeit-Spannen),
     *   und ein manueller Wecker hat keinen. Der Satz sagt das nur, wenn der Typ etwas davon hat -
     *   sonst behauptete er eine Einstellung, die es nicht gibt. Bewusst NICHT „gelten nur an Tagen
     *   mit Kalendereintrag“ (so stand es als Beispiel im Issue): steht „Ohne Kalendereintrag“ auf
     *   „Wie <Typ>“, dimmt der Typ auch an leeren Tagen (Prüfer #287, `TypDimmQuelle.festeZeile`).
     *   Und bewusst auch nicht „richten sich nach dem Kalender, nicht nach diesem Wecker“: der
     *   Wecker kann ein Fenster beenden („Schon beim Wecker enden“) und stößt Dimmer und DND neu an.
     *   Der Satz sagt nur, was der manuelle Wecker NICHT mitbringt: die Fenster und den DND-Schalter.
     *
     * Dass der Wecker immer klingelt (auch bei einem stummen Typ), steht bewusst NICHT hier: der
     * Satz nennt, was übernommen wird, und das Klingeln ist keine Übernahme.
     */
    fun uebernahme(typ: ShiftDefinition): String {
        val licht = if (typ.licht.regeln.any { it.enabled }) " und das Licht" else ""
        val satz = "Übernimmt die Weckzeit$licht von „${typ.name}“."
        val dimmtOderStoert = (typ.dimmen.an && typ.dimmen.fenster.isNotEmpty()) ||
            typ.nichtStoeren.solangeGedimmt || typ.nichtStoeren.waehrendEintrag
        return if (dimmtOderStoert) {
            "$satz Dimm-Fenster und „Nicht stören“ des Typs bringt dieser Wecker nicht mit."
        } else {
            satz
        }
    }
}

/**
 * Der Fehlerteil der Karte - EINE Darstellung fuer BEIDE Zustaende.
 *
 * Bewusst ausgelagert statt zweimal geschrieben: solange der Block nur im Anlege-Zweig stand, war
 * jede Meldung unsichtbar, die entsteht, waehrend ein manueller Wecker existiert. Wer ihn kopiert,
 * baut die Falle in neuer Form nach.
 */
@Composable
private fun ManualAlarmFehlerHinweis(
    error: AppErrorState,
    onClearError: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = error.error ?: "Unbekannter Fehler",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onClearError,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    contentDescription = "Fehler schließen"
                )
            }
        }
    }
}

@Composable
private fun formatDate(date: LocalDate): String {
    val today = LocalDate.now()
    return when {
        date.isEqual(today) -> "Heute"
        date.isEqual(today.plusDays(1)) -> "Morgen"
        // ANZEIGE-Formate (nicht Persistenz/ID) - Werte unveraendert, siehe DateTimeFormats
        date.year == today.year -> date.format(DateTimeFormatter.ofPattern(DateTimeFormats.DATE_SHORT))
        else -> date.format(DateTimeFormatter.ofPattern(DateTimeFormats.DATE_ONLY))
    }
}
