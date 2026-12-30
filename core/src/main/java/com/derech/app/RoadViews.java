package com.derech.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Trips that don't start with a walk to the stop: on a bus already, or in someone's car. */
final class RoadViews {
    // Buses the user can say they are on, by their place in the list last shown.
    private static final List<RunFinder.Run> RUNS = new ArrayList<>();

    private final Timetable timetable;
    private final Lines lines;
    private final long now = Live.now();

    RoadViews(Timetable timetable, Lines lines) {
        this.timetable = timetable;
        this.lines = lines;
    }

    /** Buses at this place, or on this line, one heading per line and direction. */
    Json runs(String query, Args args) {
        double[] here = args.point("here");
        RUNS.clear();
        if (query.length() > 0) {
            for (Lines.Line line : lines.search(
                            query,
                            8,
                            here == null ? Integer.MIN_VALUE : Timetable.toX(here[1]),
                            here == null ? 0 : Timetable.toY(here[0]))
                    .lines) {
                RUNS.addAll(RunFinder.runsOfLine(timetable, line, Live.feed(), here, now));
                if (RUNS.size() > 40) {
                    break;
                }
            }
        } else if (here != null) {
            RUNS.addAll(RunFinder.runsNear(
                    timetable,
                    Live.feed(),
                    here[0],
                    here[1],
                    (float) args.decimal("accuracy", 50),
                    args.decimal("speed", -1) > 3 ? (float) args.decimal("bearing", -1) : -1,
                    now));
        }
        Map<String, Json> ways = new LinkedHashMap<>();
        for (int i = 0; i < RUNS.size(); i++) {
            RunFinder.Run run = RUNS.get(i);
            int pattern = timetable.linePattern[run.line];
            String way = lines.byPattern[pattern] + " " + Names.destination(timetable, pattern);
            Json rows = ways.get(way);
            if (rows == null) {
                if (ways.size() == 14) {
                    continue;
                }
                ways.put(way, rows = Json.array());
            }
            rows.add(run(run, i));
        }
        Json groups = Json.array();
        for (Json rows : ways.values()) {
            groups.add(rows);
        }
        return Json.object()
                .put("groups", groups)
                .put(
                        "title",
                        query.length() == 0
                                ? "Here right now. Which one is yours?"
                                : ways.size() > 1 ? "Which way is it going?" : "Which one is yours?")
                .put(
                        "message",
                        !ways.isEmpty()
                                ? null
                                : query.length() == 0
                                        ? "No bus is due here now. Type your bus's number."
                                        : "No " + query + " is on the road now.");
    }

    private Json run(RunFinder.Run run, int index) {
        int pattern = timetable.linePattern[run.line];
        int next = Math.min(timetable.patternLength(pattern) - 1, run.passed + 1);
        String status = run.live
                ? "● live, " + (run.metresFromRoad >= 0 ? "right here now" : Names.describeDelay(run.delay))
                : run.metresFromRoad >= 0
                        ? "○ timetable, due here " + (run.delay < 60 ? "now" : Names.formatMinutes(run.delay) + " ago")
                        : "○ timetable";
        return Json.object()
                .put("index", index)
                .put("badge", Show.badge(timetable, timetable.routeOf(run.line)))
                .put("to", Names.destination(timetable, pattern))
                .put("next", Show.stop(timetable, timetable.stopAt(pattern, next)))
                .put("live", run.live)
                .put(
                        "status",
                        status
                                + ", set out at "
                                + IsraelTime.formatTime(
                                        IsraelTime.midnight(run.day) + timetable.tripStart[run.trip]));
    }

    /** The best way on from a bus in the list last shown, or null. */
    TripViews.Open wayOn(int index, double[] here, double[] to, String name) {
        RunFinder.Run run = RUNS.get(index);
        if (!run.live) {
            // The user says it's still on the road, so it can't have reached its next stop yet.
            int next = Math.min(timetable.patternLength(timetable.linePattern[run.line]) - 1, run.passed + 1);
            long due = IsraelTime.midnight(run.day) + timetable.arrival(run.trip, next);
            run.delay = (int) Math.max(run.delay, now - due);
        }
        Trip trip = RunFinder.bestWayOn(
                timetable, Settings.options(), Live.trips(timetable), Live.feed(), run, to, now);
        if (trip == null) {
            return null;
        }
        int stop = trip.legs.get(0).fromStop;
        return TripViews.open(
                trip,
                new double[] {
                    here == null ? timetable.stopLat[stop] / 1e6 : here[0],
                    here == null ? timetable.stopLon[stop] / 1e6 : here[1],
                    to[0],
                    to[1]
                },
                name);
    }

    private String dayLabel(long at) {
        int day = IsraelTime.dayOf(at);
        int today = IsraelTime.dayOf(now);
        return day == today ? "" : Names.formatDate(day, today).toLowerCase() + " ";
    }

    private static String at(long time) {
        return IsraelTime.formatTime(time);
    }

    /** The best places to get out of a car that is going somewhere else. */
    Json lift(Args args) {
        double[] from = args.point("from");
        double[] to = args.point("to");
        double[] driver = args.point("driver");
        long when = args.time("when");
        boolean arriveBy = args.is("arriveBy");
        int detour = args.number("detour", 0);
        Planner.Options options = Settings.options();
        LiveFeed live = Math.abs(when - now) < 5400 ? Live.feed() : null;
        List<LiftPlanner.DropOff> found =
                LiftPlanner.dropOffs(timetable, options, live, from, driver, to, when, arriveBy, now, detour);
        List<Trip> buses = Planner.withUsualDelays(timetable, options, live, when)
                .plan(from[0], from[1], to[0], to[1], when, arriveBy, 1, null);
        Trip bus = buses.isEmpty() || arriveBy && buses.get(0).departure() < now ? null : buses.get(0);
        Json json = Json.object();
        if (found.isEmpty()) {
            return json.put("message", noDropOff(args, options, from, driver, to, when, arriveBy, detour));
        }
        json.put(
                "alone",
                bus == null
                        ? arriveBy ? "By bus alone you can't make it." : "By bus alone there is no way."
                        : arriveBy
                                ? "By bus alone you'd leave by " + at(bus.departure()) + "."
                                : "By bus alone you'd arrive at " + at(bus.arrival()) + ".");
        Json rows = Json.array();
        for (LiftPlanner.DropOff dropOff : found) {
            rows.add(dropOff(dropOff, bus, arriveBy, to, args.text("name")));
        }
        return json.put("dropOffs", rows);
    }

    private String noDropOff(
            Args args,
            Planner.Options options,
            double[] from,
            double[] driver,
            double[] to,
            long when,
            boolean arriveBy,
            int detour) {
        if (!arriveBy) {
            return "No way found from anywhere on that drive.";
        }
        List<LiftPlanner.DropOff> soonest =
                LiftPlanner.dropOffs(timetable, options, Live.feed(), from, driver, to, now, false, now, detour);
        return "You can't be there by "
                + dayLabel(when)
                + at(when)
                + (soonest.isEmpty()
                        ? "."
                        : ". Leaving now, the soonest is " + at(soonest.get(0).trip.arrival()) + ".");
    }

    private Json dropOff(LiftPlanner.DropOff dropOff, Trip bus, boolean arriveBy, double[] to, String name) {
        double lat = timetable.stopLat[dropOff.stop] / 1e6;
        double lon = timetable.stopLon[dropOff.stop] / 1e6;
        TripViews.Open open = TripViews.open(dropOff.trip, new double[] {lat, lon, to[0], to[1]}, name);
        Json json = Json.object()
                .put("trip", open.id)
                .put(
                        "title",
                        arriveBy
                                ? "Leave by " + dayLabel(dropOff.leaveAt) + at(dropOff.leaveAt)
                                : "Arrive " + dayLabel(dropOff.arrive()) + at(dropOff.arrive()))
                .put("worthIt", dropOff.driveSeconds >= 180)
                .put("stop", Show.stop(timetable, dropOff.stop))
                .put(
                        "drive",
                        "About "
                                + Names.formatMinutes(dropOff.driveSeconds)
                                + " in the car, there around "
                                + at(dropOff.arriveAtStop)
                                + (arriveBy ? ", arrive " + at(dropOff.arrive()) : "")
                                + (dropOff.detourSeconds >= 60
                                        ? ", " + Names.formatMinutes(dropOff.detourSeconds) + " extra for the driver"
                                        : ""))
                .put("chips", TripViews.chips(timetable, dropOff.trip, open.ends))
                .put("fare", TripViews.fare(timetable, dropOff.trip));
        if (bus != null) {
            long gain = arriveBy ? dropOff.leaveAt - bus.departure() : bus.arrival() - dropOff.arrive();
            json.put("sooner", gain >= 60)
                    .put(
                            "gain",
                            gain >= 60
                                    ? Names.formatMinutes(gain) + (arriveBy ? " later" : " sooner") + " than by bus"
                                    : gain > -60
                                            ? "The same as by bus"
                                            : Names.formatMinutes(-gain)
                                                    + (arriveBy ? " earlier" : " later")
                                                    + " than by bus");
        }
        boolean live = false;
        for (Trip.Leg leg : dropOff.trip.rides()) {
            live |= leg.live;
        }
        if (dropOff.trip.rideCount() > 0) {
            Trip.Leg first = dropOff.trip.rides().get(0);
            json.put(
                    "first",
                    Names.lineName(timetable, timetable.routeOf(first.line))
                            + " at "
                            + at(first.from)
                            + " from "
                            + Names.stopWithCode(timetable, first.fromStop));
        }
        return json.put("live", live);
    }

    /** The last way home today, or null if the user is already there. */
    Json lastWayHome(double[] from, double[] home, String homeName) {
        double distance = Math.hypot(
                Timetable.toX(from[1]) - Timetable.toX(home[1]), Timetable.toY(from[0]) - Timetable.toY(home[0]));
        if (distance < 900) {
            return null;
        }
        LastTrip found = LastTrip.find(
                timetable, Settings.options(), Live.feed(), from, home, LastTrip.serviceDayOf(now), now);
        if (found == null) {
            return null;
        }
        boolean gone = found.last == null || found.last.departure() < now;
        Trip trip = gone ? found.next : found.last;
        Json json = Json.object()
                .put(
                        "title",
                        "Last way "
                                + homeName
                                + (found.reason.length() > 0 ? found.reason : " today")
                                + (found.last == null ? "" : ": leave at " + at(found.last.departure())))
                .put("soon", !gone && found.last.departure() - now < 7200)
                .put("leave", gone ? 0 : found.last.departure())
                .put("text", describe(found));
        if (trip != null) {
            json.put(
                    "trip",
                    TripViews.open(trip, new double[] {from[0], from[1], home[0], home[1]}, homeName).id);
        }
        return json;
    }

    /** For example "In 1 h. After that nothing gets there until Sat 21:37." */
    private String describe(LastTrip found) {
        if (found.last == null) {
            return found.next == null
                    ? "Nothing gets there today or tomorrow."
                    : "Nothing more gets there today. The next way arrives " + dayAndTime(found.next.arrival()) + ".";
        }
        return (found.last.departure() < now
                        ? "It has gone. "
                        : "In " + Names.formatMinutes(found.last.departure() - now) + ". ")
                + (found.next == null
                        ? "After that nothing gets there for at least two days."
                        : "After that nothing gets there until " + dayAndTime(found.next.arrival()) + ".")
                + (found.holiday ? " Today has a holiday timetable." : "");
    }

    private String dayAndTime(long at) {
        int day = IsraelTime.dayOf(at);
        int today = IsraelTime.dayOf(now);
        return (day == today
                        ? ""
                        : day == today + 1 ? "tomorrow at " : Names.formatDate(day, today) + " at ")
                + at(at);
    }
}
