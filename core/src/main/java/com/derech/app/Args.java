package com.derech.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The arguments of a call from a screen. */
final class Args {
    private final Object root;

    Args(String json) throws IOException {
        root = new JsonReader(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))).value();
    }

    private Args(Object root) {
        this.root = root;
    }

    boolean has(String key) {
        return JsonReader.path(root, key) != null;
    }

    String text(String key) {
        String value = JsonReader.string(root, key);
        return value == null ? "" : value;
    }

    boolean is(String key) {
        return text(key).equals("true");
    }

    int number(String key, int fallback) {
        return JsonReader.integer(root, fallback, key);
    }

    long time(String key) {
        return (long) JsonReader.decimal(root, 0, key);
    }

    double decimal(String key, double fallback) {
        return JsonReader.decimal(root, fallback, key);
    }

    /** A latitude and longitude, or null. */
    double[] point(String key) {
        return point(JsonReader.path(root, key));
    }

    List<double[]> points(String key) {
        List<double[]> points = new ArrayList<>();
        for (Object point : (List<?>) JsonReader.path(root, key)) {
            points.add(point(point));
        }
        return points;
    }

    private static double[] point(Object value) {
        if (!(value instanceof List) || ((List<?>) value).size() < 2) {
            return null;
        }
        double[] point = new double[((List<?>) value).size()];
        for (int i = 0; i < point.length; i++) {
            point[i] = Double.parseDouble(String.valueOf(((List<?>) value).get(i)));
        }
        return point;
    }

    List<String> texts(String key) {
        List<String> texts = new ArrayList<>();
        Object value = JsonReader.path(root, key);
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                texts.add(String.valueOf(item));
            }
        }
        return texts;
    }

    List<Integer> numbers(String key) {
        List<Integer> numbers = new ArrayList<>();
        for (String text : texts(key)) {
            numbers.add((int) Double.parseDouble(text));
        }
        return numbers;
    }

    Args object(String key) {
        return new Args(JsonReader.path(root, key));
    }
}
