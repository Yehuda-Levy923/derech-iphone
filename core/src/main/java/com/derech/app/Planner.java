package com.derech.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Finds routes with RAPTOR, without a limit on the number of transfers.
 *
 * <p>The same code searches backwards in time for "arrive by" and for the latest departure. Times
 * are then negated and patterns are walked from last stop to first.
 */
final class Planner {
    static final int INFINITY = Integer.MAX_VALUE / 2;
    static final double DETOUR = 1.3; // streets are longer than a straight line

    /** What a route should optimize for besides time. */
    static final int FAST = 0;

    static final int WALK = 1;
    static final int CHANGES = 2;
    static final int SAFE = 3;
    static final int EASY = 4;
    static final int CHEAP = 5;
    static final int AIMS = 6;

    private static final LowerBounds[] BOUNDS_CACHE = new LowerBounds[10];
    private static int boundsCached;
    private static int[][] sharedLongWalks;
    private static Timetable.FootLinks longWalksLinks;
    private static int longWalksLimit;

    private static final DayTrips NO_TRIPS = new DayTrips(null, null, -1);
    private static final DayTrips[][] DAY_CACHE = new DayTrips[8][];
    private static final int[] DAY_CACHE_KEYS = new int[8];
    private static Timetable dayCacheTimetable;
    private static int nextDaySlot;

    // Searches that weigh cost as well as time keep every label at a stop unless another is both earlier and
    // cheaper. Costs are in seconds: how much later one would arrive to avoid them. The best route has the
    // lowest sum of arrival and cost.

    // A minute less walking is worth six minutes of travel.
    static final int WALK_WEIGHT = 6;
    // One transfer less is worth 45 minutes.
    static final int CHANGE_COST = 2700;
    // A miss costs five times its expected delay, plus half an hour.
    static final int MISS_WEIGHT = 5;
    static final int MISS_COST = 1800;
    static final int STRANDED_SECONDS = 6 * 3600;
    // How much later than the fastest a cheaper route may arrive.
    static final int CHEAP_SECONDS = 5400;
    // How closely the latest departure of a cheaper route is looked for.
    private static final int CHEAP_LEAVE_SECONDS = 180;
    // Transfer cost when walking or ease matters more.
    static final int SMALL_CHANGE_COST = 300;
    // How many feeder buses to try per transfer in a backward search.
    static final int MAX_FEEDERS = 6;
    private static final int REMOVED = -2;
    // How many more buses to take to where a driver waits.
    private static final int MOST_RIDES_TO_MEET = 4;
    // The longest way to offer walking for all of it, in metres.
    static final int MOST_WALKING = 4000;

    private final Timetable timetable;
    private Options options;
    private final LiveTrips live;
    // Epoch day that times are relative to.
    private final int baseDay;
    private final long baseMidnight;
    private final long[] dayMidnights = new long[4];

    volatile boolean cancelled;
    // Between which times to start searches for successive departures.
    private int firstStart = -INFINITY;
    private int lastStart = INFINITY;
    // The search this one runs a part of, if any.
    private Planner parent;

    // Kept for the whole search, since new footpaths can arrive during it.
    private Timetable.FootLinks footLinks;
    private DoorWalks[] doors;
    // Walking time by straight-line metres.
    private final int[] walkSeconds;

    // Pairs of stop and seconds to start from instead of a point.
    private int[] boundSeeds;

    private int[][] longWalks;
    private final IntList nearbyForWalks = new IntList(512);

    private final int[] bestRide;
    private final int[] bestWalk;
    private final int[] walkLabel;
    private final int[] nextWalkLabel;
    private final int[] egressSeconds;
    private final int[] linePosition;
    private final boolean[] isMarked;
    // Lower bound in seconds from each stop to the goal.
    private int[] remaining;
    private boolean backward;
    // Labels record how each stop was reached. A walk label points to the ride before it, or -1 at the start.
    // A ride label points to the walk before it.
    private final IntList walkStop = new IntList(4096);
    private final IntList walkTime = new IntList(4096);
    private final IntList walkRide = new IntList(4096);
    private final IntList walkMetres = new IntList(4096);
    final IntList rideStop = new IntList(4096);
    private final IntList rideTime = new IntList(4096);
    private final IntList rideTrip = new IntList(4096);
    private final IntList rideLine = new IntList(4096);
    private final IntList rideBoard = new IntList(4096);
    private final IntList rideAlight = new IntList(4096);
    private final IntList rideDay = new IntList(4096);
    private final IntList rideDelay = new IntList(4096);
    private final IntList rideWalk = new IntList(4096);
    private final IntList nearby = new IntList(512);

    // Results of findTrip.
    int foundTrip;
    int foundDay;
    int foundDelay;
    int foundTime;
    private int foundPassed;

    private LiveTrip[] liveOnLine;
    private final int[] dayShifts = new int[3];
    private final DayTrips[][] dayTrips = new DayTrips[3][];

    final IntList markedStops = new IntList(8192);
    final IntList newlyMarked = new IntList(8192);
    final IntList lineQueue = new IntList(4096);

    // Pairs of stop and time to start from instead of a point.
    int[] startSeeds;
    // What was paid to reach each of them, or null if that is unknown.
    Fares.Price[] seedPrices;
    // When a free change from rides before the search ends.
    int startFreeUntil = FareSearch.NEVER;
    // Margin before the first ride.
    int firstChangeSeconds;

    UsualDelays usualDelays;
    // Decides how much to trust live times. 0 means the time searched for.
    long currentTime;
    // Cost per second of walking, and per transfer.
    private int walkCost;
    private int changeCost;
    // Weight of the cost of a miss.
    private double riskShare;
    // Seconds the rider could already have been waiting before this search starts.
    private int waitedSeconds;
    // Like {@code remaining}, with walking at full cost.
    private int[] remainingWithCost;
    // Heads of the linked lists of labels at each stop.
    private int[] walkBag;
    private int[] rideBag;
    private final IntList walkLabelCost = new IntList(4096);
    private final IntList walkNext = new IntList(4096);
    private final IntList rideCost = new IntList(4096);
    private final IntList rideNext = new IntList(4096);
    private final IntList rideNextWait = new IntList(4096);
    private final IntList[] labelLists = {
        walkStop,
        walkTime,
        walkRide,
        walkMetres,
        walkLabelCost,
        walkNext,
        rideStop,
        rideTime,
        rideTrip,
        rideLine,
        rideBoard,
        rideAlight,
        rideDay,
        rideDelay,
        rideWalk,
        rideCost,
        rideNext,
        rideNextWait
    };
    private double[] rideMeanDelay = new double[4096];
    private double[] rideSpread = new double[4096];
    private int bestTime;
    private int bestCost;

    // Best arrival found so far by a search for time alone, and its ride label or -1.
    private int earliestArrival;
    private int earliestRide;

    final Walks walks = new Walks();

    // Trips being followed along the current line.
    private Boarded[] boarded = new Boarded[32];
    private int boardedCount;

    // Assessed delay after a miss, by trip, day and stop.
    private HashMap<Long, Integer> knownMissDelays;

    private Planner missPlanner;

    interface LiveTrips {
        LiveTrip[] forLine(int line);
    }

    static final class LiveTrip {
        int trip;
        int day;
        int delay;
        // Index of the last stop the bus has passed, or -1.
        int lastPassed;
    }

    static final class Options {
        int maxWalk = 1000; // straight-line metres
        double speed = 1.25; // metres per second
        int changeSeconds = 120; // margin at each transfer
        boolean trains = true;
        boolean buses = true;
        int aim = FAST;
        // What the passenger pays, one of the profiles in {@link Fares}.
        int fareProfile = Fares.FULL;

        Options withAim(int aim) {
            Options options = new Options();
            options.maxWalk = maxWalk;
            options.speed = speed;
            options.changeSeconds = changeSeconds;
            options.trains = trains;
            options.buses = buses;
            options.fareProfile = fareProfile;
            options.aim = aim;
            return options;
        }
    }

    boolean isCancelled() {
        return cancelled || parent != null && parent.cancelled;
    }

    /** Creates a planner that knows typical delays, for searches where missing a bus matters. */
    static Planner withUsualDelays(Timetable timetable, Options options, LiveTrips live, long when) {
        Planner planner = new Planner(timetable, options, live, when);
        planner.usualDelays = Live.usualDelays;
        planner.currentTime = Live.now();
        return planner;
    }

    /**
     * @param when any moment on the first day to search, in epoch seconds
     */
    Planner(Timetable timetable, Options options, LiveTrips live, long when) {
        this.timetable = timetable;
        this.options = options;
        this.live = live;
        footLinks = timetable.footLinks();
        doors = DoorWalks.known();
        baseDay = IsraelTime.dayOf(when);
        for (int i = 0; i < 4; i++) {
            dayMidnights[i] = IsraelTime.midnight(baseDay - 1 + i);
        }
        baseMidnight = dayMidnights[1];
        for (int i = 0; i < 3; i++) {
            dayShifts[i] = (int) (dayMidnights[i] - baseMidnight);
            dayTrips[i] = dayTripsFor(timetable, baseDay - 1 + i);
        }
        int n = timetable.stopCount();
        bestRide = new int[n];
        bestWalk = new int[n];
        walkLabel = new int[n];
        nextWalkLabel = new int[n];
        isMarked = new boolean[n];
        egressSeconds = new int[n];
        walkSeconds = new int[Math.max(options.maxWalk * 2, Timetable.LINK_METRES) + 2];
        for (int i = 0; i < walkSeconds.length; i++) {
            walkSeconds[i] = (int) (i * DETOUR / options.speed);
        }
        linePosition = new int[timetable.lineCount()];
        Arrays.fill(linePosition, -1);
        Arrays.fill(egressSeconds, -1);
    }

    /** Searches count in straight-line metres, so a real walk becomes the straight line it is usual for. */
    private static int toStraightMetres(int metres) {
        return (int) Math.round(metres / DETOUR);
    }

    /**
     * The stops within walking distance of a point, as pairs of stop and metres. If the real walks are all
     * too long, only the closest stop.
     */
    private void stopsNear(int x, int y, IntList out) {
        timetable.stopsWithin(x, y, options.maxWalk, out);
        DoorWalks door = DoorWalks.around(doors, x, y);
        if (door == null) {
            return;
        }
        int kept = 0;
        int closest = -1;
        int closestMetres = walkSeconds.length;
        for (int i = 0; i < out.size; i += 2) {
            int stop = out.items[i];
            int real = door.metresTo(timetable.stopCode[stop]);
            int metres = real == DoorWalks.UNKNOWN ? out.items[i + 1] : toStraightMetres(real);
            if (metres < closestMetres) {
                closestMetres = metres;
                closest = stop;
            }
            if (metres <= options.maxWalk) {
                out.items[kept++] = stop;
                out.items[kept++] = metres;
            }
        }
        if (kept == 0 && closest >= 0) {
            out.items[kept++] = closest;
            out.items[kept++] = closestMetres;
        }
        out.size = kept;
    }

    private int metresBetween(int x1, int y1, int x2, int y2) {
        int real = DoorWalks.metresBetween(doors, x1, y1, x2, y2);
        return real == DoorWalks.UNKNOWN ? (int) Math.hypot(x2 - x1, y2 - y1) : toStraightMetres(real);
    }

    int walkSecondsFor(int metres) {
        return (int) (metres * DETOUR / options.speed);
    }

    /**
     * A lower bound on the travel time between each stop and a point, assuming the fastest ride and
     * no waiting. Lets a search drop stops that can't improve the result.
     */
    private static final class LowerBounds {
        Timetable timetable;
        Timetable.FootLinks footLinks;
        DoorWalks[] doors;
        int x;
        int y;
        int maxWalk;
        double speed;
        boolean backward;
        int[] seconds;
        int exactUpTo;
        int walkFactor;
    }

    private static boolean coversOrigin(LowerBounds bounds, boolean[] origin) {
        for (int stop = 0; stop < origin.length; stop++) {
            if (origin[stop] && bounds.seconds[stop] * 5 < bounds.exactUpTo * 3) {
                return true;
            }
        }
        return false;
    }

    private int[] lowerBounds(int x, int y, boolean backward, int startX, int startY) {
        return lowerBounds(x, y, backward, startX, startY, 1);
    }

    /**
     * @param walkFactor how many seconds each second of walking counts for
     */
    private int[] lowerBounds(int x, int y, boolean backward, int startX, int startY, int walkFactor) {
        // Bounds far beyond the start needn't be exact.
        boolean[] isOrigin = null;
        int horizon = StopQueue.LIMIT;
        if (startX != INFINITY) {
            isOrigin = new boolean[timetable.stopCount()];
            stopsNear(startX, startY, nearby);
            if (nearby.size == 0) {
                isOrigin = null;
            }
            for (int k = 0; k < nearby.size; k += 2) {
                isOrigin[nearby.items[k]] = true;
            }
        }
        if (boundSeeds == null) {
            synchronized (BOUNDS_CACHE) {
                for (LowerBounds cached : BOUNDS_CACHE) {
                    if (cached != null
                            && cached.timetable == timetable
                            && cached.footLinks == footLinks
                            && cached.doors == doors
                            && cached.x == x
                            && cached.y == y
                            && cached.backward == backward
                            && cached.walkFactor == walkFactor
                            && cached.maxWalk == options.maxWalk
                            && cached.speed == options.speed
                            && (cached.exactUpTo == StopQueue.LIMIT
                                    || isOrigin != null && coversOrigin(cached, isOrigin))) {
                        return cached.seconds;
                    }
                }
            }
        }
        StopQueue queue = new StopQueue(timetable.stopCount());
        if (boundSeeds == null) {
            stopsNear(x, y, nearby);
            for (int k = 0; k < nearby.size; k += 2) {
                queue.offer(nearby.items[k], walkSeconds[nearby.items[k + 1]] * walkFactor);
            }
        } else {
            for (int k = 0; k < boundSeeds.length; k += 2) {
                queue.offer(boundSeeds[k], boundSeeds[k + 1]);
            }
        }
        // To get times to the goal, follow rides in reverse.
        int[] rideStart = backward ? timetable.forwardStart : timetable.backwardStart;
        int[] rideStop = backward ? timetable.forwardStop : timetable.backwardStop;
        int[] rideSeconds = backward ? timetable.forwardSeconds : timetable.backwardSeconds;
        for (int now = 0; now < horizon && queue.waiting > 0; now++) {
            for (int stop = queue.poll(now); stop >= 0; stop = queue.poll(now)) {
                if (isOrigin != null && isOrigin[stop]) {
                    horizon = Math.min(StopQueue.LIMIT, now * 2 + 1800);
                    isOrigin = null;
                }
                for (int k = rideStart[stop]; k < rideStart[stop + 1]; k++) {
                    queue.offer(rideStop[k], now + rideSeconds[k]);
                }
                walks.startAt(stop);
                while (walks.next()) {
                    queue.offer(walks.stop, now + walkSeconds[walks.metres] * walkFactor);
                }
            }
        }
        // Unreached stops are at least this far away.
        int[] seconds = queue.seconds;
        for (int stop = 0; stop < seconds.length; stop++) {
            if (!queue.visited[stop]) {
                seconds[stop] = horizon;
            }
        }
        if (boundSeeds != null) {
            return seconds;
        }
        LowerBounds result = new LowerBounds();
        result.timetable = timetable;
        result.footLinks = footLinks;
        result.doors = doors;
        result.x = x;
        result.y = y;
        result.backward = backward;
        result.walkFactor = walkFactor;
        result.maxWalk = options.maxWalk;
        result.speed = options.speed;
        result.seconds = seconds;
        result.exactUpTo = horizon;
        synchronized (BOUNDS_CACHE) {
            BOUNDS_CACHE[boundsCached++ % BOUNDS_CACHE.length] = result;
        }
        return seconds;
    }

    /**
     * Walks longer than the stored links, nearest first, as metres << 16 | stop. Returns null if
     * the stored links are enough.
     */
    private int[] longWalksFrom(int stop) {
        if (options.maxWalk <= Timetable.LINK_METRES) {
            return null;
        }
        int[][] known = this.longWalks;
        if (known == null) {
            synchronized (Planner.class) {
                if (longWalksLinks != footLinks || longWalksLimit != options.maxWalk) {
                    sharedLongWalks = new int[timetable.stopCount()][];
                    longWalksLinks = footLinks;
                    longWalksLimit = options.maxWalk;
                }
                known = this.longWalks = sharedLongWalks;
            }
        }
        int[] walks = known[stop];
        if (walks == null) {
            timetable.stopsWithin(timetable.stopX[stop], timetable.stopY[stop], options.maxWalk, nearbyForWalks);
            walks = new int[nearbyForWalks.size / 2];
            int n = 0;
            for (int i = 0; i < walks.length; i++) {
                Integer path = footLinks.pathMetres.isEmpty()
                        ? null
                        : footLinks.pathMetres.get((long) stop << 32 | nearbyForWalks.items[i * 2]);
                int metres = path == null ? nearbyForWalks.items[i * 2 + 1] : path;
                if (metres <= options.maxWalk) {
                    walks[n++] = metres << 16 | nearbyForWalks.items[i * 2];
                }
            }
            if (n < walks.length) {
                walks = Arrays.copyOf(walks, n);
            }
            Arrays.sort(walks);
            known[stop] = walks;
        }
        return walks;
    }

    static final class Arrival {
        final int rides;
        final int time;
        final int rideLabel;

        Arrival(int rides, int time, int rideLabel) {
            this.rides = rides;
            this.time = time;
            this.rideLabel = rideLabel;
        }
    }

    /** Goes through the stops within walking distance of another stop, nearest first. */
    final class Walks {
        int stop;
        int metres;
        private int[] longWalks;
        private int next;
        private int end;

        void startAt(int origin) {
            longWalks = longWalksFrom(origin);
            next = longWalks == null ? timetable.footStart[origin] : 0;
            end = longWalks == null ? timetable.footStart[origin + 1] : longWalks.length;
        }

        boolean next() {
            if (next == end) {
                return false;
            }
            if (longWalks == null) {
                stop = footLinks.stops[next];
                metres = footLinks.metres[next];
            } else {
                stop = longWalks[next] & 0xffff;
                metres = longWalks[next] >>> 16;
            }
            next++;
            return metres <= options.maxWalk;
        }
    }

    /**
     * Stops waiting to be visited, by the second they are reached. Travel times are small integers,
     * so a list for each second is faster than a heap.
     */
    private static final class StopQueue {
        static final int LIMIT = 1 << 15;

        final int[] seconds;
        final boolean[] visited;
        int waiting;
        private final int[] head = new int[LIMIT];
        private final int[] next;
        private final int[] previous;

        StopQueue(int stops) {
            seconds = new int[stops];
            visited = new boolean[stops];
            next = new int[stops];
            previous = new int[stops];
            Arrays.fill(seconds, INFINITY);
            Arrays.fill(head, -1);
        }

        /** Adds a stop, or moves it forward if it is now reached sooner. */
        void offer(int stop, int reached) {
            if (visited[stop] || reached >= seconds[stop] || reached >= LIMIT) {
                return;
            }
            if (seconds[stop] < INFINITY) {
                unlink(stop);
            } else {
                waiting++;
            }
            seconds[stop] = reached;
            next[stop] = head[reached];
            previous[stop] = -1;
            if (head[reached] >= 0) {
                previous[head[reached]] = stop;
            }
            head[reached] = stop;
        }

        /** Takes a stop reached at the given second, or returns -1. */
        int poll(int second) {
            int stop = head[second];
            if (stop >= 0) {
                unlink(stop);
                visited[stop] = true;
                waiting--;
            }
            return stop;
        }

        private void unlink(int stop) {
            if (previous[stop] < 0) {
                head[seconds[stop]] = next[stop];
            } else {
                next[previous[stop]] = next[stop];
            }
            if (next[stop] >= 0) {
                previous[next[stop]] = previous[stop];
            }
        }
    }

    /** When the passenger leaves the vehicle, or boards it in a backward search. */
    private int alightTime(int trip, int position) {
        return backward ? -timetable.departure(trip, position) : timetable.arrival(trip, position);
    }

    /** When the passenger boards the vehicle, or leaves it in a backward search. */
    private int boardTime(int trip, int position) {
        return backward ? -timetable.arrival(trip, position) : timetable.departure(trip, position);
    }

    /** Offset of a service day in seconds, including clock changes. */
    private int dayShift(int dayOffset) {
        return (int) (dayMidnights[dayOffset + 1] - baseMidnight);
    }

    private boolean isLive(int trip, int day) {
        if (liveOnLine != null) {
            for (LiveTrip liveTrip : liveOnLine) {
                if (liveTrip.trip == trip && liveTrip.day == day) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The trips of one line on one day, in order. */
    private static final class DayTrips {
        final int[] trips;
        final int[] starts;
        // Profile shared by all of these trips, or -1.
        final int sharedProfile;

        DayTrips(int[] trip, int[] start, int prof) {
            this.trips = trip;
            this.starts = start;
            this.sharedProfile = prof;
        }
    }

    /** Built on first use and cached between searches. */
    private static DayTrips[] dayTripsFor(Timetable timetable, int day) {
        synchronized (DAY_CACHE) {
            if (dayCacheTimetable != timetable) {
                Arrays.fill(DAY_CACHE, null);
                dayCacheTimetable = timetable;
            }
            for (int i = 0; i < DAY_CACHE.length; i++) {
                if (DAY_CACHE[i] != null && DAY_CACHE_KEYS[i] == day) {
                    return DAY_CACHE[i];
                }
            }
            int slot = nextDaySlot++ % DAY_CACHE.length;
            DAY_CACHE_KEYS[slot] = day;
            return DAY_CACHE[slot] = new DayTrips[timetable.lineCount()];
        }
    }

    private DayTrips buildDayTrips(int line, int dayOffset) {
        int bit = baseDay + dayOffset - timetable.baseDay;
        int first = timetable.lineStart[line];
        int end = timetable.lineStart[line + 1];
        int n = 0;
        DayTrips runs = NO_TRIPS;
        if (bit >= 0 && bit <= 62 && (timetable.lineDays[line] >>> bit & 1) != 0) {
            for (int candidate = first; candidate < end; candidate++) {
                if ((timetable.tripDays[candidate] >>> bit & 1) != 0) {
                    n++;
                }
            }
            int[] trip = new int[n];
            int[] start = new int[n];
            int sharedProfile = -1;
            n = 0;
            for (int candidate = first; candidate < end; candidate++) {
                if ((timetable.tripDays[candidate] >>> bit & 1) != 0) {
                    trip[n] = candidate;
                    start[n] = timetable.tripStart[candidate];
                    if (n == 0) {
                        sharedProfile = timetable.tripProfile[candidate];
                    } else if (timetable.tripProfile[candidate] != sharedProfile) {
                        sharedProfile = -1;
                    }
                    n++;
                }
            }
            runs = new DayTrips(trip, start, sharedProfile);
        }
        dayTrips[dayOffset + 1][line] = runs;
        return runs;
    }

    /** Finds the first trip that can be boarded at a stop from the given time on. */
    boolean findTrip(int line, int position, int earliest) {
        foundTime = INFINITY;
        for (int dayOffset = -1; dayOffset <= 1; dayOffset++) {
            DayTrips runs = dayTrips[dayOffset + 1][line];
            if (runs == null) {
                runs = buildDayTrips(line, dayOffset);
            }
            if (runs == NO_TRIPS) {
                continue;
            }
            int shift = dayShifts[dayOffset + 1];
            int n = runs.trips.length;
            int index;
            if (!backward) {
                // In the service day's own time.
                int earliestThatDay = earliest - shift;
                if (runs.sharedProfile >= 0) {
                    int offset = timetable.profileDeparture[timetable.profileStart[runs.sharedProfile] + position];
                    int wanted = earliestThatDay - offset;
                    if (runs.starts[n - 1] < wanted) {
                        continue;
                    }
                    if (foundTime < INFINITY && runs.starts[0] + offset + shift >= foundTime) {
                        continue;
                    }
                    int lo = 0;
                    int hi = n - 1;
                    while (lo < hi) {
                        int middle = (lo + hi) >>> 1;
                        if (runs.starts[middle] >= wanted) {
                            hi = middle;
                        } else {
                            lo = middle + 1;
                        }
                    }
                    index = lo;
                } else {
                    if (timetable.departure(runs.trips[n - 1], position) < earliestThatDay) {
                        continue;
                    }
                    int lo = 0;
                    int hi = n - 1;
                    while (lo < hi) {
                        int middle = (lo + hi) >>> 1;
                        if (timetable.departure(runs.trips[middle], position) >= earliestThatDay) {
                            hi = middle;
                        } else {
                            lo = middle + 1;
                        }
                    }
                    index = lo;
                }
                for (; index < n; index++) {
                    int time = timetable.departure(runs.trips[index], position) + shift;
                    if (time >= foundTime) {
                        break;
                    }
                    if (!isLive(runs.trips[index], baseDay + dayOffset)) {
                        foundTime = time;
                        foundTrip = runs.trips[index];
                        foundDay = baseDay + dayOffset;
                        foundDelay = 0;
                        foundPassed = -1;
                        break;
                    }
                }
            } else {
                int latestThatDay = -earliest - shift;
                if (runs.sharedProfile >= 0) {
                    int offset = timetable.profileArrival[timetable.profileStart[runs.sharedProfile] + position];
                    int wanted = latestThatDay - offset;
                    if (runs.starts[0] > wanted) {
                        continue;
                    }
                    if (foundTime < INFINITY && -(runs.starts[n - 1] + offset + shift) >= foundTime) {
                        continue;
                    }
                    int lo = 0;
                    int hi = n - 1;
                    while (lo < hi) {
                        int middle = (lo + hi + 1) >>> 1;
                        if (runs.starts[middle] <= wanted) {
                            lo = middle;
                        } else {
                            hi = middle - 1;
                        }
                    }
                    index = lo;
                } else {
                    if (timetable.arrival(runs.trips[0], position) > latestThatDay) {
                        continue;
                    }
                    int lo = 0;
                    int hi = n - 1;
                    while (lo < hi) {
                        int middle = (lo + hi + 1) >>> 1;
                        if (timetable.arrival(runs.trips[middle], position) <= latestThatDay) {
                            lo = middle;
                        } else {
                            hi = middle - 1;
                        }
                    }
                    index = lo;
                }
                for (; index >= 0; index--) {
                    int time = -(timetable.arrival(runs.trips[index], position) + shift);
                    if (time >= foundTime) {
                        break;
                    }
                    if (!isLive(runs.trips[index], baseDay + dayOffset)) {
                        foundTime = time;
                        foundTrip = runs.trips[index];
                        foundDay = baseDay + dayOffset;
                        foundDelay = 0;
                        foundPassed = -1;
                        break;
                    }
                }
            }
        }
        if (liveOnLine != null) {
            for (LiveTrip liveTrip : liveOnLine) {
                int dayOffset = liveTrip.day - baseDay;
                if (dayOffset < -1 || dayOffset > 1 || position <= liveTrip.lastPassed) {
                    continue;
                }
                int time = backward
                        ? -(timetable.arrival(liveTrip.trip, position) + dayShift(dayOffset) + liveTrip.delay)
                        : timetable.departure(liveTrip.trip, position) + dayShift(dayOffset) + liveTrip.delay;
                if (time >= earliest && time < foundTime) {
                    foundTime = time;
                    foundTrip = liveTrip.trip;
                    foundDay = liveTrip.day;
                    foundDelay = liveTrip.delay;
                    foundPassed = liveTrip.lastPassed;
                }
            }
        }
        return foundTime < INFINITY;
    }

    private void addStartWalk(int stop, int time, int metres) {
        if (time + remaining[stop] < earliestArrival && time < bestWalk[stop]) {
            addWalkLabel(stop, time, -1, metres);
        }
    }

    private void addWalkLabel(int stop, int time, int ride, int metres) {
        bestWalk[stop] = time;
        nextWalkLabel[stop] = recordWalk(stop, time, ride, metres);
        mark(stop);
    }

    int recordWalk(int stop, int time, int ride, int metres) {
        walkStop.add(stop);
        walkTime.add(time);
        walkRide.add(ride);
        walkMetres.add(metres);
        return walkStop.size - 1;
    }

    void mark(int stop) {
        if (!isMarked[stop]) {
            isMarked[stop] = true;
            newlyMarked.add(stop);
        }
    }

    /**
     * Runs one search. Returns the best arrival for each number of rides that improves on fewer
     * rides.
     *
     * @param limit only arrivals before this count
     */
    private List<Arrival> search(int x, int y, int startTime, int limit, int rounds) {
        List<Arrival> hits = new ArrayList<>();
        resetLabels();
        Arrays.fill(bestRide, INFINITY);
        Arrays.fill(bestWalk, INFINITY);
        Arrays.fill(walkLabel, -1);
        Arrays.fill(nextWalkLabel, -1);
        earliestArrival = limit;
        earliestRide = -1;
        if (startSeeds != null) {
            for (int i = 0; i < startSeeds.length; i += 2) {
                if (startSeeds[i + 1] >= startTime) {
                    arriveBySeed(startSeeds[i], startSeeds[i + 1]);
                }
            }
            if (earliestRide >= 0) {
                hits.add(new Arrival(0, earliestArrival, earliestRide));
            }
            walkFromRides(0);
        } else {
            stopsNear(x, y, nearby);
            for (int i = 0; i < nearby.size; i += 2) {
                int metres = nearby.items[i + 1];
                addStartWalk(nearby.items[i], startTime + walkSeconds[metres], metres);
            }
        }
        for (int round = 1; round <= rounds && newlyMarked.size > 0 && !isCancelled(); round++) {
            useNewWalks();
            lineQueue.size = 0;
            for (int i = 0; i < markedStops.size; i++) {
                int stop = markedStops.items[i];
                // Labels from the last round become usable now.
                walkLabel[stop] = nextWalkLabel[stop];
                if (walkTime.items[walkLabel[stop]] + remaining[stop] < earliestArrival) {
                    queueLinesAt(stop);
                }
            }
            int firstRide = rideStop.size;
            earliestRide = -1;
            for (int i = 0; i < lineQueue.size; i++) {
                followLine(lineQueue.items[i], round == 1 ? firstChangeSeconds : options.changeSeconds);
            }
            if (earliestRide >= 0) {
                hits.add(new Arrival(round, earliestArrival, earliestRide));
            }
            if (round < rounds) {
                walkFromRides(firstRide);
            }
        }
        return hits;
    }

    void resetLabels() {
        for (IntList list : labelLists) {
            list.size = 0;
        }
        markedStops.size = 0;
        newlyMarked.size = 0;
        Arrays.fill(isMarked, false);
    }

    void useNewWalks() {
        markedStops.size = 0;
        for (int i = 0; i < newlyMarked.size; i++) {
            isMarked[newlyMarked.items[i]] = false;
            markedStops.add(newlyMarked.items[i]);
        }
        newlyMarked.size = 0;
    }

    /** Queues every line at a stop, to be followed from the first of its stops that was reached. */
    void queueLinesAt(int stop) {
        for (int entry = timetable.stopLinesStart[stop]; entry < timetable.stopLinesStart[stop + 1]; entry++) {
            int line = timetable.stopLine[entry];
            int position = timetable.stopLinePosition[entry];
            if (linePosition[line] < 0) {
                linePosition[line] = position;
                lineQueue.add(line);
            } else if (backward ? position > linePosition[line] : position < linePosition[line]) {
                linePosition[line] = position;
            }
        }
    }

    private void arriveBySeed(int stop, int time) {
        if (time < bestRide[stop] && time + remaining[stop] < earliestArrival) {
            addRideLabel(stop, time, -1, -1, 0, 0, 0, 0, -1);
        }
    }

    private void addRideLabel(
            int stop, int time, int trip, int line, int board, int alight, int day, int delay, int walk) {
        bestRide[stop] = time;
        if (egressSeconds[stop] >= 0 && time + egressSeconds[stop] < earliestArrival) {
            earliestArrival = time + egressSeconds[stop];
            earliestRide = rideStop.size;
        }
        recordRide(stop, time, trip, line, board, alight, day, delay, walk);
    }

    int recordRide(int stop, int time, int trip, int line, int board, int alight, int day, int delay, int walk) {
        rideStop.add(stop);
        rideTime.add(time);
        rideTrip.add(trip);
        rideLine.add(line);
        rideBoard.add(board);
        rideAlight.add(alight);
        rideDay.add(day);
        rideDelay.add(delay);
        rideWalk.add(walk);
        return rideStop.size - 1;
    }

    /** Rides one line from its first reached stop, changing to an earlier trip where one can be caught. */
    private void followLine(int line, int changeSeconds) {
        int pattern = timetable.linePattern[line];
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        int position = linePosition[line];
        linePosition[line] = -1;
        if (!isAllowed(timetable.routeType[timetable.patternRoute[pattern]])) {
            return;
        }
        liveOnLine = live == null ? null : live.forLine(line);
        int trip = -1;
        int day = 0;
        int delay = 0;
        int shift = 0;
        int board = 0;
        int boardWalk = 0;
        int passed = -1;
        for (; backward ? position >= 0 : position < length; position += backward ? -1 : 1) {
            int stop = timetable.patternStop[patternOffset + position];
            if (backward && position <= passed) {
                // The bus has already left this stop.
                trip = -1;
            }
            if (trip >= 0 && canAlight(patternOffset + position)) {
                int time = alightTime(trip, position) + shift;
                if (time < bestRide[stop] && time + remaining[stop] < earliestArrival) {
                    addRideLabel(stop, time, trip, line, board, position, day, delay, boardWalk);
                }
            }
            int walk = walkLabel[stop];
            if (walk < 0 || !canBoard(patternOffset + position)) {
                continue;
            }
            int ready = walkTime.items[walk] + changeSeconds;
            int boardingTime = trip < 0 ? INFINITY : boardTime(trip, position) + shift;
            if (ready + remaining[stop] < earliestArrival
                    && ready < boardingTime
                    && findTrip(line, position, ready)
                    && foundTime < boardingTime) {
                trip = foundTrip;
                day = foundDay;
                delay = foundDelay;
                passed = foundPassed;
                shift = foundShift();
                board = position;
                boardWalk = walk;
            }
        }
    }

    boolean canBoard(int patternIndex) {
        int flag = backward ? Timetable.DROPOFF : Timetable.PICKUP;
        return (timetable.patternFlags[patternIndex] & flag) != 0;
    }

    boolean canAlight(int patternIndex) {
        int flag = backward ? Timetable.PICKUP : Timetable.DROPOFF;
        return (timetable.patternFlags[patternIndex] & flag) != 0;
    }

    int foundShift() {
        int shift = dayShift(foundDay - baseDay) + foundDelay;
        return backward ? -shift : shift;
    }

    /** Extends walks from new rides, for use in the next round. */
    private void walkFromRides(int firstRide) {
        for (int ride = firstRide; ride < rideStop.size; ride++) {
            int stop = rideStop.items[ride];
            int time = rideTime.items[ride];
            if (time != bestRide[stop] || time + remaining[stop] >= earliestArrival) {
                continue;
            }
            walks.startAt(stop);
            while (walks.next() && time + walkSeconds[walks.metres] < earliestArrival) {
                int reached = time + walkSeconds[walks.metres];
                if (reached < bestWalk[walks.stop] && reached + remaining[walks.stop] < earliestArrival) {
                    addWalkLabel(walks.stop, reached, ride, walks.metres);
                }
            }
        }
    }

    int changeSeconds() {
        return options.changeSeconds;
    }

    int walkSecondsBetween(int metres) {
        return walkSeconds[metres];
    }

    /** A lower bound on the time from a stop to the goal. */
    int secondsToGoal(int stop) {
        return remaining[stop];
    }

    /** The walk from a stop to the goal, or -1 if it is too far. */
    int secondsToWalkOut(int stop) {
        return egressSeconds[stop];
    }

    /** Pairs of stop and metres. */
    IntList stopsAround(int x, int y) {
        stopsNear(x, y, nearby);
        return nearby;
    }

    int takeLinePosition(int line) {
        int position = linePosition[line];
        linePosition[line] = -1;
        return position;
    }

    void useLiveTrips(int line) {
        liveOnLine = live == null ? null : live.forLine(line);
    }

    /** Counts a free change from rides taken before this search. */
    void setFreeUntil(long time) {
        startFreeUntil = toPlannerTime(time);
    }

    int toPlannerTime(long time) {
        return time == 0 ? FareSearch.NEVER : (int) (time - baseMidnight);
    }

    private void setWeights(int aim) {
        walkCost = aim == WALK ? WALK_WEIGHT : aim == EASY ? 2 : 0;
        changeCost = aim == CHANGES
                ? CHANGE_COST
                : aim == EASY ? 2 * SMALL_CHANGE_COST : aim == WALK ? SMALL_CHANGE_COST : 0;
        riskShare = aim == SAFE ? 1 : aim == EASY ? 0.5 : 0;
    }

    /**
     * Adds a label to a stop's list unless one there is at least as good, and removes the ones it
     * beats.
     */
    private static boolean addToBag(
            int[] bag, IntList next, IntList time, IntList cost, int stop, int newTime, int newCost) {
        for (int label = bag[stop]; label >= 0; label = next.items[label]) {
            if (time.items[label] <= newTime && cost.items[label] <= newCost) {
                return false;
            }
        }
        int previous = -1;
        for (int label = bag[stop]; label >= 0; ) {
            int following = next.items[label];
            if (time.items[label] >= newTime && cost.items[label] >= newCost) {
                if (previous < 0) {
                    bag[stop] = following;
                } else {
                    next.items[previous] = following;
                }
                next.items[label] = REMOVED;
            } else {
                previous = label;
            }
            label = following;
        }
        return true;
    }

    private void addWalk(int stop, int time, int cost, int ride, int metres) {
        if (!addToBag(walkBag, walkNext, walkTime, walkLabelCost, stop, time, cost)) {
            return;
        }
        int id = recordWalk(stop, time, ride, metres);
        walkLabelCost.add(cost);
        walkNext.add(walkBag[stop]);
        walkBag[stop] = id;
        mark(stop);
    }

    private int addRide(
            int stop, int time, int cost, int trip, int line, int board, int alight, int day, int delay, int walk) {
        int id = recordRide(stop, time, trip, line, board, alight, day, delay, walk);
        rideCost.add(cost);
        rideNext.add(rideBag[stop]);
        rideNextWait.add(-1);
        rideBag[stop] = id;
        if (id >= rideMeanDelay.length) {
            rideMeanDelay = Arrays.copyOf(rideMeanDelay, id * 2);
            rideSpread = Arrays.copyOf(rideSpread, id * 2);
        }
        rideSpread[id] = -1;
        return id;
    }

    private int secondsToNextBus(int line, int position, int leaves) {
        boolean savedBackward = backward;
        LiveTrip[] savedLive = liveOnLine;
        int savedTrip = foundTrip;
        int savedDay = foundDay;
        int savedDelay = foundDelay;
        int savedTime = foundTime;
        int savedPassed = foundPassed;
        backward = false;
        liveOnLine = live == null ? null : live.forLine(line);
        int wait = findTrip(line, position, leaves + 60)
                ? Math.min(STRANDED_SECONDS, foundTime - leaves)
                : STRANDED_SECONDS;
        backward = savedBackward;
        liveOnLine = savedLive;
        foundTrip = savedTrip;
        foundDay = savedDay;
        foundDelay = savedDelay;
        foundTime = savedTime;
        foundPassed = savedPassed;
        return wait;
    }

    static int missCost(double chance, double delay) {
        return (int) (chance * (MISS_WEIGHT * delay + MISS_COST));
    }

    /** Expected cost of missing the transfer from a ride to the trip just found. */
    private int changeRiskCost(int ride, int line, int position, int gap) {
        if (gap > 5400) {
            return 0;
        }
        long now = currentTime == 0 ? baseMidnight + 43200 : currentTime;
        if (rideSpread[ride] < 0) {
            double[] arriving = rideTrip.items[ride] < 0
                    ? new double[] {
                        // Already on board, or arriving by car.
                        0, 40 + 0.12 * Math.max(0, Math.min(3600, baseMidnight + rideTime.items[ride] - now))
                    }
                    : MissChance.delaySpread(
                            timetable,
                            usualDelays,
                            rideLine.items[ride],
                            rideTrip.items[ride],
                            rideDay.items[ride],
                            rideAlight.items[ride],
                            isLiveOn(rideLine.items[ride], rideTrip.items[ride], rideDay.items[ride]),
                            baseMidnight + (backward ? -rideTime.items[ride] : rideTime.items[ride]),
                            now);
            rideMeanDelay[ride] = arriving[0];
            rideSpread[ride] = arriving[1];
        }
        double[] leaving = MissChance.delaySpread(
                timetable,
                usualDelays,
                line,
                foundTrip,
                foundDay,
                position,
                isLive(foundTrip, foundDay),
                baseMidnight + (backward ? -foundTime : foundTime),
                now);
        double arrivalDelay = backward ? leaving[0] : rideMeanDelay[ride];
        double departureDelay = backward ? rideMeanDelay[ride] : leaving[0];
        if ((backward ? rideAlight.items[ride] : position) == 0 && departureDelay < 0) {
            departureDelay = 0;
        }
        double chance = MissChance.normalTail((gap + departureDelay - arrivalDelay)
                / Math.sqrt(leaving[1] * leaving[1] + rideSpread[ride] * rideSpread[ride]));
        if (chance < 0.002) {
            return 0;
        }
        int wait;
        Integer knownDelay =
                knownMissDelays == null ? null : knownMissDelays.get(boardingKey(foundTrip, foundDay, position));
        if (knownDelay != null) {
            wait = knownDelay;
        } else if (backward) {
            if (rideNextWait.items[ride] < 0) {
                rideNextWait.items[ride] =
                        secondsToNextBus(rideLine.items[ride], rideAlight.items[ride], -rideTime.items[ride]);
            }
            wait = rideNextWait.items[ride];
        } else {
            wait = secondsToNextBus(line, position, foundTime);
        }
        return (int) (riskShare * missCost(chance, wait));
    }

    /** Expected cost of missing the first bus when leaving at the requested time. */
    private int firstBusRiskCost(int line, int position, int slack) {
        if (slack > 1800) {
            return 0;
        }
        double[] leaving = MissChance.delaySpread(
                timetable,
                usualDelays,
                line,
                foundTrip,
                foundDay,
                position,
                isLive(foundTrip, foundDay),
                baseMidnight + foundTime,
                currentTime == 0 ? baseMidnight + 43200 : currentTime);
        double chance = MissChance.normalTail((slack + (position == 0 ? Math.max(0, leaving[0]) : leaving[0]))
                / (position == 0 ? Math.min(leaving[1], 60) : leaving[1]));
        return chance < 0.002
                ? 0
                : (int) (riskShare
                        * missCost(
                                chance,
                                knownMissDelays != null
                                                && knownMissDelays.containsKey(
                                                        boardingKey(foundTrip, foundDay, position))
                                        ? knownMissDelays.get(boardingKey(foundTrip, foundDay, position))
                                        : secondsToNextBus(line, position, foundTime)));
    }

    private boolean isLiveOn(int line, int trip, int day) {
        LiveTrip[] liveOnLine = live == null ? null : live.forLine(line);
        if (liveOnLine != null) {
            for (LiveTrip liveTrip : liveOnLine) {
                if (liveTrip.trip == trip && liveTrip.day == day) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A trip being followed along a line by a search that weighs cost. */
    private static final class Boarded {
        int trip;
        int day;
        int delay;
        int shift;
        int position;
        int walk;
        int cost;
        int passed;
    }

    private void dropBoarded(int slot) {
        // Kept past the end, for the next trip to reuse.
        Boarded dropped = boarded[slot];
        boardedCount--;
        boarded[slot] = boarded[boardedCount];
        boarded[boardedCount] = dropped;
    }

    /** Boards the trip that was just found, unless one already boarded is as early and as cheap. */
    private void boardFound(int position, int walk, int cost) {
        for (int slot = 0; slot < boardedCount; slot++) {
            Boarded other = boarded[slot];
            if (other.cost <= cost && boardTime(other.trip, position) + other.shift <= foundTime) {
                return;
            }
        }
        for (int slot = boardedCount - 1; slot >= 0; slot--) {
            Boarded other = boarded[slot];
            if (other.cost >= cost && boardTime(other.trip, position) + other.shift >= foundTime) {
                dropBoarded(slot);
            }
        }
        if (boardedCount == boarded.length) {
            boarded = Arrays.copyOf(boarded, boardedCount * 2);
        }
        if (boarded[boardedCount] == null) {
            boarded[boardedCount] = new Boarded();
        }
        Boarded added = boarded[boardedCount++];
        added.trip = foundTrip;
        added.day = foundDay;
        added.delay = foundDelay;
        added.shift = foundShift();
        added.position = position;
        added.walk = walk;
        added.cost = cost;
        added.passed = foundPassed;
    }

    /** What a search that weighs cost has found so far, and what could still beat it. */
    private final class Goal {
        final int maxCost;
        // Whether to minimize arrival plus cost, or only the arrival within the maximum cost.
        final boolean weighBoth;
        int limit;
        int bestSum;
        int arrival;
        int cost;
        int ride = -1;

        Goal(int limit, int maxTotal, int maxCost) {
            this.maxCost = maxCost;
            this.weighBoth = maxCost == INFINITY;
            this.limit = limit;
            this.bestSum = maxTotal;
            this.arrival = limit;
        }

        boolean isReachable(int stop, int time, int cost) {
            return time + remaining[stop] < limit && (!weighBoth || time + cost + remainingWithCost[stop] < bestSum);
        }

        /** Takes the walk from a ride to the destination if that beats what was found before. */
        void offer(int ride, int stop, int time, int cost) {
            if (egressSeconds[stop] < 0) {
                return;
            }
            int there = time + egressSeconds[stop];
            int total = cost + egressSeconds[stop] * walkCost;
            if (there >= limit || total > maxCost) {
                return;
            }
            if (weighBoth) {
                if (there + total > bestSum || there + total == bestSum && there >= arrival) {
                    return;
                }
            } else {
                limit = there;
            }
            bestSum = there + total;
            arrival = there;
            this.cost = total;
            this.ride = ride;
        }
    }

    /**
     * With no {@code maxCost}, minimizes arrival plus cost, below {@code maxTotal}. Otherwise finds
     * the earliest arrival within {@code maxCost}. Returns null if there is none.
     */
    private Arrival searchWithCost(int x, int y, int startTime, int limit, int maxTotal, int maxCost) {
        if (walkBag == null) {
            walkBag = new int[timetable.stopCount()];
            rideBag = new int[timetable.stopCount()];
        }
        Arrays.fill(walkBag, -1);
        Arrays.fill(rideBag, -1);
        resetLabels();
        Goal goal = new Goal(limit, maxTotal, maxCost);
        if (startSeeds != null) {
            for (int i = 0; i < startSeeds.length; i += 2) {
                int stop = startSeeds[i];
                int time = startSeeds[i + 1];
                if (time >= startTime
                        && goal.isReachable(stop, time, 0)
                        && addToBag(rideBag, rideNext, rideTime, rideCost, stop, time, 0)) {
                    goal.offer(addRide(stop, time, 0, -1, -1, 0, 0, 0, 0, -1), stop, time, 0);
                }
            }
            walkFromRidesWithCost(0, goal);
        } else {
            stopsNear(x, y, nearby);
            for (int i = 0; i < nearby.size; i += 2) {
                int stop = nearby.items[i];
                int metres = nearby.items[i + 1];
                int time = startTime + walkSeconds[metres];
                int cost = walkSeconds[metres] * walkCost;
                if (cost <= maxCost && goal.isReachable(stop, time, cost)) {
                    addWalk(stop, time, cost, -1, metres);
                }
            }
        }
        int firstWalk = 0;
        for (int round = 1; round < 99 && newlyMarked.size > 0 && !isCancelled(); round++) {
            useNewWalks();
            lineQueue.size = 0;
            for (int i = 0; i < markedStops.size; i++) {
                queueLinesAt(markedStops.items[i]);
            }
            int firstRide = rideStop.size;
            int walksEnd = walkStop.size;
            for (int i = 0; i < lineQueue.size; i++) {
                followLineWithCost(
                        lineQueue.items[i], round == 1 ? firstChangeSeconds : options.changeSeconds, firstWalk, goal);
            }
            firstWalk = walksEnd;
            walkFromRidesWithCost(firstRide, goal);
        }
        if (goal.ride < 0) {
            return null;
        }
        bestTime = goal.arrival;
        bestCost = goal.cost;
        return new Arrival(0, goal.arrival, goal.ride);
    }

    /** Follows several trips of one line at once, as long as none is both later and dearer than another. */
    private void followLineWithCost(int line, int changeSeconds, int firstWalk, Goal goal) {
        int pattern = timetable.linePattern[line];
        int patternOffset = timetable.patternStart[pattern];
        int length = timetable.patternLength(pattern);
        int position = linePosition[line];
        linePosition[line] = -1;
        if (!isAllowed(timetable.routeType[timetable.patternRoute[pattern]])) {
            return;
        }
        liveOnLine = live == null ? null : live.forLine(line);
        boardedCount = 0;
        for (; backward ? position >= 0 : position < length; position += backward ? -1 : 1) {
            int stop = timetable.patternStop[patternOffset + position];
            if (backward) {
                for (int slot = boardedCount - 1; slot >= 0; slot--) {
                    if (position <= boarded[slot].passed) {
                        dropBoarded(slot);
                    }
                }
            }
            if (boardedCount > 0 && canAlight(patternOffset + position)) {
                for (int slot = 0; slot < boardedCount; slot++) {
                    alight(boarded[slot], line, position, stop, goal);
                }
            }
            if (canBoard(patternOffset + position)) {
                for (int walk = walkBag[stop]; walk >= firstWalk; walk = walkNext.items[walk]) {
                    boardAfter(walk, line, position, stop, changeSeconds, goal);
                }
            }
        }
    }

    private void alight(Boarded from, int line, int position, int stop, Goal goal) {
        int time = alightTime(from.trip, position) + from.shift;
        if (goal.isReachable(stop, time, from.cost)
                && addToBag(rideBag, rideNext, rideTime, rideCost, stop, time, from.cost)) {
            int ride = addRide(
                    stop, time, from.cost, from.trip, line, from.position, position, from.day, from.delay, from.walk);
            goal.offer(ride, stop, time, from.cost);
        }
    }

    private void boardAfter(int walk, int line, int position, int stop, int changeSeconds, Goal goal) {
        int walkEnd = walkTime.items[walk];
        int lastRide = walkRide.items[walk];
        int cost = walkLabelCost.items[walk];
        int ready = walkEnd + changeSeconds;
        for (int tries = 0; tries < MAX_FEEDERS; tries++) {
            if (!goal.isReachable(stop, ready, cost) || !findTrip(line, position, ready)) {
                return;
            }
            int risk = 0;
            if (riskShare > 0 && lastRide >= 0) {
                risk = changeRiskCost(lastRide, line, position, foundTime - walkEnd);
            } else if (riskShare > 0 && startSeeds == null && !backward) {
                risk = firstBusRiskCost(line, position, foundTime - walkEnd + waitedSeconds);
            }
            int total = cost + (lastRide >= 0 ? changeCost : 0) + risk;
            if (total <= goal.maxCost
                    && (!goal.weighBoth || foundTime + total + remainingWithCost[stop] < goal.bestSum)) {
                boardFound(position, walk, total);
            }
            if (!backward || risk == 0) {
                return;
            }
            // In a backward search, an earlier feeder makes the transfer safer, so try those too.
            ready = foundTime + 1;
        }
    }

    private void walkFromRidesWithCost(int firstRide, Goal goal) {
        for (int ride = firstRide; ride < rideStop.size; ride++) {
            int stop = rideStop.items[ride];
            int time = rideTime.items[ride];
            int cost = rideCost.items[ride];
            if (rideNext.items[ride] == REMOVED || !goal.isReachable(stop, time, cost)) {
                continue;
            }
            walks.startAt(stop);
            while (walks.next()) {
                int reached = time + walkSeconds[walks.metres];
                int total = cost + walkSeconds[walks.metres] * walkCost;
                if (reached >= goal.limit
                        || total > goal.maxCost
                        || goal.weighBoth && reached + total >= goal.bestSum) {
                    break;
                }
                if (goal.isReachable(walks.stop, reached, total)) {
                    addWalk(walks.stop, reached, total, ride, walks.metres);
                }
            }
        }
    }

    boolean isAllowed(int type) {
        if (type == 715) {
            // On-demand services; the times in the feed aren't real departures.
            return false;
        }
        return type == 2 ? options.trains : options.buses;
    }

    private Trip.Leg walkLeg(int metres, long from, long to, int fromStop, int toStop) {
        Trip.Leg leg = new Trip.Leg();
        leg.walk = true;
        leg.metres = (int) (metres * DETOUR);
        leg.from = from;
        leg.to = to;
        leg.fromStop = fromStop;
        leg.toStop = toStop;
        return leg;
    }

    /** Only for forward searches. */
    private Trip buildTrip(Arrival arrival) {
        Trip trip = new Trip();
        int ride = arrival.rideLabel;
        int lastStop = rideStop.items[ride];
        long alightedAt = baseMidnight + rideTime.items[ride];
        trip.legs.add(
                walkLeg(egressMetres(egressSeconds[lastStop]), alightedAt, baseMidnight + arrival.time, lastStop, -1));
        while (true) {
            if (rideTrip.items[ride] < 0) {
                trip.startStop = rideStop.items[ride];
                trip.startTime = baseMidnight + rideTime.items[ride];
                break;
            }
            Trip.Leg leg = new Trip.Leg();
            leg.line = rideLine.items[ride];
            leg.trip = rideTrip.items[ride];
            leg.day = rideDay.items[ride];
            leg.board = rideBoard.items[ride];
            leg.alight = rideAlight.items[ride];
            leg.delay = rideDelay.items[ride];
            leg.live = isLiveLeg(leg);
            int pattern = timetable.linePattern[leg.line];
            leg.fromStop = timetable.stopAt(pattern, leg.board);
            leg.toStop = timetable.stopAt(pattern, leg.alight);
            long serviceStart = IsraelTime.midnight(leg.day) + leg.delay;
            leg.from = serviceStart + timetable.departure(leg.trip, leg.board);
            leg.to = serviceStart + timetable.arrival(leg.trip, leg.alight);
            trip.legs.add(leg);
            int walk = rideWalk.items[ride];
            int previousRide = walkRide.items[walk];
            int seconds = walkSecondsFor(walkMetres.items[walk]);
            if (previousRide < 0) {
                trip.legs.add(walkLeg(walkMetres.items[walk], leg.from - seconds, leg.from, -1, leg.fromStop));
                break;
            }
            long arrivedAt = baseMidnight + rideTime.items[previousRide];
            trip.legs.add(walkLeg(
                    walkMetres.items[walk],
                    arrivedAt,
                    arrivedAt + seconds,
                    rideStop.items[previousRide],
                    leg.fromStop));
            ride = previousRide;
        }
        Collections.reverse(trip.legs);
        return trip;
    }

    private int egressMetres(int secs) {
        return (int) Math.round(secs * options.speed / DETOUR);
    }

    private boolean isLiveLeg(Trip.Leg leg) {
        return liveTripOf(leg, live) != null;
    }

    private static LiveTrip liveTripOf(Trip.Leg leg, LiveTrips live) {
        LiveTrip[] liveOnLine = live == null ? null : live.forLine(leg.line);
        if (liveOnLine != null) {
            for (LiveTrip liveTrip : liveOnLine) {
                if (liveTrip.trip == leg.trip && liveTrip.day == leg.day) {
                    return liveTrip;
                }
            }
        }
        return null;
    }

    /** Whether the live times are still those that a trip was planned with, give or take a minute. */
    static boolean isUpToDate(Trip trip, LiveTrips live) {
        for (Trip.Leg ride : trip.rides()) {
            LiveTrip now = liveTripOf(ride, live);
            if (now == null ? ride.live : !ride.live || ride.board <= now.lastPassed || Math.abs(now.delay - ride.delay) >= 60) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param startX where the search starts, or INFINITY if it isn't a single point
     */
    private void setGoal(int x, int y, int startX, int startY) {
        Arrays.fill(egressSeconds, -1);
        IntList around = new IntList(256);
        stopsNear(x, y, around);
        for (int i = 0; i < around.size; i += 2) {
            egressSeconds[around.items[i]] = walkSeconds[around.items[i + 1]];
        }
        remaining = lowerBounds(x, y, backward, startX, startY);
    }

    interface ResultListener {
        void onResults(List<Trip> soFar);
    }

    /**
     * Finds routes, best first.
     *
     * @param arriveBy whether {@code when} is the arrival rather than the departure
     */
    List<Trip> plan(
            double lat1,
            double lon1,
            double lat2,
            double lon2,
            long when,
            boolean arriveBy,
            int wanted,
            ResultListener listener) {
        if (options.aim != FAST) {
            return planForAim(lat1, lon1, lat2, lon2, when, arriveBy, wanted, listener);
        }
        int x1 = Timetable.toX(lon1);
        int y1 = Timetable.toY(lat1);
        int x2 = Timetable.toX(lon2);
        int y2 = Timetable.toY(lat2);
        int metres = metresBetween(x1, y1, x2, y2);
        List<Trip> trips = new ArrayList<>();
        int time = (int) (when - baseMidnight);
        int count = 0;
        if (metres * DETOUR <= MOST_WALKING) {
            Trip walkOnly = new Trip();
            int seconds = walkSecondsFor(metres);
            walkOnly.legs.add(
                    walkLeg(metres, arriveBy ? when - seconds : when, arriveBy ? when : when + seconds, -1, -1));
            trips.add(walkOnly);
        }
        if (!arriveBy) {
            planDepartures(trips, x1, y1, x2, y2, Math.max(time, firstStart), wanted, listener);
            return sorted(trips, false);
        }
        for (int tries = 0; count < wanted && tries < wanted * 2 && !isCancelled(); tries++) {
            int leaveTime = latestDepartureTime(x1, y1, x2, y2, time, Integer.MIN_VALUE / 2);
            if (leaveTime == Integer.MIN_VALUE) {
                break;
            }
            Trip trip = earliestBoarding(x1, y1, x2, y2, leaveTime, time);
            if (trip == null) {
                break;
            }
            if (addTrip(trips, trip)) {
                count++;
            }
            if (listener != null && !isCancelled()) {
                listener.onResults(sorted(trips, true));
            }
            time = (int) (trip.arrival() - baseMidnight) - 30;
        }
        return sorted(trips, arriveBy);
    }

    /** How long walking all the way takes in seconds, or {@link #INFINITY} if it's too far. */
    int walkingSeconds(double lat1, double lon1, double lat2, double lon2) {
        int metres = metresBetween(Timetable.toX(lon1), Timetable.toY(lat1), Timetable.toX(lon2), Timetable.toY(lat2));
        return metres * DETOUR <= MOST_WALKING ? walkSecondsFor(metres) : INFINITY;
    }

    /**
     * Finds the departures between two times, one after another.
     *
     * @param when since when the rider could have left, which makes the first bus easier to catch
     * @param most how many to find
     */
    List<Trip> departures(
            double lat1, double lon1, double lat2, double lon2, long when, long from, long until, int most) {
        firstStart = (int) (from - baseMidnight);
        lastStart = (int) (until - baseMidnight);
        List<Trip> departures = new ArrayList<>();
        for (Trip trip : plan(lat1, lon1, lat2, lon2, when, false, most, null)) {
            if (trip.rideCount() > 0 && !trip.fewerRides && trip.departure() <= until) {
                departures.add(trip);
            }
        }
        firstStart = -INFINITY;
        lastStart = INFINITY;
        return departures;
    }

    /**
     * From the latest possible departure, boards each bus as early as possible. This leaves the
     * waiting for the last transfer, where it absorbs delays.
     */
    private Trip earliestBoarding(int x1, int y1, int x2, int y2, int leaveTime, int arriveBy) {
        return earliestBoarding(x1, y1, x2, y2, leaveTime, arriveBy, 99);
    }

    private Trip earliestBoarding(int x1, int y1, int x2, int y2, int leaveTime, int arriveBy, int rounds) {
        backward = false;
        setGoal(x2, y2, x1, y1);
        List<Arrival> hits = search(x1, y1, leaveTime, arriveBy + 1, rounds);
        return hits.isEmpty() ? null : buildTrip(hits.get(hits.size() - 1));
    }

    private Planner helper() {
        return helper(options.aim);
    }

    /** A planner like this one for another kind of route, which stops when this one is cancelled. */
    Planner helper(int aim) {
        Planner helper = new Planner(timetable, options.withAim(aim), live, baseMidnight + 43200);
        helper.parent = parent == null ? this : parent;
        helper.footLinks = footLinks;
        helper.doors = doors;
        helper.usualDelays = usualDelays;
        helper.currentTime = currentTime;
        return helper;
    }

    /** A planner like this one for another day, by the timetable alone, which stops when this one is cancelled. */
    Planner forDay(int day) {
        Planner other = new Planner(timetable, options, null, IsraelTime.midnight(day) + 43200);
        other.parent = parent == null ? this : parent;
        other.footLinks = footLinks;
        other.doors = doors;
        other.usualDelays = usualDelays;
        other.currentTime = currentTime;
        return other;
    }

    /** Finds successive departures. Independent parts run in parallel. */
    private void planDepartures(
            List<Trip> trips, int x1, int y1, int x2, int y2, int time, int wanted, ResultListener listener) {
        ArrayDeque<Planner> idle = new ArrayDeque<>();
        ArrayDeque<Background.Result<Trip>> pending = new ArrayDeque<>();
        Background.Result<List<Trip>> fewerBuses = null;
        int found = 0;
        int lastArrival = 0;
        boolean exhausted = false;
        for (int tries = 0; !exhausted && !isCancelled(); tries++) {
            // Collect finished results, and wait only if the next step depends on them.
            while (!pending.isEmpty() && !exhausted && (pending.peek().isDone() || found + pending.size() >= wanted)) {
                Trip trip = pending.poll().get();
                if (trip == null) {
                    exhausted = true;
                    break;
                }
                if (addTrip(trips, trip)) {
                    found++;
                }
                if (listener != null && !isCancelled()) {
                    listener.onResults(sorted(trips, false));
                }
            }
            if (fewerBuses != null && fewerBuses.isDone()) {
                List<Trip> ready = fewerBuses.get();
                fewerBuses = null;
                if (ready != null) {
                    for (Trip option : ready) {
                        addTrip(trips, option);
                    }
                }
            }
            if (exhausted || found >= wanted || tries >= wanted * 2 || time > lastStart) {
                break;
            }
            backward = false;
            setGoal(x2, y2, x1, y1);
            // Search a short window first and widen it if nothing is found.
            int quickest = INFINITY;
            stopsNear(x1, y1, nearby);
            for (int i = 0; i < nearby.size; i += 2) {
                quickest = Math.min(quickest, walkSeconds[nearby.items[i + 1]] + remaining[nearby.items[i]]);
            }
            if (quickest >= INFINITY) {
                break;
            }
            List<Arrival> hits;
            int soonest = tries == 0 ? time + quickest : Math.max(lastArrival, time + quickest);
            int window = tries == 0 ? Math.max(1500, quickest / 3) : 900;
            while (true) {
                int limit = window > 2 * 86400 ? INFINITY : soonest + window;
                hits = search(x1, y1, time, limit, 99);
                if (!hits.isEmpty() || limit == INFINITY || isCancelled()) {
                    break;
                }
                window *= 3;
            }
            if (hits.isEmpty()) {
                break;
            }
            Arrival best = hits.get(hits.size() - 1);
            int arriveBy = lastArrival = best.time;
            int searchTime = time;
            // Offer routes with fewer rides that arrive up to 90 minutes later.
            if (tries == 0 && best.rides > 1 && lastStart == INFINITY) {
                fewerBuses = Background.submit(() -> {
                    Planner helper = helper();
                    helper.setGoal(x2, y2, x1, y1);
                    List<Trip> result = new ArrayList<>();
                    for (Arrival hit : helper.search(x1, y1, searchTime, arriveBy + 5401, best.rides - 1)) {
                        Trip option = helper.buildTrip(hit);
                        option.fewerRides = true;
                        result.add(option);
                    }
                    idle.add(helper);
                    return result;
                });
            }
            int leaveTime = latestDepartureTime(x1, y1, x2, y2, arriveBy, time);
            if (tries == 0) {
                Trip first = earliestBoarding(x1, y1, x2, y2, leaveTime, arriveBy);
                if (first == null) {
                    break;
                }
                if (addTrip(trips, first)) {
                    found++;
                }
                if (listener != null && !isCancelled()) {
                    listener.onResults(sorted(trips, false));
                }
            } else {
                pending.add(Background.submit(() -> {
                    Planner helper = idle.poll();
                    if (helper == null) {
                        helper = helper();
                    }
                    Trip trip = helper.earliestBoarding(x1, y1, x2, y2, leaveTime, arriveBy);
                    idle.add(helper);
                    return trip;
                }));
            }
            time = leaveTime + 30;
        }
        while (!pending.isEmpty()) {
            Trip trip = pending.poll().get();
            if (exhausted || trip == null) {
                exhausted = true;
                continue;
            }
            if (found < wanted && addTrip(trips, trip)) {
                found++;
            }
        }
        if (fewerBuses != null) {
            List<Trip> ready = fewerBuses.get();
            if (ready != null) {
                for (Trip option : ready) {
                    addTrip(trips, option);
                }
            }
        }
    }

    /**
     * Finds the best way on from any of several stops, each with its own time: the remaining stops
     * of the current bus, or places a driver could stop. Returns null if there is none; otherwise
     * the trip's {@code startStop} says which one it uses.
     */
    Trip onward(int[] stops, long[] times, double lat2, double lon2, int spareSeconds) {
        Trip trip = bestOnward(stops, times, lat2, lon2, spareSeconds);
        if (trip != null) {
            trip.aim = options.aim;
        }
        return trip;
    }

    private Trip bestOnward(int[] stops, long[] times, double lat2, double lon2, int spareSeconds) {
        backward = false;
        setGoal(Timetable.toX(lon2), Timetable.toY(lat2), INFINITY, 0);
        int[] starts = new int[stops.length * 2];
        int earliest = INFINITY;
        int x2 = Timetable.toX(lon2);
        int y2 = Timetable.toY(lat2);
        for (int i = 0; i < stops.length; i++) {
            starts[i * 2] = stops[i];
            starts[i * 2 + 1] = (int) (times[i] - baseMidnight);
            earliest = Math.min(earliest, starts[i * 2 + 1]);
        }
        startSeeds = starts;
        firstChangeSeconds = spareSeconds;
        try {
            List<Arrival> hits = new ArrayList<>();
            int soonest = INFINITY;
            for (int i = 0; i < starts.length; i += 2) {
                soonest = Math.min(soonest, starts[i + 1] + remaining[starts[i]]);
            }
            if (soonest >= INFINITY) {
                return null;
            }
            for (int window = 3600; hits.isEmpty() && !isCancelled(); window *= 4) {
                hits = search(0, 0, earliest, window > 2 * 86400 ? INFINITY : soonest + window, 99);
                if (window > 2 * 86400) {
                    break;
                }
            }
            if (hits.isEmpty() || options.aim == FAST || isCancelled()) {
                return hits.isEmpty() ? null : buildTrip(hits.get(hits.size() - 1));
            }
            Arrival best = hits.get(hits.size() - 1);
            if (options.aim == CHEAP) {
                Trip fast = buildTrip(best);
                Arrival cheap = new FareSearch(this, timetable, options.fareProfile)
                        .search(0, 0, earliest, best.time + CHEAP_SECONDS, INFINITY, false);
                return cheap == null ? fast : buildTrip(cheap);
            }
            setWeights(options.aim);
            if (options.aim == CHANGES) {
                return fewestRides(earliest, best);
                // Each ride from here on is one more transfer.
            }
            Trip fast = buildTrip(best);
            int maxTotal = best.time + costOf(best.rideLabel) + 2;
            remainingWithCost = walkCost == 0 ? remaining : lowerBounds(x2, y2, false, INFINITY, 0, 1 + walkCost);
            if (options.aim != SAFE) {
                Arrival better = searchWithCost(0, 0, earliest, maxTotal, maxTotal, INFINITY);
                return better == null ? fast : buildTrip(better);
            }
            return safest(fast, null, lat2, lon2, 0, 0, earliest, maxTotal, baseMidnight + earliest, 0);
        } finally {
            startSeeds = null;
            firstChangeSeconds = 0;
        }
    }

    private Trip fewestRides(int startTime, Arrival fast) {
        Arrival best = null;
        for (Arrival hit : search(0, 0, startTime, fast.time + CHANGE_COST * fast.rides + 1, fast.rides)) {
            if (best == null || hit.time + CHANGE_COST * hit.rides < best.time + CHANGE_COST * best.rides) {
                best = hit;
            }
        }
        return best == null ? null : buildTrip(best);
    }

    /** Cost of a route found by the time-only search. */
    private int costOf(int ride) {
        int cost = egressSeconds[rideStop.items[ride]] * walkCost;
        while (rideTrip.items[ride] >= 0) {
            int walk = rideWalk.items[ride];
            int previousRide = walkRide.items[walk];
            cost += walkSeconds[walkMetres.items[walk]] * walkCost;
            if (previousRide >= 0) {
                cost += changeCost;
            }
            if (riskShare > 0) {
                int line = rideLine.items[ride];
                int position = rideBoard.items[ride];
                liveOnLine = live == null ? null : live.forLine(line);
                foundTrip = rideTrip.items[ride];
                foundDay = rideDay.items[ride];
                foundDelay = rideDelay.items[ride];
                int shift = dayShift(foundDay - baseDay) + foundDelay;
                foundTime = boardTime(foundTrip, position) + (backward ? -shift : shift);
                if (previousRide >= 0) {
                    if (previousRide >= rideMeanDelay.length) {
                        rideMeanDelay = Arrays.copyOf(rideMeanDelay, previousRide * 2);
                        rideSpread = Arrays.copyOf(rideSpread, previousRide * 2);
                    }
                    while (rideNextWait.size <= previousRide) {
                        rideNextWait.add(-1);
                    }
                    rideSpread[previousRide] = -1;
                    rideNextWait.items[previousRide] = -1;
                    cost += changeRiskCost(previousRide, line, position, foundTime - walkTime.items[walk]);
                } else if (!backward && startSeeds == null) {
                    cost += firstBusRiskCost(line, position, foundTime - walkTime.items[walk] + waitedSeconds);
                }
            }
            if (previousRide < 0) {
                break;
            }
            ride = previousRide;
        }
        return cost;
    }

    private List<Trip> planForAim(
            double lat1,
            double lon1,
            double lat2,
            double lon2,
            long when,
            boolean arriveBy,
            int wanted,
            ResultListener listener) {
        int x1 = Timetable.toX(lon1);
        int y1 = Timetable.toY(lat1);
        int x2 = Timetable.toX(lon2);
        int y2 = Timetable.toY(lat2);
        int startTime = (int) (when - baseMidnight);
        setWeights(options.aim);
        List<Trip> trips = new ArrayList<>();
        int time = Math.max(startTime, firstStart);
        for (int tries = 0;
                trips.size() < wanted && tries < wanted * 2 && time <= lastStart && !isCancelled();
                tries++) {
            waitedSeconds = arriveBy ? 0 : time - startTime;
            Trip trip = arriveBy
                    ? arriveForAim(x1, y1, x2, y2, lat2, lon2, time)
                    : departForAim(x1, y1, x2, y2, lat2, lon2, time);
            if (trip == null) {
                break;
            }
            boolean seen = false;
            for (Trip other : trips) {
                seen |= other.sameRides(trip);
            }
            if (!seen) {
                trip.aim = options.aim;
                trips.add(trip);
                if (listener != null && !isCancelled()) {
                    listener.onResults(new ArrayList<Trip>(trips));
                }
            }
            time = arriveBy
                    ? (int) (trip.arrival() - baseMidnight) - 30
                    : Math.max(time, (int) (trip.departure() - baseMidnight)) + 30;
        }
        waitedSeconds = 0;
        // Walking all the way has no transfers and no risk, so consider it if it isn't far.
        int metres = metresBetween(x1, y1, x2, y2);
        if (metres * DETOUR <= MOST_WALKING && !isCancelled()) {
            int seconds = walkSecondsFor(metres);
            Trip walkOnly = new Trip();
            walkOnly.legs.add(
                    walkLeg(metres, arriveBy ? when - seconds : when, arriveBy ? when : when + seconds, -1, -1));
            walkOnly.aim = options.aim;
            boolean savesTheFare =
                    options.aim == CHEAP && metres <= options.maxWalk && !trips.isEmpty() && isPaid(trips.get(0));
            if (trips.isEmpty() || savesTheFare || weight(walkOnly, arriveBy) < weight(trips.get(0), arriveBy)) {
                trips.add(0, walkOnly);
            } else if (wanted > 1) {
                trips.add(walkOnly);
            }
        }
        return trips;
    }

    private boolean isPaid(Trip trip) {
        return Fares.priceOf(timetable, trip, 0).total(options.fareProfile) > 0;
    }

    private double weight(Trip trip, boolean arriveBy) {
        return (arriveBy ? -trip.departure() : trip.arrival()) + costBesidesTime(trip);
    }

    /** What the walking, changes and risk of a trip count for with this planner's aim, in seconds. */
    double costForAim(Trip trip) {
        setWeights(options.aim);
        return costBesidesTime(trip);
    }

    private double costBesidesTime(Trip trip) {
        double cost = 0;
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                cost += (double) leg.seconds() * walkCost;
            }
        }
        return cost + changeCost * Math.max(0, trip.rideCount() - 1) + riskShare * trip.riskCost;
    }

    private Trip departForAim(int x1, int y1, int x2, int y2, double lat2, double lon2, int startTime) {
        backward = false;
        setGoal(x2, y2, x1, y1);
        int quickest = INFINITY;
        stopsNear(x1, y1, nearby);
        for (int i = 0; i < nearby.size; i += 2) {
            quickest = Math.min(quickest, walkSeconds[nearby.items[i + 1]] + remaining[nearby.items[i]]);
        }
        if (quickest >= INFINITY) {
            return null;
        }
        List<Arrival> hits;
        for (int window = Math.max(1500, quickest / 3); ; window *= 3) {
            int limit = window > 2 * 86400 ? INFINITY : startTime + quickest + window;
            hits = search(x1, y1, startTime, limit, 99);
            if (!hits.isEmpty() || limit == INFINITY || isCancelled()) {
                break;
            }
        }
        if (hits.isEmpty()) {
            return null;
        }
        Arrival best = hits.get(hits.size() - 1);
        if (options.aim == CHANGES) {
            if (best.rides > 1) {
                for (Arrival hit :
                        search(x1, y1, startTime, best.time + CHANGE_COST * (best.rides - 1) + 1, best.rides - 1)) {
                    if (hit.time + CHANGE_COST * hit.rides < best.time + CHANGE_COST * best.rides) {
                        best = hit;
                    }
                }
            }
            return earliestBoarding(
                    x1,
                    y1,
                    x2,
                    y2,
                    latestDepartureTime(x1, y1, x2, y2, best.time, startTime, best.rides),
                    best.time,
                    best.rides);
        }
        if (options.aim == CHEAP) {
            int leaveTime = latestDepartureTime(x1, y1, x2, y2, best.time, startTime);
            Trip fast = earliestBoarding(x1, y1, x2, y2, leaveTime, best.time);
            return cheapest(fast, x1, y1, startTime, best.time, false);
        }
        int maxTotal = best.time + costOf(best.rideLabel) + 2;
        Trip fast = buildTrip(best);
        if (options.aim == SAFE) {
            Trip fewer = null;
            for (Arrival hit : hits) {
                if (hit.rides < best.rides) {
                    fewer = buildTrip(hit);
                }
            }
            remainingWithCost = remaining;
            return safest(
                    fast, fewer, lat2, lon2, x1, y1, startTime, maxTotal, baseMidnight + startTime - waitedSeconds, 0);
        }
        remainingWithCost = lowerBounds(x2, y2, false, x1, y1, 1 + walkCost);
        Arrival cheapest = searchWithCost(x1, y1, startTime, maxTotal, maxTotal, INFINITY);
        Trip trip = cheapest == null ? fast : buildTrip(cheapest);
        if (options.aim == EASY) {
            trip = delayFirstBus(trip);
            assessRisks(trip, lat2, lon2, baseMidnight + startTime - waitedSeconds, 0);
            return trip;
        }
        // Leave as late as possible for the same arrival and cost, then board each bus as early as possible.
        if (cheapest == null || isCancelled()) {
            return trip;
        }
        int cost = bestCost;
        int arrivalAtGoal = cheapest.time;
        backward = true;
        setGoal(x1, y1, x2, y2);
        Arrival latestStart = searchWithCost(x2, y2, -arrivalAtGoal, -startTime + 1, INFINITY, cost);
        backward = false;
        if (latestStart == null) {
            return trip;
        }
        setGoal(x2, y2, x1, y1);
        Arrival refined = searchWithCost(x1, y1, -latestStart.time, arrivalAtGoal + 1, INFINITY, cost);
        return refined == null ? trip : buildTrip(refined);
    }

    /**
     * Finds the cheapest route that takes at most 90 minutes more than the fastest, or returns {@code
     * fast} if nothing costs less. For its price it arrives as early as possible, or leaves as late as
     * possible if {@code arriveBy} is set. The planner's goal has to be set already.
     */
    private Trip cheapest(Trip fast, int x1, int y1, int startTime, int lastArrival, boolean arriveBy) {
        if (fast == null || isCancelled()) {
            return fast;
        }
        FareSearch search = new FareSearch(this, timetable, options.fareProfile);
        int fastPrice = Fares.priceOf(
                        timetable, fast, startFreeUntil == FareSearch.NEVER ? 0 : baseMidnight + startFreeUntil)
                .total(options.fareProfile);
        Arrival found;
        int extra = CHEAP_SECONDS;
        while (true) {
            int start = arriveBy ? startTime - extra : startTime;
            int limit = arriveBy ? lastArrival + 1 : lastArrival + extra;
            found = search.search(x1, y1, start, limit, fastPrice - 1, false);
            if (!search.isTooLarge() || extra <= CHEAP_SECONDS / 8) {
                break;
            }
            extra /= 2;
        }
        if (found == null) {
            return fast;
        }
        Trip best = buildTrip(found);
        int price = search.price();
        int end = arriveBy ? lastArrival + 1 : found.time + 1;
        // Leave about as late as that price allows.
        int late = arriveBy ? (int) (fast.departure() - baseMidnight) : found.time;
        while (!isCancelled()) {
            int leave = (int) (best.departure() - baseMidnight);
            if (late - leave <= CHEAP_LEAVE_SECONDS) {
                break;
            }
            int middle = leave + (late - leave) / 2;
            Arrival later = search.search(x1, y1, middle, end, price, true);
            if (later == null) {
                late = middle;
            } else {
                best = buildTrip(later);
            }
        }
        // Then board each bus as early as possible.
        Arrival refined = search.search(x1, y1, (int) (best.departure() - baseMidnight), end, price, false);
        return refined == null ? best : buildTrip(refined);
    }

    private Trip arriveForAim(int x1, int y1, int x2, int y2, double lat2, double lon2, int arriveBy) {
        backward = true;
        setGoal(x1, y1, x2, y2);
        List<Arrival> hits = search(x2, y2, -arriveBy, INFINITY, 99);
        if (hits.isEmpty()) {
            backward = false;
            return null;
        }
        Arrival best = hits.get(hits.size() - 1);
        if (options.aim == CHANGES) {
            if (best.rides > 1) {
                for (Arrival hit :
                        search(x2, y2, -arriveBy, best.time + CHANGE_COST * (best.rides - 1) + 1, best.rides - 1)) {
                    if (hit.time + CHANGE_COST * hit.rides < best.time + CHANGE_COST * best.rides) {
                        best = hit;
                    }
                }
            }
            return earliestBoarding(x1, y1, x2, y2, -best.time, arriveBy, best.rides);
        }
        int plainLeave = -best.time;
        if (options.aim == CHEAP) {
            Trip fast = earliestBoarding(x1, y1, x2, y2, plainLeave, arriveBy);
            return cheapest(fast, x1, y1, plainLeave, arriveBy, true);
        }
        int maxTotal = best.time + costOf(best.rideLabel) + 2;
        remainingWithCost = walkCost == 0 ? remaining : lowerBounds(x1, y1, true, x2, y2, 1 + walkCost);
        Arrival cheapest = searchWithCost(x2, y2, -arriveBy, maxTotal, maxTotal, INFINITY);
        int leaveTime = cheapest == null ? plainLeave : -cheapest.time;
        int cost = cheapest == null ? INFINITY : bestCost;
        backward = false;
        if (isCancelled()) {
            return null;
        }
        setGoal(x2, y2, x1, y1);
        if (options.aim == WALK) {
            Arrival refined = cheapest == null ? null : searchWithCost(x1, y1, leaveTime, arriveBy + 1, INFINITY, cost);
            return refined == null ? earliestBoarding(x1, y1, x2, y2, plainLeave, arriveBy) : buildTrip(refined);
        }
        remainingWithCost = walkCost == 0 ? remaining : lowerBounds(x2, y2, false, x1, y1, 1 + walkCost);
        // The departure is flexible, so the first bus isn't at risk.
        waitedSeconds = 1800;
        Arrival improved = searchWithCost(x1, y1, leaveTime, arriveBy + 1, INFINITY, INFINITY);
        Trip trip = improved == null ? null : buildTrip(improved);
        Trip fast = earliestBoarding(x1, y1, x2, y2, plainLeave, arriveBy);
        waitedSeconds = 0;
        if (trip == null) {
            trip = fast;
        }
        assessRisks(trip, lat2, lon2, 0, baseMidnight + arriveBy);
        if (options.aim == EASY || fast == trip) {
            return trip;
        }
        assessRisks(fast, lat2, lon2, 0, baseMidnight + arriveBy);
        Trip earliest = earliestBoarding(x1, y1, x2, y2, leaveTime, arriveBy);
        if (earliest != null) {
            assessRisks(earliest, lat2, lon2, 0, baseMidnight + arriveBy);
            if (weight(earliest, true) < weight(trip, true)) {
                trip = earliest;
            }
        }
        return weight(fast, true) <= weight(trip, true) ? fast : trip;
    }

    /**
     * Finds the route with the lowest risk. The search assumes that a missed bus is replaced by the
     * next one on its line, which can be too optimistic. So each result is assessed in full, and
     * the search is repeated with what that shows.
     */
    private Trip safest(
            Trip fast,
            Trip fewer,
            double lat2,
            double lon2,
            int x1,
            int y1,
            int startTime,
            int maxTotal,
            long from,
            long arriveBy) {
        Trip best = fast;
        assessRisks(best, lat2, lon2, from, arriveBy);
        if (fewer != null) {
            assessRisks(fewer, lat2, lon2, from, arriveBy);
            if (weight(fewer, false) < weight(best, false)) {
                best = fewer;
            }
        }
        knownMissDelays = new HashMap<>();
        int[] savedSeeds = startSeeds;
        try {
            for (int round = 0; round < 4 && !isCancelled(); round++) {
                for (Trip known : new Trip[] {fast, fewer, best}) {
                    if (known != null) {
                        learnMisses(known);
                    }
                }
                Arrival hit = searchWithCost(
                        x1,
                        y1,
                        startTime,
                        maxTotal,
                        (int) Math.min(maxTotal, Math.ceil(weight(best, false) - baseMidnight) + 2),
                        INFINITY);
                if (hit == null) {
                    break;
                }
                Trip candidate = buildTrip(hit);
                if (savedSeeds == null) {
                    candidate = delayFirstBus(candidate);
                }
                assessRisks(candidate, lat2, lon2, from, arriveBy);
                boolean learned = learnMisses(candidate);
                if (weight(candidate, false) < weight(best, false)) {
                    best = candidate;
                }
                if (!learned) {
                    break;
                }
            }
        } finally {
            knownMissDelays = null;
        }
        return best;
    }

    private static long boardingKey(int trip, int day, int position) {
        return (long) trip << 24 | (day & 255) << 16 | position;
    }

    /**
     * Records what each miss leads to. Returns true if the search assumed something very different.
     */
    private boolean learnMisses(Trip trip) {
        boolean changed = false;
        for (Trip.Risk risk : trip.risks) {
            Trip.Leg leg = trip.legs.get(risk.legIndex);
            Integer previous = knownMissDelays.put(
                    boardingKey(leg.trip, leg.day, leg.board), (int) Math.min(STRANDED_SECONDS, risk.delayIfMissed));
            if (previous == null || Math.abs(previous - risk.delayIfMissed) > 120) {
                changed = true;
            }
        }
        return changed;
    }

    /** Takes a later first bus if that doesn't make the next transfer riskier. */
    private Trip delayFirstBus(Trip trip) {
        List<Trip.Leg> rides = trip.rides();
        if (rides.size() < 2 || trip.startStop >= 0) {
            return trip;
        }
        Trip.Leg first = rides.get(0);
        Trip.Leg second = rides.get(1);
        long walkSeconds = 0;
        for (int i = trip.legs.indexOf(first) + 1; trip.legs.get(i).walk; i++) {
            walkSeconds += trip.legs.get(i).seconds();
        }
        long now = this.currentTime == 0 ? first.from : this.currentTime;
        double chance = MissChance.chanceOfMissing(
                timetable,
                usualDelays,
                first,
                MissChance.scheduledTimes(first),
                (int) walkSeconds,
                second,
                MissChance.scheduledTimes(second),
                now);
        backward = false;
        liveOnLine = live == null ? null : live.forLine(first.line);
        while (findTrip(first.line, first.board, (int) (first.from - baseMidnight) + 30)) {
            long serviceStart = IsraelTime.midnight(foundDay) + foundDelay;
            Trip.Leg candidate = new Trip.Leg();
            candidate.line = first.line;
            candidate.trip = foundTrip;
            candidate.day = foundDay;
            candidate.board = first.board;
            candidate.alight = first.alight;
            candidate.delay = foundDelay;
            candidate.fromStop = first.fromStop;
            candidate.toStop = first.toStop;
            candidate.from = serviceStart + timetable.departure(candidate.trip, candidate.board);
            candidate.to = serviceStart + timetable.arrival(candidate.trip, candidate.alight);
            candidate.live = isLive(foundTrip, foundDay);
            if (candidate.to + walkSeconds + options.changeSeconds > second.from
                    || MissChance.chanceOfMissing(
                                    timetable,
                                    usualDelays,
                                    candidate,
                                    MissChance.scheduledTimes(candidate),
                                    (int) walkSeconds,
                                    second,
                                    MissChance.scheduledTimes(second),
                                    now)
                            > chance + 0.01) {
                break;
            }
            int index = trip.legs.indexOf(first);
            if (index > 0) {
                Trip.Leg walk = trip.legs.get(index - 1);
                long seconds = walk.seconds();
                walk.to = candidate.from;
                walk.from = candidate.from - seconds;
            }
            for (int i = index + 1; trip.legs.get(i).walk; i++) {
                Trip.Leg following = trip.legs.get(i);
                long seconds = following.seconds();
                following.from = candidate.to;
                following.to = candidate.to + seconds;
            }
            trip.legs.set(index, candidate);
            first = candidate;
        }
        return trip;
    }

    /**
     * Works out how likely each miss is and how late the rider would then arrive.
     *
     * @param from when the rider can leave, or 0 if that is open
     * @param arriveBy the time that matters, or 0 to compare with the planned arrival
     */
    void assessRisks(Trip trip, double lat2, double lon2, long from, long arriveBy) {
        trip.risks.clear();
        trip.riskCost = 0;
        long now = this.currentTime == 0 ? trip.departure() : this.currentTime;
        long walkSeconds = 0;
        long target = arriveBy > 0 ? arriveBy : trip.arrival();
        Trip.Leg arriving = null;
        double reachedChance = 1;
        double unusedTotal = 1;
        if (trip.startStop >= 0) {
            arriving = new Trip.Leg();
            arriving.to = trip.startTime;
            arriving.live = true;
        }
        for (int i = 0; i < trip.legs.size() && !isCancelled(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (leg.walk) {
                walkSeconds += leg.seconds();
                continue;
            }
            double chance = 0;
            if (arriving != null) {
                chance = arriving.line < 0
                        ? MissChance.normalTail((leg.from - arriving.to - walkSeconds)
                                / (40 + 0.12 * Math.max(0, Math.min(3600, arriving.to - now))))
                        : MissChance.chanceOfMissing(
                                timetable,
                                usualDelays,
                                arriving,
                                MissChance.scheduledTimes(arriving),
                                (int) walkSeconds,
                                leg,
                                MissChance.scheduledTimes(leg),
                                now);
            } else if (from > 0 && leg.from - from - walkSeconds < 1800) {
                double[] spread = MissChance.delaySpread(
                        timetable, usualDelays, leg.line, leg.trip, leg.day, leg.board, leg.live, leg.from, now);
                chance = MissChance.normalTail(
                        (leg.from - from - walkSeconds + (leg.board == 0 ? Math.max(0, spread[0]) : spread[0]))
                                / (leg.board == 0 ? Math.min(60, spread[1]) : spread[1]));
            }
            if (chance >= 0.002) {
                Trip.Risk risk = new Trip.Risk();
                risk.legIndex = i;
                risk.chance = chance;
                risk.alternative = afterMissing(leg, lat2, lon2);
                risk.delayIfMissed = risk.alternative == null
                        ? STRANDED_SECONDS
                        : Math.max(0, Math.min(STRANDED_SECONDS, risk.alternative.arrival() - target));
                risk.firstBus = arriving == null;
                trip.risks.add(risk);
                trip.riskCost += reachedChance * missCost(chance, risk.delayIfMissed);
                reachedChance *= 1 - chance;
            }
            arriving = leg;
            walkSeconds = 0;
        }
        trip.riskAssessed = true;
    }

    /** Test hook: the best arrival and cost, for comparison with an exhaustive search. */
    int[] bestTimeAndCost(double lat1, double lon1, double lat2, double lon2, long when, boolean arriveBy) {
        int x1 = Timetable.toX(lon1);
        int y1 = Timetable.toY(lat1);
        int x2 = Timetable.toX(lon2);
        int y2 = Timetable.toY(lat2);
        int startTime = (int) (when - baseMidnight);
        setWeights(options.aim);
        backward = arriveBy;
        if (arriveBy) {
            setGoal(x1, y1, x2, y2);
            startTime = -startTime;
        } else {
            setGoal(x2, y2, x1, y1);
        }
        List<Arrival> hits =
                arriveBy ? search(x2, y2, startTime, INFINITY, 99) : search(x1, y1, startTime, INFINITY, 99);
        if (hits.isEmpty()) {
            return null;
        }
        Arrival best = hits.get(hits.size() - 1);
        int maxTotal = best.time + costOf(best.rideLabel) + 2;
        remainingWithCost = walkCost == 0
                ? remaining
                : arriveBy
                        ? lowerBounds(x1, y1, true, x2, y2, 1 + walkCost)
                        : lowerBounds(x2, y2, false, x1, y1, 1 + walkCost);
        Arrival cheapest = arriveBy
                ? searchWithCost(x2, y2, startTime, maxTotal, maxTotal, INFINITY)
                : searchWithCost(x1, y1, startTime, maxTotal, maxTotal, INFINITY);
        backward = false;
        return cheapest == null
                ? null
                : new int[] {bestTime - startTime, bestCost, best.time - startTime, maxTotal - 2 - best.time};
    }

    private Trip afterMissing(Trip.Leg missed, double lat2, double lon2) {
        if (missPlanner == null) {
            missPlanner = helper();
            missPlanner.options = options.withAim(FAST);
        }
        return missPlanner.onward(new int[] {missed.fromStop}, new long[] {missed.from + 60}, lat2, lon2, 0);
    }

    /**
     * The latest departure that arrives in time, if each stop can be reached in the given number of
     * seconds, for example by car. Returns {index of the stop, departure time}, or null.
     */
    long[] latestDeparture(int[] stops, int[] seconds, double lat2, double lon2, long arrive, long floor) {
        int n = timetable.stopCount();
        int x2 = Timetable.toX(lon2);
        int y2 = Timetable.toY(lat2);
        int arriveTime = (int) (arrive - baseMidnight);
        int lowest = (int) Math.max(Integer.MIN_VALUE / 2, floor - baseMidnight);
        backward = true;
        Arrays.fill(egressSeconds, -1);
        int[] via = new int[n];
        long[] best = null;
        DoorWalks goalDoor = DoorWalks.around(doors, x2, y2);
        // Include stops within walking distance of each one, and the goal itself if it is close enough.
        for (int i = 0; i < stops.length; i++) {
            int stop = stops[i];
            int real = goalDoor == null ? DoorWalks.UNKNOWN : goalDoor.metresTo(timetable.stopCode[stop]);
            int metres = real == DoorWalks.UNKNOWN
                    ? (int) Math.hypot(timetable.stopX[stop] - x2, timetable.stopY[stop] - y2)
                    : toStraightMetres(real);
            if (metres <= options.maxWalk) {
                long leave = arrive - walkSeconds[metres] - seconds[i];
                if (leave >= floor && (best == null || leave > best[1])) {
                    best = new long[] {i, leave};
                }
            }
            walks.startAt(stop);
            while (walks.next()) {
                int target = walks.stop;
                int total = seconds[i] + walkSeconds[walks.metres];
                if (egressSeconds[target] < 0 || total < egressSeconds[target]) {
                    egressSeconds[target] = total;
                    via[target] = i;
                }
            }
        }
        IntList reachable = new IntList(4096);
        for (int stop = 0; stop < n; stop++) {
            if (egressSeconds[stop] >= 0) {
                reachable.add(stop);
                reachable.add(egressSeconds[stop]);
            }
        }
        boundSeeds = reachable.trim();
        try {
            remaining = lowerBounds(0, 0, true, INFINITY, 0);
        } finally {
            boundSeeds = null;
        }
        List<Arrival> hits =
                search(x2, y2, -arriveTime, (best == null ? -lowest : (int) (baseMidnight - best[1])) + 1, 99);
        backward = false;
        if (!hits.isEmpty()) {
            Arrival found = hits.get(hits.size() - 1);
            best = new long[] {via[rideStop.items[found.rideLabel]], baseMidnight - found.time};
        }
        return best;
    }

    /** Finds when each stop can be reached from a point, or {@link Long#MAX_VALUE} if not before {@code until}. */
    long[] arrivals(double lat, double lon, long from, long until) {
        backward = false;
        Arrays.fill(egressSeconds, -1);
        remaining = new int[timetable.stopCount()];
        search(Timetable.toX(lon), Timetable.toY(lat), toPlannerTime(from), toPlannerTime(until), 99);
        return timesReached();
    }

    /** Like {@link #arrivals(double, double, long, long)}, for someone who can be at each of several stops at a time. */
    long[] arrivals(int[] stops, long[] times, long until) {
        backward = false;
        Arrays.fill(egressSeconds, -1);
        remaining = new int[timetable.stopCount()];
        startSeeds = seedsFor(stops, times);
        try {
            search(0, 0, -INFINITY, toPlannerTime(until), 99);
        } finally {
            startSeeds = null;
        }
        return timesReached();
    }

    private int[] seedsFor(int[] stops, long[] times) {
        int[] seeds = new int[stops.length * 2];
        for (int i = 0; i < stops.length; i++) {
            seeds[i * 2] = stops[i];
            seeds[i * 2 + 1] = toPlannerTime(times[i]);
        }
        return seeds;
    }

    private long[] timesReached() {
        long[] times = new long[remaining.length];
        for (int stop = 0; stop < times.length; stop++) {
            int reached = Math.min(bestRide[stop], bestWalk[stop]);
            times[stop] = reached < INFINITY ? baseMidnight + reached : Long.MAX_VALUE;
        }
        return times;
    }

    /** Finds the latest time to be at each stop so as to reach a point by a time, or 0 if before {@code from}. */
    long[] latestTimes(double lat, double lon, long by, long from) {
        backward = true;
        Arrays.fill(egressSeconds, -1);
        remaining = new int[timetable.stopCount()];
        search(Timetable.toX(lon), Timetable.toY(lat), -toPlannerTime(by), 1 - toPlannerTime(from), 99);
        backward = false;
        long[] times = new long[remaining.length];
        for (int stop = 0; stop < times.length; stop++) {
            int reached = Math.min(bestRide[stop], bestWalk[stop]);
            times[stop] = reached < INFINITY ? baseMidnight - reached : 0;
        }
        return times;
    }

    /**
     * Finds the trip from a point to one of several stops that leaves as late as possible, where each
     * ride counts for some time. Returns null if none of them can be reached.
     *
     * @param goals when to be at each stop at the latest, with what speaks against it taken off
     * @param latest when to be at each stop at the latest
     * @param from the earliest departure
     */
    Trip latestTo(int[] stops, long[] goals, long[] latest, double lat, double lon, long from) {
        int x = Timetable.toX(lon);
        int y = Timetable.toY(lat);
        int[] seeds = new int[stops.length * 2];
        int start = INFINITY;
        for (int i = 0; i < stops.length; i++) {
            seeds[i * 2] = stops[i];
            seeds[i * 2 + 1] = -toPlannerTime(goals[i]);
            start = Math.min(start, seeds[i * 2 + 1]);
        }
        backward = true;
        setGoal(x, y, INFINITY, 0);
        Arrival best = null;
        int chosen = -1;
        startSeeds = seeds;
        try {
            for (Arrival hit : search(0, 0, start, 1 - toPlannerTime(from), 99)) {
                if (best == null
                        || hit.time + SMALL_CHANGE_COST * hit.rides < best.time + SMALL_CHANGE_COST * best.rides) {
                    best = hit;
                }
            }
            for (int ride = best == null ? -1 : best.rideLabel;
                    ride >= 0;
                    ride = walkRide.items[rideWalk.items[ride]]) {
                chosen = rideStop.items[ride];
                if (rideTrip.items[ride] < 0) {
                    break;
                }
            }
        } finally {
            startSeeds = null;
            backward = false;
        }
        if (best == null) {
            return null;
        }
        int leaveTime = -best.time;
        Trip trip;
        if (best.rides == 0) {
            int seconds = egressSeconds[chosen];
            trip = new Trip();
            trip.legs.add(walkLeg(
                    egressMetres(seconds), baseMidnight + leaveTime, baseMidnight + leaveTime + seconds, -1, chosen));
        } else {
            long arriveBy = 0;
            for (int i = 0; i < stops.length; i++) {
                arriveBy = stops[i] == chosen ? latest[i] : arriveBy;
            }
            trip = toStop(x, y, chosen, leaveTime, toPlannerTime(arriveBy), best.rides, false);
        }
        if (trip != null) {
            trip.aim = options.aim;
        }
        return trip;
    }

    /**
     * Finds the easiest way from any of several stops, each with its own time, to one of others that
     * there is a latest time for. Each ride counts for some time, and so does the walk if there is no
     * ride. Returns null if none of them can be reached.
     *
     * @param costs what speaks against each goal, in seconds
     */
    Trip easiestTo(int[] stops, long[] times, int[] goals, long[] latest, int[] costs) {
        backward = false;
        int[] seeds = seedsFor(stops, times);
        int limit = 0;
        for (long at : latest) {
            limit = Math.max(limit, toPlannerTime(at) + 1);
        }
        int best = INFINITY;
        int chosen = -1;
        Trip onFoot = null;
        int[] indexOf = new int[timetable.stopCount()];
        Arrays.fill(indexOf, -1);
        for (int i = 0; i < goals.length; i++) {
            indexOf[goals[i]] = i;
        }
        for (int k = 0; k < stops.length; k++) {
            walks.startAt(stops[k]);
            while (walks.next()) {
                int goal = indexOf[walks.stop];
                int walk = walkSeconds[walks.metres];
                if (goal >= 0 && times[k] + walk <= latest[goal] && costs[goal] + walk < best) {
                    best = costs[goal] + walk;
                    onFoot = new Trip();
                    onFoot.startStop = stops[k];
                    onFoot.startTime = times[k];
                    onFoot.legs.add(walkLeg(walks.metres, times[k], times[k] + walk, stops[k], walks.stop));
                }
            }
        }
        int chosenRides = 0;
        for (int rides = 1; rides <= MOST_RIDES_TO_MEET && rides * SMALL_CHANGE_COST < best; rides++) {
            Arrays.fill(egressSeconds, -1);
            remaining = new int[timetable.stopCount()];
            startSeeds = seeds;
            try {
                // A walk after the last ride takes another round.
                search(0, 0, -INFINITY, limit, rides + 1);
            } finally {
                startSeeds = null;
            }
            for (int i = 0; i < goals.length; i++) {
                int cost = costs[i] + rides * SMALL_CHANGE_COST;
                if (cost < best && Math.min(bestRide[goals[i]], bestWalk[goals[i]]) <= toPlannerTime(latest[i])) {
                    best = cost;
                    chosen = i;
                    chosenRides = rides;
                }
            }
        }
        Trip trip = onFoot;
        if (chosen >= 0) {
            startSeeds = seeds;
            try {
                trip = toStop(0, 0, goals[chosen], -INFINITY, toPlannerTime(latest[chosen]), chosenRides + 1, true);
            } finally {
                startSeeds = null;
            }
        }
        if (trip != null) {
            trip.aim = options.aim;
        }
        return trip;
    }

    /** The stops within walking distance of another stop, as pairs of stop and seconds. */
    IntList walksFrom(int stop) {
        IntList reached = new IntList(256);
        walks.startAt(stop);
        while (walks.next()) {
            reached.add(walks.stop);
            reached.add(walkSeconds[walks.metres]);
        }
        return reached;
    }

    /** Walks from the last ride to another stop instead. */
    void endAt(Trip trip, int stop, int seconds) {
        Trip.Leg last = trip.legs.get(trip.legs.size() - 1);
        trip.legs.set(
                trip.legs.size() - 1,
                walkLeg(egressMetres(seconds), last.from, last.from + seconds, last.fromStop, stop));
    }

    /** Like {@link #earliestBoarding}, but to a stop rather than a point. */
    private Trip toStop(int x, int y, int stop, int leaveTime, int arriveBy, int rides, boolean withFewestRides) {
        Arrays.fill(egressSeconds, -1);
        IntList around = walksFrom(stop);
        for (int i = 0; i < around.size; i += 2) {
            egressSeconds[around.items[i]] = around.items[i + 1];
        }
        boundSeeds = around.trim();
        try {
            remaining = lowerBounds(0, 0, false, INFINITY, 0);
        } finally {
            boundSeeds = null;
        }
        List<Arrival> hits = search(x, y, leaveTime, arriveBy + 1, rides);
        if (hits.isEmpty()) {
            return null;
        }
        Trip trip = buildTrip(hits.get(withFewestRides ? 0 : hits.size() - 1));
        trip.legs.get(trip.legs.size() - 1).toStop = stop;
        return trip;
    }

    private static boolean addTrip(List<Trip> trips, Trip trip) {
        for (int i = 0; i < trips.size(); i++) {
            if (trips.get(i).rideCount() > 0 && trips.get(i).sameRides(trip)) {
                if (!trips.get(i).fewerRides) {
                    return false;
                }
                trips.set(i, trip);
                return true;
            }
        }
        trips.add(trip);
        return true;
    }

    /**
     * Sorts the trips and removes slower ones with fewer rides that another trip beats outright.
     */
    private static List<Trip> sorted(List<Trip> all, boolean arriveBy) {
        List<Trip> kept = new ArrayList<>();
        for (Trip trip : all) {
            boolean beaten = false;
            if (trip.fewerRides) {
                for (Trip other : all) {
                    if (other != trip
                            && other.rideCount() > 0
                            && other.departure() >= trip.departure()
                            && other.arrival() <= trip.arrival()
                            && other.rideCount() <= trip.rideCount()) {
                        beaten = true;
                        break;
                    }
                }
            }
            if (!beaten) {
                kept.add(trip);
            }
        }
        Collections.sort(kept, (first, second) -> {
            int order = arriveBy
                    ? compareTimes(second.departure(), first.departure())
                    : compareTimes(first.arrival(), second.arrival());
            if (order == 0) {
                order = arriveBy
                        ? compareTimes(first.arrival(), second.arrival())
                        : compareTimes(second.departure(), first.departure());
            }
            return order != 0 ? order : first.rideCount() - second.rideCount();
        });
        return kept;
    }

    private static int compareTimes(long a, long b) {
        return a < b ? -1 : a > b ? 1 : 0;
    }

    /** The latest departure that still arrives in time, but not before {@code floor}. */
    private int latestDepartureTime(int x1, int y1, int x2, int y2, int arriveBy, int floor) {
        return latestDepartureTime(x1, y1, x2, y2, arriveBy, floor, 99);
    }

    private int latestDepartureTime(int x1, int y1, int x2, int y2, int arriveBy, int floor, int rounds) {
        backward = true;
        setGoal(x1, y1, x2, y2);
        boolean open = floor == Integer.MIN_VALUE / 2;
        List<Arrival> hits = search(x2, y2, -arriveBy, open ? INFINITY : -floor + 1, rounds);
        backward = false;
        if (hits.isEmpty()) {
            return open ? Integer.MIN_VALUE : floor;
        }
        return -hits.get(hits.size() - 1).time;
    }
}
