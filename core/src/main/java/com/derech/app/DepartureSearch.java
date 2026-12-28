package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The departures on one day within a range of times, and how good each is for the chosen kind of route.
 *
 * <p>It works in short steps, so that a new search never has to wait for it to finish.
 */
final class DepartureSearch {
    // Times this close count as equal, and the earliest is best.
    static final int SAME = 60;
    private static final int MOST_DEPARTURES = 1000;
    private static final int DEPARTURES_A_STEP = 2;
    private static final int LONGEST_WAIT = 4 * 3600;

    /** Trips worth comparing. For other kinds than the fastest, {@link #lookAround} adds more. */
    final List<Trip> candidates = new ArrayList<>();

    private final Timetable timetable;
    private final Planner planner;
    private final Planner.Options options;
    private final double[] ends;
    private final long from;
    private final long until;

    private Planner fastPlanner;
    // Every departure of the fastest kind, soonest first.
    private final List<Trip> fastest = new ArrayList<>();
    private long lastDeparture;
    private final Set<Integer> lookedAround = new HashSet<>();
    private GapSearch gap;

    /**
     * @param planner for the kind of route the user chose
     */
    DepartureSearch(
            Timetable timetable, Planner planner, Planner.Options options, double[] ends, long from, long until) {
        this.timetable = timetable;
        this.planner = planner;
        this.options = options;
        this.ends = ends;
        this.from = from;
        this.until = until;
    }

    /** Finds the next departures of the fastest kind. Answers whether there may be more. */
    boolean findFastest() {
        if (fastPlanner == null) {
            fastPlanner = planner.helper(Planner.FAST);
        }
        long start = fastest.isEmpty() ? from : lastDeparture + 30;
        if (start <= until && fastest.size() < MOST_DEPARTURES) {
            List<Trip> found =
                    fastPlanner.departures(ends[0], ends[1], ends[2], ends[3], start, start, until, DEPARTURES_A_STEP);
            for (Trip trip : found) {
                lastDeparture = Math.max(lastDeparture, trip.departure());
            }
            fastest.addAll(found);
            if (!found.isEmpty()) {
                return true;
            }
        }
        fastPlanner = null;
        Collections.sort(fastest, (a, b) -> Long.compare(a.departure(), b.departure()));
        for (Trip trip : fastest) {
            addCandidate(trip);
        }
        return false;
    }

    /** About how much of the range the fastest departures are known for, from 0 to 1. */
    double progress() {
        return fastest.isEmpty() ? 0 : (double) (lastDeparture - from) / Math.max(1, until - from);
    }

    /** Starts to look for the chosen kind, with one of the fastest or up to the one before it. */
    void lookAround(Trip trip) {
        int index = fastest.indexOf(trip);
        if (index < 0 || !lookedAround.add(index)) {
            return;
        }
        // Another kind of route can only leave between two of the fastest.
        long start = index == 0 ? from : fastest.get(index - 1).departure() + 30;
        startLooking(start, trip.departure(), 2);
    }

    /** Starts to look for a trip of the chosen kind for someone who leaves at this time or later. */
    void lookFrom(long start) {
        startLooking(start, until, 1);
    }

    private void startLooking(long start, long lastStart, int most) {
        // A new planner each time, since one that has searched for the cheapest keeps a lot of memory.
        gap = new GapSearch(planner.helper(options.aim), ends, start - 1800, start, lastStart, most);
    }

    boolean isLooking() {
        return gap != null;
    }

    void look() {
        Trip found = gap.next();
        if (found != null) {
            addCandidate(found);
        }
        if (gap.isDone) {
            gap = null;
        }
    }

    /** Leaves out trips that wait for hours on the way, such as over Shabbat or until morning. */
    private void addCandidate(Trip trip) {
        List<Trip.Leg> rides = trip.rides();
        for (int i = 1; i < rides.size(); i++) {
            if (rides.get(i).from - rides.get(i - 1).to > LONGEST_WAIT) {
                return;
            }
        }
        candidates.add(trip);
    }

    /** Finds the best of some trips. Their risk is only worked out for those that could win, one at a time. */
    final class Contest {
        private final List<Trip> sorted;
        private final List<Trip> likely = new ArrayList<>();
        private double lowest = Double.MAX_VALUE;

        Contest(List<Trip> trips) {
            sorted = options.aim == Planner.CHEAP ? cheapestOf(trips) : new ArrayList<>(trips);
            Collections.sort(sorted, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
        }

        /** Answers whether there is more to do. */
        boolean step() {
            while (likely.size() < sorted.size()) {
                Trip trip = sorted.get(likely.size());
                if (lowestScore(trip) > lowest + SAME) {
                    return false;
                }
                boolean isNew = assessRisks(trip);
                lowest = Math.min(lowest, lowestScore(trip));
                likely.add(trip);
                if (isNew) {
                    return true;
                }
            }
            return false;
        }

        Trip winner() {
            Trip best = null;
            for (Trip trip : likely) {
                if (lowestScore(trip) <= lowest + SAME && (best == null || trip.departure() < best.departure())) {
                    best = trip;
                }
            }
            return best;
        }
    }

    private List<Trip> cheapestOf(List<Trip> trips) {
        int lowest = Integer.MAX_VALUE;
        List<Trip> cheapest = new ArrayList<>();
        for (Trip trip : trips) {
            int price = priceOf(trip);
            if (price < lowest) {
                lowest = price;
                cheapest.clear();
            }
            if (price == lowest) {
                cheapest.add(trip);
            }
        }
        return cheapest;
    }

    int priceOf(Trip trip) {
        return Fares.priceOf(timetable, trip, 0).total(options.fareProfile);
    }

    /** Answers whether they weren't known yet. */
    boolean assessRisks(Trip trip) {
        if (trip.riskAssessed) {
            return false;
        }
        planner.assessRisks(trip, ends[2], ends[3], 0, 0);
        return true;
    }

    /**
     * The score, or the least it can be while the risk isn't known. Counts the risk only where the screen warns of it.
     * Otherwise a shorter trip would seem to lose for no reason.
     */
    double lowestScore(Trip trip) {
        double missDelay = trip.riskAssessed && RouteAims.mainRisk(trip) != null ? trip.expectedMissDelay() : 0;
        return trip.seconds() + planner.costForAim(trip) + missDelay;
    }
}
