package com.derech.app;

/** Stops and live buses for the maps. */
final class MapViews {
    static Json bus(Timetable timetable, LiveFeed.Bus bus) {
        int pattern = timetable.linePattern[bus.line];
        int next = Math.min(timetable.patternLength(pattern) - 1, bus.passed + 1);
        return Show.run(bus.line, bus.trip, bus.day, Math.max(0, next))
                .put("lat", bus.lat)
                .put("lon", bus.lon)
                .put("bearing", bus.speed > 3 ? bus.bearing : -1)
                .put("badge", Show.badge(timetable, timetable.routeOf(bus.line)))
                .put("to", Names.destination(timetable, pattern))
                .put("delay", Names.describeDelay(bus.delay))
                .put("next", Show.stop(timetable, timetable.stopAt(pattern, next)));
    }

    /** What is inside a box of south, north, west and east. */
    static Json area(Timetable timetable, double[] box, boolean withStops, boolean withBuses) {
        Json stops = Json.array();
        for (int stop = 0; withStops && stop < timetable.stopCount(); stop++) {
            double lat = timetable.stopLat[stop] / 1e6;
            double lon = timetable.stopLon[stop] / 1e6;
            if (isInside(box, lat, lon) && timetable.isServed(stop)) {
                stops.add(Json.object()
                        .put("i", stop)
                        .put("lat", lat)
                        .put("lon", lon)
                        .put("code", timetable.stopCode[stop]));
            }
        }
        Json buses = Json.array();
        LiveFeed live = Live.feed();
        int count = 0;
        if (live != null && withBuses) {
            for (LiveFeed.Bus bus : live.buses) {
                if (bus.line >= 0 && isInside(box, bus.lat, bus.lon)) {
                    buses.add(bus(timetable, bus));
                    count++;
                }
            }
        }
        return Json.object()
                .put("stops", stops)
                .put("buses", buses)
                .put(
                        "status",
                        live == null
                                ? Live.problem == null ? "Finding the buses…" : Live.problem
                                : count == 0
                                        ? "No live buses here now"
                                        : count == 1 ? "1 live bus here now" : count + " live buses here now");
    }

    private static boolean isInside(double[] box, double lat, double lon) {
        return lat > box[0] && lat < box[1] && lon > box[2] && lon < box[3];
    }

    /** The whole route of a pattern, with its buses, or with one of them. */
    static Json pattern(Timetable timetable, int pattern, int trip, int day, long now) {
        String color = Show.color(timetable, timetable.patternRoute[pattern]);
        int length = timetable.patternLength(pattern);
        int[] shape = timetable.shapePoints(pattern);
        if (shape.length < 4) {
            shape = LegTracker.between(timetable, pattern, 0, length - 1);
        }
        Json stops = Json.array();
        for (int i = 0; i < length; i++) {
            stops.add(Show.stop(timetable, timetable.stopAt(pattern, i)).put("color", color));
        }
        Json buses = Json.array();
        LiveFeed live = Live.feed();
        int count = 0;
        long oldest = 0;
        if (live != null) {
            for (LiveFeed.Bus bus : live.buses) {
                if (bus.line < 0
                        || bus.lat == 0
                        || (trip >= 0
                                ? bus.trip != trip || bus.day != day
                                : timetable.linePattern[bus.line] != pattern)) {
                    continue;
                }
                buses.add(bus(timetable, bus));
                count++;
                oldest = Math.max(oldest, now - bus.reportedAt);
            }
        }
        return Json.object()
                .put("badge", Show.badge(timetable, timetable.patternRoute[pattern]))
                .put("to", Names.destination(timetable, pattern))
                .put(
                        "tracks",
                        Json.array().add(Json.object().put("color", color).put("points", shape)))
                .put("stops", stops)
                .put("labels", Json.array())
                .put("buses", buses)
                .put(
                        "status",
                        live == null
                                ? Live.problem == null ? "Finding the buses…" : Live.problem
                                : count == 0
                                        ? trip >= 0
                                                ? "This bus isn't reporting where it is."
                                                : "No buses on the road right now."
                                        : (count == 1 ? "1 bus" : count + " buses")
                                                + ", seen up to "
                                                + oldest
                                                + " s ago");
    }
}
