package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class ReportWindowTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    @Test
    void aMorningReportLooksBack24HoursWithOvernightFrom5pmTheDayBefore() {
        ReportWindow window = ReportWindow.ending(at("2026-12-11T07:00"), Duration.ofHours(24), LocalTime.of(17, 0));
        assertEquals(at("2026-12-10T07:00"), window.from());
        assertEquals(at("2026-12-10T17:00"), window.overnightFrom());
        assertTrue(window.overnight(at("2026-12-11T01:30")));
        assertFalse(window.overnight(at("2026-12-10T14:05")));
        assertTrue(window.contains(at("2026-12-10T14:05")));
        assertFalse(window.contains(at("2026-12-10T06:59")));
        assertEquals("4 h 22 min", window.before(at("2026-12-11T02:38")));
    }

    @Test
    void anEveningRunTakesTodays5pm() {
        ReportWindow window = ReportWindow.ending(at("2026-12-11T19:00"), Duration.ofHours(24), LocalTime.of(17, 0));
        assertEquals(at("2026-12-11T17:00"), window.overnightFrom());
    }

    /** The clocks went forward on 2026-03-29, so that night was 23 hours long, but 5pm is still 5pm. */
    @Test
    void fivePmStaysFivePmWhenTheClocksChange() {
        ReportWindow window = ReportWindow.ending(at("2026-03-30T07:00"), Duration.ofHours(24), LocalTime.of(17, 0));
        assertEquals(at("2026-03-29T17:00"), window.overnightFrom());
        assertEquals("+01:00", window.now().getOffset().getId());
    }

    private static ZonedDateTime at(String localTime) {
        return java.time.LocalDateTime.parse(localTime).atZone(LONDON);
    }
}
