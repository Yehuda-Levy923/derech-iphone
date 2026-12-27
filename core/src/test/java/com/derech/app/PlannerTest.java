package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import org.junit.Test;

public class PlannerTest {
    // Stops are about 11 km apart, so that walking between them is never an option.
    private static final double[] START = {31.0, 35.0};

    private final Planner.Options options = new Planner.Options();

    private static long at(int day, String time) {
        String[] parts = time.split(":");
        return IsraelTime.midnight(day) + Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60;
    }

    private static TestFeed stopsInARow(int count) {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < count; i++) {
            feed.stop(i + 1, START[0] + i * 0.1, START[1]);
        }
        return feed;
    }

    private List<Trip> plan(Timetable timetable, int fromStop, int toStop, long when, boolean arriveBy) {
        return new Planner(timetable, options, null, when)
                .plan(
                        START[0] + (fromStop - 1) * 0.1,
                        START[1],
                        START[0] + (toStop - 1) * 0.1,
                        START[1],
                        when,
                        arriveBy,
                        5,
                        null);
    }

    private static String lines(Timetable timetable, Trip trip) {
        StringBuilder text = new StringBuilder();
        for (Trip.Leg leg : trip.rides()) {
            text.append(text.length() == 0 ? "" : " ")
                    .append(timetable.text(timetable.routeShortName[timetable.routeOf(leg.line)]));
        }
        return text.toString();
    }

    @Test
    public void choosesTheEarliestArrivalOverTheEarliestDeparture() throws IOException {
        Timetable timetable = stopsInARow(4)
                .line("slow", "daily", new int[] {1, 2, 3, 4}, 30, "08:00")
                .line("fast", "daily", new int[] {1, 4}, 40, "08:15")
                .build();

        Trip best = plan(timetable, 1, 4, at(TestFeed.SUNDAY, "07:50"), false).get(0);

        assertEquals("fast", lines(timetable, best));
        assertEquals(at(TestFeed.SUNDAY, "08:55"), best.arrival());
    }

    @Test
    public void hasNoLimitOnTransfers() throws IOException {
        TestFeed feed = stopsInARow(9);
        for (int i = 1; i <= 8; i++) {
            feed.line(
                    String.valueOf(i),
                    "daily",
                    new int[] {i, i + 1},
                    10,
                    String.format("%02d:%02d", 7 + i / 4, i % 4 * 15));
        }
        Timetable timetable = feed.build();

        Trip best = plan(timetable, 1, 9, at(TestFeed.SUNDAY, "07:00"), false).get(0);

        assertEquals("1 2 3 4 5 6 7 8", lines(timetable, best));
        assertEquals(at(TestFeed.SUNDAY, "09:10"), best.arrival());
    }

    @Test
    public void leavesTimeToChange() throws IOException {
        Timetable timetable = stopsInARow(3)
                .line("1", "daily", new int[] {1, 2}, 20, "08:00")
                .line("2", "daily", new int[] {2, 3}, 20, "08:21", "08:40")
                .build();
        long when = at(TestFeed.SUNDAY, "07:50");

        assertEquals(
                at(TestFeed.SUNDAY, "09:00"),
                plan(timetable, 1, 3, when, false).get(0).arrival());

        options.changeSeconds = 30;
        assertEquals(
                at(TestFeed.SUNDAY, "08:41"),
                plan(timetable, 1, 3, when, false).get(0).arrival());
    }

    @Test
    public void arriveByLeavesAsLateAsPossible() throws IOException {
        Timetable timetable = stopsInARow(3)
                .line("1", "daily", new int[] {1, 2}, 20, "07:00", "08:00", "09:00")
                .line("2", "daily", new int[] {2, 3}, 20, "07:30", "08:30", "09:30")
                .build();

        List<Trip> trips = plan(timetable, 1, 3, at(TestFeed.SUNDAY, "09:00"), true);

        Trip latest = trips.get(0);
        for (Trip trip : trips) {
            assertTrue(trip.arrival() <= at(TestFeed.SUNDAY, "09:00"));
            latest = trip.departure() > latest.departure() ? trip : latest;
        }
        assertEquals(at(TestFeed.SUNDAY, "08:00"), latest.rides().get(0).from);
        assertEquals(at(TestFeed.SUNDAY, "08:50"), latest.arrival());
    }

    @Test
    public void walksBetweenNearbyStops() throws IOException {
        Timetable timetable = new TestFeed()
                .stop(1, 31.0, 35.0)
                .stop(2, 31.1, 35.0)
                .stop(3, 31.103, 35.0)
                .stop(4, 31.2, 35.0)
                .line("1", "daily", new int[] {1, 2}, 20, "08:00")
                .line("2", "daily", new int[] {3, 4}, 20, "08:23", "08:40")
                .build();

        Trip best = new Planner(timetable, options, null, at(TestFeed.SUNDAY, "07:50"))
                .plan(31.0, 35.0, 31.2, 35.0, at(TestFeed.SUNDAY, "07:50"), false, 1, null)
                .get(0);

        // The walk is about 330 m in a straight line, too far for the 8:23.
        assertEquals("1 2", lines(timetable, best));
        assertEquals(at(TestFeed.SUNDAY, "09:00"), best.arrival());
    }

    @Test
    public void ridesPastMidnightOnTheirOwnServiceDay() throws IOException {
        Timetable timetable = stopsInARow(2)
                .line("night", "sunday", new int[] {1, 2}, 30, "25:10")
                .build();

        List<Trip> monday = plan(timetable, 1, 2, at(TestFeed.SUNDAY + 1, "00:50"), false);

        Trip.Leg ride = monday.get(0).rides().get(0);
        assertEquals(TestFeed.SUNDAY, ride.day);
        assertEquals(at(TestFeed.SUNDAY + 1, "01:10"), ride.from);
    }

    @Test
    public void fewestChangesAcceptsALaterArrival() throws IOException {
        Timetable timetable = stopsInARow(3)
                .line("1", "daily", new int[] {1, 2}, 20, "08:00")
                .line("2", "daily", new int[] {2, 3}, 20, "08:25")
                .line("direct", "daily", new int[] {1, 3}, 65, "08:00")
                .build();
        long when = at(TestFeed.SUNDAY, "07:50");

        assertEquals("1 2", lines(timetable, plan(timetable, 1, 3, when, false).get(0)));

        options.aim = Planner.CHANGES;
        assertEquals(
                "direct", lines(timetable, plan(timetable, 1, 3, when, false).get(0)));
    }

    @Test
    public void usesLiveDelays() throws IOException {
        Timetable timetable =
                stopsInARow(2).line("1", "daily", new int[] {1, 2}, 20, "08:00").build();
        Planner.LiveTrip late = new Planner.LiveTrip();
        late.day = TestFeed.SUNDAY;
        late.delay = 600;
        late.lastPassed = -1;
        long when = at(TestFeed.SUNDAY, "08:05");

        Trip best = new Planner(timetable, options, line -> new Planner.LiveTrip[] {late}, when)
                .plan(START[0], START[1], START[0] + 0.1, START[1], when, false, 1, null)
                .get(0);

        assertTrue(best.rides().get(0).live);
        assertEquals(at(TestFeed.SUNDAY, "08:30"), best.arrival());
    }

    @Test
    public void noticesWhenLiveTimesChange() throws IOException {
        Timetable timetable =
                stopsInARow(2).line("1", "daily", new int[] {1, 2}, 20, "08:00").build();
        Trip planned = plan(timetable, 1, 2, at(TestFeed.SUNDAY, "07:50"), false).get(0);
        Planner.LiveTrip bus = new Planner.LiveTrip();
        bus.day = TestFeed.SUNDAY;
        bus.lastPassed = -1;
        Planner.LiveTrips live = line -> new Planner.LiveTrip[] {bus};

        assertTrue(Planner.isUpToDate(planned, null));
        assertFalse(Planner.isUpToDate(planned, live));

        planned.rides().get(0).live = true;
        assertTrue(Planner.isUpToDate(planned, live));
        assertFalse(Planner.isUpToDate(planned, null));
        bus.delay = 60;
        assertFalse(Planner.isUpToDate(planned, live));
        bus.delay = 0;
        bus.lastPassed = 0;
        assertFalse(Planner.isUpToDate(planned, live));
    }

    @Test
    public void savedTripsCanBeReadBack() throws IOException {
        Timetable timetable = stopsInARow(3)
                .line("1", "daily", new int[] {1, 2}, 20, "08:00")
                .line("2", "daily", new int[] {2, 3}, 20, "08:30")
                .build();
        Trip trip = plan(timetable, 1, 3, at(TestFeed.SUNDAY, "07:50"), false).get(0);
        double[] ends = {31.0, 35.0, 31.2, 35.0};

        String text = TripCodec.encode(timetable, trip, "Museum", ends);
        TripCodec.SavedTrip saved = TripCodec.decode(timetable, text);

        assertEquals("Museum", saved.name);
        assertTrue(saved.trip.sameRides(trip));
        assertEquals(text, TripCodec.encode(timetable, saved.trip, saved.name, saved.ends));
    }
}
