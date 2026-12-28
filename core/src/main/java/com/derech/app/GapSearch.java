package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** Looks for trips that leave between two times, one after another, so that other work can go in between. */
final class GapSearch {
    private final Planner planner;
    private final double[] ends;
    private final long when;
    private final long until;
    private final int most;
    private final List<Trip> found = new ArrayList<>();
    private long from;
    private int triesLeft;

    boolean isDone;

    /**
     * @param when since when the rider could have left, which makes the first bus easier to catch
     * @param most how many to find
     */
    GapSearch(Planner planner, double[] ends, long when, long from, long until, int most) {
        this.planner = planner;
        this.ends = ends;
        this.when = when;
        this.from = from;
        this.until = until;
        this.most = most;
        triesLeft = most * 2;
    }

    int found() {
        return found.size();
    }

    boolean isFull() {
        return found.size() >= most;
    }

    /** Looks for the next trip. Answers null if there is none, or only the same buses again. */
    Trip next() {
        List<Trip> next = planner.departures(ends[0], ends[1], ends[2], ends[3], when, from, until, 1);
        triesLeft--;
        if (next.isEmpty()) {
            isDone = true;
            return null;
        }
        Trip trip = next.get(0);
        from = Math.max(from, trip.departure()) + 30;
        boolean isNew = true;
        for (Trip other : found) {
            isNew &= !other.sameRides(trip);
        }
        if (isNew) {
            found.add(trip);
        }
        isDone = isFull() || triesLeft <= 0 || from > until;
        return isNew ? trip : null;
    }
}
