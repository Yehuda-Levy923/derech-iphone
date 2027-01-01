package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/** A road runs north past stops 1 to 4, and stops 8 and 9 are to the west and the east of it. */
public class LiftPlannerTest {
    private static final double[] ROAD_START = {31.0, 35.0};
    private static final double[] SECOND_STOP = {31.1, 35.0};
    private static final double[] ROAD_END = {31.3, 35.0};
    private static final double[] WEST = {31.1, 34.9};
    private static final double[] EAST = {31.2, 35.1};

    private final TestFeed feed = new TestFeed();

    @Before
    public void addRoad() {
        for (int i = 0; i < 4; i++) {
            feed.stop(i + 1, ROAD_START[0] + i * 0.1, ROAD_START[1]);
        }
        feed.stop(8, WEST[0], WEST[1]).stop(9, EAST[0], EAST[1]);
        // No bus runs here in time, so this only says how long the drive takes.
        feed.line("road", "daily", new int[] {1, 2, 3, 4}, 10, "20:00");
    }

    private static long at(String time) {
        String[] parts = time.split(":");
        return IsraelTime.midnight(TestFeed.SUNDAY)
                + Integer.parseInt(parts[0]) * 3600
                + Integer.parseInt(parts[1]) * 60;
    }

    private static List<LiftPlanner.Lift> joining(Timetable timetable, double[] from, double[] to, int detour) {
        Planner planner = new Planner(timetable, new Planner.Options(), null, at("07:00"));
        return new LiftPlanner(timetable, planner, from, ROAD_START, ROAD_END, to, detour)
                .joining(at("08:00"), at("07:00"));
    }

    @Test
    public void meetsTheCarWithTimeToSpareAndLeavesLate() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00")
                .build();

        LiftPlanner.Lift lift = joining(timetable, WEST, ROAD_END, 60).get(0);

        assertEquals(2, timetable.stopCode[lift.meetAt]);
        assertEquals(at("08:10"), lift.carAt, 30);
        assertEquals(at("07:40"), lift.leaveAt, 30);
        assertTrue(lift.before.arrival() <= lift.meetBy);
        assertTrue(lift.meetBy <= lift.carAt - 300);
        assertNull("stays in the car to the end", lift.trip);
        assertEquals(at("08:30"), lift.arriveAtStop, 60);
    }

    @Test
    public void findsNothingIfTheCarPassesFirst() throws IOException {
        Timetable timetable =
                feed.line("feeder", "daily", new int[] {8, 2}, 10, "08:00").build();

        assertTrue(joining(timetable, WEST, ROAD_END, 60).isEmpty());
    }

    @Test
    public void getsOutForABus() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:40")
                .line("onward", "daily", new int[] {3, 9}, 10, "08:22", "08:40")
                .build();

        LiftPlanner.Lift lift = joining(timetable, WEST, EAST, 60).get(0);

        assertEquals(3, timetable.stopCode[lift.stop]);
        assertEquals("the first bus would be too tight", at("08:50"), lift.arrive(), 30);
    }

    @Test
    public void isPickedUpAtTheDoorIfItIsOnTheWay() throws IOException {
        LiftPlanner.Lift lift = joining(feed.build(), SECOND_STOP, ROAD_END, 60).get(0);

        assertNull(lift.before);
        assertEquals(at("08:10"), lift.leaveAt, 60);
    }

    @Test
    public void keepsToTheDetourThatTheDriverWillMake() throws IOException {
        Timetable timetable =
                feed.line("side", "daily", new int[] {2, 8, 3}, 10, "20:00").build();

        assertTrue(joining(timetable, WEST, ROAD_END, 300).isEmpty());
        LiftPlanner.Lift lift = joining(timetable, WEST, ROAD_END, 900).get(0);
        assertEquals(600, lift.detourSeconds, 60);
    }

    private static LiftPlanner meeting(Timetable timetable, double[] from, double[] to) {
        Planner planner = new Planner(timetable, new Planner.Options(), null, at("07:00"));
        return new LiftPlanner(timetable, planner, from, ROAD_START, ROAD_END, to, 60);
    }

    @Test
    public void theDriverComesWhenTheUserArrives() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, ROAD_END)
                .meeting(at("07:00"), at("07:00"))
                .get(0);

        assertEquals(2, timetable.stopCode[lift.meetAt]);
        assertEquals(at("07:30"), lift.meetBy, 30);
        assertEquals(lift.meetBy, lift.carAt);
        assertEquals(at("07:20"), lift.driverLeaves, 30);
        assertNull("stays in the car to the end", lift.trip);
    }

    @Test
    public void theDriverNeverSetsOffInThePast() throws IOException {
        Timetable timetable =
                feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20").build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, ROAD_END)
                .meeting(at("07:15"), at("07:25"))
                .get(0);

        assertEquals(at("07:25"), lift.driverLeaves);
        assertEquals("the user waits for the car", at("07:35"), lift.carAt, 30);
        assertEquals(at("07:30"), lift.meetBy, 30);
    }

    @Test
    public void leavesAsLateAsPossibleToArriveByATime() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00", "08:20")
                .line("onward", "daily", new int[] {3, 9}, 10, "08:22", "08:40")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, EAST)
                .meetingToArriveBy(at("09:00"), at("07:00"))
                .get(0);

        assertEquals(at("08:00"), lift.leaveAt, 30);
        assertEquals(at("08:00"), lift.driverLeaves, 30);
        assertEquals(at("08:50"), lift.arrive(), 30);
        assertEquals(3, timetable.stopCode[lift.stop]);
    }

    @Test
    public void leavesLateForABusAfterTheRide() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00", "08:20")
                .line("onward", "daily", new int[] {3, 9}, 10, "08:40")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, EAST)
                .meeting(at("07:00"), at("07:00"))
                .get(0);

        assertEquals(3, timetable.stopCode[lift.stop]);
        assertEquals("08:20 would be too tight", at("08:00"), lift.leaveAt, 30);
    }

    @Test
    public void findsNothingToArriveByATimeThatIsTooSoon() throws IOException {
        Timetable timetable =
                feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20").build();

        assertTrue(meeting(timetable, WEST, ROAD_END)
                .meetingToArriveBy(at("07:30"), at("07:00"))
                .isEmpty());
    }

    /** A bus that left stop 8 at 7:00 and is on its way to the road. */
    private static LiftPlanner fromBus(Timetable timetable, double[] driverStart, double[] to, String now) {
        Trip.Leg bus = new Trip.Leg();
        while (!"bus".equals(timetable.text(timetable.routeShortName[timetable.routeOf(++bus.line)]))) {
            assertTrue(bus.line < timetable.lineCount());
        }
        bus.trip = timetable.lineStart[bus.line];
        bus.day = TestFeed.SUNDAY;
        int pattern = timetable.linePattern[bus.line];
        bus.alight = timetable.patternLength(pattern) - 1;
        bus.fromStop = timetable.stopAt(pattern, 0);
        bus.toStop = timetable.stopAt(pattern, bus.alight);
        StopsAhead ahead = StopsAhead.of(timetable, bus, RideGuide.legTimes(timetable, bus, null, null), at(now));
        Planner planner = new Planner(timetable, new Planner.Options(), null, at(now));
        return new LiftPlanner(timetable, planner, ahead, driverStart, ROAD_END, to, 60);
    }

    @Test
    public void getsOffTheBusToMeetTheDriver() throws IOException {
        Timetable timetable =
                feed.line("bus", "daily", new int[] {8, 2, 9}, 10, "07:00").build();

        LiftPlanner.Lift lift = fromBus(timetable, ROAD_START, ROAD_END, "07:05")
                .meeting(at("07:05"), at("07:05"))
                .get(0);

        assertEquals("the car can't be at the first stop any sooner", at("07:15"), lift.carAt, 30);
        assertEquals(2, timetable.stopCode[lift.meetAt]);
        Trip whole = lift.asTrip(0);
        assertEquals("starts on the bus", 8, timetable.stopCode[whole.legs.get(0).fromStop]);
        assertEquals(1, whole.cars().size());
        assertEquals(1, whole.rideCount());
        assertEquals(lift.arrive(), whole.arrival());
    }

    @Test
    public void changesBusesToMeetTheDriver() throws IOException {
        Timetable timetable = feed.stop(7, 31.1, 34.8)
                .line("bus", "daily", new int[] {7, 8}, 10, "07:00")
                .line("feeder", "daily", new int[] {8, 2}, 10, "07:20")
                .build();

        LiftPlanner.Lift lift = fromBus(timetable, ROAD_START, ROAD_END, "07:05")
                .meeting(at("07:05"), at("07:05"))
                .get(0);

        assertEquals(2, lift.before.rideCount());
        assertEquals(at("07:30"), lift.meetBy, 30);
        assertEquals(lift.meetBy, lift.carAt);
    }

    @Test
    public void stopsBehindTheBusDontCount() throws IOException {
        Timetable timetable =
                feed.line("bus", "daily", new int[] {8, 2, 9}, 10, "07:00").build();

        assertTrue(fromBus(timetable, ROAD_START, ROAD_END, "07:14")
                .meeting(at("07:14"), at("07:14"))
                .isEmpty());
    }
}
