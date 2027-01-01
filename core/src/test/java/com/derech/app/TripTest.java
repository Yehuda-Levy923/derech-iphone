package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

/** A bus from stop 1 to 2, a car from there to stop 3, and a bus from there to stop 4. */
public class TripTest {
    private static final double[] ENDS = {31.0, 35.0, 31.3, 35.0};

    private Timetable timetable;
    private Trip trip;
    private long start;

    @Before
    public void buildTrip() throws IOException {
        TestFeed feed = new TestFeed();
        for (int i = 0; i < 4; i++) {
            feed.stop(i + 1, 31.0 + i * 0.1, 35.0);
        }
        timetable = feed.line("first", "daily", new int[] {1, 2}, 10, "08:00")
                .line("second", "daily", new int[] {3, 4}, 10, "08:40")
                .build();
        start = IsraelTime.midnight(TestFeed.SUNDAY) + 8 * 3600;
        Planner planner = new Planner(timetable, new Planner.Options(), null, start);
        trip = new Trip();
        trip.legs.addAll(planner.plan(31.0, 35.0, 31.1, 35.0, start - 300, false, 1, null)
                .get(0)
                .legs);
        trip.legs.get(trip.legs.size() - 1).toStop = stop(2);
        trip.legs.add(car(stop(2), stop(3)));
        trip.legs.addAll(planner.plan(31.2, 35.0, 31.3, 35.0, start + 1800, false, 1, null)
                .get(0)
                .legs);
        trip.legs.removeIf(leg -> leg.walk && leg.metres < 15 && leg.fromStop < 0 && leg.from > start);
    }

    private int stop(int code) {
        int stop = 0;
        while (timetable.stopCode[stop] != code) {
            stop++;
        }
        return stop;
    }

    private Trip.Leg car(int from, int to) {
        Trip.Leg leg = new Trip.Leg();
        leg.from = start + 900;
        leg.to = start + 1500;
        leg.fromStop = from;
        leg.toStop = to;
        leg.car = new Trip.Car();
        leg.car.isFlexible = true;
        leg.car.secondsToMeet = 600;
        leg.car.spareSeconds = 300;
        return leg;
    }

    @Test
    public void aCarIsNotABus() {
        assertEquals(2, trip.rideCount());
        assertEquals(1, trip.cars().size());
        assertEquals(
                "two short rides with a free change",
                800,
                Fares.priceOf(timetable, trip).total(Fares.FULL));
    }

    @Test
    public void survivesBeingSaved() {
        String text = TripCodec.encode(timetable, trip, "There", ENDS);
        Trip read = TripCodec.decode(timetable, text).trip;

        assertEquals(text, TripCodec.encode(timetable, read, "There", ENDS));
        assertEquals(600, read.cars().get(0).car.secondsToMeet);
        assertTrue(read.cars().get(0).car.isFlexible);
    }

    @Test
    public void isFollowedOnePartAtATime() {
        RideStage toCar = RideStage.of(timetable, trip, ENDS, "There", false);
        assertNull(toCar.car);
        assertEquals("the first part ends where the driver is", 31.1, toCar.ends[2], 1e-6);
        assertEquals(1, toCar.ride.rideCount());

        RideStage atCar = RideStage.of(timetable, toCar.rest(), ENDS, "There", true);
        assertSame(trip.cars().get(0), atCar.car);
        assertTrue(atCar.isInCar);
        assertEquals("the next part starts where the car stops", 31.2, atCar.ends[0], 1e-6);

        RideStage last = RideStage.of(timetable, atCar.rest(), ENDS, "There", false);
        assertNull(last.car);
        assertNull(last.nextCar);
        assertSame(last.whole, last.ride);
    }

    @Test
    public void onePartCanBeReplaced() {
        List<Trip> parts = trip.parts();
        Trip other = new Trip();
        other.legs.add(parts.get(1).legs.get(0));

        Trip changed = trip.withPart(0, other);

        assertEquals(other.legs.size() + 1 + parts.get(1).legs.size(), changed.legs.size());
        assertEquals(1, changed.cars().size());
    }

    private boolean helps(Trip.Leg car, Trip onward, int secondsSooner) {
        Tremp.Offer offer = new Tremp.Offer();
        offer.busArrival = start + 900;
        offer.bestArrival = offer.busArrival - secondsSooner;
        return Tremp.helpsBefore(
                timetable, new Planner.Options(), null, offer, car, onward, new double[] {ENDS[2], ENDS[3]});
    }

    @Test
    public void aTrempToTheDriverHasToGetTheUserThereSooner() {
        Trip.Leg car = trip.cars().get(0);
        Trip onward = trip.parts().get(1);
        assertTrue("the car goes all the way", helps(car, null, 600));
        assertFalse("there is no earlier bus to catch after it", helps(car, onward, 600));

        car.car.isFlexible = false;
        assertFalse("the driver comes at a fixed time", helps(car, null, 600));
    }
}
