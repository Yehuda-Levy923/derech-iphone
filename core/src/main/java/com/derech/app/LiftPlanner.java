package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds where to get into a car and where to get out so as to arrive soonest, with buses or a walk
 * before and after. Driving times come from {@link Roads}.
 */
final class LiftPlanner {
    /** How far along the driver's way a ride has to bring the user. */
    static final int SHORTEST_RIDE = 180;
    /** Better still is a quarter of that way, up to this, if it costs the user little time. */
    private static final int LONG_ENOUGH_RIDE = 600;

    private static final int WORTH_A_LONGER_RIDE = 600;
    /** How long before the driver sets off it can make sense to leave. */
    private static final int EARLIEST_START = 4 * 3600;

    /** How far to look for a place to meet, and further only if there is none. */
    private static final int[] SEARCH_SECONDS = {4 * 3600, 12 * 3600, 36 * 3600};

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
    /** Where the user can get off the bus they are on, or null if they aren't on one. */
    private final StopsAhead aboard;

    private int[] fromStart;
    private int[] toGoal;
    private int directDrive;

    /** One way to use the ride. */
    static final class Lift {
        /** The way to the car, or null to get in where the trip starts. */
        Trip before;

        boolean isFlexible;

        int meetAt = -1;
        /** When to be there: some time before a car that won't wait, or else when the user arrives. */
        long meetBy;

        long driverLeaves;
        long carAt;
        /** Where to get out, or -1 at the destination. */
        int stop = -1;

        int driveSeconds;
        long arriveAtStop;
        int detourSeconds;
        long leaveAt;
        /** The way on from there, or null if the ride goes all the way. */
        Trip trip;

        private int spareSeconds;

        private long arrival;

        /** Not if the driver would come a long way to take the user the last bit after a bus. */
        boolean isWorthwhile() {
            return driveSeconds >= LONG_ENOUGH_RIDE || before == null || before.rideCount() == 0;
        }

        long arrive() {
            return trip == null ? arrival : trip.arrival();
        }

        /** The way to the car, the ride and the way on as one trip. */
        Trip asTrip(int aim) {
            Trip whole = new Trip();
            whole.aim = aim;
            if (before != null) {
                whole.legs.addAll(before.legs);
            }
            Trip.Leg ride = new Trip.Leg();
            ride.from = carAt;
            ride.to = arriveAtStop;
            ride.fromStop = meetAt;
            ride.toStop = stop;
            ride.car = new Trip.Car();
            ride.car.isFlexible = isFlexible;
            ride.car.secondsToMeet = (int) (driverLeaves == 0 ? 0 : carAt - driverLeaves);
            ride.car.spareSeconds = spareSeconds;
            whole.legs.add(ride);
            if (trip != null) {
                whole.legs.addAll(trip.legs);
                Trip.Leg walk = trip.legs.get(0);
                if (walk.walk && walk.from < ride.to) {
                    // The car can use some of the time there is before the bus.
                    long seconds = walk.seconds();
                    walk.from = ride.to;
                    walk.to = ride.to + seconds;
                }
            }
            return whole;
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
        this(
                timetable,
                planner,
                from,
                null,
                startsTogether(from, driverStart) ? null : driverStart,
                driverGoal,
                to,
                detour);
    }

    /** For someone who is on a bus and will get into the car later. */
    LiftPlanner(
            Timetable timetable,
            Planner planner,
            StopsAhead aboard,
            double[] driverStart,
            double[] driverGoal,
            double[] to,
            int detour) {
        this(
                timetable,
                planner,
                new double[] {timetable.stopLat[aboard.stops[0]] / 1e6, timetable.stopLon[aboard.stops[0]] / 1e6},
                aboard,
                driverStart,
                driverGoal,
                to,
                detour);
    }

    private LiftPlanner(
            Timetable timetable,
            Planner planner,
            double[] from,
            StopsAhead aboard,
            double[] driverStart,
            double[] driverGoal,
            double[] to,
            int detour) {
        this.timetable = timetable;
        this.planner = planner;
        this.from = from;
        this.aboard = aboard;
        this.driverStart = driverStart;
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
            lift.spareSeconds = spareSeconds(lift.driveSeconds);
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
        lift.spareSeconds = spareSeconds(drive);
        lift.arrival = lift.arriveAtStop + lift.spareSeconds;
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
     * Up to three ways to join a driver who starts elsewhere and sets off at a fixed time, best first.
     * The soonest arrival counts, then leaving late.
     *
     * @param earliest from when on the user can leave
     */
    List<Lift> joining(long leaves, long earliest) {
        if (!prepare(driverStart)) {
            return new ArrayList<>();
        }
        return new Joining(leaves, earliest, false).soonest(leaves + directDrive + detour);
    }

    /**
     * Up to three ways to join a driver who sets off so as to be there when the user is.
     *
     * @param earliest from when on the user can leave
     * @param now from when on the driver can
     */
    List<Lift> meeting(long earliest, long now) {
        List<Lift> found = new ArrayList<>();
        if (prepare(driverStart)) {
            for (int i = 0; i < SEARCH_SECONDS.length && found.isEmpty(); i++) {
                found = new Joining(now, earliest, true).soonestWithLongRide(earliest + SEARCH_SECONDS[i]);
            }
        }
        return found;
    }

    /** Like {@link #meeting}, but leaving as late as possible to arrive by a time. */
    List<Lift> meetingToArriveBy(long by, long now) {
        List<Lift> found = new ArrayList<>();
        if (prepare(driverStart)) {
            for (int i = 0; i < SEARCH_SECONDS.length && found.isEmpty(); i++) {
                found = new Joining(now, now, true).latestWithLongRide(by, Math.max(now, by - SEARCH_SECONDS[i]));
            }
        }
        return found;
    }

    /** How far along their way a ride should go to be worth the driver's trouble. */
    int longRideSeconds() {
        return Math.max(SHORTEST_RIDE, Math.min(LONG_ENOUGH_RIDE, directDrive / 4));
    }

    /** Times without a date are in seconds since {@code start}. */
    private final class Joining {
        private final long start;
        private final long driverFrom;
        private final long earliest;
        /** Whether the driver sets off when it suits the user, rather than at a fixed time. */
        private final boolean isFlexible;

        private final int n = timetable.stopCount();
        private final int longestWay = directDrive + detour;
        private final int[] toDestination = Roads.drives(timetable, to, true);
        private final int startToDestination = Roads.secondsAt(timetable, fromStart, to);
        private final int spareToDestination = spareSeconds(startToDestination);
        private final int destinationToEnd = Roads.secondsAt(timetable, toGoal, to);
        private int shortestRide = SHORTEST_RIDE;
        private final int startToDoor = Roads.secondsAt(timetable, fromStart, from);
        private final boolean isDoorOnTheWay =
                aboard == null && startToDoor + Roads.secondsAt(timetable, toGoal, from) <= longestWay;
        // When the user can get in at each stop, and last at the start of their trip.
        private final int[] joinedAt = new int[n + 1];
        // How far the driver has come by then.
        private final int[] wayThere = Arrays.copyOf(fromStart, n + 1);

        Joining(long driverFrom, long earliest, boolean isFlexible) {
            start = Math.min(driverFrom, earliest);
            this.driverFrom = driverFrom;
            this.earliest = earliest;
            this.isFlexible = isFlexible;
            wayThere[n] = startToDoor;
        }

        /** When the car can be somewhere at the earliest, or when it is there if the time is fixed. */
        private long carAt(int drive) {
            return driverFrom + drive;
        }

        List<Lift> soonest(long until) {
            return soonest(arrivals(until));
        }

        private long[] arrivals(long until) {
            return aboard == null
                    ? planner.arrivals(from[0], from[1], earliest, until)
                    : planner.arrivals(aboard.stops, aboard.times, until);
        }

        List<Lift> soonestWithLongRide(long until) {
            long[] there = arrivals(until);
            List<Lift> found = soonest(there);
            shortestRide = longRideSeconds();
            if (found.isEmpty() || found.get(0).driveSeconds >= shortestRide) {
                return found;
            }
            List<Lift> longer = soonest(there);
            return longer.isEmpty() || longer.get(0).arrive() > found.get(0).arrive() + WORTH_A_LONGER_RIDE
                    ? found
                    : longer;
        }

        List<Lift> latestWithLongRide(long by, long floor) {
            long[] latest = planner.latestTimes(to[0], to[1], by, floor);
            List<Lift> found = latest(by, latest);
            shortestRide = longRideSeconds();
            if (found.isEmpty() || found.get(0).driveSeconds >= shortestRide) {
                return found;
            }
            List<Lift> longer = latest(by, latest);
            return longer.isEmpty() || longer.get(0).leaveAt < found.get(0).leaveAt - WORTH_A_LONGER_RIDE
                    ? found
                    : longer;
        }

        /** The soonest arrivals, if the user can be at each stop at a time. */
        private List<Lift> soonest(long[] there) {
            List<Lift> found = new ArrayList<>();
            Arrays.fill(joinedAt, Roads.UNREACHABLE);
            for (int i = 0; i < n; i++) {
                if (timetable.isServed(i) && there[i] < Long.MAX_VALUE && fromStart[i] + toGoal[i] <= longestWay) {
                    long car = carAt(fromStart[i]);
                    if (isFlexible) {
                        joinedAt[i] = (int) (Math.max(there[i], car) - start);
                    } else if (there[i] <= car - spareSeconds(fromStart[i])) {
                        joinedAt[i] = (int) (car - start);
                    }
                }
            }
            if (isDoorOnTheWay && (isFlexible || carAt(startToDoor) >= earliest)) {
                joinedAt[n] = (int) (Math.max(earliest, carAt(startToDoor)) - start);
            }
            int[] ride =
                    Roads.rides(timetable, joinedAt, wayThere, from, false, toGoal, longestWay, wayThere, shortestRide);
            int atDestination = soonestAtDestination();
            boolean[] excluded = new boolean[n];
            for (int round = 0; round < 3 && found.size() < 3; round++) {
                Trip trip = onward(ride, excluded);
                if (trip != null
                        && atDestination < Roads.UNREACHABLE
                        && start + atDestination + spareToDestination - DOOR_TO_DOOR <= trip.arrival()) {
                    trip = null;
                }
                if (trip == null && atDestination == Roads.UNREACHABLE) {
                    break;
                }
                long arrival = trip == null ? start + atDestination + spareToDestination : trip.arrival();
                if (!found.isEmpty() && arrival > found.get(0).arrive() + WORTH_SHOWING) {
                    break;
                }
                int soonest = trip == null ? atDestination : ride[trip.startStop];
                Lift lift = pickUp(trip, soonest, null);
                if (lift != null) {
                    found.add(lift);
                }
                if (lift != null && round == 0) {
                    boolean[] tooClose = new boolean[n];
                    excludeAround(tooClose, lift);
                    Lift elsewhere = pickUp(trip, soonest, tooClose);
                    if (elsewhere != null && elsewhere.leaveAt >= lift.leaveAt - WORTH_SHOWING) {
                        found.add(elsewhere);
                    }
                }
                if (trip == null) {
                    break;
                }
                exclude(excluded, timetable.stopX[trip.startStop], timetable.stopY[trip.startStop]);
            }
            putLatestFirst(found);
            return found;
        }

        /** Among those that arrive about as soon as the first, the one that leaves latest comes first. */
        private void putLatestFirst(List<Lift> found) {
            Lift best = found.isEmpty() ? null : found.get(0);
            for (Lift lift : found) {
                if (lift.arrive() <= found.get(0).arrive() + DOOR_TO_DOOR && leaveFor(lift) > leaveFor(best)) {
                    best = lift;
                }
            }
            if (best != null) {
                found.remove(best);
                found.add(0, best);
            }
        }

        private long leaveFor(Lift lift) {
            return lift.leaveAt - (lift.before == null ? 0 : Planner.SMALL_CHANGE_COST * lift.before.rideCount());
        }

        private void excludeAround(boolean[] excluded, Lift lift) {
            exclude(
                    excluded,
                    lift.meetAt < 0 ? Timetable.toX(from[1]) : timetable.stopX[lift.meetAt],
                    lift.meetAt < 0 ? Timetable.toY(from[0]) : timetable.stopY[lift.meetAt]);
        }

        /** When the car can first be at the destination with the user in it. */
        private int soonestAtDestination() {
            int best = Roads.UNREACHABLE;
            for (int i = 0; i < n; i++) {
                if (startToDestination - fromStart[i] >= shortestRide
                        && fromStart[i] + toDestination[i] + destinationToEnd <= longestWay) {
                    best = Math.min(best, joinedAt[i] + toDestination[i]);
                }
            }
            int fromDoor = Roads.secondsAt(timetable, toDestination, from);
            if (startToDestination - startToDoor >= shortestRide
                    && startToDoor + fromDoor + destinationToEnd <= longestWay) {
                best = Math.min(best, joinedAt[n] + fromDoor);
            }
            return best;
        }

        /** The best way on from anywhere the car can bring the user, or null. */
        private Trip onward(int[] ride, boolean[] excluded) {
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
                times[i] = start + ride[stops[i]] + spareSeconds(fromStart[stops[i]]);
            }
            return planner.onward(stops, times, to[0], to[1], 0);
        }

        /**
         * Chooses where to get in.
         *
         * @param trip the way on after the ride, or null if it goes all the way
         * @param soonest when the car can first be where the user gets out
         * @param excluded stops not to get in at, which also rules out the start, or null
         */
        private Lift pickUp(Trip trip, int soonest, boolean[] excluded) {
            int stop = trip == null ? -1 : trip.startStop;
            int[] toStop = trip == null ? toDestination : Roads.drivesTo(timetable, stop);
            int toEnd = trip == null ? destinationToEnd : toGoal[stop];
            int startToStop = trip == null ? startToDestination : fromStart[stop];
            int fromDoor = Roads.secondsAt(timetable, toStop, from);
            boolean hasBus = trip != null && trip.rideCount() > 0;
            int latest = soonest + SLACK;
            if (hasBus) {
                // There may be time to spare before the bus.
                Trip.Leg first = trip.legs.get(0);
                long ready = trip.rides().get(0).from - (first.walk ? first.seconds() : 0);
                latest = (int) Math.max(soonest, ready - spareSeconds(fromStart[stop]) - start);
            }
            Meeting meeting = new Meeting();
            for (int i = 0; i < n; i++) {
                int extra = fromStart[i] + toStop[i] + toEnd - directDrive;
                if (startToStop - fromStart[i] >= shortestRide
                        && extra <= detour
                        && joinedAt[i] + toStop[i] <= latest
                        && (excluded == null || !excluded[i])) {
                    meeting.add(
                            i,
                            isFlexible ? start + latest - toStop[i] : carAt(fromStart[i]) - spareSeconds(fromStart[i]),
                            extra);
                }
            }
            int doorExtra = startToDoor + fromDoor + toEnd - directDrive;
            if (excluded == null
                    && startToStop - startToDoor >= shortestRide
                    && doorExtra <= detour
                    && joinedAt[n] + fromDoor <= latest) {
                meeting.addDoor(start + (isFlexible ? (hasBus ? latest : soonest) - fromDoor : joinedAt[n]), doorExtra);
            }
            Lift lift = meeting.best();
            if (lift != null) {
                getOut(lift, trip, lift.before == null ? fromDoor : toStop[lift.meetAt], toEnd);
            }
            return lift;
        }

        private void getOut(Lift lift, Trip trip, int drive, int toEnd) {
            int way = lift.meetAt < 0 ? startToDoor : fromStart[lift.meetAt];
            lift.stop = trip == null ? -1 : trip.startStop;
            lift.isFlexible = isFlexible;
            lift.spareSeconds = spareSeconds(trip == null ? startToDestination : fromStart[lift.stop]);
            lift.trip = trip;
            lift.driveSeconds = drive;
            lift.arriveAtStop = lift.carAt + drive;
            lift.detourSeconds = Math.max(0, way + drive + toEnd - directDrive);
            lift.arrival = lift.arriveAtStop + spareToDestination;
        }

        /** The latest departures that arrive by a time, if the user has to be at each stop at a time. */
        private List<Lift> latest(long by, long[] latest) {
            List<Lift> found = new ArrayList<>();
            // Follow the car backwards, in seconds before the arrival.
            int[] leftAt = new int[n + 1];
            int[] wayOn = Arrays.copyOf(toGoal, n + 1);
            Arrays.fill(leftAt, Roads.UNREACHABLE);
            for (int i = 0; i < n; i++) {
                if (timetable.isServed(i) && latest[i] > 0) {
                    leftAt[i] = (int) (by - latest[i]) + spareSeconds(fromStart[i]);
                }
            }
            int[] back = new int[n + 1];
            for (int i = 0; i < n; i++) {
                back[i] = -fromStart[i];
            }
            back[n] = -startToDestination;
            leftAt[n] = spareToDestination;
            wayOn[n] = destinationToEnd;
            int[] ride = Roads.rides(timetable, leftAt, wayOn, to, true, fromStart, longestWay, back, shortestRide);
            int fromDoor = Roads.secondsAt(timetable, ride, from);
            boolean[] excluded = new boolean[n];
            for (int round = 0; round < 3; round++) {
                Meeting meeting = new Meeting();
                for (int i = 0; i < n; i++) {
                    if (!excluded[i]
                            && timetable.isServed(i)
                            && ride[i] < Roads.UNREACHABLE
                            && by - ride[i] >= carAt(fromStart[i])) {
                        meeting.add(i, by - ride[i], Math.max(0, fromStart[i] + toGoal[i] - directDrive));
                    }
                }
                if (round == 0 && isDoorOnTheWay && by - fromDoor >= Math.max(earliest, carAt(startToDoor))) {
                    meeting.addDoor(
                            by - fromDoor,
                            Math.max(0, startToDoor + Roads.secondsAt(timetable, toGoal, from) - directDrive));
                }
                Lift lift = meeting.best();
                if (lift == null || !found.isEmpty() && lift.leaveAt < found.get(0).leaveAt - WORTH_SHOWING) {
                    break;
                }
                if (getOutInTime(lift, by)) {
                    found.add(lift);
                }
                excludeAround(excluded, lift);
            }
            return found;
        }

        /** Completes a trip whose meeting place is known. */
        private boolean getOutInTime(Lift lift, long by) {
            Arrays.fill(joinedAt, Roads.UNREACHABLE);
            joinedAt[lift.meetAt < 0 ? n : lift.meetAt] = (int) (lift.carAt - start);
            int[] ride =
                    Roads.rides(timetable, joinedAt, wayThere, from, false, toGoal, longestWay, wayThere, shortestRide);
            int atDestination = soonestAtDestination();
            long allTheWay =
                    atDestination == Roads.UNREACHABLE ? Long.MAX_VALUE : start + atDestination + spareToDestination;
            Trip trip = onward(ride, new boolean[n]);
            if (allTheWay <= by && (trip == null || allTheWay - DOOR_TO_DOOR <= trip.arrival())) {
                trip = null;
            } else if (trip == null || trip.arrival() > by) {
                return false;
            }
            int joined = (int) (lift.carAt - start);
            getOut(
                    lift,
                    trip,
                    (trip == null ? atDestination : ride[trip.startStop]) - joined,
                    trip == null ? destinationToEnd : toGoal[trip.startStop]);
            return true;
        }

        /** Chooses between places to get in, each with the time to be there at the latest. */
        private final class Meeting {
            private final boolean[] isPossible = new boolean[n];
            private final long[] latest = new long[n];
            private final int[] cost = new int[n];
            private final IntList stops = new IntList(1024);
            private long atDoor;
            private int doorCost;

            void add(int stop, long by, int extra) {
                isPossible[stop] = true;
                latest[stop] = by;
                cost[stop] = costOf(extra);
                stops.add(stop);
            }

            void addDoor(long at, int extra) {
                atDoor = at;
                doorCost = costOf(extra);
            }

            Lift best() {
                Trip before = stops.size == 0 ? null : wayTo(stops.trim());
                if (before != null && before.rideCount() > (aboard == null ? 0 : 1)) {
                    meetOnTheWay(before);
                }
                if (before == null && atDoor == 0) {
                    return null;
                }
                Lift lift = new Lift();
                if (before == null
                        || atDoor > 0
                                && atDoor - doorCost
                                        >= before.departure() - Planner.SMALL_CHANGE_COST * before.rideCount()) {
                    lift.carAt = atDoor;
                    lift.meetBy = atDoor;
                    lift.leaveAt = atDoor;
                    lift.driverLeaves = atDoor - startToDoor;
                    return lift;
                }
                lift.before = before;
                lift.meetAt = before.legs.get(before.legs.size() - 1).toStop;
                int drive = fromStart[lift.meetAt];
                lift.carAt = isFlexible ? Math.max(before.arrival(), carAt(drive)) : carAt(drive);
                lift.meetBy = isFlexible ? before.arrival() : latest[lift.meetAt];
                lift.leaveAt = aboard == null ? before.departure() : earliest;
                lift.driverLeaves = lift.carAt - drive;
                return lift;
            }

            /** The way to the stop that lets the user leave last, or the easiest one from a bus. */
            private Trip wayTo(int[] stops) {
                long[] goals = new long[stops.length];
                long[] times = new long[stops.length];
                int[] costs = new int[stops.length];
                for (int i = 0; i < stops.length; i++) {
                    times[i] = latest[stops[i]];
                    costs[i] = cost[stops[i]];
                    goals[i] = times[i] - costs[i];
                }
                if (aboard != null) {
                    Trip way = planner.easiestTo(aboard.stops, aboard.times, stops, times, costs);
                    if (way != null) {
                        aboard.addBusTo(way);
                    }
                    return way;
                }
                Trip way = planner.latestTo(stops, goals, times, from[0], from[1], earliest);
                return way != null ? way : planner.latestTo(stops, times, times, from[0], from[1], earliest);
            }

            /**
             * After the last bus there may be time to walk to where the car passes anyway, such as the
             * other side of the road.
             */
            private void meetOnTheWay(Trip before) {
                Trip.Leg last = before.legs.get(before.legs.size() - 1);
                IntList walks = planner.walksFrom(last.fromStop);
                int best = Integer.MAX_VALUE;
                int chosen = -1;
                for (int i = 0; i < walks.size; i += 2) {
                    int stop = walks.items[i];
                    int walk = walks.items[i + 1];
                    if (isPossible[stop] && last.from + walk <= latest[stop] && walk + cost[stop] < best) {
                        best = walk + cost[stop];
                        chosen = i;
                    }
                }
                if (chosen >= 0) {
                    planner.endAt(before, walks.items[chosen], walks.items[chosen + 1]);
                }
            }

            private int costOf(int extra) {
                return extra + CROSSING_WEIGHT * Math.min(extra, CROSSING_SECONDS);
            }
        }
    }
}
