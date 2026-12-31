package com.github.f1rlefanz.cf_alarmfortimeoffice.tagesleiste

import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimWindowResolver
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimWindowResolver.SpanHerkunft
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.HellZeitpunkt
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.OHNE_TAGESLICHT
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.TypDimmQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.dnd.DndTypSchalter
import com.github.f1rlefanz.cf_alarmfortimeoffice.dnd.dndFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.SHIFT_ID_PRAEFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.eigeneLichtRegeln
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftKategorie
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.reinerSchichtname
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufbereitschaftAbfrage
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpan
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.github.f1rlefanz.cf_alarmfortimeoffice.dnd.DndQuelle as DndFensterQuelle

/*
 * Die TAGESBAENDER des Bereichs "Wecker" (Umbau #285, SPEC E10 und 3.4): was an jedem Kalendertag
 * WIRKLICH passiert - Eintrag, Dimmen, "Nicht stoeren", Licht, Ruf-Abfrage, die Weckpunkte, die
 * Ereignisse und die Dimm-Konflikte. Vorlage ist die Rechenlogik `woche`/`konflikte` des Prototyps
 * (`Main.dc.html` Zeilen 967-1011), gerechnet wird aber NICHT nach dem Prototyp, sondern ueber
 * dieselben Funktionen, die die App beim Ausfuehren benutzt:
 *
 * - Dimmen: `DimWindowResolver.buildRuleSpansMitHerkunft` mit den Regeln aus [TypDimmQuelle], den
 *   Schichtspannen ohne die freigegebenen Tage (`FreieTageStore.filtereSpannen`) und der Zeitleiste
 *   aller Weckzeiten - genau so zusammengesetzt wie in `DimScheduleUseCase.computeWindowsIntern`.
 * - "Nicht stoeren": [dndFenster], die aus `DndScheduleUseCase.computeWindows` herausgeloeste reine
 *   Funktion; "Solange gedimmt wird" bekommt die Dimm-Zeitleiste OHNE Nachlauf und ohne Tageslicht,
 *   nach Herkunft gefiltert und vereint wie `previewTimelineWithStatus`.
 * - Ruf-Abfrage: `RufbereitschaftAbfrage.istRufSpanne` und `vortagsAnker` (ab 18:00 am Vortag, #272)
 *   bis zum Ende der Spanne, ueber dieselben gefilterten Spannen wie die Kette.
 * - Licht: [licht] (mit [geltendeLichtRegeln]) um die ECHTE Weckzeit jedes Weckers, der klingelt; bei
 *   einem eigenen Wecker mit dessen Regeln, zugeordnet ueber die Kennung (#294, siehe [lichtUm]).
 * - Eintrag: die Schichtspannen; Weckpunkte (laut/still): der Alarm-Bestand, aktive Wecker ohne die,
 *   die `AlarmUseCase.istTagFreigegeben` beim Klingeln abweist (manuelle bleiben).
 * Der Mustertag der Typ-Seite (`tagesleiste()`) ist bewusst NICHT die Quelle.
 *
 * ZWEI FUNKTIONEN (Festlegung des Betreuers): [baender] rechnet FORTLAUFEND ueber [von, bis) mit
 * echten Zeitpunkten (Epoch-Millis) - der Zeitstrahl der Uebersicht (Etappe 7) braucht genau das -,
 * [inKalendertage] schneidet das Ergebnis in Kalendertage 0-24 Uhr der lokalen Zone. Ein Tag mit
 * Zeitumstellung hat seine echte Laenge (23 h oder 25 h, [Tagesband.minutenAmTag]); jede Minute
 * dort ist VERSTRICHENE Zeit seit 00:00, und Anteile beziehen sich darauf ([Tagesband.anteil]).
 * `Balken`, `Weckpunkt` und `Ereignis` sind die Typen der Tagesleiste, hier aber in dieser Einheit -
 * NICHT in Minuten ab 18:00 am Vortag wie auf der Typ-Seite.
 *
 * LESEFEHLER. Jede Quelle ist eine [Quelle]. Ist eine unlesbar, fehlen die Spuren, die von ihr
 * abhaengen ([Baender.nichtLesbar]), und jeder Tag traegt sie - nie still leer. Den Satz dazu
 * ("Gerade nicht lesbar: …") formuliert die Oberflaeche mit `TagesleisteTexte.nichtLesbar`, derselben
 * Funktion wie die Tagesleiste: `tagesleiste/` ist ein Hintergrund-Paket und darf `ui.` nicht
 * importieren (`tools/invarianten/pruefe_code.py`), und ein zweiter Wortlaut wuerde auseinanderlaufen.
 * Abhaengigkeiten wie zur Laufzeit: Eintrag und Ruf-Abfrage brauchen die Spannen (Ruf auch die
 * Konfiguration), Dimmen Konfiguration, Spannen und - sobald ein Typ ein Fenster hat - den Alarm-Bestand
 * (der Dimmer bricht ohne ihn ab), "Nicht stoeren" dieselben, den Bestand aber nur fuer "Solange
 * gedimmt wird"; Wecker den Bestand, Licht Bestand, Konfiguration und Lichtquelle. Die freigegebenen
 * Tage sind keine [Quelle]: `FreieTageStore` degradiert einen Lesefehler selbst auf "keine Freigabe",
 * und genau so rechnet die Laufzeit.
 *
 * DIMM-KONFLIKTE. Zwei Arten, beide mit einem Satz, der die Regel nennt, die der Code anwendet:
 * - "Dieselbe Nacht gehoert zwei Tagen": eine Spanne eines Tages ueberlappt die eines ANDEREN Tages mit
 *   einem anderen Typ (wie der Prototyp: gleicher Typ an Nachbartagen ist kein Konflikt). Beide
 *   Spannen wirken; wo sie sich ueberlappen, gilt die dunkelste - `DimWindowResolver.activeSpan`
 *   (`maxWithOrNull(compareBy({ it.strength }, { it.warmth }))`), dieselbe Regel in `mergeToTimeline`.
 *   Darum "Es gilt das staerkere", bei gleicher Staerke "Beide gleich stark".
 *   `findRuleConflicts` sieht diesen Fall NICHT: es vergleicht nur Schichten DESSELBEN Kalendertags.
 * - Derselbe Tag, zwei Typen ([DimWindowResolver.findRuleConflicts], dieselbe Auswahl `regelFuerTag`
 *   wie die Wirkung): es gilt der Typ mit der frueheren Weckzeit, der andere dimmt an diesem Tag gar
 *   nicht. Bereich ist der ganze Kalendertag.
 * Welchem Tag eine Spanne gehoert, sagt `buildRuleSpansMitHerkunft` nicht; [dimmSpannenJeTag] rechnet
 * deshalb je Tag zweimal (Horizont 1 minus Horizont 0, wie `rechne()` in TagesleisteDimmenDnd.kt) -
 * vereinigt ist das genau der Lauf ueber den ganzen Zeitraum. Jeder Lauf schreibt bei einem
 * Gleicher-Tag-Konflikt die WARN-Zeile des Resolvers; ein solcher Tag steht damit mehrfach im Log.
 *
 * DER BEZUG im Konflikttext ("die Nacht davor", "den Abend danach", "die Zeit nach dem Dienst") kommt
 * aus der LAGE der gerechneten Spanne zu ihrem Tag ([bezugVon]), nicht aus der Form des Fensters:
 * die Abbildung Fenster -> "Wann" (`DimFensterAbbildung`) liegt in `ui/`. Die Lage sagt, was die
 * Woerter meinen: beginnt die Spanne am Dienstende, ist es die Zeit nach dem Dienst; beginnt sie vor
 * der Weckzeit des Tages (ohne Wecker: vor 00:00), die Nacht davor; sonst der Abend danach.
 *
 * NICHT ENTHALTEN, weil es keine Eingabe ist: die Master-Pause, "Naechsten Wecker ueberspringen" und
 * die Erinnerung an TimeOffice am Vorabend. `jetzt` braucht die Rechnung nicht: sie zeigt [von, bis)
 * unabhaengig von der Uhr. Verstrichene Wecker kennt der Alarm-Bestand nicht mehr - ein vergangener
 * Tag hat deshalb keinen Weckpunkt und kein Licht, wohl aber Eintrag, Dimmen und "Nicht stoeren".
 */

/**
 * Alles, woraus die Baender rechnen - als Parameter, nicht aus einem Store (das Bereitstellen ist
 * Sache des ViewModels, #289).
 *
 * @param typen die Schicht-Konfiguration, STRIKT gelesen (`getCurrentShiftConfig()`).
 * @param spannen der `ShiftSpanStore` ROH; die Freigaben filtert die Rechnung selbst.
 * @param wecker der Alarm-Bestand (`AlarmUseCase.getAllAlarms()`).
 * @param licht die Lichtregeln am Typ samt Bridge-Einrichtung, wie fuer die Tagesleiste.
 * @param freieTage die Vereinigung beider Freigabe-Quellen (`FreieTageStore.freieTageNow()`).
 * @param geklingelteWeckzeiten `GeklingelteWeckzeiten.lies()` - sie beenden ein Fenster "bis Weckzeit"
 *   auch nach dem Klingeln, wie im Dimmer.
 * @param tageslicht der Tageslicht-Stand; `null` = kein Ort (voller Nachlauf, jede Lichtregel zaehlt).
 * @param vorgabeWaerme `dim_warmth`; nur der Gleichstand zweier Spannen haengt daran.
 * @param eigeneWecker die eigenen Wecker (`EigeneWeckerStore.lesen()`, #293): ihre Dimm-Fenster rechnet
 *   [TypDimmQuelle] mit, wie im Dimmer. Unlesbar = Dimmen und "Nicht stoeren" nicht lesbar, wie zur
 *   Laufzeit (der Dimmer rechnet dann gar nicht). Seit #294 auch fuer die Licht-Spur: unlesbar und ein
 *   eigenes Vorkommen im Bestand = Licht nicht lesbar (sein Licht haengt an dieser Liste).
 */
data class TagesbandEingabe(
    val typen: Quelle<ShiftConfig>,
    val spannen: Quelle<List<ShiftSpan>>,
    val wecker: Quelle<List<AlarmInfo>>,
    val licht: Quelle<LichtQuelle>,
    val zone: ZoneId,
    val freieTage: Set<LocalDate> = emptySet(),
    val geklingelteWeckzeiten: List<Long> = emptyList(),
    val tageslicht: TageslichtStand? = null,
    val vorgabeWaerme: Int = DimOverlayPrefs.DEFAULT_WARMTH,
    val eigeneWecker: Quelle<List<EigenerWecker>> = Quelle.Bekannt(emptyList())
)

/** Ein Balken mit echten Grenzen ([von] einschliesslich, [bis] ausschliesslich, Epoch-Millis). */
data class BandStueck(val spur: Spur, val von: Long, val bis: Long)

/** Ein Wecker, der klingelt ([still] = stummer Wecker: kein Ton, Licht und Co. laufen trotzdem). */
data class BandWeckpunkt(val zeit: Long, val still: Boolean)

/** Ein Ereignis mit echtem Zeitpunkt; [text] im Stil der Tagesleiste. */
data class BandEreignis(val zeit: Long, val spur: Spur, val text: String)

/** Ein Dimm-Konflikt: der Bereich, in dem er gilt, und der Satz fuer den Nutzer. */
data class DimmKonflikt(val von: Long, val bis: Long, val text: String)

/** Das fortlaufende Ergebnis von [baender]: alles, was [von, bis) beruehrt. */
data class Baender(
    val von: Long,
    val bis: Long,
    val zone: ZoneId,
    val stuecke: List<BandStueck>,
    val weckpunkte: List<BandWeckpunkt>,
    val konflikte: List<DimmKonflikt>,
    val ereignisse: List<BandEreignis>,
    /** Die Spuren, deren Quelle sich nicht lesen liess - sie fehlen in [stuecke]. */
    val nichtLesbar: List<Spur>,
    val freieTage: Set<LocalDate>
)

/** Ein Konflikt auf einem Tag: Minuten seit 00:00 dieses Tages, [beginntHier] = der Hinweis gehoert hierher. */
data class KonfliktBereich(val vonMin: Int, val bisMin: Int, val text: String, val beginntHier: Boolean)

/**
 * Ein Kalendertag 0-24 Uhr. Alle Minuten sind verstrichene Minuten seit 00:00 dieses Tages.
 *
 * @param minutenAmTag 1440, an den Tagen der Zeitumstellung 1380 bzw. 1500.
 * @param nichtLesbar die Spuren, die hier fehlen, weil ihre Quelle unlesbar ist; der Satz dazu kommt
 *   aus `TagesleisteTexte.nichtLesbar`.
 * @param freigegeben der Tag ist freigegeben ("Dienst faellt aus"); er rechnet wie ein freier Tag.
 */
data class Tagesband(
    val datum: LocalDate,
    val minutenAmTag: Int,
    val balken: List<Balken>,
    val weckpunkte: List<Weckpunkt>,
    val konflikte: List<KonfliktBereich>,
    val ereignisse: List<Ereignis>,
    val nichtLesbar: List<Spur>,
    val freigegeben: Boolean
) {
    /** Der Anteil einer Minute an der ECHTEN Laenge dieses Tages (0.0 bis 1.0). */
    fun anteil(minute: Int): Float = minute.toFloat() / minutenAmTag
}

private const val MINUTE_MS = 60_000L

/** So viele Kalendertage rechnet [baender] vor und nach dem Zeitraum mit (Vorabend-Fenster, Blockposition). */
private const val RAND_TAGE = 2L

/** Der Name der festen Zeile im Text, wie ihr Titel auf der Typ-Seite. */
private const val FESTE_ZEILE = "Ohne Kalendereintrag"

private val UHR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** Ein Balken samt Ereignistexten, in echten Zeitpunkten. */
private data class Abschnitt(
    val spur: Spur,
    val von: Long,
    val bis: Long,
    val an: String?,
    val aus: String?,
    /** Ein "Nicht stoeren"-Bereich, den der Ruf-Cutoff gekuerzt hat. */
    val geklippt: Boolean = false
)

/** Eine Dimm-Spanne mit dem Kalendertag, dessen Regel sie erzeugt hat. */
private data class TagesSpanne(val datum: LocalDate, val herkunft: SpanHerkunft, val span: DimWindowResolver.DimSpan)

/**
 * Die Baender ueber [von, bis) (Epoch-Millis, [bis] ausschliesslich). Rein: gleiche Eingabe, gleiches
 * Ergebnis. Gerechnet wird [RAND_TAGE] Tage vor und nach dem Zeitraum, damit ein Fenster vom Vorabend
 * und die Blockposition am Rand stimmen; geliefert wird, was [von, bis) beruehrt.
 */
fun baender(eingabe: TagesbandEingabe, von: Long, bis: Long): Baender {
    require(bis > von) { "bis ($bis) muss nach von ($von) liegen" }
    val zone = eingabe.zone
    val ersterTag = datumVon(von, zone).minusDays(RAND_TAGE)
    val letzterTag = datumVon(bis - 1, zone).plusDays(RAND_TAGE)

    val config = (eingabe.typen as? Quelle.Bekannt)?.wert
    val spannen = (eingabe.spannen as? Quelle.Bekannt)?.wert
        ?.let { FreieTageStore.filtereSpannen(it, eingabe.freieTage, zone) }
    val aktiveWecker = (eingabe.wecker as? Quelle.Bekannt)?.wert?.filter { it.isActive }
    val eigeneWecker = (eingabe.eigeneWecker as? Quelle.Bekannt)?.wert
    val lichtQuelle = (eingabe.licht as? Quelle.Bekannt)?.wert

    val nichtLesbar = mutableSetOf<Spur>()
    val stuecke = mutableListOf<Abschnitt>()
    val zusatz = mutableListOf<BandEreignis>()
    val konflikte = mutableListOf<DimmKonflikt>()

    // WECKER: der Bestand, ohne die Dienst-Wecker eines freigegebenen Tages (Backstop beim Klingeln).
    val klingeln = aktiveWecker?.filterNot { AlarmUseCase.istTagFreigegeben(eingabe.freieTage, it, zone) }
    if (klingeln == null) nichtLesbar += Spur.WECKER
    val lauteWeckzeiten = klingeln.orEmpty().filterNot { it.isSilent }.map { it.triggerTime }.toSet()

    if (spannen == null) nichtLesbar += Spur.EINTRAG else stuecke += eintraege(spannen, zone)

    if (spannen == null || config == null) {
        nichtLesbar += Spur.RUF_ABFRAGE
    } else {
        stuecke += bandVereinen(rufAbfragen(spannen, config, zone))
    }

    if (config == null || spannen == null || eigeneWecker == null) {
        nichtLesbar += Spur.DIMMEN
        nichtLesbar += Spur.NICHT_STOEREN
    } else {
        val quelle = TypDimmQuelle(config, eingabe.vorgabeWaerme, eigeneWecker)
        val schalter = DndTypSchalter(config, eigeneWecker)
        val slots = spannen.map { DimWindowResolver.AlarmSlot(it.alarmTriggerTime, it.shiftName, it.endTime) }
        // Die Vorkommen eigener Wecker im gerechneten Zeitraum (#293) - wie im Dimmer eine eigene
        // Eingabe an den Resolver, ihr Weckzeitpunkt steht in der Zeitleiste.
        val eigene = quelle.eigeneEintraege(
            Instant.ofEpochMilli(tagesbeginn(ersterTag, zone)), Instant.ofEpochMilli(tagesbeginn(letzterTag.plusDays(1), zone)), zone
        )
        // Ohne Fenster liest der Dimmer den Bestand gar nicht - dann haengt an ihm auch nichts.
        val weckzeiten: List<Long>? = when {
            !quelle.hatWirksamesFenster -> emptyList()
            aktiveWecker == null -> null
            else -> (spannen.map { it.alarmTriggerTime } + aktiveWecker.map { it.triggerTime } + eingabe.geklingelteWeckzeiten +
                eigene.map { it.slot.triggerTime })
                .distinct().sorted()
        }
        val tage = generateSequence(ersterTag) { it.plusDays(1) }.takeWhile { !it.isAfter(letzterTag) }.toList()

        if (weckzeiten == null) {
            nichtLesbar += Spur.DIMMEN
        } else if (quelle.hatWirksamesFenster) {
            val hell: HellZeitpunkt = eingabe.tageslicht?.let { it::hellZeitpunkt } ?: OHNE_TAGESLICHT
            val tagesSpannen = tage.flatMap { dimmSpannenJeTag(it, slots, eigene, quelle, zone, weckzeiten, true, hell) }
            stuecke += tagesSpannen.map { t ->
                val name = typName(t.herkunft, config, quelle)
                Abschnitt(
                    Spur.DIMMEN, t.span.range.first, t.span.range.last,
                    an = "Dimmen beginnt – ${t.span.strength} % ($name)",
                    aus = "Dimmen endet ($name)" + if (t.span.range.last in lauteWeckzeiten) " – der Wecker klingelt" else ""
                )
            }
            konflikte += nachtKonflikte(tagesSpannen, slots, eigene, config, quelle, zone)
            konflikte += tagesKonflikte(slots, eigene, quelle, ersterTag, tage.size, zone)
        }

        // "Nicht stoeren": "Solange gedimmt wird" braucht die Dimm-Zeitleiste, also den Bestand.
        val folgtDemDimmer: List<LongRange>? = when {
            !schalter.irgendeinSolangeGedimmt || !quelle.hatWirksamesFenster -> emptyList()
            weckzeiten == null -> null
            else -> DimWindowResolver.mergeToTimeline(
                DimWindowResolver.buildRuleSpansMitHerkunft(
                    alarms = slots,
                    horizonDays = tage.size,
                    today = ersterTag,
                    zone = zone,
                    ruleForShift = quelle::fuerSchicht,
                    ruleForFreeDay = quelle::fuerFreienTag,
                    weckzeiten = weckzeiten,
                    mitWeckzeitNachlauf = false,
                    hellZeitpunkt = OHNE_TAGESLICHT,
                    eigene = eigene
                ).filter { schalter.solangeGedimmt(it.herkunft) }.map { it.span }
            ).map { it.range }
        }
        if (folgtDemDimmer == null) {
            nichtLesbar += Spur.NICHT_STOEREN
        } else {
            // Erst je Fenster kappen (in dndFenster), DANN vereinen - sonst verschluckt ein
            // anschliessender Bereich den Cutoff (Skill cfalarm-dimmer-und-dnd, #193).
            val dnd = bandVereinen(dndFenster(schalter, folgtDemDimmer, spannen, zone).map { f ->
                Abschnitt(
                    Spur.NICHT_STOEREN, f.range.first, f.range.last,
                    an = "„Nicht stören“ an (${if (f.quelle == DndFensterQuelle.DIENSTZEIT) "Kalendereintrag" else "Dimm-Fenster"})",
                    aus = if (f.geklippt) null else "„Nicht stören“ aus",
                    geklippt = f.geklippt
                )
            })
            stuecke += dnd
            dnd.filter { it.geklippt }.forEach {
                zusatz += BandEreignis(it.bis, Spur.NICHT_STOEREN, "„Nicht stören“ endet spätestens jetzt – erreichbar sein (Rufbereitschaft)")
            }
        }
    }

    val eigenesLichtUnbekannt = eigeneWecker == null && klingeln.orEmpty().any { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }
    if (klingeln == null || config == null || lichtQuelle == null || eigenesLichtUnbekannt) {
        nichtLesbar += Spur.LICHT
    } else {
        stuecke += klingeln.flatMap { lichtUm(it, config, eigeneWecker.orEmpty(), lichtQuelle, eingabe.tageslicht, zone) }
    }

    val imZeitraum = { t: Long -> t in von until bis }
    val weckpunkte = klingeln.orEmpty().filter { imZeitraum(it.triggerTime) }.sortedBy { it.triggerTime }
    val ereignisse = buildList {
        stuecke.forEach { s ->
            if (s.an != null && imZeitraum(s.von)) add(BandEreignis(s.von, s.spur, s.an))
            if (s.aus != null && imZeitraum(s.bis)) add(BandEreignis(s.bis, s.spur, s.aus))
        }
        weckpunkte.forEach { w ->
            add(BandEreignis(w.triggerTime, Spur.WECKER, (if (w.isSilent) "Stummer Wecker – " else "Wecker – ") + w.shiftName))
        }
        addAll(zusatz.filter { imZeitraum(it.zeit) })
    }.sortedBy { it.zeit }

    return Baender(
        von = von,
        bis = bis,
        zone = zone,
        stuecke = stuecke.filter { it.bis > von && it.von < bis }.map { BandStueck(it.spur, it.von, it.bis) },
        weckpunkte = weckpunkte.map { BandWeckpunkt(it.triggerTime, it.isSilent) },
        konflikte = konflikte.filter { it.bis > von && it.von < bis }.sortedBy { it.von },
        ereignisse = ereignisse,
        nichtLesbar = Spur.entries.filter { it in nichtLesbar },
        freieTage = eingabe.freieTage
    )
}

/** Schneidet [baender] in die Kalendertage 0-24 Uhr, die [Baender.von] bis [Baender.bis] beruehrt. */
fun inKalendertage(baender: Baender): List<Tagesband> {
    val zone = baender.zone
    val erster = datumVon(baender.von, zone)
    val letzter = datumVon(baender.bis - 1, zone)
    return generateSequence(erster) { it.plusDays(1) }.takeWhile { !it.isAfter(letzter) }.map { datum ->
        val beginn = tagesbeginn(datum, zone)
        val ende = tagesbeginn(datum.plusDays(1), zone)
        fun min(t: Long): Int = Math.floorDiv(t - beginn, MINUTE_MS).toInt()
        val amTag = { t: Long -> t in beginn until ende }
        Tagesband(
            datum = datum,
            minutenAmTag = min(ende),
            balken = baender.stuecke.filter { it.bis > beginn && it.von < ende }
                .map { Balken(it.spur, min(maxOf(it.von, beginn)), min(minOf(it.bis, ende))) },
            weckpunkte = baender.weckpunkte.filter { amTag(it.zeit) }.map { Weckpunkt(min(it.zeit), it.still) },
            konflikte = baender.konflikte.filter { it.bis > beginn && it.von < ende }.map {
                KonfliktBereich(min(maxOf(it.von, beginn)), min(minOf(it.bis, ende)), it.text, beginntHier = amTag(it.von))
            },
            ereignisse = baender.ereignisse.filter { amTag(it.zeit) }
                .map { Ereignis(min(it.zeit), it.spur, uhr(it.zeit, zone), it.text) },
            nichtLesbar = baender.nichtLesbar,
            freigegeben = datum in baender.freieTage
        )
    }.toList()
}

/** Eintrag: je Spanne ein Balken; ein Ganztagstermin (00:00 bis 23:59) laeuft bis 24:00 und hat kein Ende-Ereignis. */
private fun eintraege(spannen: List<ShiftSpan>, zone: ZoneId): List<Abschnitt> = spannen
    .filter { it.endTime > it.startTime }
    .map { s ->
        val ganz = aufMustertag(s, zone)?.ganztaegig == true
        Abschnitt(
            Spur.EINTRAG, s.startTime, if (ganz) s.endTime + MINUTE_MS else s.endTime,
            an = if (ganz) "${s.shiftName} (ganztägig)" else "${s.shiftName} beginnt",
            aus = if (ganz) null else "${s.shiftName} endet"
        )
    }

/**
 * Die stuendliche Abfrage je Rufbereitschafts-Spanne: ab 18:00 am Vortag bis zum Ende der Spanne -
 * dieselben Funktionen und dieselbe Namensmenge (`isOnCall`, exakt verglichen) wie `RufbereitschaftAbfrage.reschedule`.
 */
private fun rufAbfragen(spannen: List<ShiftSpan>, config: ShiftConfig, zone: ZoneId): List<Abschnitt> {
    val rufNamen = config.definitions.filter { it.isOnCall }.map { it.name }.toSet()
    return spannen.filter { RufbereitschaftAbfrage.istRufSpanne(it, rufNamen) }.map {
        Abschnitt(
            Spur.RUF_ABFRAGE, RufbereitschaftAbfrage.vortagsAnker(it.startTime, zone), it.endTime,
            an = "Rufbereitschaft: Kalender wird ab jetzt stündlich geprüft",
            aus = "Stündliche Prüfung endet"
        )
    }
}

/**
 * Die Dimm-Spannen, die die Regel von [datum] erzeugt: der Resolver ueber [datum] bis einschliesslich,
 * minus derselbe Lauf ohne [datum] - der Rueckblick des Resolvers steht in beiden und faellt heraus.
 */
private fun dimmSpannenJeTag(
    datum: LocalDate,
    slots: List<DimWindowResolver.AlarmSlot>,
    eigeneEintraege: List<DimWindowResolver.EigenerEintrag>,
    quelle: TypDimmQuelle,
    zone: ZoneId,
    weckzeiten: List<Long>,
    mitWeckzeitNachlauf: Boolean,
    hell: HellZeitpunkt
): List<TagesSpanne> {
    fun lauf(horizont: Int) = DimWindowResolver.buildRuleSpansMitHerkunft(
        alarms = slots,
        horizonDays = horizont,
        today = datum,
        zone = zone,
        ruleForShift = quelle::fuerSchicht,
        ruleForFreeDay = quelle::fuerFreienTag,
        weckzeiten = weckzeiten,
        mitWeckzeitNachlauf = mitWeckzeitNachlauf,
        hellZeitpunkt = hell,
        eigene = eigeneEintraege
    )
    val eigene = lauf(1).toMutableList()
    lauf(0).forEach { eigene.remove(it) }
    return eigene.map { TagesSpanne(datum, it.herkunft, it.span) }
}

/** "Dieselbe Nacht gehoert zwei Tagen": ueberlappende Spannen zweier Tage mit verschiedenem Typ. */
private fun nachtKonflikte(
    spannen: List<TagesSpanne>,
    slots: List<DimWindowResolver.AlarmSlot>,
    eigene: List<DimWindowResolver.EigenerEintrag>,
    config: ShiftConfig,
    quelle: TypDimmQuelle,
    zone: ZoneId
): List<DimmKonflikt> {
    val sortiert = spannen.sortedWith(compareBy({ it.datum }, { it.span.range.first }))
    val out = mutableListOf<DimmKonflikt>()
    for (i in sortiert.indices) for (j in i + 1 until sortiert.size) {
        val a = sortiert[i]
        val b = sortiert[j]
        if (a.datum == b.datum || typSchluessel(a.herkunft) == typSchluessel(b.herkunft)) continue
        val k0 = maxOf(a.span.range.first, b.span.range.first)
        val k1 = minOf(a.span.range.last, b.span.range.last)
        if (k0 >= k1) continue
        fun wer(t: TagesSpanne) = "${wochentag(t.datum)} „${typName(t.herkunft, config, quelle)}“ (${bezugVon(t, slots, eigene, zone)})"
        // Die Regel des Codes: an jeder Stelle gilt die DUNKELSTE Spanne (DimWindowResolver.activeSpan).
        val staerker = if (a.span.strength >= b.span.strength) a else b
        val regel = if (a.span.strength == b.span.strength) {
            "Beide gleich stark (${a.span.strength} %)."
        } else {
            "Es gilt das stärkere: „${typName(staerker.herkunft, config, quelle)}“ mit ${staerker.span.strength} %."
        }
        out += DimmKonflikt(
            k0, k1,
            "Dieselbe Nacht gehört zwei Tagen: ${wer(a)} und ${wer(b)}. " +
                "Von ${uhr(k0, zone)} bis ${uhr(k1, zone)} wollen beide dimmen. $regel"
        )
    }
    return out
}

/**
 * Zwei Typen am SELBEN Kalendertag (`findRuleConflicts`, dieselbe Auswahl wie die Wirkung): es gilt der
 * Typ, dessen Schicht als erste weckt; die anderen dimmen an diesem Tag nicht.
 */
private fun tagesKonflikte(
    slots: List<DimWindowResolver.AlarmSlot>,
    eigene: List<DimWindowResolver.EigenerEintrag>,
    quelle: TypDimmQuelle,
    ersterTag: LocalDate,
    tage: Int,
    zone: ZoneId
): List<DimmKonflikt> {
    val namen = quelle.regeln.filter { it.shiftPattern != DimRule.SHIFT_FREE }.associate { it.id to it.shiftPattern } +
        quelle.eigeneNamen
    return DimWindowResolver.findRuleConflicts(slots, tage, ersterTag, zone, quelle::fuerSchicht, eigene).map { k ->
        val gilt = namen[k.winningRuleId] ?: k.winningRuleId
        val andere = k.shadowedRuleIds.joinToString(" und ") { "„${namen[it] ?: it}“" }
        DimmKonflikt(
            tagesbeginn(k.date, zone), tagesbeginn(k.date.plusDays(1), zone),
            "Zwei Einträge am selben Tag wollen verschieden dimmen: „$gilt“ und $andere. " +
                "Es gilt „$gilt“ mit der früheren Weckzeit – $andere dimmt an diesem Tag nicht."
        )
    }
}

/** Siehe Dateikopf, DER BEZUG. Der Anker ist die Schicht des Tages, an der die Regel haengt (frueheste dieses Namens). */
private fun bezugVon(
    t: TagesSpanne,
    slots: List<DimWindowResolver.AlarmSlot>,
    eigene: List<DimWindowResolver.EigenerEintrag>,
    zone: ZoneId
): String {
    val anker = when (val h = t.herkunft) {
        is SpanHerkunft.Schicht ->
            slots.filter { it.shiftName == h.name && datumVon(it.triggerTime, zone) == t.datum }.minByOrNull { it.triggerTime }
        // Das Vorkommen des eigenen Weckers an diesem Tag (#293) - ohne Dienstende, also nie "nach dem Dienst".
        is SpanHerkunft.EigenerWecker ->
            eigene.filter { it.weckerId == h.id && datumVon(it.slot.triggerTime, zone) == t.datum }.minByOrNull { it.slot.triggerTime }?.slot
        SpanHerkunft.OhneSchicht -> null
    }
    val beginn = t.span.range.first
    return when {
        anker != null && anker.shiftEndTime > 0L && beginn == anker.shiftEndTime -> "die Zeit nach dem Dienst"
        beginn < (anker?.triggerTime ?: tagesbeginn(t.datum, zone)) -> "die Nacht davor"
        else -> "den Abend danach"
    }
}

/**
 * Licht um einen Wecker, der klingelt: [licht] rechnet am Weckpunkt der Leiste, uebernommen werden nur die
 * ABSTAENDE zu ihm, auf die echte Weckzeit gesetzt. Zugeordnet wird wie im `AlarmReceiver`
 * (`findDefinitionFor(reinerSchichtname(...))`); ohne Typ laufen keine Hue-Regeln.
 *
 * EIGENER WECKER (#294, wie `AlarmReceiver.hueZiel`): ein Vorkommen (`shiftId` = `eigen_<id>_...`)
 * zeigt die Regeln DIESES Weckers, gefunden ueber seine Kennung in [eigene] - nie die eines
 * gleichnamigen Typs, auch nicht, wenn der Wecker in der Liste fehlt (dann kein Licht). Ohne
 * Sonnenaufgangs-Vorlauf: der Vorab-Sonnenaufgang plant nach dem Schichtnamen und kennt eigene Wecker
 * nicht, die Laufzeit bringt eine solche Rampe erst zur Weckzeit auf den Endzustand
 * (`HueRuleUseCase.executeRulesForEigenenWecker`) - die Leiste zeigt, was passiert. Ein Bereich bis
 * [TAGESLEISTE_MIN] heisst "kein Auto-Aus" (siehe [licht]) - dann gibt es kein "Licht aus", und der
 * Balken endet am Ende des Wecktags: 2880 ist nur der Rand der Typ-Leiste, kein Zeitpunkt, an dem
 * etwas geschieht (sonst stuende am Folgetag bis 18:00 ein erfundenes Licht).
 */
private fun lichtUm(
    wecker: AlarmInfo,
    config: ShiftConfig,
    eigene: List<EigenerWecker>,
    quelle: LichtQuelle,
    tageslicht: TageslichtStand?,
    zone: ZoneId
): List<Abschnitt> {
    val name: String
    val regeln: List<HueSchedule>
    val vorlaufMinuten: VorlaufMinuten
    if (wecker.shiftId.startsWith(SHIFT_ID_PRAEFIX)) {
        val eigener = eigene.firstOrNull { wecker.shiftId.startsWith("$SHIFT_ID_PRAEFIX${it.id}_") } ?: return emptyList()
        name = eigener.name
        regeln = eigeneLichtRegeln(eigener)
        vorlaufMinuten = OHNE_VORLAUF
    } else {
        val typ = config.findDefinitionFor(reinerSchichtname(wecker.shiftName)) ?: return emptyList()
        name = typ.name
        regeln = quelle.regeln
        vorlaufMinuten = quelle.vorlaufMinuten
    }
    val ortszeit = Instant.ofEpochMilli(wecker.triggerTime).atZone(zone).toLocalDateTime()
    val eingabe = TagesleisteEingabe(
        name = name,
        kategorie = ShiftKategorie.DIENST,
        weckerAn = true,
        weckzeit = ortszeit.toLocalTime(),
        still = wecker.isSilent,
        dienstzeit = null
    )
    // Ohne Dienstzeit und als Dienst liegt der Weckpunkt der Leiste auf der Weckzeit des Mustertags.
    val weckMin = weckpunktMin(eingabe.kategorie, true, eingabe.weckzeit, null) ?: return emptyList()
    val einstellungen = LichtEinstellungen(
        hueKonfiguriert = quelle.konfiguriert,
        regeln = regeln,
        tageslicht = tageslicht?.let { TageslichtAmMustertag(ortszeit.toLocalDate(), it) }
    )
    fun echt(minute: Int) = wecker.triggerTime + (minute - weckMin) * MINUTE_MS
    val endeWecktag = tagesbeginn(ortszeit.toLocalDate().plusDays(1), zone)
    return licht(eingabe, einstellungen, vorlaufMinuten).map { b ->
        when (b.art) {
            LichtArt.SONNENAUFGANG -> Abschnitt(Spur.LICHT, echt(b.vonMin), echt(b.bisMin), "Licht: Sonnenaufgang beginnt", null)
            LichtArt.AN -> if (b.bisMin >= TAGESLEISTE_MIN) {
                Abschnitt(Spur.LICHT, echt(b.vonMin), maxOf(endeWecktag, echt(b.vonMin)), "Licht an", null)
            } else {
                Abschnitt(Spur.LICHT, echt(b.vonMin), echt(b.bisMin), "Licht an", "Licht aus")
            }
        }
    }
}

/** Kein Sonnenaufgangs-Vorlauf - fuer eigene Wecker, deren Vorab-Rampe nicht geplant wird (siehe [lichtUm]). */
private val OHNE_VORLAUF: VorlaufMinuten = { _, _, _, _ -> null }

/** Bereiche einer Spur, die sich beruehren oder ueberlappen, zu einem; Beginn-Text vom ersten, Ende vom letzten. */
private fun bandVereinen(bereiche: List<Abschnitt>): List<Abschnitt> {
    val ergebnis = mutableListOf<Abschnitt>()
    bereiche.sortedBy { it.von }.forEach { b ->
        val letzter = ergebnis.lastOrNull()
        when {
            letzter == null || b.von > letzter.bis -> ergebnis += b
            b.bis > letzter.bis -> ergebnis[ergebnis.lastIndex] = letzter.copy(bis = b.bis, aus = b.aus, geklippt = b.geklippt)
        }
    }
    return ergebnis
}

/**
 * Typen gleich, wenn der Name gleich ist (Gross/Klein egal, wie `TypDimmQuelle.fuerSchicht`); die feste Zeile
 * ist einer. Ein eigener Wecker ist "ein Typ" je Kennung (#293) - nie gleich einer Schicht.
 */
private fun typSchluessel(h: SpanHerkunft): String? = when (h) {
    is SpanHerkunft.Schicht -> h.name.lowercase()
    is SpanHerkunft.EigenerWecker -> "eigen:" + h.id
    SpanHerkunft.OhneSchicht -> null
}

/**
 * Der Name, den der Nutzer kennt: der des Typs (erster Treffer wie im Dimmer), an Tagen ohne Spanne die feste
 * Zeile, an Tagen eines eigenen Weckers dessen Name (#293).
 */
private fun typName(h: SpanHerkunft, config: ShiftConfig, quelle: TypDimmQuelle): String = when (h) {
    is SpanHerkunft.Schicht -> config.definitions.firstOrNull { it.name.equals(h.name, ignoreCase = true) }?.name ?: h.name
    SpanHerkunft.OhneSchicht -> FESTE_ZEILE
    is SpanHerkunft.EigenerWecker -> quelle.eigenerWeckerName(h.id) ?: EigenerWecker.STANDARD_NAME
}

private fun wochentag(datum: LocalDate): String = when (datum.dayOfWeek) {
    DayOfWeek.MONDAY -> "Mo"
    DayOfWeek.TUESDAY -> "Di"
    DayOfWeek.WEDNESDAY -> "Mi"
    DayOfWeek.THURSDAY -> "Do"
    DayOfWeek.FRIDAY -> "Fr"
    DayOfWeek.SATURDAY -> "Sa"
    DayOfWeek.SUNDAY -> "So"
}

private fun uhr(t: Long, zone: ZoneId): String = Instant.ofEpochMilli(t).atZone(zone).format(UHR)

private fun datumVon(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

private fun tagesbeginn(datum: LocalDate, zone: ZoneId): Long = datum.atStartOfDay(zone).toInstant().toEpochMilli()
