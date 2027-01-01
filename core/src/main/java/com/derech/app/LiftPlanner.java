package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds where to get into a car and where to get out so as to arrive soonest, with buses or a walk
 * before and after. Driving times come from {@link Roads}.
 */
final class LiftPlanner {
    /** Shorter rides aren't worth it. */
    static final int SHORTEST_RIDE = 180;
    /** How long before the driver sets off it can make sense to leave. */
    private static final int EARLIEST_START = 4 * 3600;
    /** How long after leaving the car can still be met if the driver has no time of their own. */
    private static final int LATEST_MEETING = 8 * 3600;

    private static final int SAME_PLACE_METRES = 150;
    private static final int OTHER_PLACE_METRES = 1500;
    /** How much worse the second and third choice can be. */
    private static final int WORTH_SHOWING = 2700;
    // How much later the car can be at the last stop if nothing depends on it.
    private static final int SLACK = 60;
    // Getting out at the destination is worth this much of a later arrival.
    private static final int DOOR_TO_DOOR = 120;
    // The bus graph makes crossing the road look easy, so count a short detour for more.
    private static final int CROSSING_SECONDS = 60;
    private static final int CROSSING_WEIGHT = 3;

    private final Timetable timetable;
    private final Planner planner;
    private final double[] from;
    private final double[] driverStart;
    private final double[] driverGoal;
    private final double[] to;
    private final int detour;

    private int[] fromStart;
    private int[] toGoal;
    private int directDrive;

    /** One way to use the ride. */
    static final class Lift {
        /** The way to the car, or null to get in where the trip starts. */
        Trip before;

        int meetAt = -1;
        long meetBy;
        long carAt;
        /** Where to get out, or -1 at the destination. */
        int stop = -1;

        /** When the driver sets off. */
        long driverLeaves;

        int driveSeconds;
        long arriveAtStop;
        int detourSeconds;
        long leaveAt;
        /** The way on from there, or null if the ride goes all the way. */
        Trip trip;

        private long arrival;

        long arrive() {
            return trip == null ? arrival : trip.arrival();
        }
    }

    /**
     * @param driverStart where the driver sets off, or null if they start together
     * @param detour seconds the driver is willing to add
     */
    LiftPlanner(
            Timetable timetable,
            Planner planner,
            double[] from,
            double[] driverStart,
            double[] driverGoal,
            double[] to,
            int detour) {
        this.timetable = timetable;
        this.planner = planner;
        this.from = from;
        this.driverStart = startsTogether(from, driverStart) ? null : driverStart;
        this.driverGoal = driverGoal;
        this.to = to;
        this.detour = detour;
    }

    static boolean startsTogether(double[] from, double[] driverStart) {
        return driverStart == null || RideGuide.metresBetween(from, driverStart) <= SAME_PLACE_METRES;
    }

    /** From when on it makes sense to leave for a driver who sets off at a time. */
    static long earliestStart(long canLeaveAt, long driverLeavesAt) {
        return Math.max(canLeaveAt, driverLeavesAt - EARLIEST_START);
    }

    /** Margin for traffic: 15% of the drive, between 5 and 15 minutes. */
    static int spareSeconds(long drive) {
        return (int) Math.max(300, Math.min(900, drive * 15 / 100));
    }

    private boolean prepare(double[] start) {
        fromStart = Roads.drives(timetable, start, false);
        toGoal = Roads.drives(timetable, driverGoal, true);
        directDrive = Roads.secondsAt(timetable, fromStart, driverGoal);
        return directDrive < Roads.UNREACHABLE;
    }

    /**
     * Up to three places to get out when starting together, best first.
     *
     * <p>If {@code arriveBy} is false, {@code when} is the departure time and the soonest arrival
     * comes first. Otherwise it is the arrival time, and the latest departure comes first.
     */
    List<Lift> startingTogether(long when, boolean arriveBy, long now) {
        List<Lift> found = new ArrayList<>();
        if (!prepare(from)) {
            return found;
        }
        Lift allTheWay = allTheWay(when, arriveBy, now);
        boolean[] excluded = new boolean[timetable.stopCount()];
        for (int round = 0; round < 3; round++) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < excluded.length; i++) {
                if (!excluded[i] && timetable.isServed(i) && fromStart[i] + toGoal[i] <= directDrive + detour) {
                    candidates.add(i);
                }
            }
            if (candidates.size == 0) {
                break;
            }
            int[] stops = candidates.trim();
            long leave = when;
            if (arriveBy) {
                int[] secs = new int[stops.length];
                for (int i = 0; i < secs.length; i++) {
                    secs[i] = fromStart[stops[i]] + spareSeconds(fromStart[stops[i]]);
                }
                long[] latest = planner.latestDeparture(stops, secs, to[0], to[1], when, now);
                if (latest == null) {
                    break;
                }
                stops = new int[] {stops[(int) latest[0]]};
                leave = latest[1];
            }
            long[] times = new long[stops.length];
            for (int i = 0; i < times.length; i++) {
                times[i] = leave + fromStart[stops[i]] + spareSeconds(fromStart[stops[i]]);
            }
            Trip trip = planner.onward(stops, times, to[0], to[1], 0);
            if (trip == null) {
                break;
            }
            Lift lift = new Lift();
            lift.stop = trip.startStop;
            lift.leaveAt = leave;
            lift.carAt = leave;
            lift.driverLeaves = leave;
            lift.driveSeconds = fromStart[lift.stop];
            lift.arriveAtStop = leave + lift.driveSeconds;
            lift.trip = trip;
            lift.detourSeconds = Math.max(0, fromStart[lift.stop] + toGoal[lift.stop] - directDrive);
            if (!found.isEmpty()
                    && (arriveBy
                            ? lift.leaveAt < found.get(0).leaveAt - WORTH_SHOWING
                            : lift.arrive() > found.get(0).arrive() + WORTH_SHOWING)) {
                break;
            }
            if (allTheWay != null
                    && (arriveBy
                            ? allTheWay.leaveAt + DOOR_TO_DOOR >= lift.leaveAt
                            : allTheWay.arrive() - DOOR_TO_DOOR <= lift.arrive())) {
                break;
            }
            found.add(lift);
            exclude(excluded, timetable.stopX[lift.stop], timetable.stopY[lift.stop]);
        }
        if (allTheWay != null && found.size() < 3) {
            found.add(allTheWay);
        }
        return found;
    }

    private Lift allTheWay(long when, boolean arriveBy, long now) {
        int drive = Roads.secondsAt(timetable, fromStart, to);
        int toEnd = Roads.secondsAt(timetable, toGoal, to);
        if (drive + toEnd > directDrive + detour) {
            return null;
        }
        Lift lift = new Lift();
        lift.leaveAt = arriveBy ? when - drive - spareSeconds(drive) : when;
        lift.carAt = lift.leaveAt;
        lift.driverLeaves = lift.leaveAt;
        lift.driveSeconds = drive;
        lift.arriveAtStop = lift.leaveAt + drive;
        lift.detourSeconds = Math.max(0, drive + toEnd - directDrive);
        lift.arrival = lift.arriveAtStop + spareSeconds(drive);
        return lift.leaveAt < now ? null : lift;
    }

    private void exclude(boolean[] excluded, int x, int y) {
        IntList near = new IntList(512);
        timetable.stopsWithin(x, y, OTHER_PLACE_METRES, near);
        for (int i = 0; i < near.size; i += 2) {
            excluded[near.items[i]] = true;
        }
    }

    /**
     * Up to three ways to join a driver who starts elsewhere, best first. The soonest arrival counts,
     * then leaving late.
     *
     * @param leaves when the driver sets off
     * @param earliest from when on the user can leave
     */
    List<Lift> joining(long leaves, long earliest) {
        List<Lift> found = new ArrayList<>();
        if (!prepare(driverStart)) {
            return found;
        }
        Joining joining = new Joining(leaves, earliest);
        int n = timetable.stopCount();
        int driveOn = Roads.secondsAt(timetable, joining.ride, to);
        int toEnd = Roads.secondsAt(timetable, toGoal, to);
        long allTheWay =
                driveOn + toEnd <= directDrive + detour ? leaves + driveOn + spareSeconds(driveOn) : Long.MAX_VALUE;
        boolean[] excluded = new boolean[n];
        for (int round = 0; round < 3 && found.size() < 3; round++) {
            Trip trip = joining.onward(excluded);
            if (trip != null && allTheWay - DOOR_TO_DOOR <= trip.arrival()) {
                trip = null;
            }
            long arrival = trip == null ? allTheWay : trip.arrival();
            if (arrival == Long.MAX_VALUE
                    || !found.isEmpty() && arrival > found.get(0).arrive() + WORTH_SHOWING) {
                break;
            }
            Lift lift = joining.pickUp(trip, null);
            if (lift != null) {
                found.add(lift);
            }
            if (lift != null && round == 0) {
                boolean[] tooClose = new boolean[n];
                exclude(
                        tooClose,
                        lift.meetAt < 0 ? Timetable.toX(from[1]) : timetable.stopX[lift.meetAt],
                        lift.meetAt < 0 ? Timetable.toY(from[0]) : timetable.stopY[lift.meetAt]);
                Lift elsewhere = joining.pickUp(trip, tooClose);
                if (elsewhere != null && elsewhere.leaveAt >= lift.leaveAt - WORTH_SHOWING) {
                    found.add(elsewhere);
                }
            }
            if (trip == null) {
                break;
            }
            exclude(excluded, timetable.stopX[trip.startStop], timetable.stopY[trip.startStop]);
        }
        return found;
    }

    /** Times here are in seconds since the driver sets off. */
    private final class Joining {
        private final long leaves;
        private final long earliest;
        // Whether the user can be at each stop in time.
        private final boolean[] canMeet;
        private final int atDoor;
        /** When the car can be at each stop with the user in it. */
        final int[] ride;

        Joining(long leaves, long earliest) {
            this.leaves = leaves;
            this.earliest = earliest;
            int n = timetable.stopCount();
            canMeet = new boolean[n];
            int[] joinedAt = new int[n + 1];
            Arrays.fill(joinedAt, Roads.UNREACHABLE);
            long[] arrivals = planner.arrivals(from[0], from[1], earliest, leaves + directDrive + detour);
            for (int i = 0; i < n; i++) {
                canMeet[i] = timetable.isServed(i)
                        && fromStart[i] + toGoal[i] <= directDrive + detour
                        && arrivals[i] <= meetBy(fromStart[i]);
                joinedAt[i] = canMeet[i] ? fromStart[i] : Roads.UNREACHABLE;
            }
            int door = Roads.secondsAt(timetable, fromStart, from);
            atDoor =
                    leaves + door >= earliest && door + Roads.secondsAt(timetable, toGoal, from) <= directDrive + detour
                            ? door
                            : Roads.UNREACHABLE;
            joinedAt[n] = atDoor;
            ride = Roads.rides(timetable, joinedAt, from, SHORTEST_RIDE);
        }

        private long meetBy(int drive) {
            return leaves + drive - spareSeconds(drive);
        }

        /** The best way on from anywhere the car can bring the user, or null. */
        Trip onward(boolean[] excluded) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < excluded.length; i++) {
                if (!excluded[i] && timetable.isServed(i) && ride[i] + toGoal[i] <= directDrive + detour) {
                    candidates.add(i);
                }
            }
            if (candidates.size == 0) {
                return null;
            }
            int[] stops = candidates.trim();
            long[] times = new long[stops.length];
            for (int i = 0; i < times.length; i++) {
                int drive = ride[stops[i]];
                times[i] = leaves + drive + spareSeconds(drive);
            }
            return planner.onward(stops, times, to[0], to[1], 0);
        }

        /**
         * Chooses where to get in.
         *
         * @param trip the way on after the ride, or null if it goes all the way
         * @param excluded stops not to get in at, which also rules out the start, or null
         */
        Lift pickUp(Trip trip, boolean[] excluded) {
            int stop = trip == null ? -1 : trip.startStop;
            int[] toStop = trip == null ? Roads.drives(timetable, to, true) : Roads.drivesTo(timetable, stop);
            int toEnd = trip == null ? Roads.secondsAt(timetable, toGoal, to) : toGoal[stop];
            int soonest = trip == null ? Roads.secondsAt(timetable, ride, to) : ride[stop];
            int latest = soonest + SLACK;
            List<Trip.Leg> rides = trip == null ? new ArrayList<>() : trip.rides();
            if (!rides.isEmpty()) {
                // There may be time to spare before the bus.
                Trip.Leg first = trip.legs.get(0);
                long ready = rides.get(0).from - (first.walk ? first.seconds() : 0) - leaves;
                latest = (int) Math.max(soonest, ready - spareSeconds(ready));
            }
            int byEnd = Math.min(latest, directDrive + detour - toEnd);
            boolean[] isPossible = new boolean[canMeet.length];
            IntList stops = new IntList(1024);
            for (int i = 0; i < canMeet.length; i++) {
                isPossible[i] = canMeet[i]
                        && (excluded == null || !excluded[i])
                        && toStop[i] >= SHORTEST_RIDE
                        && fromStart[i] + toStop[i] <= byEnd;
                if (isPossible[i]) {
                    stops.add(i);
                }
            }
            int shortest = directDrive - toEnd;
            Trip before = stops.size == 0 ? null : wayTo(stops.trim(), toStop, shortest);
            if (before != null && before.rideCount() > 0) {
                meetOnTheWay(before, isPossible, toStop, shortest);
            }
            int fromDoor = Roads.secondsAt(timetable, toStop, from);
            boolean isDoorPossible = excluded == null
                    && atDoor < Roads.UNREACHABLE
                    && fromDoor >= SHORTEST_RIDE
                    && atDoor + fromDoor <= byEnd;
            if (before == null && !isDoorPossible) {
                return null;
            }
            Lift lift = new Lift();
            int joined = atDoor;
            int drive = fromDoor;
            if (before != null) {
                int meetAt = before.legs.get(before.legs.size() - 1).toStop;
                long doorLeaves = leaves + atDoor - costOf(atDoor + fromDoor - shortest);
                if (!isDoorPossible
                        || before.departure() - Planner.SMALL_CHANGE_COST * before.rideCount() > doorLeaves) {
                    lift.before = before;
                    lift.meetAt = meetAt;
                    joined = fromStart[meetAt];
                    drive = toStop[meetAt];
                }
            }
            lift.driverLeaves = leaves;
            lift.carAt = leaves + joined;
            lift.meetBy = lift.before == null ? lift.carAt : meetBy(joined);
            lift.leaveAt = lift.before == null ? lift.carAt : lift.before.departure();
            lift.stop = stop;
            lift.driveSeconds = drive;
            lift.arriveAtStop = lift.carAt + drive;
            lift.detourSeconds = Math.max(0, joined + drive + toEnd - directDrive);
            lift.trip = trip;
            lift.arrival = lift.arriveAtStop + spareSeconds(joined + drive);
            return lift;
        }

        /** The way to the stop that lets the user leave last. */
        private Trip wayTo(int[] stops, int[] toStop, int shortest) {
            long[] goals = new long[stops.length];
            long[] times = new long[stops.length];
            for (int i = 0; i < stops.length; i++) {
                int drive = fromStart[stops[i]];
                times[i] = meetBy(drive);
                goals[i] = times[i] - costOf(drive + toStop[stops[i]] - shortest);
            }
            return latestWay(stops, goals, times, earliest);
        }

        /**
         * After the last bus there may be time to walk to where the car passes anyway, such as the other
         * side of the road.
         */
        private void meetOnTheWay(Trip before, boolean[] isPossible, int[] toStop, int shortest) {
            long[] latest = new long[isPossible.length];
            int[] extra = new int[isPossible.length];
            for (int i = 0; i < latest.length; i++) {
                latest[i] = isPossible[i] ? meetBy(fromStart[i]) : Long.MIN_VALUE;
                extra[i] = isPossible[i] ? fromStart[i] + toStop[i] - shortest : 0;
            }
            walkToTheWay(before, latest, extra);
        }
    }

    /** What a detour counts for, in seconds. */
    private static int costOf(int extra) {
        return extra + CROSSING_WEIGHT * Math.min(extra, CROSSING_SECONDS);
    }

    private Trip latestWay(int[] stops, long[] goals, long[] times, long earliest) {
        Trip way = planner.latestTo(stops, goals, times, from[0], from[1], earliest);
        return way != null ? way : planner.latestTo(stops, times, times, from[0], from[1], earliest);
    }

    /**
     * Ends the way to the car at another stop near the last bus if that is better for the driver.
     *
     * @param latest when to be at each stop at the latest
     * @param extra the driver's detour to meet at each stop
     */
    private void walkToTheWay(Trip before, long[] latest, int[] extra) {
        Trip.Leg last = before.legs.get(before.legs.size() - 1);
        IntList walks = planner.walksFrom(last.fromStop);
        int best = Integer.MAX_VALUE;
        int chosen = -1;
        for (int i = 0; i < walks.size; i += 2) {
            int stop = walks.items[i];
            int walk = walks.items[i + 1];
            int cost = walk + costOf(extra[stop]);
            if (last.from + walk <= latest[stop] && cost < best) {
                best = cost;
                chosen = i;
            }
        }
        if (chosen >= 0) {
            planner.endAt(before, walks.items[chosen], walks.items[chosen + 1]);
        }
    }

    /**
     * Up to three ways to join a driver who sets off so that they arrive when the user does, best first.
     *
     * @param when when the user can leave, or has to arrive
     */
    List<Lift> meeting(long when, boolean arriveBy, long now) {
        if (!prepare(driverStart)) {
            return new ArrayList<>();
        }
        Meeting meeting = new Meeting(now);
        return arriveBy ? meeting.arrivingBy(when) : meeting.leavingAt(when);
    }

    /**
     * For a driver who comes when the user does. In the arrays here, what follows the last stop is for the
     * user's start, or for the destination where it's about getting out.
     */
    private final class Meeting {
        private final long now;
        private final int n = timetable.stopCount();
        private final int most = directDrive + detour;
        private final int[] toPickUp;
        private final int[] fromDropOff;
        private final int[] toDestination;
        private final int spareAtGoal;

        Meeting(long now) {
            this.now = now;
            toPickUp = withPoint(fromStart, from);
            fromDropOff = withPoint(toGoal, to);
            toDestination = withPoint(Roads.drives(timetable, to, true), from);
            spareAtGoal = spareSeconds(Roads.secondsAt(timetable, fromStart, to));
        }

        private int[] withPoint(int[] drives, double[] point) {
            int[] longer = Arrays.copyOf(drives, n + 1);
            longer[n] = Roads.secondsAt(timetable, drives, point);
            return longer;
        }

        List<Lift> leavingAt(long leave) {
            List<Lift> found = new ArrayList<>();
            long[] carAt = new long[n + 1];
            long[] arrivals = planner.arrivals(from[0], from[1], leave, leave + LATEST_MEETING);
            for (int i = 0; i <= n; i++) {
                boolean isPossible = i == n || timetable.isServed(i) && arrivals[i] < Long.MAX_VALUE;
                carAt[i] = isPossible && toPickUp[i] < Roads.UNREACHABLE
                        ? Math.max(i == n ? leave : arrivals[i], now + toPickUp[i])
                        : Long.MAX_VALUE;
            }
            int[] ride = ridesFrom(carAt);
            boolean[] excluded = new boolean[n];
            for (int round = 0; round < 3 && found.size() < 3; round++) {
                Trip trip = wayOn(ride, excluded);
                long arrival = trip == null ? arrivalByCar(ride) : trip.arrival();
                if (arrival == Long.MAX_VALUE
                        || !found.isEmpty() && arrival > found.get(0).arrive() + WORTH_SHOWING) {
                    break;
                }
                Lift lift = pickUp(trip, ride, carAt, leave, null);
                if (lift != null) {
                    found.add(lift);
                }
                if (lift != null && round == 0) {
                    boolean[] tooClose = new boolean[n];
                    excludeAround(tooClose, lift.meetAt);
                    Lift elsewhere = pickUp(trip, ride, carAt, leave, tooClose);
                    if (elsewhere != null && elsewhere.leaveAt >= lift.leaveAt - WORTH_SHOWING) {
                        found.add(elsewhere);
                    }
                }
                if (trip == null) {
                    break;
                }
                exclude(excluded, timetable.stopX[trip.startStop], timetable.stopY[trip.startStop]);
            }
            return found;
        }

        List<Lift> arrivingBy(long by) {
            List<Lift> found = new ArrayList<>();
            long earliest = Math.max(now, by - LATEST_MEETING);
            long[] latest = planner.latestAtStops(to[0], to[1], by, earliest);
            // Time runs backwards here, from when the user has to arrive.
            int[] gotOutAt = new int[n + 1];
            for (int i = 0; i < n; i++) {
                gotOutAt[i] = latest[i] == Long.MIN_VALUE || !timetable.isServed(i) || fromStart[i] >= Roads.UNREACHABLE
                        ? Roads.UNREACHABLE
                        : (int) (by - latest[i]) + spareSeconds(fromStart[i]);
            }
            gotOutAt[n] = spareAtGoal;
            Roads.SharedRides rides = new Roads.SharedRides(
                    timetable, gotOutAt, fromDropOff, to, toPickUp, from, withPoint(Roads.drives(timetable, from, false), to), most, SHORTEST_RIDE, true);
            long[] carBy = new long[n + 1];
            int[] extra = new int[n + 1];
            for (int i = 0; i <= n; i++) {
                carBy[i] = by - rides.seconds[i];
                extra[i] = Math.max(0, rides.driven[i] + toPickUp[i] - directDrive);
                if (rides.seconds[i] >= Roads.UNREACHABLE || carBy[i] < now + toPickUp[i]) {
                    carBy[i] = Long.MIN_VALUE;
                }
            }
            for (int round = 0; round < 3; round++) {
                Lift lift = wayToCar(carBy, extra, earliest);
                if (lift == null || !found.isEmpty() && lift.leaveAt < found.get(0).leaveAt - WORTH_SHOWING) {
                    break;
                }
                long[] carAt = new long[n + 1];
                Arrays.fill(carAt, Long.MAX_VALUE);
                carAt[lift.meetAt < 0 ? n : lift.meetAt] = lift.carAt;
                int[] ride = ridesFrom(carAt);
                getOut(lift, wayOn(ride, new boolean[n]), ride);
                if (lift.arrive() == Long.MAX_VALUE) {
                    break;
                }
                found.add(lift);
                boolean[] tooClose = new boolean[n];
                excludeAround(tooClose, lift.meetAt);
                for (int i = 0; i < n; i++) {
                    carBy[i] = tooClose[i] ? Long.MIN_VALUE : carBy[i];
                }
                carBy[n] = Long.MIN_VALUE;
            }
            return found;
        }

        private void excludeAround(boolean[] excluded, int stop) {
            exclude(
                    excluded,
                    stop < 0 ? Timetable.toX(from[1]) : timetable.stopX[stop],
                    stop < 0 ? Timetable.toY(from[0]) : timetable.stopY[stop]);
        }

        /** When the user can be at each stop by car at the soonest, in seconds from now. */
        private int[] ridesFrom(long[] carAt) {
            int[] joinedAt = new int[n + 1];
            for (int i = 0; i <= n; i++) {
                joinedAt[i] = carAt[i] == Long.MAX_VALUE ? Roads.UNREACHABLE : (int) (carAt[i] - now);
            }
            return new Roads.SharedRides(
                            timetable, joinedAt, toPickUp, from, fromDropOff, to, toDestination, most, SHORTEST_RIDE, false)
                    .seconds;
        }

        private long arrivalByCar(int[] ride) {
            return ride[n] < Roads.UNREACHABLE ? now + ride[n] + spareAtGoal : Long.MAX_VALUE;
        }

        /** The best way on from anywhere the car can bring the user, or null if staying in it is as good. */
        private Trip wayOn(int[] ride, boolean[] excluded) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < n; i++) {
                if (!excluded[i] && timetable.isServed(i) && ride[i] < Roads.UNREACHABLE) {
                    candidates.add(i);
                }
            }
            if (candidates.size == 0) {
                return null;
            }
            int[] stops = candidates.trim();
            long[] times = new long[stops.length];
            for (int i = 0; i < times.length; i++) {
                times[i] = now + ride[stops[i]] + spareSeconds(fromStart[stops[i]]);
            }
            Trip trip = planner.onward(stops, times, to[0], to[1], 0);
            return trip == null || arrivalByCar(ride) - DOOR_TO_DOOR <= trip.arrival() ? null : trip;
        }

        /** Chooses where to get in for a way on, or for going all the way if that is null. */
        private Lift pickUp(Trip trip, int[] ride, long[] carAt, long leave, boolean[] excluded) {
            int dropOff = trip == null ? n : trip.startStop;
            int[] drive = trip == null ? toDestination : withPoint(Roads.drivesTo(timetable, dropOff), from);
            long by = now + ride[dropOff] + SLACK;
            if (trip != null && trip.rideCount() > 0) {
                // There may be time to spare before the bus.
                Trip.Leg first = trip.legs.get(0);
                long ready = trip.rides().get(0).from - (first.walk ? first.seconds() : 0);
                by = Math.max(now + ride[dropOff], ready - spareSeconds(fromStart[dropOff]));
            }
            long[] carBy = new long[n + 1];
            int[] extra = new int[n + 1];
            for (int i = 0; i <= n; i++) {
                int way = toPickUp[i] + drive[i] + fromDropOff[dropOff];
                boolean isPossible = carAt[i] <= by - drive[i]
                        && drive[i] >= SHORTEST_RIDE
                        && way <= most
                        && (excluded == null || i < n && !excluded[i]);
                carBy[i] = isPossible ? by - drive[i] : Long.MIN_VALUE;
                extra[i] = isPossible ? Math.max(0, way - directDrive) : 0;
            }
            Lift lift = wayToCar(carBy, extra, leave);
            if (lift != null) {
                getOut(lift, trip, ride);
            }
            return lift;
        }

        /**
         * The way to the car that lets the user leave last, or null.
         *
         * @param carBy when the car has to be at each stop at the latest
         * @param extra the driver's detour to meet there
         */
        private Lift wayToCar(long[] carBy, int[] extra, long earliest) {
            IntList possible = new IntList(1024);
            for (int i = 0; i < n; i++) {
                if (carBy[i] > Long.MIN_VALUE) {
                    possible.add(i);
                }
            }
            int[] stops = possible.trim();
            long[] goals = new long[stops.length];
            long[] times = new long[stops.length];
            for (int i = 0; i < stops.length; i++) {
                times[i] = carBy[stops[i]];
                goals[i] = times[i] - costOf(extra[stops[i]]);
            }
            Trip before = stops.length == 0 ? null : latestWay(stops, goals, times, earliest);
            Lift lift = new Lift();
            int meetAt = n;
            if (before != null) {
                if (before.rideCount() > 0) {
                    walkToTheWay(before, carBy, extra);
                }
                if (carBy[n] == Long.MIN_VALUE
                        || before.departure() - Planner.SMALL_CHANGE_COST * before.rideCount()
                                > carBy[n] - costOf(extra[n])) {
                    meetAt = before.legs.get(before.legs.size() - 1).toStop;
                    lift.before = before;
                    lift.meetAt = meetAt;
                }
            }
            if (lift.before == null && carBy[n] == Long.MIN_VALUE) {
                return null;
            }
            lift.meetBy = lift.before == null ? carBy[n] : before.arrival();
            lift.carAt = Math.max(lift.meetBy, now + toPickUp[meetAt]);
            lift.driverLeaves = lift.carAt - toPickUp[meetAt];
            lift.leaveAt = lift.before == null ? lift.carAt : before.departure();
            return lift;
        }

        /** Adds where to get out. */
        private void getOut(Lift lift, Trip trip, int[] ride) {
            int dropOff = trip == null ? n : trip.startStop;
            int[] drive = trip == null ? toDestination : withPoint(Roads.drivesTo(timetable, dropOff), from);
            lift.trip = trip;
            lift.stop = trip == null ? -1 : dropOff;
            lift.driveSeconds = drive[lift.meetAt < 0 ? n : lift.meetAt];
            lift.arriveAtStop = lift.carAt + lift.driveSeconds;
            lift.detourSeconds = (int) Math.max(
                    0, lift.arriveAtStop - lift.driverLeaves + fromDropOff[dropOff] - directDrive);
            lift.arrival = ride[dropOff] < Roads.UNREACHABLE ? lift.arriveAtStop + spareAtGoal : Long.MAX_VALUE;
        }
    }
}
