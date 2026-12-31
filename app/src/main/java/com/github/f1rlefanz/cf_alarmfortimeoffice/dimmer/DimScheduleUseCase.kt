package com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.GeklingelteWeckzeiten
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.HellAb
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.ExakteAlarme
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * Berechnet die Dimm-Zeitfenster aus EINER Quelle und steuert EINEN rollenden, exakten Alarm auf
 * den nächsten Fenster-Rand (Muster wie NachtDimmer-ScheduleManager /
 * [com.github.f1rlefanz.cf_alarmfortimeoffice.service.AlarmMaintenanceService]).
 *
 * Die Quelle sind seit #217 die Fenster AM TYP ([TypDimmQuelle]): pro Kalendertag die Fenster des
 * Typs, der die Schichtspanne traegt, an freien und freigegebenen Tagen die der festen Zeile
 * „Ohne Kalendereintrag“ (bzw. „wie <Typ>“). Einen Hauptschalter gibt es nicht mehr (SPEC E7):
 * `dim_enabled` wird nicht gelesen, ein Typ ohne wirksames Fenster dimmt an seinem Tag nicht.
 * Die Dimm-Regeln (`DimRuleRepository`) liest der Scheduler nicht mehr. CLOCK↔CLOCK-Fenster =
 * lückenlos jede Nacht, ALARM/SHIFT_END schicht-relativ, `ALARM_SONST_CLOCK` als Ende = „bis zur
 * Weckzeit, spätestens um X", leere Fensterliste = Unterdrückung. Details in
 * [DimWindowResolver.buildRuleSpans].
 *
 * Overlay ist an, wenn `now` in irgendeinem Fenster liegt (Vereinigung). Fail-open: lässt sich
 * der Alarm-Bestand nicht lesen, wird NICHT gedimmt.
 */
@Singleton
class DimScheduleUseCase @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val alarmUseCase: IAlarmUseCase,
    private val shiftSpanStore: ShiftSpanStore,
    private val freieTageStore: FreieTageStore,
    /**
     * Die Fenster-Quelle (#217). Gelesen wird STRIKT ueber [IShiftConfigRepository.getCurrentShiftConfig]
     * (ein Fehler ist nie eine leere oder die Standard-Konfiguration), nie ueber den Anzeige-Flow.
     * Dasselbe Muster wie `DndScheduleUseCase` (Rufbereitschafts-Flag).
     */
    private val shiftConfigRepository: IShiftConfigRepository,
    private val prefs: DimOverlayPrefs,
    private val correctionNotifier: DimCorrectionNotifier,
    private val masterPausePrefs: MasterPausePrefs,
    /**
     * Ort/Zone fuer "Nachlauf bis es hell ist" (#140). Gelesen NUR, wenn ein Fenster
     * das braucht; das Entsperr-Gate sitzt in der Implementierung (`stand()` liest vor der ersten
     * Entsperrung nichts).
     */
    private val tageslicht: TageslichtQuelle,
    /**
     * Die eigenen Wecker (#293) - ihre Fenster liefert [TypDimmQuelle], gelesen wird hier, STRIKT;
     * das ist die einzige Stelle, an der Fenster eigener Wecker entstehen. „Nicht stoeren“ liest die
     * Liste zusaetzlich selbst, aber nur fuer seinen Schalter „Solange gedimmt wird“, nie fuer Fenster
     * (Betreuer-Entscheidung #293, Option A).
     *
     * `null` heisst nur: in einem Unit-Test nicht mitgegeben (die vielen bestehenden Tests bauen den
     * Use-Case ohne ihn) - dann gibt es keine eigenen Wecker. Hilt gibt immer den echten Store.
     */
    private val eigeneWeckerStore: EigeneWeckerStore? = null
) {
    companion object {
        const val ACTION_TICK = "com.github.f1rlefanz.cf_alarmfortimeoffice.DIM_SCHED_TICK"
        private const val REQ_TICK = 7710
        /** Planungshorizont, EINE Quelle: [DimWindowResolver.KONFLIKT_HORIZONT_TAGE]. */
        private const val HORIZON_DAYS = DimWindowResolver.KONFLIKT_HORIZONT_TAGE
        /**
         * Rand (Tage) um den Horizont, aus dem die Vorkommen eigener Wecker geholt werden - der
         * Resolver nimmt davon nur die Tage seiner Schleife (einen Tag zurueck bis zum Horizont).
         */
        private const val EIGENE_RAND_TAGE = 2L
        /** Retry-Abstand, wenn der Alarm-Bestand gerade NICHT lesbar war (transienter Fehler). */
        private const val RETRY_MS = 15 * 60_000L

        /** Keep-alive-Abstand, wenn der Dimmer AN ist, aber gerade kein Fenster-Rand
         *  in der Zukunft liegt (z. B. Urlaubswoche ohne Schichten). */
        private const val KEEPALIVE_MS = 6 * 60 * 60_000L

        /**
         * Naechster Tick, wenn KEIN Fenster-Rand mehr in der Zukunft liegt. Ohne diesen Fallback
         * reisst die rollende Tick-Kette an dieser Stelle endgueltig ab und kann sich nicht selbst
         * wiederbeleben - sie haengt dann komplett an einem externen `enable()`. Real relevant:
         * nach einer Urlaubswoche ohne Schichten ist die Fensterliste leer, der letzte Tick
         * cancelt den Alarm; der neue Dienstplan wird spaeter von Aufrufern synchronisiert
         * (CalendarViewModel/ShiftViewModel/CalendarPreAlarmRefreshWorker), die Dimmer/DND
         * NICHT nacharmieren.
         *
         * Aendert NICHTS an der Bedeutung einer leeren Fensterliste (= heute wird nicht gedimmt,
         * z. B. Nachtdienst-Unterdrueckung) - es wird nur nachgesehen, statt aufzugeben. Ist der
         * Dimmer aus, bleibt die Kette bewusst self-cleaning (`null` = Alarm abbestellen).
         */
        @VisibleForTesting
        internal fun fallbackTick(now: Long, alarmReadFailed: Boolean, anySourceEnabled: Boolean): Long? = when {
            alarmReadFailed -> now + RETRY_MS
            anySourceEnabled -> now + KEEPALIVE_MS
            else -> null
        }
    }

    /** Fenster-Ergebnis samt der beiden Gruende, aus denen es LEER sein kann (siehe [fallbackTick]). */
    private data class Windows(
        /** Die Spannen samt Herkunft (#218) - die Herkunft liest nur [previewTimelineWithStatus]. */
        val mitHerkunft: List<DimWindowResolver.HerkunftSpan>,
        val alarmReadFailed: Boolean,
        val anySourceEnabled: Boolean,
        /**
         * Hat ein Typ oder die feste Zeile SICHER (gelesen, nicht vermutet) ein wirksames Fenster?
         * Rein diagnostisch (siehe [meldeAbschaltung]): "Fenster am Typ da, trotzdem kein Fenster"
         * ist der einzige Aus-Weg, der spaeter jemanden interessiert. Bei unlesbarer Grundlage
         * `false` - dafuer steht schon eine eigene WARN-Zeile im Log.
         */
        val typFensterVorhanden: Boolean = false
    ) {
        val spans: List<DimWindowResolver.DimSpan> get() = mitHerkunft.map { it.span }
    }

    /** Nur fuer die Messung (siehe computeWindows) - laeuft im Release-Build ins Leere. */
    private val zaehler = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * In welcher Dienst-Lage zuletzt "Fenster aktiv, aber Dienst nicht gebunden" gemeldet wurde -
     * gegen WARN-Spam; `null` = zuletzt nicht wirkungslos. `null` ist der richtige Startwert: nach
     * einem Prozessstart soll der Fall wieder einmal geloggt werden. Die Lage statt eines Booleans,
     * damit ein Wechsel von "ausgeschaltet" zu "eingeschaltet, aber nicht verbunden" (der Nutzer hat
     * den Schalter umgelegt, Android bindet trotzdem nicht) eine eigene Zeile bekommt.
     */
    @Volatile
    private var zuletztGemeldeteWirkungsloseLage: DimDiagnostik.DienstLage? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** Ist-Zustand anwenden + nächsten Wechsel planen. Self-cleaning, wenn nichts aktiv ist. */
    suspend fun enable() {
        // EIN Schnappschuss fuer beide Schritte, sonst koennte eine Fenstergrenze zwischen beide fallen
        // und das Overlay bis zum naechsten Tick an bleiben. Nur hier gekoppelt - Hergang reference/dimmer.md.
        val schnappschuss = applyCurrentStateIntern()
        scheduleNextTransitionIntern(schnappschuss)
    }

    /**
     * Räumt den laufenden Overlay-Zustand + die Korrektur-Notification weg und storniert den
     * rollenden [REQ_TICK]-Alarm - symmetrisch zu [enable]. Rührt bewusst KEINEN
     * [DimOverlayPrefs.Toggles]-Wert an, damit ein späteres [enable] die exakt vorherige
     * Konfiguration wiederherstellt.
     */
    suspend fun disable() {
        prefs.setActiveOverlay(false, prefs.strengthNow(), prefs.warmthNow())
        correctionNotifier.cancel()
        alarmManager().cancel(buildPendingIntent())
    }

    /**
     * Wendet den Ist-Zustand an UND die Dimmer-Korrektur-Notification (Feature C), falls per
     * [DimOverlayPrefs.correctionNotificationEnabled] aktiviert. Ein evtl. gesetzter
     * [DimOverlayPrefs.Override] (Heller/Dunkler/Pause) wird nur angewendet, solange er noch zur
     * gerade aktiven Fenster-Spanne gehört ([DimWindowResolver.isOverrideStale]) - ein stale
     * gewordener Override wird hier automatisch weggeräumt, kein zusätzlicher Timer nötig (der
     * ohnehin rollende Tick ruft diese Funktion an jeder Fenstergrenze neu auf).
     */
    suspend fun applyCurrentState() {
        applyCurrentStateIntern()
    }

    /**
     * Wie [applyCurrentState], liefert aber den verwendeten Fenster-Schnappschuss zurueck, damit
     * [enable] ihn an [scheduleNextTransitionIntern] weiterreichen kann. `null` heisst: es wurde
     * gar nicht gerechnet (Master-Pause) - dann soll der Planer selbst nachsehen.
     *
     * Privat, damit die oeffentliche Schnittstelle unveraendert bleibt: [Windows] ist ein
     * Implementierungsdetail und soll es bleiben.
     */
    private suspend fun applyCurrentStateIntern(): Windows? {
        // Zentraler Master-Pause-Backstop - Vorbild AlarmUseCase.syncAlarms(): jeder
        // Einstellungs-Setter ruft enable() UNGEGATET auf, und der rollende Tick plant sich selbst
        // nach. Ohne diesen Fangnetz-Punkt genuegt eine einzige
        // Einstellungs-Aenderung waehrend der Pause, um Dimmen + Tick-Kette dauerhaft wieder
        // anzuwerfen, obwohl die UI "pausiert" anzeigt. disable() bleibt bewusst UNgegatet, damit
        // MasterPauseUseCase.pause() weiter durchkommt.
        if (masterPausePrefs.pausedNow()) {
            meldeAbschaltung(DimDiagnostik.AbschaltGrund.MASTER_PAUSE)
            // Derselbe Aufraeumpfad wie disable(), aber ohne den rollenden Alarm anzufassen.
            // ACHTUNG, keine Garantie: applyCurrentState() wird auch OHNE
            // scheduleNextTransition() gerufen (DimNotificationService, die Dimm-Vorschau) -
            // "beide immer zusammen" gilt nur fuer enable().
            // Storniert wird der REQ_TICK-Alarm heute ausschliesslich von disable() bzw.
            // scheduleNextTransition(), und die Pause wird nur ueber MasterPauseUseCase.pause()
            // gesetzt, das disable() mit-ruft. Wer das Pause-Flag kuenftig woanders setzt, MUSS
            // disable() hinterherrufen - sonst bleibt der Exact-Alarm stehen und weckt das Geraet
            // weiter (wirkungslos, aber nicht kostenlos).
            prefs.setActiveOverlay(false, prefs.strengthNow(), prefs.warmthNow())
            correctionNotifier.cancel()
            // Kein Schnappschuss: bei Master-Pause wurde gar nichts gerechnet, und
            // scheduleNextTransition() hat denselben Backstop - es storniert ohnehin.
            return null
        }
        val now = System.currentTimeMillis()
        // Das ganze Ergebnis statt nur der Spannen: die Diagnostik unten braucht auch
        // `anySourceEnabled` und `typFensterVorhanden`, und beide fallen bei der Berechnung ohnehin an.
        val fenster = computeWindows()
        // Aktive Spanne (überlappen mehrere, gewinnt die dunkelste – Logik in DimWindowResolver).
        val active = DimWindowResolver.activeSpan(fenster.spans, now)

        // Serialisiert gegen DimNotificationService's eigenes Read-Modify-Write auf denselben
        // Override-Zustand - siehe DimOverlayPrefs.withOverrideLock.
        val (override, stale) = prefs.withOverrideLock {
            val ov = prefs.overrideNow()
            val isStale = DimWindowResolver.isOverrideStale(active?.range?.last, active?.strength, ov.windowEnd, ov.windowStrength)
            if (isStale && (ov.strengthDelta != 0 || ov.paused || ov.windowEnd != 0L)) {
                prefs.clearOverride()
            }
            ov to isStale
        }

        if (active == null) {
            // Der haeufigste Aus-Weg meldet seinen Grund - aus bereits gelesenen Werten, ohne DataStore-Zugriff.
            meldeAbschaltung(
                DimDiagnostik.abschaltGrund(
                    masterPause = false,
                    dimmenEingerichtet = fenster.anySourceEnabled,
                    typFensterVorhanden = fenster.typFensterVorhanden,
                    fensterAktiv = false,
                    overridePausiert = false
                )
            )
            prefs.setActiveOverlay(false, prefs.strengthNow(), prefs.warmthNow())
            correctionNotifier.cancel()
            return fenster
        }

        val effectiveDelta = if (stale) 0 else override.strengthDelta
        val isPaused = !stale && override.paused
        val effectiveStrength = DimWindowResolver.applyStrengthDelta(active.strength, effectiveDelta, DimOverlayPrefs.STRENGTH_MAX)

        // Diagnostik fuer "hat gedimmt/nicht gedimmt tatsaechlich stattgefunden": isRunning() ist
        // der einzige echte Bound-Status des Accessibility-Dienstes. Ohne diese Zeile ist im
        // Nachhinein aus dem Log nicht rekonstruierbar, ob ein aktives Fenster auf einen NICHT
        // gebundenen Dienst traf (z. B. ECM-Restricted-Settings nach Sideload).
        val dienstGebunden = DimAccessibilityService.isRunning()
        Logger.d(
            LogTags.DIMMER,
            "Dimm-Fenster aktiv: strength=$effectiveStrength warmth=${active.warmth} paused=$isPaused " +
                "accessibilityServiceBound=$dienstGebunden"
        )

        // WARN statt nur Debug (Release-Log); der Merker haelt es bei EINER Zeile je Zustandswechsel.
        val wirkungslos = DimDiagnostik.dimmenWirkungslos(
            fensterAktiv = true, overridePausiert = isPaused, dienstGebunden = dienstGebunden
        )
        // Die Lage nur lesen, wenn es etwas zu melden gibt - der Normalfall (gebunden) kostet so
        // keinen Einstellungs-Zugriff je Tick.
        val wirkungsloseLage = if (wirkungslos) DimAccessibilityService.lage(context) else null
        if (wirkungsloseLage != zuletztGemeldeteWirkungsloseLage) {
            zuletztGemeldeteWirkungsloseLage = wirkungsloseLage
            if (wirkungsloseLage != null) {
                // Die Klammer unterscheidet die beiden Ursachenklassen (Schalter an vs. Dienst aus).
                val ursache =
                    if (wirkungsloseLage == DimDiagnostik.DienstLage.EINGESCHALTET_NICHT_VERBUNDEN) {
                        "Schalter steht auf AN, aber das System hat den Dienst nicht gebunden - z. B. " +
                            "UiAutomation/adb, oder ein haengender Binde-Zustand"
                    } else {
                        "Schalter in den Bedienungshilfen ist AUS - abgeschaltet, Neuinstallation " +
                            "oder ECM-Sperre nach Sideload"
                    }
                Logger.w(
                    LogTags.DIMMER,
                    "Dimm-Fenster aktiv, aber Bedienungshilfen-Dienst NICHT gebunden - es wird " +
                        "nichts verdunkelt (Lage=$wirkungsloseLage: $ursache)"
                )
            }
        }

        if (isPaused) {
            // paused=true => gar kein Overlay berechnen (nicht nur strength=0 - der Nutzer hat
            // das Dimmen bewusst ausgesetzt).
            meldeAbschaltung(DimDiagnostik.AbschaltGrund.OVERRIDE_PAUSIERT)
            prefs.setActiveOverlay(false, prefs.strengthNow(), prefs.warmthNow())
        } else {
            prefs.setActiveOverlay(true, effectiveStrength, active.warmth)
        }

        if (prefs.correctionNotificationEnabledNow()) {
            correctionNotifier.show(effectiveStrength, active.warmth, isPaused, dienstGebunden)
        } else {
            correctionNotifier.cancel()
        }
        return fenster
    }

    /**
     * Protokolliert, WARUM das Overlay abgeschaltet wird.
     *
     * Das Level verzweigt am Verdachtsmoment, nach dem Vorbild von `visibilitySnapshot()` am
     * Weckbildschirm: Was der Nutzer selbst eingestellt hat (Pause, kein Typ dimmt, Fenster von
     * Hand pausiert) ist kein Vorfall und bleibt DEBUG - im Release-Log waere es taeglich
     * wiederkehrendes Rauschen. WARN bekommt nur der eine Fall, bei dem spaeter jemand fragen
     * wird: Fenster am Typ da, trotzdem kein Fenster. Genau der ist im Release-Log noetig,
     * weil dort nur WARN+ landet.
     *
     * Der Dienst-Zustand haengt bewusst mit dran: ein aktives Fenster auf einem NICHT gebundenen
     * Dienst sieht im Log sonst genauso aus wie ein gebundener ohne Fenster.
     */
    private fun meldeAbschaltung(grund: DimDiagnostik.AbschaltGrund) {
        val zeile = "Dimmen aus - Grund=$grund bound=${DimAccessibilityService.isRunning()}"
        if (DimDiagnostik.istVerdaechtig(grund)) {
            Logger.w(LogTags.DIMMER, zeile)
        } else {
            Logger.d(LogTags.DIMMER, zeile)
        }
    }

    /**
     * Aktive Spanne JETZT, ohne Seiteneffekt - fuer [DimNotificationService], damit der den
     * korrekten `windowEnd`-Schluessel fuer einen Override kennt, ohne die Fensterlogik zu
     * duplizieren.
     */
    suspend fun activeSpanNow(): DimWindowResolver.DimSpan? = DimWindowResolver.activeSpan(windows(), System.currentTimeMillis())

    suspend fun scheduleNextTransition() {
        scheduleNextTransitionIntern(null)
    }

    /** Wie [scheduleNextTransition], nutzt aber einen bereits vorliegenden Schnappschuss. */
    private suspend fun scheduleNextTransitionIntern(vorberechnet: Windows?) {
        val am = alarmManager()
        val pi = buildPendingIntent()
        // Master-Pause-Backstop, siehe applyCurrentState().
        if (masterPausePrefs.pausedNow()) {
            am.cancel(pi)
            Logger.d(LogTags.DIMMER, "Master-Pause aktiv - kein Dimm-Tick geplant")
            return
        }
        val next = computeNextTransition(System.currentTimeMillis(), vorberechnet)
        if (next == null) {
            am.cancel(pi)
            return
        }
        ExakteAlarme.stelle(am, next, pi)
        Logger.d(LogTags.DIMMER, "Naechster Dimm-Wechsel geplant: ${java.util.Date(next)}")
    }

    // --- Fenster-Berechnung (reine Zeitmathematik in DimWindowResolver) ---

    /**
     * Vorschau samt dem Grund, aus dem sie LEER sein kann. Ohne [alarmReadFailed] ist ein
     * transienter Lesefehler des Alarm-Bestands von "heute gibt es einfach kein Fenster" nicht zu
     * unterscheiden - und genau diese Unterscheidung braucht DND-Modus 1 ("Schlaf-Fenster folgt dem
     * Dimmer"), um seinen 15-Minuten-Retry-Tick statt des 6-Stunden-Keep-alive zu planen. Der
     * Dimmer selbst holt sich den Retry ueber [computeNextTransition]/[fallbackTick]; ohne diesen
     * Kanal erholte sich der Dimmer nach 15 Minuten, DND aber erst nach 6 Stunden - die laufende
     * Nacht wurde gedimmt, blieb aber ohne "Nicht stoeren".
     */
    data class TimelinePreview(
        val intervals: List<DimWindowResolver.ResolvedInterval>,
        val alarmReadFailed: Boolean
    )

    /**
     * Siehe [previewTimeline] - identische Berechnung, zusaetzlich mit dem Lesefehler-Status.
     *
     * [mitWeckzeitNachlauf] = false laesst den Nachlauf nach der Weckzeit weg
     * ([DimWindow.weckzeitNachlaufMinuten]): DND-Modus 1 folgt dem Dimmer, endet aber an der
     * Weckzeit - wer gerade geweckt wurde, soll erreichbar sein (Nutzerentscheidung 13.10.2026).
     *
     * [nurTage] behaelt nur die Spannen der Tage, deren Herkunft er annimmt - VOR dem Vereinen, denn
     * danach ist die Herkunft weg (#218): „Nicht stoeren“ folgt dem Dimmer nur an Tagen, deren Typ
     * (bzw. die feste Zeile) „Solange gedimmt wird“ an hat. Welche das sind, entscheidet der
     * Aufrufer; der Dimmer kennt den Schalter nicht (Einbahnstrasse). Ohne Filter: alle Tage.
     */
    suspend fun previewTimelineWithStatus(
        mitWeckzeitNachlauf: Boolean = true,
        nurTage: (DimWindowResolver.SpanHerkunft) -> Boolean = { true }
    ): TimelinePreview {
        val now = System.currentTimeMillis()
        val w = computeWindows(mitWeckzeitNachlauf)
        val behalten = w.mitHerkunft.filter { nurTage(it.herkunft) }.map { it.span }
        return TimelinePreview(
            intervals = DimWindowResolver.mergeToTimeline(behalten).filter { it.range.last > now },
            alarmReadFailed = w.alarmReadFailed
        )
    }

    /** Vorschau fuer die UI (siehe [DimWindowResolver.mergeToTimeline]) - identische Berechnung wie
     * der echte Scheduler, aber ohne jeden Seiteneffekt. Bereits BEENDETE Abschnitte werden
     * ausgeblendet: die Fenster-Quellen rechnen bewusst einen Kalendertag zurueck (siehe
     * `DimWindowResolver.LOOKBACK_DAYS`), damit eine ueber Mitternacht laufende Nacht nach dem
     * Datumswechsel nicht verschwindet - fuer "die naechsten Abschnitte" ist die Vornacht aber
     * Rauschen. Fuer DND-Modus 1 macht der Filter keinen Unterschied: dessen Aktiv-Test ist ebenso
     * halb offen (`first <= now < last`, siehe `DndScheduleUseCase.isActiveAt`), ein hier
     * herausgefiltertes Intervall (`range.last <= now`) faellt dort also genauso durch. */
    suspend fun previewTimeline(): List<DimWindowResolver.ResolvedInterval> =
        previewTimelineWithStatus().intervals

    private suspend fun windows(): List<DimWindowResolver.DimSpan> = computeWindows().spans

    /**
     * MESSZAEHLER, nur im Debug-Build wirksam (Logger.d). Beantwortet die Frage, die sonst
     * geschaetzt werden muesste: wie oft und wie teuer wird die komplette Fenster-Zeitleiste
     * tatsaechlich gerechnet? Anlass war die Beobachtung, dass nach einer Installation DREI
     * unabhaengige Ketten (Migration, Wartung, Boot-Recovery) binnen fuenf Sekunden dasselbe
     * Ergebnis erzeugten.
     */
    private suspend fun computeWindows(mitWeckzeitNachlauf: Boolean = true): Windows {
        val begonnen = System.nanoTime()
        return computeWindowsIntern(mitWeckzeitNachlauf).also {
            Logger.d(
                LogTags.DIMMER,
                "computeWindows #${zaehler.incrementAndGet()} in " +
                    "${(System.nanoTime() - begonnen) / 1_000_000.0} ms " +
                    "(${it.spans.size} Spannen)"
            )
        }
    }

    private suspend fun computeWindowsIntern(mitWeckzeitNachlauf: Boolean): Windows {
        // DIE EINZIGE FENSTER-QUELLE (#217): die Fenster am Typ und an der festen Zeile. Kein
        // Hauptschalter mehr - `dim_enabled` wird hier bewusst NICHT gelesen (SPEC E7).
        //
        // ZUERST und STRIKT: Ist die Konfiguration nicht lesbar (vor der ersten Entsperrung
        // verweigert das Repository den Read, eine kaputte Konfiguration meldet es als Fehler),
        // wird nicht gedimmt - aber die Kette bestellt sich NICHT ab: `alarmReadFailed` plant den
        // 15-min-Retry, dieselbe Behandlung wie unlesbare Schichtspannen. Ein Fehler darf nie zu
        // "kein Typ hat Fenster" werden, sonst risse die Tick-Kette an einem voruebergehenden
        // Lesefehler ab. Und vor dieser Pruefung wird kein weiterer CE-Speicher angefasst.
        val config = shiftConfigRepository.getCurrentShiftConfig().getOrElse { e ->
            Logger.w(LogTags.DIMMER, "Schicht-Konfiguration nicht lesbar - kein Dimming, Retry (${e.javaClass.simpleName})")
            return Windows(emptyList(), alarmReadFailed = true, anySourceEnabled = true)
        }
        // DIE EIGENEN WECKER (#293), gleich nach der Konfiguration und ebenso STRIKT: ein Lesefehler
        // (vor der Entsperrung, ein unlesbarer Eintrag) wird behandelt wie der der Konfiguration -
        // kein Dimmen, 15-min-Retry -, nie als "keine eigenen Wecker". Sonst liefe an einem Tag, an
        // dem ein eigener Wecker die Regel stellt, still das Fenster eines Typs (Festlegung #293:
        // Richtung der Degradation wie beim Dimmer, aus).
        val eigeneWecker = eigeneWeckerStore?.lesen()?.getOrElse { e ->
            Logger.w(LogTags.DIMMER, "Eigene Wecker nicht lesbar - kein Dimming, Retry (${e.javaClass.simpleName})")
            return Windows(emptyList(), alarmReadFailed = true, anySourceEnabled = true)
        }.orEmpty()
        val quelle = TypDimmQuelle(config, vorgabeWaerme = prefs.warmthNow(), eigeneWecker = eigeneWecker)
        // Kein Typ, nicht die feste Zeile und kein aktiver eigener Wecker hat ein wirksames Fenster:
        // nichts zu dimmen, und die Kette darf sich abbestellen (self-cleaning). Jede Aenderung an
        // einem Typ armiert neu (`ShiftViewModel.updateShiftConfig` -> `ZeitkettenArmierer`), ebenso
        // die Migration und jedes Schreiben eines eigenen Weckers (`EigeneWeckerUseCase`).
        if (!quelle.hatWirksamesFenster) return Windows(emptyList(), alarmReadFailed = false, anySourceEnabled = false)

        val alarmsResult = alarmUseCase.getAllAlarms()
        if (alarmsResult.isFailure) {
            // Fail-open unveraendert: kein Dimming. Aber die Tick-Kette darf daran nicht
            // ABREISSEN - alarmReadFailed sorgt in scheduleNextTransition fuer einen Retry-Tick.
            Logger.w(LogTags.DIMMER, "Alarm-Bestand nicht lesbar - kein Dimming (fail-open)")
            return Windows(emptyList(), alarmReadFailed = true, anySourceEnabled = true)
        }
        val alarms = alarmsResult.getOrDefault(emptyList()).filter { it.isActive }

        // Schichtspannen statt Alarm-Bestand (der ueberlebt die Weckzeit nicht) - siehe ShiftSpanStore, reference/dimmer.md.
        val spansResult = shiftSpanStore.spansNow()
        if (spansResult.isFailure) {
            Logger.w(LogTags.DIMMER, "Schichtspannen nicht lesbar - kein Dimming (fail-open)")
            return Windows(emptyList(), alarmReadFailed = true, anySourceEnabled = true)
        }
        // FREIGEGEBENE TAGE: an einem vom Nutzer freigegebenen Tag findet der Dienst nicht statt,
        // also darf er auch keine SCHICHT-Fenster erzeugen. Gefiltert wird hier, an der Quelle. Der Tag sieht danach fuer
        // die Fensterlogik aus wie jeder andere freie Tag (FREI-Regel greift), und das ist
        // Absicht: der Nutzer HAT frei. Ein Lesefehler des Freigabe-Speichers degradiert auf
        // "keine Freigabe" - lieber einmal zuviel gedimmt als eine unerwartet helle Nacht.
        val spans = FreieTageStore.filtereSpannen(
            spannen = spansResult.getOrDefault(emptyList()),
            freieTage = freieTageStore.freieTageNow(),
            zone = zone
        )

        // DIE EINZIGE FENSTER-QUELLE: je Kalendertag die Regel EINES Typs, gewaehlt aus ALLEN
        // Schichten des Tages (DimWindowResolver.buildRuleSpans); Unterdrueckung (ein Typ ohne
        // wirksames Fenster) schlaegt alles. Den Tag bei einem Konflikt auszulassen ist verboten -
        // es gibt keine zweite Quelle, die einspringen koennte.
        // `triggerTime` MUSS hier die urspruenglich berechnete Weckzeit sein, auch wenn sie
        // laengst verstrichen ist: DimWindowResolver leitet daraus den KALENDERTAG des Slots ab
        // (buildRuleSpans). Genau deshalb fuehrt ShiftSpan sie mit - mit einem Platzhalter waere
        // der Slot auf 1970 datiert und die Tagesverankerung der Dimm-Fenster kaputt.
        val slots = spans.map { DimWindowResolver.AlarmSlot(it.alarmTriggerTime, it.shiftName, it.endTime) }

        // ZEITLEISTE ALLER WECKZEITEN - nur fuer den Ende-Anker ALARM_SONST_CLOCK ("bis zur
        // Weckzeit, spaetestens um X"). Sie ist bewusst eine ZWEITE, flachere Sicht neben `slots`
        // und ersetzt diese nicht:
        //
        // - `slots` beantwortet "welche Regel gilt an diesem Kalendertag" und braucht dafuer den
        //   Schichtnamen. Die Zeitleiste beantwortet nur "wann klingelt als naechstes etwas".
        // - Deshalb duerfen hier MANUELLE Wecker mit hinein, die gar keine Schichtspanne haben.
        //   Genau die sollen ein Nacht-Fenster beenden - wer sich einen Wecker stellt, will um
        //   diese Zeit einen hellen Bildschirm. Sie in `slots` aufzunehmen waere dagegen falsch:
        //   ein manueller Wecker macht aus einem freien Tag keinen Schicht-Tag, und die
        //   Regel-Auswahl (FREI vs. Schicht) wuerde still kippen.
        // - Manuelle Wecker laufen bewusst NICHT durch den Freie-Tage-Filter: eine Tagesfreigabe
        //   streicht den DIENST, nicht einen selbst gestellten Wecker (siehe TagFreigabeUseCase,
        //   "nimmt MANUELLE Wecker aus"). Er klingelt also - und muss das Fenster beenden.
        // - `spans` ist bereits gefiltert; an einem freigegebenen Tag steht dort nichts mehr, und
        //   das Nacht-Fenster laeuft dort korrekt bis zu seiner Uhrzeit durch.
        //
        // WAS EIN MANUELLER WECKER SEIT DEM EIN-MODELL-UMBAU NICHT MEHR KANN - bewusst in Kauf
        // genommen, hier festgehalten, damit es nicht als Bug gesucht wird: Er erreicht die
        // Fensterlogik AUSSCHLIESSLICH ueber diese Zeitleiste, also nur ueber den ENDE-Anker
        // ALARM_SONST_CLOCK. Er kann ein laufendes Nacht-Fenster beenden - aber kein Fenster mehr
        // selbst AUFSPANNEN. Die alte Wellness-Quelle konnte das: sie legte um JEDE Weckzeit des
        // Alarm-Bestands ein Wind-down-Fenster, also auch um einen selbst gestellten Wecker. Als
        // Regel ausgedrueckt (Fenster `ALARM -X` -> `ALARM +0`) geht das nicht mehr, weil
        // ALARM-verankerte Regelfenster ueber `slots` aufgeloest werden und dort nur
        // SCHICHTSPANNEN stehen. Wer vor einem manuellen Wecker gedimmt haben will, deckt das
        // ueber ein Nacht-Fenster mit CLOCK-Start ab (das endet dann an genau diesem Wecker).
        // Die Alternative - manuelle Wecker in `slots` aufzunehmen - ist ausgeschlossen: sie
        // wuerde aus einem freien Tag still einen Schicht-Tag machen und die FREI-Regel aushebeln.
        //
        // GEKLINGELTE WECKZEITEN (seit 13.10.2026): Der Alarm-Bestand wirft Verstrichenes beim
        // Laden weg - ein MANUELLER Wecker fiel damit nach dem Klingeln aus der Zeitleiste, und
        // jede spaetere Neuberechnung oeffnete die Nacht erneut bis zur Uhrzeit-Grenze (Fairphone:
        // Update um 05:36 nach dem 05:30-Wecker, gedimmt bis 07:00). Der Merker haelt sie so lange
        // vor wie die Schichtspannen ihre Weckzeiten. Hergang an [GeklingelteWeckzeiten].
        //
        // EIGENE WECKER (#293) dagegen stellen an den Tagen ihrer Vorkommen die Regel wie ein Eintrag
        // (siehe TypDimmQuelle) - verankert an ihrem Weckzeitpunkt. Der steht deshalb auch in der
        // Zeitleiste: ein Fenster "bis zum Wecker" endet daran auch dann, wenn das Vorkommen schon
        // verstrichen ist (der Alarm-Bestand kennt es dann nicht mehr) oder noch nicht gestellt wurde.
        val heute = LocalDate.now(zone)
        val eigene = quelle.eigeneEintraege(
            von = heute.minusDays(EIGENE_RAND_TAGE).atStartOfDay(zone).toInstant(),
            bis = heute.plusDays(HORIZON_DAYS + EIGENE_RAND_TAGE).atStartOfDay(zone).toInstant(),
            zone = zone
        )
        val weckzeiten = (
            spans.map { it.alarmTriggerTime } +
                alarms.map { it.triggerTime } +
                GeklingelteWeckzeiten.lies(context) +
                eigene.map { it.slot.triggerTime }
            )
            .distinct()
            .sorted()

        val spannen = DimWindowResolver.buildRuleSpansMitHerkunft(
            alarms = slots,
            horizonDays = HORIZON_DAYS,
            today = heute,
            zone = zone,
            ruleForShift = quelle::fuerSchicht,
            ruleForFreeDay = quelle::fuerFreienTag,
            weckzeiten = weckzeiten,
            mitWeckzeitNachlauf = mitWeckzeitNachlauf,
            hellZeitpunkt = hellZeitpunktFuer(quelle.regeln, mitWeckzeitNachlauf),
            eigene = eigene,
        )

        return Windows(spannen, alarmReadFailed = false, anySourceEnabled = true, typFensterVorhanden = true)
    }

    /**
     * Der Tageslicht-Schnappschuss fuer [DimWindowResolver.buildRuleSpans] - aber NUR, wenn ein
     * Typ oder die feste Zeile ([TypDimmQuelle.regeln]) ein Fenster hat, dessen Nachlauf am
     * Tageslicht endet (#140). Sonst wird
     * nichts gelesen: der Tick laeuft auch im Direct-Boot-Prozess, und ein unnoetiger Read ist
     * dort genau die Flaeche, die wir nicht wollen. Die DND-Sicht (ohne Nachlauf) braucht ihn nie.
     *
     * Fail-safe: [TageslichtQuelle.stand] wirft laut Vertrag nicht; falls doch, gilt der volle
     * Nachlauf (WARN, ohne Ort) - in die Tick-Kette darf hier nichts durchschlagen.
     */
    private suspend fun hellZeitpunktFuer(rules: List<DimRule>, mitWeckzeitNachlauf: Boolean): HellZeitpunkt {
        if (!mitWeckzeitNachlauf) return OHNE_TAGESLICHT
        val gebraucht = rules.any { r ->
            r.enabled && r.windows.any { w ->
                w.endAnchor == DimAnchor.ALARM_SONST_CLOCK &&
                    w.weckzeitNachlaufMinuten > 0 &&
                    w.nachlaufBisHell != HellAb.IMMER
            }
        }
        if (!gebraucht) return OHNE_TAGESLICHT
        val stand = try {
            tageslicht.stand()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.DIMMER, "Tageslicht nicht lesbar - Nachlauf gilt voll (${e.javaClass.simpleName})")
            return OHNE_TAGESLICHT
        }
        return stand::hellZeitpunkt
    }

    private suspend fun computeNextTransition(now: Long, vorberechnet: Windows? = null): Long? {
        // Der Schnappschuss kommt aus enable() (siehe dort). Fehlt er - jeder Einzelaufruf von
        // scheduleNextTransition() -, wird wie bisher frisch gerechnet. Die Fenster-Grenzen werden
        // ohnehin gegen `now` gefiltert, ein Schnappschuss aus derselben Coroutine ist also nicht
        // "veraltet", sondern genau der Stand, den auch applyCurrentState() angewendet hat.
        val w = vorberechnet ?: computeWindows()
        return w.spans
            .flatMap { listOf(it.range.first, it.range.last) }
            .filter { it > now }
            .minOrNull()
            ?: fallbackTick(now, w.alarmReadFailed, w.anySourceEnabled)
    }

    private fun alarmManager() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun buildPendingIntent(): PendingIntent {
        val intent = Intent(context, DimScheduleReceiver::class.java).setAction(ACTION_TICK)
        return PendingIntent.getBroadcast(
            context,
            REQ_TICK,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
