package com.github.f1rlefanz.cf_alarmfortimeoffice.eigenewecker

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.f1rlefanz.cf_alarmfortimeoffice.di.qualifiers.MainDataStore
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigeneWeckerFormat
import com.github.f1rlefanz.cf_alarmfortimeoffice.model.EigenerWecker
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.LogTags
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.Logger
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.NutzerEntsperrung
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Vor der ersten Entsperrung: der Bestand ist nicht lesbar - KEINE Aussage „leer“. */
class EigeneWeckerNichtEntsperrt :
    IllegalStateException("Eigene Wecker: Geraet noch nicht entsperrt, Bestand nicht lesbar")

/** Der gespeicherte Bestand ist unlesbar oder unzulaessig; [cause] nennt den Grund. */
class EigeneWeckerUnlesbar(grund: String, cause: Throwable? = null) :
    IllegalStateException("Eigene Wecker unlesbar: $grund", cause)

/**
 * Die Liste der eigenen Wecker (#286) unter dem Schluessel `eigene_wecker` im settings-Store.
 *
 * DREI ZUSAGEN, an denen der spaetere Abgleich (#291) haengt - er stellt und raeumt Wecker nach
 * dieser Liste:
 * 1. **Lesen liefert `Result`, und jeder Zweifel ist ein Fehler, nie die leere Liste.** Ein
 *    Lesefehler, ein falsch typisierter Wert oder ein einzelner unlesbarer Eintrag
 *    ([EigeneWeckerFormat]) ergibt [EigeneWeckerUnlesbar]. Leer heisst nur: der Schluessel fehlt.
 * 2. **Vor der ersten Entsperrung wird der Store NICHT angefasst** ([EigeneWeckerNichtEntsperrt]).
 *    Ein CE-Read dort wirft nicht, er liefert still leere Preferences - und DataStore haelt dieses
 *    Leer fuer den GANZEN `@MainDataStore` im Prozess (Skill cfalarm-persistenz-und-auth, gemessen
 *    01.10.2026). Deshalb wird VOR jedem Zugriff gefragt, beim Lesen wie beim Schreiben; ein
 *    Schreiben auf das Leer haette ausserdem den echten Bestand ueberschrieben.
 * 3. **Schreiben ist eine Transaktion ueber `edit`** und liest den Bestand darin STRENG. Ist er
 *    unlesbar, wird nichts geschrieben - sonst wuerde aus „nicht lesbar“ beim naechsten Speichern
 *    „nur noch dieser eine Wecker“.
 *
 * Der interne Konstruktor nimmt Speicher und Entsperr-Abfrage herein (testbar auf der JVM), Hilt
 * nimmt den mit dem `Context` - dasselbe Muster wie `ShiftConfigRepository`. Der Konstruktor fasst
 * nichts an (Application-Graph, Direct Boot).
 *
 * Wer eine Aenderung sehen will, beobachtet [aenderungen] (#317) und liest dann ueber [lesen] -
 * bewusst KEIN Flow auf `dataStore.data` (Zusage 2).
 */
@Singleton
class EigeneWeckerStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val entsperrt: () -> Boolean
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @MainDataStore dataStore: DataStore<Preferences>
    ) : this(dataStore, { NutzerEntsperrung.istEntsperrt(context, LogTags.DATASTORE) })

    private val _aenderungen = MutableStateFlow(0)

    /**
     * Signal „der Store hat sich geaendert“ (#317): zaehlt nach jedem ERFOLGREICHEN Schreiben ueber
     * diesen Store hoch - nicht bei einem Fehler, nicht vor der Entsperrung, nie beim Lesen. Der Wert
     * selbst bedeutet nichts, nur sein Wechsel; den Inhalt liefert weiter nur [lesen] (STRIKT). Er lebt
     * im Speicher dieser `@Singleton`-Instanz und fasst den DataStore nicht an.
     *
     * GRENZE: wer den Schluessel am Store vorbei schreibt (Konfigurations-Import, Android-Backup), loest
     * das Signal nicht aus.
     */
    val aenderungen: StateFlow<Int> = _aenderungen.asStateFlow()

    /** Die Liste, oder ein Fehler - nie still leer (siehe Klasse). */
    suspend fun lesen(): Result<List<EigenerWecker>> = ausfuehren("lesen") {
        bestand(dataStore.data.first())
    }

    /** Haengt [wecker] an. Eine schon vergebene Kennung ist ein Fehler, kein Ueberschreiben. */
    suspend fun hinzufuegen(wecker: EigenerWecker): Result<Unit> = aendereListe("hinzufuegen") { liste ->
        require(liste.none { it.id == wecker.id }) { "Kennung ${wecker.id} ist schon vergeben" }
        liste + wecker
    }

    /** Ersetzt den Wecker mit derselben Kennung an seiner Stelle. Unbekannte Kennung = Fehler. */
    suspend fun aendern(wecker: EigenerWecker): Result<Unit> = aendereListe("aendern") { liste ->
        require(liste.any { it.id == wecker.id }) { "Kein eigener Wecker mit Kennung ${wecker.id}" }
        liste.map { if (it.id == wecker.id) wecker else it }
    }

    /** Entfernt den Wecker mit [id]; eine unbekannte Kennung aendert nichts. */
    suspend fun entfernen(id: String): Result<Unit> = aendereListe("entfernen") { liste ->
        liste.filterNot { it.id == id }
    }

    private suspend fun aendereListe(
        anlass: String,
        aenderung: (List<EigenerWecker>) -> List<EigenerWecker>
    ): Result<Unit> = ausfuehren(anlass) {
        dataStore.edit { prefs -> schreibe(prefs, aenderung(bestand(prefs))) }
        // Erst NACH dem erfolgreichen `edit`: wirft es (unlesbar, `require`, IO), kommt niemand hierher.
        _aenderungen.update { it + 1 }
        Logger.d(LogTags.DATASTORE, "Eigene Wecker: $anlass gespeichert")
    }

    /**
     * Gemeinsamer Rahmen: Entsperr-Frage VOR jedem Zugriff, `CancellationException` weiter, alles
     * andere als `Result.failure` (auch `ClassCastException`, `IOException`, `DateTimeParseException`).
     */
    private suspend fun <T> ausfuehren(anlass: String, block: suspend () -> T): Result<T> {
        if (!entsperrt()) {
            Logger.w(LogTags.DATASTORE, "⚠️ Eigene Wecker: $anlass vor der Entsperrung - Store nicht angefasst")
            return Result.failure(EigeneWeckerNichtEntsperrt())
        }
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(LogTags.DATASTORE, "⚠️ Eigene Wecker: $anlass fehlgeschlagen", e)
            Result.failure(e)
        }
    }

    /** Streng: fehlender Schluessel = leer, alles andere Unlesbare = [EigeneWeckerUnlesbar]. */
    private fun bestand(prefs: Preferences): List<EigenerWecker> {
        val roh = prefs.asMap()[KEY] ?: return emptyList()
        if (roh !is String) throw EigeneWeckerUnlesbar("Wert ist kein Text (${roh::class.simpleName})")
        return try {
            EigeneWeckerFormat.lese(roh)
        } catch (e: IllegalArgumentException) {
            throw EigeneWeckerUnlesbar(e.message ?: "Format", e)
        }
    }

    private fun schreibe(prefs: MutablePreferences, liste: List<EigenerWecker>) {
        prefs[KEY] = EigeneWeckerFormat.schreibe(liste)
    }

    companion object {
        /**
         * Als Literal deklariert, damit die Export-Inventur ihn findet
         * (`Pruefrunde6BackupSchluesselInventurTest`); dort ist er als exportiert gefuehrt.
         */
        val KEY: Preferences.Key<String> = stringPreferencesKey("eigene_wecker")
    }
}
