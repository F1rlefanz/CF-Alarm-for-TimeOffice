package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmSkipState
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.MANUELLER_ALARM_SUFFIX
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.AlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.SkippedAlarmNotArmedException
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmSkipUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.business.DateTimeFormats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/** Was ein Abgleich getan hat - fuer die Log-Zeile und die Tests. */
sealed interface AbgleichErgebnis {
    /**
     * Nichts gestellt, nichts geraeumt. [warnen] = ein Zustand, der den Abgleich anhaelt, ohne
     * gewollt zu sein (Lesefehler) - er landet als WARN auch im Release-Log.
     */
    data class Ausgesetzt(val grund: String, val warnen: Boolean = false) : AbgleichErgebnis

    /** [uebersprungen]: je nicht gestelltem oder nicht geraeumtem Vorkommen der Grund. */
    data class Abgeglichen(
        val gestellt: Int,
        val geraeumt: Int,
        val uebersprungen: List<String>
    ) : AbgleichErgebnis
}

/**
 * Die Naht fuer die Anlaesse des Abgleichs (Sync, 6h-Wartung, Boot, Ende der Master-Pause, „Doch
 * wecken“ ueber `AlarmSkipUseCase.cancelSkip()`; #292
 * ruft ihn nach Anlegen, Aendern und Loeschen). [KEINER] ist der Default der Konstruktoren, damit
 * die vielen Tests, die `AlarmUseCase`, `MasterPauseUseCase` und den Wartungsdienst bauen,
 * unveraendert bleiben; Hilt bindet [EigeneWeckerAbgleich] (`UseCaseModule`).
 */
fun interface EigeneWeckerAbgleicher {
    suspend fun abgleichen(anlass: String): AbgleichErgebnis

    companion object {
        val KEINER = EigeneWeckerAbgleicher { AbgleichErgebnis.Ausgesetzt("kein Abgleich verdrahtet") }
    }
}

/**
 * Die vier Alarm-Operationen und der Bestand, ueber die der Abgleich stellt und raeumt - dort
 * sitzen die Backstops (Skip, Freigabe, entzogene Exact-Alarm-Berechtigung). Keine eigene
 * `setAlarmClock`-Stelle.
 *
 * **KEINE dieser Operationen darf `AlarmUseCase.alarmSyncMutex` nehmen.** `syncAlarms()` ruft
 * den Abgleich, WAEHREND es den Mutex haelt (Kotlins Mutex ist nicht reentrant), und ein Abgleich
 * aus der Wartung haelt [EigeneWeckerAbgleich.sperre], waehrend ein Sync auf sie wartet - mit
 * `IAlarmUseCase.deleteAlarm` (nimmt den Mutex) gaebe es beide Verklemmungen. Geloescht wird
 * deshalb im Repository, nach dem Abbruch ueber den UseCase: dieselbe Reihenfolge wie
 * `deleteAlarm`, ohne dessen Sperre.
 */
internal class AlarmOperationen(
    val bestandGesperrt: suspend () -> Boolean,
    val bestand: suspend () -> Result<List<AlarmInfo>>,
    val speichern: suspend (AlarmInfo) -> Result<Unit>,
    val stellen: suspend (AlarmInfo) -> Result<Unit>,
    val abbrechen: suspend (Int) -> Result<Unit>,
    val loeschen: suspend (Int) -> Result<Unit>
)

/**
 * Umbau Etappe 6 (#291, SPEC E12): stellt fuer jeden eigenen Wecker alle Vorkommen im
 * Vorausschau-Fenster der Kalender-Wecker und raeumt Vorkommen, die nicht mehr dazugehoeren
 * (Wecker geloescht, geaendert, inaktiv). EINE Funktion, keine eigene Kette, kein eigener Alarm.
 *
 * Ein Vorkommen ist ein Wecker OHNE Termin (`eventId = ""`, `shiftId = eigen_...`, Name mit
 * [MANUELLER_ALARM_SUFFIX]): `keepManualAlarms`, der Delta-Sync (`eventId.isEmpty()` -> continue),
 * die Paarung, die Boot-Validierung und Freigabe-Gate wie -Backstop lassen ihn deshalb stehen.
 * Geraeumt wird er NUR hier.
 *
 * ZUSAGEN (je mit Test in `EigeneWeckerAbgleichTest`):
 * - **Zuerst die Liste lesen**, vor jedem anderen CE-Read: vor der Entsperrung fasst der Store
 *   nichts an, und ein anderer CE-Read hielte das stille Leer fuer den ganzen Prozess fest.
 * - **Ausgesetzt heisst: nichts stellen, nichts raeumen** - vor der Entsperrung, Liste unlesbar,
 *   Master-Pause, „Automatische Alarme“ aus, Konfiguration oder Alarm-Bestand nicht lesbar. Pause
 *   und Automatik-aus raeumen ihre Wecker selbst (`clearInternalAlarms`), ein Lesefehler ist keine
 *   Loeschgrundlage.
 * - **Nur Kuenftiges** (`triggerTime > jetzt`, EIN `jetzt` je Lauf): ein Vorkommen, das gerade
 *   klingelt, schlummert oder eben beendet wurde, raeumt das Aufraeumen verstrichener Wecker.
 * - **Raeumen: erst abbrechen, dann loeschen**; scheitert der Abbruch, bleibt der Eintrag.
 * - **„Nicht wecken“** (Anker id/Weckzeitpunkt, [AlarmUseCase.istUebersprungen]) stellt nichts neu.
 * - **Gescheitertes Armieren hinterlaesst nichts Scharfes und keinen Eintrag** ([nimmZurueck]).
 * - **Wettlauf mit `pause()`**: von aussen laeuft der Abgleich nicht unter dem Sync-Mutex, und
 *   `pause()` schreibt zuerst den Schalter, dann raeumt es. Deshalb nach dem Stellen Pause und
 *   Automatik noch einmal lesen und das in diesem Lauf Gestellte zuruecknehmen.
 * - **Wirft nie** (ausser `CancellationException`): in `syncAlarms()` braeche ein Wurf den
 *   Kalender-Sync ab, im Boot liefe die Retry-Schleife an.
 * - Je Lauf GENAU eine Log-Zeile: gestellt / geraeumt / uebersprungen mit Grund.
 *
 * Der Konstruktor fasst nichts an (Application-Graph, Direct Boot).
 */
@Singleton
class EigeneWeckerAbgleich internal constructor(
    private val leseWecker: suspend () -> Result<List<EigenerWecker>>,
    private val alarme: AlarmOperationen,
    private val pausiert: suspend () -> Boolean,
    /** Wirft, wenn die Konfiguration nicht lesbar ist - dann wird ausgesetzt, nie ein Default. */
    private val automatikAn: suspend () -> Boolean,
    private val vorausschauTage: suspend () -> Int,
    /** `null` = nicht lesbar -> nicht uebersprungen (im Zweifel wecken, wie Gate und Backstop). */
    private val skipStatus: suspend () -> AlarmSkipState?,
    private val jetzt: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) : EigeneWeckerAbgleicher {

    /**
     * `dagger.Lazy`: `AlarmUseCase` haengt an diesem Abgleich (Aufruf in `syncAlarms()`), der
     * Abgleich an dessen `scheduleSystemAlarm`/`cancelSystemAlarm` - beim Bau wird nichts aufgeloest.
     */
    @Inject
    constructor(
        store: EigeneWeckerStore,
        alarmRepository: IAlarmRepository,
        alarmUseCase: dagger.Lazy<IAlarmUseCase>,
        alarmSkipUseCase: IAlarmSkipUseCase,
        masterPausePrefs: MasterPausePrefs,
        shiftConfigRepository: IShiftConfigRepository,
        kalenderVorausschauPrefs: KalenderVorausschauPrefs
    ) : this(
        leseWecker = { store.lesen() },
        alarme = AlarmOperationen(
            bestandGesperrt = { alarmRepository.isPersistenceBlocked() },
            bestand = { alarmRepository.getAllAlarms() },
            speichern = { alarmRepository.saveAlarm(it) },
            stellen = { alarmUseCase.get().scheduleSystemAlarm(it) },
            abbrechen = { alarmUseCase.get().cancelSystemAlarm(it) },
            loeschen = { alarmRepository.deleteAlarm(it) }
        ),
        pausiert = { masterPausePrefs.pausedNow() },
        automatikAn = { shiftConfigRepository.getCurrentShiftConfig().getOrThrow().autoAlarmEnabled },
        vorausschauTage = { kalenderVorausschauPrefs.tageNow() },
        skipStatus = { alarmSkipUseCase.getSkipStatus().getOrNull() }
    )

    /** Serialisiert Abgleiche untereinander; sie liest und haelt den Sync-Mutex NIE (siehe [AlarmOperationen]). */
    private val sperre = Mutex()

    override suspend fun abgleichen(anlass: String): AbgleichErgebnis = sperre.withLock {
        val ergebnis = try {
            gleicheAb()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.ALARM, "⚠️ EIGENE WECKER ($anlass): Abgleich abgebrochen", e)
            AbgleichErgebnis.Ausgesetzt("unerwarteter Fehler (${e.javaClass.simpleName})", warnen = true)
        }
        protokolliere(anlass, ergebnis)
        ergebnis
    }

    private suspend fun gleicheAb(): AbgleichErgebnis {
        // 1. Die Liste ZUERST - siehe Klasse. Jeder Zweifel ist ein Fehler, nie die leere Liste.
        val wecker = leseWecker().getOrElse { fehler ->
            return if (fehler is EigeneWeckerNichtEntsperrt) {
                AbgleichErgebnis.Ausgesetzt("vor der ersten Entsperrung - Liste nicht lesbar")
            } else {
                AbgleichErgebnis.Ausgesetzt("Liste der eigenen Wecker unlesbar (${fehler.message})", warnen = true)
            }
        }

        // 2. Gates. Pause/Automatik raeumen ihre Wecker selbst - hier weder stellen noch raeumen.
        if (istPausiert()) return AbgleichErgebnis.Ausgesetzt("Master-Pause aktiv")
        val automatik = try {
            automatikAn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return AbgleichErgebnis.Ausgesetzt("Schicht-Konfiguration nicht lesbar (${e.message})", warnen = true)
        }
        if (!automatik) return AbgleichErgebnis.Ausgesetzt("Automatische Alarme aus")

        // 3. Der Bestand. `getAllAlarms()` liefert bei gesperrter Persistenz still die Leere -
        // darauf neu zu stellen hiesse, jeden Eintrag zu ueberschreiben (wie in syncAlarms()).
        if (alarme.bestandGesperrt()) {
            return AbgleichErgebnis.Ausgesetzt("Alarm-Bestand nicht lesbar", warnen = true)
        }
        val bestand = alarme.bestand().getOrElse {
            return AbgleichErgebnis.Ausgesetzt("Alarm-Bestand nicht lesbar (${it.message})", warnen = true)
        }

        val jetzt = jetzt()
        val zone = zone()
        val bis = jetzt + vorausschauTage().toLong() * MS_PRO_TAG
        val ist = bestand.filter { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) && it.triggerTime > jetzt }
            .associateBy { it.id }
        val fremdeKennungen = bestand.filterNot { it.shiftId.startsWith(SHIFT_ID_PRAEFIX) }.map { it.id }.toSet()

        // Beurteilt wird bis zum spaetesten gestellten Vorkommen: eines hinter einer inzwischen
        // VERKLEINERTEN Vorausschau gehoert weiter dazu und bleibt stehen. Gestellt wird nur bis [bis].
        val beurteilungsEnde = maxOf(bis, (ist.values.maxOfOrNull { it.triggerTime } ?: 0L) + 1)
        val soll: Map<Int, AlarmInfo> = wecker
            .flatMap { w ->
                vorkommen(w, Instant.ofEpochMilli(jetzt), Instant.ofEpochMilli(beurteilungsEnde), zone)
                    .filter { it.weckzeitpunkt > jetzt }
                    .map { alsAlarm(w, it, zone) }
            }
            .associateBy { it.id }

        val uebersprungen = mutableListOf<String>()
        var geraeumt = 0

        // 4. Raeumen, was nicht mehr dazugehoert. Ein geaendertes Vorkommen (gleiche Kennung,
        // andere Zeit, anderer Name, stumm umgeschaltet) wird unten ueberschrieben, nicht geraeumt.
        for (alt in ist.values) {
            if (alt.id in soll) continue
            val abgebrochen = alarme.abbrechen(alt.id)
            if (abgebrochen.isFailure) {
                uebersprungen += "Abbruch abgelehnt ${alt.id} (Eintrag bleibt)"
                continue
            }
            if (alarme.loeschen(alt.id).isFailure) {
                uebersprungen += "Loeschen gescheitert ${alt.id} (abgebrochen, Eintrag bleibt)"
                continue
            }
            geraeumt++
        }

        // 5. Stellen.
        val skip = skipStatus()
        val gestelltInDiesemLauf = mutableListOf<Int>()
        for (neu in soll.values.sortedBy { it.triggerTime }) {
            // Jenseits der Vorausschau wird nichts NEU gestellt - ein dort schon stehendes, aber
            // geaendertes Vorkommen (Zeit, Name, stumm) wird dagegen ueberschrieben: sonst bliebe
            // der alte Stand gespeichert und scharf, bis die neue Zeit ins Fenster rueckt.
            if (neu.triggerTime >= bis && ist[neu.id].let { it == null || it == neu }) continue
            if (AlarmUseCase.istUebersprungen(skip, neu)) {
                uebersprungen += "nicht wecken ${neu.formattedTime}"
                continue
            }
            if (neu.id in fremdeKennungen) {
                uebersprungen += "Kennung ${neu.id} gehoert einem anderen Wecker"
                continue
            }
            if (ist[neu.id] != neu && alarme.speichern(neu).isFailure) {
                uebersprungen += "nicht gespeichert ${neu.formattedTime}"
                continue
            }
            val gestellt = alarme.stellen(neu)
            if (gestellt.isFailure) {
                nimmZurueck(neu.id)
                uebersprungen += if (gestellt.exceptionOrNull() is SkippedAlarmNotArmedException) {
                    "nicht wecken ${neu.formattedTime}"
                } else {
                    "nicht armiert ${neu.formattedTime} (${gestellt.exceptionOrNull()?.message})"
                }
                continue
            }
            gestelltInDiesemLauf += neu.id
        }

        // 6. Wettlauf mit pause() / „Automatische Alarme aus“: das in diesem Lauf Gestellte zurueck.
        if (gestelltInDiesemLauf.isNotEmpty() && (istPausiert() || !automatikNochAn())) {
            gestelltInDiesemLauf.forEach { nimmZurueck(it) }
            return AbgleichErgebnis.Ausgesetzt("waehrend des Abgleichs pausiert oder Automatik aus - Gestelltes zurueckgenommen")
        }

        return AbgleichErgebnis.Abgeglichen(gestelltInDiesemLauf.size, geraeumt, uebersprungen)
    }

    /**
     * Master-Pause lesen. Ein Lesefehler heisst NICHT pausiert - dieselbe Richtung wie Wartung und
     * Boot (ein faelschlich gestellter Wecker klingelt hoerbar, ein faelschlich unterdrueckter nie).
     */
    private suspend fun istPausiert(): Boolean = try {
        pausiert()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(LogTags.ALARM, "⚠️ EIGENE WECKER: Master-Pause nicht lesbar - gilt als nicht pausiert", e)
        false
    }

    /** Nachlese nach dem Stellen: ein Lesefehler aendert nichts am Ergebnis von Schritt 2. */
    private suspend fun automatikNochAn(): Boolean = try {
        automatikAn()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }

    /**
     * Ruecknahme eines nicht armierten Vorkommens: erst abbrechen, dann loeschen, NICHT abbrechbar
     * (sie stellt einen Zustand her). Wie `nimmAlarmZurueck` im AlarmViewModel - nachgebaut, weil
     * ein Hintergrund-Paket nichts aus `viewmodel.` importiert.
     */
    private suspend fun nimmZurueck(alarmId: Int) = withContext(NonCancellable) {
        (runCatching { alarme.abbrechen(alarmId) }.getOrElse { Result.failure(it) })
            .onFailure { Logger.w(LogTags.ALARM, "⚠️ EIGENE WECKER: Ruecknahme $alarmId - Abbruch fehlgeschlagen", it) }
        (runCatching { alarme.loeschen(alarmId) }.getOrElse { Result.failure(it) })
            .onFailure { Logger.w(LogTags.ALARM, "⚠️ EIGENE WECKER: Ruecknahme $alarmId - Loeschen fehlgeschlagen", it) }
    }

    private fun protokolliere(anlass: String, ergebnis: AbgleichErgebnis) {
        when (ergebnis) {
            is AbgleichErgebnis.Ausgesetzt -> {
                val zeile = "EIGENE WECKER ($anlass): ausgesetzt - ${ergebnis.grund}; nichts gestellt, nichts geraeumt"
                if (ergebnis.warnen) Logger.w(LogTags.ALARM, "⚠️ $zeile") else Logger.business(LogTags.ALARM, "⏸️ $zeile")
            }
            is AbgleichErgebnis.Abgeglichen -> {
                val zeile = "EIGENE WECKER ($anlass): gestellt ${ergebnis.gestellt}, geraeumt ${ergebnis.geraeumt}, " +
                    "uebersprungen ${ergebnis.uebersprungen.size}" +
                    ergebnis.uebersprungen.takeIf { it.isNotEmpty() }?.joinToString(prefix = " (", postfix = ")").orEmpty()
                val fehlschlag = ergebnis.uebersprungen.any { !it.startsWith("nicht wecken") }
                if (fehlschlag) Logger.w(LogTags.ALARM, "⚠️ $zeile") else Logger.business(LogTags.ALARM, "📅 $zeile")
            }
        }
    }

    companion object {
        private const val MS_PRO_TAG = 24L * 60L * 60L * 1000L

        private val ANZEIGE: DateTimeFormatter = DateTimeFormatter.ofPattern(DateTimeFormats.STANDARD_DATETIME)

        /** Ein Vorkommen als Wecker OHNE Termin - die Form, die alle Raeumzweige schonen (siehe Klasse). */
        internal fun alsAlarm(wecker: EigenerWecker, vorkommen: EigenesVorkommen, zone: ZoneId): AlarmInfo =
            AlarmInfo(
                id = vorkommen.alarmId,
                shiftId = vorkommen.shiftId,
                shiftName = wecker.name + MANUELLER_ALARM_SUFFIX,
                triggerTime = vorkommen.weckzeitpunkt,
                formattedTime = Instant.ofEpochMilli(vorkommen.weckzeitpunkt).atZone(zone).format(ANZEIGE),
                eventId = "",
                isSilent = wecker.stumm
            )
    }
}
