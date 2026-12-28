package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the best time in a whole day to leave the house: the one with the least time on the way.
 *
 * <p>It works in short steps, so that a new search never has to wait for it to finish.
 */
final class BestDay {
    // From this hour until midnight. Few people would choose to leave at night.
    private static final int FIRST_HOUR = 6;
    // A best time is found for each part of the day, in hours.
    private static final int PART = 3;
    private static final int PARTS = (24 - FIRST_HOUR) / PART;
    private static final int MOST_DEPARTURES = 1000;
    private static final int DEPARTURES_A_STEP = 2;
    // Times this close count as equal, and the earliest is best.
    private static final int SAME = 60;
    // For the kinds of route that take longer to find: how many of the fastest departures to look around.
    private static final int LOOKS_PER_PART = 4;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    // Far trips can take long, so stop looking after this. The most promising come first.
    private static final int MOST_LOOKING_MILLIS = 5000;

    final int day;
    /** The best time, followed by the best ones in other parts of the day, soonest first. */
    final List<Trip> trips = new ArrayList<>();
    /** How long the fastest trips of that day usually take, in seconds. */
    long usualSeconds;

    private final Timetable timetable;
    private final Planner planner;
    private final Planner fastPlanner;
    private final Planner.Options options;
    private final double[] ends;
    private final long from;
    private final long until;

    // Every departure of the fastest kind, soonest first.
    private final List<Trip> fastest = new ArrayList<>();
    private boolean isFastestKnown;
    private long lastDeparture;
    // Which of them to look around for the chosen kind, most promising first.
    private final List<Integer> places = new ArrayList<>();
    private int mostPlaces;
    private GapSearch gap;
    private long lookingSince;
    private final List<Trip> candidates = new ArrayList<>();
    private Contest contest;
    private int part = -1;

    /**
     * @param planner for the kind of route the user chose
     * @param now times before this are left out
     */
    BestDay(Timetable timetable, Planner planner, Planner.Options options, double[] ends, int day, long now) {
        this.day = day;
        this.timetable = timetable;
        this.planner = planner;
        this.options = options;
        this.ends = ends;
        fastPlanner = planner.helper(Planner.FAST);
        from = Math.max(now, startOf(day));
        until = IsraelTime.wallMidnight(day + 1) - 60;
    }

    static long startOf(int day) {
        return IsraelTime.wallMidnight(day) + FIRST_HOUR * 3600;
    }

    /** Does the next part of the work. Answers whether there is more. If nothing leaves that day, there are no trips. */
    boolean step() {
        if (!isFastestKnown) {
            if (!findDepartures()) {
                isFastestKnown = true;
                candidates.addAll(fastest);
                chooseWhereToLook();
            }
            return !isFastestKnown || !fastest.isEmpty();
        }
        if (contest == null) {
            if (gap != null || !places.isEmpty() && System.currentTimeMillis() - lookingSince <= MOST_LOOKING_MILLIS) {
                look();
                return true;
            }
            contest = new Contest(candidates);
        }
        if (contest.step()) {
            return true;
        }
        addWinner();
        return nextPart();
    }

    /** About how much of the work is done, from 0 to 1. */
    double progress() {
        double share = options.aim == Planner.FAST ? 0.9 : 0.4;
        if (!isFastestKnown) {
            return fastest.isEmpty() ? 0 : share * (lastDeparture - from) / Math.max(1, until - from);
        }
        double looked = mostPlaces == 0 ? 1 : 1 - (double) places.size() / mostPlaces;
        return contest == null ? share + (0.9 - share) * looked : 0.9;
    }

    private boolean findDepartures() {
        long start = fastest.isEmpty() ? from : lastDeparture + 30;
        if (start > until || fastest.size() >= MOST_DEPARTURES) {
            return false;
        }
        List<Trip> found =
                fastPlanner.departures(ends[0], ends[1], ends[2], ends[3], start, start, until, DEPARTURES_A_STEP);
        for (Trip trip : found) {
            lastDeparture = Math.max(lastDeparture, trip.departure());
        }
        fastest.addAll(found);
        return !found.isEmpty();
    }

    private void chooseWhereToLook() {
        if (fastest.isEmpty()) {
            return;
        }
        Collections.sort(fastest, (a, b) -> Long.compare(a.departure(), b.departure()));
        List<Trip> byLength = new ArrayList<>(fastest);
        Collections.sort(byLength, (a, b) -> Long.compare(a.seconds(), b.seconds()));
        usualSeconds = byLength.get(byLength.size() / 2).seconds();
        if (options.aim == Planner.FAST) {
            return;
        }
        Collections.sort(byLength, (a, b) -> Double.compare(lowestScore(a), lowestScore(b)));
        int[] looks = new int[PARTS];
        for (Trip trip : byLength) {
            boolean isRoomLeft = options.aim == Planner.CHEAP
                    ? places.size() < LOOKS_FOR_CHEAPEST
                    : looks[partOf(trip)] < LOOKS_PER_PART;
            if (isRoomLeft) {
                looks[partOf(trip)]++;
                places.add(fastest.indexOf(trip));
            }
        }
        mostPlaces = places.size();
        lookingSince = System.currentTimeMillis();
    }

    /** Another kind of route can only leave between two of the fastest, so this looks there. */
    private void look() {
        if (gap == null) {
            int index = places.remove(0);
            long start = index == 0 ? from : fastest.get(index - 1).departure() + 30;
            gap = new GapSearch(planner, ends, start - 1800, start, fastest.get(index).departure(), 2);
        }
        Trip found = gap.next();
        if (found != null) {
            candidates.add(found);
        }
        if (gap.isDone) {
            gap = null;
        }
    }

    private void addWinner() {
        Trip winner = contest.winner();
        Trip best = trips.isEmpty() ? winner : trips.get(0);
        // Only a few places are searched for the cheapest, so a dearer one may not be the cheapest then.
        boolean isAsCheap = options.aim != Planner.CHEAP || priceOf(winner) == priceOf(best);
        if (isAsCheap && winner.seconds() <= 2 * best.seconds() + 1800) {
            trips.add(winner);
        }
    }

    /** Goes on to the next part of the day that has any trips. Answers whether there is one. */
    private boolean nextPart() {
        while (++part < PARTS) {
            List<Trip> inPart = new ArrayList<>();
            for (Trip trip : candidates) {
                if (partOf(trip) == part) {
                    inPart.add(trip);
                }
            }
            if (!inPart.isEmpty() && part != partOf(trips.get(0))) {
                contest = new Contest(inPart);
                return true;
            }
        }
        return false;
    }

    private int partOf(Trip trip) {
        return Math.max(0, Math.min(PARTS - 1, (IsraelTime.hourOf(trip.departure()) - FIRST_HOUR) / PART));
    }

    /** Finds the best of some trips. Their risk is only worked out for those that could win, one at a time. */
    private final class Contest {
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
                boolean isNew = !trip.riskAssessed;
                if (isNew) {
                    planner.assessRisks(trip, ends[2], ends[3], 0, 0);
                }
                lowest = Math.min(lowest, score(trip));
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
                if (score(trip) <= lowest + SAME && (best == null || trip.departure() < best.departure())) {
                    best = trip;
                }
            }
            return best;
        }
    }

    private List<Trip> cheapestOf(List<Trip> candidates) {
        int lowest = Integer.MAX_VALUE;
        List<Trip> cheapest = new ArrayList<>();
        for (Trip trip : candidates) {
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

    private int priceOf(Trip trip) {
        return Fares.priceOf(timetable, trip, 0).total(options.fareProfile);
    }

    /** Counts the risk only where the screen warns of it. Otherwise a shorter trip would seem to lose for no reason. */
    private double score(Trip trip) {
        double missDelay = RouteAims.mainRisk(trip) == null ? 0 : trip.expectedMissDelay();
        return trip.seconds() + planner.costForAim(trip) + missDelay;
    }

    private double lowestScore(Trip trip) {
        return trip.riskAssessed ? score(trip) : trip.seconds() + planner.costForAim(trip);
    }
}
