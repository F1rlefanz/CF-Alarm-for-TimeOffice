package com.github.f1rlefanz.cf_alarmfortimeoffice.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/*
 * Umbau Etappe 6 (#286, SPEC E12, Entscheidung des Eigentuemers in #153): der „Eigene Wecker“ -
 * ein Wecker OHNE Schicht, einmalig an einem Datum oder wiederkehrend nach Wochentagen, mit
 * eigenem Dimmen, „Nicht stoeren“ und Licht wie am Typ.
 *
 * Gespeichert wird er NICHT in der Schicht-Konfiguration und nicht als neue `ShiftKategorie`
 * (Festlegung des Betreuers): der Decoder eines per Revert zurueckgenommenen Stands kennte beides
 * nicht. Er liegt unter einem eigenen Schluessel im settings-Store (`EigeneWeckerStore`), den
 * alter Code nie liest.
 *
 * Noch stellt niemand einen Wecker daraus - das macht #291 ueber `vorkommen(...)`.
 */

/**
 * Ein eigener Wecker.
 *
 * Genau eine der beiden Wiederholungsformen ist gesetzt: [datum] (einmalig) ODER [wochentage]
 * (wiederkehrend, nie leer). Gespeichertes, das das verletzt, ist UNLESBAR, nicht „ohne Termin“ -
 * siehe [EigeneWeckerFormat].
 *
 * @property id Kennung (UUID, Kleinbuchstaben). Sie geht in `shiftId` und `alarmId` jedes
 *   Vorkommens ein und ist deshalb fest: ein Bestand ohne `id` bekommt KEINE erfundene, er ist unlesbar.
 * @property stumm wie der stumme Wecker am Typ: kein Ton, kein Vollbild; Licht, Dimmer und
 *   „Nicht stoeren“ richten sich trotzdem nach der Weckzeit.
 * @property aktiv aus = kein Vorkommen, die Einstellungen bleiben erhalten.
 * @property dimmen, nichtStoeren, licht dieselben Klassen und dasselbe JSON wie am Typ
 *   ([ShiftDefinition.dimmen] usw.), samt ihrem Schutz fuer undeutbare Fenster und Regeln.
 */
@Immutable
@Serializable
data class EigenerWecker(
    val id: String,
    val name: String = STANDARD_NAME,
    @Serializable(with = LocalTimeSerializer::class)
    val weckzeit: LocalTime,
    @Serializable(with = DatumAlsTextSerializer::class)
    val datum: LocalDate? = null,
    val wochentage: Set<DayOfWeek> = emptySet(),
    val stumm: Boolean = false,
    val aktiv: Boolean = true,
    val dimmen: TypDimmen = TypDimmen(),
    val nichtStoeren: TypNichtStoeren = TypNichtStoeren(),
    val licht: TypLicht = TypLicht()
) {
    /** Einmalig (mit [datum]) statt wiederkehrend. */
    val einmalig: Boolean get() = datum != null

    companion object {
        /** Vorgabe fuer den Namen (Festlegung des Betreuers in #286). */
        const val STANDARD_NAME = "Eigener Wecker"

        /** Eine neue, zufaellige Kennung in der Form, die [EigeneWeckerFormat] verlangt. */
        fun neueId(): String = UUID.randomUUID().toString()
    }
}

/**
 * Das gespeicherte Format der Liste eigener Wecker - der EINE Ort, an dem es gelesen und geschrieben
 * wird (Store und Konfigurations-Import).
 *
 * STRENG, und das ist der Zweck: ein einzelner unlesbarer oder unzulaessiger Eintrag macht die ganze
 * Liste zum Fehler, nie zu einer kuerzeren oder leeren Liste. Der spaetere Abgleich (#291) stellt
 * und RAEUMT Wecker nach dieser Liste; eine still verkuerzte Liste raeumte genau die Wecker, die
 * sich nicht lesen liessen (Skill cfalarm-persistenz-und-auth: stille Degradierung darf nie zur
 * Schreibwahrheit werden).
 *
 * Unbekannte Felder werden ueberlesen (`ignoreUnknownKeys`), wie bei der Schicht-Konfiguration.
 */
object EigeneWeckerFormat {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val listenSerializer = ListSerializer(EigenerWecker.serializer())

    /** So sieht eine Kennung aus, die [EigenerWecker.neueId] erzeugt. */
    private val UUID_FORM = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /**
     * @throws IllegalArgumentException wenn der Text kein lesbarer Bestand ist oder ein Eintrag
     *   unzulaessig ist (Meldung nennt den Eintrag). Auch `DateTimeParseException` des
     *   Uhrzeit-Lesers kommt als `IllegalArgumentException` heraus.
     */
    fun lese(roh: String): List<EigenerWecker> {
        val liste = try {
            json.decodeFromString(listenSerializer, roh)
        } catch (e: IllegalArgumentException) {
            // SerializationException ist eine IllegalArgumentException.
            throw IllegalArgumentException("Eigene Wecker nicht lesbar: ${e.message}", e)
        } catch (e: RuntimeException) {
            // LocalTimeSerializer/DatumAlsTextSerializer werfen DateTimeParseException.
            throw IllegalArgumentException("Eigene Wecker nicht lesbar: ${e.message}", e)
        }
        pruefe(liste)
        return liste
    }

    /** @throws IllegalArgumentException wenn ein Eintrag unzulaessig ist - dann wird nichts geschrieben. */
    fun schreibe(liste: List<EigenerWecker>): String {
        pruefe(liste)
        return json.encodeToString(listenSerializer, liste)
    }

    /** `null`, wenn der Wecker gespeichert werden darf, sonst der Grund. */
    fun mangel(wecker: EigenerWecker): String? = when {
        !UUID_FORM.matches(wecker.id) -> "Kennung '${wecker.id}' ist keine UUID"
        wecker.datum != null && wecker.wochentage.isNotEmpty() ->
            "Datum UND Wochentage gesetzt - einmalig oder wiederkehrend, nicht beides"
        wecker.datum == null && wecker.wochentage.isEmpty() ->
            "weder Datum noch Wochentage - ein Wecker ohne Termin"
        else -> null
    }

    private fun pruefe(liste: List<EigenerWecker>) {
        liste.forEachIndexed { index, wecker ->
            mangel(wecker)?.let { throw IllegalArgumentException("Eigener Wecker ${index + 1}: $it") }
        }
        val doppelt = liste.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(doppelt.isEmpty()) { "Eigene Wecker: Kennung mehrfach vergeben: ${doppelt.joinToString()}" }
    }
}

/** ISO-Datum (`2026-12-30`) als Text - lesbar und unabhaengig von einem Anzeigeformat. */
internal object DatumAlsTextSerializer : KSerializer<LocalDate> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("EigenerWecker.LocalDate", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}
