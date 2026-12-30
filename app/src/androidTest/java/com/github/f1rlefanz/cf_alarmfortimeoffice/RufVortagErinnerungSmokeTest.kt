package com.github.f1rlefanz.cf_alarmfortimeoffice

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.github.f1rlefanz.cf_alarmfortimeoffice.service.RufVortagErinnerung
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.TimeOfficeHealthHelper
import com.github.f1rlefanz.cf_alarmfortimeoffice.util.TimeOfficeHealthHelperEntryPoint
import dagger.hilt.android.EntryPointAccessors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Die Rufdienst-Erinnerung mit Aktions-Knopf gegen die echte Activity, den echten Kanal und die
 * echte Benachrichtigung (#275, SPEC E13).
 *
 * WARUM AM GERAET: Die JVM-Tests belegen die Naehte (`TimeOfficeOeffnenActivityTest`) und die
 * Verdrahtung (`RufVortagErinnerungTest`). Ob die Trampolin-Activity mit ihrem Framework-Theme
 * wirklich anlaeuft, sich beendet, und ob die Meldung nach dem Knopf WEG ist, sagt nur ein echtes
 * `PendingIntent.send()`.
 *
 * OHNE KETTE, OHNE TIMEOFFICE: Die Erinnerung wird direkt ueber `zeige` abgesetzt (kleine
 * Unterklasse), nicht ueber `reschedule()`/`gleicheAb` - die brauchten eine Ruf-Spanne und ein
 * startbares TimeOffice. Den DataStore liefert der vorhandene Hilt-EntryPoint, keine zweite
 * Instanz auf dieselbe Datei.
 *
 * ZWEI AUSGAENGE, je nach Geraet: Ist TimeOffice NICHT installiert (Emulator), oeffnet sich
 * CF-Alarm (Rueckfall) - das wird hart geprueft. Ist es installiert, oeffnet sich TimeOffice in
 * seiner eigenen Aufgabe; dann gibt es zu CF-Alarm nichts zu pruefen.
 *
 * Ausfuehren (NUR Emulator): `ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest`.
 * Die Task deinstalliert die App danach.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class RufVortagErinnerungSmokeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val meldungen: NotificationManager get() = context.getSystemService(NotificationManager::class.java)

    /** Kleine Unterklasse nur zum Absetzen - `zeige` ist `protected open`. */
    private class SichtbareErinnerung(context: Context, dataStore: DataStore<Preferences>) :
        RufVortagErinnerung(context, dataStore) {
        fun zeigeDirekt(timeoutMs: Long): Boolean = zeige(TITEL_MORGEN, TEXT, timeoutMs)
    }

    /** Zaehlt, welche Activities (Klassenname) entstanden und wieder zerstoert wurden. */
    private class Verlauf(private val erinnerungSteht: () -> Boolean) : Application.ActivityLifecycleCallbacks {
        val erzeugt = CopyOnWriteArrayList<String>()
        val zerstoert = CopyOnWriteArrayList<String>()
        val lebendeMain = CopyOnWriteArrayList<Activity>()

        /**
         * Stand der Erinnerung, als die ERSTE MainActivity entstand. Warum nicht erst "am Ende":
         * sobald CF-Alarm laeuft, raeumt die Kette (`gleicheAb` ohne offenes Ruf-Fenster) die
         * Meldung ohnehin ab - ein spaeter Blick koennte die Trampolin-Activity nicht von der
         * Kette unterscheiden. Hier ist sie im Rueckfall VOR dem Start von CF-Alarm dran.
         */
        @Volatile var erinnerungBeiMainStart: Boolean? = null

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            erzeugt += activity.javaClass.name
            if (activity is MainActivity) {
                lebendeMain += activity
                if (erinnerungBeiMainStart == null) erinnerungBeiMainStart = erinnerungSteht()
            }
        }

        override fun onActivityDestroyed(activity: Activity) {
            zerstoert += activity.javaClass.name
            lebendeMain.remove(activity)
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    private val verlauf = Verlauf(erinnerungSteht = {
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .any { it.id == RufVortagErinnerung.NOTIFICATION_ID }
    })

    @Before
    fun vorbereiten() {
        // connectedDebugAndroidTest installiert frisch: ohne die Berechtigung liefert zeige() false.
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        meldungen.cancel(RufVortagErinnerung.NOTIFICATION_ID)
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(verlauf)
    }

    @After
    fun aufraeumen() {
        (context.applicationContext as Application).unregisterActivityLifecycleCallbacks(verlauf)
        meldungen.cancel(RufVortagErinnerung.NOTIFICATION_ID)
        // Der Rueckfall hat CF-Alarm geoeffnet - nicht offen lassen.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            verlauf.lebendeMain.forEach { it.finish() }
        }
    }

    @Test
    fun knopfOeffnetUndNimmtDieErinnerungWeg() {
        zeigeErinnerung()
        val meldung = warteAufMeldung()

        // Der Kanal und der Aktions-Knopf, wortgleich wie im Status-Tab.
        assertEquals(RufVortagErinnerung.CHANNEL_ID, meldung.notification.channelId)
        assertEquals("ruf_vortag_erinnerung", meldung.notification.channelId)
        val aktionen = meldung.notification.actions
        assertNotNull("Die Erinnerung traegt keinen Aktions-Knopf", aktionen)
        assertEquals(1, aktionen.size)
        assertEquals("TimeOffice öffnen", aktionen[0].title.toString())

        ausloesen(aktionen[0].actionIntent)

        pruefeAblauf()
    }

    @Test
    fun tippenAufDieMeldungNimmtDenselbenWeg() {
        zeigeErinnerung()
        val meldung = warteAufMeldung()

        ausloesen(meldung.notification.contentIntent)

        pruefeAblauf()
    }

    /**
     * Die Falle aus `EinstiegIntentTest`: ein Rueckfall-Start, der nicht ueber
     * `MainActivity.einstiegIntent` laeuft, legt eine ZWEITE MainActivity obendrauf. Hier laeuft
     * CF-Alarm schon (wie im Alltag, wenn man die App offen hat) - der Rueckfall muss es nur nach
     * vorn holen (`onNewIntent`). Nur ohne startbares TimeOffice gibt es diesen Rueckfall.
     */
    @Test
    fun rueckfallLegtKeineZweiteMainActivityAn() {
        assumeTrue(
            "Mit startbarem TimeOffice oeffnet sich TimeOffice, nicht CF-Alarm",
            TimeOfficeHealthHelper.createLaunchIntent(context) == null
        )
        ActivityScenario.launch(MainActivity::class.java).use {
            warteBis("Die laufende MainActivity entstand nicht") { verlauf.erzeugt.count { it == MAIN } == 1 }
            zeigeErinnerung()
            ausloesen(warteAufMeldung().notification.actions[0].actionIntent)

            warteBis("Die Trampolin-Activity hat sich nicht beendet") {
                TimeOfficeOeffnenActivity::class.java.name in verlauf.zerstoert
            }
            // Dem Rueckfall Zeit lassen, eine zweite Instanz anzulegen, falls er das taete.
            Thread.sleep(2_000)
            assertEquals(
                "Der Rueckfall hat eine zweite MainActivity angelegt: ${verlauf.erzeugt}",
                1,
                verlauf.erzeugt.count { it == MAIN }
            )
        }
    }

    private fun zeigeErinnerung() {
        val dataStore = EntryPointAccessors
            .fromApplication(context.applicationContext, TimeOfficeHealthHelperEntryPoint::class.java)
            .mainDataStore()
        val abgesetzt = SichtbareErinnerung(context, dataStore).zeigeDirekt(timeoutMs = ZEIT_BIS_BEGINN_MS)
        assertTrue("zeige() setzte die Erinnerung nicht ab (POST_NOTIFICATIONS erteilt? Kanal blockiert?)", abgesetzt)
    }

    private fun warteAufMeldung() = warteAuf("Die Erinnerung steht nicht als aktive Benachrichtigung da") {
        meldungen.activeNotifications.firstOrNull { it.id == RufVortagErinnerung.NOTIFICATION_ID }
    }

    private fun ausloesen(pendingIntent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= 34) {
            // Der Testprozess hat keine sichtbare Activity - wie SystemUI beim echten Tippen.
            val optionen = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            pendingIntent.send(context, 0, null, null, null, null, optionen.toBundle())
        } else {
            pendingIntent.send()
        }
    }

    /** Das, was nach dem Knopf (oder dem Tippen) gelten muss. */
    private fun pruefeAblauf() {
        val trampolin = TimeOfficeOeffnenActivity::class.java.name

        warteBis("Die Trampolin-Activity ist nicht gestartet (Absturz? BAL-Sperre? siehe logcat)") {
            trampolin in verlauf.erzeugt
        }
        warteBis("Die Trampolin-Activity hat sich nicht beendet - unsichtbar und stehend") {
            trampolin in verlauf.zerstoert
        }
        warteBis("Die Erinnerung steht nach dem Oeffnen noch da") {
            meldungen.activeNotifications.none { it.id == RufVortagErinnerung.NOTIFICATION_ID }
        }

        if (TimeOfficeHealthHelper.createLaunchIntent(context) == null) {
            // Rueckfall: kein startbares TimeOffice (Emulator) - CF-Alarm geht auf.
            warteBis("Ohne TimeOffice oeffnete sich CF-Alarm nicht (Rueckfall)") {
                MainActivity::class.java.name in verlauf.erzeugt
            }
            assertEquals(
                "Die Erinnerung stand noch, als CF-Alarm aufging - die Trampolin-Activity hat sie im " +
                    "Rueckfall nicht selbst weggenommen (setAutoCancel wirkt nur beim Tippen, nicht " +
                    "beim Knopf)",
                false,
                verlauf.erinnerungBeiMainStart
            )
        }
    }

    private fun <T : Any> warteAuf(fehler: String, quelle: () -> T?): T {
        val ende = System.currentTimeMillis() + WARTE_MS
        while (System.currentTimeMillis() < ende) {
            quelle()?.let { return it }
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("$fehler (nach $WARTE_MS ms)")
    }

    private fun warteBis(fehler: String, bedingung: () -> Boolean) {
        warteAuf(fehler) { if (bedingung()) true else null }
    }

    private companion object {
        /** Wie `setTimeoutAfter` der echten Erinnerung: bis zum Beginn - hier eine Stunde. */
        const val ZEIT_BIS_BEGINN_MS = 60 * 60 * 1000L
        const val WARTE_MS = 15_000L
        const val POLL_MS = 100L
        val MAIN: String = MainActivity::class.java.name
    }
}
