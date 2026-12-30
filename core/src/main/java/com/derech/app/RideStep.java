package com.derech.app;

import java.util.ArrayList;
import java.util.List;

/** A past or upcoming step of a ride, for browsing on the ride screen. */
final class RideStep {
    boolean done;
    String headline = "";
    String detail = "";
    String next = "";
    String warning;
    // Null for the final walk.
    Trip.Leg bus;
    int markerColor; // 0 none, 1 live, 2 scheduled
    int[] mapPoints;
    double[] mapEnd;

    /** All steps, with null for the current one, which the screen draws itself. */
    static final class RideSteps {
        final List<RideStep> steps = new ArrayList<>();
        int currentIndex;
    }

    static RideSteps stepsOf(
            Timetable timetable,
            Planner.Options options,
            Trip trip,
            int leg,
            boolean riding,
            List<PastRide> past,
            PastRide aboard,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            double[] ends,
            String name,
            long now) {
        RideSteps steps = new RideSteps();
        for (PastRide pastRide : past) {
            steps.steps.add(boardedStep(timetable, pastRide));
            steps.steps.add(leftStep(timetable, pastRide));
        }
        List<Trip.Leg> rides = trip.rides();
        Trip.Leg last = trip.legs.get(trip.legs.size() - 1);
        boolean tail = last.walk && last.metres >= 15;
        for (int i = leg; i < rides.size(); i++) {
            Trip.Leg ride = rides.get(i);
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, ride, live, etas);
            if (i == leg && riding) {
                if (aboard == null) {
                    aboard = new PastRide();
                    aboard.leg = ride;
                }
                steps.steps.add(boardedStep(timetable, aboard));
                steps.currentIndex = steps.steps.size();
                steps.steps.add(null);
                continue;
            }
            if (i == leg) {
                steps.currentIndex = steps.steps.size();
                steps.steps.add(null);
            } else {
                steps.steps.add(boardStep(
                        timetable,
                        trip,
                        rides.get(i - 1),
                        RideGuide.legTimes(timetable, rides.get(i - 1), live, etas),
                        ride,
                        times,
                        now));
            }
            steps.steps.add(rideStep(timetable, ride, times));
        }
        if (leg >= rides.size()) {
            steps.currentIndex = steps.steps.size();
            steps.steps.add(null);
        } else if (tail) {
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, rides.get(rides.size() - 1), live, etas);
            RideStep step = new RideStep();
            step.headline = "Walk " + Names.formatMinutes(Math.max(60, last.seconds()));
            step.detail = "to " + name + ", " + Names.formatDistance(last.metres);
            step.warning = Footpaths.isGuess(timetable, last, ends) ? RideGuide.GUESSED_WALK : null;
            step.next = "You'd be there at " + IsraelTime.formatTime(times.to + last.seconds());
            step.mapPoints = new int[] {rides.get(rides.size() - 1).toStop};
            step.mapEnd = new double[] {ends[2], ends[3]};
            steps.steps.add(step);
        }
        return steps;
    }

    private static RideStep boardedStep(Timetable timetable, PastRide pastRide) {
        RideStep step = new RideStep();
        step.done = true;
        step.bus = pastRide.leg;
        String lineName = Names.lineName(timetable, timetable.routeOf(pastRide.leg.line));
        step.headline = pastRide.boardedAt == 0
                ? "Got on the " + lineName
                : "Got on the " + lineName + " at " + IsraelTime.formatTime(pastRide.boardedAt);
        step.detail = "at " + Names.stopWithCode(timetable, pastRide.leg.fromStop);
        step.next = pastRide.boardedAt == 0
                ? "You were on it when this ride started"
                : "It was "
                        + Names.describeDelay(pastRide.boardDelay)
                        + (pastRide.live ? "" : ", going by your phone");
        step.mapPoints = new int[] {pastRide.leg.fromStop};
        return step;
    }

    private static RideStep leftStep(Timetable timetable, PastRide pastRide) {
        RideStep step = new RideStep();
        step.done = true;
        step.bus = pastRide.leg;
        step.headline = "Got off at " + Names.stopName(timetable, pastRide.leg.toStop);
        step.detail = "Stop "
                + timetable.stopCode[pastRide.leg.toStop]
                + (pastRide.leftAt == 0 ? "" : ", at " + IsraelTime.formatTime(pastRide.leftAt));
        step.next = pastRide.leftAt == 0
                ? "The time isn't known"
                : (pastRide.boardedAt == 0
                                ? ""
                                : Names.formatMinutes(Math.max(60, pastRide.leftAt - pastRide.boardedAt))
                                        + " on the "
                                        + Names.lineName(timetable, timetable.routeOf(pastRide.leg.line))
                                        + ", ")
                        + Names.describeDelay(pastRide.leaveDelay);
        step.mapPoints = new int[] {pastRide.leg.fromStop, pastRide.leg.toStop};
        return step;
    }

    private static RideStep boardStep(
            Timetable timetable,
            Trip trip,
            Trip.Leg arriving,
            LegTracker.LegTimes arrivingTimes,
            Trip.Leg leg,
            LegTracker.LegTimes times,
            long now) {
        RideStep step = new RideStep();
        String num = Names.lineName(timetable, timetable.routeOf(leg.line));
        String was = Names.lineName(timetable, timetable.routeOf(arriving.line));
        long walk = 0;
        int walkMetres = 0;
        for (int k = trip.legs.indexOf(arriving) + 1; trip.legs.get(k).walk; k++) {
            walk += trip.legs.get(k).seconds();
            walkMetres += trip.legs.get(k).metres;
        }
        step.bus = leg;
        step.markerColor = times.live ? 1 : 2;
        step.headline = "Take the " + num + " at " + IsraelTime.formatTime(times.from);
        step.detail = walkMetres < 15
                ? "From the same stop, " + Names.stopWithCode(timetable, leg.fromStop)
                : "Walk "
                        + Names.formatMinutes(Math.max(60, walk))
                        + ", "
                        + Names.formatDistance(walkMetres)
                        + ", to "
                        + Names.stopWithCode(timetable, leg.fromStop);
        long spare = times.from - arrivingTimes.to - walk;
        if (spare < 0) {
            step.warning = "By the newest times you'd miss it by " + Names.formatMinutes(Math.max(60, -spare));
        } else {
            step.next = "You get there "
                    + Names.formatMinutes(Math.max(60, spare))
                    + " before it, off the "
                    + was
                    + " at "
                    + IsraelTime.formatTime(arrivingTimes.to);
            double chance = MissChance.chanceOfMissing(
                    timetable, Live.usualDelays, arriving, arrivingTimes, (int) walk, leg, times, now);
            if (chance >= 0.1) {
                step.warning = MissChance.describe(chance);
            }
        }
        step.mapPoints =
                arriving.toStop == leg.fromStop ? new int[] {leg.fromStop} : new int[] {arriving.toStop, leg.fromStop};
        return step;
    }

    private static RideStep rideStep(Timetable timetable, Trip.Leg leg, LegTracker.LegTimes times) {
        RideStep step = new RideStep();
        int stopCount = leg.alight - leg.board;
        step.bus = leg;
        step.markerColor = times.live ? 1 : 2;
        step.headline = "Get off at " + Names.stopName(timetable, leg.toStop);
        step.detail = "Stop " + timetable.stopCode[leg.toStop] + ", about " + IsraelTime.formatTime(times.to);
        step.next = stopCount
                + (stopCount == 1 ? " stop, " : " stops, ")
                + Names.formatMinutes(Math.max(60, times.to - times.from))
                + " on the "
                + Names.lineName(timetable, timetable.routeOf(leg.line))
                + (stopCount > 1
                        ? ". The one before is "
                                + Names.stopWithCode(
                                        timetable, timetable.stopAt(timetable.linePattern[leg.line], leg.alight - 1))
                        : "");
        step.mapPoints = new int[] {leg.fromStop, leg.toStop};
        return step;
    }
}
