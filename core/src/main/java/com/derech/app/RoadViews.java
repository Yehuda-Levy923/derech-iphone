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

    private String dayAndHour(long at) {
        int day = IsraelTime.dayOf(at);
        int today = IsraelTime.dayOf(now);
        return (day == today ? "" : Names.formatDate(day, today).toLowerCase() + " ") + at(at);
    }

    private static String at(long time) {
        return IsraelTime.formatTime(time);
    }

    /** The best places to get into someone's car and out of it. */
    Json lift(Args args) {
        double[] from = args.point("from");
        double[] to = args.point("to");
        double[] driverStart = args.point("driverStart");
        double[] driverGoal = args.point("driverGoal");
        long when = args.time("when");
        boolean arriveBy = args.is("arriveBy");
        // When the driver sets off, or 0 if that is up to the user.
        long driverLeaves = args.time("driverLeaves");
        int detour = args.number("detour", 0);
        boolean isJoining = !LiftPlanner.startsTogether(from, driverStart);
        if (driverLeaves > 0) {
            when = isJoining ? LiftPlanner.earliestStart(arriveBy ? now : when, driverLeaves) : driverLeaves;
            arriveBy = false;
        }
        Planner planner = plannerAt(when);
        LiftPlanner lifts = new LiftPlanner(timetable, planner, from, driverStart, driverGoal, to, detour);
        List<LiftPlanner.Lift> found;
        if (!isJoining) {
            found = lifts.startingTogether(when, arriveBy, now);
        } else if (driverLeaves > 0) {
            found = lifts.joining(driverLeaves, when);
        } else {
            found = arriveBy ? lifts.meetingToArriveBy(when, now) : lifts.meeting(when, now);
        }
        // The bus that leaves when the user does.
        boolean isSameBus = arriveBy || !isJoining;
        Trip alone = isSameBus || found.isEmpty() ? byBus(planner, from, to, when, arriveBy) : null;
        Trip asGood = null;
        Trip firstBus = null;
        int count = 0;
        Json rows = Json.array();
        for (LiftPlanner.Lift lift : found) {
            Trip bus = isSameBus ? alone : byBus(planner, from, to, lift.leaveAt, false);
            if (isJoining && !lift.isWorthwhile() && bus != null && gain(lift, bus, arriveBy) < 60) {
                asGood = asGood == null ? bus : asGood;
                continue;
            }
            firstBus = count++ == 0 ? bus : firstBus;
            rows.add(lift(lift, bus, arriveBy, from, to, args.text("name")));
        }
        if (asGood != null && count == 0) {
            return message("The bus alone is as good: "
                    + (arriveBy
                            ? "you'd leave by " + dayAndHour(asGood.departure())
                            : "leaving at " + dayAndHour(asGood.departure()) + " you'd arrive at " + at(asGood.arrival()))
                    + ".");
        }
        if (count == 0 && arriveBy) {
            return message(tooLate(when, from, driverStart, driverGoal, to, detour));
        }
        if (count == 0 && !isJoining) {
            return message("No way found from anywhere on that drive.");
        }
        if (count == 0) {
            return message((driverLeaves > 0
                            ? "You can't get to that drive before the car passes."
                            : "No place to meet on that drive.")
                    + (alone == null ? "" : " By bus alone you'd arrive at " + dayAndHour(alone.arrival()) + "."));
        }
        return Json.object()
                .put("isJoining", isJoining)
                .put("isMeeting", isJoining && driverLeaves == 0)
                .put("alone", byBusAlone(firstBus, arriveBy, isJoining))
                .put("lifts", rows);
    }

    /** How many seconds the ride saves. */
    private static long gain(LiftPlanner.Lift lift, Trip bus, boolean arriveBy) {
        return arriveBy ? lift.leaveAt - bus.departure() : bus.arrival() - lift.arrive();
    }

    private static Json message(String text) {
        return Json.object().put("message", text);
    }

    private Planner plannerAt(long when) {
        LiveFeed live = Math.abs(when - now) < 5400 ? Live.feed() : null;
        return Planner.withUsualDelays(timetable, Settings.options(), live, when);
    }

    private Trip byBus(Planner planner, double[] from, double[] to, long when, boolean arriveBy) {
        List<Trip> trips = planner.plan(from[0], from[1], to[0], to[1], when, arriveBy, 1, null);
        return trips.isEmpty() || arriveBy && trips.get(0).departure() < now ? null : trips.get(0);
    }

    private static String byBusAlone(Trip bus, boolean arriveBy, boolean isJoining) {
        if (bus == null) {
            return arriveBy ? "By bus alone you can't make it." : "By bus alone there is no way.";
        }
        if (arriveBy) {
            return "By bus alone you'd leave by " + at(bus.departure()) + ".";
        }
        return (isJoining ? "Leaving then by bus alone, you'd arrive at " : "By bus alone you'd arrive at ")
                + at(bus.arrival()) + ".";
    }

    private String tooLate(long when, double[] from, double[] driverStart, double[] driverGoal, double[] to, int detour) {
        LiftPlanner lifts = new LiftPlanner(timetable, plannerAt(now), from, driverStart, driverGoal, to, detour);
        List<LiftPlanner.Lift> soonest = LiftPlanner.startsTogether(from, driverStart)
                ? lifts.startingTogether(now, false, now)
                : lifts.meeting(now, now);
        return "You can't be there by " + dayAndHour(when) + "."
                + (soonest.isEmpty() ? "" : " Leaving now, the soonest is " + at(soonest.get(0).arrive()) + ".");
    }

    private Json lift(LiftPlanner.Lift lift, Trip bus, boolean arriveBy, double[] from, double[] to, String name) {
        Json json = Json.object()
                .put("title", arriveBy ? "Leave by " + dayAndHour(lift.leaveAt) : "Arrive " + dayAndHour(lift.arrive()))
                .put("price", Fares.labelWithRide(timetable, lift.before, lift.trip, Settings.discount))
                .put("ride", "Ride " + Names.formatMinutes(lift.driveSeconds))
                .put("isWorthIt", lift.driveSeconds >= LiftPlanner.SHORTEST_RIDE)
                .put("leaveAt", dayAndHour(lift.leaveAt))
                .put("carAt", dayAndHour(lift.carAt))
                .put("driverLeaves", dayAndHour(lift.driverLeaves))
                .put("isCarLater", lift.carAt - lift.meetBy >= 60)
                .put(
                        "inTheCar",
                        "About " + Names.formatMinutes(lift.driveSeconds) + " in the car, there around "
                                + at(lift.arriveAtStop)
                                + (lift.detourSeconds >= 60
                                        ? ", " + Names.formatMinutes(lift.detourSeconds) + " extra for the driver"
                                        : "")
                                + (arriveBy ? ", arrive " + at(lift.arrive()) : ""));
        if (bus != null) {
            long gain = gain(lift, bus, arriveBy);
            json.put("gain", compared(gain, arriveBy)).put("isSooner", gain >= 60).put("isLater", gain <= -60);
        }
        if (lift.before != null) {
            double[] stop = placeOf(lift.meetAt);
            json.put(
                    "before",
                    partOf(lift.before, new double[] {from[0], from[1], stop[0], stop[1]}, Names.stopWithCode(timetable, lift.meetAt))
                            .put("stop", Show.stop(timetable, lift.meetAt))
                            .put("meetBy", at(lift.meetBy)));
        }
        if (lift.trip != null) {
            double[] stop = placeOf(lift.stop);
            json.put(
                    "after",
                    partOf(lift.trip, new double[] {stop[0], stop[1], to[0], to[1]}, name)
                            .put("stop", Show.stop(timetable, lift.stop)));
        }
        return json;
    }

    private static String compared(long gain, boolean arriveBy) {
        if (Math.abs(gain) < 60) {
            return "The same as by bus";
        }
        String way = gain > 0 ? arriveBy ? " later" : " sooner" : arriveBy ? " earlier" : " later";
        return Names.formatMinutes(Math.abs(gain)) + way + " than by bus";
    }

    private double[] placeOf(int stop) {
        return new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6};
    }

    /** The way to the car or on from it. */
    private Json partOf(Trip trip, double[] ends, String name) {
        Json json = Json.object()
                .put("trip", TripViews.open(trip, ends, name).id)
                .put("chips", TripViews.chips(timetable, trip, ends));
        List<Trip.Leg> rides = trip.rides();
        if (rides.isEmpty()) {
            return json;
        }
        Trip.Leg first = rides.get(0);
        boolean isLive = false;
        for (Trip.Leg ride : rides) {
            isLive |= ride.live;
        }
        return json.put("live", isLive)
                .put(
                        "first",
                        Names.lineName(timetable, timetable.routeOf(first.line)) + " at " + at(first.from) + " from "
                                + Names.stopWithCode(timetable, first.fromStop));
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
