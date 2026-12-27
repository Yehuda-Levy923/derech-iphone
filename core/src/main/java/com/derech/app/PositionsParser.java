package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parses the live feed directly from bytes. It holds thousands of buses and is read every minute,
 * so this avoids allocating an object per value.
 */
final class PositionsParser {
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final byte[] VISITS_KEY = "MonitoredStopVisit".getBytes();
    private static final byte[] DELIVERY_KEY = "ServiceDelivery".getBytes();

    private static final int LINE_REF = 0;
    private static final int ORIGIN_DEPARTURE = 1;
    private static final int RECORDED_AT = 2;
    private static final int LAT = 3;
    private static final int LON = 4;
    private static final int BEARING = 5;
    private static final int SPEED = 6;
    private static final int PLATE = 7;
    private static final int ORDER = 8;
    private static final int DISTANCE = 9;

    private final byte[] buffer;
    private final int length;
    private int position;
    private final int[] valueStart = new int[KEYS.length];
    private final int[] valueEnd = new int[KEYS.length];

    private int cachedDate;
    private int cachedEpochDay;

    private PositionsParser(byte[] buffer, int length) {
        this.buffer = buffer;
        this.length = length;
    }

    static byte[] readAll(InputStream in, int[] size) throws IOException {
        byte[] buffer = new byte[1 << 22];
        int n = 0;
        int read;
        while ((read = in.read(buffer, n, buffer.length - n)) > 0) {
            n += read;
            if (n == buffer.length) {
                if (n >= 1 << 27) {
                    throw new IOException("the live feed is too big");
                }
                buffer = Arrays.copyOf(buffer, n * 2);
            }
        }
        size[0] = n;
        return buffer;
    }

    /** Throws if this isn't the feed. */
    static List<LiveFeed.Bus> parse(byte[] buffer, int length, long now) throws IOException {
        PositionsParser parser = new PositionsParser(buffer, length);
        try {
            return parser.visits(now);
        } catch (IndexOutOfBoundsException e) {
            throw new IOException("cut short");
        }
    }

    private List<LiveFeed.Bus> visits(long now) throws IOException {
        List<LiveFeed.Bus> out = new ArrayList<>(8000);
        boolean known = false;
        while (position < length) {
            if (buffer[position] != '"') {
                position++;
                continue;
            }
            int start = position + 1;
            int end = skipString();
            if (matches(start, end, DELIVERY_KEY)) {
                known = true;
            }
            if (!matches(start, end, VISITS_KEY)) {
                continue;
            }
            skipWhitespace();
            if (buffer[position] != '[') {
                // A string value that happens to match.
                continue;
            }
            position++;
            while (true) {
                skipWhitespace();
                if (position >= length) {
                    throw new IOException("cut short");
                }
                if (buffer[position] == ']') {
                    position++;
                    break;
                }
                if (buffer[position] != '{') {
                    throw new IOException("not a live feed");
                }
                LiveFeed.Bus bus = visit(now);
                if (bus != null) {
                    out.add(bus);
                }
            }
        }
        if (!known) {
            throw new IOException("not a live feed");
        }
        return out;
    }

    private void skipWhitespace() {
        while (position < length && (buffer[position] <= ' ' || buffer[position] == ':' || buffer[position] == ',')) {
            position++;
        }
    }

    /** Skips a string and returns the position of its closing quote. */
    private int skipString() {
        position++;
        while (buffer[position] != '"') {
            if (buffer[position] == '\\') {
                position++;
            }
            position++;
        }
        return position++;
    }

    private boolean matches(int start, int end, byte[] word) {
        if (end - start != word.length) {
            return false;
        }
        for (int i = 0; i < word.length; i++) {
            if (buffer[start + i] != word[i]) {
                return false;
            }
        }
        return true;
    }

    private static final byte[][] KEYS = {
        "LineRef".getBytes(),
        "OriginAimedDepartureTime".getBytes(),
        "RecordedAtTime".getBytes(),
        "Latitude".getBytes(),
        "Longitude".getBytes(),
        "Bearing".getBytes(),
        "Velocity".getBytes(),
        "VehicleRef".getBytes(),
        "Order".getBytes(),
        "DistanceFromStop".getBytes()
    };

    private LiveFeed.Bus visit(long now) {
        Arrays.fill(valueStart, -1);
        int depth = 0;
        while (true) {
            byte current = buffer[position];
            if (current == '{' || current == '[') {
                depth++;
                position++;
                continue;
            }
            if (current == '}' || current == ']') {
                position++;
                if (--depth == 0) {
                    break;
                }
                continue;
            }
            if (current != '"') {
                position++;
                continue;
            }
            int keyStart = position + 1;
            int keyEnd = skipString();
            while (buffer[position] <= ' ') {
                position++;
            }
            if (buffer[position] != ':') {
                // A string inside an array.
                continue;
            }
            position++;
            while (buffer[position] <= ' ') {
                position++;
            }
            if (buffer[position] == '{' || buffer[position] == '[') {
                continue;
            }
            int valueFrom;
            int valueTo;
            if (buffer[position] == '"') {
                valueFrom = position + 1;
                valueTo = skipString();
            } else {
                valueFrom = position;
                while (buffer[position] != ','
                        && buffer[position] != '}'
                        && buffer[position] != ']'
                        && buffer[position] > ' ') {
                    position++;
                }
                valueTo = position;
                if (buffer[valueFrom] == 'n') {
                    continue;
                }
            }
            for (int key = 0; key < KEYS.length; key++) {
                if (matches(keyStart, keyEnd, KEYS[key])) {
                    valueStart[key] = valueFrom;
                    valueEnd[key] = valueTo;
                    break;
                }
            }
        }
        LiveFeed.Bus bus = new LiveFeed.Bus();
        bus.reportedAt = timestamp(RECORDED_AT);
        if (bus.reportedAt == 0 || now - bus.reportedAt > LiveFeed.MAX_AGE_SECONDS || bus.reportedAt - now > 300) {
            return null;
        }
        bus.routeNumber = (int) decimal(LINE_REF, -1);
        bus.originDeparture = timestamp(ORIGIN_DEPARTURE);
        if (bus.routeNumber < 0 || bus.originDeparture == 0) {
            return null;
        }
        bus.lat = decimal(LAT, 0);
        bus.lon = decimal(LON, 0);
        bus.bearing = (int) decimal(BEARING, -1);
        bus.speed = (int) decimal(SPEED, -1);
        bus.plate = valueStart[PLATE] < 0 ? null : text(PLATE);
        bus.nextStopOrder = (int) decimal(ORDER, 0);
        bus.metresDriven = LiveFeed.metresDriven((int) decimal(DISTANCE, -1), bus.nextStopOrder);
        return bus;
    }

    private String text(int key) {
        String value = new String(buffer, valueStart[key], valueEnd[key] - valueStart[key], UTF8);
        if (value.indexOf('\\') < 0) {
            return value;
        }
        try {
            return (String) new JsonReader(new ByteArrayInputStream(("\"" + value + "\"").getBytes(UTF8))).value();
        } catch (IOException e) {
            return value;
        }
    }

    private double decimal(int key, double none) {
        int start = valueStart[key];
        int end = valueEnd[key];
        if (start < 0 || start == end) {
            return none;
        }
        boolean neg = buffer[start] == '-';
        long digits = 0;
        long scale = 1;
        boolean dot = false;
        for (int j = neg ? start + 1 : start; j < end; j++) {
            int digit = buffer[j] - '0';
            if (digit >= 0 && digit <= 9 && digits < 1L << 52 && scale < 1L << 52) {
                digits = digits * 10 + digit;
                if (dot) {
                    scale *= 10;
                }
            } else if (buffer[j] == '.' && !dot) {
                dot = true;
            } else {
                try {
                    return Double.parseDouble(new String(buffer, start, end - start));
                } catch (NumberFormatException e) {
                    return none;
                }
            }
        }
        double value = (double) digits / scale;
        return neg ? -value : value;
    }

    private int twoDigits(int at) {
        return (buffer[at] - '0') * 10 + buffer[at + 1] - '0';
    }

    private long timestamp(int key) {
        int start = valueStart[key];
        int end = valueEnd[key];
        if (start < 0) {
            return 0;
        }
        // Expected format: 2026-09-10T08:29:27+03:00
        if (end - start != 25
                || buffer[start + 4] != '-'
                || buffer[start + 13] != ':'
                || buffer[start + 19] != '+' && buffer[start + 19] != '-') {
            return JsonReader.timestamp(new String(buffer, start, end - start));
        }
        for (int i = 0; i < 25; i++) {
            if (i != 4
                    && i != 7
                    && i != 10
                    && i != 13
                    && i != 16
                    && i != 19
                    && i != 22
                    && (buffer[start + i] < '0' || buffer[start + i] > '9')) {
                return 0;
            }
        }
        int date = (twoDigits(start) * 100 + twoDigits(start + 2)) * 10000
                + twoDigits(start + 5) * 100
                + twoDigits(start + 8);
        if (date != cachedDate) {
            cachedEpochDay = GtfsImporter.epochDay(date);
            cachedDate = date;
        }
        int off = twoDigits(start + 20) * 3600 + twoDigits(start + 23) * 60;
        return cachedEpochDay * 86400L
                + twoDigits(start + 11) * 3600
                + twoDigits(start + 14) * 60
                + twoDigits(start + 17)
                - (buffer[start + 19] == '-' ? -off : off);
    }
}
