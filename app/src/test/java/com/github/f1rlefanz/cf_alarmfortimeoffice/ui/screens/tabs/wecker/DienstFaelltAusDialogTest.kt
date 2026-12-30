package com.github.f1rlefanz.cf_alarmfortimeoffice.ui.screens.tabs.wecker

import com.github.f1rlefanz.cf_alarmfortimeoffice.freietage.TagFreigabeUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/**
 * #142 / Umbau E10 (#288): die reinen Teile des Zeitraum-Dialogs - Gueltigkeit und Zusammenfassung
 * des Zeitraums, die Auswahl nach dem Prototyp (`tippe`) und die Zellen des Monatsrasters.
 *
 * Die zwei Tests der Picker-Umrechnung (UTC-Mitternacht in Berlin/New York/Tokio, Hin- und
 * Rueckweg) sind mit dem eigenen Raster entfallen: ohne Material-`DateRangePicker` gibt es keine
 * UTC-Millisekunden mehr, der Dialog rechnet nur noch in `LocalDate`.
 */
class DienstFaelltAusDialogTest {

    private val montag = LocalDate.of(2026, 10, 12)
    private val freitag = LocalDate.of(2026, 10, 16)

    @Test
    fun `Zusammenfassung fuer einen und mehrere Tage`() {
        assertEquals(
            "Mo 12.10.: kein Wecker aus dem Dienstplan, eigene Wecker bleiben.",
            zeitraumZusammenfassung(montag, null)
        )
        // Ende = Beginn ist derselbe eine Tag.
        assertEquals(zeitraumZusammenfassung(montag, null), zeitraumZusammenfassung(montag, montag))
        assertEquals(
            "Mo 12.10. – Fr 16.10. (5 Tage): kein Wecker aus dem Dienstplan, eigene Wecker bleiben.",
            zeitraumZusammenfassung(montag, freitag)
        )
    }

    @Test
    fun `ohne Beginn sagt die Zeile, was zu tun ist, und Freigeben ist gesperrt`() {
        assertFalse(zeitraumGueltig(null, null))
        assertEquals(
            "Wähle den ersten Tag, bei mehreren Tagen auch den letzten.",
            zeitraumZusammenfassung(null, null)
        )
        // Ende vor Beginn waere ein Zeitraum, den der UseCase abweist.
        assertFalse(zeitraumGueltig(freitag, montag))
    }

    // ---- Auswahl nach dem Prototyp (`tippe`) ----------------------------------------------

    private val tag10 = LocalDate.of(2027, 1, 10)
    private val tag12 = LocalDate.of(2027, 1, 12)
    private val tag15 = LocalDate.of(2027, 1, 15)

    @Test
    fun `erster Tipp ist der Beginn, zweiter ab Beginn das Ende`() {
        val beginn = tippeTag(ZeitraumAuswahl(), tag12)
        assertEquals(ZeitraumAuswahl(von = tag12), beginn)
        assertEquals(ZeitraumAuswahl(von = tag12, bis = tag15), tippeTag(beginn, tag15))
        // Derselbe Tag ein zweites Mal: Ende = Beginn, ein Tag.
        assertEquals(ZeitraumAuswahl(von = tag12, bis = tag12), tippeTag(beginn, tag12))
    }

    @Test
    fun `ein frueherer Tag setzt den Beginn neu`() {
        val beginn = ZeitraumAuswahl(von = tag12)
        assertEquals(ZeitraumAuswahl(von = tag10), tippeTag(beginn, tag10))
    }

    @Test
    fun `ein Tipp nach vollstaendigem Zeitraum beginnt neu`() {
        val voll = ZeitraumAuswahl(von = tag12, bis = tag15)
        assertEquals(ZeitraumAuswahl(von = tag10), tippeTag(voll, tag10))
        assertEquals(ZeitraumAuswahl(von = tag15.plusDays(3)), tippeTag(voll, tag15.plusDays(3)))
    }

    @Test
    fun `der runde Knopf oeffnet ohne Beginn - der erste Tipp ist der Beginn, nicht das Ende`() {
        // Bisher oeffnete der Dialog mit heute als Beginn: ein Tipp auf den 5.1. gab 30.12.-5.1. frei.
        val offen = startAuswahl(null, heute)
        assertEquals(ZeitraumAuswahl(), offen)
        assertFalse(zeitraumGueltig(offen.von, offen.bis))
        assertEquals(
            "Wähle den ersten Tag, bei mehreren Tagen auch den letzten.",
            zeitraumZusammenfassung(offen.von, offen.bis)
        )
        val nachTipp = tippeTag(offen, LocalDate.of(2027, 1, 5))
        assertEquals(ZeitraumAuswahl(von = LocalDate.of(2027, 1, 5)), nachTipp)
        assertTrue(zeitraumGueltig(nachTipp.von, nachTipp.bis))
        assertEquals(YearMonth.from(heute), startMonat(null, heute))
    }

    @Test
    fun `Mehrere Tage uebergibt den angetippten Tag als Beginn, ein vergangener Tag zaehlt als heute`() {
        assertEquals(ZeitraumAuswahl(von = tag15), startAuswahl(tag15, heute))
        assertEquals(YearMonth.of(2027, 1), startMonat(tag15, heute))
        assertEquals(ZeitraumAuswahl(von = heute), startAuswahl(LocalDate.of(2026, 12, 1), heute))
        assertEquals(YearMonth.from(heute), startMonat(LocalDate.of(2026, 12, 1), heute))
    }

    // ---- Monatsraster ----------------------------------------------------------------------

    private val januar = YearMonth.of(2027, 1)
    private val heute = LocalDate.of(2026, 12, 30)

    @Test
    fun `Monatstitel und Blaettern ueber die Jahresgrenze`() {
        assertEquals("Januar 2027", monatsTitel(januar))
        assertEquals("Dezember 2026", monatsTitel(YearMonth.from(heute)))
        assertEquals("März 2027", monatsTitel(YearMonth.of(2027, 3)))
        // Im Monat von heute ist jeder Tag davor gesperrt: dorthin gibt es kein Zurueck.
        assertFalse(kannZurueckBlaettern(YearMonth.from(heute), heute))
        assertTrue(kannZurueckBlaettern(januar, heute))
    }

    @Test
    fun `das Raster beginnt am richtigen Wochentag und ist ein Vielfaches von sieben`() {
        // 1. Januar 2027 ist ein Freitag: vier Leerzellen (Mo-Do), danach 31 Tage, aufgefuellt auf 35.
        val zellen = monatsZellen(januar, heute, ZeitraumAuswahl(), emptyMap())
        assertEquals(35, zellen.size)
        assertEquals(listOf(null, null, null, null), zellen.take(4))
        assertEquals(LocalDate.of(2027, 1, 1), zellen[4]?.datum)
        assertEquals(LocalDate.of(2027, 1, 31), zellen.filterNotNull().last().datum)
        assertEquals(31, zellen.filterNotNull().size)
        // 1. Dezember 2026 ist ein Dienstag: eine Leerzelle.
        val dezember = monatsZellen(YearMonth.from(heute), heute, ZeitraumAuswahl(), emptyMap())
        assertNull(dezember[0])
        assertEquals(LocalDate.of(2026, 12, 1), dezember[1]?.datum)
        assertEquals(0, dezember.size % 7)
    }

    @Test
    fun `Tage vor heute sind gesperrt, heute ist markiert`() {
        val dezember = monatsZellen(YearMonth.from(heute), heute, ZeitraumAuswahl(), emptyMap()).filterNotNull()
        assertTrue(dezember.first { it.datum == LocalDate.of(2026, 12, 29) }.gesperrt)
        val heuteZelle = dezember.first { it.datum == heute }
        assertFalse(heuteZelle.gesperrt)
        assertTrue(heuteZelle.heute)
        assertFalse(dezember.first { it.datum == LocalDate.of(2026, 12, 31) }.heute)
    }

    @Test
    fun `Beginn, Ende und die Tage dazwischen tragen ihre Lage`() {
        val auswahl = ZeitraumAuswahl(von = LocalDate.of(2027, 1, 4), bis = LocalDate.of(2027, 1, 6))
        val lagen = monatsZellen(januar, heute, auswahl, emptyMap()).filterNotNull().associate { it.datum.dayOfMonth to it.lage }
        assertEquals(ZellenLage.NICHT_GEWAEHLT, lagen[3])
        assertEquals(ZellenLage.BEGINN_ODER_ENDE, lagen[4])
        assertEquals(ZellenLage.DAZWISCHEN, lagen[5])
        assertEquals(ZellenLage.BEGINN_ODER_ENDE, lagen[6])
        assertEquals(ZellenLage.NICHT_GEWAEHLT, lagen[7])
        // Nur ein Beginn ohne Ende: genau dieser Tag.
        val nurBeginn = monatsZellen(januar, heute, ZeitraumAuswahl(von = LocalDate.of(2027, 1, 4)), emptyMap())
            .filterNotNull().filter { it.lage != ZellenLage.NICHT_GEWAEHLT }
        assertEquals(listOf(LocalDate.of(2027, 1, 4)), nurBeginn.map { it.datum })
    }

    @Test
    fun `die Beschreibung nennt Tag, Monat und den ganzen Code - ohne Code ohne Komma`() {
        val codes = mapOf(LocalDate.of(2027, 1, 5) to "IMCF/F", LocalDate.of(2027, 1, 7) to "N")
        val zellen = monatsZellen(januar, heute, ZeitraumAuswahl(), codes).filterNotNull().associateBy { it.datum.dayOfMonth }
        assertEquals("5. Januar, IMCF/F", zellen.getValue(5).beschreibung)
        assertEquals("IMCF/F", zellen.getValue(5).code)
        assertEquals("7. Januar, N", zellen.getValue(7).beschreibung)
        assertEquals("6. Januar", zellen.getValue(6).beschreibung)
        assertEquals("", zellen.getValue(6).code)
    }

    @Test
    fun `mehr als 31 Tage sind ungueltig`() {
        val grenze = TagFreigabeUseCase.MAX_ZEITRAUM_TAGE.toLong()
        // Dieselbe Zaehlung wie der UseCase: Beginn und Ende zaehlen beide mit.
        assertTrue(zeitraumGueltig(montag, montag.plusDays(grenze - 1)))
        assertFalse(zeitraumGueltig(montag, montag.plusDays(grenze)))
        assertEquals("Höchstens 31 Tage auf einmal.", zeitraumZusammenfassung(montag, montag.plusDays(grenze)))
        assertTrue(zeitraumGueltig(montag, null))
    }
}
