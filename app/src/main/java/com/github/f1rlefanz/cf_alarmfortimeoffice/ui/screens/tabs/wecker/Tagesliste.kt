package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.reinerSchichtname
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Ereignis
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Spur
import com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste.Tagesband
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.CompactContentPadding
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LEISTE_HOEHE_DP
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LeistenFarben
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.MIN_BREITE_ANTEIL
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.TagesleisteTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.zeichneBalken
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.zeileDp
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.CodeMarke
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.theme.warning
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.FreigabeArt
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.SchichttypTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerEintrag
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.TagesSchicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.WeckerTag
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Was eine Tageskarte bedienen kann. Die Aktionen rufen die BESTEHENDEN ViewModel-Funktionen; [gesperrt] spiegelt
 * deren gemeinsame Wiedereintrittssperre (`skipVorgangLaeuft`) - ein Knopf, der bedienbar aussieht und still nichts
 * tut, ist schlimmer als ein ausgegrauter.
 *
 * „Dienst fällt aus“ gibt es nicht mehr je Tag: der runde Knopf der Karte oben im Bereich oeffnet den
 * Monatskalender (#288), der auch einzelne Tage freigibt.
 */
internal class TagesAktionen(
    val gesperrt: Boolean,
    /** Laeuft gerade „Nicht wecken“/„Doch wecken“? Dann dreht sich deren Knopf. */
    val skipLaeuft: Boolean,
    val onNichtWecken: (angezeigtesZiel: Long) -> Unit,
    val onDochWecken: () -> Unit,
    val onZuruecknehmen: (LocalDate) -> Unit
)

/**
 * Der Kopf einer Tageskarte (Prototyp `woche`: `code`, `name`). Rein, damit der Wortlaut ein JVM-Test sein kann.
 *
 * @param kategorie die Farbe des Code-Chips: die Kategorie des Typs des Tages; `null` = die feste Zeile
 *   „Ohne Kalendereintrag“ (gestrichelt, wie in der Typ-Liste) - auch an einem freigegebenen Tag, der sich wie ein
 *   Tag ohne Eintrag verhaelt (Prototyp: dort steht der Code des ausgefallenen Dienstes im Chip der festen Zeile).
 * @param name Zeile unter dem Datum; `null` = nichts zu sagen (ein Tag nur mit eigenen Weckern).
 */
internal data class TagesbandKopf(val code: String, val kategorie: ShiftKategorie?, val name: String?)

/**
 * Der Code im Chip, wenn der Kalender keinen kennt: „–“ (Prototyp `PLAN`). Bewusst auch an einem Diensttag, dessen
 * Termin die App noch nicht geladen hat (`tagesCodes` kennt nur den geladenen Teil, #302) - „–“ heisst im Chip
 * „kein Code bekannt“, der Name daneben nennt den Typ trotzdem.
 */
internal const val KEIN_CODE: String = "–"

/**
 * PURE, TESTBAR: Code, Chip-Farbe und Name des Tages.
 *
 * - **Freigegebener Tag** (gleich aus welcher Quelle): „Dienst fällt aus (<Typ>) – wie ohne Eintrag“, der Typ ist
 *   der des Dienstes, der ausfaellt (die Liste nennt ihn auch dort, `WeckerTag.schichten`); ohne bekannten Dienst
 *   „Dienst fällt aus – wie ohne Eintrag“.
 * - **Diensttag:** der Name des Typs (mehrere: durch „ · “ getrennt), die Kategorie des ersten.
 * - **Tag ohne Eintrag mit eigenem Wecker** („wie <Typ>“, `AlarmUseCase.istOhneEintragWecker`): „Nichts eingetragen –
 *   verhält sich wie <Typ>“. Das ist ein POSITIVES Signal (der Wecker existiert), nie der Schluss aus einem
 *   fehlenden Code.
 * - Sonst kein Name.
 *
 * Den Typ findet `findDefinitionFor` wie die Laufzeit (`reinerSchichtname`: ohne „(Manuell)“); ein unbekannter
 * Name steht, wie er ist.
 */
internal fun tagesbandKopf(tag: WeckerTag, code: String?, config: ShiftConfig?): TagesbandKopf {
    fun typVon(name: String): ShiftDefinition? = config?.findDefinitionFor(reinerSchichtname(name))
    fun typName(name: String): String = typVon(name)?.name ?: reinerSchichtname(name)

    // Ein EIGENER Wecker ist kein Dienst des Tages: `WeckerTag.schichten` fuehrt auch seinen Typ (mit „(Manuell)“,
    // wenn kein Dienst desselben Namens am Tag steht) - er faellt nicht aus und gibt dem Tag keinen Namen.
    val dienstSchichten = dienstSchichtenDesTages(tag)
    val dienste = dienstSchichten.map { typName(it.name) }.distinct()
    val ohneEintragTyp = tag.eintraege.filterIsInstance<WeckerEintrag.Wecker>()
        .firstOrNull { AlarmUseCase.istOhneEintragWecker(it.alarm) }
        ?.let { typName(it.alarm.shiftName) }
    val chipCode = code?.takeIf { it.isNotBlank() } ?: KEIN_CODE
    return when {
        tag.freigegeben -> TagesbandKopf(
            chipCode, null,
            if (dienste.isEmpty()) "Dienst fällt aus – wie ohne Eintrag"
            else "Dienst fällt aus (${dienste.joinToString(" · ")}) – wie ohne Eintrag"
        )
        dienste.isNotEmpty() -> TagesbandKopf(
            chipCode, dienstSchichten.firstNotNullOfOrNull { typVon(it.name) }?.kategorie, dienste.joinToString(" · ")
        )
        ohneEintragTyp != null -> TagesbandKopf(chipCode, null, "Nichts eingetragen – verhält sich wie $ohneEintragTyp")
        else -> TagesbandKopf(chipCode, null, null)
    }
}

/** Die Stunden der Achse unter dem Band (Prototyp `.achse`: „6“, „12“, „18“). */
private val ACHSEN_STUNDEN = listOf(6, 12, 18)

/**
 * Wo die Achsenmarken auf dem Band stehen (Anteil 0..1): an der UHRZEIT, nicht bei einem Viertel der Breite. An
 * einem Tag mit Zeitumstellung (23 oder 25 Stunden, `Tagesband.minutenAmTag`) liegt 06:00 nach 5 bzw. 7 verstrichenen
 * Stunden - genau dort rechnen auch die Balken. Das Gitter folgt denselben Stellen.
 */
internal fun achsenAnteile(band: Tagesband, zone: ZoneId): List<Pair<Int, Float>> {
    val beginn = band.datum.atStartOfDay(zone)
    return ACHSEN_STUNDEN.map { stunde ->
        val minuten = Duration.between(beginn, band.datum.atTime(stunde, 0).atZone(zone)).toMinutes().toInt()
        stunde to band.anteil(minuten)
    }
}

/** Die Beschreibung des Bandes fuer TalkBack - es ist ein Bild, die Ereignisse stehen im Blatt des Tages. */
internal const val BAND_BESCHREIBUNG: String = "Tagesband von 0 bis 24 Uhr"

/**
 * PURE, TESTBAR: der Konflikttext je Tag. Der Prototyp zeigt ihn am Tag, an dem der Konflikt BEGINNT (`meine`) - dort
 * gibt es aber jeden Tag. Die Liste laesst Tage aus (kuenftige ohne Wecker, gestern), und am Morgen nach einer
 * Konfliktnacht steht der Beginn-Tag nicht mehr da: der Rahmen stuende ohne Satz. Darum steht der Satz an dem Tag, an dem
 * der Konflikt beginnt, UND an einem Tag, den er nur berührt, wenn der Vortag nicht in der Liste steht. Entschieden wird
 * je Tag und nicht ueber den Text: derselbe Satz kann an zwei getrennten Tagen stehen (`tagesKonflikte` nennt weder Tag
 * noch Uhrzeit, `nachtKonflikte` nur den Wochentag), und jeder Rahmen braucht seinen Satz.
 */
internal fun konfliktTexte(tage: List<LocalDate>, baender: Map<LocalDate, Tagesband>): Map<LocalDate, String> {
    val angezeigt = tage.toSet()
    val ergebnis = LinkedHashMap<LocalDate, String>()
    tage.sorted().forEach { datum ->
        val vortagDa = datum.minusDays(1) in angezeigt
        val texte = baender[datum]?.konflikte.orEmpty().filter { it.beginntHier || !vortagDa }.map { it.text }
        if (texte.isNotEmpty()) ergebnis[datum] = texte.joinToString(" ")
    }
    return ergebnis
}

// ---- Der aufgeklappte Tag (Umbau #290, Prototyp `woche`: `d.offen`) -------------------------------------------

/**
 * „Typ „<Name>“ einstellen“ (Prototyp `typOeffnen`). [typId] ist die id des Schichttyps, `null` = die feste Zeile
 * „Ohne Kalendereintrag“ (eine eigene Seite, keine `ShiftDefinition`).
 */
internal data class TypLink(val name: String, val typId: String?) {
    val text: String get() = typEinstellenText(name)
}

internal fun typEinstellenText(name: String): String = "Typ „$name“ einstellen"

/** Prototyp `keineEvents`. */
internal const val KEINE_EREIGNISSE: String = "An diesem Tag passiert nichts."

/** Prototyp `zuruecknehmen`: die Zeile an einem Tag, den der Nutzer selbst freigegeben hat (HAND). */
internal const val ZURUECKNEHMEN_ZEILE: String = "Zurücknehmen – Dienst findet doch statt"

/**
 * Dieselbe Zeile an einem Tag mit BEIDEN Quellen: der Dienst findet dort NICHT statt, laut Kalender bleibt der Tag
 * frei (#142) - „Dienst findet doch statt“ stuende dort falsch. Der Satz darunter ([BEIDE_KNOPF_HINWEIS]) sagt es.
 */
internal const val ZURUECKNEHMEN_ZEILE_BEIDE: String = "Zurücknehmen – nur deine Freigabe"

/**
 * Was ein aufgeklappter Tag zeigt, in der Reihenfolge der Spec (3.4, Prototyp 492-499): Ereignisse, dann
 * „Zurücknehmen“, dann der Typ-Link.
 *
 * @param ereignisse die Ereignisse des Tages aus dem Band (#285); `null` = nicht gerechnet (kein Band: Quellen noch
 *   nicht gelesen, Pause, Automatik aus) - dann steht weder eine Liste noch „An diesem Tag passiert nichts.“, denn
 *   die Aussage „nichts“ waere ungeprueft. Dasselbe gilt, wenn eine Spur des Bandes unlesbar war ([nichtLesbar]): die
 *   Karte sagt dann „Gerade nicht lesbar: …“, und „An diesem Tag passiert nichts.“ darunter widerspraeche ihr.
 * @param zuruecknehmen die Beschriftung der Zeile oder `null`, wo es nichts zurueckzunehmen gibt. Den
 *   Kalender-Schluessel schreibt allein der Sync - an einem NUR vom Kalender freigegebenen Tag gibt es die Zeile nicht.
 * @param erklaerungen Saetze an der Zeile bzw. an ihrer Stelle (BEIDE: unter ihr, KALENDER: statt ihr).
 */
internal data class TagAufgeklappt(
    val ereignisse: List<Ereignis>?,
    /** Eine Spur des Bandes liess sich nicht lesen: die Liste ist dann unvollstaendig, „nichts“ waere ungeprueft. */
    val nichtLesbar: Boolean,
    val zuruecknehmen: String?,
    val erklaerungen: List<String>,
    val typLinks: List<TypLink>
) {
    val keineEreignisse: Boolean get() = ereignisse != null && ereignisse.isEmpty() && !nichtLesbar
}

/**
 * Die Dienste des Tages: was `WeckerTag.schichten` nennt, ohne die EIGENEN Wecker (Suffix „(Manuell)“) - sie sind
 * kein Dienst des Tages. [tagesbandKopf] und [typLinksDesTages] lesen dieselbe Liste, damit Name und Link nie
 * auseinanderlaufen.
 */
private fun dienstSchichtenDesTages(tag: WeckerTag): List<TagesSchicht> =
    tag.schichten.filterNot { it.name.endsWith(MANUELLER_ALARM_SUFFIX) }

/**
 * PURE, TESTBAR: der Typ-Link je Tag. Ein Dienst: sein Typ; zwei Dienste: je Typ ein Link; ein freigegebener Tag und
 * ein Tag ohne Dienst: die feste Zeile „Ohne Kalendereintrag“ (SPEC E5, Issue #290). Ein Dienst, dessen Typ sich nicht
 * mehr finden laesst (geloescht, Konfiguration noch nicht gelesen), bekommt KEINEN Link: ein Link, der nirgends
 * hinfuehrt, oder einer zum falschen Typ ist schlimmer als keiner. Gefunden wird wie in [tagesbandKopf].
 */
internal fun typLinksDesTages(tag: WeckerTag, config: ShiftConfig?): List<TypLink> {
    val festeZeile = TypLink(SchichttypTexte.FESTE_ZEILE, null)
    if (tag.freigegeben) return listOf(festeZeile)
    val dienste = dienstSchichtenDesTages(tag)
    if (dienste.isEmpty()) return listOf(festeZeile)
    return dienste
        .mapNotNull { config?.findDefinitionFor(reinerSchichtname(it.name)) }
        .distinctBy { it.id }
        .map { TypLink(it.name, it.id) }
}

/** PURE, TESTBAR: was der aufgeklappte [tag] zeigt - siehe [TagAufgeklappt]. */
internal fun tagAufgeklappt(tag: WeckerTag, band: Tagesband?, config: ShiftConfig?): TagAufgeklappt {
    val zuruecknehmen = when (tag.freigabe) {
        FreigabeArt.HAND -> ZURUECKNEHMEN_ZEILE
        FreigabeArt.BEIDE -> ZURUECKNEHMEN_ZEILE_BEIDE
        FreigabeArt.KALENDER, null -> null
    }
    // Der Text wandert mit dem Knopf, an dem er stand (Skill: ein Hinweis zu einem Knopf steht unter DIESEM Knopf).
    val erklaerungen = when (tag.freigabe) {
        FreigabeArt.BEIDE -> listOf(BEIDE_KNOPF_HINWEIS)
        FreigabeArt.KALENDER -> listOf(KRANK_KALENDER_KURZ, KRANK_KALENDER_ZURUECK)
        FreigabeArt.HAND, null -> emptyList()
    }
    return TagAufgeklappt(band?.ereignisse, band?.nichtLesbar?.isNotEmpty() == true, zuruecknehmen, erklaerungen, typLinksDesTages(tag, config))
}

/**
 * Eine Karte je Tag (Prototyp `woche`): Kopf mit Code-Chip, Datum und Name, darunter das Band von 0 bis 24 Uhr mit der
 * Achse und - nur wenn zwei Tage dieselbe Nacht wollen - der Konflikttext in Warnfarbe. Darunter bleiben, was der Nutzer
 * bedient: je Wecker die Zeile mit „Nicht wecken“/„Doch wecken“. Antippen klappt die Karte auf ([offen], hoechstens
 * eine zugleich - das haelt der Aufrufer): die Ereignisse des Tages, „Zurücknehmen“ und „Typ „<Name>“ einstellen“.
 *
 * @param konflikt der Satz zum Dimm-Konflikt dieses Tages ([konfliktTexte]) oder `null`.
 * @param band `null` = kein Band: noch nicht gerechnet, oder es gilt Pause bzw. Automatik aus (dann wirkt weder Dimmer
 *   noch „Nicht stören“, und ein Band zeigte, was der Backstop verhindert).
 * @param onTypOeffnen der Typ-Link: die id des Schichttyps, bzw. `null` fuer die feste Zeile „Ohne Kalendereintrag“.
 */
@Composable
internal fun TagKarte(
    tag: WeckerTag,
    heute: LocalDate,
    kopf: TagesbandKopf,
    band: Tagesband?,
    konflikt: String?,
    aufgeklappt: TagAufgeklappt,
    offen: Boolean,
    aktionen: TagesAktionen,
    onUmschalten: () -> Unit,
    onTypOeffnen: (typId: String?) -> Unit
) {
    val ueberschrift = tagUeberschrift(tag.datum)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CardDefaults.shape)
            .clickable(
                onClickLabel = if (offen) "Details zu $ueberschrift schließen" else "Details zu $ueberschrift",
                role = Role.Button,
                onClick = onUmschalten
            ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        // Ein freigegebener Tag wird ADDITIV gezeigt (Rand statt Erhebung), nie durch Wegnehmen
        // der Flaeche - Skill cfalarm-ui-und-navigation.
        elevation = CardDefaults.cardElevation(defaultElevation = if (tag.freigegeben) 0.dp else 2.dp),
        border = if (tag.freigegeben) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(SpacingConstants.PADDING_CARD),
            verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL)
        ) {
            TagesbandKopfZeile(tag, heute, kopf, offen)

            if (band != null) {
                TagesBand(band)
                konflikt?.let { text ->
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.warning)
                }
                if (band.nichtLesbar.isNotEmpty()) GedaempfterText(TagesleisteTexte.nichtLesbar(band.nichtLesbar))
            }

            val mehrereSchichten = tag.schichten.size > 1
            tag.eintraege.forEach { eintrag ->
                EintragZeile(eintrag, mehrereSchichten, aktionen)
            }

            if (offen) AufgeklappterTag(tag, aufgeklappt, aktionen, onTypOeffnen)
        }
    }
}

/**
 * Der aufgeklappte Teil (Prototyp 492-499): die Ereignisse mit Zeit und Farbpunkt der Spur (dieselben Farben wie die
 * Legende), oder „An diesem Tag passiert nichts.“; dann „Zurücknehmen“ (nur an einem freigegebenen Tag, den der
 * Nutzer selbst freigegeben hat) und je Typ des Tages „Typ „<Name>“ einstellen“.
 */
@Composable
private fun AufgeklappterTag(
    tag: WeckerTag,
    anzeige: TagAufgeklappt,
    aktionen: TagesAktionen,
    onTypOeffnen: (typId: String?) -> Unit
) {
    val dunkel = isSystemInDarkTheme()
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    anzeige.ereignisse?.forEach { ereignis ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_MEDIUM),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                ereignis.zeit,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold
            )
            Box(
                Modifier
                    .padding(top = 4.dp)
                    .size(12.dp)
                    .background(LeistenFarben.farbe(ereignis.spur, dunkel), CircleShape)
            )
            Text(ereignis.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
    if (anzeige.keineEreignisse) GedaempfterText(KEINE_EREIGNISSE)

    anzeige.zuruecknehmen?.let { text ->
        AktionsZeile(text, enabled = !aktionen.gesperrt) { aktionen.onZuruecknehmen(tag.datum) }
    }
    anzeige.erklaerungen.forEach { GedaempfterText(it) }

    anzeige.typLinks.forEach { link -> AktionsZeile(link.text, enabled = true) { onTypOeffnen(link.typId) } }
}

/** Eine Zeile, die etwas ausloest (Prototyp `.row`): wie der Link der Typ-Seite, mindestens 48 dp hoch. */
@Composable
private fun AktionsZeile(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (enabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = SpacingConstants.SPACING_MEDIUM)
    )
}

/**
 * Die Kopfzeile (Prototyp `.tagkopf`): Code-Chip in der Farbe der Kategorie, Datum (fett) mit „heute“/„morgen“ und
 * darunter klein der Name; rechts ein Pfeil, der den Zustand zeigt: nach unten = zu, nach oben = aufgeklappt.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagesbandKopfZeile(tag: WeckerTag, heute: LocalDate, kopf: TagesbandKopf, offen: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CodeMarke(kopf.code, kopf.kategorie)
        Column(modifier = Modifier.weight(1f)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL),
                verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_EXTRA_SMALL),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    tagUeberschrift(tag.datum),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                relativerTag(tag.datum, heute)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // #142: laut Kalender krank (auch zusaetzlich zur eigenen Freigabe) - die Website nennt dieses Etikett
                // an der Karte; der Name sagt nur „Dienst fällt aus“, nicht WOHER die Freigabe kommt.
                if (tag.freigabe == FreigabeArt.KALENDER || tag.freigabe == FreigabeArt.BEIDE) {
                    Etikett(KRANK_KALENDER_ETIKETT, EtikettTon.GEDAEMPFT)
                }
            }
            kopf.name?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(
            if (offen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Das Band eines Tages (Prototyp `.strip.g24` + `.achse`): ein Streifen von 0 bis 24 Uhr mit einer Zeile je Spur, dem
 * Wecker als rotem Strich und den Dimm-Konflikten als roter gestrichelter Rahmen. Farben und Zeilen wie die Leiste der
 * Typ-Seite ([LeistenFarben], [zeichneBalken]); die Anteile rechnen ueber die ECHTE Laenge des Tages.
 */
@Composable
private fun TagesBand(band: Tagesband) {
    val dunkel = isSystemInDarkTheme()
    val flaeche = MaterialTheme.colorScheme.surfaceContainer
    val gitter = MaterialTheme.colorScheme.outline
    val farben = remember(dunkel) { Spur.entries.associateWith { LeistenFarben.farbe(it, dunkel) } }
    val achse = remember(band) { achsenAnteile(band, ZoneId.systemDefault()) }
    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(LEISTE_HOEHE_DP.dp)
                .semantics { contentDescription = BAND_BESCHREIBUNG }
        ) {
            val breite = size.width
            val dp = density
            drawRoundRect(flaeche, cornerRadius = CornerRadius(10 * dp))
            achse.forEach { (_, anteil) ->
                drawRect(gitter, Offset(breite * anteil - 0.5f * dp, 0f), Size(1f * dp, size.height))
            }
            band.balken.forEach { balken ->
                if (zeileDp(balken.spur) == null) return@forEach
                val links = breite * band.anteil(balken.vonMin)
                val laenge = max(breite * MIN_BREITE_ANTEIL, breite * (band.anteil(balken.bisMin) - band.anteil(balken.vonMin)))
                zeichneBalken(balken.spur, farben.getValue(balken.spur), links, laenge)
            }
            // Prototyp `.konflikt`: 2 dp gestrichelter roter Rahmen, 15 dp von oben, 13 dp hoch, Radius 6.
            band.konflikte.forEach { konflikt ->
                val links = breite * band.anteil(konflikt.vonMin) + 1f * dp
                val laenge = max(breite * MIN_BREITE_ANTEIL, breite * (band.anteil(konflikt.bisMin) - band.anteil(konflikt.vonMin))) - 2f * dp
                if (laenge > 0f) {
                    drawRoundRect(
                        farben.getValue(Spur.WECKER),
                        Offset(links, 16f * dp),
                        Size(laenge, 11f * dp),
                        CornerRadius(6 * dp),
                        style = Stroke(2f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 3f * dp)))
                    )
                }
            }
            band.weckpunkte.forEach { wecker ->
                drawRect(
                    farben.getValue(Spur.WECKER),
                    Offset(breite * band.anteil(wecker.minute) - 1f * dp, 0f),
                    Size(3f * dp, size.height)
                )
            }
        }
        BandAchse(achse)
    }
}

/** Die Zahlen unter dem Band, jede mittig unter ihrer Uhrzeit (Prototyp `.achse`, 11 px). */
@Composable
private fun BandAchse(anteile: List<Pair<Int, Float>>) {
    val farbe = MaterialTheme.colorScheme.onSurfaceVariant
    Layout(
        content = { anteile.forEach { (stunde, _) -> Text(stunde.toString(), fontSize = 11.sp, color = farbe, maxLines = 1, softWrap = false) } },
        modifier = Modifier.fillMaxWidth()
    ) { messbar, constraints ->
        val platten = messbar.map { it.measure(Constraints()) }
        val breite = constraints.maxWidth
        layout(breite, platten.maxOf { it.height }) {
            platten.forEachIndexed { i, p -> p.placeRelative((breite * anteile[i].second).roundToInt() - p.width / 2, 0) }
        }
    }
}

/** Eine Wecker-Zeile: Uhrzeit, was er tut, und - nur am naechsten - „Nicht wecken“. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EintragZeile(eintrag: WeckerEintrag, mehrereSchichten: Boolean, aktionen: TagesAktionen) {
    val wecker = eintrag as? WeckerEintrag.Wecker
    val uebersprungen = eintrag is WeckerEintrag.Uebersprungen
    // Stumm, entfallen oder abgeschaltet: die Uhrzeit wird durchgestrichen - additiv zum Text, der
    // es ausschreibt (die Farbe allein truege die Aussage nicht fuer jeden).
    val klingeltNicht = uebersprungen || wecker?.still == true || wecker?.entfaelltDurchFreigabe == true
    val uhrzeit = when (eintrag) {
        is WeckerEintrag.Wecker -> eintrag.uhrzeit
        is WeckerEintrag.Uebersprungen -> eintrag.uhrzeit
        is WeckerEintrag.Schlummert -> eintrag.uhrzeit
    }

    InhaltUndBedienung(
        inhalt = { modifier ->
            Row(
                modifier = modifier,
                horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_MEDIUM),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Tabellarische Ziffern statt Monospace: die Zeiten stehen buendig untereinander,
                // ohne dass der Doppelpunkt eine volle Zeichenbreite bekommt ("05 : 30").
                Text(
                    uhrzeit(uhrzeit),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (klingeltNicht) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (klingeltNicht) TextDecoration.LineThrough else null
                )
                // Zeilenabstand wie im TagKopf: bei 320 dp und Schrift 1,3 brechen die gefuellten
                // Etiketten um und stiessen sonst Flaeche an Flaeche aneinander.
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_SMALL),
                    verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_EXTRA_SMALL),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (wecker != null) {
                        Text(
                            weckerArt(wecker, mehrereSchichten),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (eintrag is WeckerEintrag.Schlummert) {
                        Text(
                            SCHLUMMERT_ART,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    weckerEtiketten(eintrag).forEach { Etikett(it.text, it.ton) }
                }
            }
        },
        untereinanderAusrichtung = Alignment.Start
    ) {
        when {
            wecker?.nichtWeckenMoeglich == true -> KartenKnopf(
                text = "Nicht wecken",
                laeuft = aktionen.skipLaeuft,
                enabled = !aktionen.gesperrt,
                onClick = { aktionen.onNichtWecken(wecker.triggerTime) }
            )
            uebersprungen -> KartenKnopf(
                text = "Doch wecken",
                laeuft = aktionen.skipLaeuft,
                enabled = !aktionen.gesperrt,
                onClick = aktionen.onDochWecken
            )
        }
    }
}

/**
 * Die Knoepfe an Wecker- und Tageszeilen („Nicht wecken“, „Doch wecken“, „Zurücknehmen“): ein
 * umrandeter Kompaktknopf wie „Probehören“ und „Dienst fällt aus“ - als reiner Textknopf sah er am
 * Fairphone anders aus als alle uebrigen und stand allein am Rand (14.10.2026). Das 48-dp-Ziel
 * bringt `OutlinedButton` ueber `minimumInteractiveComponentSize` selbst mit.
 *
 * Laeuft der Vorgang, dreht sich ein Kreis UEBER der unsichtbar weiter gesetzten Beschriftung: der
 * Knopf behaelt seine Breite, die Zeile springt nicht.
 */
@Composable
private fun KartenKnopf(text: String, laeuft: Boolean, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = CompactContentPadding) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alpha(if (laeuft) 0f else 1f)
            )
            if (laeuft) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        }
    }
}

/** Ein Satz in der gedaempften Farbe der Kartentexte. */
@Composable
private fun GedaempfterText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
