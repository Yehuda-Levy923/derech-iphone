package com.derech.app;

import java.util.List;

/**
 * Works out what the current delays do to the rest of a ride: whether a connection is at risk, when
 * the rider would arrive, and whether another route is now better.
 */
final class DelayImpact {
    static final int NONE = 0;
    static final int MAY_MISS = 1;
    static final int WILL_MISS = 2;
    static final int FASTER_WAY = 3;

    int kind;
    // Index of the ride that may be missed.
    int missedRide = -1;
    String missedBus = "";
    double missChance;
    // Delay of the bus before the connection, in seconds.
    long delay;
    // Arrival if every connection holds.
    long plannedArrival;
    // Arrival if the connection is missed, or 0 if nothing gets there.
    long arrivalIfMissed;
    // A faster way from here, or null.
    Trip better;
    // Where the better way starts, or null if that is the bus the rider is on.
    double[] start;
    // True if the better way only differs after the connection that fails.
    boolean nothingToDecide;
    String title = "";
    String text = "";

    private boolean alreadyMissed;
    private long offeredArrival = Long.MAX_VALUE / 2;
    // Best and worst arrivals reported so far.
    private long fearedArrival;

    /** Returns null if the rest of the trip holds. {@code here} may be null. */
    static DelayImpact assess(
            Timetable timetable,
            Planner.Options options,
            Trip trip,
            int leg,
            boolean riding,
            double[] here,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            double[] ends,
            boolean tremp,
            long now) {
        List<Trip.Leg> rides = trip.rides();
        if (leg >= rides.size()) {
            return null;
        }
        Trip.Leg current = rides.get(leg);
        LegTracker.LegTimes times = RideGuide.legTimes(timetable, current, live, etas);
        if (riding ? now > times.to + 120 : times.gone || now > times.from + 60) {
            return null;
        }
        DelayImpact impact = new DelayImpact();
        impact.delay = times.delay;
        Trip.Leg arriving = current;
        LegTracker.LegTimes arrivingTimes = times;
        long missedAt = 0;
        String lateBus = Names.lineName(timetable, timetable.routeOf(current.line));
        for (int i = leg + 1; i < rides.size(); i++) {
            Trip.Leg leaving = rides.get(i);
            LegTracker.LegTimes leavingTimes = RideGuide.legTimes(timetable, leaving, live, etas);
            long walkSeconds = 0;
            for (int j = trip.legs.indexOf(arriving) + 1; trip.legs.get(j).walk; j++) {
                walkSeconds += trip.legs.get(j).seconds();
            }
            double chance = leavingTimes.from < arrivingTimes.to + walkSeconds
                    ? Math.max(
                            0.5,
                            MissChance.chanceOfMissing(
                                    timetable,
                                    Live.usualDelays,
                                    arriving,
                                    arrivingTimes,
                                    (int) walkSeconds,
                                    leaving,
                                    leavingTimes,
                                    now))
                    : MissChance.chanceOfMissing(
                            timetable,
                            Live.usualDelays,
                            arriving,
                            arrivingTimes,
                            (int) walkSeconds,
                            leaving,
                            leavingTimes,
                            now);
            // A connection that was tight from the start isn't news; something must have slipped since.
            boolean slipped = arrivingTimes.to - arriving.to >= 90 || leaving.from - leavingTimes.from >= 60;
            if (impact.missedRide < 0 && chance >= 0.3 && slipped) {
                impact.missedRide = i;
                impact.missChance = chance;
                impact.delay = arrivingTimes.delay;
                impact.missedBus = Names.lineName(timetable, timetable.routeOf(leaving.line));
                lateBus = Names.lineName(timetable, timetable.routeOf(arriving.line));
                impact.kind =
                        chance >= 0.9 || arrivingTimes.to + walkSeconds - leavingTimes.from > 60 ? WILL_MISS : MAY_MISS;
                missedAt = Math.max(leavingTimes.from + 60, arrivingTimes.to + walkSeconds);
            }
            arriving = leaving;
            arrivingTimes = leavingTimes;
        }
        Trip.Leg lastLeg = trip.legs.get(trip.legs.size() - 1);
        impact.plannedArrival = arrivingTimes.to + (lastLeg.walk ? lastLeg.seconds() : 0);
        if (impact.kind == NONE && impact.plannedArrival < trip.arrival() + 600) {
            return null;
        }
        Planner.LiveTrips liveTrips =
                etas == null || etas.isEmpty() ? live : LiveFeed.withArrivals(timetable, live, etas);
        Trip afterMiss = null;
        if (impact.kind != NONE) {
            // Missing one bus can mean missing the next one too, so plan from the missed stop.
            afterMiss = Planner.withUsualDelays(timetable, options.withAim(Planner.FAST), liveTrips, missedAt)
                    .onward(
                            new int[] {rides.get(impact.missedRide).fromStop},
                            new long[] {missedAt},
                            ends[2],
                            ends[3],
                            0);
            impact.arrivalIfMissed = afterMiss == null ? 0 : afterMiss.arrival();
        }
        double expectedArrival = impact.kind == NONE
                ? impact.plannedArrival
                : impact.kind == WILL_MISS
                        ? orWorst(impact.arrivalIfMissed, now)
                        : (1 - impact.missChance) * impact.plannedArrival
                                + impact.missChance * orWorst(impact.arrivalIfMissed, now);
        Trip other;
        if (riding) {
            other = Rerouter.fromBus(
                    timetable,
                    options,
                    liveTrips,
                    trip,
                    trip.legs.indexOf(current),
                    times,
                    new double[] {ends[2], ends[3]},
                    now);
        } else {
            double[] start = here == null
                    ? new double[] {timetable.stopLat[current.fromStop] / 1e6, timetable.stopLon[current.fromStop] / 1e6
                    }
                    : here;
            Planner planner = Planner.withUsualDelays(timetable, options, liveTrips, now);
            planner.setFreeUntil(Fares.freeUntilAfter(timetable, trip, leg));
            List<Trip> ways = planner.plan(start[0], start[1], ends[2], ends[3], now + 30, false, 1, null);
            other = ways.isEmpty() ? null : ways.get(0);
            impact.start = start;
        }
        if (other != null && !Rerouter.continuesAs(trip, other) && !Rerouter.continuesAs(other, trip)) {
            other.aim = trip.aim;
            Planner.withUsualDelays(timetable, options.withAim(Planner.FAST), liveTrips, now)
                    .assessRisks(other, ends[2], ends[3], 0, 0);
            double expectedDelay = 0;
            double reachedChance = 1;
            for (Trip.Risk risk : other.risks) {
                expectedDelay += reachedChance * risk.chance * risk.delayIfMissed;
                reachedChance *= 1 - risk.chance;
            }
            if (expectedArrival - other.arrival() - expectedDelay >= (impact.kind == NONE ? 300 : 180)) {
                impact.better = other;
            }
            // The connection is lost either way, so any alternative is worth offering.
            else if (impact.kind == WILL_MISS && other.arrival() <= orWorst(impact.arrivalIfMissed, now) + 60) {
                impact.better = other;
            }
        }
        if (impact.kind == NONE) {
            if (impact.better == null) {
                return null;
            }
            impact.kind = FASTER_WAY;
        }
        if (impact.kind == MAY_MISS
                && impact.better == null
                && orWorst(impact.arrivalIfMissed, now) - impact.plannedArrival < 300) {
            // The next bus is right behind it.
            return null;
        }
        impact.nothingToDecide = impact.better != null
                && riding
                && impact.kind == WILL_MISS
                && impact.missedRide == leg + 1
                && impact.better.rides().get(0).alight == current.alight;
        impact.writeText(
                timetable,
                trip,
                riding,
                lateBus,
                rides,
                tremp
                        ? trempHint(
                                timetable,
                                options,
                                liveTrips,
                                rides.get(impact.missedRide < 0 ? leg : impact.missedRide),
                                missedAt,
                                afterMiss,
                                ends)
                        : "",
                now);
        return impact;
    }

    private static long orWorst(long at, long now) {
        return at == 0 ? now + 6 * 3600 : at;
    }

    private static String trempHint(
            Timetable timetable,
            Planner.Options options,
            Planner.LiveTrips liveTrips,
            Trip.Leg missed,
            long missedAt,
            Trip afterMiss,
            double[] ends) {
        if (afterMiss == null || missedAt == 0 || afterMiss.rideCount() == 0) {
            return "";
        }
        Tremp.Offer offer = Tremp.whileWaiting(
                timetable,
                options,
                liveTrips,
                missed.fromStop,
                missedAt,
                afterMiss.rides().get(0).from,
                afterMiss.arrival(),
                new double[] {ends[2], ends[3]});
        return offer == null
                ? ""
                : " A tremp from "
                        + Names.stopWithCode(timetable, offer.stop)
                        + " before "
                        + IsraelTime.formatTime(offer.until)
                        + " would beat that.";
    }

    private void writeText(
            Timetable timetable,
            Trip trip,
            boolean riding,
            String lateBus,
            List<Trip.Leg> rides,
            String tremp,
            long now) {
        title = kind == FASTER_WAY
                ? "There's a faster way now"
                : (kind == WILL_MISS ? "You'll miss the " : "You may miss the ") + missedBus;
        StringBuilder message = new StringBuilder("The " + lateBus + " is " + Names.describeDelay(delay) + ". ");
        if (kind == FASTER_WAY) {
            message.append("As planned you'd arrive at ")
                    .append(IsraelTime.formatTime(plannedArrival))
                    .append(". ");
        } else if (arrivalIfMissed == 0) {
            message.append(kind == MAY_MISS ? "If you miss it, nothing" : "Nothing")
                    .append(" else gets there today. ");
        } else if (better == null || arrivalIfMissed - better.arrival() >= 120) {
            long later = arrivalIfMissed - trip.arrival();
            message.append(
                            kind == MAY_MISS
                                    ? "If you miss the " + missedBus + ", you'd arrive at "
                                    : "That way you'd arrive at ")
                    .append(IsraelTime.formatTime(arrivalIfMissed))
                    .append(later >= 120 ? ", " + Names.formatMinutes(later) + " later. " : ". ");
        }
        boolean gain = better != null
                && (kind == FASTER_WAY || arrivalIfMissed == 0 || arrivalIfMissed - better.arrival() >= 120);
        if (better == null) {
            message.append(riding ? "Staying on is still the fastest." : "This is still the fastest way.");
        } else {
            message.append(gain ? "Better: " : "Next best: ")
                    .append(Rerouter.describe(timetable, better, riding)
                            .replaceFirst("^Get off", "get off"));
            long later = better.arrival() - trip.arrival();
            if (later >= 120) {
                message.deleteCharAt(message.length() - 1)
                        .append(", ")
                        .append(Names.formatMinutes(later))
                        .append(gain ? " later." : " later, and still the fastest from here.");
            }
        }
        text = message.append(tremp).toString();
    }

    /** What was said, as text to compare with after the app was closed. */
    String saveNews() {
        return kind + " " + (alreadyMissed ? 1 : 0) + " " + offeredArrival + " " + fearedArrival + " " + missedBus;
    }

    /** Reads what {@link #saveNews} wrote. */
    static DelayImpact restoreNews(String text) {
        String[] fields = text.split(" ", 5);
        DelayImpact said = new DelayImpact();
        said.kind = Integer.parseInt(fields[0]);
        said.alreadyMissed = fields[1].equals("1");
        said.offeredArrival = Long.parseLong(fields[2]);
        said.fearedArrival = Long.parseLong(fields[3]);
        said.missedBus = fields[4];
        return said;
    }

    /**
     * Whether this is worth alerting about again. Ignores small swings and changes that cancel out.
     */
    boolean isNewsAfter(DelayImpact last) {
        long out = better != null
                ? better.arrival()
                : kind == MAY_MISS || arrivalIfMissed > 0 ? arrivalIfMissed : Long.MAX_VALUE / 4;
        boolean same =
                last != null && (last.kind == FASTER_WAY) == (kind == FASTER_WAY) && missedBus.equals(last.missedBus);
        boolean say = !same
                || kind == WILL_MISS && !last.alreadyMissed
                || better != null && out <= last.offeredArrival - 300
                || (kind == WILL_MISS ? out : arrivalIfMissed) >= last.fearedArrival + 600;
        if (!say) {
            return false;
        }
        alreadyMissed = kind == WILL_MISS || same && last.alreadyMissed;
        if (same) {
            fearedArrival = last.fearedArrival;
            if (kind != WILL_MISS || last.alreadyMissed) {
                offeredArrival = last.offeredArrival;
            }
        }
        if (better != null) {
            offeredArrival = Math.min(offeredArrival, out);
        }
        fearedArrival = Math.max(fearedArrival, Math.max(out, arrivalIfMissed));
        return true;
    }
}
