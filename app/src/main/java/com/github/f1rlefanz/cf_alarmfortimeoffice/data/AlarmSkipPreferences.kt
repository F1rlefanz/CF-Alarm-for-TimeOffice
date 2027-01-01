package com.github.f1rlefanz.cf_alarmfortimeoffice.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * DataStore preference keys for alarm skip functionality.
 * Defines the keys used to persist alarm skip state.
 */
object AlarmSkipPreferences {
    val IS_NEXT_ALARM_SKIPPED = booleanPreferencesKey("is_next_alarm_skipped")
    val SKIPPED_ALARM_ID = intPreferencesKey("skipped_alarm_id")
    /** Nur noch zum Abraeumen in `clearSkipStatus()` - bis v1.44 geschrieben, nie gelesen (#111). */
    val LEGACY_SKIP_ACTIVATED_AT = longPreferencesKey("skip_activated_at")
    /** Nur noch zum Abraeumen in `clearSkipStatus()` - bis v1.44 geschrieben, nie gelesen (#111). */
    val LEGACY_SKIP_REASON = stringPreferencesKey("skip_reason")
    val SKIPPED_ALARM_TRIGGER_TIME = longPreferencesKey("skipped_alarm_trigger_time")

    /**
     * Vollstaendiger Schnappschuss eines uebersprungenen MANUELLEN Weckers (JSON, Format
     * `AlarmInfoData` - dasselbe wie im Alarm-Bestand). Nur fuer manuelle Wecker gesetzt; ein
     * kalenderbasierter wird beim "Aufheben" aus dem Kalenderstand rekonstruiert und braucht
     * keinen.
     *
     * Liegt bewusst in DIESER Schluesselgruppe: `clearSkipStatus()` raeumt sie geschlossen ab,
     * und alle drei Enden eines Skips (aufgehoben, zeitbasiert abgelaufen, Alarm ausgeloest)
     * laufen dort hindurch. Ein eigener Merker mit eigenem Lebenszyklus waere die naechste
     * Fehlerquelle.
     */
    val SKIPPED_MANUAL_ALARM = stringPreferencesKey("skipped_manual_alarm")

    /**
     * Der uebersprungene Wecker hatte keinen Termin (`AlarmSkipState.skippedAlarmOhneTermin`, #309).
     * Nur bei `true` gespeichert, sonst entfernt - wie [SKIPPED_MANUAL_ALARM]. Ein Skip schreibt
     * ihn also immer (setzen oder entfernen), ein Rest aus einem frueheren Skip wirkt nicht nach.
     * Dieselbe Schluesselgruppe, derselbe Abraeumer (`clearSkipStatus()`).
     */
    val SKIPPED_ALARM_OHNE_TERMIN = booleanPreferencesKey("skipped_alarm_ohne_termin")
}
