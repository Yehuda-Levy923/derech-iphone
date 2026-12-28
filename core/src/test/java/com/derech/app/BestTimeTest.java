package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.io.IOException;
import java.util.List;
import org.junit.Test;

public class BestTimeTest {
    // From stop 1 to stop 3, about 22 km apart.
    private static final double[] ENDS = {31.0, 35.0, 31.2, 35.0};

    private static long at(String time) {
        String[] parts = time.split(":");
        return IsraelTime.midnight(TestFeed.SUNDAY)
                + Integer.parseInt(parts[0]) * 3600
                + Integer.parseInt(parts[1]) * 60;
    }

    private static TestFeed stops() {
        return new TestFeed().stop(1, 31.0, 35.0).stop(2, 31.1, 35.0).stop(3, 31.2, 35.0);
    }

    private static BestTime find(Timetable timetable, int aim, String now) {
        Planner.Options options = new Planner.Options().withAim(aim);
        List<Trip> fastest = plan(timetable, options.withAim(Planner.FAST), at(now), 6);
        List<Trip> found = aim == Planner.FAST ? fastest : plan(timetable, options, at(now), 1);
        BestTime best = new BestTime(
                timetable, new Planner(timetable, options, null, at(now)), options, found.get(0), fastest, ENDS);
        while (best.step()) {}
        return best;
    }

    private static List<Trip> plan(Timetable timetable, Planner.Options options, long when, int count) {
        return new Planner(timetable, options, null, when)
                .plan(ENDS[0], ENDS[1], ENDS[2], ENDS[3], when, false, count, null);
    }

    @Test
    public void waitsForAFasterBus() throws IOException {
        Timetable timetable = stops().line("slow", "daily", new int[] {1, 2, 3}, 30, "08:00", "08:30")
                .line("fast", "daily", new int[] {1, 3}, 35, "08:40")
                .build();

        BestTime best = find(timetable, Planner.FAST, "07:50");

        assertEquals(at("08:00"), best.first.departure());
        assertEquals(at("08:40"), best.trip.departure());
    }

    @Test
    public void doesNotWaitLongToSaveLittle() throws IOException {
        Timetable timetable = stops().line("slow", "daily", new int[] {1, 2, 3}, 30, "08:00")
                .line("fast", "daily", new int[] {1, 3}, 50, "09:00")
                .build();

        BestTime best = find(timetable, Planner.FAST, "07:50");

        assertSame(best.first, best.trip);
        assertEquals(at("10:00"), best.until);
    }

    @Test
    public void looksPastALongWaitOnTheWay() throws IOException {
        Timetable timetable = stops().line("1", "daily", new int[] {1, 2}, 20, "08:00")
                .line("2", "daily", new int[] {2, 3}, 20, "14:00")
                .line("direct", "daily", new int[] {1, 3}, 40, "13:50")
                .build();

        BestTime best = find(timetable, Planner.FAST, "07:50");

        assertEquals(at("08:00"), best.first.departure());
        assertEquals(at("13:50"), best.trip.departure());
    }

    @Test
    public void keepsToTheCheapestPrice() throws IOException {
        Timetable timetable = stops().prices()
                .fareRule(202, "1", "", "")
                .fareRule(204, "2", "", "")
                .fareRule(202, "3", "", "")
                .line("slow", "daily", new int[] {1, 3}, 70, "08:00")
                .line("dear", "daily", new int[] {1, 3}, 30, "08:45")
                .line("quick", "daily", new int[] {1, 3}, 40, "08:50")
                .build();

        assertEquals(at("08:45"), find(timetable, Planner.FAST, "07:50").trip.departure());
        assertEquals(at("08:50"), find(timetable, Planner.CHEAP, "07:50").trip.departure());
    }

    @Test
    public void doesNotAddChangesForFewestChanges() throws IOException {
        Timetable timetable = stops().line("direct", "daily", new int[] {1, 2, 3}, 35, "08:00", "08:40")
                .line("1", "daily", new int[] {1, 2}, 15, "08:20")
                .line("2", "daily", new int[] {2, 3}, 15, "08:40")
                .build();

        assertEquals(at("08:20"), find(timetable, Planner.FAST, "07:50").trip.departure());
        BestTime best = find(timetable, Planner.CHANGES, "07:50");
        assertSame(best.first, best.trip);
    }
}
