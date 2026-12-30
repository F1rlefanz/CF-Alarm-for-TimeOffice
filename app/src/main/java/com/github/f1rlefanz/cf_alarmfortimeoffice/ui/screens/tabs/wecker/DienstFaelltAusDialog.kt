package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.TagFreigabeUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.text.kurzesDatum
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * #142 / Umbau E10 (#288): „Dienst fällt aus“ für einen Zeitraum. Die reinen Teile (Auswahl,
 * Gültigkeit, Texte, Zellen des Monatsrasters) stehen oben, damit sie als JVM-Test prüfbar sind -
 * Compose lässt sich in diesem Modul nicht rendern; der Composable setzt nur zusammen.
 */

// ---- Texte (Prototyp `freigabe.offen`, BILDSCHIRME.md B4f) -------------------------------

internal const val DIENST_FAELLT_AUS_TITEL: String = "Dienst fällt aus"
internal const val ZEITRAUM_ABBRECHEN: String = "Abbrechen"
internal const val ZEITRAUM_FREIGEBEN: String = "Freigeben"
internal const val MONAT_ZURUECK: String = "Vorheriger Monat"
internal const val MONAT_VOR: String = "Nächster Monat"
internal val WOCHENTAGE_KURZ: List<String> = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

/**
 * #142: Tage von [von] bis [bis] einschliesslich - dieselbe Zaehlung wie
 * `TagFreigabeUseCase.freigebenZeitraum`, sonst liesse der Dialog einen Zeitraum zu, den der
 * UseCase abweist (oder umgekehrt).
 */
private fun anzahlTage(von: LocalDate, bis: LocalDate): Long = ChronoUnit.DAYS.between(von, bis) + 1

/**
 * PURE, TESTBAR: darf „Freigeben“ getippt werden? Beginn ist Pflicht, ein fehlendes Ende heisst
 * „nur dieser Tag“. Die Obergrenze prueft diese Funktion, nicht das Raster: ein Tipp kennt den
 * Beginn nur ueber die Auswahl, und ein zu langer Zeitraum soll sichtbar bleiben (die Zeile darunter
 * sagt, warum der Knopf gesperrt ist).
 */
internal fun zeitraumGueltig(von: LocalDate?, bis: LocalDate?): Boolean {
    if (von == null) return false
    val ende = bis ?: von
    return !ende.isBefore(von) && anzahlTage(von, ende) <= TagFreigabeUseCase.MAX_ZEITRAUM_TAGE
}

/**
 * PURE, TESTBAR: die Zeile unter dem Kalender. Sie sagt, was „Freigeben“ jetzt tut - oder warum
 * der Knopf gesperrt ist (ein ausgegrauter Knopf ohne Grund daneben waere ein toter Knopf).
 */
internal fun zeitraumZusammenfassung(von: LocalDate?, bis: LocalDate?): String {
    if (von == null || (bis != null && bis.isBefore(von))) {
        return "Wähle den ersten Tag, bei mehreren Tagen auch den letzten."
    }
    val ende = bis ?: von
    val tage = anzahlTage(von, ende)
    return when {
        tage > TagFreigabeUseCase.MAX_ZEITRAUM_TAGE ->
            "Höchstens ${TagFreigabeUseCase.MAX_ZEITRAUM_TAGE} Tage auf einmal."
        tage == 1L -> "${kurzesDatum(von)}: kein Wecker aus dem Dienstplan, eigene Wecker bleiben."
        else -> "${kurzesDatum(von)} – ${kurzesDatum(ende)} ($tage Tage): kein Wecker aus dem " +
            "Dienstplan, eigene Wecker bleiben."
    }
}

// ---- Auswahl ------------------------------------------------------------------------------

/** Der gewaehlte Zeitraum: Beginn gesetzt, Ende optional (fehlt es, gilt nur der Beginn-Tag). */
internal data class ZeitraumAuswahl(val von: LocalDate? = null, val bis: LocalDate? = null)

/**
 * PURE, TESTBAR: was ein Tipp auf [tag] aus der [auswahl] macht - wie `tippe` im Prototyp.
 * Erster Tipp = Beginn, zweiter ab Beginn (auch derselbe Tag) = Ende; ein FRUEHERER Tag oder ein
 * Tipp nach vollstaendigem Zeitraum beginnt neu. Gesperrte Tage (vor heute) erreichen diese
 * Funktion nie: das Raster nimmt sie aus der Bedienung.
 */
internal fun tippeTag(auswahl: ZeitraumAuswahl, tag: LocalDate): ZeitraumAuswahl {
    val von = auswahl.von
    return when {
        von == null || auswahl.bis != null -> ZeitraumAuswahl(von = tag)
        tag.isBefore(von) -> ZeitraumAuswahl(von = tag)
        else -> ZeitraumAuswahl(von = von, bis = tag)
    }
}

/**
 * PURE, TESTBAR: womit der Dialog öffnet. Der runde Knopf der Karte öffnet OHNE Beginn (`null`):
 * der erste Tipp ist dann der Beginn, wie im Prototyp (`kalVon: null`). „Mehrere Tage …“ aus dem
 * Tag-Fenster übergibt den Tag, den der Nutzer schon angetippt hat; er ist der Beginn. Ein Tag vor
 * heute gilt als heute (gesperrt wäre er ohnehin).
 */
internal fun startAuswahl(beginn: LocalDate?, heute: LocalDate): ZeitraumAuswahl =
    ZeitraumAuswahl(von = beginn?.let { maxOf(it, heute) })

/** Der Monat, in dem der Dialog öffnet: der des Beginns, sonst der von heute. */
internal fun startMonat(beginn: LocalDate?, heute: LocalDate): YearMonth =
    YearMonth.from(maxOf(beginn ?: heute, heute))

// ---- Monatsraster -------------------------------------------------------------------------

/** Wie eine Zelle zur Auswahl steht: Beginn und Ende sind gefuellt, dazwischen ein Band. */
internal enum class ZellenLage { NICHT_GEWAEHLT, BEGINN_ODER_ENDE, DAZWISCHEN }

/**
 * Ein Tag im Raster. [code] ist der volle Kalender-Code des Tages (leer = nichts geladen), die
 * Oberflaeche kuerzt ihn mit „…“; [beschreibung] ist die Inhaltsbeschreibung der Zelle und nennt
 * ihn ganz.
 */
internal data class TagesZelle(
    val datum: LocalDate,
    val gesperrt: Boolean,
    val heute: Boolean,
    val lage: ZellenLage,
    val code: String,
    val beschreibung: String
)

private fun lageVon(auswahl: ZeitraumAuswahl, tag: LocalDate): ZellenLage {
    val von = auswahl.von ?: return ZellenLage.NICHT_GEWAEHLT
    val bis = auswahl.bis
    return when {
        tag == von || tag == bis -> ZellenLage.BEGINN_ODER_ENDE
        bis != null && tag.isAfter(von) && tag.isBefore(bis) -> ZellenLage.DAZWISCHEN
        else -> ZellenLage.NICHT_GEWAEHLT
    }
}

private fun monatsName(monat: java.time.Month): String =
    monat.getDisplayName(TextStyle.FULL_STANDALONE, Locale.GERMAN)

/** „Januar 2027“ - der Titel ueber dem Raster. */
internal fun monatsTitel(monat: YearMonth): String = "${monatsName(monat.month)} ${monat.year}"

/**
 * Vor dem Monat von [heute] gibt es nichts zu waehlen (jeder Tag dort ist gesperrt) - dorthin
 * blaettert niemand zurueck.
 */
internal fun kannZurueckBlaettern(monat: YearMonth, heute: LocalDate): Boolean =
    monat.isAfter(YearMonth.from(heute))

/**
 * PURE, TESTBAR: die Zellen eines Monats in Wochenreihen zu je sieben, `null` = Leerzelle vor dem
 * Ersten und nach dem Letzten. Der Wochentag kommt aus `DayOfWeek.value` (Montag = 1), nicht aus
 * der Locale des Geraets: die Spalten heissen fest Mo-So.
 */
internal fun monatsZellen(
    monat: YearMonth,
    heute: LocalDate,
    auswahl: ZeitraumAuswahl,
    codes: Map<LocalDate, String>
): List<TagesZelle?> {
    val zellen = ArrayList<TagesZelle?>(42)
    repeat(monat.atDay(1).dayOfWeek.value - 1) { zellen += null }
    for (tag in 1..monat.lengthOfMonth()) {
        val datum = monat.atDay(tag)
        val code = codes[datum].orEmpty()
        zellen += TagesZelle(
            datum = datum,
            gesperrt = datum.isBefore(heute),
            heute = datum == heute,
            lage = lageVon(auswahl, datum),
            code = code,
            beschreibung = "$tag. ${monatsName(monat.month)}" + if (code.isEmpty()) "" else ", $code"
        )
    }
    while (zellen.size % WOCHENTAGE_KURZ.size != 0) zellen += null
    return zellen
}

// ---- Oberflaeche --------------------------------------------------------------------------

/**
 * #142: Auswahl eines Zeitraums fuer „Dienst fällt aus“ - Beginn Pflicht, Ende optional (= nur
 * ein Tag), frueheste Auswahl heute, hoechstens [TagFreigabeUseCase.MAX_ZEITRAUM_TAGE] Tage.
 *
 * Umbau E10 (#288): ein EIGENES Monatsraster statt des Material-`DateRangePicker` - der zeigt keine
 * Codes je Tag. Unter jeder Tageszahl steht der Kalender-Code des Tages ([codes], aus
 * [tagesCodes]); gewaehlt wird wie im Prototyp (`tippe`), siehe [tippeTag].
 *
 * Ein eigener Dialog statt des geteilten `DatePickerDialog` aus `ui.components`: den nutzt der
 * manuelle Wecker weiter fuer EINEN Tag. Zurueck schliesst den Dialog von selbst
 * (`onDismissRequest`, ein `Dialog` ist ein eigenes Fenster) - ein neuer `NavigationState` entsteht
 * nicht.
 *
 * VOLLBILD statt des Material3-`DatePickerDialog`: der setzt seiner Flaeche in Material3 1.4.0
 * `requiredWidth(360.dp)` (DatePickerDialog.android.kt), bei 320 dp (Fairphone mit grosser
 * Anzeige) ragte er 20 dp je Seite aus dem Fenster. Das Raster hier teilt die Breite in sieben
 * gleiche Spalten, bei 320 dp rund 43 dp je Zelle, mindestens 48 dp hoch.
 *
 * Kein Tag vor heute: eine Freigabe in der Vergangenheit raeumte der Store beim naechsten Lesen
 * sofort weg, der Tap bliebe sichtbar wirkungslos (Hergang cfalarm-wecker-und-boot/reference/
 * tag-freigeben.md). Die Zellen sind dann nicht anklickbar.
 *
 * Der Zustand (Auswahl, Monat) ueberlebt Drehen und Dunkelmodus als Epochentage - ein `LocalDate`
 * laesst sich nicht im Bundle sichern.
 *
 * @param beginn vorausgewaehlter erster Tag - nur bei „Mehrere Tage …“ (der Tag, den der Nutzer schon
 *   angetippt hat); der runde Knopf der Karte uebergibt `null`, dann ist der erste Tipp der Beginn
 *   (Prototyp `kalVon: null`, siehe [startAuswahl]). Der Dialog oeffnet im Monat des Beginns, sonst
 *   in dem von heute.
 * @param codes Kalender-Code je Tag; ein Tag ohne geladene Termine fehlt (Zelle ohne Code).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DienstFaelltAusDialog(
    beginn: LocalDate?,
    heute: LocalDate,
    codes: Map<LocalDate, String>,
    onFreigeben: (von: LocalDate, bis: LocalDate) -> Unit,
    onAbbrechen: () -> Unit
) {
    var vonTag by rememberSaveable { mutableStateOf(startAuswahl(beginn, heute).von?.toEpochDay()) }
    var bisTag by rememberSaveable { mutableStateOf<Long?>(null) }
    var monatsErster by rememberSaveable { mutableLongStateOf(startMonat(beginn, heute).atDay(1).toEpochDay()) }

    val auswahl = ZeitraumAuswahl(vonTag?.let(LocalDate::ofEpochDay), bisTag?.let(LocalDate::ofEpochDay))
    val monat = YearMonth.from(LocalDate.ofEpochDay(monatsErster))
    val gueltig = zeitraumGueltig(auswahl.von, auswahl.bis)
    val zellen = remember(monat, heute, auswahl, codes) { monatsZellen(monat, heute, auswahl, codes) }

    Dialog(
        onDismissRequest = onAbbrechen,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Scrollbar: bei grosser Schrift oder im Querformat bleiben die Knoepfe darunter erreichbar.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        DIENST_FAELLT_AUS_TITEL,
                        style = MaterialTheme.typography.titleLarge,
                        // Prototyp `.t`: der Titel ist fett (700), der Monat darunter klein und grau.
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .semantics { heading() }
                            .padding(start = 24.dp, end = 24.dp, top = 16.dp)
                    )
                    MonatsKopf(
                        titel = monatsTitel(monat),
                        kannZurueck = kannZurueckBlaettern(monat, heute),
                        onZurueck = { monatsErster = monat.minusMonths(1).atDay(1).toEpochDay() },
                        onVor = { monatsErster = monat.plusMonths(1).atDay(1).toEpochDay() }
                    )
                    Wochenkopf()
                    zellen.chunked(WOCHENTAGE_KURZ.size).forEach { woche ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .padding(horizontal = 8.dp)
                        ) {
                            woche.forEach { zelle ->
                                if (zelle == null) {
                                    Box(modifier = Modifier.weight(1f))
                                } else {
                                    TagesZelleAnsicht(
                                        zelle = zelle,
                                        modifier = Modifier.weight(1f),
                                        onTipp = {
                                            val neu = tippeTag(auswahl, zelle.datum)
                                            vonTag = neu.von?.toEpochDay()
                                            bisTag = neu.bis?.toEpochDay()
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        zeitraumZusammenfassung(auswahl.von, auswahl.bis),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp)
                    )
                }
                // Paar rechts unten wie im Prototyp (`justify-content: flex-end; gap: 10px`); FlowRow statt
                // KnopfZeile, weil KnopfZeile die Zeile fuellt - bricht das Paar bei grosser Schrift um,
                // stehen die Knoepfe rechtsbuendig untereinander, nichts wird gekuerzt.
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    TextButton(onClick = onAbbrechen) { Text(ZEITRAUM_ABBRECHEN) }
                    TextButton(
                        onClick = {
                            val von = auswahl.von
                            if (von != null && gueltig) onFreigeben(von, auswahl.bis ?: von)
                        },
                        enabled = gueltig
                    ) { Text(ZEITRAUM_FREIGEBEN) }
                }
            }
        }
    }
}

/** Monat mit Blaettern: Pfeil zurueck, Titel („Januar 2027“), Pfeil vor - je 48 dp Beruehrungsziel. */
@Composable
private fun MonatsKopf(
    titel: String,
    kannZurueck: Boolean,
    onZurueck: () -> Unit,
    onVor: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onZurueck, enabled = kannZurueck) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = MONAT_ZURUECK)
        }
        Text(
            titel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            // Wer blaettert, hoert den neuen Monat, ohne ihn zu suchen.
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        IconButton(onClick = onVor) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = MONAT_VOR)
        }
    }
}

/** Mo-So ueber den sieben Spalten. */
@Composable
private fun Wochenkopf() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
    ) {
        WOCHENTAGE_KURZ.forEach { tag ->
            Text(
                tag,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            )
        }
    }
}

/**
 * Eine Zelle: Tageszahl, darunter der Code (eine Zeile, mit „…“ gekuerzt - die Inhaltsbeschreibung
 * nennt ihn ganz). Gesperrte Tage sind nicht anklickbar und gedaempft; Beginn und Ende gefuellt,
 * die Tage dazwischen als Band, heute mit Rand.
 */
@Composable
private fun TagesZelleAnsicht(zelle: TagesZelle, modifier: Modifier, onTipp: () -> Unit) {
    val farben = MaterialTheme.colorScheme
    val gewaehlt = zelle.lage != ZellenLage.NICHT_GEWAEHLT
    val flaeche: Color = when (zelle.lage) {
        ZellenLage.BEGINN_ODER_ENDE -> farben.primary
        ZellenLage.DAZWISCHEN -> farben.primaryContainer
        ZellenLage.NICHT_GEWAEHLT -> Color.Transparent
    }
    val textFarbe: Color = when {
        zelle.gesperrt -> farben.onSurface.copy(alpha = 0.38f)
        zelle.lage == ZellenLage.BEGINN_ODER_ENDE -> farben.onPrimary
        else -> farben.onSurface
    }
    // Wie `.kz-mitte` im Prototyp: das Band faerbt nur den Grund, Zahl und Code bleiben neutral.
    val codeFarbe: Color =
        if (zelle.gesperrt || zelle.lage == ZellenLage.BEGINN_ODER_ENDE) textFarbe else farben.onSurfaceVariant
    // Wie `.kz.ende` / `.kz-mitte` im Prototyp: Beginn und Ende sind rund, das Band dazwischen ist
    // eckig und laeuft innerhalb der Woche ohne Luecke durch (nur Abstand zwischen den Reihen).
    val form = if (zelle.lage == ZellenLage.DAZWISCHEN) RectangleShape else RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .padding(vertical = 2.dp)
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .clip(form)
            .background(flaeche)
            .then(
                // `.kz.heute`: ein Ring um heute, solange es nicht selbst gewaehlt ist.
                if (zelle.heute && !gewaehlt) Modifier.border(BorderStroke(1.5.dp, farben.onSurface), form) else Modifier
            )
            .clickable(enabled = !zelle.gesperrt, role = Role.Button, onClick = onTipp)
            .semantics {
                contentDescription = zelle.beschreibung
                selected = gewaehlt
            }
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            zelle.datum.dayOfMonth.toString(),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (zelle.lage == ZellenLage.BEGINN_ODER_ENDE) FontWeight.ExtraBold else null,
            color = textFarbe
        )
        // Ohne Code keine zweite Zeile: die Zahl steht dann in der Mitte der Zelle (Prototyp `.kz`).
        if (zelle.code.isNotEmpty()) {
            Text(
                zelle.code,
                style = MaterialTheme.typography.labelSmall,
                color = codeFarbe,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Beginn und Ende sind rund (22 dp): auf Hoehe der Code-Zeile ist die Form schmaler als
                // die Zelle, die aeusseren Buchstaben eines langen Codes („IMCZ“ bei 320 dp und Schrift
                // 1,3) beruehrten sonst die Rundung. Der Abstand laesst „…“ greifen, bevor die Form
                // abschneidet; ein Code von normaler Laenge („IMCF“ bei 320 dp) passt weiter ganz.
                modifier = if (zelle.lage == ZellenLage.BEGINN_ODER_ENDE) Modifier.padding(horizontal = 3.dp) else Modifier
            )
        }
    }
}
