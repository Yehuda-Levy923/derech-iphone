package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class BestDepartureTest {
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

    private static BestDeparture find(Timetable timetable, int aim, int day, long now) {
        Planner.Options options = new Planner.Options().withAim(aim);
        Planner planner = new Planner(timetable, options, null, IsraelTime.midnight(day) + 43200);
        return find(timetable, planner, options, TimeRange.anyTime(day), now);
    }

    private static BestDeparture find(
            Timetable timetable, Planner planner, Planner.Options options, TimeRange range, long now) {
        BestDeparture best = new BestDeparture(timetable, planner, options, ENDS, range, now);
        while (best.step()) {}
        return best;
    }

    @Test
    public void findsTheShortestTripOfTheDay() throws IOException {
        Timetable timetable = stops().line("slow", "daily", new int[] {1, 2, 3}, 30, "07:00", "12:00", "17:00")
                .line("quick", "daily", new int[] {1, 3}, 35, "05:00", "14:10")
                .build();

        BestDeparture best = find(timetable, Planner.FAST, TestFeed.SUNDAY, 0);

        // The one at 5:00 is at night.
        assertEquals(at("14:10"), best.trips.get(0).departure());
        assertEquals(3600, best.usualSeconds);
        // Then the best at other times of day, in order.
        assertEquals(3, best.trips.size());
        assertEquals(at("07:00"), best.trips.get(1).departure());
        assertEquals(at("17:00"), best.trips.get(2).departure());
    }

    @Test
    public void leavesOutTimesThatHavePassed() throws IOException {
        Timetable timetable = stops().line("slow", "daily", new int[] {1, 2, 3}, 30, "07:00", "17:00")
                .line("quick", "daily", new int[] {1, 3}, 35, "14:10")
                .build();

        assertEquals(
                at("17:00"),
                find(timetable, Planner.FAST, TestFeed.SUNDAY, at("14:11"))
                        .trips
                        .get(0)
                        .departure());
        assertTrue(find(timetable, Planner.FAST, TestFeed.SUNDAY, at("17:01")).trips.isEmpty());
    }

    @Test
    public void goesByTheTimetableOfThatDay() throws IOException {
        Timetable timetable = stops().line("quick", "sunday", new int[] {1, 3}, 35, "14:10")
                .line("slow", "daily", new int[] {1, 2, 3}, 30, "09:00")
                .build();

        assertEquals(
                at("09:00") + 86400,
                find(timetable, Planner.FAST, TestFeed.SUNDAY + 1, 0)
                        .trips
                        .get(0)
                        .departure());
    }

    @Test
    public void keepsToTheKindOfRoute() throws IOException {
        Timetable timetable = stops().prices()
                .fareRule(202, "1", "", "")
                .fareRule(204, "2", "", "")
                .fareRule(202, "3", "", "")
                .fareRule(202, "4", "", "")
                .line("direct", "daily", new int[] {1, 3}, 50, "08:00")
                .line("dear", "daily", new int[] {1, 3}, 30, "13:00")
                .line("a", "daily", new int[] {1, 2}, 10, "17:00")
                .line("b", "daily", new int[] {2, 3}, 8, "17:15", "17:20", "17:25")
                .build();

        assertEquals(
                at("17:00"),
                find(timetable, Planner.FAST, TestFeed.SUNDAY, 0).trips.get(0).departure());
        assertEquals(
                at("13:00"),
                find(timetable, Planner.CHANGES, TestFeed.SUNDAY, 0)
                        .trips
                        .get(0)
                        .departure());
        BestDeparture cheapest = find(timetable, Planner.CHEAP, TestFeed.SUNDAY, 0);
        for (Trip trip : cheapest.trips) {
            assertTrue(trip.departure() != at("13:00"));
        }
    }

    @Test
    public void staysWithinTheRange() throws IOException {
        Timetable timetable = stops().line("slow", "daily", new int[] {1, 2, 3}, 30, "09:00", "10:30", "24:40")
                .line("quick", "daily", new int[] {1, 3}, 35, "08:55", "12:05")
                .build();
        Planner.Options options = new Planner.Options();
        Planner planner = new Planner(timetable, options, null, at("12:00"));

        BestDeparture morning = find(
                timetable, planner, options, new TimeRange(TestFeed.SUNDAY, 9 * 3600, 12 * 3600), 0);
        assertEquals(at("09:00"), morning.trips.get(0).departure());
        assertEquals(at("10:30"), morning.trips.get(1).departure());
        assertEquals(2, morning.trips.size());

        // Past midnight it's still the same evening.
        BestDeparture night = find(
                timetable, planner, options, new TimeRange(TestFeed.SUNDAY, 22 * 3600, 25 * 3600), 0);
        assertEquals(at("24:40"), night.trips.get(0).departure());
    }

    @Test
    public void leavesOutTripsThatGetStranded() throws IOException {
        Timetable timetable = stops().line("1", "daily", new int[] {1, 2}, 20, "09:00", "16:00")
                .line("2", "daily", new int[] {2, 3}, 20, "09:30")
                .build();

        BestDeparture best = find(timetable, Planner.FAST, TestFeed.SUNDAY, 0);

        assertEquals(1, best.trips.size());
        assertEquals(at("09:00"), best.trips.get(0).departure());
        assertEquals(50 * 60, best.usualSeconds);
        assertTrue(find(timetable, Planner.FAST, TestFeed.SUNDAY, at("12:00")).trips.isEmpty());
    }
}
