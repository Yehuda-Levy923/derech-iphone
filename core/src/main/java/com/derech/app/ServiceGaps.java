package com.derech.app;

import java.util.Arrays;

/** Warns when a chosen time has far fewer buses than usual, such as on Shabbat or a holiday. */
final class ServiceGaps {
    private static Timetable cachedTimetable;
    private static int[][] tripsPerHalfHour;

    private static synchronized int[][] countHalfHours(Timetable timetable) {
        if (cachedTimetable == timetable) {
            return tripsPerHalfHour;
        }
        int[][] perHalfHour = new int[63][96];
        for (int x = 0; x < timetable.tripDays.length; x++) {
            int halfHour = Math.min(95, timetable.tripStart[x] / 1800);
            for (long days = timetable.tripDays[x]; days != 0; days &= days - 1) {
                int dayBit = Long.numberOfTrailingZeros(days);
                if (dayBit < 63) {
                    perHalfHour[dayBit][halfHour]++;
                }
            }
        }
        cachedTimetable = timetable;
        tripsPerHalfHour = perHalfHour;
        return perHalfHour;
    }

    /** Returns null if service is normal. */
    static String warningFor(Timetable timetable, long at) {
        int day = IsraelTime.dayOf(at);
        int dayBit = day - timetable.baseDay;
        if (dayBit < 1 || day > timetable.lastDay()) {
            return null;
        }
        int[][] perHalfHour = countHalfHours(timetable);
        int halfHour = IsraelTime.secondOfDay(at) / 1800;
        int here = tripsAround(perHalfHour, dayBit, halfHour);
        int n = 0;
        int[] otherDays = new int[63];
        for (int other = 1; other < timetable.dayCount && other < 63; other++) {
            if (IsraelTime.weekday(timetable.baseDay + other) < 5) {
                otherDays[n++] = tripsAround(perHalfHour, other, halfHour);
            }
        }
        if (n == 0) {
            return null;
        }
        Arrays.sort(otherDays, 0, n);
        int usual = otherDays[n / 2];
        if (usual < 60 || here * 4 > usual) {
            return null;
        }
        int weekday = IsraelTime.weekday(day);
        String why =
                timetable.isHoliday(day) ? "Holiday" : weekday == 6 || weekday == 5 ? "Shabbat" : "Few buses that day";
        return why + ": " + (here * 20 < usual ? "almost nothing runs then" : "far fewer buses run then");
    }

    /** Trips starting within the hour, including those that belong to the previous service day. */
    private static int tripsAround(int[][] perHalfHour, int dayBit, int halfHour) {
        int n = 0;
        for (int k = halfHour - 1; k <= halfHour + 1; k++) {
            if (k >= 0 && k < 96) {
                n += perHalfHour[dayBit][k];
            }
            if (dayBit > 0 && k + 48 < 96) {
                n += perHalfHour[dayBit - 1][k + 48];
            }
        }
        return n;
    }
}
