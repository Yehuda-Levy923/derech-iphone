package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Calendar;
import java.util.HashSet;

/**
 * Typical delays per route, kind of day, hour and third of the route, learned from the live feed.
 * Only running averages are kept, so it takes a few megabytes for the whole country.
 */
final class UsualDelays {
    static final int MAX_ENTRIES = 300000; // about 2.7 MB
    private static final int MAGIC = 0x44525531;
    private static final int MAX_SAMPLES = 40;
    private static final int MAX_DELAY = 3600;

    private int[] keys = new int[1 << 14];
    private short[] means = new short[1 << 14];
    private short[] spreads = new short[1 << 14];
    private byte[] samples = new byte[1 << 14];
    int size;
    boolean changed;
    long observationCount;

    static final class Stat {
        int mean;
        int spread;
        int samples;
    }

    static int dayKind(int day) {
        int weekday = IsraelTime.weekday(day);
        return weekday == 6 ? 2 : weekday == 5 ? 1 : 0;
    }

    static int routePart(int at, int stops) {
        return Math.max(0, Math.min(2, at * 3 / Math.max(1, stops)));
    }

    private static int key(int route, int kind, int hour, int part) {
        return route * 216 + kind * 72 + hour * 3 + part + 1;
    }

    private int slotOf(int key) {
        int mask = keys.length - 1;
        int slot = (int) (key * 0x9E3779B1L >>> 7) & mask;
        while (keys[slot] != 0 && keys[slot] != key) {
            slot = (slot + 1) & mask;
        }
        return slot;
    }

    synchronized void add(int route, int kind, int hour, int part, int late) {
        if (route < 0 || route > 9000000) {
            return;
        }
        late = Math.max(-MAX_DELAY, Math.min(MAX_DELAY, late));
        int key = key(route, kind, hour, part);
        int slot = slotOf(key);
        if (keys[slot] == 0) {
            if (size >= MAX_ENTRIES) {
                return;
            }
            if (size * 2 >= keys.length) {
                grow();
                slot = slotOf(key);
            }
            keys[slot] = key;
            means[slot] = (short) (late * 8);
            spreads[slot] = 0;
            samples[slot] = 1;
            size++;
            changed = true;
            return;
        }
        int weight = Math.min(MAX_SAMPLES, samples[slot] + 1);
        int difference = late * 8 - means[slot];
        means[slot] += difference / weight;
        spreads[slot] += (Math.min(32000, Math.abs(difference)) - spreads[slot]) / weight;
        samples[slot] = (byte) weight;
        changed = true;
    }

    private void grow() {
        int[] oldKeys = keys;
        short[] oldMeans = means;
        short[] oldSpreads = spreads;
        byte[] oldSamples = samples;
        int capacity = oldKeys.length * 2;
        keys = new int[capacity];
        means = new short[capacity];
        spreads = new short[capacity];
        samples = new byte[capacity];
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != 0) {
                int slot = slotOf(oldKeys[i]);
                keys[slot] = oldKeys[i];
                means[slot] = oldMeans[i];
                spreads[slot] = oldSpreads[i];
                samples[slot] = oldSamples[i];
            }
        }
    }

    void learn(Timetable timetable, LiveFeed feed) {
        int hour = IsraelTime.calendar(feed.snapshotAt).get(Calendar.HOUR_OF_DAY);
        for (LiveFeed.Bus bus : feed.buses) {
            if (bus.line >= 0 && bus.passed >= 0) {
                add(
                        bus.routeNumber,
                        dayKind(bus.day),
                        hour,
                        routePart(bus.passed, timetable.patternLength(timetable.linePattern[bus.line])),
                        bus.delay);
            }
        }
        observationCount++;
    }

    /** Returns null until there is enough data. Neighbouring hours are included if needed. */
    synchronized Stat get(Timetable timetable, int line, int trip, int day, int at) {
        int pat = timetable.linePattern[line];
        int hour = timetable.departure(trip, at) / 3600;
        int route = timetable.routeNumber[timetable.routeOf(line)];
        int part = routePart(at, timetable.patternLength(pat));
        long sum = 0;
        long dev = 0;
        int count = 0;
        // The same hour first, then the hours around it, then other parts of the route.
        for (int step = 0; step < 9 && (count < 5 || step % 3 != 0 && count < 8); step++) {
            int hourOffset = step % 3 == 0 ? 0 : step % 3 == 1 ? -1 : 1;
            int nearbyPart = step < 3 ? part : (part + step / 3) % 3;
            int slot = slotOf(key(route, dayKind(day), ((hour + hourOffset) % 24 + 24) % 24, nearbyPart));
            if (keys[slot] == 0) {
                continue;
            }
            sum += (long) means[slot] * samples[slot];
            dev += (long) spreads[slot] * samples[slot];
            count += samples[slot];
        }
        if (count < 5) {
            return null;
        }
        Stat stat = new Stat();
        stat.mean = (int) (sum / count / 8);
        stat.spread = (int) (dev / count / 8);
        stat.samples = count;
        return stat;
    }

    /** Returns null if there is nothing worth saying. */
    static String describe(Stat stat) {
        if (stat == null) {
            return null;
        }
        int minutes = Math.round(stat.mean / 60f);
        return minutes == 0
                ? "Usually on time"
                : minutes > 0 ? "Usually " + minutes + " min late" : "Usually " + -minutes + " min early";
    }

    static UsualDelays load(byte[] stored) {
        UsualDelays delays = new UsualDelays();
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored));
            if (in.readInt() != MAGIC) {
                return delays;
            }
            int count = in.readInt();
            if (count < 0 || count > MAX_ENTRIES) {
                return delays;
            }
            long looks = in.readLong();
            int capacity = delays.keys.length;
            while (capacity < count * 2 + 2) {
                capacity *= 2;
            }
            delays.keys = new int[capacity];
            delays.means = new short[capacity];
            delays.spreads = new short[capacity];
            delays.samples = new byte[capacity];
            for (int i = 0; i < count; i++) {
                int key = in.readInt();
                int slot = delays.slotOf(key);
                short mean = in.readShort();
                short spread = in.readShort();
                byte sampleCount = in.readByte();
                if (key == 0 || delays.keys[slot] != 0 || sampleCount < 1) {
                    throw new IOException("damaged");
                }
                delays.keys[slot] = key;
                delays.means[slot] = mean;
                delays.spreads[slot] = spread;
                delays.samples[slot] = sampleCount;
                delays.size++;
            }
            delays.observationCount = looks;
            return delays;
        } catch (IOException e) {
            // They can be learned again.
            return new UsualDelays();
        }
    }

    byte[] save() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(16 + size * 9);
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        output.writeInt(size);
        output.writeLong(observationCount);
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != 0) {
                output.writeInt(keys[i]);
                output.writeShort(means[i]);
                output.writeShort(spreads[i]);
                output.writeByte(samples[i]);
            }
        }
        output.flush();
        changed = false;
        return bytes.toByteArray();
    }

    synchronized void dropOldRoutes(Timetable timetable) {
        HashSet<Integer> have = new HashSet<>();
        for (int routeNumber : timetable.routeNumber) {
            have.add(routeNumber);
        }
        UsualDelays trimmed = new UsualDelays();
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != 0 && have.contains((keys[i] - 1) / 216)) {
                if (trimmed.size * 2 >= trimmed.keys.length) {
                    trimmed.grow();
                }
                int slot = trimmed.slotOf(keys[i]);
                trimmed.keys[slot] = keys[i];
                trimmed.means[slot] = means[i];
                trimmed.spreads[slot] = spreads[i];
                trimmed.samples[slot] = samples[i];
                trimmed.size++;
            }
        }
        if (trimmed.size != size) {
            changed = true;
        }
        keys = trimmed.keys;
        means = trimmed.means;
        spreads = trimmed.spreads;
        samples = trimmed.samples;
        size = trimmed.size;
    }
}
