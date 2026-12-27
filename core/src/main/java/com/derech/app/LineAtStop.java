package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** One line in one direction at one stop. */
final class LineAtStop {
    final Lines.Line line;
    final List<Integer> patterns;
    final int stop;
    List<Lines.Departure> departures = new ArrayList<>();
    // Distance from the user, or -1 if unknown.
    int metres = -1;

    LineAtStop(Lines.Line line, List<Integer> patterns, int stop) {
        this.line = line;
        this.patterns = patterns;
        this.stop = stop;
    }

    String destination(Timetable timetable) {
        for (int pattern : patterns) {
            if (positionOf(timetable, pattern, stop) >= 0) {
                return Names.destination(timetable, pattern);
            }
        }
        return Names.destination(timetable, patterns.get(0));
    }

    /** Index of a stop in a pattern if passengers can board there, or -1. */
    static int positionOf(Timetable timetable, int pattern, int stop) {
        for (int i = 0; i + 1 < timetable.patternLength(pattern); i++) {
            if (timetable.stopAt(pattern, i) == stop
                    && (timetable.patternFlags[timetable.patternStart[pattern] + i] & Timetable.PICKUP) != 0) {
                return i;
            }
        }
        return -1;
    }

    /** Stops where passengers can board, in the order of the busiest pattern. */
    static List<Integer> stopsOf(Timetable timetable, List<Integer> dir) {
        List<Integer> list = new ArrayList<>();
        int pattern = dir.get(0);
        for (int i = 0; i + 1 < timetable.patternLength(pattern); i++) {
            if ((timetable.patternFlags[timetable.patternStart[pattern] + i] & Timetable.PICKUP) != 0
                    && !list.contains(timetable.stopAt(pattern, i))) {
                list.add(timetable.stopAt(pattern, i));
            }
        }
        return list;
    }

    /** The nearest stop that most trips in this direction serve, or -1. */
    static int nearestStop(Lines lines, List<Integer> dir, int x, int y) {
        Timetable timetable = lines.timetable;
        int best = -1;
        double nearestDistance = Double.MAX_VALUE;
        for (int pattern : dir) {
            if (pattern != dir.get(0) && lines.tripCount(pattern) * 2 < lines.tripCount(dir.get(0))) {
                continue;
            }
            for (int i = 0; i + 1 < timetable.patternLength(pattern); i++) {
                int stop = timetable.stopAt(pattern, i);
                double distance = Math.hypot(timetable.stopX[stop] - x, timetable.stopY[stop] - y);
                if (distance < nearestDistance
                        && (timetable.patternFlags[timetable.patternStart[pattern] + i] & Timetable.PICKUP) != 0) {
                    nearestDistance = distance;
                    best = stop;
                }
            }
        }
        return best;
    }

    /**
     * Both directions of a line at the given stop, or at the one nearest the user. A direction that
     * doesn't serve the stop uses its own nearest stop, usually the one across the road.
     */
    static List<LineAtStop> bothWays(Lines lines, Lines.Line line, int stop, List<Integer> way, double[] here) {
        Timetable timetable = lines.timetable;
        List<LineAtStop> out = new ArrayList<>();
        if (stop < 0 && here == null) {
            return out;
        }
        int x = stop >= 0 ? timetable.stopX[stop] : Timetable.toX(here[1]);
        int y = stop >= 0 ? timetable.stopY[stop] : Timetable.toY(here[0]);
        for (List<Integer> patterns : lines.directions(line)) {
            boolean stops = false;
            if (stop >= 0) {
                for (int pattern : patterns) {
                    stops |= positionOf(timetable, pattern, stop) >= 0;
                }
            }
            int nearest = stops ? stop : nearestStop(lines, patterns, x, y);
            if (nearest < 0) {
                continue;
            }
            LineAtStop pattern = new LineAtStop(line, patterns, nearest);
            if (here != null) {
                pattern.metres = (int) (Math.hypot(
                                timetable.stopX[nearest] - Timetable.toX(here[1]),
                                timetable.stopY[nearest] - Timetable.toY(here[0]))
                        * Planner.DETOUR);
            }
            if (stops && (way == null || way.equals(patterns))) {
                out.add(0, pattern);
            } else {
                out.add(pattern);
            }
        }
        return out;
    }

    /** Loads the next departures, up to a week ahead. */
    LineAtStop load(Lines lines, LiveFeed live, List<LiveFeed.Eta> etas, long now, int max) {
        Timetable timetable = lines.timetable;
        Map<Long, Long> eta = etas == null || etas.isEmpty()
                ? null
                : LiveFeed.arrivalsByTrip(timetable, etas, timetable.stopCode[stop]);
        List<Integer> here = new ArrayList<>();
        for (int pattern : patterns) {
            if (positionOf(timetable, pattern, stop) >= 0) {
                here.add(pattern);
            }
        }
        List<Lines.Departure> departures = new ArrayList<>();
        int today = IsraelTime.dayOf(now);
        for (int day = today - 1; day <= today + 7; day++) {
            if (day > today + 1 && departures.size() >= max) {
                break;
            }
            for (Lines.Departure departure : lines.departuresOn(here, stop, day, live, eta, now)) {
                if (!departure.gone && departure.expected >= now - 45) {
                    departures.add(departure);
                }
            }
        }
        Collections.sort(departures, (a, b) -> a.expected < b.expected ? -1 : a.expected > b.expected ? 1 : 0);
        this.departures =
                departures.size() > max ? new ArrayList<Lines.Departure>(departures.subList(0, max)) : departures;
        return this;
    }

    /** Built from the stop code, destination and line name, so it survives a timetable update. */
    String id(Lines lines) {
        int pattern = patterns.get(0);
        return lines.timetable.stopCode[stop]
                + "\t"
                + lines.timetable.text(lines.timetable
                        .stopName[lines.timetable.stopAt(pattern, lines.timetable.patternLength(pattern) - 1)])
                + "\t"
                + lines.key(line);
    }

    /** Returns null if the timetable no longer has it. */
    static LineAtStop byId(Lines lines, String id) {
        String[] parts = id.split("\t", 3);
        if (parts.length < 3) {
            return null;
        }
        Timetable timetable = lines.timetable;
        Lines.Line line = lines.lineByKey(parts[2]);
        if (line == null) {
            return null;
        }
        LineAtStop best = null;
        for (List<Integer> patterns : lines.directions(line)) {
            for (int pattern : patterns) {
                for (int i = 0; i + 1 < timetable.patternLength(pattern); i++) {
                    int stop = timetable.stopAt(pattern, i);
                    if (!String.valueOf(timetable.stopCode[stop]).equals(parts[0])
                            || (timetable.patternFlags[timetable.patternStart[pattern] + i] & Timetable.PICKUP) == 0) {
                        continue;
                    }
                    int main = patterns.get(0);
                    boolean same = timetable
                            .text(timetable.stopName[timetable.stopAt(main, timetable.patternLength(main) - 1)])
                            .equals(parts[1]);
                    if (same) {
                        return new LineAtStop(line, patterns, stop);
                    }
                    if (best == null) {
                        best = new LineAtStop(line, patterns, stop);
                    }
                }
            }
        }
        return best;
    }

    /** Handles queries such as "18 3296" and "18 herzl". */
    static List<LineAtStop> search(Lines lines, String query, double[] here, int max) {
        Timetable timetable = lines.timetable;
        List<LineAtStop> out = new ArrayList<>();
        String text = Names.normalize(query)
                .replaceFirst("^(?:line|bus|קו) ", "")
                .replaceFirst("^(\\S+) (?:at|from|stop|station|תחנה|מתחנה) ", "$1 ");
        String[] words = text.split(" ");
        if (words.length < 2 || words[0].length() == 0 || !Character.isDigit(words[0].charAt(0))) {
            return out;
        }
        List<double[]> far = new ArrayList<>();
        for (Lines.Line line : lines.lines) {
            if (!Names.normalize(timetable.text(timetable.routeShortName[line.route]))
                    .equals(words[0])) {
                continue;
            }
            for (List<Integer> patterns : lines.directions(line)) {
                for (int stop : stopsOf(timetable, patterns)) {
                    boolean ok = words.length == 2 && words[1].equals(String.valueOf(timetable.stopCode[stop]));
                    if (!ok) {
                        String stopWords = " "
                                + Names.normalize(timetable.text(timetable.stopName[stop]))
                                + " "
                                + (timetable.stopNameEn[stop] < 0
                                        ? ""
                                        : Names.normalize(timetable.text(timetable.stopNameEn[stop])));
                        ok = true;
                        for (int i = 1; i < words.length && ok; i++) {
                            ok = stopWords.contains(" " + words[i]);
                        }
                    }
                    if (!ok) {
                        continue;
                    }
                    double distance = here == null
                            ? 0
                            : Math.hypot(
                                    timetable.stopX[stop] - Timetable.toX(here[1]),
                                    timetable.stopY[stop] - Timetable.toY(here[0]));
                    LineAtStop pattern = new LineAtStop(line, patterns, stop);
                    if (here != null) {
                        pattern.metres = (int) (distance * Planner.DETOUR);
                    }
                    int insertAt = out.size();
                    while (insertAt > 0 && far.get(insertAt - 1)[0] > distance) {
                        insertAt--;
                    }
                    out.add(insertAt, pattern);
                    far.add(insertAt, new double[] {distance});
                    if (out.size() > max) {
                        out.remove(max);
                        far.remove(max);
                    }
                }
            }
        }
        return out;
    }
}
