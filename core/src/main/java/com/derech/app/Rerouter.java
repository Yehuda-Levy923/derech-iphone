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
        StopsAhead ahead = StopsAhead.of(timetable, current, times, now);
        if (ahead == null) {
            return null;
        }
        Planner planner = Planner.withUsualDelays(timetable, options, liveTrips, now);
        if (options.aim == Planner.CHEAP) {
            planner.seedPrices = pricesSoFar(timetable, trip, legIndex, ahead.stops);
        }
        Trip onward = planner.onward(ahead.stops, ahead.times, to[0], to[1], options.changeSeconds);
        if (onward == null) {
            return null;
        }
        ahead.addBusTo(onward);
        onward.midway = true;
        return onward;
    }

    /** What the rides up to each of these stops on the current bus cost. */
    private static Fares.Price[] pricesSoFar(Timetable timetable, Trip trip, int legIndex, int[] stops) {
        Trip.Leg current = trip.legs.get(legIndex);
        Trip.Leg shortened = new Trip.Leg();
        shortened.line = current.line;
        shortened.day = current.day;
        shortened.from = current.from;
        shortened.fromStop = current.fromStop;
        Trip soFar = new Trip();
        soFar.legs.addAll(trip.legs.subList(0, legIndex));
        soFar.legs.add(shortened);
        Fares.Price[] prices = new Fares.Price[stops.length];
        for (int i = 0; i < prices.length; i++) {
            shortened.toStop = stops[i];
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
