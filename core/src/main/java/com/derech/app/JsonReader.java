package com.derech.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small streaming JSON reader. Objects become maps, arrays become lists, and everything else is a
 * string.
 */
final class JsonReader {
    private final Reader reader;
    private final char[] buffer = new char[8192];
    private int position;
    private int end;
    private final StringBuilder builder = new StringBuilder();

    interface ItemListener {
        void onItem(Object item);
    }

    JsonReader(InputStream in) {
        reader = new InputStreamReader(in, Charset.forName("UTF-8"));
    }

    private int peek() throws IOException {
        if (position == end) {
            end = reader.read(buffer);
            position = 0;
            if (end <= 0) {
                end = 0;
                return -1;
            }
        }
        return buffer[position];
    }

    private int take() throws IOException {
        int character = peek();
        if (character >= 0) {
            position++;
        }
        return character;
    }

    private int skipWhitespace() throws IOException {
        int character;
        while ((character = peek()) == ' '
                || character == '\n'
                || character == '\r'
                || character == '\t'
                || character == ':'
                || character == ','
                || character == 0xFEFF) {
            position++;
        }
        return character;
    }

    Object value() throws IOException {
        return value(null, null, 0);
    }

    /**
     * Passes the elements of every array with this name to a listener instead of collecting them.
     */
    Object forEachItem(String name, ItemListener out) throws IOException {
        return value(name, out, 0);
    }

    private Object value(String name, ItemListener out, int depth) throws IOException {
        if (depth > 60) {
            throw new IOException("too deep");
        }
        int character = skipWhitespace();
        if (character == '{') {
            position++;
            Map<String, Object> object = new LinkedHashMap<>();
            while ((character = skipWhitespace()) != '}') {
                if (character != '"') {
                    throw new IOException("bad json");
                }
                String key = readString();
                if (out != null && key.equals(name)) {
                    if (skipWhitespace() == '[') {
                        position++;
                        while ((character = skipWhitespace()) != ']') {
                            if (character < 0) {
                                throw new IOException("cut short");
                            }
                            out.onItem(value(null, null, depth + 1));
                        }
                        position++;
                    } else {
                        out.onItem(value(null, null, depth + 1));
                    }
                } else {
                    object.put(key, value(name, out, depth + 1));
                }
            }
            position++;
            return object;
        }
        if (character == '[') {
            position++;
            List<Object> list = new ArrayList<>();
            while ((character = skipWhitespace()) != ']') {
                if (character < 0) {
                    throw new IOException("cut short");
                }
                list.add(value(name, out, depth + 1));
            }
            position++;
            return list;
        }
        if (character == '"') {
            return readString();
        }
        if (character < 0) {
            throw new IOException("cut short");
        }
        builder.setLength(0);
        while ((character = peek()) >= 0
                && character != ','
                && character != '}'
                && character != ']'
                && character > ' ') {
            builder.append((char) character);
            position++;
        }
        if (builder.length() == 0) {
            throw new IOException("bad json");
        }
        String literal = builder.toString();
        return literal.equals("null") ? null : literal;
    }

    private String readString() throws IOException {
        position++;
        builder.setLength(0);
        int character;
        while ((character = take()) != '"') {
            if (character < 0) {
                throw new IOException("cut short");
            }
            if (character == '\\') {
                character = take();
                if (character == 'n') {
                    character = '\n';
                } else if (character == 't') {
                    character = '\t';
                } else if (character == 'r') {
                    character = '\r';
                } else if (character == 'b') {
                    character = '\b';
                } else if (character == 'f') {
                    character = '\f';
                } else if (character == 'u') {
                    int codePoint = 0;
                    for (int i = 0; i < 4; i++) {
                        codePoint = codePoint * 16 + Math.max(0, Character.digit(take(), 16));
                    }
                    character = codePoint;
                }
            }
            builder.append((char) character);
        }
        return builder.toString();
    }

    static Object path(Object root, String... path) {
        for (String key : path) {
            if (!(root instanceof Map)) {
                return null;
            }
            root = ((Map<?, ?>) root).get(key);
        }
        return root;
    }

    static String string(Object root, String... path) {
        Object value = path(root, path);
        return value instanceof String ? (String) value : null;
    }

    static double decimal(Object root, double fallback, String... path) {
        String value = string(root, path);
        if (value == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static int integer(Object root, int fallback, String... path) {
        return (int) decimal(root, fallback, path);
    }

    /** Parses an ISO 8601 timestamp to epoch seconds, or 0 if it can't be read. */
    static long timestamp(String text) {
        if (text == null || text.length() < 19) {
            return 0;
        }
        try {
            int day = GtfsImporter.epochDay(Integer.parseInt(text.substring(0, 4)) * 10000
                    + Integer.parseInt(text.substring(5, 7)) * 100
                    + Integer.parseInt(text.substring(8, 10)));
            long seconds = day * 86400L
                    + Integer.parseInt(text.substring(11, 13)) * 3600
                    + Integer.parseInt(text.substring(14, 16)) * 60
                    + Integer.parseInt(text.substring(17, 19));
            int zoneAt = 19;
            if (zoneAt < text.length() && text.charAt(zoneAt) == '.') {
                zoneAt++;
                while (zoneAt < text.length() && Character.isDigit(text.charAt(zoneAt))) {
                    zoneAt++;
                }
            }
            if (zoneAt >= text.length()) {
                // Without an offset the time is local.
                return seconds - IsraelTime.ZONE.getOffset((seconds - 7200) * 1000) / 1000;
            }
            char sign = text.charAt(zoneAt);
            if (sign == 'Z') {
                return seconds;
            }
            int hours = Integer.parseInt(text.substring(zoneAt + 1, zoneAt + 3));
            int minutes = text.length() >= zoneAt + 6 ? Integer.parseInt(text.substring(zoneAt + 4, zoneAt + 6)) : 0;
            int off = hours * 3600 + minutes * 60;
            return sign == '-' ? seconds + off : seconds - off;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
