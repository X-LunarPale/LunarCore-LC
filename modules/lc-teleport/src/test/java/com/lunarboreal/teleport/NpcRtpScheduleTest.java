package com.lunarboreal.teleport;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NpcRtpScheduleTest {
    @Test void dailyWindowsUseConfiguredTimezoneAndExclusiveEnd() {
        var schedule = NpcRtpSchedule.parse(true, "Asia/Hong_Kong", List.of("08:00-12:00", "18:00-23:30"));
        assertFalse(schedule.open(Instant.parse("2026-12-01T00:00:00Z").minusNanos(1)));
        assertTrue(schedule.open(Instant.parse("2026-12-01T00:00:00Z")));
        assertFalse(schedule.open(Instant.parse("2026-12-01T04:00:00Z")));
        assertTrue(schedule.open(Instant.parse("2026-12-01T10:00:00Z")));
        assertFalse(schedule.open(Instant.parse("2026-12-01T15:30:00Z")));
    }

    @Test void handlesMidnightAndFullDayWithoutRememberingTransitions() {
        var overnight = NpcRtpSchedule.parse(true, "UTC", List.of("22:00-02:00"));
        assertTrue(overnight.open(Instant.parse("2026-12-01T23:00:00Z")));
        assertTrue(overnight.open(Instant.parse("2026-12-02T01:59:59Z")));
        assertFalse(overnight.open(Instant.parse("2026-12-02T02:00:00Z")));
        var allDay = NpcRtpSchedule.parse(true, "UTC", List.of("00:00-24:00"));
        assertTrue(allDay.open(Instant.parse("2026-12-01T00:00:00Z")));
        assertTrue(allDay.open(Instant.parse("2026-12-01T23:59:59Z")));
        assertTrue(allDay.open(Instant.parse("2026-12-02T00:00:00Z")));
    }

    @Test void disabledScheduleKeepsUnrestrictedNpcAccess() {
        var schedule = NpcRtpSchedule.parse(false, "", List.of());
        assertTrue(schedule.open(Instant.EPOCH));
        assertEquals("", schedule.summary());
    }

    @Test void rejectsInvalidTimesZonesAndEmptyEnabledPlan() {
        for (String value : List.of("24:00-01:00", "08:00-08:00", "8:00-12:00", "09:60-12:00", "a", "09:00-25:00")) {
            assertThrows(IllegalArgumentException.class, () -> NpcRtpSchedule.parse(true, "UTC", List.of(value)), value);
        }
        assertThrows(IllegalArgumentException.class, () -> NpcRtpSchedule.parse(true, "Fake/Zone", List.of("00:00-24:00")));
        assertThrows(IllegalArgumentException.class, () -> NpcRtpSchedule.parse(true, "UTC", List.of()));
        assertThrows(IllegalArgumentException.class, () -> NpcRtpSchedule.parse(true, "UTC", List.of(12)));
    }

    @Test void acceptsTextAndNormalizesWhitespace() {
        var schedule = NpcRtpSchedule.parse(true, " UTC ", " 08:00-12:00,\n 18:00-24:00 ");
        assertEquals(List.of("08:00-12:00", "18:00-24:00"), schedule.values());
    }
}
