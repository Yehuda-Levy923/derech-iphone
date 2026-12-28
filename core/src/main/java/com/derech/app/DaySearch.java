package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** The search for the best time in a day to leave, and its results. */
final class DaySearch {
    // How many days to try if nothing leaves on the first.
    private static final int DAYS = 7;

    private final Timetable timetable;
    private final double[] ends;
    private final String name;
    private final int aim;
    private final boolean isDayChosen;
    private final int lastDay;

    private int day;
    private int walkingSeconds = Planner.INFINITY;
    private BestDay best;

    DaySearch(Timetable timetable, Args args) {
        this.timetable = timetable;
        double[] from = args.point("from");
        double[] to = args.point("to");
        ends = new double[] {from[0], from[1], to[0], to[1]};
        name = args.text("name");
        aim = Settings.usable(args.number("aim", Settings.aim));
        isDayChosen = args.has("day");
        int today = IsraelTime.dayOf(Live.now());
        day = Math.max(today, args.number("day", today));
        lastDay = isDayChosen ? day : Math.min(day + DAYS - 1, timetable.lastDay());
        start();
    }

    private void start() {
        Planner.Options options = Settings.options().withAim(aim);
        boolean isToday = day == IsraelTime.dayOf(Live.now());
        Planner planner = Planner.withUsualDelays(
                timetable, options, isToday ? Live.trips(timetable) : null, IsraelTime.midnight(day) + 12 * 3600);
        walkingSeconds = planner.walkingSeconds(ends[0], ends[1], ends[2], ends[3]);
        best = new BestDay(timetable, planner, options, ends, day, Live.now());
    }

    /** Does the next part of the work. Answers whether there is more. */
    boolean step() {
        if (best.step()) {
            return true;
        }
        // Walking is possible any day, so then there is no need to look further.
        if (best.trips.isEmpty() && walkingSeconds == Planner.INFINITY && day < lastDay) {
            day++;
            start();
            return true;
        }
        return false;
    }

    double progress() {
        return best.progress();
    }

    /** Whether the live times are still those that the results were planned with. */
    boolean isUpToDate() {
        Planner.LiveTrips live = day == IsraelTime.dayOf(Live.now()) ? Live.trips(timetable) : null;
        for (Trip trip : best.trips) {
            if (!Planner.isUpToDate(trip, live)) {
                return false;
            }
        }
        return true;
    }

    private boolean isWalkingAsQuick() {
        return walkingSeconds < Planner.INFINITY
                && (best.trips.isEmpty() || walkingSeconds <= best.trips.get(0).seconds());
    }

    List<int[]> unknownWalks() {
        return Footpaths.unknownWalks(timetable, trips().subList(0, Math.min(4, trips().size())), 6);
    }

    private List<Trip> trips() {
        return isWalkingAsQuick() ? new ArrayList<>() : best.trips;
    }

    Json view() {
        long now = Live.now();
        Json results = Json.array();
        for (Trip trip : trips()) {
            results.add(TripViews.result(timetable, TripViews.open(trip, ends, name), 0, now));
        }
        Json json = Json.object()
                .put("results", results)
                .put("aim", aim)
                .put("choices", Json.array())
                .put("dayName", Names.formatDate(day, IsraelTime.dayOf(now)))
                .put("from", BestDay.startOf(day));
        if (trips().isEmpty()) {
            return json.put("message", message()).put("outdated", day > timetable.lastDay());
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

    private String message() {
        if (isWalkingAsQuick()) {
            return "Any time. Walking takes " + Names.formatMinutes(walkingSeconds)
                    + (best.trips.isEmpty() ? "." : ", and nothing is quicker.");
        }
        if (day > timetable.lastDay()) {
            return Search.timetableEnds(timetable);
        }
        return isDayChosen ? "No way there that day." : "No way found in the next days. Try a longer walk in Settings.";
    }
}
