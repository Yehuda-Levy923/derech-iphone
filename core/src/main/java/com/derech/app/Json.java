package com.derech.app;

/** Builds the JSON that the screens are drawn from. */
final class Json {
    private final StringBuilder text;
    private final char close;

    private Json(char open, char close) {
        this.close = close;
        text = new StringBuilder().append(open);
    }

    static Json object() {
        return new Json('{', '}');
    }

    static Json array() {
        return new Json('[', ']');
    }

    Json put(String key, String value) {
        return key(key).string(value);
    }

    Json put(String key, long value) {
        key(key).text.append(value);
        return this;
    }

    Json put(String key, double value) {
        key(key).text.append(value);
        return this;
    }

    Json put(String key, boolean value) {
        key(key).text.append(value);
        return this;
    }

    Json put(String key, Json value) {
        key(key).text.append(value == null ? "null" : value.toString());
        return this;
    }

    Json put(String key, int[] values) {
        key(key).numbers(values);
        return this;
    }

    Json add(String value) {
        separate();
        return string(value);
    }

    Json add(double value) {
        separate();
        text.append(value);
        return this;
    }

    Json add(long value) {
        separate();
        text.append(value);
        return this;
    }

    Json add(Json value) {
        separate();
        text.append(value);
        return this;
    }

    private Json key(String key) {
        separate();
        string(key);
        text.append(':');
        return this;
    }

    private void separate() {
        if (text.length() > 1) {
            text.append(',');
        }
    }

    private void numbers(int[] values) {
        text.append('[');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(values[i]);
        }
        text.append(']');
    }

    private Json string(String value) {
        if (value == null) {
            text.append("null");
            return this;
        }
        text.append('"');
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character == '"' || character == '\\') {
                text.append('\\').append(character);
            } else if (character < ' ') {
                text.append("\\u00").append(character < 16 ? "0" : "").append(Integer.toHexString(character));
            } else {
                text.append(character);
            }
        }
        text.append('"');
        return this;
    }

    @Override
    public String toString() {
        return text.toString() + close;
    }
}
