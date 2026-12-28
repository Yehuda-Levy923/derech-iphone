package com.derech.app;

/** The days and half hours on offer when choosing a range of times to leave. Starts with "Now" today. */
final class RangeChoice {
    static final int STEP = 1800;
    // The last buses of a day leave after midnight.
    private static final int LATEST = 28 * 3600;

    private final int today;
    private final int secondNow;
    final int[] days;
    int day;
    int[] starts;
    int from;
    int[] ends;
    int to;

    /** Starts at the given range, or on the next day if it has passed today. */
    RangeChoice(long now, int lastDay, TimeRange wanted) {
        today = IsraelTime.dayOf(now);
        secondNow = IsraelTime.secondOfDay(now) / 60 * 60;
        days = new int[Math.max(1, lastDay - today + 1)];
        for (int i = 0; i < days.length; i++) {
            days[i] = today + i;
        }
        int wantedDay = Math.max(today, wanted.day);
        if (wantedDay == today && wanted.to < secondNow + STEP) {
            wantedDay++;
        }
        day = Math.min(days.length - 1, wantedDay - today);
        loadStarts();
        from = nearest(starts, wanted.from);
        loadEnds();
        to = nearest(ends, wanted.to);
    }

    TimeRange selected() {
        return new TimeRange(days[day], starts[from], ends[to]);
    }

    private boolean isToday() {
        return days[day] == today;
    }

    private void loadStarts() {
        int first = isToday() ? secondNow / STEP + 1 : 0;
        int count = TimeRange.DAY / STEP - first;
        int extra = isToday() ? 1 : 0;
        starts = new int[count + extra];
        for (int i = 0; i < count; i++) {
            starts[i + extra] = (first + i) * STEP;
        }
        if (isToday()) {
            starts[0] = secondNow;
        }
    }

    private void loadEnds() {
        int first = (starts[from] + 2 * STEP - 1) / STEP;
        ends = new int[LATEST / STEP - first + 1];
        for (int i = 0; i < ends.length; i++) {
            ends[i] = (first + i) * STEP;
        }
    }

    private static int nearest(int[] values, int wanted) {
        int best = 0;
        for (int i = 0; i < values.length; i++) {
            if (Math.abs(values[i] - wanted) < Math.abs(values[best] - wanted)) {
                best = i;
            }
        }
        return best;
    }

    void selectDay(int index) {
        TimeRange old = selected();
        day = index;
        loadStarts();
        from = nearest(starts, old.from);
        loadEnds();
        to = nearest(ends, old.to);
    }

    /** Keeps the end, or the length if the new start is past it. */
    void selectFrom(int index) {
        TimeRange old = selected();
        from = index;
        loadEnds();
        to = nearest(ends, starts[from] < old.to ? old.to : starts[from] + old.to - old.from);
    }

    String[] dayNames() {
        String[] names = new String[days.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = Names.formatDate(days[i], today);
        }
        return names;
    }

    String[] startNames() {
        String[] names = names(starts);
        if (isToday()) {
            names[0] = "Now";
        }
        return names;
    }

    String[] endNames() {
        return names(ends);
    }

    private static String[] names(int[] seconds) {
        String[] names = new String[seconds.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = IsraelTime.formatSecondOfDay(seconds[i]);
        }
        return names;
    }
}
