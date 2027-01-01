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
            RideStage stage,
            int leg,
            boolean riding,
            List<PastRide> past,
            PastRide aboard,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            long now) {
        RideSteps steps = new RideSteps();
        for (PastRide pastRide : past) {
            steps.steps.add(boardedStep(timetable, pastRide));
            steps.steps.add(leftStep(timetable, pastRide));
        }
        if (stage.isInCar) {
            if (aboard == null) {
                aboard = new PastRide();
                aboard.leg = stage.car;
            }
            steps.steps.add(boardedStep(timetable, aboard));
        }
        List<Trip.Leg> rides = stage.ride.rides();
        boolean isOnBus = stage.car == null && leg < rides.size() && riding;
        if (isOnBus) {
            if (aboard == null) {
                aboard = new PastRide();
                aboard.leg = rides.get(leg);
            }
            steps.steps.add(boardedStep(timetable, aboard));
        }
        steps.currentIndex = steps.steps.size();
        steps.steps.add(null);
        if (stage.car == null && leg < rides.size() && !riding) {
            Trip.Leg ride = rides.get(leg);
            steps.steps.add(rideStep(timetable, ride, RideGuide.legTimes(timetable, ride, live, etas)));
        } else if (stage.car != null && !stage.isInCar) {
            steps.steps.add(getOutStep(timetable, stage.car, stage));
        }
        boolean isWalkingAlready = stage.car == null && leg >= rides.size();
        addUpcoming(steps, timetable, stage, stage.car == null ? leg + 1 : 0, isWalkingAlready, live, etas, now);
        if (stage.nextCar != null) {
            steps.steps.add(meetStep(timetable, stage.nextCar));
            steps.steps.add(getOutStep(timetable, stage.nextCar, stage));
            Trip rest = stage.rest();
            RideStage after = RideStage.of(timetable, rest, stage.wholeEnds, stage.wholeName, true);
            addUpcoming(steps, timetable, after, 0, false, live, etas, now);
        }
        return steps;
    }

    /** Adds the steps of the buses that are still to come, and the walk after them. */
    private static void addUpcoming(
            RideSteps steps,
            Timetable timetable,
            RideStage stage,
            int firstRide,
            boolean isWalkingAlready,
            LiveFeed live,
            List<LiveFeed.Eta> etas,
            long now) {
        Trip trip = stage.ride;
        List<Trip.Leg> rides = trip.rides();
        long arrivedAt = trip.startTime;
        for (int i = firstRide; i < rides.size(); i++) {
            Trip.Leg ride = rides.get(i);
            LegTracker.LegTimes times = RideGuide.legTimes(timetable, ride, live, etas);
            if (i == 0) {
                steps.steps.add(boardAfterCar(timetable, stage, ride, times));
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
        Trip.Leg last = trip.legs.get(trip.legs.size() - 1);
        if (isWalkingAlready || !last.walk || last.metres < 15) {
            return;
        }
        if (!rides.isEmpty()) {
            arrivedAt = RideGuide.legTimes(timetable, rides.get(rides.size() - 1), live, etas).to;
        }
        RideStep step = new RideStep();
        step.headline = "Walk " + Names.formatMinutes(Math.max(60, last.seconds()));
        step.detail = "to " + stage.name + ", " + Names.formatDistance(last.metres);
        step.warning = Footpaths.isGuess(timetable, last, stage.ends) ? RideGuide.GUESSED_WALK : null;
        step.next = "You'd be there at " + IsraelTime.formatTime(arrivedAt + last.seconds());
        step.mapPoints = last.fromStop < 0 ? new int[0] : new int[] {last.fromStop};
        step.mapEnd = new double[] {stage.ends[2], stage.ends[3]};
        steps.steps.add(step);
    }

    private static RideStep meetStep(Timetable timetable, Trip.Leg car) {
        RideStep step = new RideStep();
        step.headline = "Meet the driver at " + IsraelTime.formatTime(car.from);
        step.detail = "at " + Names.stopWithCode(timetable, car.fromStop);
        step.next = car.car.isFlexible && car.car.secondsToMeet > 0
                ? "They set off at " + IsraelTime.formatTime(car.from - car.car.secondsToMeet)
                : "";
        step.mapPoints = new int[] {car.fromStop};
        return step;
    }

    private static RideStep getOutStep(Timetable timetable, Trip.Leg car, RideStage stage) {
        RideStep step = new RideStep();
        step.headline =
                car.toStop < 0 ? "Ride to " + stage.wholeName : "Get out at " + Names.stopName(timetable, car.toStop);
        step.detail = (car.toStop < 0 ? "About " : "Stop " + timetable.stopCode[car.toStop] + ", about ")
                + IsraelTime.formatTime(car.to);
        step.next = Names.formatMinutes(Math.max(60, car.seconds())) + " in the car";
        step.mapPoints = stopsOf(car);
        step.mapEnd = car.toStop < 0 ? new double[] {stage.wholeEnds[2], stage.wholeEnds[3]} : null;
        return step;
    }

    private static int[] stopsOf(Trip.Leg leg) {
        if (leg.fromStop >= 0 && leg.toStop >= 0) {
            return new int[] {leg.fromStop, leg.toStop};
        }
        return leg.fromStop < 0 && leg.toStop < 0 ? new int[0] : new int[] {Math.max(leg.fromStop, leg.toStop)};
    }

    private static RideStep boardAfterCar(
            Timetable timetable, RideStage stage, Trip.Leg leg, LegTracker.LegTimes times) {
        RideStep step = new RideStep();
        Trip.Leg walk = stage.ride.legs.get(0);
        step.bus = leg;
        step.markerColor = times.live ? 1 : 2;
        step.headline = "Take the " + Names.lineName(timetable, timetable.routeOf(leg.line)) + " at "
                + IsraelTime.formatTime(times.from);
        step.detail = !walk.walk || walk.metres < 15
                ? "From where you get out, " + Names.stopWithCode(timetable, leg.fromStop)
                : "Walk " + Names.formatMinutes(Math.max(60, walk.seconds())) + ", "
                        + Names.formatDistance(walk.metres) + ", to "
                        + Names.stopWithCode(timetable, leg.fromStop);
        step.mapPoints = new int[] {leg.fromStop};
        return step;
    }

    private static RideStep boardedStep(Timetable timetable, PastRide pastRide) {
        RideStep step = new RideStep();
        step.done = true;
        if (pastRide.leg.car != null) {
            step.headline = "Got in the car"
                    + (pastRide.boardedAt == 0 ? "" : " at " + IsraelTime.formatTime(pastRide.boardedAt));
            step.detail = pastRide.leg.fromStop < 0
                    ? "where you started"
                    : "at " + Names.stopWithCode(timetable, pastRide.leg.fromStop);
            step.mapPoints = pastRide.leg.fromStop < 0 ? stopsOf(pastRide.leg) : new int[] {pastRide.leg.fromStop};
            return step;
        }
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
        if (pastRide.leg.car != null) {
            step.headline = "Got out at " + Names.stopName(timetable, pastRide.leg.toStop);
            step.detail = "Stop " + timetable.stopCode[pastRide.leg.toStop] + ", at "
                    + IsraelTime.formatTime(pastRide.leftAt);
            step.mapPoints = stopsOf(pastRide.leg);
            return step;
        }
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
