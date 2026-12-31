package com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase

import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueSchedule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.repository.interfaces.IHueConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueLightUseCaseAdvanced
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.AutoOffTarget
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.IHueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightAction
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.LightTargets
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.RuleExecutionResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.TargetReconcileResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.interfaces.RuleValidationResult
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.util.HueConstants
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftMatch
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.HellAb
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtStand
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * UseCase for Hue Rule operations with shift integration
 */
@Singleton
class HueRuleUseCase @Inject constructor(
    private val configRepository: IHueConfigRepository,
    private val lightUseCase: IHueLightUseCaseAdvanced,
    /**
     * Ort und Zone fuer die Tageslicht-Bedingung (#140). Hilt bindet die echte Quelle (das
     * Tageslicht-Repository, mit Entsperr-Gate VOR jedem Lesen); der Kotlin-Default haelt die
     * Tests, die diesen UseCase direkt bauen, ohne Ort - dann laeuft jede Regel.
     */
    private val tageslicht: TageslichtQuelle = TageslichtQuelle.OHNE,
    /**
     * Woher [getAllRules] die Lichtregeln liest (#249): die Regeln am Typ, STRIKT gelesen. Hilt
     * bindet die Schicht-Konfiguration (`HueModule`); der Kotlin-Default scheitert bei jedem Lauf
     * und meldet nie „keine Regeln“ - ein Test, der ihn vergisst, sieht einen Fehlschlag.
     */
    private val typLicht: TypLichtQuelle.Leser = TypLichtQuelle.Leser.NICHT_VERBUNDEN,
    /**
     * Wohin [createRule], [updateRule], [deleteRule] und [reconcileTargets] schreiben (#250): an
     * den Typ, in EINER Transaktion ([IShiftConfigRepository.updateShiftConfig]). Hilt bindet das
     * Repository direkt; `null` (Kotlin-Default fuer Tests) laesst jeden Schreibvorgang scheitern,
     * statt still in den Altbestand zu schreiben.
     */
    private val schichtKonfiguration: IShiftConfigRepository? = null
) : IHueRuleUseCase {

    /**
     * Die Sonnenaufgangs-Ausfuehrung liegt in einer eigenen Klasse, wird hier aber INTERN
     * erzeugt: kein Hilt-Binding. Es gibt genau einen Besitzer der Rampe, und das ist dieser
     * UseCase. Den Tageslicht-Stand holt sie ueber [tageslichtStand] - denselben, nie werfenden
     * Weg wie alle anderen Aufrufer.
     */
    private val sunriseExecutor = HueSunriseExecutor(
        lightUseCase,
        ladeStand = { tageslichtStand() },
        fruehAusFuer = ::fruehAusFuer
    ) { getAllRules() }

    /**
     * Ab wann der Bridge-Timer des Auto-Aus zaehlt (#143). Test-Naht wie `AlarmUseCase.uhr` - kein
     * Konstruktor-Parameter, sonst muesste Hilt eine Funktion binden.
     */
    internal var jetzt: () -> Long = System::currentTimeMillis

    companion object {
        /** Hoechstzahl der Lichtregeln je Typ - und je eigenem Wecker (#294, dieselbe Pruefung). */
        internal const val MAX_RULES_PER_SHIFT = 10

        /**
         * Schichtmuster einer Regel, die fuer JEDE Schicht gilt (Editor: "Alle Schichten").
         * `internal` statt `private`, weil [HueSunriseExecutor] und die Regel-UI dasselbe Muster
         * auswerten muessen - ein zweites Literal waere eine zweite Wahrheit.
         * Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
         */
        internal const val UNIVERSAL_SHIFT_PATTERN = "ALL"

        // 1 wie die UI (isNotBlank): eine reale Regel heisst "FS", und updateRule validiert
        // ebenfalls. Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
        private const val MIN_RULE_NAME_LENGTH = 1
        private const val MAX_RULE_NAME_LENGTH = 50

        /** Shortened ramp duration used when previewing a sunrise via "Regel testen". */
        private const val SUNRISE_TEST_DURATION_MINUTES = 1

        /**
         * Shortened auto-off delay used when previewing a rule's auto-off via "Regel testen".
         * Kept short ("zügig") so the tester sees lights go on and back off within the preview,
         * instead of waiting for the real configured duration (which can be many minutes).
         */
        private const val AUTO_OFF_TEST_DURATION_SECONDS = 20

        /**
         * Die Pruefung einer Lichtregel (Name, Ziele, Wertebereiche, Szene gegen Sonnenaufgang) als
         * REINE Funktion - der Kern von [validateRule]. Herausgeloest fuer #294: Die Lichtregeln eines
         * eigenen Weckers (`EigeneWeckerUseCase`) nehmen DIESELBE Pruefung wie die am Typ, ohne eine
         * Instanz dieses UseCase zu brauchen.
         */
        internal fun pruefeRegel(rule: HueSchedule): RuleValidationResult {
            val errors = mutableListOf<String>()
            val warnings = mutableListOf<String>()
        
            if (rule.name.length < MIN_RULE_NAME_LENGTH) {
                errors.add("Rule name must be at least $MIN_RULE_NAME_LENGTH characters long")
            }
        
            if (rule.name.length > MAX_RULE_NAME_LENGTH) {
                errors.add("Rule name must be at most $MAX_RULE_NAME_LENGTH characters long")
            }
        
            if (rule.shiftPattern.isBlank()) {
                errors.add("Shift pattern cannot be empty")
            }
        
            if (rule.lightActions.isEmpty()) {
                errors.add("Rule must have at least one light action")
            }
        
            // Sonnenaufgang und Szene schliessen sich aus: die Rampe erzeugt den Lichtzustand ueber
            // die Zeit, die Szene bringt ihn fertig mit. Beides zusammen waeren zwei Wahrheiten fuer
            // denselben Zustand, und welche gewinnt, haenge am Timing zweier Bridge-Aufrufe.
            if (rule.sunrise?.enabled == true && rule.lightActions.any { it.isScene }) {
                errors.add("Sonnenaufgang und Szene schliessen sich aus - waehle eines von beidem")
            }

            rule.lightActions.forEach { action ->
                if (action.targetId.isBlank()) {
                    errors.add("Light action must have a valid target ID")
                }

                if (action.isScene) {
                    // Eine Szene wird ueber /groups/<id>/action angewendet - ohne Gruppenziel gibt
                    // es keinen Endpunkt, an den sie gehen koennte.
                    if (!action.isGroup) {
                        errors.add("Ein Szenen-Ziel braucht eine Gruppe (Raum oder Zone)")
                    }
                    if (action.brightness != null || action.hue != null ||
                        action.saturation != null || action.colorTemperature != null
                    ) {
                        errors.add("Eine Szene bestimmt Helligkeit und Farbe selbst")
                    }
                }
            
                action.brightness?.let { brightness ->
                    if (brightness < 0 || brightness > 255) {
                        errors.add("Brightness must be between 0 and 255")
                    }
                }
            
                action.hue?.let { hue ->
                    if (hue < 0 || hue > 65535) {
                        errors.add("Hue must be between 0 and 65535")
                    }
                }
            
                action.saturation?.let { saturation ->
                    if (saturation < 0 || saturation > 255) {
                        errors.add("Saturation must be between 0 and 255")
                    }
                }

                action.colorTemperature?.let { ct ->
                    if (ct < HueConstants.Lights.MIN_COLOR_TEMPERATURE || ct > HueConstants.Lights.MAX_COLOR_TEMPERATURE) {
                        errors.add("Color temperature must be between ${HueConstants.Lights.MIN_COLOR_TEMPERATURE} and ${HueConstants.Lights.MAX_COLOR_TEMPERATURE} mireds")
                    }
                }
            }
        
            return RuleValidationResult(
                isValid = errors.isEmpty(),
                errors = errors,
                warnings = warnings
            )
        }

        /**
         * Auto-Aus-Ziele von BEREITS AUSGEWAEHLTEN Regeln - bewusst OHNE eigenen Schicht-Filter
         * (die Auswahl gehoert allein [findApplicableRules]), sonst verloeren UNIVERSAL-Regeln ihr
         * Auto-Aus. Besitzt nur den Rechenweg inkl. Sonnenaufgangs-Versatz und der Kuerzung bis
         * zum Hell-Zeitpunkt ([HueSchedule.ausBeiHell], #143; ohne [fruehAus] keine Kuerzung).
         * Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
         */
        internal fun autoOffTargetsOf(
            rules: List<HueSchedule>,
            fruehAus: FruehAus? = null,
            minutenBisWecker: Int = 0
        ): List<AutoOffTarget> {
            return try {
                // Gezaehlt wird ab JETZT. Im Weckzeit-Pfad ist das die Weckzeit, in der Vorab-Rampe
                // liegt der Wecker noch [vorlauf] Minuten voraus. Ein verspaeteter Worker (negativ)
                // schaltet nie VOR der Regeldauer aus.
                val vorlauf = minutenBisWecker.coerceAtLeast(0)
                rules.asSequence()
                    // Only the light actions' `duration` decides whether auto-off applies -
                    // sunrise rules included (auto-off then counts from the ramp's end state).
                    .flatMap { rule ->
                        // A ramp starting AT the alarm time (startBeforeAlarm == false) is only bright
                        // after durationMinutes - delay the auto-off by that so it never fires mid-ramp.
                        val sunriseOffsetMinutes = rule.sunrise
                            ?.takeIf { it.enabled && !it.startBeforeAlarm }
                            ?.durationMinutes ?: 0
                        val rampenEnde = vorlauf + sunriseOffsetMinutes
                        // #143: spaetestens, wenn es hell wird - EINMAL je Regel ausgewertet.
                        val f = fruehAus
                        val hell = f?.let { hellNachWeckzeit(rule.ausBeiHell, it.weckzeit, it.stand) }
                        val bisHell = if (f != null && hell != null) aufgerundeteMinuten(f.jetzt, hell) else null
                        var vorgezogen = false
                        val ziele = rule.lightActions
                            .filter { action -> action.on == true && (action.duration ?: 0) > 0 && action.targetId.isNotBlank() }
                            .map { action ->
                                val nachDauer = rampenEnde + action.duration!!
                                val minuten = kuerzeAutoAus(nachDauer, rampenEnde, bisHell)
                                if (minuten < nachDauer) vorgezogen = true
                                AutoOffTarget(action.targetId, action.isGroup, minuten)
                            }
                        if (vorgezogen && f != null && hell != null) rule.logVorgezogen(hell, f.stand)
                        ziele.asSequence()
                    }
                    .distinct()
                    .toList()
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_USECASE, "Failed to compute auto-off actions", e)
                emptyList()
            }
        }

        /**
         * Auto-Aus fuer eine Vorab-Rampe, die GERADE gestartet ist - gezaehlt ab JETZT, deshalb
         * die Minuten bis zur Weckzeit obendrauf, gekuerzt auf den Hell-Zeitpunkt (#143, [fruehAus]
         * aus [fruehAusFuer], derselbe Weg wie im Weckzeit-Pfad). Endet also zum selben Zeitpunkt
         * wie das Auto-Aus, das der Weckzeit-Pfad spaeter anlegt.
         *
         * WARUM (Krankheitstag-Pruefung, 14.10.2026): Laeuft die Rampe schon und der Nutzer tippt
         * „Dienst fällt aus“ oder „Nicht wecken“, wird der Wecker geloescht und feuert nie - der
         * Weckzeit-Pfad im `AlarmReceiver`, bis dahin der EINZIGE Ort fuer das Auto-Aus, laeuft
         * nicht, und das Licht blieb an. Ein Abbrechen der Rampe beim Tippen waere kein Ersatz:
         * es haengt am lebenden Prozess. Der Zeitplan liegt auf der Bridge.
         *
         * Feuert der Wecker doch, ersetzt `scheduleBridgeAutoOff` den Zeitplan - je ZIEL: geraeumt
         * wird nur, was fuer dieselbe Lampe/Gruppe neu angelegt wird. Bleibt er stehen (die Regel
         * ist zur Weckzeit weggefallen, etwa durch Tageslicht, oder die Weckzeit-Regeln haben kein
         * Auto-Aus fuer diese Ziele), schaltet er erst NACH Weckzeit plus Regeldauer aus - genau
         * das, was die Regel ohnehin verspricht.
         */
        internal fun vorabAutoAusZiele(
            rules: List<HueSchedule>,
            minutenBisWecker: Int,
            fruehAus: FruehAus? = null
        ): List<AutoOffTarget> = autoOffTargetsOf(rules, fruehAus, minutenBisWecker)
    }
    
    /**
     * Die Lichtregeln am Typ (#249, [TypLichtQuelle]) - die EINE Quelle fuer Weckzeit-Pfad,
     * Vorab-Sonnenaufgang, dessen Planung und Auto-Aus. Bei jedem Aufruf frisch gelesen, ohne
     * eigenen Cache: eine geaenderte Regel wirkt beim naechsten Lauf.
     *
     * STRIKT: eine unlesbare Schicht-Konfiguration ist ein Fehlschlag, nie eine leere Liste, und es
     * gibt keinen Rueckfall auf den Altbestand im Hue-Store (Festlegung #249). Geschrieben wird seit
     * #250 ebenfalls am Typ ([createRule], [updateRule], [deleteRule], [reconcileTargets]); den
     * Altbestand schreibt nur noch [renameShiftPattern].
     */
    override suspend fun getAllRules(): Result<List<HueSchedule>> {
        return try {
            val config = typLicht.konfiguration().getOrElse { error ->
                if (error is CancellationException) throw error
                Logger.w(LogTags.HUE_USECASE, "Lichtregeln am Typ nicht lesbar (Schicht-Konfiguration)", error)
                return Result.failure(Exception("Die Hue-Regeln konnten nicht geladen werden.", error))
            }
            val quelle = TypLichtQuelle(config)
            // WARN+ landet im Release-Log: beides ist Licht, das am Wecktag nicht angeht.
            if (quelle.unlesbareRegeln > 0) {
                Logger.w(LogTags.HUE_USECASE, "${quelle.unlesbareRegeln} Lichtregel(n) am Typ von dieser Version nicht deutbar - laufen nicht")
            }
            if (quelle.verdeckteRegeln > 0) {
                Logger.w(LogTags.HUE_USECASE, "${quelle.verdeckteRegeln} Lichtregel(n) an einem gleichnamigen spaeteren Typ - laufen nicht")
            }
            Logger.d(LogTags.HUE_USECASE, "${quelle.regeln.size} Lichtregel(n) am Typ")
            Result.success(quelle.regeln)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to get all rules", e)
            Result.failure(Exception("Die Hue-Regeln konnten nicht geladen werden.", e))
        }
    }
    
    /**
     * Legt die Regel am Typ `rule.shiftPattern` an (#250). Doppelte id, Hoechstzahl je Typ
     * ([MAX_RULES_PER_SHIFT] zaehlt die Regeln DES TYPS), unbekannter Typ und „Alle Schichten“
     * werden in der Transaktion geprueft ([TypLichtSchreiben.neueRegel]).
     *
     * Ein Wecker-Abgleich ist nicht noetig (Licht aendert keinen Wecker); den Vorab-Sonnenaufgang
     * plant der Aufrufer nach jedem Erfolg neu (`HueViewModel.regelAktion`), wie vor #250.
     */
    override suspend fun createRule(rule: HueSchedule): Result<HueSchedule> {
        Logger.i(LogTags.HUE_USECASE, "Creating new schedule rule: ${rule.name}")

        return try {
            requireValidRule(rule).onFailure { return Result.failure(it) }

            val ruleToSave = if (rule.id.isBlank()) rule.copy(id = generateRuleId()) else rule
            amTyp("Anlegen ${ruleToSave.id}") { TypLichtSchreiben.neueRegel(it, ruleToSave, MAX_RULES_PER_SHIFT) }
                .map {
                    Logger.i(LogTags.HUE_USECASE, "Successfully created rule: ${ruleToSave.id}")
                    ruleToSave
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to create rule", e)
            Result.failure(Exception("Die Regel konnte nicht angelegt werden.", e))
        }
    }

    /**
     * Fuehrt eine Aenderung am Licht der Typen in EINER Transaktion aus (#250). Eine Ablehnung
     * ([TypLichtSchreiben.Ausgang.Abgelehnt]) schreibt nichts und kommt als
     * [IllegalArgumentException] mit dem Grund zurueck; ein Speicherfehler als Fehlschlag.
     *
     * @return die geschriebene bzw. entfernte Regel (`null` = Loeschen einer unbekannten id).
     */
    private suspend fun amTyp(
        was: String,
        aenderung: (ShiftConfig) -> TypLichtSchreiben.Ausgang
    ): Result<HueSchedule?> {
        val speicher = schichtKonfiguration
            ?: return Result.failure(IllegalStateException("Keine Schicht-Konfiguration fuer die Lichtregeln verbunden"))
        var ausgang: TypLichtSchreiben.Ausgang? = null
        val write = speicher.updateShiftConfig { config ->
            when (val a = aenderung(config).also { ausgang = it }) {
                is TypLichtSchreiben.Ausgang.Geschrieben -> a.config
                is TypLichtSchreiben.Ausgang.Abgelehnt -> config
            }
        }
        write.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
            // WARN+ landet im Release-Log: eine nicht gespeicherte Regel ist Licht, das fehlt.
            Logger.w(LogTags.HUE_USECASE, "Lichtregel am Typ nicht geschrieben ($was) - Konfiguration unveraendert", error)
            return Result.failure(error)
        }
        return when (val a = ausgang) {
            is TypLichtSchreiben.Ausgang.Geschrieben -> Result.success(a.regel)
            is TypLichtSchreiben.Ausgang.Abgelehnt -> {
                Logger.w(LogTags.HUE_USECASE, "Lichtregel abgelehnt ($was): ${a.grund}")
                Result.failure(IllegalArgumentException(a.grund))
            }
            null -> Result.failure(IllegalStateException("Lichtregel: Transaktion ohne Ergebnis ($was)"))
        }
    }

    override suspend fun findApplicableRules(
        shift: ShiftMatch,
        currentTime: LocalTime,
        weckzeit: Long?
    ): Result<List<HueSchedule>> {
        Logger.d(LogTags.HUE_USECASE, "Finding applicable rules for shift: ${shift.shiftDefinition.name} at ${currentTime}")

        return try {
            val allRules = getAllRules().getOrElse { return Result.failure(it) }

            // `rule.shiftPattern` ist IMMER ein Definitionsname - exakter Vergleich, nie ueber
            // Keywords. Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
            val shiftName = shift.shiftDefinition.name

            val matchingRules = allRules.filter { rule ->
                // Vom Nutzer deaktivierte Regeln bleiben aussen vor.
                rule.enabled && rule.passtAufSchicht(shiftName)
            }

            Logger.i(LogTags.HUE_USECASE, "Found ${matchingRules.size} rules matching shift '$shiftName'")

            Result.success(nachTageslicht(matchingRules, weckzeit))

        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to find applicable rules", e)
            Result.failure(e)
        }
    }

    /**
     * TAGESLICHT (#140): erst NACH der Auswahl nach Schicht bzw. Wecker, und der Ort wird nur
     * gelesen, wenn eine Regel ueberhaupt eine Schwelle traegt. Ohne Weckzeit kein Filter - im
     * Zweifel Licht. Weil der Weckzeit-Pfad dieselbe Liste an Finalisieren und autoOffTargetsOf()
     * weitergibt, entfaellt eine Regel dort ganz oder gar nicht.
     */
    private suspend fun nachTageslicht(rules: List<HueSchedule>, weckzeit: Long?): List<HueSchedule> {
        if (weckzeit == null || rules.none { it.hellAb != HellAb.IMMER }) return rules
        val stand = tageslichtStand()
        return rules.filter { it.laeuftBeiTageslichtMitLog(weckzeit, stand) }
    }

    override suspend fun executeRulesForAlarm(
        shift: ShiftMatch,
        alarmTime: LocalTime,
        weckzeit: Long?
    ): Result<RuleExecutionResult> {
        Logger.i(LogTags.HUE_USECASE, "Executing rules for alarm at ${alarmTime}")

        return try {
            val applicableRulesResult = findApplicableRules(shift, alarmTime, weckzeit)

            if (applicableRulesResult.isFailure) {
                return Result.failure(applicableRulesResult.exceptionOrNull() ?: Exception("Failed to find rules"))
            }

            fuehreRegelnAus(applicableRulesResult.getOrNull() ?: emptyList(), shift.shiftDefinition.name, weckzeit)
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to execute rules for alarm", e)
            Result.failure(e)
        }
    }

    /**
     * Umbau Etappe 6 (#294, SPEC E12): die Lichtregeln EINES EIGENEN WECKERS zu seinem Vorkommen.
     * Den Wecker hat der Aufrufer (`AlarmReceiver.hueZiel`) ueber seine KENNUNG bestimmt, nie ueber
     * den Namen. Deshalb wird hier weder [getAllRules] gelesen noch nach Schichtnamen gefiltert
     * ([passtAufSchicht]): die Regeln eines gleichnamigen Typs koennen nicht greifen. Auswahl sonst wie
     * [findApplicableRules] (`enabled`, Tageslicht an [weckzeit]); Ausfuehrung, Sonnenaufgang und
     * Auto-Aus als Bridge-Zeitplan wortgleich wie [executeRulesForAlarm] ([fuehreRegelnAus]).
     *
     * Eine „vor dem Wecker“-Rampe wird hier nur finalisiert: der Vorab-Sonnenaufgang plant nach dem
     * Schichtnamen und kennt eigene Wecker nicht (eigenes Issue). Das Licht geht dann zur Weckzeit
     * auf den Endzustand.
     */
    override suspend fun executeRulesForEigenenWecker(
        wecker: EigenerWecker,
        weckzeit: Long?
    ): Result<RuleExecutionResult> {
        Logger.i(LogTags.HUE_USECASE, "Executing rules for eigener Wecker ${wecker.id}")
        return try {
            // WARN+ landet im Release-Log: das ist Licht, das am Wecktag nicht angeht.
            if (wecker.licht.unlesbareRegeln > 0) {
                Logger.w(LogTags.HUE_USECASE, "${wecker.licht.unlesbareRegeln} Lichtregel(n) am eigenen Wecker ${wecker.id} von dieser Version nicht deutbar - laufen nicht")
            }
            val regeln = eigeneLichtRegeln(wecker).filter { it.enabled }
            fuehreRegelnAus(nachTageslicht(regeln, weckzeit), wecker.name, weckzeit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to execute rules for eigener Wecker ${wecker.id}", e)
            Result.failure(e)
        }
    }

    /**
     * Schaltet BEREITS AUSGEWAEHLTE Regeln zur Weckzeit und legt ihr Auto-Aus auf der Bridge an -
     * der gemeinsame Rumpf von [executeRulesForAlarm] und [executeRulesForEigenenWecker]; die
     * Auswahl gehoert dem Aufrufer. [autoAusAnlass] reicht nur an `scheduleBridgeAutoOff` durch.
     */
    private suspend fun fuehreRegelnAus(
        applicableRules: List<HueSchedule>,
        autoAusAnlass: String,
        weckzeit: Long?
    ): Result<RuleExecutionResult> {
        return try {
            val errors = mutableListOf<String>()
            var totalActions = 0
            var successfulActions = 0
            
            for (rule in applicableRules) {
                try {
                    // SUNRISE: a sunrise rule overrides the plain on/off/brightness actions.
                    val sunrise = rule.sunrise
                    if (sunrise?.enabled == true) {
                        val sunriseResult = if (sunrise.startBeforeAlarm) {
                            // The ramp was started earlier by the pre-alarm worker. Snap to the
                            // end state now so the alarm ALWAYS lights up, even if that worker
                            // never ran (device off/offline). Idempotent if the ramp completed.
                            Logger.d(LogTags.HUE_USECASE, "Rule ${rule.name}: finalizing pre-alarm sunrise at alarm time")
                            sunriseExecutor.finalizeSunriseForRule(rule, sunrise)
                        } else {
                            // Sunrise starts at the alarm: run the full ramp now.
                            sunriseExecutor.runSunriseForRule(rule, sunrise)
                        }
                        totalActions += sunriseResult.attempted
                        successfulActions += sunriseResult.succeeded
                        errors.addAll(sunriseResult.errors)
                        continue
                    }

                    val actionsResult = convertRuleToLightActions(rule)
                    
                    if (actionsResult.isFailure) {
                        val error = "Failed to convert rule ${rule.name} to actions: ${actionsResult.exceptionOrNull()?.message}"
                        Logger.w(LogTags.HUE_USECASE, error)
                        errors.add(error)
                        continue
                    }
                    
                    val actions = actionsResult.getOrNull() ?: emptyList()
                    totalActions += actions.size
                    
                    val batchResult = lightUseCase.executeBatchLightActions(actions)
                    
                    if (batchResult.isSuccess) {
                        batchResult.getOrNull()?.let { result ->
                            successfulActions += result.successfulActions
                            
                            result.failedActions.forEach { failedAction ->
                                failedAction.error?.let { error ->
                                    errors.add("Action failed for ${failedAction.targetId}: $error")
                                }
                            }
                            
                            Logger.i(LogTags.HUE_USECASE, "Rule ${rule.name} executed: ${result.successfulActions}/${result.totalActions} actions successful")
                        } ?: run {
                            val error = "Batch execution succeeded but no result returned for rule ${rule.name}"
                            Logger.w(LogTags.HUE_USECASE, error)
                            errors.add(error)
                        }
                        
                    } else {
                        val error = "Failed to execute actions for rule ${rule.name}: ${batchResult.exceptionOrNull()?.message}"
                        Logger.w(LogTags.HUE_USECASE, error)
                        errors.add(error)
                    }
                    
                } catch (e: Exception) {
                    val error = "Exception executing rule ${rule.name}: ${e.message}"
                    Logger.e(LogTags.HUE_USECASE, error, e)
                    errors.add(error)
                }
            }

            // AUTO-AUS: jetzt, im selben Atemzug, auf der BRIDGE hinterlegen - die Lampen sind
            // gerade angegangen, die Bridge ist also erreichbar. autoOffTargetsOf() ist der
            // einzige Rechenweg. Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
            //
            // Best-effort: ein Fehler darf den Weckvorgang NIEMALS kippen. Er landet in
            // `errors` (und im Log), aber die Regelausfuehrung selbst gilt als erfolgt - das
            // Licht ist ja an.
            try {
                val autoOffTargets = autoOffTargetsOf(applicableRules, fruehAusFuer(applicableRules, weckzeit))
                lightUseCase.scheduleBridgeAutoOff(autoOffTargets, autoAusAnlass)
                    .onFailure { errors.add("Bridge-Zeitplan fuer Auto-Aus fehlgeschlagen: ${it.message}") }
            } catch (e: Exception) {
                Logger.e(LogTags.HUE_USECASE, "Failed to schedule bridge-side auto-off", e)
                errors.add("Bridge-Zeitplan fuer Auto-Aus fehlgeschlagen: ${e.message}")
            }

            val result = RuleExecutionResult(
                rulesExecuted = applicableRules.size,
                actionsExecuted = totalActions,
                successfulActions = successfulActions,
                errors = errors
            )
            
            Logger.i(LogTags.HUE_USECASE, "Rule execution complete: ${result.rulesExecuted} rules, ${result.successfulActions}/${result.actionsExecuted} actions successful")
            
            Result.success(result)
            
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to execute rules for alarm", e)
            Result.failure(e)
        }
    }

    /**
     * Der eine, nie werfende Weg zum [TageslichtStand] fuer alle Hue-Pfade (#140). Die Quelle
     * sagt "nie werfend" zu; diese Huelle haelt das auch dann, wenn eine Implementierung es
     * bricht - im Weckpfad darf hier nichts hochkommen. Fehler = kein Ort = jede Regel laeuft.
     * Der Ort selbst steht nur im Debug-Log, nie im Release-Log.
     */
    override suspend fun tageslichtStand(): TageslichtStand {
        val stand = try {
            tageslicht.stand()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.HUE_USECASE, "Tageslicht-Ort nicht lesbar - Regeln laufen ohne Einschraenkung", e)
            return TageslichtStand.ohneOrt()
        }
        Logger.d(
            LogTags.HUE_USECASE,
            "Tageslicht-Ort: ${stand.ort?.let { "${it.quelle} ${it.bezeichnung ?: ""} (${it.breite}, ${it.laenge})" } ?: "keiner"}, Zone ${stand.zone}"
        )
        return stand
    }

    /**
     * Zeitbasis fuer „Auto-Aus spaetestens bei Tageslicht“ (#143), `null` = keine Kuerzung. Den Ort
     * nur lesen, wenn eine Regel die Wahl ueberhaupt traegt; ohne Weckzeit kein Wecktag.
     */
    internal suspend fun fruehAusFuer(rules: List<HueSchedule>, weckzeit: Long?): FruehAus? {
        if (weckzeit == null || rules.none { it.ausBeiHell != HellAb.IMMER }) return null
        return FruehAus(jetzt(), weckzeit, tageslichtStand())
    }

    override suspend fun executeSunrisePreAlarm(
        shiftName: String,
        minutenBisWecker: Int?,
        weckzeit: Long?
    ): Result<RuleExecutionResult> =
        sunriseExecutor.executeSunrisePreAlarm(shiftName, minutenBisWecker, weckzeit)

    override fun getPreAlarmSunriseLeadMinutes(
        rules: List<HueSchedule>,
        shiftName: String,
        weckzeit: Long?,
        stand: TageslichtStand?
    ): Int? = sunriseExecutor.getPreAlarmSunriseLeadMinutes(rules, shiftName, weckzeit, stand)

    /**
     * Converts a HueSchedule rule to executable LightAction list
     */
    private fun convertRuleToLightActions(rule: HueSchedule): Result<List<LightAction>> {
        return try {
            val actions = mutableListOf<LightAction>()
            
            rule.lightActions.forEach { ruleAction ->
                // SZENE: Es faehrt AUSSCHLIESSLICH die Szene mit. Kein on, keine Helligkeit,
                // keine Farbe, keine Uebergangszeit - die Szene bestimmt das alles selbst, und
                // ein zweiter Wert im selben PUT waere eine Zusage, die niemand prueft. Das
                // `on = true` der gespeicherten Regel ist bewusst NUR die Zusage fuer
                // autoOffTargetsOf(), es wird hier nicht durchgereicht.
                if (ruleAction.isScene) {
                    actions.add(
                        LightAction(
                            targetId = ruleAction.targetId,
                            isGroup = true,
                            sceneId = ruleAction.sceneId
                        )
                    )
                    return@forEach
                }

                // Resolve color: prefer the explicit hue/sat fields, else fall back to
                // the action's HueColor (so rules built with a color picker still work).
                val resolvedHue = ruleAction.hue ?: ruleAction.color?.hue
                val resolvedSaturation = ruleAction.saturation ?: ruleAction.color?.saturation

                // Color-mode exclusivity: the Hue bridge accepts only ONE color mode per
                // call. When a color temperature is set it wins over hue/saturation.
                val useColorTemperature = ruleAction.colorTemperature != null

                val lightAction = LightAction(
                    targetId = ruleAction.targetId,
                    isGroup = ruleAction.isGroup,
                    on = ruleAction.on,
                    brightness = ruleAction.brightness,
                    hue = if (useColorTemperature) null else resolvedHue,
                    saturation = if (useColorTemperature) null else resolvedSaturation,
                    colorTemperature = ruleAction.colorTemperature,
                    transitionTime = ruleAction.transitionTime
                )
                actions.add(lightAction)
            }
            
            Result.success(actions)
            
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to convert rule to actions", e)
            Result.failure(e)
        }
    }
    
    /**
     * Ersetzt die Regel mit dieser id an ihrem Typ (#250, [TypLichtSchreiben.geaenderteRegel]):
     * nennt `rule.shiftPattern` einen anderen Typ, zieht sie dorthin um; eine unbekannte id wird
     * angelegt (bisher ein Upsert). Neuplanung wie bei [createRule].
     */
    override suspend fun updateRule(rule: HueSchedule): Result<HueSchedule> {
        Logger.i(LogTags.HUE_USECASE, "Updating schedule rule: ${rule.id}")

        return try {
            requireValidRule(rule).onFailure { return Result.failure(it) }

            amTyp("Aendern ${rule.id}") { TypLichtSchreiben.geaenderteRegel(it, rule, MAX_RULES_PER_SHIFT) }
                .map {
                    Logger.i(LogTags.HUE_USECASE, "Successfully updated rule: ${rule.id}")
                    rule
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to update rule", e)
            Result.failure(e)
        }
    }

    /**
     * Entfernt GENAU EINE Regel mit dieser id an genau einem Typ (#250,
     * [TypLichtSchreiben.ohneRegel]) - auch bei den Kopien einer frueher allgemeinen Regel trifft
     * es nur die eine. Eine unbekannte id ist wie bisher kein Fehler.
     */
    override suspend fun deleteRule(ruleId: String): Result<Unit> {
        Logger.i(LogTags.HUE_USECASE, "Deleting schedule rule: $ruleId")

        return try {
            amTyp("Loeschen $ruleId") { TypLichtSchreiben.ohneRegel(it, ruleId) }.map { entfernt ->
                if (entfernt != null) {
                    Logger.i(LogTags.HUE_USECASE, "Successfully deleted rule: $ruleId")
                } else {
                    Logger.w(LogTags.HUE_USECASE, "Schedule rule not found for deletion: $ruleId")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to delete rule", e)
            Result.failure(e)
        }
    }

    override suspend fun getRule(ruleId: String): Result<HueSchedule> {
        return try {
            val allRules = getAllRules().getOrElse { return Result.failure(it) }
            val rule = allRules.find { it.id == ruleId }
            
            if (rule != null) {
                Result.success(rule)
            } else {
                Logger.w(LogTags.HUE_USECASE, "Rule not found: $ruleId")
                Result.failure(Exception("Diese Regel gibt es nicht mehr."))
            }
            
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to get rule", e)
            Result.failure(e)
        }
    }
    
    /**
     * Lehnt eine Regel ab, die die Validierung nicht besteht. [validateRule] hat zwei Ebenen:
     * `isFailure` = die Prüfung selbst ist gescheitert, `isValid` = die Regel ist gültig.
     * Hergang: Skill cfalarm-hue, reference/hue-api-und-regeln.md
     *
     * Die konkreten Fehler wandern in die Meldung - die Ursache steht in
     * [RuleValidationResult.errors].
     */
    private suspend fun requireValidRule(rule: HueSchedule): Result<Unit> {
        val validation = validateRule(rule).getOrElse { error ->
            Logger.w(LogTags.HUE_USECASE, "Rule validation could not run for ${rule.name}", error)
            return Result.failure(error)
        }

        if (!validation.isValid) {
            val reason = validation.errors.joinToString("; ")
            Logger.w(LogTags.HUE_USECASE, "Rule rejected: ${rule.name} - $reason")
            return Result.failure(IllegalArgumentException(reason))
        }

        return Result.success(Unit)
    }

    override suspend fun validateRule(rule: HueSchedule): Result<RuleValidationResult> {
        val result = pruefeRegel(rule)
        Logger.d(LogTags.HUE_USECASE, "Rule validation result: ${if (result.isValid) "VALID" else "INVALID"} (${result.errors.size} errors, ${result.warnings.size} warnings)")
        return Result.success(result)
    }
    
    /**
     * Fuehrt [rule] sofort aus, damit der Nutzer im Formular sieht, was sie tut.
     *
     * DIE VORSCHAU RAEUMT IMMER HINTER SICH AUF - unabhaengig davon, ob die Regel ein Auto-Aus
     * konfiguriert hat. Hergang: Skill cfalarm-hue, reference/vorschau-und-lampentest.md
     *
     * Die verkuerzten Zeiten gelten NUR hier; die echte Regel nutzt die konfigurierten Werte
     * (bzw. bridge-seitige Zeitplaene, siehe executeRulesForAlarm).
     */
    override suspend fun executeRuleNow(rule: HueSchedule): Result<RuleExecutionResult> {
        Logger.i(LogTags.HUE_USECASE, "▶️ Executing rule now (preview): ${rule.name}")

        return try {
            val sunrise = rule.sunrise
            if (sunrise?.enabled == true) {
                // Demo the ramp over a short, observable duration instead of the full time.
                val testSunrise = sunrise.copy(durationMinutes = SUNRISE_TEST_DURATION_MINUTES)
                val result = sunriseExecutor.runSunriseForRule(rule, testSunrise)

                // Das Aus kommt NACH der (verkuerzten) Rampe, nicht mittendrin.
                // Hergang: Skill cfalarm-hue, reference/vorschau-und-lampentest.md
                //
                // Nur ein blankes on=true (kein Helligkeit/Farbe): alles andere wuerde gegen
                // die laufende Transition der Bridge arbeiten.
                val onlyOnActions = rule.lightActions
                    .map { it.targetId to it.isGroup }
                    .filter { it.first.isNotBlank() }
                    .distinct()
                    .map { (targetId, isGroup) -> LightAction(targetId = targetId, isGroup = isGroup, on = true) }
                if (onlyOnActions.isNotEmpty()) {
                    lightUseCase.executeActionsWithAutoRevert(
                        actions = onlyOnActions,
                        revertAfter = SUNRISE_TEST_DURATION_MINUTES.minutes + AUTO_OFF_TEST_DURATION_SECONDS.seconds
                    )
                }

                Result.success(
                    RuleExecutionResult(
                        rulesExecuted = 1,
                        actionsExecuted = result.attempted,
                        successfulActions = result.succeeded,
                        errors = result.errors,
                        // Sagt, was der Nutzer gleich sieht - und dass es nicht die echten
                        // Zeiten sind (sonst wirkt die 1-Minuten-Rampe wie ein Fehler).
                        autoOffTestNote = "Test: Sonnenaufgang verkürzt auf $SUNRISE_TEST_DURATION_MINUTES Min, " +
                            "danach gehen die Lichter wieder aus " +
                            "(die echte Regel nutzt die konfigurierte Dauer von ${sunrise.durationMinutes} Min)"
                    )
                )
            } else {
                val actions = convertRuleToLightActions(rule).getOrElse { return Result.failure(it) }
                if (actions.isEmpty()) {
                    return Result.success(RuleExecutionResult(0, 0, 0, emptyList()))
                }

                // Licht an, und nach einer kurzen, beobachtbaren Weile wieder aus. Schaltet die
                // Regel nur AUS, hat executeActionsWithAutoRevert nichts nachzuraeumen - es
                // filtert selbst auf on == true.
                val hasAutoOff = rule.lightActions.any { it.on == true && (it.duration ?: 0) > 0 }
                // ... und dann darf auch die Meldung kein Aus versprechen: eine reine
                // Ausschalt-Regel laesst nichts an, was zurueckzunehmen waere.
                //
                // Eine Szenen-Aktion traegt `on == null` (gesendet wird nur `{"scene": ...}`),
                // schaltet aber sehr wohl Licht an - sie zaehlt hier also mit, sonst behauptet
                // die Meldung "nichts geht an", waehrend der Raum hell wird.
                val turnsAnythingOn = actions.any { it.on == true || it.sceneId != null }

                lightUseCase.executeActionsWithAutoRevert(
                    actions = actions,
                    revertAfter = AUTO_OFF_TEST_DURATION_SECONDS.seconds
                ).fold(
                    onSuccess = { batch ->
                        Result.success(
                            RuleExecutionResult(
                                rulesExecuted = 1,
                                actionsExecuted = batch.totalActions,
                                successfulActions = batch.successfulActions,
                                errors = batch.failedActions.mapNotNull { it.error },
                                // Der Unterschied ist wichtig: Bei einer Regel MIT Auto-Aus ist
                                // das Ausgehen echtes Verhalten, nur schneller. Bei einer Regel
                                // OHNE ist es reines Aufraeumen der Vorschau - dort wuerde das
                                // Licht sonst anbleiben, und das muss dabeistehen, sonst haelt
                                // der Nutzer das Aus faelschlich fuer die Regel.
                                autoOffTestNote = when {
                                    !turnsAnythingOn -> null
                                    hasAutoOff ->
                                        "Test: Auto-Aus verkürzt auf ~${AUTO_OFF_TEST_DURATION_SECONDS} s " +
                                            "(die echte Regel nutzt die konfigurierte Zeit)"
                                    actions.any { it.sceneId != null } ->
                                        "Test: Der Raum geht nach ~${AUTO_OFF_TEST_DURATION_SECONDS} s wieder aus " +
                                            "(nur im Test – die echte Regel lässt die Szene an)"
                                    else ->
                                        "Test: Lichter gehen nach ~${AUTO_OFF_TEST_DURATION_SECONDS} s wieder aus " +
                                            "(nur im Test – die echte Regel lässt sie an)"
                                }
                            )
                        )
                    },
                    onFailure = { Result.failure(it) }
                )
            }
        } catch (e: Exception) {
            Logger.e(LogTags.HUE_USECASE, "Failed to execute rule now", e)
            Result.failure(e)
        }
    }

    /**
     * Ziel-Abgleich nach einem Bridge-Wechsel (Konfigurations-Import, neue Bridge, Neuinstallation
     * mit Android-Backup). Rechenweg und Haltung stecken vollstaendig in [HueTargetReconciler];
     * hier liegen nur Transaktion und Protokoll.
     *
     * Seit #250 AM TYP ([TypLichtSchreiben.abgleichen]); der Altbestand im Hue-Store wird nicht mehr
     * abgeglichen (eingefroren, SPEC 4). Der Abgleich laeuft INNERHALB der Schreib-Transaktion auf
     * dem frisch gelesenen Bestand ([IShiftConfigRepository.updateShiftConfig]) - eine
     * gleichzeitige Aenderung (Lichtregel gespeichert) geht dadurch nicht verloren; stimmt alles
     * schon, wird nicht geschrieben.
     */
    override suspend fun reconcileTargets(targets: LightTargets): Result<TargetReconcileResult> {
        val speicher = schichtKonfiguration
            ?: return Result.failure(IllegalStateException("Keine Schicht-Konfiguration fuer die Lichtregeln verbunden"))
        var outcome: TypLichtSchreiben.Abgleich? = null

        val write = speicher.updateShiftConfig { config ->
            TypLichtSchreiben.abgleichen(config, targets).also { outcome = it }.config
        }

        write.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
            Logger.w(LogTags.HUE_USECASE, "Ziel-Abgleich nicht moeglich - Regeln bleiben unveraendert", error)
            return Result.failure(error)
        }

        val result = outcome ?: return Result.success(TargetReconcileResult(0, emptyList()))

        if (result.remapped > 0 || result.unresolved.isNotEmpty()) {
            // WARN, nicht DEBUG: Ein Ziel, das ins Leere zeigt, ist Licht, das am Wecktag nicht
            // angeht - und Release-Logs enthalten nur WARN+.
            Logger.w(
                LogTags.HUE_USECASE,
                "🔗 Ziel-Abgleich: ${result.remapped} Ziel(e) ueber den Namen neu zugeordnet, " +
                    "${result.namesRefreshed} Name(n) aktualisiert, " +
                    "${result.unresolved.size} nicht zuordenbar" +
                    if (result.unresolved.isEmpty()) "" else
                        " (${result.unresolved.joinToString { "${it.ruleName}/${it.label}: ${it.reason}" }})"
            )
        } else {
            Logger.d(LogTags.HUE_USECASE, "🔗 Ziel-Abgleich: alle Regel-Ziele auf dieser Bridge bekannt")
        }

        return Result.success(TargetReconcileResult(result.remapped, result.unresolved))
    }

    /**
     * Zieht die Regeln einer UMBENANNTEN Schichtdefinition auf den neuen Namen nach.
     * Liefert die Anzahl der geänderten Regeln, oder einen Fehlschlag.
     *
     * WARUM ES DAS GEBEN MUSS (Prüfrunde 8, Befund 2): [HueSchedule.shiftPattern] bindet über den
     * NAMEN der Definition (siehe den Kommentar in [findApplicableRules]), nicht über deren
     * stabile `id` — der Schichtname ist aber frei änderbar, `ShiftEditDialog` behält dabei die
     * `id`. Eine reine Beschriftungsänderung ("AD1" → "Abrufdienst") legte damit die Hue-Regel
     * dieser Schicht lautlos still: [findApplicableRules] vergleicht gegen
     * `shift.shiftDefinition.name` und findet nichts mehr, das Licht geht zur Weckzeit nicht an —
     * während die Regelliste das Muster unverändert als aktiv anzeigt. Der
     * Sonnenaufgangs-Zweig ([HueSunriseExecutor]) hängt am selben Vergleich und bricht mit.
     *
     * DAS UNIVERSALMUSTER BLEIBT UNBERÜHRT: [UNIVERSAL_SHIFT_PATTERN] meint „alle Schichten",
     * keinen Namen. Mitziehen würde eine Regel, die für jede Schicht gilt, auf genau eine
     * einschränken — der Nutzer verlöre das Licht bei allen übrigen. Deshalb der Ausschluss in
     * [betrifftSchicht]. (Denselben Weg zu Ende gedacht: eine Schicht, die neu „ALL" heißen soll,
     * wird gar nicht erst zum Nachziehen angemeldet — siehe `planeSchichtUmbenennungen` im ShiftViewModel.)
     *
     * `ignoreCase` genau wie beim Suchen — der Vergleich dort ist groß-/kleinschreibungsblind.
     *
     * IDEMPOTENT: Liefert die Transformation eine unveränderte Liste, schreibt
     * `updateScheduleRules` nichts (siehe [IHueConfigRepository.updateScheduleRules]).
     *
     * BEWUSST NICHT IN [IHueRuleUseCase]: Der Aufrufer ist der Schicht-Editor, nicht der
     * Hue-Bereich. Wandert der Nachzug später an eine zweite Stelle, gehört die Signatur ins
     * Interface — solange es genau einen Aufrufer gibt, wäre das nur zusätzliche Fläche.
     */
    suspend fun renameShiftPattern(oldName: String, newName: String): Result<Int> {
        if (oldName.isBlank() || newName.isBlank()) {
            return Result.failure(
                IllegalArgumentException(
                    "Leerer Schichtname - Hue-Regelmuster wird NICHT nachgezogen ('$oldName' -> '$newName')"
                )
            )
        }
        // Rein groß-/kleinschreibungsbedingte Änderungen brechen das Matching nicht.
        if (oldName.equals(newName, ignoreCase = true)) return Result.success(0)

        var migrated = 0
        val write = configRepository.updateScheduleRules { current ->
            // Zurücksetzen, falls die Transaktion den Block je erneut ausführt - sonst zählte
            // ein Wiederholungslauf doppelt.
            migrated = 0
            current.map { rule ->
                if (rule.betrifftSchicht(oldName)) {
                    migrated++
                    rule.copy(shiftPattern = newName)
                } else {
                    rule
                }
            }
        }

        write.exceptionOrNull()?.let { error ->
            // WARN+ landet auch im Release-Log: eine nicht nachgezogene Regel ist Licht, das am
            // Wecktag nicht mehr angeht.
            Logger.e(
                LogTags.HUE_USECASE,
                "❌ Hue-Regelmuster konnte nicht von '$oldName' auf '$newName' nachgezogen werden - " +
                    "Regeln bleiben unveraendert",
                error
            )
            return Result.failure(error)
        }

        if (migrated == 0) return Result.success(0)

        // NACHPRÜFEN statt annehmen: `updateScheduleRules` schreibt in EINER Transaktion, aber der
        // Erfolg sagt nur "geschrieben". Bleibt danach noch ein Altname stehen, hat der Nachzug
        // nicht gegriffen, und die Umbenennung darf sich nicht als vollständig ausgeben.
        // Geprueft wird der ALTBESTAND, den dieser Nachzug schreibt - nicht [getAllRules]: das liest
        // seit #249 die Regeln am Typ, deren Muster immer der aktuelle Typname ist. Die Regeln am
        // Typ brauchen keinen Nachzug (#250: der Name kommt vom Typ); dieser haelt den Altbestand
        // stimmig, damit ein Revert die Namen passend findet.
        val nachher = configRepository.getScheduleRules().getOrElse { error ->
            Logger.e(
                LogTags.HUE_USECASE,
                "❌ Hue-Regeln nach dem Nachziehen nicht lesbar - Ergebnis unbestaetigt ('$oldName' -> '$newName')",
                error
            )
            return Result.failure(error)
        }
        val nochAlt = nachher.count { it.betrifftSchicht(oldName) }
        if (nochAlt > 0) {
            val fehler = IllegalStateException(
                "Hue-Regelmuster NICHT vollstaendig nachgezogen ('$oldName' -> '$newName'): " +
                    "$nochAlt Regel(n) tragen weiter den Altnamen"
            )
            Logger.e(LogTags.HUE_USECASE, fehler.message ?: "", fehler)
            return Result.failure(fehler)
        }

        Logger.business(
            LogTags.HUE_USECASE,
            "🔁 $migrated Hue-Regel(n) von '$oldName' auf '$newName' nachgezogen"
        )
        return Result.success(migrated)
    }

    /**
     * Trägt diese Regel den Schichtnamen [shiftName]? Das Universalmuster zählt bewusst NIE mit -
     * es meint keinen Namen (siehe [renameShiftPattern]).
     */
    private fun HueSchedule.betrifftSchicht(shiftName: String): Boolean =
        !shiftPattern.equals(UNIVERSAL_SHIFT_PATTERN, ignoreCase = true) &&
            shiftPattern.equals(shiftName, ignoreCase = true)

    private fun generateRuleId(): String {
        return "rule_${UUID.randomUUID().toString().take(8)}_${System.currentTimeMillis()}"
    }
}

/**
 * Gilt die Regel fuer die Schicht [shiftName] (exakter Definitionsname, ohne Gross-/Kleinschreibung)
 * oder fuer alle Schichten? Gemeinsamer Massstab von [HueRuleUseCase.findApplicableRules] und
 * [HueSunriseExecutor]; `betrifftSchicht` schliesst das Universalmuster bewusst aus.
 */
internal fun HueSchedule.passtAufSchicht(shiftName: String): Boolean =
    shiftPattern.equals(shiftName, ignoreCase = true) ||
        shiftPattern.equals(HueRuleUseCase.UNIVERSAL_SHIFT_PATTERN, ignoreCase = true)

/**
 * Laeuft die Regel bei Weckzeit [weckzeit] (Epoch-ms)? Nur wenn die WECKZEIT vor dem gewaehlten
 * Hell-Zeitpunkt des WECKTAGS liegt (#140) - genau dort, nicht erst eine Minute spaeter: wer ab
 * Sonnenaufgang geweckt wird, steht im Hellen.
 *
 * Kein Ort, kein Ereignis an diesem Tag (Polarnacht/-tag), [HellAb.IMMER] oder ein Rechenfehler
 * -> true (fail-safe: Licht). Gilt auch fuer den Sonnenaufgangs-Modus: die Rampe laeuft ganz oder
 * gar nicht, weil Vorlauf, Vorab-Rampe und Finalisieren zur Weckzeit dieselbe Weckzeit pruefen.
 *
 * ALLE Hue-Pfade, die eine Regel ueber [passtAufSchicht] auswaehlen und dann SCHALTEN, muessen
 * diese Bedingung ebenfalls anwenden (Weckzeit-Pfad, Vorab-Rampe, Planung des Vorlaufs). Nur die
 * Statuszeile (`SchichtFolgen`) zaehlt ohne sie - sie kennt keinen Wecktag.
 */
internal fun HueSchedule.laeuftBeiTageslicht(weckzeit: Long, stand: TageslichtStand): Boolean =
    hellZeitpunktFuer(weckzeit, stand)?.let { weckzeit < it } ?: true

/** Hell-Zeitpunkt des Wecktags fuer diese Regel, `null` = keine Einschraenkung. Wirft nie. */
private fun HueSchedule.hellZeitpunktFuer(weckzeit: Long, stand: TageslichtStand): Long? {
    if (hellAb == HellAb.IMMER) return null
    return try {
        val wecktag = Instant.ofEpochMilli(weckzeit).atZone(stand.zone).toLocalDate()
        stand.hellZeitpunkt(wecktag, hellAb)
    } catch (e: Exception) {
        Logger.w(LogTags.HUE_USECASE, "Hell-Zeitpunkt fuer Regel $id nicht berechenbar - Regel laeuft", e)
        null
    }
}

/**
 * [laeuftBeiTageslicht] plus eine WARN-Zeile, wenn die Regel entfaellt - fuer die Pfade, die
 * tatsaechlich schalten wuerden. Bewusst WARN, nicht INFO: das Release-Datei-Log nimmt erst WARN+
 * (siehe `Logger.i`), und „Licht ging nicht an, weil es schon hell war" ist genau der Fall, den
 * ein Tester meldet. Die Zeile traegt nur Regel, Schwelle und Uhrzeit, nie den Ort (der steht
 * allein im Debug-Log, siehe [HueRuleUseCase.tageslichtStand]); sie faellt je Regel und Wecker
 * hoechstens einmal je schaltendem Pfad an (Vorab-Rampe, Weckzeit).
 */
internal fun HueSchedule.laeuftBeiTageslichtMitLog(weckzeit: Long, stand: TageslichtStand): Boolean {
    val hell = hellZeitpunktFuer(weckzeit, stand) ?: return true
    if (weckzeit < hell) return true
    val uhrzeit = Instant.ofEpochMilli(hell).atZone(stand.zone).toLocalTime()
        .format(DateTimeFormatter.ofPattern("HH:mm"))
    Logger.w(LogTags.HUE_USECASE, "Regel $id entfaellt: Weckzeit nach $hellAb ($uhrzeit)")
    return false
}

// --- Auto-Aus spaetestens bei Tageslicht (#143) ----------------------------------------------

/**
 * Zeitbasis fuer die Kuerzung des Auto-Aus: [jetzt] ist der Moment, ab dem der Bridge-Timer zaehlt,
 * [weckzeit] der Wecker, an dessen Morgen der Hell-Zeitpunkt haengt (beim Snooze die urspruengliche
 * Weckzeit, wie bei der Tageslicht-Bedingung).
 */
internal class FruehAus(val jetzt: Long, val weckzeit: Long, val stand: TageslichtStand)

/**
 * PURE, die eine Rechnung fuer Laufzeit UND Editorzeile: Auto-Aus nach [nachDauer] Minuten, aber
 * frueher, wenn es nach [bisHell] Minuten hell wird - nie vor dem Rampenende [rampenEnde] und nie
 * vor einer Minute (kuerzester Bridge-Timer). [bisHell] `null` = keine Kuerzung.
 */
internal fun kuerzeAutoAus(nachDauer: Int, rampenEnde: Int, bisHell: Int?): Int =
    if (bisHell == null) nachDauer else minOf(nachDauer, maxOf(rampenEnde, bisHell, 1))

/**
 * Hell-Zeitpunkt (Epoch-ms) des Wecktags fuer [wahl], aber NUR, wenn er NACH der Weckzeit liegt -
 * sonst `null`, und es gilt die Dauer: ist es zur Weckzeit schon hell, war das Licht trotzdem
 * gewollt (wer das nicht will, nimmt „Nur bei Dunkelheit“). Ebenfalls `null`: [HellAb.IMMER], kein
 * Ort, kein Ereignis an diesem Tag, Rechenfehler. Wirft nie.
 */
internal fun hellNachWeckzeit(wahl: HellAb, weckzeit: Long, stand: TageslichtStand): Long? {
    if (wahl == HellAb.IMMER) return null
    return try {
        val wecktag = Instant.ofEpochMilli(weckzeit).atZone(stand.zone).toLocalDate()
        stand.hellZeitpunkt(wecktag, wahl)?.takeIf { it > weckzeit }
    } catch (e: Exception) {
        Logger.w(LogTags.HUE_USECASE, "Hell-Zeitpunkt fuer das Auto-Aus nicht berechenbar - es gilt die Dauer", e)
        null
    }
}

/**
 * WARN-Zeile, wenn das Auto-Aus tatsaechlich VORGEZOGEN wird (Release-Log nimmt erst WARN+):
 * „Licht ging frueh aus“ ist genau der Fall, den ein Tester meldet. Ohne Ort, nur Regel, Schwelle
 * und Uhrzeit.
 */
private fun HueSchedule.logVorgezogen(hell: Long, stand: TageslichtStand) {
    val uhrzeit = Instant.ofEpochMilli(hell).atZone(stand.zone).toLocalTime()
        .format(DateTimeFormatter.ofPattern("HH:mm"))
    Logger.w(LogTags.HUE_USECASE, "Regel $id: Auto-Aus vorgezogen auf $ausBeiHell ($uhrzeit)")
}

/**
 * Die deutbaren Lichtregeln eines eigenen Weckers (#294) - EINE Herleitung fuer die Ausfuehrung
 * ([HueRuleUseCase.executeRulesForEigenenWecker]) und die Licht-Spur der Tagesbaender.
 *
 * `shiftPattern` hat an einem eigenen Wecker so wenig Bedeutung wie am Typ: der Ort sagt den Wecker.
 * Es wird mit dem Namen des Weckers ueberschrieben, damit Auswahl-Funktionen, die nach Namen fragen
 * (`geltendeLichtRegeln` der Leiste), genau diese Liste wiedererkennen. Zugeordnet wird der Wecker
 * selbst nie ueber diesen Namen, sondern ueber seine Kennung.
 */
internal fun eigeneLichtRegeln(wecker: EigenerWecker): List<HueSchedule> =
    wecker.licht.regeln.map { it.copy(shiftPattern = wecker.name) }

/** Minuten von [von] bis [bis], aufgerundet - ein Timer endet nie VOR dem Hell-Zeitpunkt. */
internal fun aufgerundeteMinuten(von: Long, bis: Long): Int = Math.floorDiv(bis - von + 59_999, 60_000L).toInt()
