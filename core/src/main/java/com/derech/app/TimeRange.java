package com.derech.app;

import java.util.Arrays;

/** The times to leave between, on one day or on several. The end can be after midnight. */
final class TimeRange {
    static final int DAY = 86400;
    // The best times are found for each part of the range too.
    static final int MOST_PARTS = 6;
    private static final int SHORTEST_PART = 3600;
    // Any time of day starts here, since few people would choose to leave at night.
    private static final int MORNING = 6 * 3600;

    /** In order. */
    final int[] days;
    /** The first day. */
    final int day;
    // In seconds since midnight.
    final int from;
    final int to;

    TimeRange(int[] days, int from, int to) {
        this.days = days;
        this.day = days[0];
        this.from = from;
        this.to = to;
    }

    TimeRange(int day, int from, int to) {
        this(new int[] {day}, from, to);
    }

    static TimeRange anyTime(int... days) {
        return new TimeRange(days, MORNING, DAY);
    }

    boolean isAnyTime() {
        return from == MORNING && to == DAY;
    }

    boolean isSeveralDays() {
        return days.length > 1;
    }

    TimeRange onDay(int newDay) {
        return new TimeRange(newDay, from, to);
    }

    /** Moves the days on which the range has begun to the week after, if the timetable goes that far. */
    TimeRange inComingWeek(long now, int lastDay) {
        int[] coming = days.clone();
        for (int i = 0; i < coming.length; i++) {
            while (at(coming[i], from) <= now) {
                coming[i] += 7;
            }
        }
        Arrays.sort(coming);
        int count = coming.length;
        while (count > 1 && coming[count - 1] > lastDay) {
            count--;
        }
        return new TimeRange(Arrays.copyOf(coming, count), from, to);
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

    /** The opposite of {@link #at}. */
    static int secondOn(int day, long at) {
        long nextMidnight = IsraelTime.midnight(day + 1);
        return (int) (at < nextMidnight ? at - IsraelTime.midnight(day) : at - nextMidnight + DAY);
    }

    /** Which part of the range a time is in, from 0. */
    int partOf(int second) {
        int partSeconds = Math.max(SHORTEST_PART, (to - from + MOST_PARTS - 1) / MOST_PARTS);
        return Math.max(0, Math.min(MOST_PARTS - 1, (second - from) / partSeconds));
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
