package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.eigenerwecker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.CompactButton
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.CompactOutlinedButton
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.KnopfZeile
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.components.SimpleBackTopAppBar
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.EigeneWeckerTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.OhneSchichtEntwurf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker.OhneSchichtFelder
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.BridgeStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimWann
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenAbschnitt
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenEntwurf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenKartenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtAbschnitt
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtAbschnittLogik
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtAnbindung
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.LichtEntfernenDialog
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenAbschnitt
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenEntwurf
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenKartenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.TypSeiteTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.theme.SpacingConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerListe
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.HueViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDateTime

/*
 * Umbau Etappe 6 (#296, SPEC E6, E7, E12, 3.3; BILDSCHIRME B4s - KEIN Prototyp, wie B4e): die Seite eines
 * eigenen Weckers. Von oben: Karte „Wecker“ (Name, Einmalig/Wiederkehrend, Datum bzw. Wochentage, Weckzeit,
 * „Stummer Wecker“), „Bildschirm dimmen“, „Nicht stören“, „Licht (Hue)“ (#297), „Löschen“.
 *
 * DIE ABSCHNITTE SIND DIE DER TYP-SEITE, mit Parametern statt Typ-Annahmen (`DimmenAbschnitt`,
 * `NichtStoerenAbschnitt`): ein eigener Wecker hat keinen Dienst und keinen Kalendereintrag, also kein
 * „Nach dem Dienst“, keine Blocktage und keinen Schalter „Während des Kalendereintrags“. „Weitere Optionen“
 * entfaellt: das Blatt haengt am `WeitereOptionenStand` des ShiftViewModel und an der Typ-Seite.
 *
 * LICHT (#297) wie am Typ: die Karte `LichtAbschnitt` der Typ-Seite, mit den Regeln des GESPEICHERTEN Weckers. Die
 * Regeln gehoeren nicht zum Entwurf: Schalter, „×“ und der Regel-Editor schreiben sofort ueber die KENNUNG des
 * Weckers (`HueViewModel.speichereRegelAmEigenenWecker`), danach laedt `MainScreen` die Liste neu - sonst ginge
 * „Speichern“ mit dem alten `licht` und loeschte die neue Regel wieder. Der Editor selbst ist `HueRuleConfigScreen`.
 *
 * ENTWURF STATT SOFORT-SCHREIBEN wie die Typ-Seite: `EigeneWeckerViewModel.aendern` speichert und gleicht ab,
 * je Tastendruck waere das ein Abgleich. Gespeichert wird mit „Speichern“, und die Seite wartet das Ergebnis
 * ab (`vorgangUndWarte`): ein Fehler steht AUF der Seite, verlassen wird sie erst nach Erfolg.
 */

/** Nutzertexte der Seite, als Konstanten (ein Test haelt sie fest). */
internal object EigenerWeckerSeiteTexte {
    const val KARTE_TITEL = "Wecker"
    const val SPEICHERN = "Speichern"
    const val VERWERFEN_TITEL = "Änderungen verwerfen?"
    const val VERWERFEN_TEXT =
        "Deine Änderungen an diesem Wecker sind noch nicht gespeichert. Gehst du zurück, gehen sie verloren. " +
            "Der gespeicherte Wecker bleibt, wie er ist."
    const val VERWERFEN = "Verwerfen"
    const val WEITER_BEARBEITEN = "Weiter bearbeiten"
    const val TITEL_OHNE_NAMEN = "Eigener Wecker"

    const val LAEDT = "Der Wecker wird geladen …"
    const val VOR_ENTSPERRUNG = "Entsperre das Gerät einmal, dann sind die eigenen Wecker lesbar."
    const val VERSCHWUNDEN = "Diesen Wecker gibt es nicht mehr."
    const val ZURUECK_ZU_DEN_WECKERN = "Zu den Weckern"

    /**
     * Ein eigener Wecker ohne wirksames Fenster aendert nichts (`TypDimmQuelle`, #293) - anders als ein Typ ohne
     * Fenster, der den Tag unterdrueckt. Die Saetze der Typ-Seite ("An diesen Tagen wird nicht gedimmt.", „dieses
     * Typs“) waeren hier falsch.
     */
    val DIMMEN = DimmenKartenTexte(
        anHinweis = "Die App dimmt in den Fenstern dieses Weckers, solange er eingeschaltet ist. Hat der Tag auch einen Dienst, " +
            "gilt nur einer von beiden: der, der zuerst weckt – ein Dienst ohne Dimm-Fenster schaltet das Dimmen dieses Tages ab.",
        ausHinweis = "Aus – kein Fenster dieses Weckers dimmt.",
        keinFenster = "Ohne Fenster dimmt dieser Wecker nicht – am Dimmen deiner Tage ändert er dann nichts."
    )

    /** Derselbe Wortlaut wie die Ablehnung beim Speichern (`lichtMangel`, #294). */
    fun hoechstzahl(anzahl: Int): String = "An einem eigenen Wecker sind höchstens $anzahl Lichtregeln möglich."

    val NICHT_STOEREN = NichtStoerenKartenTexte(
        gedimmtHinweis = NichtStoerenTexte.GEDIMMT_HINWEIS,
        gedimmtOhneFenster =
            "Dieser Wecker hat kein eingeschaltetes Dimm-Fenster – so bewirkt „${NichtStoerenTexte.GEDIMMT_TITEL}“ nichts."
    )
}

/**
 * Die Schreibwege der Karte „Licht (Hue)“ und des Regel-Editors fuer den eigenen Wecker [weckerId] (#297): erst ueber
 * dessen KENNUNG schreiben (`HueViewModel.speichereRegelAmEigenenWecker`, nie ueber den Namen), DANN die Liste der
 * Wecker neu laden ([neuLaden]). Das Laden ist tragend: die Seite rechnet „Speichern“ aus der Liste, und mit dem
 * alten `licht` darin (`EigenerWeckerEntwurf.anwenden`) loeschte ein Tipp auf „Speichern“ die gerade angelegte
 * Lichtregel wieder - ohne Fehlermeldung.
 */
internal class WeckerLichtWege(
    private val hue: HueViewModel,
    private val weckerId: String,
    private val neuLaden: () -> Unit
) {
    /** Schalter der Zeile und der Editor-Weg „Speichern“ ([HueViewModel.speichereRegelAmEigenenWecker]). */
    fun speichere(regel: HueSchedule) = hue.speichereRegelAmEigenenWecker(weckerId, regel, neuLaden)

    /** „×“ der Zeile. */
    fun entferne(regelId: String) = hue.entferneRegelAmEigenenWecker(weckerId, regelId, neuLaden)

    /** Nach dem Speichern im Editor: erst neu laden, dann [weiter] (zurueck zur Seite). */
    fun nachEditor(weiter: () -> Unit): () -> Unit = {
        neuLaden()
        weiter()
    }
}

/** Wie ein Speichern oder Loeschen auf der Seite endete. */
internal sealed interface SeitenAusgang {
    /** Ein anderer Vorgang lief noch - nichts geschah. */
    data object Abgewiesen : SeitenAusgang

    /** Der Grund steht in `EigeneWeckerUiState.fehler`, die Seite bleibt offen. */
    data class Fehler(val meldung: String) : SeitenAusgang

    /** Gelungen; [hinweis] ist ein Satz, der bleibt (z. B. „gestellt, sobald die Master-Pause endet“). */
    data class Erledigt(val hinweis: String?) : SeitenAusgang
}

/**
 * Startet einen Vorgang des `EigeneWeckerViewModel` und wartet, bis er endet - dasselbe Muster wie
 * `anlegenUndWarte` im Blatt: das ViewModel liefert nur „angenommen“, ob es gelang, steht danach im Zustand.
 */
internal suspend fun vorgangUndWarte(
    zustand: StateFlow<EigeneWeckerUiState>,
    starte: () -> Boolean
): SeitenAusgang {
    if (!starte()) return SeitenAusgang.Abgewiesen
    val ende = zustand.first { !it.vorgangLaeuft }
    return ende.fehler?.let { SeitenAusgang.Fehler(it) } ?: SeitenAusgang.Erledigt(ende.hinweis)
}

/** Der Teil des Entwurfs, der nur als JSON ins Bundle passt (wie `EntwurfTeile` der Typ-Seite). */
@Serializable
private data class EntwurfTeile(val dimmen: DimmenEntwurf, val nichtStoeren: NichtStoerenEntwurf)

private val ENTWURF_JSON = Json { encodeDefaults = true }

/**
 * Der Entwurf der Seite: die Felder des Weckers ([kopf], dieselben wie im Blatt „Ohne Schicht“), die Fenster und
 * die Schalter von „Nicht stören“. EIN Wert mit [Saver], damit er Drehen, Dunkelmodus und Schriftgroesse
 * ueberlebt; sein Ausgangsstand wird beim Oeffnen eingefroren.
 */
internal data class EigenerWeckerEntwurf(
    val kopf: OhneSchichtEntwurf,
    val dimmen: DimmenEntwurf,
    val nichtStoeren: NichtStoerenEntwurf
) {
    /**
     * [gespeichert] mit diesem Entwurf. `aendern` ersetzt das GANZE Objekt, deshalb geht der Entwurf auf den
     * GERADE gespeicherten Wecker: Kennung, `aktiv` und `licht` bleiben, wie sie sind (Ein- und Ausschalten laeuft
     * ueber `aktivSetzen`, nur dort bricht ein Ausschalten den Schlummer ab, #314), ebenso die DND-Felder, die
     * die Seite nicht zeigt (`waehrendEintrag`, `endetSpaetestensMinuten`).
     */
    fun anwenden(gespeichert: EigenerWecker): EigenerWecker = gespeichert.copy(
        name = kopf.name,
        weckzeit = kopf.weckzeit,
        datum = if (kopf.einmalig) kopf.datum else null,
        wochentage = if (kopf.einmalig) emptySet() else kopf.wochentage,
        stumm = kopf.stumm,
        dimmen = dimmen.anwenden(gespeichert.dimmen),
        nichtStoeren = nichtStoeren.anwenden(gespeichert.nichtStoeren)
    )

    fun alsSpeicherListe(): List<Any> =
        kopf.alsListe() + ENTWURF_JSON.encodeToString(EntwurfTeile(dimmen, nichtStoeren))

    companion object {
        fun aus(wecker: EigenerWecker, jetzt: LocalDateTime = LocalDateTime.now()): EigenerWeckerEntwurf {
            val minuten = wecker.weckzeit.hour * 60 + wecker.weckzeit.minute
            return EigenerWeckerEntwurf(
                kopf = OhneSchichtEntwurf(
                    name = wecker.name,
                    einmalig = wecker.einmalig,
                    // Ein wiederkehrender Wecker hat kein Datum; die Vorgabe gilt erst, wenn der Nutzer „Einmalig“ waehlt.
                    datum = wecker.datum ?: OhneSchichtEntwurf.vorgabeDatum(jetzt, minuten),
                    wochentage = wecker.wochentage,
                    minuten = minuten,
                    stumm = wecker.stumm
                ),
                dimmen = DimmenEntwurf.aus(wecker.dimmen),
                nichtStoeren = NichtStoerenEntwurf.aus(wecker.nichtStoeren)
            )
        }

        /** Unlesbar heisst: die Seite oeffnet wieder mit dem gespeicherten Wecker - nie ein Entwurf mit halben Teilen. */
        fun ausSpeicherListe(liste: List<*>): EigenerWeckerEntwurf? = runCatching {
            val teile = ENTWURF_JSON.decodeFromString<EntwurfTeile>(liste[6] as String)
            EigenerWeckerEntwurf(
                kopf = OhneSchichtEntwurf.ausListe(liste.take(6).map { checkNotNull(it) }),
                dimmen = teile.dimmen,
                nichtStoeren = teile.nichtStoeren
            )
        }.getOrNull()

        val Saver: Saver<EigenerWeckerEntwurf, Any> = Saver(
            save = { it.alsSpeicherListe() },
            restore = { (it as? List<*>)?.let(::ausSpeicherListe) }
        )
    }
}

/** Was die Seite zeigt: aus der Liste der eigenen Wecker und der Kennung. */
internal sealed interface SeitenStand {
    data object Laedt : SeitenStand
    data object VorDerEntsperrung : SeitenStand
    data object Unlesbar : SeitenStand

    /** Die Liste ist gelesen, der Wecker steht nicht (mehr) darin: geloescht, Import, anderer Schreiber. */
    data object Verschwunden : SeitenStand
    data class Da(val wecker: EigenerWecker) : SeitenStand
}

/** Die Rechnung der Seite, ohne Compose - damit ein Test sie festhalten kann (`EigenerWeckerSeiteTest`). */
internal object EigenerWeckerSeiteLogik {

    /** Die „Wann“-Chips: „Nach dem Dienst“ gibt es nicht - ein eigener Wecker hat kein Dienstende (#293). */
    val ERLAUBTE_WANN: List<DimWann> = listOf(DimWann.NACHT_DAVOR, DimWann.ABEND_DANACH)

    /** Ein eigener Wecker hat immer eine Weckzeit: „Schon beim Wecker enden“ gilt. */
    const val WECKER_AN = true

    /** Blocktage kennt nur ein Block mehrerer Tage einer Schicht; ein eigener Wecker hat keinen (#293). */
    const val MIT_BLOCKTAGEN = false

    /** „Während des Kalendereintrags“ gibt es hier nicht: kein Kalendereintrag, den der Schalter meinen koennte. */
    const val MIT_EINTRAG = false

    fun stand(liste: EigeneWeckerListe, weckerId: String): SeitenStand = when (liste) {
        EigeneWeckerListe.Laedt -> SeitenStand.Laedt
        EigeneWeckerListe.VorDerEntsperrung -> SeitenStand.VorDerEntsperrung
        is EigeneWeckerListe.Unlesbar -> SeitenStand.Unlesbar
        is EigeneWeckerListe.Geladen ->
            liste.wecker.firstOrNull { it.id == weckerId }?.let { SeitenStand.Da(it) } ?: SeitenStand.Verschwunden
    }

    /** Wurde im Formular etwas geaendert? Mass ist der Stand beim Oeffnen, nicht der gespeicherte. */
    fun hatAenderungen(ausgang: EigenerWeckerEntwurf, entwurf: EigenerWeckerEntwurf): Boolean = ausgang != entwurf

    /** Wiederkehrend braucht mindestens einen Wochentag - dieselbe Groesse wie der Knopf im Blatt. */
    fun speicherbar(entwurf: EigenerWeckerEntwurf): Boolean = entwurf.kopf.vollstaendig

    /** Der Titel der Leiste: der Name, wie er gespeichert ist - ohne Namen der Vorgabetitel. */
    fun titel(stand: SeitenStand): String =
        (stand as? SeitenStand.Da)?.wecker?.name?.ifBlank { null } ?: EigenerWeckerSeiteTexte.TITEL_OHNE_NAMEN

    /** Nur ein gelungener Vorgang verlaesst die Seite; ein Fehler steht auf ihr, ein abgewiesener Aufruf aendert nichts. */
    fun verlaesstSeite(ausgang: SeitenAusgang): Boolean = ausgang is SeitenAusgang.Erledigt

    /** „Löschen“: [loesche] ist `EigeneWeckerViewModel.loeschen`; wartet das Ende des Vorgangs ab. */
    suspend fun loeschen(
        weckerId: String,
        zustand: StateFlow<EigeneWeckerUiState>,
        loesche: (String) -> Boolean
    ): SeitenAusgang = vorgangUndWarte(zustand) { loesche(weckerId) }

    /** „Speichern“: `aendern` bekommt den Entwurf, angewendet auf den [gespeichert]en Wecker. */
    suspend fun speichern(
        gespeichert: EigenerWecker,
        entwurf: EigenerWeckerEntwurf,
        zustand: StateFlow<EigeneWeckerUiState>,
        aendern: (EigenerWecker) -> Boolean
    ): SeitenAusgang = vorgangUndWarte(zustand) { aendern(entwurf.anwenden(gespeichert)) }
}

/**
 * Die Seite eines eigenen Weckers. Zurueck loest allein `NavigationViewModel.navigateBackFrom` auf (ueber
 * [onZurueck], auch vom `BackHandler` in `MainScreen`); der `BackHandler` hier GATET nur und fragt bei
 * ungespeicherten Aenderungen, er bestimmt nie das Ziel.
 *
 * @param onSpeichern / [onLoeschen] melden nur, WAS gemacht werden soll (nicht suspendierend). Den Vorgang startet,
 *   wartet ab und navigiert der Aufrufer (`MainScreen`, in seinem Scope): beim Loeschen verschwindet der Wecker aus
 *   der Liste, das Formular verlaesst die Komposition, und ein Scope DARIN waere zu diesem Zeitpunkt schon tot.
 */
@Composable
internal fun EigenerWeckerSeite(
    weckerId: String,
    zustand: EigeneWeckerUiState,
    onSpeichern: (gespeichert: EigenerWecker, entwurf: EigenerWeckerEntwurf) -> Unit,
    onLoeschen: (weckerId: String) -> Unit,
    onMeldungGesehen: () -> Unit,
    onZurueck: () -> Unit,
    bridge: BridgeStand,
    licht: LichtAnbindung,
    onZurHue: () -> Unit
) {
    // Ein Fehler eines frueheren Vorgangs (aus der Liste) steht nicht auf dieser Seite.
    LaunchedEffect(Unit) { onMeldungGesehen() }

    val stand = EigenerWeckerSeiteLogik.stand(zustand.liste, weckerId)
    when (stand) {
        is SeitenStand.Da -> EigenerWeckerFormular(
            gespeichert = stand.wecker,
            zustand = zustand,
            onSpeichern = onSpeichern,
            onLoeschen = onLoeschen,
            onMeldungGesehen = onMeldungGesehen,
            onZurueck = onZurueck,
            bridge = bridge,
            licht = licht,
            onZurHue = onZurHue
        )

        else -> Scaffold(
            topBar = { SimpleBackTopAppBar(title = EigenerWeckerSeiteLogik.titel(stand), onNavigateBack = onZurueck) }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(SpacingConstants.PADDING_SCREEN_HORIZONTAL),
                verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE)
            ) {
                Text(
                    when (stand) {
                        SeitenStand.Laedt -> EigenerWeckerSeiteTexte.LAEDT
                        SeitenStand.VorDerEntsperrung -> EigenerWeckerSeiteTexte.VOR_ENTSPERRUNG
                        SeitenStand.Unlesbar -> EigeneWeckerTexte.NICHT_LESBAR
                        else -> EigenerWeckerSeiteTexte.VERSCHWUNDEN
                    },
                    style = MaterialTheme.typography.bodyLarge
                )
                if (stand != SeitenStand.Laedt) {
                    CompactOutlinedButton(onClick = onZurueck, text = EigenerWeckerSeiteTexte.ZURUECK_ZU_DEN_WECKERN)
                }
            }
        }
    }
}

@Composable
private fun EigenerWeckerFormular(
    gespeichert: EigenerWecker,
    zustand: EigeneWeckerUiState,
    onSpeichern: (gespeichert: EigenerWecker, entwurf: EigenerWeckerEntwurf) -> Unit,
    onLoeschen: (weckerId: String) -> Unit,
    onMeldungGesehen: () -> Unit,
    onZurueck: () -> Unit,
    bridge: BridgeStand,
    licht: LichtAnbindung,
    onZurHue: () -> Unit
) {
    // Der Ausgangsstand wird beim Oeffnen eingefroren (kein Schluessel auf `gespeichert`): jede Emission der
    // Liste, auch die eigene nach dem Speichern, liefert ein neues Objekt und darf den Entwurf nicht zuruecksetzen.
    var ausgang by rememberSaveable(stateSaver = EigenerWeckerEntwurf.Saver) {
        mutableStateOf(EigenerWeckerEntwurf.aus(gespeichert))
    }
    var entwurf by rememberSaveable(stateSaver = EigenerWeckerEntwurf.Saver) { mutableStateOf(ausgang) }
    var rueckfrageOffen by rememberSaveable { mutableStateOf(false) }
    var loeschenOffen by rememberSaveable { mutableStateOf(false) }
    // Die Lichtregel (id), nach deren Entfernen gerade gefragt wird; `null` = keine Rueckfrage.
    var entfernenRegelId by rememberSaveable { mutableStateOf<String?>(null) }
    // Die Rueckfrage gilt dem Weg „Philips Hue“ statt Zurueck (ohne eingerichtete Bridge, wie am Typ).
    var zurHueGewaehlt by rememberSaveable { mutableStateOf(false) }

    val geaendert = EigenerWeckerSeiteLogik.hatAenderungen(ausgang, entwurf)
    val zurueck: () -> Unit = { if (geaendert) rueckfrageOffen = true else onZurueck() }
    val zurHue: () -> Unit = {
        if (geaendert) {
            zurHueGewaehlt = true
            rueckfrageOffen = true
        } else {
            onZurHue()
        }
    }
    val lichtKarte = LichtAbschnittLogik.karteEigenerWecker(gespeichert, bridge, licht.unaufgeloest)

    // Gate, kein Ziel: ohne Aenderungen ist er aus, und der BackHandler in MainScreen greift unveraendert.
    BackHandler(enabled = geaendert) { rueckfrageOffen = true }

    Scaffold(
        topBar = {
            SimpleBackTopAppBar(
                title = EigenerWeckerSeiteLogik.titel(SeitenStand.Da(gespeichert)),
                onNavigateBack = zurueck
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = SpacingConstants.PADDING_SCREEN_HORIZONTAL)
        ) {
            LazyColumn(
                // weight(1f) ist Pflicht, sonst schiebt die Liste den Knopf aus dem Bildschirm.
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = SpacingConstants.SPACING_LARGE),
                verticalArrangement = Arrangement.spacedBy(SpacingConstants.SPACING_LARGE)
            ) {
                item(key = "wecker") {
                    WeckerKarte(entwurf.kopf) { aenderung -> entwurf = entwurf.copy(kopf = aenderung(entwurf.kopf)) }
                }
                item(key = "dimmen") {
                    DimmenAbschnitt(
                        dimmen = entwurf.dimmen,
                        weckerAn = EigenerWeckerSeiteLogik.WECKER_AN,
                        mitBlocktagen = EigenerWeckerSeiteLogik.MIT_BLOCKTAGEN,
                        giltOhneEintrag = false,
                        erlaubteWann = EigenerWeckerSeiteLogik.ERLAUBTE_WANN,
                        texte = EigenerWeckerSeiteTexte.DIMMEN,
                        aendere = { aenderung -> entwurf = entwurf.copy(dimmen = aenderung(entwurf.dimmen)) },
                        onWeitereOptionen = null
                    )
                }
                item(key = "nichtstoeren") {
                    NichtStoerenAbschnitt(
                        werte = entwurf.nichtStoeren,
                        kategorie = null,
                        dimmen = entwurf.dimmen,
                        mitEintrag = EigenerWeckerSeiteLogik.MIT_EINTRAG,
                        texte = EigenerWeckerSeiteTexte.NICHT_STOEREN,
                        aendere = { aenderung ->
                            entwurf = entwurf.copy(nichtStoeren = aenderung(entwurf.nichtStoeren))
                        }
                    )
                }
                item(key = "licht") {
                    LichtAbschnitt(
                        karte = lichtKarte,
                        typName = gespeichert.name,
                        fehler = licht.fehler,
                        // `shiftPattern` bedeutet am eigenen Wecker nichts: der Schreiber setzt den Namen selbst.
                        onSchalten = { regel, an -> licht.speichere(regel.copy(enabled = an)) },
                        onOeffnen = { regel -> licht.oeffneEditor(regel.id) },
                        onEntfernen = { regel -> entfernenRegelId = regel.id },
                        onHinzu = { licht.oeffneEditor(null) },
                        onZurHue = zurHue,
                        onFehlerSchliessen = licht.schliesseFehler,
                        hoechstzahlHinweis = EigenerWeckerSeiteTexte.hoechstzahl(LichtAbschnittLogik.HOECHSTZAHL)
                    )
                }
                item(key = "loeschen") {
                    CompactOutlinedButton(
                        onClick = { loeschenOffen = true },
                        text = EigeneWeckerTexte.LOESCHEN,
                        enabled = !zustand.vorgangLaeuft
                    )
                }
            }

            // Der Fehler des Vorgangs steht direkt ueber dem Knopf, der ihn ausgeloest hat.
            zustand.fehler?.let { fehler ->
                Text(
                    fehler,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = SpacingConstants.SPACING_SMALL)
                )
            }
            Spacer(modifier = Modifier.height(SpacingConstants.SPACING_SMALL))
            KnopfZeile(
                modifier = Modifier.fillMaxWidth().padding(bottom = SpacingConstants.SPACING_LARGE),
                abstand = SpacingConstants.SPACING_SMALL
            ) {
                CompactButton(
                    text = EigenerWeckerSeiteTexte.SPEICHERN,
                    onClick = { onSpeichern(gespeichert, entwurf) },
                    // Nichts zu speichern, solange nichts geaendert ist; wiederkehrend ohne Wochentag nie.
                    enabled = geaendert && EigenerWeckerSeiteLogik.speicherbar(entwurf) && !zustand.vorgangLaeuft
                )
            }
        }
    }

    if (rueckfrageOffen) {
        AlertDialog(
            onDismissRequest = {
                rueckfrageOffen = false
                zurHueGewaehlt = false
            },
            title = { Text(EigenerWeckerSeiteTexte.VERWERFEN_TITEL) },
            // Scrollbar: bei 320 dp mit Schrift 1,3 ist der Satz hoch.
            text = {
                Text(
                    // Lichtregeln gehoeren nicht zum Entwurf: „Verwerfen“ holt ein geschaltetes Licht nicht zurueck.
                    TypSeiteTexte.mitLichtHinweis(EigenerWeckerSeiteTexte.VERWERFEN_TEXT, gespeichert.licht.regeln.isNotEmpty()),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    rueckfrageOffen = false
                    Logger.d(LogTags.UI, "Seite Eigener Wecker: Aenderungen an ${gespeichert.id} verworfen")
                    if (zurHueGewaehlt) onZurHue() else onZurueck()
                    zurHueGewaehlt = false
                }) { Text(EigenerWeckerSeiteTexte.VERWERFEN) }
            },
            dismissButton = {
                TextButton(onClick = {
                    rueckfrageOffen = false
                    zurHueGewaehlt = false
                }) { Text(EigenerWeckerSeiteTexte.WEITER_BEARBEITEN) }
            }
        )
    }

    val zuEntfernen = entfernenRegelId?.let { id -> lichtKarte.zeilen.firstOrNull { it.regel.id == id }?.regel }
    if (zuEntfernen != null) {
        LichtEntfernenDialog(
            name = zuEntfernen.name,
            onEntfernen = {
                entfernenRegelId = null
                licht.entferne(zuEntfernen.id)
            },
            onAbbrechen = { entfernenRegelId = null }
        )
    }

    if (loeschenOffen) {
        AlertDialog(
            onDismissRequest = { loeschenOffen = false },
            title = { Text(EigeneWeckerTexte.loeschenFrage(gespeichert)) },
            text = { Text(EigeneWeckerTexte.LOESCHEN_TEXT) },
            confirmButton = {
                TextButton(onClick = {
                    loeschenOffen = false
                    onLoeschen(gespeichert.id)
                }) { Text(EigeneWeckerTexte.LOESCHEN) }
            },
            dismissButton = {
                TextButton(onClick = { loeschenOffen = false }) { Text(EigeneWeckerTexte.ABBRECHEN) }
            }
        )
    }
}

/** Die Karte „Wecker“: dieselben Felder wie im Blatt „Ohne Schicht“ ([OhneSchichtFelder]), nur ohne Knopf. */
@Composable
private fun WeckerKarte(kopf: OhneSchichtEntwurf, aendere: ((OhneSchichtEntwurf) -> OhneSchichtEntwurf) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(SpacingConstants.SPACING_LARGE),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                EigenerWeckerSeiteTexte.KARTE_TITEL,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() }
            )
            OhneSchichtFelder(kopf, aendere)
        }
    }
}
