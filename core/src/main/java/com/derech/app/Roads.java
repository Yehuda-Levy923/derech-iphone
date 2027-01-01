package com.derech.app;

import java.util.Arrays;

/**
 * Driving times between stops, as estimated from the fastest scheduled bus on each stretch of road,
 * without traffic.
 */
final class Roads {
    static final int UNREACHABLE = 1 << 29;

    // The road network, as driven by buses.
    private static Timetable graphTimetable;
    // Start offsets, targets and seconds, then the same for the reversed graph.
    private static int[][] graph;

    private static synchronized int[][] graph(Timetable timetable) {
        if (graphTimetable == timetable) {
            return graph;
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
        int[][] built = new int[6][];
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
            built[direction * 3] = offsets;
            built[direction * 3 + 1] = target;
            built[direction * 3 + 2] = fastest;
        }
        graphTimetable = timetable;
        graph = built;
        return graph;
    }

    private static int sideStreetSeconds(int metres) {
        // About 30 km/h.
        return (int) (metres * 1.3 / 8) + 10;
    }

    /** The stops around a point, as pairs of stop and seconds. */
    private static IntList stopsAround(Timetable timetable, double[] point) {
        IntList near = new IntList(256);
        for (int radius = 1000; radius <= 8000 && near.size < 12; radius *= 2) {
            timetable.stopsWithin(Timetable.toX(point[1]), Timetable.toY(point[0]), radius, near);
        }
        for (int i = 1; i < near.size; i += 2) {
            near.items[i] = sideStreetSeconds(near.items[i]);
        }
        return near;
    }

    /** Driving times from a point to every stop, or from every stop to the point. */
    static int[] drives(Timetable timetable, double[] point, boolean toward) {
        int[] start = new int[timetable.stopCount() + 1];
        Arrays.fill(start, UNREACHABLE);
        start[start.length - 1] = 0;
        return drives(timetable, start, point, toward, 0);
    }

    /** Driving times from every stop to one of them. */
    static int[] drivesTo(Timetable timetable, int stop) {
        int[] start = new int[timetable.stopCount() + 1];
        Arrays.fill(start, UNREACHABLE);
        start[stop] = 0;
        return drives(timetable, start, null, true, 0);
    }

    /**
     * When a passenger can be at each stop who can get into the car at many places and stays in it for
     * a while.
     *
     * @param joinedAt when they can get in at each stop, in seconds, and last at the point
     * @param shortest how long they stay in the car at least
     */
    static int[] rides(Timetable timetable, int[] joinedAt, double[] point, int shortest) {
        return drives(timetable, joinedAt, point, false, shortest);
    }

    private static int[] drives(Timetable timetable, int[] start, double[] point, boolean toward, int shortest) {
        int[][] graph = graph(timetable);
        int[] starts = graph[toward ? 3 : 0];
        int[] to = graph[toward ? 4 : 1];
        int[] edgeSeconds = graph[toward ? 5 : 2];
        int n = timetable.stopCount();
        int[] seconds = new int[n];
        Arrays.fill(seconds, UNREACHABLE);
        // Someone who comes by later can still be the first to have been in the car for long enough,
        // but only if they got in earlier.
        int[] earliestJoined = new int[n];
        Arrays.fill(earliestJoined, UNREACHABLE);
        Queue queue = new Queue();
        for (int stop = 0; stop < n; stop++) {
            if (start[stop] < UNREACHABLE) {
                queue.push(start[stop], start[stop], stop);
            }
        }
        if (point != null && start[n] < UNREACHABLE) {
            IntList near = stopsAround(timetable, point);
            for (int k = 0; k < near.size; k += 2) {
                queue.push(start[n] + near.items[k + 1], start[n], near.items[k]);
            }
        }
        while (queue.size > 0) {
            long first = queue.pop();
            int stop = (int) (first & 0xffff);
            int joined = (int) (first >>> 16 & 0xffffff);
            int time = (int) (first >>> 40);
            if (seconds[stop] < UNREACHABLE || joined >= earliestJoined[stop]) {
                continue;
            }
            earliestJoined[stop] = joined;
            if (time - joined >= shortest) {
                seconds[stop] = time;
            }
            for (int edge = starts[stop]; edge < starts[stop + 1]; edge++) {
                if (seconds[to[edge]] == UNREACHABLE) {
                    queue.push(time + edgeSeconds[edge], joined, to[edge]);
                }
            }
            // Stops of other lines on the same road.
            for (int link = timetable.footStart[stop];
                    link < timetable.footStart[stop + 1] && timetable.footMetres[link] <= 250;
                    link++) {
                if (seconds[timetable.footStop[link]] == UNREACHABLE) {
                    queue.push(time + sideStreetSeconds(timetable.footMetres[link]), joined, timetable.footStop[link]);
                }
            }
        }
        return seconds;
    }

    /**
     * Rides with a driver who comes whenever the passenger does, as long as the driver's whole way isn't
     * too long. The last stop stands for a point. It also works from the end of the ride, with time
     * running backwards.
     */
    static final class SharedRides {
        /** When the passenger can be at each stop at the soonest, and how far the driver has driven then. */
        final int[] seconds;

        final int[] driven;

        /**
         * @param joinedAt when the passenger can get in at each stop, and last at {@code start}
         * @param drivenBefore how far the driver has driven then
         * @param left the driver's way from each stop, and last from {@code goal}
         * @param drive how long the drive between each stop and {@code goal} takes, and last from {@code start}
         * @param most how long the driver's whole way can be
         * @param shortest how long the passenger stays in the car at least
         */
        SharedRides(
                Timetable timetable,
                int[] joinedAt,
                int[] drivenBefore,
                double[] start,
                int[] left,
                double[] goal,
                int[] drive,
                int most,
                int shortest,
                boolean isBackward) {
            int[][] graph = graph(timetable);
            int[] starts = graph[isBackward ? 3 : 0];
            int[] to = graph[isBackward ? 4 : 1];
            int[] edgeSeconds = graph[isBackward ? 5 : 2];
            int n = timetable.stopCount();
            seconds = new int[n + 1];
            driven = new int[n + 1];
            Arrays.fill(seconds, UNREACHABLE);
            // A later arrival still counts if the driver's way to it is shorter than that of those who came
            // by sooner, or if they haven't been in the car for long enough.
            int[] shortestWay = new int[n];
            Arrays.fill(shortestWay, UNREACHABLE);
            // Who came by each stop too soon after getting in: the one before, where they got in, the
            // driver's way and the ride so far.
            int[] lastVisit = new int[n];
            Arrays.fill(lastVisit, -1);
            IntList visits = new IntList(1 << 14);
            int[] toGoal = new int[n];
            Arrays.fill(toGoal, UNREACHABLE);
            IntList near = stopsAround(timetable, goal);
            for (int i = 0; i < near.size; i += 2) {
                toGoal[near.items[i]] = near.items[i + 1];
            }
            Queue queue = new Queue();
            for (int stop = 0; stop < n; stop++) {
                if (joinedAt[stop] < UNREACHABLE) {
                    queue.push(joinedAt[stop], stop, stop);
                }
            }
            if (joinedAt[n] < UNREACHABLE) {
                near = stopsAround(timetable, start);
                for (int i = 0; i < near.size; i += 2) {
                    queue.push(joinedAt[n] + near.items[i + 1], n, near.items[i]);
                }
            }
            while (queue.size > 0) {
                long first = queue.pop();
                int stop = (int) (first & 0xffff);
                int joined = (int) (first >>> 16 & 0xffffff);
                int time = (int) (first >>> 40);
                int way = time - joinedAt[joined] + drivenBefore[joined];
                int ride = time - joinedAt[joined];
                boolean isNew = way + left[stop] <= most && way < shortestWay[stop];
                for (int visit = lastVisit[stop]; visit >= 0 && isNew; visit = visits.items[visit]) {
                    // Driving around to make the ride longer doesn't count.
                    isNew = visits.items[visit + 1] != joined
                            && (ride >= shortest || visits.items[visit + 2] > way || visits.items[visit + 3] < ride);
                }
                if (!isNew) {
                    continue;
                }
                if (ride >= shortest) {
                    shortestWay[stop] = way;
                    reach(stop, time, way);
                } else {
                    visits.add(lastVisit[stop]);
                    lastVisit[stop] = visits.size - 1;
                    visits.add(joined);
                    visits.add(way);
                    visits.add(ride);
                }
                int end = time + toGoal[stop];
                if (ride + toGoal[stop] >= shortest && drive[joined] >= shortest && way + toGoal[stop] + left[n] <= most) {
                    reach(n, end, way + toGoal[stop]);
                }
                for (int edge = starts[stop]; edge < starts[stop + 1]; edge++) {
                    queue.push(time + edgeSeconds[edge], joined, to[edge]);
                }
                // Stops of other lines on the same road.
                for (int link = timetable.footStart[stop];
                        link < timetable.footStart[stop + 1] && timetable.footMetres[link] <= 250;
                        link++) {
                    queue.push(
                            time + sideStreetSeconds(timetable.footMetres[link]), joined, timetable.footStop[link]);
                }
            }
        }

        private void reach(int stop, int time, int way) {
            if (time < seconds[stop]) {
                seconds[stop] = time;
                driven[stop] = way;
            }
        }
    }

    /** A heap of times, each with when or where the car was joined and the stop, which takes the earliest first. */
    private static final class Queue {
        private long[] heap = new long[1 << 12];
        int size;

        void push(int time, int joined, int stop) {
            if (size == heap.length) {
                heap = Arrays.copyOf(heap, size * 2);
            }
            long value = (long) time << 40 | (long) joined << 16 | stop;
            int index = size++;
            while (index > 0 && heap[(index - 1) / 2] > value) {
                heap[index] = heap[(index - 1) / 2];
                index = (index - 1) / 2;
            }
            heap[index] = value;
        }

        long pop() {
            long first = heap[0];
            long value = heap[--size];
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
            return first;
        }
    }

    /** The drive between a point and the one that the times are for. */
    static int secondsAt(Timetable timetable, int[] seconds, double[] point) {
        IntList near = stopsAround(timetable, point);
        int best = UNREACHABLE;
        for (int k = 0; k < near.size; k += 2) {
            best = Math.min(best, seconds[near.items[k]] + near.items[k + 1]);
        }
        return best;
    }
}
