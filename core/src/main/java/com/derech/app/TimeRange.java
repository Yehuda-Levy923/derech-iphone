package com.derech.app;

/** The times to leave between, on one day. The end can be after midnight. */
final class TimeRange {
    static final int DAY = 86400;
    // Any time of day starts here, since few people would choose to leave at night.
    private static final int MORNING = 6 * 3600;

    final int day;
    // In seconds since midnight.
    final int from;
    final int to;

    TimeRange(int day, int from, int to) {
        this.day = day;
        this.from = from;
        this.to = to;
    }

    static TimeRange anyTime(int day) {
        return new TimeRange(day, MORNING, DAY);
    }

    boolean isAnyTime() {
        return from == MORNING && to == DAY;
    }

    TimeRange onDay(int newDay) {
        return new TimeRange(newDay, from, to);
    }

    long start() {
        return at(day, from);
    }

    long end() {
        return at(day, to) - (to == DAY ? 60 : 0);
    }

    static long at(int day, int second) {
        return second < DAY ? IsraelTime.midnight(day) + second : IsraelTime.midnight(day + 1) + second - DAY;
    }

    /** For example "8:00 to 12:00", or "now to 12:00" between them. */
    String hours(long now) {
        if (isAnyTime()) {
            return "any time";
        }
        return (start() <= now && now <= end() ? "now" : IsraelTime.formatSecondOfDay(from))
                + " to "
                + IsraelTime.formatSecondOfDay(to);
    }
}
