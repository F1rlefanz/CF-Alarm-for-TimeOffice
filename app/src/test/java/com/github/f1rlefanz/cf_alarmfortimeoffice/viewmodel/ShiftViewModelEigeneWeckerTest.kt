package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import com.github.f1rlefanz.cf_alarmfortimeoffice.di.state.CalendarStateHolder
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.AbgleichErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerAbgleicher
import com.github.f1rlefanz.cf_alarmfortimeoffice.hue.usecase.HueRuleUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.CalendarEvent
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.ShiftConfig
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IAlarmUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.usecase.interfaces.IShiftUseCase
import com.github.f1rlefanz.cf_alarmfortimeoffice.error.ErrorHandler
import com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.ZeitkettenArmierer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import java.time.LocalDateTime

/**
 * #292 (aus #291, Frage 2): Im Zweig CONFIG-UPDATE von [ShiftViewModel] gleicht „Automatische
 * Alarme“ an die eigenen Wecker ab - NACH dem Zweig „aus“ und VOR den Abbruechen fuer eine leere
 * oder unvollstaendige Eventliste. Sonst stuenden die eigenen Wecker offline (keine oder nur eine
 * Teil-Liste) bis zur naechsten 6h-Wartung nicht.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShiftViewModelEigeneWeckerTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val anlaesse = mutableListOf<String>()
    private val abgleicher = EigeneWeckerAbgleicher { anlass ->
        anlaesse += anlass
        AbgleichErgebnis.Abgeglichen(0, 0, emptyList())
    }

    private fun event(id: String) = CalendarEvent(
        id = id,
        title = "Schicht $id",
        startTime = LocalDateTime.of(2026, 8, 20, 6, 0),
        endTime = LocalDateTime.of(2026, 8, 20, 14, 0),
        calendarId = "cal-a"
    )

    /** Wie in `ShiftViewModelSyncGateTest`, dazu der Abgleicher. */
    private fun buildViewModel(holder: CalendarStateHolder, alarmUseCase: IAlarmUseCase): ShiftViewModel {
        val shiftUseCase = mock<IShiftUseCase>()
        whenever(shiftUseCase.shiftConfig).thenReturn(flowOf(ShiftConfig()))
        shiftUseCase.stub {
            on { getCurrentShiftConfig() } doReturn Result.success(ShiftConfig())
            on { saveShiftConfig(any()) } doReturn Result.success(Unit)
            on { recognizeShiftsInEvents(any()) } doReturn Result.success(emptyList())
        }
        return ShiftViewModel(
            shiftUseCase = shiftUseCase,
            alarmUseCase = alarmUseCase,
            calendarStateHolder = holder,
            errorHandler = mock<ErrorHandler>(),
            dimRuleUseCase = dagger.Lazy { mock<DimRuleUseCase>() },
            hueRuleUseCase = dagger.Lazy { mock<HueRuleUseCase>() },
            armierer = mock<ZeitkettenArmierer>(),
            dndPrefs = dagger.Lazy { mock<com.github.f1rlefanz.cf_alarmfortimeoffice.dnd.DndPrefs>() },
            shiftSpanStore = dagger.Lazy { mock<com.github.f1rlefanz.cf_alarmfortimeoffice.shift.ShiftSpanStore>() },
            dimOverlayPrefs = dagger.Lazy { mock<com.github.f1rlefanz.cf_alarmfortimeoffice.dimmer.DimOverlayPrefs>() },
            hueConfigRepository = dagger.Lazy {
                mock<com.github.f1rlefanz.cf_alarmfortimeoffice.hue.repository.interfaces.IHueConfigRepository>()
            },
            eigeneWeckerAbgleicher = abgleicher
        )
    }

    private fun konfigurationSpeichern(holder: CalendarStateHolder, automatik: Boolean) = runTest(dispatcher) {
        val alarmUseCase = mock<IAlarmUseCase>()
        alarmUseCase.stub {
            on { deleteAllAlarms() } doReturn Result.success(Unit)
            on { syncAlarms(any(), any(), anyOrNull()) } doReturn Result.success(emptyList())
        }
        val vm = buildViewModel(holder, alarmUseCase)
        advanceUntilIdle()

        vm.updateShiftConfig(ShiftConfig(autoAlarmEnabled = automatik))
        advanceUntilIdle()
    }

    @Test
    fun `Automatik an bei unvollstaendiger Eventliste ruft den Abgleich`() {
        val holder = CalendarStateHolder()
        holder.updateEvents(listOf(event("A"), event("B")), complete = false)

        konfigurationSpeichern(holder, automatik = true)

        assertEquals(listOf("Automatik an"), anlaesse)
    }

    @Test
    fun `Automatik an ohne Termine ruft den Abgleich`() {
        konfigurationSpeichern(CalendarStateHolder(), automatik = true)

        assertEquals(listOf("Automatik an"), anlaesse)
    }

    @Test
    fun `Automatik aus ruft keinen Abgleich - der Zweig raeumt`() {
        val holder = CalendarStateHolder()
        holder.updateEvents(listOf(event("A")), complete = false)

        konfigurationSpeichern(holder, automatik = false)

        assertEquals(emptyList<String>(), anlaesse)
    }
}
