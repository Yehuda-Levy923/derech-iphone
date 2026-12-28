package com.derech.app;

import java.util.Arrays;

/** The days and half hours on offer when choosing a range of times to leave, on one day or on several. */
final class RangeChoice {
    static final int STEP = 1800;
    // The last buses of a day leave after midnight.
    private static final int LATEST = 28 * 3600;

    private final int today;
    private final int secondNow;
    final int[] days;
    int day;
    /** The coming week, which several days are chosen from. Doesn't include today, since it has partly passed. */
    final int[] week;

    final boolean[] isPicked;
    boolean isSeveralDays;
    int[] starts;
    int from;
    int[] ends;
    int to;

    /**
     * Starts at the given range, or on the next day if it has passed today.
     *
     * @param weekdays the ones to start with when choosing several days, one bit each from Sunday
     */
    RangeChoice(long now, int lastDay, TimeRange wanted, int weekdays) {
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
        week = new int[Math.max(0, Math.min(7, lastDay - today))];
        isPicked = new boolean[week.length];
        int picked = 0;
        for (int i = 0; i < week.length; i++) {
            week[i] = today + 1 + i;
            isPicked[i] = wanted.isSeveralDays()
                    ? Arrays.binarySearch(wanted.days, week[i]) >= 0
                    : (weekdays >> IsraelTime.weekday(week[i]) & 1) != 0;
            picked += isPicked[i] ? 1 : 0;
        }
        if (picked == 0 && week.length > 0) {
            isPicked[0] = true;
        }
        isSeveralDays = wanted.isSeveralDays() && week.length > 1;
        loadStarts();
        from = nearest(starts, wanted.from);
        loadEnds();
        to = nearest(ends, wanted.to);
    }

    TimeRange selected() {
        return new TimeRange(selectedDays(), starts[from], ends[to]);
    }

    int[] selectedDays() {
        if (!isSeveralDays) {
            return new int[] {days[day]};
        }
        int[] picked = new int[week.length];
        int count = 0;
        for (int i = 0; i < week.length; i++) {
            if (isPicked[i]) {
                picked[count++] = week[i];
            }
        }
        return Arrays.copyOf(picked, count);
    }

    private boolean isToday() {
        return !isSeveralDays && days[day] == today;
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
        loadHours(old);
    }

    void selectSeveralDays(boolean isSeveral) {
        TimeRange old = selected();
        isSeveralDays = isSeveral;
        loadHours(old);
    }

    /** Adds a day of the coming week or takes it out. At least one stays. */
    void togglePicked(int index) {
        isPicked[index] = !isPicked[index];
        if (selectedDays().length == 0) {
            isPicked[index] = true;
        }
    }

    private void loadHours(TimeRange old) {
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
