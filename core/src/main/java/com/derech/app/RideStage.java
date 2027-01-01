package com.derech.app;

import java.util.List;

/**
 * What a followed trip comes down to right now: the buses up to the next car or the destination, or
 * that car. What is over is taken off the trip, so the next thing always comes first.
 */
final class RideStage {
    final Trip whole;
    /** The part with buses to follow: this one, or the one after the car. */
    final Trip ride;
    /** Where that part starts and ends. */
    final double[] ends;

    final String name;

    /** The ride to get into or to get out of now, or null. */
    final Trip.Leg car;

    final boolean isInCar;
    /** The ride at the end of this part, or null. */
    final Trip.Leg nextCar;

    /** Where the whole trip starts and ends. */
    final double[] wholeEnds;

    final String wholeName;

    private RideStage(
            Trip whole,
            Trip ride,
            double[] ends,
            String name,
            Trip.Leg car,
            boolean isInCar,
            Trip.Leg nextCar,
            double[] wholeEnds,
            String wholeName) {
        this.whole = whole;
        this.ride = ride;
        this.ends = ends;
        this.name = name;
        this.car = car;
        this.isInCar = isInCar;
        this.nextCar = nextCar;
        this.wholeEnds = wholeEnds;
        this.wholeName = wholeName;
    }

    static RideStage of(Timetable timetable, Trip whole, double[] ends, String name, boolean isInCar) {
        List<Trip.Leg> cars = whole.cars();
        if (cars.isEmpty()) {
            return new RideStage(whole, whole, ends, name, null, false, null, ends, name);
        }
        List<Trip> parts = whole.parts();
        boolean isAtCar = parts.get(0).legs.isEmpty();
        Trip.Leg car = isAtCar ? cars.get(0) : null;
        int index = isAtCar ? 1 : 0;
        Trip.Leg nextCar = index < cars.size() ? cars.get(index) : null;
        double[] start = isAtCar ? placeAfter(timetable, car, ends) : new double[] {ends[0], ends[1]};
        double[] goal = nextCar == null ? new double[] {ends[2], ends[3]} : placeBefore(timetable, nextCar, ends);
        Trip ride = parts.get(index);
        if (ride.legs.isEmpty()) {
            // The car goes all the way.
            Trip.Leg atDestination = new Trip.Leg();
            atDestination.walk = true;
            atDestination.from = atDestination.to = car.to + car.car.spareSeconds;
            ride.legs.add(atDestination);
        }
        return new RideStage(
                whole,
                ride,
                new double[] {start[0], start[1], goal[0], goal[1]},
                nextCar == null || nextCar.fromStop < 0 ? name : Names.stopWithCode(timetable, nextCar.fromStop),
                car,
                car != null && isInCar,
                nextCar,
                ends,
                name);
    }

    /** Where to get into a car. */
    static double[] placeBefore(Timetable timetable, Trip.Leg car, double[] ends) {
        return placeOf(timetable, car.fromStop, ends[0], ends[1]);
    }

    /** Where to get out of a car. */
    static double[] placeAfter(Timetable timetable, Trip.Leg car, double[] ends) {
        return placeOf(timetable, car.toStop, ends[2], ends[3]);
    }

    private static double[] placeOf(Timetable timetable, int stop, double lat, double lon) {
        return stop < 0
                ? new double[] {lat, lon}
                : new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6};
    }

    double[] meetingPlace(Timetable timetable) {
        return placeBefore(timetable, car == null ? nextCar : car, wholeEnds);
    }

    String meetingName(Timetable timetable) {
        int stop = (car == null ? nextCar : car).fromStop;
        return stop < 0 ? "Where you started" : Names.stopWithCode(timetable, stop);
    }

    /** What is left of the trip after the buses to the next car, or after the car. */
    Trip rest() {
        Trip rest = new Trip();
        rest.aim = whole.aim;
        rest.midway = whole.midway || car == null && ride.rideCount() > 0;
        int next = whole.legs.indexOf(car == null ? nextCar : car) + (car == null ? 0 : 1);
        rest.legs.addAll(whole.legs.subList(next, whole.legs.size()));
        return rest;
    }

    /** The whole trip with another way in place of the part that is followed. */
    Trip with(Trip other) {
        return whole.cars().isEmpty() ? other : whole.withPart(car == null ? 0 : 1, other);
    }

    /** When the car is where the user gets out, if they are where they get in at a time. */
    static long outAt(Trip.Leg car, long there) {
        return Math.max(there, car.from) + car.seconds();
    }

    /** When the destination is reached, if the user can get in or out at a time. */
    long arrivalAfter(Trip.Leg ride, long outAt) {
        int next = whole.legs.indexOf(ride) + 1;
        for (int i = next; i < whole.legs.size(); i++) {
            if (!whole.legs.get(i).walk) {
                // A bus that is caught sets the time from there on.
                return whole.arrival();
            }
        }
        return outAt
                + ride.car.spareSeconds
                + (next < whole.legs.size() ? whole.legs.get(next).seconds() : 0);
    }
}
