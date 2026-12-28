package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class BestAcrossDaysTest {
    // From stop 1 to stop 3, about 22 km apart.
    private static final double[] ENDS = {31.0, 35.0, 31.2, 35.0};
    private static final int[] SUNDAY_TO_TUESDAY = {TestFeed.SUNDAY, TestFeed.SUNDAY + 1, TestFeed.SUNDAY + 2};

    private static TestFeed stops() {
        return new TestFeed().stop(1, 31.0, 35.0).stop(2, 31.1, 35.0).stop(3, 31.2, 35.0);
    }

    private static BestAcrossDays find(Timetable timetable) {
        return find(timetable, SUNDAY_TO_TUESDAY);
    }

    private static BestAcrossDays find(Timetable timetable, int... days) {
        Planner.Options options = new Planner.Options();
        Planner planner = new Planner(timetable, options, null, IsraelTime.midnight(TestFeed.SUNDAY) + 43200);
        TimeRange range = TimeRange.anyTime(days);
        BestAcrossDays best = new BestAcrossDays(timetable, planner, options, ENDS, range);
        while (best.step()) {}
        return best;
    }

    private static String timeOf(BestAcrossDays.Choice choice) {
        return IsraelTime.formatSecondOfDay(choice.second);
    }

    @Test
    public void takesTheTimeThatIsBestOnAverage() throws IOException {
        // The quickest of all runs only on Sunday.
        Timetable timetable = stops().line("quickest", "sunday", new int[] {1, 3}, 25, "12:00")
                .line("slow", "daily", new int[] {1, 2, 3}, 40, "12:30")
                .line("quick", "daily", new int[] {1, 3}, 35, "16:00")
                .build();

        BestAcrossDays best = find(timetable);

        assertEquals("16:00", timeOf(best.choices.get(0)));
        assertEquals(35 * 60, best.choices.get(0).averageSeconds);
        BestAcrossDays.Day sunday = best.choices.get(0).days.get(0);
        assertEquals(35 * 60, sunday.seconds);
        assertEquals(25 * 60, sunday.best.seconds());
        // Leaving at noon is quick once, but means half an hour of waiting on the other days.
        assertEquals("12:30", timeOf(best.choices.get(1)));
        assertEquals(80 * 60, best.choices.get(1).averageSeconds);
    }

    @Test
    public void suitsAsManyDaysAsItCan() throws IOException {
        Timetable timetable = stops().line("quick", "sunday", new int[] {1, 3}, 25, "12:00")
                .line("slow", "daily", new int[] {1, 2, 3}, 40, "18:00")
                .build();

        BestAcrossDays best = find(timetable);

        assertEquals("18:00", timeOf(best.choices.get(0)));
        assertArrayEquals(new int[0], best.choices.get(0).missedDays());
        assertEquals("12:00", timeOf(best.choices.get(1)));
        assertArrayEquals(
                new int[] {TestFeed.SUNDAY + 1, TestFeed.SUNDAY + 2},
                best.choices.get(1).missedDays());
    }

    @Test
    public void saysWhichDaysHaveNothing() throws IOException {
        BestAcrossDays best = find(
                stops().line("only", "sunday", new int[] {1, 3}, 25, "12:00").build());

        assertEquals(25 * 60, best.choices.get(0).averageSeconds);
        assertNull(best.choices.get(0).days.get(1).trip);
        assertNull(best.choices.get(0).days.get(1).best);
    }

    @Test
    public void findsNothingWhereNothingRuns() throws IOException {
        assertTrue(find(stops().line("night", "daily", new int[] {1, 3}, 25, "03:00")
                        .build())
                .choices
                .isEmpty());
    }

    @Test
    public void countsTheRiskAtOtherTimesToo() throws IOException {
        // On Sunday at noon there is a quick way with a tight change, and no other bus from there if it's missed.
        Timetable timetable = stops().line("first", "sunday", new int[] {1, 2}, 10, "12:00")
                .line("second", "sunday", new int[] {2, 3}, 12, "12:13")
                .line("slow", "daily", new int[] {1, 3}, 60, "12:20")
                .line("quick", "daily", new int[] {1, 3}, 35, "16:00")
                .build();

        BestAcrossDays best = find(timetable, TestFeed.SUNDAY, TestFeed.SUNDAY + 1);

        assertEquals("16:00", timeOf(best.choices.get(0)));
        assertEquals("12:20", timeOf(best.choices.get(1)));
    }

    @Test
    public void looksPastTimesThatTurnedOutRisky() throws IOException {
        // Two tight changes look best at first. If the one at noon is missed it's an hour later, at 13:00 much more.
        Timetable timetable = stops().line("first", "daily", new int[] {1, 2}, 10, "12:00", "13:00")
                .line("second", "daily", new int[] {2, 3}, 11, "12:12")
                .line("second", "daily", new int[] {2, 3}, 12, "13:12")
                .line("good", "daily", new int[] {1, 3}, 28, "14:00")
                .line("best", "daily", new int[] {1, 3}, 26, "16:00")
                .build();

        BestAcrossDays best = find(timetable, TestFeed.SUNDAY, TestFeed.SUNDAY + 1);

        assertEquals("16:00", timeOf(best.choices.get(0)));
        assertEquals("14:00", timeOf(best.choices.get(1)));
    }
}
