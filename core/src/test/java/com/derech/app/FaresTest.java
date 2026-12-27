package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.Test;

public class FaresTest {
    /** Seven stops in a row, 11.1 km apart. */
    private static TestFeed feed() {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < 7; i++) {
            feed.stop(i + 1, 31.0 + i * 0.1, 35.0);
        }
        return feed;
    }

    private static Trip plan(Timetable timetable, int toStop) {
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 7 * 3600;
        return new Planner(timetable, new Planner.Options(), null, when)
                .plan(31.0, 35.0, 31.0 + (toStop - 1) * 0.1, 35.0, when, false, 1, null)
                .get(0);
    }

    /** What each ride adds, without the walks. */
    private static int[] rides(Fares.Price price, Trip trip) {
        IntList rides = new IntList(8);
        for (int i = 0; i < trip.legs.size(); i++) {
            if (!trip.legs.get(i).walk) {
                rides.add(price.byLeg[i]);
            }
        }
        return rides.trim();
    }

    private static int[] rides(Timetable timetable, Trip trip) {
        return rides(Fares.priceOf(timetable, trip), trip);
    }

    @Test
    public void shortRidesWithin90MinutesCountAsOne() throws IOException {
        Timetable timetable = feed().prices()
                .line("1", "daily", new int[] {1, 2}, 20, "07:10")
                .line("2", "daily", new int[] {2, 3}, 20, "07:40")
                .line("3", "daily", new int[] {3, 4}, 20, "08:40")
                .line("4", "daily", new int[] {4, 5}, 20, "09:05")
                .build();

        assertArrayEquals(new int[] {800, 0, 0, 800}, rides(timetable, plan(timetable, 5)));
    }

    @Test
    public void aLongRideEndsTheFreeChange() throws IOException {
        // As the Ministry's own route planner has it: 8 + 19 + 8.
        Timetable timetable = feed().prices()
                .line("95", "daily", new int[] {1, 2}, 10, "07:10")
                .line("490", "daily", new int[] {2, 6}, 45, "07:25")
                .line("40", "daily", new int[] {6, 7}, 10, "08:15")
                .build();

        Trip trip = plan(timetable, 7);

        assertArrayEquals(new int[] {800, 1900, 800}, rides(timetable, trip));
        assertEquals(3500, Fares.priceOf(timetable, trip).total(Fares.FULL));
        assertEquals(1750, Fares.priceOf(timetable, trip).total(Fares.HALF));
        assertEquals(0, Fares.priceOf(timetable, trip).total(Fares.PASS));
    }

    @Test
    public void changingTrainsIsOneJourney() throws IOException {
        // Also from the Ministry's planner: 8 for light rail, 27 for both trains and 8 for a bus.
        Timetable timetable = feed().prices()
                .fareRule(213, "", "2", "6")
                .line("L1", "daily", new int[] {1, 2}, 10, "07:10")
                .train(new int[] {2, 4}, 15, "07:25")
                .train(new int[] {4, 6}, 15, "07:50")
                .line("116", "daily", new int[] {6, 7}, 10, "08:15")
                .build();

        Trip trip = plan(timetable, 7);

        assertArrayEquals(new int[] {800, 2700, 0, 800}, rides(timetable, trip));
        assertEquals(2700, Fares.priceOf(timetable, trip).total(Fares.PASS));
    }

    @Test
    public void someLinesHaveOnePriceForAnyDistance() throws IOException {
        Timetable timetable = feed().prices()
                .fareRule(201, "1", "", "")
                .line("1", "daily", new int[] {1, 3}, 30, "07:10")
                .build();

        assertArrayEquals(new int[] {800}, rides(timetable, plan(timetable, 3)));
    }

    @Test
    public void usesTheBuiltInPricesForOldTimetables() throws IOException {
        Timetable timetable =
                feed().line("1", "daily", new int[] {1, 3}, 30, "07:10").build();

        assertNull(timetable.fares);
        assertArrayEquals(new int[] {1450}, rides(timetable, plan(timetable, 3)));
    }

    @Test
    public void saysWhenAPriceIsUncertain() throws IOException {
        Timetable timetable = new TestFeed()
                .prices()
                .stop(1, 31.0, 35.0)
                .stop(2, 31.1345, 35.0)
                .stop(3, 31.2, 35.0)
                .line("1", "daily", new int[] {1, 2, 3}, 20, "07:10")
                .build();
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 7 * 3600;
        Planner planner = new Planner(timetable, new Planner.Options(), null, when);

        // 14.96 km and 22.2 km
        assertFalse(Fares.priceOf(
                        timetable,
                        planner.plan(31.0, 35.0, 31.1345, 35.0, when, false, 1, null)
                                .get(0))
                .exact);
        assertTrue(Fares.priceOf(
                        timetable,
                        planner.plan(31.0, 35.0, 31.2, 35.0, when, false, 1, null)
                                .get(0))
                .exact);
    }

    private static Trip cheapest(Timetable timetable, int toStop, int profile, String time, boolean arriveBy) {
        Planner.Options options = new Planner.Options();
        options.aim = Planner.CHEAP;
        options.fareProfile = profile;
        String[] parts = time.split(":");
        long when = IsraelTime.midnight(TestFeed.SUNDAY)
                + Integer.parseInt(parts[0]) * 3600
                + Integer.parseInt(parts[1]) * 60;
        return new Planner(timetable, options, null, when)
                .plan(31.0, 35.0, 31.0 + (toStop - 1) * 0.1, 35.0, when, arriveBy, 1, null)
                .get(0);
    }

    private static String times(Trip trip) {
        return IsraelTime.formatTime(trip.departure()) + " to " + IsraelTime.formatTime(trip.arrival());
    }

    /** A direct bus for 14.50, and two short rides that count as one for 8. */
    private static TestFeed directOrInTwo(String direct, String second) {
        return feed().prices()
                .line("direct", "daily", new int[] {1, 3}, 20, direct)
                .line("1", "daily", new int[] {1, 2}, 20, "07:10", "07:40", "08:00")
                .line("2", "daily", new int[] {2, 3}, 20, second);
    }

    @Test
    public void theCheapestRouteUsesFreeChanges() throws IOException {
        Timetable timetable = directOrInTwo("07:10", "08:30").build();

        Trip trip = cheapest(timetable, 3, Fares.FULL, "07:00", false);

        assertEquals(800, Fares.priceOf(timetable, trip).total(Fares.FULL));
        assertEquals("8:00 to 8:50", times(trip));
        // All buses cost nothing with a bus pass, so the fastest is as cheap as any.
        assertEquals("7:10 to 7:30", times(cheapest(timetable, 3, Fares.PASS, "07:00", false)));
    }

    @Test
    public void theCheapestRouteWaitsForAFreeChangeThatLastsLongEnough() throws IOException {
        // The bus at 7:10 also makes the change, but its free change has ended by then.
        Timetable timetable = directOrInTwo("08:00", "08:55").build();

        Trip trip = cheapest(timetable, 3, Fares.FULL, "07:00", false);

        assertEquals(800, Fares.priceOf(timetable, trip).total(Fares.FULL));
        assertEquals("8:00 to 9:15", times(trip));
    }

    @Test
    public void theCheapestRouteIsNoMoreThan90MinutesLater() throws IOException {
        Timetable timetable = directOrInTwo("07:10", "09:15").build();

        assertEquals("7:10 to 7:30", times(cheapest(timetable, 3, Fares.FULL, "07:00", false)));
    }

    @Test
    public void theCheapestRouteCanArriveByATime() throws IOException {
        Timetable timetable = feed().prices()
                .line("direct", "daily", new int[] {1, 3}, 20, "08:30")
                .line("1", "daily", new int[] {1, 2}, 20, "07:10", "07:40", "08:20")
                .line("2", "daily", new int[] {2, 3}, 20, "07:40", "08:20")
                .build();

        assertEquals("7:40 to 8:40", times(cheapest(timetable, 3, Fares.FULL, "09:00", true)));
    }

    @Test
    public void showsWhatEachRideAdds() throws IOException {
        Timetable timetable = feed().prices()
                .line("L1", "daily", new int[] {1, 2}, 10, "07:10")
                .train(new int[] {2, 4}, 15, "07:25")
                .train(new int[] {4, 6}, 15, "07:50")
                .line("116", "daily", new int[] {6, 7}, 10, "08:15")
                .build();

        Trip trip = plan(timetable, 7);

        assertEquals(
                "{\"text\":\"₪43\",\"agorot\":4300,\"rides\":[\"₪8\",\"₪27\",\"Same ticket\",\"₪8\"]}",
                String.valueOf(Fares.view(timetable, trip, Fares.FULL)));
        assertEquals(
                "{\"text\":\"₪27\",\"agorot\":2700,\"rides\":[\"On your pass\",\"₪27\",\"Same ticket\",\"On your pass\"]}",
                String.valueOf(Fares.view(timetable, trip, Fares.PASS)));
        assertNull(Fares.view(timetable, trip, Fares.HIDDEN));
    }

    @Test
    public void formatsShekels() {
        assertEquals("₪8", Fares.format(800));
        assertEquals("₪14.50", Fares.format(1450));
    }
}
