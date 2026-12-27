package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class IsraelTimeTest {
    @Test
    public void convertsBetweenDatesAndTimes() {
        int day = GtfsImporter.epochDay(20260607);
        long noon = IsraelTime.midnight(day) + 12 * 3600;

        assertEquals(day, IsraelTime.dayOf(noon));
        assertEquals("12:00", IsraelTime.formatTime(noon));
        assertEquals(0, IsraelTime.weekday(day));
        assertArrayEquals(new int[] {2026, 6, 7}, IsraelTime.yearMonthDay(day));
    }

    @Test
    public void serviceDaysCountBackFromNoonWhenTheClocksChange() {
        // Clocks go forward at 2:00 on this date.
        int day = GtfsImporter.epochDay(20260327);

        assertEquals("8:00", IsraelTime.formatTime(IsraelTime.midnight(day) + 8 * 3600));
        assertEquals(3600, IsraelTime.wallMidnight(day) - IsraelTime.midnight(day));
    }
}
