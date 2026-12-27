package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds where to get out of a car so as to arrive soonest.
 *
 * <p>Driving times are estimated from the fastest scheduled bus on each stretch of road, without
 * traffic.
 */
final class LiftPlanner {
    // The road network, as driven by buses.
    private static Timetable roadsTimetable;
    // Start offsets, targets and seconds, then the same for the reversed graph.
    private static int[][] roadGraph;

    private static final int UNREACHABLE = 1 << 29;

    static final class DropOff {
        int stop;
        int driveSeconds;
        long arriveAtStop;
        int detourSeconds;
        long leaveAt;
        Trip trip;

        long arrive() {
            return trip.arrival();
        }
    }

    /** Margin before the first bus: 15% of the drive, between 5 and 15 minutes. */
    static int spareSeconds(int drive) {
        return Math.max(300, Math.min(900, drive * 15 / 100));
    }

    private static synchronized int[][] roadGraph(Timetable timetable) {
        if (roadsTimetable == timetable) {
            return roadGraph;
        }
        int n = timetable.stopCount();
        LongIntMap pairIds = new LongIntMap(80000);
        IntList fromStops = new IntList(80000);
        IntList toStops = new IntList(80000);
        IntList fewestSeconds = new IntList(80000);
        for (int line = 0; line < timetable.lineCount(); line++) {
            int pattern = timetable.linePattern[line];
            int patternOffset = timetable.patternStart[pattern];
            int length = timetable.patternLength(pattern);
            int lastTimes = -1;
            if (timetable.routeType[timetable.patternRoute[pattern]] != 3) {
                continue;
            }
            for (int trip = timetable.lineStart[line]; trip < timetable.lineStart[line + 1]; trip++) {
                int times = timetable.profileStart[timetable.tripProfile[trip]];
                if (times == lastTimes) {
                    continue;
                }
                lastTimes = times;
                for (int i = 0; i + 1 < length; i++) {
                    int fromStop = timetable.patternStop[patternOffset + i];
                    int toStop = timetable.patternStop[patternOffset + i + 1];
                    int seconds = timetable.profileArrival[times + i + 1] - timetable.profileDeparture[times + i];
                    // Rounded timetables can show no time between two stops, so cap the speed at about 100
                    // km/h.
                    seconds = Math.max(seconds, (int) (Math.hypot(
                                    timetable.stopX[fromStop] - timetable.stopX[toStop],
                                    timetable.stopY[fromStop] - timetable.stopY[toStop])
                            * 1.1
                            / 30));
                    long pair = (long) (fromStop + 1) << 32 | toStop;
                    int known = pairIds.get(pair);
                    if (known < 0) {
                        pairIds.put(pair, fromStops.size);
                        fromStops.add(fromStop);
                        toStops.add(toStop);
                        fewestSeconds.add(seconds);
                    } else if (seconds < fewestSeconds.items[known]) {
                        fewestSeconds.items[known] = seconds;
                    }
                }
            }
        }
        int[][] graph = new int[6][];
        for (int direction = 0; direction < 2; direction++) {
            IntList starts = direction == 0 ? fromStops : toStops;
            IntList ends = direction == 0 ? toStops : fromStops;
            int[] offsets = new int[n + 1];
            int[] target = new int[starts.size];
            int[] fastest = new int[starts.size];
            for (int i = 0; i < starts.size; i++) {
                offsets[starts.items[i] + 1]++;
            }
            for (int i = 0; i < n; i++) {
                offsets[i + 1] += offsets[i];
            }
            int[] fill = Arrays.copyOf(offsets, n);
            for (int i = 0; i < starts.size; i++) {
                int slot = fill[starts.items[i]]++;
                target[slot] = ends.items[i];
                fastest[slot] = fewestSeconds.items[i];
            }
            graph[direction * 3] = offsets;
            graph[direction * 3 + 1] = target;
            graph[direction * 3 + 2] = fastest;
        }
        roadsTimetable = timetable;
        roadGraph = graph;
        return graph;
    }

    private static int sideStreetSeconds(int metres) {
        // About 30 km/h.
        return (int) (metres * 1.3 / 8) + 10;
    }

    /** Driving time between a point and every stop. */
    static int[] driveSeconds(Timetable timetable, int x, int y, boolean toward) {
        int[][] graph = roadGraph(timetable);
        int[] starts = graph[toward ? 3 : 0];
        int[] to = graph[toward ? 4 : 1];
        int[] edgeSeconds = graph[toward ? 5 : 2];
        int[] seconds = new int[timetable.stopCount()];
        Arrays.fill(seconds, UNREACHABLE);
        long[] heap = new long[1 << 12];
        int size = 0;
        IntList near = new IntList(256);
        for (int radius = 1000; radius <= 8000 && near.size < 12; radius *= 2) {
            timetable.stopsWithin(x, y, radius, near);
        }
        for (int k = 0; k < near.size; k += 2) {
            int stop = near.items[k];
            int reached = sideStreetSeconds(near.items[k + 1]);
            if (reached < seconds[stop]) {
                seconds[stop] = reached;
                heap = ensureRoom(heap, size);
                heapPush(heap, size++, (long) reached << 20 | stop);
            }
        }
        while (size > 0) {
            long smallest = heap[0];
            heapPop(heap, --size);
            int stop = (int) (smallest & 0xfffff);
            int time = (int) (smallest >>> 20);
            if (time > seconds[stop]) {
                continue;
            }
            for (int edge = starts[stop]; edge < starts[stop + 1]; edge++) {
                int next = to[edge];
                int reached = time + edgeSeconds[edge];
                if (reached < seconds[next]) {
                    seconds[next] = reached;
                    heap = ensureRoom(heap, size);
                    heapPush(heap, size++, (long) reached << 20 | next);
                }
            }
            // Stops of other lines on the same road.
            for (int link = timetable.footStart[stop];
                    link < timetable.footStart[stop + 1] && timetable.footMetres[link] <= 250;
                    link++) {
                int next = timetable.footStop[link];
                int reached = time + sideStreetSeconds(timetable.footMetres[link]);
                if (reached < seconds[next]) {
                    seconds[next] = reached;
                    heap = ensureRoom(heap, size);
                    heapPush(heap, size++, (long) reached << 20 | next);
                }
            }
        }
        return seconds;
    }

    private static long[] ensureRoom(long[] heap, int size) {
        return size < heap.length ? heap : Arrays.copyOf(heap, size * 2);
    }

    private static void heapPush(long[] heap, int index, long value) {
        while (index > 0 && heap[(index - 1) / 2] > value) {
            heap[index] = heap[(index - 1) / 2];
            index = (index - 1) / 2;
        }
        heap[index] = value;
    }

    private static void heapPop(long[] heap, int size) {
        long value = heap[size];
        int index = 0;
        while (index * 2 + 1 < size) {
            int child = index * 2 + 1;
            if (child + 1 < size && heap[child + 1] < heap[child]) {
                child++;
            }
            if (heap[child] >= value) {
                break;
            }
            heap[index] = heap[child];
            index = child;
        }
        heap[index] = value;
    }

    static int wholeDriveSeconds(Timetable timetable, int[] seconds, int x, int y) {
        IntList near = new IntList(256);
        for (int radius = 1000; radius <= 8000 && near.size < 12; radius *= 2) {
            timetable.stopsWithin(x, y, radius, near);
        }
        int best = UNREACHABLE;
        for (int k = 0; k < near.size; k += 2) {
            best = Math.min(best, seconds[near.items[k]] + sideStreetSeconds(near.items[k + 1]));
        }
        return best;
    }

    /**
     * Up to three drop-off points, best first.
     *
     * <p>If {@code arriveBy} is false, {@code when} is the departure time and the soonest arrival
     * comes first. Otherwise it is the arrival time, and the latest departure comes first.
     *
     * @param detour seconds the driver is willing to add
     */
    static List<DropOff> dropOffs(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips live,
            double[] from,
            double[] driver,
            double[] to,
            long when,
            boolean arriveBy,
            long now,
            int detour) {
        List<DropOff> found = new ArrayList<>();
        int goalX = Timetable.toX(driver[1]);
        int goalY = Timetable.toY(driver[0]);
        int[] fromStart = driveSeconds(timetable, Timetable.toX(from[1]), Timetable.toY(from[0]), false);
        int[] toDriverGoal = driveSeconds(timetable, goalX, goalY, true);
        int directDrive = wholeDriveSeconds(timetable, fromStart, goalX, goalY);
        if (directDrive >= UNREACHABLE) {
            return found;
        }
        boolean[] excluded = new boolean[timetable.stopCount()];
        Planner planner = Planner.withUsualDelays(timetable, options, live, when);
        for (int round = 0; round < 3; round++) {
            IntList candidates = new IntList(1024);
            for (int i = 0; i < excluded.length; i++) {
                if (!excluded[i]
                        && timetable.isServed(i)
                        && fromStart[i] < UNREACHABLE
                        && fromStart[i] + toDriverGoal[i] <= directDrive + detour) {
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
            DropOff dropOff = new DropOff();
            dropOff.stop = trip.startStop;
            dropOff.leaveAt = leave;
            dropOff.driveSeconds = fromStart[dropOff.stop];
            dropOff.arriveAtStop = leave + dropOff.driveSeconds;
            dropOff.trip = trip;
            dropOff.detourSeconds = Math.max(0, fromStart[dropOff.stop] + toDriverGoal[dropOff.stop] - directDrive);
            if (!found.isEmpty()
                    && (arriveBy
                            ? dropOff.leaveAt < found.get(0).leaveAt - 2700
                            : dropOff.arrive() > found.get(0).arrive() + 2700)) {
                break;
            }
            found.add(dropOff);
            IntList near = new IntList(512);
            timetable.stopsWithin(timetable.stopX[dropOff.stop], timetable.stopY[dropOff.stop], 1500, near);
            for (int i = 0; i < near.size; i += 2) {
                excluded[near.items[i]] = true;
            }
        }
        return found;
    }
}
