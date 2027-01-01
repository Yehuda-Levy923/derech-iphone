package com.derech.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Trips that don't start with a walk to the stop: on a bus already, or in someone's car. */
final class RoadViews {
    // Buses the user can say they are on, by their place in the list last shown.
    private static final List<RunFinder.Run> RUNS = new ArrayList<>();
    // Buses that a ride was added to, by their number on the page.
    private static final List<Bus> BUSES = new ArrayList<>();
    private static final LastLift LAST_LIFT = new LastLift();

    private static final class Bus {
        Trip.Leg leg;
        boolean isMidway;
    }

    /** The best ride last shown, or null if there was none. */
    private static final class LastLift {
        LiftPlanner.Lift lift;
        double[] ends;
        String name;
        LiveFeed live;
    }

    private final Timetable timetable;
    private final Lines lines;
    private final long now = Live.now();

    RoadViews(Timetable timetable, Lines lines) {
        this.timetable = timetable;
        this.lines = lines;
    }

    /** Forgets everything that belongs to the last timetable. */
    static void clear() {
        RUNS.clear();
        BUSES.clear();
        LAST_LIFT.lift = null;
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

    private RunFinder.Run stillOnTheRoad(int index) {
        RunFinder.Run run = RUNS.get(index);
        if (!run.live) {
            // The user says it's still on the road, so it can't have reached its next stop yet.
            int next = Math.min(timetable.patternLength(timetable.linePattern[run.line]) - 1, run.passed + 1);
            long due = IsraelTime.midnight(run.day) + timetable.arrival(run.trip, next);
            run.delay = (int) Math.max(run.delay, now - due);
        }
        return run;
    }

    /** The best way on from a bus in the list last shown, or null. */
    TripViews.Open wayOn(int index, double[] here, double[] to, String name) {
        RunFinder.Run run = stillOnTheRoad(index);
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
        return (day == today ? "" : Names.formatDate(day, today).replace("Tomorrow", "tomorrow") + " ") + at(at);
    }

    /** For example "at 21:37" or "tomorrow at 21:37". */
    private String atTime(long at) {
        return (IsraelTime.dayOf(at) == IsraelTime.dayOf(now) ? "at " : "") + dayAndTime(at);
    }

    private static String at(long time) {
        return IsraelTime.formatTime(time);
    }

    /** Remembers a bus of the list last shown, to add a ride to it. */
    Json pickBus(int index) {
        RunFinder.Run run = stillOnTheRoad(index);
        return keepBus(RunFinder.asTrip(timetable, run).legs.get(0), true);
    }

    /** @param isMidway whether it isn't known where the user got on, or there were other buses before it */
    Json keepBus(Trip.Leg leg, boolean isMidway) {
        Bus bus = new Bus();
        bus.leg = leg;
        bus.isMidway = isMidway;
        BUSES.add(bus);
        return Json.object()
                .put("bus", BUSES.size() - 1)
                .put("badge", Show.badge(timetable, timetable.routeOf(leg.line)))
                .put("to", Names.destination(timetable, timetable.linePattern[leg.line]))
                .put("from", Json.array().add(placeOf(leg.fromStop)[0]).add(placeOf(leg.fromStop)[1]));
    }

    /** The best places to get into someone's car and out of it. */
    Json lift(Args args) {
        double[] from = args.point("from");
        double[] to = args.point("to");
        double[] driverStart = args.point("driverStart");
        double[] driverGoal = args.point("driverGoal");
        int detour = args.number("detour", 0);
        if (args.number("bus", -1) >= BUSES.size()) {
            return message("The timetable has changed. Choose your bus again.");
        }
        Bus bus = args.has("bus") ? BUSES.get(args.number("bus", 0)) : null;
        boolean isJoining = bus != null || !LiftPlanner.startsTogether(from, driverStart);
        // When the driver sets off, or 0 if that is up to the user.
        long driverLeaves = args.time("driverLeaves");
        boolean isFlexible = driverLeaves == 0;
        boolean arriveBy = args.is("arriveBy") && isFlexible && bus == null;
        long when = bus != null ? now : args.time("when");
        if (driverLeaves > 0) {
            long canLeaveAt = args.is("arriveBy") ? now : when;
            when = isJoining && bus == null ? LiftPlanner.earliestStart(canLeaveAt, driverLeaves) : driverLeaves;
        }
        long earliest = bus != null ? now : when;
        LiveFeed live = Math.abs(earliest - now) < 5400 ? Live.feed() : null;
        Planner planner = Planner.withUsualDelays(timetable, Settings.options(), live, earliest);
        LegTracker.LegTimes busTimes = bus == null ? null : RideGuide.legTimes(timetable, bus.leg, live, null);
        StopsAhead ahead = bus == null ? null : StopsAhead.of(timetable, bus.leg, busTimes, now);
        if (bus != null && ahead == null) {
            return message(nowhereToMeet(isFlexible));
        }
        LiftPlanner lifts = bus == null
                ? new LiftPlanner(timetable, planner, from, driverStart, driverGoal, to, detour)
                : new LiftPlanner(timetable, planner, ahead, driverStart, driverGoal, to, detour);
        List<LiftPlanner.Lift> found;
        if (!isJoining) {
            found = lifts.startingTogether(when, arriveBy, now);
        } else if (!isFlexible) {
            found = lifts.joining(driverLeaves, earliest);
        } else {
            found = arriveBy ? lifts.meetingToArriveBy(when, now) : lifts.meeting(when, now);
        }
        // The bus that leaves when the user does.
        boolean isSameBus = arriveBy || !isJoining || bus != null;
        Trip alone = null;
        if (bus != null) {
            alone = onwardFrom(bus, live, busTimes, to);
        } else if (isSameBus || found.isEmpty()) {
            alone = byBus(planner, from, to, earliest, arriveBy);
        }
        Trip asGood = null;
        Trip firstAlone = null;
        LiftPlanner.Lift best = null;
        List<Trip> trips = new ArrayList<>();
        double[] ends = {from[0], from[1], to[0], to[1]};
        Json rows = Json.array();
        for (LiftPlanner.Lift lift : found) {
            Trip other = isSameBus ? alone : byBus(planner, from, to, lift.leaveAt, false);
            if (isJoining && !lift.isWorthwhile() && other != null && gain(lift, other, arriveBy) < 60) {
                asGood = asGood == null ? other : asGood;
                continue;
            }
            if (best == null) {
                best = lift;
                firstAlone = other;
            }
            Trip whole = lift.asTrip(Settings.options().aim);
            whole.midway = bus != null && bus.isMidway;
            trips.add(whole);
            rows.add(lift(lift, whole, other, arriveBy, bus != null, ends, args));
        }
        LAST_LIFT.lift = best;
        LAST_LIFT.ends = ends;
        LAST_LIFT.name = args.text("name");
        LAST_LIFT.live = live;
        if (asGood != null && best == null) {
            return message(
                    bus != null
                            ? "Going on by bus is as good: you'd arrive at " + at(asGood.arrival()) + "."
                            : "The bus alone is as good: "
                                    + (arriveBy
                                            ? "you'd leave by " + dayAndHour(asGood.departure())
                                            : "leaving " + atTime(asGood.departure()) + " you'd arrive at "
                                                    + at(asGood.arrival()))
                                    + ".");
        }
        if (best == null && arriveBy) {
            return message(tooLate(when, from, driverStart, driverGoal, to, detour));
        }
        if (best == null && !isJoining) {
            return message("No way found from anywhere on that drive.");
        }
        if (best == null) {
            return message(nowhereToMeet(isFlexible)
                    + (alone == null ? "" : " By bus alone you'd arrive " + atTime(alone.arrival()) + "."));
        }
        return Json.object()
                .put("isJoining", isJoining)
                .put("isMeeting", isJoining && isFlexible)
                .put("alone", byBusAlone(firstAlone, arriveBy, isJoining && bus == null))
                .put("lifts", rows)
                .put("walks", Engine.walks(Footpaths.unknownWalks(timetable, trips, ends, false, 8)));
    }

    private static String nowhereToMeet(boolean isFlexible) {
        return isFlexible ? "No place to meet on that drive." : "You can't get to that drive before the car passes.";
    }

    /** The best way to go on by bus alone. */
    private Trip onwardFrom(Bus bus, LiveFeed live, LegTracker.LegTimes times, double[] to) {
        Trip current = new Trip();
        current.legs.add(bus.leg);
        return Rerouter.fromBus(timetable, Settings.options(), live, current, 0, times, to, now);
    }

    /** Places to hitchhike from before and after the best ride last shown, or null if that isn't wanted. */
    Json liftTremps() {
        LiftPlanner.Lift lift = LAST_LIFT.lift;
        Json before = Json.array();
        Json after = Json.array();
        if (!Settings.tremp || lift == null) {
            return null;
        }
        double[] ends = LAST_LIFT.ends;
        double[] to = {ends[2], ends[3]};
        if (lift.trip != null && lift.trip.rideCount() > 0) {
            double[] start = placeOf(lift.stop);
            double[] endsAfter = {start[0], start[1], to[0], to[1]};
            for (Tremp.Offer offer : Tremp.offersFor(
                    timetable, Settings.options(), LAST_LIFT.live, lift.trip, start, to, lift.trip.startTime)) {
                after.add(TrempViews.offer(timetable, offer, lift.trip, endsAfter, LAST_LIFT.name, now));
            }
        }
        if (lift.before != null && lift.before.rideCount() > 0) {
            double[] meeting = placeOf(lift.meetAt);
            double[] endsBefore = {ends[0], ends[1], meeting[0], meeting[1]};
            Trip.Leg ride = lift.asTrip(0).cars().get(0);
            for (Tremp.Offer offer : Tremp.offersFor(
                    timetable,
                    Settings.options(),
                    LAST_LIFT.live,
                    lift.before,
                    new double[] {ends[0], ends[1]},
                    meeting,
                    Math.max(now, lift.leaveAt))) {
                // Only where the user waits anyway, and if the driver can then come sooner.
                if (offer.insteadOfLeg >= 0
                        && Tremp.helpsBefore(
                                timetable, Settings.options(), LAST_LIFT.live, offer, ride, lift.trip, to)) {
                    before.add(TrempViews.offer(
                            timetable,
                            offer,
                            lift.before,
                            endsBefore,
                            Names.stopWithCode(timetable, lift.meetAt),
                            now));
                }
            }
        }
        return Json.object().put("before", before).put("after", after);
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

    private String byBusAlone(Trip bus, boolean arriveBy, boolean isJoining) {
        if (bus == null) {
            return arriveBy ? "By bus alone you can't make it." : "By bus alone there is no way.";
        }
        if (arriveBy) {
            return "By bus alone you'd leave by " + dayAndHour(bus.departure()) + ".";
        }
        return (isJoining ? "Leaving then by bus alone, you'd arrive " : "By bus alone you'd arrive ")
                + atTime(bus.arrival()) + ".";
    }

    private String tooLate(long when, double[] from, double[] driverStart, double[] driverGoal, double[] to, int detour) {
        LiftPlanner lifts = new LiftPlanner(timetable, plannerAt(now), from, driverStart, driverGoal, to, detour);
        List<LiftPlanner.Lift> soonest = LiftPlanner.startsTogether(from, driverStart)
                ? lifts.startingTogether(now, false, now)
                : lifts.meeting(now, now);
        return "You can't be there by " + dayAndHour(when) + "."
                + (soonest.isEmpty() ? "" : " Leaving now, the soonest is " + at(soonest.get(0).arrive()) + ".");
    }

    private Json lift(
            LiftPlanner.Lift lift,
            Trip whole,
            Trip bus,
            boolean arriveBy,
            boolean isAboard,
            double[] ends,
            Args args) {
        boolean isWorthIt = lift.driveSeconds >= LiftPlanner.SHORTEST_RIDE;
        // Not worth getting in for, so only the way on from there is.
        boolean isBusOnly = lift.before == null && lift.trip != null && !isWorthIt;
        TripViews.Open open;
        if (isBusOnly) {
            double[] stop = placeOf(lift.stop);
            open = TripViews.open(lift.trip, new double[] {stop[0], stop[1], ends[2], ends[3]}, args.text("name"));
        } else {
            open = TripViews.open(whole, ends, args.text("name"));
            open.isAboard = isAboard;
            open.startName = args.has("startName") ? args.text("startName") : null;
        }
        String price = Fares.label(timetable, whole, Settings.discount);
        Json json = Json.object()
                .put("trip", open.id)
                .put("title", arriveBy ? "Leave by " + dayAndHour(lift.leaveAt) : "Arrive " + dayAndHour(lift.arrive()))
                .put("price", price.length() == 0 ? null : price)
                .put("chips", TripViews.chips(timetable, whole, ends))
                .put("isWorthIt", isWorthIt)
                .put("leaveAt", atTime(lift.leaveAt))
                .put(
                        "carAt",
                        IsraelTime.dayOf(lift.carAt) == IsraelTime.dayOf(lift.leaveAt) && lift.before != null
                                ? at(lift.carAt)
                                : dayAndHour(lift.carAt))
                .put("driverLeaves", atTime(lift.driverLeaves))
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
            Json before = partOf(lift.before).put("stop", Show.stop(timetable, lift.meetAt));
            boolean isSameDay = IsraelTime.dayOf(lift.meetBy) == IsraelTime.dayOf(lift.leaveAt);
            before.put("meetBy", isSameDay ? at(lift.meetBy) : dayAndHour(lift.meetBy));
            before.put("meetAt", isSameDay ? "at " + at(lift.meetBy) : dayAndTime(lift.meetBy));
            if (isAboard) {
                putGettingOff(before, lift, whole.cars().get(0).car.isFlexible);
            }
            json.put("before", before);
        }
        if (lift.trip != null) {
            double[] stop = placeOf(lift.stop);
            json.put(
                    "after",
                    partOf(lift.trip)
                            .put("stop", Show.stop(timetable, lift.stop))
                            .put(
                                    "chips",
                                    TripViews.chips(
                                            timetable, lift.trip, new double[] {stop[0], stop[1], ends[2], ends[3]})));
        }
        return json;
    }

    /** Where to leave the bus that the user is on, and the next one if there is another before the car. */
    private void putGettingOff(Json json, LiftPlanner.Lift lift, boolean isFlexible) {
        List<Trip.Leg> rides = lift.before.rides();
        Trip.Leg current = rides.get(0);
        json.put(
                "getOff",
                "Get off the " + Names.lineName(timetable, timetable.routeOf(current.line))
                        + (current.toStop == lift.meetAt
                                ? " there"
                                : " at " + Names.stopWithCode(timetable, current.toStop))
                        + " at " + at(current.to)
                        + (rides.size() > 1 || lift.meetBy - current.to >= 60 && isFlexible
                                ? ", you're there at " + at(isFlexible ? lift.meetBy : lift.before.arrival())
                                : ""));
        if (rides.size() > 1) {
            Trip.Leg next = rides.get(1);
            json.put(
                    "nextBus",
                    "Then the " + Names.lineName(timetable, timetable.routeOf(next.line)) + " at " + at(next.from)
                            + " from " + Names.stopWithCode(timetable, next.fromStop));
        }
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

    /** The first bus on the way to the car or on from it. */
    private Json partOf(Trip trip) {
        Json json = Json.object();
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
