package com.derech.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Route results, and the screen of a single trip. */
final class TripViews {
    private static final int MAX_OPEN = 80;

    /** A trip a screen can refer to by number. */
    static final class Open {
        int id;
        Trip trip;
        // Latitude and longitude of the start, then of the destination.
        double[] ends;
        String name;
        // No other way arrives sooner.
        boolean isSoonest;
        // The best way on after missing each leg, and the time it was worked out for.
        Trip[] alternatives;
        long[] alternativesFor;
    }

    private static final Map<Integer, Open> OPEN = new LinkedHashMap<>();
    private static int lastId;

    static Open open(Trip trip, double[] ends, String name) {
        for (Open open : OPEN.values()) {
            if (open.trip == trip) {
                return open;
            }
        }
        Open open = new Open();
        open.id = ++lastId;
        open.trip = trip;
        open.ends = ends;
        open.name = name;
        OPEN.put(open.id, open);
        if (OPEN.size() > MAX_OPEN) {
            OPEN.remove(OPEN.keySet().iterator().next());
        }
        return open;
    }

    static Open byId(int id) {
        return OPEN.get(id);
    }

    static void clear() {
        OPEN.clear();
    }

    private static Json text(String text, String level) {
        return Json.object().put("text", text).put("level", level);
    }

    /** The rides and longer walks of a trip in order. */
    static Json chips(Timetable timetable, Trip trip, double[] ends) {
        Json chips = Json.array();
        if (trip.rideCount() == 0) {
            String mark = Footpaths.hasGuess(timetable, trip, ends) ? "~" : "";
            return chips.add(Json.object().put("walk", "Walk, " + mark + Names.formatDistance(trip.walkMetres())));
        }
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                if (leg.metres >= 15 && leg.seconds() >= 20) {
                    boolean isGuess = Footpaths.isGuess(timetable, leg, ends);
                    chips.add(Json.object().put("walk", Show.walk(leg.seconds(), isGuess)));
                }
                continue;
            }
            chips.add(Json.object()
                    .put("badge", Show.badge(timetable, timetable.routeOf(leg.line)))
                    .put("live", leg.live));
        }
        return chips;
    }

    /** A trip in the results. */
    static Json result(Timetable timetable, Open open, long arriveBy, long now) {
        Trip trip = open.trip;
        long in = trip.departure() - now;
        int day = IsraelTime.dayOf(trip.departure());
        int today = IsraelTime.dayOf(now);
        String dayName = day == today ? "" : Names.formatDate(day, today);
        boolean soon = in < 7200 && in > -120;
        Json json = Json.object()
                .put("id", open.id)
                .put("rides", trip.rideCount())
                .put("departure", trip.departure())
                .put("arrival", trip.arrival())
                .put("fewerRides", trip.fewerRides)
                .put("duration", Names.formatMinutes(trip.arrival() - trip.departure()))
                .put("arrive", IsraelTime.formatTime(trip.arrival()))
                .put("leaveAt", IsraelTime.formatTime(trip.departure()))
                .put("chips", chips(timetable, trip, open.ends))
                .put("isGuess", Footpaths.hasGuess(timetable, trip, open.ends))
                .put("urgent", soon && in < 180)
                .put(
                        "leave",
                        !soon
                                ? capitalize((dayName.length() == 0 ? "" : dayName + ", ")
                                        + "leave at "
                                        + IsraelTime.formatTime(trip.departure()))
                                : in < 60 ? "Leave now" : "Leave in " + Names.formatMinutes(in))
                .put(
                        "leaveShort",
                        in < 60 && in > -120
                                ? "leave now"
                                : in < 3600 && in > 0
                                        ? "leave in " + Names.formatMinutes(in)
                                        : (dayName.length() == 0 ? "" : dayName + " ")
                                                + "leave "
                                                + IsraelTime.formatTime(trip.departure()));
        if (trip.rideCount() > 0) {
            Trip.Leg first = trip.rides().get(0);
            json.put(
                    "first",
                    Json.object()
                            .put("text", Names.lineName(timetable, timetable.routeOf(first.line)) + " at "
                                    + IsraelTime.formatTime(first.from) + ", ")
                            .put("stop", Show.stop(timetable, first.fromStop))
                            .put("live", first.live));
        }
        json.put("fare", fare(timetable, trip));
        return json.put("warnings", warnings(timetable, trip, arriveBy, now));
    }

    static Json fare(Timetable timetable, Trip trip) {
        return Fares.view(timetable, trip, Settings.discount);
    }

    static String capitalize(String text) {
        return text.length() == 0 ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** Only what could go wrong: a bus that isn't reporting, or a connection likely to fail. */
    private static Json warnings(Timetable timetable, Trip trip, long arriveBy, long now) {
        Json warnings = Json.array();
        Trip.Risk risk = trip.riskAssessed ? RouteAims.mainRisk(trip) : null;
        if (risk != null) {
            warnings.add(text(
                    RouteAims.describeRisk(timetable, trip, risk, arriveBy), risk.chance >= 0.1 ? "warn" : "muted"));
        }
        if (trip.departure() - now > 7200) {
            return warnings;
        }
        Trip.Leg arriving = null;
        LegTracker.LegTimes arrivingTimes = null;
        int walk = 0;
        double worst = 0;
        String worstLine = null;
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                walk += leg.seconds();
                continue;
            }
            LegTracker.LegTimes times = LegTracker.timesNow(timetable, leg, Live.feed(), null);
            times.live = leg.live;
            times.from = leg.from;
            times.to = leg.to;
            String line = Names.lineName(timetable, timetable.routeOf(leg.line));
            MissChance.Doubt doubt =
                    MissChance.doubtAbout(timetable, Live.feed(), leg.line, leg.trip, leg.day, leg.live, now);
            if (doubt != null && doubt.isStrong()) {
                warnings.add(text(line + " may not come", "warn"));
            }
            if (arriving != null) {
                double chance = MissChance.chanceOfMissing(
                        timetable, Live.usualDelays, arriving, arrivingTimes, walk, leg, times, now);
                if (chance > worst) {
                    worst = chance;
                    worstLine = line;
                }
            }
            arriving = leg;
            arrivingTimes = times;
            walk = 0;
        }
        if (worst >= 0.3 && risk == null) {
            warnings.add(text(
                    worst > 0.95
                            ? "You'd most likely miss the " + worstLine
                            : "Tight: " + Math.round(worst * 20) * 5 + "% chance of missing the " + worstLine,
                    "warn"));
        }
        return warnings;
    }

    private static List<LegTracker.LegTimes> legTimes(Timetable timetable, Trip trip) {
        List<LegTracker.LegTimes> times = new ArrayList<>();
        List<LiveFeed.Eta> etas = Live.arrivals();
        for (Trip.Leg leg : trip.legs) {
            times.add(leg.walk ? null : RideGuide.legTimes(timetable, leg, Live.feed(), etas));
        }
        return times;
    }

    private static int lastRide(Trip trip) {
        int index = trip.legs.size() - 1;
        while (index > 0 && trip.legs.get(index).walk) {
            index--;
        }
        return index;
    }

    /** The ride the user should be on by now, or -1. */
    static int currentRide(Trip trip, List<LegTracker.LegTimes> times, long now) {
        for (int i = 0; i < trip.legs.size(); i++) {
            LegTracker.LegTimes time = times.get(i);
            if (time != null && now < time.to && (time.gone || !time.live && now > time.from + 45)) {
                return i;
            }
        }
        return -1;
    }

    /** Stop codes whose predictions a trip needs. */
    static void addCodes(Timetable timetable, Trip trip, List<Integer> codes, boolean alighting, long now) {
        for (Trip.Leg leg : trip.rides()) {
            if (leg.from - now > 5400 || leg.to < now - 600) {
                continue;
            }
            for (int stop : alighting ? new int[] {leg.fromStop, leg.toStop} : new int[] {leg.fromStop}) {
                if (!codes.contains(timetable.stopCode[stop]) && codes.size() < 24) {
                    codes.add(timetable.stopCode[stop]);
                }
            }
        }
    }

    /** Everything the screen of one trip shows. */
    static Json trip(Timetable timetable, Lines lines, Open open, long now) {
        Trip trip = open.trip;
        Footpaths.applyToTrip(timetable, Settings.options(), trip, open.ends);
        List<LegTracker.LegTimes> times = legTimes(timetable, trip);
        long leave = trip.departure();
        long arrive = trip.arrival();
        if (trip.rideCount() > 0) {
            int first = trip.legs.get(0).walk ? 1 : 0;
            int last = lastRide(trip);
            leave = times.get(first).from - (first == 1 ? trip.legs.get(0).seconds() : 0);
            arrive = times.get(last).to
                    + (last < trip.legs.size() - 1 ? trip.legs.get(last + 1).seconds() : 0);
        }
        long in = leave - now;
        Json json = Json.object()
                .put("id", open.id)
                .put("name", open.name)
                .put("end", Json.array().add(open.ends[2]).add(open.ends[3]))
                .put("rides", trip.rideCount())
                .put("times", IsraelTime.formatTime(leave) + " – " + IsraelTime.formatTime(arrive))
                .put("arrive", IsraelTime.formatTime(arrive))
                .put("fare", fare(timetable, trip))
                .put(
                        "summary",
                        Names.formatMinutes(arrive - leave)
                                + (trip.rideCount() == 0
                                        ? " on foot"
                                        : trip.rideCount() == 1 ? ", 1 ride" : ", " + trip.rideCount() + " rides")
                                + (trip.walkMetres() < 15
                                        ? ""
                                        : ", "
                                                + Names.formatMinutes(Math.max(60, trip.walkSeconds()))
                                                + " walking ("
                                                + Names.formatDistance(trip.walkMetres())
                                                + ")"));
        if (in > -60 && in < 7200) {
            json.put("leave", in < 60 ? "Leave now" : "Leave in " + Names.formatMinutes(in)).put("urgent", in < 180);
        } else if (IsraelTime.dayOf(leave) != IsraelTime.dayOf(now)) {
            json.put("leave", Names.formatDate(IsraelTime.dayOf(leave), IsraelTime.dayOf(now)));
        }
        if (in > 300 && in < 7200 && open.isSoonest) {
            json.put("stay", "Leaving sooner won't get you there earlier.");
        }
        putState(json, timetable, trip, times, now);
        json.put("canStart", trip.rideCount() > 0 && arrive > now && in <= 7200);
        json.put("aboard", currentRide(trip, times, now) >= 0);
        json.put("near", Math.abs(in) < 7200);
        Json legs = Json.array();
        long at = 0;
        boolean first = true;
        for (int i = 0; i < trip.legs.size(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (leg.walk) {
                boolean last = i == trip.legs.size() - 1;
                if (leg.metres >= 15) {
                    long start = !first ? at : trip.rideCount() == 0 ? leg.from : times.get(i + 1).from - leg.seconds();
                    legs.add(walk(timetable, open, leg, last, start));
                }
                at += first ? 0 : leg.seconds();
                continue;
            }
            legs.add(ride(timetable, lines, open, i, times, first, at, now));
            at = times.get(i).to;
            first = false;
        }
        return json.put("legs", legs).put("map", map(timetable, trip, open.ends));
    }

    /** Whether the transfers still hold with live times. */
    private static void putState(
            Json json, Timetable timetable, Trip trip, List<LegTracker.LegTimes> times, long now) {
        String broken = null;
        String left = null;
        boolean unsure = false;
        long at = 0;
        boolean first = true;
        for (int i = 0; i < trip.legs.size(); i++) {
            Trip.Leg leg = trip.legs.get(i);
            if (leg.walk) {
                at += first ? 0 : leg.seconds();
                continue;
            }
            LegTracker.LegTimes time = times.get(i);
            String line = Names.lineName(timetable, timetable.routeOf(leg.line));
            if (broken == null && !first && time.from < at && now < time.from + 60) {
                broken = "The live times say you'd miss the "
                        + line
                        + " at "
                        + Names.stopWithCode(timetable, leg.fromStop)
                        + " by "
                        + Names.formatMinutes(Math.max(60, at - time.from))
                        + ".";
            }
            // The first bus has just left, so the user may be on it.
            if (first && (time.gone || now > time.from + 60) && now < time.to && now - time.from < 600) {
                unsure = true;
                if (time.gone && now - time.from < 300) {
                    left = "The "
                            + line
                            + " has already left "
                            + Names.stopWithCode(timetable, leg.fromStop)
                            + ".";
                }
            }
            at = time.to;
            first = false;
        }
        json.put("broken", broken == null ? left : broken).put("unsure", unsure);
    }

    private static Json walk(Timetable timetable, Open open, Trip.Leg leg, boolean last, long start) {
        boolean isGuess = Footpaths.isGuess(timetable, leg, open.ends);
        Json json = Json.object()
                .put("walk", true)
                .put("time", IsraelTime.formatTime(start))
                .put("warning", isGuess ? "A straight-line guess. The real walk can be longer." : null)
                .put("text", "Walk " + (isGuess ? "about " : "") + Names.formatMinutes(Math.max(60, leg.seconds())) + " to ")
                .put("distance", Names.formatDistance(leg.metres))
                .put("lat", last ? open.ends[2] : timetable.stopLat[leg.toStop] / 1e6)
                .put("lon", last ? open.ends[3] : timetable.stopLon[leg.toStop] / 1e6);
        return last ? json.put("place", open.name) : json.put("stop", Show.stop(timetable, leg.toStop));
    }

    private static Json ride(
            Timetable timetable,
            Lines lines,
            Open open,
            int index,
            List<LegTracker.LegTimes> times,
            boolean first,
            long at,
            long now) {
        Trip trip = open.trip;
        Trip.Leg leg = trip.legs.get(index);
        LegTracker.LegTimes time = times.get(index);
        int pattern = timetable.linePattern[leg.line];
        int route = timetable.routeOf(leg.line);
        int stops = leg.alight - leg.board;
        long midnight = IsraelTime.midnight(leg.day);
        Json between = Json.array();
        for (int position = leg.board + 1; position < leg.alight; position++) {
            between.add(Json.object()
                    .put("stop", Show.stop(timetable, timetable.stopAt(pattern, position)))
                    .put(
                            "time",
                            IsraelTime.formatTime(
                                    midnight + timetable.arrival(leg.trip, position) + (time.live ? time.delay : 0)))
                    .put("passed", time.bus != null && position <= time.bus.passed));
        }
        Json json = Show.run(leg.line, leg.trip, leg.day, leg.board)
                .put("badge", Show.badge(timetable, route))
                .put("to", Names.destination(timetable, pattern))
                .put("operator", Names.lineDescription(timetable, route))
                .put("board", Show.stop(timetable, leg.fromStop))
                .put("alight", Show.stop(timetable, leg.toStop))
                .put("live", time.live)
                .put("from", IsraelTime.formatTime(time.from))
                .put("fromScheduled", IsraelTime.formatTime(time.from - time.delay))
                .put("until", IsraelTime.formatTime(time.to))
                .put("untilScheduled", IsraelTime.formatTime(midnight + timetable.arrival(leg.trip, leg.alight)))
                .put("length", (stops == 1 ? "1 stop" : stops + " stops") + ", "
                        + Names.formatMinutes(time.to - time.from))
                .put("between", between)
                .put(
                        "before",
                        stops > 1 ? Show.stop(timetable, timetable.stopAt(pattern, leg.alight - 1)) : null)
                .put(
                        "doubt",
                        Show.doubt(MissChance.doubtAbout(
                                timetable, Live.feed(), leg.line, leg.trip, leg.day, time.live, now)))
                .put(
                        "usual",
                        time.live ? null : Show.usualDelay(timetable, leg.line, leg.trip, leg.day, leg.board));
        putStatus(json, leg, time, now);
        if (!first) {
            putChange(json, timetable, trip, index, times, at, now);
        }
        if (now < time.from) {
            putIfMissed(json, timetable, lines, open, index, times, now);
        }
        return json;
    }

    private static void putStatus(Json json, Trip.Leg leg, LegTracker.LegTimes time, long now) {
        if (time.gone) {
            json.put("status", "● Live, on its way, " + Names.describeDelay(time.delay)).put("statusLevel", "live");
            return;
        }
        if (time.live) {
            long in = time.from - now;
            String status = "● Live, "
                    + (in < 3600 ? (in < 60 ? "due now, " : "in " + Names.formatMinutes(in) + ", ") : "")
                    + Names.describeDelay(time.delay);
            if (time.bus != null && time.bus.passed >= 0) {
                int away = leg.board - time.bus.passed - 1;
                status += away == 0
                        ? ", yours is its next stop"
                        : away == 1 ? ", 1 stop away" : ", " + away + " stops away";
            }
            json.put("status", status).put("statusLevel", "live");
            return;
        }
        boolean soon = time.from - now < 1800 && time.to > now;
        json.put("status", "○ Scheduled only")
                .put("statusLevel", soon ? "warn" : "muted");
    }

    /** How much time there is to change to this ride. */
    private static void putChange(
            Json json,
            Timetable timetable,
            Trip trip,
            int index,
            List<LegTracker.LegTimes> times,
            long at,
            long now) {
        LegTracker.LegTimes time = times.get(index);
        long spare = time.from - at;
        boolean missed = spare < 0;
        boolean tight = spare < Math.max(90, Settings.changeSeconds - 20);
        String text = missed
                ? "Missed by " + Names.formatMinutes(Math.max(60, -spare))
                : spare < 60
                        ? "Less than a minute to change"
                        : Names.formatMinutes(spare) + " to change" + (tight ? ", tight" : "");
        if (!missed && now < time.from) {
            int previous = index - 1;
            long walk = 0;
            while (trip.legs.get(previous).walk) {
                walk += trip.legs.get(previous--).seconds();
            }
            double chance = MissChance.chanceOfMissing(
                    timetable,
                    Live.usualDelays,
                    trip.legs.get(previous),
                    times.get(previous),
                    (int) walk,
                    trip.legs.get(index),
                    time,
                    now);
            text += ". " + MissChance.describe(chance);
            tight |= chance >= 0.2;
        }
        json.put("change", text(text, missed ? "bad" : tight ? "warn" : "muted"));
    }

    private static void putIfMissed(
            Json json,
            Timetable timetable,
            Lines lines,
            Open open,
            int index,
            List<LegTracker.LegTimes> times,
            long now) {
        Trip trip = open.trip;
        Trip.Leg leg = trip.legs.get(index);
        Trip back = open.alternatives == null ? null : open.alternatives[index];
        if (back == null) {
            json.put("missed", "If you miss it: " + laterDepartures(timetable, lines, leg, now));
            return;
        }
        int last = lastRide(trip);
        long more = back.arrival() - (times.get(last).to + (trip.arrival() - trip.legs.get(last).to));
        StringBuilder text = new StringBuilder("If you miss it: ");
        if (back.rideCount() == 0) {
            text.append("walk");
        } else {
            Trip.Leg next = back.rides().get(0);
            text.append(Names.lineName(timetable, timetable.routeOf(next.line)))
                    .append(" at ")
                    .append(IsraelTime.formatTime(next.from))
                    .append(next.live ? " live" : "")
                    .append(
                            next.fromStop == leg.fromStop
                                    ? ""
                                    : " from " + Names.stopWithCode(timetable, next.fromStop))
                    .append(back.rideCount() > 1 ? " and " + (back.rideCount() - 1) + " more" : "");
        }
        text.append(". You'd arrive ")
                .append(IsraelTime.formatTime(back.arrival()))
                .append(more >= 60 ? ", " + Names.formatMinutes(more) + " later." : ", no later.");
        double[] ends = {
            timetable.stopLat[leg.fromStop] / 1e6, timetable.stopLon[leg.fromStop] / 1e6, open.ends[2], open.ends[3]
        };
        json.put("missed", text.toString()).put("missedTrip", open(back, ends, open.name).id);
    }

    /** The next departures of the line that also reach the alighting stop. */
    private static String laterDepartures(Timetable timetable, Lines lines, Trip.Leg leg, long now) {
        Lines.Line line = lines.lines.get(lines.byPattern[timetable.linePattern[leg.line]]);
        List<Integer> patterns = new ArrayList<>();
        for (int pattern : line.patterns) {
            boolean boarded = false;
            for (int position = 0; position < timetable.patternLength(pattern); position++) {
                if (timetable.stopAt(pattern, position) == leg.fromStop) {
                    boarded = true;
                } else if (boarded && timetable.stopAt(pattern, position) == leg.toStop) {
                    patterns.add(pattern);
                    break;
                }
            }
        }
        long scheduled = IsraelTime.midnight(leg.day) + timetable.departure(leg.trip, leg.board);
        StringBuilder text = new StringBuilder();
        int count = 0;
        for (Lines.Departure departure : lines.departuresOn(patterns, leg.fromStop, leg.day, null, null, now)) {
            if (departure.scheduled <= scheduled) {
                continue;
            }
            if (count++ == 3) {
                break;
            }
            text.append(text.length() == 0 ? "" : ", ").append(IsraelTime.formatTime(departure.scheduled));
        }
        String name = Names.lineName(timetable, timetable.routeOf(leg.line));
        return count == 0
                ? "no more " + name + " today"
                : "the next " + name + (count == 1 ? " is " : "s are ") + text;
    }

    /** Works out the best way on after missing one leg. Returns whether anything changed. */
    static boolean loadAlternative(Timetable timetable, Open open, int index, long now) {
        Trip trip = open.trip;
        if (open.alternatives == null) {
            open.alternatives = new Trip[trip.legs.size()];
            open.alternativesFor = new long[trip.legs.size()];
        }
        if (index >= trip.legs.size() || trip.legs.get(index).walk) {
            return false;
        }
        Trip.Leg leg = trip.legs.get(index);
        LegTracker.LegTimes time = RideGuide.legTimes(timetable, leg, Live.feed(), Live.arrivals());
        if (time.gone || time.from < now || Math.abs(open.alternativesFor[index] - time.from) < 60) {
            return false;
        }
        boolean near = Math.abs(trip.departure() - now) < 7200 || trip.departure() < now;
        Trip best = null;
        for (Trip candidate : new Planner(
                        timetable,
                        Settings.options().withAim(Planner.FAST),
                        near ? Live.trips(timetable) : null,
                        time.from)
                .plan(
                        timetable.stopLat[leg.fromStop] / 1e6,
                        timetable.stopLon[leg.fromStop] / 1e6,
                        open.ends[2],
                        open.ends[3],
                        time.from + 60,
                        false,
                        1,
                        null)) {
            if (best == null || candidate.arrival() < best.arrival()) {
                best = candidate;
            }
        }
        if (best != null && leg != trip.rides().get(0)) {
            best.midway = true;
        }
        open.alternatives[index] = best;
        open.alternativesFor[index] = time.from;
        return true;
    }

    /** The best way on from the bus the user is on, or null. */
    static Trip onward(Timetable timetable, Open open, long now) {
        List<LegTracker.LegTimes> times = legTimes(timetable, open.trip);
        int current = currentRide(open.trip, times, now);
        return current < 0
                ? null
                : Rerouter.fromBus(
                        timetable,
                        Settings.options(),
                        Live.trips(timetable),
                        open.trip,
                        current,
                        times.get(current),
                        new double[] {open.ends[2], open.ends[3]},
                        now);
    }

    static String share(Timetable timetable, Open open) {
        Trip trip = open.trip;
        StringBuilder text = new StringBuilder("To "
                + open.name
                + ", "
                + IsraelTime.formatTime(trip.departure())
                + " – "
                + IsraelTime.formatTime(trip.arrival()));
        for (Trip.Leg leg : trip.rides()) {
            text.append("\n")
                    .append(IsraelTime.formatTime(leg.from))
                    .append(" ")
                    .append(Names.lineName(timetable, timetable.routeOf(leg.line)))
                    .append(" from ")
                    .append(Names.stopWithCode(timetable, leg.fromStop))
                    .append(", off at ")
                    .append(Names.stopWithCode(timetable, leg.toStop))
                    .append(" ")
                    .append(IsraelTime.formatTime(leg.to));
        }
        return text.toString();
    }

    /** Lines, stops, walking times and live buses for the map of a trip. */
    static Json map(Timetable timetable, Trip trip, double[] ends) {
        Json tracks = Json.array();
        Json stops = Json.array();
        Json labels = Json.array();
        for (Trip.Leg leg : trip.legs) {
            if (leg.walk) {
                int[] points = walkPoints(timetable, leg, ends);
                tracks.add(Json.object().put("walk", true).put("points", points));
                if (leg.metres >= 15) {
                    int[] middle = middlePoint(points);
                    labels.add(Json.object()
                            .put("lat", middle[0] / 1e6)
                            .put("lon", middle[1] / 1e6)
                            .put("text", Show.walk(leg.seconds(), Footpaths.isGuess(timetable, leg, ends))));
                }
                continue;
            }
            String color = Show.color(timetable, timetable.routeOf(leg.line));
            tracks.add(Json.object()
                    .put("color", color)
                    .put(
                            "points",
                            LegTracker.between(timetable, timetable.linePattern[leg.line], leg.board, leg.alight)));
            stops.add(Show.stop(timetable, leg.fromStop).put("color", color));
            stops.add(Show.stop(timetable, leg.toStop).put("color", color));
        }
        return Json.object()
                .put("tracks", tracks)
                .put("stops", stops)
                .put("labels", labels)
                .put("buses", busesOf(timetable, trip));
    }

    static Json busesOf(Timetable timetable, Trip trip) {
        Json buses = Json.array();
        LiveFeed live = Live.feed();
        for (Trip.Leg leg : trip.rides()) {
            LiveFeed.Bus bus = live == null ? null : live.busOn(leg.trip, leg.day);
            if (bus != null && bus.lat != 0) {
                buses.add(MapViews.bus(timetable, bus));
            }
        }
        return buses;
    }

    private static int[] walkPoints(Timetable timetable, Trip.Leg leg, double[] ends) {
        int fromLat = leg.fromStop < 0 ? (int) Math.round(ends[0] * 1e6) : timetable.stopLat[leg.fromStop];
        int fromLon = leg.fromStop < 0 ? (int) Math.round(ends[1] * 1e6) : timetable.stopLon[leg.fromStop];
        int toLat = leg.toStop < 0 ? (int) Math.round(ends[2] * 1e6) : timetable.stopLat[leg.toStop];
        int toLon = leg.toStop < 0 ? (int) Math.round(ends[3] * 1e6) : timetable.stopLon[leg.toStop];
        int[] path = Footpaths.pointsOf(timetable, leg, ends);
        if (path == null) {
            return new int[] {fromLat, fromLon, toLat, toLon};
        }
        int[] points = new int[path.length + 4];
        points[0] = fromLat;
        points[1] = fromLon;
        System.arraycopy(path, 0, points, 2, path.length);
        points[points.length - 2] = toLat;
        points[points.length - 1] = toLon;
        return points;
    }

    /** The point halfway along a path. */
    private static int[] middlePoint(int[] points) {
        double total = 0;
        for (int i = 2; i < points.length; i += 2) {
            total += stepLength(points, i);
        }
        double at = 0;
        for (int i = 2; i < points.length; i += 2) {
            double length = stepLength(points, i);
            if (length > 0 && at + length >= total / 2) {
                double fraction = (total / 2 - at) / length;
                return new int[] {
                    (int) (points[i - 2] + fraction * (points[i] - points[i - 2])),
                    (int) (points[i - 1] + fraction * (points[i + 1] - points[i - 1]))
                };
            }
            at += length;
        }
        return new int[] {points[0], points[1]};
    }

    private static double stepLength(int[] points, int i) {
        return Math.hypot(points[i] - points[i - 2], (points[i + 1] - points[i - 1]) * 0.85);
    }
}
