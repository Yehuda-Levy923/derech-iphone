package com.derech.app;

import java.util.Arrays;

/**
 * Driving times between stops, as estimated from the fastest scheduled bus on each stretch of road,
 * without traffic.
 */
final class Roads {
    static final int UNREACHABLE = 1 << 29;

    // Smaller differences in the driver's way aren't worth following up.
    private static final int WAY_STEP = 30;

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
        Queue queue = new Queue();
        IntList near = stopsAround(timetable, point);
        for (int k = 0; k < near.size; k += 2) {
            queue.push(near.items[k + 1], near.items[k]);
        }
        return drives(timetable, queue, toward);
    }

    /** Driving times from every stop to one of them. */
    static int[] drivesTo(Timetable timetable, int stop) {
        Queue queue = new Queue();
        queue.push(0, stop);
        return drives(timetable, queue, true);
    }

    private static int[] drives(Timetable timetable, Queue queue, boolean toward) {
        int[][] graph = graph(timetable);
        int[] starts = graph[toward ? 3 : 0];
        int[] to = graph[toward ? 4 : 1];
        int[] edgeSeconds = graph[toward ? 5 : 2];
        int[] seconds = new int[timetable.stopCount()];
        Arrays.fill(seconds, UNREACHABLE);
        while (queue.size > 0) {
            long first = queue.pop();
            int stop = (int) first;
            int time = (int) (first >>> 32);
            if (seconds[stop] < UNREACHABLE) {
                continue;
            }
            seconds[stop] = time;
            for (int edge = starts[stop]; edge < starts[stop + 1]; edge++) {
                queue.push(time + edgeSeconds[edge], to[edge]);
            }
            // Stops of other lines on the same road.
            for (int link = timetable.footStart[stop]; isSameRoad(timetable, stop, link); link++) {
                queue.push(time + sideStreetSeconds(timetable.footMetres[link]), timetable.footStop[link]);
            }
        }
        return seconds;
    }

    private static boolean isSameRoad(Timetable timetable, int stop, int link) {
        return link < timetable.footStart[stop + 1] && timetable.footMetres[link] <= 250;
    }

    /**
     * When a passenger can be at each stop who can get into the car at many places, while the driver's
     * whole way is limited. Backwards, it starts at where they get out.
     *
     * @param joinedAt when they can get in at each stop, in seconds, and last at the point
     * @param wayThere how far the driver has come until each of these
     * @param wayOn how far the driver has to go on from each stop
     * @param longestWay the limit for the two and the ride between them
     * @param along how far along the driver's way each stop is, and last the point
     * @param shortest how far along it they have to come at least
     */
    static int[] rides(
            Timetable timetable,
            int[] joinedAt,
            int[] wayThere,
            double[] point,
            boolean toward,
            int[] wayOn,
            int longestWay,
            int[] along,
            int shortest) {
        int[][] graph = graph(timetable);
        int[] starts = graph[toward ? 3 : 0];
        int[] to = graph[toward ? 4 : 1];
        int[] edgeSeconds = graph[toward ? 5 : 2];
        int n = timetable.stopCount();
        Passengers passengers = new Passengers(wayOn, longestWay, along, shortest);
        for (int stop = 0; stop < n; stop++) {
            if (joinedAt[stop] < UNREACHABLE) {
                passengers.offer(stop, joinedAt[stop], along[stop], wayThere[stop]);
            }
        }
        if (joinedAt[n] < UNREACHABLE) {
            IntList near = stopsAround(timetable, point);
            for (int k = 0; k < near.size; k += 2) {
                int drive = near.items[k + 1];
                passengers.offer(near.items[k], joinedAt[n] + drive, along[n], wayThere[n] + drive);
            }
        }
        while (passengers.queue.size > 0) {
            int label = (int) passengers.queue.pop();
            int time = passengers.time.items[label];
            int stop = passengers.stop.items[label];
            if (!passengers.accept(label)) {
                continue;
            }
            int start = passengers.start.items[label];
            int way = passengers.way.items[label];
            for (int edge = starts[stop]; edge < starts[stop + 1]; edge++) {
                passengers.offer(to[edge], time + edgeSeconds[edge], start, way + edgeSeconds[edge]);
            }
            for (int link = timetable.footStart[stop]; isSameRoad(timetable, stop, link); link++) {
                int drive = sideStreetSeconds(timetable.footMetres[link]);
                passengers.offer(timetable.footStop[link], time + drive, start, way + drive);
            }
        }
        return passengers.seconds;
    }

    /**
     * The passengers that can be at each stop, by time. One who comes by later still counts if the
     * driver has come a shorter way, or if this one got in earlier along it.
     */
    private static final class Passengers {
        final Queue queue = new Queue();
        final IntList stop = new IntList(1 << 12);
        final IntList time = new IntList(1 << 12);
        // How far along the way they got in.
        final IntList start = new IntList(1 << 12);
        final IntList way = new IntList(1 << 12);
        final int[] seconds;
        // The last one accepted at each stop, and the one before each.
        private final int[] last;
        private final IntList previous = new IntList(1 << 12);
        private final int[] wayOn;
        private final int longestWay;
        private final int[] along;
        private final int shortest;

        Passengers(int[] wayOn, int longestWay, int[] along, int shortest) {
            this.wayOn = wayOn;
            this.longestWay = longestWay;
            this.along = along;
            this.shortest = shortest;
            seconds = new int[wayOn.length];
            last = new int[wayOn.length];
            Arrays.fill(seconds, UNREACHABLE);
            Arrays.fill(last, -1);
        }

        void offer(int at, int reachedAt, int startedAt, int wayThere) {
            if (wayThere + wayOn[at] <= longestWay && !isBeaten(at, startedAt, wayThere)) {
                queue.push(reachedAt, stop.size);
                stop.add(at);
                time.add(reachedAt);
                start.add(startedAt);
                way.add(wayThere);
                previous.add(-1);
            }
        }

        boolean accept(int label) {
            int at = stop.items[label];
            if (isBeaten(at, start.items[label], way.items[label])) {
                return false;
            }
            previous.items[label] = last[at];
            last[at] = label;
            if (seconds[at] == UNREACHABLE && along[at] - start.items[label] >= shortest) {
                seconds[at] = time.items[label];
            }
            return true;
        }

        private boolean isBeaten(int at, int startedAt, int wayThere) {
            for (int label = last[at]; label >= 0; label = previous.items[label]) {
                if (way.items[label] / WAY_STEP <= wayThere / WAY_STEP
                        && (start.items[label] <= startedAt || along[at] - start.items[label] >= shortest)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** A heap of numbers with the time each is for, which takes the earliest first. */
    private static final class Queue {
        private long[] heap = new long[1 << 12];
        int size;

        void push(int time, int number) {
            if (size == heap.length) {
                heap = Arrays.copyOf(heap, size * 2);
            }
            long value = (long) time << 32 | number;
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
