package com.derech.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A line or stop in the search results, with its next departures. */
final class NextDepartures {
    Lines.Line line; // set for a line
    int stop = -1; // set for a stop
    String title;
    String subtitle = "";
    // Distance from the user, or -1 if unknown.
    int metres = -1;
    final List<Lines.Departure> departures = new ArrayList<>();
    // For a line, the distance to the stop of each departure.
    final List<Integer> metresToStops = new ArrayList<>();

    private static Map<Long, Long> arrivalsByTrip(Timetable timetable, List<LiveFeed.Eta> arrivals, int stop) {
        return arrivals == null || arrivals.isEmpty()
                ? null
                : LiveFeed.arrivalsByTrip(timetable, arrivals, timetable.stopCode[stop]);
    }

    /** The next departure of up to four lines at a stop. */
    static NextDepartures atStop(
            Lines lines, int stop, LiveFeed live, List<LiveFeed.Eta> etas, double[] here, long now) {
        Timetable timetable = lines.timetable;
        NextDepartures next = new NextDepartures();
        next.stop = stop;
        next.title = Names.stopName(timetable, stop);
        if (here != null) {
            next.metres = (int) (Math.hypot(
                            timetable.stopX[stop] - Timetable.toX(here[1]),
                            timetable.stopY[stop] - Timetable.toY(here[0]))
                    * Planner.DETOUR);
        }
        List<Integer> seen = new ArrayList<>();
        // Show where most of the next buses go, to tell apart the two sides of a street.
        Map<String, Integer> perDestination = new HashMap<>();
        String most = null;
        int result = 0;
        for (Lines.Departure departure :
                lines.nextDepartures(stop, live, arrivalsByTrip(timetable, etas, stop), now, 40)) {
            if (departure.expected - now > 86400) {
                break;
            }
            String to = Names.destination(timetable, timetable.linePattern[departure.line]);
            Integer count = perDestination.get(to);
            perDestination.put(to, count = count == null ? 1 : count + 1);
            if (most == null || count > perDestination.get(most)) {
                most = to;
            }
            int lineId = lines.byPattern[timetable.linePattern[departure.line]];
            if (seen.contains(lineId) || result == 4) {
                continue;
            }
            seen.add(lineId);
            next.departures.add(departure);
            result++;
        }
        next.subtitle = Names.cityName(timetable, stop) + (most == null ? "" : ", toward " + most);
        return next;
    }

    /**
     * Departures from the line's nearest stop in either direction. Without a location, only its end
     * points.
     */
    static NextDepartures ofLine(
            Lines lines, Lines.Line line, LiveFeed live, List<LiveFeed.Eta> etas, double[] here, long now) {
        Timetable timetable = lines.timetable;
        NextDepartures next = new NextDepartures();
        next.line = line;
        next.title = lines.endsLabel(line);
        if (here == null) {
            return next;
        }
        int x = Timetable.toX(here[1]);
        int y = Timetable.toY(here[0]);
        for (List<Integer> dir : lines.directions(line)) {
            int pattern = dir.get(0);
            int best = -1;
            double nearestDistance = 2000;
            for (int i = 0; i + 1 < timetable.patternLength(pattern); i++) {
                int stop = timetable.stopAt(pattern, i);
                double distance = Math.hypot(timetable.stopX[stop] - x, timetable.stopY[stop] - y);
                if (distance < nearestDistance
                        && (timetable.patternFlags[timetable.patternStart[pattern] + i] & Timetable.PICKUP) != 0) {
                    nearestDistance = distance;
                    best = stop;
                }
            }
            if (best < 0) {
                continue;
            }
            Lines.Departure departure = null;
            Map<Long, Long> eta = arrivalsByTrip(timetable, etas, best);
            int today = IsraelTime.dayOf(now);
            for (int day = today - 1; day <= today + 1 && departure == null; day++) {
                for (Lines.Departure distance : lines.departuresOn(dir, best, day, live, eta, now)) {
                    if (!distance.gone
                            && distance.expected >= now - 30
                            && (departure == null || distance.expected < departure.expected)) {
                        departure = distance;
                    }
                }
            }
            if (departure != null) {
                next.departures.add(departure);
                next.metresToStops.add(
                        (int) (Math.hypot(timetable.stopX[best] - x, timetable.stopY[best] - y) * Planner.DETOUR));
            }
        }
        if (next.departures.size() == 2 && next.departures.get(1).expected < next.departures.get(0).expected) {
            next.departures.add(next.departures.remove(0));
            next.metresToStops.add(next.metresToStops.remove(0));
        }
        return next;
    }
}
