package com.derech.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Streaming reader for GTFS files. Works on bytes, one row at a time, with columns looked up by
 * name.
 */
final class CsvReader {
    private final InputStream input;
    private byte[] buffer = new byte[1 << 18];
    private int position;
    private int end;
    private boolean endOfFile;
    private int[] fieldStart = new int[32];
    private int[] fieldEnd = new int[32];
    private boolean[] quoted = new boolean[32];
    private int fieldCount;
    private final Map<String, Integer> columns = new HashMap<>();
    long bytesRead;

    CsvReader(InputStream in) throws IOException {
        this.input = in;
        fill(0);
        if (end - position >= 3 && (buffer[position] & 255) == 0xEF && (buffer[position + 1] & 255) == 0xBB) {
            position += 3;
        }
        if (next()) {
            for (int i = 0; i < fieldCount; i++) {
                columns.put(text(i).trim(), i);
            }
        }
    }

    void close() throws IOException {
        input.close();
    }

    int column(String name) {
        Integer index = columns.get(name);
        return index == null ? -1 : index;
    }

    /** Moves unread data to the front of the buffer and reads more. Returns the distance moved. */
    private int fill(int keep) throws IOException {
        int unread = end - keep;
        if (unread == buffer.length) {
            byte[] bigger = new byte[buffer.length * 2];
            System.arraycopy(buffer, keep, bigger, 0, unread);
            buffer = bigger;
        } else if (keep > 0) {
            System.arraycopy(buffer, keep, buffer, 0, unread);
        }
        end = unread;
        int n = input.read(buffer, end, buffer.length - end);
        if (n < 0) {
            endOfFile = true;
        } else {
            end += n;
            bytesRead += n;
        }
        return keep;
    }

    boolean next() throws IOException {
        while (true) {
            int at = position;
            int start = position;
            fieldCount = 0;
            fieldStart[0] = at;
            quoted[0] = false;
            boolean inQuotes = false;
            while (true) {
                if (at >= end) {
                    if (endOfFile) {
                        if (at == start) {
                            return false;
                        }
                        endRow(at);
                        position = at;
                        return true;
                    }
                    int moved = fill(start);
                    at -= moved;
                    start -= moved;
                    for (int i = 0; i <= fieldCount; i++) {
                        fieldStart[i] -= moved;
                        if (i < fieldCount) {
                            fieldEnd[i] -= moved;
                        }
                    }
                    continue;
                }
                byte current = buffer[at];
                if (current == '"' && (inQuotes || at == fieldStart[fieldCount])) {
                    // The feed has unescaped quote marks inside names, so a quote only opens at the start of
                    // a field and only closes right before a comma or a line end.
                    if (at + 1 >= end && !endOfFile) {
                        int moved = fill(start);
                        at -= moved;
                        start -= moved;
                        for (int i = 0; i <= fieldCount; i++) {
                            fieldStart[i] -= moved;
                            if (i < fieldCount) {
                                fieldEnd[i] -= moved;
                            }
                        }
                    }
                    byte following = at + 1 < end ? buffer[at + 1] : (byte) '\n';
                    if (!inQuotes) {
                        inQuotes = true;
                        quoted[fieldCount] = true;
                        at++;
                    } else if (following == '"') {
                        at += 2;
                    } else if (following == ',' || following == '\n' || following == '\r') {
                        inQuotes = false;
                        at++;
                    } else {
                        inQuotes = false;
                        quoted[fieldCount] = false;
                        at++;
                    }
                } else if (current == ',' && !inQuotes) {
                    fieldEnd[fieldCount++] = at;
                    at++;
                    if (fieldCount == fieldStart.length) {
                        growFields();
                    }
                    fieldStart[fieldCount] = at;
                    quoted[fieldCount] = false;
                } else if (current == '\n' && !inQuotes) {
                    int rowEnd = at;
                    if (rowEnd > start && buffer[rowEnd - 1] == '\r') {
                        rowEnd--;
                    }
                    endRow(rowEnd);
                    position = at + 1;
                    break;
                } else {
                    at++;
                }
            }
            if (fieldCount == 1 && fieldStart[0] == fieldEnd[0]) {
                continue;
            }
            return true;
        }
    }

    private void endRow(int rowEnd) {
        fieldEnd[fieldCount++] = Math.max(rowEnd, fieldStart[fieldCount - 1]);
    }

    private void growFields() {
        int size = fieldStart.length * 2;
        fieldStart = Arrays.copyOf(fieldStart, size);
        fieldEnd = Arrays.copyOf(fieldEnd, size);
        quoted = Arrays.copyOf(quoted, size);
    }

    boolean isEmpty(int column) {
        return column < 0 || column >= fieldCount || fieldEnd[column] <= fieldStart[column];
    }

    String text(int column) {
        if (isEmpty(column)) {
            return "";
        }
        String value =
                new String(buffer, fieldStart[column], fieldEnd[column] - fieldStart[column], Charset.forName("UTF-8"));
        if (quoted[column]) {
            value = value.trim();
            if (value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"') {
                value = value.substring(1, value.length() - 1);
            }
            value = value.replace("\"\"", "\"");
        }
        return value;
    }

    /** FNV-1a hash of the field, used instead of keeping string ids. 0 means empty. */
    long hash(int column) {
        if (isEmpty(column)) {
            return 0;
        }
        int start = fieldStart[column];
        int end = fieldEnd[column];
        if (quoted[column] && end - start >= 2) {
            start++;
            end--;
        }
        return hash(buffer, start, end);
    }

    static long hash(byte[] bytes, int start, int end) {
        long hash = 0xcbf29ce484222325L;
        for (int i = start; i < end; i++) {
            hash ^= bytes[i] & 255;
            hash *= 0x100000001b3L;
        }
        return hash == 0 ? 1 : hash;
    }

    int integer(int column, int fallback) {
        if (isEmpty(column)) {
            return fallback;
        }
        int start = fieldStart[column];
        int end = fieldEnd[column];
        if (quoted[column]) {
            start++;
            end--;
        }
        boolean negative = false;
        boolean hasDigits = false;
        int value = 0;
        for (int i = start; i < end; i++) {
            byte character = buffer[i];
            if (character == '-' && !hasDigits) {
                negative = true;
            } else if (character >= '0' && character <= '9') {
                value = value * 10 + (character - '0');
                hasDigits = true;
            } else if (character == ' ' && !hasDigits) {
                continue;
            } else {
                break;
            }
        }
        return hasDigits ? (negative ? -value : value) : fallback;
    }

    double decimal(int column) {
        String value = text(column).trim();
        if (value.length() == 0) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** Parses degrees to millionths without allocating; shapes.txt has millions of rows. */
    int microDegrees(int column) {
        if (isEmpty(column)) {
            return 0;
        }
        long value = 0;
        int decimals = -1;
        boolean negative = false;
        for (int i = fieldStart[column]; i < fieldEnd[column]; i++) {
            byte character = buffer[i];
            if (character == '-') {
                negative = true;
            } else if (character == '.') {
                decimals = 0;
            } else if (character >= '0' && character <= '9') {
                if (decimals >= 6) {
                    break;
                }
                value = value * 10 + (character - '0');
                if (decimals >= 0) {
                    decimals++;
                }
            }
        }
        if (decimals < 0) {
            decimals = 0;
        }
        while (decimals++ < 6) {
            value *= 10;
        }
        return (int) (negative ? -value : value);
    }

    /** Parses HH:MM:SS to seconds, or -1 if empty. */
    int timeOfDay(int column) {
        if (isEmpty(column)) {
            return -1;
        }
        int part = 0;
        int separators = 0;
        int total = 0;
        for (int i = fieldStart[column]; i < fieldEnd[column]; i++) {
            byte character = buffer[i];
            if (character == ':') {
                total = total * 60 + part;
                part = 0;
                separators++;
            } else if (character >= '0' && character <= '9') {
                part = part * 10 + (character - '0');
            }
        }
        total = total * 60 + part;
        return separators == 1 ? total * 60 : total;
    }
}
