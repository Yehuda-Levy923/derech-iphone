package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How far each stop around a place is on foot. Searches use this for the walk to the first stop and from
 * the last one. A place is asked about once and kept on the phone. Where nothing is known, walks are
 * a guess from the straight line. The page does the requests, see {@link Round}.
 */
final class DoorWalks {
    static final int UNKNOWN = -1;

    // A location moves by about this much while standing still.
    private static final int SAME_PLACE_METRES = 40;
    // Farther than this from any path on the map, the server's answer says little.
    private static final int MOST_OFF_ROAD = 120;
    private static final int LONGEST_WALK = 20000;
    private static final int MOST_KEPT = 40;
    private static final int MOST_REQUESTS = 4;
    private static final int FILE_MARK = 0x444f4f52;
    private static final DoorWalks[] NONE = {};

    // Newest first. Never changed in place, so a search can keep using the one it started with.
    private static DoorWalks[] known = NONE;
    // How many places fit in one request.
    private static int mostPoints = 100;

    private final double lat;
    private final double lon;
    private final int x;
    private final int y;
    // How far out all stops were asked about, in metres.
    private int radius;
    private int day;
    private final Map<Integer, Integer> metresByStop = new HashMap<>();
    // Latitude, longitude and metres of other places within walking distance.
    private final List<double[]> places = new ArrayList<>();

    private DoorWalks(double lat, double lon) {
        this.lat = lat;
        this.lon = lon;
        x = Timetable.toX(lon);
        y = Timetable.toY(lat);
        day = today();
    }

    private DoorWalks copy() {
        DoorWalks copy = new DoorWalks(lat, lon);
        copy.radius = radius;
        copy.day = day;
        copy.metresByStop.putAll(metresByStop);
        copy.places.addAll(places);
        return copy;
    }

    /** The places whose walks are known. */
    static DoorWalks[] known() {
        return known;
    }

    /** Returns the known walks from a point, or null. */
    static DoorWalks around(DoorWalks[] known, int x, int y) {
        DoorWalks closest = null;
        double least = SAME_PLACE_METRES;
        for (DoorWalks door : known) {
            double distance = Math.hypot(door.x - x, door.y - y);
            if (distance <= least && (closest == null || distance < least)) {
                least = distance;
                closest = door;
            }
        }
        return closest;
    }

    static DoorWalks around(double[] place) {
        return place == null ? null : around(known, Timetable.toX(place[1]), Timetable.toY(place[0]));
    }

    /** The walk to a stop in metres, or {@link #UNKNOWN}. */
    int metresTo(int stopCode) {
        Integer metres = metresByStop.get(stopCode);
        return metres == null ? UNKNOWN : metres;
    }

    private double[] placeAt(int otherX, int otherY) {
        for (double[] place : places) {
            if (Math.hypot(Timetable.toX(place[1]) - otherX, Timetable.toY(place[0]) - otherY) <= SAME_PLACE_METRES) {
                return place;
            }
        }
        return null;
    }

    /** The walk between two places in metres, or {@link #UNKNOWN}. */
    static int metresBetween(DoorWalks[] known, int x1, int y1, int x2, int y2) {
        DoorWalks first = around(known, x1, y1);
        double[] found = first == null ? null : first.placeAt(x2, y2);
        if (found == null) {
            DoorWalks second = around(known, x2, y2);
            found = second == null ? null : second.placeAt(x1, y1);
        }
        return found == null ? UNKNOWN : (int) found[2];
    }

    /** Remembers one walk, such as from the directions for a trip. */
    static void learn(double[] place, int stopCode, int metres) {
        DoorWalks door = around(place);
        DoorWalks changed = door == null ? new DoorWalks(place[0], place[1]) : door.copy();
        changed.metresByStop.put(stopCode, metres);
        keep(changed);
    }

    private static int today() {
        return (int) (System.currentTimeMillis() / 86400000L);
    }

    private static void keep(DoorWalks door) {
        List<DoorWalks> kept = new ArrayList<>();
        kept.add(door);
        for (DoorWalks other : known) {
            boolean isSame = Math.hypot(other.x - door.x, other.y - door.y) <= SAME_PLACE_METRES;
            if (!isSame && kept.size() < MOST_KEPT) {
                kept.add(other);
            }
        }
        known = kept.toArray(NONE);
    }

    /** The requests that are left to make about a few places, the closest stops first. */
    static final class Round {
        private final Timetable timetable;
        private final List<Part> parts = new ArrayList<>();
        private Part part;
        private int asking;

        private final class Part {
            DoorWalks door;
            final int radius;
            // Places in walking distance, then stops.
            final List<double[]> places = new ArrayList<>();
            final List<Integer> stops = new ArrayList<>();
            // The platforms of a station can all be in one spot, so only the first is asked about.
            final Map<Long, List<Integer>> stopsBySpot = new HashMap<>();
            int requests;

            Part(double[] place, int radius) {
                this.radius = radius;
                DoorWalks before = around(place);
                boolean isRecent = before != null && today() - before.day < Footpaths.KEEP_DAYS;
                door = isRecent ? before : new DoorWalks(place[0], place[1]);
                if (door.radius >= radius) {
                    return;
                }
                IntList near = new IntList(256);
                timetable.stopsWithin(door.x, door.y, radius, near);
                List<Long> closestFirst = new ArrayList<>();
                for (int i = 0; i < near.size; i += 2) {
                    int stop = near.items[i];
                    if (timetable.isServed(stop) && door.metresTo(timetable.stopCode[stop]) == UNKNOWN) {
                        closestFirst.add((long) near.items[i + 1] << 32 | stop);
                    }
                }
                Collections.sort(closestFirst);
                for (long stop : closestFirst) {
                    List<Integer> sameSpot = stopsBySpot.computeIfAbsent(spotOf((int) stop), key -> new ArrayList<>());
                    if (sameSpot.isEmpty()) {
                        stops.add((int) stop);
                    }
                    sameSpot.add((int) stop);
                }
            }

            boolean isDone() {
                return requests == MOST_REQUESTS || places.isEmpty() && stops.isEmpty();
            }
        }

        private long spotOf(int stop) {
            return (long) timetable.stopLat[stop] << 32 | timetable.stopLon[stop];
        }

        Round(Timetable timetable, int radius, List<double[]> around) {
            this.timetable = timetable;
            for (double[] place : around) {
                Part added = new Part(place, radius);
                for (Part other : parts) {
                    int metres = (int) Math.hypot(other.door.x - added.door.x, other.door.y - added.door.y);
                    // Measured once, as walking is the same both ways.
                    if (metres <= Planner.MOST_WALKING
                            && added.door.placeAt(other.door.x, other.door.y) == null
                            && other.door.placeAt(added.door.x, added.door.y) == null) {
                        other.places.add(new double[] {added.door.lat, added.door.lon});
                    }
                }
                parts.add(added);
            }
        }

        /** The place to ask about, and then those to measure the walks to. Null when everything is known. */
        List<double[]> next() {
            part = null;
            for (Part other : parts) {
                if (!other.isDone() && (part == null || other.requests < part.requests)) {
                    part = other;
                }
            }
            if (part == null) {
                return null;
            }
            part.requests++;
            asking = Math.min(mostPoints - 1, part.places.size() + part.stops.size());
            List<double[]> points = new ArrayList<>();
            points.add(new double[] {part.door.lat, part.door.lon});
            points.addAll(targets());
            return points;
        }

        private List<double[]> targets() {
            List<double[]> targets = new ArrayList<>(part.places);
            for (int stop : part.stops.subList(0, asking - part.places.size())) {
                targets.add(new double[] {timetable.stopLat[stop] / 1e6, timetable.stopLon[stop] / 1e6});
            }
            return targets;
        }

        /** Takes in the answer to the last request. */
        void take(byte[] answer) throws IOException {
            List<double[]> targets = targets();
            int[] metres = parse(answer, new double[] {part.door.lat, part.door.lon}, targets);
            DoorWalks changed = part.door.copy();
            int others = part.places.size();
            for (int i = 0; i < metres.length; i++) {
                if (i < others) {
                    changed.places.add(new double[] {targets.get(i)[0], targets.get(i)[1], metres[i]});
                } else if (metres[i] != UNKNOWN) {
                    for (int stop : part.stopsBySpot.get(spotOf(part.stops.get(i - others)))) {
                        changed.metresByStop.put(timetable.stopCode[stop], metres[i]);
                    }
                }
            }
            part.places.clear();
            part.stops.subList(0, asking - others).clear();
            if (part.isDone()) {
                changed.radius = Math.max(changed.radius, part.radius);
            }
            part.door = changed;
            keep(changed);
        }

        /** The server couldn't answer the last request, so this asks for less. Answers whether that can help. */
        boolean askForLess() {
            if (asking < 25) {
                return false;
            }
            mostPoints = (asking + 1) / 2;
            part.requests--;
            return true;
        }
    }

    /** Reads the walks from a place to each target in metres, or {@link #UNKNOWN}. */
    static int[] parse(byte[] json, double[] from, List<double[]> targets) throws IOException {
        Object answer = new JsonReader(new ByteArrayInputStream(json)).value();
        Object row = item(JsonReader.path(answer, "distances"), 0);
        Object source = item(JsonReader.path(answer, "sources"), 0);
        Object destinations = JsonReader.path(answer, "destinations");
        int count = targets.size() + 1;
        if (!"Ok".equals(JsonReader.string(answer, "code")) || size(row) != count || size(destinations) != count) {
            throw new IOException("not a table of walks");
        }
        int[] metres = new int[targets.size()];
        Arrays.fill(metres, UNKNOWN);
        // The server measures from the closest path, so add the way to it.
        double toPath = JsonReader.decimal(source, 0, "distance");
        for (int i = 0; i < metres.length && toPath <= MOST_OFF_ROAD; i++) {
            double fromPath = JsonReader.decimal(item(destinations, i + 1), 0, "distance");
            double length = JsonReader.decimal(item(row, i + 1), -1);
            double total = toPath + length + fromPath;
            if (length >= 0 && fromPath <= MOST_OFF_ROAD && total <= LONGEST_WALK) {
                metres[i] = (int) Math.round(Math.max(total, RideGuide.metresBetween(from, targets.get(i))));
            }
        }
        return metres;
    }

    private static int size(Object list) {
        return list instanceof List ? ((List<?>) list).size() : 0;
    }

    private static Object item(Object list, int index) {
        return index < size(list) ? ((List<?>) list).get(index) : null;
    }

    /** Reads what {@link #save} wrote. Nothing at all forgets every place. */
    static void load(byte[] stored) {
        known = NONE;
        List<DoorWalks> read = new ArrayList<>();
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored));
            if (stored.length == 0 || in.readInt() != FILE_MARK) {
                return;
            }
            for (int remaining = in.readInt(); remaining > 0; remaining--) {
                DoorWalks door = new DoorWalks(in.readDouble(), in.readDouble());
                door.radius = in.readInt();
                door.day = in.readInt();
                for (int stops = in.readInt(); stops > 0; stops--) {
                    door.metresByStop.put(in.readInt(), in.readInt());
                }
                for (int places = in.readInt(); places > 0; places--) {
                    door.places.add(new double[] {in.readDouble(), in.readDouble(), in.readInt()});
                }
                read.add(door);
            }
            known = read.toArray(NONE);
        } catch (IOException e) {
            // They are asked for again.
        }
    }

    static byte[] save() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(FILE_MARK);
        out.writeInt(known.length);
        for (DoorWalks door : known) {
            out.writeDouble(door.lat);
            out.writeDouble(door.lon);
            out.writeInt(door.radius);
            out.writeInt(door.day);
            out.writeInt(door.metresByStop.size());
            for (Map.Entry<Integer, Integer> entry : door.metresByStop.entrySet()) {
                out.writeInt(entry.getKey());
                out.writeInt(entry.getValue());
            }
            out.writeInt(door.places.size());
            for (double[] place : door.places) {
                out.writeDouble(place[0]);
                out.writeDouble(place[1]);
                out.writeInt((int) place[2]);
            }
        }
        out.flush();
        return bytes.toByteArray();
    }
}
