package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueScheduleRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.HueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmSkipState
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Ausgang eines Vorgangs - fuer die Anzeige. Ein eigener Typ: `eigenewecker` importiert nichts aus `viewmodel.`. */
sealed interface VorgangsErgebnis {
    /** Erledigt; [hinweis] sagt, wenn das Gespeicherte erst spaeter gestellt wird (Pause, Automatik aus). */
    data class Erledigt(val hinweis: String? = null) : VorgangsErgebnis

    /** Nicht oder nicht ganz gelungen; [meldung] nennt Grund und Weg zurueck. */
    data class Fehler(val meldung: String) : VorgangsErgebnis
}

/** Was die Oberflaeche mit eigenen Weckern tun kann (#292). Gebunden in `UseCaseModule`. */
interface EigeneWeckerVerwaltung {
    /** Die Liste - ein Fehler ist nie die leere Liste ([EigeneWeckerNichtEntsperrt], [EigeneWeckerUnlesbar]). */
    suspend fun lesen(): Result<List<EigenerWecker>>

    /** Legt [entwurf] mit NEUER Kennung an (die des Entwurfs zaehlt nicht) und stellt ihn. */
    suspend fun anlegen(entwurf: EigenerWecker): VorgangsErgebnis

    /** Ersetzt den Wecker mit derselben Kennung und gleicht ab. */
    suspend fun aendern(wecker: EigenerWecker): VorgangsErgebnis

    suspend fun aktivSetzen(id: String, aktiv: Boolean): VorgangsErgebnis

    suspend fun loeschen(id: String): VorgangsErgebnis

    /**
     * Legt [regel] am eigenen Wecker [weckerId] an oder ersetzt die Regel mit derselben id (#294) -
     * mit derselben Pruefung wie am Typ ([lichtMangel]). Abgelehnt heisst: nichts gespeichert, der
     * Grund steht in [VorgangsErgebnis.Fehler]. Der Default-Rumpf ist nur fuer Test-Doubles da, die
     * das nicht brauchen - er speichert nichts.
     */
    suspend fun lichtregelSpeichern(weckerId: String, regel: HueScheduleRule): VorgangsErgebnis =
        VorgangsErgebnis.Fehler(LICHT_NICHT_VERBUNDEN)

    /** Entfernt die Lichtregel [regelId] am eigenen Wecker [weckerId]; eine unbekannte id aendert nichts. */
    suspend fun lichtregelLoeschen(weckerId: String, regelId: String): VorgangsErgebnis =
        VorgangsErgebnis.Fehler(LICHT_NICHT_VERBUNDEN)
}

private const val LICHT_NICHT_VERBUNDEN = "Lichtregeln eigener Wecker sind hier nicht verbunden – es wurde nichts gespeichert."

/**
 * Umbau Etappe 6 (#292, SPEC E12): eigene Wecker anlegen, aendern, ein- und ausschalten, loeschen.
 * Jeder Vorgang schreibt den Store als Transaktion ([EigeneWeckerStore]) und ruft danach den EINEN
 * Abgleich ([EigeneWeckerAbgleicher]) - der stellt und raeumt, hier wird nichts selbst armiert.
 *
 * ZUSAGEN (je mit Test in `EigeneWeckerUseCaseTest`, gegen den echten Abgleich und den echten Store):
 * - **Zuerst die Liste lesen**, vor Pause und Konfiguration: vor der Entsperrung fasst der Store
 *   nichts an, und ein anderer CE-Read hielte das stille Leer fuer den ganzen `@MainDataStore` fest.
 *   Ein Lesefehler schreibt nichts.
 * - **Anlegen nicht waehrend der Master-Pause und nicht bei „Automatische Alarme“ aus** - Meldung
 *   mit Grund und Weg zurueck, wie `createManualAlarm`.
 * - **Nach dem Abgleich wird am Alarm-Bestand nachgesehen**, ob die Vorkommen GENAU DIESES Weckers
 *   stehen ([vorkommenMaengel]). Das Abgleich-Ergebnis allein sagt das nicht: seine Texte nennen
 *   keinen Wecker, und ein Fehlschlag eines anderen Weckers darf diesen nicht zuruecknehmen.
 * - **Raeumen (Loeschen, Ruecknahme eines neuen Weckers) laeuft UEBER DEN ABGLEICH**: erst
 *   ausschalten und speichern, dann raeumt der Abgleich jedes Vorkommen (erst abbrechen, dann
 *   loeschen), erst danach faellt der Eintrag. Selbst abzubrechen und zu loeschen waere ein
 *   Wettlauf: ein Abgleich der Wartung koennte zwischen Abbruch und Loeschen neu stellen - zurueck
 *   bliebe ein scharfer Wecker ohne Eintrag, den kein Abgleich mehr findet. Ausgeschaltet stellt
 *   ihn keiner mehr, und der Abgleich serialisiert sich selbst.
 * - **Scheitert ein Abbruch, bleiben Wecker und Eintrag stehen** (voriger Stand zurueck, erneut
 *   abgeglichen). **Scheitert das Stellen**, wird ein neuer Wecker zurueckgenommen, ein geaenderter
 *   auf den vorigen Stand gesetzt. Der Fehler ist in jedem Fall sichtbar.
 * - **Ein unlesbarer Bestand ist keine Bestaetigung** (`isPersistenceBlocked()`): dann bleibt der
 *   Eintrag (ausgeschaltet) stehen, statt aus der stillen Leere „nichts uebrig“ zu lesen.
 * - **Nach jedem Vorgang werden Dimmer und „Nicht stoeren“ neu bewertet** ([nacharmieren] =
 *   `ZeitkettenArmierer.armiere`, Dimmer vor DND, unentprellt; #293): die Fenster eines eigenen
 *   Weckers verschieben sich mit Weckzeit, Wochentagen, Aktiv-Schalter und Dimm-Einstellung. Auch nach
 *   einem gescheiterten Vorgang, denn auch eine Ruecknahme schreibt; ein Vorgang ohne Schreiben kostet
 *   nur eine Neuberechnung. Der Master-Pause-Backstop sitzt in den beiden `enable()`.
 * - **Lichtregeln (#294) schreibt jeder Weg mit derselben Pruefung wie am Typ** ([lichtMangel]: die
 *   Pruefung von `HueRuleUseCase.validateRule`, Hoechstzahl, keine doppelte id) - auch [aendern] mit
 *   einem ganzen Wecker, sonst liefe die Pruefung an ihm vorbei. Abgelehnt = nichts gespeichert, der
 *   Grund in der Meldung. Aendert sich NUR das Licht, entfaellt der Abgleich: kein Vorkommen verschiebt
 *   sich, und ein Fehlschlag beim Stellen eines anderen Vorkommens naehme sonst die Lichtregel zurueck.
 * - Die Vorgaenge laufen nacheinander ([sperre]) und `NonCancellable`: ein verlassener Bildschirm
 *   bricht keine halbe Ruecknahme ab. Die Doppeltipp-Sperre ist die des ViewModels - eine
 *   Mutex REIHT EIN, sie entprellt nicht.
 *
 * Der Konstruktor fasst nichts an (Application-Graph, Direct Boot).
 */
@Singleton
class EigeneWeckerUseCase internal constructor(
    private val store: EigeneWeckerStore,
    private val abgleicher: EigeneWeckerAbgleicher,
    private val alarmRepository: IAlarmRepository,
    private val pausiert: suspend () -> Boolean,
    /** Wirft, wenn die Konfiguration nicht lesbar ist. */
    private val automatikAn: suspend () -> Boolean,
    private val vorausschauTage: suspend () -> Int,
    /** `null` = nicht lesbar -> nicht uebersprungen (wie im Abgleich). */
    private val skipStatus: suspend () -> AlarmSkipState?,
    private val neueId: () -> String = EigenerWecker::neueId,
    private val jetzt: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** Dimmer und DND neu armieren (siehe Klasse); im Test ohne Wirkung, wenn nicht mitgegeben. */
    private val nacharmieren: suspend (anlass: String) -> Unit = {}
) : EigeneWeckerVerwaltung {

    @Inject
    constructor(
        store: EigeneWeckerStore,
        abgleicher: EigeneWeckerAbgleicher,
        alarmRepository: IAlarmRepository,
        alarmSkipUseCase: IAlarmSkipUseCase,
        masterPausePrefs: MasterPausePrefs,
        shiftConfigRepository: IShiftConfigRepository,
        kalenderVorausschauPrefs: KalenderVorausschauPrefs,
        zeitkettenArmierer: ZeitkettenArmierer
    ) : this(
        store = store,
        abgleicher = abgleicher,
        alarmRepository = alarmRepository,
        pausiert = { masterPausePrefs.pausedNow() },
        automatikAn = { shiftConfigRepository.getCurrentShiftConfig().getOrThrow().autoAlarmEnabled },
        vorausschauTage = { kalenderVorausschauPrefs.tageNow() },
        skipStatus = { alarmSkipUseCase.getSkipStatus().getOrNull() },
        nacharmieren = { anlass -> zeitkettenArmierer.armiere(anlass) }
    )

    private val sperre = Mutex()

    override suspend fun lesen(): Result<List<EigenerWecker>> = store.lesen()

    override suspend fun anlegen(entwurf: EigenerWecker): VorgangsErgebnis = vorgang("anlegen") {
        val neu = normalisiert(entwurf.copy(id = neueId()))
        eingabeMangel(neu)?.let { return@vorgang VorgangsErgebnis.Fehler(it) }
        lichtAbgelehnt(neu.id, TypLicht(), neu.licht)?.let { return@vorgang it }
        store.lesen().onFailure { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
        gateMangel()?.let { return@vorgang VorgangsErgebnis.Fehler(it) }

        store.hinzufuegen(neu).onFailure { return@vorgang VorgangsErgebnis.Fehler(schreibfehler(it)) }

        when (val pruefung = gleicheAbUndPruefe(neu, "Wecker angelegt")) {
            Pruefung.Stimmt -> {
                Logger.business(LogTags.ALARM, "⏰ EIGENER WECKER angelegt: ${neu.id}")
                VorgangsErgebnis.Erledigt()
            }
            // Auch der Wettlauf mit pause() zaehlt: angelegt wird nicht, waehrend pausiert ist.
            Pruefung.Ausgesetzt, is Pruefung.Mangel -> {
                val grund = if (pruefung is Pruefung.Mangel) pruefung.grund else (gateMangel() ?: ABGLEICH_AUSGESETZT)
                Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Anlegen ${neu.id} gescheitert ($grund) - wird zurueckgenommen")
                val zurueck = raeumeUndEntferne(neu, "Anlegen zurueckgenommen")
                VorgangsErgebnis.Fehler(
                    "Der Wecker „${neu.name}“ wurde nicht angelegt: ${grund.removeSuffix(".")}." +
                        if (zurueck == Pruefung.Stimmt) "" else NICHT_GANZ_ZURUECK
                )
            }
        }
    }

    override suspend fun aendern(wecker: EigenerWecker): VorgangsErgebnis = vorgang("aendern") {
        val liste = store.lesen().getOrElse { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
        val vorher = liste.firstOrNull { it.id == wecker.id }
            ?: return@vorgang VorgangsErgebnis.Fehler(NICHT_MEHR_DA)
        aendereUnterSperre(vorher, normalisiert(wecker))
    }

    override suspend fun aktivSetzen(id: String, aktiv: Boolean): VorgangsErgebnis = vorgang("aktivSetzen") {
        val liste = store.lesen().getOrElse { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
        val vorher = liste.firstOrNull { it.id == id }
            ?: return@vorgang VorgangsErgebnis.Fehler(NICHT_MEHR_DA)
        aendereUnterSperre(vorher, vorher.copy(aktiv = aktiv))
    }

    override suspend fun loeschen(id: String): VorgangsErgebnis = vorgang("loeschen") {
        val liste = store.lesen().getOrElse { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
        // Schon weg (veraltete Anzeige): nichts zu tun, das Neuladen zeigt den echten Stand.
        val vorher = liste.firstOrNull { it.id == id } ?: return@vorgang VorgangsErgebnis.Erledigt()

        when (val pruefung = raeumeUndEntferne(vorher, "Wecker geloescht")) {
            Pruefung.Stimmt -> {
                Logger.business(LogTags.ALARM, "🗑️ EIGENER WECKER geloescht: $id")
                VorgangsErgebnis.Erledigt()
            }
            else -> {
                // Ein Abbruch abgelehnt oder der Bestand unlesbar: Wecker und Eintrag bleiben -
                // der vorige Stand wird zurueckgeschrieben und wieder gestellt. (Ausgesetzt kommt
                // beim Raeumen nicht vor: ausgeschaltet wird immer am Bestand nachgesehen.)
                val grund = (pruefung as? Pruefung.Mangel)?.grund ?: ABGLEICH_AUSGESETZT
                Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Loeschen $id gescheitert ($grund) - voriger Stand zurueck")
                val zurueck = when (stelleWiederHer(vorher, "Loeschen zurueckgenommen")) {
                    Wiederherstellung.GESTELLT -> " Er bleibt bestehen."
                    Wiederherstellung.GESPEICHERT -> " Er bleibt gespeichert und wird gestellt, sobald das wieder möglich ist."
                    Wiederherstellung.NICHT_GESTELLT ->
                        " Er bleibt gespeichert; dass er gestellt ist, ließ sich nicht bestätigen – bitte die Liste prüfen."
                    Wiederherstellung.NICHT_GESCHRIEBEN -> NICHT_ZURUECKGESCHRIEBEN
                }
                VorgangsErgebnis.Fehler("Der Wecker „${vorher.name}“ ließ sich nicht löschen: $grund.$zurueck")
            }
        }
    }

    override suspend fun lichtregelSpeichern(weckerId: String, regel: HueScheduleRule): VorgangsErgebnis =
        vorgang("lichtregelSpeichern") {
            val liste = store.lesen().getOrElse { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
            val vorher = liste.firstOrNull { it.id == weckerId }
                ?: return@vorgang VorgangsErgebnis.Fehler(NICHT_MEHR_DA)
            // `shiftPattern` bedeutet am eigenen Wecker nichts (der Ort sagt den Wecker) - der Name
            // traegt es, damit die gemeinsame Pruefung („Shift pattern cannot be empty“) besteht.
            val neueRegel = regel.copy(
                id = regel.id.ifBlank { UUID.randomUUID().toString() },
                shiftPattern = vorher.name
            )
            val alt = vorher.licht.regeln
            val stelle = alt.indexOfFirst { it.id == neueRegel.id }
            val regeln = if (stelle < 0) alt + neueRegel else alt.mapIndexed { i, r -> if (i == stelle) neueRegel else r }
            aendereUnterSperre(vorher, vorher.copy(licht = vorher.licht.mitRegeln(regeln)))
        }

    override suspend fun lichtregelLoeschen(weckerId: String, regelId: String): VorgangsErgebnis =
        vorgang("lichtregelLoeschen") {
            val liste = store.lesen().getOrElse { return@vorgang VorgangsErgebnis.Fehler(lesefehler(it)) }
            val vorher = liste.firstOrNull { it.id == weckerId }
                ?: return@vorgang VorgangsErgebnis.Fehler(NICHT_MEHR_DA)
            val alt = vorher.licht.regeln
            val stelle = alt.indexOfFirst { it.id == regelId }
            // Schon weg (veraltete Anzeige): nichts zu tun.
            if (stelle < 0) return@vorgang VorgangsErgebnis.Erledigt()
            aendereUnterSperre(vorher, vorher.copy(licht = vorher.licht.mitRegeln(alt.filterIndexed { i, _ -> i != stelle })))
        }

    // ------------------------------------------------------------------ Ablauf

    private suspend fun aendereUnterSperre(vorher: EigenerWecker, neu: EigenerWecker): VorgangsErgebnis {
        eingabeMangel(neu)?.let { return VorgangsErgebnis.Fehler(it) }
        if (neu == vorher) return VorgangsErgebnis.Erledigt()
        lichtAbgelehnt(neu.id, vorher.licht, neu.licht)?.let { return it }

        store.aendern(neu).onFailure { return VorgangsErgebnis.Fehler(schreibfehler(it)) }
        // Nur das Licht geaendert: kein Vorkommen verschiebt sich, nichts abzugleichen (siehe Klasse).
        if (neu.copy(licht = vorher.licht) == vorher) return VorgangsErgebnis.Erledigt()

        return when (val pruefung = gleicheAbUndPruefe(neu, "Wecker geaendert")) {
            Pruefung.Stimmt -> VorgangsErgebnis.Erledigt()
            // Pause / Automatik aus: gespeichert, gestellt wird beim Ende (resume(), „Automatik an“).
            Pruefung.Ausgesetzt -> VorgangsErgebnis.Erledigt(hinweis = gateHinweis())
            is Pruefung.Mangel -> {
                Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Aenderung ${neu.id} gescheitert (${pruefung.grund}) - voriger Stand zurueck")
                val zurueck = when (stelleWiederHer(vorher, "Aenderung zurueckgenommen")) {
                    Wiederherstellung.GESTELLT -> " Es gilt wieder der vorige Stand."
                    Wiederherstellung.GESPEICHERT ->
                        " Der vorige Stand ist gespeichert und wird gestellt, sobald das wieder möglich ist."
                    Wiederherstellung.NICHT_GESTELLT ->
                        " Der vorige Stand ist gespeichert; dass er gestellt ist, ließ sich nicht bestätigen – bitte die Liste prüfen."
                    Wiederherstellung.NICHT_GESCHRIEBEN -> NICHT_ZURUECKGESCHRIEBEN
                }
                VorgangsErgebnis.Fehler("Die Änderung an „${vorher.name}“ ließ sich nicht stellen: ${pruefung.grund}.$zurueck")
            }
        }
    }

    /**
     * Raeumt alle Vorkommen von [wecker] ueber den Abgleich und entfernt erst DANACH den Eintrag
     * (siehe Klasse). Bleibt etwas stehen oder ist der Bestand nicht pruefbar, bleibt der Eintrag -
     * ausgeschaltet; der Aufrufer entscheidet, ob er den vorigen Stand zurueckschreibt.
     */
    private suspend fun raeumeUndEntferne(wecker: EigenerWecker, anlass: String): Pruefung {
        val aus = wecker.copy(aktiv = false)
        if (wecker.aktiv) {
            store.aendern(aus).onFailure { return Pruefung.Mangel("der Wecker ließ sich nicht ausschalten") }
        }
        val pruefung = gleicheAbUndPruefe(aus, anlass)
        if (pruefung != Pruefung.Stimmt) return pruefung
        store.entfernen(wecker.id).onFailure {
            return Pruefung.Mangel("der Eintrag ließ sich nicht entfernen, er steht ausgeschaltet in der Liste")
        }
        return Pruefung.Stimmt
    }

    /**
     * Schreibt [vorher] zurueck, gleicht erneut ab und sieht am Bestand nach - die Meldung sagt nur,
     * was stimmt: scheitert das Stellen dauerhaft, hat der Abgleich auch das alte Vorkommen
     * zurueckgenommen, und „es gilt wieder der vorige Stand“ waere ein stummer Wecker mit Zusage.
     */
    private suspend fun stelleWiederHer(vorher: EigenerWecker, anlass: String): Wiederherstellung {
        val geschrieben = store.aendern(vorher)
        if (geschrieben.isFailure) {
            Logger.e(LogTags.ALARM, "EIGENER WECKER: voriger Stand von ${vorher.id} nicht zurueckgeschrieben", geschrieben.exceptionOrNull())
            return Wiederherstellung.NICHT_GESCHRIEBEN
        }
        return when (val pruefung = gleicheAbUndPruefe(vorher, anlass)) {
            Pruefung.Stimmt -> Wiederherstellung.GESTELLT
            Pruefung.Ausgesetzt -> Wiederherstellung.GESPEICHERT
            is Pruefung.Mangel -> {
                Logger.e(LogTags.ALARM, "EIGENER WECKER: voriger Stand von ${vorher.id} gespeichert, aber nicht bestaetigt gestellt (${pruefung.grund})")
                Wiederherstellung.NICHT_GESTELLT
            }
        }
    }

    private enum class Wiederherstellung { GESTELLT, GESPEICHERT, NICHT_GESTELLT, NICHT_GESCHRIEBEN }

    /**
     * Abgleich, dann am Bestand nachsehen, ob [soll] so steht, wie er soll. Ein Vorkommen-Fenster
     * wie der Abgleich: der Anfang NACH ihm, das Ende VOR ihm gelesen - beides liegt damit innerhalb
     * seines Fensters, keine Randverschiebung durch ein zweites `jetzt`.
     */
    private suspend fun gleicheAbUndPruefe(soll: EigenerWecker, anlass: String): Pruefung {
        val fensterEnde = jetzt() + vorausschauTage().toLong() * MS_PRO_TAG
        val ergebnis = abgleicher.abgleichen(anlass)
        // Beim STELLEN heisst ausgesetzt: nichts gestellt - ein Gate (Pause, Automatik aus) ist
        // „spaeter“, ein Lesefehler ein Fehlschlag (den Grund protokolliert der Abgleich selbst).
        // Beim RAEUMEN wird dagegen immer am Bestand nachgesehen: die Pause hat selbst geraeumt,
        // und ein Wecker ohne Vorkommen laesst sich auch bei unlesbarer Konfiguration loeschen.
        if (ergebnis is AbgleichErgebnis.Ausgesetzt && soll.aktiv) {
            return if (ergebnis.warnen) Pruefung.Mangel(ABGLEICH_AUSGESETZT) else Pruefung.Ausgesetzt
        }

        // `getAllAlarms()` liefert bei gesperrter Persistenz still die Leere - „nichts uebrig“
        // daraus zu lesen, entfernte den Eintrag vor seinen scharfen Vorkommen.
        if (alarmRepository.isPersistenceBlocked()) return Pruefung.Mangel(BESTAND_UNLESBAR)
        val bestand = alarmRepository.getAllAlarms().getOrElse { return Pruefung.Mangel(BESTAND_UNLESBAR) }
        val maengel = vorkommenMaengel(soll, bestand, skipStatus(), jetzt(), fensterEnde, zone())
        return if (maengel.isEmpty()) Pruefung.Stimmt else Pruefung.Mangel(maengel.joinToString(", "))
    }

    // ------------------------------------------------------------------ Gates und Texte

    /** Pause / Automatik aus als Meldung, sonst `null`. Ein unlesbarer Pausen-Schalter heisst „nicht pausiert“. */
    private suspend fun gateMangel(): String? {
        if (istPausiert()) return MELDUNG_PAUSE
        val automatik = try {
            automatikAn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Schicht-Konfiguration nicht lesbar", e)
            return MELDUNG_KONFIGURATION
        }
        return if (automatik) null else MELDUNG_AUTOMATIK
    }

    private suspend fun gateHinweis(): String = when {
        istPausiert() -> HINWEIS_PAUSE
        runCatching { automatikAn() }.getOrDefault(true).not() -> HINWEIS_AUTOMATIK
        else -> HINWEIS_SPAETER
    }

    private suspend fun istPausiert(): Boolean = try {
        pausiert()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Master-Pause nicht lesbar - gilt als nicht pausiert", e)
        false
    }

    /** Fehlermeldung zur Eingabe, sonst `null`. Gilt fuer Anlegen, Aendern und Einschalten. */
    private fun eingabeMangel(w: EigenerWecker): String? = when {
        w.datum == null && w.wochentage.isEmpty() -> "Bitte wähle mindestens einen Wochentag."
        w.datum != null && w.wochentage.isNotEmpty() ->
            "Ein Wecker ist entweder einmalig oder wiederkehrend – bitte nur eines wählen."
        w.aktiv && w.datum != null &&
            weckzeitpunkt(w.datum, w.weckzeit, zone()).toEpochMilli() <= jetzt() ->
            "Datum und Weckzeit liegen in der Vergangenheit – bitte einen späteren Zeitpunkt wählen."
        else -> EigeneWeckerFormat.mangel(w)
    }

    /** Die Ablehnung einer Licht-Aenderung als Meldung (WARN im Log), sonst `null`. */
    private fun lichtAbgelehnt(id: String, vorher: TypLicht, neu: TypLicht): VorgangsErgebnis.Fehler? {
        val grund = lichtMangel(vorher, neu) ?: return null
        // WARN+ landet im Release-Log: eine nicht gespeicherte Lichtregel ist Licht, das fehlt.
        Logger.w(LogTags.ALARM, "⚠️ EIGENER WECKER: Lichtregel an $id abgelehnt ($grund) - nichts gespeichert")
        return VorgangsErgebnis.Fehler("Die Lichtregel wurde nicht gespeichert: $grund")
    }

    private fun normalisiert(w: EigenerWecker): EigenerWecker =
        w.copy(name = w.name.trim().ifEmpty { EigenerWecker.STANDARD_NAME })

    private fun lesefehler(fehler: Throwable): String = if (fehler is EigeneWeckerNichtEntsperrt) {
        MELDUNG_NICHT_ENTSPERRT
    } else {
        "Die Liste der eigenen Wecker ist nicht lesbar – es wurde nichts gespeichert."
    }

    private fun schreibfehler(fehler: Throwable): String = if (fehler is EigeneWeckerNichtEntsperrt) {
        MELDUNG_NICHT_ENTSPERRT
    } else {
        "Speichern fehlgeschlagen – es wurde nichts geändert."
    }

    /**
     * Gemeinsamer Rahmen: einer nach dem anderen, `NonCancellable` (ein Vorgang STELLT einen Zustand
     * her, wie `pause()`), und ein unerwarteter Wurf wird zur sichtbaren Meldung statt zum Absturz.
     */
    private suspend fun vorgang(name: String, block: suspend () -> VorgangsErgebnis): VorgangsErgebnis =
        sperre.withLock {
            withContext(NonCancellable) {
                val ergebnis = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e(LogTags.ALARM, "EIGENER WECKER: $name unerwartet abgebrochen", e)
                    VorgangsErgebnis.Fehler("Unerwarteter Fehler (${e.javaClass.simpleName}) – bitte die Liste prüfen.")
                }
                // Nach dem Schreiben, noch unter der Sperre: der naechste Vorgang sieht armierte Ketten.
                // `armiere` faengt jede Kette selbst - ein Fehlschlag dort aendert das Ergebnis nicht.
                nacharmieren(ARMIER_ANLASS)
                ergebnis
            }
        }

    private sealed interface Pruefung {
        data object Stimmt : Pruefung
        /** Ein Gate (Pause, Automatik aus) haelt das Stellen an - der Aufrufer formuliert, was das heisst. */
        data object Ausgesetzt : Pruefung
        data class Mangel(val grund: String) : Pruefung
    }

    companion object {
        private const val MS_PRO_TAG = 24L * 60L * 60L * 1000L
        /** Praefix der WARN-Zeile, falls eine Kette nicht nachzieht (`ZeitkettenArmierer.armiere`). */
        private const val ARMIER_ANLASS = "EIGENER_WECKER"

        const val MELDUNG_PAUSE = "Hintergrunddienste sind pausiert – bitte zuerst die Master-Pause beenden"
        const val MELDUNG_AUTOMATIK =
            "„Automatische Alarme“ ist im Bereich „Wecker“ ausgeschaltet – solange das so ist, stellt die " +
                "App keine Wecker, auch keine eigenen. Bitte zuerst dort einschalten."
        const val MELDUNG_KONFIGURATION =
            "Die Schicht-Konfiguration ist gerade nicht lesbar – es wurde kein Wecker angelegt."
        const val MELDUNG_NICHT_ENTSPERRT =
            "Die eigenen Wecker sind erst nach dem ersten Entsperren lesbar – es wurde nichts gespeichert."
        const val HINWEIS_PAUSE = "Gespeichert. Gestellt wird, sobald die Master-Pause endet."
        const val HINWEIS_AUTOMATIK = "Gespeichert. Gestellt wird, sobald „Automatische Alarme“ wieder an ist."
        const val HINWEIS_SPAETER = "Gespeichert. Gestellt wird beim nächsten Abgleich."
        private const val NICHT_MEHR_DA = "Diesen Wecker gibt es nicht mehr – die Liste wird neu geladen."
        private const val BESTAND_UNLESBAR = "die gestellten Wecker sind gerade nicht lesbar"
        private const val ABGLEICH_AUSGESETZT = "die Wecker ließen sich gerade nicht abgleichen"
        private const val NICHT_GANZ_ZURUECK =
            " Er ließ sich nicht ganz zurücknehmen und steht ausgeschaltet in der Liste."
        private const val NICHT_ZURUECKGESCHRIEBEN =
            " Der vorige Stand ließ sich nicht zurückschreiben – bitte die Liste prüfen."
    }
}

/**
 * REINE FUNKTION: was am Bestand fuer [soll] nicht stimmt, als lesbare Liste (leer = stimmt).
 *
 * Verglichen wird nach KENNUNG, und nur, was der Abgleich sicher getan haben muss:
 * - **Uebrig:** ein kuenftiger Eintrag dieses Weckers (`eigen_<id>_`), dessen Kennung im Soll fehlt -
 *   gerechnet bis zum spaetesten Ist-Vorkommen, denn eines hinter einer verkleinerten Vorausschau
 *   steht zu Recht. Ausgeschaltet oder geloescht ist das Soll leer: dann ist jeder Eintrag uebrig.
 * - **Fehlend:** ein Soll-Vorkommen vor [fensterEnde], das nicht „nicht wecken“ ist und dessen
 *   Kennung fehlt oder dessen Zeit, Name oder Stumm-Schalter nicht stimmt (ein gescheitertes
 *   Ueberschreiben laesst den alten Stand scharf stehen). Ein uebersprungenes Vorkommen behaelt
 *   seinen alten Inhalt und zaehlt nicht.
 */
internal fun vorkommenMaengel(
    soll: EigenerWecker,
    bestand: List<AlarmInfo>,
    skip: AlarmSkipState?,
    jetzt: Long,
    fensterEnde: Long,
    zone: ZoneId
): List<String> {
    val praefix = "$SHIFT_ID_PRAEFIX${soll.id}_"
    val ist = bestand.filter { it.shiftId.startsWith(praefix) && it.triggerTime > jetzt }.associateBy { it.id }
    val bis = maxOf(fensterEnde, (ist.values.maxOfOrNull { it.triggerTime } ?: 0L) + 1)
    val sollAlarme = vorkommen(soll, Instant.ofEpochMilli(jetzt), Instant.ofEpochMilli(bis), zone)
        .filter { it.weckzeitpunkt > jetzt }
        .map { EigeneWeckerAbgleich.alsAlarm(soll, it, zone) }
        .associateBy { it.id }

    val uebrig = ist.values.filter { it.id !in sollAlarme }.map { "Abbruch abgelehnt (${it.formattedTime})" }
    val fehlend = sollAlarme.values
        .filter { it.triggerTime < fensterEnde && !AlarmUseCase.istUebersprungen(skip, it) }
        .filter { s ->
            val a = ist[s.id]
            a == null || a.triggerTime != s.triggerTime || a.shiftName != s.shiftName || a.isSilent != s.isSilent
        }
        .map { "nicht gestellt (${it.formattedTime})" }
    return uebrig + fehlend
}

/**
 * REINE FUNKTION (#294): warum das Licht [neu] eines eigenen Weckers nicht gespeichert werden darf,
 * `null` = es darf. DIESELBE Pruefung wie am Typ (`HueRuleUseCase.createRule`/`updateRule` mit
 * `TypLichtSchreiben`): jede Regel besteht [HueRuleUseCase.pruefeRegel] (Name, Ziele, Wertebereiche,
 * Szene gegen Sonnenaufgang), hoechstens [HueRuleUseCase.MAX_RULES_PER_SHIFT] Regeln, keine id doppelt.
 * Was am Typ ausserdem geprueft wird (Ziel-Typ vorhanden, nicht „Alle Schichten“), gibt es hier nicht:
 * der Ort sagt den Wecker.
 *
 * Geprueft wird nur, was sich gegenueber [vorher] AENDERT (neue oder geaenderte Regeln, eine groessere
 * Zahl, eine neu doppelte id): eine gespeicherte Regel, die eine spaetere Version strenger pruefte,
 * sperrte sonst jede andere Aenderung am Wecker - Weckzeit, Aus-Schalter, Loeschen einer Regel.
 */
internal fun lichtMangel(vorher: TypLicht, neu: TypLicht): String? {
    if (neu == vorher) return null
    val bisher = vorher.regeln
    val regeln = neu.regeln
    regeln.filterNot { it in bisher }.forEach { regel ->
        val pruefung = HueRuleUseCase.pruefeRegel(regel)
        if (!pruefung.isValid) return pruefung.errors.joinToString("; ")
    }
    if (regeln.size > HueRuleUseCase.MAX_RULES_PER_SHIFT && regeln.size > bisher.size) {
        return "An einem eigenen Wecker sind höchstens ${HueRuleUseCase.MAX_RULES_PER_SHIFT} Lichtregeln möglich."
    }
    fun doppelte(liste: List<HueScheduleRule>) = liste.groupBy { it.id }.filterValues { it.size > 1 }.keys
    if ((doppelte(regeln) - doppelte(bisher)).isNotEmpty()) return "Diese Regel gibt es bereits."
    return null
}
