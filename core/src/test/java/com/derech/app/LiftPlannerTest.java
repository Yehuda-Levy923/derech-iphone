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

    private static List<LiftPlanner.Lift> meeting(
            Timetable timetable, double[] from, double[] to, int detour, String when, boolean arriveBy) {
        Planner planner = new Planner(timetable, new Planner.Options(), null, at("07:00"));
        return new LiftPlanner(timetable, planner, from, ROAD_START, ROAD_END, to, detour)
                .meeting(at(when), arriveBy, at("07:00"));
    }

    @Test
    public void driverSetsOffToArriveWithTheUser() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, ROAD_END, 60, "07:05", false).get(0);

        assertEquals(2, timetable.stopCode[lift.meetAt]);
        assertEquals("takes the first bus", at("07:30"), lift.carAt, 30);
        assertEquals(at("07:20"), lift.driverLeaves, 30);
        assertEquals(lift.before.arrival(), lift.carAt);
        assertEquals(at("07:50"), lift.arriveAtStop, 60);
    }

    @Test
    public void waitsIfTheDriverCannotBeThereYet() throws IOException {
        Timetable timetable =
                feed.line("feeder", "daily", new int[] {8, 3}, 5, "07:05", "07:40").build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, ROAD_END, 60, "07:00", false).get(0);

        assertEquals(3, timetable.stopCode[lift.meetAt]);
        assertEquals(at("07:05"), lift.leaveAt, 60);
        assertEquals(at("07:00"), lift.driverLeaves);
        assertEquals(at("07:20"), lift.carAt, 30);
    }

    @Test
    public void leavesLateForABusAfterTheRide() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00", "08:20")
                .line("onward", "daily", new int[] {3, 9}, 10, "08:40")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, EAST, 60, "07:00", false).get(0);

        assertEquals(3, timetable.stopCode[lift.stop]);
        assertEquals("08:20 would be too tight", at("08:00"), lift.leaveAt, 30);
    }

    @Test
    public void arrivesByATime() throws IOException {
        Timetable timetable = feed.line("feeder", "daily", new int[] {8, 2}, 10, "07:20", "07:40", "08:00", "08:20")
                .build();

        LiftPlanner.Lift lift = meeting(timetable, WEST, ROAD_END, 60, "08:40", true).get(0);

        assertEquals(at("08:00"), lift.leaveAt, 30);
        assertEquals(at("08:00"), lift.driverLeaves, 30);
        assertTrue(lift.arrive() <= at("08:40"));
        assertTrue(meeting(timetable, WEST, ROAD_END, 60, "07:30", true).isEmpty());
    }

    @Test
    public void getsInAtTheDoorWhenTheDriverCanBeThere() throws IOException {
        double[] nearSecondStop = {SECOND_STOP[0], SECOND_STOP[1] + 0.01};

        LiftPlanner.Lift lift = meeting(feed.build(), nearSecondStop, ROAD_END, 600, "07:00", false).get(0);

        assertNull(lift.before);
        assertEquals(at("07:13"), lift.leaveAt, 120);
        assertEquals(at("07:00"), lift.driverLeaves, 120);
    }
}
