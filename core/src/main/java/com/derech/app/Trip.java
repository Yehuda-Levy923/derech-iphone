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

        long seconds() {
            return to - from;
        }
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
        return legs.get(legs.size() - 1).to;
    }

    long seconds() {
        return arrival() - departure();
    }

    int rideCount() {
        int n = 0;
        for (Leg leg : legs) {
            if (!leg.walk) {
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
            if (!leg.walk) {
                rides.add(leg);
            }
        }
        return rides;
    }
}
