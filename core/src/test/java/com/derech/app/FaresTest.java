package com.derech.app;

import static org.junit.Assert.assertEquals;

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

    private static String price(TestFeed feed, int toStop, int discount) throws IOException {
        Timetable timetable = feed.build();
        return String.valueOf(feed.fares().of(timetable, plan(timetable, toStop), discount));
    }

    private static String json(String text, int agorot, String... rides) {
        Json list = Json.array();
        for (String ride : rides) {
            list.add(ride);
        }
        return Json.object().put("text", text).put("agorot", agorot).put("rides", list).toString();
    }

    @Test
    public void shortRidesWithin90MinutesCountAsOne() throws IOException {
        TestFeed feed = feed().prices()
                .line("1", "daily", new int[] {1, 2}, 20, "07:10")
                .line("2", "daily", new int[] {2, 3}, 20, "07:40")
                .line("3", "daily", new int[] {3, 4}, 20, "08:40")
                .line("4", "daily", new int[] {4, 5}, 20, "09:05");

        assertEquals(
                json("₪16", 1600, "₪8", "Free change", "Free change", "₪8"), price(feed, 5, Fares.NO_DISCOUNT));
    }

    @Test
    public void aLongRideEndsTheFreeChange() throws IOException {
        // As the Ministry's own route planner has it: 8 + 19 + 8.
        TestFeed feed = feed().prices()
                .line("95", "daily", new int[] {1, 2}, 10, "07:10")
                .line("490", "daily", new int[] {2, 6}, 45, "07:25")
                .line("40", "daily", new int[] {6, 7}, 10, "08:15");

        assertEquals(json("₪35", 3500, "₪8", "₪19", "₪8"), price(feed, 7, Fares.NO_DISCOUNT));
        assertEquals(json("₪17.50", 1750, "₪4", "₪9.50", "₪4"), price(feed, 7, Fares.HALF_PRICE));
        assertEquals("null", price(feed, 7, Fares.FREE));
    }

    @Test
    public void changingTrainsIsOneJourney() throws IOException {
        // Also from the Ministry's planner: 8 for light rail, 27 for both trains and 8 for a bus.
        TestFeed feed = feed().prices()
                .fareRule(213, "", "2", "6")
                .line("L1", "daily", new int[] {1, 2}, 10, "07:10")
                .train(new int[] {2, 4}, 15, "07:25")
                .train(new int[] {4, 6}, 15, "07:50")
                .line("116", "daily", new int[] {6, 7}, 10, "08:15");

        assertEquals(json("₪43", 4300, "₪8", "₪27", "Same ticket", "₪8"), price(feed, 7, Fares.NO_DISCOUNT));
        assertEquals(
                json("₪27", 2700, "On your pass", "₪27", "Same ticket", "On your pass"),
                price(feed, 7, Fares.MONTHLY_PASS));
    }

    @Test
    public void someLinesHaveOnePriceForAnyDistance() throws IOException {
        TestFeed feed = feed().prices()
                .fareRule(201, "1", "", "")
                .line("1", "daily", new int[] {1, 3}, 30, "07:10");

        assertEquals(json("₪8", 800, "₪8"), price(feed, 3, Fares.NO_DISCOUNT));
    }

    @Test
    public void saysWhenAPriceIsUncertain() throws IOException {
        // 14.96 km is just under the first limit.
        TestFeed feed = new TestFeed()
                .prices()
                .stop(1, 31.0, 35.0)
                .stop(2, 31.1345, 35.0)
                .line("1", "daily", new int[] {1, 2}, 20, "07:10");
        Timetable timetable = feed.build();
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 7 * 3600;
        Trip trip = new Planner(timetable, new Planner.Options(), null, when)
                .plan(31.0, 35.0, 31.1345, 35.0, when, false, 1, null)
                .get(0);

        assertEquals(
                json("about ₪8", 800, "about ₪8"),
                String.valueOf(feed.fares().of(timetable, trip, Fares.NO_DISCOUNT)));
    }

    @Test
    public void survivesSavingAndLoading() throws IOException {
        TestFeed feed = feed().prices().fareRule(213, "", "2", "6").fareRule(202, "5", "", "");

        Fares fares = Fares.load(feed.fares().save());

        assertEquals(2700, (int) fares.stations.get(Fares.pair(2, 6)));
        assertEquals(1450, (int) fares.lines.get(5));
        assertEquals(8732, fares.bus[4]);
    }
}
