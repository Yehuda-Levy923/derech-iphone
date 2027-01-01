package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Someone rides a bus from stop 1 to 2, a car from there to stop 3, and a bus from there to stop 4. */
public class RideTest {
    private static final double[] ENDS = {31.0, 35.0, 31.3, 35.0};

    private Timetable timetable;
    private long start;

    @Before
    public void startRide() throws IOException {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < 4; i++) {
            feed.stop(i + 1, 31.0 + i * 0.1, 35.0);
        }
        timetable = feed.line("first", "daily", new int[] {1, 2}, 10, "08:00")
                .line("second", "daily", new int[] {3, 4}, 10, "08:40", "09:10")
                .build();
        start = IsraelTime.midnight(TestFeed.SUNDAY) + 8 * 3600;
        at(-240);
        Planner planner = new Planner(timetable, new Planner.Options(), null, Live.now());
        Trip trip = new Trip();
        trip.legs.addAll(planner.plan(31.0, 35.0, 31.1, 35.0, Live.now(), false, 1, null)
                .get(0)
                .legs);
        trip.legs.get(trip.legs.size() - 1).toStop = stop(2);
        Trip.Leg car = new Trip.Leg();
        car.car = new Trip.Car();
        car.car.isFlexible = true;
        car.car.secondsToMeet = 300;
        car.car.spareSeconds = 300;
        car.from = start + 600;
        car.to = start + 1200;
        car.fromStop = stop(2);
        car.toStop = stop(3);
        trip.legs.add(car);
        trip.legs.addAll(
                planner.onward(new int[] {stop(3)}, new long[] {start + 1500}, ENDS[2], ENDS[3], 0).legs);
        Ride.start(timetable, TripViews.open(trip, ENDS, "There"), false);
    }

    @After
    public void resetClock() {
        Live.clockOffset = 0;
        Ride.current = null;
    }

    private int stop(int code) {
        int stop = 0;
        while (timetable.stopCode[stop] != code) {
            stop++;
        }
        return stop;
    }

    private void at(int secondsAfterStart) {
        Live.clockOffset = start + secondsAfterStart - System.currentTimeMillis() / 1000;
    }

    /** What the ride screen shows with the phone somewhere on the road, at a speed in metres per second. */
    private String look(int secondsAfterStart, double lat, double speed) throws IOException {
        at(secondsAfterStart);
        Ride.current.locate(new Args("{\"here\":[" + lat + ",35.0],\"speed\":" + speed
                + ",\"bearing\":0,\"hasLocation\":true}"));
        Ride.current.refresh();
        Ride.current.check();
        return Ride.current.view().toString();
    }

    private static void assertShows(String text, String screen) {
        assertTrue("no \"" + text + "\" in " + screen, screen.contains(text));
    }

    private String rideToTheDriver() throws IOException {
        look(-200, 31.0, 0);
        look(0, 31.0, 0);
        assertShows("The driver should set off now", look(300, 31.05, 15));
        assertShows("Get off at the next stop", look(560, 31.095, 15));
        return look(600, 31.1, 0);
    }

    @Test
    public void followsTheBusThenTheCarThenTheNextBus() throws IOException {
        assertShows("Meet the driver here", rideToTheDriver());
        assertShows("Get out at", look(700, 31.11, 15));
        assertShows("Get out soon", look(1150, 31.19, 15));
        assertShows("The second comes", look(1250, 31.2, 0));
        look(2400, 31.2, 0);
        look(2700, 31.25, 15);
        assertShows("\"arrived\":true", look(3010, 31.3, 1));
    }

    @Test
    public void carriesOnAfterTheAppWasClosedInTheCar() throws IOException {
        rideToTheDriver();
        look(700, 31.11, 15);
        String saved = Ride.current.save();
        Ride.current = null;

        assertTrue(Ride.restore(timetable, saved));
        assertEquals(saved, Ride.current.save());
        assertShows("Get out at", look(900, 31.15, 15));
    }

    @Test
    public void findsAWayWithoutTheDriver() throws IOException {
        rideToTheDriver();
        Ride.current.goWithoutCar();
        Ride.current.check();

        assertShows("without the ride", Ride.current.view().toString());
    }

    @Test
    public void guessesNothingWhileThePhoneLooksForItsPlace() throws IOException {
        look(-200, 31.0, 0);
        at(100);
        Ride.current.locate(new Args("{\"hasLocation\":true,\"isLooking\":true}"));
        Ride.current.check();
        assertNull(Ride.current.bus());

        Ride.current.locate(new Args("{\"hasLocation\":false}"));
        Ride.current.check();
        assertNotNull("goes by the timetable once there is no place to be had", Ride.current.bus());
    }
}
