package com.derech.app;

import java.util.Arrays;
import java.util.List;

/** Route geometry and live times for the rides of a planned trip. */
final class LegTracker {
    /** The part of a pattern's shape between two of its stops, as lat, lon pairs in millionths. */
    static int[] between(Timetable timetable, int pattern, int from, int to) {
        int[] shape = timetable.shapePoints(pattern);
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        if (shape.length < 4) {
            int[] stopsOnly = new int[(to - from + 1) * 2];
            for (int k = from; k <= to; k++) {
                stopsOnly[(k - from) * 2] = timetable.stopLat[timetable.patternStop[patternOffset + k]];
                stopsOnly[(k - from) * 2 + 1] = timetable.stopLon[timetable.patternStop[patternOffset + k]];
            }
            return stopsOnly;
        }
        int pointCount = shape.length / 2;
        double[] distance = new double[pointCount];
        for (int k = 1; k < pointCount; k++) {
            distance[k] = distance[k - 1]
                    + Math.hypot(
                            (shape[k * 2] - shape[k * 2 - 2]) * 0.1112, (shape[k * 2 + 1] - shape[k * 2 - 1]) * 0.0945);
        }
        double patternLength = Math.max(1, timetable.patternDistance[patternOffset + length - 1]);
        int first = from == 0
                ? 0
                : nearestShapePoint(
                        timetable,
                        shape,
                        distance,
                        timetable.patternStop[patternOffset + from],
                        timetable.patternDistance[patternOffset + from] / patternLength * distance[pointCount - 1]);
        int last = to == length - 1
                ? pointCount - 1
                : nearestShapePoint(
                        timetable,
                        shape,
                        distance,
                        timetable.patternStop[patternOffset + to],
                        timetable.patternDistance[patternOffset + to] / patternLength * distance[pointCount - 1]);
        if (last <= first) {
            last = Math.min(pointCount - 1, first + 1);
        }
        if (last <= first) {
            first = last - 1;
        }
        int[] points = new int[(last - first + 3) * 2];
        points[0] = timetable.stopLat[timetable.patternStop[patternOffset + from]];
        points[1] = timetable.stopLon[timetable.patternStop[patternOffset + from]];
        System.arraycopy(shape, first * 2, points, 2, (last - first + 1) * 2);
        points[points.length - 2] = timetable.stopLat[timetable.patternStop[patternOffset + to]];
        points[points.length - 1] = timetable.stopLon[timetable.patternStop[patternOffset + to]];
        return points;
    }

    private static int nearestShapePoint(Timetable timetable, int[] shape, double[] distance, int stop, double guess) {
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int k = 0; k < distance.length; k++) {
            double drift = Math.abs(distance[k] - guess);
            if (drift > 2500) {
                continue;
            }
            double score = Math.hypot(
                            (shape[k * 2] - timetable.stopLat[stop]) * 0.1112,
                            (shape[k * 2 + 1] - timetable.stopLon[stop]) * 0.0945)
                    + drift * 0.02;
            if (score < bestScore) {
                bestScore = score;
                best = k;
            }
        }
        if (best >= 0) {
            return best;
        }
        int insertion = Arrays.binarySearch(distance, guess);
        return Math.min(distance.length - 1, insertion < 0 ? -insertion - 1 : insertion);
    }

    static final class LegTimes {
        long from;
        long to;
        boolean live;
        boolean gone;
        int delay;
        LiveFeed.Bus bus;
    }

    static LegTimes timesNow(Timetable timetable, Trip.Leg leg, LiveFeed live, List<LiveFeed.Eta> arrivals) {
        LegTimes times = new LegTimes();
        long midnight = IsraelTime.midnight(leg.day);
        long scheduledFrom = midnight + timetable.departure(leg.trip, leg.board);
        long scheduledTo = midnight + timetable.arrival(leg.trip, leg.alight);
        times.from = scheduledFrom;
        times.to = scheduledTo;
        LiveFeed.Bus bus = live == null ? null : live.busOn(leg.trip, leg.day);
        if (bus != null) {
            times.live = true;
            times.bus = bus;
            times.from = scheduledFrom + bus.delay;
            times.to = scheduledTo + bus.delay;
            times.gone = bus.passed >= leg.board;
        }
        if (arrivals != null) {
            long tripKey = LiveFeed.tripKey(leg.trip, leg.day);
            if (!times.gone) {
                Long boardArrival = LiveFeed.arrivalsByTrip(timetable, arrivals, timetable.stopCode[leg.fromStop])
                        .get(tripKey);
                if (boardArrival != null) {
                    times.live = true;
                    times.from = boardArrival;
                    times.to = boardArrival + (scheduledTo - scheduledFrom);
                }
            }
            Long alightArrival = LiveFeed.arrivalsByTrip(timetable, arrivals, timetable.stopCode[leg.toStop])
                    .get(tripKey);
            if (alightArrival != null) {
                times.live = true;
                times.to = Math.max(alightArrival, times.gone ? 0 : times.from + 20);
            }
        }
        times.delay = (int) (times.from - scheduledFrom);
        return times;
    }
}
