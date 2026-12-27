package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Search for places, lines and stops. */
final class BrowseViews {
    private static final int NO_PLACE = Integer.MIN_VALUE;

    private final Timetable timetable;
    private final Lines lines;
    private final long now = Live.now();

    // Stops whose predictions would make the last view more accurate.
    private final List<Integer> codes = new ArrayList<>();

    BrowseViews(Timetable timetable, Lines lines) {
        this.timetable = timetable;
        this.lines = lines;
    }

    private Lines.SearchResult search(String query, int max, double[] here) {
        return lines.search(
                query,
                max,
                here == null ? NO_PLACE : Timetable.toX(here[1]),
                here == null ? 0 : Timetable.toY(here[0]));
    }

    private void addCode(int stop) {
        int code = timetable.stopCode[stop];
        if (code > 0 && !codes.contains(code) && codes.size() < 25) {
            codes.add(code);
        }
    }

    private Json withCodes(Json json) {
        Json list = Json.array();
        for (int code : codes) {
            list.add(code);
        }
        return json.put("codes", list);
    }

    private Json boards(List<LineAtStop> boards, int departures) {
        Json json = Json.array();
        for (LineAtStop board : boards) {
            addCode(board.stop);
            json.add(Show.board(lines, load(board, departures), now));
        }
        return json;
    }

    private LineAtStop load(LineAtStop board, int departures) {
        return board.load(lines, Live.feed(), Live.arrivals(), now, departures);
    }

    /** Stops to go to, and "18 3296" as the next times of that bus. */
    Json places(String query, double[] here, boolean withBuses) {
        Json stops = Json.array();
        for (int stop : search(query, 12, here).stops) {
            stops.add(Show.stop(timetable, stop).put("lines", Show.lineNumbers(lines, stop)));
        }
        List<LineAtStop> buses = withBuses
                ? LineAtStop.search(lines, query, here, 4)
                : Collections.<LineAtStop>emptyList();
        return withCodes(Json.object().put("stops", stops).put("buses", boards(buses, 2)));
    }

    /** The buses kept on the first screen. */
    Json starred(List<String> ids, double[] here) {
        List<LineAtStop> boards = new ArrayList<>();
        for (String id : ids) {
            LineAtStop board = boards.size() < 5 ? LineAtStop.byId(lines, id) : null;
            if (board != null) {
                board.metres = Show.metresTo(timetable, board.stop, here);
                boards.add(board);
            }
        }
        return withCodes(Json.object().put("boards", boards(boards, 2)));
    }

    private Json ofLine(Lines.Line line, double[] here) {
        return next(NextDepartures.ofLine(lines, line, Live.feed(), Live.arrivals(), here, now));
    }

    private NextDepartures atStop(int stop, double[] here) {
        return NextDepartures.atStop(lines, stop, Live.feed(), Live.arrivals(), here, now);
    }

    private Json next(NextDepartures next) {
        for (Lines.Departure departure : next.departures) {
            addCode(timetable.stopAt(timetable.linePattern[departure.line], departure.position));
        }
        return Show.next(lines, next, now);
    }

    Json lines(String query, double[] here, List<String> stars) {
        Json matches = Json.array();
        Json nearby = Json.array();
        if (query.length() > 0) {
            Lines.SearchResult found = search(query, 25, here);
            for (Lines.Line line : found.lines) {
                matches.add(ofLine(line, here));
            }
            return withCodes(Json.object()
                    .put("boards", boards(LineAtStop.search(lines, query, here, 6), 2))
                    .put("matches", matches)
                    .put("nearby", nearby)
                    .put("other", found.stops.size()));
        }
        List<Lines.Line> seen = new ArrayList<>();
        for (String key : stars) {
            Lines.Line line = lines.lineByKey(key);
            if (line != null) {
                seen.add(line);
                matches.add(ofLine(line, here));
            }
        }
        if (here != null) {
            int near = 0;
            int[] closest = lines.closestStops(here[0], here[1], 12);
            for (int i = 0; i < closest.length; i += 2) {
                for (Lines.Line line : lines.linesAt(closest[i])) {
                    if (near < 15 && !seen.contains(line)) {
                        seen.add(line);
                        nearby.add(ofLine(line, here));
                        near++;
                    }
                }
            }
        }
        return withCodes(Json.object()
                .put("boards", Json.array())
                .put("matches", matches)
                .put("nearby", nearby)
                .put("other", 0));
    }

    Json stops(String query, double[] here, List<String> stars) {
        Json matches = Json.array();
        Json nearby = Json.array();
        int other = 0;
        if (query.length() > 0) {
            Lines.SearchResult found = search(query, 25, here);
            other = found.lines.size();
            // Stops where passengers can only get off come last.
            List<NextDepartures> last = new ArrayList<>();
            for (int stop : found.stops) {
                NextDepartures next = atStop(stop, here);
                if (next.departures.isEmpty()) {
                    last.add(next);
                } else {
                    matches.add(next(next));
                }
            }
            for (NextDepartures next : last) {
                matches.add(next(next));
            }
        } else {
            for (String code : stars) {
                int stop = stopByCode(Integer.parseInt(code));
                if (stop >= 0) {
                    matches.add(next(atStop(stop, here)));
                }
            }
            if (here != null) {
                int[] closest = lines.closestStops(here[0], here[1], 12);
                for (int i = 0; i < closest.length; i += 2) {
                    nearby.add(next(atStop(closest[i], here)));
                }
            }
        }
        return withCodes(Json.object()
                .put("boards", Json.array())
                .put("matches", matches)
                .put("nearby", nearby)
                .put("other", other));
    }

    Json mapStop(int stop, double[] here) {
        return withCodes(next(atStop(stop, here)));
    }

    int stopByCode(int code) {
        for (int stop = 0; stop < timetable.stopCount(); stop++) {
            if (timetable.stopCode[stop] == code && timetable.isServed(stop)) {
                return stop;
            }
        }
        return -1;
    }

    /** What to choose from on the screen for the next bus at a stop: kept, recent and nearby lines. */
    Json nextBusLines(String query, int atStop, double[] here, List<String> kept, List<String> recent) {
        Json matches = Json.array();
        List<LineAtStop> starred = new ArrayList<>();
        List<LineAtStop> lately = new ArrayList<>();
        List<Lines.Line> found = new ArrayList<>();
        if (atStop >= 0) {
            for (Lines.Line line : lines.linesAt(atStop)) {
                if (Names.normalize(Names.lineName(timetable, line.route)).startsWith(Names.normalize(query))
                        && servesStop(line, atStop)) {
                    found.add(line);
                }
            }
        } else if (query.length() > 0) {
            starred.addAll(LineAtStop.search(lines, query, here, 6));
            found.addAll(search(query, 20, here).lines);
        } else {
            for (String id : kept) {
                LineAtStop board = LineAtStop.byId(lines, id);
                if (board != null) {
                    starred.add(board);
                }
            }
            for (String id : recent) {
                LineAtStop board = kept.contains(id) ? null : LineAtStop.byId(lines, id);
                if (board != null) {
                    lately.add(board);
                }
            }
            int[] closest = here == null ? new int[0] : lines.closestStops(here[0], here[1], 14);
            for (int i = 0; i < closest.length; i += 2) {
                for (Lines.Line line : lines.linesAt(closest[i])) {
                    if (!found.contains(line) && found.size() < 25) {
                        found.add(line);
                    }
                }
            }
        }
        for (Lines.Line line : found) {
            matches.add(Show.line(lines, line));
        }
        return withCodes(Json.object()
                .put("boards", boards(starred, 2))
                .put("recent", boards(lately, 2))
                .put("matches", matches));
    }

    boolean servesStop(Lines.Line line, int stop) {
        for (int pattern : line.patterns) {
            if (LineAtStop.positionOf(timetable, pattern, stop) >= 0) {
                return true;
            }
        }
        return false;
    }

    private Json stopRow(int stop, int way, double[] here, String subtitle) {
        int metres = Show.metresTo(timetable, stop, here);
        return Show.stop(timetable, stop)
                .put("way", way)
                .put("subtitle", subtitle)
                .put("distance", metres < 3000 ? Show.distance(metres) : null);
    }

    /** Stops to choose from when no line is chosen yet. */
    Json nextBusStops(String query, double[] here) {
        List<Integer> found = new ArrayList<>();
        if (query.length() > 0) {
            found.addAll(search(query, 25, here).stops);
        } else if (here != null) {
            int[] closest = lines.closestStops(here[0], here[1], 14);
            for (int i = 0; i < closest.length; i += 2) {
                found.add(closest[i]);
            }
        }
        Json stops = Json.array();
        for (int stop : found) {
            if (!lines.linesAt(stop).isEmpty()) {
                stops.add(stopRow(
                        stop, -1, here, Names.cityName(timetable, stop) + ", buses " + Show.lineNumbers(lines, stop)));
            }
        }
        return Json.object().put("stops", stops);
    }

    /** The stops of a line, by direction or by name. */
    Json lineStops(String key, String query, int way, double[] here) {
        Lines.Line line = lines.lineByKey(key);
        if (line == null) {
            return null;
        }
        List<List<Integer>> directions = lines.directions(line);
        Json stops = Json.array();
        if (query.length() > 0) {
            int matches = 0;
            for (int direction = 0; direction < directions.size(); direction++) {
                for (int stop : LineAtStop.stopsOf(timetable, directions.get(direction))) {
                    if (matchesStop(stop, Names.normalize(query)) && matches++ < 60) {
                        stops.add(stopRow(
                                stop,
                                direction,
                                here,
                                "to "
                                        + Names.destination(
                                                timetable, directions.get(direction).get(0))));
                    }
                }
            }
            return Json.object().put("stops", stops);
        }
        way = Math.max(0, Math.min(way, directions.size() - 1));
        Json ways = Json.array();
        for (List<Integer> direction : directions) {
            ways.add("To " + Names.destination(timetable, direction.get(0)));
        }
        List<Integer> served = LineAtStop.stopsOf(timetable, directions.get(way));
        for (int stop : served) {
            stops.add(stopRow(stop, way, here, null));
        }
        Json near = Json.array();
        if (here != null) {
            List<Integer> sorted = new ArrayList<>(served);
            Collections.sort(
                    sorted,
                    (a, b) -> Integer.compare(
                            Show.metresTo(timetable, a, here), Show.metresTo(timetable, b, here)));
            for (int i = 0; i < 3 && i < sorted.size(); i++) {
                near.add(stopRow(sorted.get(i), way, here, null));
            }
        }
        return Json.object()
                .put("ways", ways)
                .put("way", way)
                .put("near", near)
                .put("stops", stops);
    }

    private boolean matchesStop(int stop, String query) {
        String searchable = " "
                + Names.normalize(timetable.text(timetable.stopName[stop]))
                + " "
                + (timetable.stopNameEn[stop] < 0
                        ? ""
                        : Names.normalize(timetable.text(timetable.stopNameEn[stop])))
                + " "
                + Names.normalize(Names.cityName(timetable, stop))
                + " "
                + timetable.stopCode[stop];
        for (String word : query.split(" ")) {
            if (!searchable.contains(" " + word)) {
                return false;
            }
        }
        return true;
    }

    /** The next times of a line both ways at a stop, or at the one nearest the user. */
    Json nextTimes(String key, int stop, int way, String id, double[] here) {
        Lines.Line line = null;
        List<Integer> direction = null;
        if (id.length() > 0) {
            LineAtStop board = LineAtStop.byId(lines, id);
            if (board == null) {
                return null;
            }
            line = board.line;
            stop = board.stop;
            direction = board.patterns;
        } else {
            line = lines.lineByKey(key);
            if (line == null) {
                return null;
            }
            List<List<Integer>> directions = lines.directions(line);
            direction = way >= 0 && way < directions.size() ? directions.get(way) : null;
        }
        Json boards = Json.array();
        for (LineAtStop board : LineAtStop.bothWays(lines, line, stop, direction, here)) {
            addCode(board.stop);
            load(board, 4);
            Json times = Json.array();
            for (Lines.Departure departure : board.departures) {
                times.add(time(departure));
            }
            boards.add(Json.object()
                    .put("id", board.id(lines))
                    .put("badge", Show.badge(timetable, line.route))
                    .put("to", board.destination(timetable))
                    .put("way", lines.directions(line).indexOf(board.patterns))
                    .put("pattern", board.patterns.get(0))
                    .put("stop", Show.stop(timetable, board.stop))
                    .put("distance", Show.distance(board.metres))
                    .put("times", times));
        }
        return withCodes(Json.object()
                .put("line", Show.line(lines, line))
                .put("stop", stop < 0 ? null : Show.stop(timetable, stop))
                .put("boards", boards));
    }

    private Json time(Lines.Departure departure) {
        boolean soon = departure.expected - now < 3600;
        MissChance.Doubt doubt = MissChance.doubtAbout(
                timetable,
                Live.feed(),
                departure.line,
                departure.trip,
                departure.day,
                departure.predicted,
                now);
        return Show.run(departure.line, departure.trip, departure.day, departure.position)
                .put("in", Show.timeUntil(departure.expected, now))
                .put("live", departure.live)
                .put("doubtful", doubt != null && doubt.isStrong())
                .put(
                        "status",
                        departure.live
                                ? "● live, "
                                        + (soon ? IsraelTime.formatTime(departure.expected) + ", " : "")
                                        + (Math.abs(departure.expected - departure.scheduled) < 60
                                                ? "on time"
                                                : "timetable " + IsraelTime.formatTime(departure.scheduled))
                                : "○ timetable"
                                        + (soon ? " " + IsraelTime.formatTime(departure.scheduled) : ""));
    }

    /** The departures of one stop, coming up or for a whole day. */
    Json stop(int stop, int day, List<Integer> onlyLines, int max, double[] here) {
        addCode(stop);
        boolean wholeDay = day > 0;
        List<Lines.Departure> departures = wholeDay
                ? lines.stopDeparturesOn(stop, day, Live.feed(), Show.arrivals(timetable, stop), now)
                : lines.nextDepartures(stop, Live.feed(), Show.arrivals(timetable, stop), now, 200);
        Json rows = Json.array();
        int count = 0;
        for (Lines.Departure departure : departures) {
            if (!onlyLines.isEmpty()
                    && !onlyLines.contains(lines.byPattern[timetable.linePattern[departure.line]])) {
                continue;
            }
            if (count++ < max) {
                rows.add(Show.departureRow(timetable, departure, now, wholeDay));
            }
        }
        Json chips = Json.array();
        for (Lines.Line line : lines.linesAt(stop)) {
            chips.add(Json.object()
                    .put("id", line.id)
                    .put(
                            "name",
                            timetable.routeType[line.route] == 2
                                    ? lines.endsLabel(line)
                                    : Names.lineName(timetable, line.route)));
        }
        return withCodes(Json.object()
                .put("stop", Show.stop(timetable, stop))
                .put("hebrewName", Names.hebrew ? null : timetable.text(timetable.stopName[stop]))
                .put("distance", Show.distance(Show.metresTo(timetable, stop, here)))
                .put("lines", chips)
                .put("days", wholeDay ? days(day) : null)
                .put("rows", rows)
                .put("count", count));
    }

    /** The day being shown and its neighbours in the timetable. */
    private Json days(int day) {
        int today = IsraelTime.dayOf(now);
        int first = Math.max(timetable.baseDay, today - 1);
        return Json.object()
                .put("day", day)
                .put("before", day > first ? day - 1 : 0)
                .put("after", day < timetable.lastDay() ? day + 1 : 0)
                .put(
                        "name",
                        Names.formatDate(day, today)
                                + (day == today || day == today + 1
                                        ? ", " + Names.dayName(IsraelTime.weekday(day))
                                        : ""));
    }

    /** A line's times from one stop on one day, its buses on the road and its stops. */
    Json line(String key, int pattern, int way, int stop, int day) {
        Lines.Line line = lines.lineByKey(key);
        if (line == null) {
            return null;
        }
        List<List<Integer>> directions = lines.directions(line);
        for (int i = 0; i < directions.size(); i++) {
            if (directions.get(i).contains(pattern)) {
                way = i;
            }
        }
        way = Math.max(0, Math.min(way, directions.size() - 1));
        List<Integer> patterns = directions.get(way);
        int main = patterns.get(0);
        if (day <= 0) {
            day = IsraelTime.dayOf(now);
        }
        Json ways = Json.array();
        for (List<Integer> direction : directions) {
            ways.add("To " + Names.destination(timetable, direction.get(0)));
        }
        Json stops = Json.array();
        for (int i = 0; i < timetable.patternLength(main); i++) {
            stops.add(Show.stop(timetable, timetable.stopAt(main, i)));
        }
        Json json = Json.object()
                .put("line", Show.line(lines, line))
                .put("ways", ways)
                .put("way", way)
                .put("pattern", main)
                .put("from", Show.stop(timetable, stop < 0 ? timetable.stopAt(main, 0) : stop))
                .put("days", days(day))
                .put("stops", stops);
        putHours(json, patterns, main, stop, day);
        putBuses(json, patterns);
        return json;
    }

    private void putHours(Json json, List<Integer> patterns, int main, int stop, int day) {
        List<Lines.Departure> departures = lines.departuresOn(patterns, stop, day, Live.feed(), null, now);
        long midnight = IsraelTime.midnight(day);
        Json hours = Json.array();
        Json times = null;
        int hour = -1;
        boolean foundNext = false;
        boolean hasOther = false;
        boolean hasLive = false;
        for (Lines.Departure departure : departures) {
            int departureHour = (int) ((departure.scheduled - midnight) / 3600);
            if (departureHour != hour) {
                if (times != null) {
                    hours.add(Json.object().put("hour", hour % 24 + ":").put("times", times));
                }
                hour = departureHour;
                times = Json.array();
            }
            boolean other = timetable.linePattern[departure.line] != main;
            boolean live = departure.live && !departure.gone;
            boolean next = !departure.gone && !foundNext && day == IsraelTime.dayOf(now);
            foundNext |= next;
            hasOther |= other;
            hasLive |= live;
            times.add(Show.run(departure.line, departure.trip, departure.day, departure.position)
                    .put("time", IsraelTime.formatTime(departure.scheduled) + (other ? "*" : ""))
                    .put("gone", departure.gone)
                    .put("live", live)
                    .put("next", next)
                    .put(
                            "expected",
                            live && Math.abs(departure.expected - departure.scheduled) >= 60
                                    ? IsraelTime.formatTime(departure.expected)
                                    : null));
        }
        if (times != null) {
            hours.add(Json.object().put("hour", hour % 24 + ":").put("times", times));
        }
        json.put("hours", hours)
                .put(
                        "note",
                        departures.isEmpty()
                                ? null
                                : departures.size()
                                        + " departures. Tap one to see every stop."
                                        + (hasLive
                                                ? " Green ● is live, with the live time under the scheduled one. The"
                                                        + " rest are scheduled only."
                                                : " All of these are scheduled only: nothing is live for them now.")
                                        + (hasOther
                                                ? " * drives a different route or starts somewhere else."
                                                : ""));
    }

    private void putBuses(Json json, List<Integer> patterns) {
        LiveFeed live = Live.feed();
        Json buses = Json.array();
        int count = 0;
        if (live != null) {
            for (LiveFeed.Bus bus : live.buses) {
                if (bus.line < 0 || !patterns.contains(timetable.linePattern[bus.line])) {
                    continue;
                }
                int pattern = timetable.linePattern[bus.line];
                int next = Math.min(timetable.patternLength(pattern) - 1, bus.passed + 1);
                count++;
                buses.add(Show.run(bus.line, bus.trip, bus.day, Math.max(0, bus.passed))
                        .put("before", bus.passed < 0 ? "Waiting at " : "Next stop: ")
                        .put("stop", Show.stop(timetable, timetable.stopAt(pattern, next)))
                        .put(
                                "text",
                                "Left at "
                                        + IsraelTime.formatTime(bus.originDeparture)
                                        + ", "
                                        + Names.describeDelay(bus.delay)
                                        + ", seen "
                                        + Math.max(0, now - bus.reportedAt)
                                        + " s ago"));
            }
        }
        json.put("buses", buses)
                .put(
                        "road",
                        live == null
                                ? Live.problem == null ? "Buses on the road" : Live.problem
                                : count == 0
                                        ? "No buses on the road right now"
                                        : count == 1 ? "1 bus on the road" : count + " buses on the road");
    }

    /** One bus on one day, stop by stop. */
    Json run(int line, int trip, int day, int highlighted) {
        int pattern = timetable.linePattern[line];
        int length = timetable.patternLength(pattern);
        long midnight = IsraelTime.midnight(day);
        LiveFeed live = Live.feed();
        LiveFeed.Bus bus = live == null ? null : live.busOn(trip, day);
        long start = midnight + timetable.departure(trip, 0);
        long end = midnight + timetable.arrival(trip, length - 1);
        Json stops = Json.array();
        for (int i = 0; i < length; i++) {
            long scheduled = midnight + (i == 0 ? timetable.departure(trip, i) : timetable.arrival(trip, i));
            boolean past = bus != null ? i <= bus.passed : scheduled < now;
            int flags = timetable.patternFlags[timetable.patternStart[pattern] + i];
            boolean middle = i > 0 && i < length - 1;
            stops.add(Json.object()
                    .put("stop", Show.stop(timetable, timetable.stopAt(pattern, i)))
                    .put("past", past)
                    .put("live", bus != null && !past)
                    .put("time", IsraelTime.formatTime(bus != null && !past ? scheduled + bus.delay : scheduled))
                    .put("scheduled", IsraelTime.formatTime(scheduled))
                    .put("here", bus == null || bus.passed + 1 != i ? null : bus.passed < 0 ? "Bus here" : "Next")
                    .put(
                            "note",
                            middle && (flags & Timetable.PICKUP) == 0
                                    ? "Getting off only"
                                    : middle && (flags & Timetable.DROPOFF) == 0 ? "Getting on only" : null));
        }
        MissChance.Doubt doubt = null;
        String status;
        if (bus != null) {
            status = (bus.passed < 0
                            ? "Waiting to set out"
                            : TripViews.capitalize(Names.describeDelay(bus.delay)))
                    + ". Bus seen "
                    + Math.max(0, now - bus.reportedAt)
                    + " s ago"
                    + (bus.speed >= 0 ? ", " + bus.speed + " km/h" : "");
        } else if (end < now) {
            status = "This one has finished, by the timetable.";
        } else if (start < now) {
            doubt = MissChance.doubtAbout(timetable, live, line, trip, day, false, now);
            status = "It should be on the road, but it isn't reporting where it is.";
        } else {
            status = "It hasn't set out yet.";
        }
        int today = IsraelTime.dayOf(now);
        return Json.object()
                .put("badge", Show.badge(timetable, timetable.routeOf(line)))
                .put("to", Names.destination(timetable, pattern))
                .put("key", lines.key(lines.lines.get(lines.byPattern[pattern])))
                .put("pattern", pattern)
                .put("from", Show.stop(timetable, timetable.stopAt(pattern, 0)))
                .put(
                        "starts",
                        IsraelTime.formatTime(start)
                                + ", "
                                + Names.formatDate(day, today)
                                        .replace("Today", "today")
                                        .replace("Tomorrow", "tomorrow"))
                .put("live", bus != null)
                .put("soon", start < now + 600 && end > now)
                .put("status", status)
                .put("doubt", Show.doubt(doubt))
                .put(
                        "usual",
                        bus == null
                                ? Show.usualDelay(timetable, line, trip, day, Math.min(highlighted, length - 1))
                                : null)
                .put("stops", stops);
    }

}
