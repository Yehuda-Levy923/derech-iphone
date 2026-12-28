package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RangeChoiceTest {
    private static final int HOUR = 3600;
    private static final int TODAY = TestFeed.SUNDAY;
    // 14:12.
    private static final long NOW = IsraelTime.midnight(TODAY) + 14 * HOUR + 12 * 60;

    private static RangeChoice choice(int day, int from, int to) {
        return new RangeChoice(NOW, TODAY + 5, new TimeRange(day, from * HOUR, to * HOUR));
    }

    private static void assertRange(int day, double from, double to, TimeRange range) {
        assertEquals(day, range.day);
        assertEquals(from * HOUR, range.from, 0.5);
        assertEquals(to * HOUR, range.to, 0.5);
    }

    @Test
    public void startsWithTheWantedRange() {
        assertRange(TODAY, 16, 20, choice(TODAY, 16, 20).selected());
        assertRange(TODAY + 2, 8, 12, choice(TODAY + 2, 8, 12).selected());
    }

    @Test
    public void startsNowIfTheRangeHasBegun() {
        RangeChoice choice = choice(TODAY, 12, 18);

        assertRange(TODAY, 14.2, 18, choice.selected());
        assertEquals("Now", choice.startNames()[0]);
        assertEquals("now to 18:00", choice.selected().hours(NOW));
    }

    @Test
    public void movesToTomorrowIfTheRangeHasPassed() {
        assertRange(TODAY + 1, 8, 12, choice(TODAY, 8, 12).selected());
    }

    @Test
    public void canEndAfterMidnight() {
        TimeRange range = choice(TODAY, 22, 25).selected();

        assertRange(TODAY, 22, 25, range);
        assertEquals("22:00 to 1:00", range.hours(NOW));
        assertEquals(3 * HOUR, range.end() - range.start());
    }

    @Test
    public void keepsTheLengthWhenTheStartPassesTheEnd() {
        RangeChoice choice = choice(TODAY + 1, 8, 10);

        choice.selectFrom(9 * 2);
        assertRange(TODAY + 1, 9, 10, choice.selected());
        choice.selectFrom(15 * 2);
        assertRange(TODAY + 1, 15, 16, choice.selected());
    }

    @Test
    public void keepsTheHoursOnAnotherDay() {
        RangeChoice choice = choice(TODAY, 16, 20);
        choice.selectDay(1);
        assertRange(TODAY + 1, 16, 20, choice.selected());
    }

    @Test
    public void worksRightBeforeMidnight() {
        long late = IsraelTime.midnight(TODAY) + 23 * HOUR + 50 * 60;
        RangeChoice choice = new RangeChoice(late, TODAY + 5, new TimeRange(TODAY, 22 * HOUR, 26 * HOUR));

        assertEquals(1, choice.startNames().length);
        assertTrue(choice.selected().end() > late);
    }
}
