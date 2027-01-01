package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerVerwaltung
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.VorgangsErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.repository.interfaces.IAlarmRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * #292: das ViewModel der eigenen Wecker - „unlesbar“ und „vor der Entsperrung“ sind beim LADEN
 * etwas anderes als „keine eigenen Wecker“ (#291, Frage 3), und ein Doppeltipp legt nicht zwei an.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EigeneWeckerViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class SpeicherStore(initial: Preferences) : DataStore<Preferences> {
        private val zustand = MutableStateFlow(initial)
        override val data: Flow<Preferences> get() = zustand
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(zustand.value).also { zustand.value = it }
    }

    /** Der ECHTE Use-Case auf dem echten Store - der Ladeweg, den die App nimmt. */
    private fun echteVerwaltung(prefs: Preferences, entsperrt: Boolean = true): EigeneWeckerVerwaltung =
        EigeneWeckerUseCase(
            store = EigeneWeckerStore(SpeicherStore(prefs)) { entsperrt },
            abgleicher = EigeneWeckerAbgleicher.KEINER,
            alarmRepository = mock<IAlarmRepository>(),
            pausiert = { false },
            automatikAn = { true },
            vorausschauTage = { 7 },
            skipStatus = { null }
        )

    @Test
    fun `Laden unterscheidet unlesbar und vor der Entsperrung von keinen eigenen Weckern`() = runTest(dispatcher) {
        val unlesbar = EigeneWeckerViewModel(
            echteVerwaltung(preferencesOf(EigeneWeckerStore.KEY to "[{\"id\": kaputt"))
        )
        val gesperrt = EigeneWeckerViewModel(echteVerwaltung(emptyPreferences(), entsperrt = false))
        val leer = EigeneWeckerViewModel(echteVerwaltung(emptyPreferences()))
        assertEquals(EigeneWeckerListe.Laedt, leer.uiState.value.liste)

        advanceUntilIdle()

        assertTrue(
            "unlesbar, nicht leer: ${unlesbar.uiState.value.liste}",
            unlesbar.uiState.value.liste is EigeneWeckerListe.Unlesbar
        )
        assertEquals(EigeneWeckerListe.VorDerEntsperrung, gesperrt.uiState.value.liste)
        assertEquals(EigeneWeckerListe.Geladen(emptyList()), leer.uiState.value.liste)
    }

    private class Verwaltung : EigeneWeckerVerwaltung {
        val angelegt = mutableListOf<EigenerWecker>()
        var tor = CompletableDeferred<VorgangsErgebnis>()
        override suspend fun lesen(): Result<List<EigenerWecker>> = Result.success(angelegt.toList())
        override suspend fun anlegen(entwurf: EigenerWecker): VorgangsErgebnis {
            angelegt += entwurf
            return tor.await()
        }
        override suspend fun aendern(wecker: EigenerWecker) = tor.await()
        override suspend fun aktivSetzen(id: String, aktiv: Boolean) = tor.await()
        override suspend fun loeschen(id: String) = tor.await()
    }

    private val entwurf = EigenerWecker(
        id = "", weckzeit = LocalTime.of(6, 0), wochentage = setOf(DayOfWeek.MONDAY)
    )

    @Test
    fun `ein Doppeltipp legt nicht zwei an, und der Fehler ist danach sichtbar`() = runTest(dispatcher) {
        val verwaltung = Verwaltung()
        val vm = EigeneWeckerViewModel(verwaltung)
        advanceUntilIdle()

        assertTrue(vm.anlegen(entwurf))
        assertFalse("zweiter Tipp abgewiesen", vm.anlegen(entwurf))
        assertFalse("auch ein anderer Vorgang wartet nicht still", vm.loeschen("x"))
        assertTrue(vm.uiState.value.vorgangLaeuft)
        advanceUntilIdle()
        assertFalse("waehrend des Vorgangs kein zweiter", vm.anlegen(entwurf))
        assertEquals(1, verwaltung.angelegt.size)

        verwaltung.tor.complete(VorgangsErgebnis.Fehler("nicht gestellt"))
        advanceUntilIdle()

        val stand = vm.uiState.value
        assertFalse(stand.vorgangLaeuft)
        assertEquals("nicht gestellt", stand.fehler)
        assertEquals("nach dem Vorgang neu geladen", EigeneWeckerListe.Geladen(verwaltung.angelegt.toList()), stand.liste)

        // Die Sperre ist wieder frei.
        verwaltung.tor = CompletableDeferred(VorgangsErgebnis.Erledigt(hinweis = "spaeter"))
        assertTrue(vm.anlegen(entwurf))
        advanceUntilIdle()
        assertEquals(2, verwaltung.angelegt.size)
        assertEquals(null, vm.uiState.value.fehler)
        assertEquals("spaeter", vm.uiState.value.hinweis)
    }
}
