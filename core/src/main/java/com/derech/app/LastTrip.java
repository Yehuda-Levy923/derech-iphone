package com.derech.app;

import java.util.List;

/**
 * Finds the last way home of the day. Uses the dates in the timetable, so Fridays, Shabbat and
 * holidays need no special handling.
 */
final class LastTrip {
    // Null if nothing is left before the service day ends.
    Trip last;
    // The first trip after that, or null if there is none by the end of the next day.
    Trip next;
    int serviceDay;
    // " before Shabbat", " before the holiday" or empty.
    String reason = "";
    boolean holiday;

    /** Buses after midnight still belong to the previous service day. */
    static int serviceDayOf(long now) {
        return IsraelTime.dayOf(now - 14400);
    }

    static LastTrip find(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] from,
            double[] to,
            int day,
            long now) {
        LastTrip result = new LastTrip();
        options = options.withAim(Planner.FAST);
        result.serviceDay = day;
        long end = IsraelTime.midnight(day + 1) + 14400;
        List<Trip> ways =
                new Planner(timetable, options, live, end).plan(from[0], from[1], to[0], to[1], end, true, 1, null);
        for (Trip trip : ways) {
            if (trip.rideCount() > 0
                    && trip.departure() >= IsraelTime.midnight(day)
                    && (result.last == null || trip.departure() > result.last.departure())) {
                result.last = trip;
            }
        }
        // Night buses can run past the end of the day. The last way home is one that nothing follows for two
        // hours.
        for (int k = 0; k < 8; k++) {
            result.next = firstAfter(
                    timetable,
                    options,
                    live,
                    from,
                    to,
                    result.last == null
                            ? Math.max(now, IsraelTime.midnight(day) + 14400)
                            : result.last.departure() < now ? now : result.last.departure() + 60);
            if (result.last == null || result.next == null || result.next.arrival() - result.last.arrival() >= 7200) {
                break;
            }
            result.last = result.next;
        }
        result.holiday = timetable.isHoliday(day);
        result.reason = IsraelTime.weekday(day) == 5
                ? " before Shabbat"
                : !result.holiday && timetable.isHoliday(day + 1) && IsraelTime.weekday(day) != 6
                        ? " before the holiday"
                        : "";
        return result;
    }

    private static Trip firstAfter(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] from,
            double[] to,
            long time) {
        for (int k = 0; k < 3; k++) {
            Trip found = null;
            for (Trip trip : new Planner(timetable, options, live, time)
                    .plan(from[0], from[1], to[0], to[1], time, false, 1, null)) {
                if (trip.rideCount() > 0 && (found == null || trip.arrival() < found.arrival())) {
                    found = trip;
                }
            }
            if (found != null) {
                return found;
            }
            time = IsraelTime.midnight(IsraelTime.dayOf(time) + 1);
        }
        return null;
    }
}
