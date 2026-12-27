package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** Describes route options and what each costs compared with the fastest. */
final class RouteAims {
    /** The order they are shown in. The page has their names. */
    static final int[] ORDER = {Planner.FAST, Planner.CHEAP, Planner.EASY, Planner.CHANGES, Planner.WALK, Planner.SAFE};

    static boolean sameRoute(Trip a, Trip b) {
        if (a == null || b == null || !a.sameRides(b) || Math.abs(a.walkMetres() - b.walkMetres()) > 30) {
            return false;
        }
        List<Trip.Leg> ridesA = a.rides();
        List<Trip.Leg> ridesB = b.rides();
        for (int i = 0; i < ridesA.size(); i++) {
            if (ridesA.get(i).fromStop != ridesB.get(i).fromStop || ridesA.get(i).toStop != ridesB.get(i).toStop) {
                return false;
            }
        }
        return true;
    }

    /**
     * For example "12 min later, 600 m less walking".
     *
     * @param price the difference in price, such as "₪8 less", or empty
     */
    static String describeCost(Trip trip, Trip fastest, boolean by, String price) {
        List<String> parts = new ArrayList<>();
        long later = by ? fastest.departure() - trip.departure() : trip.arrival() - fastest.arrival();
        String time = Math.abs(later) < 45
                ? ""
                : by
                        ? "leave " + Names.formatMinutes(Math.abs(later)) + (later > 0 ? " sooner" : " later")
                        : Names.formatMinutes(Math.abs(later)) + (later > 0 ? " later" : " sooner");
        int lessWalking = fastest.walkMetres() - trip.walkMetres();
        int fewerChanges = Math.max(0, fastest.rideCount() - 1) - Math.max(0, trip.rideCount() - 1);
        String walking = Math.abs(lessWalking) < 50
                ? ""
                : Names.formatDistance(Math.abs(lessWalking)) + (lessWalking > 0 ? " less walking" : " more walking");
        String changes = fewerChanges == 0
                ? ""
                : Math.abs(fewerChanges)
                        + (fewerChanges > 0
                                ? fewerChanges == 1 ? " change less" : " changes less"
                                : fewerChanges == -1 ? " more change" : " more changes");
        String risk = "";
        if (trip.riskAssessed && fastest.riskAssessed) {
            int chance = roundedPercent(trip.missChance());
            int fastestChance = roundedPercent(fastest.missChance());
            if (Math.abs(chance - fastestChance) >= 10) {
                risk = (chance < 3 ? "almost no" : chance + "%")
                        + " chance of a miss instead of "
                        + (fastestChance < 3 ? "almost none" : fastestChance + "%");
            } else {
                long worst = worstDelay(trip);
                long fastestWorst = worstDelay(fastest);
                if (fastestWorst - worst >= 1200) {
                    risk = worst < 60
                            ? "a miss costs you nothing"
                            : "a miss costs "
                                    + Names.formatMinutes(worst)
                                    + ", not "
                                    + Names.formatMinutes(fastestWorst);
                }
            }
        }
        parts.add(time);
        // Start with what this route is for, then everything that is worse, then other gains if there is
        // room.
        String main = trip.aim == Planner.CHANGES
                ? changes
                : trip.aim == Planner.SAFE
                        ? risk
                        : trip.aim == Planner.WALK ? walking : trip.aim == Planner.CHEAP ? price : "";
        parts.add(main);
        if (price.endsWith("more")) {
            parts.add(price);
        }
        if (lessWalking < 0) {
            parts.add(walking);
        }
        if (fewerChanges < 0) {
            parts.add(changes);
        }
        if (trip.missChance() > fastest.missChance()) {
            parts.add(risk);
        }
        int required = 0;
        for (String part : parts) {
            if (part.length() > 0) {
                required++;
            }
        }
        parts.add(price);
        parts.add(walking);
        parts.add(changes);
        parts.add(risk);
        List<String> chosen = new ArrayList<>();
        for (String part : parts) {
            if (part.length() > 0 && !chosen.contains(part) && chosen.size() < Math.max(3, required)) {
                chosen.add(part);
            }
        }
        StringBuilder text = new StringBuilder();
        for (String part : chosen) {
            text.append(text.length() == 0 ? "" : ", ").append(part);
        }
        String joined = text.toString();
        return joined.length() == 0 ? by ? "leaves at the same time" : "arrives at the same time" : joined;
    }

    static int roundedPercent(double chance) {
        return chance < 0.1 ? (int) Math.round(chance * 100) : (int) Math.round(chance * 20) * 5;
    }

    private static long worstDelay(Trip trip) {
        long worst = 0;
        for (Trip.Risk risk : trip.risks) {
            if (!risk.firstBus && risk.chance >= 0.03) {
                worst = Math.max(worst, risk.delayIfMissed);
            }
        }
        return worst;
    }

    /** The miss most worth warning about, or null: a likely one, or one that costs a lot. */
    static Trip.Risk mainRisk(Trip trip) {
        Trip.Risk main = null;
        double heaviest = 0;
        for (Trip.Risk risk : trip.risks) {
            if (risk.firstBus || risk.chance < 0.3 && !(risk.delayIfMissed >= 1800 && risk.chance >= 0.03)) {
                continue;
            }
            double weight = risk.chance * (risk.delayIfMissed + 600);
            if (weight > heaviest) {
                heaviest = weight;
                main = risk;
            }
        }
        return main;
    }

    /** For example "35% chance of missing the 381. Then you'd arrive at 9:20, 1 h later". */
    static String describeRisk(Timetable timetable, Trip trip, Trip.Risk risk, long by) {
        String lineName = Names.lineName(timetable, timetable.routeOf(trip.legs.get(risk.legIndex).line));
        if (lineName.equals("Train")) {
            lineName = "train";
        }
        long arrival = risk.alternative == null ? 0 : risk.alternative.arrival();
        long later = arrival - trip.arrival();
        String consequence = risk.alternative == null
                ? "there'd be no other way that day"
                : by > 0
                        ? arrival <= by
                                ? "you'd still be there on time"
                                : "you'd arrive at "
                                        + IsraelTime.formatTime(arrival)
                                        + ", "
                                        + Names.formatMinutes(Math.max(60, arrival - by))
                                        + " too late"
                        : later < 60
                                ? "you'd still arrive at " + IsraelTime.formatTime(arrival)
                                : "you'd arrive at "
                                        + IsraelTime.formatTime(arrival)
                                        + ", "
                                        + Names.formatMinutes(later)
                                        + " later";
        return risk.chance > 0.95
                ? "You'd most likely miss the " + lineName + ", and " + consequence
                : risk.chance >= 0.3
                        ? roundedPercent(risk.chance) + "% chance of missing the " + lineName + ". Then " + consequence
                        : "If you miss the " + lineName + ", " + consequence;
    }
}
