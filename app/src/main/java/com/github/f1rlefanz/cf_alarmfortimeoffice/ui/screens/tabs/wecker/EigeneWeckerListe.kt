package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.CompactOutlinedButton
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.DatePickerDialog
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.ManuellerWeckerTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.SwitchRow
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.dimmer.ZeitKnopf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.dimmer.pickTime
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.ShiftDefinitionTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.warning
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.text.kurzesDatum
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerListe
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/*
 * Umbau Etappe 6 (#295, SPEC E12, Entscheidung des Eigentuemers in #153): das Blatt „Manueller
 * Alarm“ mit „Ohne Schicht – eigene Einstellungen“ und die Liste der eigenen Wecker in der Karte
 * „Manueller Wecker“ (BILDSCHIRME B4e). Alles, was ein Satz oder eine Entscheidung ist, steht als
 * reine Funktion in [EigeneWeckerTexte] - eine Compose-Oberflaeche laesst sich in diesem Modul
 * nicht rendern, aber was sie SAGT, schon pruefen (`EigeneWeckerTexteTest`).
 */

/** Die Texte und reinen Entscheidungen des Blatts und der Liste. */
internal object EigeneWeckerTexte {
    const val MENUE_OHNE_SCHICHT = "Ohne Schicht – eigene Einstellungen"
    const val NAME = "Name:"
    const val EINMALIG = "Einmalig"
    const val WIEDERKEHREND = "Wiederkehrend"
    const val DATUM = "Datum:"
    const val WECKZEIT = "Weckzeit:"
    const val ERSTELLEN = "Alarm erstellen"
    const val LOESCHEN = "Löschen"
    const val ABBRECHEN = "Abbrechen"

    /** Erklaert den gesperrten Knopf „Alarm erstellen“ - liest dieselbe Groesse wie er ([OhneSchichtEntwurf.vollstaendig]). */
    const val WOCHENTAG_FEHLT = "Wähle mindestens einen Wochentag."

    /**
     * Der Satz an der Karte, wenn der gespeicherte Bestand unlesbar ist (#291, Frage 3). **Unlesbar ist nicht
     * leer:** der Abgleich ist angehalten, die gespeicherten Wecker werden nicht gestellt - eine leere Karte
     * behauptete das Gegenteil (Muster #305).
     */
    const val NICHT_LESBAR = "Eigene Wecker nicht lesbar – sie werden gerade nicht gestellt."

    const val LOESCHEN_TEXT = "Der Wecker wird nicht mehr gestellt."

    /**
     * Das sichtbare Wort an der Zeile (#296): ein Tipp auf Name und Zeit oeffnet die Seite des Weckers. Ein blosses
     * Symbol koennte nicht sagen, WAS es tut; der Schalter und „Löschen“ bleiben eigene Ziele.
     */
    const val EINSTELLEN = "Einstellen"

    /** Feste Kuerzel - nicht `getDisplayName`, das je nach Sprachdaten „Mo.“ liefern kann. */
    val WOCHENTAGE: List<Pair<DayOfWeek, String>> = listOf(
        DayOfWeek.MONDAY to "Mo",
        DayOfWeek.TUESDAY to "Di",
        DayOfWeek.WEDNESDAY to "Mi",
        DayOfWeek.THURSDAY to "Do",
        DayOfWeek.FRIDAY to "Fr",
        DayOfWeek.SATURDAY to "Sa",
        DayOfWeek.SUNDAY to "So"
    )

    private val KUERZEL: Map<DayOfWeek, String> = WOCHENTAGE.toMap()

    /** Der Knopf des Aufklappmenues: vor der Wahl „Schicht wählen ▾“, bei „Ohne Schicht“ dessen Name. */
    fun menueKnopf(ohneSchicht: Boolean, gewaehlt: ShiftDefinition?): String =
        if (ohneSchicht) "$MENUE_OHNE_SCHICHT ▾" else ManuellerWeckerTexte.menueKnopf(gewaehlt)

    /** „Mo, Mi, Fr“ (Mo bis So, nie in Speicherreihenfolge) bzw. „einmalig Di 05.01.“. */
    fun tageText(wecker: EigenerWecker): String =
        wecker.datum?.let { "einmalig ${kurzesDatum(it)}" }
            ?: WOCHENTAGE.filter { (tag, _) -> tag in wecker.wochentage }.joinToString(", ") { it.second }

    /** Zweite Zeile einer Listenzeile: „06:30 · Mo, Mi, Fr“. */
    fun zeitUndTage(wecker: EigenerWecker): String = "${uhrzeit(wecker.weckzeit)} · ${tageText(wecker)}"

    /** Die Meldung nach dem Stellen: „Eigener Wecker gestellt: Mo, Mi, Fr 06:30“. */
    fun gestellt(wecker: EigenerWecker): String =
        "Eigener Wecker gestellt: ${tageText(wecker)} ${uhrzeit(wecker.weckzeit)}"

    fun loeschenFrage(wecker: EigenerWecker): String = "„${wecker.name}“ löschen?"

    /** Was die Karte aus dem Ladezustand der Liste zeigt - [listenAnzeige]. */
    data class ListenAnzeige(val satz: String?, val zeilen: List<EigenerWecker>)

    /**
     * Vier Faelle: `Laedt` und `VorDerEntsperrung` zeigen nichts (vor der Entsperrung gibt es keinen
     * Satz, der Bestand ist noch nicht lesbar), eine leere Liste auch nichts („Leer: keine Liste“),
     * `Unlesbar` den Satz [NICHT_LESBAR] - und der gilt auch dort, wo sonst „leer“ gaelte.
     */
    fun listenAnzeige(liste: EigeneWeckerListe): ListenAnzeige = when (liste) {
        is EigeneWeckerListe.Geladen -> ListenAnzeige(null, liste.wecker)
        is EigeneWeckerListe.Unlesbar -> ListenAnzeige(NICHT_LESBAR, emptyList())
        EigeneWeckerListe.Laedt, EigeneWeckerListe.VorDerEntsperrung -> ListenAnzeige(null, emptyList())
    }
}

/** Wie ein „Alarm erstellen“ aus dem Blatt endete. */
internal sealed interface AnlegeAusgang {
    /** Ein anderer Vorgang lief noch - nichts geschah. */
    data object Abgewiesen : AnlegeAusgang

    /** Der Grund steht in `EigeneWeckerUiState.fehler`, das Blatt bleibt offen. */
    data class Fehler(val meldung: String) : AnlegeAusgang

    /** Angelegt; [meldung] ist der Satz fuer die Anzeige. */
    data class Gestellt(val meldung: String) : AnlegeAusgang
}

/**
 * Startet das Anlegen und wartet, bis der Vorgang endet. `EigeneWeckerViewModel.anlegen` liefert nur
 * „angenommen“; ob es gelang, steht danach im Zustand: `fehler == null`. Wer `vorgangLaeuft` erst
 * NACH dem Start abfragt, sieht den Vorgang auch dann, wenn er schon vorbei ist (dann ist der Zustand
 * der Endstand) - kein verpasster Wechsel.
 *
 * Ein `hinweis` ersetzt „gestellt“: er sagt, dass der Wecker erst SPAETER gestellt wird.
 */
internal suspend fun anlegenUndWarte(
    zustand: StateFlow<EigeneWeckerUiState>,
    wecker: EigenerWecker,
    starte: (EigenerWecker) -> Boolean
): AnlegeAusgang {
    if (!starte(wecker)) return AnlegeAusgang.Abgewiesen
    val ende = zustand.first { !it.vorgangLaeuft }
    return when {
        ende.fehler != null -> AnlegeAusgang.Fehler(ende.fehler)
        else -> AnlegeAusgang.Gestellt(ende.hinweis ?: EigeneWeckerTexte.gestellt(wecker))
    }
}

/**
 * Der Entwurf des Blatts bei „Ohne Schicht“. EIN Wert mit [Saver], damit er Drehen, Dunkelmodus und
 * Schriftgroesse ueberlebt (Skill cfalarm-ui-und-navigation, wie `TypEntwurf`).
 */
internal data class OhneSchichtEntwurf(
    val name: String,
    val einmalig: Boolean,
    val datum: LocalDate,
    val wochentage: Set<DayOfWeek>,
    val minuten: Int,
    val stumm: Boolean
) {
    /** „Alarm erstellen“ ist gesperrt, solange das hier `false` ist: wiederkehrend braucht mindestens einen Tag. */
    val vollstaendig: Boolean get() = einmalig || wochentage.isNotEmpty()

    val weckzeit: LocalTime get() = LocalTime.of(minuten / 60, minuten % 60)

    /** Tipp auf einen Wochentag-Chip: Mehrfachwahl, ein Tipp schaltet EINEN Tag um. */
    fun mitTag(tag: DayOfWeek): OhneSchichtEntwurf =
        copy(wochentage = if (tag in wochentage) wochentage - tag else wochentage + tag)

    /** Der Wecker, den `EigeneWeckerVerwaltung.anlegen` bekommt (die Kennung vergibt er selbst neu). */
    fun alsWecker(): EigenerWecker = EigenerWecker(
        id = EigenerWecker.neueId(),
        name = name,
        weckzeit = weckzeit,
        datum = if (einmalig) datum else null,
        wochentage = if (einmalig) emptySet() else wochentage,
        stumm = stumm
    )

    fun alsListe(): List<Any> = listOf(
        name, einmalig, datum.toEpochDay(), wochentage.fold(0) { m, t -> m or (1 shl t.ordinal) }, minuten, stumm
    )

    companion object {
        /** Vorgabe: 06:30; einmalig an dem Tag, an dem 06:30 noch bevorsteht, sonst morgen. */
        const val VORGABE_MINUTEN = 6 * 60 + 30

        fun neu(jetzt: LocalDateTime): OhneSchichtEntwurf = OhneSchichtEntwurf(
            name = EigenerWecker.STANDARD_NAME,
            einmalig = true,
            datum = vorgabeDatum(jetzt, VORGABE_MINUTEN),
            wochentage = emptySet(),
            minuten = VORGABE_MINUTEN,
            stumm = false
        )

        /** Heute, solange die Weckzeit noch bevorsteht, sonst morgen - sonst lehnte der erste Tipp ab („in der Vergangenheit“). */
        fun vorgabeDatum(jetzt: LocalDateTime, minuten: Int): LocalDate =
            if (LocalTime.of(minuten / 60, minuten % 60).isAfter(jetzt.toLocalTime())) jetzt.toLocalDate()
            else jetzt.toLocalDate().plusDays(1)

        fun ausListe(werte: List<Any>): OhneSchichtEntwurf {
            val maske = werte[3] as Int
            return OhneSchichtEntwurf(
                name = werte[0] as String,
                einmalig = werte[1] as Boolean,
                datum = LocalDate.ofEpochDay(werte[2] as Long),
                wochentage = DayOfWeek.entries.filter { maske and (1 shl it.ordinal) != 0 }.toSet(),
                minuten = werte[4] as Int,
                stumm = werte[5] as Boolean
            )
        }

        val Saver = listSaver<OhneSchichtEntwurf, Any>(
            save = { it.alsListe() },
            restore = { ausListe(it) }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Das Formular im Blatt
// ---------------------------------------------------------------------------------------------

/**
 * Das Blatt bei „Ohne Schicht – eigene Einstellungen“: Name, Einmalig/Wiederkehrend, Datum bzw.
 * Wochentage, Weckzeit, „Stummer Wecker“, dann [meldung] und „Alarm erstellen“.
 *
 * @param meldung der Platz fuer die Fehlermeldung des Vorgangs - direkt ueber dem Knopf.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OhneSchichtFormular(
    entwurf: OhneSchichtEntwurf,
    aendere: ((OhneSchichtEntwurf) -> OhneSchichtEntwurf) -> Unit,
    vorgangLaeuft: Boolean,
    onErstellen: () -> Unit,
    meldung: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OhneSchichtFelder(entwurf, aendere)

        meldung()

        Button(
            onClick = onErstellen,
            modifier = Modifier.fillMaxWidth(),
            enabled = entwurf.vollstaendig && !vorgangLaeuft
        ) {
            if (vorgangLaeuft) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Erstelle...")
            } else {
                Icon(Icons.Default.AlarmAdd, modifier = Modifier.size(16.dp), contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text(EigeneWeckerTexte.ERSTELLEN)
            }
        }
    }
}

/**
 * Die Felder des Weckers ohne Schicht - Name, Einmalig/Wiederkehrend, Datum bzw. Wochentage, Weckzeit und
 * „Stummer Wecker“ - ohne Meldung und ohne „Alarm erstellen“. Eine Quelle fuer das Blatt ([OhneSchichtFormular])
 * und die Karte „Wecker“ der Seite eines eigenen Weckers (#296): beide zeigen und aendern dieselben Felder.
 * Die Felder stehen im Column des Aufrufers (Abstand 12 dp von dort).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.OhneSchichtFelder(
    entwurf: OhneSchichtEntwurf,
    aendere: ((OhneSchichtEntwurf) -> OhneSchichtEntwurf) -> Unit
) {
    val context: Context = LocalContext.current
    var datumOffen by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(EigeneWeckerTexte.NAME, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        OutlinedTextField(
            value = entwurf.name,
            onValueChange = { neu -> aendere { it.copy(name = neu) } },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done)
        )
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = entwurf.einmalig,
            onClick = { aendere { it.copy(einmalig = true) } },
            label = { Text(EigeneWeckerTexte.EINMALIG) }
        )
        FilterChip(
            selected = !entwurf.einmalig,
            onClick = { aendere { it.copy(einmalig = false) } },
            label = { Text(EigeneWeckerTexte.WIEDERKEHREND) }
        )
    }

    if (entwurf.einmalig) {
        InhaltUndBedienung(
            inhalt = { modifier ->
                Text(
                    text = EigeneWeckerTexte.DATUM,
                    modifier = modifier,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
        ) {
            OutlinedButton(onClick = { datumOffen = true }) {
                Icon(Icons.Default.DateRange, modifier = Modifier.size(16.dp), contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text(kurzesDatum(entwurf.datum))
            }
        }
    } else {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EigeneWeckerTexte.WOCHENTAGE.forEach { (tag, kuerzel) ->
                FilterChip(
                    selected = tag in entwurf.wochentage,
                    onClick = { aendere { it.mitTag(tag) } },
                    label = { Text(kuerzel) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        if (!entwurf.vollstaendig) {
            Text(
                EigeneWeckerTexte.WOCHENTAG_FEHLT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    InhaltUndBedienung(
        inhalt = { modifier ->
            Text(
                text = EigeneWeckerTexte.WECKZEIT,
                modifier = modifier,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    ) {
        ZeitKnopf(
            minuten = entwurf.minuten,
            onClick = { pickTime(context, entwurf.minuten) { neu -> aendere { it.copy(minuten = neu) } } }
        )
    }

    SwitchRow(
        title = ShiftDefinitionTexte.STUMMER_WECKER_TITEL,
        description = ShiftDefinitionTexte.STUMMER_WECKER_HINWEIS,
        checked = entwurf.stumm,
        onCheckedChange = { neu -> aendere { it.copy(stumm = neu) } },
        titleFontWeight = FontWeight.Normal
    )

    if (datumOffen) {
        DatePickerDialog(
            selectedDate = entwurf.datum,
            onDateSelected = { neu ->
                aendere { it.copy(datum = neu) }
                datumOffen = false
            },
            onDismiss = { datumOffen = false }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Die Liste in der Karte „Manueller Wecker“
// ---------------------------------------------------------------------------------------------

/**
 * Der Inhalt der Karte „Manueller Wecker“ unter der Kopfzeile: der Satz bei unlesbarem Bestand,
 * Meldungen des letzten Vorgangs, dann je eigener Wecker eine Zeile mit Name, „Weckzeit · Tage“,
 * Schalter und „Löschen“ (mit Rückfrage). Ohne etwas zu zeigen steht hier nichts - auch kein Abstand.
 *
 * Alle Parameter OHNE Default (Anzeigepfad, Skill cfalarm-ui-und-navigation).
 */
@Composable
internal fun EigeneWeckerKarteInhalt(
    zustand: EigeneWeckerUiState,
    onAktiv: (id: String, aktiv: Boolean) -> Unit,
    onLoeschen: (id: String) -> Unit,
    onOeffnen: (id: String) -> Unit,
    onMeldungGesehen: () -> Unit
) {
    val anzeige = EigeneWeckerTexte.listenAnzeige(zustand.liste)
    // Die Rueckfrage haengt an der Kennung, nicht an einer Zeile: ein Wecker, der waehrenddessen verschwindet, schliesst sie.
    var loeschKandidat by rememberSaveable { mutableStateOf<String?>(null) }

    val nichtsZuZeigen = anzeige.satz == null && anzeige.zeilen.isEmpty() &&
        zustand.fehler == null && zustand.hinweis == null
    if (nichtsZuZeigen) return

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = SpacingConstants.SPACING_MEDIUM),
        verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
    ) {
        anzeige.satz?.let { satz ->
            Text(satz, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.warning)
        }
        zustand.fehler?.let { MeldungsZeile(it, fehler = true, onSchliessen = onMeldungGesehen) }
        zustand.hinweis?.let { MeldungsZeile(it, fehler = false, onSchliessen = onMeldungGesehen) }
        anzeige.zeilen.forEachIndexed { index, wecker ->
            key(wecker.id) {
                if (index > 0 || anzeige.satz != null || zustand.fehler != null || zustand.hinweis != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                EigeneWeckerZeile(
                    wecker = wecker,
                    gesperrt = zustand.vorgangLaeuft,
                    onAktiv = { aktiv -> onAktiv(wecker.id, aktiv) },
                    onLoeschen = { loeschKandidat = wecker.id },
                    onOeffnen = { onOeffnen(wecker.id) }
                )
            }
        }
    }

    loeschKandidat?.let { id ->
        val wecker = anzeige.zeilen.firstOrNull { it.id == id }
        if (wecker == null) {
            loeschKandidat = null
        } else {
            AlertDialog(
                onDismissRequest = { loeschKandidat = null },
                title = { Text(EigeneWeckerTexte.loeschenFrage(wecker)) },
                text = { Text(EigeneWeckerTexte.LOESCHEN_TEXT) },
                confirmButton = {
                    TextButton(onClick = {
                        loeschKandidat = null
                        onLoeschen(wecker.id)
                    }) { Text(EigeneWeckerTexte.LOESCHEN) }
                },
                dismissButton = {
                    TextButton(onClick = { loeschKandidat = null }) { Text(EigeneWeckerTexte.ABBRECHEN) }
                }
            )
        }
    }
}

@Composable
private fun EigeneWeckerZeile(
    wecker: EigenerWecker,
    gesperrt: Boolean,
    onAktiv: (Boolean) -> Unit,
    onLoeschen: () -> Unit,
    onOeffnen: () -> Unit
) {
    InhaltUndBedienung(
        inhalt = { modifier ->
            // Nur die Textspalte oeffnet die Seite (mind. 48 dp hoch); Schalter und „Loeschen“ stehen daneben bzw.
            // darunter und schlucken ihren Tipp selbst.
            Column(
                modifier = modifier
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = EigeneWeckerTexte.EINSTELLEN, role = Role.Button, onClick = onOeffnen)
            ) {
                Text(wecker.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    EigeneWeckerTexte.zeitUndTage(wecker),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        EigeneWeckerTexte.EINSTELLEN,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        untereinanderAusrichtung = Alignment.Start
    ) {
        Switch(
            checked = wecker.aktiv,
            onCheckedChange = onAktiv,
            enabled = !gesperrt,
            modifier = Modifier.semantics { contentDescription = wecker.name }
        )
        CompactOutlinedButton(
            onClick = onLoeschen,
            text = EigeneWeckerTexte.LOESCHEN,
            enabled = !gesperrt
        )
    }
}

/** Eine Meldung des letzten Vorgangs mit „×“: Fehler in Fehlerfarbe, ein Hinweis ruhig. */
@Composable
private fun MeldungsZeile(text: String, fehler: Boolean, onSchliessen: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
    ) {
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = if (fehler) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
        IconButton(onClick = onSchliessen) {
            Icon(Icons.Default.Close, contentDescription = "Meldung schließen", modifier = Modifier.size(18.dp))
        }
    }
}
