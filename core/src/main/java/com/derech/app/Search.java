package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One route search: its results, what each kind of route would cost, and rides worth trying for. */
final class Search {
    private static final int RESULTS = 6;
    private static final int RESULTS_FOR_AIM = 4;
    private static final int RESULTS_FOR_CHEAP = 3;
    // The cheapest route takes the longest to find, up to a few seconds, so it isn't looked for again
    // with every refresh unless its buses are running differently.
    private static final int CHEAP_KEPT_SECONDS = 300;

    private final Timetable timetable;
    private final double[] from;
    private final double[] to;
    private final String name;
    private final long when;
    private final boolean arriveBy;
    private final int aim;

    private List<Trip> trips = new ArrayList<>();
    private List<Trip> fastest;
    private final Trip[] bestByAim = new Trip[Planner.AIMS];
    // When each was last searched for, or 0.
    private final long[] foundAt = new long[Planner.AIMS];
    // The one last found, and the one still being worked out.
    private BestTime bestTime;
    private BestTime nextBestTime;
    // The trip that the last one was compared with.
    private Trip bestTimeFor;
    private List<Tremp.Offer> trempOffers;

    /**
     * @param before the search that this one repeats, whose answers hold until there are new ones, or null
     */
    Search(Timetable timetable, Args args, Search before) {
        this.timetable = timetable;
        from = args.point("from");
        to = args.point("to");
        name = args.text("name");
        when = args.time("when");
        arriveBy = args.is("arriveBy");
        aim = Settings.usable(args.number("aim", Settings.aim));
        if (before != null) {
            System.arraycopy(before.bestByAim, 0, bestByAim, 0, bestByAim.length);
            System.arraycopy(before.foundAt, 0, foundAt, 0, foundAt.length);
            fastest = before.fastest;
            if (before.aim == aim) {
                trips = before.trips;
                bestTime = before.bestTime;
                bestTimeFor = before.bestTimeFor;
            }
        }
    }

    private boolean isNear() {
        return Math.abs(when - Live.now()) < 2 * 3600;
    }

    private double[] ends() {
        return new double[] {from[0], from[1], to[0], to[1]};
    }

    private List<Trip> plan(int forAim, int wanted) {
        return plan(forAim, wanted, when);
    }

    private List<Trip> plan(int forAim, int wanted, long when) {
        return Planner.withUsualDelays(
                        timetable, Settings.options().withAim(forAim), isNear() ? Live.trips(timetable) : null, when)
                .plan(from[0], from[1], to[0], to[1], when, arriveBy, wanted, null);
    }

    /** @param changed whether something other than the time is different now */
    void run(boolean changed) {
        nextBestTime = null;
        if (changed) {
            foundAt[Planner.CHEAP] = 0;
        }
        if (aim == Planner.CHEAP) {
            if (!changed && isCheapestRecent()) {
                return;
            }
            trips = plan(aim, 1);
            foundAt[aim] = 0;
        } else {
            trips = plan(aim, aim == Planner.FAST ? RESULTS : RESULTS_FOR_AIM);
        }
        if (aim == Planner.FAST) {
            fastest = trips;
        }
        if (bestByAim[aim] != null && !trips.isEmpty()) {
            compare(aim);
        }
    }

    /** Adds the next cheapest departure, as each takes a while. Answers whether to ask for another. */
    boolean addCheapest() {
        if (aim != Planner.CHEAP || trips.isEmpty() || trips.size() >= RESULTS_FOR_CHEAP) {
            return false;
        }
        Trip last = trips.get(trips.size() - 1);
        List<Trip> found = last.rideCount() == 0
                ? new ArrayList<>()
                : plan(aim, 1, arriveBy ? last.arrival() - 30 : last.departure() + 30);
        for (Trip trip : trips) {
            found.removeIf(other -> isSame(other, trip) || other.rideCount() == 0);
        }
        if (found.isEmpty()) {
            return false;
        }
        trips.addAll(found);
        return trips.size() < RESULTS_FOR_CHEAP;
    }

    /** Finds and assesses the best trip for one aim. */
    void compare(int forAim) {
        if (forAim == Planner.CHEAP && (Settings.discount == Fares.HIDDEN || isCheapestRecent())) {
            return;
        }
        List<Trip> found = forAim == aim ? trips : plan(forAim, forAim == Planner.FAST ? RESULTS : 1);
        if (forAim == Planner.FAST) {
            fastest = found;
        }
        foundAt[forAim] = Live.now();
        if (found.isEmpty()) {
            bestByAim[forAim] = null;
            return;
        }
        Trip best = found.get(0);
        Planner.withUsualDelays(
                        timetable,
                        Settings.options().withAim(Planner.FAST),
                        isNear() ? Live.trips(timetable) : null,
                        when)
                .assessRisks(best, to[0], to[1], arriveBy ? 0 : when, arriveBy ? when : 0);
        bestByAim[forAim] = best;
    }

    /**
     * Works on whether a later departure takes less time. Answers whether to ask again, as it can
     * take a while.
     */
    boolean findBestTime() {
        if (nextBestTime == null) {
            if (arriveBy || trips.isEmpty() || trips.get(0).rideCount() == 0 || fastest == null) {
                bestTime = null;
                return false;
            }
            // The cheapest route isn't looked for with every refresh, and nor is this then.
            if (bestTime != null && bestTimeFor == trips.get(0) && isTimeCurrent(bestTime)) {
                return false;
            }
            Planner.Options options = Settings.options().withAim(aim);
            Planner planner =
                    Planner.withUsualDelays(timetable, options, isNear() ? Live.trips(timetable) : null, when);
            nextBestTime = new BestTime(timetable, planner, options, trips.get(0), fastest, ends());
        }
        if (nextBestTime.step()) {
            return true;
        }
        bestTime = nextBestTime;
        bestTimeFor = trips.get(0);
        nextBestTime = null;
        return false;
    }

    private boolean isCheapestRecent() {
        Trip cheapest = bestByAim[Planner.CHEAP];
        long now = Live.now();
        return cheapest != null
                && now - foundAt[Planner.CHEAP] < CHEAP_KEPT_SECONDS
                && !Footpaths.isOutdated(timetable, cheapest, ends())
                && (!isNear()
                        || cheapest.departure() > now && Planner.isUpToDate(cheapest, Live.trips(timetable)));
    }

    /** Shows what is already known for another aim. */
    void useKnown() {
        trips = aim == Planner.FAST && fastest != null
                ? fastest
                : bestByAim[aim] == null
                        ? new ArrayList<>()
                        : new ArrayList<>(Collections.singletonList(bestByAim[aim]));
    }

    List<Integer> stopCodes() {
        List<Integer> codes = new ArrayList<>();
        for (Trip trip : trips) {
            TripViews.addCodes(timetable, trip, codes, false, Live.now());
        }
        return codes;
    }

    List<Footpaths.Unknown> unknownWalks() {
        return Footpaths.unknownWalks(timetable, trips.subList(0, Math.min(4, trips.size())), ends(), false, 6);
    }

    void findTremps() {
        trempOffers = new ArrayList<>();
        if (trips.isEmpty() || trips.get(0).rideCount() == 0) {
            return;
        }
        long now = Live.now();
        Trip trip = trips.get(0);
        long ready = arriveBy ? trip.departure() : Math.max(now, when);
        trempOffers = Tremp.offersFor(
                timetable,
                Settings.options(),
                Math.abs(ready - now) < 7200 ? Live.feed() : null,
                trip,
                from,
                to,
                ready);
    }

    Json view(boolean finished) {
        long now = Live.now();
        Json results = Json.array();
        for (Trip trip : trips) {
            TripViews.Open open = TripViews.open(trip, ends(), name);
            open.isSoonest = trip == trips.get(0) && trip.rideCount() > 0 && !arriveBy && aim == Planner.FAST;
            results.add(TripViews.result(timetable, open, arriveBy ? when : 0, now));
        }
        Json json = Json.object().put("results", results).put("aim", aim).put("choices", choices());
        if (trips.isEmpty()) {
            return json.put("message", finished ? noResults() : null)
                    .put("outdated", IsraelTime.dayOf(when) > timetable.lastDay());
        }
        return addNotice(json, timetable, now)
                .put("problem", isNear() ? Live.problem : null)
                .put("comparison", comparison())
                .put("bestTime", bestTime(now))
                .put("tremps", tremps(now));
    }

    /** Says if the timetable needs updating. */
    static Json addNotice(Json json, Timetable timetable, long now) {
        int daysLeft = timetable.lastDay() - IsraelTime.dayOf(now);
        if (daysLeft < 0) {
            json.put("notice", "The timetable has run out.").put("outdated", true);
        } else if (daysLeft < 3) {
            json.put("notice", "The timetable runs out on " + Names.formatDate(timetable.lastDay(), -9) + ".");
        }
        return json;
    }

    static String timetableEnds(Timetable timetable) {
        return "The timetable on your phone ends on " + Names.formatDate(timetable.lastDay(), -9) + ".";
    }

    private boolean isTimeCurrent(BestTime found) {
        return !isNear() || Planner.isUpToDate(found.trip, Live.trips(timetable));
    }

    /** Whether a later departure takes less time, or null if it isn't known yet. */
    private Json bestTime(long now) {
        if (bestTime == null
                || !bestTime.first.sameRides(trips.get(0))
                || !isTimeCurrent(bestTime)) {
            return null;
        }
        Json json = Json.object();
        Trip best = bestTime.trip;
        if (best == bestTime.first) {
            return bestTime.until <= now
                    ? json
                    : json.put("none", "No better time before " + IsraelTime.formatTime(bestTime.until));
        }
        long minutesShorter = Math.round(bestTime.first.seconds() / 60.0) - Math.round(best.seconds() / 60.0);
        if (best.departure() < now || minutesShorter <= 0) {
            return json;
        }
        int day = IsraelTime.dayOf(best.departure());
        int today = IsraelTime.dayOf(now);
        String dayName = day == today ? "" : Names.formatDate(day, today).replace("Tomorrow", "tomorrow") + " ";
        return json.put("trip", TripViews.open(best, ends(), name).id)
                .put("title", "Better time: " + dayName + IsraelTime.formatTime(best.departure()))
                .put(
                        "text",
                        Names.formatMinutes(minutesShorter * 60) + " shorter, arrive "
                                + IsraelTime.formatTime(best.arrival()));
    }

    private String noResults() {
        if (IsraelTime.dayOf(when) > timetable.lastDay()) {
            return timetableEnds(timetable);
        }
        return "No way found by the end of the next day. Try a longer walk in Settings.";
    }

    /** The kinds of route to choose from, each with when it gets there. */
    private Json choices() {
        Json choices = Json.array();
        for (int choice : RouteAims.ORDER) {
            if (choice != Settings.usable(choice)) {
                continue;
            }
            Trip trip = bestByAim[choice];
            String result = foundAt[choice] > 0 ? "none" : "…";
            if (trip != null) {
                String price = choice == Planner.CHEAP ? Fares.label(timetable, trip, Settings.discount) : "";
                result = (price.isEmpty() ? "" : price + ", ")
                        + (arriveBy
                                ? "leave " + IsraelTime.formatTime(trip.departure())
                                : IsraelTime.formatTime(trip.arrival()));
            }
            choices.add(Json.object()
                    .put("aim", choice)
                    .put("result", result));
        }
        return choices;
    }

    /** How the best trip compares with the fastest, or null. */
    private String comparison() {
        Trip top = trips.get(0);
        Trip fast = bestByAim[Planner.FAST];
        if (aim == Planner.FAST || fast == null) {
            return null;
        }
        if (isSame(fast, top)) {
            return aim == Planner.CHEAP ? "Also the fastest. Nothing cheaper found" : "Also the fastest";
        }
        return "Against the fastest: "
                + RouteAims.describeCost(
                        top, fast, arriveBy, Fares.describeDifference(timetable, top, fast, Settings.discount));
    }

    private static boolean isSame(Trip a, Trip b) {
        return RouteAims.sameRoute(a, b) || a.rideCount() == 0 && b.rideCount() == 0;
    }

    private Json tremps(long now) {
        if (trempOffers == null) {
            return null;
        }
        Json offers = Json.array();
        for (Tremp.Offer offer : trempOffers) {
            if (offer.until > now + 60) {
                offers.add(TrempViews.offer(timetable, offer, trips.get(0), ends(), name, now));
            }
        }
        return offers;
    }
}
