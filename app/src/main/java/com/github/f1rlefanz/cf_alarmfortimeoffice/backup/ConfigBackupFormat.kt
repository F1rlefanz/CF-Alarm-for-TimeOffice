package com.github.f1rlefanz.cf_alarmfortimeoffice.backup

import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.AlarmPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.FeedNeueinlesenStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.KalenderVorausschauPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.alarm.SyncHorizonStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.calendar.PendingDeselectionCleanupStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimmerModellMigration
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufVortagErinnerung
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufbereitschaftAbfrage
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.FreieTageStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.DeviceLocalFlagsGuard
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Ein einzelner Einstellungswert, typerhaltend serialisiert.
 *
 * WARUM NICHT EINFACH `Map<String, String>`: DataStore-Preferences sind typisiert. Ein
 * `Int`-Schluessel mit einem String-Wert zurueckgeschrieben wirft beim naechsten Lesen eine
 * ClassCastException - und das ausgerechnet in den Einstellungen, die den Wecker steuern. Der Typ
 * muss also mit.
 *
 * Bewusst eine flache, diskriminierte Datenklasse und keine polymorphe Serialisierung: das
 * Dateiformat bleibt fuer einen Menschen lesbar und ohne Serializer-Registrierung stabil.
 */
@Serializable
data class StoredValue(
    /** "boolean" | "int" | "long" | "float" | "double" | "string" | "stringSet" */
    val type: String,
    val value: String? = null,
    val setValue: List<String>? = null
)

/**
 * Der Inhalt einer exportierten Konfigurationsdatei.
 *
 * @param formatVersion wird beim Import geprueft. Eine Datei aus einer neueren App-Version mit
 *        hoeherer Version wird abgelehnt statt halb eingelesen.
 * @param appVersion nur zur Nachvollziehbarkeit fuer Menschen, keine Logik daran.
 * @param shiftConfig die Schichtdefinitionen - der aufwendigste Teil und der Grund fuer das
 *        ganze Feature. Geht bewusst durch das typisierte Modell und nicht als Rohwert.
 * @param settings Schluessel/Wert aus dem "settings"-Store, gefiltert (siehe [ConfigBackupFilter]).
 *        Beim LESEN einer Datei geprueft ([SettingsBeimLesenGeprueft]).
 * @param hue Schluessel/Wert aus dem "hue_settings"-Store, gefiltert.
 */
@Serializable
data class ConfigBackup(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val appVersion: String = "",
    val createdAt: String = "",
    val shiftConfig: ShiftConfig? = null,
    @Serializable(with = SettingsBeimLesenGeprueft::class)
    val settings: Map<String, StoredValue> = emptyMap(),
    val hue: Map<String, StoredValue> = emptyMap()
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
    }
}

/**
 * Liest die `settings` einer Datei und LEHNT SIE AB, wenn die eigenen Wecker darin unlesbar sind
 * (#286, Festlegung des Betreuers: „Ein ungueltiger Eintrag lehnt den Import ab“).
 *
 * WARUM HIER und nicht als `structuralRejection` je Schluessel wie `dim_rules`: dieser Lauf durfte
 * `ConfigBackupUseCase` nicht anfassen. Die Folge ist strenger als dort - die GANZE Datei wird
 * abgelehnt, bevor irgendetwas geschrieben ist (`import()` dekodiert in `runCatching`, die
 * Oberflaeche zeigt „Import fehlgeschlagen: <Grund>“). Ohne die Pruefung laege eine unlesbare
 * Liste im Store: `EigeneWeckerStore.lesen()` meldete dann zwar laut einen Fehler statt „leer“,
 * aber jeder eigene Wecker stuende still, bis jemand die Liste neu anlegt.
 *
 * NUR BEIM LESEN: der Export baut ein [ConfigBackup] aus dem lokalen Bestand, und ein dort
 * unlesbarer Teil darf den Export der uebrigen Konfiguration nicht verhindern (Test haelt das fest).
 */
internal object SettingsBeimLesenGeprueft : KSerializer<Map<String, StoredValue>> {
    private val karte = MapSerializer(String.serializer(), StoredValue.serializer())

    override val descriptor: SerialDescriptor = karte.descriptor

    override fun serialize(encoder: Encoder, value: Map<String, StoredValue>) =
        karte.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): Map<String, StoredValue> {
        val settings = karte.deserialize(decoder)
        eigeneWeckerMangel(settings[EigeneWeckerStore.KEY.name])?.let { grund ->
            throw SerializationException(
                "Die eigenen Wecker in der Datei sind nicht lesbar ($grund) - nichts übernommen."
            )
        }
        return settings
    }

    /** `null`, wenn kein Eintrag da ist oder er lesbar ist, sonst der Grund. */
    private fun eigeneWeckerMangel(wert: StoredValue?): String? {
        wert ?: return null
        if (wert.type != "string") return "Typ '${wert.type}' statt 'string'"
        val roh = wert.value ?: return "leerer Wert"
        return try {
            EigeneWeckerFormat.lese(roh)
            null
        } catch (e: IllegalArgumentException) {
            e.message ?: "unlesbar"
        }
    }
}

/**
 * Entscheidet, WELCHE Einstellungen in eine Exportdatei gehoeren - und vor allem, welche nicht.
 *
 * Rein und ohne Android, damit die Entscheidung testbar ist. Sie ist der sicherheitskritische Teil
 * des ganzen Features: was hier faelschlich durchgelassen wird, landet beim Import auf einem
 * fremden Geraet.
 *
 * DREI GRUENDE FUER EINEN AUSSCHLUSS, alle sachlich und nicht Geschmackssache:
 *
 * 1. LAUFZEITZUSTAND. Ein Dimm-Overlay, das gerade an ist, eine Korrektur, die an ein konkretes
 *    Zeitfenster gebunden ist, eine laufende Master-Pause - das beschreibt einen Moment, keine
 *    Einstellung. Der gefaehrlichste davon ist `master_pause_enabled`: importiert man eine aktive
 *    Pause, bleibt der Wecker auf dem neuen Geraet STUMM, und niemand kommt darauf, in einer
 *    Importdatei nach der Ursache zu suchen.
 * 2. ZUGANGSDATEN UND GERAETEBEZUG. Der Hue-Bridge-Username ist ein Zugangstoken zur Bridge im
 *    Heimnetz, die Bridge-IP gilt nur in genau diesem Netz, und die Zen-Regel-ID zeigt auf eine
 *    Regel, die dieses Geraet bei Android registriert hat. Nichts davon ist auf einem anderen
 *    Geraet gueltig, und die Zugangsdaten gehoeren nicht in eine Datei, die der Nutzer per
 *    Messenger weitergibt.
 * 3. GERAETELOKALE ONBOARDING-MARKIERUNGEN. Dieselbe Begruendung wie in
 *    [DeviceLocalFlagsGuard]: "Akku-Hinweis schon weggetippt" gilt fuer EIN Geraet. Kaeme das mit,
 *    wuerde auf dem neuen Geraet nie nach der Akku-Ausnahme gefragt - einer der zwei nachgewiesenen
 *    Wecker-Killer.
 *
 * Alles andere wird exportiert. Diese Richtung ist Absicht: eine neue Einstellung ist automatisch
 * dabei, statt beim naechsten Feature stillschweigend zu fehlen. Wer eine neue LAUFZEIT-Groesse
 * einfuehrt, muss sie hier eintragen - darauf weist der Test hin.
 */
object ConfigBackupFilter {

    /**
     * Laufzeitzustand, keine Einstellung; Liste aus Inventur aller `*PreferencesKey` - Hergang Skill
     * cfalarm-persistenz-und-auth, reference/geraetewechsel-und-export.md.
     */
    private val RUNTIME_KEYS = setOf(
        // Die persistierte Alarmliste. Sie leitet sich aus DIESEM Kalender ab; importiert wuerde sie
        // fremde Alarme mit fremden IDs in das Repository und in den Direct-Boot-Spiegel schreiben.
        "active_alarms",
        // Die erkannten Schichtspannen (ShiftSpanStore). Wie active_alarms aus DIESEM Kalender
        // abgeleitet und jederzeit vom naechsten Sync neu erzeugt. Importiert wuerden sie fremde
        // Dienstzeiten mitbringen und "Nicht stoeren" sowie den Dimmer auf einem anderen Geraet zu
        // falschen Zeiten schalten - bis der erste eigene Sync sie ueberschreibt.
        ShiftSpanStore.KEY_SHIFT_SPANS_NAME,
        // ... und der Zeitpunkt, zu dem sie geschrieben wurden (Offline-Anzeige der naechsten
        // Schicht). Ohne die Spannen sagt er nichts, und mit fremden Spannen waere er eine Luege.
        ShiftSpanStore.KEY_SHIFT_SPANS_STAND_NAME,
        // Die vom Nutzer freigegebenen Tage (FreieTageStore). Eine Nutzerentscheidung, ja - aber
        // eine ueber KONKRETE Kalendertage dieses Dienstplans, die binnen Tagen verfaellt.
        // Importiert wuerde sie auf dem neuen Geraet Wecker unterdruecken, die dort zu einem ganz
        // anderen Dienstplan gehoeren - und still, denn ein unterdrueckter Wecker meldet sich
        // nicht. Dieselbe Abwaegung wie beim Skip-Merker.
        FreieTageStore.KEY_FREIE_TAGE_NAME,
        // #142: die Krank-Tage laut Kalender - abgeleiteter Laufzeitzustand DIESES Geraets und
        // DIESES Kalenders. Importiert wuerden sie fremde Wecker still unterdruecken, und der
        // naechste eigene Sync baut sie ohnehin neu auf.
        FreieTageStore.KEY_KRANK_KALENDER_NAME,
        // #142: Begleitzustand dazu - die Enden zeitgebundener Krank-Termine von heute, die noch
        // ausstehenden Krankmeldungen und die gemerkten Weckzeit-Anker. Alles beschreibt Termine
        // und Wecker DIESES Geraets; importiert meldete das neue Geraet eine Krankmeldung, die es
        // nie gesehen hat, oder hielte einen Vortag frei, an dem dort ein anderer Dienst liegt.
        FreieTageStore.KEY_KRANK_ZEITGEBUNDEN_ENDE_NAME,
        FreieTageStore.KEY_KRANK_ZU_MELDEN_NAME,
        FreieTageStore.KEY_KRANK_ANKER_NAME,
        // Der offene Raeumauftrag nach einer Kalender-Abwahl. Er beschreibt einen unfertigen
        // Vorgang auf DIESEM Geraet ("hier stehen noch Wecker eines abgewaehlten Dienstplans"),
        // keine Einstellung - und importiert wuerde er auf dem neuen Geraet einen Raeumlauf
        // anstossen, den dort nie jemand ausgeloest hat.
        PendingDeselectionCleanupStore.KEY_PENDING_SINCE_NAME,
        // Der Bezugspunkt fuer "war diese Schicht beim letzten Sync schon sichtbar?"
        // (SyncHorizonStore). Er beschreibt, wann auf DIESEM Geraet zuletzt ein vollstaendiger
        // Sync lief - reiner Laufzeitzustand. Die gefaehrliche Richtung ist ein ALTER importierter
        // Zeitpunkt (ein Geraet, das lange nicht synchronisiert hat): er setzt den Vergleichspunkt
        // zurueck, und das neue Geraet verschweigt dann echte Dienstplan-Aenderungen als blosse
        // Horizont-Eintritte. Ein frischerer Wert waere umgekehrt nur zu gespraechig.
        SyncHorizonStore.KEY_LAST_SYNC_NAME,
        // ... und das Fenster der Liste, die dieser Sync verarbeitet hat (#51). Nur zusammen mit
        // dem Zeitpunkt sinnvoll: ein fremdes Fenster neben dem eigenen Zeitpunkt behauptete einen
        // Abruf, den es so nie gab, und verschwiege oder meldete Schichten am falschen Rand.
        SyncHorizonStore.KEY_FENSTER_TAGE_NAME,
        // Wann DIESES Geraet zuletzt gesehen hat, dass sein Dienstplan-Feed neu eingelesen wurde,
        // und wie viele Wecker es dabei wiedererkannt hat (FeedNeueinlesenStore). Eine Beobachtung
        // dieses Geraets an DIESEM Kalenderabonnement, keine Einstellung - jeder eigene Sync
        // erzeugt sie bei Bedarf neu. Die gefaehrliche Richtung ist der importierte FREMDE
        // Zeitpunkt: das neue Geraet zeigte dann eine ruhige Auskunft ("zuletzt neu eingelesen:
        // 22.08., 11 Wecker neu zugeordnet") ueber einen Vorgang, den es nie beobachtet hat, und
        // zwar so lange, bis dort zufaellig selbst einmal ein Kennungswechsel auftritt. Eine
        // erfundene Beobachtung ist genau das, was diese Zeile nicht sein darf - sie soll ja die
        // Frage "woran erkenne ich das?" ehrlich beantworten.
        FeedNeueinlesenStore.KEY_ZEITPUNKT_NAME,
        FeedNeueinlesenStore.KEY_ANZAHL_NAME,
        // Die Stoerungsserie der Wartung (WartungStoerungPrefs): wie oft der Token-Abruf auf
        // DIESEM Geraet zuletzt in Folge scheiterte und ob darueber schon gemeldet wurde. Reiner
        // Laufzeitzustand - jeder gueltige Token setzt ihn zurueck. Die gefaehrliche Richtung ist
        // das importierte "wurde schon gemeldet": ein frisches Geraet hielte seine erste echte
        // Stoerung fuer bereits ausgesprochen und bliebe still, waehrend die Synchronisation
        // steht. Genau die Degradationsrichtung, die WartungStoerungPrefs ausdruecklich vermeidet.
        "wartung_token_stoerung_zaehler",
        "wartung_token_stoerung_gemeldet",
        // Entprellungs-Gedaechtnis der Kalender-Warnung: Beobachtung DIESES Geraets; ein importiertes
        // "schon gemeldet" verschwiege Warnungen. BEIDE STEHEN ZUSAETZLICH IN DeviceLocalFlagsGuard -
        // keine Dopplung, der zweite Weg ist das Auto-Backup; wer einen streicht, oeffnet einen Weg.
        // Hergang reference/geraetewechsel-und-export.md.
        "calendar_unavailable_notified",
        "calendar_unavailable_last_failed",
        // Zeitstempel der Hintergrundarbeit
        "last_maintenance_time",
        "last_event_load_time",
        "last_success_timestamp",
        // Naechste geplante Rufbereitschafts-Abfrage - ein AlarmManager-Slot DIESES Geraets.
        RufbereitschaftAbfrage.KEY_NAECHSTE_ABFRAGE_NAME,
        // Fuer welche Ruf-Spanne die Erinnerung am Vorabend schon gezeigt wurde (#274) - ein
        // "schon gemeldet"-Merker DIESES Geraets: importiert, verschwiege er die Erinnerung auf
        // dem neuen Geraet fuer genau diese Spanne.
        RufVortagErinnerung.KEY_GEZEIGT_NAME,
        // Was der Overlay-Dienst gerade rendert
        "dim_overlay_on",
        "dim_render_strength",
        "dim_render_warmth",
        // Ablaufzeitpunkt einer laufenden Dimm-VORSCHAU (Wanduhr-Millis dieses Geraets). Ohne
        // diesen Eintrag ging folgender Ablauf kaputt: Geraet A exportiert waehrend einer
        // Vorschau, Geraet B importiert den laengst vergangenen Zeitpunkt. Laeuft auf B gerade
        // ein regulaeres Dimm-Fenster (dim_overlay_on wird nicht importiert, steht dort also
        // eigenstaendig auf true), liest DimOverlayPrefs.renderState die Kombination als
        // "abgelaufene Vorschau" und schickt RenderState(false) an den Overlay-Dienst - der
        // Bildschirm bleibt hell, bis das Fenster wechselt.
        "dim_overlay_preview_until",
        // Die Heller/Dunkler-Korrektur haengt an EINEM konkreten Fenster (windowEnd + windowStrength)
        "dim_override_strength_delta",
        "dim_override_paused",
        "dim_override_window_end",
        "dim_override_window_strength",
        // Der Stand der einmaligen Dimmer-Modellmigration (DimmerModellMigration). Er beschreibt,
        // was auf DIESEM Geraet schon umgestellt wurde - keine Einstellung. Die gefaehrliche
        // Richtung ist der IMPORTIERTE Marker: er liesse ein noch nicht migriertes Geraet die
        // Migration ueberspringen, und dessen alte Dimmer-Konfiguration (Wellness/Nacht-Standard)
        // waere damit dauerhaft unlesbar - der Dimmer bliebe dort lautlos aus.
        DimmerModellMigration.KEY_MARKER_NAME,
        // Eine laufende Pause. Importiert wuerde sie den Wecker stumm schalten.
        "master_pause_enabled",
        // "Naechsten Alarm ueberspringen" gilt fuer EINEN konkreten, bereits geplanten Alarm.
        "is_next_alarm_skipped",
        "skip_activated_at",
        "skip_reason",
        "skipped_alarm_id",
        "skipped_alarm_trigger_time",
        // Der gesicherte Stand des uebersprungenen MANUELLEN Weckers - derselbe Vorgang wie die
        // fuenf Zeilen darueber, nur spaeter dazugekommen und beim Nachtragen vergessen. Er
        // beschreibt genau einen Wecker DIESES Geraets; importiert wuerde "Aufheben" auf dem
        // neuen Geraet einen fremden Wecker stellen.
        "skipped_manual_alarm",
        // Merkmal "der uebersprungene Wecker hatte keinen Termin" (#309) - derselbe Vorgang,
        // dieselbe Schluesselgruppe, und hier gleich mitgetragen, damit nicht wieder ein
        // Skip-Schluessel nachgetragen werden muss.
        "skipped_alarm_ohne_termin"
    )

    /**
     * Praefixe/Endungen, die unabhaengig von der genauen Schreibweise nie exportiert werden.
     * Faengt auch Schluessel, die es heute noch nicht gibt.
     */
    private val DENIED_SUFFIXES = listOf(
        // Sicherungen unlesbarer Rohdaten (shift_config_broken, active_alarms_broken). Sie gehoeren
        // zu einem Defekt auf DIESEM Geraet und sind fuer ein anderes wertlos.
        "_broken"
    )

    /** Geraetebezug oder Zugangsdaten - auf einem anderen Geraet ungueltig oder gefaehrlich. */
    private val DEVICE_OR_SECRET_KEYS = setOf(
        // Von dieser App bei Android registrierte Zen-Regel
        "dnd_zen_rule_id",
        // Die Geraete-Kennung des Waechters. Sie steht BEWUSST nicht in
        // DeviceLocalFlagsGuard.isDeviceLocalKey - der Waechter darf seinen eigenen Marker nicht
        // loeschen. Exportiert werden darf sie aber genauso wenig: mit der Kennung eines fremden
        // Geraets im Store haelt der Waechter das neue Geraet fuer dasselbe und setzt die
        // Onboarding-Flags nie zurueck. Zwei verschiedene Regeln fuer denselben Schluessel, beide
        // richtig - ein Test haelt jede davon fest.
        "device_local_flags_marker",
        // Hue: Zugangstoken zur Bridge und netzspezifische Adresse, in zwei Schreibweisen
        "hue_username",
        "username",
        "hue_bridge_ip",
        "bridge_ip",
        // Ergebnis einer Pruefung gegen DIESE Bridge in DIESEM Netz
        "connection_validated",
        // Anmeldung und Tokens. Liegen in anderen Stores, die diese Klasse nicht liest - hier
        // trotzdem benannt, damit ein kuenftiges Zusammenlegen von Stores nicht still ein Leck oeffnet.
        "access_token",
        "refresh_token",
        "token_data_v2",
        "token_expiry_long",
        "login_status",
        "user_email",
        "user_id",
        // "Restore-Schluessel fuer diese Anmeldung angelegt" (#55, auth_prefs): mitgereist hiesse
        // er auf dem neuen Geraet "schon erledigt", und dort entstuende nie ein eigener Schluessel.
        "restore_key_angelegt",
        // Der auf DIESEM Geraet uebernommene Standort (#140). Liegt in der eigenen Datei
        // tageslicht_standort.xml, die diese Klasse nicht liest und das Android-Backup ausnimmt -
        // hier trotzdem benannt, aus demselben Grund wie die Token-Schluessel darueber. Land und
        // PLZ (tageslicht_land/tageslicht_plz) hat der Nutzer eingetippt; sie reisen mit.
        "breite_zehntel",
        "laenge_zehntel",
        "uebernommen_am",
        // Die Kalenderauswahl ist an das Google-Konto gebunden: die IDs einer Kollegin zeigen auf
        // Kalender, die es auf diesem Geraet nicht gibt. Der Nutzer waehlt seinen Dienstplan selbst -
        // dafuer gibt es ein eigenes Gate im Onboarding.
        "selected_calendar_ids",
        "calendar_id",
        // Die Schichtkonfiguration geht bewusst ueber das typisierte Repository (validiert, mit
        // Defekt-Schutz) und nicht als Rohwert. Explizit ausgeschlossen, damit ein spaeteres
        // Verschieben dieses Schluessels in den settings-Store keinen zweiten, ungeprueften Weg oeffnet.
        "shift_config"
    )

    /**
     * @param keyName der Preferences-Schluesselname
     * @return true, wenn der Wert in eine Exportdatei gehoert
     */
    fun isExportable(keyName: String): Boolean = exclusionReason(keyName) == null

    /**
     * PLAUSIBLE WERTEBEREICHE fuer Zahlen, deren Leser einen sinnvollen Bereich VORAUSSETZEN.
     *
     * Der Filter oben entscheidet, WELCHE Schluessel durchkommen - er sagt nichts darueber, ob der
     * WERT verwertbar ist. Eine Datei ist aber eine Textdatei: sie kann von Hand bearbeitet, von
     * einer aelteren Version geschrieben oder unterwegs beschaedigt worden sein. Geprueft werden:
     *
     *   - `snooze_minutes`: <= 0 laesst den Schlummer-Alarm SOFORT wieder feuern. Oben begrenzt auf
     *     dieselben Grenzen wie das Zahlenfeld (1 bis 30, seit #139) - der Lesepfad klemmt einen
     *     groesseren Wert zwar, der Import sagt es aber, statt ihn still zu kuerzen.
     *   - `dnd_oncall_cutoff_min`: ausserhalb 0..1439 wirft `LocalTime.ofSecondOfDay` - der DND-Tick stirbt.
     *   - `weckton_anstieg_sekunden` / `weckton_anstieg_start_prozent`: beide bestimmen, WIE LEISE
     *     und WIE LANGE der Wecker anlaeuft. Eine Datei mit `3600` Sekunden oder `1` Prozent
     *     ergaebe einen Wecker, den man nicht hoert - und zwar ohne jede Fehlermeldung, denn beide
     *     Werte sind fuer sich genommen gueltige Zahlen. Der Lesepfad klemmt sie zwar (`AlarmPrefs`),
     *     aber hier wird der Nutzer nach einem Import auch DARUEBER INFORMIERT, statt den Wert
     *     stillschweigend zurechtzubiegen.
     *
     *   - `kalender_vorausschau_tage` (#51): ausserhalb 7..90 Tage. Ueber 90 kann die Seiten-Notbremse
     *     des Kalenderabrufs greifen - dann gilt jeder Abruf als FEHLER und der Alarm-Sync steht
     *     still, ohne dass der Nutzer weiss, warum. Der Lesepfad (`KalenderVorausschauPrefs`) faellt
     *     zwar auf 14 zurueck, aber der Import soll das SAGEN, statt den Wert still zu verwerfen.
     *
     * Bewusst NUR diese fuenf: fuer alles andere ist eine Klemme im Lesepfad die richtige Ebene,
     * und die ist dort vorhanden. Dieser Katalog ist keine zweite Validierungsschicht fuer alles,
     * sondern der Schutz an der Stelle, an der FREMDE Daten hereinkommen.
     */
    private val PLAUSIBLE_INT_RANGES: Map<String, IntRange> = mapOf(
        "snooze_minutes" to AlarmPrefs.MIN_SNOOZE_MINUTES..AlarmPrefs.MAX_SNOOZE_MINUTES,
        "dnd_oncall_cutoff_min" to 0..(24 * 60 - 1),
        // Die Grenzen kommen aus AlarmPrefs statt als Zahlen hierher: `const val` wird beim
        // Uebersetzen eingesetzt, kostet also nichts - aber eine spaetere Aenderung dort kann
        // nicht mehr an diesem Katalog vorbeilaufen.
        "weckton_anstieg_sekunden" to
            AlarmPrefs.MIN_ANSTIEG_SEKUNDEN..AlarmPrefs.MAX_ANSTIEG_SEKUNDEN,
        "weckton_anstieg_start_prozent" to
            AlarmPrefs.MIN_ANSTIEG_START_PROZENT..AlarmPrefs.MAX_ANSTIEG_START_PROZENT,
        KalenderVorausschauPrefs.KEY_TAGE_NAME to
            KalenderVorausschauPrefs.MIN_TAGE..KalenderVorausschauPrefs.MAX_TAGE
    )

    /**
     * Die Schluessel, deren Typ (Int) auch ohne lokalen Bestand feststeht - genau die mit einem
     * Plausibilitaetsbereich. Aus [PLAUSIBLE_INT_RANGES] abgeleitet statt als zweite Liste:
     * bis v1.45 stand dieselbe Aufzaehlung zusaetzlich in `ConfigBackupUseCase` (#133, G9-07),
     * und ein neuer Bereich haette dort vergessen werden koennen.
     */
    val knownIntKeys: Set<String> get() = PLAUSIBLE_INT_RANGES.keys

    /**
     * REINE FUNKTION: liegt dieser Zahlenwert im plausiblen Bereich?
     *
     * @return `null`, wenn der Wert in Ordnung ist (oder kein Bereich hinterlegt ist), sonst die
     *         Begruendung fuer die Rueckmeldung an den Nutzer.
     */
    fun rangeRejection(keyName: String, value: Int): String? {
        val range = PLAUSIBLE_INT_RANGES[keyName] ?: return null
        return if (value in range) null
        else "Wert $value ausserhalb des sinnvollen Bereichs ${range.first}-${range.last}"
    }

    /**
     * Der EINE Ort, an dem entschieden wird. [isExportable] leitet sich davon ab, damit Entscheidung
     * und Begruendung nicht auseinanderlaufen koennen - die Begruendung erscheint nach einem Import
     * auch in der Rueckmeldung an den Nutzer.
     */
    fun exclusionReason(keyName: String): String? = when {
        keyName in RUNTIME_KEYS -> "Laufzeitzustand"
        keyName in DEVICE_OR_SECRET_KEYS -> "Geraetebezug oder Zugangsdaten"
        DENIED_SUFFIXES.any { keyName.endsWith(it) } -> "Sicherung unlesbarer Rohdaten"
        // Die Onboarding-Markierungen kommen aus dem Geraetewechsel-Waechter - eine Quelle, kein
        // zweiter Katalog. Seine Liste ist inzwischen ein OBERSATZ: sie enthaelt auch das
        // Gedaechtnis der Kalender-Warnung, das der Restore-Weg mitbringt. Weil RUNTIME_KEYS oben
        // zuerst greift, behaelt dieses Gedaechtnis die zutreffende Begruendung
        // "Laufzeitzustand" - die REIHENFOLGE dieser Zweige ist also Teil der Aussage, die dem
        // Nutzer nach einem Import angezeigt wird (festgehalten in KalenderWarnungMerkerExportTest).
        DeviceLocalFlagsGuard.isDeviceLocalKey(keyName) -> "geraetelokale Onboarding-Markierung"
        else -> null
    }
}
