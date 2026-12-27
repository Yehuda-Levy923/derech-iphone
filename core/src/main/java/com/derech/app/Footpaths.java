package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Walking routes between pairs of stops, from FOSSGIS's OpenStreetMap routing server. The page does
 * the requests, for stops only and never for the user's location. Until a route is known, walks use
 * a straight-line estimate.
 */
final class Footpaths {
    static final int MAX_KEPT = 3000;
    static final int KEEP_DAYS = 180;
    static final int MIN_METRES = 40;
    private static final int MAGIC = 0x50415448;

    private static final Map<Long, Path> PATHS = new HashMap<>();

    static final class Path {
        int metres;
        int[] points;
        int fetchedDay;
    }

    private static long key(int stop, int other) {
        return (long) Math.min(stop, other) << 32 | Math.max(stop, other);
    }

    static void load(byte[] stored) {
        PATHS.clear();
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored));
            if (in.readInt() != MAGIC) {
                return;
            }
            for (int remaining = in.readInt(); remaining > 0; remaining--) {
                long pair = in.readLong();
                Path path = new Path();
                path.metres = in.readInt();
                path.fetchedDay = in.readInt();
                path.points = new int[in.readUnsignedShort()];
                for (int i = 0; i < path.points.length; i++) {
                    path.points[i] = i < 2 ? in.readInt() : path.points[i - 2] + in.readShort();
                }
                PATHS.put(pair, path);
            }
        } catch (IOException e) {
            PATHS.clear();
        }
    }

    static byte[] save() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        output.writeInt(PATHS.size());
        for (Map.Entry<Long, Path> entry : PATHS.entrySet()) {
            Path path = entry.getValue();
            output.writeLong(entry.getKey());
            output.writeInt(path.metres);
            output.writeInt(path.fetchedDay);
            output.writeShort(path.points.length);
            for (int i = 0; i < path.points.length; i++) {
                if (i < 2) {
                    output.writeInt(path.points[i]);
                } else {
                    output.writeShort(path.points[i] - path.points[i - 2]);
                }
            }
        }
        output.flush();
        return bytes.toByteArray();
    }

    /** Returns null if the path isn't known. */
    static Path get(Timetable timetable, int stop, int other) {
        return stop < 0 || other < 0 ? null : PATHS.get(key(timetable.stopCode[stop], timetable.stopCode[other]));
    }

    /** The path from one stop to another, or null. */
    static int[] pointsBetween(Timetable timetable, int stop, int other) {
        Path path = get(timetable, stop, other);
        if (path == null || path.points.length < 4) {
            return null;
        }
        if (timetable.stopCode[stop] <= timetable.stopCode[other]) {
            return path.points;
        }
        int[] reversed = new int[path.points.length];
        for (int i = 0; i < reversed.length; i += 2) {
            reversed[i] = path.points[reversed.length - 2 - i];
            reversed[i + 1] = path.points[reversed.length - 1 - i];
        }
        return reversed;
    }

    private static int straightMetres(Timetable timetable, int stop, int other) {
        return (int) Math.hypot(
                timetable.stopX[stop] - timetable.stopX[other], timetable.stopY[stop] - timetable.stopY[other]);
    }

    /** The unknown walks on these trips, as pairs of stops with the lower stop code first. */
    static List<int[]> unknownWalks(Timetable timetable, List<Trip> trips, int limit) {
        List<int[]> pairs = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int today = (int) (System.currentTimeMillis() / 86400000L);
        for (Trip trip : trips) {
            for (Trip.Leg leg : trip.legs) {
                if (!leg.walk
                        || leg.fromStop < 0
                        || leg.toStop < 0
                        || timetable.stopCode[leg.fromStop] == timetable.stopCode[leg.toStop]
                        || straightMetres(timetable, leg.fromStop, leg.toStop) < MIN_METRES) {
                    continue;
                }
                Path path = get(timetable, leg.fromStop, leg.toStop);
                if (path != null && today - path.fetchedDay < KEEP_DAYS) {
                    continue;
                }
                boolean inOrder = timetable.stopCode[leg.fromStop] <= timetable.stopCode[leg.toStop];
                int lower = inOrder ? leg.fromStop : leg.toStop;
                int higher = inOrder ? leg.toStop : leg.fromStop;
                if (pairs.size() < limit && seen.add(key(timetable.stopCode[lower], timetable.stopCode[higher]))) {
                    pairs.add(new int[] {lower, higher});
                }
            }
        }
        return pairs;
    }

    /** Stores the server's answer for a pair of stops, or that there is no path if it is empty. */
    static void add(Timetable timetable, int lower, int higher, byte[] answer) throws IOException {
        Path path = answer.length == 0 ? null : parse(answer, straightMetres(timetable, lower, higher));
        if (path == null) {
            path = new Path();
            path.metres = -1;
            path.points = new int[0];
        }
        path.fetchedDay = (int) (System.currentTimeMillis() / 86400000L);
        if (PATHS.size() >= MAX_KEPT) {
            long oldest = 0;
            int oldestDay = Integer.MAX_VALUE;
            for (Map.Entry<Long, Path> entry : PATHS.entrySet()) {
                if (entry.getValue().fetchedDay < oldestDay) {
                    oldestDay = entry.getValue().fetchedDay;
                    oldest = entry.getKey();
                }
            }
            PATHS.remove(oldest);
        }
        PATHS.put(key(timetable.stopCode[lower], timetable.stopCode[higher]), path);
    }

    /** Returns null if there is no path, or if it starts or ends too far from the stops. */
    static Path parse(byte[] json, int straight) throws IOException {
        Object answer = new JsonReader(new ByteArrayInputStream(json)).value();
        String code = JsonReader.string(answer, "code");
        if ("NoRoute".equals(code) || "NoSegment".equals(code)) {
            return null;
        }
        if (!"Ok".equals(code)) {
            throw new IOException("the walking server said " + code);
        }
        Object route = first(JsonReader.path(answer, "routes"));
        Object waypoints = JsonReader.path(answer, "waypoints");
        if (route == null || !(waypoints instanceof List) || ((List<?>) waypoints).size() < 2) {
            throw new IOException("not a route");
        }
        double fromSnap = JsonReader.decimal(((List<?>) waypoints).get(0), 0, "distance");
        double toSnap = JsonReader.decimal(((List<?>) waypoints).get(1), 0, "distance");
        double distance = JsonReader.decimal(route, -1, "distance");
        if (distance < 0) {
            throw new IOException("not a route");
        }
        if (fromSnap > 120 || toSnap > 120) {
            return null;
        }
        Path path = new Path();
        path.metres = (int) Math.round(Math.max(straight, distance + fromSnap + toSnap));
        if (path.metres > 20000) {
            return null;
        }
        path.points = decodePolyline(JsonReader.string(route, "geometry"));
        return path;
    }

    private static Object first(Object list) {
        return list instanceof List && !((List<?>) list).isEmpty() ? ((List<?>) list).get(0) : null;
    }

    /** Decodes Google's polyline format with five decimals. */
    static int[] decodePolyline(String encoded) {
        IntList out = new IntList(64);
        if (encoded == null) {
            return new int[0];
        }
        int lat = 0;
        int lo = 0;
        int at = 0;
        while (at < encoded.length() && out.size < 8000) {
            for (int k = 0; k < 2; k++) {
                int value = 0;
                int shift = 0;
                int chunk = 32;
                while (chunk >= 32 && at < encoded.length()) {
                    chunk = encoded.charAt(at++) - 63;
                    value |= (chunk & 31) << shift;
                    shift += 5;
                }
                value = (value >>> 1) ^ -(value & 1);
                if (k == 0) {
                    lat += value;
                } else {
                    lo += value;
                }
            }
            int points = out.size;
            if (points > 0
                    && (Math.abs(lat * 10 - out.items[points - 2]) > 32000
                            || Math.abs(lo * 10 - out.items[points - 1]) > 32000)) {
                return new int[0];
            }
            out.add(lat * 10);
            out.add(lo * 10);
        }
        return out.trim();
    }

    /** Replaces the estimated walks that searches use with known paths. */
    static void apply(Timetable timetable) {
        Map<Long, Path> all = PATHS;
        if (all.isEmpty()) {
            return;
        }
        Map<Integer, List<Integer>> at = new HashMap<>();
        Set<Integer> codes = new HashSet<>();
        for (long pair : all.keySet()) {
            codes.add((int) (pair >> 32));
            codes.add((int) pair);
        }
        for (int stop = 0; stop < timetable.stopCount(); stop++) {
            if (codes.contains(timetable.stopCode[stop])) {
                List<Integer> list = at.get(timetable.stopCode[stop]);
                if (list == null) {
                    at.put(timetable.stopCode[stop], list = new ArrayList<>());
                }
                list.add(stop);
            }
        }
        Map<Long, Integer> known = new HashMap<>();
        for (Map.Entry<Long, Path> entry : all.entrySet()) {
            List<Integer> stopsA = at.get((int) (entry.getKey() >> 32));
            List<Integer> stopsB = at.get((int) (long) entry.getKey());
            if (entry.getValue().metres < 0 || stopsA == null || stopsB == null) {
                continue;
            }
            // Searches work in straight-line metres.
            int metres = (int) Math.min(65535, Math.round(entry.getValue().metres / Planner.DETOUR));
            for (int from : stopsA) {
                for (int to : stopsB) {
                    known.put((long) from << 32 | to, metres);
                    known.put((long) to << 32 | from, metres);
                }
            }
        }
        timetable.useFootpaths(known);
    }

    /** Updates the walks on an already planned trip with their real length. */
    static void applyToTrip(Timetable timetable, Planner.Options options, Trip trip) {
        for (int i = 0; i < trip.legs.size(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            Path path = leg.walk ? get(timetable, leg.fromStop, leg.toStop) : null;
            if (path == null || path.metres < 0) {
                continue;
            }
            leg.metres = path.metres;
            leg.to = leg.from + (long) (path.metres / options.speed);
        }
    }
}
