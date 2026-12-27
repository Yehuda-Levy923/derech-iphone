package com.derech.app;

/**
 * The days, hours and minutes on offer in the time picker. Only real, upcoming times can be chosen,
 * also when the clocks change.
 */
final class TimeChoice {
    final long first;
    final long last;
    final int[] days;
    int day;
    long[] hours;
    int hour;
    int[] minutes;
    int minute;

    TimeChoice(long now, int lastDay, long at) {
        first = (now + 59) / 60 * 60;
        int today = IsraelTime.dayOf(first);
        int n = Math.max(1, lastDay - today + 1);
        last = IsraelTime.wallMidnight(today + n) - 60;
        days = new int[n];
        for (int i = 0; i < n; i++) {
            days[i] = today + i;
        }
        select(Math.max(first, Math.min(last, at)));
    }

    long selected() {
        return hours[hour] + minutes[minute] * 60L;
    }

    private void select(long at) {
        day = Math.max(0, Math.min(days.length - 1, IsraelTime.dayOf(at) - days[0]));
        loadHours();
        hour = 0;
        for (int i = 0; i < hours.length; i++) {
            if (hours[i] <= at) {
                hour = i;
            }
        }
        loadMinutes();
        minute = 0;
        for (int i = 0; i < minutes.length; i++) {
            if (hours[hour] + minutes[i] * 60L <= at) {
                minute = i;
            }
        }
    }

    private void loadHours() {
        long dayStart = IsraelTime.wallMidnight(days[day]);
        long dayEnd = IsraelTime.wallMidnight(days[day] + 1);
        IntList offsets = new IntList(26);
        for (long hourStart = dayStart; hourStart < dayEnd; hourStart += 3600) {
            if (hourStart + 3540 >= first) {
                offsets.add((int) ((hourStart - dayStart) / 3600));
            }
        }
        hours = new long[offsets.size];
        for (int i = 0; i < offsets.size; i++) {
            hours[i] = dayStart + offsets.items[i] * 3600L;
        }
    }

    private void loadMinutes() {
        int from = (int) Math.max(0, (first - hours[hour]) / 60);
        minutes = new int[60 - from];
        for (int i = 0; i < minutes.length; i++) {
            minutes[i] = from + i;
        }
    }

    /** Keeps the time of day, or uses the nearest one still available. */
    void selectDay(int index) {
        int wantedHour = IsraelTime.hourOf(hours[hour]);
        int wantedMinute = minutes[minute];
        day = index;
        loadHours();
        hour = 0;
        for (int k = 0; k < hours.length; k++) {
            if (IsraelTime.hourOf(hours[k]) <= wantedHour) {
                hour = k;
            }
        }
        for (int k = hours.length - 1; k >= 0; k--) {
            if (IsraelTime.hourOf(hours[k]) == wantedHour) {
                hour = k;
            }
        }
        selectMinute(wantedMinute);
    }

    void selectHour(int index) {
        int wantedMinute = minutes[minute];
        hour = index;
        selectMinute(wantedMinute);
    }

    private void selectMinute(int wanted) {
        loadMinutes();
        minute = 0;
        for (int k = 0; k < minutes.length; k++) {
            if (minutes[k] <= wanted) {
                minute = k;
            }
        }
    }

    String[] dayNames() {
        String[] names = new String[days.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = Names.formatDate(days[i], days[0]);
        }
        return names;
    }

    String[] hourNames() {
        String[] names = new String[hours.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = IsraelTime.hourName(hours[i]);
            if (i > 0 && IsraelTime.hourOf(hours[i]) == IsraelTime.hourOf(hours[i - 1])) {
                names[i] += " again";
            }
        }
        return names;
    }

    String[] minuteNames() {
        String[] names = new String[minutes.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = (minutes[i] < 10 ? "0" : "") + minutes[i];
        }
        return names;
    }
}
