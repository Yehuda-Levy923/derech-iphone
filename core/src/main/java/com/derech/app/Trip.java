package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** A planned route. Times are in epoch seconds. */
final class Trip {
    final List<Leg> legs = new ArrayList<>();
    // Set when the trip continues from a stop, such as after a ride on the current bus.
    int startStop = -1;
    long startTime;
    // Offered for having fewer rides rather than for being fast.
    boolean fewerRides;
    // True if it starts partway through a journey, so its price is unknown.
    boolean midway;

    // What it was chosen for, one of the aims in {@link Planner}.
    int aim;

    final List<Risk> risks = new ArrayList<>();
    boolean riskAssessed;
    // Combined cost of all risks, in seconds.
    double riskCost;

    static final class Leg {
        boolean walk;
        /** The details of a ride in someone's car, or null. */
        Car car;

        long from;
        long to;
        int fromStop = -1;
        int toStop = -1;
        int metres; // for walks
        int line = -1;
        int trip;
        int day;
        int board;
        int alight; // for rides
        int delay;
        boolean live;

        boolean isBus() {
            return !walk && car == null;
        }

        long seconds() {
            return to - from;
        }
    }

    /** A ride in someone's car. Its leg goes from -1 if that is where the trip starts, and to -1 at the destination. */
    static final class Car {
        /** Whether the driver sets off so as to be there when the user is, rather than at a fixed time. */
        boolean isFlexible;
        /** How long the driver needs to the place to meet, or 0 if they start together. */
        int secondsToMeet;
        /** Time added for traffic. */
        int spareSeconds;
    }

    /** The trip before each car, and after the last one, as trips of their own. */
    List<Trip> parts() {
        List<Trip> parts = new ArrayList<>();
        Trip part = new Trip();
        part.aim = aim;
        part.midway = midway;
        for (Leg leg : legs) {
            if (leg.car == null) {
                part.legs.add(leg);
                continue;
            }
            parts.add(part);
            part = new Trip();
            part.aim = aim;
            part.startStop = leg.toStop;
            part.startTime = leg.to + leg.car.spareSeconds;
        }
        parts.add(part);
        return parts;
    }

    List<Leg> cars() {
        List<Leg> cars = new ArrayList<>();
        for (Leg leg : legs) {
            if (leg.car != null) {
                cars.add(leg);
            }
        }
        return cars;
    }

    /** This trip with another way for one of its {@link #parts}. */
    Trip withPart(int index, Trip part) {
        List<Trip> parts = parts();
        parts.set(index, part);
        List<Leg> cars = cars();
        Trip whole = new Trip();
        whole.aim = aim;
        whole.midway = midway || part.midway;
        for (int i = 0; i < parts.size(); i++) {
            whole.legs.addAll(parts.get(i).legs);
            if (i < cars.size()) {
                whole.legs.add(cars.get(i));
            }
        }
        return whole;
    }

    /** A copy whose risks can be assessed separately. */
    Trip copy() {
        Trip copy = new Trip();
        copy.legs.addAll(legs);
        copy.startStop = startStop;
        copy.startTime = startTime;
        copy.fewerRides = fewerRides;
        copy.midway = midway;
        copy.aim = aim;
        return copy;
    }

    /** A ride that could be missed, and what happens then. */
    static final class Risk {
        int legIndex;
        double chance;
        long delayIfMissed;
        boolean firstBus;
        // The best way on, or null.
        Trip alternative;
    }

    /** Chance of missing at least one transfer. */
    double missChance() {
        double allMade = 1;
        for (Risk risk : risks) {
            if (!risk.firstBus) {
                allMade *= 1 - risk.chance;
            }
        }
        return 1 - allMade;
    }

    /** How much later than planned missed transfers would make the arrival, on average. */
    double expectedMissDelay() {
        double seconds = 0;
        for (Risk risk : risks) {
            if (!risk.firstBus) {
                seconds += risk.chance * risk.delayIfMissed;
            }
        }
        return seconds;
    }

    long departure() {
        return legs.get(0).from;
    }

    long arrival() {
        Leg last = legs.get(legs.size() - 1);
        return last.to + (last.car == null ? 0 : last.car.spareSeconds);
    }

    long seconds() {
        return arrival() - departure();
    }

    int rideCount() {
        int n = 0;
        for (Leg leg : legs) {
            if (leg.isBus()) {
                n++;
            }
        }
        return n;
    }

    long walkSeconds() {
        long seconds = 0;
        for (Leg leg : legs) {
            if (leg.walk && leg.metres >= 15) {
                seconds += leg.seconds();
            }
        }
        return seconds;
    }

    int walkMetres() {
        int total = 0;
        for (Leg leg : legs) {
            if (leg.walk) {
                total += leg.metres;
            }
        }
        return total;
    }

    boolean sameRides(Trip other) {
        List<Leg> mine = rides();
        List<Leg> theirs = other.rides();
        if (mine.size() != theirs.size()) {
            return false;
        }
        if (mine.isEmpty()) {
            return true;
        }
        for (int i = 0; i < mine.size(); i++) {
            if (mine.get(i).trip != theirs.get(i).trip || mine.get(i).day != theirs.get(i).day) {
                return false;
            }
        }
        return true;
    }

    List<Leg> rides() {
        List<Leg> rides = new ArrayList<>();
        for (Leg leg : legs) {
            if (leg.isBus()) {
                rides.add(leg);
            }
        }
        return rides;
    }
}
