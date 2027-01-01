package com.derech.app;

import java.util.List;

/**
 * Works out what the rider should do now, from the location, the time and live data. Stateless, so
 * it can't fall out of step.
 */
final class RideGuide {
    static final int LEAVE = 0;
    static final int WALK = 1;
    static final int WAIT = 2;
    static final int RIDE = 3;
    static final int GET_OFF = 4;
    static final int IN_CAR = 5;
    static final int LAST_WALK = 6;
    static final int ARRIVED = 7;
    static final int MEET = 8;

    private static final int UNKNOWN_SHARE = -1;
    static final String GUESSED_WALK = "The walk is a straight-line guess, so allow more time";

    int kind;
    String headline = "";
    String detail = "";
    String next = "";
    String warning;
    boolean isWalkGuessed;
    boolean live;
    Trip.Leg bus;
    long arrival;
    double[] target;
    int stopsLeft = -1;
    long nextAt;

    /**
     * @param leg index of the current ride, or the number of rides once all are done
     * @param here the user's location, or null
     * @param early margin at the first stop, in seconds
     */
    static RideGuide at(
            Timetable timetable,
            Planner.Options options,
            Trip trip,
            int leg,
            boolean riding,
            double[] here,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            double[] ends,
            String name,
            int early,
            long now) {
        RideGuide guide = compute(timetable, options, trip, leg, riding, here, live, etas, ends, name, early, now);
        // Keep durations on one line.
        guide.headline = guide.headline.replace(" min", "\u00A0min").replace(" h", "\u00A0h");
        return guide;
    }

    /**
     * What to do about the car: meet it, or get out of it.
     *
     * @param outAt when it is where the user gets out
     */
    static RideGuide atCar(Timetable timetable, RideStage stage, double[] here, long outAt, long now) {
        RideGuide guide = new RideGuide();
        Trip.Leg car = stage.car;
        String out = car.toStop < 0 ? stage.name : Names.stopWithCode(timetable, car.toStop);
        guide.arrival = stage.arrivalAfter(car, outAt);
        if (!stage.isInCar) {
            guide.kind = MEET;
            guide.target = stage.meetingPlace(timetable);
            guide.headline =
                    car.from - now < 60 ? "The driver should be here" : "The driver comes " + inOrAt(car.from, now);
            guide.detail = "Get in "
                    + (car.fromStop < 0 ? "where you started" : "at " + Names.stopWithCode(timetable, car.fromStop));
            guide.next = (car.toStop < 0 ? "Then ride to " : "Then get out at ") + out + ", about "
                    + IsraelTime.formatTime(outAt);
            return guide;
        }
        guide.target = RideStage.placeAfter(timetable, car, stage.ends);
        int metres = here == null ? -1 : metresBetween(here, guide.target);
        if (car.toStop < 0 && metres >= 0 && metres < 100) {
            guide.kind = ARRIVED;
            guide.headline = "You're there";
            guide.detail = stage.name;
            guide.arrival = now;
            return guide;
        }
        guide.kind = IN_CAR;
        guide.headline = car.toStop < 0 ? "Stay in the car" : "Get out at " + Names.stopName(timetable, car.toStop);
        guide.detail = (car.toStop < 0 ? "to " + out : "Stop " + timetable.stopCode[car.toStop])
                + ", about "
                + IsraelTime.formatTime(outAt)
                + (metres < 0 ? "" : ", " + Names.formatDistance(metres) + " away in a straight line");
        return guide;
    }

    private static String inOrAt(long at, long now) {
        return at - now < 3600 ? "in " + Names.formatMinutes(at - now) : "at " + IsraelTime.formatTime(at);
    }

    private static RideGuide compute(
            Timetable timetable,
            Planner.Options options,
            Trip trip,
            int leg,
            boolean riding,
            double[] here,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            double[] ends,
            String name,
            int early,
            long now) {
        RideGuide guide = new RideGuide();
        List<Trip.Leg> rides = trip.rides();
        long tail = trip.legs.get(trip.legs.size() - 1).walk
                ? trip.legs.get(trip.legs.size() - 1).seconds()
                : 0;
        if (leg >= rides.size()) {
            int metresToGoal = here == null ? -1 : metresBetween(here, new double[] {ends[2], ends[3]});
            if (metresToGoal >= 0 && metresToGoal < 60) {
                guide.kind = ARRIVED;
                guide.headline = "You're there";
                guide.detail = name;
                guide.arrival = now;
                return guide;
            }
            double share = shareOfWay(timetable, trip.legs.get(trip.legs.size() - 1), ends);
            int walkMetres = (int) (metresToGoal * Planner.DETOUR * (share > 0 ? share : 1));
            guide.isWalkGuessed = share < 0 && walkMetres >= Footpaths.SHORT_WALK;
            long walkSeconds =
                    metresToGoal < 0 ? Math.max(60, trip.arrival() - now) : (long) (walkMetres / options.speed);
            guide.kind = LAST_WALK;
            guide.headline = "Walk " + Names.formatMinutes(Math.max(60, walkSeconds));
            guide.detail = "to " + name + (metresToGoal < 0 ? "" : ", " + Names.formatDistance(walkMetres));
            guide.arrival = now + walkSeconds;
            guide.target = new double[] {ends[2], ends[3]};
            return guide;
        }
        Trip.Leg ride = rides.get(leg);
        Trip.Leg end = rides.get(rides.size() - 1);
        LegTracker.LegTimes times = legTimes(timetable, ride, live, etas);
        LegTracker.LegTimes endTimes = leg == rides.size() - 1 ? times : legTimes(timetable, end, live, etas);
        String num = Names.lineName(timetable, timetable.routeOf(ride.line));
        String on = Names.stopWithCode(timetable, ride.fromStop);
        String off = Names.stopWithCode(timetable, ride.toStop);
        String bare = Names.stopName(timetable, ride.fromStop);
        String code = "Stop " + timetable.stopCode[ride.fromStop] + ". ";
        guide.bus = ride;
        guide.live = times.live;
        guide.nextAt = times.from;
        guide.arrival = endTimes.to + tail;
        if (riding) {
            int pattern = timetable.linePattern[ride.line];
            int passed = stopPassed(timetable, pattern, ride.board, ride.alight, here, now, ride, times);
            guide.stopsLeft = ride.alight - passed;
            long left = times.to - now;
            boolean soon = guide.stopsLeft <= 1
                    && (here == null
                            ? left < 120
                            : left < 120
                                    || metresBetween(here, new double[] {
                                                timetable.stopLat[ride.toStop] / 1e6,
                                                timetable.stopLon[ride.toStop] / 1e6
                                            })
                                            < 900);
            guide.kind = soon ? GET_OFF : RIDE;
            // The next stop can be far away on a highway, so only say it when it is close.
            guide.headline = soon
                    ? "Get off at the next stop"
                    : guide.stopsLeft <= 1
                            ? "Your stop is next, in " + Names.formatMinutes(Math.max(60, left))
                            : "Get off in " + guide.stopsLeft + " stops";
            guide.detail = off + ", about " + IsraelTime.formatTime(times.to);
            if (leg + 1 < rides.size()) {
                Trip.Leg nextRide = rides.get(leg + 1);
                LegTracker.LegTimes metresToGoal = legTimes(timetable, nextRide, live, etas);
                long walk = 0;
                for (int i = trip.legs.indexOf(ride) + 1; trip.legs.get(i).walk; i++) {
                    walk += trip.legs.get(i).seconds();
                }
                long spare = metresToGoal.from - times.to - walk;
                guide.next = "Then the "
                        + Names.lineName(timetable, timetable.routeOf(nextRide.line))
                        + " at "
                        + IsraelTime.formatTime(metresToGoal.from)
                        + (walk >= 45 ? " after a " + Names.formatMinutes(Math.max(60, walk)) + " walk" : "")
                        + (nextRide.fromStop == ride.toStop
                                ? ", same stop"
                                : ", from " + Names.stopWithCode(timetable, nextRide.fromStop));
                if (spare < 0) {
                    guide.warning = "You'd miss the "
                            + Names.lineName(timetable, timetable.routeOf(nextRide.line))
                            + " by "
                            + Names.formatMinutes(Math.max(60, -spare));
                } else if (spare < 90) {
                    guide.warning =
                            "Tight change to the " + Names.lineName(timetable, timetable.routeOf(nextRide.line));
                }
            } else {
                guide.next = tail >= 60 ? "Then walk " + Names.formatMinutes(tail) + " to " + name : "That's " + name;
            }
            return guide;
        }
        guide.next = "Then get off at " + off + ", " + IsraelTime.formatTime(times.to);
        guide.target = new double[] {timetable.stopLat[ride.fromStop] / 1e6, timetable.stopLon[ride.fromStop] / 1e6};
        int metresToStop = here == null ? -1 : metresBetween(here, guide.target);
        long in = times.from - now;
        String when = in < 45
                ? "now"
                : in < 3600 ? "in " + Names.formatMinutes(in) : "at " + IsraelTime.formatTime(times.from);
        if (trip.startStop >= 0 && leg == 0 && (metresToStop < 0 || metresToStop > 600)) {
            guide.kind = IN_CAR;
            guide.headline = "Get out at " + bare;
            guide.detail = code
                    + "The "
                    + num
                    + " leaves there at "
                    + IsraelTime.formatTime(times.from)
                    + (metresToStop < 0 ? "" : ", " + Names.formatDistance(metresToStop) + " away in a straight line");
            return guide;
        }
        Walk known = here == null || leg > 0 ? null : Walk.to(timetable, here, ride.fromStop);
        int walkMetres;
        if (known != null && !known.isGuess) {
            walkMetres = known.metres;
        } else {
            int at = trip.legs.indexOf(ride) - 1;
            Trip.Leg planned = at >= 0 && trip.legs.get(at).walk ? trip.legs.get(at) : null;
            boolean isOnTheWay = planned != null && (leg > 0 || isOnPlannedWalk(timetable, trip, here, ends));
            double share = isOnTheWay ? shareOfWay(timetable, planned, ends) : UNKNOWN_SHARE;
            walkMetres = (int) (metresToStop * Planner.DETOUR * (share > 0 ? share : 1));
            guide.isWalkGuessed = metresToStop < 0
                    ? planned != null && Footpaths.isGuess(timetable, planned, ends)
                    : share < 0 && walkMetres >= Footpaths.SHORT_WALK;
        }
        long walk = metresToStop < 0
                ? leg == 0 && trip.legs.get(0).walk ? trip.legs.get(0).seconds() : 0
                : (long) (walkMetres / options.speed);
        if (metresToStop >= 0 && (metresToStop < 70 || metresToStop < 400 && in < 60) || metresToStop < 0 && leg > 0) {
            guide.kind = WAIT;
            guide.isWalkGuessed = false;
            guide.headline = "The " + num + " comes " + when;
            guide.detail = "Wait at " + on;
            if (times.bus != null && !times.gone && times.bus.passed >= 0) {
                int stopsAway = ride.board - times.bus.passed - 1;
                guide.detail +=
                        stopsAway == 0 ? ". Yours is its next stop" : ". It's " + (stopsAway + 1) + " stops away";
            }
            return guide;
        }
        long leave = times.from - walk - (leg == 0 ? early : 0);
        if (leg == 0 && leave - now >= 60) {
            guide.kind = LEAVE;
            guide.headline = "Leave "
                    + (leave - now < 7200
                            ? "in " + Names.formatMinutes(leave - now)
                            : IsraelTime.formatDayAndTime(leave, now));
            guide.detail = "for the "
                    + num
                    + " at "
                    + IsraelTime.formatTime(times.from)
                    + " from "
                    + on
                    + ", "
                    + Names.formatMinutes(Math.max(60, walk))
                    + " walk";
            return guide;
        }
        guide.kind = WALK;
        guide.headline = "Walk to " + bare;
        guide.detail = code
                + (metresToStop < 0 ? "" : Names.formatDistance(walkMetres) + ", ")
                + Names.formatMinutes(Math.max(60, walk))
                + ". The "
                + num
                + " comes "
                + when;
        if (walk > in + 30 && !times.gone) {
            guide.warning = in < 0
                    ? "The " + num + " was due at " + IsraelTime.formatTime(times.from)
                    : "Hurry: walking takes longer than you have";
        }
        return guide;
    }

    /** Live times, or the schedule plus the delay seen on boarding. */
    static LegTracker.LegTimes legTimes(Timetable timetable, Trip.Leg leg, LiveFeed live, List<LiveFeed.Eta> etas) {
        LegTracker.LegTimes times = LegTracker.timesNow(timetable, leg, live, etas);
        if (!times.live && !leg.live && leg.delay != 0) {
            times.delay = leg.delay;
            times.from += leg.delay;
            times.to += leg.delay;
        }
        return times;
    }

    static int metresBetween(double[] from, double[] to) {
        return (int)
                Math.hypot((from[1] - to[1]) * Timetable.METRES_PER_LON, (from[0] - to[0]) * Timetable.METRES_PER_LAT);
    }

    /** Whether the rider is on the walk the trip starts with, and not somewhere else. */
    static boolean isOnPlannedWalk(Timetable timetable, Trip trip, double[] here, double[] ends) {
        Trip.Leg first = trip.legs.get(0);
        if (here == null || ends == null || !first.walk || first.toStop < 0) {
            return false;
        }
        double[] stop = {timetable.stopLat[first.toStop] / 1e6, timetable.stopLon[first.toStop] / 1e6};
        return metresBetween(here, stop) <= metresBetween(new double[] {ends[0], ends[1]}, stop) + 200;
    }

    /**
     * How the real length of a planned walk compares with the usual one for its straight line, to tell
     * what is left of it. {@link #UNKNOWN_SHARE} if the real length isn't known.
     */
    private static double shareOfWay(Timetable timetable, Trip.Leg walk, double[] ends) {
        if (!walk.walk || Footpaths.isGuess(timetable, walk, ends)) {
            return UNKNOWN_SHARE;
        }
        double[] from = walk.fromStop < 0 ? new double[] {ends[0], ends[1]} : placeOf(timetable, walk.fromStop);
        double[] to = walk.toStop < 0 ? new double[] {ends[2], ends[3]} : placeOf(timetable, walk.toStop);
        int straight = metresBetween(from, to);
        return straight <= 40 ? 1 : Math.max(0.77, Math.min(4, walk.metres / (straight * Planner.DETOUR)));
    }

    private static double[] placeOf(Timetable timetable, int stop) {
        return new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6};
    }

    /** The last stop passed, from the user's location, the bus or the clock, in that order. */
    static int stopPassed(
            Timetable timetable,
            int pattern,
            int from,
            int to,
            double[] here,
            long now,
            Trip.Leg leg,
            LegTracker.LegTimes times) {
        if (here != null) {
            int segment = RunFinder.segmentAt(
                    timetable,
                    pattern,
                    from,
                    to,
                    leg.trip,
                    IsraelTime.midnight(leg.day) + times.delay,
                    Timetable.toX(here[1]),
                    Timetable.toY(here[0]),
                    200,
                    now);
            if (segment >= 0) {
                return segment;
            }
        }
        if (times.bus != null && times.bus.passed >= from) {
            return Math.min(to - 1, times.bus.passed);
        }
        long mid = IsraelTime.midnight(leg.day) + times.delay;
        int passed = from;
        while (passed < to - 1 && mid + timetable.arrival(leg.trip, passed + 1) <= now) {
            passed++;
        }
        return passed;
    }

    static boolean isMovingAlong(Timetable timetable, Trip.Leg leg, double[] here, float bearing) {
        double[] place = RunFinder.project(
                timetable,
                timetable.linePattern[leg.line],
                Timetable.toX(here[1]),
                Timetable.toY(here[0]),
                120,
                bearing);
        return place != null
                && place[0] >= leg.board
                && place[0] < leg.alight
                && metresBetween(here, new double[] {
                            timetable.stopLat[leg.fromStop] / 1e6, timetable.stopLon[leg.fromStop] / 1e6
                        })
                        > 250;
    }
}
