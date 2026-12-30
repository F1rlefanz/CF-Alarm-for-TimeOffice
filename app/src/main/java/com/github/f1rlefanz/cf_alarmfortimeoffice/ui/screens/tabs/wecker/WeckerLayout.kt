package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.StatusTon
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.tonPaar
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants

/**
 * Unterhalb dieser Breite - gemessen in "Schrift-dp", also durch die Schriftskalierung geteilt -
 * stehen Text und Bedienelemente einer Zeile untereinander statt nebeneinander.
 *
 * GEMESSEN (Emulator, 13.10.2026): Die Kartenzeile ist bei 411 dp Anzeigebreite 347 dp breit, bei
 * 320 dp (Fairphone-Einstellung) 256 dp. Bei 320 dp UND Schrift 1,3 (= 197) blieb neben dem Knopf
 * "Überspringen" so wenig Platz, dass Compose mitten im Wort brach ("überspri|ngen",
 * "17.10. 0|5:30"). Bei 320 dp mit normaler Schrift (= 256) und bei 411 dp mit Schrift 1,3 (= 267)
 * brach zwar nur zwischen Woertern, aber in vier schmale Zeilen neben einem breiten Knopf - deshalb
 * die Schwelle darueber. 360-dp-Geraete mit normaler Schrift (= 296) bleiben nebeneinander.
 */
internal val UNTEREINANDER_UNTER = 270.dp

/**
 * Inhalt links, Bedienelemente rechts - und UNTEREINANDER, wenn daneben keine ganzen Woerter mehr
 * Platz haetten (siehe [UNTEREINANDER_UNTER]).
 *
 * @param inhalt bekommt den Modifier, den es tragen MUSS: nebeneinander `weight(1f)` (sonst schiebt
 *   ein langer Text den Knopf aus der Zeile), untereinander `fillMaxWidth()`.
 * @param untereinanderAusrichtung wo die Bedienelemente untereinander stehen. Die Knoepfe der
 *   Tagesliste nehmen `Start`: ein einzelner Knopf rechtsbuendig unter einer kurzen Weckerzeile stand
 *   am Fairphone (320 dp, 14.10.2026) verloren am Rand. Die Auswahlknoepfe der Klang-Karte bleiben
 *   rechts, unter ihrem Wert-Platz.
 */
@Composable
internal fun InhaltUndBedienung(
    inhalt: @Composable (Modifier) -> Unit,
    untereinanderAusrichtung: Alignment.Horizontal = Alignment.End,
    bedienung: @Composable RowScope.() -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val untereinander = maxWidth / LocalDensity.current.fontScale < UNTEREINANDER_UNTER
        if (untereinander) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
            ) {
                inhalt(Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.align(untereinanderAusrichtung),
                    horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL),
                    verticalAlignment = Alignment.CenterVertically,
                    content = bedienung
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL),
                verticalAlignment = Alignment.CenterVertically
            ) {
                inhalt(Modifier.weight(1f))
                bedienung()
            }
        }
    }
}

/** Ueberschrift + Beschreibung - die Textspalte der Einstellungszeilen. */
@Composable
internal fun TitelUndBeschreibung(titel: String, beschreibung: String, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(titel, style = MaterialTheme.typography.titleMedium)
        Text(
            beschreibung,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Beschriftete Zeile mit Auswahlknopf rechts - eine Bauart fuer die Werte des Weckton-Anstiegs.
 *
 * @param aktuellerWert wird auch dann angezeigt, wenn er nicht in [optionen] steht - der Wert kann
 *   aus einem Import oder einer aelteren Version stammen. Ihn stillschweigend als eine der
 *   Optionen darzustellen, waere eine Anzeige, die luegt.
 *
 * Bei sehr schmaler Zeile ([UNTEREINANDER_UNTER]) steht der Auswahlknopf UNTER dem Text - bei
 * 320 dp mit Schrift 1,3 brach die Beschreibung sonst mitten im Wort ("Benachrichtigu|ng").
 */
@Composable
internal fun AuswahlRow(
    titel: String,
    beschreibung: String,
    optionen: List<Int>,
    beschriftung: (Int) -> String,
    aktuellerWert: Int,
    aenderungsBeschreibung: String,
    onAuswahl: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    InhaltUndBedienung(
        inhalt = { modifier -> TitelUndBeschreibung(titel, beschreibung, modifier) }
    ) {
        Box {
            OutlinedButton(onClick = { expanded = true }) {
                Text(beschriftung(aktuellerWert))
                // Nicht dekorativ: die Beschriftung des Knopfes ist nur der Wert - die
                // Ueberschrift steht daneben in einer eigenen Spalte und wird nicht mitgelesen.
                // Ohne diese Beschreibung meldet der Screenreader den Knopf als blosses "30 s",
                // ohne zu sagen, was er aendert.
                Icon(Icons.Default.ArrowDropDown, contentDescription = aenderungsBeschreibung)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                optionen.forEach { wert ->
                    DropdownMenuItem(
                        text = { Text(beschriftung(wert)) },
                        onClick = {
                            onAuswahl(wert)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

/**
 * Der runde Knopf der Kopfkarten (Prototyp `fab-klein`): 48 dp, Akzentfarbe des Themes (hell
 * #E2001A, dunkel die aufgehellte Variante), Symbol in `onPrimary`. Gesperrt zeigt ihn die
 * Standardfarbe von `FilledIconButton` blass.
 *
 * [beschreibung] ist die einzige Beschriftung: ein Symbol allein sagt nicht, WAS es tut.
 */
@Composable
internal fun RundKnopf(
    symbol: ImageVector,
    beschreibung: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(KOPF_KNOPF_GROESSE)
    ) {
        Icon(symbol, contentDescription = beschreibung)
    }
}

/** 48 dp: zugleich die Touch-Mindestgroesse, der Knopf braucht keinen Aufschlag. */
private val KOPF_KNOPF_GROESSE = 48.dp

/**
 * Kopf einer Karte: Titel und Untertitel links, EIN Bedienelement rechts (runder Knopf oder Schalter).
 *
 * Bewusst NICHT [InhaltUndBedienung]: das stellt unter [UNTEREINANDER_UNTER] untereinander, und die
 * Kartenzeile ist bei 320 dp nur 256 dp breit. Ein 48-dp-Knopf bleibt aber auch dort rechts neben
 * dem Text (Betreuer-Entscheidung #284) - der Text bekommt den Rest und bricht zwischen Woertern.
 */
@Composable
internal fun KopfZeile(
    titel: String,
    untertitel: String?,
    bedienung: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_MEDIUM),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                titel,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            if (untertitel != null) {
                Text(
                    untertitel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        bedienung()
    }
}

/** Die Karte eines [WeckerBereich]s: Kopf (Titel, Untertitel, Bedienelement) und darunter [inhalt]. */
@Composable
internal fun KopfKarte(
    bereich: WeckerBereich,
    bedienung: @Composable () -> Unit,
    inhalt: @Composable ColumnScope.() -> Unit = {}
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SpacingConstants.PADDING_CARD)
        ) {
            KopfZeile(titel = bereich.titel, untertitel = bereich.untertitel, bedienung = bedienung)
            inhalt()
        }
    }
}

/**
 * Gedaempfte Abschnittsueberschrift (kleiner Zwischentitel). Gemeinsam genutzt, u. a. vom
 * `EinordnenDialog` - deshalb hier unveraendert; die Liste „Gestellte Wecker“ nimmt [ListenUeberschrift].
 */
@Composable
internal fun Abschnittstitel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = SpacingConstants.SPACING_SMALL)
            .semantics { heading() }
    )
}

/**
 * Ueberschrift des Abschnitts „Gestellte Wecker“ unter den Kopfkarten. Wie `.abschnitt` im Prototyp:
 * 16 px, Staerke 800, Textfarbe - ein Abschnitt, kein Untertitel, deshalb nicht gedaempft.
 */
@Composable
internal fun ListenUeberschrift(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.ExtraBold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier
            .padding(top = SpacingConstants.SPACING_SMALL)
            .semantics { heading() }
    )
}

/**
 * Kleines Etikett. Flaechen nur aus dem Theme: die Status-Toene aus [tonPaar] (Kontrast in
 * `ThemeKontrastTest`), die neutralen aus `surfaceContainer` + Rand - NIE `surfaceVariant`, das ist
 * in der hellen Palette dieselbe Farbe wie der Hintergrund (Skill cfalarm-ui-und-navigation). Die
 * Regel „keine gefuellte Kartenflaeche“ betrifft Karten; ein Etikett SITZT auf einer Karte.
 *
 * [symbol] unterscheidet die Wirkungs-Kaertchen. Farbe bleibt dem ZUSTAND vorbehalten („naechster“,
 * „von dir gestellt“, „Nicht wecken“); eine Farbe je Funktion hiesse Farbe in zwei Bedeutungen
 * (Entscheidung des Eigentuemers, 14.10.2026). Das Symbol waechst mit der Schriftgroesse mit.
 */
@Composable
internal fun Etikett(text: String, ton: EtikettTon, symbol: ImageVector? = null) {
    val schema = MaterialTheme.colorScheme
    val status = when (ton) {
        EtikettTon.ERFOLG -> schema.tonPaar(StatusTon.ERFOLG)
        EtikettTon.INFO -> schema.tonPaar(StatusTon.INFO)
        EtikettTon.WARNUNG -> schema.tonPaar(StatusTon.WARNUNG)
        EtikettTon.GEDAEMPFT, EtikettTon.WIRKUNG -> null
    }
    val pille = ton != EtikettTon.WIRKUNG
    Surface(
        shape = if (pille) RoundedCornerShape(percent = 50) else RoundedCornerShape(6.dp),
        color = status?.flaeche ?: schema.surfaceContainer,
        contentColor = status?.text ?: if (ton == EtikettTon.GEDAEMPFT) schema.onSurfaceVariant else schema.onSurface,
        border = if (status == null) BorderStroke(1.dp, schema.outline) else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (pille) 8.dp else 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (symbol != null) {
                val groesse = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.fontSize.toDp() }
                // Rein schmueckend: der Text sagt dasselbe, TalkBack soll es nicht doppelt vorlesen.
                Icon(symbol, contentDescription = null, modifier = Modifier.size(groesse))
            }
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (pille) FontWeight.SemiBold else null
            )
        }
    }
}
