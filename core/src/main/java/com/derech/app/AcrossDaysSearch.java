package com.derech.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The search for the best time to leave over several days, and its results. It goes by the timetable alone. */
final class AcrossDaysSearch implements BestTimeSearch {
    // Another time that day has to save this much to be worth a mention.
    private static final int WORTH_SAVING = 600;

    private final Timetable timetable;
    private final double[] ends;
    private final String name;
    private final int aim;
    private final TimeRange range;
    private final int walkingSeconds;
    private final BestAcrossDays best;

    AcrossDaysSearch(Timetable timetable, Args args, TimeRange range) {
        this.timetable = timetable;
        this.range = range;
        ends = RangeSearch.endsOf(args);
        name = args.text("name");
        aim = Settings.usable(args.number("aim", Settings.aim));
        Planner.Options options = Settings.options().withAim(aim);
        Planner planner = Planner.withUsualDelays(timetable, options, null, range.start());
        walkingSeconds = planner.walkingSeconds(ends[0], ends[1], ends[2], ends[3]);
        best = new BestAcrossDays(timetable, planner, options, ends, range);
    }

    @Override
    public boolean step() {
        return best.step();
    }

    @Override
    public double progress() {
        return best.progress();
    }

    @Override
    public String progressText() {
        return "Comparing every departure, day " + best.dayNumber() + " of " + range.days.length + "…";
    }

    @Override
    public boolean isUpToDate() {
        return true;
    }

    @Override
    public List<Footpaths.Unknown> unknownWalks() {
        List<Trip> trips = new ArrayList<>();
        if (!best.choices.isEmpty() && !isWalkingAsQuick()) {
            for (BestAcrossDays.Day day : best.choices.get(0).days) {
                if (day.trip != null && trips.size() < 4) {
                    trips.add(day.trip);
                }
            }
        }
        return Footpaths.unknownWalks(timetable, trips, ends, false, 6);
    }

    private boolean isWalkingAsQuick() {
        return walkingSeconds < Planner.INFINITY
                && (best.choices.isEmpty() || walkingSeconds <= best.choices.get(0).averageSeconds);
    }

    @Override
    public Json view(int shown) {
        Json json = Json.object()
                .put("results", Json.array())
                .put("aim", aim)
                .put("choices", Json.array())
                .put("range", RangeSearch.describe(range));
        if (isWalkingAsQuick()) {
            return json.put("message", RangeSearch.insteadWalk(walkingSeconds, best.choices.isEmpty()));
        }
        if (best.choices.isEmpty()) {
            if (range.day > timetable.lastDay()) {
                return json.put("message", Search.timetableEnds(timetable)).put("outdated", true);
            }
            String hours = range.isAnyTime() ? "" : " from " + range.hours(Live.now());
            return json.put("message", "No way there" + hours + " on those days.");
        }
        json.put("acrossDays", times(best.indexOf(shown)));
        return Search.addNotice(json, timetable, Live.now());
    }

    /** The time shown in full, how it does on each day, and the other times. */
    private Json times(int shown) {
        BestAcrossDays.Choice choice = best.choices.get(shown);
        Json json = describe(choice).put("price", price(choice));
        if (aim == Planner.FAST) {
            json.put("usual", "Most times take about " + Names.formatMinutes(best.usualSeconds));
        }
        // Most weekdays are alike, so those share a row.
        Map<String, List<BestAcrossDays.Day>> alike = new LinkedHashMap<>();
        for (BestAcrossDays.Day day : choice.days) {
            alike.computeIfAbsent(keyOf(day), key -> new ArrayList<>()).add(day);
        }
        Json days = Json.array();
        for (List<BestAcrossDays.Day> same : alike.values()) {
            days.add(row(same));
        }
        Json others = Json.array();
        for (int i = 0; i < best.choices.size(); i++) {
            if (i != shown) {
                BestAcrossDays.Choice other = best.choices.get(i);
                others.add(describe(other)
                        .put("second", other.second)
                        .put("isBest", i == 0)
                        .put("isRisky", isRisky(other)));
            }
        }
        boolean isGuess = false;
        for (BestAcrossDays.Day day : choice.days) {
            isGuess |= day.trip != null && Footpaths.hasGuess(timetable, day.trip, ends);
        }
        return json.put("days", days).put("others", others).put("isGuess", isGuess);
    }

    private static Json describe(BestAcrossDays.Choice choice) {
        int[] missed = choice.missedDays();
        return Json.object()
                .put("leaveAt", IsraelTime.formatSecondOfDay(choice.second))
                .put("arrive", arrivals(choice))
                .put("average", Names.formatMinutes(choice.averageSeconds) + " on average")
                .put("missed", missed.length == 0 ? null : "Not on " + Names.formatWeekdays(missed));
    }

    /** For example "8:50 to 8:58". */
    private static String arrivals(BestAcrossDays.Choice choice) {
        int first = Integer.MAX_VALUE;
        int last = 0;
        for (BestAcrossDays.Day day : choice.days) {
            if (day.trip != null) {
                int second = TimeRange.secondOn(day.day, day.trip.arrival());
                first = Math.min(first, second);
                last = Math.max(last, second);
            }
        }
        String from = IsraelTime.formatSecondOfDay(first);
        String to = IsraelTime.formatSecondOfDay(last);
        return from.equals(to) ? from : from + " to " + to;
    }

    /** The price if it's the same every day, or null. */
    private String price(BestAcrossDays.Choice choice) {
        String price = null;
        for (BestAcrossDays.Day day : choice.days) {
            if (day.trip != null) {
                String that = Fares.label(timetable, day.trip, Settings.discount);
                if (price != null && !price.equals(that)) {
                    return null;
                }
                price = that;
            }
        }
        return price;
    }

    private static boolean isRisky(BestAcrossDays.Choice choice) {
        for (BestAcrossDays.Day day : choice.days) {
            if (day.trip != null && RouteAims.mainRisk(day.trip) != null) {
                return true;
            }
        }
        return false;
    }

    /** The same for days with the same rides at the same times. */
    private static String keyOf(BestAcrossDays.Day day) {
        StringBuilder key = new StringBuilder(describeBest(day));
        if (day.trip != null) {
            key.append(' ').append(TimeRange.secondOn(day.day, day.trip.arrival()));
            for (Trip.Leg leg : day.trip.rides()) {
                key.append(' ').append(leg.line).append(' ').append(leg.fromStop);
            }
        }
        return key.toString();
    }

    /** Says when it's best to leave that day, if that is much better than the time of the choice. */
    private static String describeBest(BestAcrossDays.Day day) {
        if (day.best == null || !isMuchBetter(day)) {
            return "";
        }
        return "Best that day: leave at "
                + IsraelTime.formatTime(day.best.departure())
                + ", "
                + Names.formatMinutes(day.best.seconds());
    }

    private static boolean isMuchBetter(BestAcrossDays.Day day) {
        long saved = day.seconds - day.best.seconds();
        return day.trip == null || saved >= WORTH_SAVING && saved * 5 >= day.seconds;
    }

    private static String namesOf(List<BestAcrossDays.Day> days) {
        if (days.size() == 1) {
            return Names.formatDate(days.get(0).day, IsraelTime.dayOf(Live.now()));
        }
        int[] all = new int[days.size()];
        for (int i = 0; i < all.length; i++) {
            all[i] = days.get(i).day;
        }
        return TripViews.capitalize(Names.formatWeekdays(all));
    }

    /** Days that are alike. The trip to open is that of the first. */
    private Json row(List<BestAcrossDays.Day> days) {
        BestAcrossDays.Day day = days.get(0);
        String better = describeBest(day);
        Json row = Json.object().put("name", namesOf(days)).put("better", better.isEmpty() ? null : better);
        Trip opened = day.trip == null ? day.best : day.trip;
        if (opened != null) {
            row.put("id", TripViews.open(opened, ends, name).id);
        }
        if (day.trip == null) {
            return row.put("problem", day.best == null ? "No way there" : "No way there at this time");
        }
        Trip.Risk risk = RouteAims.mainRisk(day.trip);
        return row.put("arrive", IsraelTime.formatTime(day.trip.arrival()))
                .put("chips", TripViews.chips(timetable, day.trip, ends))
                .put("duration", Names.formatMinutes(day.seconds))
                .put("risk", risk == null ? null : RouteAims.describeRisk(timetable, day.trip, risk, 0));
    }
}
