package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.backup.ConfigBackup
import com.github.f1rlefanz.cf_alarmfortimeoffice.backup.StoredValue
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueScheduleRule
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.data.HueTimeRange
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypLicht
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypNichtStoeren
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftConfigRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

/**
 * Der Speicher der eigenen Wecker (#286) und ihr Weg durch Export und Import.
 *
 * Die Zusicherungen, an denen der spaetere Abgleich (#291) haengt: jeder Zweifel ist ein FEHLER,
 * nie die leere Liste (sonst raeumte der Abgleich die Wecker), vor der Entsperrung wird der Store
 * nicht einmal angefasst, und die Schicht-Konfiguration bleibt vom neuen Schluessel unberuehrt.
 */
class EigeneWeckerStoreTest {

    /** In-Memory-DataStore, der jeden Zugriff zaehlt. */
    private class SpeicherStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        private val zustand = MutableStateFlow(initial)
        var zugriffe = 0
            private set
        val aktuell: Preferences get() = zustand.value
        override val data: Flow<Preferences> get() = zustand.onStart { zugriffe++ }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            zugriffe++
            val neu = transform(zustand.value)
            zustand.value = neu
            return neu
        }
    }

    private val idA = "11111111-2222-4333-8444-555555555555"
    private val idB = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    private val einmalig = EigenerWecker(
        id = idA,
        weckzeit = LocalTime.of(5, 45),
        datum = LocalDate.of(2027, 1, 8),
        stumm = true,
        dimmen = TypDimmen(farbwaerme = 40).mitFenster(listOf(TypDimmFenster(staerke = 70))),
        nichtStoeren = TypNichtStoeren(solangeGedimmt = true)
    )

    private val wiederkehrend = EigenerWecker(
        id = idB,
        name = "Training",
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
        licht = TypLicht().mitRegeln(
            listOf(HueScheduleRule(id = "r1", name = "Licht", shiftPattern = "", timeRanges = listOf(HueTimeRange(actions = emptyList()))))
        )
    )

    private fun store(daten: DataStore<Preferences>, entsperrt: Boolean = true) =
        EigeneWeckerStore(daten, { entsperrt })

    private fun mitRoh(roh: String) = SpeicherStore(mutablePreferencesOf(EigeneWeckerStore.KEY to roh))

    // ------------------------------------------------------------------
    // Rundreise
    // ------------------------------------------------------------------

    @Test
    fun `Rundreise - hinzufuegen, aendern per id, entfernen, lesen liefert genau das Gespeicherte`() = runTest {
        val daten = SpeicherStore()
        val s = store(daten)

        assertEquals(emptyList<EigenerWecker>(), s.lesen().getOrThrow())

        s.hinzufuegen(einmalig).getOrThrow()
        s.hinzufuegen(wiederkehrend).getOrThrow()
        assertEquals(listOf(einmalig, wiederkehrend), s.lesen().getOrThrow())
        // Dimmen, "Nicht stoeren" und Licht kommen wortgleich zurueck - dieselben Klassen wie am Typ.
        val gelesen = s.lesen().getOrThrow()
        assertEquals(70, gelesen[0].dimmen.fenster.single().staerke)
        assertEquals("r1", gelesen[1].licht.regeln.single().id)

        // aendern ersetzt an seiner Stelle, die Reihenfolge bleibt
        val geaendert = einmalig.copy(weckzeit = LocalTime.of(4, 50), aktiv = false)
        s.aendern(geaendert).getOrThrow()
        assertEquals(listOf(geaendert, wiederkehrend), s.lesen().getOrThrow())

        s.entfernen(idA).getOrThrow()
        assertEquals(listOf(wiederkehrend), s.lesen().getOrThrow())
    }

    @Test
    fun `doppelte Kennung beim Hinzufuegen und unbekannte beim Aendern sind Fehler ohne Schreiben`() = runTest {
        val daten = SpeicherStore()
        val s = store(daten)
        s.hinzufuegen(einmalig).getOrThrow()
        val vorher = daten.aktuell[EigeneWeckerStore.KEY]

        assertTrue(s.hinzufuegen(einmalig.copy(name = "Doppelt")).isFailure)
        assertTrue(s.aendern(wiederkehrend).isFailure)
        // Ein unzulaessiger Wecker (wiederkehrend ohne Wochentag) wird nicht gespeichert.
        assertTrue(s.hinzufuegen(wiederkehrend.copy(wochentage = emptySet())).isFailure)

        assertEquals(vorher, daten.aktuell[EigeneWeckerStore.KEY])
    }

    // ------------------------------------------------------------------
    // Fehler statt leerer Liste
    // ------------------------------------------------------------------

    @Test
    fun `ein beschaedigter Eintrag neben lesbaren macht das Lesen zum Fehler, nicht zur kuerzeren Liste`() = runTest {
        val gut = EigeneWeckerFormat.schreibe(listOf(einmalig))
        val kaputt = listOf(
            // unlesbare Uhrzeit
            gut.dropLast(1) + """,{"id":"$idB","weckzeit":"25:99","wochentage":["MONDAY"]}]""",
            // wiederkehrend ohne Wochentag = Wecker ohne Termin
            gut.dropLast(1) + """,{"id":"$idB","weckzeit":"06:30"}]""",
            // Datum UND Wochentage
            gut.dropLast(1) + """,{"id":"$idB","weckzeit":"06:30","datum":"2027-01-08","wochentage":["MONDAY"]}]""",
            // Kennung fehlt / ist keine UUID
            gut.dropLast(1) + """,{"weckzeit":"06:30","wochentage":["MONDAY"]}]""",
            gut.dropLast(1) + """,{"id":"1","weckzeit":"06:30","wochentage":["MONDAY"]}]""",
            // unbekannter Wochentag
            gut.dropLast(1) + """,{"id":"$idB","weckzeit":"06:30","wochentage":["MONTAG"]}]""",
            // dieselbe Kennung zweimal
            gut.dropLast(1) + "," + gut.drop(1),
            // gar kein JSON
            "{kaputt"
        )
        kaputt.forEach { roh ->
            val ergebnis = store(mitRoh(roh)).lesen()
            assertTrue("Erwartet Fehler fuer $roh, war $ergebnis", ergebnis.exceptionOrNull() is EigeneWeckerUnlesbar)
        }
    }

    @Test
    fun `ein falsch typisierter Wert unter dem Schluessel ist ein Fehler, kein Absturz`() = runTest {
        val daten = SpeicherStore(mutablePreferencesOf(intPreferencesKey("eigene_wecker") to 3))
        assertTrue(store(daten).lesen().exceptionOrNull() is EigeneWeckerUnlesbar)
    }

    @Test
    fun `Schreiben auf einen unlesbaren Bestand scheitert und laesst den Rohwert unveraendert`() = runTest {
        val roh = """[{"id":"$idA","weckzeit":"25:99","datum":"2027-01-08"}]"""
        val daten = mitRoh(roh)
        val s = store(daten)

        assertTrue(s.hinzufuegen(wiederkehrend).exceptionOrNull() is EigeneWeckerUnlesbar)
        assertTrue(s.entfernen(idA).isFailure)
        assertTrue(s.aendern(einmalig).isFailure)

        assertEquals(roh, daten.aktuell[EigeneWeckerStore.KEY])
    }

    // ------------------------------------------------------------------
    // Vor der Entsperrung
    // ------------------------------------------------------------------

    @Test
    fun `vor der Entsperrung meldet der Store nicht entsperrt und fasst den DataStore nicht an`() = runTest {
        val daten = mitRoh(EigeneWeckerFormat.schreibe(listOf(einmalig)))
        val s = store(daten, entsperrt = false)

        assertTrue(s.lesen().exceptionOrNull() is EigeneWeckerNichtEntsperrt)
        assertTrue(s.hinzufuegen(wiederkehrend).exceptionOrNull() is EigeneWeckerNichtEntsperrt)
        assertTrue(s.aendern(einmalig).exceptionOrNull() is EigeneWeckerNichtEntsperrt)
        assertTrue(s.entfernen(idA).exceptionOrNull() is EigeneWeckerNichtEntsperrt)

        // Schon ein Lesen vergiftete den ganzen @MainDataStore fuer den Prozess (still leer).
        assertEquals(0, daten.zugriffe)
        assertEquals(listOf(einmalig), store(daten).lesen().getOrThrow())
    }

    // ------------------------------------------------------------------
    // Schicht-Konfiguration sieht den Schluessel nicht
    // ------------------------------------------------------------------

    @Test
    fun `die Schicht-Konfiguration liest den Schluessel nicht - auch nicht im selben Store`() = runTest {
        // Schaerfster Fall: beide im SELBEN Store (im Geraet liegt shift_config sogar in einer eigenen
        // Datei). Der Rohwert, den ein per Revert zurueckgenommener Decoder liest, bleibt bytegleich.
        val daten = SpeicherStore()
        val schichten = ShiftConfigRepository(daten, { true })
        schichten.saveShiftConfig(ShiftConfig.getDefaultConfig()).getOrThrow()
        val rohVorher = daten.aktuell[stringPreferencesKey("shift_config")]
        val vorher = schichten.getCurrentShiftConfig().getOrThrow()

        store(daten).hinzufuegen(einmalig).getOrThrow()
        store(daten).hinzufuegen(wiederkehrend).getOrThrow()

        assertEquals(rohVorher, daten.aktuell[stringPreferencesKey("shift_config")])
        val nachher = ShiftConfigRepository(daten, { true }).getCurrentShiftConfig().getOrThrow()
        assertEquals(vorher, nachher)
        assertTrue(nachher.definitions.none { it.name == wiederkehrend.name || it.name == EigenerWecker.STANDARD_NAME })
    }

    // ------------------------------------------------------------------
    // Export und Import
    // ------------------------------------------------------------------

    /** Dieselben Flags wie `ConfigBackupUseCase.json`. */
    private val dateiJson = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    private fun datei(wert: StoredValue) = dateiJson.encodeToString(
        ConfigBackup.serializer(),
        ConfigBackup(settings = mapOf("snooze_minutes" to StoredValue("int", "9"), "eigene_wecker" to wert))
    )

    @Test
    fun `eine lesbare Liste reist mit der Datei und kommt gleich zurueck`() {
        val roh = EigeneWeckerFormat.schreibe(listOf(einmalig, wiederkehrend))
        val gelesen = dateiJson.decodeFromString(ConfigBackup.serializer(), datei(StoredValue("string", roh)))

        assertEquals(listOf(einmalig, wiederkehrend), EigeneWeckerFormat.lese(gelesen.settings.getValue("eigene_wecker").value!!))
    }

    @Test
    fun `ein ungueltiger Eintrag lehnt den Import der Datei ab, mit lesbarem Grund`() {
        val ungueltig = listOf(
            StoredValue("string", """[{"id":"$idA","weckzeit":"06:30"}]"""), // ohne Termin
            StoredValue("string", "{kaputt"),
            StoredValue("string", null),
            StoredValue("int", "3")
        )
        ungueltig.forEach { wert ->
            // Das Bauen und Schreiben einer Datei wirft NICHT - der Export der uebrigen Konfiguration
            // darf an einem lokal unlesbaren Teil nicht scheitern.
            val text = datei(wert)
            try {
                dateiJson.decodeFromString(ConfigBackup.serializer(), text)
                fail("Import haette abgelehnt werden muessen: $wert")
            } catch (e: SerializationException) {
                assertTrue(e.message, e.message!!.contains("eigenen Wecker"))
            }
        }
    }

    @Test
    fun `eine Datei ohne eigene Wecker liest sich wie bisher`() {
        val text = dateiJson.encodeToString(
            ConfigBackup.serializer(), ConfigBackup(settings = mapOf("snooze_minutes" to StoredValue("int", "9")))
        )
        assertEquals(1, dateiJson.decodeFromString(ConfigBackup.serializer(), text).settings.size)
        assertEquals(0, dateiJson.decodeFromString(ConfigBackup.serializer(), "{}").settings.size)
    }
}
