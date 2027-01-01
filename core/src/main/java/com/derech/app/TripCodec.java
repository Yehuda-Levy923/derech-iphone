package com.derech.app;

import java.util.List;
import java.util.Map;

/** Encodes a trip as text that stays valid across restarts and timetable updates. */
final class TripCodec {
    static String encode(Timetable timetable, Trip trip, String name, double[] ends) {
        StringBuilder text = new StringBuilder();
        text.append(name.replace('\n', ' ')).append('\n');
        for (double coordinate : ends) {
            text.append(coordinate).append(' ');
        }
        if (trip.aim != 0) {
            text.append(trip.aim);
        }
        text.append('\n');
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                text.append("w ")
                        .append(leg.metres)
                        .append(' ')
                        .append(leg.from)
                        .append(' ')
                        .append(leg.to)
                        .append(' ')
                        .append(stopCode(timetable, leg.fromStop))
                        .append(' ')
                        .append(stopCode(timetable, leg.toStop));
            } else if (leg.car != null) {
                text.append("c ")
                        .append(leg.from)
                        .append(' ')
                        .append(leg.to)
                        .append(' ')
                        .append(stopCode(timetable, leg.fromStop))
                        .append(' ')
                        .append(stopCode(timetable, leg.toStop))
                        .append(' ')
                        .append(leg.car.isFlexible ? 1 : 0)
                        .append(' ')
                        .append(leg.car.secondsToMeet)
                        .append(' ')
                        .append(leg.car.spareSeconds);
            } else {
                text.append("r ")
                        .append(timetable.routeNumber[timetable.routeOf(leg.line)])
                        .append(' ')
                        .append(IsraelTime.midnight(leg.day) + timetable.tripStart[leg.trip])
                        .append(' ')
                        .append(leg.from)
                        .append(' ')
                        .append(leg.to)
                        .append(' ')
                        .append(stopCode(timetable, leg.fromStop))
                        .append(' ')
                        .append(stopCode(timetable, leg.toStop))
                        .append(' ')
                        .append(leg.board);
            }
            text.append('\n');
        }
        return text.toString();
    }

    private static int stopCode(Timetable timetable, int stop) {
        return stop < 0 ? -1 : timetable.stopCode[stop];
    }

    static final class SavedTrip {
        Trip trip;
        String name;
        double[] ends = new double[4];
    }

    /** Returns null if the timetable no longer has the trip. */
    static SavedTrip decode(Timetable timetable, String text) {
        if (text == null || text.length() == 0) {
            return null;
        }
        try {
            String[] rows = text.split("\n");
            SavedTrip saved = new SavedTrip();
            saved.name = rows[0];
            String[] header = rows[1].trim().split(" ");
            for (int i = 0; i < 4; i++) {
                saved.ends[i] = Double.parseDouble(header[i]);
            }
            saved.trip = new Trip();
            if (header.length > 4) {
                saved.trip.aim = Math.max(0, Math.min(Planner.AIMS - 1, Integer.parseInt(header[4])));
            }
            Map<Integer, List<Integer>> linesByRoute = LiveFeed.linesByRoute(timetable);
            for (int i = 2; i < rows.length; i++) {
                String[] fields = rows[i].split(" ");
                Trip.Leg leg = new Trip.Leg();
                if (fields[0].equals("w")) {
                    leg.walk = true;
                    leg.metres = Integer.parseInt(fields[1]);
                    leg.from = Long.parseLong(fields[2]);
                    leg.to = Long.parseLong(fields[3]);
                    leg.fromStop = stopByCode(timetable, Integer.parseInt(fields[4]));
                    leg.toStop = stopByCode(timetable, Integer.parseInt(fields[5]));
                } else if (fields[0].equals("c")) {
                    leg.from = Long.parseLong(fields[1]);
                    leg.to = Long.parseLong(fields[2]);
                    leg.fromStop = stopByCode(timetable, Integer.parseInt(fields[3]));
                    leg.toStop = stopByCode(timetable, Integer.parseInt(fields[4]));
                    leg.car = new Trip.Car();
                    leg.car.isFlexible = fields[5].equals("1");
                    leg.car.secondsToMeet = Integer.parseInt(fields[6]);
                    leg.car.spareSeconds = Integer.parseInt(fields[7]);
                } else {
                    long[] match = LiveFeed.matchDeparture(
                            timetable,
                            linesByRoute.get(Integer.parseInt(fields[1])),
                            Long.parseLong(fields[2]),
                            60,
                            null);
                    if (match == null) {
                        return null;
                    }
                    leg.line = (int) match[0];
                    leg.trip = (int) match[1];
                    leg.day = (int) match[2];
                    int boardCode = Integer.parseInt(fields[5]);
                    int alightCode = Integer.parseInt(fields[6]);
                    int board = Integer.parseInt(fields[7]);
                    int pattern = timetable.linePattern[leg.line];
                    int n = timetable.patternLength(pattern);
                    if (board >= n || timetable.stopCode[timetable.stopAt(pattern, board)] != boardCode) {
                        board = 0;
                        while (board < n && timetable.stopCode[timetable.stopAt(pattern, board)] != boardCode) {
                            board++;
                        }
                    }
                    int alight = board + 1;
                    while (alight < n && timetable.stopCode[timetable.stopAt(pattern, alight)] != alightCode) {
                        alight++;
                    }
                    if (alight >= n) {
                        return null;
                    }
                    leg.board = board;
                    leg.alight = alight;
                    leg.fromStop = timetable.stopAt(pattern, board);
                    leg.toStop = timetable.stopAt(pattern, alight);
                    leg.from = IsraelTime.midnight(leg.day) + timetable.departure(leg.trip, board);
                    leg.to = IsraelTime.midnight(leg.day) + timetable.arrival(leg.trip, alight);
                }
                saved.trip.legs.add(leg);
            }
            return saved.trip.legs.isEmpty() ? null : saved;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int stopByCode(Timetable timetable, int code) {
        if (code < 0) {
            return -1;
        }
        for (int i = 0; i < timetable.stopCount(); i++) {
            if (timetable.stopCode[i] == code && timetable.isServed(i)) {
                return i;
            }
        }
        return -1;
    }
}
