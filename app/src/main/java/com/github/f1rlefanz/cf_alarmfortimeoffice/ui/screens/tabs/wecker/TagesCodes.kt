package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftDefinition
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import java.time.LocalDate

/**
 * Umbau E10 (#288): der Kalender-Code je Tag - die Zeile unter der Tageszahl im Monatskalender von
 * „Dienst fällt aus“ (z. B. „F“, „IMCF“, „N“). Die Tagesbänder (#289) rechnen über dieselbe Funktion.
 *
 * PURE, TESTBAR: gelesen wird nur, was die App schon geladen hat ([events], Ortszeit der
 * Systemzone, wie das Repository sie liefert). Es gibt KEIN neues gespeichertes Feld: der Code ist
 * der Titel des Termins, nicht eine Eigenschaft des Typs.
 *
 * - **Was zählt:** ein Termin, den ein AKTIVER Typ außer Ignorieren erkennt (`matchesKeywords`),
 *   Krank eingeschlossen. Ein Einschluss, kein Ausschluss über `istIgnorierterTermin`: „F TB“ ist
 *   mit Dienst F und Ignorieren TB eine Schicht F (die Engine fragt Ignorieren erst NACH der
 *   Schichtsuche, #167), und sein Code gehört in den Tag. Ein Termin ohne Typ (noch nicht
 *   eingeordnet) oder nur von einem ausgeschalteten Typ getroffen hat keinen Code.
 * - **Welcher Tag:** der Kalendertag des BEGINNS. Ein Nachtdienst von 21:00 bis 07:00 steht nur an
 *   seinem Beginntag, der Folgetag bleibt leer.
 * - **Mehrere an einem Tag:** die Titel in der Reihenfolge des Beginns, mit „/“ verbunden. Gleiche
 *   Titel werden NICHT zusammengelegt (nicht Teil der Festlegung): zwei Termine sind zwei Termine.
 * - **Tage ohne geladene Termine fehlen** in der Tabelle - „leer“ heißt hier „nichts geladen“, nicht
 *   „frei“. Die Terminliste der App ist standardmäßig ein Präfix (10 je Kalender); wie weit die
 *   Codes reichen, bestimmt allein, was `CalendarViewModel` geladen hat.
 */
internal fun tagesCodes(
    events: List<CalendarEvent>,
    definitions: List<ShiftDefinition>
): Map<LocalDate, String> {
    // Einmal gefiltert statt je Termin: `kategorie` ist ein berechneter Getter.
    val erkennende = definitions.filter { it.isEnabled && it.kategorie != ShiftKategorie.IGNORIEREN }
    if (erkennende.isEmpty()) return emptyMap()
    return events
        .filter { termin -> termin.title.isNotBlank() && erkennende.any { it.matchesKeywords(termin.title) } }
        // `sortedBy` ist stabil: bei gleichem Beginn bleibt die Reihenfolge der Eingabe.
        .sortedBy { it.startTime }
        .groupBy({ it.startTime.toLocalDate() }, { it.title.trim() })
        .mapValues { (_, titel) -> titel.joinToString("/") }
}
