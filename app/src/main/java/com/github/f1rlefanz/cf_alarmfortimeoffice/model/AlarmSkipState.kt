package com.github.f1rlefanz.cf_alarmfortimeoffice.model

/**
 * Data class representing the current alarm skip state.
 * Used for persisting and tracking which alarm should be skipped.
 */
data class AlarmSkipState(
    val isNextAlarmSkipped: Boolean = false,
    val skippedAlarmId: Int? = null,
    // Urspruengliche triggerTime des uebersprungenen Alarms. Basis fuer clearExpiredSkip():
    // sobald dieser Zeitpunkt verstrichen ist, hat der Skip seinen Zweck erfuellt und das Flag
    // wird automatisch zurueckgesetzt - unabhaengig davon, ob der zugehoerige System-Alarm je
    // feuert (er wird beim Ueberspringen sofort geloescht, siehe AlarmSkipUseCase.skipNextAlarm).
    val skippedAlarmTriggerTime: Long = 0L,
    /**
     * Vollstaendiger Schnappschuss des uebersprungenen Weckers als JSON - NUR bei einem MANUELL
     * gestellten Wecker gesetzt, sonst null.
     *
     * Warum: Ueberspringen loescht den Alarm hart (System-Alarm gecancelt, Eintrag geloescht), und
     * dabei muss es bleiben - der Rest der App verlaesst sich an mehreren Stellen darauf, dass ein
     * uebersprungener Alarm WEG ist (Direct-Boot-Spiegel, Hue-Tagesplanung). Ein kalenderbasierter
     * Wecker entsteht beim "Aufheben" aus dem Kalenderstand neu; ein manueller hat keine solche
     * Quelle - fuer ihn ist dieser Schnappschuss die einzige Moeglichkeit, das versprochene
     * "Aufheben" einzuloesen.
     *
     * Format: `AlarmInfoData` (kotlinx.serialization), dasselbe wie im Alarm-Bestand - siehe
     * `ManualAlarmSnapshot`.
     */
    val skippedManualAlarm: String? = null,
    /**
     * Hatte der uebersprungene Wecker KEINEN Termin (`AlarmInfo.eventId` leer)? Das trifft einen
     * eigenen Wecker (`eigen_…`), einen manuellen (`manual_…`) und jeden anderen mit leerer
     * `eventId`. Ein Wecker an einem Tag ohne Kalendereintrag (`ohne-eintrag:<Datum>`) traegt
     * dagegen eine Kennung und behaelt den Weckzeit-Anker.
     *
     * Warum (#309): Das Weckzeit-Kriterium von [trifftUebersprungenenWecker] gibt es wegen der
     * Kennungsrotation des Kalender-Feeds. Ein Wecker ohne Termin rotiert nicht, seine id ist
     * stabil. Die Ausnahme hing bis dahin allein an [skippedManualAlarm], und den Schnappschuss hat
     * nur der manuelle Wecker. Nach „Nicht wecken“ auf einem eigenen Wecker galt deshalb jeder
     * Kalender-Wecker mit derselben Weckzeit als uebersprungen: Gate und Backstop stellten den
     * Dienst-Wecker nicht.
     *
     * Gesetzt in `AlarmSkipUseCase.skipNextAlarm` aus `eventId.isEmpty()`, fuer jede Wecker-Art
     * und bewusst nicht ueber ein Praefix. Ein Alt-Skip ohne den Schluessel liest sich als
     * `false`; dort traegt weiter [skippedManualAlarm] die Ausnahme, siehe
     * [uebersprungenerOhneTermin].
     */
    val skippedAlarmOhneTermin: Boolean = false
) {
    /**
     * Die Ausnahme vom Weckzeit-Kriterium, wie Gate, Backstop UND Tagesliste sie lesen: das
     * Merkmal [skippedAlarmOhneTermin] ODER ein Schnappschuss eines manuellen Weckers. Der zweite
     * Teil deckt Alt-Skips von vor #309 ab, die den neuen Schluessel nicht haben.
     */
    val uebersprungenerOhneTermin: Boolean
        get() = skippedAlarmOhneTermin || skippedManualAlarm != null
}

/**
 * Ist [alarm] der uebersprungene Wecker? Die EINE Regel fuer das Sync-Gate, den Backstop in
 * `scheduleSystemAlarm` (beide ueber `AlarmUseCase.istUebersprungen`) und die Tagesliste
 * (`baueWeckerTage`). Laufen sie auseinander, zeigt die Liste „weckt diesmal nicht“ fuer einen
 * Wecker, der klingelt, oder „Weckt“ fuer einen, der stumm bleibt.
 *
 * Den Merker selbst (gesetzt, abgelaufen) prueft der Aufrufer; hier geht es nur um die Zuordnung.
 *
 *  (a) gleiche `AlarmInfo.id`.
 *  (b) gleicher WECKZEITPUNKT, aber nur, wenn BEIDE Seiten einen Termin haben: der gepruefte
 *      Alarm (`eventId`) und der uebersprungene ([uebersprungenerOhneTermin] = `false`). Das
 *      Kriterium faengt die Kennungsrotation des Feeds ab, und die betrifft nur Kalender-Wecker.
 *      Ein von Hand gestellter oder eigener Wecker zur selben Minute wird durch das Ueberspringen
 *      einer Schicht nicht stumm, und eine Schicht nicht durch das Ueberspringen eines solchen
 *      Weckers. Beide liegen auf vollen Minuten, die Kollision ist keine Exotik.
 */
internal fun trifftUebersprungenenWecker(
    uebersprungeneId: Int?,
    uebersprungeneWeckzeit: Long?,
    uebersprungenerOhneTermin: Boolean,
    alarm: AlarmInfo
): Boolean {
    if (uebersprungeneId != null && uebersprungeneId == alarm.id) return true
    return alarm.eventId.isNotEmpty() &&
        !uebersprungenerOhneTermin &&
        uebersprungeneWeckzeit != null &&
        uebersprungeneWeckzeit > 0L &&
        uebersprungeneWeckzeit == alarm.triggerTime
}
