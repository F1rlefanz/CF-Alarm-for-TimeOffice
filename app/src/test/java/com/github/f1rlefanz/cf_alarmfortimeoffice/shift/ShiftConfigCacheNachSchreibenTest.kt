package com.github.f1rlefanz.cf_alarmfortimeoffice.shift

import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.EchteSchichtKonfiguration
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #264: `dataStore.edit` veroeffentlicht den neuen Stand an `shiftConfig`, BEVOR der Schreiber
 * den Cache verwirft. Wer auf genau diese Emission hin `getCurrentShiftConfig()` fragt - so der
 * Beobachter fremder Aenderungen im `ShiftViewModel` -, bekam den bis zu 30 s alten Cache, hielt
 * die Emission fuer "nichts Neues" und verwarf sie. Die Typ-Seite zeigte danach eine entfernte
 * Lichtregel weiter, und "Speichern" schrieb sie mit der ganzen Konfiguration zurueck.
 */
class ShiftConfigCacheNachSchreibenTest {

    @get:Rule
    val ordner = TemporaryFolder()

    private val offen = mutableListOf<EchteSchichtKonfiguration>()

    @After
    fun aufraeumen() = offen.forEach { it.schliessen() }

    @Test
    fun `wer auf die Emission eines Schreibvorgangs hin liest bekommt den neuen Stand statt des alten Caches`() =
        runBlocking {
            val echt = EchteSchichtKonfiguration(ordner.newFolder()).also { offen += it }
            val repo = echt.repo
            repo.saveShiftConfig(ShiftConfig.getDefaultConfig()).getOrThrow()
            val alt = repo.getCurrentShiftConfig().getOrThrow() // fuellt den Cache
            val neu = alt.copy(definitions = alt.definitions.drop(1))

            val bereit = CompletableDeferred<Unit>()
            val gelesen = CompletableDeferred<ShiftConfig>()
            // Unconfined: der Beobachter laeuft im Moment der Emission, wie ein Collector, den die
            // Veroeffentlichung sofort weckt - also noch innerhalb des Schreibvorgangs.
            val beobachter = launch(Dispatchers.Unconfined) {
                repo.shiftConfig
                    .onEach { if (it == alt) bereit.complete(Unit) }
                    .first { it == neu }
                gelesen.complete(repo.getCurrentShiftConfig().getOrThrow())
            }
            withTimeout(5_000) { bereit.await() }

            // Der Weg der Lichtregeln: die Transform-Schreibstelle (#250).
            repo.updateShiftConfig { neu }.getOrThrow()

            assertEquals(
                "Nach der Emission muss der Leser den geschriebenen Stand sehen, nicht den alten Cache",
                neu,
                withTimeout(5_000) { gelesen.await() }
            )
            beobachter.cancel()
        }
}
