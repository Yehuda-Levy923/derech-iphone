package com.derech.app;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The national timetable in flat arrays.
 *
 * <p>A pattern is a route with an exact list of stops. A line is a set of trips on one pattern that
 * never overtake each other, sorted by time so that the next one can be found by binary search. A
 * profile is a list of driving times shared by many trips.
 *
 * <p>Arrays named xxxStart hold offsets: the entries of item i are at xxxStart[i] up to xxxStart[i
 * + 1].
 */
final class Timetable {
    static final int MAGIC = 0x44525605;
    static final int PICKUP = 1;
    static final int DROPOFF = 2;

    // Walks of up to LINK_METRES between stops, nearest first, and the fastest ride between consecutive stops
    // in both directions.
    static final int LINK_METRES = 1000;
    static final int CELL_METRES = 500;
    static final double ORIGIN_LAT = 31.8;
    static final double ORIGIN_LON = 35.0;
    static final double METRES_PER_LAT = 111195.0;
    static final double METRES_PER_LON = 111195.0 * Math.cos(Math.toRadians(ORIGIN_LAT));
    private static final Charset UTF8 = Charset.forName("UTF-8");

    // Epoch day of bit 0 in the day masks.
    int baseDay;
    int dayCount;
    long builtAt;
    // Modification time of the source file, or 0 if unknown.
    long feedModifiedAt;

    byte[] textBytes;
    int[] textStart;
    int[] agencyId;
    int[] agencyName;
    int[] cityName;
    int[] cityNameEn;
    int[] stopLat;
    int[] stopLon;
    int[] stopCode;
    int[] stopName;
    int[] stopNameEn;
    int[] stopCity;
    int[] stopPlatform;
    int[] stopStreet;
    int[] stopParent;
    int[] routeNumber;
    int[] routeAgency;
    int[] routeShortName;
    int[] routeLongName;
    int[] routeDescription;
    int[] routeType;
    int[] routeColor;
    int[] patternRoute;
    int[] patternDirection;
    int[] patternStart;
    int[] patternStop;
    int[] patternDistance;
    int[] patternShape;
    byte[] patternFlags;
    int[] linePattern;
    int[] lineStart;
    int[] tripStart;
    int[] tripProfile;
    long[] tripDays;
    int[] profileStart;
    char[] profileArrival;
    char[] profileDeparture;
    int[] shapeStart;
    byte[] shapeData;
    int[] stopLinesStart;
    int[] stopLine;
    char[] stopLinePosition;
    int[] footStart;
    char[] footStop;
    char[] footMetres;
    int[] forwardStart;
    int[] forwardStop;
    int[] forwardSeconds;
    int[] backwardStart;
    int[] backwardStop;
    int[] backwardSeconds;

    // Null until the prices are loaded.
    Fares fares;

    private volatile FootLinks footLinks;

    // Derived after loading.
    long[] lineDays;
    int[] stopX;
    int[] stopY; // metres from the origin
    int gridX;
    int gridY;
    int gridWidth;
    int gridHeight;
    int[] cellStart;
    int[] cellStop;

    private int[] tripsPerDay;

    /** Walking links as used by a search, with real paths where they are known. */
    static final class FootLinks {
        final char[] stops;
        final char[] metres;
        final Map<Long, Integer> pathMetres;

        FootLinks(char[] stops, char[] metres, Map<Long, Integer> pathMetres) {
            this.stops = stops;
            this.metres = metres;
            this.pathMetres = pathMetres;
        }
    }

    FootLinks footLinks() {
        FootLinks current = footLinks;
        if (current == null) {
            footLinks = current = new FootLinks(footStop, footMetres, new HashMap<Long, Integer>());
        }
        return current;
    }

    /**
     * @param pathMetres equivalent straight-line metres by stop pair (first << 32 | second)
     */
    void useFootpaths(Map<Long, Integer> pathMetres) {
        char[] stops = footStop.clone();
        char[] metres = footMetres.clone();
        Set<Integer> touched = new HashSet<>();
        for (long pair : pathMetres.keySet()) {
            touched.add((int) (pair >> 32));
        }
        for (int stop : touched) {
            int first = footStart[stop];
            int n = footStart[stop + 1] - first;
            long[] sorted = new long[n];
            for (int i = 0; i < n; i++) {
                Integer path = pathMetres.get((long) stop << 32 | stops[first + i]);
                sorted[i] = (long) (path == null ? metres[first + i] : path) << 16 | stops[first + i];
            }
            Arrays.sort(sorted);
            for (int i = 0; i < n; i++) {
                stops[first + i] = (char) sorted[i];
                metres[first + i] = (char) (sorted[i] >>> 16);
            }
        }
        footLinks = new FootLinks(stops, metres, pathMetres);
    }

    int stopCount() {
        return stopLat.length;
    }

    int lineCount() {
        return linePattern.length;
    }

    String text(int id) {
        if (id < 0) {
            return "";
        }
        return new String(textBytes, textStart[id], textStart[id + 1] - textStart[id], UTF8);
    }

    void write(OutputStream out) throws IOException {
        Writer writer = new Writer(out);
        writer.writeInt(MAGIC);
        writer.writeInt(baseDay);
        writer.writeInt(dayCount);
        writer.writeLong(builtAt);
        writer.writeLong(feedModifiedAt);
        writer.writeBytes(textBytes);
        writer.writeInts(textStart);
        writer.writeInts(agencyId);
        writer.writeInts(agencyName);
        writer.writeInts(cityName);
        writer.writeInts(cityNameEn);
        writer.writeInts(stopLat);
        writer.writeInts(stopLon);
        writer.writeInts(stopCode);
        writer.writeInts(stopName);
        writer.writeInts(stopNameEn);
        writer.writeInts(stopCity);
        writer.writeInts(stopPlatform);
        writer.writeInts(stopStreet);
        writer.writeInts(stopParent);
        writer.writeInts(routeNumber);
        writer.writeInts(routeAgency);
        writer.writeInts(routeShortName);
        writer.writeInts(routeLongName);
        writer.writeInts(routeDescription);
        writer.writeInts(routeType);
        writer.writeInts(routeColor);
        writer.writeInts(patternRoute);
        writer.writeInts(patternDirection);
        writer.writeInts(patternStart);
        writer.writeInts(patternStop);
        writer.writeInts(patternDistance);
        writer.writeInts(patternShape);
        writer.writeBytes(patternFlags);
        writer.writeInts(linePattern);
        writer.writeInts(lineStart);
        writer.writeInts(tripStart);
        writer.writeInts(tripProfile);
        writer.writeLongs(tripDays);
        writer.writeInts(profileStart);
        writer.writeChars(profileArrival);
        writer.writeChars(profileDeparture);
        writer.writeInts(shapeStart);
        writer.writeBytes(shapeData);
        writer.writeInts(stopLinesStart);
        writer.writeInts(stopLine);
        writer.writeChars(stopLinePosition);
        writer.writeInts(footStart);
        writer.writeChars(footStop);
        writer.writeChars(footMetres);
        writer.writeInts(forwardStart);
        writer.writeInts(forwardStop);
        writer.writeInts(forwardSeconds);
        writer.writeInts(backwardStart);
        writer.writeInts(backwardStop);
        writer.writeInts(backwardSeconds);
        writer.writeInt(MAGIC);
        writer.flush();
    }

    /** Reads the format written by {@link #write}. */
    static Timetable read(ByteBuffer buffer) throws IOException {
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        try {
            Timetable timetable = new Timetable();
            int magic = buffer.getInt();
            if (magic != MAGIC) {
                throw new IOException("old timetable format");
            }
            timetable.baseDay = buffer.getInt();
            timetable.dayCount = buffer.getInt();
            timetable.builtAt = buffer.getLong();
            timetable.feedModifiedAt = buffer.getLong();
            timetable.textBytes = readBytes(buffer);
            timetable.textStart = readInts(buffer);
            timetable.agencyId = readInts(buffer);
            timetable.agencyName = readInts(buffer);
            timetable.cityName = readInts(buffer);
            timetable.cityNameEn = readInts(buffer);
            timetable.stopLat = readInts(buffer);
            timetable.stopLon = readInts(buffer);
            timetable.stopCode = readInts(buffer);
            timetable.stopName = readInts(buffer);
            timetable.stopNameEn = readInts(buffer);
            timetable.stopCity = readInts(buffer);
            timetable.stopPlatform = readInts(buffer);
            timetable.stopStreet = readInts(buffer);
            timetable.stopParent = readInts(buffer);
            timetable.routeNumber = readInts(buffer);
            timetable.routeAgency = readInts(buffer);
            timetable.routeShortName = readInts(buffer);
            timetable.routeLongName = readInts(buffer);
            timetable.routeDescription = readInts(buffer);
            timetable.routeType = readInts(buffer);
            timetable.routeColor = readInts(buffer);
            timetable.patternRoute = readInts(buffer);
            timetable.patternDirection = readInts(buffer);
            timetable.patternStart = readInts(buffer);
            timetable.patternStop = readInts(buffer);
            timetable.patternDistance = readInts(buffer);
            timetable.patternShape = readInts(buffer);
            timetable.patternFlags = readBytes(buffer);
            timetable.linePattern = readInts(buffer);
            timetable.lineStart = readInts(buffer);
            timetable.tripStart = readInts(buffer);
            timetable.tripProfile = readInts(buffer);
            timetable.tripDays = readLongs(buffer);
            timetable.profileStart = readInts(buffer);
            timetable.profileArrival = readChars(buffer);
            timetable.profileDeparture = readChars(buffer);
            timetable.shapeStart = readInts(buffer);
            timetable.shapeData = readBytes(buffer);
            timetable.stopLinesStart = readInts(buffer);
            timetable.stopLine = readInts(buffer);
            timetable.stopLinePosition = readChars(buffer);
            timetable.footStart = readInts(buffer);
            timetable.footStop = readChars(buffer);
            timetable.footMetres = readChars(buffer);
            timetable.forwardStart = readInts(buffer);
            timetable.forwardStop = readInts(buffer);
            timetable.forwardSeconds = readInts(buffer);
            timetable.backwardStart = readInts(buffer);
            timetable.backwardStop = readInts(buffer);
            timetable.backwardSeconds = readInts(buffer);
            if (buffer.getInt() != magic) {
                throw new IOException("damaged timetable");
            }
            timetable.buildIndexes();
            return timetable;
        } catch (RuntimeException e) {
            throw new IOException("damaged timetable", e);
        }
    }

    private static int patternLength(ByteBuffer buffer) {
        int n = buffer.getInt();
        if (n < 0 || n > buffer.remaining()) {
            throw new IllegalStateException();
        }
        return n;
    }

    private static int[] readInts(ByteBuffer buffer) {
        int[] values = new int[patternLength(buffer)];
        for (int i = 0; i < values.length; i++) {
            values[i] = buffer.getInt();
        }
        return values;
    }

    private static long[] readLongs(ByteBuffer buffer) {
        long[] values = new long[patternLength(buffer)];
        for (int i = 0; i < values.length; i++) {
            values[i] = buffer.getLong();
        }
        return values;
    }

    private static char[] readChars(ByteBuffer buffer) {
        char[] values = new char[patternLength(buffer)];
        for (int i = 0; i < values.length; i++) {
            values[i] = buffer.getChar();
        }
        return values;
    }

    private static byte[] readBytes(ByteBuffer buffer) {
        byte[] values = new byte[patternLength(buffer)];
        buffer.get(values);
        return values;
    }

    private static final class Writer {
        private final OutputStream out;
        private final byte[] buffer = new byte[1 << 16];
        private int length;

        Writer(OutputStream output) {
            out = output;
        }

        void writeInt(int value) throws IOException {
            if (length + 4 > buffer.length) {
                flush();
            }
            buffer[length++] = (byte) value;
            buffer[length++] = (byte) (value >> 8);
            buffer[length++] = (byte) (value >> 16);
            buffer[length++] = (byte) (value >> 24);
        }

        void writeLong(long value) throws IOException {
            writeInt((int) value);
            writeInt((int) (value >>> 32));
        }

        void writeInts(int[] values) throws IOException {
            writeInt(values.length);
            for (int value : values) {
                writeInt(value);
            }
        }

        void writeLongs(long[] values) throws IOException {
            writeInt(values.length);
            for (long value : values) {
                writeLong(value);
            }
        }

        void writeChars(char[] values) throws IOException {
            writeInt(values.length);
            for (char value : values) {
                if (length + 2 > buffer.length) {
                    flush();
                }
                buffer[length++] = (byte) value;
                buffer[length++] = (byte) (value >> 8);
            }
        }

        void writeBytes(byte[] values) throws IOException {
            writeInt(values.length);
            flush();
            out.write(values);
        }

        void flush() throws IOException {
            out.write(buffer, 0, length);
            length = 0;
        }
    }

    static int toX(double lon) {
        return (int) Math.round((lon - ORIGIN_LON) * METRES_PER_LON);
    }

    static int toY(double lat) {
        return (int) Math.round((lat - ORIGIN_LAT) * METRES_PER_LAT);
    }

    void buildIndexes() {
        int n = stopCount();
        stopX = new int[n];
        stopY = new int[n];
        int x0 = Integer.MAX_VALUE;
        int y0 = x0;
        int x1 = Integer.MIN_VALUE;
        int y1 = x1;
        for (int i = 0; i < n; i++) {
            stopX[i] = toX(stopLon[i] / 1e6);
            stopY[i] = toY(stopLat[i] / 1e6);
            if (isServed(i)) {
                x0 = Math.min(x0, stopX[i]);
                x1 = Math.max(x1, stopX[i]);
                y0 = Math.min(y0, stopY[i]);
                y1 = Math.max(y1, stopY[i]);
            }
        }
        if (x0 > x1) {
            x0 = x1 = y0 = y1 = 0;
        }
        // Ignore stops with wrong coordinates far outside the country.
        x0 = Math.max(x0, -400000);
        y0 = Math.max(y0, -400000);
        x1 = Math.min(x1, 400000);
        y1 = Math.min(y1, 400000);
        gridX = x0;
        gridY = y0;
        gridWidth = (x1 - x0) / CELL_METRES + 1;
        gridHeight = (y1 - y0) / CELL_METRES + 1;
        cellStart = new int[gridWidth * gridHeight + 1];
        for (int i = 0; i < n; i++) {
            if (cellOf(i) >= 0) {
                cellStart[cellOf(i) + 1]++;
            }
        }
        for (int i = 0; i < gridWidth * gridHeight; i++) {
            cellStart[i + 1] += cellStart[i];
        }
        cellStop = new int[cellStart[gridWidth * gridHeight]];
        int[] fill = Arrays.copyOf(cellStart, gridWidth * gridHeight);
        for (int i = 0; i < n; i++) {
            int cell = cellOf(i);
            if (cell >= 0) {
                cellStop[fill[cell]++] = i;
            }
        }
        lineDays = new long[lineCount()];
        for (int line = 0; line < lineDays.length; line++) {
            for (int trip = lineStart[line]; trip < lineStart[line + 1]; trip++) {
                lineDays[line] |= tripDays[trip];
            }
        }
    }

    /** Precomputes walks between stops and the fastest rides for the search. */
    void buildLinks() {
        int n = stopCount();
        if (n > 65535) {
            throw new IllegalStateException("too many stops");
        }
        footStart = new int[n + 1];
        IntList links = new IntList(1 << 20);
        IntList near = new IntList(512);
        long[] sorted = new long[1024];
        for (int stop = 0; stop < n; stop++) {
            footStart[stop] = links.size;
            if (!isServed(stop)) {
                continue;
            }
            stopsWithin(stopX[stop], stopY[stop], LINK_METRES, near);
            int count = near.size / 2;
            if (count > sorted.length) {
                sorted = new long[count * 2];
            }
            for (int i = 0; i < count; i++) {
                sorted[i] = (long) near.items[i * 2 + 1] << 32 | near.items[i * 2];
            }
            Arrays.sort(sorted, 0, count);
            for (int i = 0; i < count; i++) {
                links.add((int) (sorted[i] >>> 32) << 16 | (int) sorted[i]);
            }
        }
        footStart[n] = links.size;
        footStop = new char[links.size];
        footMetres = new char[links.size];
        for (int i = 0; i < links.size; i++) {
            footStop[i] = (char) links.items[i];
            footMetres[i] = (char) (links.items[i] >>> 16);
        }
        LongIntMap pairIds = new LongIntMap(80000);
        IntList fromStops = new IntList(80000);
        IntList toStops = new IntList(80000);
        IntList fewestSeconds = new IntList(80000);
        for (int line = 0; line < lineCount(); line++) {
            int pattern = linePattern[line];
            int patternOffset = patternStart[pattern];
            int length = patternLength(pattern);
            int lastTimes = -1;
            for (int trip = lineStart[line]; trip < lineStart[line + 1]; trip++) {
                int times = profileStart[tripProfile[trip]];
                if (times == lastTimes) {
                    continue;
                }
                lastTimes = times;
                for (int i = 0; i + 1 < length; i++) {
                    int here = patternStop[patternOffset + i];
                    int there = patternStop[patternOffset + i + 1];
                    int seconds = profileArrival[times + i + 1] - profileDeparture[times + i];
                    long pair = (long) (here + 1) << 32 | there;
                    int known = pairIds.get(pair);
                    if (known < 0) {
                        pairIds.put(pair, fromStops.size);
                        fromStops.add(here);
                        toStops.add(there);
                        fewestSeconds.add(seconds);
                    } else if (seconds < fewestSeconds.items[known]) {
                        fewestSeconds.items[known] = seconds;
                    }
                }
            }
        }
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
            if (direction == 0) {
                forwardStart = offsets;
                forwardStop = target;
                forwardSeconds = fastest;
            } else {
                backwardStart = offsets;
                backwardStop = target;
                backwardSeconds = fastest;
            }
        }
    }

    boolean isServed(int stop) {
        return stopLinesStart[stop + 1] > stopLinesStart[stop];
    }

    private int cellOf(int stop) {
        if (!isServed(stop)) {
            return -1;
        }
        int cx = stopX[stop] - gridX;
        int cy = stopY[stop] - gridY;
        if (cx < 0 || cy < 0) {
            return -1;
        }
        cx /= CELL_METRES;
        cy /= CELL_METRES;
        return cx >= gridWidth || cy >= gridHeight ? -1 : cy * gridWidth + cx;
    }

    /** Stops with service within a radius, as unsorted pairs of stop and metres. */
    void stopsWithin(int x, int y, int radius, IntList out) {
        out.size = 0;
        int firstColumn = Math.max(0, Math.floorDiv(x - radius - gridX, CELL_METRES));
        int lastColumn = Math.min(gridWidth - 1, Math.floorDiv(x + radius - gridX, CELL_METRES));
        int firstRow = Math.max(0, Math.floorDiv(y - radius - gridY, CELL_METRES));
        int lastRow = Math.min(gridHeight - 1, Math.floorDiv(y + radius - gridY, CELL_METRES));
        long radiusSquared = (long) radius * radius;
        for (int row = firstRow; row <= lastRow; row++) {
            for (int column = firstColumn; column <= lastColumn; column++) {
                int cell = row * gridWidth + column;
                for (int i = cellStart[cell]; i < cellStart[cell + 1]; i++) {
                    int stop = cellStop[i];
                    long dx = stopX[stop] - x;
                    long dy = stopY[stop] - y;
                    long distanceSquared = dx * dx + dy * dy;
                    if (distanceSquared <= radiusSquared) {
                        out.add(stop);
                        out.add((int) Math.sqrt(distanceSquared));
                    }
                }
            }
        }
    }

    int patternLength(int pat) {
        return patternStart[pat + 1] - patternStart[pat];
    }

    int stopAt(int pat, int position) {
        return patternStop[patternStart[pat] + position];
    }

    int arrival(int trip, int position) {
        return tripStart[trip] + profileArrival[profileStart[tripProfile[trip]] + position];
    }

    int departure(int trip, int position) {
        return tripStart[trip] + profileDeparture[profileStart[tripProfile[trip]] + position];
    }

    boolean runsOn(int trip, int day) {
        int bit = day - baseDay;
        return bit >= 0 && bit < 63 && (tripDays[trip] >>> bit & 1) != 0;
    }

    /** Number of trips on a day, used to recognize Fridays, Shabbat and holidays. */
    synchronized int tripsOn(int day) {
        if (tripsPerDay == null) {
            int[] counts = new int[63];
            for (long mask : tripDays) {
                while (mask != 0) {
                    int bit = Long.numberOfTrailingZeros(mask);
                    if (bit < 63) {
                        counts[bit]++;
                    }
                    mask &= mask - 1;
                }
            }
            tripsPerDay = counts;
        }
        int bit = day - baseDay;
        return bit < 0 || bit >= 63 ? 0 : tripsPerDay[bit];
    }

    /** True if there are far fewer trips than on the same weekday in other weeks. */
    boolean isHoliday(int day) {
        if (day < baseDay || day > lastDay()) {
            return false;
        }
        int[] counts = new int[10];
        int n = 0;
        for (int other = day - 70; other <= lastDay() && n < 10; other += 7) {
            if (other >= baseDay && other != day && tripsOn(other) > 0) {
                counts[n++] = tripsOn(other);
            }
        }
        if (n < 2) {
            return IsraelTime.weekday(day) < 5 && busiestDay() > 0 && tripsOn(day) * 10 < busiestDay() * 6;
        }
        Arrays.sort(counts, 0, n);
        return tripsOn(day) * 10 < counts[n - 1] * 6 && tripsOn(day) > 0 || tripsOn(day) == 0 && counts[n - 1] > 0;
    }

    private int busiestDay() {
        int busiest = 0;
        for (int day = baseDay; day <= lastDay(); day++) {
            busiest = Math.max(busiest, tripsOn(day));
        }
        return busiest;
    }

    int lastDay() {
        return baseDay + dayCount - 1;
    }

    int routeOf(int line) {
        return patternRoute[linePattern[line]];
    }

    /** Decoded lat, lon pairs in millionths, or empty if the feed has no shape. */
    int[] shapePoints(int pat) {
        int shape = patternShape[pat];
        if (shape < 0) {
            return new int[0];
        }
        IntList out = new IntList(256);
        int position = shapeStart[shape];
        int end = shapeStart[shape + 1];
        int lat = 0;
        int lon = 0;
        while (position < end) {
            for (int axis = 0; axis < 2; axis++) {
                int value = 0;
                int shift = 0;
                int octet;
                do {
                    octet = shapeData[position++];
                    value |= (octet & 127) << shift;
                    shift += 7;
                } while ((octet & 128) != 0);
                value = (value >>> 1) ^ -(value & 1);
                if (axis == 0) {
                    out.add(lat += value);
                } else {
                    out.add(lon += value);
                }
            }
        }
        return out.trim();
    }
}
