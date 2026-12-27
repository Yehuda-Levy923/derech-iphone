package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Works out which bus the user is on. */
final class RunFinder {
    static final class Run {
        int line;
        int trip;
        int day;
        int passed;
        boolean live;
        // Delay in seconds, inferred from the location if the bus isn't reporting.
        int delay;
        // Difference from the expected time, for sorting.
        int mismatch;
        // Distance from the route, or -1 if the location doesn't match it.
        int metresFromRoad = -1;
    }

    /**
     * Runs that should be at this location now, most likely first. Reporting buses have to be
     * within three minutes of it; others may be up to 15 minutes late.
     *
     * @param bearing direction of travel in degrees, or -1
     */
    static List<Run> runsNear(
            Timetable timetable, LiveFeed live, double lat, double lon, float accuracy, float bearing, long now) {
        int x = Timetable.toX(lon);
        int y = Timetable.toY(lat);
        int reach = (int) Math.min(250, Math.max(90, accuracy + 60));
        IntList near = new IntList(256);
        timetable.stopsWithin(x, y, 2500, near);
        Set<Integer> patterns = new HashSet<>();
        for (int k = 0; k < near.size; k += 2) {
            for (int entry = timetable.stopLinesStart[near.items[k]];
                    entry < timetable.stopLinesStart[near.items[k] + 1];
                    entry++) {
                patterns.add(timetable.linePattern[timetable.stopLine[entry]]);
            }
        }
        Map<Integer, List<Integer>> lines = new HashMap<>();
        for (int k = 0; k < near.size; k += 2) {
            for (int entry = timetable.stopLinesStart[near.items[k]];
                    entry < timetable.stopLinesStart[near.items[k] + 1];
                    entry++) {
                int line = timetable.stopLine[entry];
                List<Integer> linesHere = lines.get(timetable.linePattern[line]);
                if (linesHere == null) {
                    lines.put(timetable.linePattern[line], linesHere = new ArrayList<>());
                }
                if (!linesHere.contains(line)) {
                    linesHere.add(line);
                }
            }
        }
        List<Run> out = new ArrayList<>();
        int today = IsraelTime.dayOf(now);
        for (int pattern : patterns) {
            double[] place = project(timetable, pattern, x, y, reach, bearing);
            if (place == null) {
                continue;
            }
            int segment = (int) place[0];
            for (int line : lines.get(pattern)) {
                for (int day = today - 1; day <= today; day++) {
                    long midnight = IsraelTime.midnight(day);
                    for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                        if (!timetable.runsOn(trip, day)) {
                            continue;
                        }
                        long due = midnight
                                + timetable.departure(trip, segment)
                                + (long) (place[1]
                                        * (timetable.arrival(trip, segment + 1) - timetable.departure(trip, segment)));
                        if (due > now + 900 || due < now - 5400) {
                            continue;
                        }
                        LiveFeed.Bus bus = live == null ? null : live.busOn(trip, day);
                        int sinceDue = (int) (now - due);
                        if (bus != null ? Math.abs(sinceDue - bus.delay) > 180 : sinceDue < -90 || sinceDue > 900) {
                            continue;
                        }
                        Run run = new Run();
                        run.line = line;
                        run.trip = trip;
                        run.day = day;
                        run.passed = segment;
                        run.live = bus != null;
                        run.delay = bus != null ? bus.delay : sinceDue;
                        run.metresFromRoad = (int) place[2];
                        run.mismatch = bus != null ? Math.abs(sinceDue - bus.delay) : 200 + Math.abs(sinceDue - 120);
                        out.add(run);
                    }
                }
            }
        }
        sortByLikelihood(out);
        return out;
    }

    static List<Run> runsOfLine(Timetable timetable, Lines.Line wanted, LiveFeed live, double[] here, long now) {
        List<Run> out = new ArrayList<>();
        int today = IsraelTime.dayOf(now);
        for (int line = 0; line < timetable.lineCount(); line++) {
            int pattern = timetable.linePattern[line];
            if (!wanted.patterns.contains(pattern)) {
                continue;
            }
            double[] place = here == null
                    ? null
                    : project(timetable, pattern, Timetable.toX(here[1]), Timetable.toY(here[0]), 2500, -1);
            for (int day = today - 1; day <= today; day++) {
                for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                    if (!timetable.runsOn(trip, day)) {
                        continue;
                    }
                    long midnight = IsraelTime.midnight(day);
                    int length = timetable.patternLength(pattern);
                    LiveFeed.Bus bus = live == null ? null : live.busOn(trip, day);
                    int delay = bus == null ? 0 : bus.delay;
                    if (midnight + timetable.departure(trip, 0) + delay > now + 120
                            || midnight + timetable.arrival(trip, length - 1) + delay
                                    < now - (bus == null ? 900 : 60)) {
                        continue;
                    }
                    Run run = new Run();
                    run.line = line;
                    run.trip = trip;
                    run.day = day;
                    run.live = bus != null;
                    run.delay = delay;
                    int position = 0;
                    while (position < length - 2 && midnight + timetable.departure(trip, position + 1) + delay <= now) {
                        position++;
                    }
                    run.passed = position;
                    run.mismatch = 100000 + (int) Math.abs(now - midnight - timetable.departure(trip, 0));
                    if (place != null) {
                        int segment = (int) place[0];
                        long due = midnight
                                + timetable.departure(trip, segment)
                                + (long) (place[1]
                                        * (timetable.arrival(trip, segment + 1) - timetable.departure(trip, segment)))
                                + delay;
                        run.mismatch = (int) Math.abs(now - due) + (bus == null ? 60 : 0);
                        if (place[2] < 300 && now - due > -120 && now - due < 1200) {
                            run.passed = segment;
                            run.metresFromRoad = (int) place[2];
                            if (bus == null) {
                                run.delay = (int) Math.max(0, now - due);
                            }
                        }
                    }
                    out.add(run);
                }
            }
        }
        sortByLikelihood(out);
        return out;
    }

    private static void sortByLikelihood(List<Run> runs) {
        Collections.sort(runs, (a, b) -> a.mismatch != b.mismatch ? a.mismatch < b.mismatch ? -1 : 1 : a.trip - b.trip);
    }

    /**
     * Projects a point onto a pattern. Returns {previous stop, fraction to the next stop, metres
     * from the road}, or null if it is out of reach.
     */
    static double[] project(Timetable timetable, int pattern, int x, int y, int reach, float bearing) {
        int n = timetable.patternLength(pattern);
        double bestOffRoad = reach;
        double[] nearest = null;
        for (int i = 0; i + 1 < n; i++) {
            int from = timetable.stopAt(pattern, i);
            int to = timetable.stopAt(pattern, i + 1);
            double distance = Math.hypot(
                    timetable.stopX[from] - timetable.stopX[to], timetable.stopY[from] - timetable.stopY[to]);
            double closestEnd = Math.min(
                    Math.hypot(timetable.stopX[from] - x, timetable.stopY[from] - y),
                    Math.hypot(timetable.stopX[to] - x, timetable.stopY[to] - y));
            if (closestEnd > distance * 1.5 + reach + 300) {
                continue;
            }
            int[] shape = LegTracker.between(timetable, pattern, i, i + 1);
            int pointCount = shape.length / 2;
            double length = 0;
            double along = -1;
            double closest = bestOffRoad;
            for (int point = 1; point < pointCount; point++) {
                double startX = Timetable.toX(shape[point * 2 - 1] / 1e6);
                double startY = Timetable.toY(shape[point * 2 - 2] / 1e6);
                double endX = Timetable.toX(shape[point * 2 + 1] / 1e6);
                double endY = Timetable.toY(shape[point * 2] / 1e6);
                double dx = endX - startX;
                double dy = endY - startY;
                double segmentLength = Math.hypot(dx, dy);
                double fraction = segmentLength < 1
                        ? 0
                        : Math.max(
                                0,
                                Math.min(1, ((x - startX) * dx + (y - startY) * dy) / (segmentLength * segmentLength)));
                double offRoad = Math.hypot(startX + fraction * dx - x, startY + fraction * dy - y);
                if (offRoad < closest) {
                    double turn = segmentLength < 1 || bearing < 0
                            ? 0
                            : Math.abs(Math.toDegrees(Math.atan2(dx, dy)) - bearing) % 360;
                    if (Math.min(turn, 360 - turn) <= 75) {
                        closest = offRoad;
                        along = length + fraction * segmentLength;
                    }
                }
                length += segmentLength;
            }
            if (along >= 0) {
                bestOffRoad = closest;
                nearest = new double[] {i, length < 1 ? 0 : along / length, closest};
            }
        }
        return nearest;
    }

    /** Like {@link #project}, but uses the time to choose where a road is passed more than once. */
    static int segmentAt(
            Timetable timetable,
            int pattern,
            int from,
            int to,
            int trip,
            long midnight,
            int x,
            int y,
            int reach,
            long now) {
        int best = -1;
        long bestScore = Long.MAX_VALUE;
        for (int i = from; i < to; i++) {
            int fromStop = timetable.stopAt(pattern, i);
            int toStop = timetable.stopAt(pattern, i + 1);
            double distance = Math.hypot(
                    timetable.stopX[fromStop] - timetable.stopX[toStop],
                    timetable.stopY[fromStop] - timetable.stopY[toStop]);
            double closestEnd = Math.min(
                    Math.hypot(timetable.stopX[fromStop] - x, timetable.stopY[fromStop] - y),
                    Math.hypot(timetable.stopX[toStop] - x, timetable.stopY[toStop] - y));
            if (closestEnd > distance * 1.5 + reach + 300) {
                continue;
            }
            int[] shape = LegTracker.between(timetable, pattern, i, i + 1);
            double closest = reach;
            for (int point = 1; point < shape.length / 2; point++) {
                double startX = Timetable.toX(shape[point * 2 - 1] / 1e6);
                double startY = Timetable.toY(shape[point * 2 - 2] / 1e6);
                double dx = Timetable.toX(shape[point * 2 + 1] / 1e6) - startX;
                double dy = Timetable.toY(shape[point * 2] / 1e6) - startY;
                double segmentLength = Math.hypot(dx, dy);
                double fraction = segmentLength < 1
                        ? 0
                        : Math.max(
                                0,
                                Math.min(1, ((x - startX) * dx + (y - startY) * dy) / (segmentLength * segmentLength)));
                closest = Math.min(closest, Math.hypot(startX + fraction * dx - x, startY + fraction * dy - y));
            }
            if (closest >= reach) {
                continue;
            }
            long score = Math.max(
                            0,
                            Math.max(
                                    midnight + timetable.departure(trip, i) - now,
                                    now - midnight - timetable.arrival(trip, i + 1)))
                    + (long) closest;
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    static Trip asTrip(Timetable timetable, Run run) {
        Trip.Leg leg = new Trip.Leg();
        int pattern = timetable.linePattern[run.line];
        long midnight = IsraelTime.midnight(run.day);
        leg.line = run.line;
        leg.trip = run.trip;
        leg.day = run.day;
        leg.board = run.passed;
        leg.alight = timetable.patternLength(pattern) - 1;
        leg.fromStop = timetable.stopAt(pattern, leg.board);
        leg.toStop = timetable.stopAt(pattern, leg.alight);
        leg.from = midnight + timetable.departure(run.trip, leg.board) + run.delay;
        leg.to = midnight + timetable.arrival(run.trip, leg.alight) + run.delay;
        leg.live = run.live;
        leg.delay = run.delay;
        Trip trip = new Trip();
        trip.midway = true;
        trip.legs.add(leg);
        return trip;
    }

    static Trip bestWayOn(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            LiveFeed live,
            Run run,
            double[] to,
            long now) {
        Trip current = asTrip(timetable, run);
        LegTracker.LegTimes times = LegTracker.timesNow(timetable, current.legs.get(0), live, null);
        if (!times.live) {
            times.delay = run.delay;
            times.from += run.delay;
            times.to += run.delay;
        }
        Trip onward = Rerouter.fromBus(timetable, options, liveTrips, current, 0, times, to, now);
        if (onward != null && !times.live) {
            onward.legs.get(0).delay = run.delay;
        }
        return onward;
    }
}
