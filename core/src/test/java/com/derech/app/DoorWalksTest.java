package com.derech.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** With answers in the walking server's own format. */
public class DoorWalksTest {
    private static final double[] HOME = {31.5, 35.0};
    private static final double[] GOAL = {31.8, 35.0};
    private static final int RADIUS = 1000;

    private final Planner.Options options = new Planner.Options();
    private final List<List<double[]>> asked = new ArrayList<>();
    private int mostPoints = 100;
    private double offRoad = 5;

    @Before
    @After
    public void forget() {
        DoorWalks.load(new byte[0]);
        Footpaths.forgetDoors();
    }

    /** Asks the stand-in for the server what the page would ask the real one. Answers whether anything is new. */
    private boolean measure(Timetable timetable, double[]... places) throws Exception {
        DoorWalks.Round round = new DoorWalks.Round(timetable, RADIUS, Arrays.asList(places));
        boolean isNew = false;
        for (List<double[]> points = round.next(); points != null; points = round.next()) {
            asked.add(points);
            if (points.size() <= mostPoints) {
                round.take(table(points).getBytes(StandardCharsets.UTF_8));
                isNew = true;
            } else if (!round.askForLess()) {
                break;
            }
        }
        return isNew;
    }

    /** There is a river north of the door: stops across it are a 1,200 m detour away. */
    private String table(List<double[]> points) {
        double[] from = points.get(0);
        StringBuilder row = new StringBuilder("0");
        StringBuilder snapped = new StringBuilder(waypoint(from));
        for (double[] to : points.subList(1, points.size())) {
            int straight = RideGuide.metresBetween(from, to);
            boolean isAcross = to[0] > from[0] + 0.001;
            row.append(',').append(straight < 20 ? "null" : String.valueOf(straight * 1.1 + (isAcross ? 1200 : 0)));
            snapped.append(',').append(waypoint(to));
        }
        return "{\"code\":\"Ok\",\"distances\":[[" + row + "]],\"sources\":[" + waypoint(from)
                + "],\"destinations\":[" + snapped + "]}";
    }

    private String waypoint(double[] place) {
        return "{\"distance\":" + offRoad + ",\"name\":\"\",\"location\":[" + place[1] + "," + place[0] + "]}";
    }

    /** Stop 1 is close to home but across the river, and stop 2 is farther on this side. */
    private static Timetable timetable() throws Exception {
        return new TestFeed()
                .stop(1, 31.503, 35.0)
                .stop(2, 31.494, 35.0)
                .stop(3, 31.8, 35.0)
                .line("across", "daily", new int[] {1, 3}, 30, "08:10", "08:40")
                .line("near", "daily", new int[] {2, 3}, 35, "08:15", "08:45")
                .build();
    }

    private Trip plan(Timetable timetable, String time) {
        long when = IsraelTime.midnight(TestFeed.SUNDAY)
                + Integer.parseInt(time.split(":")[0]) * 3600
                + Integer.parseInt(time.split(":")[1]) * 60;
        return new Planner(timetable, options, null, when)
                .plan(HOME[0], HOME[1], GOAL[0], GOAL[1], when, false, 3, null)
                .get(0);
    }

    private static String line(Timetable timetable, Trip trip) {
        return timetable.text(
                timetable.routeShortName[timetable.routeOf(trip.rides().get(0).line)]);
    }

    @Test
    public void theRealWalkDecidesWhichBusToTake() throws Exception {
        Timetable timetable = timetable();
        Trip guessed = plan(timetable, "08:00");
        assertEquals("across", line(timetable, guessed));
        assertTrue(Footpaths.hasGuess(timetable, guessed, ends()));

        assertTrue(measure(timetable, HOME, GOAL));
        Trip real = plan(timetable, "08:00");

        // The bus across the river leaves before anyone could get there.
        assertEquals("near", line(timetable, real));
        Trip.Leg walk = real.legs.get(0);
        assertEquals(667 * 1.1 + 10, walk.metres, 3);
        assertEquals(walk.metres / options.speed, walk.seconds(), 2);
        assertEquals(real.rides().get(0).from - walk.seconds(), real.departure());
        assertFalse(Footpaths.hasGuess(timetable, real, ends()));
    }

    private static double[] ends() {
        return new double[] {HOME[0], HOME[1], GOAL[0], GOAL[1]};
    }

    @Test
    public void aPlannedTripTakesOnTheRealWalk() throws Exception {
        Timetable timetable = timetable();
        Trip trip = plan(timetable, "08:00");
        long bus = trip.rides().get(0).from;
        assertTrue(measure(timetable, HOME, GOAL));
        assertTrue(Footpaths.isOutdated(timetable, trip.legs.get(0), ends()));
        assertTrue("still planned with a guess", Footpaths.isGuess(timetable, trip.legs.get(0), ends()));

        Footpaths.applyToTrip(timetable, options, trip, ends());

        assertEquals(333 * 1.1 + 1210, trip.legs.get(0).metres, 3);
        assertEquals(bus - (long) (trip.legs.get(0).metres / options.speed), trip.departure());
        assertFalse(Footpaths.isGuess(timetable, trip.legs.get(0), ends()));
    }

    @Test
    public void asksForLessWhenThatWasTooMuch() throws Exception {
        TestFeed feed = new TestFeed().stop(1000, 31.8, 35.0);
        for (int i = 0; i < 90; i++) {
            feed.stop(i + 1, 31.4995 - i * 0.00005, 35.001);
            feed.line(String.valueOf(i), "daily", new int[] {i + 1, 1000}, 30, "08:10");
        }
        Timetable timetable = feed.build();
        mostPoints = 60;
        assertTrue(measure(timetable, HOME));
        DoorWalks door = DoorWalks.around(HOME);
        for (int i = 0; i < 90; i++) {
            assertTrue(door.metresTo(i + 1) > 0);
        }
        assertEquals("one too large, then three", 4, asked.size());
    }

    @Test
    public void farFromAnyPathIsNotKnown() throws Exception {
        offRoad = 300;
        Timetable timetable = timetable();
        measure(timetable, HOME);
        assertEquals(DoorWalks.UNKNOWN, DoorWalks.around(HOME).metresTo(1));
    }

    @Test
    public void walkingAllTheWayIsMeasuredToo() throws Exception {
        Timetable timetable = timetable();
        double[] close = {31.507, 35.0};
        assertTrue(measure(timetable, HOME, close));
        long when = IsraelTime.midnight(TestFeed.SUNDAY) + 8 * 3600;
        Trip walk = new Planner(timetable, options, null, when)
                .plan(HOME[0], HOME[1], close[0], close[1], when, false, 3, null)
                .get(0);
        assertEquals(0, walk.rideCount());
        assertEquals(778 * 1.1 + 1210, walk.legs.get(0).metres, 3);
    }

    @Test
    public void whenEveryRealWalkIsTooLongTheClosestStopRemains() throws Exception {
        Timetable timetable = new TestFeed()
                .stop(1, 31.507, 35.0)
                .stop(3, 31.8, 35.0)
                .line("across", "daily", new int[] {1, 3}, 30, "08:40")
                .build();
        options.maxWalk = 1000;
        measure(timetable, HOME, GOAL);
        Trip trip = plan(timetable, "08:00");
        assertEquals(778 * 1.1 + 1210, trip.legs.get(0).metres, 3);
    }

    @Test
    public void asksOnceAboutEachPlace() throws Exception {
        Timetable timetable = timetable();
        assertTrue(measure(timetable, HOME, GOAL));
        assertEquals(2, asked.size());
        List<double[]> first = asked.get(0);
        assertEquals("only the stops nearby", 3, first.size());
        assertArrayEquals(HOME, first.get(0), 0);
        assertArrayEquals("the closest first", new double[] {31.503, 35.0}, first.get(1), 1e-6);
        assertFalse("a few steps away is the same place", measure(timetable, new double[] {31.5002, 35.0}, GOAL));
        assertEquals(2, asked.size());
    }

    @Test
    public void asksOnlyAboutTheRestWhenTheLongestWalkGrows() throws Exception {
        Timetable timetable = timetable();
        DoorWalks.Round shorter = new DoorWalks.Round(timetable, 400, Arrays.asList(HOME));
        shorter.take(table(shorter.next()).getBytes(StandardCharsets.UTF_8));
        assertNull(shorter.next());
        assertTrue(measure(timetable, HOME));
        assertArrayEquals(new double[] {31.494, 35.0}, asked.get(0).get(1), 1e-6);
        assertEquals(2, asked.get(0).size());
        assertTrue(DoorWalks.around(HOME).metresTo(1) > 0);
        assertTrue(DoorWalks.around(HOME).metresTo(2) > 0);
    }

    @Test
    public void theNearestStopsOfBothEndsComeBeforeTheRest() throws Exception {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < 150; i++) {
            feed.stop(i + 1, 31.4995 - i * 0.00005, 35.001).stop(i + 1001, 31.7995 - i * 0.00005, 35.001);
            feed.line(String.valueOf(i), "daily", new int[] {i + 1, i + 1001}, 30, "08:10");
        }
        measure(feed.build(), HOME, GOAL);
        assertEquals(4, asked.size());
        assertArrayEquals(HOME, asked.get(0).get(0), 0);
        assertArrayEquals(GOAL, asked.get(1).get(0), 0);
        assertEquals(100, asked.get(0).size());
        assertEquals(52, asked.get(2).size());
        assertTrue(DoorWalks.around(GOAL).metresTo(1150) > 0);
    }

    @Test
    public void platformsInOneSpotAreAskedAboutOnce() throws Exception {
        TestFeed feed = new TestFeed().stop(1000, 31.8, 35.0);
        for (int i = 1; i <= 20; i++) {
            feed.stop(i, 31.499, 35.001).line(String.valueOf(i), "daily", new int[] {i, 1000}, 30, "08:10");
        }
        measure(feed.build(), HOME);
        assertEquals(2, asked.get(0).size());
        for (int i = 1; i <= 20; i++) {
            assertTrue(DoorWalks.around(HOME).metresTo(i) > 0);
        }
    }

    @Test
    public void aWalkThatCantBeMeasuredIsntAskedAboutAgain() throws Exception {
        offRoad = 300;
        Timetable timetable = timetable();
        double[] close = {31.507, 35.0};
        measure(timetable, HOME, close);
        int before = asked.size();
        measure(timetable, HOME, close);
        assertEquals(before, asked.size());
    }

    @Test
    public void isKeptUntilTurnedOff() throws Exception {
        measure(timetable(), HOME, GOAL);
        int metres = DoorWalks.around(HOME).metresTo(2);
        byte[] kept = DoorWalks.save();
        DoorWalks.load(new byte[0]);
        assertNull(DoorWalks.around(HOME));
        DoorWalks.load(kept);
        assertEquals(metres, DoorWalks.around(HOME).metresTo(2));
        DoorWalks.load(Arrays.copyOf(kept, kept.length / 2));
        assertNull(DoorWalks.around(HOME));
    }

    @Test
    public void theWayFromTheDoorIsDrawnAndItsLengthLearned() throws Exception {
        Timetable timetable = timetable();
        Trip trip = plan(timetable, "08:00");
        List<Footpaths.Unknown> unknown = Footpaths.unknownWalks(timetable, Arrays.asList(trip), ends(), true, 8);
        assertEquals("the last stop is at the destination", 1, unknown.size());
        assertArrayEquals(HOME, unknown.get(0).from, 0);
        String answer = "{\"code\":\"Ok\",\"routes\":[{\"distance\":900,\"geometry\":\"_p~iF~ps|U_ulL??_ulL\"}],"
                + "\"waypoints\":[{\"distance\":4},{\"distance\":6}]}";
        Footpaths.add(timetable, unknown.get(0).about, answer.getBytes(StandardCharsets.UTF_8));

        assertEquals(910, DoorWalks.around(HOME).metresTo(1));
        assertEquals(0, Footpaths.unknownWalks(timetable, Arrays.asList(trip), ends(), true, 8).size());
        assertTrue(Footpaths.isOutdated(timetable, trip, ends()));
    }
}
