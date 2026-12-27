package com.derech.app;

/**
 * Estimates the chance of missing a connection, and how far to trust a bus that isn't reporting.
 */
final class MissChance {
    private static final double[] TAIL_COEFFICIENTS = {1.330274429, -1.821255978, 1.781477937, -0.356563782, 0.319381530
    };

    /** Chance that the arriving bus is too late for the next one, from 0 to 1. */
    static double chanceOfMissing(
            Timetable timetable,
            UsualDelays usual,
            Trip.Leg arrivingLeg,
            LegTracker.LegTimes arrivingTimes,
            int walkSeconds,
            Trip.Leg leavingLeg,
            LegTracker.LegTimes leavingTimes,
            long now) {
        double[] arriving =
                delaySpread(timetable, usual, arrivingLeg, arrivingTimes, arrivingLeg.alight, arrivingTimes.to, now);
        double[] leaving =
                delaySpread(timetable, usual, leavingLeg, leavingTimes, leavingLeg.board, leavingTimes.from, now);
        double earlyBy = leaving[0];
        if (leavingLeg.board == 0 && earlyBy < 0) {
            // Buses don't leave their first stop early.
            earlyBy = 0;
        }
        double gap = leavingTimes.from + earlyBy - (arrivingTimes.to + arriving[0] + walkSeconds);
        return normalTail(gap / Math.sqrt(arriving[1] * arriving[1] + leaving[1] * leaving[1]));
    }

    /**
     * Mean delay and standard deviation, in seconds.
     *
     * <p>Live times get less certain the further ahead they are. Scheduled times use the line's
     * usual delay, or an estimate that grows along the route.
     */
    private static double[] delaySpread(
            Timetable timetable,
            UsualDelays usual,
            Trip.Leg leg,
            LegTracker.LegTimes times,
            int at,
            long time,
            long now) {
        return delaySpread(timetable, usual, leg.line, leg.trip, leg.day, at, times.live, time, now);
    }

    static double[] delaySpread(
            Timetable timetable,
            UsualDelays usual,
            int line,
            int trip,
            int day,
            int at,
            boolean live,
            long time,
            long now) {
        int type = timetable.routeType[timetable.routeOf(line)];
        boolean rail = type != 3 && type != 8;
        if (live) {
            double ahead = Math.max(0, Math.min(3600, time - now));
            return new double[] {0, rail ? 30 + 0.04 * ahead : 40 + 0.12 * ahead};
        }
        UsualDelays.Stat stat = usual == null || usual.size == 0 ? null : usual.get(timetable, line, trip, day, at);
        if (stat != null) {
            return new double[] {stat.mean, Math.max(rail ? 30 : 60, stat.spread * 1.25)};
        }
        double driven = timetable.arrival(trip, at) - timetable.departure(trip, 0);
        return rail
                ? new double[] {20, 60 + 0.02 * driven}
                : new double[] {Math.min(180, 20 + 0.04 * driven), Math.min(420, 80 + 0.1 * driven)};
    }

    /** Upper tail of the standard normal distribution (Abramowitz and Stegun 26.2.17). */
    static double normalTail(double deviations) {
        double x = Math.abs(deviations);
        double t = 1 / (1 + 0.2316419 * x);
        double sum = 0;
        for (double coefficient : TAIL_COEFFICIENTS) {
            sum = (sum + coefficient) * t;
        }
        double above = Math.exp(-x * x / 2) / Math.sqrt(2 * Math.PI) * sum;
        return deviations >= 0 ? above : 1 - above;
    }

    static LegTracker.LegTimes scheduledTimes(Trip.Leg leg) {
        LegTracker.LegTimes times = new LegTracker.LegTimes();
        times.from = leg.from;
        times.to = leg.to;
        times.live = leg.live;
        return times;
    }

    static String describe(double chance) {
        if (chance < 0.02) {
            return "Very unlikely to miss it";
        }
        if (chance > 0.95) {
            return "You'll most likely miss it";
        }
        int percent = chance < 0.1 ? Math.max(2, (int) Math.round(chance * 100)) : (int) Math.round(chance * 20) * 5;
        return "About " + percent + "% chance of missing it";
    }

    static final class Doubt {
        // Percentage of the operator's scheduled buses that are reporting.
        int reportingShare;
        String text;

        boolean isStrong() {
            return reportingShare >= 80;
        }
    }

    /** Returns null if there is no reason to doubt that the bus will come. */
    static Doubt doubtAbout(
            Timetable timetable, LiveFeed feed, int line, int trip, int day, boolean alreadyKnown, long now) {
        if (feed == null || alreadyKnown || feed.busOn(trip, day) != null) {
            return null;
        }
        int route = timetable.routeOf(line);
        if (timetable.routeType[route] != 3) {
            return null;
        }
        long midnight = IsraelTime.midnight(day);
        if (feed.snapshotAt < midnight + timetable.departure(trip, 0) + 240
                || now > midnight + timetable.arrival(trip, timetable.patternLength(timetable.linePattern[line]) - 1)) {
            return null;
        }
        int share = feed.reportingShare(timetable, timetable.routeAgency[route]);
        if (share < 0) {
            return null;
        }
        Doubt doubt = new Doubt();
        doubt.reportingShare = share;
        String operator = Names.operatorName(timetable, route);
        String at = IsraelTime.formatTime(midnight + timetable.departure(trip, 0));
        doubt.text = share >= 80
                ? "May not be coming. It was due to set out at "
                        + at
                        + " and isn't reporting, while "
                        + share
                        + " in 100 of "
                        + operator
                        + "'s buses are."
                : share >= 50
                        ? "No sign of it since it was due out at "
                                + at
                                + ". It may still come: only "
                                + share
                                + " in 100 of "
                                + operator
                                + "'s buses are reporting."
                        : "Not reporting, but neither are most of " + operator + "'s buses now, so that says little.";
        return doubt;
    }
}
