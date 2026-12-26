package com.github.f1rlefanz.cf_alarmfortimeoffice

import com.github.f1rlefanz.cf_alarmfortimeoffice.service.TimeOfficeNachfassAbgleich
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Das Trampolin der Rufdienst-Erinnerung (#275, SPEC E13): Tippen und Knopf "TimeOffice öffnen"
 * starten [TimeOfficeOeffnenActivity], die TimeOffice oeffnet, die Abgleiche stellt, die Erinnerung
 * wegnimmt und sich beendet.
 *
 * Das Projekt fuehrt kein Robolectric (Betreuer-Entscheidung in #275, Option B): der Ablauf steht
 * als freie Funktion [oeffneTimeOfficeUeberErinnerung] mit Naehten und laeuft hier ohne die
 * Activity-Klasse. Dass `onCreate` genau diese Funktion ruft, haelt eine Quelltext-Pruefung fest;
 * die echte Activity samt Aktions-Knopf belegt `RufVortagErinnerungSmokeTest` am Geraet.
 */
class TimeOfficeOeffnenActivityTest {

    /** Zaehlt jeden Schritt in der Reihenfolge, in der er laeuft. */
    private class Spur {
        val schritte = mutableListOf<String>()
        fun merke(schritt: String) { schritte += schritt }
    }

    /**
     * Der GANZE Ablauf mit der ECHTEN gemeinsamen Funktion dazwischen: [oeffneKlappt] speist nur
     * den Start von TimeOffice ein, Planung und Wegnehmen der Funktion landen in derselben Spur.
     */
    private fun lauf(spur: Spur, oeffneKlappt: Boolean) {
        oeffneTimeOfficeUeberErinnerung(
            oeffneUndPlane = {
                TimeOfficeNachfassAbgleich.oeffneUndPlane(
                    oeffne = { spur.merke("TimeOffice starten"); oeffneKlappt },
                    plane = { spur.merke("Nachfass planen") },
                    nimmErinnerungWeg = { spur.merke("Erinnerung weg (Funktion)") }
                )
            },
            nimmErinnerungWeg = { spur.merke("Erinnerung weg (Rueckfall)") },
            oeffneCfAlarm = { spur.merke("CF-Alarm oeffnen") },
            beende = { spur.merke("finish") }
        )
    }

    @Test
    fun `mit startbarem TimeOffice - startet es, stellt die Abgleiche, nimmt die Erinnerung weg, beendet sich - ohne CF-Alarm`() {
        val spur = Spur()

        lauf(spur, oeffneKlappt = true)

        assertEquals(
            listOf("TimeOffice starten", "Nachfass planen", "Erinnerung weg (Funktion)", "finish"),
            spur.schritte
        )
    }

    @Test
    fun `ohne startbares TimeOffice - Erinnerung weg, Einstieg in CF-Alarm, KEIN Nachfass`() {
        val spur = Spur()

        lauf(spur, oeffneKlappt = false)

        assertEquals(
            listOf("TimeOffice starten", "Erinnerung weg (Rueckfall)", "CF-Alarm oeffnen", "finish"),
            spur.schritte
        )
        assertFalse(spur.schritte.contains("Nachfass planen"))
    }

    @Test
    fun `finish steht im finally - auch wenn irgendein Schritt wirft, bleibt keine unsichtbare Activity stehen`() {
        // Eine transparente Activity, die nach einer Ausnahme stehen bliebe, schluckte alle
        // Beruehrungen des Bildschirms darunter.
        val geworfen = RuntimeException("boom")

        fun mit(
            oeffneUndPlane: () -> Boolean = { true },
            nimmErinnerungWeg: () -> Unit = {},
            oeffneCfAlarm: () -> Unit = {}
        ): Int {
            var beendet = 0
            oeffneTimeOfficeUeberErinnerung(oeffneUndPlane, nimmErinnerungWeg, oeffneCfAlarm) { beendet++ }
            return beendet
        }

        assertEquals("wirft die gemeinsame Funktion", 1, mit(oeffneUndPlane = { throw geworfen }))
        assertEquals("wirft CF-Alarm oeffnen", 1, mit(oeffneUndPlane = { false }, oeffneCfAlarm = { throw geworfen }))
        assertEquals(
            "wirft das Wegnehmen im Rueckfall",
            1,
            mit(oeffneUndPlane = { false }, nimmErinnerungWeg = { throw geworfen })
        )
    }

    @Test
    fun `ein Fehler beim Wegnehmen im Rueckfall verhindert das Oeffnen von CF-Alarm nicht`() {
        val spur = Spur()

        oeffneTimeOfficeUeberErinnerung(
            oeffneUndPlane = { false },
            nimmErinnerungWeg = { throw IllegalStateException("cancel kaputt") },
            oeffneCfAlarm = { spur.merke("CF-Alarm oeffnen") },
            beende = { spur.merke("finish") }
        )

        assertEquals(listOf("CF-Alarm oeffnen", "finish"), spur.schritte)
    }

    // ---- Quelltext-Pruefungen (die Activity selbst ist ohne Robolectric nicht startbar) ----------

    private fun quelltext(relativ: String): String =
        listOf(File(relativ), File("app/$relativ")).firstOrNull { it.isFile }?.readText()
            ?: error("$relativ nicht gefunden (Arbeitsverzeichnis ${File(".").absolutePath})")

    private fun ohneKommentare(text: String): String = text.lines()
        .map { it.trim() }
        .filterNot { it.startsWith("*") || it.startsWith("//") || it.startsWith("/*") }
        .joinToString("\n")

    @Test
    fun `onCreate ruft den Ablauf, beendet mit finish und die Activity erbt von der Framework-Activity`() {
        val activity = ohneKommentare(
            quelltext("src/main/java/com/github/f1rlefanz/cf_alarmfortimeoffice/TimeOfficeOeffnenActivity.kt")
        )
        val klasse = activity.substringAfter("class TimeOfficeOeffnenActivity", "").substringBefore("\n}\n")

        assertTrue("Klasse nicht gefunden", klasse.isNotEmpty())
        assertTrue(
            "Mit Theme.Translucent.NoTitleBar darf sie nicht von AppCompatActivity erben (Absturz beim Start)",
            klasse.startsWith(" : Activity()") && !activity.contains("AppCompatActivity")
        )
        assertTrue("onCreate muss den Ablauf rufen", klasse.contains("oeffneTimeOfficeUeberErinnerung("))
        assertTrue(
            "Ohne finish bliebe eine unsichtbare Activity stehen",
            klasse.contains("beende = { finish() }")
        )
        assertTrue(
            "Der Rueckfall oeffnet CF-Alarm NUR ueber den gemeinsamen Einstieg (EinstiegIntentTest)",
            klasse.contains("startActivity(MainActivity.einstiegIntent(this))")
        )
        assertTrue(
            "Das Oeffnen laeuft ueber die gemeinsame Funktion - dieselbe wie der Status-Knopf",
            klasse.contains("TimeOfficeNachfassAbgleich.oeffneUndPlane(this)")
        )
    }

    @Test
    fun `im Manifest ist die Activity unsichtbar, intern und ohne Spur im Task-Verlauf`() {
        val manifest = quelltext("src/main/AndroidManifest.xml")
        val eintrag = manifest.substringAfter("android:name=\".TimeOfficeOeffnenActivity\"", "")
            .substringBefore("/>")

        assertTrue("Eintrag fehlt im Manifest", eintrag.isNotEmpty())
        assertTrue(eintrag.contains("android:exported=\"false\""))
        assertTrue(
            "Ein Framework-Theme ohne Oberflaeche, keine eigene Ressource",
            eintrag.contains("android:theme=\"@android:style/Theme.Translucent.NoTitleBar\"")
        )
        assertTrue(eintrag.contains("android:excludeFromRecents=\"true\""))
        assertTrue(eintrag.contains("android:noHistory=\"true\""))
        assertTrue("Eigene leere Task-Affinitaet", eintrag.contains("android:taskAffinity=\"\""))
        assertFalse(
            "Transluzent plus feste Ausrichtung stuerzt auf API 26 (minSdk) ab",
            eintrag.contains("screenOrientation")
        )
    }
}
