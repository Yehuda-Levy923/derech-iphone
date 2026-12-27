package com.derech.app;

import java.util.List;

/** Plans a new route from the bus the rider is on. */
final class Rerouter {
    /**
     * The best route given the current delay: staying on, getting off earlier or transferring
     * elsewhere. It starts with the current bus. Returns null if there is none.
     */
    static Trip fromBus(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Trip trip,
            int legIndex,
            LegTracker.LegTimes times,
            double[] to,
            long now) {
        Trip.Leg current = trip.legs.get(legIndex);
        int pattern = timetable.linePattern[current.line];
        int length = timetable.patternLength(pattern);
        int delay = times.live && times.bus != null ? times.bus.delay : times.delay;
        long midnight = IsraelTime.midnight(current.day);
        IntList stops = new IntList(32);
        IntList positions = new IntList(32);
        for (int k = Math.max(current.board + 1, times.bus == null ? 0 : times.bus.passed + 1); k < length; k++) {
            if ((timetable.patternFlags[timetable.patternStart[pattern] + k] & Timetable.DROPOFF) == 0
                    || midnight + timetable.arrival(current.trip, k) + delay < now - 60) {
                continue;
            }
            stops.add(timetable.stopAt(pattern, k));
            positions.add(k);
        }
        if (stops.size == 0) {
            return null;
        }
        long[] arrivals = new long[stops.size];
        for (int k = 0; k < stops.size; k++) {
            arrivals[k] = Math.max(now, midnight + timetable.arrival(current.trip, positions.items[k]) + delay);
        }
        Planner planner = Planner.withUsualDelays(timetable, options, liveTrips, now);
        if (options.aim == Planner.CHEAP) {
            planner.seedPrices = pricesSoFar(timetable, trip, legIndex, stops);
        }
        Trip onward = planner.onward(stops.trim(), arrivals, to[0], to[1], options.changeSeconds);
        if (onward == null) {
            return null;
        }
        int chosen = 0;
        while (chosen < stops.size - 1
                && (stops.items[chosen] != onward.startStop || arrivals[chosen] != onward.startTime)) {
            chosen++;
        }
        Trip.Leg first = new Trip.Leg();
        first.line = current.line;
        first.trip = current.trip;
        first.day = current.day;
        first.board = current.board;
        first.alight = positions.items[chosen];
        first.delay = delay;
        first.live = times.live;
        first.fromStop = current.fromStop;
        first.toStop = onward.startStop;
        first.from = current.from;
        first.to = onward.startTime;
        onward.legs.add(0, first);
        onward.startStop = -1;
        onward.midway = true;
        return onward;
    }

    /** What the rides up to each of these stops on the current bus cost. */
    private static Fares.Price[] pricesSoFar(Timetable timetable, Trip trip, int legIndex, IntList stops) {
        Trip.Leg current = trip.legs.get(legIndex);
        Trip.Leg shortened = new Trip.Leg();
        shortened.line = current.line;
        shortened.day = current.day;
        shortened.from = current.from;
        shortened.fromStop = current.fromStop;
        Trip soFar = new Trip();
        soFar.legs.addAll(trip.legs.subList(0, legIndex));
        soFar.legs.add(shortened);
        Fares.Price[] prices = new Fares.Price[stops.size];
        for (int i = 0; i < prices.length; i++) {
            shortened.toStop = stops.items[i];
            prices[i] = Fares.priceOf(timetable, soFar, 0);
        }
        return prices;
    }

    static boolean continuesAs(Trip a, Trip b) {
        List<Trip.Leg> ridesA = a.rides();
        List<Trip.Leg> ridesB = b.rides();
        int ahead = ridesA.size() - ridesB.size();
        if (ahead < 0) {
            return false;
        }
        for (int i = 0; i < ridesB.size(); i++) {
            Trip.Leg rideA = ridesA.get(i + ahead);
            Trip.Leg rideB = ridesB.get(i);
            if (rideA.trip != rideB.trip || rideA.day != rideB.day || rideA.alight != rideB.alight) {
                return false;
            }
        }
        return true;
    }

    /** For example "Get off at A at 8:41, then 160 at 8:45. You'd arrive at 9:20." */
    static String describe(Timetable timetable, Trip way, boolean on) {
        StringBuilder text = new StringBuilder();
        List<Trip.Leg> rides = way.rides();
        int firstRide = 0;
        if (on) {
            text.append("Get off at ")
                    .append(Names.stopWithCode(timetable, rides.get(0).toStop))
                    .append(" at ")
                    .append(IsraelTime.formatTime(rides.get(0).to));
            firstRide = 1;
        }
        for (int i = firstRide; i < rides.size(); i++) {
            text.append(text.length() == 0 ? "" : ", then ")
                    .append(Names.lineName(timetable, timetable.routeOf(rides.get(i).line)))
                    .append(" at ")
                    .append(IsraelTime.formatTime(rides.get(i).from))
                    .append(i == firstRide ? " from " + Names.stopWithCode(timetable, rides.get(i).fromStop) : "");
        }
        if (firstRide == rides.size()) {
            text.append(text.length() == 0 ? "Walk" : " and walk");
        }
        return text.append(". You'd arrive at ")
                .append(IsraelTime.formatTime(way.arrival()))
                .append(".")
                .toString();
    }
}
