package com.github.f1rlefanz.cf_alarmfortimeoffice.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerNichtEntsperrt
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.EigeneWeckerVerwaltung
import com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker.VorgangsErgebnis
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * Die Liste der eigenen Wecker, wie die Anzeige sie kennt. **Unlesbar ist nicht leer** (#291,
 * Frage 3): in [Unlesbar] und [VorDerEntsperrung] ist der Abgleich angehalten
 * (`AbgleichErgebnis.Ausgesetzt`) - eine leere Liste dort hiesse „keine eigenen Wecker“, waehrend
 * gespeicherte Wecker nicht gestellt werden. #295 zeigt diese Zustaende an.
 */
sealed interface EigeneWeckerListe {
    data object Laedt : EigeneWeckerListe

    @Immutable
    data class Geladen(val wecker: List<EigenerWecker>) : EigeneWeckerListe

    /** Vor der ersten Entsperrung: der Bestand ist noch nicht lesbar. */
    data object VorDerEntsperrung : EigeneWeckerListe

    /** Der gespeicherte Bestand ist unlesbar; [grund] fuer Diagnose und Anzeige. */
    data class Unlesbar(val grund: String) : EigeneWeckerListe
}

/**
 * @property vorgangLaeuft ein Anlegen/Aendern/Loeschen laeuft - die Knoepfe sind gesperrt.
 * @property fehler sichtbarer Fehler des letzten Vorgangs (Grund und Weg zurueck).
 * @property hinweis z. B. „gestellt wird, sobald die Master-Pause endet“.
 */
@Immutable
data class EigeneWeckerUiState(
    val liste: EigeneWeckerListe = EigeneWeckerListe.Laedt,
    val vorgangLaeuft: Boolean = false,
    val fehler: String? = null,
    val hinweis: String? = null
)

/**
 * Umbau Etappe 6 (#292): Liste, Fehler und Ladezustand der eigenen Wecker. Die Vorgaenge selbst
 * (Store, Abgleich, Ruecknahmen) liegen in `EigeneWeckerUseCase`; `AlarmViewModel` bleibt unberuehrt.
 *
 * **Die Doppeltipp-Sperre liegt HIER** ([vorgangAktiv]): beansprucht, bevor irgendetwas suspendiert,
 * freigegeben im `finally`. Die Sperre des Use-Case reiht nur ein - ohne diese hier legte ein
 * Doppeltipp zwei Wecker an. Ein abgewiesener Aufruf liefert `false`.
 *
 * Nach jedem Vorgang wird neu geladen, auch nach einem Fehler: angezeigt wird, was gespeichert ist.
 */
@HiltViewModel
class EigeneWeckerViewModel @Inject constructor(
    private val verwaltung: EigeneWeckerVerwaltung
) : ViewModel() {

    private val _uiState = MutableStateFlow(EigeneWeckerUiState())
    val uiState: StateFlow<EigeneWeckerUiState> = _uiState.asStateFlow()

    private val vorgangAktiv = AtomicBoolean(false)

    /** Ein langsamer alter Ladevorgang ueberschreibt kein neueres Ergebnis. */
    private val ladeGeneration = AtomicInteger(0)

    init {
        laden()
    }

    fun laden() {
        viewModelScope.launch { ladeUndZeige() }
    }

    fun anlegen(entwurf: EigenerWecker): Boolean = starte("anlegen") { verwaltung.anlegen(entwurf) }

    fun aendern(wecker: EigenerWecker): Boolean = starte("aendern") { verwaltung.aendern(wecker) }

    fun aktivSetzen(id: String, aktiv: Boolean): Boolean =
        starte(if (aktiv) "einschalten" else "ausschalten") { verwaltung.aktivSetzen(id, aktiv) }

    fun loeschen(id: String): Boolean = starte("loeschen") { verwaltung.loeschen(id) }

    fun meldungGesehen() {
        _uiState.update { it.copy(fehler = null, hinweis = null) }
    }

    private fun starte(name: String, vorgang: suspend () -> VorgangsErgebnis): Boolean {
        if (!vorgangAktiv.compareAndSet(false, true)) {
            Logger.d(LogTags.ALARM, "Eigene Wecker: $name verworfen - ein Vorgang laeuft noch")
            return false
        }
        _uiState.update { it.copy(vorgangLaeuft = true, fehler = null, hinweis = null) }
        viewModelScope.launch {
            try {
                when (val ergebnis = vorgang()) {
                    is VorgangsErgebnis.Erledigt -> _uiState.update { it.copy(hinweis = ergebnis.hinweis) }
                    is VorgangsErgebnis.Fehler -> _uiState.update { it.copy(fehler = ergebnis.meldung) }
                }
                ladeUndZeige()
            } finally {
                vorgangAktiv.set(false)
                _uiState.update { it.copy(vorgangLaeuft = false) }
            }
        }
        return true
    }

    private suspend fun ladeUndZeige() {
        val generation = ladeGeneration.incrementAndGet()
        val liste = verwaltung.lesen().fold(
            onSuccess = { EigeneWeckerListe.Geladen(it) },
            onFailure = { fehler ->
                if (fehler is EigeneWeckerNichtEntsperrt) {
                    EigeneWeckerListe.VorDerEntsperrung
                } else {
                    Logger.w(LogTags.ALARM, "⚠️ Eigene Wecker: Liste unlesbar - angezeigt als unlesbar, nicht als leer", fehler)
                    EigeneWeckerListe.Unlesbar(fehler.message ?: fehler.javaClass.simpleName)
                }
            }
        )
        if (generation == ladeGeneration.get()) _uiState.update { it.copy(liste = liste) }
    }
}
