package com.derech.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Pieces that several screens share. */
final class Show {
    static Json stop(Timetable timetable, int stop) {
        return Json.object()
                .put("i", stop)
                .put("name", Names.stopName(timetable, stop))
                .put("code", timetable.stopCode[stop])
                .put("city", Names.cityName(timetable, stop))
                .put("platform", timetable.text(timetable.stopPlatform[stop]))
                .put("lat", timetable.stopLat[stop] / 1e6)
                .put("lon", timetable.stopLon[stop] / 1e6);
    }

    /** The number on the bus, in the operator's color. */
    static Json badge(Timetable timetable, int route) {
        return Json.object()
                .put("text", Names.lineName(timetable, route))
                .put("color", color(timetable, route));
    }

    static String color(Timetable timetable, int route) {
        String hex = Integer.toHexString(Names.operatorColor(timetable, route) & 0xFFFFFF | 0x1000000);
        return "#" + hex.substring(1);
    }

    /** For example "4 min", "15:20" or "Sun 6:05". */
    static String timeUntil(long at, long now) {
        long seconds = at - now;
        if (seconds < 45) {
            return "now";
        }
        if (seconds < 3600) {
            return Math.max(1, seconds / 60) + " min";
        }
        return (IsraelTime.dayOf(at) == IsraelTime.dayOf(now)
                        ? ""
                        : Names.shortDayName(IsraelTime.weekday(IsraelTime.dayOf(at))) + " ")
                + IsraelTime.formatTime(at);
    }

    /** Walking minutes to nearby places, or the distance to others. Null if it is unknown or far away. */
    static String distance(int metres) {
        return metres < 0 || metres >= 20000
                ? null
                : metres <= 3000
                        ? Names.formatMinutes(Math.max(60, (long) (metres / Settings.speed()))) + " walk"
                        : Names.formatDistance(metres);
    }

    static int metresTo(Timetable timetable, int stop, double[] here) {
        return here == null
                ? -1
                : (int) (Math.hypot(
                                timetable.stopX[stop] - Timetable.toX(here[1]),
                                timetable.stopY[stop] - Timetable.toY(here[0]))
                        * Planner.DETOUR);
    }

    /** What identifies one bus on one day. */
    private static Json putRun(Json json, int line, int trip, int day, int position) {
        return json.put("line", line).put("trip", trip).put("day", day).put("at", position);
    }

    static Json run(int line, int trip, int day, int position) {
        return putRun(Json.object(), line, trip, day, position);
    }

    /** A departure in short, for rows with several. */
    static Json departure(Timetable timetable, Lines.Departure departure, long now) {
        int pattern = timetable.linePattern[departure.line];
        return Json.object()
                .put("badge", badge(timetable, timetable.routeOf(departure.line)))
                .put("in", timeUntil(departure.expected, now))
                .put("live", departure.live)
                .put("to", Names.destination(timetable, pattern))
                .put("stop", stop(timetable, timetable.stopAt(pattern, departure.position)));
    }

    static String usualDelay(Timetable timetable, int line, int trip, int day, int at) {
        String text = UsualDelays.describe(Live.usualDelays.get(timetable, line, trip, day, at));
        return text == null ? null : text + " at this hour";
    }

    static Json doubt(MissChance.Doubt doubt) {
        return doubt == null
                ? null
                : Json.object().put("text", doubt.text).put("strong", doubt.isStrong());
    }

    /** One line in one direction at one stop, with its next two departures. */
    static Json board(Lines lines, LineAtStop board, long now) {
        Timetable timetable = lines.timetable;
        Json departures = Json.array();
        for (int i = 0; i < board.departures.size(); i++) {
            departures.add(departure(timetable, board.departures.get(i), now));
        }
        return Json.object()
                .put("id", board.id(lines))
                .put("badge", badge(timetable, board.line.route))
                .put("to", board.destination(timetable))
                .put("stop", stop(timetable, board.stop))
                .put("distance", distance(board.metres))
                .put("departures", departures);
    }

    /** A line or stop in the search results, with its next departures. */
    static Json next(Lines lines, NextDepartures next, long now) {
        Timetable timetable = lines.timetable;
        Json departures = Json.array();
        for (int i = 0; i < next.departures.size(); i++) {
            Json departure = departure(timetable, next.departures.get(i), now);
            if (next.line != null) {
                departure.put("distance", distance(next.metresToStops.get(i)));
            }
            departures.add(departure);
        }
        Json json = Json.object()
                .put("title", next.title)
                .put("subtitle", next.subtitle)
                .put("distance", distance(next.metres))
                .put("departures", departures);
        if (next.line == null) {
            return json.put("stop", stop(timetable, next.stop));
        }
        return json.put("key", lines.key(next.line))
                .put("badge", badge(timetable, next.line.route))
                .put(
                        "operator",
                        timetable.routeType[next.line.route] == 3
                                ? null
                                : Names.lineDescription(timetable, next.line.route));
    }

    static Json line(Lines lines, Lines.Line line) {
        return Json.object()
                .put("key", lines.key(line))
                .put("badge", badge(lines.timetable, line.route))
                .put("ends", lines.endsLabel(line))
                .put("operator", Names.lineDescription(lines.timetable, line.route));
    }

    static String lineNumbers(Lines lines, int stop) {
        StringBuilder text = new StringBuilder();
        int count = 0;
        for (Lines.Line line : lines.linesAt(stop)) {
            if (count++ == 14) {
                return text.append(" …").toString();
            }
            text.append(text.length() == 0 ? "" : "  ").append(Names.lineName(lines.timetable, line.route));
        }
        return text.toString();
    }

    static List<LiveFeed.Eta> freshArrivals() {
        List<LiveFeed.Eta> etas = Live.arrivals();
        return etas.isEmpty() ? new ArrayList<LiveFeed.Eta>() : etas;
    }

    /** A row of the departure board of one stop. */
    static Json departureRow(Timetable timetable, Lines.Departure departure, long now, boolean wholeDay) {
        int pattern = timetable.linePattern[departure.line];
        Json row = run(departure.line, departure.trip, departure.day, departure.position)
                .put("badge", badge(timetable, timetable.routeOf(departure.line)))
                .put("to", Names.destination(timetable, pattern))
                .put("live", departure.live)
                .put("gone", departure.gone)
                .put("scheduled", IsraelTime.formatTime(departure.scheduled))
                .put("expected", IsraelTime.formatTime(departure.expected));
        if (wholeDay) {
            return row;
        }
        long in = departure.expected - now;
        row.put(
                "in",
                in < 45
                        ? "Now"
                        : in < 3600
                                ? Math.max(1, in / 60) + " min"
                                : IsraelTime.formatTime(departure.expected));
        row.put("soon", in < 1800);
        String detail = departure.live
                ? "scheduled "
                        + IsraelTime.formatTime(departure.scheduled)
                        + ", "
                        + Names.describeDelay(departure.expected - departure.scheduled)
                : "";
        int day = IsraelTime.dayOf(departure.expected);
        if (day != IsraelTime.dayOf(now)) {
            detail = Names.formatDate(day, IsraelTime.dayOf(now)) + (detail.length() > 0 ? ", " + detail : "");
        }
        MissChance.Doubt doubt = MissChance.doubtAbout(
                timetable, Live.feed(), departure.line, departure.trip, departure.day, departure.predicted, now);
        return row.put("detail", detail)
                .put("doubt", doubt(doubt))
                .put(
                        "usual",
                        doubt == null && !departure.live && in < 7200
                                ? usualDelay(
                                        timetable,
                                        departure.line,
                                        departure.trip,
                                        departure.day,
                                        departure.position)
                                : null);
    }

    static Map<Long, Long> arrivals(Timetable timetable, int stop) {
        return Live.arrivalsAt(timetable, stop);
    }
}
