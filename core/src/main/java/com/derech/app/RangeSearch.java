package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** The search for the best time to leave on one day, and its results. */
final class RangeSearch implements BestTimeSearch {
    // How many days to try if nothing leaves on the first.
    private static final int DAYS = 7;

    private final Timetable timetable;
    private final double[] ends;
    private final String name;
    private final int aim;
    // If any time today will do and nothing is left, the next days will too.
    private final boolean isAnyDay;
    private final int lastDay;
    private final TimeRange wanted;

    private TimeRange range;
    private int walkingSeconds = Planner.INFINITY;
    private BestDeparture best;

    RangeSearch(Timetable timetable, Args args, TimeRange asked) {
        this.timetable = timetable;
        ends = endsOf(args);
        name = args.text("name");
        aim = Settings.usable(args.number("aim", Settings.aim));
        int today = IsraelTime.dayOf(Live.now());
        isAnyDay = asked.isAnyTime() && asked.day <= today;
        wanted = isAnyDay ? TimeRange.anyTime(today) : asked;
        range = wanted;
        lastDay = isAnyDay ? Math.min(today + DAYS - 1, timetable.lastDay()) : range.day;
        start();
    }

    static double[] endsOf(Args args) {
        double[] from = args.point("from");
        double[] to = args.point("to");
        return new double[] {from[0], from[1], to[0], to[1]};
    }

    private void start() {
        Planner.Options options = Settings.options().withAim(aim);
        Planner planner = Planner.withUsualDelays(
                timetable, options, live(), IsraelTime.midnight(range.day) + 12 * 3600);
        walkingSeconds = planner.walkingSeconds(ends[0], ends[1], ends[2], ends[3]);
        best = new BestDeparture(timetable, planner, options, ends, range, Live.now());
    }

    private Planner.LiveTrips live() {
        return range.start() - Live.now() < 7200 ? Live.trips(timetable) : null;
    }

    @Override
    public boolean step() {
        if (best.step()) {
            return true;
        }
        // Walking is possible any day, so then there is no need to look further.
        if (best.trips.isEmpty() && walkingSeconds == Planner.INFINITY && range.day < lastDay) {
            range = range.onDay(range.day + 1);
            start();
            return true;
        }
        return false;
    }

    @Override
    public double progress() {
        return best.progress();
    }

    @Override
    public boolean isUpToDate() {
        Planner.LiveTrips live = live();
        for (Trip trip : best.trips) {
            if (!Planner.isUpToDate(trip, live)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String progressText() {
        return "Comparing every departure…";
    }

    private boolean isWalkingAsQuick() {
        return walkingSeconds < Planner.INFINITY
                && (best.trips.isEmpty() || walkingSeconds <= best.trips.get(0).seconds());
    }

    @Override
    public List<Footpaths.Unknown> unknownWalks() {
        return Footpaths.unknownWalks(timetable, trips().subList(0, Math.min(4, trips().size())), ends, false, 6);
    }

    private List<Trip> trips() {
        return isWalkingAsQuick() ? new ArrayList<>() : best.trips;
    }

    @Override
    public Json view(int shown) {
        long now = Live.now();
        Json results = Json.array();
        for (Trip trip : trips()) {
            results.add(TripViews.result(timetable, TripViews.open(trip, ends, name), 0, now));
        }
        Json json = Json.object()
                .put("results", results)
                .put("aim", aim)
                .put("choices", Json.array())
                .put("range", describe(best.trips.isEmpty() ? wanted : range));
        if (trips().isEmpty()) {
            return json.put("message", message(now)).put("outdated", range.day > timetable.lastDay());
        }
        if (aim == Planner.FAST) {
            json.put("usual", "Most times take about " + Names.formatMinutes(best.usualSeconds));
        }
        return Search.addNotice(json, timetable, now).put("problem", isSoon(now) ? Live.problem : null);
    }

    private boolean isSoon(long now) {
        for (Trip trip : trips()) {
            if (trip.departure() - now < 7200) {
                return true;
            }
        }
        return false;
    }

    private String message(long now) {
        if (isWalkingAsQuick()) {
            return insteadWalk(walkingSeconds, best.trips.isEmpty());
        }
        if (range.day > timetable.lastDay()) {
            return Search.timetableEnds(timetable);
        }
        if (isAnyDay) {
            return "No way found in the next days. Try a longer walk in Settings.";
        }
        if (range.end() < now) {
            return "Those times have passed.";
        }
        return range.isAnyTime() ? "No way there that day." : "No way there from " + range.hours(now) + ".";
    }

    static String insteadWalk(int seconds, boolean isOnlyWay) {
        return "Any time. Walking takes "
                + Names.formatMinutes(seconds)
                + (isOnlyWay ? "." : ", and nothing is quicker.");
    }

    /** The days, start and end of a range in the page's words. */
    static TimeRange rangeOf(Args args) {
        List<Integer> given = args.numbers("days");
        int[] days = new int[Math.max(1, given.size())];
        for (int i = 0; i < given.size(); i++) {
            days[i] = given.get(i);
        }
        return new TimeRange(days, args.number("start", 0), args.number("end", 0));
    }

    static Json describe(TimeRange range) {
        long now = Live.now();
        String days = range.isSeveralDays()
                ? TripViews.capitalize(Names.formatWeekdays(range.days))
                : Names.formatDate(range.day, IsraelTime.dayOf(now));
        int weekdays = 0;
        for (int day : range.days) {
            weekdays |= 1 << IsraelTime.weekday(day);
        }
        return Json.object()
                .put("at", range.start())
                .put("days", range.days)
                .put("weekdays", weekdays)
                .put("isSeveralDays", range.isSeveralDays())
                .put("start", range.from)
                .put("end", range.to)
                .put("isAnyTime", range.isAnyTime())
                .put("name", days + ", " + range.hours(now));
    }
}
