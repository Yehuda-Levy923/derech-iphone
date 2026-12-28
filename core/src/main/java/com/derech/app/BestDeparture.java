package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the best time to leave the house within a range of times: the one with the least time on the way.
 *
 * <p>It works in short steps, so that a new search never has to wait for it to finish.
 */
final class BestDeparture {
    // For the kinds of route that take longer to find: how many of the fastest departures to look around.
    private static final int LOOKS_PER_PART = 4;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    // Far trips can take long, so stop looking after this. The most promising come first.
    private static final int MOST_LOOKING_MILLIS = 5000;

    final TimeRange range;
    /** The best time, followed by the best ones in other parts of the range, soonest first. */
    final List<Trip> trips = new ArrayList<>();
    /** How long the fastest trips in the range usually take, in seconds. */
    long usualSeconds;

    private final DepartureSearch search;
    private final int aim;
    private boolean isFastestKnown;
    // Which of the fastest to look around for the chosen kind, most promising first.
    private final List<Trip> places = new ArrayList<>();
    private int mostPlaces;
    private long lookingSince;
    private DepartureSearch.Contest contest;
    private int part = -1;

    /**
     * @param planner for the kind of route the user chose
     * @param now times before this are left out
     */
    BestDeparture(
            Timetable timetable, Planner planner, Planner.Options options, double[] ends, TimeRange range, long now) {
        this.range = range;
        aim = options.aim;
        search = new DepartureSearch(timetable, planner, options, ends, Math.max(now, range.start()), range.end());
    }

    /** Does the next part of the work. Answers whether there is more. If nothing leaves in the range, there are no trips. */
    boolean step() {
        if (!isFastestKnown) {
            if (!search.findFastest()) {
                isFastestKnown = true;
                chooseWhereToLook();
            }
            return !isFastestKnown || !search.candidates.isEmpty();
        }
        if (contest == null) {
            if (search.isLooking()) {
                search.look();
                return true;
            }
            if (!places.isEmpty() && System.currentTimeMillis() - lookingSince <= MOST_LOOKING_MILLIS) {
                search.lookAround(places.remove(0));
                return true;
            }
            contest = search.new Contest(search.candidates);
        }
        if (contest.step()) {
            return true;
        }
        addWinner();
        return nextPart();
    }

    /** About how much of the work is done, from 0 to 1. */
    double progress() {
        double share = aim == Planner.FAST ? 0.9 : 0.4;
        if (!isFastestKnown) {
            return share * search.progress();
        }
        double looked = mostPlaces == 0 ? 1 : 1 - (double) places.size() / mostPlaces;
        return contest == null ? share + (0.9 - share) * looked : 0.9;
    }

    private void chooseWhereToLook() {
        if (search.candidates.isEmpty()) {
            return;
        }
        List<Trip> byLength = new ArrayList<>(search.candidates);
        Collections.sort(byLength, (a, b) -> Long.compare(a.seconds(), b.seconds()));
        usualSeconds = byLength.get(byLength.size() / 2).seconds();
        if (aim == Planner.FAST) {
            return;
        }
        Collections.sort(byLength, (a, b) -> Double.compare(search.lowestScore(a), search.lowestScore(b)));
        int[] looks = new int[TimeRange.MOST_PARTS];
        for (Trip trip : byLength) {
            boolean isRoomLeft =
                    aim == Planner.CHEAP ? places.size() < LOOKS_FOR_CHEAPEST : looks[partOf(trip)] < LOOKS_PER_PART;
            if (isRoomLeft) {
                looks[partOf(trip)]++;
                places.add(trip);
            }
        }
        mostPlaces = places.size();
        lookingSince = System.currentTimeMillis();
    }

    private void addWinner() {
        Trip winner = contest.winner();
        Trip best = trips.isEmpty() ? winner : trips.get(0);
        // Only a few places are searched for the cheapest, so a dearer one may not be the cheapest then.
        boolean isAsCheap = aim != Planner.CHEAP || search.priceOf(winner) == search.priceOf(best);
        if (isAsCheap && winner.seconds() <= 2 * best.seconds() + 1800) {
            trips.add(winner);
        }
    }

    /** Goes on to the next part of the range that has any trips. Answers whether there is one. */
    private boolean nextPart() {
        while (++part < TimeRange.MOST_PARTS) {
            List<Trip> inPart = new ArrayList<>();
            for (Trip trip : search.candidates) {
                if (partOf(trip) == part) {
                    inPart.add(trip);
                }
            }
            if (!inPart.isEmpty() && part != partOf(trips.get(0))) {
                contest = search.new Contest(inPart);
                return true;
            }
        }
        return false;
    }

    private int partOf(Trip trip) {
        return range.partOf((int) (trip.departure() - range.start()) + range.from);
    }
}
