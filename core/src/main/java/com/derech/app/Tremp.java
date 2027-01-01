package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Suggests places to hitchhike (tremp) along a planned trip.
 *
 * <p>A ride is only assumed between stops of a bus line outside towns, since a car stays on its
 * road. Driving time is the fastest bus time plus a sixth for traffic and a minute to get in and
 * out. Waiting times aren't known, so the app says how long it is worth trying, and the planned
 * arrival never depends on getting a ride.
 */
final class Tremp {
    // Seconds a ride must save.
    static final int MIN_GAIN = 180;
    // Seconds it must be worth trying for.
    static final int MIN_WINDOW = 300;
    static final int NEARBY_METRES = 400;
    static final int MAX_RIDE_SECONDS = 45 * 60;
    static final int MIN_RIDE_METRES = 2500;

    static final int TOWN_STOP_COUNT = 45;

    static final class Offer {
        // Index of the leg it would replace, or -1 if the pickup isn't on the trip.
        int insteadOfLeg = -1;
        int stop;
        int walkSeconds;
        long from;
        // From when until when a ride would beat the bus.
        long until;
        int dropStop;
        int line;
        int driveSeconds;
        // Arrival if a car stops at once.
        long bestArrival;
        // The rest of the way in that case.
        Trip onward;
        // Arrival by bus alone.
        long busArrival;
        // The way to the pickup stop if it isn't on the trip.
        Trip wayToPickup;
        // The way from the pickup by bus if no car stops.
        Trip fallback;

        long fallbackArrival() {
            return insteadOfLeg >= 0 ? busArrival : fallback == null ? Long.MAX_VALUE : fallback.arrival();
        }

        long window() {
            return until - from;
        }
    }

    /** Town centres have many stops, junctions and villages only a few. */
    static int stopsAround(Timetable timetable, int stop) {
        IntList near = new IntList(512);
        timetable.stopsWithin(timetable.stopX[stop], timetable.stopY[stop], 1000, near);
        return near.size / 2;
    }

    private static boolean isTown(Timetable timetable, int stop, byte[] cache) {
        if (cache[stop] == 0) {
            cache[stop] = (byte) (stopsAround(timetable, stop) > TOWN_STOP_COUNT ? 2 : 1);
        }
        return cache[stop] == 2;
    }

    private static int metresBetween(Timetable timetable, int a, int b) {
        return (int) Math.hypot(timetable.stopX[a] - timetable.stopX[b], timetable.stopY[a] - timetable.stopY[b]);
    }

    static int carSeconds(int bus) {
        return bus + bus / 6 + 60;
    }

    private static int[] quickestTimes(Timetable timetable, List<Integer> lines, int pattern, int position) {
        int n = timetable.patternLength(pattern);
        int last = -1;
        int[] quickest = new int[n];
        Arrays.fill(quickest, Integer.MAX_VALUE);
        for (int line : lines) {
            for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                int times = timetable.profileStart[timetable.tripProfile[trip]];
                if (times == last) {
                    continue;
                }
                last = times;
                for (int j = position + 1; j < n; j++) {
                    quickest[j] = Math.min(
                            quickest[j],
                            timetable.profileArrival[times + j] - timetable.profileDeparture[times + position]);
                }
            }
        }
        for (int j = position + 1; j < n; j++) {
            quickest[j] = Math.max(quickest[j], (int)
                    (metresBetween(timetable, timetable.stopAt(pattern, position), timetable.stopAt(pattern, j))
                            * 1.1
                            // At most about 100 km/h.
                            / 28));
        }
        return quickest;
    }

    private static final class Reach {
        final IntList stops = new IntList(256);
        final IntList seconds = new IntList(256);
        final IntList lines = new IntList(256);
    }

    private static Reach reachableByCar(Timetable timetable, int stop, byte[] townCache) {
        Reach reach = new Reach();
        if (!timetable.isServed(stop) || isTown(timetable, stop, townCache)) {
            return reach;
        }
        Map<Integer, List<Integer>> linesByPattern = new HashMap<>();
        Map<Integer, Integer> positionOf = new HashMap<>();
        for (int k = timetable.stopLinesStart[stop]; k < timetable.stopLinesStart[stop + 1]; k++) {
            int line = timetable.stopLine[k];
            int pattern = timetable.linePattern[line];
            if (timetable.routeType[timetable.patternRoute[pattern]] != 3) {
                continue;
            }
            List<Integer> lines = linesByPattern.get(pattern);
            if (lines == null) {
                linesByPattern.put(pattern, lines = new ArrayList<>());
                positionOf.put(pattern, (int) timetable.stopLinePosition[k]);
            }
            if (!lines.contains(line)) {
                lines.add(line);
            }
        }
        Map<Integer, Integer> indexOf = new HashMap<>();
        for (int pattern : linesByPattern.keySet()) {
            int position = positionOf.get(pattern);
            int length = timetable.patternLength(pattern);
            int[] quickest = quickestTimes(timetable, linesByPattern.get(pattern), pattern, position);
            int inTown = 0;
            for (int j = position + 1; j < length; j++) {
                int target = timetable.stopAt(pattern, j);
                // Inside a town a car soon leaves the bus route.
                if (isTown(timetable, target, townCache)) {
                    inTown += isTown(timetable, timetable.stopAt(pattern, j - 1), townCache)
                            ? metresBetween(timetable, timetable.stopAt(pattern, j - 1), target)
                            : 1;
                }
                if (inTown > 1500 || quickest[j] == Integer.MAX_VALUE || carSeconds(quickest[j]) > MAX_RIDE_SECONDS) {
                    break;
                }
                if (metresBetween(timetable, stop, target) < MIN_RIDE_METRES) {
                    continue;
                }
                Integer index = indexOf.get(target);
                if (index == null) {
                    indexOf.put(target, reach.stops.size);
                    reach.stops.add(target);
                    reach.seconds.add(carSeconds(quickest[j]));
                    reach.lines.add(linesByPattern.get(pattern).get(0));
                } else if (carSeconds(quickest[j]) < reach.seconds.items[index]) {
                    reach.seconds.items[index] = carSeconds(quickest[j]);
                    reach.lines.items[index] = linesByPattern.get(pattern).get(0);
                }
            }
        }
        return reach;
    }

    /** Test hook. */
    static int[][] reachableStops(Timetable timetable, int stop) {
        Reach reach = reachableByCar(timetable, stop, new byte[timetable.stopCount()]);
        return new int[][] {reach.stops.trim(), reach.seconds.trim()};
    }

    private static int walkSeconds(Timetable timetable, Planner.Options options, int a, int b) {
        return a == b ? 0 : (int) (Walk.between(timetable, a, b).metres / options.speed);
    }

    /**
     * Looks for a ride from the stop where the rider waits anyway, or one next to it, so nothing is
     * lost if none comes.
     */
    static Offer whileWaiting(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            int waitingStop,
            long readyAt,
            long busLeaves,
            long busArrival,
            double[] to) {
        options = options.withAim(Planner.FAST);
        if (busLeaves - readyAt < MIN_WINDOW) {
            return null;
        }
        byte[] townCache = new byte[timetable.stopCount()];
        IntList near = new IntList(64);
        IntList targets = new IntList(1024);
        IntList targetSeconds = new IntList(1024);
        IntList pickups = new IntList(1024);
        IntList targetLines = new IntList(1024);
        timetable.stopsWithin(timetable.stopX[waitingStop], timetable.stopY[waitingStop], NEARBY_METRES, near);
        Map<Integer, Integer> indexOf = new HashMap<>();
        for (int k = 0; k < near.size; k += 2) {
            int stop = near.items[k];
            int walk = walkSeconds(timetable, options, waitingStop, stop);
            // Leave time to walk back for the bus.
            if (busLeaves - readyAt < 2 * walk + 60 + MIN_WINDOW) {
                continue;
            }
            Reach reach = reachableByCar(timetable, stop, townCache);
            for (int j = 0; j < reach.stops.size; j++) {
                int seconds = walk + reach.seconds.items[j];
                Integer index = indexOf.get(reach.stops.items[j]);
                if (index == null) {
                    indexOf.put(reach.stops.items[j], targets.size);
                    targets.add(reach.stops.items[j]);
                    targetSeconds.add(seconds);
                    pickups.add(stop);
                    targetLines.add(reach.lines.items[j]);
                } else if (seconds < targetSeconds.items[index]) {
                    targetSeconds.items[index] = seconds;
                    pickups.items[index] = stop;
                    targetLines.items[index] = reach.lines.items[j];
                }
            }
        }
        if (targets.size == 0) {
            return null;
        }
        int[] stops = targets.trim();
        int[] secondsNeeded = targetSeconds.trim();
        for (int i = 0; i < secondsNeeded.length; i++) {
            // Margin for the next bus.
            secondsNeeded[i] += 120;
        }
        long[] latest = new Planner(timetable, options, liveTrips, busArrival)
                .latestDeparture(stops, secondsNeeded, to[0], to[1], busArrival - MIN_GAIN, readyAt);
        if (latest == null) {
            return null;
        }
        int best = (int) latest[0];
        Offer offer = new Offer();
        offer.stop = pickups.items[best];
        offer.walkSeconds = walkSeconds(timetable, options, waitingStop, offer.stop);
        offer.from = readyAt + offer.walkSeconds;
        offer.until = Math.min(latest[1] + offer.walkSeconds, busLeaves - offer.walkSeconds - 60);
        offer.busArrival = busArrival;
        if (offer.window() < MIN_WINDOW) {
            return null;
        }
        // Plan again from the same place with a car that stops at once.
        IntList reachable = new IntList(256);
        IntList reachableLines = new IntList(256);
        int count = 0;
        long[] times = new long[stops.length];
        for (int i = 0; i < stops.length; i++) {
            if (pickups.items[i] == offer.stop) {
                reachable.add(stops[i]);
                reachableLines.add(targetLines.items[i]);
                times[count++] = readyAt + secondsNeeded[i];
            }
        }
        offer.onward = new Planner(timetable, options, liveTrips, readyAt)
                .onward(reachable.trim(), Arrays.copyOf(times, count), to[0], to[1], 0);
        if (offer.onward == null) {
            return null;
        }
        for (int i = 0; i < count; i++) {
            if (reachable.items[i] == offer.onward.startStop && times[i] == offer.onward.startTime) {
                offer.dropStop = reachable.items[i];
                offer.line = reachableLines.items[i];
                offer.driveSeconds = (int) (times[i] - readyAt - 120 - offer.walkSeconds);
            }
        }
        offer.bestArrival = offer.onward.arrival();
        return offer.bestArrival > busArrival - MIN_GAIN ? null : offer;
    }

    /**
     * Whether being sooner at the place to meet a driver gets the user there sooner.
     *
     * @param onward the way on after the ride, or null if it goes all the way
     */
    static boolean helpsBefore(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Offer offer,
            Trip.Leg car,
            Trip onward,
            double[] to) {
        if (!car.car.isFlexible) {
            return false;
        }
        if (onward == null || onward.rideCount() == 0) {
            return true;
        }
        long out = car.to + car.car.spareSeconds - (offer.busArrival - offer.bestArrival);
        Trip sooner = new Planner(timetable, options.withAim(Planner.FAST), liveTrips, out)
                .onward(new int[] {car.toStop}, new long[] {out}, to[0], to[1], 0);
        return sooner != null && sooner.arrival() <= onward.arrival() - MIN_GAIN;
    }

    /** At most one offer along the trip and one away from it. */
    static List<Offer> offersFor(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Trip trip,
            double[] start,
            double[] to,
            long readyAt) {
        List<Offer> offers = new ArrayList<>();
        Offer best = null;
        long time = readyAt;
        for (int i = 0; i < trip.legs.size(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (leg.walk) {
                time += leg.seconds();
                continue;
            }
            Offer offer = whileWaiting(timetable, options, liveTrips, leg.fromStop, time, leg.from, trip.arrival(), to);
            if (offer != null) {
                offer.insteadOfLeg = i;
                if (best == null
                        || offer.window() * 2 + (offer.busArrival - offer.bestArrival)
                                > best.window() * 2 + (best.busArrival - best.bestArrival)) {
                    best = offer;
                }
            }
            time = leg.to;
        }
        if (best != null) {
            offers.add(best);
        }
        Offer offer = nearDestination(timetable, options, liveTrips, trip, start, to, readyAt);
        if (offer != null) {
            offers.add(offer);
        }
        return offers;
    }

    /** Looks for a junction near the destination that is easy to reach by bus. */
    static Offer nearDestination(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Trip trip,
            double[] start,
            double[] to,
            long readyAt) {
        options = options.withAim(Planner.FAST);
        byte[] townCache = new byte[timetable.stopCount()];
        int goalX = Timetable.toX(to[1]);
        int goalY = Timetable.toY(to[0]);
        IntList near = new IntList(128);
        timetable.stopsWithin(goalX, goalY, 800, near);
        // Candidate stops upstream of the destination, with the ride and walk from each.
        Map<Integer, int[]> candidates = new HashMap<>();
        for (int k = 0; k < near.size; k += 2) {
            int endStop = near.items[k];
            int walk = (int) (Walk.to(timetable, to, endStop).metres / options.speed);
            for (int entry = timetable.stopLinesStart[endStop];
                    entry < timetable.stopLinesStart[endStop + 1];
                    entry++) {
                int line = timetable.stopLine[entry];
                int pattern = timetable.linePattern[line];
                int endPosition = timetable.stopLinePosition[entry];
                if (timetable.routeType[timetable.patternRoute[pattern]] != 3
                        || timetable.lineStart[line] == timetable.lineStart[line + 1]) {
                    continue;
                }
                int times = timetable.profileStart[timetable.tripProfile[timetable.lineStart[line]]];
                for (int i = endPosition - 1; i >= 0; i--) {
                    int stop = timetable.stopAt(pattern, i);
                    int busSeconds = Math.max(
                            timetable.profileArrival[times + endPosition] - timetable.profileDeparture[times + i],
                            (int) (metresBetween(timetable, stop, endStop) * 1.1 / 28));
                    int total = carSeconds(busSeconds) + walk;
                    if (total > 25 * 60) {
                        break;
                    }
                    if (metresBetween(timetable, stop, endStop) < MIN_RIDE_METRES
                            || isTown(timetable, stop, townCache)) {
                        continue;
                    }
                    int[] quickest = candidates.get(stop);
                    if (quickest == null || total < quickest[0]) {
                        candidates.put(stop, new int[] {total, endStop, line, carSeconds(busSeconds)});
                    }
                }
            }
        }
        // Prefer stops with many lines, since they are easier to reach.
        List<long[]> ranked = new ArrayList<>();
        for (int stop : candidates.keySet()) {
            ranked.add(new long[] {
                timetable.stopLinesStart[stop + 1]
                        - timetable.stopLinesStart[stop]
                        - candidates.get(stop)[0] / 60,
                stop
            });
        }
        Collections.sort(ranked, (a, b) -> a[0] != b[0] ? a[0] < b[0] ? 1 : -1 : Long.compare(a[1], b[1]));
        List<Integer> tried = new ArrayList<>();
        Offer best = null;
        for (long[] candidate : ranked) {
            if (tried.size() == 5) {
                break;
            }
            int stop = (int) candidate[1];
            boolean tooClose = Math.hypot(
                            timetable.stopX[stop] - Timetable.toX(start[1]),
                            timetable.stopY[stop] - Timetable.toY(start[0]))
                    < 1500;
            for (int triedStop : tried) {
                tooClose |= metresBetween(timetable, stop, triedStop) < 900;
            }
            for (Trip.Leg leg : trip.legs) {
                if (!leg.walk) {
                    tooClose |= metresBetween(timetable, stop, leg.fromStop) < NEARBY_METRES;
                }
            }
            if (tooClose) {
                continue;
            }
            tried.add(stop);
            Trip toPickup = null;
            for (Trip way : new Planner(timetable, options, liveTrips, readyAt)
                    .plan(
                            start[0],
                            start[1],
                            timetable.stopLat[stop] / 1e6,
                            timetable.stopLon[stop] / 1e6,
                            readyAt,
                            false,
                            1,
                            null)) {
                if (way.rideCount() > 0 && (toPickup == null || way.arrival() < toPickup.arrival())) {
                    toPickup = way;
                }
            }
            int[] ride = candidates.get(stop);
            if (toPickup == null) {
                continue;
            }
            Offer offer = new Offer();
            offer.stop = stop;
            offer.from = toPickup.arrival();
            offer.until = trip.arrival() - MIN_GAIN - ride[0];
            offer.dropStop = ride[1];
            offer.line = ride[2];
            offer.driveSeconds = ride[3];
            offer.bestArrival = offer.from + ride[0];
            offer.busArrival = trip.arrival();
            offer.wayToPickup = toPickup;
            if (offer.window() < 2 * MIN_WINDOW || best != null && offer.window() <= best.window()) {
                continue;
            }
            offer.fallback = new Planner(timetable, options, liveTrips, offer.until)
                    .onward(new int[] {stop}, new long[] {offer.until}, to[0], to[1], 0);
            if (offer.fallback == null || offer.fallback.arrival() > trip.arrival() + 3600) {
                continue;
            }
            best = offer;
        }
        return best;
    }
}
