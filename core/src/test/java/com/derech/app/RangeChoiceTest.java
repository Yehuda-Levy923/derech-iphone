package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RangeChoiceTest {
    private static final int HOUR = 3600;
    private static final int TODAY = TestFeed.SUNDAY;
    // 14:12.
    private static final long NOW = IsraelTime.midnight(TODAY) + 14 * HOUR + 12 * 60;

    private static RangeChoice choice(int day, int from, int to) {
        return new RangeChoice(NOW, TODAY + 5, new TimeRange(day, from * HOUR, to * HOUR), 0b11111);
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
        RangeChoice choice = new RangeChoice(late, TODAY + 5, new TimeRange(TODAY, 22 * HOUR, 26 * HOUR), 0b11111);

        assertEquals(1, choice.startNames().length);
        assertTrue(choice.selected().end() > late);
    }

    @Test
    public void severalDaysComeFromTheComingWeek() {
        RangeChoice choice = choice(TODAY, 8, 12);
        // The timetable ends in five days, on a Friday.
        assertEquals(5, choice.week.length);

        choice.selectSeveralDays(true);
        // Sunday to Thursday, but today isn't in the coming week.
        assertArrayEquals(new int[] {TODAY + 1, TODAY + 2, TODAY + 3, TODAY + 4}, choice.selected().days);
        assertEquals("0:00", choice.startNames()[0]);

        choice.togglePicked(0);
        choice.togglePicked(4);
        assertArrayEquals(new int[] {TODAY + 2, TODAY + 3, TODAY + 4, TODAY + 5}, choice.selected().days);
        assertEquals("8:00 to 12:00", choice.selected().hours(NOW));
    }

    @Test
    public void oneDayAlwaysStays() {
        RangeChoice choice = new RangeChoice(NOW, TODAY + 5, new TimeRange(TODAY, 0, HOUR), 0);
        choice.selectSeveralDays(true);

        choice.togglePicked(0);

        assertArrayEquals(new int[] {TODAY + 1}, choice.selected().days);
    }

    @Test
    public void changesSeveralDaysThatWereChosenBefore() {
        int[] days = {TODAY + 1, TODAY + 3};
        RangeChoice choice = new RangeChoice(NOW, TODAY + 5, new TimeRange(days, 8 * HOUR, 10 * HOUR), 0b11111);

        assertTrue(choice.isSeveralDays);
        assertArrayEquals(days, choice.selected().days);
        choice.selectSeveralDays(false);
        assertRange(TODAY + 1, 8, 10, choice.selected());
    }

    @Test
    public void daysThatHaveBegunMoveToTheNextWeek() {
        TimeRange range = new TimeRange(new int[] {TODAY, TODAY + 1, TODAY + 2}, 8 * HOUR, 10 * HOUR);

        assertArrayEquals(new int[] {TODAY + 1, TODAY + 2, TODAY + 7}, range.inComingWeek(NOW, TODAY + 20).days);
        assertArrayEquals(new int[] {TODAY + 1, TODAY + 2}, range.inComingWeek(NOW, TODAY + 5).days);
    }
}
