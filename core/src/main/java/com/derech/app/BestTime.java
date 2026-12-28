package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds when to leave for the least time on the way, within the hours after the first departure.
 *
 * <p>It works in short steps, so that a new search never has to wait for it to finish.
 */
final class BestTime {
    private static final int SECONDS_AHEAD = 7200;
    // A wait this long on the way, such as over Shabbat, is worth looking past.
    private static final int LONG_WAIT = 3600;
    // Four minutes of waiting have to save more than a minute on the way.
    private static final int WAIT_SHARE = 4;
    private static final int LEAST_SAVED = 300;
    private static final int MOST_ASKED = 900;
    // How much more walking, changes and risk a time may cost, in the seconds that the search counts.
    private static final int SPARE_COST = 120;
    private static final int MOST_DEPARTURES = 200;
    private static final int DEPARTURES_A_STEP = 3;
    // Other kinds of route take longer to find than the fastest.
    private static final int MOST_OTHERS = 8;
    private static final int MOST_CHEAP = 2;

    /** The first departure. */
    final Trip first;
    /** The best one, which can be the first. */
    Trip trip;
    /** Until when every departure was compared, or 0 if there were too many. */
    long until;

    private final Timetable timetable;
    private final Planner planner;
    private final Planner fastPlanner;
    private final int aim;
    private final int fareProfile;
    private final double[] ends;

    // The fastest trips that leave after the first one, soonest first.
    private final List<Trip> later = new ArrayList<>();
    private long lastDeparture;
    // The same by how good they could be, once all are found.
    private List<Trip> promising;
    private int next;
    private int othersLeft;
    // Between which times to look for the chosen kind of route, or 0, and what was found there.
    private long gapStart;
    private long gapEnd;
    private final List<Trip> inGap = new ArrayList<>();
    private int triesLeft;

    /**
     * @param planner for the kind of route the user chose
     * @param firstTrip the first way to go, of that kind, with a ride
     * @param fastest the first departures of the fastest kind
     */
    BestTime(
            Timetable timetable,
            Planner planner,
            Planner.Options options,
            Trip firstTrip,
            List<Trip> fastest,
            double[] ends) {
        this.timetable = timetable;
        this.planner = planner;
        fastPlanner = planner.helper(Planner.FAST);
        aim = options.aim;
        fareProfile = options.fareProfile;
        othersLeft = aim == Planner.CHEAP ? MOST_CHEAP : MOST_OTHERS;
        this.ends = ends;
        // The screen may be showing the original.
        first = trip = firstTrip.copy();
        until = endOfComparison(firstTrip);
        lastDeparture = first.departure();
        for (Trip fast : fastest) {
            if (fast.rideCount() > 0 && !fast.fewerRides && fast.departure() > first.departure()) {
                addLater(fast.copy());
            }
        }
    }

    private static long endOfComparison(Trip trip) {
        long end = trip.departure() + SECONDS_AHEAD;
        List<Trip.Leg> rides = trip.rides();
        for (int i = 1; i < rides.size(); i++) {
            if (rides.get(i).from - rides.get(i - 1).to >= LONG_WAIT) {
                end = Math.max(end, rides.get(i).from);
            }
        }
        return end;
    }

    private void addLater(Trip fast) {
        lastDeparture = Math.max(lastDeparture, fast.departure());
        if (fast.departure() <= until) {
            later.add(fast);
        }
    }

    /** Does the next part of the work. Answers whether there is more. */
    boolean step() {
        if (promising == null) {
            if (lastDeparture >= until || later.size() >= MOST_DEPARTURES || !findDepartures()) {
                rankDepartures();
            }
            return true;
        }
        if (gapEnd > 0) {
            searchGap();
            return true;
        }
        return compareNext();
    }

    private boolean findDepartures() {
        long from = lastDeparture + 30;
        List<Trip> found = fastPlanner.departures(
                ends[0], ends[1], ends[2], ends[3], from, from, until, DEPARTURES_A_STEP);
        for (Trip fast : found) {
            addLater(fast);
        }
        return !found.isEmpty();
    }

    private void rankDepartures() {
        Collections.sort(later, (a, b) -> Long.compare(a.departure(), b.departure()));
        promising = new ArrayList<>(later);
        Collections.sort(promising, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
    }

    /**
     * Nothing that leaves in time for a fast trip, but after the one before it, takes less time than
     * that trip. So this starts with the most promising and stops once no other can be better.
     */
    private boolean compareNext() {
        while (next < promising.size()) {
            Trip fast = promising.get(next++);
            if (lowestScore(fast) >= score(trip)) {
                return false;
            }
            if (saved(fast) < leastSaved() || lowestScore(fast) >= lowestScore(first)) {
                continue;
            }
            if (!consider(fast)) {
                if (othersLeft <= 0) {
                    until = 0;
                    return false;
                }
                int index = later.indexOf(fast);
                gapStart = (index == 0 ? first : later.get(index - 1)).departure() + 30;
                gapEnd = fast.departure();
                inGap.clear();
                triesLeft = othersLeft * 2;
            }
            return true;
        }
        return false;
    }

    /** Looks for the next trip of the chosen kind that leaves in the gap. */
    private void searchGap() {
        List<Trip> found =
                planner.departures(ends[0], ends[1], ends[2], ends[3], first.departure(), gapStart, gapEnd, 1);
        triesLeft--;
        if (found.isEmpty()) {
            // A gap with nothing in it counts as one trip too.
            othersLeft -= inGap.isEmpty() ? 1 : 0;
            gapEnd = 0;
            return;
        }
        Trip other = found.get(0);
        // Leaving a little later for the same buses isn't another trip.
        if (inGap.stream().noneMatch(other::sameRides)) {
            inGap.add(other);
            othersLeft--;
            consider(other);
        }
        gapStart = Math.max(gapStart, other.departure()) + 30;
        if (othersLeft <= 0) {
            until = 0;
        }
        if (othersLeft <= 0 || triesLeft <= 0 || gapStart > gapEnd) {
            gapEnd = 0;
        }
    }

    /** Returns whether the trip suits the user's choice as well as the first. Keeps it if it is the best so far. */
    private boolean consider(Trip candidate) {
        assess(first);
        assess(candidate);
        boolean suits = aim == Planner.CHEAP
                ? price(candidate) <= price(first)
                : planner.costForAim(candidate) <= planner.costForAim(first) + SPARE_COST;
        boolean isWorthTheWait = saved(candidate) >= leastSaved() && lowestScore(candidate) < lowestScore(first);
        if (suits && isWorthTheWait && score(candidate) < score(trip)) {
            trip = candidate;
        }
        return suits;
    }

    private void assess(Trip candidate) {
        if (!candidate.riskAssessed) {
            planner.assessRisks(candidate, ends[2], ends[3], 0, 0);
        }
    }

    private int price(Trip candidate) {
        return Fares.priceOf(timetable, candidate, 0).total(fareProfile);
    }

    private double score(Trip candidate) {
        assess(candidate);
        return lowestScore(candidate) + candidate.expectedMissDelay();
    }

    private double lowestScore(Trip candidate) {
        return candidate.seconds() + (double) (candidate.departure() - first.departure()) / WAIT_SHARE;
    }

    /** How much less time on the way is worth mentioning. */
    private long leastSaved() {
        return Math.max(LEAST_SAVED, Math.min(MOST_ASKED, first.seconds() / 10));
    }

    private long saved(Trip candidate) {
        return first.seconds() - candidate.seconds();
    }
}
