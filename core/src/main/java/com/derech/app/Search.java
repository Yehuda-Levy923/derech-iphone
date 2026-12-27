package com.derech.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One route search: its results, what each kind of route would cost, and rides worth trying for. */
final class Search {
    private static final int RESULTS = 6;
    private static final int RESULTS_FOR_AIM = 4;

    private final Timetable timetable;
    private final double[] from;
    private final double[] to;
    private final String name;
    private final long when;
    private final boolean arriveBy;
    private final int aim;

    private List<Trip> trips = new ArrayList<>();
    private List<Trip> fastest;
    private final Trip[] bestByAim = new Trip[5];
    private List<Tremp.Offer> trempOffers;

    Search(Timetable timetable, Args args) {
        this.timetable = timetable;
        from = args.point("from");
        to = args.point("to");
        name = args.text("name");
        when = args.time("when");
        arriveBy = args.is("arriveBy");
        aim = args.number("aim", Settings.aim);
    }

    private boolean isNear() {
        return Math.abs(when - Live.now()) < 2 * 3600;
    }

    private double[] ends() {
        return new double[] {from[0], from[1], to[0], to[1]};
    }

    private List<Trip> plan(int forAim, int wanted) {
        return Planner.withUsualDelays(
                        timetable, Settings.options().withAim(forAim), isNear() ? Live.trips(timetable) : null, when)
                .plan(from[0], from[1], to[0], to[1], when, arriveBy, wanted, null);
    }

    void run() {
        trips = plan(aim, aim == Planner.FAST ? RESULTS : RESULTS_FOR_AIM);
        fastest = aim == Planner.FAST ? trips : null;
        if (bestByAim[aim] != null && !trips.isEmpty()) {
            compare(aim);
        }
    }

    /** Finds and assesses the best trip for one aim. */
    void compare(int forAim) {
        List<Trip> found = forAim == aim ? trips : plan(forAim, forAim == Planner.FAST ? RESULTS : 1);
        if (forAim == Planner.FAST) {
            fastest = found;
        }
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

    /** Shows another aim's results without searching again. */
    Search withAim(Args args) {
        Search other = new Search(timetable, args);
        System.arraycopy(bestByAim, 0, other.bestByAim, 0, bestByAim.length);
        other.fastest = fastest;
        other.trips = other.aim == Planner.FAST && fastest != null
                ? fastest
                : bestByAim[other.aim] == null
                        ? new ArrayList<Trip>()
                        : new ArrayList<Trip>(Collections.singletonList(bestByAim[other.aim]));
        return other;
    }

    List<Integer> stopCodes() {
        List<Integer> codes = new ArrayList<>();
        for (Trip trip : trips) {
            TripViews.addCodes(timetable, trip, codes, false, Live.now());
        }
        return codes;
    }

    List<int[]> unknownWalks() {
        return Footpaths.unknownWalks(timetable, trips.subList(0, Math.min(4, trips.size())), 6);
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
            results.add(TripViews.result(
                    timetable, TripViews.open(trip, ends(), name), arriveBy ? when : 0, now));
        }
        Json json = Json.object().put("results", results).put("aim", aim).put("aimName", RouteAims.NAME[aim]);
        if (trips.isEmpty()) {
            return json.put("message", finished ? noResults() : null);
        }
        if (timetable.lastDay() < IsraelTime.dayOf(now)) {
            json.put("notice", "This timetable has run out. Open Derech with a connection to get the new one.");
        }
        putChoices(json);
        return json.put("tremps", tremps(now));
    }

    private String noResults() {
        if (IsraelTime.dayOf(when) > timetable.lastDay()) {
            return "The timetable on your phone ends on " + Names.formatDate(timetable.lastDay(), -9) + ".";
        }
        return "No way found with buses or trains by the end of the next day. A longer walk in Settings may open one"
                + " up.";
    }

    /** The other kinds of route, with what each costs. */
    private void putChoices(Json json) {
        Trip top = trips.get(0);
        Trip fast = bestByAim[Planner.FAST];
        json.put("compared", fast != null);
        if (fast == null) {
            return;
        }
        if (aim != Planner.FAST && !RouteAims.sameRoute(fast, top)) {
            json.put("cost", "Against the fastest: " + RouteAims.describeCost(
                                    top, fast, arriveBy, Live.fares.difference(timetable, top, fast, Settings.discount)));
        }
        List<Integer> also = new ArrayList<>();
        List<List<Integer>> groups = new ArrayList<>();
        for (int other = 0; other < bestByAim.length; other++) {
            if (other == aim || bestByAim[other] == null) {
                continue;
            }
            if (isSame(bestByAim[other], top)) {
                also.add(other);
                continue;
            }
            List<Integer> group = null;
            for (List<Integer> candidate : groups) {
                if (isSame(bestByAim[candidate.get(0)], bestByAim[other])) {
                    group = candidate;
                }
            }
            if (group == null) {
                groups.add(group = new ArrayList<>());
            }
            group.add(other);
        }
        if (!also.isEmpty()) {
            json.put("also", RouteAims.alsoBest(also));
        }
        Json choices = Json.array();
        for (List<Integer> group : groups) {
            Trip trip = bestByAim[group.get(0)];
            Trip against = group.get(0) == Planner.FAST ? top : fast;
            choices.add(Json.object()
                    .put("aim", group.get(0))
                    .put("name", RouteAims.joinNames(group))
                    .put("fare", TripViews.fare(timetable, trip))
                    .put("cost", TripViews.capitalize(RouteAims.describeCost(
                                    trip,
                                    against,
                                    arriveBy,
                                    Live.fares.difference(timetable, trip, against, Settings.discount)))));
        }
        json.put("choices", choices);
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
