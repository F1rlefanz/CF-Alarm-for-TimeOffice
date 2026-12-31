package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.eigenerwecker

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimCorrectionNotifier
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimScheduleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.keineFreienTage
import com.github.f1rlefanz.cf_alarmfortimeoffice.masterpause.MasterPausePrefs
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.AlarmInfo
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmen
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypNichtStoeren
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IShiftConfigRepository
import com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.tageslicht.TageslichtQuelle
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterAbbildung
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimFensterForm
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimWann
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenAbschnittLogik
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenKartenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.DimmenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenKartenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.typ.NichtStoerenTexte
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerListe
import com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel.EigeneWeckerUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Umbau #296 (SPEC E6, E7, E12; BILDSCHIRME B4s): die Seite eines eigenen Weckers.
 *
 * Die Composable laesst sich in diesem Modul nicht rendern; was sie ZEIGT, steht als Konstante bzw. reine Funktion
 * in [EigenerWeckerSeiteLogik], und genau diese liest die Seite (und nichts daneben). Die Texte sind deshalb
 * hier festgehalten, und die Wirkung der angebotenen Fenster wird gegen die ECHTE Laufzeit gemessen.
 */
class EigenerWeckerSeiteTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val id = "11111111-2222-4333-8444-555555555555"
    private val jetzt = LocalDateTime.of(2027, 1, 4, 12, 0)

    private fun wecker(
        dimmen: TypDimmen = TypDimmen(),
        nichtStoeren: TypNichtStoeren = TypNichtStoeren()
    ) = EigenerWecker(
        id = id,
        name = "Training",
        weckzeit = LocalTime.of(6, 30),
        wochentage = setOf(DayOfWeek.TUESDAY),
        aktiv = true,
        dimmen = dimmen,
        nichtStoeren = nichtStoeren
    )

    // ---- Was die Seite anbietet (Abnahme: „Wann“ ohne „Nach dem Dienst“, „Nicht stören“ ohne Eintrag) ----

    @Test
    fun `Wann bietet nur Nacht davor und Abend danach an - nie Nach dem Dienst`() {
        assertEquals(
            listOf(DimWann.NACHT_DAVOR, DimWann.ABEND_DANACH),
            EigenerWeckerSeiteLogik.ERLAUBTE_WANN
        )
        assertFalse(DimWann.NACH_DEM_DIENST in EigenerWeckerSeiteLogik.ERLAUBTE_WANN)
    }

    @Test
    fun `Nicht stoeren zeigt weder Waehrend des Kalendereintrags noch Blocktage - Schon beim Wecker enden bleibt`() {
        assertFalse(EigenerWeckerSeiteLogik.MIT_EINTRAG)
        assertFalse(EigenerWeckerSeiteLogik.MIT_BLOCKTAGEN)
        assertTrue(EigenerWeckerSeiteLogik.WECKER_AN)
        assertTrue(DimFensterAbbildung.zeigeBeimWecker(DimWann.NACHT_DAVOR, EigenerWeckerSeiteLogik.WECKER_AN))
    }

    @Test
    fun `die Typ-Seite behaelt ihre Texte wortgleich - die Ueberladungen leiten nur weiter`() {
        assertEquals(DimmenTexte.AN_HINWEIS, DimmenKartenTexte.TYP.anHinweis)
        assertEquals(DimmenTexte.AUS_HINWEIS, DimmenKartenTexte.TYP.ausHinweis)
        assertEquals(DimmenTexte.KEIN_FENSTER, DimmenKartenTexte.TYP.keinFenster)
        assertEquals(NichtStoerenTexte.GEDIMMT_HINWEIS, NichtStoerenKartenTexte.TYP.gedimmtHinweis)
        assertEquals(NichtStoerenTexte.GEDIMMT_OHNE_FENSTER, NichtStoerenKartenTexte.TYP.gedimmtOhneFenster)
    }

    @Test
    fun `die Saetze der Seite sprechen vom Wecker, nie vom Typ - und versprechen keine Unterdrueckung`() {
        val saetze = listOf(
            EigenerWeckerSeiteTexte.DIMMEN.anHinweis,
            EigenerWeckerSeiteTexte.DIMMEN.ausHinweis,
            EigenerWeckerSeiteTexte.DIMMEN.keinFenster,
            EigenerWeckerSeiteTexte.NICHT_STOEREN.gedimmtOhneFenster
        )
        saetze.forEach { assertFalse("„$it“ spricht von einem Typ", it.contains("Typ")) }
        // Ein Typ ohne Fenster unterdrueckt den Tag; ein eigener Wecker aendert dann nichts (TypDimmQuelle, #293).
        assertFalse(EigenerWeckerSeiteTexte.DIMMEN.keinFenster.contains("An diesen Tagen wird nicht gedimmt"))
        assertTrue(EigenerWeckerSeiteTexte.DIMMEN.keinFenster.contains("ändert er dann nichts"))
    }

    // ---- Speichern: `aendern` bekommt den Entwurf, angewendet auf den gespeicherten Wecker ----

    @Test
    fun `Speichern ruft aendern mit dem Entwurf - Kennung, aktiv, Licht und die verdeckten DND-Felder bleiben`() = runTest {
        val gespeichert = wecker(
            dimmen = TypDimmen(),
            nichtStoeren = TypNichtStoeren(waehrendEintrag = true, endetSpaetestensGespeichert = 300)
        ).copy(aktiv = false)
        val ausgang = EigenerWeckerEntwurf.aus(gespeichert, jetzt)
        val entwurf = ausgang.copy(
            kopf = ausgang.kopf.copy(name = "Frueh", minuten = 5 * 60 + 15, stumm = true),
            dimmen = DimmenAbschnittLogik.fensterDazu(ausgang.dimmen, EigenerWeckerSeiteLogik.WECKER_AN),
            nichtStoeren = ausgang.nichtStoeren.copy(solangeGedimmt = true)
        )
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        var empfangen: EigenerWecker? = null

        val ergebnis = EigenerWeckerSeiteLogik.speichern(gespeichert, entwurf, zustand) { w ->
            empfangen = w
            true
        }

        assertEquals(SeitenAusgang.Erledigt(hinweis = null), ergebnis)
        val w = checkNotNull(empfangen)
        assertEquals("Frueh", w.name)
        assertEquals(LocalTime.of(5, 15), w.weckzeit)
        assertTrue(w.stumm)
        assertEquals(1, w.dimmen.fenster.size)
        assertTrue(w.nichtStoeren.solangeGedimmt)
        // Unberuehrt: Kennung, aktiv, Licht und alles, was die Seite nicht zeigt.
        assertEquals(id, w.id)
        assertFalse(w.aktiv)
        assertEquals(gespeichert.licht, w.licht)
        assertTrue(w.nichtStoeren.waehrendEintrag)
        assertEquals(gespeichert.nichtStoeren.endetSpaetestensMinuten, w.nichtStoeren.endetSpaetestensMinuten)
        assertEquals(gespeichert.wochentage, w.wochentage)
        assertNull(w.datum)
    }

    @Test
    fun `Speichern wartet den Vorgang ab - ein Fehler kommt als Fehler, ein Hinweis als Hinweis, ein abgewiesener Aufruf als abgewiesen`() = runTest {
        val gespeichert = wecker()
        val entwurf = EigenerWeckerEntwurf.aus(gespeichert, jetzt)

        fun lauf(ende: (EigeneWeckerUiState) -> EigeneWeckerUiState, startet: Boolean = true) = runBlocking {
            val zustand = MutableStateFlow(EigeneWeckerUiState())
            EigenerWeckerSeiteLogik.speichern(gespeichert, entwurf, zustand) {
                if (startet) zustand.value = ende(zustand.value)
                startet
            }
        }

        assertEquals(
            SeitenAusgang.Fehler("kaputt"),
            lauf({ it.copy(vorgangLaeuft = false, fehler = "kaputt") })
        )
        assertEquals(
            SeitenAusgang.Erledigt("gestellt, sobald die Pause endet"),
            lauf({ it.copy(vorgangLaeuft = false, hinweis = "gestellt, sobald die Pause endet") })
        )
        assertEquals(SeitenAusgang.Abgewiesen, lauf({ it }, startet = false))

        // Und ein Vorgang, der erst spaeter endet, wird abgewartet - nicht der Zustand VOR dem Ende gelesen.
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        val spaet = EigenerWeckerSeiteLogik.speichern(gespeichert, entwurf, zustand) {
            zustand.value = zustand.value.copy(vorgangLaeuft = true)
            launch { zustand.value = zustand.value.copy(vorgangLaeuft = false, fehler = "spaet") }
            true
        }
        assertEquals(SeitenAusgang.Fehler("spaet"), spaet)
    }

    @Test
    fun `nur ein gelungener Vorgang verlaesst die Seite - ein Fehler und ein abgewiesener Aufruf halten sie`() {
        assertTrue(EigenerWeckerSeiteLogik.verlaesstSeite(SeitenAusgang.Erledigt(hinweis = null)))
        assertTrue(EigenerWeckerSeiteLogik.verlaesstSeite(SeitenAusgang.Erledigt(hinweis = "gestellt, sobald die Pause endet")))
        assertFalse(EigenerWeckerSeiteLogik.verlaesstSeite(SeitenAusgang.Fehler("kaputt")))
        assertFalse(EigenerWeckerSeiteLogik.verlaesstSeite(SeitenAusgang.Abgewiesen))
    }

    @Test
    fun `Loeschen ruft loeschen mit der Kennung und wartet das Ende ab`() = runTest {
        val zustand = MutableStateFlow(EigeneWeckerUiState())
        var gesehen: String? = null

        val ergebnis = EigenerWeckerSeiteLogik.loeschen(id, zustand) { weckerId ->
            gesehen = weckerId
            zustand.value = zustand.value.copy(vorgangLaeuft = true)
            launch { zustand.value = zustand.value.copy(vorgangLaeuft = false, fehler = "nicht geloescht") }
            true
        }

        assertEquals(id, gesehen)
        assertEquals(SeitenAusgang.Fehler("nicht geloescht"), ergebnis)
        assertFalse(EigenerWeckerSeiteLogik.verlaesstSeite(ergebnis))
        assertEquals(SeitenAusgang.Abgewiesen, EigenerWeckerSeiteLogik.loeschen(id, zustand) { false })
    }

    @Test
    fun `ein unveraenderter Entwurf ist keine Aenderung - wiederkehrend ohne Wochentag ist nicht speicherbar`() {
        val gespeichert = wecker()
        val entwurf = EigenerWeckerEntwurf.aus(gespeichert, jetzt)
        assertFalse(EigenerWeckerSeiteLogik.hatAenderungen(entwurf, EigenerWeckerEntwurf.aus(gespeichert, jetzt)))
        val anders = entwurf.copy(kopf = entwurf.kopf.copy(stumm = true))
        assertTrue(EigenerWeckerSeiteLogik.hatAenderungen(entwurf, anders))

        assertTrue(EigenerWeckerSeiteLogik.speicherbar(entwurf))
        val ohneTag = entwurf.copy(kopf = entwurf.kopf.copy(wochentage = emptySet()))
        assertFalse(EigenerWeckerSeiteLogik.speicherbar(ohneTag))
    }

    @Test
    fun `der Entwurf ueberlebt Drehen - und ein unlesbarer Rest faellt weg statt halb zu gelten`() {
        val gespeichert = wecker(dimmen = TypDimmen().mitFenster(listOf(DimmenAbschnittLogik.neuesFenster(true))))
        val entwurf = EigenerWeckerEntwurf.aus(gespeichert, jetzt)
        val liste = entwurf.alsSpeicherListe()
        assertEquals(entwurf, EigenerWeckerEntwurf.ausSpeicherListe(liste))

        val kaputt = liste.take(6) + "{kein json"
        assertNull(EigenerWeckerEntwurf.ausSpeicherListe(kaputt))
        assertNull(EigenerWeckerEntwurf.ausSpeicherListe(liste.take(6)))
    }

    // ---- Was die Seite zeigt, solange der Wecker nicht da ist ----

    @Test
    fun `die Seite unterscheidet laedt, vor der Entsperrung, unlesbar, verschwunden und da`() {
        assertEquals(SeitenStand.Laedt, EigenerWeckerSeiteLogik.stand(EigeneWeckerListe.Laedt, id))
        assertEquals(SeitenStand.VorDerEntsperrung, EigenerWeckerSeiteLogik.stand(EigeneWeckerListe.VorDerEntsperrung, id))
        assertEquals(SeitenStand.Unlesbar, EigenerWeckerSeiteLogik.stand(EigeneWeckerListe.Unlesbar("x"), id))
        assertEquals(SeitenStand.Verschwunden, EigenerWeckerSeiteLogik.stand(EigeneWeckerListe.Geladen(emptyList()), id))
        val da = wecker()
        assertEquals(SeitenStand.Da(da), EigenerWeckerSeiteLogik.stand(EigeneWeckerListe.Geladen(listOf(da)), id))
    }

    // ---- Textwahrheit gegen die Laufzeit: jedes angebotene „Wann“ dimmt wirklich ----

    private class SpeicherStore(initial: Preferences) : DataStore<Preferences> {
        private val zustand = MutableStateFlow(initial)
        override val data: Flow<Preferences> get() = zustand
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(zustand.value).also { zustand.value = it }
    }

    private fun dimmerMit(wecker: EigenerWecker): DimScheduleUseCase {
        val repo = mock<IShiftConfigRepository>()
        val prefs = mock<DimOverlayPrefs>()
        val alarme = mock<IAlarmUseCase>()
        val spanStore = mock<ShiftSpanStore>()
        runBlocking {
            whenever(repo.getCurrentShiftConfig()).thenReturn(Result.success(ShiftConfig(definitions = emptyList())))
            whenever(prefs.warmthNow()).thenReturn(40)
            whenever(alarme.getAllAlarms()).thenReturn(Result.success(emptyList<AlarmInfo>()))
            whenever(spanStore.spansNow()).thenReturn(Result.success(emptyList()))
        }
        val store = EigeneWeckerStore(
            SpeicherStore(mutablePreferencesOf(EigeneWeckerStore.KEY to EigeneWeckerFormat.schreibe(listOf(wecker)))),
            { true }
        )
        return DimScheduleUseCase(
            mock<Context>(), alarme, spanStore, keineFreienTage(), repo, prefs, mock<DimCorrectionNotifier>(),
            mock<MasterPausePrefs>(), TageslichtQuelle.OHNE, eigeneWeckerStore = store
        )
    }

    private fun dimmtMit(form: DimFensterForm): List<LongRange> = runBlocking {
        val fenster = com.github.f1rlefanz.cf_alarmfortimeoffice.model.TypDimmFenster(
            DimFensterAbbildung.zuFenster(form), staerke = form.prozent
        )
        // Ein Dienstag, mindestens zwei Tage voraus: der Dimmer blendet Verstrichenes aus.
        val wecker = wecker(dimmen = TypDimmen().mitFenster(listOf(fenster)))
        val vorschau = dimmerMit(wecker).previewTimelineWithStatus()
        assertFalse(vorschau.alarmReadFailed)
        vorschau.intervals.map { it.range }
    }

    @Test
    fun `jedes angebotene Wann dimmt am eigenen Wecker - Nacht davor ueber Mitternacht, Nacht davor am Tag selbst, Abend danach`() {
        val vorabendBisWecker = DimFensterForm(DimWann.NACHT_DAVOR, 22 * 60, 8 * 60, 30, beimWecker = true)
        val vorabendFest = DimFensterForm(DimWann.NACHT_DAVOR, 22 * 60, 7 * 60, 30, beimWecker = false)
        val amTagSelbst = DimFensterForm(DimWann.NACHT_DAVOR, 4 * 60, 8 * 60, 30, beimWecker = true)
        val abendDanach = DimFensterForm(DimWann.ABEND_DANACH, 20 * 60, 23 * 60, 30, beimWecker = false)
        val abendDanachBisFrueh = DimFensterForm(DimWann.ABEND_DANACH, 20 * 60, 6 * 60, 30, beimWecker = false)

        mapOf(
            "Nacht davor, Von nach Bis, endet am Wecker" to vorabendBisWecker,
            "Nacht davor, Von nach Bis, feste Zeit" to vorabendFest,
            "Nacht davor, Von vor Bis (am Tag selbst)" to amTagSelbst,
            "Abend danach, Von vor Bis" to abendDanach,
            "Abend danach, ueber Mitternacht" to abendDanachBisFrueh
        ).forEach { (name, form) ->
            assertTrue("„$name“ dimmt am eigenen Wecker nicht - die Seite verspraeche ein Fenster, das nichts tut", dimmtMit(form).isNotEmpty())
        }
    }

    @Test
    fun `ein eigener Wecker ohne Fenster dimmt nichts`() = runTest {
        val vorschau = dimmerMit(wecker()).previewTimelineWithStatus()
        assertFalse(vorschau.alarmReadFailed)
        assertTrue(vorschau.intervals.isEmpty())
        assertNotNull(DimmenAbschnittLogik.neuesFenster(true))
    }

    // --- Der Einstieg (Betreuer-Entscheidung 2 in #296) ----------------------------------------

    /** Quelltext ohne Kommentarzeilen: sie nennen die Namen der Kette absichtlich. */
    private fun code(relativerPfad: String): String {
        val basis = listOf(File("app/src/main/java"), File("src/main/java")).firstOrNull { it.isDirectory }
            ?: error("Quellverzeichnis nicht gefunden (Arbeitsverzeichnis ${File(".").absolutePath})")
        val datei = File(basis, "com/github/f1rlefanz/cf_alarmfortimeoffice/$relativerPfad")
        require(datei.isFile) { "Quelldatei nicht gefunden: ${datei.absolutePath}" }
        return datei.readLines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
            .joinToString("\n")
    }

    /**
     * Ohne diese Kette gibt es die Seite fuer den Nutzer nicht (Regel „Funktion ohne Bedienoberflaeche“): eine
     * Compose-Oberflaeche laesst sich in diesem Modul nicht rendern, geprueft wird der Weg des Tipps von der
     * Zeile bis zur Navigation - jedes Glied einzeln, jedes mit dem Wert, den der Nutzer erwartet.
     */
    @Test
    fun `ein Tipp auf die Zeile eines eigenen Weckers erreicht die Navigation zu seiner Seite`() {
        val zeile = code("ui/screens/tabs/wecker/EigeneWeckerListe.kt")
        val tab = code("ui/screens/tabs/WeckerTabContent.kt")
        val inhalt = code("ui/screens/MainContentScreen.kt")
        val haupt = code("ui/screens/MainScreen.kt")

        // Die Zeile meldet ihre Kennung nach oben - und nur die Textspalte ist tippbar (kein Schalter, kein „Löschen“).
        assertTrue("die Zeile ruft onOeffnen mit der Kennung des Weckers", zeile.contains("onOeffnen = { onOeffnen(wecker.id) }"))
        assertTrue("die Textspalte der Zeile ist tippbar", zeile.contains(".clickable(onClickLabel = EigeneWeckerTexte.EINSTELLEN"))
        assertEquals(
            "genau EINE tippbare Flaeche je Zeile: Schalter und „Löschen“ bleiben eigene Ziele",
            1, Regex("""\.clickable\(""").findAll(zeile).count()
        )
        // Der sichtbare Hinweis steht in der Zeile - ein tippbarer Text ohne Wort waere nicht zu finden.
        assertTrue("die Zeile zeigt das Wort", zeile.contains("EigeneWeckerTexte.EINSTELLEN,"))

        assertTrue("WeckerTabContent reicht onOeffnen durch", tab.contains("onOeffnen = onEigenerWeckerOeffnen"))
        assertTrue("MainContentScreen reicht den Tipp an MainScreen", inhalt.contains("onEigenerWeckerOeffnen = onShowEigenerWecker"))
        assertTrue(
            "MainScreen oeffnet die Seite mit der Kennung und dem Tab, aus dem sie kam (Zurueck fuehrt dorthin)",
            haupt.contains("onShowEigenerWecker = { id -> navigationViewModel.navigateToEigenerWecker(id, state.selectedTab) }")
        )
    }

    @Test
    fun `der Hinweis am Schalter nennt die Faelle, in denen ein eigener Wecker nicht dimmt`() {
        // Gemessen in EigenerWeckerDimmenTest: ein ausgeschalteter Wecker nimmt nicht teil, bei zwei Eintraegen
        // am Tag gilt der, der zuerst weckt, und ein Dienst ohne Fenster schaltet das Dimmen des Tages ab.
        val text = EigenerWeckerSeiteTexte.DIMMEN.anHinweis
        assertTrue(text, text.contains("solange er eingeschaltet ist"))
        assertTrue(text, text.contains("der zuerst weckt"))
        assertTrue(text, text.contains("ein Dienst ohne Dimm-Fenster schaltet das Dimmen dieses Tages ab"))
    }
}
